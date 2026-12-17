package com.past9.phoneaos.triggers

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * P2.6: a minimal A -> B routine chain. A flow is a JSON array of 2..[MAX_STEPS] steps; each step is either a
 * free-text prompt or a reference to another routine's prompt. There is no scripting, branching or arbitrary code:
 * the only template token is {{output}}, replaced with the previous step's answer, capped and brace-escaped so the
 * answer can never smuggle a second template token into the next prompt.
 */
object RoutineFlow {
    const val MAX_STEPS = 10
    const val MAX_OUTPUT_CHARS = 4_000
    const val MAX_PROMPT_CHARS = 8_000
    const val OUTPUT_TOKEN = "{{output}}"

    sealed interface Step {
        data class Prompt(val prompt: String) : Step
        data class SubRoutine(val routineId: Long) : Step
    }

    sealed interface Parsed {
        data object Empty : Parsed
        data class Ok(val steps: List<Step>) : Parsed
        data class Invalid(val message: String) : Parsed
    }

    data class StepResult(val output: String = "", val failure: String? = null, val silent: Boolean = false)
    data class FlowRun(val ok: Boolean, val silent: Boolean, val output: String, val failedStep: Int? = null, val steps: List<String> = emptyList())

    /** Parses a stored flow or a tool/JSON argument. Blank/null/empty array means "no flow". */
    fun parseInput(raw: Any?): Parsed {
        when (raw) {
            null, JSONObject.NULL -> return Parsed.Empty
            is JSONArray -> return parseArray(raw)
            is String -> {
                val text = raw.trim()
                if (text.isEmpty()) return Parsed.Empty
                val arr = runCatching { JSONArray(text) }.getOrNull() ?: return Parsed.Invalid("flow must be a JSON array")
                return parseArray(arr)
            }
            else -> return Parsed.Invalid("flow must be a JSON array")
        }
    }

    /** Parses the persisted column: blank is Empty, malformed JSON is Invalid (never guessed). */
    fun parse(raw: String?): Parsed = parseInput(raw)

    private fun parseArray(arr: JSONArray): Parsed {
        if (arr.length() == 0) return Parsed.Empty
        if (arr.length() < 2) return Parsed.Invalid("flow needs at least 2 steps")
        if (arr.length() > MAX_STEPS) return Parsed.Invalid("flow has more than $MAX_STEPS steps")
        val steps = ArrayList<Step>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: return Parsed.Invalid("flow step ${i + 1} must be an object")
            val keys = o.keys().asSequence().toSet()
            val unknown = keys - setOf("prompt", "routineId")
            if (unknown.isNotEmpty()) return Parsed.Invalid("flow step ${i + 1} has unsupported field ${unknown.first()}")
            val prompt = o.optString("prompt").trim()
            val hasPrompt = prompt.isNotEmpty()
            val rawId = if (o.has("routineId") && !o.isNull("routineId")) o.opt("routineId") else null
            val routineId = when (rawId) {
                null -> null
                is Number -> rawId.toLong()
                is String -> rawId.trim().toLongOrNull()
                else -> null
            }
            val hasId = rawId != null
            if (hasPrompt == hasId) return Parsed.Invalid("flow step ${i + 1} needs exactly one of prompt or routineId")
            if (hasPrompt) {
                if (prompt.length > MAX_PROMPT_CHARS) return Parsed.Invalid("flow step ${i + 1} prompt is too long")
                steps += Step.Prompt(prompt)
            } else {
                if (routineId == null || routineId <= 0) return Parsed.Invalid("flow step ${i + 1} routineId must be a positive routine id")
                steps += Step.SubRoutine(routineId)
            }
        }
        return Parsed.Ok(steps)
    }

    fun encode(steps: List<Step>): String = JSONArray().apply {
        steps.forEach { step ->
            when (step) {
                is Step.Prompt -> put(JSONObject().put("prompt", step.prompt))
                is Step.SubRoutine -> put(JSONObject().put("routineId", step.routineId))
            }
        }
    }.toString()

    /** Replaces only {{output}}. The inserted answer is capped and its braces are neutralised. */
    fun renderPrompt(template: String, previousOutput: String?): String {
        val safe = escapeOutput(previousOutput.orEmpty())
        return template.replace(OUTPUT_TOKEN, safe)
    }

    fun escapeOutput(output: String): String {
        val capped = if (output.length > MAX_OUTPUT_CHARS) output.take(MAX_OUTPUT_CHARS) + "…(truncated)" else output
        return capped.replace("{{", "{ {").replace("}}", "} }")
    }

    /** One short line for the routine screen: the steps without exposing anything secret. */
    fun preview(raw: String?): List<String> = when (val p = parse(raw)) {
        is Parsed.Ok -> p.steps.map { step -> when (step) {
            is Step.Prompt -> step.prompt.lineSequence().firstOrNull()?.take(80).orEmpty().ifBlank { "Prompt" }
            is Step.SubRoutine -> "Routine #${step.routineId}"
        } }
        else -> emptyList()
    }

    /**
     * Runs the flow in order. [runStep] reports the step outcome; a failure or a quiet marker stops the flow.
     * [onStepResult] runs once per attempted step so the caller can persist lastResult after each one.
     */
    suspend fun execute(
        rawFlow: String?,
        initialOutput: String? = null,
        lookup: suspend (Long) -> String? = { null },
        runStep: suspend (Int, String) -> StepResult,
        onStepResult: suspend (Int, StepResult) -> Unit = { _, _ -> },
    ): FlowRun {
        val parsed = parse(rawFlow)
        val steps = when (parsed) {
            is Parsed.Ok -> parsed.steps
            is Parsed.Empty -> return FlowRun(false, false, "flow is empty")
            is Parsed.Invalid -> return FlowRun(false, false, "invalid flow: ${parsed.message}")
        }
        var previous = initialOutput
        val done = ArrayList<String>()
        for ((index, step) in steps.withIndex()) {
            val template = when (step) {
                is Step.Prompt -> step.prompt
                is Step.SubRoutine -> {
                    val prompt = runCatching { lookup(step.routineId) }.getOrNull()
                    if (prompt.isNullOrBlank()) {
                        val failure = "routine #${step.routineId} was not found or has no prompt"
                        onStepResult(index, StepResult(failure = failure))
                        return FlowRun(false, false, "step ${index + 1}: $failure", failedStep = index, steps = done)
                    }
                    prompt
                }
            }
            val prompt = renderPrompt(template, previous)
            val result = try {
                runStep(index, prompt)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                StepResult(failure = t.message ?: t::class.java.simpleName)
            }
            onStepResult(index, result)
            if (result.failure != null) {
                val msg = result.failure.ifBlank { "step failed" }
                return FlowRun(false, false, "step ${index + 1}: $msg", failedStep = index, steps = done)
            }
            if (result.silent) {
                val out = result.output
                return FlowRun(true, true, out, steps = done + out)
            }
            previous = result.output
            done += result.output
        }
        val out = previous.orEmpty()
        return FlowRun(true, false, out, steps = done)
    }
}
