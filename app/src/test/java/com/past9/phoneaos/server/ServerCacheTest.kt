package com.past9.phoneaos.server

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerCacheTest {
    private var now = 100_000L
    private lateinit var dir: File
    private lateinit var file: File
    private lateinit var cache: ServerCache
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore

    @Before fun setUp() {
        dir = Files.createTempDirectory("server-cache-test").toFile()
        file = File(dir, "cache.json")
        cache = ServerCache(file) { now }
        server = MockWebServer().also { it.start() }
        settings = SettingsStore(ApplicationProvider.getApplicationContext()).apply { resetAll() }
        File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, ServerLink.CACHE_FILE).delete()
    }

    @After fun tearDown() {
        server.shutdown()
        dir.deleteRecursively()
        settings.resetAll()
    }

    @Test fun putPersistsAcrossInstancesAndInvalidateRemovesFromDisk() {
        cache.put("status", JSONObject().put("ok", true).put("items", 3), ttlMs = 10_000L)
        assertTrue(file.isFile)
        val fresh = ServerCache(file) { now }
        assertEquals(3, fresh.get("status")!!.getInt("items"))
        assertTrue(cache.invalidate("status"))
        assertNull(ServerCache(file) { now }.get("status"))
        assertFalse("invalidating a missing key reports false", cache.invalidate("status"))
        assertFalse(file.readText().contains("\"status\""))
    }

    @Test fun ttlExpiresAndDropsStaleEntryOnRead() {
        cache.put("k", JSONObject().put("x", 1), ttlMs = 100L)
        now += 99L
        assertNotNull(cache.get("k"))
        now += 1L
        assertNull(cache.get("k"))
        assertFalse("expired entry is removed on read", file.readText().contains("\"k\""))
        cache.put("zero", JSONObject().put("x", 1), ttlMs = 0L)
        assertNull("non-positive TTL is never fresh", cache.get("zero"))
    }

    @Test fun invalidateRemovesNestedKeysUnderSamePrefixAndClearDeletesFile() {
        cache.put("meetings", JSONObject().put("n", 2), 10_000L)
        cache.put("meetings:m1", JSONObject().put("id", "m1"), 10_000L)
        cache.put("rooms", JSONObject().put("n", 1), 10_000L)
        assertTrue(cache.invalidate("meetings"))
        assertNull(cache.get("meetings"))
        assertNull(cache.get("meetings:m1"))
        assertNotNull(cache.get("rooms"))
        assertEquals(1, cache.keys().size)
        cache.clear()
        assertFalse(file.exists())
        assertNull(ServerCache(file) { now }.get("rooms"))
    }

    @Test fun serverLinkCachesConsumersOnDiskAndInvalidatesOnRefreshAndSignOut() {
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "me@example.test", "tok-canary")
        val link = ServerLink(settings)
        server.enqueue(MockResponse().setBody("""{"status":"ok","version":"1.2.3"}"""))
        val status = link.status()
        assertEquals("ok", status.getString("status"))
        assertEquals(1, server.requestCount)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/v1/status", req.path)
        assertEquals("Bearer tok-canary", req.getHeader("Authorization"))

        // Cached on a fresh ServerLink instance from disk; no second network call.
        val freshLink = ServerLink(settings)
        assertEquals("ok", freshLink.status().getString("status"))
        assertEquals(1, server.requestCount)
        val cacheFile = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, ServerLink.CACHE_FILE)
        assertTrue(cacheFile.readText().contains("\"status\""))
        assertFalse("cache never contains tokens", cacheFile.readText().contains("tok-canary"))

        // Refresh bypasses and replaces the cached value.
        server.enqueue(MockResponse().setBody("""{"status":"ok","version":"1.2.4"}"""))
        assertEquals("1.2.4", freshLink.status(refresh = true).getString("version"))
        assertEquals(2, server.requestCount)
        assertEquals("/v1/status", server.takeRequest().path)
        assertEquals("1.2.4", link.status().getString("version"))
        assertEquals(2, server.requestCount)

        // Other consumers: activity, meetings, rooms, dashboard.
        server.enqueue(MockResponse().setBody("""{"version":1,"changes":[],"weekly":{},"summary":{}}"""))
        val activity = link.activity(10L, 20L)
        assertEquals(1, activity.getInt("version"))
        assertEquals("/v1/activity?from=10&to=20", server.takeRequest().path)
        assertEquals(1, link.activity(10L, 20L).getInt("version"))
        assertEquals(3, server.requestCount)

        server.enqueue(MockResponse().setBody("""{"meetings":[]}"""))
        assertEquals(0, link.meetings().getJSONArray("meetings").length())
        assertEquals("/v1/meetings", server.takeRequest().path)
        assertEquals(0, link.meetings().getJSONArray("meetings").length())
        assertEquals(4, server.requestCount)

        server.enqueue(MockResponse().setBody("""{"rooms":[]}"""))
        assertEquals(0, link.rooms().getJSONArray("rooms").length())
        assertEquals("/v1/rooms", server.takeRequest().path)
        assertEquals(0, link.rooms().getJSONArray("rooms").length())
        assertEquals(5, server.requestCount)

        server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
        server.enqueue(MockResponse().setBody("""{"version":1,"changes":[]}"""))
        assertEquals("ok", link.dashboard().getJSONObject("status").getString("status"))
        assertEquals(7, server.requestCount)
        assertEquals("/v1/status", server.takeRequest().path)
        assertTrue(server.takeRequest().path!!.startsWith("/v1/activity"))
        assertEquals("ok", link.dashboard().getJSONObject("status").getString("status"))
        assertEquals(7, server.requestCount)

        // Invalidation on write forces the next read to fetch again.
        link.invalidateCache(ServerCacheKeys.MEETINGS)
        server.enqueue(MockResponse().setBody("""{"meetings":[{"id":"m1"}]}"""))
        assertEquals(1, link.meetings().getJSONArray("meetings").length())
        assertEquals(8, server.requestCount)
        assertEquals("/v1/meetings", server.takeRequest().path)

        // Sign-out clears every cached summary and the file.
        link.signOut()
        assertFalse(cacheFile.exists())
    }

    @Test fun serverLinkSignOutWithoutServerDoesNotCrashAndClearsCache() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        cache.put("status", JSONObject().put("x", 1), 10_000L)
        File(ctx.filesDir, ServerLink.CACHE_FILE).writeText(file.readText())
        ServerLink(settings).signOut()
        assertFalse(File(ctx.filesDir, ServerLink.CACHE_FILE).exists())
    }
}
