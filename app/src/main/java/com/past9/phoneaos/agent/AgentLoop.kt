package com.past9.phoneaos.agent

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Something the agent can do. */
interface Tool {
    val spec: ToolSpec
    suspend fun run(input: JSONObject, ctx: ToolContext): String
}

/** What a running tool can reach: the user, and who it is running for. */
interface ToolContext {
    /** "main" for the user-facing agent; a helper's label otherwise. */
    val agentLabel: String
    /** Show a short line of activity in the chat ("Searched memory"). Returns an id to update. */
    suspend fun activity(text: String, meta: JSONObject = JSONObject()): Long
    suspend fun updateActivity(id: Long, text: String, meta: JSONObject = JSONObject())
    /** Ask the user and wait for the answer. Null when nobody can answer (a background run). */
    suspend fun ask(question: String, options: List<String>): String?
    /** Ask with the additive multiple/custom flags; old contexts fall back to a single-choice question. */
    suspend fun ask(question: String, options: List<String>, multiple: Boolean, allowCustom: Boolean): String? =
        ask(question, options)
    /**
     * Ask for structured form fields (text/secret/date) and return the raw values to the calling tool, never to the
     * model. Secret values travel only through this in-memory result; only the redacted formatted answer is stored.
     * Null when nobody can answer (a background run) or the context does not support forms.
     */
    suspend fun askFields(question: String, fields: List<AskField>): Map<String, String>? = null
    /** Post a step proposal card in the chat. False when nobody is looking (a background run). */
    suspend fun propose(title: String, steps: List<com.past9.phoneaos.tools.breakdown.ProposedStep>, goalId: Long? = null): Boolean = false
    /** App-stamped inner tool call, independent of the model arguments. */
    suspend fun askWithOrigin(question: String, options: List<String>, origin: JSONObject): String? = ask(question, options)
    /** Same with the additive multiple/custom flags; old contexts keep single choice or route to their flagged ask. */
    suspend fun askWithOrigin(question: String, options: List<String>, origin: JSONObject, multiple: Boolean, allowCustom: Boolean): String? =
        if (multiple || allowCustom) ask(question, options, multiple, allowCustom) else askWithOrigin(question, options, origin)
    /** Post a phone notification. */
    suspend fun notify(title: String, body: String)
    /** Same, callable from non-suspending callbacks. */
    fun notifyBlocking(title: String, body: String) = kotlinx.coroutines.runBlocking { notify(title, body) }
    /** True while a question this turn asked is still on screen; the watchdog must not count that wait. */
    val waitingForUser: Boolean get() = false
    /** Per-turn staged memory mutations; null means memory tools write straight to their DAO. */
    val memoryStaging: MemoryStaging? get() = null
    /** The policy agent target this run acts as ("main", "helper-<id>", "overnight", ...). */
    val policyTarget: String get() = agentLabel
    /** Routine id/name when this is a routine run, so routine-scoped pauses and rules match it. */
    val policyRoutineId: Long? get() = null
    val policyRoutineName: String? get() = null
}

sealed interface AgentEvent {
    data class Thinking(val step: Int) : AgentEvent
    data class Said(val text: String) : AgentEvent
    data class ToolStarted(val call: Block.ToolCall) : AgentEvent
    data class ToolFinished(val call: Block.ToolCall, val result: String, val isError: Boolean) : AgentEvent
}

/**
 * The provider-neutral agent loop: ask the model, run any tools it calls, feed the results
 * back, repeat until it answers in plain text (or hits the step cap).
 *
 * `history` is mutated in place: every assistant message and tool-result message is appended,
 * so the caller can persist exactly what the model saw.
 */
val imageMarker = Regex("""\[\[image:([^\]]+)]]""")

class AgentLoop(
    private val provider: LlmProvider,
    private val model: String,
    private val tools: List<Tool>,
    /** No cap by default: the agent is long-running and stops when the work is done or the user stops it. */
    private val maxSteps: Int = Int.MAX_VALUE,
    private val stallMs: Long = 4 * 60_000,
    private val ceilingMs: Long = 45 * 60_000,
    private val repeatLimit: Int = 6,
    /** Optional finish check for routines and long turns (>6 tool calls) when configured; never approves tools. */
    private val finishCheck: FinishCheckHook? = null,
    /** Kill switch: polled before each step and while a provider/tool call is in flight; pauses within ~250 ms. */
    private val pauseCheck: (() -> Boolean)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val byName = tools.associateBy { it.spec.name }
    private class StagedToolContext(private val base: ToolContext, override val memoryStaging: MemoryStaging) : ToolContext by base

    suspend fun run(
        system: String,
        history: MutableList<Msg>,
        ctx: ToolContext,
        onEvent: suspend (AgentEvent) -> Unit = {},
        onAppend: suspend (Msg) -> Unit = {},
        /** Messages sent in while it works (the main agent steering a helper). Read before every step. */
        incoming: suspend () -> List<String> = { emptyList() },
    ): String {
        val watchdog = TurnWatchdog(stallMs, ceilingMs, clock).apply { start() }
        val memoryStage = TurnMemoryStage()
        val toolCtx = StagedToolContext(ctx, memoryStage)
        var lastText = ""
        var lastCallKey: String? = null
        var sameInARow = 0
        var toolCallsMade = 0
        var continuations = 0
        for (step in 1..maxSteps) {
            watchdog.pulse()
            if (pauseCheck?.invoke() == true) {
                Log.w("AgentLoop", "turn paused by kill switch before step $step")
                throw TurnStalled(Stall.PAUSED, "paused by the kill switch", watchdog.elapsed())
            }
            incoming().takeIf { it.isNotEmpty() }?.let { notes ->
                val text = Block.Text(notes.joinToString("\n\n") { "[The main agent, while you work] $it" })
                // Ride along in the last user message (after tool results) so the turn order stays valid everywhere.
                val last = history.lastOrNull()
                if (last != null && last.role == Role.USER) history[history.lastIndex] = Msg(Role.USER, last.blocks + text) else history += Msg(Role.USER, listOf(text))
            }
            onEvent(AgentEvent.Thinking(step))
            Trim.fit(history)
            val completion = guarded(watchdog, { ctx.waitingForUser }, { "the provider stopped answering" }, step) {
                try { provider.complete(system, history, tools.map { it.spec }, model) } catch (e: ProviderException) {
                    // A history the provider calls malformed would block every message from now on. Rebuild it
                    // without the earlier tool exchanges and try once more instead of making the user clear their data.
                    if (e.status != 400 || !Regex("tool", RegexOption.IGNORE_CASE).containsMatchIn(e.message.orEmpty())) throw e
                    val fixed = AgentRuntime.Repair.flatten(AgentRuntime.Repair.repair(history))
                    history.clear(); history.addAll(fixed)
                    provider.complete(system, history, tools.map { it.spec }, model)
                }
            }
            val reply = completion.message
            // Never persist secret-shaped tool arguments (MCP headers/env, passwords, tokens) in history or turns.
            val sawCalls = reply.toolCalls.isNotEmpty()
            val safeReply = if (sawCalls) SecretRedaction.sanitizeMessage(reply) else reply
            val rawCalls = reply.toolCalls
            history += safeReply; onAppend(safeReply)
            if (safeReply.text.isNotBlank()) {
                lastText = safeReply.text
                sameInARow = 0
                lastCallKey = null
                onEvent(AgentEvent.Said(safeReply.text))
            }
            val calls = safeReply.toolCalls
            if (calls.isEmpty()) {
                // Optional end-of-turn check: at most one bounded continuation, never when paused/waiting.
                val hook = finishCheck
                val stepsLeft = maxSteps - step
                if (hook != null && continuations < 1 && stepsLeft > 0 && !ctx.waitingForUser) {
                    val verdict = try {
                        guarded(watchdog, { ctx.waitingForUser }, { "the finish check stopped answering" }, step) {
                            hook.verdict(FinishCheck.recentSteps(history), toolCallsMade, stepsLeft)
                        }
                    } catch (e: TurnStalled) { throw e } catch (e: CancellationException) { throw e } catch (e: Throwable) { null }
                    val prompt = FinishCheck.continuePrompt(verdict ?: "done", stepsLeft)
                    if (prompt != null) {
                        val note = Msg.user(prompt)
                        history += note; onAppend(note)
                        continuations++
                        lastCallKey = null; sameInARow = 0
                        continue
                    }
                }
                // The turn completed: staged memory mutations now become real. Failed/cancelled turns never get here.
                withContext(NonCancellable) { memoryStage.commit() }
                return lastText
            }
            toolCallsMade += calls.size

            val results = calls.mapIndexed { callIndex, call ->
                val rawInput = rawCalls.getOrNull(callIndex)?.input ?: call.input
                val secrets = SecretRedaction.secretsOf(call.name, rawInput)
                val key = call.name + "\u0000" + call.input.toString()
                sameInARow = if (key == lastCallKey) sameInARow + 1 else 1
                lastCallKey = key
                if (sameInARow >= repeatLimit) {
                    Log.w("AgentLoop", "turn stalled: ${Stall.REPEATED} after ${watchdog.elapsed()}ms (step $step) the same step repeated: ${call.name}")
                    throw TurnStalled(Stall.REPEATED, "the same step repeated: ${call.name}", watchdog.elapsed())
                }
                onEvent(AgentEvent.ToolStarted(call))
                val tool = byName[call.name]
                val (out, err) = if (tool == null) "Unknown tool ${call.name}" to true else if (rawInput.has(BAD_ARGUMENTS)) {
                    val cut = completion.stopReason in setOf("length", "max_tokens")
                    "Error: the arguments for ${call.name} were not valid JSON${if (cut) " (your reply hit the length limit and was cut off)" else ""}; ${rawInput.optInt(BAD_ARGUMENTS)} characters arrived. Nothing ran. " +
                        "Send a shorter call: put less in each one (for webapp_save, one or two tools per call and short js bodies, then save again to add more)." to true
                } else try {
                    guarded(watchdog, { ctx.waitingForUser }, { "a tool stopped answering: ${call.name}" }, step) {
                        tool.run(rawInput, toolCtx)
                    } to false
                } catch (e: TurnStalled) {
                    throw e
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    "Error: ${e.message ?: e::class.simpleName}" to true
                } catch (e: Throwable) {
                    // An Error from inside a tool (out of memory, a missing class) fails that one call, not the helper or the app.
                    "Error: the tool crashed (${e::class.simpleName}: ${e.message})" to true
                }
                val safeOut = if (secrets.isEmpty()) out else SecretRedaction.redactText(out, secrets)
                val clipped = if (safeOut.length > 24_000) safeOut.take(24_000) + "\n…(cut, ${safeOut.length} chars total)" else safeOut
                onEvent(AgentEvent.ToolFinished(call, clipped, err))
                Block.ToolResult(call.id, clipped, err)
            }
            // Tools can hand the model pictures by writing [[image:/path]] lines (e.g. photos from the gallery).
            val images = results.flatMap { r -> imageMarker.findAll(r.content).map { Block.Image(it.groupValues[1]) }.toList() }.filter { java.io.File(it.path).exists() }
            val resultMsg = Msg(Role.USER, results + images)
            history += resultMsg; onAppend(resultMsg)
        }
        return lastText.ifBlank { "I stopped after $maxSteps steps without finishing. Tell me to carry on and I will pick it up." }
    }

    /**
     * Runs one provider or tool call under the watchdog. The call lives in a child job; a poller pauses the clock
     * while the user has a question on screen and cancels the child when a limit trips. The reason travels in a
     * deferred — [kotlinx.coroutines.Job.cancel] only takes a CancellationException — and becomes [TurnStalled],
     * which the turn reports as a failure instead of a user stop.
     */
    private suspend fun <T> guarded(
        watchdog: TurnWatchdog,
        waiting: () -> Boolean,
        detail: () -> String,
        step: Int,
        block: suspend () -> T,
    ): T = coroutineScope {
        val reason = CompletableDeferred<Stall>()
        watchdog.pulse()
        val call = async { block() }
        val poller = launch {
            while (call.isActive && reason.isActive) {
                if (pauseCheck?.invoke() == true) {
                    reason.complete(Stall.PAUSED)
                    Log.w("AgentLoop", "turn paused by kill switch during step $step")
                    call.cancel()
                    return@launch
                }
                if (waiting()) watchdog.pause() else {
                    watchdog.resume()
                    watchdog.stall()?.let { stall ->
                        reason.complete(stall)
                        Log.w("AgentLoop", "turn stalled: $stall after ${watchdog.elapsed()}ms (step $step)")
                        call.cancel()
                        return@launch
                    }
                }
                delay(POLL_MS)
            }
        }
        try {
            val value = call.await()
            poller.cancel()
            watchdog.pulse()
            value
        } catch (e: CancellationException) {
            poller.cancel()
            if (reason.isCompleted) throw TurnStalled(reason.getCompleted(), detail(), watchdog.elapsed())
            throw e
        } catch (e: Throwable) {
            poller.cancel()
            throw e
        }
    }

    private companion object {
        const val POLL_MS = 250L
    }
}

/**
 * A long run piles up tool output (pages, screenshots, code results) until the model's context is full.
 * Before each step, old tool results beyond the budget are cut down to a short stub, newest kept whole,
 * so the agent can keep going for hundreds of steps. Its own words and the user's are never cut.
 */
object Trim {
    private const val BUDGET = 350_000 // characters, comfortably inside a 128k-token window
    private const val KEEP_RECENT = 8   // messages always left untouched

    fun size(m: Msg): Int = m.blocks.sumOf { b -> when (b) { is Block.Text -> b.text.length; is Block.ToolResult -> b.content.length; is Block.ToolCall -> b.input.toString().length; is Block.Image -> 6_000; else -> 0 } }

    fun fit(history: MutableList<Msg>) {
        var total = history.sumOf { size(it) }
        if (total <= BUDGET) return
        for (i in 0 until (history.size - KEEP_RECENT).coerceAtLeast(0)) {
            if (total <= BUDGET) return
            val m = history[i]
            if (m.blocks.none { it is Block.ToolResult || it is Block.Image }) continue
            val slim = Msg(m.role, m.blocks.mapNotNull { b -> when {
                b is Block.ToolResult && b.content.length > 400 -> b.copy(content = b.content.take(300) + "\n[...older output trimmed to save room]")
                b is Block.Image -> null
                else -> b
            } })
            if (slim.blocks.isEmpty()) continue
            total += size(slim) - size(m); history[i] = slim
        }
    }
}
