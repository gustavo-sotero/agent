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
}
