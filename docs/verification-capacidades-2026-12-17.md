# Verification note — Agent capabilities (2026-12-17)

Scope: evidence-based status of the plan `docs/plans/capacidades-do-agente-2026-12-16.md` (M0–M9) as found in the working tree on 2026-12-17, refreshed after the P2.1–P2.8 and A7 gap surfaces landed uncommitted. This is a docs pass: only `AGENTS.md`, `CORE.md`, `README.md` and this note were edited; no code, tests, resources, `TODO.md`, `docs/features.md`, `server/` family or `server-personal/` was touched, and nothing was committed.

## What was re-run in this pass

| Command / check | Result |
| --- | --- |
| `bun test` (`server-personal/`, Bun 1.4.5) | **211 pass, 0 fail**, 47 files (evidence from 2026-12-17; server untouched since `69facd43`) |
| `bun test test/fixtures.test.ts test/contracts.test.ts` (`server-personal/`) | **2 pass, 0 fail**, 2 files, 114 `expect()` calls |
| Targeted Gradle tests for the new A7/P2 suites and gates | **140 tests passed** (not the full suite; no baseline compare) |
| `python3 scripts/check-translations.py` + `scripts/test_check_translations.py` | **54 locale folders, 0 problems; 28 script tests OK** |

**Not re-run in this sweep:** full `./gradlew testDebugUnitTest` / Windows baseline comparison, `assembleDebug`, `:app:connectedDebugAndroidTest`, Roborazzi recording or new screenshots, Docker image/compose/Traefik deployment, off-VPS backup/restore, live provider tests, real Chromium/CDP, ffmpeg/Whisper, OCR, OAuth/mail relay/LLM/payment provider checks, and the M9 acceptance checks. Claims below for those areas are repo/file evidence only, not a fresh run. The 140 targeted tests do not replace the full suite.

## Repository state

- Branch `main` at `69facd43`; app version 0.15.83 / versionCode 186 (`app/build.gradle.kts`).
- Working tree dirty: **189 modified + 342 untracked = 531 porcelain entries** (`git status --porcelain`). The committed history contains the contracts and server phases; the A1–A7 + P2.1–P2.8 app trail is uncommitted.
- `app/src/test/java/com/past9/phoneaos/`: **509** test files (46 untracked new); 57 reference Roborazzi.
- Room: `AppDb` version **19** with additive `MIGRATION_12_13` … `MIGRATION_18_19`. Committed schemas stop at `12.json`; `13.json` is absent; untracked `14.json`–`19.json` are present alongside `16.json`–`19.json`. Working-tree schema additions: v15 `needs_you`; v16 `triggers.flowJson`; v17 `deals`; v18 `workflows`/`workflow_runs`; v19 channel tables (`channel_threads`, `channel_messages`, `channel_deliveries`, `channel_cursors`, `channel_tombstones`, `channel_idempotency`).
- Settings: **15 sections** (`SettingsSectionId`: `YOU, POWER, ROUTING, RUNTIME, VOICE, BACKGROUND, INBOX, PLACES, AUTOMATION, SCREEN, BROWSER, LINKED, SERVER, AUTONOMY, DATA`) and **56 rows** (`SettingsGuideTest` expects 56; guide notes localized). Drawer: **19 top-level routes** (`AppRoutesTest` expects 19), plus nested server UI routes.
- `contracts/fixtures/`: 28 versioned JSON fixtures; Kotlin loader `contracts/ContractFixtures.kt`, Bun loader `server-personal/test/helpers/fixtures.ts`.
- Feature flags for P2 surfaces are all **off by default** in `SettingsStore` extras; their tools register in `AgentRuntime` only while the corresponding flag is on.

## Committed server work (phases F1–F12)

| Commit | Landed evidence |
| --- | --- |
| `34f2c649` `test(contracts): add shared JSON fixtures and loaders` | `contracts/` (28 fixtures, README), Kotlin/Bun loaders and tests, `server-personal/package.json` (zero deps), `tsconfig.json` |
| `16309a2b` `feat(server): foundation, auth, devices and Phase A sync` | Config/log/metrics/audit/usage skeleton, SQLite WAL/migrations with lock+checksum+backup, auth/invites/tokens, devices/revoke, sync push/pull/long-poll, health, Dockerfile + Compose (agent-server public via Traefik, agent-host internal 8081), base tests |
| `0a73dd0d` `feat(server): scheduler, job queue, host workers, backups and retention` | 30s scheduler/slot claims/hybrid `phone|server|auto` location, job queue/dispatcher, internal HMAC host, script/http workers + limits + SSRF, model-key runner/daily cap, handoff results, observability/status, encrypted 14 daily + 8 weekly backups + restore-test, retention, tests |
| `39547c63` `feat(server): policy, approvals, webhooks, monitors, commands, files and vault envelope` | Policy store/eval/gate/fail-closed auto-review, hash-bound single-use approvals + `/a/{token}` page, kill switch/activity, signed webhooks + retries, inbound `/v1/mail/inbound`, mail transport adapters, monitors + browser worker (native CDP) + SSRF, commands + server-side optional FCM, files/pages/share links, vault ciphertext envelope, tests |
| `69facd43` `feat(server): mail, library, guardian, browser, OAuth/MCP, sentinels, meetings, rooms and vault fill` | Migrations `006`–`010`; mail identities/threads/drafts/send + delete; library ingest/search/share/purge; guardian receipts/subscriptions/obligations/forecast; browser sessions/takeover/WSS; OAuth PKCE connections + MCP hub; watch topics/evidence/diff; meetings brief/consent/transcribe/redact; rooms leader/specialists/workspaces; vault fill grants/ephemeral relay/payment without issuer; tests |

Migrations present: `001_foundation.sql` through `010_vault_fill.sql` (vault fill was split into `010_vault_fill.sql`). `server-personal/` contains 47 `*.test.ts` files; full suite verified at 211 pass above. Only `agent-server` has Traefik labels; `agent-host` has `expose` only, no `ports:`.

**Fake-only boundaries (not live integration proof):** tests use fakes/fixture engines for Chromium/CDP system binary, ffmpeg/Whisper, OCR/transcription/index jobs, OAuth providers, mail inbound/relay providers, model/auto-review/embedding providers and card-issuer payment adapter. `server-personal/README.md` states these are system binaries/providers not installed in CI and must be wired via `.env` on the host. Real Docker build, Traefik TLS/certificates, DNS/DKIM/DMARC, off-VPS backup copy and monthly restore on a real host were not run here.

## Uncommitted app work (working tree)

Evidence is by files on disk plus existing test files; the 140 targeted tests passed, but the full Gradle suite was not re-run. `docs/features.md` (read-only snapshot) has sections covering A1–A5, autonomy policy, server link, local vault core, overnight review, finish check, P2.1–P2.8 and the A7 server surfaces.

| Trail | Files found in tree | Test files found |
| --- | --- | --- |
| A1 OpenBot P0 | `agent/SilentMarker.kt`, `automation/AutomationIdempotency.kt`, `browser/BrowserFill.kt`, `browser/BrowserInteract.kt`, `tools/WebSearch.kt`, modified `AgentRuntime`/`Routines`/`BrowserEngine`/`BrowserTools`/`AutomationServer`/`AppKnowledge`/strings | `RoutinesSilentTest.kt`, `BrowserFillTest.kt`, `BrowserInteractionsTest.kt`, `WebSearchToolTest.kt`, `AutomationIdempotencyTest.kt` |
| A2 browser/memory | `browser/BrowserSnapshot.kt`, `BrowserDialog.kt`, `Consent.kt`, `BrowserScript.kt`, `ElementNote.kt`, `agent/MemoryRules.kt`, `agent/RoutinePredicate.kt`, `agent/LoopGuard.kt`; migrations 12→13 (`memories`) and 13→14 (`triggers.predicate`) | `BrowserSnapshotTest.kt`, `BrowserElementNoteTest.kt`, `MemoryRulesTest.kt`; other A2 tests referenced in features/plan |
| A3 learning | `agent/FinishCheck.kt`, `agent/SkillIndex.kt`, `agent/SkillReview.kt`, modified `Overnight.kt`/`SkillTools.kt` | `FinishCheckTest.kt`, `SkillReviewTest.kt`, `SkillReadTest.kt` |
| A4 needs-you/team | `agent/NeedsYouEngine.kt`, `NeedsYouAudit.kt`, `Team.kt`, migration 14→15 (`needs_you`), `ui/screens/Agents.kt` + drawer route `agents` | `NeedsYouEngineTest.kt`, `NeedsYouStoreTest.kt`, `NeedsYouHomeTest.kt`, `FinishCheckAndNeedsYouTest.kt`, `AgentsScreenTest.kt`, `TeamDelegationTest.kt` |
| A5 teach-me | `screen/TeachMe.kt`, `browser/TeachRecorder.kt`, `strings_agents.xml`/`strings_teach.xml` in locale folders | `TeachMeTest.kt`, `BrowserTeachRecorderTest.kt` |
| A6 server link/policy/Rev2 tools | `server/ServerLink.kt`, `ServerClient.kt`, `ServerCache.kt`, `CommandPoller.kt`; `policy/PolicyModel.kt`, `PolicyStore.kt`, `PolicyGate.kt`, `ApprovalStore.kt`; `vault/LocalVault.kt`; tools `PolicyTools.kt`, `MailTools.kt`, `LibraryTools.kt`, `SentinelGuardianTools.kt`, `ServerRev2Tools.kt`, `AdvancedServerTools.kt`, `CalendarTools.kt`; gated on `link.configured` in `AgentRuntime` | `ServerClientTest.kt`, `PolicyModelTest.kt`, `PolicyToolsTest.kt`, `ServerRev2ToolsTest.kt`, `CommandPollerTest.kt`, `LocalVaultTest.kt` |
| A7 advanced/checkout/screens | `AdvancedServerTools.kt` (`vault_payment_request` metadata-only, no PAN/CVV/cardDataStored false); `checkout/CheckoutFlow.kt` + `checkout/CheckoutSessions.kt` + `tools/CheckoutTools.kt` (`checkout_start`/`checkout_status`, manual confirmation receipt `user_confirmed_manual_purchase`, never auto-submits); `browser/BrowserBackend.kt`, `server/RemoteBrowserBackend.kt`, `tools/RemoteBrowserTools.kt` (`browser_session_list/forget`, `browser_takeover_start/stop`, `browser_open(where=server)` falls back to phone with a note); `ui/screens/RemoteBrowserScreen.kt`, `MeetingScreen.kt`, `RoomsScreen.kt`, `CheckoutApprovalCard.kt`, plus mail/library/sentinel/guardian/server/autonomy/vault screens wired from Settings nested routes | `CheckoutFlowTest.kt`, `CheckoutToolsTest.kt`, `RemoteBrowserBackendTest.kt`, `VaultPaymentRequestTest.kt`, `A7ScreensTest.kt`, `ServerAndAutonomySurfacesTest.kt`, `AgentsScreenTest.kt`, `AppRoutesTest.kt` |
| P2.1 outbound MCP client | `mcp/McpClient.kt`, `tools/McpClientTools.kt` (`mcp_server_add/remove/list`, `mcp_client_call`), flag `mcpClientEnabled` (`x_mcp_client_enabled`) off; http/sse (stdio refused unavailable), config secrets encrypted, local policy gate, background ask fails closed | `McpClientTest.kt` |
| P2.2 signed app webhooks | `automation/WebhookStore.kt`, `tools/WebhookTools.kt` (`webhook_create/list/delete`), flag `webhooksEnabled` (`x_webhooks_enabled`) off; `AutomationServer POST /v1/webhooks/{id}` HMAC/timestamp/512 KiB/7-day dedupe, loopback only | `WebhookTriggerTest.kt` |
| P2.3 local vault autofill | `tools/LocalVaultTools.kt` (`vault_local_list/add/fill/revoke`), `LocalVaultFillBridge`/`BrowserLocalVaultBridge`, `BrowserEngine.fillVaultSecret`, flag `localVaultEnabled` (`x_local_vault_enabled`) off; approval card, not BiometricPrompt | `LocalVaultAutofillTest.kt`, `LocalVaultTest.kt` |
| P2.4 ask forms + `request_api_key` | `agent/AskAnswers.kt` (`AskField`/`AskFieldType`), `ui/AskUserCard.kt`, `tools/RequestApiKeyTool.kt`, `ToolContext.askFields`; flag `askFormsEnabled` (`x_ask_forms_enabled`) off; key encrypted in `EncryptedSharedPreferences` | `AskUserFormTest.kt`, `RequestApiKeyTest.kt`, `AskUserCardTest.kt`, `AskAnswersTest.kt`, `AskUserRuntimeTest.kt` |
| P2.5 lightweight CRM | `tools/CrmTools.kt` (`crm_contact_upsert`, `crm_deal_create/update/list`, `crm_pipeline_summary`), Room v17 `deals`/`DealRow`/`DealDao`, flag `crmEnabled` (`x_crm_enabled`) off; no dedicated CRM screen | `CrmToolsTest.kt` |
| P2.6 routine flows | `triggers/RoutineFlow.kt`, `TriggerRow.flowJson` (Room v16), `routine_create/update` `flow`, RoutineWorker chain execution, Routines screen flow preview; flag `routineFlowsEnabled` (`x_routine_flows_enabled`) off | `RoutineFlowTest.kt` |
| P2.7 DAG workflows | `triggers/WorkflowPlan.kt`, `WorkflowEngine.kt`, `WorkflowRunner.kt`, `tools/WorkflowTools.kt` (`workflow_create/list/run/cancel`), Room v18 `workflows`/`workflow_runs`; flag `workflowsEnabled` (`x_workflows_enabled`) off; fake runners tested, production runner not live-tested | `WorkflowPlanTest.kt` |
| P2.8 channels/mailbox model | `channels/Channels.kt`, `channels/ChannelReconciler.kt`, `tools/ChannelTools.kt` (`channel_send/reply/list/status`), Room v19 channel tables; flag `channelsEnabled` (`x_channels_enabled`) off; local DB/adapter interface only, no real WhatsApp/SMS bridge; reconciler retries deliveries only | `ChannelsTest.kt`, `ChannelReconcilerTest.kt` |

Room state: `AppDb` version 19 with additive `MIGRATION_12_13` through `MIGRATION_18_19`; committed schemas 1–12; untracked `14.json`, `15.json`, `16.json`, `17.json`, `18.json`, `19.json`; `13.json` absent. Tool sets are gated in `AgentRuntime` (server tools only when `ServerLink.configured`, P2 tools only while their flag is on).

Contract loader caveat: `ContractFixtures.kt` reads the `contractsDir` system property if supplied, else falls back to `../contracts/fixtures` or `contracts/fixtures`; `app/build.gradle.kts` does not set a `contractsDir` system property.

## Remaining / unimplemented plan items and caveats

- **Optional app-side FCM/Firebase** is absent (no Firebase dependency/receiver/service); server-side FCM sender/register exists in `server-personal/src/fcm/`.
- **Hybrid routine `location`** / its Room column is absent.
- **Local vault fill** uses the approval card, not platform `BiometricPrompt`; `vault_payment_request` is metadata-only and returns manual private-form instructions with `cardDataStored:false` (no issuer partner).
- **Remote browser takeover** has no streaming takeover input UI (`inputSender` defaults `input_stream_unavailable`); remote fills/scripts refuse password/OTP/payment fields and submit; tested against a MockWebServer fake, not a live server browser.
- **Meetings** screen has no audio/share/calendar hooks (notes upload is metadata with explicit consent; never joins or records calls). **Rooms** screen has no compose UI.
- **No dedicated CRM screen** (tools + Room `deals` only).
- **P2.7 production runner** is not live-tested (fake runners tested); **P2.8** has only the local database/adapter interface (`LocalChannelAdapter`), no real WhatsApp/SMS bridge, and the reconciler retries deliveries only. MCP `stdio` transport is refused as unavailable; app webhooks are loopback-only.
- **Family `server/`** is still absent/unbuilt by design; `docs/specs/` family/household plan remains a proposal. Personal server work lives in `server-personal/`.
- **M9 acceptance/device/live checks pending:** fresh full `./gradlew testDebugUnitTest` against the Windows baseline, `./gradlew assembleDebug`, `:app:connectedDebugAndroidTest`, Roborazzi light/dark screenshots for new/changed screens (no new screenshot artifacts in this sweep), manual browser fill/dialog/consent/element-note flows, approval/checkout cards on device, remote-browser takeover flow on phone+server staging, live FCM wake latency, live OAuth/mail/DNS/DKIM/DMARC/LLM/payment provider checks, real Chromium/CDP and ffmpeg/Whisper in the Docker image, Traefik TLS deployment and off-host backup/restore verification. None of these have evidence from this sweep.

## Fechamento da verificação — 2026-12-17 (pós-correções)

- **Suíte JVM completa:** `./gradlew :app:assembleDebug :app:testDebugUnitTest --console=plain` rodou 4.998 testes (10 skip) em 10m01s; 29 falhas iniciais. Foram corrigidas 14: `AuditShotsTest` (4, rolagem até "Reset everything" após novas linhas de Settings), `DesignTokensTest` (campos do editor de agentes passaram a usar `AppTextField`), `LentToolsTest` (ferramentas novas classificadas em `DeviceTools.LENT`/`PHONE_ONLY`), `SettingsStatusToolTest` (3 linhas de ação server mapeadas) e 7 testes de migração (`CrmToolsTest`, `NeedsYouStoreTest`, `RoutineFlowTest`, `Schema9`–`Schema12MigrationTest` — cadeia de migrações até v19; `MemoryRow` com `@ColumnInfo`/índice e `19.json` sincronizado).
- **Pós-correção:** `Schema9`–`Schema12MigrationTest`, `CrmToolsTest`, `NeedsYouStoreTest`, `RoutineFlowTest`, `SettingsStatusToolTest`, `DesignTokensTest`, `LentToolsTest` e `AuditShotsTest` passaram em reexecuções direcionadas. As 15 falhas restantes são baseline conhecido de ambiente/artefato: `HandoffTest` 3, `MachinesTest` 4, `RuntimePacksTest` 1 (Windows sem binários esperados) e `ScreenSessionTest` 7 (classe compilada obsoleta em `app/build`, sem fonte atual em `app/src/test`). A suíte completa não foi repetida integralmente após as correções.
- **Build:** `:app:assembleDebug` final concluiu com BUILD SUCCESSFUL.
- **Servidor:** `cd server-personal && bun test` — 211 pass, 0 fail, 47 arquivos, 3.244 asserções.
- **Traduções:** `python3 scripts/check-translations.py` — 54 locales, 0 problemas; `python3 scripts/test_check_translations.py` — 28 testes OK.
- **Continua aberto (manual/opcional):** app-side FCM, localização híbrida de rotinas (Room v16 não usada), `BiometricPrompt` nativo, streaming de takeover, hooks de áudio/share/calendário em reuniões, compose UI de salas, tela de CRM, testes em aparelho/WebView real, provedores/binários externos reais e gravação Roborazzi das telas novas.

---

## Sessao 2 - auditoria fria (analyze-implementation) e correcoes

Auditoria independente contra `docs/plans/capacidades-do-agente-2026-12-16.md`, sem handoff; base `git merge-base main HEAD` = `69facd43` (main == HEAD). Arvore permanece suja (trilha app A1-A7/P2 sem commit; `TODO.md` pre-existente nao tocado).

### Validacoes executadas
- `cd server-personal && bun test`: 223 pass / 0 fail / 49 arquivos (3481 expect).
- `./gradlew :app:testDebugUnitTest` (via wrapper Java) direcionado: `ServerRev2ToolsTest`, `VaultPaymentRequestTest`, `PolicyToolsTest`, `CommandPollerTest`, `LentToolsTest`, `PromptCoverageTest`, `ContractFixturesTest`, `PauseEnforcementTest`, `MemoryStagingTest`, `Schema13MigrationTest`, `BrowserHardeningTest`, `WebhookTriggerTest` e demais suites A1-A7/P2 passam; `HandoffTest` (3 falhas) e `MachinesTest`/`RuntimePacksTest`/`ScreenSessionTest` seguem a linha de base Windows conhecida.
- `python scripts/check-translations.py`: 54 locales, 0 problemas; `test_check_translations.py`: 28 OK.

### Correcoes aplicadas
- C1: `PolicyEnforcement.kt` e policy guard em todas as tools/caminhos; pausa/deny/ask com grants hash-bound, audit e `PauseEnforcementTest`.
- A2.5 staging de memoria por turno (`MemoryStaging.kt`, `AgentLoop`/`AgentRuntime`/`SkillReview`), `MemoryStagingTest`.
- Browser: `BrowserRefs.kt`/`stale_ref`, site facts no contexto de browser, `browser_script type` seguro, `evaluate` allowlist, consent off em handoff, dialogos por WebView, snapshot/JSON budget, diff.
- Schemas Room: `13.json` criado, `14.json`-`18.json` corrigidos, `Schema13MigrationTest`.
- A6/A7: flags de servidor gateiam ServerRev2Tools; `library_save` contrato/idempotencia e delete com aprovacao; mail untrusted + envio com fluxo de approval do servidor; guardian cancel/dispute; watch topics estruturados; vault payment/meeting notes com aprovacao; URI validation; Handoff/ServerLink sign-out; `CommandPoller` integrado no loop on-screen e ack/cursor endurecidos; `policy_set` push ao servidor.
- Servidor: G1-G22 corrigidos (idempotency por usuario, gate default-ask, grants/continuacao, compose/env separation, kill trees, sessions/OAuth helper, relay cleanup, retention/derivativos, library async/index, prompt-injection system/untrusted, cifra de campos sensiveis, vault/guardian grants, SSRF/CDP, rate limits/proxy, stream input); migracoes 011/012; 223 testes.
- Contratos: `contractsDir` no Gradle; `ContractFixturesTest` ampliado para 5 testes; docs/features e .gitignore.

### Lacunas remanescentes (nao conforme ainda)
- Critica: fluxo remoto de vault/TOTP com biometria nativa, consentimento por origem, entrega efemera e UI de cofre remoto incompleto.
- Altas: rotina hibrida `location`/sync de schedules e FCM app; library fila offline/multipart/share/camera/UI uso-retencao-purge; mail UI/compose/drafts e aprovacao visual completa; guardian UI/cards/lembretes; checkout quote fora do modelo e card montado/biometria; paridade remota das browser tools/stream/takeover; meeting audio/share/calendario/fallback local; policy UI sync/edicao avancada; sandbox OS completo de workers (decisao de deploy).
- Medias/baixas: UI Autonomia/P2 flags, teach-me de tela, Activity externa, ServerCache leitura, Rooms UI, RemoteBrowserBackend refs/diff/dialog, MCP stdio, CRM screen, P2.7/P2.8 live, certificate pinning, commits same-commit da trilha suja, device/live/Roborazzi/Docker nao executados.

## Sessao 3 - auditoria fria (analyze-implementation) e correcoes

Auditoria independente contra `docs/plans/capacidades-do-agente-2026-12-16.md` em 2026-12-17, base `69facd43` (main == HEAD), arvore suja preservada. Sem aceitar conclusoes do handoff: cada item abaixo foi reconferido no codigo e nos testes.

### Validacoes executadas
- `./gradlew :app:testDebugUnitTest` completo (via gradle.bat da distribuicao 9.3.1): 5040 testes, 15 falhas, 10 skip. As 15 falhas sao a linha de base conhecida (HandoffTest 3, MachinesTest 4, RuntimePacksTest 1, ScreenSessionTest 7 de classe compilada obsoleta sem fonte atual); nenhuma classe nova falhou.
- `cd server-personal && bun test`: 224 pass, 0 fail, 3502 expect, 49 arquivos.
- `python scripts/check-translations.py`: 54 locales, 0 problemas; `python scripts/test_check_translations.py`: 28 testes OK.
- Direcionados apos a correcao: `RoutineLocationTest`, `RoutineFlowTest`, `RoutineToolsTest`, `RoutinesSilentTest`, `RoutinesTest`, `PromptCoverageTest`, `SettingsGuideTest`, `LanguageGuardTest`, `ScreensTest`, `ChannelsTest`, `Schema13MigrationTest` passam.

### Correcoes aplicadas
- A6.2 localizacao hibrida de rotinas: Room v19 -> v20 (`triggers.location`, default `phone`) com `20.json` exportado; `TriggerRow.location`; `routine_create`/`routine_update` aceitam e validam `location` (phone|server|auto) apenas para at/daily/weekly/interval e somente com `ServerLink.configured`; `routine_list` mostra localizacoes nao-phone; `RoutineSync` espelha definicoes em `POST /v1/routines` e remove com `DELETE /v1/routines/{id}` via `App.kt`/`DataOps`; `RoutineWorker` pula execucao local de rotina `server` quando o servidor esta ligado (fallback local sem VPS); editor de Rotinas mostra a escolha quando ligado; strings novas em 55 pastas + allowlist; prompt e `docs/features.md` atualizados; `RoutineLocationTest` cobre validacao, sync MockWebServer e migracao 19->20.
- Testes de migracao existentes atualizados com `MIGRATION_19_20` na cadeia.

### Lacunas remanescentes (nao conforme ainda)
- Criticas: (1) cofre remoto/TOTP e preenchimento local usam confirmacao textual `ctx.ask` com `biometric=true` declarado, sem BiometricPrompt/Keystore de plataforma no fluxo de fill (`AdvancedServerTools.kt:198-206`, `LocalVaultTools.kt`); (2) checkout aceita cotacao (merchant/total/items) dos argumentos do modelo em `checkout_start` (`CheckoutTools.kt:43-48`) em vez de capturada da pagina fora do modelo, e a aprovacao tambem e `ctx.ask` sem biometria de plataforma.
- Altas: app-side FCM ausente (sem firebase/fcm em `app/build.gradle.kts`, `gradle/libs.versions.toml`, manifest); takeover remoto sem UI de streaming/entrada (`RemoteBrowserBackend.kt:40-41,305` retorna `input_stream_unavailable`; `RemoteBrowserScreen.kt` so lista/abre sessao); reunioes sem hooks de audio/share/calendario e upload de notas so texto JSON (`MeetingScreen.kt:420`); biblioteca sem fila offline/multipart/camera/share entry (`LibraryTools.kt`, sem `LibraryUploadQueue`); paridade remota de browser tools/stream/dialog nao e live.
- Medias/baixas: MCP stdio indisponivel no P2.1 (`McpClient.kt:50`); sem tela de CRM; sem CertificatePinner em `HandoffClient`/`ServerClient`; P2.7 runner de producao e P2.8 ponte real WhatsApp/SMS nao testados ao vivo; testes de provedores externos (Chromium/CDP, ffmpeg/Whisper, OCR, OAuth, mail, modelo, pagamento) sao fakes; `assembleDebug`/connectedDebugAndroidTest/Roborazzi recording/Docker/Traefik/backup off-VPS nao executados nesta sessao; trilha A1-A7/P2 continua sem commit.
