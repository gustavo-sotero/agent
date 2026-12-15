# CORE.md — Agent (com.past9.phoneaos)

> Core file — always loaded via `instructions` in `opencode.json`. Full detail: `AGENTS.md`. Generated from repo evidence on 2026-12-07; re-run `inithis` when manifests, configs or skills change.
> Budget: ≤8 KB / ≤90 lines. Every skill here was verified on disk.

## What this is
An Android agent that browses the web, keeps a wiki memory, runs routines and answers in cards; it also runs the day — tasks and insistent reminders, habits, focus, day plan, lists, calendar, approvals, capture, notification inbox, geofenced places and an Activity log — and can hand the work to a paired computer. Sideloaded APK, MIT, no service of its own; house server and personal VPS are specs only (`docs/specs/`). Entry: `App.kt` (process graph) → `MainActivity.kt` (Compose NavHost) → `agent/AgentRuntime.kt` and `agent/AgentLoop.kt` (provider-neutral tool loop).

**Estado (2026-12-07):** `main` em 0.15.83/186; os lotes de 2026-12-04/05 estão entregues mas sem commit — 394 modificados + 119 novos, PR e checagens manuais pendentes (`TODO.md`).

## Stack in one line
Kotlin 2.2.10 + Compose (BOM 2026.09.00, Material 3 1.5.0-alpha29) on AGP 9.1.1 / Gradle 9.3.1 / JDK 17, compileSdk 37, minSdk 28 (`app/build.gradle.kts`); Room 2.7.0 + KSP (schemas 1–12); modules `app`, `wear`, `wearproto` and three watch faces (`settings.gradle.kts`); geofences use Play Services location 21.3.0.

## Commands that matter
```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest                  # unit + Robolectric + Roborazzi, every module
./gradlew :app:connectedDebugAndroidTest     # real WebView; needs a phone or emulator
./tools/build-runtime-pack.sh                # only for the subscription runtimes
python3 scripts/check-translations.py
```

## Rules that bite
- **O app se conhece e sabe instruir.** `agent/AppKnowledge.kt` e `agent/SettingsGuide.kt` são a fonte; tool/capacidade/tela/seção/linha nova, renomeada ou removida atualiza também `AgentRuntime.systemPrompt`, `LiveAssistCore`, `CallController`, `docs/features.md` e, quando a nota do assistente ou `screen_*` mudar, `assist/ScreenContext.kt`, no mesmo commit. `open_settings` abre e rola até a seção; `settings_status` lê o estado; só `work_hours` e `commitment_defaults` mudam padrões (chave/modelo/assinatura/roteamento/voz/wake word/retenção/perfis/allowlists/pareamento/permissões/reset são UI-only) — nunca diga que mudou o que não tem tool. `PromptCoverageTest` e `SettingsGuideTest` são os portões.
- `targetSdk = 28` is deliberate (Termux route for downloaded runtimes); lint disables `ExpiredTargetSdkVersion` — don't "fix" it.
- Release needs `-PsigningProps=<file>` and the published key, or updates fail (`tools/check-apk-signature.sh`, `docs/signing-and-key-rotation.md`).
- Roborazzi writes nothing unless `roborazzi.test.record=true` (already set in `app/build.gradle.kts`); a green run can still record nothing.
- `app/src/main/jniLibs/` and the runtime assets are git-ignored output of `tools/build-runtime-pack.sh`; never edit them.
- Phone and watch share `applicationId` and signing key — changing either breaks Data Layer pairing (`wear/build.gradle.kts`).
- Unit tests are Robolectric JVM tests: sshd-sftp must be the service-less jar or Robolectric breaks (`app/build.gradle.kts`).

## Skills for this project
Roots: `~/.agents/skills` (`always` ids + delivery loop) and `.agents/skills` (17 Android/Kotlin skills, `skills-lock.json`). Invoke by exact id; a harness without the id skips the row.

| Skill | Invoke when | Why this repo |
| --- | --- | --- |
| graphify | any task in this repo | universal: persistent knowledge graph over a codebase |
| deep-research | tracing how a flow works before changing it | universal: evidence-backed internal investigation |
| root-cause-investigation | a bug, crash or failing test | universal: diagnosis before a fix |
| verification-before-completion | before claiming work done | universal: run the checks first |
| implementation-review | after implementing, before landing | universal: same-session review |
| gradle-run | any `./gradlew` run, or a build failure | six Gradle modules, wrapper 9.3.1, configuration cache (`gradle.properties`) |
| test-driven-development | adding a feature or fixing a bug | 400 unit-test files under `app/src/test/` |
| using-robolectric-correctly | writing or debugging a JVM unit test | Robolectric 4.16.1, NATIVE graphics, `includeAndroidResources` (`app/build.gradle.kts`) |
| testing-coroutines-with-runtest | testing suspend or Flow code | `kotlinx-coroutines-test` 1.10.2; loop and services are coroutine-based |
| compose-ui-testing-patterns | UI test or screenshot change | Roborazzi 1.75.0 screenshots, light and dark (`README.md`) |
| compose-state-and-effects | Compose screen, state or effect work | Compose NavHost UI in `MainActivity.kt` and `ui/` |
| kotlin-concurrency-and-flow | scope, Flow or cancellation work | foreground services and `StateFlow` (`system/`, `agent/AgentRuntime.kt`) |
| wear-compose-m3 | Wear OS screen work | `wear/` uses wear-compose-material3 1.7.1 (`libs.versions.toml`) |
| wear-widgets | tile or complication work | `wear/AgentTile.kt`, `AgentComplication.kt` on protolayout 1.4.2 |
| android-intent-security | exported components or automation intents | exported services/receivers and `RUN_ROUTINE` broadcasts (`AndroidManifest.xml`, `automation/`) |

## Playbooks
### Feature or tool change
1. **deep-research** — map the flow (loop, tool registry, Room store) with file:line evidence.
2. **test-driven-development** — failing test first in `app/src/test/`.
3. **Plain action (no skill)** — implement in the owning package and update the self-description in the same change (`agent/AgentRuntime.kt:524`, `assist/LiveAssistCore.kt`, `voice/CallController.kt`, `assist/ScreenContext.kt:232`, `docs/features.md`).
4. **implementation-review** — review the diff for regressions and missing tests.
5. **verification-before-completion** — `./gradlew testDebugUnitTest`, result quoted.
### Bug, crash or failing test
1. **root-cause-investigation** — reproduce, separate trigger from cause, no fix yet.
2. **Plain action (no skill)** — reproduce on the JVM suite, or `:app:connectedDebugAndroidTest` for WebView.
3. **gradle-run** — drive the failing task, read its output.
4. **test-driven-development** — pin the cause with a failing test, then fix it.
5. **verification-before-completion** — suite green, evidence quoted.
### UI change (Compose or watch)
1. **compose-state-and-effects** — state ownership, hoisting and effects.
2. **compose-ui-testing-patterns** — semantics plus a Roborazzi screenshot in both themes.
3. **wear-compose-m3** and **wear-widgets** — only for `wear/` screens, tiles or complications.
4. **Plain action (no skill)** — `./gradlew testDebugUnitTest` records the new images.
5. **verification-before-completion** — recorded images confirmed, run green.
### Release
1. **Plain action (no skill)** — bump `versionCode`/`versionName` in `app/build.gradle.kts` (and `wear/`).
2. **gradle-run** — `./gradlew assembleRelease -PsigningProps=<file>`.
3. **Plain action (no skill)** — `tools/check-apk-signature.sh` against the published certificate.
4. **verification-before-completion** — signature matches, suite green.
### Upstream update (the original project moved)
1. **Plain action (no skill)** — `tools/upstream-sync.sh status`: behind/ahead, conflicts, owned-path hits.
2. **Plain action (no skill)** — `tools/upstream-sync.sh snapshot`, then commit; `merge` refuses a dirty tree.
3. **Plain action (no skill)** — `tools/upstream-sync.sh merge`, keep both sides in every conflict, then `assembleDebug`: a clean merge can still break a shared contract.
4. **verification-before-completion** — `tools/upstream-sync.sh verify` (suite vs baseline, translations, Room, registry).
5. **Plain action (no skill)** — merge into `main` with `Upstream: merge … at <tip>`; never rebase or force-push; log it in `docs/upstream.md`.

## Read next
- `AGENTS.md` — full reference: stack, structure, architecture, environment, traps, gaps.
- `TODO.md` — pending work: self-knowledge gate and manual checks of the uncommitted batches.
- `README.md` — user-facing behaviour, install, setup and risks.
- `docs/` — start at `features.md`; `docs/specs/` holds proposals (family, capabilities, VPS); plans under `docs/plans/`.
