package com.past9.phoneaos.server

import com.past9.phoneaos.browser.BrowserBackend
import com.past9.phoneaos.browser.BrowserDialog
import com.past9.phoneaos.browser.BrowserFill
import com.past9.phoneaos.browser.BrowserScript
import com.past9.phoneaos.browser.BrowserSnapshot
import com.past9.phoneaos.browser.PageSnapshot
import com.past9.phoneaos.browser.RefStore
import com.past9.phoneaos.browser.SnapshotRef
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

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
    /** Stream forwarder for human takeover input; production forwards over the live session WebSocket, tests inject a fake. */
    private val inputSender: (suspend (sessionId: String, grantId: String, action: JSONObject) -> JSONObject)? =
        { sessionId, grantId, action -> RemoteBrowserStreams.sendInput(sessionId, grantId, action) },
) : BrowserBackend {
    override val where = "server"
    @Volatile var cachedSessionId: String? = null; private set
    @Volatile var cachedOrigin: String? = null; private set
    private val remoteRefs = RefStore()
    @Volatile private var lastSnapshot: PageSnapshot? = null

    val configured: Boolean get() = link.configured

    private fun base(): String = link.url ?: throw ServerException("server_not_configured", "No personal server is configured.")
    private fun token(): String = link.token ?: throw ServerException("server_not_configured", "No personal server is configured.")
    private suspend fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        if (!link.configured) throw ServerException("server_not_configured", "No personal server is configured. Set one up in Settings > Server.")
        return client.request(base(), token(), method, path, body)
    }

    fun inputSenderForTest(sender: suspend (String, String, JSONObject) -> JSONObject): RemoteBrowserBackend =
        RemoteBrowserBackend(link, client, clock, pollDelayMs, maxPolls, sender)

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
        if (current != null && cachedOrigin == origin) return current
        val existing = listSessions().optJSONArray("sessions")
        if (existing != null && origin != null) {
            for (i in 0 until existing.length()) {
                val o = existing.optJSONObject(i) ?: continue
                if (o.optString("status") == "active" && (o.optString("origin") == origin || o.optString("site") == origin)) {
                    cachedSessionId = o.optString("id"); cachedOrigin = origin
                    return o.optString("id")
                }
            }
        }
        val created = request("POST", "/browser/sessions", JSONObject().put("site", url).put("profile", profile?.ifBlank { "default" } ?: "default"))
        val sid = created.optJSONObject("session")?.optString("id")?.takeIf { it.isNotBlank() }
            ?: throw ServerException("invalid_response", "The server did not return a browser session id.")
        cachedSessionId = sid; cachedOrigin = origin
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
        if (state in setOf("failed", "cancelled")) {
            val msg = job.optString("error").ifBlank { "The server browser job $state." }
            return JSONObject().put("error", JSONObject().put("code", "browser_job_$state")
                .put("message", "$msg ${com.past9.phoneaos.browser.SiteSkillRevision.HINT}"))
                .put("skillRevisionSuggestion", com.past9.phoneaos.browser.SiteSkillRevision.HINT)
                .put("skillRevisionSuggestionOnly", true)
        }
        return null
    }

    private fun snapshotJson(lastText: String, url: String, result: JSONObject): JSONObject {
        val cur = BrowserSnapshot.parse(lastText) ?: PageSnapshot(url, "", "", lastText, emptyList())
        val fullUrl = cur.url.ifBlank { url }
        val normalized = if (fullUrl != cur.url) cur.copy(url = fullUrl) else cur
        val sid = cachedSessionId
        if (sid != null) remoteRefs.update(sid, normalized.url, normalized.refs.map { SnapshotRef(it.ref, it.role, it.name, it.tag, it.text) })
        val old = lastSnapshot
        lastSnapshot = normalized
        val out = BrowserSnapshot.render(normalized, old, "full")
        out.put("where", "server")
        result.optJSONArray("texts")?.let { out.put("texts", it) }
        result.optJSONArray("screenshots")?.let { out.put("screenshots", it) }
        return out
    }

    override suspend fun snapshot(mode: String, maxChars: Int): String {
        if (mode !in BrowserSnapshot.MODES) return JSONObject().put("error", JSONObject().put("code", "invalid_input").put("message", "mode must be auto, diff or full")).toString()
        val sid = currentSessionId()
        val limit = maxChars.coerceIn(500, 30_000)
        val job = runJob(sid, listOf(JSONObject().put("type", "script").put("script", snapshotScript(limit))))
        jobError(job)?.let { return it.toString() }
        val result = job.optJSONObject("result") ?: JSONObject()
        val lastText = result.optString("lastText").ifBlank { result.optJSONArray("texts")?.optString(0).orEmpty() }
        val cur = BrowserSnapshot.parse(lastText)
            ?: return JSONObject().put("error", JSONObject().put("code", "snapshot_failed").put("message", "page did not answer")).toString()
        val url = cur.url.ifBlank { cachedOrigin ?: "" }
        val normalized = if (url != cur.url) cur.copy(url = url) else cur
        remoteRefs.update(sid, normalized.url, normalized.refs.map { SnapshotRef(it.ref, it.role, it.name, it.tag, it.text) })
        val old = lastSnapshot
        lastSnapshot = normalized
        val out = BrowserSnapshot.render(normalized, old, mode)
        out.put("where", "server")
        result.optJSONArray("texts")?.let { out.put("texts", it) }
        result.optJSONArray("screenshots")?.let { out.put("screenshots", it) }
        return BrowserSnapshot.encodeWithin(out, maxChars)
    }

    /** Outline + stable refs script in the page; refs live on data-agent-ref so a second read never renumbers them. */
    private fun snapshotScript(limit: Int): String = """(()=>{
      const vis=e=>{const r=e.getBoundingClientRect();const s=getComputedStyle(e);return r.width>1&&r.height>1&&s.visibility!=='hidden'&&s.display!=='none'&&s.opacity!=='0'};
      const sel='a[href],button,input:not([type=hidden]),textarea,select,[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[role=checkbox],[role=radio],[role=switch],[role=combobox],[contenteditable=true],[tabindex]:not([tabindex="-1"]),summary,label[for],[onclick]';
      const stableLabel=e=>(e.getAttribute('aria-label')||e.innerText||(e.labels&&e.labels[0]?e.labels[0].innerText:'')||e.getAttribute('placeholder')||e.getAttribute('title')||e.getAttribute('name')||'').trim().replace(/\s+/g,' ').slice(0,80);
      const stableText=e=>(e.innerText||e.getAttribute('aria-label')||e.getAttribute('title')||'').trim().replace(/\s+/g,' ').slice(0,200);
      let n=window.__agentRefNext||0; const out=[]; const refs=[];
      const roots=[document]; const seen=new Set();
      const collect=(root)=>{ root.querySelectorAll('*').forEach(e=>{ if(e.shadowRoot&&!seen.has(e.shadowRoot)){seen.add(e.shadowRoot);roots.push(e.shadowRoot)} if(e.tagName==='IFRAME'){try{const d=e.contentDocument;if(d&&!seen.has(d)){seen.add(d);roots.push(d)}}catch(_){}} }); };
      for(let i=0;i<roots.length&&i<40;i++) collect(roots[i]);
      const cands=[];
      roots.forEach(r=>{ r.querySelectorAll(sel).forEach(e=>cands.push(e)); r.querySelectorAll('div,span,li').forEach(e=>{ if(getComputedStyle(e).cursor==='pointer'&&!e.closest(sel)&&e.innerText&&e.innerText.trim().length<60&&e.children.length<4) cands.push(e) }) });
      const inView=e=>{const r=e.getBoundingClientRect();return r.bottom>0&&r.top<(window.innerHeight||0)&&r.right>0&&r.left<(window.innerWidth||0)};
      cands.sort((a,b)=>(inView(b)?1:0)-(inView(a)?1:0));
      cands.forEach(e=>{ if(!vis(e)||refs.length>=200) return;
        let ref=e.getAttribute('data-agent-ref'); if(!ref){ ref=String(++n); e.setAttribute('data-agent-ref',ref); }
        const tag=e.tagName.toLowerCase(); const type=e.getAttribute('type');
        const label=stableLabel(e); const text=stableText(e);
        const href=tag==='a'?(' -> '+(e.getAttribute('href')||'').slice(0,80)):'';
        const off=(e.disabled||e.getAttribute('aria-disabled')==='true')?' (disabled)':'';
        const role=(e.getAttribute('role')||(tag==='a'?'link':(tag==='button'||type==='submit'||type==='button')?'button':(tag==='input'||tag==='textarea'||tag==='select')?tag:'option')).slice(0,40);
        refs.push({ref,role,name:label,tag,text});
        out.push('['+ref+'] '+tag+(type?'('+type+')':'')+' "'+label+'"'+href+off);
      });
      window.__agentRefNext=n;
      const text=(document.body?document.body.innerText:'').replace(/\n{3,}/g,'\n\n').slice(0,$limit);
      return JSON.stringify({url:location.href,title:document.title,els:out.join('\n'),text,refs});
    })()""".trimIndent()

    private suspend fun staleRefJson(ref: String): JSONObject = JSONObject().put("ok", false)
        .put("error", JSONObject().put("code", "stale_ref")
            .put("message", "Ref $ref was not in the last snapshot for this page; read the fresh snapshot and retry with a current ref."))
        .put("snapshot", runCatching { snapshot("full", 6000) }.getOrNull() ?: "")

    private fun expectedRef(sid: String, ref: String): SnapshotRef? {
        if (looksLikeSelector(ref)) return null
        val snap = lastSnapshot ?: return null
        return remoteRefs.get(sid, snap.url, ref)
    }

    /** A ref may also be given as a CSS selector by older callers/tests; selectors bypass the data-agent-ref register. */
    private fun looksLikeSelector(ref: String): Boolean =
        ref.startsWith("#") || ref.startsWith(".") || ref.startsWith("[") || ref.contains(" ") || ref.contains(">")

    private fun targetSelector(ref: String?, selector: String?): String? = when {
        !selector.isNullOrBlank() -> selector
        ref.isNullOrBlank() -> null
        looksLikeSelector(ref.trim()) -> ref.trim()
        else -> "[data-agent-ref=\"${ref.trim().replace("\"", "")}\"]"
    }

    private fun errJson(code: String, message: String): String = JSONObject().put("ok", false).put("where", "server")
        .put("error", JSONObject().put("code", code).put("message", message)).toString()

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
                "waitFor" -> JSONObject().put("type", "waitFor").put("text", a.optString("text")).put("timeoutMs", a.optInt("seconds", 15).coerceIn(1, 30) * 1000)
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
        val sid = currentSessionId()
        val r = ref?.trim().orEmpty()
        if (r.isNotEmpty() && expectedRef(sid, r) == null && !looksLikeSelector(r)) return JSONObject().put("ok", false).put("error", "stale_ref").put("message", "Ref $r is stale; read the snapshot again.")
        val target = targetSelector(ref, selector)
            ?: return JSONObject().put("ok", false).put("error", "invalid_input").put("message", "ref or selector is required")
        if (value.isNullOrBlank() && label.isNullOrBlank()) return JSONObject().put("ok", false).put("error", "invalid_input").put("message", "value or label is required")
        val v = JSONObject.quote(value.orEmpty()); val l = JSONObject.quote(label.orEmpty())
        val script = "(()=>{const e=document.querySelector(${JSONObject.quote(target)});if(!e)throw new Error('no match');const v=$v,l=$l;if(v)e.value=v;else{const o=[...e.options||[]].find(x=>x.textContent.trim()===l||x.label===l);if(!o)throw new Error('no match');e.value=o.value}e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return e.value})()"
        val job = runJob(sid, listOf(JSONObject().put("type", "script").put("script", script)))
        jobError(job)?.let { return JSONObject().put("ok", false).put("error", "browser_job_failed").put("message", it.toString()) }
        return JSONObject().put("ok", true).put("where", "server").put("selected", value ?: label)
    }

    override suspend fun check(ref: String?, selector: String?, checked: Boolean): JSONObject {
        val sid = currentSessionId()
        val r = ref?.trim().orEmpty()
        if (r.isNotEmpty() && expectedRef(sid, r) == null && !looksLikeSelector(r)) return JSONObject().put("ok", false).put("error", "stale_ref").put("message", "Ref $r is stale; read the snapshot again.")
        val target = targetSelector(ref, selector)
            ?: return JSONObject().put("ok", false).put("error", "invalid_input").put("message", "ref or selector is required")
        val script = "(()=>{const e=document.querySelector(${JSONObject.quote(target)});if(!e)throw new Error('no match');e.checked=$checked;e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return e.checked})()"
        val job = runJob(sid, listOf(JSONObject().put("type", "script").put("script", script)))
        jobError(job)?.let { return JSONObject().put("ok", false).put("error", "browser_job_failed").put("message", it.toString()) }
        return JSONObject().put("ok", true).put("where", "server").put("checked", checked)
    }

    override suspend fun dialog(action: String, promptText: String?): JSONObject {
        if (action !in BrowserDialog.ACTIONS) return BrowserDialog.err("invalid_input", "action must be accept or dismiss")
        if (promptText != null && action != "accept") return BrowserDialog.err("invalid_input", "promptText only applies when accepting a prompt dialog.")
        if (promptText != null && promptText.length > 4_000) return BrowserDialog.err("invalid_input", "promptText is too long.")
        val sid = currentSessionId()
        val a = JSONObject().put("type", "dialog").put("action", action)
        if (action == "accept" && promptText != null) a.put("promptText", promptText)
        val job = runJob(sid, listOf(a))
        jobError(job)?.let { err ->
            val msg = err.optJSONObject("error")?.optString("message").orEmpty()
            if (msg.contains("no_dialog")) return BrowserDialog.err("no_dialog", "No dialog is waiting on this page.")
            return JSONObject().put("ok", false).put("where", "server")
                .put("error", err.optJSONObject("error")?.optString("code")?.ifBlank { "browser_job_failed" } ?: "browser_job_failed")
                .put("message", msg.ifBlank { "The remote dialog action failed." })
        }
        val result = job.optJSONObject("result") ?: JSONObject()
        val lastText = result.optString("lastText").ifBlank { result.optJSONArray("texts")?.optString(0).orEmpty() }
        val parsed = runCatching { JSONObject(lastText) }.getOrNull()
        if (parsed != null && parsed.has("ok")) return parsed.put("where", "server")
        return JSONObject().put("ok", true).put("where", "server").put("answered", true).put("action", action)
    }

    override suspend fun click(ref: String?, selector: String?, text: String?): String {
        val sid = currentSessionId()
        val r = ref?.trim().orEmpty()
        if (r.isNotEmpty() && expectedRef(sid, r) == null && !looksLikeSelector(r)) return staleRefJson(r).toString()
        val sel = targetSelector(ref, selector)
        val action: JSONObject = if (sel != null) {
            JSONObject().put("type", "click").put("selector", sel)
        } else if (!text.isNullOrBlank()) {
            val script = "(()=>{const t=${JSONObject.quote(text.lowercase())};" +
                "const all=[...document.querySelectorAll('a,button,[role=button],[role=link],[role=option],input[type=submit],input[type=button],label,summary,[onclick],div,span')];" +
                "const lab=x=>String((x.getAttribute&&(x.getAttribute('aria-label')||x.innerText||x.value))||'').trim().toLowerCase();" +
                "const e=all.find(x=>lab(x)===t)||all.find(x=>lab(x).includes(t)&&lab(x).length<t.length+40);" +
                "if(!e)return {ok:false};e.scrollIntoView({block:'center'});e.click();" +
                "return {ok:true,label:(e.innerText||e.value||e.getAttribute('aria-label')||'').trim().slice(0,60),tag:e.tagName.toLowerCase()};})()"
            JSONObject().put("type", "script").put("script", script)
        } else return errJson("invalid_input", "click needs ref, selector or text")
        val job = runJob(sid, listOf(action))
        jobError(job)?.let { return it.toString() }
        val result = job.optJSONObject("result") ?: JSONObject()
        val lastText = result.optString("lastText").ifBlank { result.optJSONArray("texts")?.optString(0).orEmpty() }
        val parsed = runCatching { JSONObject(lastText) }.getOrNull()
        if (sel == null && parsed != null && parsed.has("ok") && !parsed.optBoolean("ok")) return errJson("not_found", "No element matched the visible text.")
        return JSONObject().put("ok", true).put("where", "server").put("sessionId", sid)
            .put("clicked", sel ?: text.orEmpty()).toString()
    }

    override suspend fun type(ref: String?, selector: String?, text: String, submit: Boolean): String {
        val sid = currentSessionId()
        val r = ref?.trim().orEmpty()
        if (r.isNotEmpty() && expectedRef(sid, r) == null && !looksLikeSelector(r)) return staleRefJson(r).toString()
        val sel = targetSelector(ref, selector) ?: return errJson("invalid_input", "Remote type needs a ref or selector.")
        val meta = if (r.isNotEmpty() && !looksLikeSelector(r)) expectedRef(sid, r) else null
        val reason = BrowserFill.forbiddenReason(null, null, sel, null, null, null)
            ?: meta?.let { BrowserFill.forbiddenReason(null, null, it.name, null, null, it.role) }
        if (reason != null) return errJson("forbidden_field", "browser_type never fills secret or payment fields ($reason). Use the vault.")
        val actions = mutableListOf(JSONObject().put("type", "type").put("selector", sel).put("text", text))
        if (submit) {
            val script = "(()=>{const e=document.querySelector(${JSONObject.quote(sel)})||document.activeElement||document.body;const k='Enter';" +
                "e.dispatchEvent(new KeyboardEvent('keydown',{key:k,bubbles:true}));if(e.tagName==='INPUT')e.dispatchEvent(new KeyboardEvent('keypress',{key:k,bubbles:true}));" +
                "e.dispatchEvent(new KeyboardEvent('keyup',{key:k,bubbles:true}));return 'submitted'})()"
            actions += JSONObject().put("type", "script").put("script", script)
        }
        val job = runJob(sid, actions)
        jobError(job)?.let { return it.toString() }
        return JSONObject().put("ok", true).put("where", "server").put("typed", true).put("submitted", submit).toString()
    }

    override suspend fun pressKey(key: String): String {
        val sid = currentSessionId()
        val k = JSONObject.quote(key)
        val script = "(()=>{const k=$k;const e=document.activeElement||document.body;" +
            "e.dispatchEvent(new KeyboardEvent('keydown',{key:k,bubbles:true}));if(k==='Enter'&&e.tagName==='INPUT')e.dispatchEvent(new KeyboardEvent('keypress',{key:k,bubbles:true}));" +
            "e.dispatchEvent(new KeyboardEvent('keyup',{key:k,bubbles:true}));return 'pressed'})()"
        val job = runJob(sid, listOf(JSONObject().put("type", "script").put("script", script)))
        jobError(job)?.let { return it.toString() }
        return JSONObject().put("ok", true).put("where", "server").put("key", key).toString()
    }

    override suspend fun waitFor(text: String, seconds: Int): Boolean {
        val job = runJob(currentSessionId(), listOf(JSONObject().put("type", "waitFor")
            .put("text", text).put("timeoutMs", seconds.coerceIn(1, 30) * 1000)))
        return jobError(job) == null
    }

    override suspend fun scroll(down: Boolean): String {
        val delta = if (down) "window.innerHeight" else "-window.innerHeight"
        val script = "(()=>{window.scrollBy(0,$delta);return 'scrolled'})()"
        val job = runJob(currentSessionId(), listOf(JSONObject().put("type", "script").put("script", script)))
        jobError(job)?.let { return it.toString() }
        return JSONObject().put("ok", true).put("where", "server").put("scrolled", down).toString()
    }

    override suspend fun back(): String {
        val job = runJob(currentSessionId(), listOf(JSONObject().put("type", "script").put("script", "(()=>{history.back();return 'back'})()")))
        jobError(job)?.let { return it.toString() }
        return JSONObject().put("ok", true).put("where", "server").put("back", true).toString()
    }

    override suspend fun hover(ref: String?, selector: String?): JSONObject {
        val sid = currentSessionId()
        val r = ref?.trim().orEmpty()
        if (r.isNotEmpty() && expectedRef(sid, r) == null && !looksLikeSelector(r)) return JSONObject().put("ok", false).put("error", "stale_ref").put("message", "Ref $r is stale; read the snapshot again.")
        val target = targetSelector(ref, selector)
            ?: return JSONObject().put("ok", false).put("error", "invalid_input").put("message", "ref or selector is required")
        val script = "(()=>{const e=document.querySelector(${JSONObject.quote(target)});if(!e)throw new Error('no match');" +
            "e.dispatchEvent(new MouseEvent('mouseover',{bubbles:true}));e.dispatchEvent(new MouseEvent('mouseenter',{bubbles:true}));return 'hovered'})()"
        val job = runJob(sid, listOf(JSONObject().put("type", "script").put("script", script)))
        jobError(job)?.let { return JSONObject().put("ok", false).put("where", "server").put("error", "browser_job_failed").put("message", it.toString()) }
        return JSONObject().put("ok", true).put("where", "server").put("hovered", true)
    }

    override suspend fun drag(fromRef: String?, toRef: String?, fromSelector: String?, toSelector: String?): JSONObject {
        val sid = currentSessionId()
        val fr = fromRef?.trim().orEmpty(); val tr = toRef?.trim().orEmpty()
        if (fr.isNotEmpty() && expectedRef(sid, fr) == null && !looksLikeSelector(fr)) return JSONObject().put("ok", false).put("error", "stale_ref").put("message", "Ref $fr is stale; read the snapshot again.")
        if (tr.isNotEmpty() && expectedRef(sid, tr) == null && !looksLikeSelector(tr)) return JSONObject().put("ok", false).put("error", "stale_ref").put("message", "Ref $tr is stale; read the snapshot again.")
        val from = targetSelector(fromRef, fromSelector)
        val to = targetSelector(toRef, toSelector)
        if (from == null || to == null) return JSONObject().put("ok", false).put("error", "invalid_input").put("message", "from and to ref/selector are required")
        val script = "(()=>{const a=document.querySelector(${JSONObject.quote(from)}),b=document.querySelector(${JSONObject.quote(to)});if(!a||!b)throw new Error('no match');" +
            "const d=(t,el)=>el.dispatchEvent(new DragEvent(t,{bubbles:true,cancelable:true}));d('dragstart',a);d('dragenter',b);d('dragover',b);d('drop',b);d('dragend',a);return 'dragged'})()"
        val job = runJob(sid, listOf(JSONObject().put("type", "script").put("script", script)))
        jobError(job)?.let { return JSONObject().put("ok", false).put("where", "server").put("error", "browser_job_failed").put("message", it.toString()) }
        return JSONObject().put("ok", true).put("where", "server").put("dragged", true)
    }

    // ---- sessions and takeover ----------------------------------------------------------------

    suspend fun listSessions(): JSONObject = request("GET", "/browser/sessions")

    suspend fun forget(sessionId: String): JSONObject {
        val id = sessionId.trim().ifEmpty { throw ServerException("invalid_input", "session_id is required.") }
        val res = request("DELETE", "/browser/sessions/${URLEncoder.encode(id, "UTF-8")}")
        RemoteTakeoverGrants.clear(id)
        if (cachedSessionId == id) { cachedSessionId = null; cachedOrigin = null }
        return res.put("forgotten", true).put("sessionId", id)
    }

    suspend fun startTakeover(sessionId: String, ttlSeconds: Int = 60): JSONObject {
        val id = sessionId.trim()
        if (id.isEmpty()) throw ServerException("invalid_input", "session_id is required.")
        val ttl = ttlSeconds.coerceIn(1, 300)
        val res = request("POST", "/browser/sessions/${URLEncoder.encode(id, "UTF-8")}/takeover", JSONObject().put("ttlSeconds", ttl))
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
        }
    }

    companion object {
        private val sharedBackends = java.util.concurrent.ConcurrentHashMap<String, RemoteBrowserBackend>()

        /** One backend per linked server so browser_open and the follow-up tools share the active session. */
        fun shared(link: ServerLink): RemoteBrowserBackend {
            val key = "${link.url.orEmpty()}|${link.token.orEmpty()}"
            return sharedBackends.getOrPut(key) { RemoteBrowserBackend(link) }
        }

        /** The backend with a cached server session for this link, if any; null means the phone browser should be used. */
        fun active(link: ServerLink): RemoteBrowserBackend? {
            if (!link.configured) return null
            val key = "${link.url.orEmpty()}|${link.token.orEmpty()}"
            return sharedBackends[key]?.takeIf { it.cachedSessionId != null }
        }

        fun clearShared() { sharedBackends.clear() }
    }

    /**
     * Human input for a remote session while a takeover grant is active. Without an active grant (never started,
     * stopped, expired or a different grant) it is rejected locally and never forwarded.
     */
    suspend fun sendTakeoverInput(sessionId: String, grantId: String?, action: JSONObject): JSONObject {
        val active = RemoteTakeoverGrants.active(sessionId, clock())
            ?: return JSONObject().put("ok", false).put("error", "input_grant_required").put("message", "No active takeover grant for this session; input was rejected.")
        if (!grantId.isNullOrBlank() && grantId != active.grantId)
            return JSONObject().put("ok", false).put("error", "binding_mismatch").put("message", "Input grant does not match the active takeover for this session.")
        val sender = inputSender ?: return JSONObject().put("ok", false).put("error", "input_stream_unavailable").put("message", "No active stream is attached to forward input.")
        val result = sender(sessionId, active.grantId, action)
        if (result.optBoolean("ok", true)) return result.put("ok", true)
        return JSONObject().put("ok", false)
            .put("error", result.optString("error").ifBlank { "input_stream_unavailable" })
            .put("message", result.optString("message").ifBlank { "The remote browser stream rejected the input." })
    }
}
