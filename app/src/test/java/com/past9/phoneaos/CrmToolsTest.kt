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
import com.past9.phoneaos.people.PeopleRepository
import com.past9.phoneaos.people.PersonCipher
import com.past9.phoneaos.people.PersonKey
import com.past9.phoneaos.tools.CrmTools
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrmToolsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private lateinit var repo: PeopleRepository
    private lateinit var tools: Map<String, com.past9.phoneaos.agent.Tool>
    private var helper: SupportSQLiteOpenHelper? = null
    private var migrated: AppDb? = null

    private class TestKey : PersonKey {
        private val key = SecretKeySpec(ByteArray(32) { (it * 5 + 1).toByte() }, "AES")
        override fun key() = key
    }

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
        repo = PeopleRepository(db.people(), PersonCipher(TestKey()))
        tools = CrmTools.all(db, repo) { 1_800_000_000_000L }.associateBy { it.spec.name }
    }

    @After fun tearDown() {
        migrated?.close(); helper?.close()
        ctx.deleteDatabase(NAME)
    }

    private suspend fun call(name: String, input: JSONObject): String =
        tools.getValue(name).run(input, Ctx())

    @Test fun contactUpsertLinksExistingPersonWithoutDuplicates() = runBlocking {
        val existing = repo.add("Thandi Nkosi", "Cousin")
        val linked = JSONObject(call("crm_contact_upsert", JSONObject().put("name", " thandi nkosi ").put("email", "thandi@example.com")))
        assertEquals(existing, linked.getLong("personId"))
        assertFalse(linked.getBoolean("created"))
        assertEquals(1, db.people().count())
        assertEquals("thandi@example.com", repo.person(existing)!!.email)

        val created = JSONObject(call("crm_contact_upsert", JSONObject().put("name", "Sipho Dlamini").put("note", "Met at the market")))
        val id = created.getLong("personId")
        assertTrue(created.getBoolean("created"))
        val again = JSONObject(call("crm_contact_upsert", JSONObject().put("name", "Sipho Dlamini")))
        assertEquals(id, again.getLong("personId"))
        assertFalse(again.getBoolean("created"))
        assertEquals(2, db.people().count())
        assertTrue(call("crm_contact_upsert", JSONObject().put("name", " ")).startsWith("invalid_input"))
    }

    @Test fun dealsCrudValidatesStageValueCurrencyAndContact() = runBlocking {
        val personId = repo.add("Nomsa", "Buyer")
        val created = JSONObject(call("crm_deal_create", JSONObject()
            .put("title", "Website redesign").put("contactId", personId).put("stage", "proposal")
            .put("valueCents", 125000).put("currency", "zar").put("nextStepAt", "2026-12-20").put("notes", "Sent quote")))
        val id = created.getLong("id")
        assertEquals("proposal", created.getString("stage"))
        assertEquals("ZAR", created.getString("currency"))
        assertEquals(125000L, created.getLong("valueCents"))
        assertTrue(created.getLong("nextStepAt") > 0)
        assertEquals(personId, created.getLong("contactId"))

        assertTrue(call("crm_deal_create", JSONObject().put("title", "Bad").put("stage", "dreaming")).startsWith("invalid_stage"))
        assertTrue(call("crm_deal_create", JSONObject().put("title", "Bad").put("stage", "lead").put("valueCents", -1)).startsWith("invalid_input"))
        assertTrue(call("crm_deal_create", JSONObject().put("title", "Bad").put("stage", "lead").put("currency", "RAND")).startsWith("invalid_input"))
        assertTrue(call("crm_deal_create", JSONObject().put("title", "Bad").put("stage", "lead").put("contactId", 999)).startsWith("contact_not_found"))

        val updated = JSONObject(call("crm_deal_update", JSONObject().put("id", id).put("stage", "negotiation").put("valueCents", 150000).put("notes", "Call Friday")))
        assertEquals("negotiation", updated.getString("stage"))
        assertEquals(150000L, updated.getLong("valueCents"))
        assertEquals("Call Friday", updated.getString("notes"))
        assertEquals("Website redesign", updated.getString("title"))
        assertTrue(call("crm_deal_update", JSONObject().put("id", id).put("stage", "won?" )).startsWith("invalid_stage"))
        assertEquals("negotiation", JSONObject(call("crm_deal_list", JSONObject().put("stage", "negotiation"))).getJSONArray("deals").getJSONObject(0).getString("stage"))

        val other = JSONObject(call("crm_deal_create", JSONObject().put("title", "Retainer").put("stage", "lead").put("valueCents", 50000).put("currency", "USD")))
        assertNotNull(other.getLong("id"))
        val list = JSONObject(call("crm_deal_list", JSONObject()))
        assertEquals(2, list.getJSONArray("deals").length())
        val filtered = JSONObject(call("crm_deal_list", JSONObject().put("contactId", personId)))
        assertEquals(1, filtered.getJSONArray("deals").length())
        assertEquals("Website redesign", filtered.getJSONArray("deals").getJSONObject(0).getString("title"))
        assertEquals(1, JSONObject(call("crm_deal_list", JSONObject().put("query", "retain"))).getJSONArray("deals").length())
    }

    @Test fun pipelineSummaryGroupsByStageAndComputesWeightedValue() = runBlocking {
        call("crm_deal_create", JSONObject().put("title", "Lead one").put("stage", "lead").put("valueCents", 100000).put("currency", "USD"))
        call("crm_deal_create", JSONObject().put("title", "Proposal one").put("stage", "proposal").put("valueCents", 200000).put("currency", "USD"))
        call("crm_deal_create", JSONObject().put("title", "Won one").put("stage", "won").put("valueCents", 50000).put("currency", "USD"))
        call("crm_deal_create", JSONObject().put("title", "Lost one").put("stage", "lost").put("valueCents", 30000).put("currency", "USD"))

        val summary = JSONObject(call("crm_pipeline_summary", JSONObject()))
        val stages = summary.getJSONArray("stages")
        val byStage = (0 until stages.length()).map { stages.getJSONObject(it) }.associateBy { it.getString("stage") }
        assertEquals(10000L, byStage.getValue("lead").getLong("weightedValueCents"))
        assertEquals(120000L, byStage.getValue("proposal").getLong("weightedValueCents"))
        assertEquals(50000L, byStage.getValue("won").getLong("weightedValueCents"))
        assertEquals(0L, byStage.getValue("lost").getLong("weightedValueCents"))
        assertEquals(1, byStage.getValue("lead").getInt("count"))
        assertEquals(100000L, byStage.getValue("lead").getLong("valueCents"))
        assertEquals(180000L, summary.getJSONObject("total").getLong("weightedValueCents"))
        assertEquals(380000L, summary.getJSONObject("total").getLong("valueCents"))
        assertEquals(4, summary.getJSONObject("total").getInt("count"))
        assertEquals(180000L, summary.getJSONObject("byCurrency").getJSONObject("USD").getLong("weightedValueCents"))
    }

    @Test fun crmIsFlaggedOffByDefaultAndCatalogueKnowsIt() {
        assertFalse(settings.crmEnabled())
        settings.setCrmEnabled(true)
        assertTrue(settings.crmEnabled())
        settings.setCrmEnabled(false)
        val names = listOf("crm_contact_upsert", "crm_deal_create", "crm_deal_update", "crm_deal_list", "crm_pipeline_summary")
        assertEquals(names.toSet(), tools.keys)
        names.forEach { assertTrue("AppKnowledge must cover $it", AppKnowledge.covers(it)) }
    }

    // ---- Room v17 migration -------------------------------------------------------------------------

    private val schema16: JSONObject by lazy {
        val path = "schemas/com.past9.phoneaos.data.AppDb/16.json"
        val file = listOf(File(path), File("app/$path")).first { it.isFile }
        JSONObject(file.readText()).getJSONObject("database")
    }

    private fun creates16(): List<String> {
        val entities = schema16.getJSONArray("entities")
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

    @Test fun migration16To17CreatesDealsAndPreservesExistingRows() = runBlocking {
        ctx.deleteDatabase(NAME)
        val cb = object : SupportSQLiteOpenHelper.Callback(16) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                creates16().forEach(db::execSQL)
                db.execSQL("INSERT INTO chat_items (kind, text, meta, createdAt) VALUES ('user', 'kept row', '{}', 42)")
                db.execSQL("INSERT INTO triggers (name, kind, spec, prompt, enabled, lastResult, cursor, createdAt, reminder, reminderRingMs, urgent, predicate, flowJson) " +
                    "VALUES ('Kept routine', 'daily', '07:00', 'Do it', 1, '', '', 7, 'none', 3500, 0, '', '')")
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
        assertEquals("kept row", open.chat().items().single().text)
        assertEquals("Kept routine", open.triggers().list().single().name)
        open.deals().insert(com.past9.phoneaos.data.DealRow(title = "Deal after upgrade", stage = "lead", valueCents = 100, currency = "USD", createdAt = 1, updatedAt = 1))
        assertEquals(listOf("Deal after upgrade"), open.deals().list().map { it.title })
        assertEquals(1, open.deals().byStage("lead").size)
    }

    private companion object { const val NAME = "crm-migration-test.db" }
}
