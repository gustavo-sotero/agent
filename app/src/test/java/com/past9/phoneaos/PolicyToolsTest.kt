package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.policy.ApprovalStore
import com.past9.phoneaos.policy.PolicyDocument
import com.past9.phoneaos.policy.PolicyGate
import com.past9.phoneaos.policy.PolicyLimits
import com.past9.phoneaos.policy.PolicyRequest
import com.past9.phoneaos.policy.PolicyRule
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.policy.PolicyUsage
import com.past9.phoneaos.tools.ActivityReportTool
import com.past9.phoneaos.tools.AgentPauseTool
import com.past9.phoneaos.tools.AgentResumeTool
import com.past9.phoneaos.tools.ApprovalListTool
import com.past9.phoneaos.tools.ApprovalRespondTool
import com.past9.phoneaos.tools.PolicyGetTool
import com.past9.phoneaos.tools.PolicySetTool
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.FakeBiometricGate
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
class PolicyToolsTest {
    private lateinit var settings: SettingsStore
    private lateinit var store: PolicyStore
    private lateinit var gate: PolicyGate

    @Before fun setUp() {
        settings = SettingsStore(ApplicationProvider.getApplicationContext())
        settings.resetAll()
        store = PolicyStore(settings)
        gate = PolicyGate(store)
    }

    private enum class Answer { APPROVE, DECLINE, NONE }
    private class Ctx(private val answer: Answer) : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = when (answer) { Answer.APPROVE -> "Approve"; Answer.DECLINE -> "Decline"; Answer.NONE -> null }
        override suspend fun notify(title: String, body: String) {}
    }

    @Test fun policyIsReadAndWrittenWithVersionAndRejectsInvalidSchema() = runBlocking {
        val get = PolicyGetTool(store).run(JSONObject(), Ctx(Answer.NONE))
        assertEquals(0, JSONObject(get).getJSONObject("policy").getInt("version"))
        val rule = """{"version":2,"rules":[{"id":"r1","scope":"tool","tool":"web_fetch","action":"get","decision":"deny"}]}"""
        val saved = PolicySetTool(store, null, FakeBiometricGate(BiometricOutcome.APPROVED)).run(JSONObject().put("policy", rule), Ctx(Answer.APPROVE))
        assertTrue(saved, JSONObject(saved).getBoolean("saved"))
        assertEquals(2, store.document().version)
        val badTtl = """{"version":3,"rules":[{"id":"x","scope":"global","decision":"allow","approval_ttl_s":10}]}"""
        assertTrue(PolicySetTool(store, null, FakeBiometricGate(BiometricOutcome.APPROVED)).run(JSONObject().put("policy", badTtl), Ctx(Answer.APPROVE)).startsWith("invalid_policy"))
        val stale = PolicySetTool(store, null, FakeBiometricGate(BiometricOutcome.APPROVED)).run(JSONObject().put("policy", """{"version":3,"rules":[]}""").put("expected_version", "1"), Ctx(Answer.APPROVE))
        assertTrue(stale.startsWith("conflict"))
    }

    @Test fun modelCannotChangePolicyOrApproveWithoutUser() = runBlocking {
        val rule = """{"version":1,"rules":[{"id":"a","scope":"global","decision":"allow"}]}"""
        assertTrue(PolicySetTool(store, null, FakeBiometricGate(BiometricOutcome.APPROVED)).run(JSONObject().put("policy", rule), Ctx(Answer.NONE)).startsWith("approval_required"))
        assertTrue(PolicySetTool(store, null, FakeBiometricGate(BiometricOutcome.APPROVED)).run(JSONObject().put("policy", rule), Ctx(Answer.DECLINE)).startsWith("policy_denied"))
        assertEquals(0, store.document().version)
        val approvals = ApprovalStore(settings)
        val a = approvals.create("mail_send", JSONObject().put("to", "x@example.com")).getOrThrow()
        val resp = ApprovalRespondTool(approvals).run(JSONObject().put("id", a.id).put("decision", "approve"), Ctx(Answer.NONE))
        assertTrue(resp.startsWith("approval_required"))
        assertEquals("pending", approvals.list().single().state)
    }

    @Test fun pauseAndResumeStopActionsImmediatelyAndAreScoped() = runBlocking {
        assertTrue(gate.check(PolicyRequest("web_fetch")).decision == "allow")
        AgentPauseTool(store, null, FakeBiometricGate(BiometricOutcome.APPROVED)).run(JSONObject().put("scope", "global"), Ctx(Answer.APPROVE))
        assertEquals("deny", gate.check(PolicyRequest("web_fetch")).decision)
        assertEquals("kill_switch", gate.check(PolicyRequest("web_fetch")).ruleId)
        AgentResumeTool(store, null, FakeBiometricGate(BiometricOutcome.APPROVED)).run(JSONObject().put("scope", "global"), Ctx(Answer.APPROVE))
        assertFalse(store.paused("global"))
        store.pause("routine", "morning")
        assertEquals("deny", gate.check(PolicyRequest("routine_run", scope = "routine", target = "morning")).decision)
        assertEquals("allow", gate.check(PolicyRequest("routine_run", scope = "routine", target = "other")).decision)
    }

    @Test fun approvalsAreRedactedHashBoundSingleUseAndExpire() {
        val approvals = ApprovalStore(settings)
        val secret = approvals.create("mail_send", JSONObject().put("password", "canary"))
        assertTrue(secret.isFailure)
        val a = approvals.create("mail_send", JSONObject().put("to", "x@example.com"), 60).getOrThrow()
        assertFalse(approvals.consume(a.id, JSONObject().put("to", "x@example.com")))
        assertEquals("approved", approvals.respond(a.id, "approve").getOrThrow().state)
        assertFalse("wrong action hash never consumes", approvals.consume(a.id, JSONObject().put("to", "y@example.com")))
        assertTrue(approvals.consume(a.id, JSONObject().put("to", "x@example.com")))
        assertFalse("single use", approvals.consume(a.id, JSONObject().put("to", "x@example.com")))
        val late = approvals.create("mail_send", JSONObject().put("to", "z@example.com"), 60).getOrThrow()
        assertEquals("approval_expired", approvals.respond(late.id, "approve", now = System.currentTimeMillis() + 120_000).exceptionOrNull()?.message?.substringBefore(":"))
        val listOut = JSONObject(runBlocking { ApprovalListTool(approvals).run(JSONObject(), Ctx(Answer.NONE)) })
        assertFalse(listOut.toString().contains("canary"))
    }

    @Test fun limitsAndActivityReportAreEvaluatedOutsideTheModel() = runBlocking {
        val doc = PolicyDocument(1, listOf(PolicyRule("cap", "global", decision = "allow", limits = PolicyLimits(moneyCents = 100)), PolicyRule("deny", "tool", tool = "shell", decision = "deny")))
        store.save(PolicyStore.toJson(doc).toString())
        assertEquals("allow", gate.check(PolicyRequest("pay", "buy"), PolicyUsage(moneyCents = 50)).decision)
        assertEquals("deny", gate.check(PolicyRequest("pay", "buy"), PolicyUsage(moneyCents = 150)).decision)
        assertEquals("deny", gate.check(PolicyRequest("shell")).decision)
        val report = JSONObject(ActivityReportTool(store, gate).run(JSONObject(), Ctx(Answer.NONE)))
        assertEquals(1, report.getInt("policyVersion")); assertEquals(2, report.getInt("rules"))
    }
}
