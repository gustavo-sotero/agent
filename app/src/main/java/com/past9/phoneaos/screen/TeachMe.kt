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

/** Machine-readable metadata embedded in a saved taught skill so a later replay can revalidate it. */
data class SkillMeta(
    val version: Int = 1,
    val steps: List<TeachStep> = emptyList(),
    val expectations: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("steps", JSONArray(steps.map { it.toJson() }))
        .put("expectations", JSONArray(expectations))

    fun toComment(): String = "$PREFIX${toJson()}$SUFFIX"

    companion object {
        const val PREFIX = "<!-- openbot-skill:"
        const val SUFFIX = " -->"

        fun fromDraft(draft: TeachDraft): SkillMeta = SkillMeta(steps = draft.steps.take(TeachMe.MAX_STEPS), expectations = draft.expectations.take(20))

        /** Parse the metadata object; unknown versions and malformed step arrays are rejected. */
        fun fromJson(o: JSONObject): SkillMeta? {
            if (o.optInt("version", 0) != 1) return null
            val arr = o.optJSONArray("steps") ?: return null
            val steps = (0 until minOf(arr.length(), TeachMe.MAX_STEPS)).mapNotNull { i -> arr.optJSONObject(i)?.let(TeachStep::fromJson) }
            val exp = o.optJSONArray("expectations")?.let { a -> (0 until minOf(a.length(), 20)).map { a.optString(it) } } ?: emptyList()
            return SkillMeta(1, steps, exp)
        }

        /** Read the comment from a saved skill body, or null when the skill has no (valid) metadata. */
        fun parse(markdown: String): SkillMeta? {
            val at = markdown.lastIndexOf(PREFIX)
            if (at < 0) return null
            val end = markdown.indexOf(SUFFIX, at + PREFIX.length)
            if (end < 0) return null
            val raw = markdown.substring(at + PREFIX.length, end).trim()
            return runCatching { JSONObject(raw) }.getOrNull()?.let(::fromJson)
        }

        /** Remove an existing metadata comment from a body before saving/replacing it. */
        fun strip(markdown: String): String {
            var out = markdown
            while (true) {
                val at = out.lastIndexOf(PREFIX)
                if (at < 0) return out.trimEnd()
                val end = out.indexOf(SUFFIX, at + PREFIX.length)
                if (end < 0) return out.trimEnd()
                out = (out.substring(0, at) + out.substring(end + SUFFIX.length)).trimEnd()
            }
        }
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

    /** Steps whose selector would be fragile on another day: no role/name/text or only position coordinates. */
    fun fragileSteps(draft: TeachDraft): List<Int> = fragileSteps(draft.steps)

    /** Fragile step indexes from persisted skill metadata (same rules as a draft). */
    fun fragileSteps(meta: SkillMeta): List<Int> = fragileSteps(meta.steps)

    /** Fragile step indexes read from the metadata comment inside a saved skill body. */
    fun fragileSteps(skillBody: String): List<Int> = SkillMeta.parse(skillBody)?.let { fragileSteps(it) } ?: emptyList()

    private fun fragileSteps(steps: List<TeachStep>): List<Int> = steps.mapIndexedNotNull { i, s ->
        if (s.kind == "click" && s.role.isBlank() && s.name.isBlank() && s.text.isBlank()) i
        else s.selector?.let { sel ->
            val stable = listOf("res", "hint", "text", "desc", "inside").any { sel.optString(it).isNotBlank() }
            if (stable) null else i
        }
    }

    private fun knownExpectation(exp: String): Boolean =
        exp == "screen:done" || exp.startsWith("url:") || exp.startsWith("text:") || !Regex("^[a-z_]+:").containsMatchIn(exp)

    private fun replayMeta(meta: SkillMeta, currentUrl: String, visibleTexts: List<String>, stepFound: (TeachStep) -> Boolean): TeachReplayResult {
        val expectations = meta.expectations
        val unknown = expectations.filter { !knownExpectation(it) }
        val missingExp = expectations.filter { exp ->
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
                !knownExpectation(exp) -> false
                else -> visibleTexts.any { it.contains(exp, ignoreCase = true) }
            }
            !satisfied
        }
        val missingSteps = meta.steps.mapIndexedNotNull { i, s -> if (stepFound(s)) null else i }
        val structuralFrag = fragileSteps(meta)
        // Failed or unknown expectations make the whole replay fragile: the selector/steps may need a fresh look.
        val frag = if (missingExp.isNotEmpty() || unknown.isNotEmpty()) (structuralFrag + meta.steps.indices).distinct().sorted() else structuralFrag
        val ok = missingExp.isEmpty() && missingSteps.isEmpty() && meta.steps.isNotEmpty()
        if (meta.steps.isEmpty()) return TeachReplayResult(false, missingExp, missingSteps, frag, "empty_draft")
        return TeachReplayResult(ok, missingExp, missingSteps, frag, when {
            missingExp.isNotEmpty() -> "expectation_missing: ${missingExp.joinToString()}"
            missingSteps.isNotEmpty() -> "step_missing: ${missingSteps.joinToString { (it + 1).toString() }}"
            else -> null
        })
    }

    /**
     * Revalidates a taught draft on another day: missing expectations or steps fail honestly, and every
     * fragile selector is reported (never hidden as success). Failed/unknown expectations mark steps fragile.
     */
    fun replayCheck(draft: TeachDraft, currentUrl: String, visibleTexts: List<String>, stepFound: (TeachStep) -> Boolean = { true }): TeachReplayResult =
        replayMeta(SkillMeta.fromDraft(draft), currentUrl, visibleTexts, stepFound)

    /**
     * Replay a saved skill by its markdown body. Requires the embedded SkillMeta metadata comment; without it
     * the replay refuses (`metadata_missing`) instead of pretending the skill can be revalidated.
     */
    fun replayCheck(skillBody: String, currentUrl: String, visibleTexts: List<String>, stepFound: (TeachStep) -> Boolean = { true }): TeachReplayResult {
        val meta = SkillMeta.parse(skillBody) ?: return TeachReplayResult(false, error = "metadata_missing")
        return replayMeta(meta, currentUrl, visibleTexts, stepFound)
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

    /** Approval path: saves through the same SkillStore.save used by skill_save, with replay metadata. */
    suspend fun approve(dao: MemoryDao, draft: TeachDraft): String {
        if (draft.name.isBlank() || draft.body.isBlank()) return "Not saved: empty taught skill."
        SkillStore.save(dao, draft.name, draft.description, draft.body, meta = SkillMeta.fromDraft(draft))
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
