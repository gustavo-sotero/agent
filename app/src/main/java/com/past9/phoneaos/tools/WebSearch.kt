package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.sharedHttp
import com.past9.phoneaos.agent.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** Pure parsing and safety rules for web_search. */
object WebSearch {
    data class Result(val title: String, val url: String, val snippet: String)

    sealed class UrlCheck {
        object Ok : UrlCheck()
        data class Blocked(val reason: String) : UrlCheck()
    }

    /** Reject non-http(s), loopback, private, link-local, multicast and metadata addresses. */
    fun checkUrl(raw: String, allowPrivate: Boolean = false): UrlCheck {
        val u = runCatching { URI(raw.trim()) }.getOrNull() ?: return UrlCheck.Blocked("invalid url")
        val scheme = u.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return UrlCheck.Blocked("unsupported scheme")
        val host = u.host?.lowercase()?.trim('[', ']') ?: return UrlCheck.Blocked("missing host")
        if (host.isBlank()) return UrlCheck.Blocked("missing host")
        if (u.userInfo != null) return UrlCheck.Blocked("credentials in url")
        val port = if (u.port > 0) u.port else if (scheme == "https") 443 else 80
        if (!allowPrivate) {
            if (port != 80 && port != 443) return UrlCheck.Blocked("port not allowed")
            if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")) return UrlCheck.Blocked("private host")
            val ip = parseLiteralIp(host)
            if (ip != null) {
                if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isSiteLocalAddress || ip.isLinkLocalAddress || ip.isMulticastAddress) return UrlCheck.Blocked("private address")
                val bytes = ip.address
                if (bytes.size == 4 && bytes[0].toInt() and 0xff == 169 && bytes[1].toInt() and 0xff == 254) return UrlCheck.Blocked("metadata address")
                if (bytes.size == 16 && (bytes.all { it == 0.toByte() })) return UrlCheck.Blocked("private address")
            }
            // Resolve host names only when they are not literals; blocked addresses fail closed.
            if (ip == null) {
                val resolved = runCatching { InetAddress.getAllByName(host).toList() }.getOrNull() ?: return UrlCheck.Ok // DNS failure is an honest network error, not an SSRF pass
                if (resolved.any { it.isAnyLocalAddress || it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isMulticastAddress }) return UrlCheck.Blocked("private address")
            }
        }
        return UrlCheck.Ok
    }

    private fun parseLiteralIp(host: String): InetAddress? {
        val v4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        val v6 = host.contains(':')
        if (!v4.matches(host) && !v6) return null
        return runCatching { InetAddress.getByName(host) }.getOrNull()
    }

    private val entityMap = mapOf("&amp;" to "&", "&quot;" to "\"", "&#39;" to "'", "&#x27;" to "'", "&lt;" to "<", "&gt;" to ">", "&nbsp;" to " ", "&apos;" to "'")

    /** Decode entities first so entity-encoded markup is still stripped, never returned as raw HTML. */
    fun cleanText(html: String): String {
        var s = html
        for ((k, v) in entityMap) s = s.replace(k, v)
        s = s.replace(Regex("&#x([0-9a-fA-F]+);")) { m -> runCatching { String(Character.toChars(m.groupValues[1].toInt(16))) }.getOrDefault(m.value) }
        s = s.replace(Regex("&#(\\d+);")) { m -> runCatching { String(Character.toChars(m.groupValues[1].toInt())) }.getOrDefault(m.value) }
        s = s.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        var last: String
        do { last = s; s = s.replace(Regex("(?is)<[^>]*>"), " ") } while (s != last)
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private fun normalizeRulePath(raw: String): String = raw.trim().ifEmpty { "/" }

    /** Minimal robots.txt matcher: longest-match Allow/Disallow per User-agent, Allow wins ties; blank file allows. */
    fun robotsAllows(robots: String, path: String, userAgent: String): Boolean {
        if (robots.isBlank() || path.isBlank()) return true
        data class Group(val agents: MutableList<String> = ArrayList(), val rules: MutableList<Pair<Boolean, String>> = ArrayList())
        val groups = ArrayList<Group>()
        var current: Group? = null
        var sawRule = false
        for (rawLine in robots.lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            when (key) {
                "user-agent" -> {
                    if (current == null || sawRule) {
                        current = Group()
                        groups += current
                        sawRule = false
                    }
                    current!!.agents += value.lowercase()
                }
                "allow", "disallow" -> {
                    val g = current ?: continue
                    sawRule = true
                    val value2 = normalizeRulePath(value)
                    if (key == "disallow" && value2 == "/" && value.isBlank()) continue
                    g.rules += (key == "allow") to value2
                }
            }
        }
        val ua = userAgent.lowercase()
        fun agentMatches(agent: String): Boolean {
            if (agent == "*") return true
            val token = agent.trim()
            return token.isNotEmpty() && (ua == token || ua.contains(token))
        }
        val specific = groups.filter { g -> g.agents.any { it != "*" && agentMatches(it) } }
        val matched = if (specific.isNotEmpty()) specific else groups.filter { g -> g.agents.any { it == "*" } }
        if (matched.isEmpty()) return true
        val rules = matched.flatMap { it.rules }
        if (rules.isEmpty()) return true
        fun patternRegex(pattern: String): Regex {
            val anchored = pattern.endsWith("$")
            val body = if (anchored) pattern.dropLast(1) else pattern
            val sb = StringBuilder("^")
            for (ch in body) {
                when (ch) {
                    '*' -> sb.append(".*")
                    '?' -> sb.append('.')
                    else -> sb.append(Regex.escape(ch.toString()))
                }
            }
            if (!anchored) sb.append(".*")
            return Regex(sb.toString())
        }
        var bestLen = -1
        var bestAllow = true
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        for ((allow, pattern) in rules) {
            if (patternRegex(pattern).matches(normalizedPath)) {
                val len = pattern.count { it != '*' && it != '$' }
                if (len > bestLen || (len == bestLen && allow && !bestAllow)) {
                    bestLen = len
                    bestAllow = allow
                }
            }
        }
        return bestLen < 0 || bestAllow
    }

    /** Decode a DuckDuckGo redirect link (`//duckduckgo.com/l/?uddg=...`) to the destination URL. */
    fun decodeDdgUrl(href: String): String? {
        var h = href.trim()
        if (h.startsWith("//")) h = "https:$h"
        if (h.startsWith("/l/?") || h.contains("/l/?uddg=") || h.contains("uddg=")) {
            val query = h.substringAfter('?', "")
            val uddg = query.split('&').firstOrNull { it.startsWith("uddg=") }?.substringAfter('=') ?: return null
            val decoded = runCatching { URLDecoder.decode(uddg, "UTF-8") }.getOrNull() ?: return null
            return decoded.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }
        if (h.startsWith("http://") || h.startsWith("https://")) return h
        return null
    }

    /** Parse DuckDuckGo HTML results into title/url/snippet, never returning raw HTML. */
    fun parseDuckDuckGo(html: String, count: Int, allowPrivate: Boolean = false): List<Result> {
        val out = ArrayList<Result>()
        val seen = HashSet<String>()
        val anchor = Regex("(?is)<a\\b([^>]*\\bclass=\"[^\"]*result__a[^\"]*\"[^>]*)>(.*?)</a>")
        val snippets = Regex("(?is)<a\\b[^>]*class=\"[^\"]*result__snippet[^\"]*\"[^>]*>(.*?)</a>").findAll(html).associate { m ->
            m.range.first to cleanText(m.groupValues[1])
        }
        for (m in anchor.findAll(html)) {
            if (out.size >= count.coerceIn(1, 10)) break
            val attrs = m.groupValues[1]
            val href = Regex("(?is)\\bhref=\"([^\"]+)\"").find(attrs)?.groupValues?.get(1) ?: continue
            val url = decodeDdgUrl(href) ?: continue
            if (url in seen) continue
            if (checkUrl(url, allowPrivate) !is UrlCheck.Ok) continue
            val title = cleanText(m.groupValues[2]).ifBlank { url }
            val next = snippets.entries.filter { it.key > m.range.last }.minByOrNull { it.key }
            val snippet = next?.value?.take(320).orEmpty()
            seen += url
            out += Result(title, url, snippet)
        }
        return out
    }
}

class WebSearchTool(
    private val baseUrl: String = "https://html.duckduckgo.com/html/",
    private val providerKey: () -> String? = { null },
    private val providerUrl: String = "https://api.search.brave.com/res/v1/web/search",
    private val allowPrivate: Boolean = false,
    private val minIntervalMs: Long = 1_000L,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val userAgent: String = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36",
) : Tool {
    private val throttleLock = Any()
    private var lastRequestAt = Long.MIN_VALUE
    private val robotsCache = HashMap<String, String>()

    private fun throttle() {
        synchronized(throttleLock) {
            val now = nowMs()
            if (minIntervalMs > 0 && lastRequestAt != Long.MIN_VALUE) {
                val elapsed = now - lastRequestAt
                if (elapsed in 0 until minIntervalMs) throw IllegalStateException("rate_limited: retry in ${minIntervalMs - elapsed}ms")
            }
            lastRequestAt = now
        }
    }

    /** Fetch and cache robots.txt for the endpoint origin; fail closed when disallowed or unavailable. */
    private fun checkRobots(endpoint: String) {
        val uri = runCatching { URI(endpoint) }.getOrNull() ?: throw IllegalStateException("invalid endpoint")
        val origin = "${uri.scheme}://${uri.authority}"
        val robotsUrl = "$origin/robots.txt"
        val robots = synchronized(robotsCache) { robotsCache[origin] } ?: run {
            if (WebSearch.checkUrl(robotsUrl, allowPrivate) !is WebSearch.UrlCheck.Ok) throw IllegalStateException("robots endpoint is not an allowed address")
            val req = Request.Builder().url(robotsUrl).header("User-Agent", userAgent).build()
            sharedHttp.newCall(req).execute().use { res ->
                val body = when {
                    res.isSuccessful -> res.body?.string().orEmpty()
                    res.code == 404 || res.code == 410 -> ""
                    else -> throw IllegalStateException("robots HTTP ${res.code}")
                }
                synchronized(robotsCache) { robotsCache[origin] = body }
                body
            }
        }
        val path = uri.rawPath.ifBlank { "/" }
        if (!WebSearch.robotsAllows(robots, path, userAgent)) throw IllegalStateException("robots_disallowed")
    }
    override val spec = ToolSpec("web_search", "Search the web and get a short list of results with title, URL and snippet (never raw HTML). Use it to find pages, then web_fetch or the browser tools to read one. Count is 1 to 10, default 5.",
        schema(listOf("query"), "query" to str("What to search for"), "count" to int("How many results, 1 to 10 (default 5)")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val query = input.optString("query").trim()
        if (query.isEmpty()) return JSONObject().put("error", "invalid_input: query is required").toString()
        val count = input.optInt("count", 5).coerceIn(1, 10)
        val id = ctx.activity("Searching the web for ${query.take(60)}", JSONObject().put("tool", "web"))
        return withContext(Dispatchers.IO) {
            val key = providerKey()?.trim().orEmpty()
            val result = runCatching {
                if (key.isNotEmpty()) providerSearch(query, count, key) else duckDuckGo(query, count)
            }
            result.fold(
                onSuccess = { (provider, results) ->
                    ctx.updateActivity(id, "Found ${results.size} result${if (results.size == 1) "" else "s"} for ${query.take(40)}")
                    val arr = JSONArray()
                    results.take(count).forEach { arr.put(JSONObject().put("title", it.title).put("url", it.url).put("snippet", it.snippet)) }
                    JSONObject().put("results", arr).put("provider", provider).toString()
                },
                onFailure = { e ->
                    ctx.updateActivity(id, "Search failed")
                    JSONObject().put("error", "search_failed: ${(e.message ?: e::class.java.simpleName).take(200)}").toString()
                }
            )
        }
    }

    private fun duckDuckGo(query: String, count: Int): Pair<String, List<WebSearch.Result>> {
        if (WebSearch.checkUrl(baseUrl, allowPrivate) !is WebSearch.UrlCheck.Ok) throw IllegalStateException("search endpoint is not an allowed public address")
        throttle()
        checkRobots(baseUrl)
        val u = baseUrl + (if (baseUrl.contains('?')) "&" else "?") + "q=" + URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder().url(u).header("User-Agent", userAgent).build()
        sharedHttp.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
            val html = res.body?.string().orEmpty()
            return "duckduckgo" to WebSearch.parseDuckDuckGo(html, count, false)
        }
    }

    private fun providerSearch(query: String, count: Int, key: String): Pair<String, List<WebSearch.Result>> {
        if (WebSearch.checkUrl(providerUrl, allowPrivate) !is WebSearch.UrlCheck.Ok) throw IllegalStateException("search provider is not an allowed public address")
        throttle()
        checkRobots(providerUrl)
        val u = providerUrl + (if (providerUrl.contains('?')) "&" else "?") + "q=" + URLEncoder.encode(query, "UTF-8") + "&count=" + count
        val req = Request.Builder().url(u).header("User-Agent", userAgent).header("X-Subscription-Token", key).header("Accept", "application/json").build()
        sharedHttp.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("provider HTTP ${res.code}")
            val body = JSONObject(res.body?.string().orEmpty())
            val arr = body.optJSONObject("web")?.optJSONArray("results") ?: JSONArray()
            val out = ArrayList<WebSearch.Result>()
            for (i in 0 until arr.length()) {
                if (out.size >= count) break
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url")
                if (WebSearch.checkUrl(url, false) !is WebSearch.UrlCheck.Ok) continue
                out += WebSearch.Result(WebSearch.cleanText(o.optString("title")).ifBlank { url }, url, WebSearch.cleanText(o.optString("description")).take(320))
            }
            return "configured" to out
        }
    }
}
