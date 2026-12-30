package com.past9.phoneaos.server

import com.past9.phoneaos.browser.BrowserBackend
import com.past9.phoneaos.browser.BrowserFill
import com.past9.phoneaos.browser.BrowserScript
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Provenance reported by a remote browser job: the page URL and capture timestamps the server observed.
 * Fields come from the server result when present; local fallbacks are used only when the server omitted them,
 * so snapshots and checkout captures never present a locally computed URL or clock as server-reported truth.
 */
data class RemoteBrowserProvenance(
    val nativeUrl: String? = null,
    val capturedAt: String? = null,
    val capturedAtMs: Long? = null,
    val nativeCapturedAt: Long = 0L,
) {
    /** Adds the server-reported fields (fallback included when the server omitted them) to a JSON result. */
    fun applyTo(target: JSONObject): JSONObject = target.apply {
        nativeUrl?.let { put("nativeUrl", it) }
        capturedAt?.let { put("capturedAt", it) }
        if (nativeCapturedAt > 0L) put("nativeCapturedAt", nativeCapturedAt)
    }

    companion object {
        fun timestampMs(value: Any?): Long? = when (value) {
            null, JSONObject.NULL -> null
            is Number -> value.toLong().takeIf { it > 0L }
            is String -> {
                val text = value.trim()
                if (text.isEmpty()) null
                else text.toLongOrNull()?.takeIf { it > 0L }
                    ?: runCatching { java.time.Instant.parse(text).toEpochMilli() }.getOrNull()?.takeIf { it > 0L }
            }
            else -> null
        }

        /** Server result fields win; [fallbackUrl]/[fallbackAtMs] are used only for fields the server left out. */
        fun from(result: JSONObject, fallbackUrl: String?, fallbackAtMs: Long): RemoteBrowserProvenance {
            val serverUrl = result.optString("nativeUrl").trim().takeIf { it.isNotEmpty() }
            val capturedRaw = when (val raw = result.opt("capturedAt")) {
                null, JSONObject.NULL -> null
                is String -> raw.trim().takeIf { it.isNotEmpty() }
                else -> raw.toString().takeIf { it.isNotBlank() }
            }
            val capturedAtMs = timestampMs(result.opt("capturedAt"))
            val serverNativeAt = timestampMs(result.opt("nativeCapturedAt")) ?: capturedAtMs
            return RemoteBrowserProvenance(
                nativeUrl = serverUrl ?: fallbackUrl?.trim()?.takeIf { it.isNotEmpty() },
                capturedAt = capturedRaw,
                capturedAtMs = capturedAtMs,
                nativeCapturedAt = serverNativeAt ?: fallbackAtMs.takeIf { it > 0L } ?: 0L,
            )
        }
    }
}

/**
 * Active human-takeover input grants for remote browser sessions. Grants are bound to one session and expire;
 * the token itself stays in this process and is never returned to the model. Stopping/forgetting a session clears it.
 */
object RemoteTakeoverGrants {
    data class Grant(val sessionId: String, val grantId: String, val expiresAtMs: Long)
    private val grants = java.util.concurrent.ConcurrentHashMap<String, Grant>()

    fun put(sessionId: String, grantId: String, expiresAtMs: Long) { grants[sessionId] = Grant(sessionId, grantId, expiresAtMs) }
    fun active(sessionId: String, nowMs: Long): Grant? {
        val g = grants[sessionId] ?: return null
        if (nowMs > g.expiresAtMs) { grants.remove(sessionId, g); return null }
        return g
    }
    fun clear(sessionId: String) { grants.remove(sessionId) }
    fun clearAll() { grants.clear() }
}

/**
 * Process-wide active remote browser session per server (scoped by base URL and a token fingerprint).
 * Every wired [RemoteBrowserBackend] shares this state so opening a page through browser_open/server tools
 * is visible to checkout capture, and forgetting a session clears it everywhere.
 */
object RemoteBrowserSessions {
    private data class Active(val sessionId: String, val origin: String?, val url: String?)
    private val sessions = java.util.concurrent.ConcurrentHashMap<String, Active>()

    fun sessionId(key: String): String? = sessions[key]?.sessionId
    fun origin(key: String): String? = sessions[key]?.origin
    fun url(key: String): String? = sessions[key]?.url
    fun set(key: String, sessionId: String, origin: String?, url: String? = null) { sessions[key] = Active(sessionId, origin, url) }
    fun clearIf(key: String, sessionId: String) { sessions.computeIfPresent(key) { _, v -> if (v.sessionId == sessionId) null else v } }
    fun clear() { sessions.clear() }
}

/**
 * Persistent server Chromium backend over the personal-server browser routes. It speaks the shared browser
 * contract (snapshot/fill/script/select/check) using the server's bounded browser action DSL, runs jobs
 * asynchronously (POST /browser/jobs, poll GET /jobs/:id) and keeps sessions/takeover server-gated.
 * Input is only accepted while an active takeover grant exists; without one it is rejected locally.
 */
class RemoteBrowserBackend(
    private val link: ServerLink,
    private val client: ServerClient = ServerClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val pollDelayMs: Long = 200,
    private val maxPolls: Int = 120,
    /** Stream forwarder for human takeover input; tests inject a fake, production uses the session stream registry. */
    private val inputSender: (suspend (sessionId: String, grantId: String, action: JSONObject) -> JSONObject)? = null,
    /** Optional per-session stream factory; tests inject a fake, production opens [OkHttpRemoteBrowserStream]. */
    private val streamFactory: ((sessionId: String) -> RemoteBrowserStream)? = null,
    private val httpClient: okhttp3.OkHttpClient = OkHttpRemoteBrowserStream.defaultHttpClient(),
) : BrowserBackend {
    override val where = "server"
    private val sessionKey: String = (link.url?.trimEnd('/').orEmpty() + "|" + (link.token?.hashCode() ?: 0))
    val cachedSessionId: String? get() = RemoteBrowserSessions.sessionId(sessionKey)
    val cachedOrigin: String? get() = RemoteBrowserSessions.origin(sessionKey)
    val cachedUrl: String? get() = RemoteBrowserSessions.url(sessionKey)
    private fun setSession(sessionId: String, origin: String?, url: String? = null) { RemoteBrowserSessions.set(sessionKey, sessionId, origin, url) }
    private val ownedStreams = java.util.concurrent.ConcurrentHashMap<String, RemoteBrowserStream>()

    val configured: Boolean get() = link.configured

    /** True while a non-expired takeover grant is held locally for this session. The grant id stays private. */
    fun hasActiveGrant(sessionId: String): Boolean {
        val id = sessionId.trim()
        clearGrantIfStreamClosed(id)
        return RemoteTakeoverGrants.active(id, clock()) != null
    }

    /** Drops any local takeover grant for a session (stream closed, expiry or UI reset); never touches the server. */
    fun clearTakeoverGrant(sessionId: String) {
        RemoteTakeoverGrants.clear(sessionId.trim())
    }

    private fun clearGrantIfStreamClosed(id: String) {
        val stream = RemoteBrowserStreamRegistry.attached(id) ?: ownedStreams[id] ?: return
        if (stream.state.value is RemoteStreamState.Closed) RemoteTakeoverGrants.clear(id)
    }

    private fun base(): String = link.url ?: throw ServerException("server_not_configured", "No personal server is configured.")
    private fun token(): String = link.token ?: throw ServerException("server_not_configured", "No personal server is configured.")
    private suspend fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        if (!link.configured) throw ServerException("server_not_configured", "No personal server is configured. Set one up in Settings > Server.")
        return try { client.request(base(), token(), method, path, body) }
        catch (e: ServerException) {
            if (e.code == "unauthorized") link.handleUnauthorized()
            throw e
        }
    }

    fun inputSenderForTest(sender: suspend (String, String, JSONObject) -> JSONObject): RemoteBrowserBackend =
        RemoteBrowserBackend(link, client, clock, pollDelayMs, maxPolls, sender, streamFactory, httpClient)

    companion object {
        /** Production factory wired to the process-wide session stream registry. */
        fun wired(
            link: ServerLink,
            client: ServerClient = ServerClient(),
            clock: () -> Long = { System.currentTimeMillis() },
            pollDelayMs: Long = 200,
            maxPolls: Int = 120,
        ): RemoteBrowserBackend = RemoteBrowserBackend(link, client, clock, pollDelayMs, maxPolls)
    }

    override suspend fun open(url: String, profile: String?): String {
        val sessionId = ensureSession(url, profile)
        val job = runJob(sessionId, listOf(
            JSONObject().put("type", "goto").put("url", url),
            JSONObject().put("type", "text"),
        ))
        val error = jobError(job)
        if (error != null) return error.toString()
        val result = job.optJSONObject("result") ?: JSONObject()
        val lastText = result.optString("lastText").ifBlank { result.optJSONArray("texts")?.optString(0).orEmpty() }
        val snap = snapshotJson(lastText, url, result)
        return JSONObject().put("where", "server").put("sessionId", sessionId).put("jobId", job.optString("id"))
            .put("url", url).put("snapshot", snap).put("text", snap.optString("text")).toString()
    }

    /** Reuse an active session for the same origin, otherwise create one; max sessions stays server-enforced. */
    private suspend fun ensureSession(url: String, profile: String?): String {
        val origin = originOf(url)
        val current = cachedSessionId
        if (current != null && cachedOrigin == origin) { setSession(current, origin, url); return current }
        val existing = listSessions().optJSONArray("sessions")
        if (existing != null && origin != null) {
            for (i in 0 until existing.length()) {
                val o = existing.optJSONObject(i) ?: continue
                if (o.optString("status") == "active" && (o.optString("origin") == origin || o.optString("site") == origin)) {
                    val existingId = o.optString("id")
                    setSession(existingId, origin, url)
                    return existingId
                }
            }
        }
        val created = request("POST", "/browser/sessions", JSONObject().put("site", url).put("profile", profile?.ifBlank { "default" } ?: "default"))
        val sid = created.optJSONObject("session")?.optString("id")?.takeIf { it.isNotBlank() }
            ?: throw ServerException("invalid_response", "The server did not return a browser session id.")
        setSession(sid, origin, url)
        return sid
    }

    private fun originOf(url: String): String? = runCatching {
        val u = java.net.URI(if (url.contains("://")) url else "https://$url")
        val scheme = u.scheme?.lowercase() ?: return@runCatching null
        val host = u.host?.lowercase() ?: return@runCatching null
        if (u.port > 0) "$scheme://$host:${u.port}" else "$scheme://$host"
    }.getOrNull()

    private suspend fun currentSessionId(): String = cachedSessionId
        ?: throw ServerException("browser_session_required", "Open a page with browser_open where=server first.")

    private suspend fun runJob(sessionId: String, actions: List<JSONObject>): JSONObject {
        val body = JSONObject().put("sessionId", sessionId).put("actions", JSONArray(actions))
        val res = request("POST", "/browser/jobs", body)
        if (res.optBoolean("approvalRequired", false)) return res
        val job = res.optJSONObject("job") ?: return res
        if (job.optJSONObject("result") != null || job.optString("state") !in setOf("queued", "running")) return job
        val id = job.optString("id")
        var last = job
        var polls = 0
        while (polls < maxPolls) {
            if (pollDelayMs > 0) kotlinx.coroutines.delay(pollDelayMs)
            val fetched = request("GET", "/jobs/${URLEncoder.encode(id, "UTF-8")}")
            last = fetched.optJSONObject("job") ?: last
            if (last.optString("state") !in setOf("queued", "running")) return last
            polls++
        }
        return last
    }

    private fun jobError(job: JSONObject): JSONObject? {
        if (job.optBoolean("approvalRequired", false)) return JSONObject().put("error", JSONObject().put("code", "approval_required")
            .put("message", "Server policy requires approval before this browser job can run.").put("approvalId", job.optString("approvalId")).put("url", job.optString("url")))
        val state = job.optString("state")
        if (state in setOf("failed", "cancelled")) return JSONObject().put("error", JSONObject().put("code", "browser_job_$state")
            .put("message", job.optString("error").ifBlank { "The server browser job $state." }))
        return null
    }

    private fun snapshotJson(lastText: String, url: String, result: JSONObject): JSONObject {
        val parsed = runCatching { JSONObject(lastText) }.getOrNull()
        val out = JSONObject()
        out.put("url", parsed?.optString("url")?.takeIf { it.isNotBlank() } ?: url)
        out.put("title", parsed?.optString("title").orEmpty())
        out.put("text", parsed?.optString("text")?.takeIf { it.isNotBlank() } ?: lastText)
        out.put("refs", parsed?.optJSONArray("refs") ?: JSONArray())
        out.put("els", parsed?.optString("els").orEmpty())
        for (key in listOf("diff", "staleRefs", "dialog", "consent", "truncated", "refsTruncated", "error")) {
            if (parsed?.has(key) == true) out.put(key, parsed.opt(key))
        }
        if (parsed != null) out.put("ok", parsed.optBoolean("ok", !parsed.has("error")))
        out.put("where", "server")
        result.optJSONArray("texts")?.let { out.put("texts", it) }
        result.optJSONArray("screenshots")?.let { out.put("screenshots", it) }
        val fallbackUrl = cachedUrl?.takeIf { it.isNotBlank() } ?: cachedOrigin?.takeIf { it.isNotBlank() } ?: url
        RemoteBrowserProvenance.from(result, fallbackUrl, clock()).applyTo(out)
        return out
    }

    override suspend fun snapshot(mode: String, maxChars: Int): String {
        if (mode !in setOf("auto", "diff", "full")) return JSONObject().put("error", JSONObject().put("code", "invalid_input").put("message", "mode must be auto, diff or full")).toString()
        val sid = currentSessionId()
        val limit = maxChars.coerceIn(500, 30_000)
        val job = runJob(sid, listOf(JSONObject().put("type", "snapshot").put("mode", mode)))
        jobError(job)?.let { return it.toString() }
        val result = job.optJSONObject("result") ?: JSONObject()
        val lastText = result.optString("lastText").ifBlank { result.optJSONArray("texts")?.optString(0).orEmpty() }
        val out = snapshotJson(lastText, cachedOrigin ?: "", result)
        return com.past9.phoneaos.browser.BrowserSnapshot.encodeWithin(out, limit)
    }

    /** Fixed-script checkout capture on the active remote session; never model script or quote arguments. */
    suspend fun captureCheckout(): JSONObject? {
        val sid = currentSessionId()
        val job = runJob(sid, listOf(JSONObject().put("type", "script").put("script", com.past9.phoneaos.checkout.CheckoutCapture.JS)))
        if (jobError(job) != null) return null
        val result = job.optJSONObject("result") ?: return null
        val text = result.optString("lastText").ifBlank { result.optJSONArray("texts")?.optString(0).orEmpty() }.trim()
        if (text.isEmpty() || text == "null") return null
        val decoded = runCatching { org.json.JSONTokener(text).nextValue() }.getOrNull()
        val page = when (decoded) {
            is JSONObject -> decoded
            is String -> runCatching { JSONObject(decoded) }.getOrNull()
            else -> runCatching { JSONObject(text) }.getOrNull()
        } ?: return null
        // Native provenance parity with LocalCheckoutCapture: the server's native URL/time win over local cache/clock;
        // cached URL and local clock are fallbacks only when the server result omitted them.
        val provenance = RemoteBrowserProvenance.from(
            result,
            fallbackUrl = cachedUrl?.takeIf { it.isNotBlank() } ?: cachedOrigin?.takeIf { it.isNotBlank() },
            fallbackAtMs = clock(),
        )
        provenance.nativeUrl?.let { page.put("nativeUrl", it) }
        if (provenance.nativeCapturedAt > 0L) page.put("nativeCapturedAt", provenance.nativeCapturedAt)
        if (page.optLong("capturedAt", 0L) <= 0L) {
            (provenance.capturedAtMs ?: provenance.nativeCapturedAt.takeIf { it > 0L })?.let { page.put("capturedAt", it) }
        }
        return page
    }

    /** Shared safety rules: bounded, never submits and refuses password/OTP/payment selectors. */
    override suspend fun fill(input: JSONObject): String {
        val check = BrowserFill.validate(input)
        if (check is BrowserFill.Check.Invalid) return JSONObject().put("ok", false).put("error", JSONObject().put("code", check.error.code).put("message", check.error.message)).toString()
        val fields = (check as BrowserFill.Check.Ok).fields
        for (f in fields) {
            val reason = BrowserFill.forbiddenReason(null, null, f.ref, null, null, null)
            if (reason != null) return JSONObject().put("ok", false).put("error", JSONObject().put("code", "forbidden_field").put("message", "browser_fill never fills secret or payment fields ($reason). Use the vault.")).toString()
        }
        val sid = currentSessionId()
        val actions = fields.map { JSONObject().put("type", "type").put("selector", it.ref).put("text", it.value) }
        val job = runJob(sid, actions)
        jobError(job)?.let { return it.toString() }
        val filled = JSONArray(); fields.forEach { filled.put(it.ref) }
        return JSONObject().put("ok", true).put("where", "server").put("filled", filled).put("refused", JSONArray()).toString()
    }

    override suspend fun script(input: JSONObject): String {
        val check = BrowserScript.validate(input)
        if (check is BrowserScript.Check.Invalid) return JSONObject().put("ok", false).put("error", JSONObject().put("code", check.code).put("message", check.message)).toString()
        val steps = (check as BrowserScript.Check.Ok).steps
        val actions = mutableListOf<JSONObject>()
        for (s in steps) {
            val a = s.args
            val action: JSONObject? = when (s.op) {
                "navigate" -> JSONObject().put("type", "goto").put("url", a.optString("url"))
                "click" -> {
                    val selector = selectorOf(a)
                    if (selector == null) return JSONObject().put("ok", false).put("completedSteps", actions.size).put("error", JSONObject().put("step", s.index).put("code", "unsupported_remote_action").put("message", "Remote click needs a selector or ref; text-only clicks stay on the phone browser.")).toString()
                    JSONObject().put("type", "click").put("selector", selector)
                }
                "type" -> {
                    val selector = selectorOf(a)
                    if (selector == null) return JSONObject().put("ok", false).put("completedSteps", actions.size).put("error", JSONObject().put("step", s.index).put("code", "invalid_input").put("message", "Remote type needs a selector or ref.")).toString()
                    val reason = BrowserFill.forbiddenReason(null, null, selector, null, null, null)
                    if (reason != null) return JSONObject().put("ok", false).put("completedSteps", actions.size).put("error", JSONObject().put("step", s.index).put("code", "forbidden_field").put("message", "browser_script never types into secret or payment fields ($reason).")).toString()
                    JSONObject().put("type", "type").put("selector", selector).put("text", a.optString("text"))
                }
                "evaluate" -> JSONObject().put("type", "script").put("script", a.optString("expr"))
                "waitFor" -> JSONObject().put("type", "waitFor").put("text", a.optString("text")).put("timeoutMs", 15_000)
                "press" -> JSONObject().put("type", "script").put("script", "(()=>{const k=${JSONObject.quote(a.optString("key", "Enter"))};const e=document.activeElement||document.body;e.dispatchEvent(new KeyboardEvent('keydown',{key:k,bubbles:true}));if(k==='Enter'&&e.tagName==='INPUT')e.dispatchEvent(new KeyboardEvent('keypress',{key:k,bubbles:true}));e.dispatchEvent(new KeyboardEvent('keyup',{key:k,bubbles:true}));return 'pressed'})()")
                "selectOption" -> {
                    val selector = selectorOf(a) ?: return JSONObject().put("ok", false).put("completedSteps", actions.size).put("error", JSONObject().put("step", s.index).put("code", "invalid_input").put("message", "Remote selectOption needs a selector or ref.")).toString()
                    val value = JSONObject.quote(a.optString("value")); val label = JSONObject.quote(a.optString("label"))
                    JSONObject().put("type", "script").put("script", "(()=>{const e=document.querySelector(${JSONObject.quote(selector)});if(!e)throw new Error('no match');const v=$value,l=$label;if(v)e.value=v;else if(l){const o=[...e.options||[]].find(x=>x.textContent.trim()===l||x.label===l);if(o)e.value=o.value}e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return 'selected'})()")
                }
                "setChecked" -> {
                    val selector = selectorOf(a) ?: return JSONObject().put("ok", false).put("completedSteps", actions.size).put("error", JSONObject().put("step", s.index).put("code", "invalid_input").put("message", "Remote setChecked needs a selector or ref.")).toString()
                    JSONObject().put("type", "script").put("script", "(()=>{const e=document.querySelector(${JSONObject.quote(selector)});if(!e)throw new Error('no match');e.checked=${if (a.optBoolean("checked")) "true" else "false"};e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return 'checked'})()")
                }
                else -> null
            }
            if (action == null) return JSONObject().put("ok", false).put("completedSteps", actions.size).put("error", JSONObject().put("step", s.index).put("code", "unsupported_remote_action").put("message", "Unsupported remote action ${s.op}.")).toString()
            actions += action
        }
        val sid = currentSessionId()
        val job = runJob(sid, actions)
        jobError(job)?.let { return JSONObject().put("ok", false).put("completedSteps", 0).put("error", it.opt("error")).toString() }
        actions.lastOrNull { it.optString("type") == "goto" }?.optString("url")?.takeIf { it.isNotBlank() }?.let { navigated ->
            setSession(sid, originOf(navigated), navigated)
        }
        val result = job.optJSONObject("result") ?: JSONObject()
        val lastText = result.optString("lastText").ifBlank { result.optJSONArray("texts")?.optString(0).orEmpty() }
        val snap = snapshotJson(lastText, cachedOrigin ?: "", result)
        // A goto alone has no snapshot script output; include the page read when the script did not ask for one.
        return JSONObject().put("ok", true).put("where", "server").put("sessionId", sid).put("completedSteps", steps.size)
            .put("snapshot", snap).toString()
    }

    private fun selectorOf(args: JSONObject): String? {
        val selector = args.optString("selector").trim()
        if (selector.isNotEmpty()) return selector
        val ref = args.optString("ref").trim()
        if (ref.isNotEmpty()) return if (ref.startsWith("#") || ref.startsWith(".") || ref.startsWith("[") || ref.contains(" ") || ref.contains(">")) ref else "[data-agent-ref=\"${ref.replace("\"", "")}\"]"
        return null
    }

    override suspend fun select(ref: String?, selector: String?, value: String?, label: String?): JSONObject {
        val target = selector?.takeIf { it.isNotBlank() } ?: ref?.takeIf { it.isNotBlank() }?.let { "[data-agent-ref=\"${it.replace("\"", "")}\"]" }
            ?: return JSONObject().put("ok", false).put("error", "invalid_input").put("message", "ref or selector is required")
        if (value.isNullOrBlank() && label.isNullOrBlank()) return JSONObject().put("ok", false).put("error", "invalid_input").put("message", "value or label is required")
        val v = JSONObject.quote(value.orEmpty()); val l = JSONObject.quote(label.orEmpty())
        val script = "(()=>{const e=document.querySelector(${JSONObject.quote(target)});if(!e)throw new Error('no match');const v=$v,l=$l;if(v)e.value=v;else{const o=[...e.options||[]].find(x=>x.textContent.trim()===l||x.label===l);if(!o)throw new Error('no match');e.value=o.value}e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return e.value})()"
        val job = runJob(currentSessionId(), listOf(JSONObject().put("type", "script").put("script", script)))
        jobError(job)?.let { return JSONObject().put("ok", false).put("error", "browser_job_failed").put("message", it.toString()) }
        return JSONObject().put("ok", true).put("where", "server").put("selected", value ?: label)
    }

    override suspend fun check(ref: String?, selector: String?, checked: Boolean): JSONObject {
        val target = selector?.takeIf { it.isNotBlank() } ?: ref?.takeIf { it.isNotBlank() }?.let { "[data-agent-ref=\"${it.replace("\"", "")}\"]" }
            ?: return JSONObject().put("ok", false).put("error", "invalid_input").put("message", "ref or selector is required")
        val script = "(()=>{const e=document.querySelector(${JSONObject.quote(target)});if(!e)throw new Error('no match');e.checked=$checked;e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return e.checked})()"
        val job = runJob(currentSessionId(), listOf(JSONObject().put("type", "script").put("script", script)))
        jobError(job)?.let { return JSONObject().put("ok", false).put("error", "browser_job_failed").put("message", it.toString()) }
        return JSONObject().put("ok", true).put("where", "server").put("checked", checked)
    }

    override suspend fun dialog(action: String, promptText: String?): JSONObject {
        if (action !in setOf("accept", "dismiss")) return JSONObject().put("ok", false).put("where", "server")
            .put("error", "invalid_input").put("message", "action must be accept or dismiss")
        val sid = currentSessionId()
        val request = JSONObject().put("type", "dialog").put("action", action)
        if (promptText != null) request.put("promptText", promptText)
        val job = runJob(sid, listOf(request))
        jobError(job)?.let { return it }
        val result = job.optJSONObject("result") ?: JSONObject()
        val lastText = result.optString("lastText").ifBlank { result.optJSONArray("texts")?.optString(0).orEmpty() }
        val parsed = runCatching { JSONObject(lastText) }.getOrNull()
            ?: return JSONObject().put("ok", false).put("where", "server").put("error", "invalid_response")
                .put("message", "The server returned no dialog result.")
        return parsed.put("where", "server")
    }

    // ---- sessions and takeover ----------------------------------------------------------------

    suspend fun listSessions(): JSONObject = request("GET", "/browser/sessions")

    /** Opens (or reuses) the frame/input stream for one session and attaches it to the registry. */
    fun openStream(sessionId: String): RemoteBrowserStream {
        val id = sessionId.trim().ifEmpty { throw ServerException("invalid_input", "session_id is required.") }
        if (!link.configured) throw ServerException("server_not_configured", "No personal server is configured.")
        val stream = ownedStreams[id] ?: RemoteBrowserStreamRegistry.attached(id) ?: run {
            val created = streamFactory?.invoke(id) ?: OkHttpRemoteBrowserStream(httpClient, base(), token())
            ownedStreams[id] = created
            RemoteBrowserStreamRegistry.attach(id, created)
            created
        }
        stream.connect(id)
        return stream
    }

    /** Closes and detaches the session stream if one is open (release, forget or screen dispose). */
    fun closeStream(sessionId: String) {
        val id = sessionId.trim()
        RemoteTakeoverGrants.clear(id)
        val owned = ownedStreams.remove(id)
        owned?.disconnect()
        // A stream opened through another wired backend instance only lives in the process registry.
        val attached = RemoteBrowserStreamRegistry.attached(id)
        if (attached != null && attached !== owned) attached.disconnect()
        RemoteBrowserStreamRegistry.detach(id)
    }

    /** Test seam: make a fake stream the active channel for one session without opening a socket. */
    fun attachStreamForTest(sessionId: String, stream: RemoteBrowserStream) {
        val id = sessionId.trim()
        ownedStreams.remove(id)
        RemoteBrowserStreamRegistry.attach(id, stream)
    }

    suspend fun forget(sessionId: String): JSONObject {
        val id = sessionId.trim().ifEmpty { throw ServerException("invalid_input", "session_id is required.") }
        val res = try {
            request("DELETE", "/browser/sessions/${URLEncoder.encode(id, "UTF-8")}")
        } finally {
            RemoteTakeoverGrants.clear(id)
            closeStream(id)
            RemoteBrowserSessions.clearIf(sessionKey, id)
        }
        return res.put("forgotten", true).put("sessionId", id)
    }

    suspend fun respondApproval(approvalId: String): Boolean {
        val id = approvalId.trim()
        if (id.isEmpty() || !link.configured) return false
        return try {
            client.respondApproval(base(), token(), id, "approve", "approved on the phone after biometric confirmation")
            true
        } catch (e: ServerException) {
            if (e.code == "unauthorized") link.handleUnauthorized()
            false
        }
    }

    suspend fun startTakeover(sessionId: String, ttlSeconds: Int = 60, approvalId: String? = null, approvedActionHash: String? = null): JSONObject {
        val id = sessionId.trim()
        if (id.isEmpty()) throw ServerException("invalid_input", "session_id is required.")
        val ttl = ttlSeconds.coerceIn(1, 300)
        val body = JSONObject().put("ttlSeconds", ttl)
        if (!approvalId.isNullOrBlank()) body.put("grantId", approvalId.trim())
        if (!approvedActionHash.isNullOrBlank()) body.put("approvedActionHash", approvedActionHash.trim())
        val res = request("POST", "/browser/sessions/${URLEncoder.encode(id, "UTF-8")}/takeover", body)
        if (res.optBoolean("ok", false)) {
            val grant = res.optJSONObject("grant")
            val grantId = grant?.optString("id")?.takeIf { it.isNotBlank() }
            if (grantId != null) {
                val expires = runCatching { java.time.Instant.parse(grant.optString("expiresAt")).toEpochMilli() }.getOrElse { clock() + ttl * 1000L }
                RemoteTakeoverGrants.put(id, grantId, expires)
            }
        }
        return res
    }

    suspend fun stopTakeover(sessionId: String): JSONObject {
        val id = sessionId.trim()
        if (id.isEmpty()) throw ServerException("invalid_input", "session_id is required.")
        return try {
            request("POST", "/browser/sessions/${URLEncoder.encode(id, "UTF-8")}/release")
        } finally {
            RemoteTakeoverGrants.clear(id)
            closeStream(id)
        }
    }

    /**
     * Human input for a remote session while a takeover grant is active. Without an active grant (never started,
     * stopped, expired or a different grant) it is rejected locally and never forwarded. Production forwards through
     * the live session stream; when no stream is connected it answers `input_stream_unavailable` instead of pretending.
     */
    suspend fun sendTakeoverInput(sessionId: String, grantId: String?, action: JSONObject): JSONObject {
        val id = sessionId.trim()
        RemoteBrowserInputPolicy.check(action)?.let {
            return JSONObject().put("ok", false).put("error", it.code).put("message", it.message ?: "Input was rejected.")
        }
        clearGrantIfStreamClosed(id)
        val active = RemoteTakeoverGrants.active(id, clock())
            ?: return JSONObject().put("ok", false).put("error", "input_grant_required").put("message", "No active takeover grant for this session; input was rejected.")
        if (!grantId.isNullOrBlank() && grantId.trim() != active.grantId)
            return JSONObject().put("ok", false).put("error", "binding_mismatch").put("message", "Input grant does not match the active takeover for this session.")
        val sender = inputSender
        if (sender != null) {
            val out = sender(id, active.grantId, action)
            if (!out.has("ok")) out.put("ok", true)
            return out
        }
        val result = RemoteBrowserStreamRegistry.sendInput(id, active.grantId, action)

        if (result.isSuccess) return JSONObject().put("ok", true)
        val error = result.exceptionOrNull()
        val code = (error as? ServerException)?.code
        val mapped = when {
            code == null -> "input_stream_unavailable"
            code.startsWith("input_grant_") -> "input_grant_required"
            code == "input_binding_mismatch" || code == "binding_mismatch" -> "binding_mismatch"
            code == "input_paused" || code == "paused" -> "paused"
            code == "forbidden_action" -> "input_rejected"
            code == "input_action_forbidden" || code == "input_rejected" || code == "invalid_input" ||
                code == "input_text_too_large" || code.startsWith("invalid_") || code.endsWith("_too_large") -> "input_rejected"
            code == "input_stream_unavailable" -> "input_stream_unavailable"
            else -> "input_stream_unavailable"
        }
        val known = code != null && code != "input_stream_unavailable" &&
            (code.startsWith("input_") || code in setOf("binding_mismatch", "paused", "forbidden_action", "invalid_input"))
        return JSONObject().put("ok", false)
            .put("error", mapped)
            .put("message", if (known) (error?.message ?: "Input was rejected.") else "The browser stream could not accept the input.")
    }
}
