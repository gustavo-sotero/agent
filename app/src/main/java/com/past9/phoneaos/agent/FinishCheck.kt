package com.past9.phoneaos.agent

/**
 * Optional end-of-turn check for routines and long turns (>6 tool calls). It only classifies the
 * turn as done / continue / user / blocked / waiting; it never approves tools or bypasses policy.
 * Disabled for ordinary chat; timeout or invalid output is treated as done (no loop).
 */
object FinishCheck {
    val VERDICTS = setOf("done", "continue", "user", "blocked", "waiting")
    const val LONG_TURN_TOOL_CALLS = 6
    const val MAX_WINDOW = 6
    const val TIMEOUT_MS = 30_000L

    fun enabled(configured: Boolean, routine: Boolean, toolCalls: Int): Boolean =
        configured && (routine || toolCalls > LONG_TURN_TOOL_CALLS)

    /** Parse the small model answer; anything unknown or empty is `done`. */
    fun verdict(raw: String?): String {
        val first = raw.orEmpty().trim().lowercase().substringBefore('\n').trim().trim('"', '.', '`', ' ')
        return if (first in VERDICTS) first else "done"
    }

    /** One bounded continuation instruction when the check says continue. */
    fun continuePrompt(verdict: String, stepsLeft: Int): String? =
        if (verdict == "continue" && stepsLeft > 0) "Finish check: the task is not finished yet. Continue from where you stopped; do not repeat completed steps." else null

    fun instruction(recent: List<String>): String = buildString {
        appendLine("You are checking whether an agent finished its task. Answer with ONE word only: done, continue, user, blocked or waiting.")
        appendLine("done = task complete; continue = more work is possible now; user = needs the user's answer; blocked = cannot proceed; waiting = waiting for an external result.")
        appendLine("Recent steps:")
        recent.takeLast(MAX_WINDOW).forEach { appendLine("- ${it.take(500)}") }
    }

    /** A bounded window of the turn's last messages for the checker (never the whole transcript). */
    fun recentSteps(history: List<Msg>): List<String> {
        val out = ArrayList<String>()
        for (m in history.takeLast(12)) {
            if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) {
                m.toolCalls.forEach { c -> out += "called ${c.name} ${c.input.toString().take(200)}" }
            } else if (m.role == Role.ASSISTANT && m.text.isNotBlank()) {
                out += "said: ${m.text.take(300)}"
            } else if (m.role == Role.USER && m.blocks.any { it is Block.ToolResult }) {
                m.blocks.filterIsInstance<Block.ToolResult>().forEach { r ->
                    out += "result${if (r.isError) " (error)" else ""}: ${r.content.take(250)}"
                }
            } else if (m.role == Role.USER && m.text.isNotBlank()) {
                out += "user: ${m.text.take(200)}"
            }
        }
        return out.takeLast(MAX_WINDOW)
    }

    /**
     * One cheap model call (no retry) with a max 30s timeout. A timeout, provider failure or unreadable
     * answer is treated as `done`, so it can never start a loop or block the turn.
     */
    suspend fun ask(provider: LlmProvider, model: String, recent: List<String>, timeoutMs: Long = TIMEOUT_MS): String {
        val completion = try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                provider.complete(CHECK_SYSTEM, listOf(Msg.user(instruction(recent))), emptyList(), model, maxTokens = 16)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { null }
        return verdict(completion?.message?.text)
    }

    /** Same single bounded check on a subscription harness (no retry; timeout/unavailable is done). */
    suspend fun ask(engine: SubscriptionEngine, model: String?, recent: List<String>, timeoutMs: Long = TIMEOUT_MS): String {
        val answer = try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                engine.oneShot(CHECK_SYSTEM, instruction(recent), model)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { null }
        return verdict(answer)
    }

    const val CHECK_SYSTEM = "You are a careful finish checker. Answer with one word only."
}

/** Hook the loop asks at the end of a turn; null means not enabled or paused, so no call is made. */
fun interface FinishCheckHook {
    suspend fun verdict(recent: List<String>, toolCalls: Int, stepsLeft: Int): String?
}
