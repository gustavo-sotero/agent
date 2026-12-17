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
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.RoutineSync
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ScheduleCreateTool
import com.past9.phoneaos.tools.ScheduleListTool
import com.past9.phoneaos.tools.ScheduleUpdateTool
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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

/** A6.2: hybrid routine location (Room v20), tool validation and server mirror sync. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutineLocationTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer
    private var helper: SupportSQLiteOpenHelper? = null
    private var migrated: AppDb? = null
    private val name = "routine-location-migration.db"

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
        server = MockWebServer(); server.start()
    }

    @After fun tearDown() {
        migrated?.close(); helper?.close()
        db.close()
        server.shutdown()
        ctx.deleteDatabase(name)
    }

    @Test fun toolsRefuseServerLocationWithoutServerAndStoreItWhenLinked(): Unit = runBlocking {
        val create = ScheduleCreateTool(db.triggers()) {}
        val update = ScheduleUpdateTool(db.triggers()) {}
        val base = JSONObject().put("name", "Morning").put("kind", "daily").put("spec", "07:00").put("prompt", "Summarise")

        val refused = create.run(JSONObject(base.toString()).put("location", "server"), Ctx())
        assertTrue(refused, refused.startsWith("Not created:") && refused.contains("linked personal server"))
        assertTrue(db.triggers().list().isEmpty())

        assertTrue(create.run(base, Ctx()).startsWith("Routine #"))
        val row = db.triggers().list().single()
        assertEquals("phone", row.location)

        // Unsupported phone-only kind cannot be moved off the phone.
        val email = create.run(JSONObject().put("name", "Mail").put("kind", "email").put("spec", "from:x").put("prompt", "y").put("location", "server"), Ctx())
        assertTrue(email, email.startsWith("Not created:"))

        val linkedCreate = ScheduleCreateTool(db.triggers(), serverLinked = { true }) {}
        assertTrue(linkedCreate.run(JSONObject().put("name", "Auto").put("kind", "daily").put("spec", "08:00").put("prompt", "Run").put("location", "auto"), Ctx()).startsWith("Routine #"))
        assertEquals("auto", db.triggers().list().first { it.name == "Auto" }.location)
        assertTrue(ScheduleListTool(db.triggers()).run(JSONObject(), Ctx()).contains("runs auto"))

        val linkedUpdate = ScheduleUpdateTool(db.triggers(), serverLinked = { true }) {}
        assertTrue(linkedUpdate.run(JSONObject().put("id", row.id).put("location", "server"), Ctx()).startsWith("Routine #"))
        assertEquals("server", db.triggers().get(row.id)!!.location)
        val badKind = linkedUpdate.run(JSONObject().put("id", row.id).put("kind", "notification").put("spec", "App|x").put("location", "server"), Ctx())
        assertTrue(badKind, badKind.startsWith("Not changed:"))
        assertEquals("server", db.triggers().get(row.id)!!.location)
    }

    @Test fun routineSyncPushesDefinitionAndDeletesIdempotently(): Unit = runBlocking {
        val row = TriggerRow(id = 7, name = "Morning", kind = "daily", spec = "07:00", prompt = "Summarise", location = "server")
        // Without a configured server nothing is sent.
        assertNull(RoutineSync.push(ServerLink(settings), row))
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val link = ServerLink(settings)
        assertTrue(link.configured)

        server.enqueue(MockResponse().setBody("""{"routine":{"routineId":"7"}}"""))
        RoutineSync.push(link, row)
        val req = server.takeRequest()
        assertEquals("POST", req.method); assertEquals("/v1/routines", req.path)
        assertEquals("Bearer tok", req.getHeader("Authorization"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("7", body.getString("routineId"))
        assertEquals("server", body.getString("location"))
        assertEquals("daily", body.getJSONObject("schedule").getString("kind"))
        assertEquals("07:00", body.getJSONObject("schedule").getString("spec"))
        assertTrue(body.getBoolean("enabled"))

        // Phone-only kinds and missing ids are never pushed.
        assertNull(RoutineSync.push(link, row.copy(kind = "watch")))
        assertNull(RoutineSync.push(link, row.copy(id = 0)))
        assertEquals(0, server.requestCount - 1)

        // Delete tolerates a routine the server never mirrored.
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"missing"}}"""))
        assertTrue(RoutineSync.delete(link, 7))
        val del = server.takeRequest(); assertEquals("DELETE", del.method); assertEquals("/v1/routines/7", del.path)
        assertFalse(RoutineSync.delete(ServerLink(settings.apply { resetAll() }), 7))
    }

    private fun creates19(): List<String> {
        val path = "schemas/com.past9.phoneaos.data.AppDb/19.json"
        val file = listOf(File(path), File("app/$path")).first { it.isFile }
        val schema = JSONObject(file.readText()).getJSONObject("database")
        val entities = schema.getJSONArray("entities")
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

    @Test fun migration19To20DefaultsRoutineLocationToPhone(): Unit = runBlocking {
        ctx.deleteDatabase(name)
        val cb = object : SupportSQLiteOpenHelper.Callback(19) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                creates19().forEach(db::execSQL)
                db.execSQL("INSERT INTO triggers (name, kind, spec, prompt, enabled, lastResult, cursor, createdAt, reminder, reminderRingMs, urgent, predicate, flowJson) VALUES ('Kept', 'daily', '07:00', 'p', 1, '', '', 42, 'none', 3500, 0, '', '')")
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(name).callback(cb).build(),
        ).also { helper = it }
        old.writableDatabase.close(); old.close(); helper = null
        val open = Room.databaseBuilder(ctx, AppDb::class.java, name)
            .addMigrations(AppDb.MIGRATION_19_20)
            .allowMainThreadQueries()
            .build().also { migrated = it }
        val kept = open.triggers().list().single()
        assertEquals("Kept", kept.name)
        assertEquals("phone", kept.location)
    }
}
