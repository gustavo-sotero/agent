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
            // Resolve host names only when they are not literals; blocked addresses and DNS failure fail closed.
            if (ip == null) {
                val resolved = runCatching { InetAddress.getAllByName(host).toList() }.getOrNull()
                    ?: return UrlCheck.Blocked("dns resolution failed")
                if (resolved.isEmpty() || resolved.any { it.isAnyLocalAddress || it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isMulticastAddress }) return UrlCheck.Blocked("private address")
                for (a in resolved) {
                    val bytes = a.address
                    if (bytes.size == 4 && bytes[0].toInt() and 0xff == 169 && bytes[1].toInt() and 0xff == 254) return UrlCheck.Blocked("metadata address")
                }
            }
        }
        return UrlCheck.Ok
    }

    private val noRedirectHttp: okhttp3.OkHttpClient by lazy {
        sharedHttp.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    /**
     * One HTTP request guarded at the initial URL and at every redirect hop: manual redirects capped at [maxRedirects]
     * so a public page cannot redirect into localhost/metadata. Caller closes the response.
     */
    fun safeExecute(url: String, headers: Map<String, String> = emptyMap(), allowPrivate: Boolean = false, maxRedirects: Int = 5,
                    check: (String, Boolean) -> UrlCheck = { u, p -> checkUrl(u, p) }): okhttp3.Response {
        var current = url.trim()
        repeat(maxRedirects + 1) {
            if (check(current, allowPrivate) !is UrlCheck.Ok) throw IllegalStateException("URL blocked: not an allowed public address")
            val req = Request.Builder().url(current).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            val res = noRedirectHttp.newCall(req).execute()
            if (res.isRedirect) {
                val location = res.header("Location")
                res.close()
                if (location.isNullOrBlank()) throw IllegalStateException("redirect without Location")
                val next = req.url.resolve(location) ?: throw IllegalStateException("invalid redirect target")
                if (!next.scheme.equals("http", true) && !next.scheme.equals("https", true)) throw IllegalStateException("redirect scheme not allowed")
                current = next.toString()
                return@repeat
            }
            return res
        }
        throw IllegalStateException("too many redirects")
    }

    private fun parseLiteralIp(host: String): InetAddress? {
        val v4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        val v6 = host.contains(':')
        if (!v4.matches(host) && !v6) return null
        return runCatching { InetAddress.getByName(host) }.getOrNull()
    }

    private val entityMap = mapOf("&amp;" to "&", "&quot;" to "\"", "&#39;" to "'", "&#x27;" to "'", "&lt;" to "<", "&gt;" to ">", "&nbsp;" to " ", "&apos;" to "'")

    fun cleanText(html: String): String {
        var s = html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ").replace(Regex("<[^>]+>"), " ")
        for ((k, v) in entityMap) s = s.replace(k, v)
        s = s.replace(Regex("&#(\\d+);")) { m -> runCatching { String(Character.toChars(m.groupValues[1].toInt())) }.getOrDefault(m.value) }
        return s.replace(Regex("\\s+"), " ").trim()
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
) : Tool {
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
        val u = baseUrl + (if (baseUrl.contains('?')) "&" else "?") + "q=" + URLEncoder.encode(query, "UTF-8")
        val headers = mapOf("User-Agent" to "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
        WebSearch.safeExecute(u, headers, allowPrivate).use { res ->
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
            val html = res.body?.string().orEmpty()
            return "duckduckgo" to WebSearch.parseDuckDuckGo(html, count, false)
        }
    }

    private fun providerSearch(query: String, count: Int, key: String): Pair<String, List<WebSearch.Result>> {
        val u = providerUrl + (if (providerUrl.contains('?')) "&" else "?") + "q=" + URLEncoder.encode(query, "UTF-8") + "&count=" + count
        val headers = mapOf("X-Subscription-Token" to key, "Accept" to "application/json")
        WebSearch.safeExecute(u, headers, allowPrivate).use { res ->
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
