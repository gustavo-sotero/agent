import { expect, test } from "bun:test";
import { loadFixture, fixtureNames } from "./helpers/fixtures";

const expected = [
  "sync_pull_handoff", "sync_pull_command", "sync_push_command_result",
  "tool_browser_open_result", "tool_browser_read_result", "tool_browser_fill_request",
  "browser_dialog_result", "browser_script", "tool_web_search_result", "automation_run_request",
  "watcher_state", "policy_document", "approval_decision", "webhook_delivery", "mail_inbound",
  "mail_thread", "library_item", "watch_evidence", "receipt", "obligation", "meeting_summary",
  "room_summary", "browser_session_summary", "vault_fill_grant", "oauth_callback", "mcp_tools_list",
  "mcp_call", "activity_report",
];

test("every shared fixture parses and carries a version", () => {
  for (const name of expected) {
    const value = loadFixture(name);
    expect(Number.isInteger(value.version)).toBe(true);
    expect(value.version).toBeGreaterThan(0);
  }
  for (const name of expected) expect(fixtureNames()).toContain(name);
});
