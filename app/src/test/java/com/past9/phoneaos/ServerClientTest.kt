package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.server.ServerCache
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerException
import com.past9.phoneaos.server.ServerLink
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class ServerClientTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        settings = SettingsStore(ApplicationProvider.getApplicationContext()); settings.resetAll()
    }
    @After fun tearDown() { server.shutdown() }

    @Test fun linkReusesHandoffCredentialsAndNoServerMeansDisabled() {
        val link = ServerLink(settings)
        assertFalse(link.configured)
        server.enqueue(MockResponse().setBody("""{"token":"tok-canary"}"""))
        link.signIn(server.url("/").toString(), "me@example.com", "pw", create = true)
        assertTrue(link.configured)
        assertEquals("tok-canary", settings.secret("sync_token"))
        assertEquals("me@example.com", settings.extra("sync_email"))
        val req = server.takeRequest()
        assertEquals("/v1/auth/register", req.path)
        link.signOut()
        assertFalse(link.configured)
        assertNull(settings.secret("sync_token"))
    }

    @Test fun clientMapsErrorEnvelopeAndRetryAfter() {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "30").setBody("""{"error":{"code":"rate_limited","message":"Too many"}}"""))
        val e = runCatching { ServerClient().devices(server.url("/").toString(), "tok") }.exceptionOrNull() as ServerException
        assertEquals("rate_limited", e.code); assertEquals(30, e.retryAfterSec); assertEquals("Too many", e.message)
        val req = server.takeRequest(); assertEquals("Bearer tok", req.getHeader("Authorization"))
        assertTrue(runCatching { ServerClient().devices("http://example.com", "t") }.exceptionOrNull() is ServerException)
    }

    @Test fun clientUsesRoutesAndOptimisticPolicyVersion() {
        server.enqueue(MockResponse().setBody("""{"devices":[{"id":"d1","name":"Phone","platform":"android","lastSeen":5,"revoked":false}]}"""))
        val d = ServerClient().devices(server.url("/").toString(), "tok")
        assertEquals("d1", d.single().id)
        server.takeRequest()
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":{"code":"conflict","message":"stale"}}"""))
        val e = runCatching { ServerClient().putPolicy(server.url("/").toString(), "tok", 2, JSONArray(), ifMatch = 1) }.exceptionOrNull() as ServerException
        assertEquals("conflict", e.code)
        val req = server.takeRequest(); assertTrue(req.path.orEmpty(), req.path.orEmpty().endsWith("/v1/policies")); assertEquals("PUT", req.method); assertEquals("1", req.getHeader("If-Match"))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        ServerClient().ackCommand(server.url("/").toString(), "tok", "c1", "done", "ok", 123)
        val ack = server.takeRequest(); assertTrue(ack.path.orEmpty(), ack.path.orEmpty().endsWith("/v1/commands/c1/ack"))
        server.enqueue(MockResponse().setBody("""{"changes":[{"seq":1,"payload":{"jobId":"j"}}],"cursor":1}"""))
        val pull = ServerClient().pull(server.url("/").toString(), "tok", 0, "handoff", 0)
        assertEquals(1, pull.getLong("cursor"))
    }

    @Test fun updatePushTokenUsesSelfRouteAndMapsErrors() {
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":true}"""))
        val base = server.url("/").toString()
        val res = ServerClient().updatePushToken(base, "tok", "fcm-token-canary")
        assertTrue(res.getBoolean("ok")); assertTrue(res.getBoolean("hasToken"))
        val req = server.takeRequest()
        assertEquals("/v1/devices/self/push-token", req.path)
        assertEquals("PUT", req.method)
        assertEquals("Bearer tok", req.getHeader("Authorization"))
        val body = req.body.readUtf8()
        assertTrue(body, body.contains("\"pushToken\":\"fcm-token-canary\""))
        assertFalse(body.contains("platform"))

        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":false}"""))
        val cleared = ServerClient().updatePushToken(base, "tok", null)
        assertFalse(cleared.getBoolean("hasToken"))
        val clearReq = server.takeRequest()
        assertEquals("/v1/devices/self/push-token", clearReq.path)
        assertTrue(clearReq.body.readUtf8().contains("\"pushToken\":null"))

        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"code":"invalid_push_token","message":"bad token"}}"""))
        val e = runCatching { ServerClient().updatePushToken(base, "tok", "bad token") }.exceptionOrNull() as ServerException
        assertEquals("invalid_push_token", e.code)
        assertEquals("bad token", e.message)
    }

    @Test fun cacheExpiresAndClearsWithoutSecrets() {
        var now = 1000L
        val f = File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, "srv-cache-test.json").also { it.delete() }
        val cache = ServerCache(f) { now }
        cache.put("k", JSONObject().put("x", 1), ttlMs = 100)
        assertEquals(1, cache.get("k")!!.getInt("x"))
        assertFalse(f.readText().contains("token"))
        now += 101
        assertNull(cache.get("k"))
        cache.put("k", JSONObject(), ttlMs = 1000); cache.clear(); assertNull(cache.get("k"))
    }
}
