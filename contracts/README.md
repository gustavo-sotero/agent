# Shared contracts

Versioned JSON fixtures shared by the Android app (Kotlin JVM tests) and the personal server
(Bun tests). Each fixture carries an integer `version`. Additive changes bump only documented
fields; breaking changes require a new fixture plus both implementations and tests in one change.
Fixtures contain canary placeholders only — never real secrets, tokens or personal data.

Kotlin loads fixtures through `com.past9.phoneaos.contracts.ContractFixtures.load(name)`; the
directory is passed as the `contractsDir` Gradle test system property (falling back to
`../contracts/fixtures` when tests run from the repository root). Bun loads them through
`server-personal/test/helpers/fixtures.ts`.

## Inventory

- Sync: `sync_pull_handoff.json`, `sync_pull_command.json`, `sync_push_command_result.json`
- Browser/tools: `tool_browser_open_result.json`, `tool_browser_read_result.json`,
  `tool_browser_fill_request.json`, `browser_dialog_result.json`, `browser_script.json`,
  `tool_web_search_result.json`, `automation_run_request.json`
- Policy/approvals/webhooks: `policy_document.json`, `approval_decision.json`,
  `webhook_delivery.json`, `watcher_state.json`
- Rev 2: `mail_inbound.json`, `mail_thread.json`, `library_item.json`, `watch_evidence.json`,
  `receipt.json`, `obligation.json`, `meeting_summary.json`, `room_summary.json`,
  `browser_session_summary.json`, `vault_fill_grant.json`, `oauth_callback.json`,
  `mcp_tools_list.json`, `mcp_call.json`, `activity_report.json`

## Validacao dos fixtures (Sessao 2)
- `ContractFixturesTest` (Kotlin) valida versao positiva dos 28 fixtures e shapes-chave: browser fill fields/submit, browser script passos/stopOnError, policy rules/version, approval decision object/action_hash, webhook headers/deliveryId/body, vault fill grant bindings/TTL<=120, mcp tools/call, browser session status, web search results, watcher fire/message/state, handoff payload.
- Bun cobre os mesmos fixtures em `test/fixtures.test.ts` (tabela de validacao shape/semantica para todos os 28 fixtures) e `test/contracts.test.ts`; alteracoes de contrato devem atualizar fixture + ambos os lados.
- Approval fixtures keep additive `action_json`, `action_hash`, `created_at`, `decided_at`, `decided_by` and `grant_consumed_at` fields; `oauth_callback` carries no `pkceVerifier` (PKCE verifier stays server-side state).
- Browser dialog contract: remote session jobs accept `{type:"dialog", action:"accept"|"dismiss", promptText?}` (same `BrowserDialog.check` semantics as the phone: bounded promptText <=4000, result shape in `browser_dialog_result.json`). Sentinel `budget` is integer cents (server rejects fractions with 422); app tools should send an integer.
