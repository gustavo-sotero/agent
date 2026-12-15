# AGENTS.md — Agent

> Scope: root only (`app`, `wear`, `wearproto`, `watchface/*`, `host`, `scripts`, `tools`). Generated from repo evidence on 2026-12-07; refresh when manifests, configs or structure change.
> Core + skill routing: `CORE.md` — read it first if your harness does not load it automatically. This file is the detail; it is not repeated there.
> Budget: ≤24 KB / ≤200 lines. One fact per bullet (≤2 lines). Detail lives in `docs/` and is linked, not copied.

## 1. Project overview

Agent is an Android app (`com.past9.phoneaos`) that runs an autonomous agent on the phone: a WebView browser, a wiki-style memory, routines, cards/answers, voice, a day surface (tasks, reminders, habits, focus, day plan, lists, calendar, approvals, capture, inbox, geofenced places), an Activity log, and tools for apps, machines and files. Sideloaded (not Play), MIT, no account or project server — the user brings an API key or a ChatGPT/Claude subscription. The phone can also pair with a computer that runs the brain, with the phone as its window. Real entry points: `App.kt` (process-wide `Graph`), `MainActivity.kt` (Compose NavHost), `agent/AgentRuntime.kt` (turn orchestration) and `agent/AgentLoop.kt` (provider-neutral model/tool loop).

- **State on 2026-12-07:** `main` is at 0.15.83 (versionCode 186); 394 modified files and 119 new ones sit uncommitted — the 2026-12-04/05 batches are delivered but the PR and manual checks are pending (`TODO.md`). The family/household, capability and personal-VPS specs under `docs/specs/` are proposals, not implemented.

## 2. Stack & languages

- Kotlin 2.2.10 (`gradle/libs.versions.toml`), JDK 17 source/target, Android Gradle Plugin 9.1.1, Gradle wrapper 9.3.1 (`gradle/wrapper/gradle-wrapper.properties`).
- Android: compileSdk 37, minSdk 28, targetSdk 28 for the phone and abiFilters `arm64-v8a` (`app/build.gradle.kts`); the watch module is minSdk 30 / targetSdk 36 (`wear/build.gradle.kts`).
- UI: Jetpack Compose BOM 2026.09.00, Material 3 1.5.0-alpha29, Navigation Compose 2.8.9, Coil 2.7.0, Compose Material icons extended.
- Persistence: Room 2.7.0 with KSP (`data/Db.kt`, schema versions 1–12 in `app/schemas/com.past9.phoneaos.data.AppDb/`), DataStore Preferences 1.1.7, `EncryptedSharedPreferences` via security-crypto 1.1.0 for keys.
- Platform: WorkManager 2.10.0 (background work), OkHttp 4.10.0 (model providers + tests' MockWebServer), androidx.webkit 1.18.0, ML Kit text-recognition 16.0.1 (OCR), CameraX 1.4.2 + zxing core 3.5.3 (camera and QR pairing), Shizuku 13.1.5 (hidden-display screen control).
- Remote/machines: sshj 0.39.0 + BouncyCastle 1.80 (SSH machines), sherpa-onnx AAR 2.0.1 from GitHub (wake word), Play Services Wearable 19.0.0 + local `:wearproto`.
- Platform clients: Play Services location 21.3.0 + `kotlinx-coroutines-play-services` (geofences), androidX credentials 1.5.0 + googleid 1.1.1 (`libs.versions.toml`).
- Tests: JUnit 4.13.2, Robolectric 4.16.1, Roborazzi 1.75.0, Compose UI test JUnit4, OkHttp MockWebServer, Apache sshd-core/sftp 2.14.0, kotlinx-coroutines-test 1.10.2.
- Host service: plain Node.js 18+ with zero dependencies (`host/agent-host.mjs`); no `package.json` in the repo.

## 3. Repository structure

- `app/` — the phone app: `src/main/java/com/past9/phoneaos/` (Kotlin), `src/main/res/` (strings, ~55 locales), `src/main/assets/` (cards, runtime, wake-word model, `openui-prompt.txt`, `screen-blocklist.txt`), `src/test/` (JVM tests), `src/androidTest/` (one device test), `schemas/` (Room JSON).
- `wear/` — Wear OS app: Compose screens (`ui/`), `AgentTile.kt`, `AgentComplication.kt`, pairing/relay to the phone.
- `wearproto/` — protocol shared by phone and watch (`Wire.kt`, `Call.kt`, `Pairing.kt`, `gesture/`), used by both apps.
- `watchface/still|orb|data` — three Watch Face Format faces, resources only; Gradle projects `:facestill`, `:faceorb`, `:facedata`.
- `host/` — `agent-host.mjs`, a dependency-free Node background service that runs helper jobs on a PC/server; tests in `host/test/`.
- `docs/` — day-feature docs (`features.md`, `reminders.md`, `places.md`), `docs/upstream.md`, `docs/specs/` (family/household, capability and personal-VPS proposals), dated analyses (`openbot-analysis-2026-12-06.md`, `personal-agents-gap-2026-12-07.md`, `vps-*-2026-12-07.md`), UI-audit reports, `docs/plans/` with finished plans under `docs/plans/history/`, plus the GitHub Pages site; `docs/wear/v2/` is a design/asset folder.
- `scripts/` — translation checker and its test, live voice proof script, allowlist.
- `tools/` — runtime pack builder, APK signature check, call/WhatsApp script checks, prompt generators, watch-face renderer, `upstream-sync.sh` with its test script and baseline file, fake Node/LLM test doubles (`tools/fake-node/`).
- `.github/` — upstream's `workflows/secret-scan.yml` (gitleaks) and `tools/hooks/pre-commit`, kept as files, not installed; no build, test or release workflow.
- `gradle/` — version catalog (`libs.versions.toml`) and wrapper.
- `app/src/main/java/.../` packages: `agent` (loop/providers/models), `tools` (one file per domain), `data` (Room, settings, profiles, transfers), `ui` (screens, cards, composer, theme), `browser` (WebView + foreground service), `remote` (pairing, RPC, media), `voice` (dictation, calls), `triggers` (routines, reminders, watchers), `system` (services, permissions, locale, identity), `machines` (SSH), `connections` (Composio), plus `cards`, `media`, `assist`, `wakeword`, `wear` (relay), `automation`, `camera`, `screen`, `miniapps`, `people`, `share` (share sheet), `handoff`, `runtime`, `wakeup`, `docs` (PDF layout), and the day features `focus`, `habits`, `inbox`, `places`, `plan`.
- Newer packages since 0.15.8x: `tasks` (complete/explain/repeat), `calendar` (`CalendarPlan.kt`), `capture` (widget, shortcut, voice), `paypal`, `vaultgate` (upstream vault gate), plus `tools/ListTools.kt` for lists.

## 4. Architecture & key flows

- Turn flow: `MainActivity` (Compose) → `AgentRuntime` builds the system prompt/tool list and calls `AgentLoop` for API-key providers, or a `SubscriptionEngine` (Codex/Claude Code/OpenCode runtimes) for subscriptions; tools implement `Tool { spec; run(JSONObject, ToolContext) }` in `agent/AgentLoop.kt`, registered from `tools/`.
- Conversation and memory: every message is a Room row (`data/Db.kt`: `chat_items`, `turns`, `memories`, plus `tasks`, `triggers`, `notifications`, `habits`/`habit_checkins`, `focus_sessions`, `day_plans`, `inbox_items`, `places`/`geofence_triggers` and profiles), and the model transcript is stored as JSON; schema history is `app/schemas/`.
- Browser: the agent's own WebView lives in `browser/BrowserService.kt` (foreground service, `specialUse`), driven by `browser/BrowserEngine.kt`; it never touches the user's Chrome tabs.
- Background and triggers: `triggers/` holds routines, reminders, watchers and overnight work; `system/WorkService`, `Background`, `Alarms` and the notification reader run them while the app is closed.
- Day features share one shape: a pure engine with no Android (`plan/DayPlan.kt`, `habits/HabitPlan.kt` + `habits/HabitSchedule.kt`, `places/Plan.kt` `GeofencePlan`, `inbox/InboxRules.kt`, `focus/FocusPlan.kt`), a thin shell (`ui/screens/`, `triggers/` alarms, `places/GeofenceReceiver.kt`, `share/ShareActivity.kt`) and tools in `tools/`.
- Remote mode: `remote/` pairs with a computer over pinned TLS, mirrors chats/tasks/memory through `/v1/rpc` into `linked.db`, and serves card media by opaque token (`remote/MediaServe.kt`); the contract work is logged in `PROGRESS-D.md` (points at the desktop repo's `docs/devices-protocol.md`).
- Watch: `wear/` relays every request to the phone over the Wearable Data Layer using the paths in `wearproto/`; it holds no account, key, model or memory (`docs/wear.md`).
- App self-knowledge: one catalogue drives the self-description — `agent/AppKnowledge.kt` holds the capability list, the described-elsewhere allowlist and the per-surface blocks, and `agent/SettingsGuide.kt` owns `SettingsSectionId` and the 13-Settings map. `agent/AgentRuntime.systemPrompt` appends both for the main agent; `assist/LiveAssistCore.kt` (live voice) and `voice/CallController.kt` (phone calls) append their block from `AppKnowledge`; `assist/ScreenContext.kt` keeps its own note about the assistant sheet and `screen_*` tools, so it needs no settings sentence. `PromptCoverageTest` and `SettingsGuideTest` gate the texts.
- Activity, repair and reply: `ui/screens/ActivityScreen.kt` lists routines, watchers, inbox triage and overnight runs; Settings → Background offers a "Stuck work" repair (`system/Stuck.kt`) for zombie focus, overdue snooze, parked routine and orphaned helper; `system/ReplyReceiver.kt` replies from a completion notification.

## 5. Conventions & patterns

- Package-per-concern under `com.past9.phoneaos.<area>`; one main class per file and the file named after it (`browser/BrowserEngine.kt`).
- Tools follow one shape: a class implementing `Tool` with a `ToolSpec` and a suspend `run(input, ctx)`, one file per domain in `tools/` (`MemoryTools.kt`, `FileTools.kt`, …).
- Tool and protocol payloads are `org.json.JSONObject`; free-form data is stored as JSON strings in Room columns (`meta`, `json`).
- UI is Compose in `ui/`; long-lived state is `StateFlow` collected with `collectAsStateWithLifecycle` (see `MainActivity.kt`), and the process graph is provided from `App.kt`.
- Comments explain *why*, not what; several carry dated incident notes (signing guard in `app/build.gradle.kts`, dictation behaviour in `docs/dictation-whole-audio.md`).
- User-visible strings live in `app/src/main/res/values/` and `values-<locale>/`; model instructions and tool descriptions stay English on purpose (`README.md`).
- Kotlin style is `kotlin.code.style=official` (`gradle.properties`); no formatter/linter config is committed.
- Nothing blocking runs in a composable body or `remember {}`: routes load off-main through `ui/Loads.kt`, screens draw what they were handed (`docs/screen-performance.md`).
- Work plans live in `docs/plans/<slug>-<date>.md`; finished ones move to `docs/plans/history/` as a git rename (e.g. `docs/plans/history/backlog-2026-11-24.md`).
- Secrets never live in code: API keys sit in `EncryptedSharedPreferences`, machine credentials encrypted on the phone (`README.md`).
- **O app tem de se conhecer.** A fonte é `agent/AppKnowledge.kt` (capacidades e allowlist) e `agent/SettingsGuide.kt` (mapa de Settings). Toda tool, capacidade, tela da gaveta, seção ou linha de Settings nova, renomeada ou removida atualiza a fonte, a autodescrição em `AgentRuntime.systemPrompt`/`LiveAssistCore`/`CallController`, `docs/features.md` e, quando a nota da planilha do assistente ou o uso de `screen_*` mudar, `assist/ScreenContext.kt` no mesmo commit; `PromptCoverageTest` e `SettingsGuideTest` são os portões.
- **Sabe instruir a configuração sem fingir mudar.** O prompt principal traz o mapa gerado de `SettingsGuide`; `open_settings` abre a seção pedida e `settings_status` lê o estado real. Só tools podem mudar configuração: hoje `work_hours` e `commitment_defaults` mudam padrões de baixo risco; chave, provedor, modelo, assinatura, roteamento, voz, wake word, retenção, perfis de navegador, allowlists de automação, pareamento, permissões e reset são UI-only e nunca podem ser dados como alterados. Nova linha de Settings exige nota no guia e teste; nova seção exige linha no mapa.

## 6. Commands & workflows

Build and run (from `README.md`):

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Runtime pack, needed only for the subscription paths that run Node/Codex/Claude Code on the phone (`README.md`; output is git-ignored):

```bash
./tools/build-runtime-pack.sh
```

Tests (`README.md`; the instrumented task is documented in `app/build.gradle.kts`):

```bash
./gradlew testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest
```

Release (`README.md`; the guard is in `app/build.gradle.kts`):

```bash
./gradlew assembleRelease -PsigningProps=<file>
./tools/check-apk-signature.sh
```

Translations (`README.md`):

```bash
python3 scripts/check-translations.py
```

Host service (`host/agent-host.mjs` usage header — no npm script exists):

```bash
cd host
node agent-host.mjs serve    # [--port 8787] [--bind 127.0.0.1|tailscale|0.0.0.0] [--trusted]
node agent-host.mjs pair
```

Upstream sync — the original project (`Past-da-king/agent`) moved (`docs/upstream.md`):

```bash
tools/upstream-sync.sh status    # behind/ahead, files both sides touched, predicted conflicts, owned-path hits
tools/upstream-sync.sh snapshot  # refs/wip/<timestamp> from the current tree; move nothing
tools/upstream-sync.sh merge     # refuses a dirty tree; starts the merge and stops at the conflicts
tools/upstream-sync.sh verify    # suite vs tools/upstream-sync-baseline.txt, translations, Room, tool registry
```

No install/lint/format/typecheck/deploy command is defined: there is no `package.json`, no task runner and no formatter config, and CI is only upstream's gitleaks scan (searched `Makefile`, `justfile`, `Taskfile*`, `.github/`, `package.json`, `*.gradle.kts`).

## 7. Configuration & environment

- `local.properties` holds the Android SDK path and is git-ignored; it is not in the repo.
- `gradle.properties`: 4 GB heap, parallel builds, build cache, configuration cache, 4 workers.
- Signing: `-PsigningProps=<file>` or `~/phone-aos/keys/signing.properties` with `storeFile`, `storePassword`, `keyAlias`, `keyPassword`; a release task fails instead of signing with an unknown key (`app/build.gradle.kts`, `docs/signing-and-key-rotation.md`).
- Build-time personalization: `-PagentName=<name>`, `-PagentIcon=<mipmap>`, `-PappIdSuffix=.linktest` (`app/build.gradle.kts`).
- Test-time env (all optional; absent keys make live tests skip): `DEEPSEEK_KEY`, `OPENCODE_KEY` (`app/build.gradle.kts` test options).
- Wake-word evaluation env: `WAKE_NATIVE_DIR`, `WAKE_EVAL_DIR`, `WAKE_EVAL_OUT`, `WAKE_EVAL_ARGS` (`app/build.gradle.kts`, `docs/wake-word.md`).
- Script env: `GEMINI_KEY` for `scripts/live-proof.mjs` against the real Live model.
- In-app secrets and pairing material are encrypted on the device; the project has no server-side env file or deployment config.

## 8. Testing & quality gates

- Layout: 400 JVM test files in `app/src/test/java/com/past9/phoneaos/`, written as JUnit4 + Robolectric; 53 of them capture Roborazzi screenshots, recorded in light and dark. One instrumented test: `app/src/androidTest/.../CrossOriginIsolationDeviceTest.kt` (needs a real WebView on a device/emulator).
- Run: `./gradlew testDebugUnitTest` for everything host-side; `./gradlew :app:connectedDebugAndroidTest` for the device test. Roborazzi recording is enabled by `roborazzi.test.record=true` in the build file.
- Robolectric setup: `isIncludeAndroidResources = true`, `robolectric.graphicsMode=NATIVE`, `pixelCopyRenderMode=hardware`, 3 GB heap (`app/build.gradle.kts`).
- Translation gate: `python3 scripts/check-translations.py` plus `scripts/test_check_translations.py`; unit tests run the same check (`README.md`).
- Host tests: `host/test/host.test.mjs` uses `node:test` and a fake Claude binary; no documented run command and no npm script.
- CI is upstream's `.github/workflows/secret-scan.yml` (gitleaks on push) and nothing else: no build, test or release workflow, and no coverage gate, ktlint/detekt/spotless configuration — a change is "done" when `testDebugUnitTest` is green and the diff was reviewed.
- Windows baseline: this checkout carries a known set of environment-dependent failures (handoff, machines, swipe, runtime packs; the count moves, see `TODO.md`); treat any new failing class as a regression rather than counting the baseline.

## 9. Git & contribution rules

- No `CONTRIBUTING.md`; branch `main` is the integration branch (`git branch`).
- History shows feature/fix/release branches merged through pull requests (`git log`: `Merge pull request #91 from Past-da-king/feat/...`), with area-prefixed subjects such as `Dictation: …` and `Bump to 0.15.76`.
- No commit hook, PR template or required check is committed.

## 10. Architectural decisions

- `targetSdk = 28` on purpose, to keep the Termux-style route for downloaded runtimes; the expired-SDK lint is disabled (`app/build.gradle.kts`).
- Subscription runtimes are downloaded on first use instead of shipped in the APK (`app/build.gradle.kts` comment, `runtime/RuntimePacks.kt`).
- Release signing is guarded and key rotation is a documented one-time procedure — `docs/signing-and-key-rotation.md`.
- Wake word uses sherpa-onnx keyword spotting (on-device, any phrase, Apache-2.0) — `docs/wake-word.md`.
- The watch holds no credentials and relays everything to the phone — `docs/wear.md`; remote pairing likewise uses the project's own pinned encrypted link, with no relay or account (`README.md`, `remote/`).
- Commands that change a machine ask first unless the user opts out (`README.md`, `machines/`).
- Geofenced places depend on Play Services with no fallback: a phone without it shows "Unavailable" (`docs/places.md`, decision 15).
- Dictation sends the whole take's refined text rather than the live caption — `docs/dictation-whole-audio.md`.
- The brain stays on the phone (spec decision D2): the family/house household server (`server/`) and the personal VPS (`server-personal/`) are proposals in `docs/specs/` — Bun + TypeScript + SQLite — and neither directory exists yet.

## 11. Traps & do-nots

- Do not raise `targetSdk` or "fix" the expired-SDK lint without reworking the runtime download path.
- Do not build a release without a signing file: the build throws by design, and a different key breaks every existing install.
- Do not edit `app/src/main/jniLibs/`, `app/src/main/assets/runtime/node_modules.zip` or `cacert.pem` — generated and git-ignored.
- Do not add repositories inside module builds: `settings.gradle.kts` sets `FAIL_ON_PROJECT_REPOS`.
- sherpa-onnx resolves through a custom Ivy repo on GitHub releases, not Maven Central (`settings.gradle.kts`).
- Do not swap the stripped `sshd-sftp` test jar for the plain one; its service files break Robolectric.
- Do not add a non-Play-Services fallback for Places: the feature is designed to show "Unavailable" (`docs/places.md`).
- Do not assume a green test run recorded screenshots: Roborazzi needs `roborazzi.test.record=true` and writes nothing silently otherwise.
- Robolectric reuses one sandbox classloader per config, so process-wide statics in `system/ForegroundGuard.kt` leak across test classes: calling `stop()` on a service that is not up parks a stop in `stopAsked` and cancels the next real start (`triggers/Reminders.preview` guards with `ForegroundGuard.isUp`).
- Keep `versionCode`/`versionName` in sync by intent: `app/build.gradle.kts` (currently 186 / 0.15.83) and `wear/build.gradle.kts` (900165 / 0.15.62) are separate.
- Never add, rename or remove a tool, capability, drawer screen, Settings section or Settings row without updating `agent/AppKnowledge.kt`/`agent/SettingsGuide.kt` and the prompts in the same change; `PromptCoverageTest` and `SettingsGuideTest` fail otherwise, and `docs/features.md` is not bundled in the APK.
- Do not treat `docs/specs/` as implemented: the family/household, capability and personal-VPS designs are proposals (their own header says "Nada implementado").
- The phone and watch must keep the same `applicationId` and signing key or the Wearable Data Layer stops pairing.
- Translation edits must preserve `%1$s`/`%d`, HTML tags and escaped apostrophes, then pass `scripts/check-translations.py`.
- `PROGRESS-D.md` is a workstream log, not a contract: the remote contract lives in the desktop repo.
- Live provider tests and the wake-word accuracy run are opt-in through environment variables; they skip rather than fail.
- The tree is chronically dirty — run `tools/upstream-sync.sh status` before touching upstream, and `snapshot` before merging; `merge` refuses a dirty tree on purpose (`docs/upstream.md`).
- Never rebase, never force-push, never rewrite `main` when syncing upstream: the merge is the only integration (`docs/upstream.md`).

## 12. Gaps (searched, not found)

- CI is only upstream's gitleaks scan: `.github/` holds `workflows/secret-scan.yml` and nothing else; no build, test or release workflow (`gitlab-ci.yml`, `Jenkinsfile` searched, none).
- No linter/formatter tool: searched ktlint, detekt, spotless, checkstyle, pmd, `.editorconfig`, eslint/prettier configs.
- No `package.json`, lockfile, `Makefile`, `justfile` or `Taskfile`; host commands come from the script's own usage header.
- No documented host-test command (`host/test/host.test.mjs`, `node:test`); `scripts/test_check_translations.py` likewise has no documented runner.
- No `CONTRIBUTING.md`, ADR folder or architecture docs beyond `README.md`, `docs/*.md` and `PROGRESS-D.md`.
- No dependency-update automation (no Dependabot/Renovate config found).
- No instrumented coverage beyond the single `CrossOriginIsolationDeviceTest`.
- `docs/index.html` is a static GitHub Pages site; no site build pipeline is committed.
- No skill was found for the Node host service, the translation checker, or the day features (habits, places, plan); those workflows are plain actions.
- No `server/` or `server-personal/` directory exists: the family/household and personal-VPS specs are unbuilt (searched the tree for `server*/`).
- `PromptCoverageTest` and `SettingsGuideTest` exist and are the gates: every `ToolSpec` in source and every tool the runtime registers must be described by `AppKnowledge` or its allowlist, and every Settings row must have a guide note.
