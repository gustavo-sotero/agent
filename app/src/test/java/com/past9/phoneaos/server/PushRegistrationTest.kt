package com.past9.phoneaos.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PushRegistrationTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        FirebaseConfig.testOverride = null
        FirebaseConfig.testInitialize = null
        server = MockWebServer(); server.start()
        settings = SettingsStore(ctx); settings.resetAll()
    }

    @After fun tearDown() {
        FirebaseConfig.testOverride = null
        FirebaseConfig.testInitialize = null
        server.shutdown()
    }

    private fun signedIn(device: String? = null) {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        if (device != null) settings.setExtra("sync_device", device)
    }

    @Test fun disabledFirebaseNeverRegistersAndClearsMarker() {
        signedIn()
        FirebaseConfig.testOverride = false
        settings.setExtra(PushRegistration.KEY_SENT, "old-canary")
        assertFalse(PushRegistration.register(ctx, "fcm-token-canary", ServerLink(settings)))
        assertNull(PushRegistration.lastSent(ctx))
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test fun registerOnlyWhenChangedAndSignedInThenClearsOnSignOut() {
        FirebaseConfig.testOverride = true
        val link = ServerLink(settings)
        // Signed out: the token is still persisted (never dropped), no HTTP, marker cleared.
        settings.setExtra(PushRegistration.KEY_SENT, "stale")
        assertFalse(PushRegistration.register(ctx, "fcm-token-canary", link))
        assertNull(PushRegistration.lastSent(ctx))
        assertEquals("fcm-token-canary", PushTokenStore(settings).token)
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))

        signedIn()
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":true}"""))
        assertTrue(PushRegistration.register(ctx, "fcm-token-canary", ServerLink(settings)))
        assertEquals("fcm-token-canary", PushRegistration.lastSent(ctx))
        val first = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/devices/self/push-token", first.path)
        assertEquals("PUT", first.method)
        assertEquals("Bearer tok", first.getHeader("Authorization"))
        val body = first.body.readUtf8()
        assertTrue(body, body.contains("\"pushToken\":\"fcm-token-canary\""))
        assertFalse(body.contains("platform"))

        // Unchanged token while already registered -> no second request.
        assertTrue(PushRegistration.register(ctx, "fcm-token-canary", ServerLink(settings)))
        assertNull(server.takeRequest(150, TimeUnit.MILLISECONDS))

        // Token rotation -> one request with the new token only.
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":true}"""))
        assertTrue(PushRegistration.register(ctx, "fcm-token-rotated", ServerLink(settings)))
        assertEquals("fcm-token-rotated", PushRegistration.lastSent(ctx))
        val second = server.takeRequest(1, TimeUnit.SECONDS)!!
        val secondBody = second.body.readUtf8()
        assertTrue(secondBody.contains("\"pushToken\":\"fcm-token-rotated\""))
        assertFalse(secondBody.contains("fcm-token-canary"))

        // Offline failure leaves token pending, retry next foreground sends again.
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"unavailable","message":"later"}}"""))
        assertFalse(PushRegistration.register(ctx, "fcm-token-offline", ServerLink(settings)))
        assertEquals("fcm-token-rotated", PushRegistration.lastSent(ctx))
        assertTrue(PushTokenStore(settings).pending)
        server.takeRequest(1, TimeUnit.SECONDS)
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":false}"""))
        assertTrue(PushRegistration.register(ctx, null, ServerLink(settings)))
        assertEquals("fcm-token-offline", PushRegistration.lastSent(ctx))
        assertTrue(PushTokenStore(settings).registered)
        server.takeRequest(1, TimeUnit.SECONDS)

        // Sign out clears the server push token first, then local push state and marker.
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":false}"""))
        ServerLink(settings).signOut(ctx)
        val clear = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/devices/self/push-token", clear.path)
        assertEquals("PUT", clear.method)
        assertEquals("Bearer tok", clear.getHeader("Authorization"))
        assertTrue(clear.body.readUtf8().contains("\"pushToken\":null"))
        assertFalse(HandoffStore(settings).signedIn)
        assertNull(PushRegistration.lastSent(ctx))
        assertNull(PushTokenStore(settings).token)
        assertFalse(PushTokenStore(settings).registered)
        assertFalse(CommandWakeWork.shouldRunFallback(ctx))
    }

    @Test fun refreshPersistsFetchedTokenBeforeSignInAndRegistersAfterSignIn() {
        FirebaseConfig.testOverride = true
        val link = ServerLink(settings)
        // Fetched while signed out: stored locally before the sign-in check, no HTTP.
        assertFalse(runBlocking { PushRegistration.refresh(ctx, link, fetchToken = { "fcm-initial-canary" }) })
        assertEquals("fcm-initial-canary", PushTokenStore(settings).token)
        assertNull(PushRegistration.lastSent(ctx))
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))

        // Sign-in exists now and the fetch fails: the stored token is retried and registered.
        signedIn()
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":true}"""))
        assertTrue(runBlocking { PushRegistration.refresh(ctx, ServerLink(settings), fetchToken = { error("offline fetch") }) })
        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/devices/self/push-token", req.path)
        assertTrue(req.body.readUtf8().contains("\"pushToken\":\"fcm-initial-canary\""))
        assertEquals("fcm-initial-canary", PushRegistration.lastSent(ctx))
        assertTrue(PushTokenStore(settings).registered)
    }

    @Test fun refreshFetchesInitialTokenOnIoAndRegistersWhenSignedIn() {
        FirebaseConfig.testOverride = true
        signedIn()
        var fetchCalls = 0
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":true}"""))
        val ok = runBlocking {
            PushRegistration.refresh(ctx, ServerLink(settings), fetchToken = { fetchCalls++; "fcm-fetched-canary" })
        }
        assertTrue(ok)
        assertEquals(1, fetchCalls)
        assertEquals("fcm-fetched-canary", PushTokenStore(settings).token)
        assertEquals("fcm-fetched-canary", PushRegistration.lastSent(ctx))
        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/devices/self/push-token", req.path)
        assertTrue(req.body.readUtf8().contains("\"pushToken\":\"fcm-fetched-canary\""))
    }

    @Test fun tokenWhileSignedOutIsRegisteredByRetryOnNextForeground() {
        FirebaseConfig.testOverride = true
        assertFalse(PushRegistration.register(ctx, "fcm-token-signed-out", ServerLink(settings)))
        assertEquals("fcm-token-signed-out", PushTokenStore(settings).token)
        assertFalse(PushTokenStore(settings).registered)
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))

        signedIn()
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":true}"""))
        assertTrue(PushRegistration.register(ctx, null, ServerLink(settings)))
        assertEquals("fcm-token-signed-out", PushRegistration.lastSent(ctx))
        assertTrue(PushTokenStore(settings).registered)
        assertEquals("/v1/devices/self/push-token", server.takeRequest(1, TimeUnit.SECONDS)!!.path)
    }

    @Test fun pushWakeOnTokenPersistsImmediatelyAndRegistersOffMain() {
        FirebaseConfig.testOverride = true
        signedIn()
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":true}"""))
        PushWake.onToken(ctx, "fcm-token-on-token")
        assertEquals("fcm-token-on-token", PushTokenStore(settings).token)
        val req = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/v1/devices/self/push-token", req.path)
        assertTrue(req.body.readUtf8().contains("\"pushToken\":\"fcm-token-on-token\""))
        val deadline = System.currentTimeMillis() + 2_000
        while (PushRegistration.lastSent(ctx) == null && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals("fcm-token-on-token", PushRegistration.lastSent(ctx))
        assertTrue(PushTokenStore(settings).registered)
    }

    @Test fun firebaseInitFailureDisablesConfiguredAndKeepsFallbackDecisionOn() {
        FirebaseConfig.testOverride = true
        FirebaseConfig.testInitialize = { error("forced init failure") }
        signedIn()
        assertFalse(FirebaseConfig.initialize(ctx))
        assertFalse(FirebaseConfig.initialized)
        assertFalse(FirebaseConfig.configured)
        assertTrue("fallback poll must stay enabled after init failure", CommandWakeWork.shouldRunFallback(ctx))

        var fetchCalls = 0
        assertFalse(runBlocking { PushRegistration.refresh(ctx, ServerLink(settings), fetchToken = { fetchCalls++; "never" }) })
        assertEquals("failed Firebase must not fetch or register", 0, fetchCalls)
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))

        // A successful init disables the fallback (Firebase is usable).
        FirebaseConfig.testOverride = true
        FirebaseConfig.testInitialize = { true }
        assertTrue(FirebaseConfig.initialize(ctx))
        assertTrue(FirebaseConfig.initialized)
        assertTrue(FirebaseConfig.configured)
        assertFalse(CommandWakeWork.shouldRunFallback(ctx))
    }

    @Test fun signOutStillClearsLocalStateWhenServerClearFails() {
        FirebaseConfig.testOverride = true
        signedIn()
        PushTokenStore(settings).remember("fcm-token-offline-clear")
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"unavailable","message":"later"}}"""))
        ServerLink(settings).signOut(ctx)
        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/devices/self/push-token", req.path)
        assertTrue(req.body.readUtf8().contains("\"pushToken\":null"))
        assertFalse(HandoffStore(settings).signedIn)
        assertNull(PushTokenStore(settings).token)
        assertNull(PushRegistration.lastSent(ctx))
    }

    @Test fun selfRevokeSignsOutAndClearsLocalState() {
        FirebaseConfig.testOverride = true
        signedIn(device = "dev-self")
        PushTokenStore(settings).remember("fcm-token-revoked")
        server.enqueue(MockResponse().setBody("""{"ok":true,"revoked":true}"""))
        ServerLink(settings).revokeDevice("dev-self", ctx)
        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/devices/revoke", req.path)
        assertTrue(req.body.readUtf8().contains("\"deviceId\":\"dev-self\""))
        assertFalse(HandoffStore(settings).signedIn)
        assertNull(PushTokenStore(settings).token)
        assertFalse(PushTokenStore(settings).registered)
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test fun revokingAnotherDeviceKeepsSelfSignedIn() {
        FirebaseConfig.testOverride = true
        signedIn(device = "dev-self")
        PushTokenStore(settings).remember("fcm-token-keep")
        server.enqueue(MockResponse().setBody("""{"ok":true,"revoked":true}"""))
        ServerLink(settings).revokeDevice("dev-other", ctx)
        server.takeRequest(1, TimeUnit.SECONDS)
        assertTrue(HandoffStore(settings).signedIn)
        assertEquals("fcm-token-keep", PushTokenStore(settings).token)
    }

    @Test fun testOverrideRestoresBuildConfigConfigured() {
        FirebaseConfig.testOverride = null
        // Default repo build has no firebaseApplicationId/projectId/gcmSenderId/apiKey properties.
        assertFalse(FirebaseConfig.configured)
    }
}
