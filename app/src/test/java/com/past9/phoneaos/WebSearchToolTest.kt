package com.past9.phoneaos

import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.tools.WebSearch
import com.past9.phoneaos.tools.WebSearchTool
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

class WebSearchToolTest {
    private fun context() = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 0L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) = Unit
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) = Unit
    }

    private val html = """
        <div class="result">
          <h2><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=${URLEncoder.encode("https://example.com/docs?x=1&y=2", "UTF-8")}&amp;rut=abc">Example <b>Docs</b></a></h2>
          <a class="result__snippet" href="x">Read the <em>documentation</em> &amp; guide.</a>
        </div>
        <div class="result">
          <a class="result__a" href="https://second.example/page">Second &quot;page&quot;</a>
          <a class="result__snippet" href="x">Second snippet.</a>
        </div>
        <div class="result">
          <a class="result__a" href="http://127.0.0.1/internal">Private</a>
        </div>
    """.trimIndent()

    @Test fun parsesDuckDuckGoIntoCleanResultsAndDropsPrivateUrls() {
        val results = WebSearch.parseDuckDuckGo(html, 10)
        assertEquals(2, results.size)
        assertEquals("Example Docs", results[0].title)
        assertEquals("https://example.com/docs?x=1&y=2", results[0].url)
        assertEquals("Read the documentation & guide.", results[0].snippet)
        assertEquals("Second \"page\"", results[1].title)
        // Never raw HTML tags in title or snippet.
        results.forEach { assertFalse(it.title.contains("<")); assertFalse(it.snippet.contains("<")) }
        // Count is capped.
        assertEquals(1, WebSearch.parseDuckDuckGo(html, 1).size)
    }

    @Test fun ssrfGuardBlocksPrivateAndUnsupportedUrls() {
        assertTrue(WebSearch.checkUrl("https://example.com/a") is WebSearch.UrlCheck.Ok)
        listOf("http://localhost/x", "http://127.0.0.1/x", "http://10.0.0.5/x", "http://192.168.1.2/x",
            "http://169.254.169.254/latest/meta-data", "http://[::1]/x", "file:///etc/passwd",
            "https://user:pass@example.com/x", "https://example.com:8443/x").forEach {
            assertTrue("should block $it", WebSearch.checkUrl(it) is WebSearch.UrlCheck.Blocked)
        }
    }

    @Test fun cleanTextDecodesEntitiesBeforeStrippingMarkup() {
        assertEquals("hello", WebSearch.cleanText("<p>&lt;script&gt;alert(1)&lt;/script&gt; hello</p>"))
        assertEquals("sa fe", WebSearch.cleanText("<b>sa</b>fe"))
        assertFalse(WebSearch.cleanText("<img src=x onerror=alert(1)>hi").contains("<"))
        assertFalse(WebSearch.cleanText("&lt;script&gt;alert(1)&lt;/script&gt;").contains("script"))
    }

    @Test fun robotsRulesHonorAllowDisallowAndLongestMatch() {
        val robots = "User-agent: *\nDisallow: /html/\nAllow: /html/public\n\nUser-agent: OtherBot\nDisallow:\n"
        assertFalse(WebSearch.robotsAllows(robots, "/html/", "Mozilla/5.0 Chrome/124"))
        assertFalse(WebSearch.robotsAllows(robots, "/html/?q=x", "Mozilla/5.0 Chrome/124"))
        assertTrue(WebSearch.robotsAllows(robots, "/html/public", "Mozilla/5.0 Chrome/124"))
        assertTrue(WebSearch.robotsAllows("", "/html/", "Mozilla/5.0"))
        assertTrue(WebSearch.robotsAllows("User-agent: *\nDisallow:\n", "/html/", "Mozilla/5.0"))
    }

    @Test fun toolFetchesDuckDuckGoThroughMockServer() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("User-agent: *\nDisallow:\n"))
        server.enqueue(MockResponse().setBody(html))
        server.start()
        try {
            val tool = WebSearchTool(baseUrl = server.url("/html/").toString(), allowPrivate = true, minIntervalMs = 0)
            val out = JSONObject(tool.run(JSONObject().put("query", "kotlin docs").put("count", 3), context()))
            assertEquals("duckduckgo", out.getString("provider"))
            assertEquals(2, out.getJSONArray("results").length())
            assertEquals("Example Docs", out.getJSONArray("results").getJSONObject(0).getString("title"))
            val robotsReq = server.takeRequest()
            assertEquals("/robots.txt", robotsReq.path)
            val req = server.takeRequest()
            assertTrue(req.path!!.contains("q=kotlin+docs"))
        } finally { server.shutdown() }
    }

    @Test fun toolUsesProviderKeyWhenConfigured() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("User-agent: *\nDisallow:\n"))
        server.enqueue(MockResponse().setBody("""{"web":{"results":[{"title":"Brave <b>Hit</b>","url":"https://example.org/x","description":"A hit."},{"title":"Bad","url":"http://10.1.1.1/x","description":"no"}]}}"""))
        server.start()
        try {
            val tool = WebSearchTool(providerKey = { "canary-key" }, providerUrl = server.url("/search").toString(), allowPrivate = true, minIntervalMs = 0)
            val out = JSONObject(tool.run(JSONObject().put("query", "x"), context()))
            assertEquals("configured", out.getString("provider"))
            assertEquals(1, out.getJSONArray("results").length())
            assertEquals("Brave Hit", out.getJSONArray("results").getJSONObject(0).getString("title"))
            assertEquals("/robots.txt", server.takeRequest().path)
            assertEquals("canary-key", server.takeRequest().getHeader("X-Subscription-Token"))
        } finally { server.shutdown() }
    }

    @Test fun toolReportsErrorsAndEmptyResultsHonestly() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("User-agent: *\nDisallow:\n"))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody("<html>no results here</html>"))
        server.start()
        try {
            val tool = WebSearchTool(baseUrl = server.url("/html/").toString(), allowPrivate = true, minIntervalMs = 0)
            val failed = JSONObject(tool.run(JSONObject().put("query", "x"), context()))
            assertTrue(failed.has("error"))
            val empty = JSONObject(tool.run(JSONObject().put("query", "x"), context()))
            assertEquals(0, empty.getJSONArray("results").length())
            val bad = JSONObject(tool.run(JSONObject().put("query", " "), context()))
            assertTrue(bad.optString("error").contains("invalid_input"))
        } finally { server.shutdown() }
    }

    @Test fun toolRefusesWhenRobotsDisallowsAndThrottlesRapidCalls() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("User-agent: *\nDisallow: /html/\n"))
        server.start()
        try {
            val disallowed = JSONObject(WebSearchTool(baseUrl = server.url("/html/").toString(), allowPrivate = true, minIntervalMs = 0)
                .run(JSONObject().put("query", "x"), context()))
            assertTrue(disallowed.optString("error").contains("robots_disallowed"))
            assertEquals(1, server.requestCount)

            val server2 = MockWebServer()
            server2.enqueue(MockResponse().setBody("User-agent: *\nDisallow:\n"))
            server2.enqueue(MockResponse().setBody(html))
            server2.enqueue(MockResponse().setBody(html))
            server2.start()
            try {
                var now = 1_000L
                val throttled = WebSearchTool(baseUrl = server2.url("/html/").toString(), allowPrivate = true, minIntervalMs = 500, nowMs = { now })
                val first = JSONObject(throttled.run(JSONObject().put("query", "x"), context()))
                assertFalse(first.has("error"))
                now += 100
                val second = JSONObject(throttled.run(JSONObject().put("query", "x"), context()))
                assertTrue(second.optString("error").contains("rate_limited"))
                now += 500
                val third = JSONObject(throttled.run(JSONObject().put("query", "x"), context()))
                assertTrue(third.has("results"))
            } finally { server2.shutdown() }
        } finally { server.shutdown() }
    }
}
