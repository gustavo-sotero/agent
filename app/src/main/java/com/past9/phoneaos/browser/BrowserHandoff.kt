package com.past9.phoneaos.browser

import com.past9.phoneaos.agent.AskOptions
import com.past9.phoneaos.data.ChatItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * The browser a handoff was opened for: the exact engine (owner/profile), the address the user is being asked about,
 * and the exact question that waits for the answer. The question text is not printed by [toString]: it is the user's.
 */
data class BrowserHandoffTarget(
    val engineKey: String,
    val owner: String,
    val profile: String,
    val url: String,
    val host: String,
    val question: String,
) {
    override fun toString(): String = "BrowserHandoffTarget(engineKey=$engineKey, host=$host)"
}

enum class HandoffFailure { PROFILE, ENGINE, URL, HOST, ACTIVE, QUESTION }

sealed interface HandoffValidation {
    data class Valid(val target: BrowserHandoffTarget, val questionId: Long) : HandoffValidation
    data class Invalid(val reason: HandoffFailure) : HandoffValidation
}

/**
 * One handoff at a time, process-local. A second claim is refused; profile switch, cross-host redirect or process
 * death leave [pending] empty, so Hand back cannot answer a question that is no longer the one on screen.
 */
class BrowserHandoffNav {
    private val _pending = MutableStateFlow<BrowserHandoffTarget?>(null)
    val pending: StateFlow<BrowserHandoffTarget?> = _pending

    /** Claims the single target. False when another handoff is already active. */
    fun claim(target: BrowserHandoffTarget): Boolean {
        while (true) {
            val current = _pending.value
            if (current != null && current != target) return false
            if (current == target) return true
            if (_pending.compareAndSet(current, target)) return true
        }
    }

    /** Clears only the target it names, so a stale clear never drops a newer handoff. */
    fun clear(target: BrowserHandoffTarget?) {
        if (target == null) return
        _pending.compareAndSet(target, null)
    }

    /** Drops whatever is pending (process death is free; this is for an explicit reset). */
    fun clearAll() = _pending.compareAndSet(_pending.value, null)

    /**
     * Revalidates a handoff right before answering it: the exact engine is still present and selected, the page is
     * still on the target's HTTP(S) host, and exactly one unresolved question row matches the exact text and options.
     */
    fun validateCurrent(
        target: BrowserHandoffTarget?,
        selectedEngineKey: String?,
        enginePresent: (String) -> Boolean,
        currentUrl: String,
        pendingQuestions: List<ChatItem>,
    ): HandoffValidation {
        if (target == null) return HandoffValidation.Invalid(HandoffFailure.QUESTION)
        if (selectedEngineKey == null || selectedEngineKey != target.engineKey) return HandoffValidation.Invalid(HandoffFailure.ENGINE)
        if (!enginePresent(target.engineKey)) return HandoffValidation.Invalid(HandoffFailure.PROFILE)
        val parsed = BrowserUrl.parse(currentUrl)
        if (parsed !is BrowserUrl.Ok) return HandoffValidation.Invalid(HandoffFailure.URL)
        val host = runCatching { java.net.URI(parsed.url).host?.lowercase() }.getOrNull()
        if (host.isNullOrBlank() || host != target.host.lowercase()) return HandoffValidation.Invalid(HandoffFailure.HOST)
        if (parsed.url.startsWith("http://") || parsed.url.startsWith("https://")) {
            val matches = pendingQuestions.filter { row ->
                row.kind == "question" && !JSONObject(row.meta).has("answer") &&
                    row.text == target.question && optionsMatch(row.meta, target)
            }
            return when (matches.size) {
                1 -> HandoffValidation.Valid(target, matches[0].id)
                else -> HandoffValidation.Invalid(HandoffFailure.QUESTION)
            }
        }
        return HandoffValidation.Invalid(HandoffFailure.URL)
    }

    companion object {
        val HANDOFF_OPTIONS = listOf("Open browser", "Done", "Skip")

        /** One handoff for the whole process: the tool claims it, the Browser route reads and answers it. */
        val shared = BrowserHandoffNav()

        private fun optionsMatch(meta: String, target: BrowserHandoffTarget): Boolean {
            val array = runCatching { JSONObject(meta).optJSONArray("options") }.getOrNull() ?: return false
            val options = (0 until array.length()).map { array.optString(it) }
            return options == HANDOFF_OPTIONS || options == HANDOFF_OPTIONS + AskOptions.NO
        }

        /** The engine key for a handoff: the main agent and a profile. */
        fun engineKey(owner: String, profile: String) = "$owner/$profile"
    }
}
