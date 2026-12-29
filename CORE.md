# CORE.md — Agent (com.past9.phoneaos)

> Core file — always loaded via `instructions` in `opencode.json`. Full detail: `AGENTS.md`. Generated from repo evidence on 2026-12-24; re-run `inithis` when manifests, configs or skills change.
> Budget: ≤8 KB / ≤90 lines. Every skill here was verified on disk.

## What this is
An Android agent that browses the web, keeps a wiki memory, runs routines, answers in cards and runs the day (tasks/reminders, habits, focus, day plan, lists, calendar, approvals, capture, inbox, geofenced places, Activity), can hand work to a paired computer, plus opt-in P2/A7 uncommitted. Sideloaded APK, MIT, no service of its own by default; optional personal server in `server-personal/` (Bun/TS, F1–F12), fixtures in `contracts/`; family `server/` still spec (`docs/specs/`). Entry: `App.kt` → `MainActivity.kt` → `agent/AgentRuntime.kt`/`AgentLoop.kt`.

**Estado (2026-12-24):** `main` em `11f6b3f5` (0.15.83/186) + correções não commitadas da auditoria fria (A1–A7/P2, FCM opcional `-Pfirebase*` + push-token no servidor, MCP stdio via runtime Node, bridge host-proxy WSS + stream/takeover UI, biometria de plataforma, checkout fill/recibos, biblioteca câmera/fila/uso, reuniões áudio/calendário/share, limite 4 agentes em salas, Activity política/status, flags P2 na tela Autonomia). Room v20; migrações servidor `001`–`012`; `bun test` 265/55; traduções 54 locales 0 problemas/28 testes; 61 testes targeted passaram após correções; suíte completa/device/live/screenshots registrados em `docs/verification-capacidades-2026-12-17.md`. Abertos: UI de contatos em Settings (extras opcionais apenas), tela CRM opcional, device/live/screenshots e prova live de provedores; família `server/` não construída.
## Stack in one line
Kotlin 2.2.10 + Compose (BOM 2026.09.00, Material 3 1.5.0-alpha29), AGP 9.1.1 / Gradle 9.3.1 / JDK 17, compileSdk 37, minSdk 28; Room 2.7.0 + KSP (1–12 + `13.json`–`20.json`; árvore v20); modules `app`/`wear`/`wearproto` + 3 watch faces; personal server Bun/TS zero deps, SQLite WAL migrations 001–012 (`server-personal/`).

## Commands that matter
```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest                  # unit + Robolectric + Roborazzi, every module
./gradlew :app:connectedDebugAndroidTest     # real WebView; needs phone/emulator
./tools/build-runtime-pack.sh                # only for subscription runtimes
python3 scripts/check-translations.py
cd server-personal && bun test              # 55 files / 265 tests, temp dirs only
bun test test/fixtures.test.ts               # from server-personal; also test/contracts.test.ts
./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.contracts.ContractFixturesTest"
```
## Rules that bite
- **O app se conhece e sabe instruir.** `AppKnowledge.kt`/`SettingsGuide.kt` são a fonte; tool/capacidade/tela/seção/linha nova ou removida atualiza fonte, prompts (`AgentRuntime`, `LiveAssistCore`, `CallController`), `docs/features.md` e `assist/ScreenContext.kt` no mesmo commit. `open_settings` abre e rola; `settings_status` lê o estado; só `work_hours`/`commitment_defaults` mudam padrões (chave/modelo/voz/wake word/pareamento/permissões/reset são UI-only) — nunca diga que mudou o que não tem tool. `PromptCoverageTest`/`SettingsGuideTest` são os portões.
- `targetSdk = 28` is deliberate (Termux route); lint disables `ExpiredTargetSdkVersion` — don't "fix" it.
- Release needs `-PsigningProps=<file>` + published key (`tools/check-apk-signature.sh`, `docs/signing-and-key-rotation.md`).
- Roborazzi writes nothing unless `roborazzi.test.record=true`; green run still records nothing.
- `app/src/main/jniLibs/` and runtime assets are git-ignored output; never edit.
- Phone and watch share `applicationId` and signing key — either breaks pairing.
- JVM tests are Robolectric: sshd-sftp must be the service-less jar.
- **Server/contracts:** `server-personal/` zero runtime deps; SQL migrations checksummed (never edit, add next); `bun test` temp dirs, never `/data`; only `agent-server` public; Chromium/ffmpeg/Whisper/OAuth/mail/LLM/payment fake-tested; fixture change updates Kotlin + Bun together; no secrets in fixtures/.env/logs/APK.
- **App server gating:** server tools register only when `ServerLink.configured` (stale: `server_not_configured`); P2 tools stay flagged off until enabled (toggles on Autonomy); no authoritative Room copy; local equivalents work with no VPS; optional FCM needs the four `-Pfirebase*` build properties and only data-only sync wakes the poller (15-minute fallback while signed in when off); persistent host frame stream exists (HostStreamBridge/HostStreamManager); don't claim live device/provider proof, CRM/rooms compose UI, Settings contact-field UI or roborazzi runs.
## Skills for this project
Roots: `~/.agents/skills` (`always` ids + delivery) and `.agents/skills` (17 Android/Kotlin skills); invoke by exact id.

| Skill | Invoke when | Why this repo |
| --- | --- | --- |
| graphify | any task in this repo | universal codebase knowledge graph |
| deep-research | trace a flow before changing it | evidence-backed investigation |
| root-cause-investigation | bug/crash/failing test | diagnosis before fix |
| verification-before-completion | before claiming done | run checks first |
| implementation-review | after implementing, before landing | same-session review |
| gradle-run | `./gradlew` run/build failure | six modules, wrapper 9.3.1 |
| test-driven-development | new feature or bug fix | 509 test files in `app/src/test/` |
| using-robolectric-correctly | writing/debugging JVM unit test | Robolectric 4.16.1, NATIVE graphics |
| testing-coroutines-with-runtest | testing suspend/Flow code | `kotlinx-coroutines-test` 1.10.2 |
| compose-ui-testing-patterns | UI test or screenshot change | Roborazzi 1.75.0 light/dark |
| compose-state-and-effects | Compose screen/state/effect work | NavHost UI in `MainActivity.kt`/`ui/` |
| kotlin-concurrency-and-flow | scope, Flow or cancellation work | foreground services, `StateFlow` |
| wear-compose-m3 | Wear OS screen work | `wear/` uses wear-compose-material3 1.7.1 |
| wear-widgets | tile or complication work | `AgentTile.kt`, `AgentComplication.kt` |
| android-intent-security | exported components/automation intents | exported services/receivers, `RUN_ROUTINE` |
## Playbooks
### Feature or tool change
1. **deep-research** — map flow (loop, registry, Room) with file:line evidence.
2. **test-driven-development** — failing test first in `app/src/test/`.
3. **Plain action** — implement; update `AppKnowledge`/`SettingsGuide`, prompts, `docs/features.md`, strings.
4. **implementation-review** — check regressions/missing tests.
5. **verification-before-completion** — `./gradlew testDebugUnitTest`; `cd server-personal && bun test`.
### Bug, crash or failing test
1. **root-cause-investigation** — reproduce; separate trigger from cause; no fix yet.
2. **Plain action** — reproduce on JVM suite (or `:app:connectedDebugAndroidTest` for WebView).
3. **gradle-run** — drive the failing task, read output.
4. **test-driven-development** — pin cause with failing test, then fix.
5. **verification-before-completion** — suite green, evidence quoted.
### UI change (Compose or watch)
1. **compose-state-and-effects** — state ownership, hoisting, effects.
2. **compose-ui-testing-patterns** — semantics + Roborazzi light/dark screenshot.
3. **wear-compose-m3** / **wear-widgets** — only `wear/` surfaces.
4. **Plain action** — `./gradlew testDebugUnitTest` records images.
5. **verification-before-completion** — images confirmed, run green.
### Release
1. **Plain action** — bump `versionCode`/`versionName` in `app/` and `wear/`.
2. **gradle-run** — `./gradlew assembleRelease -PsigningProps=<file>`; `tools/check-apk-signature.sh`.
3. **verification-before-completion** — signature matches, suite green.
### Upstream update
1. **Plain action** — `tools/upstream-sync.sh status`; `snapshot`; `merge` refuses dirty tree.
2. **Plain action** — `tools/upstream-sync.sh merge`, keep both sides, `assembleDebug`.
3. **verification-before-completion** — `tools/upstream-sync.sh verify`.
4. **Plain action** — merge to `main` with `Upstream: merge … at <tip>`; never rebase/force-push; log `docs/upstream.md`.
## Read next
- `AGENTS.md` (detail), `TODO.md` (pending gates/manual checks), `README.md` (user behaviour/risk).
- `docs/` — `features.md`, `docs/verification-capacidades-2026-12-17.md`, `server-personal/README.md`.
