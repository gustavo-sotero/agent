package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerCache
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.server.WatchEvidenceSync
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.tools.WatchTopicDeleteTool
import com.past9.phoneaos.ui.screens.SentinelParse
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** watch_evidence sync summaries are consumed into a bounded cited cache, shown with sentinels, and cleared on forget/sign-out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchEvidenceSyncTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    private class Ctx(var answer: String? = "Approve") : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = answer
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        settings = SettingsStore(ctx); settings.resetAll()
        ServerLink.cache(ctx).clear()
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
    }

    @After fun tearDown() { server.shutdown() }

    private fun citation(url: String, source: String = url) = JSONObject()
        .put("source", source).put("url", url).put("time", "2026-12-16T10:00:00Z").put("sha256", "sha256-cited").put("digest", "digest-cited")

    private fun change(id: String, topicId: String, deleted: Boolean = false, citations: JSONArray = JSONArray().put(citation("https://a.example/page"))) =
        JSONObject().put("entity", "watch_evidence").put("id", id).put("deleted", deleted).put("stamp", "2026-12-16T10:00:00Z")
            .put("payload", JSONObject().put("id", id).put("topicId", topicId).put("deleted", deleted)
                .put("changed", true).put("citations", citations).put("updatedAt", "2026-12-16T10:00:00Z"))

    private fun cacheFile() = File(ctx.cacheDir, "watch-evidence-${System.nanoTime()}.json")

    private fun sync(file: File = cacheFile()) = WatchEvidenceSync(settings, ServerCache(file))

    @Test fun pullsOnlyCitedWatchEvidenceAndUsesMonotonicCursor() = runBlocking {
        val file = cacheFile()
        val s = sync(file)
        server.enqueue(MockResponse().setBody(JSONObject()
            .put("changes", JSONArray()
                .put(change("ev1", "w1"))
                .put(change("bad", "w1", citations = JSONArray().put(JSONObject().put("source", "https://missing.example"))))
                .put(change("ev2", "w2", citations = JSONArray().put(citation("https://b.example/page", "https://b.example")))))
            .put("cursor", 7).toString()))
        val first = s.pull()
        assertTrue(first.pulled); assertEquals(2, first.added); assertEquals(0, first.removed); assertEquals(7, first.cursor)
        val req = server.takeRequest()
        assertTrue(req.path!!, req.path!!.contains("/v1/sync/pull") && req.path!!.contains("entity=watch_evidence") && req.path!!.contains("since=0"))
        val w1 = s.cached("w1")
        assertEquals(listOf("ev1"), w1.map { it.id })
        assertEquals("https://a.example/page", w1.single().citations.single().url)
        assertEquals("sha256-cited", w1.single().citations.single().sha256)
        assertEquals("digest-cited", w1.single().citations.single().digest)
        assertEquals(listOf("ev2"), s.cached("w2").map { it.id })

        // A fresh instance reads the persisted cursor and cached items.
        val reloaded = sync(file)
        assertEquals(7L, reloaded.cursor())
        server.enqueue(MockResponse().setBody(JSONObject()
            .put("changes", JSONArray().put(change("ev1", "w1", deleted = true)))
            .put("cursor", 9).toString()))
        val second = reloaded.pull()
        assertEquals(1, second.removed); assertEquals(9, second.cursor)
        val req2 = server.takeRequest()
        assertTrue(req2.path!!, req2.path!!.contains("since=7"))
        assertTrue(reloaded.cached("w1").isEmpty())
        assertTrue(reloaded.cached("w2").isNotEmpty())
        assertEquals(2, server.requestCount)
    }

    @Test fun cacheIsBoundedAndCitedBySourceUrlTimeShaDigest() {
        val file = cacheFile()
        val s = sync(file)
        val changes = JSONArray()
        for (i in 0 until 305) changes.put(change("ev$i", "w1").put("stamp", "2026-12-16T10:%02d:00Z".format(i % 60)))
        server.enqueue(MockResponse().setBody(JSONObject().put("changes", changes).put("cursor", 305).toString()))
        val res = s.pull()
        assertEquals(305, res.added)
        val cached = s.cached()
        assertEquals(WatchEvidenceSync.MAX_ITEMS, cached.size)
        val view = SentinelParse.cached(cached)
        assertTrue(view.isNotEmpty())
        val c = view.first().citations.single()
        assertTrue(c.source.isNotBlank() && c.url.isNotBlank() && c.time.isNotBlank() && c.sha256.isNotBlank() && c.digest.isNotBlank())
        assertFalse(cached.any { it.citations.any { ci -> ci.url.isBlank() || ci.sha256.isBlank() || ci.digest.isBlank() || ci.time.isBlank() } })
    }

    @Test fun forgetTopicAndSignOutClearCachedEvidenceAndDeleteCallbackClears() = runBlocking {
        val file = cacheFile()
        val s = sync(file)
        server.enqueue(MockResponse().setBody(JSONObject()
            .put("changes", JSONArray().put(change("ev1", "w1")).put(change("ev2", "w2")))
            .put("cursor", 2).toString()))
        s.pull()
        assertEquals(1, s.forgetTopic("w1"))
        assertTrue(sync(file).cached("w1").isEmpty())
        assertEquals(listOf("ev2"), sync(file).cached("w2").map { it.id })

        // Tool-driven forget calls the delete route and clears the local design cache via callback.
        val live = sync()
        server.enqueue(MockResponse().setBody(JSONObject().put("changes", JSONArray().put(change("ev3", "w3"))).put("cursor", 3).toString()))
        live.pull()
        server.enqueue(MockResponse().setBody("""{"ok":true,"id":"w3","removed":{"topic":1,"evidence":1,"files":1,"snapshotsDirRemoved":true}}"""))
        var forgotten: String? = null
        val out = WatchTopicDeleteTool(ServerRoute(ServerLink(settings))) { id -> forgotten = id; live.forgetTopic(id) }.run(JSONObject().put("id", "w3"), Ctx("Approve"))
        assertTrue(out.contains("\"ok\":true"))
        assertEquals("w3", forgotten)
        assertTrue(live.cached("w3").isEmpty())

        // Sign-out clears the context cache used by the UI/sync path.
        val contextSync = WatchEvidenceSync(settings, ServerLink.cache(ctx))
        server.enqueue(MockResponse().setBody(JSONObject().put("changes", JSONArray().put(change("ev4", "w4"))).put("cursor", 4).toString()))
        contextSync.pull()
        assertTrue(contextSync.cached("w4").isNotEmpty())
        ServerLink(settings).signOut(ctx)
        assertTrue(WatchEvidenceSync(settings, ServerLink.cache(ctx)).cached().isEmpty())
    }

    @Test fun sentinelParseMergesCachedEvidenceAndDropsUncited() {
        val cited = WatchEvidenceSync(settings, ServerCache(cacheFile())).let { s ->
            server.enqueue(MockResponse().setBody(JSONObject().put("changes", JSONArray().put(change("ev1", "w1"))).put("cursor", 1).toString()))
            s.pull()
            s.cached("w1")
        }
        val cachedViews = SentinelParse.cached(cited)
        val live = SentinelParse.evidence(JSONObject().put("evidence", JSONArray().put(JSONObject().put("id", "ev1")
            .put("summary", "live summary").put("citations", JSONArray().put(citation("https://live.example/page"))))))
        val merged = SentinelParse.mergeEvidence(live, cachedViews)
        assertEquals(1, merged.size)
        assertEquals("live summary", merged.single().summary)
        assertEquals("https://live.example/page", merged.single().citations.single().url)
        assertTrue(SentinelParse.cached(cited).single().citations.single().source.isNotBlank())
    }
}
