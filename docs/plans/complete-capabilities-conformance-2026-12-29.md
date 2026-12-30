# Completion Plan: Agent Capabilities and Personal-Server Conformance

> **For agentic workers:** REQUIRED SUB-SKILL: Use the `implement-spec` skill — delegated mode
> (recommended, one fresh implementer subagent per task plus a task reviewer) or inline mode —
> to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

- **Status:** IMPLEMENTED WITH ENVIRONMENT BLOCKERS - NOT COMPLETE (2026-12-29); automated evidence recorded, real-environment blockers remain (verification Sessao 13)
- **Date:** 2026-12-29
- **Completion:** 2026-12-29: verification Session 13 in docs/verification-capacidades-2026-12-17.md. Real-environment blockers: no adb/device/emulator, bwrap user namespaces denied by host kernel, Whisper binary absent, FCM credentials absent; implementation diff uncommitted.
- **Scope:** Close every gap found by the 2026-12-29 audit against `docs/plans/capacidades-do-agente-2026-12-16.md` and `docs/plans/personal-server-conformance-2026-12-17.md`, across the Android app, `server-personal/`, `contracts/`, docs, translations and real-environment verification.
- **Specs:** `docs/plans/capacidades-do-agente-2026-12-16.md`; `docs/plans/personal-server-conformance-2026-12-17.md`; upstream product spec `docs/specs/2026-12-07-servidor-pessoal-vps.md`.
- **Goal:** Both source plans are 100% implemented and evidenced: every acceptance criterion has a passing automated test or a dated real-environment check, with no fake test presented as live proof.
- **Architecture:** Keep `main`'s merged architecture (Kotlin/Compose app with Room + WorkManager; Bun/TypeScript `server-personal/` with `agent-server` public and `agent-host` HMAC-only; main's HostStreamBridge/streamBridge and `-Pfirebase*` push stack). Add the missing security boundaries (host sandbox, policy gates, idempotency), finish app/server contracts, and migrate unfinished surfaces to the existing seams instead of introducing a second implementation.
- **Tech Stack:** Kotlin 2.2.10, Compose BOM 2026.09.00, Room 2.7.0, WorkManager 2.10.0, OkHttp 4.10.0, Robolectric 4.16.1, Roborazzi 1.75.0, JUnit 4; Bun 1.x + TypeScript, SQLite WAL, `bun test`; zero npm runtime dependencies in `server-personal/`.
- **Global Constraints:** Follow `AGENTS.md`, `CORE.md`, `server-personal/README.md`, and every constraint below.

## Global Constraints

- Only `agent-server` is public (TLS 443); `agent-host` and Chromium stay internal with no published port. Host never writes server tables directly.
- Server migrations `001`–`014` are checksummed and immutable; add `015+` only. `bun test` uses temp directories, never `/data`.
- `server-personal/package.json` keeps zero runtime dependencies; no npm/pip install for functionality. OS packages in the Docker image are allowed when this plan names them.
- Opaque tokens (32 bytes) are stored only as hashes, compared in constant time, revocable per device; secrets/tokens live in `0600` files/env and never in DB, logs, transcripts, cards, fixtures or backups in clear.
- The policy gate (`policies`/`approvals`) is outside the model; default deny/ask; external content is data; every side-effecting call carries an idempotency key; privileged actions audit without secret values.
- App knowledge rule: any tool, capability, screen, Settings section/row change updates `AppKnowledge.kt`, `SettingsGuide.kt`, prompts (`AgentRuntime`, `LiveAssistCore`, `CallController`), `assist/ScreenContext.kt` where relevant, `docs/features.md`, and passes `PromptCoverageTest`, `SettingsGuideTest`, `SettingsTruthTest`, `LanguageGuardTest`.
- All user-visible strings go into `values/` and every locale folder; `python scripts/check-translations.py` and `python scripts/test_check_translations.py` pass. Do not add new allowlist wildcards.
- Never raise `targetSdk` (28 is deliberate); never edit git-ignored generated assets (`app/src/main/jniLibs/`, runtime assets); no new project repositories (`FAIL_ON_PROJECT_REPOS`).
- Fake tests must be labeled fake. Real Chromium/CDP, FCM, ffmpeg/Whisper, OCR, Docker, biometric/device, Roborazzi and Robolectric results are reported separately.
- Known Windows baseline failures: `HandoffTest` 3, `MachinesTest` 3, `RuntimePacksTest` 1, `ScreenSessionTest` 7. A new failing class is a regression.
- Work in small Conventional Commits; update checkboxes only with quoted evidence.

## Review Focus

1. **Host isolation escape** — a malicious script, plugin or job must not read `data.db`, other users' files, browser profiles, or reach the network except through the allowlisted proxy. Owning tests: Task 3 `hostSandbox.test.ts`, Task 4 `multipart.test.ts`, Task 8 `pinnedFetch.test.ts`.
2. **Policy bypass on default/empty policy, rooms, vault fill and server approvals** — fresh installs, offline runs, room model turns, vault fill grants and approval responses must fail closed and never execute after deny/expiry. Owning tests: Task 5 `PolicyEnforcementTest`, `PolicyToolsServerApprovalTest`, `roomsPolicyGate.test.ts`, `vaultFlowPolicy.test.ts`.
3. **Duplicate side effects** — retried sync pushes, command acks lost after execution, auto routines running on phone and server, and duplicated webhook deliveries must not duplicate user-visible effects. Owning tests: Task 6 `syncIdempotency.test.ts`, `CommandPollerTest`, `RoutinesLocationTest`, `outboundWebhook.test.ts`.
4. **Secret/credential leakage** — MCP token prefixes, vault/checkout/TOTP values and browser profile key material must not appear in DB rows, API responses, logs, prompts, backups or canary sinks. Owning tests: Task 7 `mcpTokens.test.ts`, `vaultGrants.test.ts`, `backupRestore.test.ts`, Task 13 `VaultCanarySinkTest`.
5. **User-visible contract drift** — browser DOM actions, remote snapshot/diff refs, offline library text/URL uploads, checkout contact/navigation/card and optional FCM builds must work through the real product paths, not only validators. Owning tests: Task 2 `BrowserDomConformanceDeviceTest`, Task 9 `RemoteBrowserContractTest`, Task 11 `LibraryToolsTest`/`LibraryUploadWorkerTest`, Task 14 `CheckoutFlowToolsTest`, `FcmOptionalBuildTest`.

---

## Decisions to veto

Each `default — vetoable` decision in §3 is listed here with its flip sentence.

- **Host sandbox:** run every host job under `bwrap` with private `/data`, explicit bind mounts, no direct network and fail-closed `host_sandbox_unavailable`. Flip by choosing a dedicated per-job container instead of bubblewrap namespaces.
- **Host data volumes:** give `agent-host` its own `agent-host-data:/data` and shared `agent-files:/data/files`; keep `agent-data` server-only. Flip by keeping a shared data volume and accepting the isolation regression.
- **Empty policy semantics:** an empty local policy never blanket-allows; side-effect tools ask and a fixed read-only allowlist is allowed. Flip by shipping an explicit generated baseline policy document instead.
- **Server policy gate scope:** the same `evaluatePolicy` gates room turns, vault fill, and mail attachment→library ingestion; per-agent room budget/model is enforced. Flip by exempting one of those paths with an explicit documented scope change.
- **Sync idempotency:** `Idempotency-Key` plus per-change `dedupeKey` keys replay the original result and reject same-key conflicts. Flip by requiring only client-side dedupe (not recommended).
- **Vault fill server gate:** server evaluates policy for `vault.fill`; `ask` requires a hash-bound server approval, `deny` refuses, phone biometric proof remains required. Flip by allowing server policy to be bypassed when the client sends `biometric:true` (not recommended).
- **Command at-most-once:** persist the command execution result before ack; lost ack retries only the ack, and an interrupted claimed command is marked `uncertain` and not automatically re-run. Flip by allowing automatic re-execution with a mandatory side-effect idempotency key.
- **Auto routines delegated:** when `ServerLink` is configured, the phone does not execute `location=="auto"` locally; server owns auto after the 60s offline threshold. Flip by letting the phone run auto locally and requiring server-side slot claim.
- **Library queue scheduling:** one due item per WorkManager run; a successful run schedules the next due item. Flip by draining all due items sequentially in one run.
- **Meeting retention:** remove the unconditional 30-day global rule for meeting tables; per-meeting `retentionDays` defaults to 30 and is the only TTL authority. Flip by treating 30 days as an absolute ceiling even when a meeting requests more.
- **Host worker boundary:** library OCR/transcription/indexing, meeting transcription and monitor/page jobs run only on the sandboxed host. Flip by documenting a non-host worker exception with its own policy/sandbox equivalent.
- **Optional Firebase dependency:** Firebase classes, dependency and manifest service are compiled only when all four `-Pfirebase*` properties are set; otherwise the app compiles a no-op provider and periodic fallback. Flip by always compiling the dependency behind runtime flags.
- **Profile key:** browser profile encryption must use `BROWSER_PROFILE_KEY_FILE` exclusively and fail closed if unset/unreadable when a profile exists. Flip by explicitly migrating existing profiles to a documented key source (not recommended).
- **SSRF pinning:** all outbound HTTP from server/workers uses `pinnedFetch` with IP pinning and redirect revalidation. Flip by adding an allowlisted local-service resolver exception with a bounded host list.
- **MCP token hashing:** MCP tokens store only SHA-256 hashes and never persist/return `token_prefix`. Flip by storing an encrypted display prefix with a documented retention boundary.
- **Remote browser snapshot:** implement server-side snapshot/diff/refs parity via shared contract vectors, and keep remote dialog unsupported only if the server session cannot expose dialogs; plan requires dialog support, so flip requires an explicit non-goal update to both source specs.
- **Checkout contacts and navigation:** PII lives in encrypted `SettingsStore` extras behind `CheckoutContacts`; navigation validates explicit origin/URL. Flip by using a system contact picker with per-fill consent instead of stored settings.
- **Real-environment proof:** Docker, device/WebView/biometric, FCM/Chromium/Whisper/OCR/staging checks are mandatory or recorded as blockers; fakes never count as live proof. Flip by explicitly narrowing the source-plan acceptance criteria.
- **Shared translation policy:** remove all completion-plan keys from the wildcard allowlist and translate them in every locale; English is allowed only as a reviewed fallback where the project has no translator, recorded per key. Flip by keeping the allowlist with a dated rationale.
- **ShareActivity meeting handoff:** `EXTRA_MEETING_ID` opens `MeetingScreen` with the meeting draft and requires the same visible consent before upload. Flip by performing the consent-gated upload directly inside ShareActivity.

---

## 1. Context

Merged `main` is at `8759db9e`; baseline checks on 2026-12-29:

- `cd server-personal && bun test`: **277 pass, 0 fail**, 4,533 expectations, 57 files.
- `python scripts/check-translations.py`: 54 locale folders, 0 problems; `python scripts/test_check_translations.py`: 28 tests OK.
- Targeted Gradle batch: 138 tests + 34 gate tests, 0 failures. Full `:app:testDebugUnitTest`: 5,204 tests, 14 baseline Windows failures, 10 skipped; `assembleDebug` succeeds.
- Audit gaps are in `docs/plans/complete-capabilities-conformance-2026-12-29.md` tasks below. Highest-risk current code: `server-personal/src/host/script.ts` runs Bun with only cwd/env allowlist while `docker-compose.yml` shares `agent-data` with the host; `server-personal/src/rooms/runner.ts:45-52` has no policy gate; `server-personal/src/routes/vault.ts:90-107` creates fill grants without policy; `app/src/main/java/com/past9/phoneaos/policy/PolicyEnforcement.kt:140-143` returns allow on empty rules; `app/src/main/java/com/past9/phoneaos/server/CommandPoller.kt:43-54` only records `seen` after ack; `server-personal/src/sync/push.ts:28-36` always inserts; `server-personal/src/observability/retention.ts:33-37` hardcodes 30-day meeting retention; `app/src/main/java/com/past9/phoneaos/tools/LibraryTools.kt:68-80` bypasses offline queue for non-file content; `app/src/main/java/com/past9/phoneaos/server/RemoteBrowserBackend.kt:185-213` returns empty refs/no diff.
- Source plan verification notes are stale: server count 271/55 in `docs/verification-capacidades-2026-12-17.md`; conformance plan still says `Status: READY FOR IMPLEMENTATION` and has unchecked final checkboxes at `docs/plans/personal-server-conformance-2026-12-17.md:738-758`.

## 2. Goal and Non-Goals

**Goal:** every requirement and acceptance criterion in both source plans is implemented, tested, translated, documented and verified; the completion plan's acceptance list is fully checked with evidence.

**Non-Goals:** do not rebuild already-working foundations; do not add a second FCM/stream/MCP architecture; do not add family `server/`, CRM UI, rooms/mail compose UI, MCP stdio real runtime proof, certificate pinning, or live third-party provider proof beyond the explicitly listed real-environment smoke checks. The existing `jammy-toucan` worktree/branch stays untouched.

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| 1 | Host jobs run under `bwrap` (`bubblewrap`) with a private root/data view, explicit workspace binds, `--unshare-all`, and no direct network; network jobs use a host-side allowlisted proxy. Missing `bwrap` fails closed with `host_sandbox_unavailable`. | evidence `server-personal/src/host/workers/script.ts:160-182`, `server-personal/docker-compose.yml:29-55`, `server-personal/Dockerfile:16-20` | Only cwd/env allowlist; per-job container | Closes filesystem/network escape without publishing ports. **default — vetoable** |
| 2 | Compose separates `agent-data` (server DB) from host: host mounts a private `agent-host-data:/data` and shared `agent-files:/data/files`; server keeps `agent-data:/data` and mounts `agent-files` at `/data/files`. | evidence `server-personal/docker-compose.yml`, `server-personal/src/observability/retention.ts:171-218` | Shared agent-data volume | Removes DB/tenant-file read access from host while preserving job file exchange. **default — vetoable** |
| 3 | Empty local policy is restrictive: `PolicyEnforcer` applies a fixed read-only allowlist and asks for side-effect tools when `doc.rules` is empty; `PolicyModel` exposes `isReadOnlyTool(tool)`. | evidence `app/src/main/java/com/past9/phoneaos/policy/PolicyEnforcement.kt:140-143` | Generate a default policy JSON on first run; keep empty=allow | Default-deny/ask survives fresh install and offline corrupted/absent state. **default — vetoable** |
| 4 | Server policy gate helper `evaluatePolicy` is reused by rooms and vault fill. Vault fill requires `policyDecision=allow` or an approved hash-bound approval record; client `biometric:true` never overrides deny/ask. | evidence `server-personal/src/routes/vault.ts:90-107`, `server-personal/src/rooms/runner.ts:45-52`, `server-personal/src/routes/rooms.ts:41-67` | Keep client boolean as sole approval | Policy is outside the model and must cover every side-effect path. **default — vetoable** |
| 5 | Sync pushes use `Idempotency-Key` plus per-change `dedupeKey` stored in migration 015 unique index; replay returns the original result/cursor. Command ack is idempotent and returns prior state; app persists result before ack and never auto-reruns an interrupted claimed command. | evidence `server-personal/src/sync/push.ts:28-36`, `server-personal/src/db/migrations/001_foundation.sql:33-44`, `app/src/main/java/com/past9/phoneaos/server/CommandPoller.kt:43-54` | At-least-once with client dedupe only | Prevents duplicate rows/effects across retries and crashes. **default — vetoable** |
| 6 | Auto routines are server-owned while signed in to a server; phone skips local `location=="auto"` when `ServerLink.configured`, unconfigured phone runs locally. Server keeps the existing 60s offline dispatch. | evidence `app/src/main/java/com/past9/phoneaos/triggers/Routines.kt:287`, `server-personal/src/scheduler/scheduler.ts:84-107,240-300` | Slot claim handshake on every run | One owner per auto slot without a new distributed lock. **default — vetoable** |
| 7 | Library queue worker processes exactly one due entry per run and schedules the next delayed run; queue supports `file` multipart and `json` content payloads (`text`, `url`, `file_id`, `raw`). | evidence `app/src/main/java/com/past9/phoneaos/tools/LibraryTools.kt:68-80`, `app/src/main/java/com/past9/phoneaos/library/LibraryUploadWorker.kt:30-57` | Drain all due in one run | Matches source plan §11 and bounds per-run work. **default — vetoable** |
| 8 | Meeting tables have no global 30-day retention rule; per-meeting `retentionDays` (default 30, configurable ≥1 up to 365) drives purge via the existing per-meeting hook. | evidence `server-personal/src/observability/retention.ts:33-37`, `server-personal/src/meetings/notes.ts:611-615` | Global 30d cap | Honors configured retention and keeps default behavior. **default — vetoable** |
| 9 | Firebase dependency/service are conditional on all four `-Pfirebase*` properties at Gradle configuration time; main compiles `PushProvider` with `NoopPushProvider` when absent. | evidence `app/build.gradle.kts:35-42,188`, `app/src/main/java/com/past9/phoneaos/server/FirebaseConfig.kt:12-77` | Always compile Firebase | Matches optional plan requirement and keeps open-source build clean. **default — vetoable** |
| 10 | Browser profiles load a dedicated `BROWSER_PROFILE_KEY_FILE` key and fail closed when missing; existing profiles require a documented `migrateBrowserProfileKey` command. | evidence `server-personal/src/shared/config.ts:352-359,498`, `server-personal/src/browser/profiles.ts:34-35`, `server-personal/src/security/crypto.ts:20-23` | Reuse generic secret key | Prevents accidental key substitution and makes rotation explicit. **default — vetoable** |
| 11 | Remote browser snapshot/diff implements parity with local browser via shared JSON vectors in `contracts/fixtures/browser_snapshot_contract.json`; remote dialog support is required, not a documented non-goal. | evidence `app/src/main/java/com/past9/phoneaos/server/RemoteBrowserBackend.kt:185-213,321-323`, `server-personal/src/browser/stream.ts` | Leave remote snapshot full/no dialog | A7.1 requires the same snapshot/script/diff/fill contract. **default — vetoable** |
| 12 | `connection_begin` opens the OAuth URL through a `UrlOpener` abstraction and never returns the raw URL to the model; the model receives connection id/status only. | evidence `app/src/main/java/com/past9/phoneaos/tools/AdvancedServerTools.kt:44-49` | Return URL to caller/UI | Keeps tokens/URLs out of model context and satisfies A7.2. **default — vetoable** |
| 13 | Host workers own library OCR/transcription, meeting transcription and monitor/page jobs; agent-server only enqueues/internal-calls host. | evidence `server-personal/src/library/ingest.ts:134-155`, `server-personal/src/meetings/transcribe.ts:20-29`, `server-personal/src/jobs/dispatcher.ts:462-478` | Run in agent-server | Restores B-F8.3/B-F10.4 host boundary and sandbox. **default — vetoable** |
| 14 | All outbound HTTP from server/worker uses `pinnedFetch` (resolve once, pin IP, preserve Host/SNI, revalidate every redirect, block private/link-local/metadata ranges). | evidence `server-personal/src/security/ssrf.ts` (audit 2026-12-29: validation-only DNS check before fetch), `server-personal/src/sentinels/collect.ts` | Validate then global fetch | Closes DNS-rebinding TOCTOU. **default — vetoable** |
| 15 | MCP tokens store only SHA-256 hash; `token_prefix` is never persisted or returned after migration 015 (cleared for existing rows). | evidence `server-personal/src/mcp/tokens.ts:150-161`, migration `007:92` | Keep display prefix encrypted | Opaque-token rule says only hashes in DB. **default — vetoable** |
| 16 | Completion-plan translations remove wildcard allowlist entries; every new key ships in all locale folders, with reviewed English fallback only for locales lacking a translator and recorded per key. | evidence `scripts/translation-allowlist.txt`, `docs/verification-capacidades-2026-12-17.md:385,395` | Keep allowlist | Satisfies translation acceptance without hiding English-only UI. **default — vetoable** |
| 17 | Checkout contact/address settings are stored in encrypted `SettingsStore` extras under a dedicated `CheckoutContacts` API, never in logs/prompts/model args; checkout navigation is a user-visible step with explicit origin/URL validation. | evidence `app/src/main/java/com/past9/phoneaos/checkout/CheckoutFill.kt:74-90`, `CheckoutTools.kt:115-200` | Read hidden extras only | Makes A7.6 usable while keeping secrets/PII out of the model. **default — vetoable** |
| 18 | Real-environment checks (Docker, real device WebView/biometric, real FCM/Chromium/Whisper/OCR/staging) are mandatory tasks with exact commands; if the environment lacks a device/credential, the task records a blocker and the plan is not marked complete. | evidence `docs/plans/personal-server-conformance-2026-12-17.md:728-758`, `docs/plans/capacidades-do-agente-2026-12-16.md:1125-1179` | Treat fakes as proof | User asks for 100% implemented; proof must be real where the plan demands it. **default — vetoable** |
| 19 | `ShareActivity EXTRA_MEETING_ID` keeps the consent-preserving handoff to `MeetingScreen` for meeting selection/consent instead of uploading directly from ShareActivity; tests pin the handoff and the verification doc records it as an accepted equivalent of the source-plan phrase. | evidence `app/src/main/java/com/past9/phoneaos/share/ShareActivity.kt:243-257`, `app/src/main/java/com/past9/phoneaos/share/MeetingShare.kt:19-45` | Upload directly in ShareActivity | Consent must be visible before network upload; no bot/auto-record. **default — vetoable** |

## 4. Architecture

```mermaid
flowchart LR
  App[Android app] -->|HTTPS Bearer| Server[agent-server 443]
  App -->|WSS stream/grant input| Server
  App -->|offline JSON outbox + WorkManager| Server
  Server -->|HMAC internal| Host[agent-host no public port]
  Host -->|bwrap sandbox| Jobs[script/OCR/transcribe/browser/monitor workers]
  Host --> Files[(shared agent-files)]
  Server --> DB[(agent-data/data.db)]
  Server --> FCM[FCM HTTP v1]
  Server --> Policy[(policy + approvals)]
  Jobs --> Proxy[allowlisted HTTP proxy]
  Proxy --> Net[external HTTP]
```

- **Server security layer:** `src/host/sandbox.ts`, `src/net/pinnedFetch.ts`, `src/files/multipart.ts`, `src/policy/evaluate.ts`, `src/sync/idempotency.ts`. These are new shared modules consumed by existing routes/workers; do not duplicate policy or HTTP logic in routes.
- **App seams:** `PolicyEnforcer`/`PolicyStore` remain the single local policy path; `ServerClient`/`ServerLink` gain invite/cache/approval/activity APIs; `PushProvider` replaces direct Firebase references in main source; `BrowserDomPort` gives tests a deterministic JS seam plus real WebView device tests; `LibraryUploadQueue` gains a typed payload (`file`/`json`); `RemoteBrowserBackend` maps server snapshot vectors to the existing local snapshot model; `CheckoutContacts` backs the Settings UI and `CheckoutFlow` navigation/card state.
- **Contract seam:** `contracts/fixtures/` remains the cross-stack source; add `activity_report.json` versioned shape, `browser_snapshot_contract.json`, and full feature-fixture assertions in Kotlin/Bun.

## 5. Contracts

1. **Activity response:** `{"version":1,"changes":[...],"weekly":{"actions":[],"denials":[],"outputs":[],"costs":[]},"summary":{...}}`; update `contracts/fixtures/activity_report.json` and `server-personal/src/policy/activity.ts`.
2. **Sync push:** request `POST /v1/sync/push` accepts `Idempotency-Key` header; each change carries `dedupeKey` (fallback `entity:id:updatedAt:payloadHash`). Replay returns `{cursor, applied:[...], replayed:true}` without assigning new `seq`; duplicate change ids in one batch are collapsed.
3. **Policy decision:** `evaluatePolicy(db, input: { userId, tool, action, scope, target, payload, interactive, idempotencyKey }) -> { decision: "allow"|"deny"|"ask", reason, ruleId?, approvalId?, approvalToken? }`.
4. **Command ack:** `POST /v1/commands/:id/ack` idempotent; repeated state returns prior stored ack `{status:"done"|"failed"|"expired", result, ackedAt}`; consumed grant retry returns the original result, never `non_ok`.
5. **Vault fill request:** requires `policyApprovalId?` when policy asks; server stores approval hash over `{userId,deviceId,sessionId,origin,selector,itemId,ttlSeconds}`; `fillGrant` response remains TTL ≤120s.
6. **Host job envelope:** `HostJobRequest { kind, workspaceId, userId, jobId, files?: string[], network: { mode: "none"|"proxy", allowHosts?: string[] } }`; host rejects unknown kinds and refuses to start without sandbox.
7. **Remote snapshot/diff:** `BrowserSnapshot { url, title, text, refs: Ref[], diff?: { unchanged, added, changed, removed }, staleRefs?: Ref[] }`; server session returns the same shape/limits as local (`contracts/fixtures/browser_snapshot_contract.json`).
8. **Remote stream ready:** `{type:"ready", sessionId, readOnly: true|false, seq, ...}`; client rejects mismatched `sessionId` or non-boolean `readOnly`; UI gates input on `!readOnly && grant active`.
9. **Library queue payload:** `LibraryQueuedUpload { id, idempotencyKey, kind: "file"|"json", path?: string, mime?: string, contentBase64?: string, body?: JSONObject, origin, sourceRef, attempts, state }`; version bumped to 2 with migration from v1.
10. **Checkout contact:** `CheckoutContacts.load(settings): CheckoutContact`, `save(settings, contact)`, `clear(settings)`; contact never serialized into model tool input or logs; checkout navigation accepts only captured current-page origin + same-origin path or user-confirmed URL dialog.

## 6. Data Flow

- **Host job:** route → `internalClient.runHostJob` → host `/internal/job` → `sandbox` validates mounts → bwrap process → only declared workspace/files visible → result/artifacts written to shared `agent-files` → host returns result/error. No DB access.
- **Vault fill:** model/tool → phone platform biometric + server approval if policy asks → `POST /v1/vault/fill` → `evaluatePolicy` → `createFillGrant` with hash-bound approval → grant relayed to host/browser, secret only in memory → boolean result.
- **Sync/command:** app sends stable idempotency key → server dedupes via unique dedupe key → cursor returns; command poll records claim/result locally → ack retries return stored result; ack failure leaves local result, poller retries ack only.
- **Auto routine:** linked phone skips local `auto`; server checks device `last_seen`; if >60s server claims slot once and runs; unlinked phone runs local slot.
- **Library upload:** `library_save` / Share / camera enqueues typed item → one due item per WorkManager run → multipart file or JSON body upload with idempotency key → 2xx remove, 401 pause, 4xx failed, 5xx/network backoff; next due scheduled.
- **Remote browser:** app stream WSS → server bridge validates grant/action → host persistent session → JPEG frame/ack; app snapshot/diff/dialog go through session job using shared contract vectors; shutdown exports profile before closing.

## 7. Integrations and Dependencies

- Host image adds `bubblewrap`; keep Chromium, ffmpeg, Tesseract, Poppler as in `server-personal/Dockerfile`.
- No new npm runtime dependencies. Bun/Node built-ins and existing Android deps only; Firebase messaging dependency is conditional Gradle configuration, declared in `gradle/libs.versions.toml` (already present).
- Server ↔ app wire compatibility: add version fields where absent; older app/server must fail closed on unknown required fields rather than silently ignoring.
- Real external dependencies for smoke checks: Docker engine, Android device/emulator with API 28+ biometric/WebView, FCM service-account file, Chromium/ffmpeg/Whisper/Tesseract binaries, staging URL. Missing environment is a recorded blocker in Task 16, never a fake pass.

## 8. Business Rules

- Policy evaluation order: kill switch → explicit deny → explicit ask/approval → allow; empty/missing policy applies restrictive defaults; invalid policy fails closed.
- Approvals are single-use, bound to request hash, user/device/session, expiry, never returned to model, and decided only by the human UI; expired/denied/used approvals never execute.
- Commands: expired at `expiresAt <= now`; result persisted before ack; ack is idempotent; interrupted `claimed` command is `uncertain` and not re-run automatically.
- Auto routines: exactly one owner; linked phone delegates `auto` to server; unlinked phone runs local; manual runs always execute loudly.
- Library queue bounds remain 50 entries / 100 MiB per file / 1 GiB total / 5 attempts; JSON payload cap 1 MiB; secrets never queued in logs.
- Meetings: consent required before upload; default retention 30 days; configured `retentionDays` 1–365 honored; transcript delete purges media/transcript/derivatives; redaction before model.
- Browser snapshots: stable `data-agent-ref` refs; diff capped 600; stale ref rejected; remote contract identical to local.
- Checkout: non-secret fill only; user-visible total/origin; biometric approve; denied/expired/blocks; manual receipt provenance; no card storage/auto-submit.

## 9. Error Handling

- Sandbox unavailable / mount violation / network attempt outside proxy → job fails with typed `host_sandbox_unavailable` or `host_sandbox_violation`, no unsandboxed fallback; audit metadata only.
- Policy gate unavailable/invalid DB state → deny; approval mismatch/expired → `approval_denied`/`approval_required`; never continue.
- Sync idempotency conflict (same key, different payload) → `409 idempotency_conflict`; replay same payload → prior result.
- Command ack network failure → keep persisted result, retry ack next poll, do not increment `executed` twice; crashed claim → mark `uncertain`, ack `failed` with code.
- Profile key missing → `browser_profile_key_unavailable`, do not fall back to generic key; profile export failure on shutdown logs error and preserves encrypted backup path.
- Offline library: 401 pause queue until auth restored; 4xx terminal failed with server code; 408/429/5xx/network retry with existing backoff; oversize/quota rejected at enqueue with explicit code.
- Remote stream invalid ready/session/frame → close with mapped code, release grant, show retry; never render frames from wrong session.
- Missing real environment in Task 16 → explicit blocker in verification doc, plan not marked complete.

## 10. Security

- `bwrap` sandbox with user/PID/mount/net namespaces, read-only runtime, minimal `/data` binds, no DB, no host home/socket; host runs as non-root where image allows; seccomp not assumed. Browser worker gets a per-session temp profile only.
- SSRF: `pinnedFetch` resolves DNS once via injected resolver, rejects non-public IPs (IPv4/IPv6, link-local, loopback, RFC1918, metadata, multicast, unspecified), pins connection IP, preserves SNI/Host, re-resolves/revalidates every redirect, caps redirects/responses/timeouts.
- Tokens/passwords: opaque 32-byte tokens hashed; no plaintext prefix; environment/secret files `0600`; logs redact with existing redaction helpers plus tests.
- Prompt injection: external content in mail/sentinel/room/webhook is data; policy gate tests attempt injection strings and confirm no self-approval/policy edit.
- Canary suite: inject unique canary strings through vault/checkout/TOTP/library/meeting/mail paths and scan DB rows, logs, app DB, prompts, cards, events and backup archives; fail on any match.

## 11. Performance

- Streaming multipart parser processes bounded chunks (64 KiB) without buffering whole upload; enforces limits before writing beyond cap; temp files cleaned in `finally`.
- Sync batch bounds remain; dedupe unique index lookup per change; no full-table scans.
- Retention/backup process files in batches/streams; archive all required dirs in one pass; test 10k chunks search target remains p95 <1.5s as recorded benchmark, not CI wall.
- Browser stream frame caps 256 KiB/1920×1080/2 fps; snapshot/diff capped 600 refs; library queue one upload per worker run; WorkManager constraints avoid tight loops.
- Policy evaluation is per-call in-memory parse with cached parsed policy keyed by raw JSON (invalidate on set); no DB roundtrip per app tool.

## 12. Observability

- Add structured audit events for policy decisions, approvals, sandbox denials, sync replays, command uncertain, vault fill grant, profile key failure, queue transitions, and remote stream close reason; never include secrets/body content.
- `/v1/status` and `/health` report `sandbox: "available"|"unavailable"`, `browserProfileKey: "configured"|"missing"`, `fcm: "configured"|"disabled"` booleans only; no paths/keys.
- `/metrics` counters: `host_sandbox_failures_total`, `sync_replays_total`, `command_uncertain_total`, `library_queue_failed_total`, `browser_stream_profile_export_failures_total`.
- Verification doc must record exact commands/results per task; no log claim without output.

## 13. Migrations

- **Server migration 015 (`015_idempotency_and_token_cleanup.sql`):**
  - `sync_changes` add `dedupe_key TEXT`, backfill deterministic key, create unique index `(user_id, entity, dedupe_key)` where not null; `sync_push_idempotency(user_id, idempotency_key, payload_hash, response_json, created_at)` unique `(user_id, idempotency_key)`.
  - `mcp_tokens`: set `token_prefix = NULL` for existing rows; application stops writing/returning it (column kept to avoid destructive SQLite rewrite; optionally check constraint not needed).
  - `meeting_media`/meeting tables no global purge migration; per-meeting retention already stored.
- **App Room:** no new Room schema required if library queue stays JSON outbox; if v2 outbox migration needs no Room. `CheckoutContacts` uses encrypted SettingsStore extras.
- **Rollback:** forward-only additive migration; backup before migration; no destructive schema drop. If migration fails, restore encrypted backup and stop. `bun test` applies from empty and from fixtures up to 014.

## 14. Implementation Steps

### Task 1 — Contract fixture parity and the missing schema depth

**Files:** `contracts/fixtures/activity_report.json`, `contracts/fixtures/obligation.json`, `contracts/fixtures/tool_browser_read_result.json`, `contracts/fixtures/browser_snapshot_contract.json` (create), `contracts/README.md`, `app/src/test/java/com/past9/phoneaos/contracts/ContractFixturesTest.kt`, new `FeatureContractFixturesTest.kt`, `server-personal/test/fixtures.test.ts`, `server-personal/test/contracts.test.ts`, `server-personal/src/policy/activity.ts`.

**Interfaces:**
- Consumes: existing fixture loader `ContractFixtures` and Bun `loadFixtures`.
- Produces: every fixture has `version:1`; `assertFixtureShape(name, value)` covers all 28 fixtures; `/v1/activity` includes `version`, `outputs`, `weekly`, `summary`.

- [x] **Step 1.1 — Shape assertions for all fixtures**
  - **What:** add explicit shape/type assertions for all 28 fixtures in Kotlin and Bun; add feature fixture tests that load `mail_thread`, `library_item`, `watch_evidence`, `receipt`, `obligation`, `meeting_summary`, `room_summary`, `oauth_callback` through the real parser/decoder.
  - **Where:** `ContractFixturesTest.kt`, `FeatureContractFixturesTest.kt`, `fixtures.test.ts`, `contracts.test.ts`.
  - **How:** table-drive `(fixtureName, requiredKeys, typeChecks)`; Kotlin test asserts every fixture’s exact top-level shape, not only `version`; feature tests construct `HandoffClient`/`ServerClient` decoders or JSON mappers and assert typed fields from each fixture.
  - **Why:** T0.1 requires both stacks to load and assert shape/semantics, not only version.
  - **Dependencies/Impacts:** fixtures must match runtime outputs; do not edit old fixtures without checking both loaders.
  - **Validation:** `cd server-personal && bun test test/fixtures.test.ts test/contracts.test.ts`; `./gradlew :app:testDebugUnitTest --tests "*ContractFixturesTest" --tests "*FeatureContractFixturesTest"`.

- [x] **Step 1.2 — Versioned activity and obligation contract**
  - **What:** add `version:1`, `outputs`, `weekly`, `summary` to `/v1/activity` and align `activity_report.json`; make `obligation.json` used by server guardian/route tests.
  - **Where:** `server-personal/src/policy/activity.ts`, `server-personal/src/routes/activity.ts`, `contracts/fixtures/activity_report.json`, `contracts/fixtures/obligation.json`.
  - **How:** build response in `routes/activity.ts` from existing `weeklySummary`/activity collectors; add `version:1`; add obligation fixture assertions in `contracts.test.ts`.
  - **Why:** audit found T0.1 shallow and `/v1/activity` shape lacking fixture keys.
  - **Dependencies/Impacts:** Task 5 app activity consumer reads the same shape.
  - **Validation:** `cd server-personal && bun test`; Kotlin fixture test passes.

### Task 2 — Browser DOM behavior and missing A1/A2/A5 tests

**Files:** `app/src/main/java/com/past9/phoneaos/browser/{BrowserEngine,BrowserFill,BrowserScript,BrowserDialog,BrowserSnapshot,Consent}.kt`, `tools/{BrowserTools,MemoryTools,AgentTools,SkillTools}.kt`, `agent/{MemoryRules,RoutinePredicate,SkillReview}.kt`, `triggers/{Routines,WorkflowRunner}.kt`, `screen/TeachMe.kt`, tests under `app/src/test/java/com/past9/phoneaos/` and new `app/src/androidTest/java/com/past9/phoneaos/BrowserDomConformanceDeviceTest.kt`.

**Interfaces:**
- Produces: `BrowserDomPort { suspend fun eval(js: String): String; suspend fun url(): String }` implemented by `BrowserEngine` and a fake for JVM tests; `BrowserPageBridge`/tool calls use it.
- Produces: `Routines.runBackground(..., origin: RoutineOrigin = RoutineOrigin.USER)` with `enum class RoutineOrigin { USER, AGENT, SCHEDULE, WORKFLOW }`; `Routines` derives `selfCaused = origin == AGENT || origin == WORKFLOW`.
- Produces: `SkillMeta` JSON embedded by `SkillStore.save` (`<!-- openbot-skill:{"version":1,"steps":[...],"expectations":[...]} -->`) and read by `TeachMe.replayCheck`/`fragileSteps`.

- [x] **Step 2.1 — JVM orchestration tests and JS seam**
  - **What:** add failing JVM tests for fill/select/check/hover/drag validation and execution, stable refs/diff, dialog queue/30s timeout/nav clear, consent per-CMP fixtures/accept-only/max-wait, script execution/stop-on-error/runtime secret/navigate reset, memory revision conflict/error budget/essential prompt/user edit, silent manual/RoutineWorker, quiet exclusion in preview/sound/notification paths, routine predicate fail-open and self-caused suppression.
  - **Where:** `BrowserEngineTest`, `BrowserInteractionsTest`, `BrowserSnapshotTest`, `BrowserHardeningTest`, `MemoryRulesTest`, `MemoryStagingTest`, `RoutinesSilentTest`, `RoutinePredicateWatcherTest`, `RoutineWorkerTest` (new), `NewBelowTest`/notification preview tests.
  - **How:** inject `BrowserDomPort` fake returning scripted DOM responses; use fake clock for 30s timeout and quiet-hours; use `TestWorkerBuilder`/Robolectric for `RoutineWorker` manual vs automatic and `lastResult`; assert JS script contains stable-ref/change/input events and result parsing for refused/uncertain/stale; assert quiet runs omit preview, sound and unread count while retaining full history/lastResult.
  - **Why:** current tests cover validators only, and audit found missing acceptance checks.
  - **Dependencies/Impacts:** fake port must be removed from production wiring; real engine adapter is the only production implementation.
  - **Validation:** scoped Gradle tests fail before implementation and pass after.

- [x] **Step 2.2 — Implement/fix DOM semantics and routine/skill producers**
  - **What:** implement any missing DOM behavior surfaced by tests, add `BrowserDomPort`, fix `selfCaused` producer/`RoutineOrigin`, add self-caused tests, and persist/replay skill steps metadata.
  - **Where:** `BrowserEngine.kt`, `BrowserTools.kt`, `triggers/Routines.kt`, `tools/AgentTools.kt`, `triggers/WorkflowRunner.kt`, `tools/SkillTools.kt` (`SkillStore`), `screen/TeachMe.kt`.
  - **How:** `routine_run` and workflow-spawned routines pass `origin=AGENT`/`WORKFLOW`; `RoutineWorker` reads `origin` input; self-caused runs within 1h or >3 runs/10min skip with audit and no wake; persist `SkillDraft.steps`/`expectations` in metadata and have `replayCheck` require metadata, marking fragile when expectations fail/unknown.
  - **Why:** closes dead `selfCaused` guard and dead teach-me replay.
  - **Dependencies/Impacts:** A1.1/A2.7/A5.1 consumers; existing skill markdown remains readable.
  - **Validation:** scoped Gradle tests include `RoutinePredicateWatcherTest`, `TeachMeTest`, `SkillReviewTest`, `MemoryRulesTest`; `PromptCoverageTest` unaffected unless tools change.

- [x] **Step 2.3 — Real WebView conformance device test**
  - **What:** add instrumented test loading fixture HTML into a real WebView and exercising fill/select/check/hover/drag, stable refs/stale_ref, dialog queue/timeout/navigation, CMP consent, script execution/error/secret, and snapshot budget/diff.
  - **Where:** `app/src/androidTest/java/com/past9/phoneaos/BrowserDomConformanceDeviceTest.kt` (new), `app/build.gradle.kts` if test deps needed (existing AndroidJUnit4).
  - **How:** reuse `CrossOriginIsolationDeviceTest` pattern; serve local `loadDataWithBaseURL` pages; drive `BrowserEngine` through `BrowserService`/test activity; assert DOM values/events, result JSON, no secret in snapshot/result.
  - **Why:** JVM fakes cannot prove real Chromium/WebView JS behavior.
  - **Dependencies/Impacts:** requires connected device/emulator; Task 16 records real run.
  - **Validation:** `./gradlew :app:connectedDebugAndroidTest --tests "*BrowserDomConformanceDeviceTest"` passes on device.

### Task 3 — Host sandbox and data-volume isolation

**Files:** `server-personal/src/host/sandbox.ts` (create), `server-personal/src/host/workers/script.ts`, `server-personal/src/host/workers/browser.ts`, `server-personal/src/host/main.ts`, `server-personal/src/host/runner.ts`, `server-personal/Dockerfile`, `server-personal/docker-compose.yml`, `server-personal/.env.example`, `server-personal/README.md`, new `server-personal/test/{hostSandbox,composeIsolation}.test.ts`, existing `hostIsolation.test.ts` if present; delete/replace old `agent-data` host mount.

**Interfaces:**
- Produces: `runSandboxedJob(job: HostJobRequest, opts: { dataDir: string; filesDir: string; proxySocket?: string }): Promise<HostJobResult>`; typed errors `host_sandbox_unavailable`, `host_sandbox_violation`.
- Produces: compose services with `agent-host` mounting `agent-host-data:/data` and `agent-files:/data/files`; no `data.db` under host `/data`; `bubblewrap` installed in image.

- [x] **Step 3.1 — Failing sandbox/isolation tests**
  - **What:** tests assert compose host has no `agent-data:/data`, no published port; Dockerfile installs `bubblewrap`; sandbox command contains mount namespace/ro binds/no DB bind; a script attempting `/data/data.db`, `/data/files/<other-user>` or direct network is denied; missing `bwrap` returns `host_sandbox_unavailable`.
  - **Where:** `hostSandbox.test.ts`, `composeIsolation.test.ts`.
  - **How:** inject `spawnImpl`/tool discovery; fake `bwrap` spawn captures argv/env; test parser rejects escapes and symlink paths.
  - **Why:** High-severity B-F2.2 gap: host currently reads all tenants' DB/files and can bypass fetch allowlist.
  - **Dependencies/Impacts:** compose mount change affects file paths used by host workers; coordinate with Task 4.
  - **Validation:** `cd server-personal && bun test test/hostSandbox.test.ts test/composeIsolation.test.ts` fails then passes.

- [x] **Step 3.2 — Implement sandbox, network proxy and volume split**
  - **What:** implement `runSandboxedJob`, `SandboxPolicy`, host proxy for allowlisted network (local HTTP proxy with CONNECT/host allowlist), change host job routes and workers to accept `HostJobRequest` and only workspace/files paths; update Docker/compose/README.
  - **Where:** files above plus `server-personal/src/jobs/internalClient.ts`, `server-personal/src/routes/internal*`, `server-personal/src/host/workers/{ocr,transcribe,browser}.ts` as needed.
  - **How:** bwrap args: `--unshare-all --die-with-parent --new-session --ro-bind /usr /usr --ro-bind /bin /bin --ro-bind /lib /lib` plus existing `/lib64`/`/etc/ssl` only when present, `--ro-bind <app> /app --ro-bind <bun-binary-dir> <bun-binary-dir> --tmpfs /tmp --bind <workspace> /workspace --ro-bind <jobFiles> /data/files/<jobId> --chdir /workspace`; env only `PATH`, `LANG`, `SANDBOX_HTTP_PROXY`; no `/data/data.db`; proxy denies unlisted host; if `bwrap` missing fail closed. Keep legacy non-sandbox code removed or unreachable.
  - **Why:** establishes the boundary before moving more workers into host.
  - **Dependencies/Impacts:** Task 4 moves uploads/workers; Task 8 switches outbound HTTP to pinned proxy/allowlist.
  - **Validation:** `bun test test/hostSandbox.test.ts test/composeIsolation.test.ts test/host.test.ts`.

### Task 4 — Streaming multipart uploads and full host worker boundary

**Files:** new `server-personal/src/files/multipart.ts`, modify `server-personal/src/files/routes.ts`, `server-personal/src/routes/library.ts`, `server-personal/src/routes/meetings.ts`, `server-personal/src/files/store.ts`, `server-personal/src/library/items.ts`, `server-personal/src/library/ingest.ts`, `server-personal/src/meetings/{notes,transcribe}.ts`, `server-personal/src/jobs/{dispatcher,internalClient}.ts`, host workers `ocr.ts`/`transcribe.ts`, tests `multipart.test.ts`, update `libraryIngest.test.ts`, `meetings.test.ts`, `hostOcrTranscribe.test.ts`.

**Interfaces:**
- Produces: `parseMultipartStream(req: Request, limits: {maxBytes: number; maxFileBytes: number; maxParts: number}, onPart: (part: MultipartPart) => Promise<...>): Promise<MultipartResult>`; writes directly to temp file for file parts.
- Produces: host internal job kinds `library.ocr`, `library.transcribe`, `meeting.transcribe`, `monitor.run`, `pageMonitor.run`; agent-server no longer invokes binaries/remote hosts locally.

- [x] **Step 4.1 — Streaming parser tests and implementation**
  - **What:** test chunked upload with boundary split across chunks, >500MB rejection before memory blowup (simulated small limit), meeting 2GB limit config, temp cleanup on abort, sensitive encryption streaming, quota precondition before encryption.
  - **Where:** `server-personal/test/multipart.test.ts` (new), route tests.
  - **How:** parser reads `req.body` async iterable, maintains bounded buffer, parses headers/boundaries, enforces per-part/total caps, writes temp and renames; `files/store.ts` and `library/items.ts` encrypt stream to temp (AES-GCM stream chunks) then atomically store; remove `arrayBuffer()/formData()` paths in files/library/meetings routes.
  - **Why:** B-F6.1 and B-F8.3 encrypted payload oversize/quota issues.
  - **Dependencies/Impacts:** route response shapes unchanged for clients; meeting cap updated to 2GB per source plan.
  - **Validation:** `bun test test/multipart.test.ts test/libraryIngest.test.ts test/meetings.test.ts`.

- [x] **Step 4.2 — Move remaining workers to host and test boundary**
  - **What:** route library OCR/transcribe/index-embedding jobs, meeting transcription and monitors/page monitors through internal host jobs; remove local execution paths; add tests asserting agent-server never spawns OCR/Whisper/ffmpeg or local index workers and host receives job with sandbox envelope.
  - **Where:** `library/ingest.ts`, `meetings/transcribe.ts`, `meetings/notes.ts`, `jobs/dispatcher.ts`, `jobs/internalClient.ts`, `host/workers/{ocr,transcribe}.ts`, `routes/monitors.ts`/scheduler.
  - **How:** replace `LocalWhisperAdapter`/OCR/index calls with `hostClient.runJob({kind, files, network:{mode:"none"}})`; parse typed result; keep API adapters in agent-server; test injected fake host client.
  - **Why:** closes host boundary gaps B-F8.3/B-F10.4.
  - **Dependencies/Impacts:** Task 3 sandbox and file mounts; Task 7 retention.
  - **Validation:** `bun test test/libraryIngest.test.ts test/meetings.test.ts test/host.test.ts test/libraryPolicy.test.ts`.

### Task 5 — Policy, approvals, vault/rooms gates and activity coherence

**Files:** `app/src/main/java/com/past9/phoneaos/policy/{PolicyEnforcement,PolicyModel}.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/{AutonomyScreen,ActivityScreen}.kt`, `app/src/main/java/com/past9/phoneaos/server/ServerClient.kt`, `app/src/main/java/com/past9/phoneaos/tools/PolicyTools.kt`, `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/CheckoutApprovalCard.kt`; server `src/policy/evaluate.ts` (create), `src/routes/{rooms,vault,approvals,observability,activity,mail}.ts`, `src/rooms/runner.ts`, `src/vault/grants.ts`, `src/routes/auth.ts`; tests `PolicyEnforcementTest`, `PolicyToolsServerApprovalTest`, `ActivityServerTest`, `rooms.test.ts`, `vaultGrants.test.ts`, `mailIngest.test.ts`.

**Interfaces:**
- Produces app `PolicyEnforcer.check` uses default restrictive mode; `isReadOnlyTool(tool)`; `ApprovalListTool(approvals, serverLink?)`, `ApprovalRespondTool(approvals, serverLink?)`; `ActivityReportTool(store, serverLink?)` returning merged local+server activity.
- Produces server `evaluatePolicy(db, input)` and route hooks for rooms/vault; `PATCH /v1/rooms/:id/agents/:agentId` per-agent budget/model enforcement.

- [x] **Step 5.1 — Restrictive default policy and app server approvals/activity**
  - **What:** tests for fresh-install empty policy: read-only tool allowed, side-effect tool asks/denies; server approval list/respond merging, expired/denied not executed; Activity displays server external requests/approvals; kill switch agent scope.
  - **Where:** app policy/tools tests and `ActivityScreen`/`AutonomyScreen` tests.
  - **How:** implement `isReadOnlyTool` allowlist (`web_search`, `browser_snapshot`, `browser_read`, `memory_search`, read-only server GETs); empty rules call `askForApproval` for everything else; server tools fetch `/v1/approvals?status=pending` and POST respond; Activity merge `/v1/activity` into local list with source labels.
  - **Why:** fixes default allow bypass and missing server approval/activity integration.
  - **Dependencies/Impacts:** default behavior change may require updating existing policy tests/allowlisted read-only tools; settings guide note update in Task 15.
  - **Validation:** `./gradlew :app:testDebugUnitTest --tests "*PolicyEnforcementTest" --tests "*PolicyToolsServerApprovalTest" --tests "*ActivityServerTest"`.

- [x] **Step 5.2 — Server policy gate for rooms and vault**
  - **What:** tests: room run with explicit deny/ask/approved; per-agent budget/model applied; vault fill deny/ask/approved/expired/used and hash binding, client boolean cannot override; approval cancel-on-timeout has no side effect for both deny and approve defaults; mail attachment ingestion into library passes through the policy gate.
  - **Where:** server tests `roomsPolicyGate.test.ts` (new), `vaultFlowPolicy.test.ts` (new), `approvals.test.ts`, `rooms.test.ts`, `vaultGrants.test.ts`, `mailIngest.test.ts`.
  - **How:** `runRoomTurn` receives `policy` dependency; calls `evaluatePolicy` for `room.turn` with payload/room/agent; production provider selects per-agent model and checks `budget_cents`; vault route calls `evaluatePolicy` for `vault.fill`, requires `policyApprovalId` for ask, hashes grant fields and validates approval token/state, ignores `biometric` for policy (still stores phone attestation); inbound mail attachment→library uses `evaluatePolicy` for `library.save` and refuses on deny; approval timeout cancel tested with approve-default; audit metadata.
  - **Why:** closes B-F7.4, B-F11.2, B-F12.1, B-F7.2 timeout test gap and B-F8.1 inline ingestion gate.
  - **Dependencies/Impacts:** Task 13 app `room_agent_add` approval and vault tools; `ServerClient` must send approval id; Task 12 attachment flow.
  - **Validation:** `cd server-personal && bun test test/roomsPolicyGate.test.ts test/vaultFlowPolicy.test.ts test/approvals.test.ts test/rooms.test.ts test/mailIngest.test.ts`.

### Task 6 — At-most-once sync, commands, auto routines and webhook delivery

**Files:** `server-personal/src/db/migrations/015_idempotency_and_token_cleanup.sql` (create), `server-personal/src/sync/push.ts`, `server-personal/src/routes/sync.ts`, `server-personal/src/routes/commands.ts`, `server-personal/src/jobs/dispatcher.ts`, `server-personal/src/webhooks/retry.ts`, `server-personal/src/scheduler/scheduler.ts`; app `server/CommandPoller.kt`, `server/ServerClient.kt`, `triggers/Routines.kt`, `automation/WebhookStore.kt`, `agent/AgentRuntime.kt`; tests `syncIdempotency.test.ts`, `CommandPollerTest.kt`, `RoutinesLocationTest.kt`, `webhookOutbound.test.ts`.

**Interfaces:**
- Produces server `pushChanges(db,userId,changes,idempotencyKey)` replay result; `ackCommand` returns stored state on duplicate; outbound webhook dispatcher enqueues production deliveries with retry.
- Produces app `CommandLedger` JSON (`command_ledger`) with `claimed/done/failed/uncertain`; `CommandPoller` persists claim/result before ack; `Routines.runNow/runBackground` rejects duplicate `executionKey`.

- [x] **Step 6.1 — Idempotency tests and migration**
  - **What:** tests for same Idempotency-Key replay no new seq/rows, conflict on different payload, duplicate change collapse; command ack replay returns prior result; app ack failure retries only ack; crashed claimed command becomes uncertain; command_result consumption once; linked phone skips `location=="auto"`, unlinked runs; production event triggers outbound webhook retry.
  - **Where:** tests above and `migration 015` application test.
  - **How:** use temp DB, fake clock, fake HTTP; assert unique index/behavior; spy execution counter in CommandPoller; event emission through production dispatcher not test helper; assert a stored `command_result` is consumed once and not duplicated on retry.
  - **Why:** closes duplicate side effects and dead outbound retry.
  - **Dependencies/Impacts:** Task 1 contract/version; Task 7 backup includes new table.
  - **Validation:** `cd server-personal && bun test test/syncIdempotency.test.ts`; scoped Gradle tests.

- [x] **Step 6.2 — Implement idempotency, ledger, auto ownership, webhook queue**
  - **What:** implement migration/backfill/indexes, dedupe in `pushChanges`, ack idempotency, app ledger/ack retry/uncertain, auto skip when linked, routine `executionKey`, dispatcher outbound webhook jobs with backoff/retry.
  - **Where:** files above plus `server-personal/src/scheduler/scheduler.ts` auto check.
  - **How:** `dedupeKey` fallback hash; transaction insert-or-replay; ack lookup by `(command_id, device_id)` returns stored status before policy/expiry; CommandPoller before execute writes `claimed`; after execute writes result then ack, on ack fail leaves result; on startup `claimed` without result becomes `uncertain`; Routines linked skip `auto`; outbound dispatcher calls `deliverOutboundWebhook`/`deliverWebhookWithRetry` from `webhooks/retry.ts` via `pinnedFetch` with persisted retry state.
  - **Why:** durable exactly-once/at-most-once semantics and production delivery.
  - **Dependencies/Impacts:** Task 8 pinnedFetch; existing tests may assume old replay semantics.
  - **Validation:** full server tests and scoped Gradle tests listed.

### Task 7 — Backup coverage, retention configurability, MCP hashing, profile key, SSRF pinning

**Files:** `server-personal/src/observability/backup.ts`, `server-personal/src/observability/retention.ts`, `server-personal/src/mcp/tokens.ts`, `server-personal/src/db/migrations/015_idempotency_and_token_cleanup.sql`, `server-personal/src/browser/profiles.ts`, `server-personal/src/shared/config.ts`, `server-personal/src/security/crypto.ts`, new `server-personal/src/net/pinnedFetch.ts`, callers in `src/security/ssrf.ts`, `sentinels/collect.ts`, `webhooks/retry.ts`, `mail/`, `browser/`, `host/workers/script.ts`; tests `backupRestore.test.ts`, `retentionCleanup.test.ts`, `mcpTokens.test.ts`, `profileKey.test.ts`, `pinnedFetch.test.ts`.

**Interfaces:**
- Produces `backupAll(dataDir, outDir, encryptionKey)` archiving `files`, `watch`, `rooms`, `workspaces`, `monitors`, `browser-profiles`; `restoreBackup` encrypts/decrypts and restores all; `migrateBrowserProfileKey` optional operational command.
- Produces `pinnedFetch(url, init, {resolver, clock, maxBytes, maxRedirects})`; all SSRF-sensitive callers use it.
- Produces `profiles.ts` key from `config.browserProfileKeyFile` only; `mcp/tokens.ts` hash-only.

- [x] **Step 7.1 — Failing tests for backup/retention/token/key/SSRF**
  - **What:** tests: backup roundtrip restores all dirs; encrypted restore canary test; pre-migration backup encrypted; meeting retention >30 preserved, default 30 purges; delete/forget purges; MCP token DB/API has no plaintext prefix; missing profile key fails closed; PAN/CVV schema assertion across all migrations; model daily-limit accounting follows the plan's token-usage rule; DNS rebinding/private IPv6/redirect-to-private/metadata tests fail before implementation.
  - **Where:** tests above; extend `m6Contracts`/`retentionCleanup`/`backupReliability`.
  - **How:** temp dirs and fake resolver returning public then private IP; assert no network call to second IP; backup archive decrypt/restore and scan canary; query DB columns for token prefix null; PRAGMA table_info over all vault/migration tables for forbidden PAN/CVV columns; fake model usage counts tokens not calls.
  - **Why:** closes B-F2.4/B-F9.1/B-F9.4/B-F10.4/B-F4.2.
  - **Dependencies/Impacts:** Task 6 migration 015; Task 3/4 host dirs.
  - **Validation:** each test fails on current code.

- [x] **Step 7.2 — Implement backup, retention, token, key, pinnedFetch**
  - **What:** implement all changes and switch callers; add compose ops backup service/README command; remove meeting tables from `RETENTION_RULES` and call per-meeting retention; encrypt pre-migration `.bak` or delete after verified migration; strip MCP prefix; profile key strict; fix model daily-limit token accounting; `pinnedFetch` via `node:http/https` with custom pinned lookup + redirect validation.
  - **Where:** files above; `docker-compose.yml` add `backup` service under `ops` profile mounting `agent-data`/`agent-files`; README backup runbook.
  - **How:** backup tar/stream; retention per-meeting query `retention_days`; token creation stores hash only; `profiles.ts` reads `config.browserProfileKeyFile` and throws typed error when missing; `pinnedFetch` resolves via injected resolver (default `node:dns/promises`), rejects non-public IPs, pins IP in socket lookup, revalidates Location hosts, caps size/time.
  - **Why:** security/data-integrity closure.
  - **Dependencies/Impacts:** all outbound callers; tests may mock `fetch` directly—update to mock resolver/transport.
  - **Validation:** `bun test test/backupRestore.test.ts test/retentionCleanup.test.ts test/mcpTokens.test.ts test/profileKey.test.ts test/pinnedFetch.test.ts test/webhookSecurityGaps.test.ts`.

### Task 8 — Sentinels, meeting brief/calendar automation, remote profile shutdown, MCP prefix/token runtime proof

**Files:** `server-personal/src/sentinels/collect.ts`, `server-personal/src/sentinels/{topics,runner}.ts`, `server-personal/src/guardian/extract.ts`, `server-personal/src/meetings/{brief,notes}.ts`, `server-personal/src/routes/meetings.ts`, `server-personal/src/host/stream.ts`, `server-personal/src/browser/streamBridge.ts`, `server-personal/src/server/main.ts`, `app/src/main/java/com/past9/phoneaos/server/{RemoteBrowserStream,MeetingCalendarHook}.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/RemoteBrowserScreen.kt`; tests `sentinelBrowser.test.ts`, `meetingBrief.test.ts`, `guardianExtract.test.ts`, `browserStreamBridge.test.ts`, `hostStream.test.ts`, `RemoteBrowserStreamTest.kt`, `RemoteBrowserScreenTest.kt`.

**Interfaces:**
- Produces sentinel collector source `browser` via host read-only snapshot job with citations; `meetingBrief.prepare` reads calendar events and auto-enqueues on event create/update within 7d; guardian extraction uses injected model client with low-confidence confirmation path.
- Produces stream close path exporting profile before close/idle/shutdown; `RemoteBrowserStream` rejects invalid `ready`; UI `canInput` requires `Live && !Live.readOnly && grant != null`.

- [x] **Step 8.1 — Browser collection, meeting brief, guardian extraction and stream profile tests**
  - **What:** tests for sentinel HTTP+browser collection/no model on noise/diff citation, brief including calendar/tasks/people/threads/docs and automatic enqueue on event create/update, guardian LLM extraction/low-confidence confirmation idempotency, profile saved on server stop/host idle/graceful close, invalid ready session/readOnly rejected, UI readOnly blocks input.
  - **Where:** tests above.
  - **How:** fake host job returns snapshot; fake clock; fake model client returns extraction; inspect profile file after close; MockWebServer/WSS frames.
  - **Why:** B-F10.1/B-F10.3/B-F8.5 and conformance Task 2/5 gaps.
  - **Dependencies/Impacts:** Task 4/7; Task 9 remote contract.
  - **Validation:** tests fail before implementation.

- [x] **Step 8.2 — Implement collection, brief, guardian extraction, profile export and ready validation**
  - **What:** implement browser collector job, calendar-aware briefs/event enqueue, guardian extraction model hook with low-confidence confirmation idempotency, export profile in `closeAll`/stop/idle with error handling, validate ready fields.
  - **Where:** listed server/app files.
  - **How:** sentinel source switch HTTP→`pinnedFetch` text, browser→host snapshot job; brief query calendar snapshot and cache citations; on meeting route create/update call `prepareBrief` idempotently by event id; guardian extraction accepts injected model client and never silently posts low-confidence items; `host/stream.ts` idle close calls `streamBridge.exportProfile` before discard and stop calls `exportProfile: true`; `RemoteBrowserStream` checks `sessionId == current` and `readOnly is Boolean`; UI masks pointer/text when readOnly.
  - **Why:** closes A6.6/A6.7 server extraction, A7.1 server/stream correctness.
  - **Dependencies/Impacts:** profile key Task 7; Task 9 remote contract; Task 12 app guardian cards.
  - **Validation:** listed tests plus `browserTakeover.test.ts`.

### Task 9 — Remote browser full contract and persistence

**Files:** `server-personal/src/browser/snapshot.ts` (create), `server-personal/src/browser/stream.ts`, `server-personal/src/routes/browser.ts`, `server-personal/src/host/workers/browser.ts`, `contracts/fixtures/browser_snapshot_contract.json`, app `server/RemoteBrowserBackend.kt`, `server/RemoteBrowserStream.kt`, `ui/screens/RemoteBrowserScreen.kt`, `server/RemoteBrowserSessions` usage; tests `browserSnapshotContract.test.ts`, `RemoteBrowserContractTest.kt`, `RemoteBrowserScreenTest.kt`.

**Interfaces:**
- Produces server snapshot/dialog/diff/fill/script session actions matching `BrowserSnapshot` JSON contract; app `RemoteBrowserBackend.snapshot(mode)` returns real refs/diff/staleRefs and `dialog()` supports accept/dismiss/prompt; remote capture returns native page URL and capture timestamp as the local path does.
- Produces server session list restore in `RemoteBrowserScreen` after process restart; no stale in-memory-only assumption.

- [x] **Step 9.1 — Shared vectors and failing parity tests**
  - **What:** add `browser_snapshot_contract.json` with refs/diff/stale/dialog cases; Kotlin/Bun test same vectors; tests fail on current remote empty refs/dialog unsupported.
  - **Where:** contract fixture and tests.
  - **How:** define canonical JSON input for snapshot HTML/refs + expected diff/refs/dialog; both local and remote mappers decode to same normalized object; limits 600/16KiB.
  - **Why:** A7.1 same snapshot/script/diff/fill contract.
  - **Dependencies/Impacts:** Task 1 contract loader.
  - **Validation:** contract tests fail then pass.

- [x] **Step 9.2 — Implement remote snapshot/dialog/session restore**
  - **What:** server snapshot/diff JS and dialog state for sessions; app map response to `BrowserSnapshot`/`BrowserDialogResult`; remote capture returns `nativeUrl`/`capturedAt`; on screen open load server session list; persist last selected session id in settings (no grant persisted); tests.
  - **Where:** server browser/session/worker and app backend/screen; `server/RemoteBrowserBackend.kt` capture job.
  - **How:** port local `SNAPSHOT_JS`/dialog logic to TS sharing vector expectations; session holds dialog queue and timeout; remote backend `dialog(action, ...)` sends job action and returns accepted/promptText; capture job includes native URL/timestamp in result; screen lists sessions via backend and reconnects read-only.
  - **Why:** completes A7.1 and restart acceptance.
  - **Dependencies/Impacts:** Task 8 stream; Task 13 UI tests/Roborazzi.
  - **Validation:** `bun test test/browserSnapshotContract.test.ts`; scoped Gradle tests.

### Task 10 — Server link invite/cache, optional FCM build and command/push lifecycle

**Files:** `app/src/main/java/com/past9/phoneaos/server/{ServerLink,ServerClient,ServerCache,PushRegistration,PushWake,FirebaseConfig}.kt`, `app/src/main/java/com/past9/phoneaos/handoff/{Handoff,Handoffs,HandoffSheet}.kt`, `ui/screens/ServerSettingsScreen.kt`, `app/src/main/java/com/past9/phoneaos/server/PushProvider.kt` (new), `app/build.gradle.kts`, new `app/src/firebase/` source set (move Firebase classes + manifest service there); server `routes/auth.ts` and `auth/invites.ts` (existing `POST /v1/auth/invite` endpoint); tests `ServerLinkInviteTest.kt`, `ServerCacheTest.kt`, `FcmOptionalBuildTest.kt`, `PushWakeHandlerTest.kt`, `CommandPollerTest.kt`; docs server `README.md`/`.env.example`.

**Interfaces:**
- Produces `ServerLink.createInvite(): Result<String>`, `ServerLink.register(baseUrl, invite, deviceName)`; `ServerLink.signOut(context)` clears push token, cache, local grants; `ServerCache.get/put/invalidate` keyed TTL with disk persistence.
- Produces `PushProvider { register(context), clear(context), onSyncWake(context) }`; `NoopPushProvider` when `BuildConfig.FIREBASE_ENABLED=false`.

- [x] **Step 10.1 — Tests for invite/cache/optional build**
  - **What:** tests: server invite required and invite returned once/URL; sign-in form handles invite field; cache persists/reads/invalidates; no-arg sign-out clears cache and cancels fallback; revokeDevice clears local push token/cache; Gradle configuration without props excludes Firebase dependency/classes/service and still schedules fallback; with props includes provider; server rejects missing invite after first account.
  - **Where:** app tests and Gradle test/verification script.
  - **How:** MockWebServer for invite/auth; Robolectric settings; Gradle build both configurations in CI/manual (`./gradlew :app:assembleDebug` and `-Pfirebase*` with dummy BuildConfig values) and inspect manifest/classes; no real google-services file.
  - **Why:** closes A6.1/A6.2 and conformance Task 7.2 optional dependency.
  - **Dependencies/Impacts:** server auth route invite creation if missing; `ServerLink` callers compile with new PushProvider.
  - **Validation:** scoped tests + both assembleDebug builds.

- [x] **Step 10.2 — Implement invite/cache/provider build split**
  - **What:** consume the existing server `POST /v1/auth/invite` endpoint from app (`HandoffClient.signIn` gains optional `inviteToken` field and `ServerLink.createInvite()` calls the endpoint) and app UI/ServerClient; implement ServerCache consumers (status/dashboard/activity/meetings/rooms) and invalidation on writes; no-arg `ServerLink.signOut()` cancels fallback and revokeDevice clears local push state; move Firebase classes to conditional source set and wire `PushProvider`; add `FcmOptionalBuildTest`/verification doc commands.
  - **Where:** server `routes/auth.ts`/`auth/invites.ts`; app files above; build.gradle.kts sourceSets/configurations; manifest service moved.
  - **How:** BuildConfig fields `FIREBASE_ENABLED` derived from all four props; `build.gradle.kts` adds `implementation(firebaseMessaging)` and `src/firebase` only when enabled; main `PushRegistration` calls `PushProviderHolder.provider`; no compile references to Firebase in main; fallback worker always scheduled when signed in; sign-out without context calls `cancelFallback()`.
  - **Why:** usable invite onboarding, cache consumer, true optional dependency.
  - **Dependencies/Impacts:** Task 13 server connections/mcp may use server link; Task 15 docs/knowledge.
  - **Validation:** `bun test test/auth*.test.ts`; Gradle tests and both builds.

### Task 11 — Library offline queue for all content and worker scheduling

**Files:** `app/src/main/java/com/past9/phoneaos/library/{LibraryUploadModels,LibraryUploadQueue,LibraryUploadWorker}.kt`, `tools/LibraryTools.kt`, `ShareActivity.kt`, `LibraryScreen.kt`; tests `LibraryUploadQueueTest.kt`, `LibraryUploadWorkerTest.kt`, `LibraryToolsTest.kt`, `LibraryScreenTest.kt`, `ShareTest.kt`.

**Interfaces:**
- Produces queue v2 with `kind: FILE|JSON`, `body: JSONObject?`, `enqueueContent(type, payload, ...)`; v1 JSON migrated on load.
- Produces `LibrarySaveTool` enqueue path for all input modes (`file_path`, `text`, `url`, `file_id`, `raw`) then immediate `flush()`; worker `uploadJson(item)` POST `/v1/library/items` JSON with idempotency key, no `?async=1` mismatch; one due item per run.

- [x] **Step 11.1 — Queue v2/offline text-URL tests**
  - **What:** tests: offline save text/url/file_id/raw persists and worker POSTs JSON after reconnect with same idempotency key; v1→v2 migration; duplicate/oversize/quota; one item per run schedules next; 401 pause/4xx fail/5xx retry; no secret/body logs.
  - **Where:** tests above.
  - **How:** fake server/MockWebServer with assertions on method/path/body/key; WorkManager test with one enqueued item asserts one network request; secret canary absent in logs/state.
  - **Why:** closes medium Task 9 gap in conformance plan.
  - **Dependencies/Impacts:** Task 4 server accepts JSON unchanged; LibraryScreen queue states.
  - **Validation:** scoped Gradle tests.

- [x] **Step 11.2 — Implement queue v2 and worker**
  - **What:** extend models/queue atomic persistence; route all `LibrarySaveTool` modes through enqueue; worker switches on kind and plans one item.
  - **Where:** files above; `LibraryUploadModels` version 2 migration, `LibraryUploadQueue` `enqueueJson`, `LibraryUploadWorker` `uploadJson` and `scheduleNext`.
  - **How:** `LibrarySaveTool` validates content size 1MiB for JSON and file caps, creates sourceRef from content hash, always enqueue; remove direct server POST branch; worker picks oldest due, uploads, updates state; on 2xx next run scheduled.
  - **Why:** offline requirement and plan §11.
  - **Dependencies/Impacts:** `LibraryScreen` retry reads v2 kinds.
  - **Validation:** `LibraryToolsTest`, `LibraryUploadQueueTest`, `LibraryUploadWorkerTest`, `LibraryScreenTest`, `ShareTest`.

### Task 12 — App A6 surfaces: mail, sentinels, guardian, P2 flags self-knowledge

**Files:** `tools/{MailTools,SentinelGuardianTools,WebSearch,ReminderTools}.kt`, `ui/screens/{MailScreens,SentinelScreen,GuardianScreen,Home,ActivityScreen,AutonomyScreen}.kt`, `triggers/{Reminders,Wakes}.kt`, `guardian/LocalGuardian.kt`, `agent/{AppKnowledge,SettingsGuide,AgentRuntime}.kt`, `assist/LiveAssistCore.kt`, `voice/CallController.kt`, `assist/ScreenContext.kt`, tests `MailToolsTest.kt`, `SentinelGuardianToolsTest.kt`, `GuardianRemindersTest.kt`, `P2FlagsKnowledgeTest.kt`, `MailUntrustedLabelTest.kt`.

**Interfaces:**
- Produces `MailTools` identity roundtrip with `assistantDisclosure` field and UI toggle; `mail_inbox` server folder filter or drop ignored arg with documented shape; `mail_reply_draft` returns explicit reply-all recipients draft not sent; attachment->library via `library_save` after user confirmation.
- Produces `watch_topic_create` strict validation (`budgetCents > 0`, `quiet_hours` `HH:MM-HH:MM` + timezone, name/objective/schedule required), watch tools tests, guardian obligation reminders via `Reminders` scheduler and Home cards; P2 experimental toggles documented in AppKnowledge/SettingsGuide and gate tests.

- [x] **Step 12.1 — Failing tests for mail/sentinel/guardian/flags**
  - **What:** tests for identity config/assistant disclosure/verified owners/daily limit/toggle; draft→approval→send; reply-all recipients shown; third-party message untrusted injection doesn't invoke tools; attachment→library; watch_topic CRUD/evidence/pause/delete, validation rejects invalid budget/quiet hours, noise no notify; receipt/subscription/obligation CRUD/confirmation/forecast/reminders/Home cards/ack/snooze idempotency/cancel-dispute approval; flags present in AppKnowledge/SettingsGuide.
  - **Where:** tests listed.
  - **How:** MockWebServer fake server; Robolectric Compose semantics; fake clock; prompt injection fixture strings; `PromptCoverageTest` extension for experimental section.
  - **Why:** audit found zero tests and missing UI/integration for these A6 surfaces.
  - **Dependencies/Impacts:** Task 5 policy and server approvals; Task 15 translations.
  - **Validation:** scoped Gradle test batch fails then passes.

- [x] **Step 12.2 — Implement missing app tools/UI/integrations**
  - **What:** add assistant disclosure control to identity UI/tool and server payload; implement folder filter/ignore fix; attachment picker/upload flow with consent; obligation→reminder scheduling and Home “Renovações do mês”/“O que precisa de você” cards with source/price history; strict sentinel validation and offline ServerCache/synced evidence summaries; keep agent `agent_unpin` user-initiated only/document; add expected experimental toggles to knowledge/guide/catalog; tests.
  - **Where:** listed app files; server `routes/mail.ts` folder filter/serializers if needed; `GuardianScreen` price history; `SentinelScreen` cached summaries.
  - **How:** reuse existing `LocalGuardian`, `Reminders` DAO/alarms; new tool tests; `AppKnowledge` add P2 experimental section summary and `SettingsGuide` note lines; Home card uses existing NeedsYou style component; no new screen route unless required (Guardian route exists); SentinelScreen reads ServerCache/synced watch evidence when offline; `agent_unpin` rejects non-user context or remains denied to agent.
  - **Why:** closes A6.4/A6.6/A6.7 and P2 self-knowledge gap.
  - **Dependencies/Impacts:** `PromptCoverageTest`/`SettingsGuideTest` must pass; Task 15 translations/screenshots.
  - **Validation:** scoped tests + gate tests.

### Task 13 — App A7 surfaces: OAuth/MCP, meetings, rooms, vault canary and tools tests

**Files:** `tools/AdvancedServerTools.kt`, `ui/screens/{ServerConnectionsScreen,RoomsScreen,MeetingScreen,CheckoutApprovalCard,RemoteBrowserScreen}.kt`, `server/{ServerClient,RemoteBrowserBackend}.kt`, `vault/{LocalVault}`, `vaultgate/*`, `agent/AgentRuntime.kt`; tests `AdvancedServerToolsTest.kt`, `OAuthMcpToolsTest.kt`, `MeetingsToolsTest.kt`, `RoomToolsTest.kt`, `VaultCanarySinkTest.kt`, `MeetingA73Test.kt`, `A7ScreensTest.kt`, `RoomsUiTest.kt`.

**Interfaces:**
- Produces `UrlOpener.open(url)` injected into `ConnectionBeginTool`; `connection_begin` returns `{connectionId,status:"opened"}` only.
- Produces `RoomAgentAddTool` asks approval/card when `memory_scope` or `model` differs from default; `MeetingScreen` suggestion confirmation invokes `TaskAddTool`/`MemorySaveTool` equivalents through `ToolContext` policy path.
- Produces vault canary sink test scanning chat/turn/card/event/log/prompt/DB after fill/TOTP/payment, and missing tool tests for `vault_item_list`, meetings brief/get/followup, room tools, connection/MCP tools.

- [x] **Step 13.1 — Failing tests for A7 tools and canary sinks**
  - **What:** tests for connection begin opens URL and hides URL from model; revoke/list; MCP client/token tools; meeting brief/get/followup; ShareActivity `EXTRA_MEETING_ID` consent handoff; room tools incl add approval/cap-4 rejection in tool; vault_canary sink incl throwing engine message; meeting suggestion policy path; room_summary usage; SecureInputSheet biometric confirmation.
  - **Where:** tests above.
  - **How:** fake UrlOpener captures URL; fake server/MockWebServer; canary scanner scans in-memory settings/DB/log buffer/cards/results and throwing-engine error text; RoomAgentAddTool test asserts no POST before approval, card confirmation and cap-4 rejection before network; ShareActivity test asserts meeting draft opens MeetingScreen consent gate.
  - **Why:** audit found missing tests and concrete scope expansion bypass.
  - **Dependencies/Impacts:** Task 5 server approvals; Task 9 remote browser; Task 14 checkout.
  - **Validation:** tests fail before implementation.

- [x] **Step 13.2 — Implement tool/UI fixes**
  - **What:** implement UrlOpener flow/status; RoomAgentAdd approval/cap enforcement; meeting suggestion through tools/policy; SecureInputSheet biometric confirmation via existing BiometricGate; keep consent handoff for ShareActivity meeting draft; add missing tests/fixtures; ensure vault tools use server approval when policy asks, list/revoke/metadata-failure paths tested, and throwing-engine errors never echo canary/err.message; add canary redaction if test finds leak.
  - **Where:** files above.
  - **How:** `ConnectionBeginTool` calls opener, catches failure returns retryable status without URL; `RoomAgentAddTool` checks `RoomLimits.agentCount` before POST and uses `ApprovalCard`/policy ask before POST when scope/model non-default; suggestion confirm calls `ctx.tools.run("task_add"/"memory_save")` with task/memory tool context; `VaultItemListTool` test with fake server; SecureInputSheet invokes BiometricGate before saving sensitive value and never stores biometric proof; vault relay maps unknown engine error to safe `vault_fill_failed` without message passthrough.
  - **Why:** closes A7.2/A7.3/A7.4/A7.5 product gaps.
  - **Dependencies/Impacts:** AppKnowledge/settings for tools unchanged names; Task 15 docs.
  - **Validation:** scoped Gradle tests + gate tests.

### Task 14 — Checkout C4 user flow: contact settings, navigation, cards, sessions

**Files:** `checkout/{CheckoutFill,CheckoutFlow,CheckoutSessions,CheckoutReceipts,CheckoutPageCapture,CheckoutCapture}.kt`, `tools/CheckoutTools.kt`, `ui/screens/{CheckoutApprovalCard,Settings,SettingsCatalog,Chat}.kt`, `server/RemoteBrowserBackend.kt`, `agent/AgentRuntime.kt`; tests `CheckoutContactsTest.kt`, `CheckoutToolsTest.kt`, `CheckoutFlowTest.kt`, `CheckoutApprovalCardTest.kt`, `A7ScreensTest.kt`.

**Interfaces:**
- Produces `CheckoutContacts.load/save/clear(settings)` encrypted settings extras; Settings UI “Checkout contact” section (name, address lines, city, postal code, country, email, phone optional), no card fields.
- Produces `CheckoutFlow` step `CAPTURED -> APPROVED -> FILLED -> NAVIGATION -> AWAITING_MANUAL_PURCHASE -> RECEIPT`; `checkout_start` may navigate only same-origin path/captured URL or user-confirmed URL; `CheckoutReceipts` creates explicit tracking record `{source, merchant, totalMinor, currency, capturedOrigin, receiptId, libraryItemId?, guardianId?}` and chat card shows it.
- Produces sessions persisted in encrypted settings JSON (non-secret IDs/quote hashes/expiry) while matching approval still requires biometric; process-death test reloads session and quote.

- [x] **Step 14.1 — Tests for contact UI, navigation, persistence and cards**
  - **What:** tests Settings contact save/load encrypted, checkout start uses saved contact in fill script without model args, navigation step same-origin allowed/cross-origin refused, process-death session restores quote/approval state, receipt creates tracking card with source, chat approval card shows captured quote and biometric actions not read-only.
  - **Where:** tests above.
  - **How:** Robolectric Settings/Compose tests; fake BrowserEngine/CheckoutFlow clock; serialize settings/reload new instances; assert no PAN/CVV fields and contact not in logs/prompt.
  - **Why:** closes C4 user-facing gaps in report 2.
  - **Dependencies/Impacts:** Task 9 remote capture; Task 12 Home/guardian.
  - **Validation:** scoped Gradle tests fail then pass.

- [x] **Step 14.2 — Implement contacts UI/navigation/cards/sessions**
  - **What:** add Settings section & phone form; wire existing contact into CheckoutFill; add navigation stage/tools; persist session state; render quote card in Chat and tracking card from CheckoutReceipts/LocalGuardian; chat card actions trigger same biometric sheet flow as sheet.
  - **Where:** listed files; `AppKnowledge`/`SettingsGuide` checkout section update (Task 15 gates).
  - **How:** `CheckoutContacts` values stored in `SettingsStore.setExtra` encrypted store; SettingsScreen new row; `CheckoutFlow.navigate(url)` validates same origin or explicit user dialog; `CheckoutSessions` persist to settings JSON with version; `Chat.kt` passes callbacks to `CheckoutApprovalCard` invoking existing sheet; receipt builder includes source metadata.
  - **Why:** completes A7.6 acceptance and C4.
  - **Dependencies/Impacts:** Settings row requires SettingsGuide note/test; Task 15 docs/screenshots.
  - **Validation:** scoped tests + `SettingsGuideTest`/`SettingsTruthTest`.

### Task 15 — Translations, knowledge gates, Roborazzi and documentation parity

**Files:** `app/src/main/res/values*/strings_*.xml` (all locales), `scripts/translation-allowlist.txt`, `agent/{AppKnowledge,SettingsGuide}.kt`, prompts, `docs/features.md`, `README.md`, `server-personal/README.md`, `.env.example`, `docs/plans/personal-server-conformance-2026-12-17.md`, `docs/plans/capacidades-do-agente-2026-12-16.md`, `docs/verification-capacidades-2026-12-17.md`, new screenshot tests.

**Interfaces:**
- Produces: zero completion-plan keys in wildcard allowlist; reviewed locale strings; updated knowledge/guide for every new tool/screen/settings row; updated plan statuses/checkboxes and verification session 13.

- [x] **Step 15.1 — Remove allowlist gaps and translate**
  - **What:** enumerate all `strings_server.xml`/new UI keys currently allowlisted; translate in 54 locale folders (or documented reviewed-English fallback per key), remove completion-plan wildcard entries; update translation script tests to reject wildcard for these keys.
  - **Where:** locale XML, allowlist, `scripts/test_check_translations.py`; verification doc table of fallback keys.
  - **How:** reuse existing string copy conventions (`%1$s`, HTML, escaped apostrophes); run checker; verify counts.
  - **Why:** source plan acceptance requires all locales and no hidden English-only UI.
  - **Dependencies/Impacts:** strings added in Tasks 10–14 must be final before this step; run last among string changes.
  - **Validation:** `python scripts/check-translations.py` and `python scripts/test_check_translations.py` pass.

- [x] **Step 15.2 — Knowledge/prompt/docs and screenshots**
  - **What:** update `AppKnowledge`, `SettingsGuide`, `ScreenContext`, `docs/features.md`, README test counts/status, server README runbooks/.env.example, source plan headers/checkboxes and verification session 13; record ShareActivity meeting-consent handoff as accepted equivalent; add Roborazzi light/dark tests for ServerSettings, Autonomy, Activity, Mail, Library, Sentinel, Guardian, Meeting, Rooms, RemoteBrowser, Vault, Checkout screens.
  - **Where:** files above; new `*ScreenshotTest.kt` in `app/src/test/java/com/past9/phoneaos/ui/`.
  - **How:** use existing Roborazzi record pattern with `roborazzi.test.record=true` to create reference images and verify git status includes new images; update plan checkboxes only after evidence; don't edit `TODO.md`.
  - **Why:** gates and documentation are part of acceptance.
  - **Dependencies/Impacts:** all feature tasks complete before final doc update.
  - **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.PromptCoverageTest" --tests "com.past9.phoneaos.SettingsGuideTest" --tests "com.past9.phoneaos.SettingsTruthTest" --tests "com.past9.phoneaos.LanguageGuardTest"`; screenshot tests; checker.

### Task 16 — Full verification, real-environment smoke and final parity audit

**Files:** `docs/verification-capacidades-2026-12-17.md` (new dated section), no production code except fixes discovered; `build-*.log` ignored.

**Interfaces:** none new; uses commands from Global Constraints and source plans.

- [x] **Step 16.1 — Server/Android/translation/full-suite evidence**
  - **What:** run `cd server-personal && bun test`; `python scripts/check-translations.py`; `python scripts/test_check_translations.py`; `./gradlew :app:assembleDebug`; `./gradlew :app:testDebugUnitTest`; record exact counts and compare failures to known Windows baseline; run targeted device `:app:connectedDebugAndroidTest`; run `./gradlew :app:assembleDebug -PfirebaseApplicationId=test -PfirebaseApiKey=test -PfirebaseProjectId=test -PfirebaseGcmSenderId=test` (or documented dummy config) to prove optional FCM compile.
  - **Where:** verification doc with commands/outputs; logs in ignored root.
  - **How:** use Git Bash/PowerShell per environment; never claim run if not executed; compare failed classes/counts exactly.
  - **Why:** final gate requires green merged tree with exact evidence.
  - **Dependencies/Impacts:** all tasks 1–15; if a new failure appears, fix in owning task and rerun.
  - **Validation:** server 0 fail; Android no new failure class beyond documented 14 baseline; build success; translation 0 problems.

- [ ] **Step 16.2 — Real-environment smoke checks and final audit**
  - **What:** run real Docker image build and container health/status tool readiness; real Chromium/CDP stream smoke; real ffmpeg/Whisper/Tesseract OCR smoke; real device WebView/biometric/vault/checkout/library/meeting smoke; real FCM service-account wake smoke if credentials present; record date/device/build/commands/results. If any environment is unavailable, record it as an explicit blocker in verification doc and do not mark plan complete; rerun `analyze-implementation`/parity audit against both source plans.
  - **Where:** `server-personal/README.md` smoke commands, verification doc checklist; optional scripts under `tools/` only if needed.
  - **How:** `docker build`/`docker compose config`/run health; `adb install` and run connected tests; use `-Pfirebase*` real service-account path; capture outputs; final audit maps every source acceptance criterion to evidence.
  - **Why:** user requires 100% implemented; fake tests alone do not prove real toolchains/device paths named by source plans.
  - **Dependencies/Impacts:** requires Docker engine, device, credentials/binaries; blockers must be reported honestly.
  - **Validation:** verification doc contains pass/fail/blocker per check; final parity audit has zero unaddressed gaps or explicit environment blockers.

## 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| Host volume split breaks worker file paths | Medium | High | Keep `/data/files` mount identical; test host job file path resolution and run full server suite after Task 3/4; update README/compose test. |
| `bwrap` unavailable in local/CI Docker kernel | Low | High | Image installs bubblewrap; fail-closed test; Task 16 records kernel/namespace check; fallback is a deliberate veto decision, not silent. |
| Restrictive default policy breaks existing local tools | High | Medium | Fixed read-only allowlist + update existing tests to explicitly set policy where side effects expected; run full Android suite and audit unexpected denials. |
| Idempotency migration 015 unique index collides on existing duplicate sync changes | Medium | High | Backfill dedupe key with row id suffix for duplicates; migration test from fixture 014; backup before migrate; no destructive drop. |
| SSRF pinnedFetch changes mock shape of existing tests | Medium | Medium | Inject resolver/transport; update tests to fake DNS/transport rather than global fetch; keep wrapper API close to fetch. |
| Conditional Firebase source set breaks manifest/compile | Medium | High | Test both configurations in Task 10/16; keep `PushProvider` interface compile-only independent; move all Firebase imports out of main source. |
| Remote snapshot/dialog parity requires protocol expansion | Medium | High | Shared contract vectors first (Task 9.1), implement TS/Kotlin adapters against vectors; keep local behavior as reference; full A7 tests. |
| Real-environment checks unavailable | Medium | High | Task 16 records blocker explicitly; plan cannot be marked complete without required proof; never substitute fakes. |
| Translation burden for 85 keys across 54 locales | Medium | Medium | Translate feature-by-feature before Task 15.1; allow reviewed fallback table per key; checker rejects new wildcard entries. |
| Time-to-land large cross-cutting plan | Medium | Medium | Execute tasks in order; each task leaves suite green; commit per task; stop/report if any blocker requires owner decision. |

## 16. Test Strategy

- **Kotlin JVM/Robolectric:** unit tests for pure engines, fake `BrowserDomPort`, policy defaults/approvals, command ledger, queue v2, checkout contacts/sessions/cards, tool contracts, Compose semantics, knowledge gates. Use fake clocks, MockWebServer, Robolectric temp context.
- **Kotlin instrumented:** `BrowserDomConformanceDeviceTest` plus existing WebView test; real device/biometric/vault/checkout/library/meeting smoke documented in Task 16.
- **Server `bun test`:** temp dirs, fake fetch/resolver/host/clock; tests for sandbox argv/escape, multipart chunking/limits, policy gate rooms/vault, sync/command idempotency, backup all dirs/restore, retention configurable, MCP hash-only, profile key, pinnedFetch rebinding, sentinel browser, meeting brief/calendar, profile shutdown, outbound webhook production dispatch.
- **Contracts:** `fixtures.test.ts`, `contracts.test.ts`, `ContractFixturesTest`, `FeatureContractFixturesTest`, `browserSnapshotContract.test.ts` share fixtures/vectors.
- **Gates:** translation scripts, `PromptCoverageTest`, `SettingsGuideTest`, `SettingsTruthTest`, `LanguageGuardTest`, `AppRoutesTest`; Roborazzi light/dark reference images recorded with `roborazzi.test.record=true`.
- **Manual/opt-in:** Task 16 exact commands for Docker build/run, real Chromium/Whisper/Tesseract, device install/tests, FCM service account, staging stream; record results or blockers.

## 17. Acceptance Criteria

- [x] **T0.1/contracts:** all 28 fixtures shape-asserted in Kotlin and Bun; unused fixtures consumed by feature tests; `/v1/activity` versioned with weekly/outputs/summary; obligation fixture used.
- [ ] **A1/A2/A5:** fill/interact/snapshot/dialog/consent/script have JVM orchestration tests plus real WebView device conformance; silent manual/worker behavior, memory rules, self-caused guard with production producer, and persisted teach-me replay metadata are tested and passing.
- [x] **Host/B-F2.2/B-F6.1/B-F8.3/B-F10.4:** host runs sandboxed with no DB access and no direct network; compose volumes isolated; multipart streaming with limits; library/meeting/monitor workers run through host; tests assert boundaries.
- [x] **Policy/A6.3/B-F7.4/B-F11.2/B-F12.1:** empty policy is restrictive; app handles server approvals/activity; rooms/vault fill evaluate policy and per-agent budget/model; approvals hash-bound/single-use/expired fail closed; tests cover deny/ask/allow/expiry.
- [x] **Idempotency B-F1.4/F5.1:** sync replay/conflict/dedupe, command ack retry/uncertain, auto routine single owner, outbound webhook production retry all tested.
- [x] **Backup/retention/SSRF/MCP/profile key:** backup restores all dirs encrypted; configurable meeting retention honored; MCP stores only hashes; profile key dedicated/fail-closed; pinned fetch blocks rebinding/private redirects across callers.
- [x] **Sentinels/meetings/stream:** sentinel browser collection; calendar-aware automatic briefs; stream profile exported on idle/shutdown/graceful close; ready session/readOnly validated; UI respects read-only.
- [x] **Remote browser A7.1:** remote snapshot/diff/refs/stale/dialog/fill/script contract passes shared vectors; sessions restored after app restart; tests and screenshots.
- [x] **Server link/FCM A6.1/A6.2/Task 7:** invite flow works end-to-end; cache consumed/invalidated; Firebase absent when props unset and present when set; fallback scheduling/cancellation tested.
- [x] **Library A6.5/Task 9:** library_save queues all content kinds (file/text/url/file_id/raw), worker uploads JSON/multipart, one item per run, offline retry/pause/fail/dedupe tested.
- [x] **Mail/sentinel/guardian/P2:** app mail tool tests/disclosure/attachment-library/folder; sentinel validation/tool tests; guardian reminders/Home/price history/tests; P2 experimental toggles in AppKnowledge/SettingsGuide with gates.
- [x] **A7.2–A7.5:** OAuth URL opened/hidden, Activity shows server requests/approvals, meeting tool tests and confirmation through policy path, room add approval and room tool tests, vault canary sink + list/revoke tests.
- [x] **A7.6/C4:** checkout contact Settings UI, navigation step, chat approval card actions, tracking card with source, persisted sessions; tests and screenshots.
- [x] **Docs/translations:** all completion keys translated/reviewed fallback removed from wildcard allowlist; README/server README/.env.example/features/verification updated; both source plans status/checkboxes updated only with evidence; Roborazzi references recorded.
- [x] **Final evidence:** server `bun test` 0 fail, translations 0 problems, Android full suite no new failure class, assembleDebug both FCM configurations, real-environment checks passed or explicitly listed as blockers with exact commands; no secrets committed; only plan file changed during planning (before implementation).

## 18. Final Checklist

- [ ] All tasks 1–16 executed in order with each task's failing test observed before implementation and passing after.
- [x] Server migrations 001–014 untouched; migration 015 applies from empty and from prior fixture, checksums/backup tested.
- [x] No runtime npm dependency added; package.json still zero deps.
- [x] Host has no public port and no DB mount; bwrap installed and fail-closed tested.
- [x] Every new/renamed tool, screen, Settings row/section and capability reflected in AppKnowledge/SettingsGuide/prompts/ScreenContext/docs/features and gates pass.
- [x] All user-visible strings in every locale; translation scripts pass; no new allowlist wildcards.
- [ ] Roborazzi light/dark screenshots recorded for new/changed screens; device/WebView/biometric checks run and dated.
- [x] Real Docker/Chromium/Whisper/Tesseract/FCM/staging checks run or explicitly recorded as blockers; no fake proof claimed live.
- [x] Full server/Android suites green against baseline; exact counts and commands in verification doc; final implementation-review and parity audit completed.
