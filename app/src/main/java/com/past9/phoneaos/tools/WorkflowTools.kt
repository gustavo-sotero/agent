package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.WorkflowRow
import com.past9.phoneaos.triggers.WorkflowEngine
import com.past9.phoneaos.triggers.WorkflowPlan
import org.json.JSONArray
import org.json.JSONObject

private const val WORKFLOWS_OFF = "not_enabled: workflows are off; the user can turn them on in Settings."

private fun workflowJson(row: WorkflowRow, lastRun: com.past9.phoneaos.data.WorkflowRunRow?): JSONObject {
    val parsed = WorkflowPlan.parseInput(row.definitionJson)
    val nodes = if (parsed is WorkflowPlan.Parsed.Ok) JSONArray(parsed.workflow.nodes.map { it.id }) else JSONArray()
    val o = JSONObject()
        .put("id", row.id).put("name", row.name).put("failPolicy", row.failPolicy)
        .put("nodes", nodes).put("nodeCount", nodes.length())
        .put("createdAt", row.createdAt).put("updatedAt", row.updatedAt)
    if (lastRun != null) {
        o.put("lastRun", JSONObject()
            .put("id", lastRun.id).put("status", lastRun.status)
            .put("startedAt", lastRun.startedAt)
            .put("finishedAt", lastRun.finishedAt ?: JSONObject.NULL)
            .put("output", lastRun.output.take(4_000)).put("error", lastRun.error))
    } else o.put("lastRun", JSONObject.NULL)
    return o
}

class WorkflowCreateTool(private val db: AppDb, private val enabled: () -> Boolean, private val clock: () -> Long = System::currentTimeMillis) : Tool {
    override val spec = ToolSpec("workflow_create",
        "Create a DAG workflow (feature-flagged off): name plus nodes [{id,type:\"routine|script|prompt\",dependsOn:[],inputs?,retries?,onFailure?}]. At most 20 nodes, unique ids, acyclic; prompt nodes need inputs.prompt ({{output}} receives direct dependencies' outputs), routine nodes need inputs.routineId, script nodes need a saved watcher inputs.scriptId or inputs.routineId (no inline code). Optional failPolicy fail|continue (default fail) and per-node retries 0-3.",
        schema(listOf("name", "nodes"),
            "name" to str("Unique workflow name"),
            "nodes" to JSONObject().put("type", "array").put("description", "Array of nodes {id,type,dependsOn,inputs,retries?,onFailure?} or an object {nodes:[...],failPolicy}"),
            "fail_policy" to str("fail (cancel on first failure; default) or continue (skip dependents, let independent branches finish)"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!enabled()) return WORKFLOWS_OFF
        val name = input.optString("name").trim()
        if (name.isEmpty() || name.length > 120) return "invalid_input: name is required (up to 120 characters)"
        val rawNodes = if (input.has("nodes")) input.opt("nodes") else input.opt("definition")
            ?: return "invalid_input: nodes are required"
        val policy = input.optString("fail_policy").trim().takeIf { it.isNotEmpty() }
        val parsed = WorkflowPlan.parseInput(rawNodes, policy)
        if (parsed is WorkflowPlan.Parsed.Invalid) return "invalid_input: ${parsed.message}"
        val workflow = (parsed as WorkflowPlan.Parsed.Ok).workflow
        if (db.workflows().byName(name) != null) return "invalid_input: a workflow named \"$name\" already exists"
        val now = clock()
        val id = db.workflows().insert(WorkflowRow(name = name, definitionJson = WorkflowPlan.encode(workflow),
            failPolicy = workflow.failPolicy, createdAt = now, updatedAt = now))
        return JSONObject().put("id", id).put("name", name).put("failPolicy", workflow.failPolicy)
            .put("nodes", JSONArray(workflow.nodes.map { it.id })).toString()
    }
}

class WorkflowListTool(private val db: AppDb, private val enabled: () -> Boolean) : Tool {
    override val spec = ToolSpec("workflow_list",
        "List DAG workflows with node ids, fail policy and the latest persisted run status. Feature-flagged off.",
        schema(emptyList()),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!enabled()) return WORKFLOWS_OFF
        val arr = JSONArray()
        db.workflows().list().forEach { row -> arr.put(workflowJson(row, db.workflows().latestRun(row.id))) }
        return JSONObject().put("workflows", arr).toString()
    }
}

class WorkflowRunTool(
    private val db: AppDb,
    private val engine: WorkflowEngine,
    private val enabled: () -> Boolean,
    private val paused: () -> Boolean,
) : Tool {
    override val spec = ToolSpec("workflow_run",
        "Start a stored DAG workflow by id or name and return its run id immediately; status is persisted and readable with workflow_list. Refused while the agent is paused. Feature-flagged off.",
        schema(emptyList(),
            "id" to int("Workflow id"),
            "name" to str("Workflow name (alternative to id)"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!enabled()) return WORKFLOWS_OFF
        if (paused()) return "paused: the agent is paused."
        val row = resolveWorkflow(db, input) ?: return "not_found: no matching workflow"
        val parsed = WorkflowPlan.parseInput(row.definitionJson)
        if (parsed is WorkflowPlan.Parsed.Invalid) return "invalid_input: stored workflow is invalid: ${parsed.message}"
        val workflow = (parsed as WorkflowPlan.Parsed.Ok).workflow
        val runId = engine.start(row.id, workflow, row.failPolicy)
        return JSONObject().put("runId", runId).put("workflowId", row.id).put("name", row.name).put("status", "running").toString()
    }
}

class WorkflowCancelTool(private val engine: WorkflowEngine, private val enabled: () -> Boolean) : Tool {
    override val spec = ToolSpec("workflow_cancel",
        "Cancel a running DAG workflow run and stop its child work; the run status becomes cancelled. Feature-flagged off.",
        schema(listOf("run_id"),
            "run_id" to int("Run id returned by workflow_run"),
            "id" to int("Alias for run_id"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!enabled()) return WORKFLOWS_OFF
        val raw = if (input.has("run_id")) input.opt("run_id") else input.opt("id")
        val runId = when (raw) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull()
            else -> null
        } ?: return "invalid_input: run_id is required"
        if (runId <= 0) return "invalid_input: run_id must be positive"
        val cancelled = engine.cancel(runId)
        return JSONObject().put("runId", runId).put("cancelled", cancelled).toString()
    }
}

internal suspend fun resolveWorkflow(db: AppDb, input: JSONObject): WorkflowRow? {
    val rawId = if (input.has("id")) input.opt("id") else input.opt("workflow_id")
    val id = when (rawId) {
        is Number -> rawId.toLong()
        is String -> rawId.trim().toLongOrNull()
        else -> null
    }
    if (id != null && id > 0) return db.workflows().get(id)
    if (rawId is String && rawId.isNotBlank() && id == null) return db.workflows().byName(rawId.trim())
    val name = input.optString("name").trim()
    if (name.isNotEmpty()) return db.workflows().byName(name)
    return null
}

object WorkflowTools {
    /** The P2.7 workflow tool set, registered by AgentRuntime only while SettingsStore.workflowsEnabled() is on. */
    fun all(
        db: AppDb,
        engine: WorkflowEngine,
        enabled: () -> Boolean,
        paused: () -> Boolean,
        clock: () -> Long = System::currentTimeMillis,
    ): List<Tool> = listOf(
        WorkflowCreateTool(db, enabled, clock),
        WorkflowListTool(db, enabled),
        WorkflowRunTool(db, engine, enabled, paused),
        WorkflowCancelTool(engine, enabled),
    )
}
