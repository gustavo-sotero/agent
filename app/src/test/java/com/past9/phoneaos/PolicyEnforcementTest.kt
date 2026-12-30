package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.policy.ApprovalStore
import com.past9.phoneaos.policy.PolicyEnforcer
import com.past9.phoneaos.policy.PolicyGuardedTool
import com.past9.phoneaos.policy.PolicyStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Restrictive default policy: empty rules never silently allow side effects; read-only tools still run. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PolicyEnforcementTest {
    private lateinit var settings: SettingsStore
    private lateinit var store: PolicyStore
    private lateinit var enforcer: PolicyEnforcer

    @Before fun setUp() {
        settings = SettingsStore(ApplicationProvider.getApplicationContext())
        settings.resetAll()
        store = PolicyStore(settings)
        enforcer = PolicyEnforcer(settings)
    }

    private class Ctx(private val answer: String? = null) : ToolContext {
        var asks = 0
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? { asks++; return answer }
        override suspend fun notify(title: String, body: String) {}
    }

    private fun sideEffectTool(name: String, counter: IntArray) = object : Tool {
        override val spec = ToolSpec(name, "test side-effect tool", schema(emptyList()))
        override suspend fun run(input: JSONObject, ctx: ToolContext): String { counter[0]++; return "ok" }
    }

    private fun refusalCode(out: String): String = JSONObject(out).getJSONObject("error").getString("code")

    @Test fun emptyPolicyAllowsOnlyReadOnlyToolsWithoutAsking() = runBlocking {
        val ctx = Ctx()
        for (tool in listOf("web_search", "browser_read", "browser_snapshot", "memory_search", "task_list", "calendar_read",
            "list_lists", "list_items", "person_list", "person_get", "place_list", "geofence_list", "inbox_list",
            "library_share_list", "mail_draft_list")) {
            assertNull("read-only $tool must pass", enforcer.check(tool, JSONObject(), ctx, "agent", "main"))
        }
        assertEquals("read-only tools never ask", 0, ctx.asks)
    }

    @Test fun emptyPolicyAsksForSideEffectToolsAndRespectsUserAnswer() = runBlocking {
        val approve = Ctx("Approve")
        assertNull(enforcer.check("mail_send", JSONObject().put("to", "a@example.com"), approve, "agent", "main"))
        assertEquals(1, approve.asks)
        val consumed = ApprovalStore(settings).list("consumed")
        assertEquals(1, consumed.size)
        assertEquals("mail_send", consumed.single().tool)

        val decline = Ctx("Decline")
        val denied = enforcer.check("mail_send", JSONObject().put("to", "b@example.com"), decline, "agent", "main")
        assertNotNull(denied)
        assertEquals("policy_denied", refusalCode(denied!!))
        assertEquals(1, ApprovalStore(settings).list("denied").size)
    }

    @Test fun emptyPolicyBackgroundSideEffectIsRefusedAndRecordedPending() = runBlocking {
        val ctx = Ctx("Approve")
        val out = enforcer.check("mail_send", JSONObject().put("to", "x@example.com"), ctx, "routine", "Morning", interactive = false)
        assertNotNull(out)
        assertEquals("approval_required", refusalCode(out!!))
        assertEquals("background runs never prompt the user", 0, ctx.asks)
        val pending = ApprovalStore(settings).list("pending")
        assertEquals(1, pending.size)
        assertTrue(pending.single().action.contains("x@example.com"))
    }

    @Test fun unknownToolAsksAndGuardedToolDoesNotExecuteWhenRefused() = runBlocking {
        val counter = intArrayOf(0)
        val guarded = PolicyGuardedTool(sideEffectTool("some_new_action", counter), enforcer)
        val declined = guarded.run(JSONObject().put("x", 1), Ctx("Decline"))
        assertTrue(JSONObject(declined).getBoolean("denied"))
        assertEquals("declined side effect must not run", 0, counter[0])
        val approved = guarded.run(JSONObject().put("x", 1), Ctx("Approve"))
        assertEquals("ok", approved)
        assertEquals(1, counter[0])
    }

    @Test fun explicitDenyStillAppliesToReadOnlyTool() = runBlocking {
        store.save("""{"version":1,"rules":[{"id":"no-web","scope":"tool","tool":"web_search","decision":"deny"}]}""")
        val out = enforcer.check("web_search", JSONObject().put("query", "x"), Ctx(), "agent", "main")
        assertNotNull(out)
        assertEquals("policy_denied", refusalCode(out!!))
        store.save("""{"version":1,"rules":[{"id":"no-inbox-read","scope":"tool","tool":"inbox_list","decision":"deny"}]}""")
        val inbox = enforcer.check("inbox_list", JSONObject(), Ctx(), "agent", "main")
        assertNotNull(inbox)
        assertEquals("policy_denied", refusalCode(inbox!!))
    }

    @Test fun parityMutationsStayGatedByEmptyPolicy() = runBlocking {
        val ctx = Ctx("Decline")
        for (tool in listOf("list_delete", "list_item_delete", "person_delete", "person_log_delete", "place_remove", "inbox_archive",
            "library_share_revoke", "mail_draft_cancel")) {
            val out = enforcer.check(tool, JSONObject(), ctx, "agent", "main")
            assertNotNull("$tool must ask by default", out)
            assertEquals("policy_denied", refusalCode(out!!))
        }
        assertTrue("every parity mutation prompted", ctx.asks == 8)
    }

    @Test fun emptyPolicyAgentScopeKillSwitchPausesOnlyThatAgent() = runBlocking {
        store.pause("agent", "main")
        val paused = enforcer.check("web_search", JSONObject(), Ctx(), "agent", "main")
        assertNotNull(paused)
        assertEquals("kill_switch", refusalCode(paused!!))
        assertNull("another agent remains governed normally", enforcer.check("web_search", JSONObject(), Ctx(), "agent", "helper"))
    }
}
