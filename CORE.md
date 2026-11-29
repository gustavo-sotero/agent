# CORE.md — Agent (com.past9.phoneaos)

> Core file — always loaded via `instructions` in `opencode.json`. Full detail: `AGENTS.md`. Generated from repo evidence on 2026-11-28; re-run `inithis` when manifests, configs, structure or installed skills change.
> Budget: ≤8 KB / ≤90 lines. One fact per bullet. Every skill listed here was verified on disk and matched to this repo.

## What this is
An Android agent that browses the web, keeps a wiki memory, runs routines and answers in cards; it also runs the day — tasks and insistent reminders, habits, focus sessions, a day plan, a notification inbox and geofenced places — and the phone can hand the work to a paired computer. Sideloaded APK, MIT, no service of its own. Entry: `App.kt` (process graph) → `MainActivity.kt` (Compose NavHost) → `agent/AgentRuntime.kt` and `agent/AgentLoop.kt` (provider-neutral tool loop).

## Stack in one line
Kotlin 2.2.10 + Compose (BOM 2026.09.00, Material 3 1.5.0-alpha29) on AGP 9.1.1 / Gradle 9.3.1 / JDK 17, compileSdk 37, minSdk 28 (`app/build.gradle.kts`); Room 2.7.0 + KSP; modules `app`, `wear`, `wearproto` and three watch faces (`settings.gradle.kts`); geofences use Play Services location 21.3.0.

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
- `targetSdk = 28` is deliberate (the Termux route for downloaded runtimes); lint disables `ExpiredTargetSdkVersion` — do not "fix" it.
- Release needs `-PsigningProps=<file>` and the published key, or updates fail (`tools/check-apk-signature.sh`, `docs/signing-and-key-rotation.md`).
- Roborazzi writes nothing unless `roborazzi.test.record=true` (already set in `app/build.gradle.kts`); a green run can still record no screenshots.
- `app/src/main/jniLibs/` and the runtime assets are git-ignored output of `tools/build-runtime-pack.sh`; never edit them.
- Phone and watch share `applicationId` and signing key — changing either breaks Data Layer pairing (`wear/build.gradle.kts`).
- Unit tests are Robolectric JVM tests: sshd-sftp must be the service-less jar or Robolectric breaks (`app/build.gradle.kts`).

## Skills for this project
Roots: `~/.agents/skills` (policy `always` and delivery loop) and `.agents/skills` (17 Android/Kotlin skills pinned by `skills-lock.json`). Invoke by exact id through the harness skill mechanism; a harness without the id skips the row.

| Skill | Invoke when | Why this repo |
| --- | --- | --- |
| graphify | any task in this repo | universal: persistent knowledge graph over a codebase |
| deep-research | tracing how a flow works before changing it | universal: evidence-backed internal investigation |
| root-cause-investigation | a bug, crash or failing test | universal: diagnose the cause without applying a fix |
| verification-before-completion | before claiming work done | universal: run the checks before asserting success |
| implementation-review | after implementing, before landing | universal: review changes in the same session |
| gradle-run | any `./gradlew` run, or a build failure | six Gradle modules, wrapper 9.3.1, configuration cache on (`gradle.properties`) |
| test-driven-development | adding a feature or fixing a bug | 300 unit-test files under `app/src/test/` |
| using-robolectric-correctly | writing or debugging a JVM unit test | Robolectric 4.16.1, `includeAndroidResources`, NATIVE graphics (`app/build.gradle.kts`) |
| testing-coroutines-with-runtest | testing suspend or Flow code | `kotlinx-coroutines-test` 1.10.2; loop and services are coroutine-based |
| compose-ui-testing-patterns | UI test or screenshot change | Roborazzi 1.75.0, screenshots in light and dark (`README.md`) |
| compose-state-and-effects | Compose screen, state or effect work | Compose NavHost UI in `MainActivity.kt` and `ui/` |
| kotlin-concurrency-and-flow | scope, Flow or cancellation work | foreground services and `StateFlow` state (`system/`, `agent/AgentRuntime.kt`) |
| wear-compose-m3 | Wear OS screen work | `wear/` uses wear-compose-material3 1.7.1 (`libs.versions.toml`) |
| wear-widgets | tile or complication work | `wear/AgentTile.kt` and `AgentComplication.kt` on protolayout 1.4.2 |
| android-intent-security | touching exported components or automation intents | exported services/receivers plus `RUN_ROUTINE` broadcasts (`AndroidManifest.xml`, `automation/`) |

## Playbooks
### Feature or tool change
1. **deep-research** — map the flow (loop, tool registry, Room store) with file:line evidence.
2. **test-driven-development** — write the failing test first in `app/src/test/`.
3. **Plain action (no skill)** — implement in the owning package (`agent/`, `tools/`, `data/`).
4. **implementation-review** — review the diff for regressions and missing tests.
5. **verification-before-completion** — run `./gradlew testDebugUnitTest` and quote the result.

### Bug, crash or failing test
1. **root-cause-investigation** — reproduce, separate trigger from cause, no fix yet.
2. **Plain action (no skill)** — reproduce on the JVM suite, or `:app:connectedDebugAndroidTest` for WebView.
3. **gradle-run** — drive the failing task and read its output.
4. **test-driven-development** — pin the cause with a failing test, then fix it.
5. **verification-before-completion** — suite green, evidence quoted.

### Compose UI or screenshot change
1. **compose-state-and-effects** — state ownership, hoisting and effects.
2. **compose-ui-testing-patterns** — semantics plus a Roborazzi screenshot in both themes.
3. **Plain action (no skill)** — run `./gradlew testDebugUnitTest` to record the new images.
4. **verification-before-completion** — confirm the recorded images and a green run.

### Watch (Wear OS) change
1. **wear-compose-m3** — screens and layout in `wear/`.
2. **wear-widgets** — tile and complication surfaces.
3. **gradle-run** — build and test the `wear` module.
4. **verification-before-completion** — evidence, then bump `wear/` version if shipping.

### Release
1. **Plain action (no skill)** — bump `versionCode`/`versionName` in `app/build.gradle.kts` (and `wear/`).
2. **gradle-run** — `./gradlew assembleRelease -PsigningProps=<file>`.
3. **Plain action (no skill)** — `tools/check-apk-signature.sh` against the published certificate.
4. **verification-before-completion** — signature matches and the suite is green.

### Upstream update (the original project moved)
1. **Plain action (no skill)** — `tools/upstream-sync.sh status`: behind/ahead, conflicts, owned-path hits.
2. **Plain action (no skill)** — `tools/upstream-sync.sh snapshot`, then commit the tree; `merge` refuses a dirty one.
3. **Plain action (no skill)** — `tools/upstream-sync.sh merge`, resolve every conflict by keeping both sides, then `assembleDebug`: a conflict-free merge can still break a contract two files share.
4. **verification-before-completion** — `tools/upstream-sync.sh verify` (suite vs baseline, translations, Room, registry).
5. **Plain action (no skill)** — merge into `main` with `Upstream: merge … at <tip>`; never rebase, never force-push. Log it in `docs/upstream.md`.

## Read next
- `AGENTS.md` — full reference: stack, structure, architecture, environment, traps, gaps.
- `README.md` — user-facing behaviour, install, setup and risks.
- `docs/` — `features.md`, `reminders.md`, `places.md`, `wear.md`, `wake-word.md`, `live-voice.md`, `signing-and-key-rotation.md`, `automation-macrodroid.md`; plans live under `docs/plans/`.
