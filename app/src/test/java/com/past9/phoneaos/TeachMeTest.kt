package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.AnswerOutcome
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.screen.RunStep
import com.past9.phoneaos.screen.ScreenBlocklist
import com.past9.phoneaos.screen.SkillMeta
import com.past9.phoneaos.screen.TeachDraft
import com.past9.phoneaos.screen.TeachMe
import com.past9.phoneaos.screen.TeachStep
import com.past9.phoneaos.tools.SKILL
import com.past9.phoneaos.tools.SkillStore
import com.past9.phoneaos.ui.screens.Approval
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TeachMeTest {
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before fun setUp() {
        db = AppDb.inMemory(ctx); settings = SettingsStore(ctx); settings.resetAll()
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
    }

    private fun runtime(p: ScriptedProvider = ScriptedProvider()) =
        AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { p })

    private val blocklist = ScreenBlocklist("word:bank\nword:wallet")

    private fun step(kind: String = "tap", name: String = "Search", text: String = "", selector: JSONObject? = JSONObject().put("res", "com.shop:id/search").put("text", "Search")) =
        TeachStep(kind = kind, name = name, text = text, selector = selector)

    @Test fun startRequiresUserActionConsentAndRespectsAppBlocklist() {
        val r = TeachMe.Recorder("screen", blocklist)
        assertEquals("refused_user_action", r.start(userInitiated = false, consent = true))
        assertEquals("refused_consent", r.start(userInitiated = true, consent = false))
        assertEquals("blocked_app", r.start(userInitiated = true, consent = true, pkg = "com.example.bankapp", appLabel = "My Bank"))
        assertFalse(r.active); assertFalse(r.indicator)
        assertNull(r.stop())
        assertNull(r.start(userInitiated = true, consent = true, pkg = "com.example.shop", appLabel = "Shop"))
        assertTrue(r.active); assertTrue("visible indicator while recording", r.indicator)
        assertEquals("already_recording", r.start(userInitiated = true, consent = true, pkg = "com.example.shop"))
    }

    @Test fun sensitivePasswordAndOtpFieldsAreExcludedAndDedupeTrimsSteps() {
        val r = TeachMe.Recorder("screen", blocklist)
        r.start(userInitiated = true, consent = true, pkg = "com.example.shop", appLabel = "Shop")
        assertTrue(r.record(step(name = "Search")))
        assertFalse("duplicate consecutive step dropped", r.record(step(name = "Search")))
        assertFalse("password field refused", r.record(step(kind = "type", name = "Password", text = "hunter2", selector = JSONObject().put("hint", "Password").put("kind", "field"))))
        assertFalse("OTP field refused", r.record(step(kind = "type", name = "Code", text = "123456", selector = JSONObject().put("res", "com.example:id/otp_code").put("kind", "field"))))
        assertTrue(r.record(step(name = "Search", text = "shoes").copy(name = "shoes")))
        assertEquals(2, r.count)
        val draft = r.stop()!!
        assertFalse(r.active); assertFalse(r.indicator)
        assertTrue(draft.steps.none { it.name.contains("Password") || it.text.contains("hunter2") || it.text.contains("123456") })
        assertEquals(2, draft.steps.size)
    }

    @Test fun stopReturnsDraftOnlyAndPermissionLossDiscardsIt() {
        val r = TeachMe.Recorder("screen", blocklist)
        r.start(userInitiated = true, consent = true, pkg = "com.example.shop", appLabel = "Shop")
        r.record(step())
        val draft = r.stop()!!
        assertEquals(1, draft.steps.size)
        assertTrue(draft.expectations.isNotEmpty())
        assertTrue(draft.body.contains("Search"))

        val lost = TeachMe.Recorder("screen", blocklist)
        lost.start(userInitiated = true, consent = true, pkg = "com.example.shop", appLabel = "Shop")
        lost.record(step())
        lost.permissionLost()
        assertFalse(lost.active); assertFalse(lost.indicator)
        assertNull("permission loss leaves no draft", lost.stop())
    }

    @Test fun screenDraftUsesVisibleTextOnlyNoPixelsAndNoSecrets() {
        val run = listOf(
            RunStep(1, "open", "Opened Shop", frame = 3),
            RunStep(2, "tap", "Pressed Search", JSONObject().put("res", "com.shop:id/search").put("text", "Search"), frame = 4),
            RunStep(3, "type", "Typed \"shoes\"", JSONObject().put("res", "com.shop:id/query").put("kind", "field").put("hint", "Search"), text = "shoes", frame = 5),
            RunStep(4, "type", "Typed (hidden)", JSONObject().put("res", "com.shop:id/pw").put("hint", "Password"), text = "hunter2", secret = true, frame = 6),
            RunStep(5, "type", "Typed \"123456\"", JSONObject().put("res", "com.shop:id/otp").put("hint", "Verification code"), text = "123456", frame = 7),
        )
        val draft = TeachMe.screenDraft(run, "com.example.shop", "Shop", blocklist)!!
        assertEquals(2, draft.steps.size)
        assertTrue(draft.steps.none { it.text.contains("shoes") || it.text.contains("hunter2") || it.text.contains("123456") })
        val json = draft.toJson().toString()
        assertFalse("no frame or pixels in the draft", json.contains("\"frame\"") || json.contains("picture"))
        assertTrue(draft.steps.any { it.name.contains("Search") })
        // A blocked app never yields a draft.
        assertNull(TeachMe.screenDraft(run, "com.example.bankapp", "Bank", blocklist))
    }

    @Test fun draftIsAnApprovalCardAndApproveSavesThroughSkillPathDeclineDiscards() = runBlocking {
        val draft = TeachDraft(
            name = "Reorder shoes",
            description = "Repeat the shop order",
            body = "1. Open the shop\n2. Search shoes",
            steps = listOf(step(), step(kind = "type", name = "shoes", text = "shoes")),
            expectations = listOf("text:shoes"),
        )
        val id = TeachMe.postApproval(db.chat(), draft)!!
        val card = db.chat().get(id)!!
        assertTrue(Approval.isApproval(card))
        assertTrue(card.meta.contains("teachDraft"))
        assertTrue(db.memory().list().isEmpty())
        val out = runtime().submitStringOption(id, "Approve")
        assertTrue(out is AnswerOutcome.Accepted)
        val saved = db.memory().list().single { it.kind == SKILL }
        assertEquals("Reorder shoes", saved.title)
        assertTrue(saved.body.contains("Repeat the shop order"))
        assertTrue(saved.body.contains("2. Search shoes"))
        assertEquals("Approve", JSONObject(db.chat().get(id)!!.meta).optString("answer"))

        val decline = TeachMe.postApproval(db.chat(), draft.copy(name = "Declined skill"))!!
        val rejected = runtime().submitStringOption(decline, "Decline")
        assertTrue(rejected is AnswerOutcome.Accepted)
        assertTrue(db.memory().list().none { it.title == "Declined skill" })
        assertEquals("Decline", JSONObject(db.chat().get(decline)!!.meta).optString("answer"))
    }

    @Test fun replayRevalidatesExpectationsAndReportsFragileSelectorsHonestly() {
        val fragileStep = TeachStep(kind = "tap", name = "Icon", selector = JSONObject().put("fx", 0.5).put("fy", 0.5).put("nth", 0))
        val stableChrome = TeachStep(kind = "tap", name = "Search", selector = JSONObject().put("res", "com.shop:id/search"))
        val draft = TeachDraft("D", "d", "body", listOf(fragileStep, stableChrome), listOf("screen:done"))

        val ok = TeachMe.replayCheck(draft, "", listOf("Search"))
        assertTrue(ok.ok)
        assertEquals(listOf(0), ok.fragile)

        val missingExp = TeachMe.replayCheck(draft.copy(expectations = listOf("text:Order placed")), "", listOf("Search"))
        assertFalse(missingExp.ok)
        assertTrue(missingExp.error!!.startsWith("expectation_missing"))

        val missingSelector = TeachMe.replayCheck(draft, "", listOf("Search")) { it.name != "Icon" }
        assertFalse(missingSelector.ok)
        assertTrue(missingSelector.error!!.startsWith("step_missing: 1"))

        val empty = TeachMe.replayCheck(draft.copy(steps = emptyList()), "", emptyList())
        assertFalse(empty.ok)
        assertEquals("empty_draft", empty.error)
    }

    @Test fun draftRoundTripsThroughMetaAndRejectsInvalid() = runBlocking {
        val draft = TeachDraft("N", "D", "B", listOf(step()), listOf("text:Search"))
        val meta = JSONObject().put("taught", draft.toJson())
        val back = TeachMe.draftFromMeta(meta)!!
        assertEquals(draft.name, back.name)
        assertEquals(draft.steps, back.steps)
        assertEquals(draft.expectations, back.expectations)
        assertNull(TeachMe.postApproval(db.chat(), draft.copy(steps = emptyList())))
    }

    @Test fun approvedSkillEmbedsMetadataAndReplayRequiresAndRevalidatesIt() = runBlocking {
        val fragile = TeachStep(kind = "tap", name = "Icon", selector = JSONObject().put("fx", 0.5).put("fy", 0.5).put("nth", 0))
        val stable = TeachStep(kind = "tap", name = "Search", selector = JSONObject().put("res", "com.shop:id/search"))
        val draft = TeachDraft(
            name = "Reorder shoes",
            description = "Repeat the shop order",
            body = "1. Open the shop\n2. Search shoes",
            steps = listOf(fragile, stable),
            expectations = listOf("text:shoes"),
        )
        assertTrue(TeachMe.approve(db.memory(), draft).startsWith("Saved"))
        val saved = db.memory().list().single { it.kind == SKILL }
        assertTrue("metadata comment persisted", saved.body.contains("<!-- openbot-skill:{"))
        assertTrue(saved.body.contains("\"version\":1"))
        assertTrue(saved.body.contains("\"expectations\":[\"text:shoes\"]"))
        assertTrue(saved.body.trimEnd().endsWith("-->"))
        val meta = SkillMeta.parse(saved.body)!!
        assertEquals(1, meta.version)
        assertEquals(draft.steps.map { it.toJson().toString() }, meta.steps.map { it.toJson().toString() })
        assertEquals(listOf("text:shoes"), meta.expectations)
        assertEquals(listOf(0), TeachMe.fragileSteps(saved.body))
        assertEquals(listOf(0), TeachMe.fragileSteps(meta))

        val ok = TeachMe.replayCheck(saved.body, "", listOf("Shoes in stock"))
        assertTrue(ok.ok)
        assertEquals(listOf(0), ok.fragile)
        val missing = TeachMe.replayCheck(saved.body, "", listOf("Empty cart"))
        assertFalse(missing.ok)
        assertTrue(missing.error!!.startsWith("expectation_missing"))
        assertEquals("failed expectation marks all steps fragile", listOf(0, 1), missing.fragile)

        // Unknown expectation kinds are not silently treated as success, and mark the replay fragile.
        val unknownDraft = draft.copy(expectations = listOf("custom:something"))
        val unknown = TeachMe.replayCheck(unknownDraft, "", listOf("anything"))
        assertFalse(unknown.ok)
        assertTrue(unknown.error!!.startsWith("expectation_missing"))
        assertEquals(listOf(0, 1), unknown.fragile)

        // A skill saved without metadata cannot be replayed as if steps existed.
        val plain = SkillStore.save(db.memory(), "Plain skill", "when", "do it")
        val plainRow = db.memory().get(plain.first)!!
        assertFalse(plainRow.body.contains("openbot-skill"))
        val noMeta = TeachMe.replayCheck(plainRow.body, "", listOf("anything"))
        assertFalse(noMeta.ok)
        assertEquals("metadata_missing", noMeta.error)
        assertTrue(TeachMe.fragileSteps(plainRow.body).isEmpty())

        // SkillStore.save strips/replaces stale metadata when a new draft/update is saved.
        SkillStore.save(db.memory(), "Reorder shoes", "Repeat", "1. New body", meta = SkillMeta(steps = listOf(stable), expectations = listOf("screen:done")))
        val updated = db.memory().list().single { it.kind == SKILL && it.title == "Reorder shoes" }
        assertEquals(1, Regex("<!-- openbot-skill:").findAll(updated.body).count())
        assertEquals(listOf("screen:done"), SkillMeta.parse(updated.body)!!.expectations)
        assertEquals(emptyList<Int>(), TeachMe.fragileSteps(updated.body))
    }
}
