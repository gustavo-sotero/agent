package com.past9.phoneaos.contracts

import org.junit.Assert.assertTrue
import org.junit.Test

class ContractFixturesTest {
    private val expected = listOf(
        "sync_pull_handoff", "sync_pull_command", "sync_push_command_result",
        "tool_browser_open_result", "tool_browser_read_result", "tool_browser_fill_request",
        "browser_dialog_result", "browser_script", "tool_web_search_result", "automation_run_request",
        "watcher_state", "policy_document", "approval_decision", "webhook_delivery", "mail_inbound",
        "mail_thread", "library_item", "watch_evidence", "receipt", "obligation", "meeting_summary",
        "room_summary", "browser_session_summary", "vault_fill_grant", "oauth_callback", "mcp_tools_list",
        "mcp_call", "activity_report",
    )

    @Test fun everyFixtureParsesAndCarriesVersion() {
        expected.forEach { name ->
            val json = ContractFixtures.load(name)
            assertTrue("$name must carry a positive version", json.optInt("version", 0) > 0)
        }
        assertTrue(expected.all { it in ContractFixtures.names() })
    }

    @Test fun handoffPayloadMatchesTheKotlinReader() {
        val payload = ContractFixtures.load("sync_pull_handoff").getJSONObject("response").getJSONArray("changes").getJSONObject(0).getJSONObject("payload")
        listOf("jobId", "ref", "title", "state", "result", "host", "endedAt").forEach {
            assertTrue("handoff payload lacks $it", payload.has(it))
        }
    }

    @Test fun browserAndPolicyFixturesMatchTheirContracts() {
        val fill = ContractFixtures.load("tool_browser_fill_request")
        assertTrue(fill.getJSONArray("fields").length() in 1..16)
        assertTrue(fill.has("submit") && !fill.getBoolean("submit"))

        // browser_read returns the flat BrowserSnapshot.render shape with full:Boolean, never a nested snapshot/mode wrapper.
        val read = ContractFixtures.load("tool_browser_read_result")
        assertTrue(read.has("full") && read.get("full") is Boolean)
        assertTrue("no mode wrapper", !read.has("mode"))
        assertTrue("no nested snapshot", !read.has("snapshot"))
        listOf("url", "title", "refs", "text", "diff").forEach { assertTrue("browser read lacks $it", read.has(it)) }
        val dialog = ContractFixtures.load("browser_dialog_result")
        val pending = dialog.getJSONObject("pending")
        val pendingDialog = com.past9.phoneaos.browser.PendingJsDialog(
            pending.getString("kind"), pending.getString("message"), pending.optString("defaultValue"))
        val checked = com.past9.phoneaos.browser.BrowserDialog.check(dialog.getString("action"), null, pendingDialog)
        val result = dialog.getJSONObject("result")
        listOf("ok", "answered", "kind", "action", "promptText", "result").forEach { assertTrue("dialog result lacks $it", result.has(it)) }
        assertTrue(checked.getBoolean("ok"))
        assertTrue(result.getBoolean("ok") && result.getBoolean("answered"))
        assertTrue("dialog result mirrors BrowserDialog.check", result.getString("kind") == checked.getString("kind") &&
            result.getString("action") == checked.getString("action") && result.getString("promptText") == checked.getString("promptText"))

        val script = ContractFixtures.load("browser_script")
        assertTrue(script.getJSONArray("steps").length() in 1..20)
        assertTrue(script.has("stopOnError"))

        val policy = ContractFixtures.load("policy_document")
        val rules = policy.getJSONArray("rules")
        assertTrue(rules.length() > 0)
        (0 until rules.length()).forEach { i ->
            val r = rules.getJSONObject(i)
            listOf("id", "scope", "decision").forEach { assertTrue("policy rule lacks $it", r.has(it)) }
        }
        val approval = ContractFixtures.load("approval_decision")
        val approvalRecord = approval.getJSONObject("approval")
        assertTrue(approvalRecord.has("id"))
        listOf("action_json", "action_hash", "created_at", "decided_at", "decided_by", "grant_consumed_at").forEach {
            assertTrue("approval record lacks $it", approvalRecord.has(it))
        }
        val decision = approval.getJSONObject("decision")
        assertTrue(decision.getString("decision").isNotBlank())
        assertTrue(decision.has("action_hash"))
    }

    @Test fun webhookVaultAndMcpFixturesMatchTheirContracts() {
        val webhook = ContractFixtures.load("webhook_delivery")
        listOf("headers", "deliveryId", "body").forEach { assertTrue("webhook fixture lacks $it", webhook.has(it)) }

        val grant = ContractFixtures.load("vault_fill_grant")
        val ttl = grant.getInt("ttlSeconds")
        assertTrue("fill grant TTL must be <= 120s", ttl in 1..120)
        listOf("grantId", "userId", "deviceId", "browserSessionId", "origin", "selector").forEach {
            assertTrue("fill grant lacks $it", grant.has(it))
        }

        val tools = ContractFixtures.load("mcp_tools_list").getJSONArray("tools")
        assertTrue(tools.length() > 0)
        val call = ContractFixtures.load("mcp_call")
        assertTrue(call.getString("name").isNotBlank() && call.has("arguments"))
    }

    @Test fun browserSessionAndSearchFixturesMatchTheirContracts() {
        val session = ContractFixtures.load("browser_session_summary")
        listOf("id", "site", "status").forEach { assertTrue("browser session lacks $it", session.has(it)) }

        val web = ContractFixtures.load("tool_web_search_result")
        assertTrue(web.getString("provider").isNotBlank() && web.getJSONArray("results").length() > 0)

        val watcher = ContractFixtures.load("watcher_state")
        listOf("fire", "message", "state").forEach { assertTrue("watcher fixture lacks $it", watcher.has(it)) }
    }
}
