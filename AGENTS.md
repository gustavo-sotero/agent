# AGENTS.md — Agent

> Scope: root only (`app`, `wear`, `wearproto`, `watchface/*`, `host`, `server-personal`, `contracts`, `scripts`, `tools`). Refreshed from repo evidence on 2026-12-24.
> Core + skill routing: `CORE.md` — read it first if your harness does not load it automatically. This file is the detail; it is not repeated there.
> Budget: ≤24 KB / ≤200 lines. One fact per bullet (≤2 lines). Detail lives in `docs/` and is linked, not copied.

## 1. Project overview

Agent is an Android app (`com.past9.phoneaos`) running an autonomous phone agent: WebView browser, wiki memory, routines, cards/answers, voice, a day surface (tasks, reminders, habits, focus, day plan, lists, calendar, approvals, capture, inbox, geofenced places), Activity, and tools for apps/machines/files. Sideloaded (not Play), MIT, no account/project server by default — user brings an API key or ChatGPT/Claude subscription, optionally self-hosts `server-personal/`; can also pair with a computer running the brain, phone as window. Entry points: `App.kt` (`Graph`), `MainActivity.kt` (NavHost), `agent/AgentRuntime.kt`, `agent/AgentLoop.kt`.

- **State on 2026-12-24 (cold audit pass):** `main` at `11f6b3f5` (0.15.83/186) plus uncommitted audit fixes on top (A1–A7/P2 trail, optional `-Pfirebase*` FCM wake, MCP stdio via Node runtime pack, server push-token route, WSS host proxy bridge, platform biometric gate, checkout fill/receipts, library queue/UI, meeting audio/calendar/share, Rooms client cap, Activity policy/status, P2 flags UI). Room v20, server migrations `001`–`012`, `bun test` 265 pass/55 files; translations 54 locale folders 0 problems/28 script tests OK; targeted 61 tests passed after fixes; full suite/device/live/screenshots tracked in `docs/verification-capacidades-2026-12-17.md`. Open: optional Settings UI contact fields, CRM screen optional, room/mail compose UI absent, full device/live/screenshots not re-run and real providers/FCM/Chromium/ffmpeg/Whisper/OCR fake-tested only; family `server/` unbuilt.

## 2. Stack & languages

- Kotlin 2.2.10 (`gradle/libs.versions.toml`), JDK 17, Android Gradle Plugin 9.1.1, Gradle wrapper 9.3.1 (`gradle/wrapper/gradle-wrapper.properties`).
- Android: compileSdk 37, minSdk 28, targetSdk 28 for the phone and abiFilters `arm64-v8a` (`app/build.gradle.kts`); watch is minSdk 30 / targetSdk 36 (`wear/build.gradle.kts`).
- UI: Jetpack Compose BOM 2026.09.00, Material 3 1.5.0-alpha29, Navigation Compose 2.8.9, Coil 2.7.0, Compose Material icons extended.
- Persistence: Room 2.7.0 + KSP (`data/Db.kt`; committed schemas 1–12 in `app/schemas/...AppDb/`; tree **v20** with additive `MIGRATION_12_13`…`MIGRATION_19_20` and schemas `13.json`–`20.json`: v15 `needs_you`, v16 `triggers.flowJson`, v17 `deals`, v18 `workflows`/`workflow_runs`, v19 channel tables, v20 `triggers.location`), DataStore Preferences 1.1.7, `EncryptedSharedPreferences` via security-crypto 1.1.0.
- Platform: WorkManager 2.10.0, OkHttp 4.10.0, androidx.webkit 1.18.0, ML Kit text-recognition 16.0.1, CameraX 1.4.2 + zxing core 3.5.3, Shizuku 13.1.5, sshj 0.39.0 + BouncyCastle 1.80, sherpa-onnx AAR 2.0.1 from GitHub, Wearable 19.0.0 + `:wearproto`, Play Services location 21.3.0 + `kotlinx-coroutines-play-services`, androidX credentials 1.5.0 + googleid 1.1.1.
- Tests: JUnit 4.13.2, Robolectric 4.16.1, Roborazzi 1.75.0, Compose UI test JUnit4, OkHttp MockWebServer, Apache sshd-core/sftp 2.14.0, kotlinx-coroutines-test 1.10.2.
- Host service: plain Node.js 18+ with zero dependencies (`host/agent-host.mjs`); root has no `package.json`.
- Personal server: Bun 1.x + TypeScript, zero runtime deps (`server-personal/package.json`: `Bun.serve`, `bun:sqlite` WAL, `Bun.password`, `Bun.spawn`), SQLite migrations 001–012, Dockerfile + Compose for Dokploy/Traefik (only `agent-server` public; `agent-host` no published port).

## 3. Repository structure

- `app/` — phone app: `src/main/java/com/past9/phoneaos/`, `src/main/res/` (56 `values*` locales), `src/main/assets/`, `src/test/`, `src/androidTest/` (one device test), `schemas/` (Room JSON).
- `wear/` — Wear OS app (`ui/`, `AgentTile.kt`, `AgentComplication.kt`); `wearproto/` — shared phone/watch protocol; `watchface/still|orb|data` — resources-only faces.
- `host/` — legacy `agent-host.mjs`, dependency-free Node helper; tests in `host/test/`.
- `server-personal/` — personal server pair: public `agent-server` (auth/devices/sync/scheduler/jobs/policy/webhooks/mail/library/guardian/browser/oauth/mcp/sentinels/meetings/rooms/vault) + internal `agent-host` (HMAC workers); migrations `001_foundation.sql`–`012_sensitive_encryption.sql`, 50 test files; `.env.example`, `Dockerfile`, `docker-compose.yml`, `README.md`.
- `contracts/` — `README.md` + 28 versioned JSON fixtures (`contracts/fixtures/`) shared by Kotlin (`contracts/ContractFixtures.kt`) and Bun (`server-personal/test/helpers/fixtures.ts`); canaries only.
- `docs/` — `features.md`, `reminders.md`, `places.md`, `upstream.md`, `docs/specs/` (designs), dated analyses, UI audits, `docs/plans/` (+ `history/`), `docs/verification-capacidades-2026-12-17.md`, Pages site; `docs/wear/v2/`.
- `scripts/` — translation checker + test, live voice proof, allowlist. `tools/` — runtime pack builder, APK signature check, call/WhatsApp checks, prompt generators, watch-face renderer, `upstream-sync.sh` (+ test/baseline), `fake-node/`.
- `.github/` — upstream `workflows/secret-scan.yml` (gitleaks) and `tools/hooks/pre-commit`, kept as files; no build/test/release workflow. `gradle/` — `libs.versions.toml` + wrapper.
- `app/src/main/java/.../` packages: `agent` (loop/providers/models + A1–A5 helpers, `AskAnswers`), `tools` (domain + P2 `McpClientTools`/`WebhookTools`/`LocalVaultTools`/`RequestApiKeyTool`/`CrmTools`/`WorkflowTools`/`ChannelTools`, A7 `RemoteBrowserTools`/`CheckoutTools`, server tools), `data`, `ui` (+ new `ui/screens/` server/A7/agents screens: `Agents`, `AutonomyScreen`, `GuardianScreen`, `LibraryScreen`, `MailScreens`, `MeetingScreen`, `RoomsScreen`, `RemoteBrowserScreen`, `SentinelScreen`, `Server*Screen`/`ServerUi`, `VaultScreen`, `CheckoutApprovalCard`), `browser` (+ `BrowserBackend`, `fillVaultSecret`), `mcp`, `channels`, `triggers` (+ `RoutineFlow.kt`, `WorkflowPlan.kt`, `WorkflowEngine.kt`, `WorkflowRunner.kt`), `automation` (+ `WebhookStore.kt`), `server` (+ `RemoteBrowserBackend`), `policy`, `vault`, `guardian`, `checkout` (`CheckoutFlow.kt`, `CheckoutSessions.kt`), plus existing domains.

## 4. Architecture & key flows

- Turn flow: `MainActivity` → `AgentRuntime` builds system prompt/tool list and calls `AgentLoop` for API-key providers, or a `SubscriptionEngine` (Codex/Claude Code/OpenCode runtimes); tools implement `Tool { spec; run(JSONObject, ToolContext) }` in `agent/AgentLoop.kt`, registered from `tools/`.
- Conversation/memory: every message is a Room row (`data/Db.kt`: `chat_items`, `turns`, `memories`, `tasks`, `triggers`, `notifications`, habits/focus/day plans/inbox/places/profiles; tree adds `needs_you`, `deals`, `workflows`/`workflow_runs`, channel tables, `triggers.flowJson`); transcript JSON; schemas in `app/schemas/`.
- Browser: agent's own WebView in `browser/BrowserService.kt` (foreground `specialUse` service), driven by `browser/BrowserEngine.kt`; never touches Chrome tabs. `BrowserBackend` is the backend-neutral contract; `RemoteBrowserBackend` is server-gated (`/v1/browser/jobs` + `/v1/jobs/:id`), with `RemoteBrowserStream` WebSocket frames/input and the server host-proxy bridge; `browser_open(where=server)` falls back to phone with an explicit note when unconfigured.
- P2.1–P2.8 surfaces (off by default in `SettingsStore`; tools registered only while enabled): outbound MCP client HTTP/SSE/stdio via the installed Node runtime pack (encrypted config; policy fails closed in background; `mcp_server_*`, `mcp_client_call`), signed loopback webhooks (`webhook_create/list/delete`; `POST /v1/webhooks/{id}` HMAC/timestamp/512 KiB/7-day dedupe), local vault autofill (`vault_local_list/add/fill/revoke`; exact-origin consent, approval card, `BrowserEngine.fillVaultSecret`), ask forms + `request_api_key` (`AskField`/`AskFieldType`; masked secrets; key in EncryptedSharedPreferences), CRM (`crm_*`; People + `deals`), routine flows (`routine_create/update` `flow`; `RoutineWorker` preview), DAG workflows (`WorkflowPlan`/`Engine`/`Runner`; `workflow_create/list/run/cancel`), channels/mailbox (`ChannelService`/`LocalChannelAdapter`/`ChannelReconciler`; `channel_*`).
- A7 surfaces: server-gated `vault_payment_request` (metadata only, no PAN/CVV/cardDataStored false); `checkout_start`/`checkout_status` with `CheckoutFill` non-secret fill, `CheckoutApprovalCard` wired in chat, `CheckoutReceipts` local guardian + server library, manual receipt (`user_confirmed_manual_purchase`, never auto-submits); remote-browser tools (`browser_session_list/forget`, `browser_takeover_start/stop`; approval card, grant never returned to model) and read-only/human-control stream UI; library camera/queue/usage/purge UI; meeting audio/calendar/share; server screens wired from Settings nested routes.
- Background/triggers: `triggers/` routines, reminders, watchers, overnight work, routine flows and DAG workflows; `system/WorkService`, `Background`, `Alarms`, notification reader run while app closed.
- Day features: pure engine (`plan/DayPlan.kt`, `habits/HabitPlan.kt` + `HabitSchedule.kt`, `places/Plan.kt` `GeofencePlan`, `inbox/InboxRules.kt`, `focus/FocusPlan.kt`), thin shell (`ui/screens/`, alarms, `places/GeofenceReceiver.kt`, `share/ShareActivity.kt`) and tools.
- Remote mode: `remote/` pairs with a computer over pinned TLS, mirrors chats/tasks/memory through `/v1/rpc` into `linked.db`, serves media by opaque token (`remote/MediaServe.kt`); contract log in `PROGRESS-D.md`.
- Personal server (optional): `ServerLink` reuses handoff credentials; `ServerClient` maps `/v1/*` errors/`Retry-After`/versions; server tools register only when `link.configured` (stale route `server_not_configured`); `CommandPoller` runs commands idempotently; `policy/` mirrors local policy offline; `LocalVault` encrypts phone secrets (no PAN/CVV); checkout manual-only; `RemoteBrowserBackend` server-gated. No authoritative Room copies; local equivalents work without a VPS.
- Server internals: `agent-server` handles the domains above and calls `agent-host` over HMAC internal HTTP (no published port) for sandboxed jobs; SQLite WAL, additive migrations with lock/checksum/backup, encrypted backup/restore-test, TTL retention; only `agent-server` public (Traefik TLS 443 → 8080).
- Watch: `wear/` relays every request to the phone over Wearable Data Layer paths in `wearproto/`; holds no account/key/model/memory (`docs/wear.md`).
- App self-knowledge: `agent/AppKnowledge.kt` + `agent/SettingsGuide.kt` (15 sections incl. `SERVER`/`AUTONOMY`; 56 Settings rows) drive `AgentRuntime.systemPrompt`; `LiveAssistCore`/`CallController` append blocks; `ScreenContext` keeps its note; `PromptCoverageTest`/`SettingsGuideTest` gate texts; drawer has 19 top-level routes + nested server routes.
- Activity/repair/reply: `ui/screens/ActivityScreen.kt`; Settings → Background "Stuck work" repair (`system/Stuck.kt`); `system/ReplyReceiver.kt` replies from completion notification.

## 5. Conventions & patterns

- Package-per-concern under `com.past9.phoneaos.<area>`; one main class per file (`browser/BrowserEngine.kt`).
- Tools: class implementing `Tool` with `ToolSpec` and suspend `run(input, ctx)`, one file per domain in `tools/`.
- Payloads are `org.json.JSONObject`; free-form JSON stored as strings in Room columns (`meta`, `json`).
- Compose UI in `ui/`; long-lived state `StateFlow` + `collectAsStateWithLifecycle`; process graph from `App.kt`.
- Comments explain *why*; dated incident notes in `app/build.gradle.kts`, `docs/dictation-whole-audio.md`.
- User-visible strings in `res/values/` and `values-<locale>/`; model instructions/tool descriptions stay English.
- Kotlin style `kotlin.code.style=official`; no formatter/linter config committed.
- Nothing blocking in composable body/`remember {}`: routes load via `ui/Loads.kt` (`docs/screen-performance.md`).
- Plans in `docs/plans/<slug>-<date>.md`; finished ones move to `docs/plans/history/`.
- Contract fixtures: canonical JSON with integer `version`; change fixture, both loaders/tests and both implementations together; canaries only.
- Secrets never in code: keys in `EncryptedSharedPreferences`, machine credentials encrypted on phone, P2 config/secret fields encrypted; server secrets in `0600` files/env (`server-personal/.env.example` placeholders), never APK/fixtures/logs/plain backups.
- **O app tem de se conhecer.** `AppKnowledge.kt`/`SettingsGuide.kt` são a fonte; tool/capacidade/tela/seção/linha nova/renomeada/removida atualiza fonte, `AgentRuntime.systemPrompt`/`LiveAssistCore`/`CallController`, `docs/features.md` e `assist/ScreenContext.kt` no mesmo commit; `PromptCoverageTest`/`SettingsGuideTest` são os portões.
- **Sabe instruir a configuração sem fingir mudar.** `open_settings` abre e rola; `settings_status` lê o estado; só `work_hours`/`commitment_defaults` mudam padrões; chave/provedor/modelo/assinatura/roteamento/voz/wake word/retenção/perfis/allowlists/pareamento/permissões/reset são UI-only e nunca podem ser dados como alterados. Nova linha de Settings exige nota e teste; nova seção exige linha no mapa.

## 6. Commands & workflows

Build/run: `./gradlew assembleDebug` then `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
Runtime pack (only subscription runtimes; git-ignored output): `./tools/build-runtime-pack.sh`.
Tests: `./gradlew testDebugUnitTest`; device test: `./gradlew :app:connectedDebugAndroidTest` (documented in `app/build.gradle.kts`).
Release (`app/build.gradle.kts` guard): `./gradlew assembleRelease -PsigningProps=<file>` then `./tools/check-apk-signature.sh`.
Translations: `python3 scripts/check-translations.py`.

Personal server and contracts (`server-personal/README.md`, `contracts/README.md`):

```bash
cd server-personal
bun test                                   # 55 files / 265 tests, temp dirs only
bun test test/fixtures.test.ts             # shared fixtures; test/contracts.test.ts also
bun run backup                             # restore-test: bun run restore-test -- --backup <file>
cd ..
./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.contracts.ContractFixturesTest"
```

Host service (`host/agent-host.mjs` usage header; no npm script):

```bash
cd host
node agent-host.mjs serve    # [--port 8787] [--bind 127.0.0.1|tailscale|0.0.0.0] [--trusted]
node agent-host.mjs pair
```

Upstream sync (`docs/upstream.md`): `tools/upstream-sync.sh status|snapshot|merge|verify` (status behind/ahead/conflicts/owned; snapshot refs/wip, moves nothing; merge refuses dirty tree; verify suite vs `tools/upstream-sync-baseline.txt`, translations, Room, tool registry).

No install/lint/format/typecheck/deploy command: root has no `package.json` (only `server-personal/package.json`, zero runtime deps), no lockfile/task runner/formatter; CI is only upstream's gitleaks scan.

## 7. Configuration & environment

- `local.properties` holds the Android SDK path and is git-ignored.
- `gradle.properties`: 4 GB heap, parallel builds, build/config cache, 4 workers.
- Signing: `-PsigningProps=<file>` or `~/phone-aos/keys/signing.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`); release fails on unknown key (`docs/signing-and-key-rotation.md`).
- Build-time personalization: `-PagentName=<name>`, `-PagentIcon=<mipmap>`, `-PappIdSuffix=.linktest`.
- Test env (optional; absent keys skip live tests): `DEEPSEEK_KEY`, `OPENCODE_KEY`; wake-word env `WAKE_NATIVE_DIR`, `WAKE_EVAL_DIR`, `WAKE_EVAL_OUT`, `WAKE_EVAL_ARGS`; `GEMINI_KEY` for `scripts/live-proof.mjs`.
- App secrets/pairing material encrypted on device; P2 config/secret fields encrypted. Fixtures load from `contractsDir` system property if set, else `../contracts/fixtures`/`contracts/fixtures` (`contracts/ContractFixtures.kt`).
- Server env: copy `server-personal/.env.example` to `.env` (`chmod 600`); required `SERVER_MODEL_DAILY_LIMIT`, `AUTO_REVIEW_DAILY_LIMIT`, `HOST_INTERNAL_SECRET` (≥32); provider keys via `0600` files (`SERVER_MODEL_KEY_FILE`, `AUTO_REVIEW_KEY_FILE`; plain env refused); `BACKUP_ENCRYPTION_KEY`/file; optional `AGENT_DOMAIN`/`TRAEFIK_CERT_RESOLVER`. No real secrets committed.

## 8. Testing & quality gates

- Layout: JVM test files in `app/src/test/java/com/past9/phoneaos/` (509 baseline + audit additions), JUnit4 + Robolectric; 57 reference Roborazzi (light/dark; no new screenshot artifacts in 2026-12-17 P2/A7 sweep). One instrumented test: `CrossOriginIsolationDeviceTest.kt` (real WebView).
- Run: `./gradlew testDebugUnitTest` (record enabled by `roborazzi.test.record=true`); device test via `:app:connectedDebugAndroidTest`. A7/P2 targeted suites + gates: 170-test batch had 15 failures fixed on 2026-12-24; 61-test retest and LibraryQueueTest passed after fixes; full suite/baseline compare recorded in verification doc.
- Robolectric: `isIncludeAndroidResources = true`, `robolectric.graphicsMode=NATIVE`, `pixelCopyRenderMode=hardware`, 3 GB heap (`app/build.gradle.kts`).
- Translation gate: `python3 scripts/check-translations.py` + `scripts/test_check_translations.py`; unit tests run the same check; 2026-12-24 sweep: 54 locale folders, 0 problems, 28 script tests OK.
- Host tests: `host/test/host.test.mjs` (`node:test`, fake Claude binary); no documented run command or npm script.
- Personal server tests: `cd server-personal && bun test` (265 pass/55 files on 2026-12-24; temp dirs only); fixtures asserted by `test/fixtures.test.ts`, `test/contracts.test.ts` and Kotlin `ContractFixturesTest`. Chromium/CDP, ffmpeg/Whisper, OCR, OAuth, mail relay, LLM and payment issuer are fake-tested only.
- CI is only upstream's `.github/workflows/secret-scan.yml` (gitleaks): no build/test/release workflow, coverage gate or linter — "done" means `testDebugUnitTest` green and diff reviewed.
- Windows baseline: known environment-dependent failures (handoff, machines, swipe, runtime packs; count moves, see `TODO.md`); a new failing class is a regression.

## 9. Git & contribution rules

- No `CONTRIBUTING.md`; `main` is the integration branch.
- History: feature/fix/release branches via PRs, area-prefixed subjects (`Dictation: …`, `Bump to 0.15.76`), `feat(server): …`/`test(contracts): …`; no commit hook, PR template or required check committed.

## 10. Architectural decisions

- `targetSdk = 28` on purpose (Termux route for downloaded runtimes); expired-SDK lint disabled (`app/build.gradle.kts`).
- Subscription runtimes download on first use (`runtime/RuntimePacks.kt`), not shipped in APK.
- Release signing guarded; key rotation documented (`docs/signing-and-key-rotation.md`).
- Wake word uses sherpa-onnx keyword spotting on-device (`docs/wake-word.md`).
- Watch holds no credentials, relays to phone (`docs/wear.md`); remote pairing uses own pinned encrypted link, no relay/account (`remote/`).
- Commands changing a machine ask first unless user opts out (`machines/`).
- Geofenced places need Play Services, no fallback ("Unavailable"; `docs/places.md` decision 15).
- Dictation sends whole take's refined text (`docs/dictation-whole-audio.md`).
- Phone stays default brain/trust root; server capabilities are optional with local equivalents. Family `server/` stays unbuilt proposal (`docs/specs/`); personal server is `server-personal/` (Bun + TS + SQLite WAL, zero runtime deps).
- Personal server security: only `agent-server` public (Traefik TLS); `agent-host` internal HMAC-only; default-deny policy, hash-bound single-use approvals, fail-closed auto-review; secrets in `0600` files/env, redacted logs, encrypted backups; vault stores ciphertext/nonce only, never card PAN/CVV; no issuer partner → manual private-form checkout.

## 11. Traps & do-nots

- Do not raise `targetSdk` or "fix" expired-SDK lint without reworking the runtime download path.
- Do not build a release without a signing file: it throws by design; a different key breaks installs.
- Do not edit `app/src/main/jniLibs/`, `app/src/main/assets/runtime/node_modules.zip` or `cacert.pem` — generated/git-ignored.
- Do not add repositories in module builds: `settings.gradle.kts` sets `FAIL_ON_PROJECT_REPOS`.
- sherpa-onnx resolves through a custom Ivy repo on GitHub releases, not Maven Central.
- Do not swap the stripped `sshd-sftp` test jar for the plain one (service files break Robolectric); no non-Play-Services fallback for Places (`docs/places.md`).
- Do not assume a green test run recorded screenshots: Roborazzi needs `roborazzi.test.record=true`.
- Robolectric reuses one classloader per config: `system/ForegroundGuard.kt` statics leak across test classes (`stop()` on a down service parks stop in `stopAsked` and cancels the next real start; `triggers/Reminders.preview` guards with `isUp`).
- Keep `versionCode`/`versionName` in sync by intent: `app/build.gradle.kts` (186 / 0.15.83) and `wear/build.gradle.kts` (900165 / 0.15.62) are separate.
- Never add/rename/remove a tool, capability, drawer screen, Settings section or row without updating `AppKnowledge.kt`/`SettingsGuide.kt` and prompts in the same change; `PromptCoverageTest`/`SettingsGuideTest` fail otherwise; `docs/features.md` is not bundled in APK.
- Do not treat `docs/specs/` or every plan checkbox as implemented: family design is a proposal ("Nada implementado"); personal server exists in `server-personal/`, audit trail is in commits through `11f6b3f5` plus uncommitted fixes (`docs/verification-capacidades-2026-12-17.md`).
- Phone and watch must keep same `applicationId` and signing key or Wearable Data Layer pairing breaks.
- Translation edits preserve `%1$s`/`%d`, HTML tags and escaped apostrophes, then pass `scripts/check-translations.py`.
- `PROGRESS-D.md` is a workstream log, not a contract: remote contract lives in the desktop repo.
- Live provider tests and wake-word accuracy run are opt-in via env vars; they skip rather than fail.
- Tree is chronically dirty — run `tools/upstream-sync.sh status` before touching upstream and `snapshot` before merging; `merge` refuses a dirty tree (`docs/upstream.md`).
- Never rebase, force-push or rewrite `main` when syncing upstream: merge is the only integration (`docs/upstream.md`).
- Server/contracts traps: applied SQL migrations are checksummed — never edit, add next; `bun test` uses temp dirs, never `/data`; `package.json` zero runtime deps (no Playwright/npm); only `agent-server` public; never commit real `.env`/keys; fake-tested providers (Chromium, ffmpeg/Whisper, OCR, OAuth/mail/relay/model/payment) are not live proof.
- App server traps: server tools register only when `ServerLink.configured` and return `server_not_configured` on stale routes; app data stays in Room, server data server-side (no duplicates); never print tokens/secrets to model/logs/cards/cache; P2 tools stay flagged off until enabled (toggles on Autonomy screen); optional FCM is compiled in but enabled only with the four `-Pfirebase*` build properties and only data-only `{type:"sync"}` wakes the poller (15-minute fallback when disabled); do not claim live provider/FCM/device proof or roborazzi runs, CRM UI, rooms/mail compose UI, Settings contact-field UI, or family `server/` exists.

## 12. Gaps (searched, not found)

- CI is only upstream's gitleaks scan (`.github/workflows/secret-scan.yml`); no build/test/release workflow (`gitlab-ci.yml`, `Jenkinsfile` searched).
- No linter/formatter (ktlint, detekt, spotless, checkstyle, pmd, `.editorconfig`, eslint/prettier searched). Root has no `package.json`, lockfile, `Makefile`, `justfile` or `Taskfile`; `server-personal/package.json` has zero runtime deps and scripts `start`, `host`, `backup`, `restore-test`, `test`.
- No documented host-test command or `scripts/test_check_translations.py` runner.
- No `CONTRIBUTING.md`, ADR folder or architecture docs beyond `README.md`, `docs/*.md`, `server-personal/README.md`, `contracts/README.md`, `PROGRESS-D.md`.
- No dependency-update automation; no instrumented coverage beyond `CrossOriginIsolationDeviceTest`; `docs/index.html` is static.
- No skill for the personal server (Bun), Node host service, translation checker or day features; plain actions.
- No `server/` directory: family/household design is unbuilt; `server-personal/` exists (F1–F12) but family `server/` stays a boundary not to create.
- Partial/unimplemented (2026-12-24): P2.1 stdio now via the installed Node runtime pack; P2.7 runner tests added; P2.8 has the production `ChannelMaintenance` loop and local adapter only (no WhatsApp/SMS bridge); webhooks loopback only; CRM screen optional/absent. Remote browser has stream client + persistent host stream bridge (`HostStreamBridge` + `HostStreamManager` CDP capture/input/profile) + read-only/human-control UI, fake-tested only; full device/live/screenshots not re-run; external providers fake-tested only.
- `PromptCoverageTest`, `SettingsGuideTest`, `SettingsTruthTest`, `LanguageGuardTest` are gates: every `ToolSpec`/runtime tool must be described by `AppKnowledge` or allowlist, every Settings row needs a guide note.
