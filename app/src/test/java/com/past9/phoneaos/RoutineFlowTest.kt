package com.past9.phoneaos

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.tools.ScheduleCreateTool
import com.past9.phoneaos.tools.ScheduleUpdateTool
import com.past9.phoneaos.triggers.RoutineFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutineFlowTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private var helper: SupportSQLiteOpenHelper? = null
    private var migrated: AppDb? = null

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        val activityText = mutableListOf<String>()
        val activityMeta = mutableListOf<JSONObject>()
        override suspend fun activity(text: String, meta: JSONObject): Long { activityText += text; activityMeta += meta; return 1 }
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

    @Test fun flowValidationNeedsTwoStepsAndOnlyPromptOrRoutineId() {
        val one = JSONArray().put(JSONObject().put("prompt", "Only one"))
        assertTrue(RoutineFlow.parseInput(one) is RoutineFlow.Parsed.Invalid)
        val valid = JSONArray()
            .put(JSONObject().put("prompt", "Find it"))
            .put(JSONObject().put("routineId", 7))
            .put(JSONObject().put("prompt", "Summarise {{output}}"))
        val parsed = RoutineFlow.parseInput(valid)
        assertTrue(parsed is RoutineFlow.Parsed.Ok)
        val steps = (parsed as RoutineFlow.Parsed.Ok).steps
        assertEquals(3, steps.size)
        assertEquals("Find it", (steps[0] as RoutineFlow.Step.Prompt).prompt)
        assertEquals(7L, (steps[1] as RoutineFlow.Step.SubRoutine).routineId)

        val neither = JSONArray().put(JSONObject().put("prompt", "A")).put(JSONObject())
        assertTrue(RoutineFlow.parseInput(neither) is RoutineFlow.Parsed.Invalid)
        val both = JSONArray().put(JSONObject().put("prompt", "A")).put(JSONObject().put("prompt", "B").put("routineId", 2))
        assertTrue(RoutineFlow.parseInput(both) is RoutineFlow.Parsed.Invalid)
        val arbitrary = JSONArray().put(JSONObject().put("prompt", "A")).put(JSONObject().put("code", "alert(1)"))
        assertTrue("no arbitrary code fields", RoutineFlow.parseInput(arbitrary) is RoutineFlow.Parsed.Invalid)
        val tooMany = JSONArray().apply { repeat(RoutineFlow.MAX_STEPS + 1) { put(JSONObject().put("prompt", "Step $it")) } }
        assertTrue(RoutineFlow.parseInput(tooMany) is RoutineFlow.Parsed.Invalid)
        assertTrue(RoutineFlow.parseInput(JSONArray()) is RoutineFlow.Parsed.Empty)
        assertTrue(RoutineFlow.parseInput("") is RoutineFlow.Parsed.Empty)
    }

    @Test fun outputSubstitutionEscapesAndCapsThePreviousAnswer() {
        assertEquals("Use hello world", RoutineFlow.renderPrompt("Use {{output}}", "hello world"))
        assertEquals("got \$ dollars and \\ slashes", RoutineFlow.renderPrompt("got {{output}}", "\$ dollars and \\ slashes"))
        assertEquals("no token", RoutineFlow.renderPrompt("no token", "ignored"))
        // An answer cannot smuggle a second template token or brace directive into the next prompt.
        val injected = RoutineFlow.renderPrompt("Next: {{output}} then {{output}}", "before {{output}} after")
        assertTrue(injected, injected.contains("before { {output} } after"))
        assertFalse("inserted output is not substituted a second time", injected.contains("before before"))
        val long = "x".repeat(RoutineFlow.MAX_OUTPUT_CHARS + 500)
        val rendered = RoutineFlow.renderPrompt("{{output}}", long)
        assertTrue(rendered.length < long.length)
        assertTrue(rendered.endsWith("…(truncated)"))
    }

    @Test fun aFlowRunsAThenBPassingOutputAndRecordsEveryStep() = runBlocking {
        val flow = JSONArray()
            .put(JSONObject().put("prompt", "Step A"))
            .put(JSONObject().put("prompt", "Step B uses {{output}}"))
        val seen = mutableListOf<String>()
        val recorded = mutableListOf<String>()
        val run = RoutineFlow.execute(
            flow.toString(),
            lookup = { null },
            runStep = { _, prompt ->
                seen += prompt
                if (seen.size == 1) RoutineFlow.StepResult(output = "A-output")
                else RoutineFlow.StepResult(output = "B saw $prompt")
            },
            onStepResult = { index, result -> recorded += "$index:${result.output}" },
        )
        assertTrue(run.ok)
        assertEquals(listOf("Step A", "Step B uses A-output"), seen)
        assertEquals("B saw Step B uses A-output", run.output)
        assertEquals(listOf("0:A-output", "1:B saw Step B uses A-output"), recorded)
    }

    @Test fun aStepFailureStopsTheFlowAndReportsTheStep() = runBlocking {
        val flow = JSONArray()
            .put(JSONObject().put("prompt", "A"))
            .put(JSONObject().put("prompt", "B {{output}}"))
            .put(JSONObject().put("prompt", "C {{output}}"))
        val seen = mutableListOf<String>()
        val run = RoutineFlow.execute(
            flow.toString(),
            lookup = { null },
            runStep = { index, prompt ->
                seen += prompt
                if (index == 1) RoutineFlow.StepResult(failure = "provider offline")
                else RoutineFlow.StepResult(output = "ok-$index")
            },
        )
        assertFalse(run.ok)
        assertEquals(1, run.failedStep)
        assertEquals(2, seen.size)
        assertTrue(run.output.contains("provider offline"))
        assertEquals("step 2: provider offline", run.output)
    }

    @Test fun aQuietMarkerEndsTheFlowQuietlyAndALookupMissStopsIt() = runBlocking {
        val flow = JSONArray()
            .put(JSONObject().put("prompt", "A"))
            .put(JSONObject().put("prompt", "B {{output}}"))
        val seen = mutableListOf<String>()
        val quiet = RoutineFlow.execute(
            flow.toString(),
            lookup = { null },
            runStep = { _, prompt ->
                seen += prompt
                RoutineFlow.StepResult(output = "[[no-update]]", silent = true)
            },
        )
        assertTrue(quiet.ok)
        assertTrue(quiet.silent)
        assertEquals("[[no-update]]", quiet.output)
        assertEquals("nothing runs after a quiet marker", 1, seen.size)

        val missing = RoutineFlow.execute(
            JSONArray().put(JSONObject().put("prompt", "A")).put(JSONObject().put("routineId", 99)).toString(),
            lookup = { id -> if (id == 99L) null else "Prompt $id" },
            runStep = { _, _ -> RoutineFlow.StepResult(output = "unexpected") },
        )
        assertFalse(missing.ok)
        assertEquals(1, missing.failedStep)
        assertTrue(missing.output.contains("routine #99"))
    }

    @Test fun routineToolsValidateAndRoundTripFlowOnlyWhenEnabled() = runBlocking {
        var enabled = false
        val create = ScheduleCreateTool(db.triggers(), flowEnabled = { enabled }) {}
        val update = ScheduleUpdateTool(db.triggers(), flowEnabled = { enabled }) {}
        val flow = JSONArray()
            .put(JSONObject().put("prompt", "Collect facts"))
            .put(JSONObject().put("prompt", "Write it up from {{output}}"))
        val args = JSONObject().put("name", "Research").put("kind", "daily").put("spec", "07:00").put("prompt", "Collect facts").put("flow", flow)

        assertTrue(create.run(args, Ctx()).startsWith("Not created: routine flows are off"))
        assertTrue(db.triggers().list().isEmpty())

        enabled = true
        val created = create.run(args, Ctx())
        assertTrue(created, created.startsWith("Routine #"))
        val id = db.triggers().list().single().id
        val stored = db.triggers().get(id)!!
        val parsed = RoutineFlow.parseInput(stored.flowJson)
        assertTrue(parsed is RoutineFlow.Parsed.Ok)
        assertEquals(2, (parsed as RoutineFlow.Parsed.Ok).steps.size)

        assertTrue("invalid flow refused", create.run(args.put("name", "Bad").put("flow", JSONArray().put(JSONObject().put("prompt", "one"))), Ctx()).startsWith("Not created:"))

        val updatedFlow = JSONArray()
            .put(JSONObject().put("routineId", id))
            .put(JSONObject().put("prompt", "Final from {{output}}"))
        val changed = update.run(JSONObject().put("id", id).put("flow", updatedFlow), Ctx())
        assertTrue(changed, changed.startsWith("Routine #$id updated"))
        val changedParsed = RoutineFlow.parseInput(db.triggers().get(id)!!.flowJson) as RoutineFlow.Parsed.Ok
        assertEquals(2, changedParsed.steps.size)
        assertEquals(id, (changedParsed.steps[0] as RoutineFlow.Step.SubRoutine).routineId)

        // An explicit empty flow clears the chain; a routine without flow is unchanged.
        assertTrue(update.run(JSONObject().put("id", id).put("flow", JSONArray()), Ctx()).startsWith("Routine #$id updated"))
        assertEquals("", db.triggers().get(id)!!.flowJson)
        assertTrue(update.run(JSONObject().put("id", id).put("prompt", "Single prompt"), Ctx()).startsWith("Routine #$id updated"))
        assertEquals("Single prompt", db.triggers().get(id)!!.prompt)
        assertNull(db.triggers().list().firstOrNull { it.name == "Bad" })
    }

    // ---- Room v16 migration -------------------------------------------------------------------------

    private val schema15: JSONObject by lazy {
        val path = "schemas/com.past9.phoneaos.data.AppDb/15.json"
        val file = listOf(File(path), File("app/$path")).first { it.isFile }
        JSONObject(file.readText()).getJSONObject("database")
    }

    private fun creates15(): List<String> {
        val entities = schema15.getJSONArray("entities")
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

    @Test fun migration15To16AddsFlowJsonAndPreservesExistingRoutineRows() = runBlocking {
        ctx.deleteDatabase(NAME)
        val cb = object : SupportSQLiteOpenHelper.Callback(15) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                creates15().forEach(db::execSQL)
                db.execSQL("INSERT INTO triggers (name, kind, spec, prompt, enabled, lastResult, cursor, createdAt, reminder, reminderRingMs, urgent, predicate) " +
                    "VALUES ('Kept routine', 'daily', '07:00', 'Do the old thing', 1, 'old result', '', 42, 'none', 3500, 0, '')")
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(NAME).callback(cb).build(),
        ).also { helper = it }
        old.writableDatabase.close(); old.close(); helper = null
        val open = Room.databaseBuilder(ctx, AppDb::class.java, NAME)
            .addMigrations(AppDb.MIGRATION_8_9, AppDb.MIGRATION_9_10, AppDb.MIGRATION_10_11, AppDb.MIGRATION_11_12, AppDb.MIGRATION_12_13, AppDb.MIGRATION_13_14, AppDb.MIGRATION_14_15, AppDb.MIGRATION_15_16, AppDb.MIGRATION_16_17, AppDb.MIGRATION_17_18, AppDb.MIGRATION_18_19, AppDb.MIGRATION_19_20)
            .allowMainThreadQueries()
            .build().also { migrated = it }
        val oldRow = open.triggers().list().single()
        assertEquals("Kept routine", oldRow.name)
        assertEquals("Do the old thing", oldRow.prompt)
        assertEquals("", oldRow.flowJson)
        val flow = JSONArray().put(JSONObject().put("prompt", "A")).put(JSONObject().put("prompt", "B {{output}}")).toString()
        open.triggers().upsert(TriggerRow(name = "New", kind = "daily", spec = "08:00", prompt = "A", flowJson = flow))
        assertEquals(flow, open.triggers().list().first { it.name == "New" }.flowJson)
    }

    private companion object {
        const val NAME = "routine-flow-migration-test.db"
    }
}
