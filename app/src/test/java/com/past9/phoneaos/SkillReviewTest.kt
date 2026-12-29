package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.AnswerOutcome
import com.past9.phoneaos.agent.SkillReview
import com.past9.phoneaos.agent.SkillSuggestion
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.tools.SKILL
import com.past9.phoneaos.triggers.Overnight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SkillReviewTest {
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before fun setUp() {
        db = AppDb.inMemory(ctx); settings = SettingsStore(ctx); settings.resetAll()
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
    }

    private fun runtime(p: ScriptedProvider = ScriptedProvider()) =
        AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { p })

    @Test fun overnightPromptRequestsReviewJson() {
        val prompt = Overnight.buildPrompt(full = true, name = "Sam", story = "", recent = "", memories = "", tasks = "", routines = "")
        assertTrue(prompt.contains("\"memories\""))
        assertTrue(prompt.contains("\"skills\""))
        assertTrue(prompt.contains("\"evidence\""))
        assertTrue(prompt.contains("\"description\""))
        // Proposal-only: durable memories come back in JSON and need the approval card; no direct save instruction.
        assertFalse(prompt.contains("save or update a memory page now"))
        assertTrue(prompt.contains("propose a memory suggestion"))
        assertTrue(prompt.contains("saves nothing unless the person approves"))
    }

    @Test fun draftIsACardAndNeverAutoSaved() = runBlocking {
        val review = SkillReview.parse("""{"memories":[{"title":"Seat preference","body":"Sam prefers window seats","kind":"preference","tags":"travel"}],"skills":[{"name":"Takealot prices","description":"Read prices behind the cookie wall","body":"1. Open\n2. Click each option","evidence":"Helper did it twice"}]}""")
        val id = SkillReview.post(db.chat(), review)!!
        val card = db.chat().get(id)!!
        assertTrue(com.past9.phoneaos.ui.screens.Approval.isApproval(card))
        assertTrue(card.meta.contains("skillReview"))
        // The draft exists only as a card: nothing in the skill/memory store yet.
        assertTrue(db.memory().list().none { it.title == "Takealot prices" && it.kind == SKILL })
        assertTrue(db.memory().list().none { it.title == "Seat preference" })
    }

    @Test fun approvalSavesThroughSkillAndMemoryPath() = runBlocking {
        val review = SkillReview.parse("""{"memories":[{"title":"Seat preference","body":"Sam prefers window seats","kind":"preference","tags":"travel"}],"skills":[{"name":"Takealot prices","description":"Read prices behind the cookie wall","body":"1. Open\n2. Click each option","evidence":"Helper did it twice"}]}""")
        val id = SkillReview.post(db.chat(), review)!!
        val out = runtime().submitStringOption(id, "Approve")
        assertTrue(out is AnswerOutcome.Accepted)
        val saved = db.memory().list()
        val skill = saved.single { it.kind == SKILL }
        assertEquals("Takealot prices", skill.title)
        assertTrue(skill.body.contains("1. Open"))
        assertTrue(saved.any { it.title == "Seat preference" && it.body.contains("window seats") })
        // The card is answered, so it is no longer waiting.
        assertTrue(JSONObject(db.chat().get(id)!!.meta).optString("answer") == "Approve")
        val audit = db.agentEvents().recent(20).filter { it.kind == "review" }
        assertTrue("approve is audited", audit.any { it.line.contains("approved") && it.line.contains("1 skill") })
    }

    @Test fun declineSavesNothing() = runBlocking {
        val review = SkillReview.parse("""{"skills":[{"name":"Draft","description":"d","body":"steps"}]}""")
        val id = SkillReview.post(db.chat(), review)!!
        val out = runtime().submitStringOption(id, "Decline")
        assertTrue(out is AnswerOutcome.Accepted)
        assertTrue(db.memory().list().isEmpty())
        val audit = db.agentEvents().recent(20).filter { it.kind == "review" }
        assertTrue("decline is audited", audit.any { it.line.contains("declined") })
    }

    @Test fun invalidJsonIsIgnoredGracefully() {
        assertTrue(SkillReview.parse("not json").isEmpty)
        assertTrue(SkillReview.parse("""{"memories":"nope","skills":[{"name":""},{"description":"only"},"bad"]}""").isEmpty)
        assertTrue(SkillReview.parse(null).isEmpty)
        // A partly malformed array keeps only the valid draft.
        val kept = SkillReview.parse("""{"skills":[{"name":"Good","body":"Steps"},{"name":""},null]}""")
        assertEquals(1, kept.skills.size)
        assertEquals("Good", kept.skills.first().name)
    }

    @Test fun overnightReviewPostsValidDraftCardAndIgnoresInvalid() = runBlocking {
        assertTrue(Overnight.postReview(db.chat(), JSONObject().put("skills", "bad").put("memories", org.json.JSONArray())) == null)
        assertTrue(db.chat().items().isEmpty())
        val id = Overnight.postReview(db.chat(), JSONObject().put("skills", org.json.JSONArray().put(
            JSONObject().put("name", "Cookie wall trick").put("description", "When a price hides").put("body", "Click each option").put("evidence", "Worked today"))).put("memories", org.json.JSONArray()))
        assertTrue(id != null && id > 0)
        assertTrue(db.chat().items().any { com.past9.phoneaos.ui.screens.Approval.isApproval(it) })
        assertTrue(db.memory().list().isEmpty())
    }

    @Test fun approvalDedupesSameSkillName() = runBlocking {
        val review = SkillReview.parse("""{"skills":[{"name":"Takealot prices","body":"steps one"},{"name":"takealot prices","body":"duplicate"}]}""")
        assertEquals(1, review.skills.size)
        val id = SkillReview.post(db.chat(), review)!!
        runtime().submitStringOption(id, "Approve")
        assertEquals(1, db.memory().list().count { it.kind == SKILL })
        assertTrue(db.memory().list().first { it.kind == SKILL }.body.endsWith("steps one"))
    }

    @Test fun userControlledSkillIsNeverOverwrittenBySkillSaveOrOvernightApproval() = runBlocking {
        db.memory().insert(com.past9.phoneaos.data.MemoryRow(title = "Takealot prices", body = "mine",
            kind = SKILL, userControlled = true))
        val review = SkillReview.parse("""{"skills":[{"name":"Takealot prices","description":"d","body":"overwrite"}]}""")
        val applied = SkillReview.approve(db.memory(), review)
        assertEquals(0, applied.skills)
        assertEquals(1, applied.refused)
        val row = db.memory().byTitle("Takealot prices")!!
        assertEquals("mine", row.body)
        assertTrue(row.userControlled)

        val out = com.past9.phoneaos.tools.SkillSaveTool(db.memory()).run(
            JSONObject().put("name", "Takealot prices").put("when", "x").put("steps", "y"), quiet)
        assertTrue(out, out.contains("forbidden"))
        assertEquals("mine", db.memory().byTitle("Takealot prices")!!.body)
    }

    @Test fun skillIndexIsCapped() {
        val rows = (1..120).map { com.past9.phoneaos.data.MemoryRow(it.toLong(), "Skill number $it", "d".repeat(200), kind = SKILL) }
        val block = com.past9.phoneaos.agent.SkillIndex.build(rows)
        assertTrue(block.length <= com.past9.phoneaos.agent.SkillIndex.MAX_CHARS)
        assertTrue(block.contains("Skill number 1"))
        assertTrue(block.contains("d".repeat(200).take(com.past9.phoneaos.agent.SkillIndex.DESC_CHARS)))
        assertFalse(block.contains("d".repeat(201)))
    }

    @Test fun indexAppearsInAllThreePrompts() = runBlocking {
        db.memory().insert(com.past9.phoneaos.data.MemoryRow(title = "Cookie wall trick", body = "Use the session cookie", kind = SKILL))
        val rt = runtime()
        listOf(rt.systemPrompt("x"), rt.systemPrompt("x", role = com.past9.phoneaos.agent.PromptRole.HELPER), rt.systemPrompt("x", background = true)).forEach { p ->
            assertTrue(p.contains("Cookie wall trick"))
            assertTrue(p.contains("skill_read"))
        }
    }
}
