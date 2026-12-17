package com.past9.phoneaos.triggers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * P2.7 pure DAG workflow validator, planner and bounded executor. A workflow is a JSON object
 * `{failPolicy:"fail|continue", nodes:[{id,type:"routine|script|prompt",dependsOn:[],inputs?,retries?,onFailure?}]}`
 * (or a bare nodes array). Nodes never contain inline code: a script node references a saved watcher script id, a
 * routine node references a routine id, and a prompt node carries one bounded prompt template. Nothing here touches
 * Android, the model or the network; the runner callback is supplied by the caller.
 */
object WorkflowPlan {
    const val MAX_NODES = 20
    const val MAX_PARALLEL = 4
    const val MAX_RETRIES = 3
    const val MAX_PROMPT_CHARS = 8_000
    const val MAX_OUTPUT_CHARS = 4_000
    const val OUTPUT_TOKEN = "{{output}}"
    val TYPES = setOf("routine", "script", "prompt")
    val FAIL_POLICIES = setOf("fail", "continue")

    data class Node(
        val id: String,
        val type: String,
        val dependsOn: List<String> = emptyList(),
        val inputs: JSONObject = JSONObject(),
        val retries: Int = 0,
        val onFailure: String = "",
    )

    data class Workflow(
        val nodes: List<Node>,
        val failPolicy: String = "fail",
    )

    sealed interface Parsed {
        data class Ok(val workflow: Workflow) : Parsed
        data class Invalid(val message: String) : Parsed
    }

    data class NodeResult(val ok: Boolean, val output: String = "", val error: String? = null, val retryable: Boolean = true)

    data class NodeStatus(
        val id: String,
        val type: String,
        val status: String,
        val attempts: Int = 0,
        val output: String = "",
        val error: String = "",
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id).put("type", type).put("status", status).put("attempts", attempts)
            .put("output", output).put("error", error)
    }

    data class RunResult(
        val ok: Boolean,
        val status: String,
        val outputs: Map<String, String> = emptyMap(),
        val nodes: List<NodeStatus> = emptyList(),
        val error: String = "",
    )

    /** Parses and validates a stored definition or tool argument. Blank is invalid (a workflow needs at least one node). */
    fun parseInput(raw: Any?, failPolicyOverride: String? = null): Parsed {
        val policyFromRaw: String?
        val nodesArray: JSONArray
        when (raw) {
            null, JSONObject.NULL -> return Parsed.Invalid("nodes are required")
            is JSONArray -> { nodesArray = raw; policyFromRaw = null }
            is JSONObject -> {
                nodesArray = raw.optJSONArray("nodes") ?: return Parsed.Invalid("nodes must be an array")
                policyFromRaw = if (raw.has("failPolicy") && !raw.isNull("failPolicy")) raw.optString("failPolicy") else null
                val unknown = raw.keys().asSequence().filter { it !in setOf("nodes", "failPolicy") }.toList()
                if (unknown.isNotEmpty()) return Parsed.Invalid("unsupported workflow field ${unknown.first()}")
            }
            is String -> {
                val text = raw.trim()
                if (text.isEmpty()) return Parsed.Invalid("nodes are required")
                val parsed = runCatching { if (text.startsWith("[")) JSONArray(text) else JSONObject(text) }.getOrNull()
                    ?: return Parsed.Invalid("nodes must be a JSON array or object")
                return parseInput(parsed, failPolicyOverride)
            }
            else -> return Parsed.Invalid("nodes must be an array")
        }
        val policy = (failPolicyOverride?.trim()?.takeIf { it.isNotEmpty() } ?: policyFromRaw?.trim()?.takeIf { it.isNotEmpty() } ?: "fail")
        if (policy !in FAIL_POLICIES) return Parsed.Invalid("failPolicy must be fail or continue")
        if (nodesArray.length() == 0) return Parsed.Invalid("a workflow needs at least 1 node")
        if (nodesArray.length() > MAX_NODES) return Parsed.Invalid("a workflow supports at most $MAX_NODES nodes")
        val nodes = ArrayList<Node>(nodesArray.length())
        val seen = HashSet<String>()
        for (i in 0 until nodesArray.length()) {
            val o = nodesArray.optJSONObject(i) ?: return Parsed.Invalid("node ${i + 1} must be an object")
            val unknownKeys = o.keys().asSequence().filter { it !in setOf("id", "type", "dependsOn", "inputs", "retries", "onFailure") }.toList()
            if (unknownKeys.isNotEmpty()) return Parsed.Invalid("node ${i + 1} has unsupported field ${unknownKeys.first()}")
            val id = o.optString("id").trim()
            if (!Regex("^[A-Za-z0-9_-]{1,40}$").matches(id)) return Parsed.Invalid("node ${i + 1} needs a short id (letters, digits, _ or -)")
            if (!seen.add(id)) return Parsed.Invalid("duplicate node id $id")
            val type = o.optString("type").trim().lowercase()
            if (type !in TYPES) return Parsed.Invalid("node $id has unsupported type (use routine, script or prompt)")
            val deps = ArrayList<String>()
            if (o.has("dependsOn") && !o.isNull("dependsOn")) {
                val rawDeps = o.opt("dependsOn")
                val arr = when (rawDeps) {
                    is JSONArray -> rawDeps
                    else -> return Parsed.Invalid("node $id dependsOn must be an array of node ids")
                }
                for (j in 0 until arr.length()) {
                    val v = arr.opt(j)
                    if (v !is String || v.trim().isEmpty()) return Parsed.Invalid("node $id dependsOn must hold node ids")
                    deps += v.trim()
                }
                if (deps.size != deps.toSet().size) return Parsed.Invalid("node $id has a duplicate dependency")
                if (deps.any { it !in seen && it == id }) return Parsed.Invalid("cycle detected at node $id")
            }
            val inputs = parseInputs(type, id, o)
            if (inputs is InputCheck.Invalid) return Parsed.Invalid(inputs.message)
            val inputObj = (inputs as InputCheck.Ok).inputs
            val retries = if (o.has("retries") && !o.isNull("retries")) {
                val rawRetries = o.opt("retries")
                val r = when (rawRetries) {
                    is Number -> rawRetries.toInt()
                    is String -> rawRetries.trim().toIntOrNull()
                    else -> null
                } ?: return Parsed.Invalid("node $id retries must be a whole number")
                if (r < 0 || r > MAX_RETRIES) return Parsed.Invalid("node $id retries must be between 0 and $MAX_RETRIES")
                r
            } else 0
            val onFailure = if (o.has("onFailure") && !o.isNull("onFailure")) o.optString("onFailure").trim() else ""
            if (onFailure.isNotEmpty() && onFailure !in FAIL_POLICIES) return Parsed.Invalid("node $id onFailure must be fail or continue")
            nodes += Node(id, type, deps, inputObj, retries, onFailure)
        }
        // Every dependency must exist.
        nodes.forEach { n ->
            n.dependsOn.forEach { dep ->
                if (dep == n.id) return Parsed.Invalid("cycle detected at node ${n.id}")
                if (seen.none { it == dep }) return Parsed.Invalid("node ${n.id} depends on unknown node $dep")
            }
        }
        // Kahn's algorithm detects cycles and gives a stable topological order.
        val ordered = try { kotlinOrder(nodes) } catch (e: IllegalArgumentException) {
            return Parsed.Invalid(e.message ?: "cycle detected")
        }
        if (ordered.size != nodes.size) return Parsed.Invalid("cycle detected in workflow nodes")
        return Parsed.Ok(Workflow(nodes, policy))
    }

    private sealed interface InputCheck {
        data class Ok(val inputs: JSONObject) : InputCheck
        data class Invalid(val message: String) : InputCheck
    }

    private fun parseInputs(type: String, id: String, node: JSONObject): InputCheck {
        val raw = node.opt("inputs")
        val inputs = when (raw) {
            null, JSONObject.NULL -> JSONObject()
            is JSONObject -> raw
            is String -> if (raw.isBlank()) JSONObject() else runCatching { JSONObject(raw) }.getOrNull()
                ?: return InputCheck.Invalid("node $id inputs must be a JSON object")
            else -> return InputCheck.Invalid("node $id inputs must be a JSON object")
        }
        val keys = inputs.keys().asSequence().toSet()
        val forbidden = setOf("code", "script", "source", "command", "exec", "eval")
        if (keys.any { it.lowercase() in forbidden }) {
            return InputCheck.Invalid("node $id inputs has unsupported field ${keys.first { it.lowercase() in forbidden }} (no arbitrary code)")
        }
        when (type) {
            "prompt" -> {
                val unknown = keys - setOf("prompt")
                if (unknown.isNotEmpty()) return InputCheck.Invalid("node $id prompt inputs has unsupported field ${unknown.first()}")
                val prompt = inputs.optString("prompt").trim()
                if (prompt.isEmpty()) return InputCheck.Invalid("node $id prompt inputs needs a prompt")
                if (prompt.length > MAX_PROMPT_CHARS) return InputCheck.Invalid("node $id prompt is too long")
            }
            "routine" -> {
                val unknown = keys - setOf("routineId")
                if (unknown.isNotEmpty()) return InputCheck.Invalid("node $id routine inputs has unsupported field ${unknown.first()}")
                if (positiveId(inputs.opt("routineId")) == null) return InputCheck.Invalid("node $id routine inputs needs a positive routineId")
            }
            "script" -> {
                val unknown = keys - setOf("scriptId", "routineId")
                if (unknown.isNotEmpty()) return InputCheck.Invalid("node $id script inputs has unsupported field ${unknown.first()} (script nodes reference a saved script id)")
                val scriptId = positiveId(inputs.opt("scriptId"))
                val routineId = positiveId(inputs.opt("routineId"))
                if ((scriptId == null) == (routineId == null)) return InputCheck.Invalid("node $id script inputs needs exactly one of scriptId or routineId")
            }
        }
        return InputCheck.Ok(JSONObject(inputs.toString()))
    }

    private fun positiveId(raw: Any?): Long? = when (raw) {
        is Number -> raw.toLong().takeIf { it > 0 }
        is String -> raw.trim().toLongOrNull()?.takeIf { it > 0 }
        else -> null
    }

    private fun kotlinOrder(nodes: List<Node>): List<Node> {
        val byId = nodes.associateBy { it.id }
        val indegree = nodes.associate { it.id to it.dependsOn.size }.toMutableMap()
        val dependents = HashMap<String, MutableList<String>>()
        nodes.forEach { n -> n.dependsOn.forEach { d -> dependents.getOrPut(d) { mutableListOf() } += n.id } }
        val queue = java.util.PriorityQueue<String>()
        nodes.forEach { if (indegree[it.id] == 0) queue.add(it.id) }
        val ordered = ArrayList<Node>(nodes.size)
        while (queue.isNotEmpty()) {
            val id = queue.remove()
            ordered += byId.getValue(id)
            dependents[id].orEmpty().forEach { next ->
                val left = (indegree[next] ?: 0) - 1
                indegree[next] = left
                if (left == 0) queue.add(next)
            }
        }
        if (ordered.size != nodes.size) throw IllegalArgumentException("cycle detected in workflow nodes")
        return ordered
    }

    fun topologicalOrder(workflow: Workflow): List<Node> = kotlinOrder(workflow.nodes)

    /** Bounded parallel waves: every node in a level depends only on earlier levels, ties keep declaration order. */
    fun levels(workflow: Workflow): List<List<Node>> {
        val ordered = topologicalOrder(workflow)
        val depth = HashMap<String, Int>()
        ordered.forEach { n -> depth[n.id] = n.dependsOn.maxOfOrNull { (depth[it] ?: 0) + 1 } ?: 0 }
        return ordered.groupBy { depth.getValue(it.id) }.toSortedMap().values.toList()
    }

    /** Canonical stored JSON for a validated workflow. */
    fun encode(workflow: Workflow): String {
        val arr = JSONArray()
        workflow.nodes.forEach { n ->
            val o = JSONObject().put("id", n.id).put("type", n.type).put("dependsOn", JSONArray(n.dependsOn)).put("inputs", n.inputs)
            if (n.retries > 0) o.put("retries", n.retries)
            if (n.onFailure.isNotBlank()) o.put("onFailure", n.onFailure)
            arr.put(o)
        }
        return JSONObject().put("failPolicy", workflow.failPolicy).put("nodes", arr).toString()
    }

    /** Replaces only {{output}} with the direct dependencies' answers joined in dependsOn order, capped and escaped. */
    fun renderPrompt(template: String, dependencyOutputs: List<String>): String {
        val combined = dependencyOutputs.filter { it.isNotBlank() }.joinToString("\n\n")
        return template.replace(OUTPUT_TOKEN, RoutineFlow.escapeOutput(combined))
    }

    fun renderForNode(node: Node, outputs: Map<String, String>): String {
        val deps = node.dependsOn.mapNotNull { outputs[it] }
        if (node.type != "prompt") return deps.filter { it.isNotBlank() }.joinToString("\n\n")
        return renderPrompt(node.inputs.optString("prompt"), deps)
    }

    private class WorkflowAbort(val nodeId: String, val detail: String) : RuntimeException(detail)

    /**
     * Runs the DAG in bounded parallel waves. A node is retried up to its `retries`; a permanent failure under
     * `fail` policy cancels siblings immediately, while `continue` marks dependents skipped and lets independent
     * branches finish. External cancellation cancels every child runner and returns status `cancelled`.
     */
    suspend fun execute(
        workflow: Workflow,
        maxParallel: Int = MAX_PARALLEL,
        runNode: suspend (Node, String) -> NodeResult,
    ): RunResult {
        val statuses = ConcurrentHashMap<String, NodeStatus>()
        val outputs = ConcurrentHashMap<String, String>()
        var aborted: WorkflowAbort? = null
        val limit = maxParallel.coerceIn(1, workflow.nodes.size.coerceAtLeast(1))
        try {
            coroutineScope {
                for (level in levels(workflow)) {
                    val ready = ArrayList<Node>()
                    for (node in level) {
                        val blocked = node.dependsOn.any { dep -> statuses[dep]?.status != "succeeded" }
                        if (blocked) {
                            val err = "dependency did not succeed"
                            statuses[node.id] = NodeStatus(node.id, node.type, "skipped", 0, error = err)
                        } else ready += node
                    }
                    if (ready.isEmpty()) continue
                    val sem = Semaphore(limit)
                    val launched = ready.map { node ->
                        statuses[node.id] = NodeStatus(node.id, node.type, "running", 0)
                        launch {
                            sem.withPermit {
                                val rendered = renderForNode(node, outputs)
                                var attempts = 0
                                var lastError = ""
                                var succeeded = false
                                var retryable = true
                                while (attempts <= node.retries) {
                                    attempts++
                                    val res = try {
                                        runNode(node, rendered)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (t: Throwable) {
                                        NodeResult(ok = false, error = t.message ?: t::class.java.simpleName, retryable = true)
                                    }
                                    if (res.ok) {
                                        outputs[node.id] = res.output
                                        statuses[node.id] = NodeStatus(node.id, node.type, "succeeded", attempts, res.output, "")
                                        succeeded = true
                                        break
                                    }
                                    lastError = res.error ?: "node failed"
                                    retryable = res.retryable
                                    if (!retryable || attempts > node.retries) break
                                }
                                if (!succeeded) {
                                    statuses[node.id] = NodeStatus(node.id, node.type, "failed", attempts, error = lastError)
                                    val policy = node.onFailure.ifBlank { workflow.failPolicy }
                                    if (policy == "fail") throw WorkflowAbort(node.id, lastError)
                                }
                            }
                        }
                    }
                    launched.forEach { it.join() }
                }
                Unit
            }
        } catch (c: CancellationException) {
            withContext(NonCancellable) {
                markCancelled(workflow, statuses)
            }
            return RunResult(false, "cancelled", outputs.snapshot(), orderedStatuses(workflow, statuses), "cancelled")
        } catch (a: WorkflowAbort) {
            aborted = a
            markCancelled(workflow, statuses)
        }
        val nodes = orderedStatuses(workflow, statuses)
        val failed = nodes.filter { it.status != "succeeded" }
        val status = when {
            failed.isEmpty() -> "succeeded"
            else -> "failed"
        }
        val error = aborted?.detail?.let { "node ${aborted?.nodeId}: $it" }
            ?: failed.firstOrNull { it.error.isNotBlank() }?.let { "node ${it.id}: ${it.error}" }
            ?: failed.firstOrNull()?.let { "node ${it.id} ${it.status}" }.orEmpty()
        return RunResult(status == "succeeded", status, outputs.snapshot(), nodes, error)
    }

    private fun markCancelled(workflow: Workflow, statuses: ConcurrentHashMap<String, NodeStatus>) {
        workflow.nodes.forEach { n ->
            val current = statuses[n.id]
            if (current == null) statuses[n.id] = NodeStatus(n.id, n.type, "skipped", 0, error = "not run")
            else if (current.status == "running") statuses[n.id] = current.copy(status = "cancelled", error = "cancelled")
        }
    }

    private fun orderedStatuses(workflow: Workflow, statuses: Map<String, NodeStatus>): List<NodeStatus> =
        workflow.nodes.map { n -> statuses[n.id] ?: NodeStatus(n.id, n.type, "skipped", 0, error = "not run") }

    private fun <K, V> ConcurrentHashMap<K, V>.snapshot(): Map<K, V> = LinkedHashMap(this)
}
