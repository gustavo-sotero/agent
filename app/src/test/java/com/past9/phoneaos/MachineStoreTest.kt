package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.machines.Machine
import com.past9.phoneaos.machines.MachineAuth
import com.past9.phoneaos.machines.MachineCommitResult
import com.past9.phoneaos.machines.MachineDraft
import com.past9.phoneaos.machines.MachineFailure
import com.past9.phoneaos.machines.MachineStore
import com.past9.phoneaos.machines.MachineTestAttempt
import com.past9.phoneaos.machines.MachineTestResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Machine commits: tested first, crash-consistent, and never overwriting a newer row or a working secret. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MachineStoreTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private fun settings() = SettingsStore(ctx)
    private fun store() = MachineStore(settings())

    @Before fun clean() {
        settings().setExtra("machines", null)
        listOf("pw", "key", "pass", "pub").forEach { settings().setSecret("machine_${it}_m1", null) }
    }

    private fun success(about: String = "Linux 6.9", key: String = "SHA256:new") =
        MachineTestResult.Success(about, key, System.currentTimeMillis(), 120)

    private fun draft(auth: MachineAuth, password: String? = null, key: String? = null, pass: String? = null, pub: String? = null) =
        MachineDraft("m1", "Box", "host.example.com", 22, "deploy", auth, hostKey = "SHA256:old", about = "Linux 6.8",
            password = password, privateKey = key, passphrase = pass, publicKey = pub)

    @Test fun failedTestPreservesPriorMachineAndSecret() = runTest {
        val s = store()
        s.save(Machine("m1", "Box", "host.example.com", 22, "deploy"))
        s.setCredentials("m1", "old-pass", null, null)
        val before = s.get("m1")
        val attempt = MachineTestAttempt(draft(MachineAuth.PASSWORD, password = "new-pass"), MachineTestResult.Failure(MachineFailure.AUTH, 1L, 5L), before)
        assertEquals(MachineCommitResult.Failed(MachineFailure.STORAGE), s.commit(attempt))
        assertEquals(before, s.get("m1"))
        assertEquals("old-pass", s.credentials("m1")?.password)
    }

    @Test fun successfulTestCanCommitAndPinsObservedHostKey() = runTest {
        val s = store()
        val attempt = MachineTestAttempt(draft(MachineAuth.PASSWORD, password = "pw"), success(key = "SHA256:seen"), null)
        val result = s.commit(attempt)
        assertTrue(result is MachineCommitResult.Saved)
        val saved = s.get("m1")
        assertNotNull(saved)
        assertEquals("SHA256:seen", saved?.hostKey)
        assertEquals(1, saved?.credVersion)
        assertNotNull(saved?.credPtr)
        assertEquals("pw", s.credentials("m1")?.password)
    }

    @Test fun passwordToKeyClearsOldPassword() = runTest {
        val s = store()
        s.save(Machine("m1", "Box", "host.example.com", 22, "deploy"))
        s.setCredentials("m1", "old-pass", null, null)
        val before = s.get("m1")
        assertTrue(s.commit(MachineTestAttempt(draft(MachineAuth.KEY, key = "KEYDATA", pass = "phrase"), success(), before)) is MachineCommitResult.Saved)
        val creds = s.credentials("m1")
        assertNull("the inactive password is cleared by the commit", creds?.password)
        assertEquals("KEYDATA", creds?.privateKey)
        assertEquals("phrase", creds?.passphrase)
        assertNull("the stale legacy password is cleared after the pointer publish", s.password("m1"))
    }

    @Test fun keyToPasswordClearsOldKey() = runTest {
        val s = store()
        s.save(Machine("m1", "Box", "host.example.com", 22, "deploy", MachineAuth.KEY))
        s.setCredentials("m1", null, "OLDKEY", "old-pass")
        val before = s.get("m1")
        assertTrue(s.commit(MachineTestAttempt(draft(MachineAuth.PASSWORD, password = "pw", pub = null), success(), before)) is MachineCommitResult.Saved)
        val creds = s.credentials("m1")
        assertEquals("pw", creds?.password)
        assertNull(creds?.privateKey)
        assertNull(creds?.passphrase)
        assertNull(s.privateKey("m1"))
        assertNull(s.passphrase("m1"))
    }

    @Test fun newKeyIsNotPersistedBeforeSuccessfulTest() = runTest {
        val s = store()
        s.save(Machine("m1", "Box", "host.example.com", 22, "deploy", MachineAuth.NEW_KEY))
        assertNull(s.publicKey("m1"))
        assertNull(s.credentials("m1")?.privateKey)
        val before = s.get("m1")
        s.commit(MachineTestAttempt(draft(MachineAuth.NEW_KEY, key = "NEWPRIVATE", pub = "ssh-ed25519 AAAA"), success(), before))
        assertEquals("ssh-ed25519 AAAA", s.publicKey("m1"))
        assertEquals("NEWPRIVATE", s.credentials("m1")?.privateKey)
    }

    @Test fun legacyMachineWithoutPointerStillReadsLegacyCredentials() {
        val s = store()
        s.save(Machine("m1", "Box", "host.example.com", 22, "deploy"))
        s.setCredentials("m1", "legacy-pass", null, null)
        assertNull(s.get("m1")?.credPtr)
        assertEquals("legacy-pass", s.credentials("m1")?.password)
    }

    @Test fun pointerWithCorruptBlobFailsClosed() = runTest {
        val s = store()
        s.save(Machine("m1", "Box", "host.example.com", 22, "deploy"))
        val before = s.get("m1")
        s.commit(MachineTestAttempt(draft(MachineAuth.PASSWORD, password = "pw"), success(), before))
        val ptr = s.get("m1")?.credPtr
        assertNotNull(ptr)
        // A missing blob must not fall back to stale legacy secrets.
        settings().setSecret("machine_pw_m1", "stale")
        settings().setSecret("machine_creds_v1_$ptr", null)
        assertNull(s.credentials("m1"))
    }

    @Test fun concurrentMachineChangeRejectsCommit() = runTest {
        val s = store()
        s.save(Machine("m1", "Box", "host.example.com", 22, "deploy"))
        val before = s.get("m1")
        s.update("m1") { it.copy(about = "changed elsewhere") }
        val result = s.commit(MachineTestAttempt(draft(MachineAuth.PASSWORD, password = "pw"), success(), before))
        assertEquals(MachineCommitResult.Failed(MachineFailure.CONFLICT), result)
        assertEquals("changed elsewhere", s.get("m1")?.about)
        assertNull(s.get("m1")?.credPtr)
    }

    @Test fun removingAMachineRemovesItsPointerBlob() = runTest {
        val s = store()
        s.save(Machine("m1", "Box", "host.example.com", 22, "deploy"))
        val before = s.get("m1")
        s.commit(MachineTestAttempt(draft(MachineAuth.PASSWORD, password = "pw"), success(), before))
        val ptr = s.get("m1")?.credPtr
        s.remove("m1")
        assertNull(s.get("m1"))
        assertNull(settings().secret("machine_creds_v1_$ptr"))
    }
}
