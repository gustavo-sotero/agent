package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.agent.AskOptions
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.agent.MemoryRules
import com.past9.phoneaos.browser.BrowserEngine
import com.past9.phoneaos.browser.BrowserService
import com.past9.phoneaos.browser.SiteAdapt
import com.past9.phoneaos.browser.SiteCatalog
import com.past9.phoneaos.browser.SiteHealth
import com.past9.phoneaos.App
import kotlinx.coroutines.async
import org.json.JSONArray
import org.json.JSONObject

/** The browser tools share one backend: phone WebView by default, or the active remote server session when chosen. */
abstract class BrowserTool(
    protected val context: Context,
    protected val remoteProvider: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null,
) : Tool {
    // Each agent drives its own browser, so helpers can browse in parallel without fighting.
    protected suspend fun engine(ctx: ToolContext): BrowserEngine =
        BrowserService.await(context, ctx.agentLabel, profiles().firstOrNull { it.equals(lastProfile[ctx.agentLabel], true) } ?: profiles().first())

    /** The remote backend when a server session is active for this agent; null keeps the phone browser path. */
    protected fun remote(): com.past9.phoneaos.server.RemoteBrowserBackend? {
        val injected = remoteProvider?.invoke()
        if (injected != null) return injected.takeIf { it.cachedSessionId != null }
        val link = runCatching { com.past9.phoneaos.server.ServerLink(App.graph(context).settings) }.getOrNull() ?: return null
        if (!link.configured || !link.flag("remote_browser")) return null
        return com.past9.phoneaos.server.RemoteBrowserBackend.active(link)
    }

    companion object {
        /** Which browser profile each agent last chose with browser_open. */
        val lastProfile = java.util.concurrent.ConcurrentHashMap<String, String>()
        var profiles: () -> List<String> = { listOf("Personal") }
    }
}

class BrowserOpenTool(c: Context, private val remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c) {
    override val spec = ToolSpec("browser_open", "Open a URL in your own background browser (a real phone browser that keeps working while the user is in other apps). Returns the page outline with numbered elements. It works out by itself how the site wants to be opened: if the site turns the browser away it retries as the other kind of browser (phone or desktop), remembers what worked for that site, and tells you what it saw. If it still can't get in, you get a diagnosis with the next steps. Pick a profile (the user's browser accounts, e.g. Personal or Work) when it matters which account is signed in. Set where to 'server' to use the optional persistent server browser instead of the phone (requires a connected personal server with the Navegador remoto flag enabled; without one or with the flag off it opens on the phone and says so).",
        schema(listOf("url"), "url" to str("URL or domain"), "profile" to str("Browser profile name; default is the first one"),
            "desktop" to bool("Force a desktop (true) or phone (false) browser for this site. Leave it out and the app decides from what it has learned about the site; it stays on for later pages until you pass false."),
            "where" to enumOf("Where to run the browser: phone (default) or server (optional server browser; falls back to phone with an explanation when no server is configured)", "phone", "server")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val url = input.optString("url")
        val wantProfile = input.optString("profile").takeIf { it.isNotBlank() }
        val link = runCatching { com.past9.phoneaos.server.ServerLink(App.graph(context).settings) }.getOrNull()
        val serverConfigured = remoteBackend?.let { runCatching { it()?.configured == true }.getOrDefault(false) } ?: (link?.configured == true)
        val flagEnabled = if (remoteBackend != null) true else link?.flag("remote_browser") == true
        val decision = if (input.has("where")) com.past9.phoneaos.browser.BrowserWhere.decide(input.optString("where"), serverConfigured, flagEnabled)
            else com.past9.phoneaos.browser.BrowserWhere.Decision(false, "phone", null)
        if (decision.useServer) {
            val backend = remoteBackend?.invoke() ?: link?.let { com.past9.phoneaos.server.RemoteBrowserBackend.shared(it) }
                ?: return JSONObject().put("error", JSONObject().put("code", "server_not_configured").put("message", "No personal server is configured.")).toString()
            val id = ctx.activity("Browsing $url on the server", JSONObject().put("tool", "browser").put("where", "server"))
            val result = try { backend.open(url, wantProfile) } catch (e: com.past9.phoneaos.server.ServerException) {
                return JSONObject().put("error", JSONObject().put("code", e.code).put("message", e.message.orEmpty())).toString()
            }
            ctx.updateActivity(id, "Opened $url on the server browser", JSONObject().put("tool", "browser").put("where", "server").put("url", url))
            return result
        }
        wantProfile?.let { want -> profiles().firstOrNull { it.equals(want, true) }?.let { lastProfile[ctx.agentLabel] = it } }
        val id = ctx.activity("Browsing $url", JSONObject().put("tool", "browser"))
        val e = engine(ctx)
        val opened = SiteAdapt.open(e.port, SiteCatalog(App.graph(context).settings), url, if (input.has("desktop")) input.optBoolean("desktop") else null)
        val p = e.page.value
        ctx.updateActivity(id, (if (opened.verdict.ok) "Opened " else "Refused: ") + p.title.ifBlank { p.url }, JSONObject().put("tool", "browser").put("url", p.url))
        return (decision.note?.let { "$it\n" } ?: "") + opened.notes + e.snapshot() + siteFactsNote(context, p.url)
    }
}

/** Facts remembered in memory for exactly the current page's site origin (max 5), never another site's. */
private suspend fun siteFactsNote(context: Context, url: String): String {
    if (url.isBlank()) return ""
    val rows = runCatching { App.graph(context).db.memory().list() }.getOrDefault(emptyList())
    return com.past9.phoneaos.agent.MemoryRules.siteFactsBlock(rows, url)?.let { "\n\n$it" }.orEmpty()
}

/** Find out how a site behaves in this browser before anyone builds on it, and remember it. */
class SiteProbeTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("site_probe", "Find out how a site behaves in this browser before you build anything on it, or when it misbehaves. Loads it as a phone browser and as a desktop browser, reads each result for signs of a refusal (HTTP block, 'unsupported browser', captcha wall, empty page, refused sign-in), remembers which way works, and reports both. The result is kept in the site catalog, so browser_open starts the right way from then on. Does not sign in or change anything on the site.",
        schema(listOf("url"), "url" to str("URL or domain")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val url = input.optString("url").trim().ifEmpty { return "No URL." }
        val id = ctx.activity("Checking how $url behaves", JSONObject().put("tool", "browser"))
        val e = engine(ctx); val catalog = SiteCatalog(App.graph(context).settings)
        val before = e.desktop
        val results = listOf(false, true).map { desktop ->
            e.setDesktop(desktop)
            val l = e.port.load(url); desktop to SiteHealth.assess(l.status, l.error, l.title, l.text)
        }
        val best = results.firstOrNull { it.second.ok }
        e.setDesktop(best?.first ?: before)
        if (best != null) catalog.record(url, best.first, "works", results.firstOrNull { !it.second.ok }?.let { "as a ${if (it.first) "desktop" else "phone"} browser: ${it.second.refusal.label}" }.orEmpty())
        else catalog.record(url, before, "refused", results.first().second.refusal.label)
        ctx.updateActivity(id, if (best != null) "$url works as a ${if (best.first) "desktop" else "phone"} browser" else "$url refuses this browser", JSONObject().put("tool", "browser"))
        return buildString {
            results.forEach { (d, v) -> appendLine("As a ${if (d) "desktop" else "phone"} browser: ${v.refusal.label}${if (v.evidence.isNotBlank()) " (\"${v.evidence}\")" else ""}") }
            if (best != null) append("Result: use a ${if (best.first) "desktop" else "phone"} browser for this site. Remembered; browser_open will do it by itself. The browser is on the page now.")
            else append(SiteAdapt.diagnosis(results.first().second, listOf("phone", "desktop"), url))
        }
    }
}

/** What the app has learned about how sites behave in its browser, so an agent is told instead of finding out the hard way. */
class SiteCatalogTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("site_catalog", "What the app has already learned about how sites behave in its browser (which sites need a desktop browser, which refused it and why). Give a url for one site, or nothing for everything known. It fills in by itself as the browser opens sites.",
        schema(emptyList(), "url" to str("Optional: one site")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val catalog = SiteCatalog(App.graph(context).settings)
        val url = input.optString("url").trim()
        if (url.isNotEmpty()) return catalog.get(url)?.line() ?: "Nothing learned about ${SiteCatalog.siteOf(url) ?: url} yet. site_probe it, or just browser_open it and it will be learned."
        return catalog.list().joinToString("\n") { it.line() }.ifBlank { "Nothing learned yet. It fills in as sites are opened." }
    }
}

class BrowserReadTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_read", "Re-read the current page: URL, stable element refs, visible text and (on the same page) a compact diff against the previous read. Refs are not renumbered between reads; a disappeared ref is stale and needs a fresh read. Includes up to 5 memory facts saved for this exact site origin.", schema(
        emptyList(), "mode" to enumOf("auto (diff on the same page, full otherwise), diff or full", "auto", "diff", "full"), "maxChars" to com.past9.phoneaos.agent.int("Maximum characters to return")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val maxChars = input.optInt("maxChars", 14_000).coerceIn(500, 30_000)
        val mode = input.optString("mode", "auto").ifBlank { "auto" }
        val r = remote()
        if (r != null) {
            val raw = r.snapshot(mode, maxChars)
            val facts = siteFactsNote(context, r.cachedOrigin ?: "").trim()
            if (facts.isEmpty()) return raw
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return raw + "\n\n" + facts
            return o.put("site_facts", facts).toString()
        }
        val e = engine(ctx)
        val raw = e.snapshotResult(mode, maxChars)
        val facts = siteFactsNote(context, e.page.value.url).trim()
        if (facts.isEmpty()) return raw
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return raw + "\n\n" + facts
        return o.put("site_facts", facts).toString()
    }
}

class BrowserDialogTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_dialog", "Answer a JavaScript alert, confirm or prompt that is waiting on the page (it never blocks the page and is auto-dismissed after 30 s). action accept or dismiss; promptText only for a prompt dialog and only when accepting.", schema(
        listOf("action"), "action" to enumOf("accept or dismiss", "accept", "dismiss"), "promptText" to str("Text to return for a prompt dialog when accepting")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val action = input.optString("action"); val prompt = input.optString("promptText").takeIf { input.has("promptText") }
        val r = remote()?.dialog(action, prompt) ?: engine(ctx).dialog(action, prompt)
        if (r.optBoolean("ok")) ctx.activity("Answered a page dialog ($action)", JSONObject().put("tool", "browser"))
        return r.toString()
    }
}

class BrowserClickTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_click", "Click an element: by its [number] from the outline (preferred), a CSS selector, or its visible text.",
        schema(emptyList(), "ref" to str("Element number from the outline"), "selector" to str("CSS selector"), "text" to str("Visible text")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val ref = input.optString("ref").ifBlank { null }; val sel = input.optString("selector").ifBlank { null }; val text = input.optString("text").ifBlank { null }
        val r = remote()
        if (r != null) {
            val raw = r.click(ref, sel, text)
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
            if (o.optBoolean("ok", true)) {
                ctx.activity("Clicked ${text ?: ref ?: sel ?: "an element"}", JSONObject().put("tool", "browser"))
                o.put("snapshot", r.snapshot("full", 8000))
            }
            return o.toString()
        }
        val e = engine(ctx)
        val out = e.click(ref, sel, text)
        ctx.activity("Clicked ${text ?: out.removePrefix("clicked ").take(50)}", JSONObject().put("tool", "browser"))
        if (out.trimStart().startsWith("{")) return out
        return out + "\n\n" + e.snapshot(8_000)
    }
}

class BrowserTypeTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_type", "Type text into a field (by [number], selector, or the focused field). Set submit to press Enter.",
        schema(listOf("text"), "text" to str("What to type"), "ref" to str("Element number"), "selector" to str("CSS selector"), "submit" to bool("Press Enter after")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val ref = input.optString("ref").ifBlank { null }; val sel = input.optString("selector").ifBlank { null }
        val text = input.optString("text"); val submit = input.optBoolean("submit")
        val r = remote()
        if (r != null) {
            val raw = r.type(ref, sel, text, submit)
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
            if (o.optBoolean("ok", true)) {
                ctx.activity("Typed into the page", JSONObject().put("tool", "browser"))
                if (submit) o.put("snapshot", r.snapshot("full", 8000))
            }
            return o.toString()
        }
        val e = engine(ctx)
        val out = e.type(ref, sel, text, submit)
        ctx.activity("Typed into the page", JSONObject().put("tool", "browser"))
        if (out.trimStart().startsWith("{")) return out
        return out + if (submit) "\n\n" + e.snapshot(8_000) else ""
    }
}

class BrowserFillTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_fill", "Fill up to 16 visible non-secret fields in one validated pass: each field is {ref, value} using the [number] from the page outline. It never submits the form (submit:true is refused) and refuses password, one-time-code/OTP and payment/card fields. Returns which refs were filled, uncertain or refused. Review the page after, then click any button yourself.",
        schema(listOf("fields"), "fields" to JSONObject().put("type", "array").put("description", "Fields to fill, at most 16, values up to 16 KiB total")
            .put("items", JSONObject().put("type", "object")
                .put("properties", JSONObject().put("ref", str("Element number from the outline")).put("value", str("Text to fill")))
                .put("required", org.json.JSONArray(listOf("ref", "value")))),
            "submit" to bool("Must be false or omitted; browser_fill never submits")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val check = com.past9.phoneaos.browser.BrowserFill.validate(input)
        if (check is com.past9.phoneaos.browser.BrowserFill.Check.Invalid) {
            return JSONObject().put("error", JSONObject().put("code", check.error.code).put("message", check.error.message)).toString()
        }
        val fields = (check as com.past9.phoneaos.browser.BrowserFill.Check.Ok).fields
        val r = remote()
        if (r != null) {
            val raw = r.fill(input)
            val res = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
            if (res.optBoolean("ok", true)) {
                ctx.activity("Filled ${res.optJSONArray("filled")?.length() ?: 0} fields", JSONObject().put("tool", "browser"))
                res.put("snapshot", r.snapshot("full", 8000))
            }
            return res.toString()
        }
        val e = engine(ctx)
        val result = e.fill(fields)
        ctx.activity("Filled ${result.optJSONArray("filled")?.length() ?: 0} fields", JSONObject().put("tool", "browser"))
        result.put("snapshot", e.snapshot(8_000))
        return result.toString()
    }
}

class BrowserScriptTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_script", "Run a bounded browser sequence in one call (at most 20 steps) and get one final snapshot. Steps: navigate, click, type, press, selectOption, setChecked, waitFor, evaluate (read-only DOM expression only). Stops on the first error and reports completedSteps and the failing step. Type steps obey the same forbidden password/OTP/payment field rules as browser_fill.", schema(
        listOf("steps"), "steps" to JSONObject().put("type", "array").describe("Steps; max 20"),
        "stopOnError" to bool("Always true; kept for readability")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val check = com.past9.phoneaos.browser.BrowserScript.validate(input)
        if (check is com.past9.phoneaos.browser.BrowserScript.Check.Invalid) return JSONObject().put("ok", false).put("error", JSONObject().put("code", check.code).put("message", check.message)).toString()
        val steps = (check as com.past9.phoneaos.browser.BrowserScript.Check.Ok).steps
        val remote = remote()
        if (remote != null) {
            val raw = remote.script(input)
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
            if (o.optBoolean("ok") && !o.has("snapshot")) o.put("snapshot", remote.snapshot("full", 8000))
            if (o.optBoolean("ok")) ctx.activity("Ran a ${o.optInt("completedSteps", steps.size)}-step browser sequence", JSONObject().put("tool", "browser"))
            return o.toString()
        }
        val e = engine(ctx)
        suspend fun err(step: Int, code: String, message: String): String = JSONObject().put("ok", false).put("completedSteps", step)
            .put("error", JSONObject().put("step", step).put("code", code).put("message", message)).put("snapshot", e.snapshot(8_000)).toString()
        var done = 0
        e.scriptedFlowActive = true
        try {
            for (s in steps) {
            val a = s.args
            val failure: Pair<String, String>? = when (s.op) {
                "navigate" -> { e.goto(a.optString("url")); null }
                "click" -> {
                    val r = e.click(a.optString("ref").ifBlank { null }, a.optString("selector").ifBlank { null }, a.optString("text").ifBlank { null })
                    structuredToolError(r) ?: if (r == "no match" || r.startsWith("that ")) "not_found" to r else null
                }
                "type" -> {
                    val ref = a.optString("ref").ifBlank { null }
                    val sel = a.optString("selector").ifBlank { null }
                    val targetError: Pair<String, String>? = when {
                        ref != null -> {
                            val one = JSONObject().put("ref", ref).put("value", a.optString("text"))
                            val f = com.past9.phoneaos.browser.BrowserFill.validate(JSONObject().put("fields", JSONArray().put(one)))
                            if (f is com.past9.phoneaos.browser.BrowserFill.Check.Invalid) "forbidden_field" to f.error.message else null
                        }
                        sel != null -> com.past9.phoneaos.browser.BrowserFill.forbiddenReason("text", null, sel, sel, null, null)?.let {
                            "forbidden_field" to "browser_script never types into secret or payment fields ($it)."
                        }
                        else -> "invalid_input" to "type needs ref or selector."
                    }
                    if (targetError != null) targetError else {
                        val r = e.type(ref, sel, a.optString("text"), false)
                        structuredToolError(r) ?: if (r == "no match") "not_found" to r else null
                    }
                }
                "press" -> { val r = e.pressKey(a.optString("key", "Enter")); if (r.startsWith("no match") || r.contains("unsupported")) "failed" to r else null }
                "selectOption" -> { val r = e.selectOption(a.optString("ref").ifBlank { null }, a.optString("selector").ifBlank { null }, a.optString("value").ifBlank { null }, a.optString("label").ifBlank { null }); if (r.optBoolean("ok")) null else (r.optString("error", "failed")) to r.optString("message", "select failed") }
                "setChecked" -> { val r = e.setChecked(a.optString("ref").ifBlank { null }, a.optString("selector").ifBlank { null }, a.optBoolean("checked")); if (r.optBoolean("ok")) null else (r.optString("error", "failed")) to r.optString("message", "check failed") }
                "waitFor" -> { if (e.waitForText(a.optString("text"), a.optInt("seconds", 15).coerceIn(1, 30))) null else "timeout" to "Text did not appear: ${a.optString("text")}" }
                "evaluate" -> { val r = e.js(a.optString("expr")); if (r == "timeout" || r.startsWith("ERR ")) "failed" to r.take(300) else null }
                else -> "invalid_input" to "unknown op"
            }
            if (failure != null) return err(done, failure.first, failure.second)
            done++
            }
        } finally {
            e.scriptedFlowActive = false
        }
        ctx.activity("Ran a $done-step browser sequence", JSONObject().put("tool", "browser"))
        return JSONObject().put("ok", true).put("completedSteps", done).put("snapshot", e.snapshot(8_000)).toString()
    }
    private fun JSONObject.describe(d: String): JSONObject = put("description", d)

    private fun structuredToolError(r: String): Pair<String, String>? {
        val t = r.trim()
        if (!t.startsWith("{")) return null
        val o = runCatching { JSONObject(t) }.getOrNull() ?: return null
        if (o.optBoolean("ok", true)) return null
        val err = o.optJSONObject("error")
        val code = err?.optString("code")?.takeIf { it.isNotBlank() } ?: o.optString("error").takeIf { it.isNotBlank() } ?: return null
        return code to (err?.optString("message") ?: o.optString("message"))
    }
}

class BrowserSelectTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_select", "Choose an option in a <select> dropdown by value or visible label. Give ref from the outline or a CSS selector. Returns the selected option.",
        schema(emptyList(), "ref" to str("Element number from the outline"), "selector" to str("CSS selector"), "value" to str("Option value"), "label" to str("Visible option label")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val ref = input.optString("ref").ifBlank { null }; val selector = input.optString("selector").ifBlank { null }
        com.past9.phoneaos.browser.BrowserInteract.targetError(ref, selector)?.let { return errJson(it) }
        val value = input.optString("value").ifBlank { null }; val label = input.optString("label").ifBlank { null }
        com.past9.phoneaos.browser.BrowserInteract.selectError(value, label)?.let { return errJson(it) }
        val r = remote()
        if (r != null) {
            val res = r.select(ref, selector, value, label)
            if (res.optBoolean("ok")) { ctx.activity("Selected an option", JSONObject().put("tool", "browser")); res.put("snapshot", r.snapshot("full", 6000)) }
            return res.toString()
        }
        val e = engine(ctx)
        val res = e.selectOption(ref, selector, value, label)
        if (res.optBoolean("ok")) ctx.activity("Selected an option", JSONObject().put("tool", "browser"))
        res.put("snapshot", e.snapshot(6_000))
        return res.toString()
    }
    private fun errJson(codeMessage: String): String {
        val (code, message) = codeMessage.split(":", limit = 2).let { it[0].trim() to it.getOrElse(1) { "" }.trim() }
        return JSONObject().put("ok", false).put("error", code).put("message", message).toString()
    }
}

class BrowserCheckTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_check", "Tick or untick a checkbox, or choose a radio button, by ref or selector. Returns the resulting checked state.",
        schema(listOf("checked"), "ref" to str("Element number from the outline"), "selector" to str("CSS selector"), "checked" to bool("true to tick/select, false to untick")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val ref = input.optString("ref").ifBlank { null }; val selector = input.optString("selector").ifBlank { null }
        com.past9.phoneaos.browser.BrowserInteract.targetError(ref, selector)?.let { return JSONObject().put("ok", false).put("error", "invalid_input").put("message", it).toString() }
        if (!input.has("checked")) return JSONObject().put("ok", false).put("error", "invalid_input").put("message", "checked is required (true or false).").toString()
        val checked = input.optBoolean("checked")
        val r = remote()
        if (r != null) {
            val res = r.check(ref, selector, checked)
            if (res.optBoolean("ok")) { ctx.activity(if (checked) "Checked a control" else "Unchecked a control", JSONObject().put("tool", "browser")); res.put("snapshot", r.snapshot("full", 6000)) }
            return res.toString()
        }
        val e = engine(ctx)
        val res = e.setChecked(ref, selector, checked)
        if (res.optBoolean("ok")) ctx.activity(if (checked) "Checked a control" else "Unchecked a control", JSONObject().put("tool", "browser"))
        res.put("snapshot", e.snapshot(6_000))
        return res.toString()
    }
}

class BrowserHoverTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_hover", "Move the pointer over an element (reveals hover menus and tooltips), by ref or selector.",
        schema(emptyList(), "ref" to str("Element number from the outline"), "selector" to str("CSS selector")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val ref = input.optString("ref").ifBlank { null }; val selector = input.optString("selector").ifBlank { null }
        com.past9.phoneaos.browser.BrowserInteract.targetError(ref, selector)?.let { return JSONObject().put("ok", false).put("error", "invalid_input").put("message", it).toString() }
        val r = remote()
        if (r != null) {
            val res = r.hover(ref, selector)
            if (res.optBoolean("ok")) res.put("snapshot", r.snapshot("full", 6000))
            return res.toString()
        }
        val e = engine(ctx)
        val res = e.hover(ref, selector)
        res.put("snapshot", e.snapshot(6_000))
        return res.toString()
    }
}

class BrowserDragTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_drag", "Drag one element onto another: give fromRef/toRef or fromSelector/toSelector. Dispatches pointer and drag events.",
        schema(emptyList(), "fromRef" to str("Element to drag"), "toRef" to str("Drop target"), "fromSelector" to str("CSS selector to drag"), "toSelector" to str("CSS selector of drop target")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val fr = input.optString("fromRef").ifBlank { null }; val tr = input.optString("toRef").ifBlank { null }
        val fs = input.optString("fromSelector").ifBlank { null }; val ts = input.optString("toSelector").ifBlank { null }
        com.past9.phoneaos.browser.BrowserInteract.dragError(fr, tr, fs, ts)?.let { return JSONObject().put("ok", false).put("error", "invalid_input").put("message", it).toString() }
        val r = remote()
        if (r != null) {
            val res = r.drag(fr, tr, fs, ts)
            if (res.optBoolean("ok")) { ctx.activity("Dragged an element", JSONObject().put("tool", "browser")); res.put("snapshot", r.snapshot("full", 6000)) }
            return res.toString()
        }
        val e = engine(ctx)
        val res = e.drag(fr, tr, fs, ts)
        if (res.optBoolean("ok")) ctx.activity("Dragged an element", JSONObject().put("tool", "browser"))
        res.put("snapshot", e.snapshot(6_000))
        return res.toString()
    }
}

class BrowserKeyTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_press_key", "Press a key in the page: Enter, Tab or Escape.", schema(listOf("key"), "key" to enumOf("Key", "Enter", "Tab", "Escape")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val key = input.optString("key", "Enter")
        val r = remote()
        if (r != null) {
            val raw = r.pressKey(key)
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
            if (o.optBoolean("ok", true)) o.put("snapshot", r.snapshot("full", 8000))
            return o.toString()
        }
        val e = engine(ctx); return e.pressKey(key) + "\n\n" + e.snapshot(8_000)
    }
}

class BrowserWaitTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_wait_for", "Wait until the page shows some text (up to 30 seconds), for slow pages and sign-in steps.",
        schema(listOf("text"), "text" to str("Text to wait for"), "seconds" to com.past9.phoneaos.agent.int("Max seconds, default 15")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val text = input.optString("text"); val seconds = input.optInt("seconds", 15).coerceIn(1, 30)
        val r = remote()
        if (r != null) {
            val ok = r.waitFor(text, seconds)
            return (if (ok) "It's there." else "Didn't appear in time.") + "\n\n" + r.snapshot("full", 8000)
        }
        val e = engine(ctx); val ok = e.waitForText(text, seconds)
        return (if (ok) "It's there." else "Didn't appear in time.") + "\n\n" + e.snapshot(8_000)
    }
}

class BrowserScrollTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_scroll", "Scroll the page down (or up) one screen and return the new outline.", schema(emptyList(), "up" to bool("Scroll up instead")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val r = remote()
        if (r != null) { r.scroll(!input.optBoolean("up")); return r.snapshot("full", 8000) }
        val e = engine(ctx); e.scroll(!input.optBoolean("up")); return e.snapshot(8_000)
    }
}

class BrowserBackTool(c: Context, remoteBackend: (() -> com.past9.phoneaos.server.RemoteBrowserBackend?)? = null) : BrowserTool(c, remoteBackend) {
    override val spec = ToolSpec("browser_back", "Go back one page.", schema())
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val r = remote()
        if (r != null) { r.back(); return r.snapshot("full", 8000) }
        val e = engine(ctx); e.back(); return e.snapshot(8_000)
    }
}

class BrowserScreenshotTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("browser_show_user", "Show the user a screenshot of the page in the chat (for receipts, results, things they should see).",
        schema(emptyList(), "caption" to str("One line saying what it shows")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val f = engine(ctx).screenshot() ?: return "Screenshot failed"
        ctx.activity(input.optString("caption").ifBlank { "Screenshot" }, JSONObject().put("tool", "browser").put("image", f.absolutePath))
        return "Shown to the user. You can see it too:\n[[image:${f.absolutePath}]]"
    }
}

/** The agent looks at the page itself (layouts, images, captchas, charts) without bothering the user. */
class BrowserLookTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("browser_look", "Take a screenshot of the current page for YOURSELF to look at (when text isn't enough: images, layouts, maps, charts, a button you can't find).", schema())
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val f = engine(ctx).screenshot() ?: return "Screenshot failed"
        return "Here is the page:\n[[image:${f.absolutePath}]]"
    }
}

class BrowserHandoffTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("browser_handoff", "When a page needs a human (sign-in, captcha, 2FA code, consent), hand the browser to the user and wait until they say they are done.",
        schema(listOf("reason"), "reason" to str("What they need to do, one line")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        // Only an already-open, exact owner/profile browser can be handed over: never create one, never fall back.
        val owner = ctx.agentLabel
        val profile = profiles().firstOrNull { it.equals(lastProfile[owner], true) } ?: profiles().firstOrNull() ?: "Personal"
        val e = BrowserService.existing(owner, profile) ?: return "failed: no browser is open for $owner/$profile. Open the page with browser_open first."
        val url = e.page.value.url
        val parsed = com.past9.phoneaos.browser.BrowserUrl.parse(url)
        if (parsed !is com.past9.phoneaos.browser.BrowserUrl.Ok) return "failed: the browser is not on an http(s) page yet. Open the page first."
        val host = runCatching { java.net.URI(parsed.url).host }.getOrNull()?.lowercase()
        if (host.isNullOrBlank()) return "failed: the page address has no host to hand over."
        val reason = input.optString("reason").trim().ifBlank { "This page needs you." }
        val question = "$reason Open the browser, do it, then tap Done."
        val target = com.past9.phoneaos.browser.BrowserHandoffTarget(
            engineKey = com.past9.phoneaos.browser.BrowserHandoffNav.engineKey(owner, profile),
            owner = owner, profile = profile, url = parsed.url, host = host, question = question,
        )
        if (!com.past9.phoneaos.browser.BrowserHandoffNav.shared.claim(target)) return "failed: another browser handoff is already open. Finish that one first."
        e.setHandoffTab(true)
        try {
            // No notification of its own: a helper's handoff reaches the user only if the main agent forwards it (and that notifies).
            val a = ctx.ask(question, com.past9.phoneaos.browser.BrowserHandoffNav.HANDOFF_OPTIONS)
            return when (a) { null -> "No one is around to help right now."; "Skip" -> "The user skipped it."; AskOptions.NO -> AskOptions.TURNED_DOWN; else -> "The user says they are done. Read the page to check." }
        } finally {
            com.past9.phoneaos.browser.BrowserHandoffNav.shared.clear(target)
            e.setHandoffTab(false)
        }
    }
}

class BrowserUploadTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("browser_upload", "Upload a file from the phone into the page: give the file's path, and the upload button or file field (by [number], selector or text). Works with your workspace files (run_code output), documents the user attached in chat, and photos. Tip: if you can't read a file well yourself, upload it to a site that can (e.g. gemini.google.com, signed in) and ask there.",
        schema(listOf("path"), "path" to str("Full path, or a path inside your workspace"), "ref" to str("Element number from the outline"), "selector" to str("CSS selector"), "text" to str("Visible text of the upload button")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val raw = input.optString("path")
        val ws = java.io.File(context.filesDir, "workspace")
        val f = listOf(java.io.File(raw), java.io.File(ws, raw), java.io.File(ws, "attachments/$raw")).firstOrNull { it.isFile }
            ?: return "No such file: $raw. Files in your workspace: " + ws.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }.take(30).joinToString { it.relativeTo(ws).path }
        val e = engine(ctx)
        val before = e.uploadsServed
        e.pendingUpload = listOf(android.net.Uri.fromFile(f))
        val ref = input.optString("ref").ifBlank { null }; val sel = input.optString("selector").ifBlank { null }; val txt = input.optString("text").ifBlank { null }
        e.click(ref, sel ?: if (ref == null && txt == null) "input[type=file]" else null, txt)
        repeat(20) { if (e.uploadsServed > before) return "Uploaded ${f.name} (${f.length() / 1024} KB). Read the page to confirm it was accepted.".also { ctx.activity("Uploaded ${f.name}", JSONObject().put("tool", "browser")) }; kotlinx.coroutines.delay(200) }
        e.pendingUpload = null
        return "That click didn't open a file picker. Find the real upload button or the input[type=file] in the outline and try again."
    }
}

fun browserTools(c: Context): List<Tool> = listOf(BrowserUploadTool(c), BrowserOpenTool(c), SiteProbeTool(c), SiteCatalogTool(c), BrowserReadTool(c), BrowserDialogTool(c), BrowserClickTool(c), BrowserTypeTool(c), BrowserFillTool(c), BrowserScriptTool(c), BrowserSelectTool(c), BrowserCheckTool(c), BrowserHoverTool(c), BrowserDragTool(c), BrowserKeyTool(c), BrowserWaitTool(c), BrowserScrollTool(c), BrowserBackTool(c), BrowserScreenshotTool(c), BrowserLookTool(c), BrowserHandoffTool(c), BrowserEvalTool(c), BrowserNetworkTool(c), BrowserConsoleTool(c), BrowserCallVoiceTool(c), PlaceWhatsAppCallTool(c))

/** The agent's own voice in a WhatsApp Web call it places in this browser (the call audio bridge). Off unless the user switched it on. */
class BrowserCallVoiceTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("browser_call_voice", "Speak in a WhatsApp Web voice call placed in this browser, with a live voice that listens and answers. Works only when the user switched on 'Let the agent speak in WhatsApp calls' in Settings > Browser, on web.whatsapp.com. To place a whole call in one step use place_whatsapp_call instead. By hand: open the chat, action 'start' with who you are calling and why, THEN press the voice call button from page script (browser_eval, element.click(); a tap does not start it); 'status' gives a short summary (state, how a call placed with place_whatsapp_call is going or went, who or what ended it with signs and notes, duration, the last timeline events, counter totals, how long the transcript is), and with part it gives one whole part of the call's story: 'transcript', 'timeline' (seconds since the answer), 'counters' (every 5 seconds), 'errors', 'ended' or 'page'; a long part comes in pages (when more is true, ask again with from = next). The story stays readable after the call until the next one. No answer of this tool is longer than 10,000 characters. After you hang up in the page, 'stop' ends the voice and saves the words to the chat. Calling someone goes out in the user's name: get request_approval first. This phone's own microphone and speaker are not used.",
        schema(listOf("action"), "action" to enumOf("What to do", "start", "status", "stop"), "peer" to str("Who is being called, by name (for start). Left out: the name of the chat that is open"), "goal" to str("Why you are calling and what to say, in a sentence or two (for start)"),
            "min_seconds" to com.past9.phoneaos.agent.int("For start: the conversation must last at least this many seconds after the answer; before that the voice's own end of the call is not carried out. Default 0: it ends when it is done"),
            "part" to enumOf("For status: one whole part instead of the summary", "summary", "transcript", "timeline", "counters", "errors", "ended", "page"),
            "from" to com.past9.phoneaos.agent.int("For status with part: where the page starts (the 'next' of the page before). Default 0")))
    private companion object {
        /** The name on the chat that is open in WhatsApp Web. */
        const val OPEN_CHAT_NAME = "(function(){var h=document.querySelector('#main header');if(!h)return '';var s=h.querySelector('span[dir=auto]');return String((s&&s.innerText)||'').trim().slice(0,80)})()"
    }
    /** Whatever this says, it fits in a tool result ([com.past9.phoneaos.browser.CallReport.OUT_MAX]). */
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = com.past9.phoneaos.browser.CallReport.cap(answer(input, ctx))

    private suspend fun answer(input: JSONObject, ctx: ToolContext): String {
        val e = engine(ctx)
        val b = e.ensureCallBridge() ?: return if (App.graph(context).settings.callBridgeOn()) "This phone's browser is too old for the call voice (Android System WebView needs an update)."
        else "The call voice is off. The user turns it on in Settings > Browser > Let the agent speak in WhatsApp calls. Ask them; do not work around it."
        return when (input.optString("action")) {
            "start" -> {
                if (e.callRun?.isActive == true) return "A call placed with place_whatsapp_call is running. Check it with action status."
                if (!e.page.value.url.startsWith("https://web.whatsapp.com")) return "Open https://web.whatsapp.com and the chat first."
                // A browser that opened before the switch was turned on gets the page script now: the page loads again to take it.
                if (!b.pageReady) { e.goto(e.page.value.url); repeat(40) { if (b.pageReady) return@repeat; kotlinx.coroutines.delay(250) } }
                var peer = input.optString("peer").trim()
                if (peer.isEmpty()) peer = com.past9.phoneaos.connections.PageJs.text(e.js(OPEN_CHAT_NAME)).takeIf { it != "timeout" && it != "null" && !it.startsWith("ERR ") }.orEmpty().trim()
                b.start(peer, input.optString("goal").trim(), input.optInt("min_seconds", 0)).also { ctx.activity("Got the call voice ready", JSONObject().put("tool", "browser")) }
            }
            "stop" -> b.stop()
            else -> {
                // Ask the page first, then read: the page's answer (microphone, tracks, call events) is in what comes back.
                b.status(); kotlinx.coroutines.delay(300)
                val s = b.status().put("page", b.pageState ?: JSONObject.NULL)
                val running = e.callRun?.isActive == true
                com.past9.phoneaos.browser.CallReport.status(s, if (running) null else e.lastCall, running, e.callNow?.phase ?: "", input.optString("part"), input.optInt("from", 0))
            }
        }
    }
}

/**
 * A whole WhatsApp voice call in one step: open the chat, arm the voice, press Voice call, talk, hang up, hand back
 * the words. The call runs on the app's own scope, so it is not cut off when the one who asked stops waiting (a
 * linked computer waits a few minutes at most): browser_call_voice status shows it, and how it went.
 */
class PlaceWhatsAppCallTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("place_whatsapp_call", "Place a WhatsApp voice call from WhatsApp Web in this browser and hold the conversation with a live voice, in one step. It opens WhatsApp Web and the chat, checks that the chat has a voice call button, arms the voice, presses Voice call, waits for an answer, talks towards the goal, hangs up when the conversation is done or after max_minutes, saves the words to the chat and returns JSON of at most 10,000 characters: outcome ('answered', 'no_answer' or 'failed'), reason, contact, chat, rang_seconds, duration_seconds, ended_by, min_seconds, transcript, then the call's own story: ended (by: agent_end_call, max_minutes, voice_failed, remote_hangup, whatsapp_failure, ended_in_this_browser, page or unknown, with what WhatsApp, the voice and the microphone said, signs of something wrong on our side, and notes that are not faults), calling_offered, test_account, whatsapp, timeline (key events in seconds since the answer), counters (every 5 seconds) and page_errors. A long call's timeline, counters and transcript are cut to fit: 'trimmed' says what was left out, and browser_call_voice status with part fetches each whole. Needs the user's switch 'Let the agent speak in WhatsApp calls' (Settings > Browser). When WhatsApp does not offer calling to the signed-in account it says so and places no call, unless the user marked that number as a test account in Settings > Browser. Calling someone goes out in the user's name: get request_approval first. This phone's own microphone and speaker are not used.",
        schema(listOf("chat", "goal"), "chat" to str("Who to call: the chat's exact name, the number with its country code, or the chat id"),
            "goal" to str("Why you are calling and what to say or find out, in a sentence or two"),
            "max_minutes" to com.past9.phoneaos.agent.int("Hang up after this many minutes of conversation. Default 5, at most 30"),
            "min_seconds" to com.past9.phoneaos.agent.int("The conversation must last at least this many seconds after the answer: before that the voice's own end of the call is not carried out and it is told to keep talking. A hangup on the other side still ends it at once, and max_minutes still wins. Default 0: the voice ends the call when it is done"),
            "contact" to str("What to call the person, when the chat's name is not what they are called. Left out: the chat's name"),
            "wait" to bool("false returns at once while the call goes on; check it with browser_call_voice status. Default true")))
    /** Whatever this says, it fits in a tool result ([com.past9.phoneaos.browser.CallReport.OUT_MAX]). */
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = com.past9.phoneaos.browser.CallReport.cap(answer(input, ctx))

    private suspend fun answer(input: JSONObject, ctx: ToolContext): String {
        val g = App.graph(context)
        val e = engine(ctx)
        e.callRun?.takeIf { it.isActive }?.let { return "A call is already running (${e.callNow?.phase}). Check it with browser_call_voice status." }
        val bridge = e.ensureCallBridge()
        if (bridge?.running == true) return "A call voice is already running. Stop it first (browser_call_voice stop)."
        val call = com.past9.phoneaos.browser.WhatsAppCall(e.callPage(), e.callVoice(bridge), test = { g.settings.callTestOn() to g.settings.callTestNumbers() })
        val chat = input.optString("chat").trim(); val goal = input.optString("goal").trim()
        val id = ctx.activity("Calling $chat on WhatsApp", JSONObject().put("tool", "browser"))
        val run = g.scope.async {
            val r = runCatching { call.run(chat, goal, input.optInt("max_minutes", com.past9.phoneaos.browser.WhatsAppCall.DEFAULT_MINUTES), input.optString("contact"), input.optInt("min_seconds", 0)) }
                .getOrElse { runCatching { bridge?.stop() }; com.past9.phoneaos.browser.WhatsAppCall.Result(com.past9.phoneaos.browser.WhatsAppCall.FAILED, it.message ?: it::class.java.simpleName) }
            e.lastCall = r.json().put("at", System.currentTimeMillis()); r
        }
        e.callNow = call; e.callRun = run
        if (input.has("wait") && !input.optBoolean("wait", true)) return "The call is being placed. Check it with browser_call_voice status: 'state' and 'call' show the phase, then the result. The words are in part 'transcript'."
        val r = run.await()
        ctx.updateActivity(id, when (r.outcome) { "answered" -> "Called ${r.contact.ifBlank { chat }} on WhatsApp (${r.durationSeconds} s)"; "no_answer" -> "Called ${r.contact.ifBlank { chat }} on WhatsApp: no answer"; else -> "WhatsApp call not placed" }, JSONObject().put("tool", "browser"))
        return com.past9.phoneaos.browser.CallReport.result(r.json())
    }
}

/** Run JavaScript in the page the agent is looking at: read its structure and storage, call the site's own endpoints, test a tool body. */
class BrowserEvalTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("browser_eval", "Run JavaScript in the current page and get back what you return. The body of an async function: it sees `args`, may use await and fetch(url, {credentials:'include'}) (the page's signed-in session), and returns a JSON-able value. Use it to read the page (document.querySelector, outerHTML slices, aria-labels), list localStorage keys or cookie NAMES, call the site's own JSON endpoints, and to test tool code before webapp_save. It runs as the signed-in user: reading is fine, but anything that sends, posts or deletes needs request_approval first. Never return tokens or cookie values.",
        schema(listOf("js"), "js" to str("Async function body, e.g. const r = await fetch('/api/me', {credentials:'include'}); return await r.json();"), "args" to str("Optional JSON object the body sees as `args`")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val args = runCatching { JSONObject(input.optString("args").ifBlank { "{}" }) }.getOrElse { return "args must be a JSON object." }
        val e = engine(ctx)
        val out = com.past9.phoneaos.connections.WebApps.result(e.runAsync(input.optString("js"), args))
        ctx.activity("Ran a script on ${e.page.value.url.substringAfter("//").substringBefore('/')}", JSONObject().put("tool", "browser"))
        return out
    }
}

/** Chrome's Network tab for the agent: what the site sends while it does something. */
class BrowserNetworkTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("browser_network", "See what the site sends. action 'start' begins recording (a page reload clears the page-side part), then you do the thing in the page (click, type, scroll, open a chat), then 'log' shows it: the page's own fetch / XHR calls with method, URL, status and a slice of the request and reply, WebSocket opens, and the browser's own requests with header names (login values hidden). filter narrows by a word in the URL. 'stop' ends it, 'clear' empties it. Look for JSON endpoints: they are the best thing to build tools on.",
        schema(listOf("action"), "action" to enumOf("What to do", "start", "log", "stop", "clear"), "filter" to str("Only calls whose method or URL contain this word"), "limit" to com.past9.phoneaos.agent.int("How many of the newest calls to show, default 40")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val e = engine(ctx)
        val P = com.past9.phoneaos.connections.PageJs
        return when (input.optString("action")) {
            "start" -> { e.netControl(true); "Recording. Now do the action in the page, then call browser_network with action log." }
            "stop" -> { e.netControl(false); "Stopped." }
            "clear" -> { e.nativeLog.clear(); e.js(P.netClear()); "Cleared." }
            else -> {
                val filter = input.optString("filter").trim().lowercase(); val limit = input.optInt("limit", 40).coerceIn(1, 100)
                val page = runCatching { org.json.JSONArray(e.js(P.netLog(filter, limit))) }.getOrDefault(org.json.JSONArray())
                val native = e.nativeLog.toList().filter { filter.isEmpty() || (it.method + " " + it.url).lowercase().contains(filter) }.takeLast(limit)
                if (page.length() == 0 && native.isEmpty()) return "Nothing recorded${if (filter.isNotEmpty()) " for \"$filter\"" else ""}. Did you start recording first (action start), and then do something in the page?"
                buildString {
                    appendLine("PAGE CALLS (fetch / XHR / WebSocket, with a slice of what was sent and received):")
                    for (i in 0 until page.length()) page.getJSONObject(i).let { o -> appendLine("${o.optString("m")} ${o.optString("u")} -> ${if (o.has("s")) o.optInt("s") else "?"}" + o.optString("rq").takeIf { it.isNotBlank() }?.let { "\n    sent: ${it.replace('\n', ' ')}" }.orEmpty() + o.optString("rs").takeIf { it.isNotBlank() }?.let { "\n    got: ${it.replace('\n', ' ')}" }.orEmpty()) }
                    if (page.length() == 0) appendLine("(none: the site may use a worker, or you reloaded after start; start again and repeat the action)")
                    appendLine("\nBROWSER REQUESTS (everything the browser sent, scripts and workers included, header names only):")
                    native.forEach { appendLine("${it.method} ${it.url}\n    ${it.headers}") }
                }.take(24_000)
            }
        }
    }
}

class BrowserConsoleTool(c: Context) : BrowserTool(c) {
    override val spec = ToolSpec("browser_console", "The page's console messages (errors and logs), newest last. Useful when something on a site doesn't work or you are testing a script.", schema(emptyList(), "clear" to bool("Empty the log after reading")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val e = engine(ctx); val lines = e.consoleLog.toList().takeLast(60)
        if (input.optBoolean("clear")) e.consoleLog.clear()
        return if (lines.isEmpty()) "The console is empty." else lines.joinToString("\n")
    }
}
