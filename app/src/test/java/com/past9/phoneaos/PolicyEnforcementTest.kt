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

/** Autonomous default: an empty policy runs actions without asking; explicit ask/deny rules and the kill switch still gate. */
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

    @Test fun readOnlyToolsRunWithoutAskingUnderEmptyPolicy() = runBlocking {
        val ctx = Ctx()
        for (tool in listOf("web_search", "browser_read", "browser_look", "memory_search", "task_list", "calendar_read",
            "list_lists", "list_items", "person_list", "person_get", "place_list", "geofence_list", "inbox_list",
            "library_share_list", "mail_draft_list")) {
            assertNull("read-only $tool must pass", enforcer.check(tool, JSONObject(), ctx, "agent", "main"))
        }
        assertEquals("read-only tools never ask", 0, ctx.asks)
    }

    @Test fun timeUntilIsReadOnlyAndRunsWithoutAskingUnderEmptyPolicy() = runBlocking {
        val ctx = Ctx()
        val out = enforcer.check("time_until", JSONObject().put("at", "2026-12-31T13:00").put("what", "Véspera de Ano Novo"), ctx, "agent", "main")
        assertNull("time_until must not ask for approval", out)
        assertEquals("time_until never prompts", 0, ctx.asks)
        assertTrue(ApprovalStore(settings).list("pending").isEmpty())
    }

    @Test fun settingsStatusIsReadOnlyAndRunsWithoutAskingUnderEmptyPolicy() = runBlocking {
        val ctx = Ctx()
        val out = enforcer.check("settings_status", JSONObject(), ctx, "agent", "main")
        assertNull("settings_status must not ask for approval", out)
        assertEquals("settings_status never prompts", 0, ctx.asks)
        assertTrue(ApprovalStore(settings).list("pending").isEmpty())
    }

    @Test fun auditedReadOnlyToolsDoNotAskUnderEmptyPolicy() = runBlocking {
        val ctx = Ctx()
        for (tool in listOf(
            "open_settings", "task_breakdown", "plan_day", "plan_show",
            "card_guide", "card_list", "card_show", "webapp_guide", "webapp_list",
            "helpers_status", "agents_pinned", "routine_list", "wake_list", "workflow_list",
            "habit_list", "focus_status", "webhook_list", "screen_status", "screen_look", "screen_wait",
            "screen_skill_list", "notifications_read", "phone_logs", "selfcheck_ping",
            "files_pick", "location_get", "photos_recent", "phone_location", "notifications_wait_code",
            "android_apps", "apps_connected", "apps_find_tools",
            "paypal_get_invoice", "paypal_list_invoices", "paypal_get_order", "paypal_list_transactions", "paypal_recent",
            "machine_list", "machine_job_status", "machine_handoff_status",
            "crm_deal_list", "crm_pipeline_summary", "watch_topic_evidence", "room_get",
            "mcp_server_list", "mcp_token_list", "vault_local_list", "voice_note", "send_file",
        )) {
            assertNull("read-only $tool must pass empty policy", enforcer.check(tool, JSONObject(), ctx, "agent", "main"))
        }
        assertEquals("audited read-only tools never ask", 0, ctx.asks)
        assertTrue(ApprovalStore(settings).list("pending").isEmpty())
    }

    @Test fun emptyPolicyAllowsLocalAssistantActionsWithoutAsking() = runBlocking {
        val ctx = Ctx()
        for (tool in listOf(
            "memory_save", "memory_update", "task_add", "task_update", "goal_create", "goal_update",
            "list_create", "list_rename", "list_add", "list_check", "list_item_update", "list_item_move",
            "habit_add", "habit_update", "habit_archive", "habit_checkin",
            "focus_start", "focus_stop", "focus_extend", "reminder_set", "plan_apply",
            "work_hours", "commitment_defaults", "quiet_hours", "commitment_plan",
            "inbox_mute", "inbox_unmute", "inbox_snooze", "inbox_restore", "inbox_to_task", "inbox_triage",
            "person_add", "person_update", "person_favorite", "person_log",
            "person_date_add", "person_date_update", "gift_add", "gift_update",
            "place_add", "place_update", "geofence_add", "geofence_update",
            "routine_create", "routine_update", "routine_run", "wake_schedule", "wake_cancel",
            "workflow_create", "workflow_run", "workflow_cancel", "watcher_save",
        )) {
            assertNull("local assistant action $tool must run without asking", enforcer.check(tool, JSONObject(), ctx, "agent", "main"))
        }
        assertEquals("local assistant actions never prompt", 0, ctx.asks)
        assertTrue(ApprovalStore(settings).list("pending").isEmpty())
    }

    @Test fun explicitDenyStillAppliesToAutonomousLocalTool() = runBlocking {
        store.save("""{"version":1,"rules":[{"id":"no-tasks","scope":"tool","tool":"task_add","decision":"deny"}]}""")
        val out = enforcer.check("task_add", JSONObject().put("title", "x"), Ctx(), "agent", "main")
        assertNotNull(out)
        assertEquals("policy_denied", refusalCode(out!!))
    }

    @Test fun emptyPolicyAllowsAnyActionWithoutAsking() = runBlocking {
        val ctx = Ctx()
        for (tool in listOf(
            "mail_send", "channel_send", "browser_eval", "browser_open", "run_code", "screen_tap",
            "android_intent", "webapp_test", "card_save", "library_share", "library_save",
            "checkout_status", "paypal_send_invoice", "vault_fill", "machine_run",
            "task_delete", "goal_delete", "list_delete", "inbox_archive", "routine_delete",
            "notifications_allow", "notification_act", "site_probe", "routine_run",
        )) {
            assertNull("$tool must run without asking by default", enforcer.check(tool, JSONObject(), ctx, "agent", "main"))
        }
        assertEquals("default autonomy never prompts", 0, ctx.asks)
        assertTrue(ApprovalStore(settings).list("pending").isEmpty())
    }

    private fun askRules(vararg tools: String): String =
        tools.joinToString(",", prefix = """{"version":1,"rules":[""", postfix = "]}") { tool ->
            """{"id":"ask-$tool","scope":"tool","tool":"$tool","decision":"ask"}"""
        }

    @Test fun explicitAskRuleGatesSensitiveActions() = runBlocking {
        val tools = listOf(
            "notifications_allow", "notification_act", "android_intent", "site_probe", "webapp_test",
            "checkout_status", "machine_run", "paypal_send_invoice", "browser_eval", "run_code",
            "mail_send", "channel_send", "vault_fill", "screen_tap", "card_save", "library_save",
            "task_delete", "goal_delete", "routine_delete",
        )
        store.save(askRules(*tools.toTypedArray()))
        val ctx = Ctx("Decline")
        for (tool in tools) {
            val out = enforcer.check(tool, JSONObject(), ctx, "agent", "main")
            assertNotNull("$tool must ask when a policy ask rule matches", out)
            assertEquals("policy_denied", refusalCode(out!!))
        }
        assertEquals("${tools.size} gated tools prompted", tools.size, ctx.asks)
    }

    @Test fun explicitAskRulePromptsAndRespectsUserAnswer() = runBlocking {
        store.save(askRules("mail_send"))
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

    @Test fun explicitAskRuleBackgroundActionIsRefusedAndRecordedPending() = runBlocking {
        store.save(askRules("mail_send"))
        val ctx = Ctx("Approve")
        val out = enforcer.check("mail_send", JSONObject().put("to", "x@example.com"), ctx, "routine", "Morning", interactive = false)
        assertNotNull(out)
        assertEquals("approval_required", refusalCode(out!!))
        assertEquals("background runs never prompt the user", 0, ctx.asks)
        val pending = ApprovalStore(settings).list("pending")
        assertEquals(1, pending.size)
        assertTrue(pending.single().action.contains("x@example.com"))
    }

    @Test fun explicitAskRuleGuardsToolAndDoesNotExecuteWhenRefused() = runBlocking {
        store.save(askRules("some_new_action"))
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

    @Test fun explicitAskRuleGatesParityMutations() = runBlocking {
        val tools = arrayOf("list_delete", "list_item_delete", "person_delete", "person_log_delete", "place_remove", "inbox_archive",
            "library_share_revoke", "mail_draft_cancel")
        store.save(askRules(*tools))
        val ctx = Ctx("Decline")
        for (tool in tools) {
            val out = enforcer.check(tool, JSONObject(), ctx, "agent", "main")
            assertNotNull("$tool must ask when a policy ask rule matches", out)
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
