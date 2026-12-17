package com.past9.phoneaos

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AppKnowledge
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.data.WorkflowRow
import com.past9.phoneaos.tools.WorkflowTools
import com.past9.phoneaos.triggers.WorkflowEngine
import com.past9.phoneaos.triggers.WorkflowPlan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkflowPlanTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private var helper: SupportSQLiteOpenHelper? = null
    private var migrated: AppDb? = null

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 1
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        db = AppDb.inMemory(ctx)
        settings = SettingsStore(ctx).also { it.resetAll() }
    }

    @After fun tearDown() {
        migrated?.close(); helper?.close()
        ctx.deleteDatabase(NAME)
    }

    private fun nodes(vararg specs: JSONObject) = JSONArray().apply { specs.forEach { put(it) } }
    private fun node(id: String, type: String = "prompt", deps: List<String> = emptyList(), inputs: JSONObject? = null, retries: Int = 0, onFailure: String? = null): JSONObject {
        val o = JSONObject().put("id", id).put("type", type).put("dependsOn", JSONArray(deps))
        when (type) {
            "prompt" -> o.put("inputs", inputs ?: JSONObject().put("prompt", "Do $id {{output}}"))
            "routine" -> o.put("inputs", inputs ?: JSONObject().put("routineId", 1))
            "script" -> o.put("inputs", inputs ?: JSONObject().put("scriptId", 1))
        }
        if (retries > 0) o.put("retries", retries)
        if (onFailure != null) o.put("onFailure", onFailure)
        return o
    }

    private fun workflow(vararg nodes: JSONObject): JSONObject = JSONObject().put("nodes", nodes(*nodes))

    @Test fun validationRejectsCyclesDuplicateIdsTooManyNodesAndBadInputs() {
        // cycle
        val cycle = workflow(
            node("a", deps = listOf("b")),
            node("b", deps = listOf("a")),
        )
        val cycleResult = WorkflowPlan.parseInput(cycle)
        assertTrue(cycleResult is WorkflowPlan.Parsed.Invalid)
        assertTrue((cycleResult as WorkflowPlan.Parsed.Invalid).message.contains("cycle"))

        // self dependency is a cycle too
        assertTrue((WorkflowPlan.parseInput(workflow(node("a", deps = listOf("a")))) as WorkflowPlan.Parsed.Invalid).message.contains("cycle"))

        // duplicate ids
        val dup = workflow(node("a"), node("a"))
        val dupResult = WorkflowPlan.parseInput(dup)
        assertTrue(dupResult is WorkflowPlan.Parsed.Invalid)
        assertTrue((dupResult as WorkflowPlan.Parsed.Invalid).message.contains("duplicate"))

        // max 20 nodes
        val max = JSONArray().apply { (0 until WorkflowPlan.MAX_NODES).forEach { put(node("n$it")) } }
        assertTrue(WorkflowPlan.parseInput(JSONObject().put("nodes", max)) is WorkflowPlan.Parsed.Ok)
        val tooMany = JSONArray().apply { (0 until WorkflowPlan.MAX_NODES + 1).forEach { put(node("n$it")) } }
        val tooManyResult = WorkflowPlan.parseInput(JSONObject().put("nodes", tooMany))
        assertTrue(tooManyResult is WorkflowPlan.Parsed.Invalid)
        assertTrue((tooManyResult as WorkflowPlan.Parsed.Invalid).message.contains("20"))

        // empty, unknown type, unknown dependency, bad retries, bad fail policy
        assertTrue(WorkflowPlan.parseInput(workflow()) is WorkflowPlan.Parsed.Invalid)
        assertTrue(WorkflowPlan.parseInput(workflow(JSONObject().put("id", "a").put("type", "shell"))) is WorkflowPlan.Parsed.Invalid)
        assertTrue(WorkflowPlan.parseInput(workflow(node("a", deps = listOf("missing")))) is WorkflowPlan.Parsed.Invalid)
        assertTrue(WorkflowPlan.parseInput(workflow(node("a", retries = 99))) is WorkflowPlan.Parsed.Invalid)
        assertTrue(WorkflowPlan.parseInput(JSONObject().put("nodes", nodes(node("a"))).put("failPolicy", "explode")) is WorkflowPlan.Parsed.Invalid)

        // no arbitrary code / inline script: script node must reference a saved script id
        val inlineScript = JSONObject().put("id", "s").put("type", "script").put("dependsOn", JSONArray())
            .put("inputs", JSONObject().put("script", "alert(1)"))
        val inlineResult = WorkflowPlan.parseInput(workflow(inlineScript))
        assertTrue(inlineResult is WorkflowPlan.Parsed.Invalid)
        val inlineMsg = (inlineResult as WorkflowPlan.Parsed.Invalid).message
        assertTrue(inlineMsg.contains("script") || inlineMsg.contains("code") || inlineMsg.contains("unsupported"))

        val codeInPrompt = JSONObject().put("id", "p").put("type", "prompt").put("dependsOn", JSONArray())
            .put("inputs", JSONObject().put("prompt", "Do it").put("code", "evil()"))
        assertTrue(WorkflowPlan.parseInput(workflow(codeInPrompt)) is WorkflowPlan.Parsed.Invalid)

        // valid JSON string form accepted
        val valid = workflow(node("a"), node("b", deps = listOf("a")))
        val parsed = WorkflowPlan.parseInput(valid.toString())
        assertTrue(parsed is WorkflowPlan.Parsed.Ok)
        assertEquals(listOf("a", "b"), (parsed as WorkflowPlan.Parsed.Ok).workflow.nodes.map { it.id })
    }

    @Test fun topologicalOrderAndLevelsAreStableAndDeterministic() {
        val parsed = WorkflowPlan.parseInput(workflow(
            node("d", deps = listOf("b", "c")),
            node("c", deps = listOf("a")),
            node("b", deps = listOf("a")),
            node("a"),
        ))
        assertTrue(parsed is WorkflowPlan.Parsed.Ok)
        val wf = (parsed as WorkflowPlan.Parsed.Ok).workflow
        assertEquals(listOf("a", "b", "c", "d"), WorkflowPlan.topologicalOrder(wf).map { it.id })
        assertEquals(listOf(listOf("a"), listOf("b", "c"), listOf("d")), WorkflowPlan.levels(wf).map { level -> level.map { it.id } })
    }

    @Test fun parallelBranchesAreBoundedAndPromptRenderingCombinesDependencyOutputs() = runBlocking {
        val parsed = WorkflowPlan.parseInput(workflow(
            node("a"),
            node("b"),
            node("c", deps = listOf("a", "b"), inputs = JSONObject().put("prompt", "Combine {{output}}")),
        )) as WorkflowPlan.Parsed.Ok
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val seenPrompts = java.util.Collections.synchronizedMap(mutableMapOf<String, String>())
        val result = WorkflowPlan.execute(parsed.workflow, maxParallel = 2) { n, prompt ->
            val now = active.incrementAndGet()
            peak.accumulateAndGet(now) { x, y -> maxOf(x, y) }
            try {
                if (n.id == "a" || n.id == "b") {
                    delay(60)
                    WorkflowPlan.NodeResult(ok = true, output = "out-${n.id}")
                } else {
                    seenPrompts[n.id] = prompt
                    WorkflowPlan.NodeResult(ok = true, output = "final")
                }
            } finally {
                active.decrementAndGet()
            }
        }
        assertTrue(result.ok)
        assertEquals("succeeded", result.status)
        assertEquals(2, peak.get())
        assertTrue("c receives both dependency outputs", seenPrompts.getValue("c").contains("out-a") && seenPrompts.getValue("c").contains("out-b"))
        assertEquals(mapOf("a" to "out-a", "b" to "out-b", "c" to "final"), result.outputs)
    }

    @Test fun retrySucceedsAndFailFastStopsDependentNodes() = runBlocking {
        val parsed = WorkflowPlan.parseInput(workflow(
            node("flaky", retries = 2),
            node("after", deps = listOf("flaky")),
        )) as WorkflowPlan.Parsed.Ok
        val calls = AtomicInteger(0)
        val retried = WorkflowPlan.execute(parsed.workflow) { n, _ ->
            if (n.id == "flaky" && calls.incrementAndGet() < 3) WorkflowPlan.NodeResult(ok = false, error = "temporary")
            else WorkflowPlan.NodeResult(ok = true, output = "ok-${n.id}")
        }
        assertTrue(retried.ok)
        assertEquals("succeeded", retried.status)
        assertEquals(3, retried.nodes.first { it.id == "flaky" }.attempts)
        assertEquals("succeeded", retried.nodes.first { it.id == "after" }.status)

        // exhaust retries under fail policy: run fails and dependent is skipped
        val failed = WorkflowPlan.execute(parsed.workflow) { n, _ ->
            if (n.id == "flaky") WorkflowPlan.NodeResult(ok = false, error = "still broken")
            else WorkflowPlan.NodeResult(ok = true, output = "unexpected")
        }
        assertFalse(failed.ok)
        assertEquals("failed", failed.status)
        val flaky = failed.nodes.first { it.id == "flaky" }
        assertEquals("failed", flaky.status)
        assertEquals(3, flaky.attempts)
        assertEquals("still broken", flaky.error)
        assertEquals("skipped", failed.nodes.first { it.id == "after" }.status)
        assertFalse(failed.outputs.containsKey("after"))
    }

    @Test fun continuePolicyLetsIndependentBranchesFinishWhileDependentsAreSkipped() = runBlocking {
        val parsed = WorkflowPlan.parseInput(JSONObject().put("failPolicy", "continue").put("nodes", nodes(
            node("bad", onFailure = "continue"),
            node("dependent", deps = listOf("bad")),
            node("independent"),
        ))) as WorkflowPlan.Parsed.Ok
        val result = WorkflowPlan.execute(parsed.workflow) { n, _ ->
            if (n.id == "bad") WorkflowPlan.NodeResult(ok = false, error = "boom")
            else WorkflowPlan.NodeResult(ok = true, output = "ok-${n.id}")
        }
        assertFalse(result.ok)
        assertEquals("failed", result.status)
        assertEquals("failed", result.nodes.first { it.id == "bad" }.status)
        assertEquals("skipped", result.nodes.first { it.id == "dependent" }.status)
        assertEquals("succeeded", result.nodes.first { it.id == "independent" }.status)
        assertEquals(mapOf("independent" to "ok-independent"), result.outputs)
    }

    @Test fun cancellationKillsChildWorkAndPersistsCancelledStatus(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val childCancelled = CompletableDeferred<Unit>()
        val engine = WorkflowEngine(db.workflows(), scope) { n, _, _ ->
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                childCancelled.complete(Unit)
            }
            WorkflowPlan.NodeResult(ok = true, output = n.id)
        }
        val row = WorkflowRow(name = "Cancel me", definitionJson = workflow(node("a")).toString())
        val workflowId = db.workflows().insert(row)
        val parsed = WorkflowPlan.parseInput(db.workflows().get(workflowId)!!.definitionJson) as WorkflowPlan.Parsed.Ok
        val runId = engine.start(workflowId, parsed.workflow, "fail")
        withTimeout(5_000) { started.await() }
        assertNotNull(db.workflows().latestRun(workflowId))
        assertEquals("running", db.workflows().latestRun(workflowId)!!.status)
        assertTrue(engine.cancel(runId))
        withTimeout(5_000) { childCancelled.await() }
        val settled = withTimeout(5_000) {
            var run = db.workflows().runById(runId)
            while (run != null && run.status == "running") { delay(10); run = db.workflows().runById(runId) }
            run
        }
        assertNotNull(settled)
        assertEquals("cancelled", settled!!.status)
        assertNotNull(settled.finishedAt)
        assertTrue(settled.nodeStatusesJson.contains("cancelled"))
        assertFalse(engine.cancel(runId))
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        Unit
    }

    @Test fun recoverInterruptedMarksRunningRowsCancelledAtStartup() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = WorkflowEngine(db.workflows(), scope) { n, _, _ -> WorkflowPlan.NodeResult(ok = true, output = n.id) }
        val workflowId = db.workflows().insert(WorkflowRow(name = "Interrupted", definitionJson = workflow(node("a")).toString()))
        val runId = db.workflows().insertRun(com.past9.phoneaos.data.WorkflowRunRow(workflowId = workflowId, status = "running", startedAt = 1))
        assertEquals(1, engine.recoverInterrupted())
        val row = db.workflows().runById(runId)!!
        assertEquals("cancelled", row.status)
        assertEquals("interrupted", row.error)
        assertNotNull(row.finishedAt)
        assertEquals(0, engine.recoverInterrupted())
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        Unit
    }

    @Test fun workflowToolsValidateListRunAndAreFlaggedOffByDefault(): Unit = runBlocking {
        assertFalse(settings.workflowsEnabled())
        settings.setWorkflowsEnabled(true)
        assertTrue(settings.workflowsEnabled())

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = WorkflowEngine(db.workflows(), scope) { n, prompt, _ ->
            WorkflowPlan.NodeResult(ok = true, output = "done-${n.id}:$prompt")
        }
        var flag = false
        val tools = WorkflowTools.all(db, engine, { flag }, paused = { false }).associateBy { it.spec.name }
        assertEquals(setOf("workflow_create", "workflow_list", "workflow_run", "workflow_cancel"), tools.keys)
        tools.keys.forEach { assertTrue("AppKnowledge must cover $it", AppKnowledge.covers(it)) }

        val args = JSONObject().put("name", "Daily digest")
            .put("nodes", nodes(node("a", inputs = JSONObject().put("prompt", "Say hello")), node("b", deps = listOf("a"), inputs = JSONObject().put("prompt", "Then {{output}}"))))
        assertTrue(tools.getValue("workflow_create").run(args, Ctx()).startsWith("not_enabled"))
        assertTrue(db.workflows().list().isEmpty())

        flag = true
        val created = JSONObject(tools.getValue("workflow_create").run(args, Ctx()))
        val id = created.getLong("id")
        assertEquals("Daily digest", created.getString("name"))
        assertEquals(1, db.workflows().list().size)
        assertTrue("duplicate name refused", tools.getValue("workflow_create").run(args, Ctx()).startsWith("invalid_input"))
        assertTrue("cycle refused by tool", tools.getValue("workflow_create").run(JSONObject().put("name", "Bad").put("nodes", nodes(node("a", deps = listOf("a")))), Ctx()).startsWith("invalid_input"))

        val list = JSONObject(tools.getValue("workflow_list").run(JSONObject(), Ctx()))
        assertEquals(1, list.getJSONArray("workflows").length())

        val runRes = JSONObject(tools.getValue("workflow_run").run(JSONObject().put("name", "Daily digest"), Ctx()))
        val runId = runRes.getLong("runId")
        val finished = withTimeout(5_000) {
            var run = db.workflows().runById(runId)
            while (run != null && run.status == "running") { delay(10); run = db.workflows().runById(runId) }
            run
        }
        assertNotNull(finished)
        assertEquals("error=${finished!!.error} nodes=${finished.nodeStatusesJson}", "succeeded", finished.status)
        assertTrue(finished.output.contains("done-b"))
        assertTrue(finished.nodeStatusesJson.contains("\"succeeded\""))
        val listed = JSONObject(tools.getValue("workflow_list").run(JSONObject(), Ctx())).getJSONArray("workflows").getJSONObject(0)
        assertEquals("succeeded", listed.getJSONObject("lastRun").getString("status"))
        assertFalse(tools.getValue("workflow_cancel").run(JSONObject().put("run_id", runId), Ctx()).contains("\"cancelled\":true"))

        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        Unit
    }

    @Test fun pausedAgentCannotRunWorkflow(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = WorkflowEngine(db.workflows(), scope) { n, _, _ -> WorkflowPlan.NodeResult(ok = true, output = n.id) }
        val tools = WorkflowTools.all(db, engine, { true }, paused = { true }).associateBy { it.spec.name }
        val created = JSONObject(tools.getValue("workflow_create").run(JSONObject().put("name", "W").put("nodes", nodes(node("a"))), Ctx()))
        val out = tools.getValue("workflow_run").run(JSONObject().put("id", created.getLong("id")), Ctx())
        assertTrue(out.startsWith("paused"))
        assertTrue(db.workflows().runs(created.getLong("id")).isEmpty())
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        Unit
    }

    // ---- Room v18 migration -------------------------------------------------------------------------

    private val schema17: JSONObject by lazy {
        val path = "schemas/com.past9.phoneaos.data.AppDb/17.json"
        val file = listOf(File(path), File("app/$path")).first { it.isFile }
        JSONObject(file.readText()).getJSONObject("database")
    }

    private fun creates17(): List<String> {
        val entities = schema17.getJSONArray("entities")
        val sql = mutableListOf<String>()
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            sql += entity.getString("createSql").replace("\${TABLE_NAME}", table)
            val indices = entity.optJSONArray("indices") ?: continue
            for (j in 0 until indices.length()) sql += indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)
        }
        return sql
    }

    @Test fun migration17To18CreatesWorkflowTablesAndPreservesExistingRows() = runBlocking {
        ctx.deleteDatabase(NAME)
        val cb = object : SupportSQLiteOpenHelper.Callback(17) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                creates17().forEach(db::execSQL)
                db.execSQL("INSERT INTO chat_items (kind, text, meta, createdAt) VALUES ('user', 'kept row', '{}', 42)")
                db.execSQL("INSERT INTO deals (title, contactId, stage, valueCents, currency, nextStepAt, notes, createdAt, updatedAt) VALUES ('Kept deal', NULL, 'lead', 100, 'USD', NULL, '', 1, 1)")
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(NAME).callback(cb).build(),
        ).also { helper = it }
        old.writableDatabase.close(); old.close(); helper = null
        val open = Room.databaseBuilder(ctx, AppDb::class.java, NAME)
            .addMigrations(AppDb.MIGRATION_17_18, AppDb.MIGRATION_18_19, AppDb.MIGRATION_19_20)
            .allowMainThreadQueries()
            .build().also { migrated = it }
        assertEquals("kept row", open.chat().items().single().text)
        assertEquals("Kept deal", open.deals().all().single().title)
        val id = open.workflows().insert(WorkflowRow(name = "After upgrade", definitionJson = "{}"))
        assertEquals("After upgrade", open.workflows().get(id)!!.name)
        val runId = open.workflows().insertRun(com.past9.phoneaos.data.WorkflowRunRow(workflowId = id, status = "running", startedAt = 1))
        assertEquals("running", open.workflows().runById(runId)!!.status)
    }

    private companion object { const val NAME = "workflow-migration-test.db" }
}
