package com.past9.phoneaos.screen

import com.past9.phoneaos.data.ChatDao
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.MemoryDao
import com.past9.phoneaos.tools.SkillStore
import org.json.JSONArray
import org.json.JSONObject

/** One step of a taught skill: text and a selector only, never a picture or a secret value. */
data class TeachStep(
    val kind: String,
    val url: String = "",
    val role: String = "",
    val name: String = "",
    val text: String = "",
    val selector: JSONObject? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("kind", kind).put("url", url).put("role", role).put("name", name).put("text", text)
        .apply { selector?.let { put("selector", it) } }

    companion object {
        fun fromJson(o: JSONObject) = TeachStep(
            o.optString("kind"), o.optString("url"), o.optString("role"), o.optString("name"), o.optString("text"), o.optJSONObject("selector"),
        )
    }
}

/** Draft of a taught skill: {name, description, body, steps, expectations}. Never saved until approved. */
data class TeachDraft(
    val name: String,
    val description: String,
    val body: String,
    val steps: List<TeachStep>,
    val expectations: List<String>,
) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("description", description).put("body", body)
        .put("steps", JSONArray(steps.map { it.toJson() }))
        .put("expectations", JSONArray(expectations))

    companion object {
        fun fromJson(o: JSONObject): TeachDraft = TeachDraft(
            o.optString("name"), o.optString("description"), o.optString("body"),
            o.optJSONArray("steps")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(TeachStep::fromJson) } } ?: emptyList(),
            o.optJSONArray("expectations")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
        )
    }
}

data class TeachReplayResult(
    val ok: Boolean,
    val missingExpectations: List<String> = emptyList(),
    val missingSteps: List<Int> = emptyList(),
    val fragile: List<Int> = emptyList(),
    val error: String? = null,
)

/**
 * Teach-me recording: an explicit, consented, indicated demonstration of a job that becomes a draft skill.
 * Only visible steps/selectors/text are kept (no pixels); sensitive apps and password/OTP/payment fields are
 * excluded; stopping returns a draft that is shown as an approval card and saved only after approval through
 * the same SkillStore.save path as skill_save. A replay revalidates expectations and names fragile selectors.
 */
object TeachMe {
    const val MAX_STEPS = 40
    const val MAX_NAME = 80
    const val MAX_DESCRIPTION = 240

    private val SECRET_HINTS = listOf(
        "password", "passwd", "passcode", "one-time", "one time", "otp", "2fa", "mfa",
        "verification code", "verify code", "security code", "cvv", "cvc", "csc", "card number",
        "cardnumber", "credit card", "debit card", "expiry", "expiration date", "pin",
    )

    fun appBlocked(blocklist: ScreenBlocklist, pkg: String, label: String = ""): String? = blocklist.blocked(pkg, label)

    /** Password/OTP/payment field detection shared by the screen recorder and the draft builder. */
    fun fieldSensitive(hint: String = "", desc: String = "", res: String = "", secretFlag: Boolean = false): Boolean {
        if (secretFlag) return true
        val text = listOf(hint, desc, res).joinToString(" ")
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
        if (text.isBlank()) return false
        return SECRET_HINTS.any { (" $text ").contains(" $it ") }
    }

    /**
     * Recording state for one teach session. Start needs both an explicit user action and consent; the
     * indicator stays visible while active; stop returns a draft and never saves it; permission loss cancels.
     */
    class Recorder(val kind: String, private val blocklist: ScreenBlocklist? = null, private val maxSteps: Int = MAX_STEPS) {
        private val _steps = ArrayList<TeachStep>()

        @Volatile var active: Boolean = false; private set

        @Volatile var indicator: Boolean = false; private set

        val steps: List<TeachStep> @Synchronized get() = _steps.toList()
        val count: Int @Synchronized get() = _steps.size

        /** Null when recording started; otherwise the typed refusal. */
        @Synchronized
        fun start(userInitiated: Boolean, consent: Boolean, pkg: String = "", appLabel: String = ""): String? {
            if (!userInitiated) return "refused_user_action"
            if (!consent) return "refused_consent"
            if (active) return "already_recording"
            if (blocklist != null && pkg.isNotBlank() && blocklist.blocked(pkg, appLabel) != null) return "blocked_app"
            _steps.clear(); active = true; indicator = true
            return null
        }

        /** Ends the recording and returns the draft (null when nothing was captured). Never saves. */
        @Synchronized
        fun stop(): TeachDraft? {
            active = false; indicator = false
            return draftFor(kind, _steps)
        }

        @Synchronized
        fun cancel() { active = false; indicator = false; _steps.clear() }

        /** Accessibility/helper permission disappeared: stops cleanly with no draft left behind. */
        @Synchronized
        fun permissionLost() { cancel() }

        /** Records one text step; false when inactive, full, sensitive or an immediate duplicate. */
        @Synchronized
        fun record(step: TeachStep): Boolean {
            if (!active || _steps.size >= maxSteps) return false
            val sel = step.selector
            if (sel != null && fieldSensitive(sel.optString("hint"), sel.optString("desc"), sel.optString("res"))) return false
            // Only text/selector fields exist on TeachStep: no pixels and no value can ride along.
            val clean = step.copy(
                kind = step.kind.take(20), url = step.url.take(300), role = step.role.take(30),
                name = step.name.take(120), text = step.text.take(200),
            )
            if (_steps.lastOrNull()?.toJson()?.toString() == clean.toJson().toString()) return false
            _steps += clean
            return true
        }

        fun draft(): TeachDraft? = draftFor(kind, steps)
    }

    fun draftFor(kind: String, steps: List<TeachStep>): TeachDraft? {
        val clean = steps.take(MAX_STEPS)
        if (clean.isEmpty()) return null
        val browser = kind == "browser" || clean.any { it.kind == "click" }
        val last = clean.last()
        val lastUrl = clean.lastOrNull { it.url.isNotBlank() }?.url.orEmpty()
        val host = lastUrl.substringAfter("://").substringBefore("/").ifBlank { "page" }
        val expectation = if (browser && lastUrl.isNotBlank()) "url:$lastUrl"
            else clean.lastOrNull { it.kind == "check" && it.text.isNotBlank() }?.let { "text:${it.text}" }
                ?: clean.lastOrNull { it.text.isNotBlank() }?.let { "text:${it.text}" }
                ?: "screen:done"
        val name = if (browser) "Browser: $host" else "Recorded $kind"
        val desc = if (browser) "Steps recorded in the browser on $host" else "Steps recorded with teach me"
        val body = buildBody(clean, browser)
        return TeachDraft(name.take(MAX_NAME), desc.take(MAX_DESCRIPTION), body, clean, listOf(expectation.take(300)))
    }

    fun buildBody(steps: List<TeachStep>, browser: Boolean): String = buildString {
        steps.forEachIndexed { i, s ->
            val n = i + 1
            when (s.kind) {
                "click" -> appendLine("$n. Click ${s.role.ifBlank { "element" }}${if (s.name.isNotBlank()) " \"${s.name}\"" else ""} on ${s.url.ifBlank { s.text }}")
                "type" -> appendLine("$n. Type${if (s.text.isNotBlank()) " \"${s.text}\"" else ""} in ${s.name.ifBlank { s.selector?.optString("hint")?.ifBlank { "field" } ?: "field" }}")
                "open" -> appendLine("$n. Open ${s.url.ifBlank { s.name }}")
                "wait" -> appendLine("$n. Wait for ${s.text.ifBlank { s.name }}")
                "check" -> appendLine("$n. Verify ${s.text.ifBlank { s.name }}")
                else -> appendLine("$n. ${if (browser) "Step" else s.kind} ${s.name.ifBlank { s.text }}".trim())
            }
        }
    }.trim()

    /**
     * Builds the teach draft view of a saved learned-tool step list so production replay can revalidate
     * expectations and report fragile selectors with the same rules as teach-me.
     */
    fun fromSavedSteps(steps: JSONArray, args: JSONObject = JSONObject()): TeachDraft {
        val out = ArrayList<TeachStep>()
        val expectations = ArrayList<String>()
        for (i in 0 until steps.length()) {
            val s = steps.optJSONObject(i) ?: continue
            val kind = s.optString("do")
            val sel = s.optJSONObject("sel")
            val selWords = sel?.let { ScreenSkills.fill(it.optString("text").ifBlank { it.optString("desc").ifBlank { it.optString("inside") } }, args) }.orEmpty()
            val text = ScreenSkills.fill(s.optString("text"), args)
            out += TeachStep(kind = kind, name = selWords.ifBlank { sel?.optString("res").orEmpty() }.take(120),
                text = if (kind == "type") "" else text.take(200), selector = sel)
            if ((kind == "check" || (kind == "wait" && s.optJSONObject("extra")?.optBoolean("gone") != true)) && text.isNotBlank()) {
                expectations += "text:${text.take(300)}"
            }
        }
        if (expectations.isEmpty()) expectations += "screen:done"
        return TeachDraft("Replay", "Replayed learned steps", "", out, expectations)
    }

    /** Steps whose selector would be fragile on another day: no role/name/text or only position coordinates. */
    fun fragileSteps(draft: TeachDraft): List<Int> = draft.steps.mapIndexedNotNull { i, s ->
        if (s.kind == "click" && s.role.isBlank() && s.name.isBlank() && s.text.isBlank()) i
        else s.selector?.let { sel ->
            val stable = listOf("res", "hint", "text", "desc", "inside").any { sel.optString(it).isNotBlank() }
            if (stable) null else i
        }
    }

    /**
     * Revalidates a taught draft on another day: missing expectations or steps fail honestly, and every
     * fragile selector is reported (never hidden as success).
     */
    fun replayCheck(draft: TeachDraft, currentUrl: String, visibleTexts: List<String>, stepFound: (TeachStep) -> Boolean = { true }): TeachReplayResult {
        val missingExp = draft.expectations.filter { exp ->
            val satisfied = when {
                exp == "screen:done" -> true
                exp.startsWith("url:") -> {
                    val want = exp.removePrefix("url:").trim().substringAfter("://").trim('/')
                    val have = currentUrl.trim().substringAfter("://").trim('/')
                    want.isEmpty() || have.startsWith(want, ignoreCase = true)
                }
                exp.startsWith("text:") -> {
                    val want = exp.removePrefix("text:").trim()
                    want.isEmpty() || visibleTexts.any { it.contains(want, ignoreCase = true) }
                }
                else -> visibleTexts.any { it.contains(exp, ignoreCase = true) }
            }
            !satisfied
        }
        val missingSteps = draft.steps.mapIndexedNotNull { i, s -> if (stepFound(s)) null else i }
        val frag = fragileSteps(draft)
        val ok = missingExp.isEmpty() && missingSteps.isEmpty() && draft.steps.isNotEmpty()
        if (draft.steps.isEmpty()) return TeachReplayResult(false, missingExp, missingSteps, frag, "empty_draft")
        return TeachReplayResult(ok, missingExp, missingSteps, frag, when {
            missingExp.isNotEmpty() -> "expectation_missing: ${missingExp.joinToString()}"
            missingSteps.isNotEmpty() -> "step_missing: ${missingSteps.joinToString { (it + 1).toString() }}"
            else -> null
        })
    }

    fun details(draft: TeachDraft): String = buildString {
        appendLine("${draft.name}: ${draft.description}")
        if (draft.expectations.isNotEmpty()) appendLine("Expects: ${draft.expectations.joinToString("; ")}")
        appendLine(draft.body.take(4_000))
        val frag = fragileSteps(draft)
        if (frag.isNotEmpty()) appendLine("Fragile steps: ${frag.joinToString { (it + 1).toString() }}")
    }.trim()

    /** Posts an approval card holding the draft; nothing is saved until the user approves. */
    suspend fun postApproval(chat: ChatDao, draft: TeachDraft): Long? {
        if (draft.name.isBlank() || draft.steps.isEmpty()) return null
        val id = "t" + java.util.UUID.randomUUID().toString().take(8)
        val summary = "Save taught skill: ${draft.name}"
        val meta = JSONObject().put("summary", summary).put("details", details(draft)).put("teachDraft", id)
            .put("taught", draft.toJson()).put("options", JSONArray(listOf("Approve", "Decline")))
        val item = ChatItem(kind = "approval", text = "APPROVAL|$summary|${draft.description}", meta = meta.toString())
        return chat.insert(item)
    }

    fun draftFromMeta(meta: JSONObject): TeachDraft? = meta.optJSONObject("taught")?.let { TeachDraft.fromJson(it) }

    /** Approval path: saves through the same SkillStore.save used by skill_save. */
    suspend fun approve(dao: MemoryDao, draft: TeachDraft): String {
        if (draft.name.isBlank() || draft.body.isBlank()) return "Not saved: empty taught skill."
        val saved = SkillStore.save(dao, draft.name, draft.description, draft.body)
        if (saved.refused != null) return "Not saved: ${saved.refused}"
        return "Saved taught skill: ${draft.name}"
    }

    /** Builds a teach draft from a hidden-screen run: no pixels, no secret/OTP fields, blocked apps refused. */
    fun screenDraft(steps: List<RunStep>, pkg: String, appLabel: String, blocklist: ScreenBlocklist, width: Int = 0, height: Int = 0): TeachDraft? {
        if (blocklist.blocked(pkg, appLabel) != null) return null
        val done = steps.filter { s ->
            s.kind in ScreenSkills.DOING && s.kind != "open" && !s.secret &&
                !fieldSensitive(s.say, s.sel?.optString("hint").orEmpty(), s.sel?.optString("res").orEmpty())
        }.take(MAX_STEPS)
        if (done.isEmpty()) return null
        val out = done.map { s ->
            TeachStep(kind = s.kind, name = s.say.take(120), text = if (s.kind == "type") "" else s.text.take(200), selector = s.sel)
        }
        return draftFor("screen", out)?.copy(name = appLabel.take(40).ifBlank { pkg }.let { "Teach: $it" })
    }
}
