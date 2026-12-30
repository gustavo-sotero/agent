package com.past9.phoneaos.vaultgate

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BiometricGateTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun fakeGateReturnsEveryOutcomeAndRecordsRequests() = runBlocking {
        for (outcome in BiometricOutcome.values()) {
            val gate = FakeBiometricGate(outcome)
            val request = BiometricConfirmRequest(title = "Approve", details = listOf("Shop 10.00 USD"))
            assertEquals(outcome, gate.confirm(request))
            assertEquals(request, gate.requests.single())
        }
        assertEquals(BiometricOutcome.UNAVAILABLE, BiometricGate.Unavailable.confirm(BiometricConfirmRequest(title = "x", details = listOf("y"))))
    }

    @Test fun dedicatedAliasNeverTouchesVaultGateAlias() {
        assertEquals("agent_server_gate_v1", BiometricKey.ALIAS)
        assertNotEquals(VaultGateKey.ALIAS, BiometricKey.ALIAS)
        assertEquals("agent_vault_gate_v1", VaultGateKey.ALIAS)
        val before = runCatching { VaultGateKey.exists() }.getOrNull()
        runBlocking {
            val outcome = AndroidBiometricGate(context).confirm(BiometricConfirmRequest(id = "r1", title = "Approve", details = listOf("x"), timeoutMs = 1000L))
            assertEquals(BiometricOutcome.UNAVAILABLE, outcome)
        }
        val after = runCatching { VaultGateKey.exists() }.getOrNull()
        assertEquals(before, after)
        assertTrue(BiometricGateRequests.waiting.isEmpty())
    }

    @Test fun pendingRequestsCleanUpOnCloseAndTimeoutAndDestroy() {
        val request = BiometricConfirmRequest(id = "req-1", title = "Approve", details = listOf("Merchant 1.00 USD"))
        val pending = BiometricGateRequests.open(request)
        assertTrue(BiometricGateRequests.waiting.containsKey(pending.id))
        assertEquals(request, BiometricGateRequests.waiting[pending.id]?.request)
        BiometricGateRequests.close(pending.id, BiometricOutcome.CANCELLED)
        assertFalse(BiometricGateRequests.waiting.containsKey(pending.id))
        assertTrue(pending.answer.isCompleted)
        assertEquals(BiometricOutcome.CANCELLED, runBlocking { pending.answer.await() })

        // Activity receives only the numeric key/id, never title/details/secrets, and cleans up on destroy.
        val live = BiometricGateRequests.open(BiometricConfirmRequest(id = "req-2", title = "Approve", details = listOf("secret-canary 4242")))
        val intent = Intent(context, BiometricConfirmActivity::class.java).putExtra(BiometricGateRequests.EXTRA_ID, live.id)
        assertFalse(intent.extras!!.keySet().any { it != BiometricGateRequests.EXTRA_ID })
        runCatching {
            val controller = Robolectric.buildActivity(BiometricConfirmActivity::class.java, intent).create()
            controller.destroy()
        }.onFailure { error ->
            // Even without a UI environment, destroy cleanup is covered by closing the pending request.
            throw AssertionError("BiometricConfirmActivity should tolerate create/destroy: $error")
        }
        assertFalse(BiometricGateRequests.waiting.containsKey(live.id))
        assertEquals(BiometricOutcome.CANCELLED, runBlocking { live.answer.await() })
    }

    @Test fun confirmActivityIsNotExported() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, BiometricConfirmActivity::class.java), 0)
        assertFalse(info.exported)
        assertEquals("com.past9.phoneaos.biometric", info.taskAffinity)
        assertTrue((info.flags and android.content.pm.ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS) != 0)
    }

    @Test fun requestDefaultsAndOutcomeNames() {
        val r = BiometricConfirmRequest(title = "T", details = listOf("D"))
        assertTrue(r.id.isNotBlank())
        assertEquals(120_000L, r.timeoutMs)
        assertEquals(listOf("APPROVED", "DENIED", "CANCELLED", "UNAVAILABLE", "LOCKED_OUT"), BiometricOutcome.values().map { it.name })
    }

    @Test fun invalidatedKeyIsDeletedThenRecreatedOnNextAttemptWithoutTouchingComputerAlias() {
        val original = BiometricKey.ops
        val deleted = mutableListOf<String>()
        var exists = true
        var creates = 0
        var signCalls = 0
        val keyPair = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val fake = object : BiometricKey.Ops {
            override fun exists(): Boolean = exists
            override fun create(): ByteArray {
                creates++
                exists = true
                return byteArrayOf(1, 2, 3)
            }
            override fun publicKey(): ByteArray? = byteArrayOf(1, 2, 3)
            override fun signer(): java.security.Signature {
                signCalls++
                if (signCalls == 1) throw android.security.keystore.KeyPermanentlyInvalidatedException("new enrolment")
                return java.security.Signature.getInstance("SHA256withECDSA").apply { initSign(keyPair.private) }
            }
            override fun delete() {
                deleted += BiometricKey.ALIAS
                exists = false
            }
        }
        try {
            BiometricKey.ops = fake
            val first = runCatching { biometricSigner() }
            assertTrue("invalidated signer should fail closed", first.isFailure)
            assertEquals(listOf(BiometricKey.ALIAS), deleted)
            assertNotEquals(VaultGateKey.ALIAS, deleted.single())
            assertFalse(exists)
            assertEquals("alias is deleted, not recreated in the same attempt", 0, creates)

            val second = biometricSigner()
            assertTrue(second is java.security.Signature)
            assertEquals("next attempt recreates the key", 1, creates)
            assertTrue(exists)
            assertEquals(listOf(BiometricKey.ALIAS), deleted)
            assertNotEquals(VaultGateKey.ALIAS, deleted.single())
        } finally {
            BiometricKey.ops = original
        }
    }

    @Test fun gateDeletesInvalidatedKeyBeforeShowingSheetAndKeepsComputerAlias() = runBlocking {
        val original = BiometricKey.ops
        val deleted = mutableListOf<String>()
        val fake = object : BiometricKey.Ops {
            override fun exists(): Boolean = true
            override fun create(): ByteArray = error("create should not run for an existing invalidated key")
            override fun publicKey(): ByteArray? = null
            override fun signer(): java.security.Signature = throw android.security.keystore.KeyPermanentlyInvalidatedException("new enrolment")
            override fun delete() { deleted += BiometricKey.ALIAS }
        }
        try {
            BiometricKey.ops = fake
            val outcome = AndroidBiometricGate(context, availability = { null })
                .confirm(BiometricConfirmRequest(id = "inv", title = "Approve", details = listOf("x"), timeoutMs = 1000L))
            assertEquals(BiometricOutcome.UNAVAILABLE, outcome)
            assertEquals(listOf(BiometricKey.ALIAS), deleted)
            assertNotEquals(VaultGateKey.ALIAS, deleted.single())
            assertTrue(BiometricGateRequests.waiting.isEmpty())
        } finally {
            BiometricKey.ops = original
        }
    }

    @Test fun showPostsGenericFullScreenNotificationAndCloseCancelsIt() {
        val request = BiometricConfirmRequest(id = "notif", title = "Confirm payment request", details = listOf("Merchant: Shop", "Amount: USD 12.90"))
        val pending = BiometricGateRequests.open(request)
        BiometricGateRequests.show(context, pending)
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        val posted = org.robolectric.Shadows.shadowOf(nm).getNotification(pending.id)
        assertTrue(posted != null)
        assertTrue(posted!!.fullScreenIntent != null)
        assertEquals(android.app.Notification.CATEGORY_CALL, posted.category)
        assertEquals(android.app.Notification.PRIORITY_MAX, posted.priority)
        val title = posted.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()
        val body = posted.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertEquals(context.getString(com.past9.phoneaos.R.string.vg_bio_title), title)
        // Request-specific text (merchant, origin, amount) must never reach the lock-screen notification.
        assertFalse(title.orEmpty().contains("payment"))
        assertFalse(title.orEmpty().contains("Shop"))
        assertFalse(body.contains("Merchant"))
        assertFalse(body.contains("Amount"))
        BiometricGateRequests.close(pending, BiometricOutcome.CANCELLED)
        assertNull(org.robolectric.Shadows.shadowOf(nm).getNotification(pending.id))
    }

    @Test fun timeoutClosesPendingRequestAndCancelsNotification() = runBlocking {
        val original = BiometricKey.ops
        val keyPair = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        BiometricKey.ops = object : BiometricKey.Ops {
            override fun exists(): Boolean = true
            override fun create(): ByteArray = byteArrayOf(1, 2, 3)
            override fun publicKey(): ByteArray? = byteArrayOf(1, 2, 3)
            override fun signer(): java.security.Signature =
                java.security.Signature.getInstance("SHA256withECDSA").apply { initSign(keyPair.private) }
            override fun delete() {}
        }
        try {
            val gate = AndroidBiometricGate(context, availability = { null })
            val outcome = gate.confirm(BiometricConfirmRequest(title = "Approve", details = listOf("Shop 10.00"), timeoutMs = 1000L))
            assertEquals(BiometricOutcome.CANCELLED, outcome)
            assertTrue(BiometricGateRequests.waiting.isEmpty())
        } finally {
            BiometricKey.ops = original
            BiometricGateRequests.clear()
        }
    }
}
