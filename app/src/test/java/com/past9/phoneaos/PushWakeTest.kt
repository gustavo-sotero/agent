package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.past9.phoneaos.server.CommandPoller
import com.past9.phoneaos.server.CommandWakeWork
import com.past9.phoneaos.server.FirebaseConfig
import com.past9.phoneaos.server.PushTokenStore
import com.past9.phoneaos.server.PushWake
import com.past9.phoneaos.server.PushWakeHandler
import com.past9.phoneaos.server.ServerLink
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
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
import java.util.concurrent.TimeUnit

/** Optional FCM wake path without Firebase compiled in: data-only {type:"sync"} only triggers a command poll. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PushWakeTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        settings = SettingsStore(ApplicationProvider.getApplicationContext()); settings.resetAll()
    }
    @After fun tearDown() { server.shutdown() }

    private fun commandRow(id: String, prompt: String = "do $id"): JSONObject = JSONObject()
        .put("seq", 1).put("id", id).put("entity", "command")
        .put("payload", JSONObject().put("commandId", id).put("prompt", prompt).put("dueAt", 0)
            .put("payload", JSONObject()).put("expiresAt", 50_000L))

    private fun pull(vararg rows: JSONObject, cursor: Long = 1): MockResponse = MockResponse().setBody(
        JSONObject().put("changes", JSONArray(rows.toList())).put("cursor", cursor).toString())

    @Test fun dataOnlySyncHintWakesCommandPollOnlyAndIgnoresOtherPayload() {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val payloadCanary = "push-payload-canary-never-read"
        var wakes = 0
        val executed = mutableListOf<String>()
        val poller = CommandPoller(settings, clock = { 10_000L }, execute = { c -> executed += c.prompt; "ok" })
        val handler = PushWakeHandler({ HandoffStore(settings).signedIn }, {
            wakes++
            runBlocking { poller.pollOnce(0) }
        })
        server.enqueue(pull(commandRow("c1", "server command")))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))

        val data = mapOf("type" to "sync", "prompt" to payloadCanary, "secret" to "another-canary")
        assertTrue(handler.onDataMessage(data))
        assertEquals(1, wakes)
        assertEquals(listOf("server command"), executed)
        val first = server.takeRequest()
        assertTrue(first.path.orEmpty(), first.path.orEmpty().startsWith("/v1/sync/pull"))
        assertTrue(first.path.orEmpty().contains("entity=command"))
        assertFalse(first.path.orEmpty().contains(payloadCanary))
        val ack = server.takeRequest()
        assertTrue(ack.path.orEmpty().endsWith("/v1/commands/c1/ack"))
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).all
        assertFalse(prefs.values.any { it.toString().contains(payloadCanary) })

        // A repeated hint polls again, but the same commandId still executes once.
        server.enqueue(pull(commandRow("c1", "server command")))
        assertTrue(handler.onDataMessage(data))
        assertEquals(2, wakes)
        assertEquals(1, executed.size)
        val second = server.takeRequest()
        assertTrue(second.path.orEmpty().contains("entity=command"))
        assertNull(server.takeRequest(50, TimeUnit.MILLISECONDS))
    }

    @Test fun nonSyncTypesAndEmptyDataAreIgnored() {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        var wakes = 0
        val handler = PushWakeHandler({ HandoffStore(settings).signedIn }, { wakes++ })
        val ignored: List<Map<String, String>?> = listOf(
            null, emptyMap(), mapOf("type" to "notify"), mapOf("type" to "sync "), mapOf("type" to "SYNC"),
            mapOf("sync" to "true"), mapOf("payload" to "sync"),
        )
        ignored.forEach { assertFalse("ignored $it", handler.onDataMessage(it)) }
        assertEquals(0, wakes)
        assertFalse(PushWake.isSyncHint(null))
        assertFalse(PushWake.isSyncHint(mapOf("type" to "notify")))
        assertTrue(PushWake.isSyncHint(mapOf("type" to "sync")))
        assertNull(server.takeRequest(50, TimeUnit.MILLISECONDS))
    }

    @Test fun unconfiguredServerNoOpsWakeAndTokenRegistration() {
        var wakes = 0
        val handler = PushWakeHandler({ HandoffStore(settings).signedIn }, { wakes++ })
        assertFalse(handler.onDataMessage(mapOf("type" to "sync")))
        assertEquals(0, wakes)

        var registrarCalls = 0
        val store = PushTokenStore(settings)
        assertFalse(store.onToken("fcm-token-canary-1", configured = false, registrar = { registrarCalls++; true }))
        assertEquals(0, registrarCalls)
        assertEquals("fcm-token-canary-1", settings.extra("server_push_token"))
        assertFalse(store.pending)
        assertFalse(store.registered)
        assertNull(server.takeRequest(50, TimeUnit.MILLISECONDS))
    }

    @Test fun tokenRegistersOnServerAfterSignInAndSignOutClearsState() {
        val dev = HandoffStore(settings).device
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val link = ServerLink(settings)
        val store = PushTokenStore(settings)
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":true}"""))
        assertTrue(link.rememberPushToken("fcm-token-canary-2"))
        assertEquals("fcm-token-canary-2", store.token)
        assertFalse(store.pending)
        assertTrue(store.registered)
        val push = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/devices/self/push-token", push.path)
        assertEquals("PUT", push.method)
        assertEquals("Bearer tok", push.getHeader("Authorization"))
        val pushBody = push.body.readUtf8()
        assertTrue(pushBody.contains("\"pushToken\":\"fcm-token-canary-2\""))
        assertFalse(pushBody.contains("platform"))

        var got: String? = null
        assertTrue(store.onToken("fcm-token-canary-3", configured = true, registrar = { got = it; true }))
        assertEquals("fcm-token-canary-3", got)
        assertFalse(store.pending)
        assertTrue(store.registered)
        assertFalse(store.onToken("fcm-token-canary-4", configured = true, registrar = { error("offline") }))
        assertTrue(store.pending)
        assertFalse(store.registered)

        server.enqueue(MockResponse().setBody("""{"token":"tok2"}"""))
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":true}"""))
        link.signIn(server.url("/").toString(), "me@example.com", "pw")
        val auth = server.takeRequest()
        assertEquals("/v1/auth/login", auth.path)
        val signInPush = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/devices/self/push-token", signInPush.path)
        assertEquals("PUT", signInPush.method)
        assertFalse(store.pending)
        assertTrue(store.registered)

        HandoffStore(settings).signOut()
        assertFalse(store.pending)
        assertFalse(store.registered)
        assertNull(store.token)
    }

    @Test fun fallbackPeriodicPollStartsOnlyWhileSignedInWithoutFirebaseAndCancelsOnSignOut() {
        runCatching { WorkManager.initialize(ctx, Configuration.Builder().build()) }
        FirebaseConfig.testOverride = false
        val manager = WorkManager.getInstance(ctx)
        fun enqueued(): Boolean = manager.getWorkInfosForUniqueWork(CommandWakeWork.FALLBACK).get()
            .any { it.state == WorkInfo.State.ENQUEUED }
        try {
            CommandWakeWork.cancelFallback(ctx)
            // Signed out: no periodic fallback.
            PushWakeHandler.ensureFallback(ctx)
            assertFalse(enqueued())
            // Signed in without Firebase configuration: one 15-minute periodic poll is scheduled.
            HandoffStore(settings).save("https://example.test", "me@example.com", "tok")
            PushWakeHandler.ensureFallback(ctx)
            assertTrue("fallback must be scheduled while signed in without FCM", enqueued())
            // Configured Firebase reverts to push wake and cancels the fallback.
            FirebaseConfig.testOverride = true
            CommandWakeWork.ensureFallback(ctx)
            assertFalse("fallback must stop when FCM is configured", enqueued())
            FirebaseConfig.testOverride = false
            CommandWakeWork.ensureFallback(ctx)
            assertTrue(enqueued())
            // Sign-out cancels the fallback.
            HandoffStore(settings).signOut()
            CommandWakeWork.ensureFallback(ctx)
            assertFalse("fallback must be cancelled on sign-out", enqueued())
        } finally {
            FirebaseConfig.testOverride = null
            CommandWakeWork.cancelFallback(ctx)
        }
    }
}
