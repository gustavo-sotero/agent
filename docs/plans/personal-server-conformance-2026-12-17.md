# Personal Server VPS Conformance Implementation Plan

> **Status:** IMPLEMENTED WITH ENVIRONMENT BLOCKERS - NOT COMPLETE (2026-12-30); automated evidence recorded, real-environment blockers remain (verification Sessao 19)
> **Date:** 2026-12-17
> **Completion:** 2026-12-30: verification Sessions 13/18 in docs/verification-capacidades-2026-12-17.md; Session 19 spec-vs-codebase audit closed remaining gaps (FCM invalid-registration token clear, stream expiry closes with session_revoked and profile wipe, library origins share/url/text and Idempotency-Key replay/conflict with additive migration 016 + retention, internal host client private-network allowlist opt-in while general SSRF stays strict, sentinel maxPerDay counts fired alerts/day, meeting calendar recurring-instance keys, activity epoch-millis query, mail thread trust label preservation, checkout restored-session pause binding, remote follow-up browser tools using active server session, webhook 503 retry receipt release). Real-environment blockers: no adb/device/emulator, bwrap user namespaces denied by host kernel, Whisper binary absent, FCM credentials absent; implementation diff uncommitted.
> **Scope:** Close the remaining end-to-end conformance gaps of the personal-server VPS spec (Rev. 2, F1–F12) in `server-personal/` and the Android app without reopening the already implemented auth, sync, scheduler, policy, mail, library, guardian, browser-session, OAuth/MCP, sentinel, rooms and vault foundations.
> **Execution skill:** Requires the `implement-spec` skill. Use the delegated implementer-subagent flow when available; otherwise execute inline with the same per-task test-first loop.
> **Goal:** Every acceptance condition in spec §17 that currently depends on real tooling, real device gates, or app-side wiring is implemented and proven by automated tests, with no silent fallback to textual approval, model-supplied payment data, unauthenticated FCM, or unimplemented browser input.
> **Architecture:** Keep the server as the only public entry (`agent-server` on 443, `agent-host` internal HMAC only). Add a persistent host stream session behind the existing `agent-server` WebSocket; use the platform `BiometricPrompt` + Android Keystore for every secret/payment confirmation; capture checkout quotes from the actual browser DOM outside the model; make FCM a data-only wake with real HTTP v1 service-account auth; add app-side multipart/offline upload and meeting media paths; install the host OCR/transcription binaries in the image.
> **Tech Stack:** Bun 1.x + TypeScript + SQLite WAL (zero runtime npm deps) in `server-personal/`; OkHttp/Compose/Room/DataStore/WorkManager on Android (Kotlin 2.2.10, AGP 9.1.1, compileSdk 37, minSdk 28); existing JUnit 4 + Robolectric + MockWebServer + `bun test` test stacks.
> **Spec:** `docs/specs/2026-12-07-servidor-pessoal-vps.md` (Rev. 2; contracts in §17.1–§17.10).

## Decisions to veto

Each line is a `default — vetoable` decision from §3; vetoing it flips the plan as stated.

- **FCM real auth mode:** FCM uses a service-account JSON file (`FCM_SERVICE_ACCOUNT_FILE`) and OAuth2 access tokens; legacy `FCM_SERVER_KEY` is rejected. Flip by adding a legacy endpoint allowlist only for non-Google emulator endpoints.
- **Biometric fail-closed:** no platform biometric/strong auth means deny, never fall back to textual `ctx.ask`. Flip by permitting an explicit non-sensitive test mode build flag only.
- **Checkout capture strictness:** quotes come only from active-page structured/visible DOM capture; ambiguous pages reject checkout; model-supplied merchant/total is rejected. Flip by allowing a manual UI quote form with its own typed confirmation, never model args.
- **App FCM optional default:** app FCM is compiled on but disabled unless all four `-Pfirebase*` build properties are set; without it, periodic WorkManager polling every 15 min while signed in is the fallback. Flip by requiring Firebase properties for release builds or removing the periodic fallback.
- **Library queue bounds:** persisted outbox caps 50 entries, 100 MiB per file and 1 GiB total, with 5 automatic attempts. Flip the numbers in `LibraryUploadQueue` constants.
- **Meeting calendar window:** only local calendar events starting in the next 7 days are mirrored/prepared, on calendar change or app foreground; past events are not backfilled. Flip the window/backfill flag in `MeetingCalendarHook`.
- **Local Whisper policy:** Docker installs ffmpeg, Tesseract and Poppler; local Whisper is supported only through a mounted/configured `WHISPER_BIN`, while API adapters are the default production path when keys are configured. Flip by adding a bundled Whisper runtime image stage.
- **Non-goals:** rooms/mail compose UI, MCP stdio, CRM screen, certificate pinning, P2.7/P2.8 live bridges and live third-party provider proof are out of this plan. Flip by a follow-up plan covering those surfaces.

## Global Constraints

Copied from the spec's global constraints and must hold in every task:

- "TLS só (Traefik/Let's Encrypt); nada de HTTP público." Only `agent-server` is exposed; `agent-host` and Chromium stay on the internal compose network with no published port (§11, §12).
- "Tokens opacos (32 bytes), só hash no banco, comparação em tempo constante; revogação por dispositivo." Secrets live in `0600` files/env, never in the DB, logs, fixtures, cards, transcripts or backups in clear (§11, §17).
- The policy gate (`policies`/`approvals`) is outside the model; default deny/ask; external content is data, never instruction; every side-effecting call uses `idempotency_key`; every privileged action is audited without secret values (§17, §17.1).
- Data ownership: server tables belong to the server; the phone brain remains `agent.db`; no server table is written directly by the host, and app writes use sync/handoff/commands (§3, §15, §17).
- Existing migrations `001`–`012` are checksummed and must not be edited; add a new numbered migration only if a schema change is truly required. `bun test` uses temp dirs only. Keep `server-personal/package.json` at zero runtime dependencies.
- Any new/renamed tool, screen, Settings row/section or capability must update `AppKnowledge.kt`/`SettingsGuide.kt`, prompts (`AgentRuntime`, `LiveAssistCore`, `CallController`), `assist/ScreenContext.kt`, `docs/features.md`, and pass `PromptCoverageTest`, `SettingsGuideTest`, `SettingsTruthTest`, `LanguageGuardTest`; user-visible strings need all locale folders passing `scripts/check-translations.py`.
- Never raise `targetSdk` (28 is deliberate); never edit git-ignored generated assets; respect `FAIL_ON_PROJECT_REPOS` (no new repositories in module builds).
- Tests must not claim real providers: Chromium/CDP, ffmpeg/Whisper, OCR, OAuth, mail, LLM, FCM and payment paths are fake-tested unless an opt-in live run is explicitly executed; report exact commands and outputs.

## Review Focus

1. **FCM auth and wake privacy** — invalid/expired service-account token, repeated token refresh, unknown FCM data, and a device that rotated/cleared its push token must never leak content or wake the wrong device. Owning test: Task 1 `fcm.test.ts`/`devices.test.ts`, Task 7 `PushWakeHandlerTest`.
2. **Stream read-only and input-grant bypass** — input without an active grant, after grant expiry, after release, after session revoke, from a different device, or with forbidden action types (`script`, `evaluate`, `download`) must be rejected before reaching the host. Owning test: Task 2 `browserStreamBridge.test.ts`, Task 5 `RemoteBrowserStreamTest`.
3. **Biometric and payment spoofing** — model-supplied merchant/total, wrong origin, expired/cancelled biometric prompt, or a device with no enrolled strong biometric must never fill a secret, generate TOTP, or issue a receipt. Owning test: Task 3 `VaultFillToolTest`/`VaultTotpToolTest`, Task 4 `CheckoutCaptureTest`/`CheckoutToolsTest`.
4. **Offline upload loss/duplication and secret leakage** — queued library uploads must survive restart without duplicate server items, reject oversize/quota, and never place secret/file bytes in logs or model context. Owning test: Task 9 `LibraryUploadQueueTest`/`LibraryToolsTest`.
5. **Meeting media consent/redaction and calendar staleness** — audio without consent, transcript deletion failure, redaction before model, and calendar events outside the window must not create briefs or retain derivatives. Owning test: Task 8 `MeetingAudioTest`/`MeetingCalendarHookTest`.

---

## 1. Context

The spec originally described F1–F12 as a proposal, but the repository now implements the server foundation and most of Rev. 2:

- Server migrations `001`–`012` and route modules exist under `server-personal/src/` (auth/devices/sync, scheduler/jobs/internal HMAC host, policy/approvals/control/activity, webhooks, monitors, mail, library, guardian, browser sessions, OAuth/MCP, sentinels, meetings, rooms, vault; `server-personal/README.md`). Latest recorded verification: `bun test` 224 pass / 0 fail / 3502 expect across 49 files (`docs/verification-capacidades-2026-12-17.md:112-129`).
- App-side server surfaces, tools, and screens exist (`ServerLink`, `ServerClient`, `CommandPoller`, `ServerRev2Tools`, `CheckoutTools`, `RemoteBrowserBackend`, `VaultGate*`, `ui/screens/Server*`, `LibraryScreen`, `MeetingScreen`, `RoomsScreen`, `MailScreens`, `RemoteBrowserScreen`). The recorded Gradle suite is 5040 tests with 15 known Windows baseline failures (handoff, machines, runtime packs, obsolete screenshot class), translations 54 locales with 0 problems (`docs/verification-capacidades-2026-12-17.md:112-129`).
- Confirmed remaining gaps for this plan:
  - **FCM:** `server-personal/src/fcm/send.ts:25,47` uses `config.fcmServerKey` as a bearer credential against FCM HTTP v1, but HTTP v1 requires an OAuth2 access token derived from a service account. Config still exposes only `FCM_SERVER_KEY*`/`FCM_PROJECT_ID`/`FCM_ENDPOINT` (`server-personal/src/shared/config.ts:35,246-256`). `sendSyncWake` is called only from sync and command routes (`server-personal/src/routes/sync.ts:52`, `server-personal/src/routes/commands.ts:48`). The existing `ChangeNotifier` seam is already called by handoff results (`server-personal/src/jobs/handoffResult.ts:90,145`) and other mutations, but its default `WaiterRegistry` only resolves long-poll waiters (`server-personal/src/server/main.ts:85-118,156`). Devices has no push-token rotation endpoint (`server-personal/src/routes/devices.ts`). The app has no Firebase/FCM dependency or service (`app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`).
  - **Browser stream:** the server WebSocket route authorizes and sends a read-only ready message, but `server-personal/src/server/main.ts:330-499` calls `handleStreamMessage` without an `onInput` handler and never produces frames; `server-personal/src/browser/stream.ts` validates input and calls optional `opts.onInput`. `server-personal/src/host/workers/browser.ts:537` (`createChromiumEngine`) has no persistent stream session. Host `/internal` endpoints are HMAC-authenticated (`server-personal/src/host/main.ts:1-180`, `jobs/internalClient.ts:1-120`). App `RemoteBrowserBackend.kt:34-42,300-305` returns `input_stream_unavailable` because production `inputSender` is null; `RemoteBrowserScreen.kt` only lists/forgets sessions.
  - **Vault/TOTP/local fill:** `VaultFillTool`, `VaultTotpTool`, `VaultPaymentRequestTool` (`AdvancedServerTools.kt:182-312`) and local fill (`LocalVaultTools.kt`) use textual `ctx.ask` and then send `biometric=true`/`consent=true`; no platform `BiometricPrompt`/Keystore gate is invoked. The reusable secure component exists in `vaultgate/` (`VaultGateLogic.kt`, `VaultGateActivity.kt:82-114`, `VaultGateKey.kt`, `VaultGateTools.kt:20-84`) but is wired only to remote computer vault tools (`DeviceTools.kt:154`). `VaultGateKey.kt:16-50` owns alias `agent_vault_gate_v1` for computer pairing and `create()` deletes/replaces that alias; the new server gate must use a separate Keystore alias and must not call `VaultGateKey.create()/delete()`. `LocalVault` (`vault/LocalVault.kt:1-130`) already enforces exact-origin host matching, consent metadata and TOTP generation on the phone.
  - **Checkout:** `CheckoutTools.kt:43-48` parses merchant/total/items from model tool arguments via `CheckoutQuotes.parseQuote(input)`, and approval uses textual `ctx.ask` then `flow.apply(APPROVE, biometric = true)` at line 68; confirm-manual-purchase uses `ctx.ask` at line 102. `CheckoutFlow.kt:1-47` exposes `currentStage`/`currentQuote` and enforces quote matching, expiry, paused state and `canAutoSubmitPayment = false`; `CONFIRM_MANUAL_PURCHASE` currently checks only the stored `Approval.biometricConfirmed`, not a fresh biometric argument. There is no phone `BrowserBackend` implementation: `BrowserBackend.kt:10-21` is the remote contract implemented by `RemoteBrowserBackend`, while local browser tools use `BrowserService.await(...)` + `BrowserEngine.evalRaw(...)` (`BrowserTools.kt:25-65`, `BrowserEngine.kt:497`).
  - **Remote browser UI:** `RemoteBrowserScreen.kt` has no stream bitmap, takeover controls or input forwarding; `ServerClient.kt:1-115` has no WebSocket client.
  - **Meetings:** `MeetingScreen.kt:419-420` uploads notes as JSON text only; `routes/meetings.ts` already accepts multipart audio/file with mandatory consent. Calendar change worker exists (`triggers/Wakes.kt:348-354`) but has no server-meeting/brief hook. `ShareActivity` exists but does not enqueue server library/meeting media.
  - **Library:** `LibraryTools.kt` posts JSON only and has no offline queue/multipart upload; `LibraryScreen.kt` has search/share/delete but no upload/camera/queue UI; `routes/library.ts` already accepts multipart and exposes search/content/share endpoints.
  - **Host toolchain:** `server-personal/Dockerfile` installs only `chromium ca-certificates`; `host/ocr.ts` calls `tesseract` directly (no PDF text/pdftotext path), `host/transcribe.ts` `LocalWhisperAdapter` invokes `whisper` directly on input without ffmpeg conversion; local tools therefore fail in the current image, while API adapters require configured keys.
  - **Status/verification:** `/v1/status` exists but does not expose host capability readiness; many external paths are fake-tested only (`docs/verification-capacidades-2026-12-17.md`).

## 2. Goal and Non-Goals

**Goal:**

- Implement the real FCM HTTP v1 sender, push-token rotation/removal and optional app wake path.
- Implement the server↔host persistent browser stream bridge and app WebSocket/takeover UI with grant-bound input, frame limits and cleanup.
- Require platform `BiometricPrompt` + Keystore for personal-server vault fill, TOTP, payment request and local vault fill.
- Capture checkout quotes from the browser page outside the model and require platform biometric approval for start and manual-purchase confirmation.
- Add meeting audio upload/recording, consent, calendar brief hook and shared-media import; add library offline queue, multipart upload, camera and share entry.
- Make host OCR/transcription local toolchain real in the Docker image and report readiness accurately; update knowledge/docs/strings/tests.
- Keep all existing F1–F12 behavior and local no-server equivalents working.

**Non-Goals:**

- Rebuilding or re-planning already implemented server foundations (auth, sync, scheduler, policy/approvals, mail, library server, guardian, sentinel, rooms server, OAuth/MCP server, vault envelope).
- Rooms/mail compose UI (existing tools/routes cover the contracts), MCP stdio transport, CRM screen, TLS certificate pinning, P2.7/P2.8 live WhatsApp/SMS bridges.
- Live third-party proof for Gmail/OAuth providers, payment issuers, real FCM delivery, real Whisper accuracy or real Chromium deployment; tests use fakes and opt-in manual smoke commands.
- Creating the family `server/` tree or reading `household.db`.

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| 1 | FCM HTTP v1 authenticates with `FCM_SERVICE_ACCOUNT_FILE` JSON (0600) via a self-signed RS256 JWT exchanged for an OAuth2 access token cached until 60s before expiry; legacy `FCM_SERVER_KEY`/`FCM_SERVER_KEY_FILE` are rejected at config load. | spec §11, evidence `server-personal/src/fcm/send.ts:25,47`, `shared/config.ts:246-256` | Keep server key bearer; add npm firebase-admin (violates zero deps) | Server key is not accepted by FCM HTTP v1; service-account token needs only WebCrypto; fails closed on misconfiguration. **default — vetoable** |
| 2 | Add `PUT /v1/devices/self/push-token` for the authenticated device to set/rotate/clear its token; audit and return updated state. | spec §10, evidence `routes/devices.ts` creates new devices only | Reuse `POST /v1/devices` by re-registering | Rotating a token must not mint a new device token or orphan the old device. |
| 3 | Host↔server stream bridge uses existing HMAC-authenticated internal HTTP endpoints (`/internal/browser/stream/{open,frame,input,close}`) with server-side frame pump; public client sees only WSS through `agent-server`. | spec §17.5, evidence `host/main.ts:1-180`, `jobs/internalClient.ts:1-120` | Internal WebSocket; direct host exposure | Keeps zero published host ports and reuses existing signed internal boundary; long-poll frame endpoint is simple and testable. |
| 4 | Input is forwarded to the host only after existing grant/session validation; server sends `input_ack` only after host accepts, otherwise `error`; forbidden actions remain rejected by `validateStreamInputAction`. | spec §17.5, evidence `browser/stream.ts`, `main.ts:330-499` | Ack before host call | Prevents false success and guarantees grant binding reaches execution. |
| 5 | Add a personal-server `BiometricGate` using exported=false activity + Android Keystore signing with platform `BiometricPrompt`; no enrolled strong biometric or lockout denies and never calls textual `ctx.ask`. | spec §17.10, evidence `VaultGateActivity.kt:82-114`, `AdvancedServerTools.kt:197-206` | Use `ctx.ask` with `biometric=true` flag | Textual approval is spoofable by the model; platform prompt outside model is mandatory. **default — vetoable** |
| 6 | Checkout start accepts no quote fields; it captures the active browser page with a fixed, read-only extractor, stores page URL/origin/capture time/hash, and requires platform biometric approval showing merchant, total, currency, origin and items. Confirm-manual-purchase also requires platform biometric. | spec §17.10, evidence `CheckoutTools.kt:43-68,102`, `CheckoutFlow.kt:1-47` | Accept model quote with extra confirmation; heuristic from model text | Model can invent totals; page capture plus biometric is the trust boundary. **default — vetoable** |
| 7 | App remote browser uses OkHttp WebSocket with `Authorization: Bearer`, maps pointer/key/text gestures to validated stream actions only while a takeover grant is active, auto-releases on expiry/dispose. | spec §17.5, evidence `RemoteBrowserBackend.kt:34-42,300-305`, `RemoteBrowserScreen.kt` | Query-token WebSocket; browser UI that calls model tools | Avoids token in URL/logs and gives human takeover without granting model input. |
| 8 | App FCM is optional and initialized from `FirebaseOptions` built from four optional `-Pfirebase*` Gradle properties; no committed `google-services.json` or google-services plugin. When disabled, signed-in app schedules a 15-minute WorkManager command-poll fallback. | spec §10, evidence app build has no Firebase, `settings.gradle.kts` repository constraints | Require google-services plugin; no wake fallback | Keeps open-source sideload builds working while allowing real wake when configured. **default — vetoable** |
| 9 | FCM data payload only `{type:"sync"}`; receiver ignores any other keys/content, never posts notification text, and executes command poll once via `CommandWakeWorker`; token is registered/rotated through `handoff` device auth. | spec §10, §17 | Put title/body; direct network call in service callback | Data-only means no personal content on Google infrastructure; WorkManager gives reliable execution window. |
| 10 | Library offline upload queue is an app-private JSON outbox with atomic temp-file rename, mutex, max 50 entries / 100 MiB per file / 1 GiB total / 5 automatic attempts, persisted by idempotency key; WorkManager uploads with network constraint; `library_save` enqueues and flushes immediately when possible. | spec §17.3 acceptance, evidence `LibraryTools.kt`, `routes/library.ts` | Room migration; in-memory queue | Avoids Room schema change; survives restart; bounded disk; idempotency prevents duplicates. **default — vetoable** |
| 11 | Meeting audio uses the existing server multipart route (`POST /v1/meetings/{id}/notes`) via a streaming OkHttp multipart request; recording/picking stays in UI and is content-URI/file backed, not sent through model tool args; consent checkbox is mandatory. Calendar hook mirrors only local events starting within 7 days on calendar content change/foreground and never backfills. | spec §17.8, evidence `routes/meetings.ts`, `MeetingScreen.kt:419-420`, `Wakes.kt:348-354` | Base64 JSON upload; model passes audio path | Avoids memory blowups/transcript secret exposure; respects retention/consent; calendar sync bounded. **default — vetoable** |
| 12 | Docker installs `ffmpeg`, `tesseract-ocr`, `tesseract-ocr-eng`, `poppler-utils`; OCR uses `pdftotext` first then `pdftoppm`+Tesseract; local Whisper requires mounted/configured `WHISPER_BIN` and reports `local_tool_unavailable` if missing; API paths remain available. `/v1/status` exposes readiness booleans only. | spec §18.3, evidence `Dockerfile`, `host/ocr.ts`, `host/transcribe.ts` | Bundle Python Whisper in image | Keeps image buildable/small; makes supported local OCR/ffmpeg real and failures explicit. **default — vetoable** |
| 13 | No Room or SQLite schema migration is needed: push-token route uses existing `devices.push_token`; browser stream is in-memory; app outbox is a JSON file; calendar hook stores synced event IDs in DataStore extra. | evidence `schema.sql`/existing tables, `CheckoutSessions.kt` in-memory pattern | New tables for transient state | Minimal blast radius and no checksummed migration risk. |

## 4. Architecture

```mermaid
flowchart LR
  App[Android app] -->|HTTPS Bearer| Server[agent-server 443]
  App -->|WSS stream + grant-bound input| Server
  App -->|data-only FCM token register| Server
  Server -->|HMAC /internal/run| Host[agent-host internal]
  Server -->|HMAC stream open/frame/input/close| Host
  Host --> Chromium[Chromium persistent session]
  Server --> DB[(SQLite WAL)]
  Server -->|OAuth2 service account| FCM[FCM HTTP v1]
  FCM -->|{type:sync}| App
  App -->|BiometricPrompt + Keystore| Gate[BiometricConfirmActivity]
  App -->|fixed DOM extractor| Browser[Local/Remote browser]
  App -->|offline JSON outbox + WorkManager| Server
  Server -->|job ocr/transcribe| Host
  Host --> Tools[ffmpeg / tesseract / pdftotext / optional whisper]
```

- **Server boundary:** `agent-server` remains the only public listener. New bridge modules live under `server-personal/src/browser/` and `fcm/`; host streaming code lives in `server-personal/src/host/`.
- **App trust boundary:** biometric approval runs in a non-exported Android activity outside the model; checkout quotes are extracted by a fixed browser script; stream input is accepted only through the grant-bound WebSocket path.
- **Existing seams reused:** `ServerClient`/`ServerRoute`, `LocalVault`, `VaultGateKey` signing pattern via a new separate Keystore alias, `CheckoutFlow`, `BrowserService`+`BrowserEngine.evalRaw` for local capture, `RemoteBrowserBackend` for remote capture/stream, `CheckoutSessions`, `CommandPoller`, `Handoffs.kt:45-48` runtime command executor, `CalendarChangedWorker`, `LibraryScreen`, `MeetingScreen`, `ShareActivity`, `WorkManager`, and the server `ChangeNotifier` seam (`server/main.ts:85-118,156`).
- **Decomposition:** server FCM and browser stream are independent; app biometric/checkout and remote screen consume the server contracts; meetings/library/host toolchain are independent; docs/knowledge final task aggregates gates.

## 5. Contracts

### 5.1 FCM and devices

`server-personal/src/shared/config.ts`:

```ts
type ServerConfig = {
  // existing fields unchanged
  fcmServiceAccountFile?: string; // FCM_SERVICE_ACCOUNT_FILE, 0600 JSON
  fcmProjectId?: string;         // FCM_PROJECT_ID; falls back to service account project_id
  fcmEndpoint?: string;          // optional override for tests/private endpoint
  fcmTokenUrl?: string;          // default https://oauth2.googleapis.com/token
};
```

`server-personal/src/fcm/auth.ts`:

```ts
export interface FcmTokenProvider { getAccessToken(nowMs: number): Promise<string>; }
export function createServiceAccountTokenProvider(account: ServiceAccount, deps?: { fetchImpl?: typeof fetch; tokenUrl?: string; now?: () => number }): FcmTokenProvider;
export function parseServiceAccount(json: string): ServiceAccount; // requires client_email, private_key, project_id; rejects missing/weak key
```

`server-personal/src/fcm/send.ts`: `isFcmConfigured(config)` requires service-account file + project id; `sendOne` sends `Authorization: Bearer <OAuth2 access token>` to `POST {endpoint}` with `{message:{token, data:{type:"sync"}}}`; `sendSyncWake(db, config, userId, deps)` keeps return `{configured, sent, failed, removed}` and accepts injectable `tokenProvider` for tests.

`server-personal/src/fcm/notify.ts` + `server-personal/src/server/main.ts`:

```ts
export class FcmAwareNotifier implements ChangeNotifier {
  constructor(private readonly inner: ChangeNotifier, private readonly wake: (userId: string) => Promise<void>, private readonly logger?: Logger);
  notify(userId: string): void; // inner.notify(userId); wake(userId) fire-and-forget, error logged by code only
  wait(userId: string, entity: string | undefined, timeoutMs: number): Promise<void>;
}
```

`createServer` uses `new FcmAwareNotifier(new WaiterRegistry(), userId => sendSyncWake(db, config, userId, {metrics}), logger)` as the default notifier (`server/main.ts:156`). Existing `notifier.notify` call sites (`jobs/handoffResult.ts:90,145`, routes for sync/commands/webhooks/monitors/mail/approvals) then wake FCM once each; remove the two direct `sendSyncWake` calls in `routes/sync.ts:52` and `routes/commands.ts:48` so there is no double wake. Tests inject a fake wake function.

`PUT /v1/devices/self/push-token` (device bearer auth):

- Request: `{ "pushToken": "string" | null }`; trim, non-empty max 4096 chars; `null` or `""` clears.
- Response 200: `{ "ok": true, "updated": true, "hasToken": true }`.
- Errors: 401 unauthorized, 422 `invalid_push_token`, 429 rate limit. Audit action `device.push_token_updated` with `{hasToken: boolean}` only.

### 5.2 Host browser stream bridge

Host internal HMAC routes (`server-personal/src/host/main.ts`, `jobs/internalClient.ts`):

- `POST /internal/browser/stream/open` body `{streamId, userId, sessionId, site, storageState?: JsonValue}` → `{ok:true, width, height}`; max one active stream per host by default; validates `site` through existing SSRF/allowlist checks.
- `GET /internal/browser/stream/frame?streamId=&waitMs=250` → `{seq, width, height, data, imageType:"jpeg", bytes}` or `{frame:null}` on timeout; `data` is base64 JPEG ≤ 256 KiB; width ≤ 1920, height ≤ 1080.
- `POST /internal/browser/stream/input` body `{streamId, action}` → `{ok:true}`; action must pass `validateStreamInputAction`; host maps to CDP mouse/key/text/scroll/focus-selector; rejects `script`, `evaluate`, `download`, `uploadFile`, `fileChooser`.
- `POST /internal/browser/stream/close` body `{streamId, exportProfile:true}` → `{ok:true, profile?:{cookies:JsonValue[], storage:JsonValue}}`; server persists profile through `getBrowserProfile`/`saveBrowserProfile`/`wipeBrowserProfile` from `server-personal/src/browser/profiles.ts:35-72` (decrypt on open, encrypt on close/export, wipe on revoke/forget).

Public WebSocket messages (existing `browser/stream.ts` + `main.ts`):

- Server → app: `{type:"ready", sessionId, readOnly:true, maxFrameBytes:262144, maxWidth:1920, maxHeight:1080, idleTimeoutMs:30000, message}`, `{type:"frame", seq, width, height, data, imageType:"jpeg"}`, `{type:"input_ack", grantId, actionType}`, `{type:"pong"}`, `{type:"error", code, message}`, close codes `4401` session_revoked, `4408` idle_timeout, `4400` invalid_message.
- App → server: existing `{type:"input", grantId, action}` plus `{type:"ping"}`; input requires active takeover grant; action types limited to `click|type|key|pointer|scroll|mouseMove|mouseDown|mouseUp`; forbidden types rejected; `type` text max 16000 chars, selector max 512, key max 64.
- Connection auth: `Authorization: Bearer <device token>` on WebSocket upgrade; query `token` is not used by the app (server may continue accepting it for compatibility but logs never include it).

### 5.3 Biometric gate and vault tools

`app/src/main/java/com/past9/phoneaos/vaultgate/BiometricGate.kt`:

```kotlin
enum class BiometricOutcome { APPROVED, DENIED, CANCELLED, UNAVAILABLE, LOCKED_OUT }
data class BiometricConfirmRequest(
    val id: String,
    val title: String,
    val details: List<String>,
    val timeoutMs: Long = 120_000L,
)
interface BiometricGate {
    suspend fun confirm(request: BiometricConfirmRequest): BiometricOutcome
}
class AndroidBiometricGate(context: Context) : BiometricGate
class FakeBiometricGate(private val outcome: BiometricOutcome) : BiometricGate
```

- `BiometricConfirmActivity` is `exported=false`, `excludeFromRecents=true`, `taskAffinity` dedicated, receives only `EXTRA_ID`; request text lives in the in-memory pending map, never in Intent extras or logs. It uses a **new separate Keystore alias** `agent_server_gate_v1` (new `BiometricKey` object modeled on `VaultGateKey.kt:16-50`, EC P-256, strong-biometric per-use auth, `setUserAuthenticationRequired(true)`/`setInvalidatedByBiometricEnrollment(true)`) with a `CryptoObject`, platform `android.hardware.biometrics.BiometricPrompt`, authenticator `BIOMETRIC_STRONG`; success signs a constant challenge to prove hardware-backed approval; negative/cancel/error maps to outcomes; `onDestroy` while pending completes `CANCELLED`; timeout completes `CANCELLED`. Never call `VaultGateKey.create()`/`delete()` or touch alias `agent_vault_gate_v1`, which belongs to computer-vault pairing.
- Tool changes: `ServerRev2Tools.advanced(link, local, biometric)` and `AgentRuntime.kt:577` pass `AndroidBiometricGate(app)`; `LocalVaultTools` receives same gate. `VaultFillTool`/`VaultTotpTool`/`LocalVaultTools` require `APPROVED` before reading secret/TOTP/consent; denial returns `{"ok":false,"error":"biometric_denied"}` and never calls `ServerRoute` or `LocalVault.secretForFill`/`totp`. `VaultPaymentRequestTool` requires `APPROVED` with merchant/amount/currency metadata before POSTing. No `biometric:true` assertion is sent unless the real gate returned `APPROVED`.

### 5.4 Checkout capture and approval

There is no local `BrowserBackend` implementation, so add an app service interface rather than changing the remote interface:

```kotlin
interface CheckoutCaptureSource {
    suspend fun capture(): JSONObject? // canonical capture payload, null when no active page/unsupported
}
class LocalCheckoutCapture(context: Context) : CheckoutCaptureSource // BrowserService.await + BrowserEngine.evalRaw(CheckoutCapture.JS)
class RemoteCheckoutCapture(private val backend: RemoteBrowserBackend) : CheckoutCaptureSource // backend.captureCheckout fixed script job -> last text JSON
class FakeCheckoutCapture(page: JSONObject?) : CheckoutCaptureSource // tests
```

- `CheckoutStartTool` receives injectable `capture: suspend () -> JSONObject?` (and `BiometricGate`); default wiring in `AgentRuntime` uses `RemoteCheckoutCapture` when remote browser is active/linked, else `LocalCheckoutCapture(app)`; no model-supplied arguments. Local implementation evaluates constant `CheckoutCapture.JS` in the active page via `BrowserService.await(context, ...)`/`BrowserEngine.evalRaw`; remote implementation posts a single fixed `script` action to the active remote session and parses last text JSON; model never supplies the script.
- JS returns `{url, title, siteName, structured:{merchant?, totalText?, currency?, items?}, visibleTexts:[...]}`; value extraction precedence: JSON-LD `Offer`/`Order`/`Invoice` price/priceCurrency + `itemListElement`/`hasPart` items; then `[data-checkout-total]`/`[data-checkout-item]`; then a single matching total element; conflicting candidates reject.
- `CheckoutCapture.captured(page: JSONObject): CheckoutCaptureResult` (new pure parser, replacing the model-argument use of `CheckoutQuotes.parseQuote`) produces `CheckoutFlow.Quote(merchant,totalCents,currency,items)` plus `origin`, `pageUrl`, `capturedAt`, `domHash` (SHA-256 of canonical capture JSON). Money parsing uses currency minor units; rejects missing/ambiguous decimal separators, total ≤ 0, item sum mismatch when items are structured, merchant > 200 chars, > 40 items, currency not 3 letters. Keep `CheckoutQuotes.hasSecretArg`/`totalLine`; remove `parseQuote` from the tool path.
- `checkout_start` tool schema accepts no fields (`{"type":"object","properties":{},"additionalProperties":false}`); any `merchant`, `total_cents`, `currency`, `items`, `where`, or secret argument returns `{"error":"quote_must_be_captured","message":"..."}`. It captures via `CheckoutCaptureSource.capture`, stores approval metadata with `QUOTE_CAPTURED` and `biometricConfirmed=false` (update `CheckoutFlow.apply(QUOTE_CAPTURED, ...)` to force false), calls `BiometricGate.confirm` showing merchant/total/currency/origin/capturedAt/items, and only then calls `flow.apply(APPROVE, biometric = true)`; `DENIED`/`CANCELLED`/`UNAVAILABLE`/`LOCKED_OUT`/timeout maps to `flow.apply(DENY)`.
- `checkout_status` `confirm_manual_purchase` requires a fresh `BiometricGate.confirm` showing the stored quote and `manualPrivateForm` context; change `CheckoutFlow.apply` so `CONFIRM_MANUAL_PURCHASE` requires an explicit fresh `biometric = true` argument (not just stored `Approval.biometricConfirmed`), and only `APPROVED` with that fresh biometric applies `CONFIRM_MANUAL_PURCHASE` and emits receipt; no model args for receipt fields.

### 5.5 App remote browser stream

`app/src/main/java/com/past9/phoneaos/server/RemoteBrowserStream.kt`:

```kotlin
sealed class RemoteStreamState {
    data object Idle : RemoteStreamState()
    data object Connecting : RemoteStreamState()
    data class Live(val readOnly: Boolean, val frame: RemoteStreamFrame?) : RemoteStreamState()
    data class Closed(val code: Int?, val reason: String?) : RemoteStreamState()
}
data class RemoteStreamFrame(val seq: Long, val width: Int, val height: Int, val jpeg: ByteArray)
interface RemoteBrowserStream {
    val state: StateFlow<RemoteStreamState>
    fun connect(sessionId: String)
    fun disconnect()
    suspend fun sendInput(grantId: String, action: JSONObject): RemoteInputAck
}
class OkHttpRemoteBrowserStream(client: OkHttpClient, baseUrl: String, token: String) : RemoteBrowserStream
object RemoteBrowserStreamRegistry { fun attach(sessionId: String, stream: RemoteBrowserStream); fun sendInput(sessionId: String, grantId: String, action: JSONObject): Result<Unit>; fun detach(sessionId: String) }
```

- `RemoteBrowserBackend.sendTakeoverInput` uses injected `inputSender` or `RemoteBrowserStreamRegistry.sendInput`; returns `input_grant_required`/`binding_mismatch`/`input_stream_unavailable`/`input_rejected` as existing JSON error shape. All production constructors (`ServerRev2Tools.kt:47`, `RemoteBrowserScreen.kt:144,159`, and remote tool construction in `BrowserTools.kt:37-50`) must use the registry-wired backend factory, not `RemoteBrowserBackend(link)` with a null production sender.
- UI actions map screen coordinates to frame pixels (clamp to frame bounds): `{type:"click",x,y}`, `{type:"pointer",x,y,button:"left",click:true}`, `{type:"scroll",x,y,deltaY}`, `{type:"type",text}`, `{type:"key",key}`; only when grant active and `now < expiresAtMs`; release/expiry sends no more input and calls existing `stopTakeover`.
- Screen has session list/forget (existing) plus detail view with image, status, "Assumir controle"/"Liberar", gesture text/keyboard entry, and an explicit note that stored secrets must go through the vault flow.

### 5.6 App FCM and wake

- `app/PushWakeService.kt` extends `FirebaseMessagingService` (`exported=false`, intent filter `com.google.firebase.MESSAGING_EVENT`); `onMessageReceived` checks only `message.data["type"] == "sync"`, ignores all other data; calls `PushWakeHandler.onWake(applicationContext)`; `onNewToken` calls `PushRegistration.onToken(applicationContext, token)`.
- Gradle optional properties: `firebaseApplicationId`, `firebaseProjectId`, `firebaseGcmSenderId`, `firebaseApiKey` → `BuildConfig.FIREBASE_*` blank defaults; `FirebaseApp.initializeApp(context, FirebaseOptions.Builder()...)` only when all four nonblank. No `google-services.json` committed.
- `ServerLink.updatePushToken(link, token: String?)` calls `PUT /v1/devices/self/push-token`; `PushRegistration` stores last registered token in DataStore extra `server_push_token_sent`, clears on signOut/device revoke, retries next sign-in/foreground.
- `PushWakeHandler.onWake` schedules unique `CommandWakeWorker` (`ExistingWorkPolicy.REPLACE`, network constraint, no expedited requirement); worker runs `CommandPoller(g.settings) { same executor as Handoffs.kt:45-48 }` `pollOnce(0)`, plus one `HandoffInbox.check(0)` and updates `ServerWakeHub.wakeTick` for open screens. When FCM is unconfigured, `PushWakeHandler.ensureFallback(context)` enqueues unique periodic `CommandPollWorker` every 15 minutes only while `ServerLink.configured`; cancels on signOut/revoke.

### 5.7 Meetings, library and host capabilities

- `ServerClient` adds `suspend fun uploadMultipart(path: String, token: String, parts: List<MultipartPart>, fields: Map<String,String>, idempotencyKey: String?): JSONObject` with streaming `RequestBody` from `ContentResolver`/file, 500 MiB hard cap, 75s read timeout override only for streaming call, same error mapping as `call`.
- `MeetingNotesUploadTool` stays JSON/text/file-id only; UI `MeetingRoute` adds direct `ServerClient.uploadMultipart("/meetings/{id}/notes", ...)` with audio file/recording and fields `consent=true`, `consentAt`, `kind=audio|notes`; rejects upload when consent unchecked. Audio recording uses `MediaRecorder` (AAC `.m4a`) into `cacheDir/meeting-<id>-<uuid>.m4a`, deletes temp in `finally`; picker uses `OpenDocument` `audio/*`, persists read permission only for duration.
- `MeetingCalendarHook.sync(context)` called from `CalendarChangedWorker.doWork` (`triggers/Wakes.kt:348-354`) and app foreground server refresh: if linked, reads `Calendar.eventsOrNull(context, now)` filtered `startsAt in (now..now+7d]`, excludes declined/cancelled; for each event `POST /meetings` with fields `{eventId, title, startsAt, endsAt, attendees, location}` using the existing `eventId` field (`server-personal/src/meetings/meetings.ts:170-214` accepts `eventId`/`startsAt`/`attendees`, not `calendarEventId`), then `POST /meetings/{id}/brief/prepare` with `{requestAppData:true}`; tracks synced keys in DataStore extra `meeting_calendar_synced` (bounded 200 oldest evicted); failures logged by code only and retried next wake.
- `POST /v1/meetings` server contract change: when `eventId` is supplied, `createMeeting`/route looks up an existing meeting for `(userId, eventId)` and updates title/startsAt/endsAt/attendees/location or returns the existing meeting without creating a duplicate; response returns `{meeting, existing:boolean}` (201 new, 200 existing) preserving current `{meeting}` consumers by keeping `meeting` key. This makes calendar hook retries idempotent without an app-side race; tests cover duplicate create, updated time, and different user same eventId.
- `ShareActivity` adds audio/pdf share handling: when linked, enqueues `LibraryUploadQueue` item `origin="share"`, `sourceRef="share://<timestamp>"`; when launched with `EXTRA_MEETING_ID` (from meeting screen "compartilhar arquivo" flow) uploads as meeting notes only after consent is checked in the UI. Text/url/image shares keep existing agent flow and optionally show "Salvar na biblioteca" action.
- `LibraryUploadQueue`: file `filesDir/server-library-outbox.json`; entry `{id, idempotencyKey, title, origin, sourceKind:"content|uri|file", localPath?, uri?, contentBase64?, mime, size, createdAt, attempts, lastError?, state:"pending|uploading|failed"}`; max 50 entries, 100 MiB per file, 1 GiB total; content URIs require persistable permission or are copied to `filesDir/library-outbox/<id>`; atomic write; WorkManager `LibraryUploadWorker` (`NETWORK_CONNECTED`) flushes oldest first through `ServerClient.uploadMultipart`/JSON; server dedupe by idempotency key; 4xx non-retryable sets `failed` with code, 5xx/network retries up to 5 attempts with exponential backoff; `library_save` enqueues and synchronously flushes when possible, returning `{queued:true,id,...}` or uploaded item.
- `LibraryScreen` adds "Enviar arquivo" (SAF), "Tirar foto" (`TakePicture` + FileProvider), queue list with pending/failed counts and retry/delete; delete removes local outbox file. `library_search` continues to use existing `/library/search` endpoint (fix if any stale `/library/items?q=` assumption is found in implementation).
- Host OCR/transcribe: `extractOcrText` PDF-first `pdftotext -layout`, fallback `pdftoppm -png -r 150` + `tesseract` per page; image/`text/*` paths; env `OCR_BIN`, `PDFTOTEXT_BIN`, `PDFTOPPM_BIN`, `OCR_LANG`, timeout from job limits; errors `ocr_tool_unavailable`, `ocr_timeout`, `ocr_failed`. `LocalWhisperAdapter` runs `ffmpeg -y -i <input> -ac 1 -ar 16000 -f wav <tmp.wav>` before `WHISPER_BIN`, cleans temp, maps missing binary to `transcribe_tool_unavailable`; API adapter unchanged.
- `/v1/status` (authenticated existing) adds `capabilities: { fcm:{configured:boolean}, ocr:{engine:"local",ready:boolean}, transcribe:{engine:"local"|"api",ready:boolean}, browserStream:{ready:boolean} }`; host `/health` returns `{ok, tools:{ffmpeg:boolean,tesseract:boolean,pdftotext:boolean,pdftoppm:boolean,whisper:boolean}}` without paths.

## 6. Data Flow

### 6.1 Biometric vault fill/TOTP/payment

1. Tool validates args and local vault metadata (exact origin host, allowed kind, no secret keys in model args).
2. Tool creates `BiometricConfirmRequest` with item label/kind/action/origin/selector/first-use flag and awaits `BiometricGate.confirm`.
3. Android launches non-exported `BiometricConfirmActivity`; user approves with platform biometric; Keystore signature proves approval; result returns `APPROVED` or a denial outcome.
4. Only on `APPROVED`: read local secret/TOTP in memory (`LocalVault.secretForFill`/`totp`), build POST `/v1/vault/fill` body, send over TLS, remove secret references from local vars immediately, close HTTP response; return only `{filled:boolean}`.
5. Server independently verifies binding (device/session/origin/selector), consumes grant, relays ephemeral value in memory, zeroes buffers, records metadata-only audit/metric; never receives placeholder booleans as proof in place of real platform auth.

### 6.2 Checkout

`checkout_start` → active browser fixed extractor → strict quote parse → store session + capture hash → biometric approval showing captured quote/origin → `CheckoutFlow(APPROVE, biometric=true)` → instruct manual private form/unmount; `checkout_status confirm_manual_purchase` → fresh biometric approval of stored quote → receipt emitted locally (`source=user_confirmed_manual_purchase`) → server sync/handoff optional.

### 6.3 Browser stream

App opens WSS with bearer → server `wsUpgrade` authorizes device/session → conn registered + ready → server lazily opens host stream via HMAC with decrypted profile → server pump every 250 ms requests latest frame and broadcasts validated frame → app renders JPEG. Takeover: app calls existing `startTakeover` (policy/approval + server grant) → grant stored locally → user gestures encoded as input messages with grantId → server `handleStreamMessage` checks grant, validates action, awaits host `/stream/input`, sends `input_ack` only after host succeeds → release/expiry/revoke closes input and server closes host stream, exporting encrypted profile.

### 6.4 FCM wake

Server mutation (job/handoff result, command, webhook, monitor, mail, approval, sync push) calls injected `ChangeNotifier.notify(userId)` → `FcmAwareNotifier` resolves long-poll waiters via `WaiterRegistry.notify` and calls `sendSyncWake` once fire-and-forget → loads devices with push tokens → OAuth2 token (cached) → FCM HTTP v1 data-only `{type:"sync"}` → app `FirebaseMessagingService` ignores content → schedules `CommandWakeWorker` → `CommandPoller.pollOnce(0)` executes pending `command` via same runtime background executor → ack command result; if FCM disabled, 15-min periodic worker does the same while signed in.

### 6.5 Library offline upload

Share/SAF/camera/tool `library_save` → enqueue persisted outbox item (bounds/dedupe) → attempt immediate flush if linked/network → WorkManager flush in background → multipart/JSON to server with `Idempotency-Key` → update item state/remove on success → UI shows queue and retry; server indexes asynchronously and returns item/job.

### 6.6 Meetings

Calendar content trigger/foreground → hook queries next 7 days → idempotent `POST /meetings` keyed by `eventId` (server returns existing or updated meeting) + prepares cited brief → screen displays brief. User checks consent and records/picks audio → streaming multipart upload with consent fields → server queues `transcribe` then `agent` extraction → transcript/decisions/commitments/questions stored; app confirms suggested tasks/memories locally; delete transcript sends DELETE and server purges media/derived files.

## 7. Integrations and Dependencies

- **FCM HTTP v1:** service-account JSON with `client_email`, `private_key`, `project_id`; token endpoint `https://oauth2.googleapis.com/token`; scope `https://www.googleapis.com/auth/firebase.messaging`; uses WebCrypto (`crypto.subtle`) and `fetch`, no new npm dependency. Failure modes: missing/malformed file → startup config error; token exchange failure → no sends, error code `fcm_auth_failed`; invalid/UNREGISTERED token → clear device token and audit; network/5xx → retry up to 2 attempts; all errors metric-counted without message/token logging.
- **Android FCM:** dependency `com.google.firebase:firebase-messaging:24.1.0` pinned in `gradle/libs.versions.toml` (no google-services plugin); disabled when build properties blank. Failure modes: init failure → `PushRegistration` records disabled and keeps fallback; token rotation failure → retry on next foreground; unknown message → ignored.
- **Browser host:** existing Chromium/CDP via `host/workers/browser.ts`; persistent stream one context by default (`BROWSER_MAX_STREAMS` default 1); frames JPEG base64 under 256 KiB; input CDP `Input.dispatchMouseEvent`, `Input.dispatchKeyEvent`, `Input.insertText`; timeout idle 30s; profile encrypted via existing browser profile storage. Failure modes: host unavailable → WSS error `stream_unavailable` and app shows retry; frame too large → host lowers JPEG quality (80→35) and drops duplicated frames; invalid action → 400-ish JSON error, no ack.
- **Host binaries:** `ffmpeg`, `tesseract-ocr`, `tesseract-ocr-eng`, `poppler-utils` installed in Docker image; `Bun.which` readiness check; API adapters for embeddings/transcription use existing env configuration and HTTPS; local Whisper only when `WHISPER_BIN` exists and works; no runtime network install.
- **Android UI/upload:** OkHttp already present; Compose/WorkManager/ActivityResult APIs; `MediaRecorder` minSdk 28; `FileProvider` already declared; `EncryptedSharedPreferences`/`SettingsStore` already present. Failure modes: content URI revoked → mark queue item failed `uri_unavailable`; server 413 → fail `too_large`; auth 401 → pause flush until sign-in.
- **Server routes:** no new runtime dependencies; existing SQLite tables are reused; app Room unchanged.

## 8. Business Rules

- Biometric approval is a hard precondition for every secret read, TOTP generation and payment request; cancellation, timeout, lockout, no biometric hardware and missing enrollment all fail closed. Textual `ctx.ask` can never authorize a secret or payment action.
- The model cannot supply or modify checkout merchant/total/currency/items, approval IDs, secret values or biometric flags. Checkout quote must match the stored capture hash; approval expiry is 15 minutes; pause blocks transitions; no auto-submit or card storage ever.
- Browser stream is read-only until takeover grant; input requires active unexpired grant bound to user+device+session; revoke/expire/release stops input immediately (<1 min requirement satisfied by local expiry check plus server grant check). Forbidden action types are never forwarded. Frame sizes/rates enforced on both host and server; no secrets or vault values in stream frames/logs.
- FCM payload contains only `{"type":"sync"}`; unknown data is ignored; push tokens are per-device and cleared on revoke/sign-out; service-account private key never leaves server memory/file and is never logged.
- Library queue: duplicate idempotency keys collapse to one queued item; max 50 entries, 100 MiB per file, 1 GiB total; failed 4xx entries do not auto-retry forever; deletion removes local file; uploaded content never enters model context/log.
- Meeting audio requires explicit `consent=true` and `consentAt`; no recording without user action; redaction before model as existing server behavior; delete transcript removes derived server files and local temp is deleted immediately; calendar hook only future 7-day events, no past backfill.
- Host local OCR/transcribe report explicit capability errors instead of hanging or returning empty success; API adapters remain explicit when keys configured; status endpoint exposes only readiness booleans/engine names.
- All new side-effecting requests use idempotency keys; server audit entries include action/target/status metadata only, never secrets/bodies/transcripts.

## 9. Error Handling

| Step | Failure | Behavior |
|------|---------|----------|
| FCM config | Missing/invalid `FCM_SERVICE_ACCOUNT_FILE` or legacy key set | Config load fails with explicit code/message naming env variable; no secret content; server does not start with ambiguous FCM config |
| FCM token exchange | Network/non-200/invalid JSON | No retry storm; error code `fcm_auth_failed`, metric `fcm_auth_failures_total`, wake skipped; retry next event/cache refresh |
| FCM send | 404/UNREGISTERED token | Clear token, audit `fcm.invalid_token_removed`, continue other devices; 5xx retry max 2 then count failure |
| Push token route | Empty/too long/invalid | 422 `invalid_push_token`; no DB change; auth/rate-limit errors mapped by existing envelope |
| Stream open | Host unavailable/SSRF disallowed/profile too large | Close WSS with code 1011 or send `{type:"error",code:"stream_unavailable"}` then close; app shows retry, does not crash |
| Stream frame | Oversize/rate exceeded/encode failure | Drop frame and log code only; lower JPEG quality; never send >256 KiB |
| Stream input | No/expired/mismatched grant, paused, forbidden action, host failure | Reject before host or return `error` code (`input_grant_required`, `binding_mismatch`, `input_rejected`, `paused`); send no `input_ack`; audit rejection metadata only |
| Biometric | Denied/cancelled/timeout/no enrollment/lockout | Return denial/error and never call vault/server; UI shows reason; user can retry |
| Vault POST | Server 4xx/5xx/network | Secret references zeroed in finally; return generic `vault_fill_failed` plus code only (no secret/response body echo) |
| Checkout capture | No active page/unsupported/ambiguous/mismatch | Return `quote_not_found`/`quote_ambiguous`/`quote_mismatch`; create no approval; never fall back to model args |
| Checkout approval | Biometric denial/expiry/paused | Apply DENY/EXPIRED/BLOCKED per `CheckoutFlow`; no receipt; no private-form instruction as approved |
| Multipart upload | 413/size/timeout/401 | 413/too large marks failed; 401 stops queue until sign-in; network/5xx retries backoff up to 5 attempts; content URI missing marks failed |
| Meeting notes | No consent/unsupported mime/codec failure/transcribe binary missing | 422 for missing consent, explicit `transcribe_tool_unavailable`/`transcribe_failed`; transcript status failed; temp file deleted |
| Calendar hook | Server offline/404 meeting | Drop silently with code-only log and retry next calendar/foreground wake; never blocks local calendar worker success |
| OCR/transcribe binary missing | `Bun.which` check fails or spawn ENOENT | Job fails with `ocr_tool_unavailable`/`transcribe_tool_unavailable`; status reports ready=false |
| Timeout | Any host job/tool timeout | Existing kill-tree/AbortController; cleanup temp files/dirs in finally; no partial DB state committed as success |

## 10. Security

- **Authn/authz:** device bearer token only; hash comparison existing; push-token route requires authenticated device and updates only `auth.deviceId`; stream WSS requires valid non-revoked device + active session; ephemeral grant check at server and local expiry check app-side; browser input cannot bypass policy pause.
- **Secrets:** FCM service account read from `0600` file, private key only in memory, redacted from logs/config dumps; tokens never returned to app/model; vault secret/TOTP only read after hardware-backed biometric signature; no secret in logs, transcripts, audit, cards, errors, or stream frames; zero/finally clear buffers in host relay remains; app avoids logging request bodies (OkHttp logging interceptor if any must redact auth/multipart).
- **Prompt injection:** fixed DOM capture script not model-supplied; stream forbidden script/evaluate actions; meeting/email/library content stays data; tool schemas reject extra quote/secret args; no tool exposes arbitrary stream or host commands.
- **SSRF/network:** host stream open uses existing browser SSRF/allowlist validators; only host internal HMAC endpoints reachable inside compose; WebSocket upgrade only `/v1/browser/sessions/:id/stream`; no token in query from app.
- **Privacy/retention:** FCM data-only sync hint; no content notification; calendar mirroring bounded future window; meeting media consent mandatory and delete purges; library queue local file deleted after upload/discard; audit metadata only.
- **Android components:** new biometric activity `exported=false`, no deep links, only ID in Intent; FCM service `exported=false` with Firebase intent filter; file URIs via FileProvider; no secrets in saved state or notification.

## 11. Performance

- Browser stream: server pump defaults 2 fps (max 4), reuses latest frame, sends only when `seq` changes; JPEG quality 80→35 to stay ≤256 KiB; per-message rate limit 30/s and per-session one host context by default; idle timeout 30s closes resources and exports profile once.
- FCM: token cached with expiry margin 60s, one fetch per event batch, per-user device loop bounded, data-only payload small; no content DB reads on sender beyond device list.
- Multipart upload: stream request bodies from disk/URI, no full-file byte arrays; queue bounded 50/100MiB/1GiB; WorkManager batches one item per worker run to limit memory; server existing 500 MiB/5GiB quotas stay authoritative.
- Library shows queue/failed without scanning all server items repeatedly; existing paging/search limits unchanged. Mic recording temp file deleted immediately; server async transcribe/index.
- OCR: PDF text extraction first avoids rasterizing when text exists; page cap 50, timeout inherited job limits, output cap existing job limits; Whisper ffmpeg conversion temp cleaned.
- No N+1 additions: browser stream single state map, FCM device query existing `listPushDevices`, calendar event query bounded existing `Calendar.eventsOrNull` horizon and 200-key synced map.

## 12. Observability

- FCM metrics: existing `fcm_sent_total`, `fcm_failed_total`, `fcm_invalid_tokens_removed_total`; add `fcm_auth_failures_total`; audit `device.push_token_updated` metadata only, `fcm.sync_wake` existing.
- Stream metrics: existing stream connection/input counters; add `browser_stream_frames_dropped_total{reason}`, `browser_stream_host_errors_total{code}`, `browser_stream_input_rejected_total{code}`; audit input acceptance/rejection metadata grantId/actionType/sessionId only.
- Vault/checkout audit already exists; ensure biometric outcomes logged as app telemetry counters/audit local? Server audits only grant/fill/payment decisions with metadata, no values; add tool-level log code only (no secret).
- Push wake logs: code-only event `push.wake` with `{hasTypeSync:boolean}` no token/message; worker result code only.
- Queue/meeting/upload logs: item id prefix, origin, mime, size bucket, error code; never filename content/body/transcript. Calendar hook logs event count and error code only.
- Status endpoint: `/v1/status` capability booleans/engines; host `/health` tool readiness booleans; Prometheus `/metrics` retains auth token; no secrets/paths.
- Docs: update `server-personal/README.md` env/config and smoke commands, `.env.example`, and verification evidence file with exact commands/outputs.

## 13. Migrations

- **SQLite:** no schema change required. `devices.push_token` already exists; `PUT /v1/devices/self/push-token` updates it. Browser stream state is in-memory; FCM auth uses config; meetings/library/vault tables already exist. If implementation discovers an unavoidable additive column, add `server-personal/migrations/013_*.sql` (never edit 001–012) with checksum/backup migration path and rollback = previous image + backup; otherwise no migration.
- **Android Room:** no schema change. Calendar synced keys and push token metadata use existing DataStore `SettingsStore` extras. Library outbox is a versioned JSON file `filesDir/server-library-outbox.json`; rollback is deletion/ignore of the file.
- **Config migration:** replacing `FCM_SERVER_KEY_FILE` with `FCM_SERVICE_ACCOUNT_FILE` is documented in `.env.example`/README; deployment backup covers data only, no plain secrets. Rollback deploys previous image/backup as spec §12.
- **Ordering:** server Task 1/2/6 before app Tasks 5/7/8/9 integration; app biometric/checkout can proceed in parallel with host/Docker; docs task last after all code.

## 14. Implementation Steps

### Task 1 — FCM HTTP v1 authentication and device push-token lifecycle

**Files:**
- Modify: `server-personal/src/shared/config.ts`, `server-personal/src/fcm/send.ts`, `server-personal/src/routes/devices.ts`, `server-personal/src/server/main.ts`, `server-personal/src/routes/sync.ts` (remove direct wake call), `server-personal/src/routes/commands.ts` (remove direct wake call), `server-personal/src/observability/status.ts`, `server-personal/.env.example`, `server-personal/README.md`.
- Create: `server-personal/src/fcm/auth.ts`, `server-personal/src/fcm/notify.ts`.
- Tests: modify `server-personal/test/fcm.test.ts`, `server-personal/test/devices.test.ts`, `server-personal/test/configCapabilities.test.ts`; create `server-personal/test/fcmAuth.test.ts`.

**Interfaces:**
- Consumes: `devices` table/auth `AuthInfo`, existing `ChangeNotifier` seam `server/main.ts:85-118,156`, existing `notify` call sites (`jobs/handoffResult.ts:90,145`, sync/commands/webhooks/monitors/mail/approvals), direct `sendSyncWake` calls at `routes/sync.ts:52` and `routes/commands.ts:48` (to remove), zero-dependency Bun WebCrypto/fetch.
- Produces: `FcmTokenProvider`, `parseServiceAccount`, `PUT /v1/devices/self/push-token`, config fields `fcmServiceAccountFile/fcmProjectId/fcmEndpoint/fcmTokenUrl`, `FcmAwareNotifier` default notifier in `createServer`.

#### Step 1.1 — Write failing FCM/device tests
- **What:** Add tests: config rejects legacy key env and accepts service-account file with 0600 permissions; `createServiceAccountTokenProvider` signs RS256 JWT with expected `iss/scope/aud/exp` and sends form assertion to fake token endpoint, caches token until 60s before expiry, maps non-200 to `fcm_auth_failed`; `sendSyncWake` sends data-only sync to each pushed device with OAuth bearer and clears invalid token; `FcmAwareNotifier.notify` resolves `WaiterRegistry` waiters and calls injected wake once, wake failure is swallowed/logged code-only without breaking notify; sync/commands/handoff paths trigger exactly one wake through notifier (no direct double call); `PUT /v1/devices/self/push-token` updates only caller device, clears on null, rejects >4096/422 and unauthenticated, audits metadata-only.
- **Where:** `server-personal/test/fcmAuth.test.ts`, `server-personal/test/fcm.test.ts`, `server-personal/test/devices.test.ts`, `server-personal/test/configCapabilities.test.ts`.
- **How:** Use existing temp DB/fixture helpers; inject fake fetch/tokenProvider/clock and fake wake callback into `FcmAwareNotifier`; assert handoff/command mutation without injected custom notifier triggers one wake through default notifier and waiter; no secret/JWT appears in logs/audit; example assertion:
  ```ts
  const res = await putDevicePushToken(ctx, token, { pushToken: "new-token" });
  expect(res.status).toBe(200);
  expect(deviceRow.push_token).toBe("new-token");
  expect(auditRows.at(-1)?.action).toBe("device.push_token_updated");
  expect(JSON.stringify(auditRows)).not.toContain("new-token");
  ```
- **Why:** Locks auth correctness and token rotation before changing runtime behavior.
- **Dependencies/Impacts:** Needs existing fake/test DB helpers; no app change.
- **Validation:** Run `cd server-personal && bun test test/fcmAuth.test.ts test/fcm.test.ts test/devices.test.ts test/configCapabilities.test.ts`; new tests fail before implementation.

#### Step 1.2 — Implement FCM auth, push route and wake hooks
- **What:** Implement config validation (reject `FCM_SERVER_KEY`/`FCM_SERVER_KEY_FILE` with explicit error; read service account file and redact key), WebCrypto RS256 JWT provider with cache/refresh, HTTP v1 bearer send, device push route, and `FcmAwareNotifier`. In `createServer`, set default notifier to `new FcmAwareNotifier(new WaiterRegistry(), userId => sendSyncWake(db, config, userId, {metrics}), logger)` after config/db are available; keep `opts.notifier` override behavior for tests. Remove the direct `sendSyncWake` calls in `routes/sync.ts:52` and `routes/commands.ts:48` so existing `notifier.notify` call sites are the single wake path and no mutation double-wakes. Remove legacy bearer path; update `.env.example` to `FCM_SERVICE_ACCOUNT_FILE=/run/secrets/fcm-service-account.json` placeholder and README instructions.
- **Where:** files listed in Files; keep `sendSyncWake` signature compatible; add `fcm_auth_failures_total` metric.
- **How:** `crypto.subtle.importKey("pkcs8", der, {name:"RSASSA-PKCS1-v1_5", hash:"SHA-256"}, false, ["sign"])`, base64url JWT header/payload, POST form token request, store `{token, expiresAtMs}`, refresh when `nowMs >= expiresAtMs - 60_000`; all fetch errors mapped to typed code; token/assertion never logged. `FcmAwareNotifier.notify` calls inner notify synchronously then starts wake asynchronously with `void wake(userId).catch(err => log code only)`; wait delegates to inner. Device route validates body object and uses `authenticate` result deviceId; clear sets empty string/null consistent with schema and existing `listPushDevices` filter.
- **Why:** Real FCM HTTP v1 cannot use server key; rotation prevents lost/leaked device wakes; routing through the existing notifier seam covers handoff/job results and other mutations without duplicate wake calls.
- **Dependencies/Impacts:** Config tests/docs must update; `.env` operators switch to service account file.
- **Validation:** Run `cd server-personal && bun test test/fcmAuth.test.ts test/fcm.test.ts test/devices.test.ts test/configCapabilities.test.ts test/sync.test.ts test/commands.test.ts && bun test`; expect all pass (0 fail) and no secret in test log snapshots.

### Task 2 — Host↔server persistent browser stream bridge

**Files:**
- Modify: `server-personal/src/browser/stream.ts`, `server-personal/src/server/main.ts`, `server-personal/src/host/main.ts`, `server-personal/src/host/workers/browser.ts`, `server-personal/src/jobs/internalClient.ts`, `server-personal/src/browser/profiles.ts` (use existing profile helpers; adjust only if export helper missing), `server-personal/src/routes/browser.ts` (close/wipe on revoke/delete), `server-personal/src/shared/config.ts` (`browserMaxStreams`, `browserStreamFps`).
- Create: `server-personal/src/browser/streamBridge.ts`.
- Tests: create `server-personal/test/browserStreamBridge.test.ts`, `server-personal/test/hostStream.test.ts`; update `server-personal/test/browserTakeover.test.ts`.

**Interfaces:**
- Consumes: existing HMAC internal client `jobs/internalClient.ts:1-120`, host runner/browser worker `host/workers/browser.ts:537`, stream validation/StreamHub `browser/stream.ts`, session profile helpers `getBrowserProfile`/`saveBrowserProfile`/`wipeBrowserProfile` in `browser/profiles.ts:35-72`, and `browser/worker.ts` job validation rules.
- Produces: internal host endpoints `/internal/browser/stream/{open,frame,input,close}`; server `HostStreamBridge` class `open(session)`, `pump(sessionId)`, `input(sessionId, action)`, `close(sessionId)`; WSS `frame` messages and host-verified `input_ack`/`error`.

#### Step 2.1 — Write failing bridge and host stream tests
- **What:** Add fake HostStreamBridge tests: WSS connection receives `ready` then at least one valid frame broadcast; input without grant/expired/mismatched device returns error and host input not called; input with active grant and valid action reaches host then `input_ack` emitted; forbidden `script/evaluate/download` action rejected; frame >256KiB/oversize dims dropped; session DELETE/revoke closes stream and exports profile; host stream fake CDP supports click/type/key/scroll and closes on idle. Test idempotent close and no token in logs.
- **Where:** `server-personal/test/browserStreamBridge.test.ts`, `server-personal/test/hostStream.test.ts`, `server-personal/test/browserTakeover.test.ts`.
- **How:** Use existing server test harness with fake host/internal client and fake BrowserEngine; example:
  ```ts
  const sent = await connectAndRead(serverUrl, token, sessionId);
  expect(sent[0].type).toBe("ready");
  const frame = await nextFrame(ws);
  expect(frame.width).toBeLessThanOrEqual(1920);
  await ws.send(JSON.stringify({ type: "input", grantId: expiredGrant, action: { type: "click", x: 10, y: 10 } }));
  expect((await nextMessage(ws)).code).toBe("input_grant_required");
  expect(hostInputs).toHaveLength(0);
  ```
- **Why:** The current server acks input without executing and never emits frames; tests pin actual delivery and rejection semantics.
- **Dependencies/Impacts:** Existing stream tests may assume read-only ack/ready; update expected messages.
- **Validation:** Run `cd server-personal && bun test test/browserStreamBridge.test.ts test/hostStream.test.ts test/browserTakeover.test.ts`; new tests fail before implementation.

#### Step 2.2 — Implement host stream session, server pump and input dispatch
- **What:** Add host `StreamSession` manager (single active stream default, `ChromiumStreamEngine` using existing CDP connection: navigate to site with storageState, capture JPEG frames at ≤2fps, map allowed actions to CDP input/JS focus, reject forbidden types, close and export cookies/storage on close/idle). Add host HTTP endpoints with HMAC verification and body limits, internal client methods. Add server `HostStreamBridge`: decrypt profile on open with `getBrowserProfile`, pump frames loop per session with seq dedupe/backpressure, broadcast via `StreamHub`, await host input before ack, close/export on last client/session revoke/DELETE/idle using `saveBrowserProfile` on normal close and `wipeBrowserProfile` on revoke/forget, wire `handleStreamMessage` `onInput` and `main.ts` websocket open/message/close; map failures to `error` messages/codes. Update `status.ts` browserStream readiness.
- **Where:** files listed in Files; reuse `validateStreamFrame`, `validateStreamInputAction`; never expose host port; no token in log.
- **How:** server `HostStreamBridge` keeps `Map<sessionId,{hostStreamId,pumping,profileLoaded}>`; frame pump abortable with session; only broadcast when `seq` changes and byte size ≤ `MAX_STREAM_FRAME_BYTES`; host validates all action bounds again; cleanup in `finally`; audits metadata only.
- **Why:** Completes F9 acceptance "takeover pelo celular funciona" with real frame/input path and keeps host internal.
- **Dependencies/Impacts:** Requires Task 1? No, independent; Task 5 app client consumes this; existing browser job worker remains unchanged for non-stream jobs.
- **Validation:** Run `cd server-personal && bun test test/browserStreamBridge.test.ts test/hostStream.test.ts test/browserTakeover.test.ts test/browserSessions.test.ts test/host.test.ts && bun test`; expect all pass.

### Task 3 — Platform biometric gate for vault fill, TOTP, payment and local fill

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/vaultgate/BiometricGate.kt`, `app/src/main/java/com/past9/phoneaos/vaultgate/BiometricKey.kt`, `app/src/main/java/com/past9/phoneaos/vaultgate/BiometricConfirmActivity.kt`.
- Modify: `app/src/main/AndroidManifest.xml`, `app/src/main/java/com/past9/phoneaos/tools/AdvancedServerTools.kt`, `app/src/main/java/com/past9/phoneaos/tools/LocalVaultTools.kt`, `app/src/main/java/com/past9/phoneaos/tools/ServerRev2Tools.kt`, `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt`, `app/src/main/res/values/strings.xml` (+ locale folders for new strings), `app/src/main/java/com/past9/phoneaos/agent/AppKnowledge.kt` and `SettingsGuide.kt` only for changed behavior/notes.
- Tests: create `app/src/test/java/com/past9/phoneaos/vaultgate/BiometricGateTest.kt`; modify `VaultFillToolTest`, `VaultTotpToolTest` (create if absent), `VaultPaymentRequestTest`, `ServerRev2ToolsTest`, `LocalVaultAutofillTest`, `VaultGateLogicTest`. Do not modify `VaultGateKey.kt` or `agent_vault_gate_v1`.

**Interfaces:**
- Consumes: Keystore signing pattern copied/adapted from `VaultGateKey.kt:16-50` and `VaultGateActivity.kt:82-114` but bound to new alias `agent_server_gate_v1`; `ToolContext.ask` remains for non-secret approvals only; `LocalVault.secretForFill/totp/hasConsent/grantConsent`.
- Produces: `BiometricKey` (`ALIAS="agent_server_gate_v1"`, `exists/create/publicKey/signer/delete`), `BiometricGate`/`BiometricConfirmRequest`/`BiometricOutcome`, `AndroidBiometricGate`, `FakeBiometricGate`; tool constructors accept `BiometricGate`; `ServerRev2Tools.advanced(link, local, biometric)`.

#### Step 3.1 — Write failing biometric/vault tool tests
- **What:** Tests: fake `DENIED`/`CANCELLED`/`UNAVAILABLE`/`LOCKED_OUT` returns denial and route/local secret/totp functions are never called; `APPROVED` fills only whitelisted response `{filled:boolean}` and sends `biometric=true` only after approval; first-use origin consent shown in request details and only recorded after approval; no secret/TOTP code appears in request title/details; payment request denial never POSTs; activity/request map removes pending request on timeout/destroy; model args containing secret keys still rejected.
- **Where:** test files listed in Files; use `ServerRoute` fake/OkHttp MockWebServer if needed; example:
  ```kotlin
  val gate = FakeBiometricGate(BiometricOutcome.DENIED)
  val tool = VaultFillTool(route, local, gate)
  val out = tool.run(json("itemId" to "i1", "origin" to origin, "selector" to "#pw", "browserSessionId" to "s1"), Ctx())
  assertEquals("biometric_denied", out.optString("error"))
  assertEquals(0, route.calls.size)
  ```
- **Why:** Pins the trust boundary and prevents textual fallback regressions.
- **Dependencies/Impacts:** None; tests fail before implementation.
- **Validation:** Run `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.tools.VaultFillToolTest" --tests "com.past9.phoneaos.tools.VaultTotpToolTest" --tests "com.past9.phoneaos.tools.VaultPaymentRequestTest" --tests "com.past9.phoneaos.vaultgate.BiometricGateTest"`; targeted tests fail as expected.

#### Step 3.2 — Implement non-exported biometric activity and wire tools
- **What:** Implement `BiometricGate` + pending request registry; create `BiometricKey` with new Keystore alias `agent_server_gate_v1` (EC P-256, strong-biometric per-use auth, invalidation on enrollment; reuse KeyGenParameterSpec logic but never touch `VaultGateKey`/`agent_vault_gate_v1`). Add exported=false `BiometricConfirmActivity` using platform `BiometricPrompt` with `BIOMETRIC_STRONG` and `BiometricKey` CryptoObject signing a constant proof, handling API 28+ (`BiometricPrompt` available minSdk 28; check `BiometricManager.canAuthenticate` for API 29+/30+ with safe prompt-error mapping on 28); complete outcomes on callback/cancel/destroy/timeout. Update manifest. Change `VaultFillTool`, `VaultTotpTool`, `VaultPaymentRequestTool`, `LocalVaultTools` to require `BiometricGate`; remove `ctx.ask` secret approvals and hard-coded biometric assertions; return only metadata; inject `AndroidBiometricGate(app)` in `AgentRuntime.kt:577` and local tools factory. Add strings for title/details/error labels; keep details free of secret values. Update AppKnowledge/SettingsGuide notes for biometric-gated vault behavior without adding tool names unless names change.
- **Where:** files listed in Files; ensure `LocalVault.secretForFill` only called after approval; wipe local secret vars as much as Kotlin permits (don't retain in sessions/logs).
- **How:** `BiometricConfirmActivity` receives only ID; registry holds `CompletableDeferred<BiometricOutcome>`; activity calls `BiometricKey.signer()` and creates `BiometricKey` only if absent under alias `agent_server_gate_v1`, invokes `BiometricPrompt.authenticate(CancellationSignal, CryptoObject(signature))`; signature over fixed challenge; approval only after signature completes; no textual question fallback; if software-only/no enrollment return UNAVAILABLE/LOCKED_OUT. `BiometricGateTest` asserts computer alias is not created/deleted/altered and pending map cleans on timeout/destroy; existing `VaultGateLogicTest` remains green.
- **Why:** Satisfies spec §17.10 and removes spoofable model-side assertion.
- **Dependencies/Impacts:** Checkout Task 4 reuses same gate; UI minimal sheet shows context.
- **Validation:** Run Task 3 targeted command above; expect all pass. Run `python scripts/check-translations.py` if new strings added; expect 0 problems.

### Task 4 — Page-captured checkout quote and biometric approval

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/checkout/CheckoutCapture.kt` (fixed JS + parser/hash + `CheckoutCaptureSource`/`LocalCheckoutCapture`/`RemoteCheckoutCapture`/`FakeCheckoutCapture`), `app/src/test/java/com/past9/phoneaos/checkout/CheckoutCaptureTest.kt`.
- Modify: `app/src/main/java/com/past9/phoneaos/server/RemoteBrowserBackend.kt` (add public `captureCheckout(): JSONObject?` fixed-script helper, not on `BrowserBackend`), `app/src/main/java/com/past9/phoneaos/tools/CheckoutTools.kt`, `app/src/main/java/com/past9/phoneaos/checkout/CheckoutSessions.kt` (remove model `parseQuote` path; keep `hasSecretArg`/`totalLine`), `CheckoutFlow.kt`, `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (inject capture source/gate), `AppKnowledge.kt`/`SettingsGuide.kt` updates for checkout rules.
- Tests: modify `CheckoutToolsTest`, `CheckoutFlowTest`, `RemoteBrowserBackendTest`; extend `CheckoutCaptureTest`.

**Interfaces:**
- Consumes: `BrowserService.await` + `BrowserEngine.evalRaw` (`BrowserTools.kt:25-65`, `BrowserEngine.kt:497`) for local pages; `RemoteBrowserBackend` existing script job (`browser/worker.ts:35-117`) for remote pages; `BiometricGate` from Task 3, `CheckoutFlow` (`currentStage`/`currentQuote`/`apply`), `CheckoutQuotes.hasSecretArg`.
- Produces: `CheckoutCaptureSource.capture(): JSONObject?`; `LocalCheckoutCapture`, `RemoteCheckoutCapture`, `FakeCheckoutCapture`; `RemoteBrowserBackend.captureCheckout(): JSONObject?`; `CheckoutCapture.captured(page): CheckoutCaptureResult`; `checkout_start` schema with no fields; checkout approval carries capture metadata/origin and `QUOTE_CAPTURED` forces `biometricConfirmed=false`; `CONFIRM_MANUAL_PURCHASE` requires fresh `biometric=true` argument.

#### Step 4.1 — Write failing capture and approval tests
- **What:** Tests: JSON-LD structured quote parses exact minor units/currency/items and origin/hash; visible `[data-checkout-total]` parses; conflicting totals/ambiguous separators/missing merchant/item-sum mismatch return error; `checkout_start` with `merchant`/`total_cents`/`where` returns `quote_must_be_captured` without capture call; happy path calls fake capture source, asks biometric with exact captured text, on `APPROVED` reaches manual private form, on `DENIED`/`CANCELLED` does not reach it; `QUOTE_CAPTURED` stores `biometricConfirmed=false`; confirm manual purchase calls `flow.apply(CONFIRM_MANUAL_PURCHASE, biometric=true)` only after fresh gate approval and emits receipt only then; remote capture posts fixed single script action, not model args; local capture uses `BrowserEngine.evalRaw` with `CheckoutCapture.JS`.
- **Where:** `CheckoutCaptureTest.kt`, `CheckoutToolsTest`, `CheckoutFlowTest`, `RemoteBrowserBackendTest`.
- **How:** Use `FakeCheckoutCapture` returning fixture JSON; fake biometric gate; assert parser values exact (`"1.234,56"` BRL = 123456 cents; `"$1,234.56"` USD = 123456; `"500"` JPY = 500) and hash stable; example:
  ```kotlin
  val out = CheckoutStartTool(policy, store, FakeCheckoutCapture(page), FakeBiometricGate(BiometricOutcome.DENIED)).run(JSONObject(), Ctx())
  assertEquals("checkout_declined", out.optString("error"))
  val session = store.get(out.optString("id"))
  assertEquals(Stage.BLOCKED, session?.currentStage ?: Stage.FILL)
  ```
- **Why:** Prevents model-invented totals and fake `biometric=true` before wiring.
- **Dependencies/Impacts:** Existing `CheckoutFlow`/tools tests use model quote; update them to captured quote fixtures.
- **Validation:** Run `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.checkout.CheckoutCaptureTest" --tests "com.past9.phoneaos.tools.CheckoutToolsTest" --tests "com.past9.phoneaos.checkout.CheckoutFlowTest" --tests "com.past9.phoneaos.server.RemoteBrowserBackendTest"`; tests fail before implementation.

#### Step 4.2 — Implement fixed DOM capture, strict parser and biometric approval
- **What:** Add fixed read-only JS capture + Kotlin strict parser/money normalization/JSON-LD/visible fallback/DOM hash; implement `LocalCheckoutCapture` using `BrowserService.await` + `BrowserEngine.evalRaw` and `RemoteBrowserBackend.captureCheckout()` using one fixed script action parsed from job result (do not change `BrowserBackend` interface or claim a local implementation); errors mapped to `quote_not_found/quote_unsupported/quote_ambiguous/quote_mismatch`. Remove quote fields from `checkout_start` schema (empty object, `additionalProperties:false`); reject extra args; capture via injected `CheckoutCaptureSource`; include origin/pageUrl/capturedAt/hash in session/approval metadata. Replace `ctx.ask` in start and `confirm_manual_purchase` with `BiometricGate.confirm` showing merchant/total/currency/origin/items; map outcomes to `flow.apply(DENY)`/denied error per flow. Update `CheckoutFlow.apply`: `QUOTE_CAPTURED` sets `biometricConfirmed=false`; `CONFIRM_MANUAL_PURCHASE` requires explicit fresh `biometric=true` argument and only then transitions to DONE; `CheckoutFlowTest` covers old-stored-approval-without-fresh-biometric stays MANUAL_PURCHASE. Keep no auto-submit/no card data. Return instructions including captured origin and approval state. Update AppKnowledge/docs tool descriptions.
- **Where:** files listed in Files. Ensure UI card/private form remains the only payment completion path; no raw secret/payment field handling added.
- **How:** `CheckoutCapture.JS` queries JSON-LD scripts (parse safely), data attributes and visible total candidates without clicking/submitting; parser handles currency symbols/codes and separators deterministically; reject if candidates disagree or total <=0; origin from `location.origin`; hash canonical JSON. Wire `CheckoutTools.all` in `AgentRuntime` with capture source choosing remote when remote browser flag/session active, else local; wire `BiometricGate` from Task 3; update `CheckoutSessions`/`CheckoutQuotes` to delete `parseQuote` and compile callers/tests against captured fixtures.
- **Why:** Closes critical checkout spoofing gap and satisfies spec manual-purchase/biometric acceptance, including fresh approval at manual confirmation.
- **Dependencies/Impacts:** Needs Task 3's `BiometricGate`; remote capture requires existing remote browser job script validation (no server change); `CheckoutFlowTest`/`CheckoutToolsTest` fixtures updated; app tests/strings/knowledge gates.
- **Validation:** Run Task 4 targeted command above; expect all pass. Run `PromptCoverageTest`, `SettingsGuideTest` if descriptions changed.

### Task 5 — App remote browser stream client and takeover UI

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/server/RemoteBrowserStream.kt`, `app/src/test/java/com/past9/phoneaos/server/RemoteBrowserStreamTest.kt`.
- Modify: `app/src/main/java/com/past9/phoneaos/server/RemoteBrowserBackend.kt` (default registry inputSender + `companion object { fun wired(link: ServerLink): RemoteBrowserBackend }`), `app/src/main/java/com/past9/phoneaos/server/ServerClient.kt` (optional base URL/ws helper or no change), `app/src/main/java/com/past9/phoneaos/ui/screens/RemoteBrowserScreen.kt` (stream detail/takeover UI/gestures; use wired backend at lines 144,159), `app/src/main/java/com/past9/phoneaos/tools/ServerRev2Tools.kt` (use wired backend at line 47), `app/src/main/java/com/past9/phoneaos/tools/BrowserTools.kt` (remote tool construction lines 37-50 uses wired backend), `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` if backend construction exists, `strings.xml` + locales, `AppKnowledge.kt`/`SettingsGuide.kt`/`docs/features.md`, `assist/ScreenContext.kt` if screen capabilities change.
- Tests: extend `RemoteBrowserBackendTest`; add Compose semantics test if existing screenshot/UI pattern (`RemoteBrowserScreenTest`).

**Interfaces:**
- Consumes: server WSS contract §5.2 (Task 2), existing `startTakeover`/`stopTakeover`/`RemoteTakeoverGrants`, `ServerLink` URL/token, `RemoteBrowserBackend.inputSenderForTest`.
- Produces: `RemoteBrowserStream`/`RemoteStreamState`/`RemoteStreamFrame`, `OkHttpRemoteBrowserStream`, `RemoteBrowserStreamRegistry`, `RemoteBrowserBackend.wired(link)` reused by all production constructors, `RemoteBrowserBackend.sendTakeoverInput` production path; UI route/state for frame/takeover.

#### Step 5.1 — Write failing stream client/backend/UI tests
- **What:** Tests with MockWebServer WebSocket: connect uses `Authorization: Bearer` header and `wss/ws` URL derived from base URL, never query token; ready sets state; valid frame decodes JPEG dimensions/size; oversize frame/bad base64 closes/ignores with error; input before grant/expired/binding mismatch returns expected error without WebSocket send; active grant sends input JSON and resolves on `input_ack`; server error rejects with code; registry routes `RemoteBrowserBackend.sendTakeoverInput` when inputSender null; release/expiry clears grant and stops sending; screen shows stream/read-only/takeover controls (`Assumir controle`, `Liberar`) and forget still works.
- **Where:** test files listed in Files.
- **How:** Use MockWebServer WebSocketListener to script messages; fake clock for grant expiry; Compose test with fake stream state; example:
  ```kotlin
  stream.connect("sess-1")
  assertEquals("/v1/browser/sessions/sess-1/stream", server.takeRequest().path)
  assertEquals("Bearer t", server.takeRequest().getHeader("Authorization"))
  stream.sendInput(...) // no grant -> InputGrantRequired before any ws frame
  ```
- **Why:** Ensures client obeys server grant/WSS privacy and gives UI a testable state machine.
- **Dependencies/Impacts:** Server Task 2 supplies actual frames/input; app tests can use MockWebServer independently.
- **Validation:** Run `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.server.RemoteBrowserStreamTest" --tests "com.past9.phoneaos.server.RemoteBrowserBackendTest"`; tests fail before implementation.

#### Step 5.2 — Implement OkHttp WebSocket stream, registry wiring and takeover UI
- **What:** Implement OkHttp WebSocket client (Authorization header, state flow, frame validation/decoding, ping/pong, close-code mapping, sendInput with ack correlation using grantId/actionType), registry methods, production `RemoteBrowserBackend.inputSender` fallback via registry and `RemoteBrowserBackend.wired(link)` factory. Replace direct `RemoteBrowserBackend(link)` at `ServerRev2Tools.kt:47`, `RemoteBrowserScreen.kt:144,159`, and `BrowserTools.kt:37-50` with `wired(link)`; update `AgentRuntime` only if it also constructs a backend. Update screen: session detail with frame bitmap (decode JPEG off main thread/with caching), connection status/error/retry, takeover button calling existing start/stop (via backend/tools), gesture mapping with coordinate clamp, ephemeral text input/key buttons, auto-release timer at grant expiry, disconnect on dispose/back, keep session list/forget. Do not route manual secret entry through model/tools; add security note. Update strings/knowledge/ScreenContext/features.
- **Where:** files listed in Files; no new model tool names are required (existing browser_session/takeover tools stay), but tool/runtime descriptions updated if UI behavior changes.
- **How:** Use OkHttpClient from ServerClient (or shared) `newWebSocket(request, listener)`; map `ready`→Live(readOnly=true), frames→Live with latest frame, input messages only enqueued when `RemoteTakeoverGrants.active(now)!=null`; each input has grantId; on `input_ack` resolve pending; close codes 4401/4408 surface closed reason and clear grant; Compose uses `ImageBitmap` with Canvas pointerInput/scroll; text field state cleared after send and not saved. `RemoteBrowserBackend.wired(link)` creates backend with `inputSender = { sessionId, grantId, action -> RemoteBrowserStreamRegistry.sendInput(...) }`; `RemoteBrowserScreen` owns/attaches stream lifecycle and passes same wired backend.
- **Why:** Closes remote takeover high gap without introducing new model input capability.
- **Dependencies/Impacts:** Task 2 server stream; Task 3/4 biometric gate not needed here; strings/locale checks.
- **Validation:** Run Task 5 targeted commands above and `python scripts/check-translations.py`; expect pass.

### Task 6 — Host OCR/transcribe real toolchain, Docker image and status readiness

**Files:**
- Modify: `server-personal/src/host/workers/ocr.ts`, `server-personal/src/host/workers/transcribe.ts`, `server-personal/src/host/main.ts` (health tools), `server-personal/Dockerfile`, `server-personal/docker-compose.yml` (env/health check), `server-personal/.env.example`, `server-personal/src/shared/config.ts` (OCR/Whisper binary env defaults), `server-personal/src/observability/status.ts`.
- Tests: create `server-personal/test/hostOcrTranscribe.test.ts`; update `server-personal/test/host.test.ts`, `configCapabilities.test.ts`.

**Interfaces:**
- Consumes: existing job limits (`getJobLimits`), HMAC host runner, `Bun.spawn`, `TRANSCRIBE_ENGINE`/API config, job types `ocr`, `transcribe`.
- Produces: `extractOcrText(input, deps)` PDF-first pipeline; `LocalWhisperAdapter` ffmpeg pre-step + binary check; capability readiness helper `detectHostTools(deps)` used by `/health`; `/v1/status` booleans.

#### Step 6.1 — Write failing OCR/transcribe/status tests
- **What:** With fake spawn/which: PDF with text runs `pdftotext` and skips tesseract; scanned PDF runs `pdftoppm` pages then tesseract per page (max 50 pages) and concatenates; image runs tesseract with configured language; missing binary returns `ocr_tool_unavailable`; local Whisper runs ffmpeg wav 16k mono then whisper args and cleans temp, missing ffmpeg/whisper returns `transcribe_tool_unavailable`; API adapter remains used for `engine=api`; `/health` tools booleans and `/v1/status` capabilities reflect fake readiness without exposing paths/secrets; Dockerfile build test asserts package install lines? Use file text test in test suite or separate check.
- **Where:** test files listed in Files.
- **How:** Inject fake `spawn` and `which`; assert argv includes expected flags and no shell; assert timeout/cleanup removes temp; example:
  ```ts
  const calls = fakeSpawn.calls;
  expect(calls[0].cmd).toBe("ffmpeg");
  expect(calls[0].args).toContain("16000");
  expect(calls[1].cmd).toBe("whisper");
  expect(cleaned).toContain(tmpWav);
  ```
- **Why:** Current image lacks binaries and code lacks PDF/ffmpeg stages; tests pin explicit capability behavior.
- **Dependencies/Impacts:** None outside host status; test runner may need fake spawn types.
- **Validation:** Run `cd server-personal && bun test test/hostOcrTranscribe.test.ts test/host.test.ts test/configCapabilities.test.ts`; tests fail before implementation.

#### Step 6.2 — Implement toolchain stages, Docker packages and capability reporting
- **What:** Refactor `ocr.ts`/`transcribe.ts` to use injectable spawn/which, bounded output, timeouts and temp cleanup; implement PDF text-first and image page fallback, ffmpeg conversion for local Whisper, typed errors; add `detectHostTools` with `Bun.which` (cached, no paths exposed externally), include in host `/health` and server `/v1/status` capabilities. Update Dockerfile apt install line (`apt-get update && apt-get install -y --no-install-recommends chromium ca-certificates ffmpeg tesseract-ocr tesseract-ocr-eng poppler-utils && rm -rf /var/lib/apt/lists/*`), compose env/healthcheck only if needed, `.env.example` (`OCR_LANG=eng`, comments for `WHISPER_BIN` mount and API keys; no real secrets), README commands. Keep image default API adapter when configured; local Whisper document mount.
- **Where:** files listed in Files; no runtime npm packages; no host public port.
- **How:** `extractOcrText` chooses based on mime/extension/first bytes; `spawnCollect` with timeout and kill tree; page count cap 50; `LocalWhisperAdapter` creates temp wav, checks `Bun.which(WHISPER_BIN)`/`ffmpeg`, runs with existing args after wav; on nonzero map typed error; status returns booleans only.
- **Why:** Makes spec §17.8/§17.3 OCR/transcription executable in deployed image and failures explicit.
- **Dependencies/Impacts:** Docker build network needed; no change to job payload/API; tests fake binaries.
- **Validation:** Run `cd server-personal && bun test test/hostOcrTranscribe.test.ts test/host.test.ts test/configCapabilities.test.ts && bun test`; expect pass. Optionally `docker build server-personal` and assert image has `/usr/bin/ffmpeg`, `/usr/bin/tesseract`, `/usr/bin/pdftotext` (documented as not run in this session unless executed).

### Task 7 — Optional app FCM wake and fallback command polling

**Files:**
- Modify: `gradle/libs.versions.toml` (add `firebase-messaging = "24.1.0"`), `app/build.gradle.kts` (dependency + BuildConfig optional `FIREBASE_*` properties), `app/src/main/AndroidManifest.xml` (service), `app/src/main/java/com/past9/phoneaos/server/ServerLink.kt` (update push token), `app/src/main/java/com/past9/phoneaos/server/ServerClient.kt` (push request), `app/src/main/java/com/past9/phoneaos/handoff/Handoffs.kt` (extract reusable command executor or expose wake hook), `app/src/main/java/com/past9/phoneaos/App.kt` (wake hub/init/cancel on signOut), `app/src/main/java/com/past9/phoneaos/system/WorkService.kt` or new worker registration for `CommandWakeWorker`/`CommandPollWorker`, strings only if UI needed.
- Create: `app/src/main/java/com/past9/phoneaos/server/PushRegistration.kt`, `PushWakeService.kt`, `PushWakeHandler.kt`, `CommandWakeWorker.kt`.
- Tests: create `PushWakeHandlerTest.kt`, `PushRegistrationTest.kt`; update `ServerClientTest`, `CommandPollerTest`, `ServerAndAutonomySurfacesTest`.

**Interfaces:**
- Consumes: `Handoffs.kt:45-48` executor logic, `CommandPoller.pollOnce(0)`, `HandoffInbox.check(0)`, `ServerLink.updatePushToken`/new device route Task 1, optional `FirebaseOptions`.
- Produces: optional `PushWakeService`, `PushRegistration.register(context)`, `PushWakeHandler.onWake(context)`, `PushWakeHandler.ensureFallback(context)`; `ServerClient.updatePushToken(base, token, pushToken)`; `PUT /v1/devices/self/push-token` client call.

#### Step 7.1 — Write failing wake/token tests
- **What:** Tests: `ServerClient.updatePushToken` sends PUT body/route/auth and maps errors; `PushRegistration` calls update only when token changed/signed-in, clears on signOut, handles blank Firebase config as disabled; `PushWakeHandler` schedules worker for `{type:"sync"}` and ignores other data; worker with fake poller executes one poll and acks expired/done using existing semantics; fallback periodic work enqueued when disabled/config-linked and cancelled on sign-out; wake never posts notification/content text; no token/message content logged.
- **Where:** test files listed in Files; use Robolectric for context/WorkManager if existing test pattern or pure handler with injected deps.
- **How:** Make `PushWakeHandler` mostly pure with `WakeScheduler` interface/fake; example:
  ```kotlin
  val scheduled = FakeWakeScheduler()
  PushWakeHandler.handleData(mapOf("type" to "sync", "title" to "secret"), scheduler = scheduled, link = fakeLink)
  assertEquals(1, scheduled.count)
  assertEquals(null, scheduled.lastText)
  ```
- **Why:** Prevents content leakage and validates token rotation/wake path without needing real FCM.
- **Dependencies/Impacts:** Task 1 route/config contract; no Firebase runtime needed for unit tests.
- **Validation:** Run `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.server.PushWakeHandlerTest" --tests "com.past9.phoneaos.server.PushRegistrationTest" --tests "com.past9.phoneaos.server.ServerClientTest" --tests "com.past9.phoneaos.server.CommandPollerTest"`; tests fail before implementation.

#### Step 7.2 — Implement optional FCM service, token registration and workers
- **What:** Add `firebase-messaging` dependency and Gradle optional BuildConfig properties (`firebaseApplicationId`, `firebaseProjectId`, `firebaseGcmSenderId`, `firebaseApiKey`) with blank defaults; initialize Firebase only when all nonblank; add service manifest exported=false; implement `onNewToken`/`onMessageReceived` data-only dispatch; implement `PushRegistration` storing last sent token in DataStore, registering on sign-in/foreground/token refresh, clearing on signOut/revoke; implement `CommandWakeWorker` (CoroutineWorker/Worker with network) using a shared executor helper extracted from `Handoffs.kt:45-48`, run `pollOnce(0)` and `HandoffInbox.check(0)`, update `ServerWakeHub` state; implement periodic 15-min fallback worker when FCM disabled and cancel on signOut. Update App graph lifecycle and docs/knowledge notes (no new model tools; push behavior described in server guide).
- **Where:** files listed in Files; ensure no `google-services.json` added; no new repository declarations; strings only if user-facing server screen status adds note.
- **How:** FirebaseOptions.Builder set applicationId/projectId/gcmSenderId/apiKey; `FirebaseMessaging.getInstance().token.addOnSuccessListener` on IO; WorkManager unique names `server-command-wake`/`server-command-poll`; workers use application context `App.graph`; catch all exceptions and return `Result.retry/success` without leaking tokens; FCM disabled path `ensureFallback` idempotent.
- **Why:** Satisfies F5 "celular acorda e executa rotina phone" when configured and still works without Firebase.
- **Dependencies/Impacts:** Task 1 push route; Firebase dependency resolution (Gradle repositories already have google() likely); build variants without properties skip init. Full Gradle build/assemble must be run.
- **Validation:** Run Task 7 targeted tests above, then `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.agent.PromptCoverageTest" --tests "com.past9.phoneaos.agent.SettingsGuideTest"` if knowledge changed; document `./gradlew assembleDebug` result. Do not claim real FCM delivery proof.

### Task 8 — Meeting audio upload/recording, calendar brief hook and shared-media import

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/server/ServerClient.kt` (multipart upload helper), `app/src/main/java/com/past9/phoneaos/ui/screens/MeetingScreen.kt`, `app/src/main/java/com/past9/phoneaos/triggers/Wakes.kt` (`CalendarChangedWorker` hook), `app/src/main/java/com/past9/phoneaos/share/ShareActivity.kt`, `app/src/main/java/com/past9/phoneaos/App.kt` (foreground hook), `app/src/main/res/values/strings.xml` + locale folders for new labels/errors, `AppKnowledge.kt`/`SettingsGuide.kt`/`docs/features.md`/`assist/ScreenContext.kt` for changed meeting capabilities, `server-personal/src/meetings/meetings.ts` (`createMeeting`/lookup by `eventId`), `server-personal/src/routes/meetings.ts` (idempotent POST by `eventId`).
- Create: `app/src/main/java/com/past9/phoneaos/server/MeetingCalendarHook.kt`, `MeetingNotesUpload.kt` (MediaRecorder/picker/upload helper), tests.
- Tests: create `MeetingAudioTest.kt`, `MeetingCalendarHookTest.kt`; update `MeetingScreen` test if exists, `ServerClientTest`, `ShareActivity` test if exists, `PromptCoverageTest`/`SettingsGuideTest`; update `server-personal/test/meetings.test.ts`.

**Interfaces:**
- Consumes: `routes/meetings.ts` multipart `/v1/meetings/:id/notes` with `consent/consentAt/kind`; existing `createMeeting` input fields `eventId`/`startsAt`/`endsAt`/`attendees`/`location` (`meetings/meetings.ts:170-214`); `ServerClient.uploadMultipart`; `Calendar.eventsOrNull`/`EventInfo` (`triggers/Wakes.kt:300-333`); `CalendarChangedWorker` (`Wakes.kt:348-354`); `ShareActivity` and existing library queue (Task 9 may land before/after; define interface).
- Produces: `ServerClient.uploadMultipart(path, token, parts, fields, idempotencyKey)`; idempotent `POST /v1/meetings` when `eventId` supplied (`{meeting, existing}`; 200 existing/updated, 201 new; no duplicate for same user+eventId); `MeetingCalendarHook.sync(context, now) -> SyncResult`; `MeetingNotesUpload.record/pick/upload`; UI actions `onUploadAudio`, `onPickAudio`, queue/share import.

#### Step 8.1 — Write failing meeting audio/calendar tests
- **What:** Tests: multipart helper sends `Authorization`, `Idempotency-Key`, streaming audio part, consent/consentAt fields, maps 413/401; notes upload rejects missing consent without network; recorder temp file deleted after success/failure; calendar hook with fake calendar events mirrors only future events within 7 days, skips declined/canceled/past/out-of-window, sends `eventId` (not `calendarEventId`), handles server existing response without duplicate, prepares brief, dedupes synced keys across runs, handles offline without throwing; server `meetings.test.ts` duplicate create with same user+eventId returns existing/updated meeting (200) and different user same eventId gets separate meeting (201); `ShareActivity` audio/pdf enqueues library with origin `share` (and meeting extra requires consent path); UI state exposes busy/error/no-consent.
- **Where:** test files listed in Files; use MockWebServer/fake calendar provider/fake hook client and temp server DB for meetings test.
- **How:** Example:
  ```kotlin
  val result = MeetingCalendarHook.sync(fakeContext, now = 1_000_000, events = listOf(past, tomorrow, +10d), client = fake)
  assertEquals(listOf("event-1"), fake.createdEventIds)
  assertEquals(1, fake.prepareCalls)
  // server: POST /v1/meetings {eventId:"ev-1", startsAt: 123} twice -> same id, existing true second time
  ```
- **Why:** Audio and calendar acceptance currently unproven; tests prevent consent leaks/window drift.
- **Dependencies/Impacts:** ShareActivity plus Task 9 queue interface; calendar hook uses Task 1 server client only.
- **Validation:** Run `cd server-personal && bun test test/meetings.test.ts` and `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.server.MeetingAudioTest" --tests "com.past9.phoneaos.server.MeetingCalendarHookTest" --tests "com.past9.phoneaos.server.ServerClientTest"`; tests fail before implementation.

#### Step 8.2 — Implement streaming upload, recorder/picker UI, calendar hook and share import
- **What:** Add OkHttp streaming multipart `ServerClient.uploadMultipart` with 500MiB cap/error mapping; add `MeetingNotesUpload` helper using `MediaRecorder` AAC m4a temp and `OpenDocument` audio picker, `finally` cleanup; update `MeetingScreen`/`MeetingRoute` with consent-gated record/pick/upload actions and progress/error states; wire `MeetingCalendarHook.sync` into `CalendarChangedWorker.doWork` and app foreground server refresh; implement DataStore synced-key tracking bounded 200. Update server `createMeeting`/route so POST with `eventId` finds existing `(userId,eventId)` and updates/reuses it (200 with `{meeting, existing:true}`) instead of always inserting, preserving `{meeting}` response shape; app hook sends `{eventId, title, startsAt, endsAt, attendees, location}` then `POST /meetings/{id}/brief/prepare {requestAppData:true}`. Add ShareActivity audio/pdf enqueue (library queue or direct multipart for meeting extra with consent sheet). Add strings/locales; update knowledge/ScreenContext/features. Ensure `MeetingNotesUploadTool` remains text/file-id only and docs describe UI audio path; no audio bytes in tool args/logs.
- **Where:** files listed in Files; `ShareActivity` uses `FileProvider`/content resolver permissions safely; no base64 audio in JSON.
- **How:** upload helper builds `MultipartBody.Part` from content URI via custom `RequestBody` reading `InputStream` chunks; add fields as form parts; idempotency key UUID per upload attempt persisted across retries for current file; `MeetingCalendarHook` calls `POST /meetings` with `eventId` then `POST /meetings/{id}/brief/prepare {requestAppData:true}`, catches per-event errors code-only; UI shows brief refresh bump after prepare. Server lookup runs inside route transaction/lock-safe query and updates fields in place; `meetingView` keeps `eventId` field.
- **Why:** Completes F10 audio acceptance and calendar brief creation without bots/automatic recording.
- **Dependencies/Impacts:** Needs `ServerClient.uploadMultipart` shared with Task 9; Task 9 may land first; strings gate.
- **Validation:** Run Task 8 targeted server and Gradle commands above plus `python scripts/check-translations.py` and knowledge tests (`PromptCoverageTest`, `SettingsGuideTest`, `SettingsTruthTest`, `LanguageGuardTest`); expect pass.

### Task 9 — Library offline upload queue, multipart, camera and share UI

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/tools/LibraryTools.kt`, `app/src/main/java/com/past9/phoneaos/server/ServerClient.kt` (share multipart helper with Task 8), `app/src/main/java/com/past9/phoneaos/ui/screens/LibraryScreen.kt`, `app/src/main/java/com/past9/phoneaos/share/ShareActivity.kt`, `app/src/main/java/com/past9/phoneaos/App.kt` (queue/work init), `app/src/main/java/com/past9/phoneaos/agent/AppKnowledge.kt`/`SettingsGuide.kt`/`docs/features.md`/`assist/ScreenContext.kt`, strings/locales.
- Create: `app/src/main/java/com/past9/phoneaos/library/LibraryUploadQueue.kt`, `LibraryUploadWorker.kt`, `LibraryUploadModels.kt`; tests `LibraryUploadQueueTest.kt`, `LibraryUploadWorkerTest.kt`, `LibraryToolsTest.kt`, `LibraryScreenTest.kt`.
- Tests: modify `ServerRev2ToolsTest`/`ServerClientTest` as needed; translation tests.

**Interfaces:**
- Consumes: `routes/library.ts` multipart/JSON endpoints, `ServerClient.uploadMultipart`, `ServerLink` configured state, WorkManager, `FileProvider`/`TakePicture` permission, `ShareActivity`.
- Produces: `LibraryUploadQueue` (`enqueue`, `flushOnce`, `list`, `retry`, `remove`), queue JSON file schema, `LibraryUploadWorker`, `LibraryTools.LibrarySaveTool` queue integration, library screen upload/camera/queue actions.

#### Step 9.1 — Write failing queue/upload tests
- **What:** Tests: enqueue persists JSON atomically and dedupes by idempotency key; bounds reject entry >100MiB/total >1GiB/count >50 with explicit errors; restart reloads pending entries; flush sends multipart/JSON with Idempotency-Key once, marks uploaded and removes; network failure increments attempts/backoff; 4xx marks failed non-retryable; 401 pauses flush; queue file never contains secrets in keys/title? (assert no secret fields), oversized rejected before server; delete/revoke/cancel removes local file; `library_save` returns queued when offline and uploaded when online; Screen shows queue pending/failed retry/delete and upload/camera buttons; ShareActivity enqueues origin share for supported types.
- **Where:** test files listed in Files; use Robolectric/temp files/fake `ServerClient`, MockWebServer for multipart.
- **How:** Example:
  ```kotlin
  val q = LibraryUploadQueue(file, clock = { 1000L })
  q.enqueue(entry("k1", bytes = ByteArray(16)))
  q.enqueue(entry("k1", bytes = ByteArray(16)))
  assertEquals(1, q.list().size)
  assertEquals(listOf("k1"), fakeServer.uploadedKeys)
  ```
- **Why:** Offline queue is an explicit acceptance condition and easy to get wrong with duplicates/restarts.
- **Dependencies/Impacts:** Server `POST /library/items` supports multipart already; `ServerClient.uploadMultipart` from Task 8 shared; app tests use temp files.
- **Validation:** Run `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.library.LibraryUploadQueueTest" --tests "com.past9.phoneaos.library.LibraryUploadWorkerTest" --tests "com.past9.phoneaos.tools.LibraryToolsTest"`; tests fail before implementation.

#### Step 9.2 — Implement persisted outbox, worker and library/share/camera UI
- **What:** Implement queue JSON file with schema version, mutex, atomic temp+rename, fsync-ish write via FileOutputStream/rename, bounds constants (50, 100 MiB, 1 GiB), content URI copying to app outbox for persistence, idempotency keys, state transitions and retry metadata. Implement WorkManager `LibraryUploadWorker` with network constraint and one-item flush; shared `ServerClient.uploadMultipart` (Task 8) plus JSON for text/url; update `LibrarySaveTool` to enqueue then attempt immediate flush and return result shape. Update `LibraryScreen` with SAF picker, camera take-picture using FileProvider/internal outbox, queue section with pending/failed counts and retry/delete; update ShareActivity to enqueue audio/pdf/image/text/url with origin `share` and show queued state/toast. Update App lifecycle/knowledge/docs/ScreenContext/strings; ensure `library_save` tool description mentions offline queuing but name unchanged (or add/update AppKnowledge entries carefully and run gates).
- **Where:** files listed in Files; no Room migration; no base64 of large files in JSON tool response; delete local file after uploaded or user discards.
- **How:** `LibraryUploadQueue` uses synchronized `Mutex`/synchronized methods on IO dispatcher; writes `{"version":1,"entries":[...]}`; Worker flushes with `WorkManager.enqueueUniqueWork("library-upload", APPEND_OR_REPLACE)` when queued and linked; retry backoff exponential (5s, 15s, 60s, 5m, 15m) max 5; on signOut keep queue? Choose retain pending queue on signOut to avoid data loss but do not flush until linked again; delete files on user delete. Camera writes to `filesDir/library-outbox/<uuid>/photo.jpg` before enqueue.
- **Why:** Closes §17.3 offline upload acceptance and gives user-visible library ingestion/share/camera.
- **Dependencies/Impacts:** Needs Task 8 multipart helper if landed first; otherwise implement helper in Task 8 file first; knowledge/translations gates.
- **Validation:** Run Task 9 targeted tests above, plus `python scripts/check-translations.py`, `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.agent.PromptCoverageTest" --tests "com.past9.phoneaos.agent.SettingsGuideTest" --tests "com.past9.phoneaos.agent.SettingsTruthTest" --tests "com.past9.phoneaos.agent.LanguageGuardTest"`; expect pass.

### Task 10 — Knowledge, docs, translations and verification evidence

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/agent/AppKnowledge.kt`, `app/src/main/java/com/past9/phoneaos/agent/SettingsGuide.kt`, `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt`/`LiveAssistCore.kt`/`CallController.kt` and `assist/ScreenContext.kt` only where capabilities/prompt text changed; `docs/features.md`; `server-personal/README.md`; `server-personal/.env.example`; `docs/verification-capacidades-2026-12-17.md` (append session 4 addendum or create dated verification note following existing convention; do not rewrite prior evidence); `scripts/check-translations.py` not modified unless necessary.
- Tests: `PromptCoverageTest`, `SettingsGuideTest`, `SettingsTruthTest`, `LanguageGuardTest`, translation script tests; no new tool names unless added; verify every new UI string passes all 54 locale folders.

**Interfaces:**
- Consumes: outputs of Tasks 1–9, existing knowledge gates and translation checker.
- Produces: up-to-date self-knowledge/prompts/docs and reproducible verification commands/outputs.

#### Step 10.1 — Write failing knowledge/translation gate tests if new capabilities not described
- **What:** Add/update assertions or AppKnowledge entries for changed capabilities: biometric-gated vault fills/TOTP/payment, page-captured checkout, remote browser takeover stream, FCM wake/fallback (non-tool capability note), meeting audio multipart/calendar/share, library offline queue/camera/share, host OCR/transcribe readiness. Ensure every existing tool name still covered, new strings present in `values` and locale folders.
- **Where:** `AppKnowledge.kt`/`SettingsGuide.kt`/prompt files/test files if gate test updates needed; translation source strings.
- **How:** Prefer descriptive updates to existing entries; if a new tool name is added (avoid unless necessary), add to `AppKnowledge`, `ServerRev2Tools.names`/tool registry, prompts, `docs/features.md`, `ScreenContext`, and tests. Run failing gate before docs updates if tests assert new text; otherwise validation step catches.
- **Why:** Repo rule requires app self-knowledge and prompt coverage in the same change; avoids silent capability drift.
- **Dependencies/Impacts:** All code Tasks 1–9; run last.
- **Validation:** Run `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.agent.PromptCoverageTest" --tests "com.past9.phoneaos.agent.SettingsGuideTest" --tests "com.past9.phoneaos.agent.SettingsTruthTest" --tests "com.past9.phoneaos.agent.LanguageGuardTest"` and `python scripts/check-translations.py`; fix any failures before final implementation task.

#### Step 10.2 — Update docs and record verification evidence
- **What:** Update server README env/config (`FCM_SERVICE_ACCOUNT_FILE`, OAuth token behavior, push-token endpoint, stream bridge, host binaries, API/local Whisper), `.env.example` placeholders, `docs/features.md` and AppKnowledge/SettingsGuide/ScreenContext prompts to match implemented behavior, translation strings across locales. Run all affected test suites and record actual command/output in `docs/verification-capacidades-2026-12-17.md` session 4 addendum (server `bun test` counts, targeted/full Gradle result including known Windows baseline failures, translation check, any Docker smoke result); do not claim live FCM/Chromium/Whisper/OCR/OAuth/mail/payment proof unless explicitly run. Update `docs/plans`? Leave this plan as record; no code changes.
- **Where:** files listed in Files; only documentation/strings/knowledge changes here.
- **How:** Follow existing verification note format; quote exact commands/results; document non-goals and opt-in smoke procedures (FCM service account file, Docker image build, mounted Whisper binary, live device tests). Keep sensitive values out of docs.
- **Why:** Delivers truthful acceptance evidence and operator instructions.
- **Dependencies/Impacts:** All previous tasks; final gate.
- **Validation:** Run `cd server-personal && bun test`, `./gradlew :app:testDebugUnitTest` (record exact failures vs known Windows baseline; do not mark baseline failures as regressions without comparing), `python scripts/check-translations.py`; verify `git status --short` shows only intended plan/project files (working tree clean before implementation; this planning task creates only this plan file).

## 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|------|-----------|--------|------------|
| FCM service-account JWT/token exchange implementation bug or clock skew | Medium | High (no wake) | Inject fake fetch/clock; use 60s expiry margin; unit tests for assertion/token caching/error mapping; keep 15-min fallback poll |
| Host CDP streaming leaks resource/abandons Chromium | Medium | High (CPU/RAM/host) | One stream by default, idle timeout 30s, single-session cleanup in finally, host health check and close on revoke/delete; tests for close/export |
| Stream input replay or grant mismatch | Low | High (unauthorized UI action) | Validate grant server-side every input, bind user/device/session, local expiry, forbid action types, audit rejections; tests cover expired/wrong device/forbidden |
| Biometric activity lifecycle/background launch issues | Medium | High (blocks vault) | Non-exported activity with pending registry initialized before launch, timeout/cancel completion, API 28/30 compatibility checks, Robolectric/logic tests; denial never falls back to text |
| Checkout extractor false positives/false negatives across merchant pages | Medium | Medium | Strict parser rejects ambiguous/mismatch; tests cover currency/decimal/sum mismatch; user sees captured quote/origin; no fallback to model args; manual private form remains |
| App FCM dependency/repository or build property issues | Medium | Medium (build/wake) | Pin dependency in libs.versions.toml; optional BuildConfig blank defaults; verify `assembleDebug`; no google-services plugin; fallback path unchanged |
| Multipart streaming/queue memory or URI permission loss | Medium | Medium (upload failures) | Bounds 50/100MiB/1GiB; copy persistent files; streaming RequestBody; clear failure codes; retry/backoff and tests |
| Docker image package names/size | Low | Medium | Use Debian package names on bun base; build stage verifies binaries; local Whisper optional; README documents API default |
| Existing known Windows baseline failures obscure new suite failures | High | Medium | Compare against documented baseline list; run targeted tests per task; record exact failures in verification note |
| App knowledge/translation gate breakage from new strings/tools | Medium | Medium | Update AppKnowledge/SettingsGuide/ScreenContext/prompts in same change; run translation checker and gate tests per task |
| Browser stream profile export writes after session revoked | Low | High | Close/export under session lock; if revoked delete exported profile/ignore; tests revoke during stream |
| Meeting audio upload creates duplicate transcripts on retry | Medium | Medium | Idempotency key per upload; server pendingDelete/unique constraints; UI disables button while busy; tests retry same key |
| Calendar hook duplicates/fails to sync | Medium | Low | Stable `calendar:<id>:<startsAt>` key, bounded synced map, per-event error isolation, 7-day window |

Blast radius: server changes touch FCM config/send, device route, host browser worker/internal client, server main websocket wiring and status; app changes touch manifest/deps, vault gate/tools, checkout/browser backends, remote browser screen/client, meetings/share/calendar hook, library tools/screen/share hook, knowledge/prompts/strings. Existing local/no-server paths remain untouched or fallback unchanged.

## 16. Test Strategy

- **Server Bun tests:** update/add `fcmAuth.test.ts`, `fcm.test.ts`, `devices.test.ts`, `configCapabilities.test.ts`, `browserStreamBridge.test.ts`, `hostStream.test.ts`, `browserTakeover.test.ts`, `browserSessions.test.ts`, `host.test.ts`, `hostOcrTranscribe.test.ts`, `meetings.test.ts`, `libraryIngest.test.ts`, `librarySearch.test.ts`, `sync.test.ts`, `commands.test.ts`. Tests use temp dirs and fake fetch/spawn/BrowserEngine only; no live providers.
- **Android JVM tests:** new/updated `BiometricGateTest`, `VaultFillToolTest`, `VaultTotpToolTest`, `VaultPaymentRequestTest`, `LocalVaultAutofillTest`, `ServerRev2ToolsTest`, `CheckoutCaptureTest`, `CheckoutToolsTest`, `CheckoutFlowTest`, `RemoteBrowserStreamTest`, `RemoteBrowserBackendTest`, `PushWakeHandlerTest`, `PushRegistrationTest`, `ServerClientTest`, `CommandPollerTest`, `MeetingAudioTest`, `MeetingCalendarHookTest`, `LibraryUploadQueueTest`, `LibraryUploadWorkerTest`, `LibraryToolsTest`, `LibraryScreenTest`, plus knowledge/translation gates. Use MockWebServer WebSocket/multipart, Robolectric temp context, fake biometric/client/clock; no real FCM/Chromium/Whisper.
- **Compose/UI tests:** follow existing Compose UI/Robolectric test patterns for `RemoteBrowserScreen`, `LibraryScreen`, `MeetingScreen` additions, including semantics for buttons/consent/queue state; no new reference screenshots unless explicitly recording with `roborazzi.test.record=true`.
- **Manual opt-in smoke checks (documented, not default test):** `./gradlew assembleDebug` and install on device; `docker build` and `docker run` health/status binary presence; real FCM with service account file; real Chromium via compose; real local Whisper mounted binary/API transcription. Never claim these pass unless actually executed.
- **Translation gate:** new strings in `values/` + every locale folder, run `python scripts/check-translations.py` and script tests (if running Python unavailable, use bundled environment; report exact tool used).

## 17. Acceptance Criteria

- [x] FCM HTTP v1 uses service-account OAuth2 access tokens, caches/refreshes safely, sends only `data:{type:"sync"}`, clears invalid tokens, and legacy server key is rejected with a clear config error; push-token update/clear route works per authenticated device and audits without token value.
- [x] Browser stream WSS sends real frames bounded to 256 KiB/1920×1080/2 fps, input with active grant/valid action reaches host and returns `input_ack` only after host success, invalid/expired/forbidden input is rejected, and session revoke/delete/idle closes/export profile safely.
- [x] Vault fill/TOTP/payment/local fill require platform `BiometricPrompt`+Keystore APPROVED; denial/cancel/timeout/unavailable/lockout never calls vault/route/TOTP and no secret/TOTP appears in prompt details/logs/results.
- [x] Checkout start cannot accept model merchant/total/items, captures strict quote from active page outside model, requires biometric approval of captured quote/origin, and confirm-manual-purchase requires fresh biometrics; no auto-submit/card storage.
- [x] App remote browser detail displays stream frames and allows grant-bound pointer/keyboard/text takeover with auto-release/expiry, respecting read-only state and disconnect on leave.
- [x] App FCM is optional, data-only, no `google-services.json` required; configured mode registers/rotates tokens and wakes a once-run command poll, unconfigured mode schedules/cancels 15-min fallback while signed in.
- [x] Host Docker image installs ffmpeg, Tesseract, Poppler; OCR handles PDF text/raster fallback and images; local Whisper uses ffmpeg conversion and explicit missing-binary error; API paths unchanged; `/v1/status` and host `/health` expose readiness booleans only.
- [x] Meeting screen records/picks audio and uploads multipart with mandatory consent, cleans temp files, supports transcript delete; calendar change/foreground hook mirrors future 7-day events and prepares cited briefs idempotently; ShareActivity imports supported media to library/share path.
- [x] Library offline queue persists/bounds/dedupes uploads, survives restart, uploads multipart/JSON via WorkManager around network failures, and library/share/camera UI shows queue/retry/delete without secret leakage.
- [x] All new/changed tools/screens/capabilities reflected in AppKnowledge/SettingsGuide/prompts/ScreenContext/docs/features, translation checker passes, and targeted + full suites recorded with exact known baseline comparison.

## 18. Final Checklist

- [x] Tasks 1–10 implemented in order (Task 8/9 may share multipart helper; ensure shared file exists before use) — confirmed by independent audit Session 18 (2026-12-29), which closed the remaining gaps in Tasks 1–10.
- [x] Server tests added/updated and `cd server-personal && bun test` passes with zero failures (record count)
- [x] Android targeted tests pass; full `./gradlew :app:testDebugUnitTest` run and failures compared against known Windows baseline; `assembleDebug` result recorded
- [x] Translation checker passes for every new string/locale
- [x] Knowledge/prompt/ScreenContext/docs/README/.env.example updated; `PromptCoverageTest`, `SettingsGuideTest`, `SettingsTruthTest`, `LanguageGuardTest` pass
- [x] No secrets/service-account JSON/real keys committed; no google-services.json committed; server zero runtime deps preserved; migrations 001–012 untouched
- [x] Manual opt-in checks clearly marked as not run unless actually executed; no claim of live provider proof without evidence
- [x] Only this plan file created during planning; implementation diff reviewed against Global Constraints
