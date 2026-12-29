package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.handoff.Handoffs
import com.past9.phoneaos.server.PushCoordinator
import com.past9.phoneaos.server.PushPayload
import com.past9.phoneaos.server.PushProvider
import com.past9.phoneaos.server.PushSync
import com.past9.phoneaos.server.ServerClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FcmOptionalTest {
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer

    private class FakeProvider(var current: String?) : PushProvider {
        var deleted = 0
        override suspend fun token(): String? = current
        override fun deleteToken() { deleted++; current = null }
    }

    @Before fun setUp() {
        settings = SettingsStore(ApplicationProvider.getApplicationContext()); settings.resetAll()
        server = MockWebServer(); server.start()
        server.enqueue(MockResponse().setBody("""{"ok":true,"device":{"id":"d1"}}"""))
    }

    @After fun tearDown() { server.shutdown() }

    private fun signedIn() {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "auth-token")
    }

    @Test fun defaultBuildHasNoFirebasePushAndRefreshIsNoOp() = runBlocking {
        signedIn()
        assertFalse(PushSync.isConfigured())
        assertFalse(PushSync.refresh(ApplicationProvider.getApplicationContext()))
        assertNull(settings.extra(PushCoordinator.HASH_KEY))
        assertEquals(0, server.requestCount)
    }

    @Test fun signedOutDeviceNeverRegisters() = runBlocking {
        val provider = FakeProvider("push-token")
        var calls = 0
        val coordinator = PushCoordinator(settings, provider, register = { _, _, _, _ -> calls++ })
        assertFalse(coordinator.refresh())
        assertNull(settings.extra(PushCoordinator.HASH_KEY))
        assertEquals(0, calls)
    }

    @Test fun registrationUsesPatchDevicesMeAndStoresOnlyHash() = runBlocking {
        signedIn()
        val provider = FakeProvider("fcm-secret-token")
        val coordinator = PushCoordinator(settings, provider)
        assertTrue(coordinator.refresh())
        val req = server.takeRequest()
        assertEquals("PATCH", req.method)
        assertEquals("/v1/devices/me", req.path)
        assertEquals("Bearer auth-token", req.getHeader("Authorization"))
        val body = org.json.JSONObject(req.body.readUtf8())
        assertEquals("fcm-secret-token", body.getString("pushToken"))
        assertEquals("android", body.getString("platform"))
        val stored = settings.extra(PushCoordinator.HASH_KEY)
        assertTrue(!stored.isNullOrBlank())
        assertNotEquals("fcm-secret-token", stored)
        assertFalse(stored!!.contains("fcm-secret-token"))
    }

    @Test fun unchangedTokenSkipsAndRotationRegistersAgain() = runBlocking {
        signedIn()
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        val provider = FakeProvider("token-a")
        var calls = 0
        val coordinator = PushCoordinator(settings, provider, register = { _, _, push, _ -> calls++; if (push == "token-a") Unit else Unit })
        assertTrue(coordinator.refresh())
        assertFalse(coordinator.refresh())
        assertEquals(1, calls)
        provider.current = "token-b"
        assertTrue(coordinator.refresh())
        assertEquals(2, calls)
    }

    @Test fun failedRegistrationDoesNotMarkTokenAndCanRetry() = runBlocking {
        signedIn()
        val provider = FakeProvider("push-1")
        var fail = true
        var calls = 0
        val coordinator = PushCoordinator(settings, provider, register = { _, _, _, _ ->
            if (fail) error("offline")
            calls++
        })
        runCatching { coordinator.refresh() }
        assertNull(settings.extra(PushCoordinator.HASH_KEY))
        fail = false
        assertTrue(coordinator.refresh())
        assertEquals(1, calls)
    }

    @Test fun onlyDataOnlySyncHintWakesAndItNeverCarriesContent() {
        signedIn()
        var wakes = 0
        val coordinator = PushCoordinator(settings, null, wake = { wakes++ })
        assertFalse(PushPayload.isSyncHint(mapOf("type" to "notification")))
        assertFalse(PushPayload.isSyncHint(emptyMap()))
        assertFalse(coordinator.handleMessage(mapOf("type" to "notification", "result" to "secret")))
        assertFalse(coordinator.handleMessage(mapOf("payload" to "secret")))
        assertEquals(0, wakes)
        assertTrue(PushPayload.isSyncHint(mapOf("type" to "sync")))
        assertTrue(coordinator.handleMessage(mapOf("type" to "sync")))
        assertEquals(1, wakes)
        // Extra keys, if any attacker/provider adds them, are ignored; the app still only wakes the normal pull.
        assertTrue(coordinator.handleMessage(mapOf("type" to "sync", "result" to "secret")))
        assertEquals(2, wakes)
    }

    @Test fun signedOutSyncHintDoesNotWake() {
        var wakes = 0
        val coordinator = PushCoordinator(settings, null, wake = { wakes++ })
        assertFalse(coordinator.handleMessage(mapOf("type" to "sync")))
        assertEquals(0, wakes)
    }

    @Test fun forgetClearsMarkerAndDeletesProviderToken() {
        val provider = FakeProvider("push-1")
        val coordinator = PushCoordinator(settings, provider, register = { _, _, _, _ -> })
        runBlocking { coordinator.refresh() } // signed out => no hash; seed one manually below
        settings.setExtra(PushCoordinator.HASH_KEY, "abc")
        coordinator.forget()
        assertNull(settings.extra(PushCoordinator.HASH_KEY))
        assertEquals(1, provider.deleted)
        assertNull(provider.current)
        // PushSync.forget is a safe no-op with FCM disabled and still clears any stale hash.
        settings.setExtra(PushCoordinator.HASH_KEY, "stale")
        PushSync.forget(ApplicationProvider.getApplicationContext())
        assertNull(settings.extra(PushCoordinator.HASH_KEY))
    }

    @Test fun serverClientRegisterPushTokenSendsPatch() = runBlocking {
        signedIn()
        val out = ServerClient().registerPushToken(server.url("/").toString(), "tok", "fcm-x", "android")
        assertTrue(out.optBoolean("ok")) // fake body from setUp
        val req = server.takeRequest()
        assertEquals("PATCH", req.method)
        assertEquals("/v1/devices/me", req.path)
        assertEquals("Bearer tok", req.getHeader("Authorization"))
    }
}
