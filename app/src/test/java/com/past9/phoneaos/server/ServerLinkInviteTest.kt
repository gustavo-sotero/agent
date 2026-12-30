package com.past9.phoneaos.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerLinkInviteTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        FirebaseConfig.testOverride = null
        server = MockWebServer().also { it.start() }
        settings = SettingsStore(ctx).apply { resetAll() }
        ServerLink.cache(ctx).clear()
    }

    @After fun tearDown() {
        FirebaseConfig.testOverride = null
        server.shutdown()
        settings.resetAll()
        PushProviderHolder.reset()
        ServerLink.cache(ctx).clear()
    }

    private fun base() = server.url("/").toString().trimEnd('/')

    private fun signedIn(device: String? = null) {
        HandoffStore(settings).save(base(), "owner@example.test", "tok-owner")
        if (device != null) settings.setExtra("sync_device", device)
    }

    @Test fun createInviteRequiresLinkAndReturnsSingleUseTokenOnce() {
        val link = ServerLink(settings)
        val unconfigured = link.createInvite()
        assertTrue(unconfigured.isFailure)
        assertEquals("server_not_configured", (unconfigured.exceptionOrNull() as ServerException).code)
        assertEquals(0, server.requestCount)

        signedIn()
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"token":"invite-canary-1","invite":{"id":"inv-1","expiresAt":"2026-12-29T12:10:00Z"}}"""))
        val result = ServerLink(settings).createInvite()
        assertTrue(result.isSuccess)
        assertEquals("invite-canary-1", result.getOrThrow())
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/auth/invite", req.path)
        assertEquals("Bearer tok-owner", req.getHeader("Authorization"))
        assertEquals("invite-canary-1", ServerLink(settings).inviteCode("  invite-canary-1  "))
        assertEquals(null, ServerLink(settings).inviteCode("   "))

        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"forbidden","message":"not allowed"}}"""))
        val denied = ServerLink(settings).createInvite()
        assertTrue(denied.isFailure)
        assertTrue(denied.exceptionOrNull()!!.message!!.contains("not allowed"))
        server.takeRequest()

        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"invite":{"id":"inv-2"}}"""))
        val missing = ServerLink(settings).createInvite()
        assertTrue(missing.isFailure)
        assertEquals("invalid_response", (missing.exceptionOrNull() as ServerException).code)
    }

    @Test fun registerAndCreateSignInSendInviteTokenAndDeviceName() {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"token":"tok-new","deviceId":"dev-1"}"""))
        val token = ServerLink(settings).register(base(), "new@example.test", "correct-horse-1", "invite-canary-2", "Pixel 9")
        assertEquals("tok-new", token)
        assertTrue(ServerLink(settings).configured)
        assertEquals("new@example.test", ServerLink(settings).email)
        val registerReq = server.takeRequest()
        assertEquals("/v1/auth/register", registerReq.path)
        val registerBody = JSONObject(registerReq.body.readUtf8())
        assertEquals("new@example.test", registerBody.getString("email"))
        assertEquals("correct-horse-1", registerBody.getString("password"))
        assertEquals("invite-canary-2", registerBody.getString("inviteToken"))
        assertEquals("Pixel 9", registerBody.getString("deviceName"))

        ServerLink(settings).signOut()
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"token":"tok-new-2"}"""))
        ServerLink(settings).signIn(base(), "new@example.test", "correct-horse-1", create = true, inviteToken = "invite-3", deviceName = "Tablet")
        val signInCreate = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("invite-3", signInCreate.getString("inviteToken"))
        assertEquals("Tablet", signInCreate.getString("deviceName"))

        ServerLink(settings).signOut()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"token":"tok-login"}"""))
        ServerLink(settings).signIn(base(), "new@example.test", "correct-horse-1", create = false, inviteToken = "must-not-be-sent")
        val loginReq = server.takeRequest()
        assertEquals("/v1/auth/login", loginReq.path)
        val loginBody = JSONObject(loginReq.body.readUtf8())
        assertFalse("login must not send inviteToken", loginBody.has("inviteToken"))
        assertFalse(loginBody.has("deviceName"))
    }

    @Test fun signInStoresServerIssuedDeviceIdAndUnauthorizedAsksForRepair() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"token":"tok-login","deviceId":"srv-dev-7"}"""))
        ServerLink(settings).signIn(base(), "owner@example.test", "correct-horse-1")
        assertEquals("srv-dev-7", ServerLink(settings).deviceId)
        assertFalse(ServerLink(settings).repairRequired)

        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":"unauthorized","message":"revoked"}}"""))
        val out = runBlocking { com.past9.phoneaos.tools.ServerRoute(ServerLink(settings)).call("GET", "/status") }
        assertTrue(out.contains("unauthorized"))
        val after = ServerLink(settings)
        assertFalse(after.configured)
        assertTrue(after.repairRequired)
        assertNull(after.deviceId.takeIf { it == "srv-dev-7" })

        // A fresh sign-in clears the repair flag and stores the new server device id.
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"token":"tok-new","deviceId":"srv-dev-8"}"""))
        ServerLink(settings).signIn(base(), "owner@example.test", "correct-horse-1")
        assertEquals("srv-dev-8", ServerLink(settings).deviceId)
        assertFalse(ServerLink(settings).repairRequired)
    }

    @Test fun noArgSignOutClearsCachePushTokenAndCancelsFallback() {
        runCatching { WorkManager.initialize(ctx, Configuration.Builder().build()) }
        FirebaseConfig.testOverride = false
        signedIn()
        val link = ServerLink(settings)
        link.cache.put("status", JSONObject().put("status", "ok"), 60_000L)
        PushTokenStore(settings).remember("fcm-token-local")
        PushWakeHandler.ensureFallback(ctx)
        val manager = WorkManager.getInstance(ctx)
        fun fallbackEnqueued() = manager.getWorkInfosForUniqueWork(CommandWakeWork.FALLBACK).get().any { it.state == WorkInfo.State.ENQUEUED }
        assertTrue(fallbackEnqueued())

        link.signOut()
        assertFalse(ServerLink(settings).configured)
        assertNull(PushTokenStore(settings).token)
        assertNull(link.cache.get("status"))
        assertFalse(File(ctx.filesDir, ServerLink.CACHE_FILE).exists())
        assertFalse("signOut() cancels the periodic fallback", fallbackEnqueued())
        assertFalse(CommandWakeWork.shouldRunFallback(ctx))
    }

    @Test fun revokeSelfDeviceClearsLocalPushTokenAndCache() {
        runCatching { WorkManager.initialize(ctx, Configuration.Builder().build()) }
        FirebaseConfig.testOverride = false
        signedIn(device = "dev-self")
        val link = ServerLink(settings)
        link.cache.put("meetings", JSONObject().put("meetings", 1), 60_000L)
        PushTokenStore(settings).remember("fcm-token-revoked")
        server.enqueue(MockResponse().setBody("""{"ok":true,"revoked":true}"""))
        link.revokeDevice("dev-self", ctx)
        val req = server.takeRequest()
        assertEquals("/v1/devices/revoke", req.path)
        assertTrue(req.body.readUtf8().contains("\"deviceId\":\"dev-self\""))
        assertFalse(ServerLink(settings).configured)
        assertNull(PushTokenStore(settings).token)
        assertFalse(PushTokenStore(settings).registered)
        assertNull(link.cache.get("meetings"))
        assertFalse(File(ctx.filesDir, ServerLink.CACHE_FILE).exists())
    }
}
