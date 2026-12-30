package com.past9.phoneaos.triggers

import android.content.Context
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.policy.PolicyStore
import org.json.JSONObject

/**
 * Production runner for workflow nodes: prompt nodes run through the injected background prompt callback, routine
 * nodes run the referenced routine's prompt (or P2.6 flow), and script nodes run an existing saved watcher script.
 * Nothing arbitrary is evaluated here, and a paused agent refuses every node before doing work.
 */
fun workflowNodeRunner(
    context: Context,
    db: AppDb,
    settings: SettingsStore,
    runPrompt: suspend (name: String, prompt: String) -> Pair<String, String?>,
    paused: () -> Boolean,
    runPromptWithOrigin: (suspend (name: String, prompt: String, origin: RoutineOrigin) -> Pair<String, String?>)? = null,
): suspend (WorkflowPlan.Node, String, String) -> WorkflowPlan.NodeResult = { node, rendered, workflowName ->
    suspend fun prompt(name: String, text: String): Pair<String, String?> =
        runPromptWithOrigin?.invoke(name, text, RoutineOrigin.WORKFLOW) ?: runPrompt(name, text)
    if (paused()) {
        WorkflowPlan.NodeResult(ok = false, error = "kill_switch: the agent is paused.", retryable = false)
    } else when (node.type) {
        "prompt" -> {
            val (out, err) = prompt("Workflow $workflowName: ${node.id}", rendered)
            if (err != null) WorkflowPlan.NodeResult(ok = false, error = err, retryable = true)
            else WorkflowPlan.NodeResult(ok = true, output = out)
        }
        "routine" -> {
            val routineId = idOf(node.inputs.opt("routineId"))
            val routine = routineId?.let { db.triggers().get(it) }
            if (routine == null) {
                WorkflowPlan.NodeResult(ok = false, error = "routine_not_found", retryable = false)
            } else if (PolicyStore(settings).paused("routine", routine.id.toString()) || PolicyStore(settings).paused("routine", routine.name)) {
                WorkflowPlan.NodeResult(ok = false, error = "kill_switch: that routine is paused.", retryable = false)
            } else {
                val flow = if (settings.routineFlowsEnabled()) RoutineFlow.parse(routine.flowJson) else RoutineFlow.Parsed.Empty
                if (flow is RoutineFlow.Parsed.Ok) {
                    val run = RoutineFlow.execute(
                        rawFlow = routine.flowJson,
                        lookup = { rid -> db.triggers().get(rid)?.prompt },
                        runStep = { index, promptText ->
                            val (out, err) = prompt("Workflow $workflowName: ${node.id} routine ${routine.name} step ${index + 1}", promptText)
                            if (err != null) RoutineFlow.StepResult(failure = err) else RoutineFlow.StepResult(output = out)
                        },
                    )
                    if (run.ok) WorkflowPlan.NodeResult(ok = true, output = run.output)
                    else WorkflowPlan.NodeResult(ok = false, error = run.output, retryable = true)
                } else {
                    val (out, err) = prompt("Workflow $workflowName: ${node.id} routine ${routine.name}", routine.prompt)
                    if (err != null) WorkflowPlan.NodeResult(ok = false, error = err, retryable = true)
                    else WorkflowPlan.NodeResult(ok = true, output = out)
                }
            }
        }
        "script" -> {
            val scriptId = idOf(node.inputs.opt("scriptId")) ?: idOf(node.inputs.opt("routineId"))
            val row = scriptId?.let { db.triggers().get(it) }
            val file = scriptId?.let { Watchers.scriptFile(context, it) }
            if (row == null || file == null || !file.exists()) {
                WorkflowPlan.NodeResult(ok = false, error = "script_not_found", retryable = false)
            } else {
                val state = runCatching { JSONObject(row.cursor).optString("state", "{}") }.getOrDefault("{}")
                val o = Watchers.execute(context, file.readText(), state)
                if (!o.ok) WorkflowPlan.NodeResult(ok = false, error = o.raw.take(500).ifBlank { "script failed" }, retryable = true)
                else WorkflowPlan.NodeResult(ok = true, output = o.message.ifBlank { o.raw.take(1_000) })
            }
        }
        else -> WorkflowPlan.NodeResult(ok = false, error = "unsupported node type", retryable = false)
    }
}

private fun idOf(raw: Any?): Long? = when (raw) {
    is Number -> raw.toLong().takeIf { it > 0 }
    is String -> raw.trim().toLongOrNull()?.takeIf { it > 0 }
    else -> null
}
