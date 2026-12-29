package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.AskField
import com.past9.phoneaos.agent.AskFieldType
import com.past9.phoneaos.agent.AskOptions
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.sharedHttp
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.agent.strList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class NowTool : Tool {
    override val spec = ToolSpec("now", "The current date, time and timezone on the phone.", schema())
    override suspend fun run(input: JSONObject, ctx: ToolContext): String =
        ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm z (xxx)"))
}

class AskUserTool(private val formsEnabled: () -> Boolean = { true }) : Tool {
    override val spec = ToolSpec("ask_user", "Ask the user a question with tappable answer controls and wait for the reply. Use for real choices only; the rest yourself. For structured form fields (text/secret/date), pass fields; secret values are masked and never returned to you.",
        schema(listOf("question", "options"),
            "question" to str("The question, one short line"),
            "options" to strList("2 to 4 short button labels").put("minItems", 2).put("maxItems", 4),
            "multiple" to bool("Allow several options to be selected together (default false)"),
            "allow_custom" to bool("Offer an Other field for a custom answer (default false)"),
            "fields" to JSONObject().put("type", "array").put("description", "Optional form fields [{name,label,type:text|secret|date,required?}] shown on the card; secret fields are hidden from chat and tool results").put("items", JSONObject().put("type", "object"))))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val fieldArr = input.optJSONArray("fields")
        if (fieldArr != null && fieldArr.length() > 0) {
            if (!formsEnabled()) return "forms_unavailable: structured ask-user fields are switched off."
            val fields = (0 until fieldArr.length()).mapNotNull { i -> fieldArr.optJSONObject(i)?.let { AskField.fromJson(it) } }.take(12)
            val unique = fields.filter { Regex("^[a-z][a-z0-9_]{0,40}$").matches(it.name) }.distinctBy { it.name }
            if (unique.isEmpty()) return "invalid_input: fields need lowercase names like api_key."
            val values = ctx.askFields(input.optString("question"), unique)
                ?: return "Nobody could answer right now (this is a background run). Make the safe choice or leave it for the user."
            val rendered = unique.mapNotNull { f ->
                val v = values[f.name]?.trim().orEmpty()
                when {
                    f.type == AskFieldType.SECRET -> if (v.isEmpty()) null else "${f.label}: ${com.past9.phoneaos.agent.AskAnswers.SECRET_PLACEHOLDER}"
                    v.isEmpty() -> null
                    else -> "${f.label}: $v"
                }
            }
            return "The user answered: ${rendered.joinToString("; ").ifBlank { "(nothing)" }}"
        }
        val arr = input.optJSONArray("options")
        val opts = (0 until (arr?.length() ?: 0)).map { arr!!.getString(it) }.filter { it.isNotBlank() }.take(4).ifEmpty { listOf("Yes", "No") }
        val multiple = input.optBoolean("multiple", false)
        val allowCustom = input.optBoolean("allow_custom", false)
        return ctx.ask(input.optString("question"), opts, multiple, allowCustom)?.let {
            if (it == AskOptions.NO && !AskOptions.hasRefusal(opts)) AskOptions.TURNED_DOWN else "The user answered: $it"
        } ?: "Nobody could answer right now (this is a background run). Make the safe choice or leave it for the user."
    }
}

class NotifyTool : Tool {
    override val spec = ToolSpec("notify_user", "Send the user a phone notification. Use for results of background work or anything time-sensitive.",
        schema(listOf("title", "body"), "title" to str("Short title"), "body" to str("One or two lines")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String { ctx.notify(input.optString("title"), input.optString("body")); return "Notified." }
}

/** Plain HTTP fetch for pages that do not need a real browser (APIs, RSS, simple pages). */
class WebFetchTool : Tool {
    override val spec = ToolSpec("web_fetch", "Fetch a URL over HTTP and return its text (HTML is stripped). Fast. For sites that need JavaScript, sign-in or clicking, use the browser_* tools instead.",
        schema(listOf("url"), "url" to str("http(s) URL")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = withContext(Dispatchers.IO) {
        val url = input.optString("url")
        val id = ctx.activity("Reading $url", JSONObject().put("tool", "web"))
        val headers = mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Mobile")
        val res = try { WebSearch.safeExecute(url, headers, allowPrivate = false) } catch (e: Exception) {
            ctx.updateActivity(id, "Blocked")
            return@withContext "Blocked: ${e.message ?: "not an allowed public URL"}"
        }
        res.use { r ->
            val body = r.body?.string().orEmpty()
            val type = r.header("Content-Type").orEmpty()
            val text = if (type.contains("html")) htmlToText(body) else body
            ctx.updateActivity(id, "Read ${r.request.url.host} · ${r.code}")
            "HTTP ${r.code}\n" + text.take(20_000)
        }
    }

    companion object {
        fun htmlToText(html: String): String = html
            .replace(Regex("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>|</h[1-6]>|</tr>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .replace(Regex("[ \\t]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n\n").trim()
    }
}
