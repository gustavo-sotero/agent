package com.past9.phoneaos.triggers

import com.past9.phoneaos.data.WorkflowDao
import com.past9.phoneaos.data.WorkflowRow
import com.past9.phoneaos.data.WorkflowRunRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap

/**
 * Persists workflow runs and owns the active jobs so workflow_cancel can stop a run and every child runner.
 * The runner callback is injected by AgentRuntime (model/unattended boundary); tests inject a fake one.
 */
class WorkflowEngine(
    private val dao: WorkflowDao,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val runner: suspend (WorkflowPlan.Node, String, String) -> WorkflowPlan.NodeResult,
) {
    private val jobs = ConcurrentHashMap<Long, Job>()

    /** Inserts a running row and launches execution; returns the persisted run id immediately. */
    suspend fun start(workflowId: Long, workflow: WorkflowPlan.Workflow, failPolicy: String = workflow.failPolicy, maxParallel: Int = WorkflowPlan.MAX_PARALLEL): Long {
        val name = dao.get(workflowId)?.name ?: "workflow-$workflowId"
        val runId = dao.insertRun(WorkflowRunRow(workflowId = workflowId, status = "running", startedAt = clock()))
        val job = scope.launch {
            try {
                val result = WorkflowPlan.execute(workflow, maxParallel) { node, rendered ->
                    runner(node, rendered, name)
                }
                withContext(NonCancellable) { persist(runId, result) }
            } catch (c: CancellationException) {
                withContext(NonCancellable) {
                    dao.finishRunStatus(runId, "cancelled", "cancelled", clock())
                }
                throw c
            } catch (t: Throwable) {
                withContext(NonCancellable) {
                    dao.finishRunStatus(runId, "failed", t.message ?: t::class.java.simpleName, clock())
                }
            } finally {
                jobs.remove(runId)
            }
        }
        jobs[runId] = job
        return runId
    }

    /** Executes inline in the caller's coroutine and returns the persisted run row (used by tests and manual runs). */
    suspend fun runNow(workflowRow: WorkflowRow, workflow: WorkflowPlan.Workflow, failPolicy: String = workflowRow.failPolicy, maxParallel: Int = WorkflowPlan.MAX_PARALLEL): WorkflowRunRow {
        val runId = dao.insertRun(WorkflowRunRow(workflowId = workflowRow.id, status = "running", startedAt = clock()))
        val result = WorkflowPlan.execute(workflow, maxParallel) { node, rendered ->
            runner(node, rendered, workflowRow.name)
        }
        persist(runId, result)
        return dao.runById(runId)!!
    }

    /** Cancels an active run (and its child work). Returns true when there was something to cancel. */
    suspend fun cancel(runId: Long): Boolean {
        val job = jobs[runId]
        if (job != null) {
            job.cancel()
            // Wait briefly so the cancelled status is persisted before the tool reports back.
            withTimeoutOrNull(CANCEL_WAIT_MS) { job.join() }
            return true
        }
        val row = dao.runById(runId)
        if (row != null && row.status == "running") {
            dao.finishRunStatus(runId, "cancelled", "cancelled after restart", clock())
            return true
        }
        return false
    }

    /** Runs left `running` by a killed process are marked cancelled on startup so status never lies. */
    suspend fun recoverInterrupted(): Int {
        val rows = dao.running()
        rows.forEach { dao.finishRunStatus(it.id, "cancelled", "interrupted", clock()) }
        return rows.size
    }

    private suspend fun persist(runId: Long, result: WorkflowPlan.RunResult) {
        val arr = JSONArray()
        result.nodes.forEach { arr.put(it.toJson()) }
        val output = result.outputs.values.joinToString("\n\n")
        dao.finishRun(runId, result.status, arr.toString(), output, result.error, clock())
    }

    private companion object { const val CANCEL_WAIT_MS = 5_000L }
}
