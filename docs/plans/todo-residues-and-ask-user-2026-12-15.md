# TODO residues, self-knowledge truth and ask_user card — 2026-12-15

**Status:** READY FOR IMPLEMENTATION
**Date:** 2026-12-15
**Scope:** `TODO.md` at 2026-12-15 (batch 3 closure, UI/UX audit residues, self-knowledge audit P0–P2, ask_user card report, upstream follow-ups)
**Spec:** `TODO.md`; `docs/plans/history/ui-ux-audit-remediation-2026-12-07.md`; `docs/plans/agent-self-knowledge-and-app-manual-2026-12-14.md`; `docs/plans/reliability-batch3-2026-12-05.md`; the 2026-12-15 read-only self-knowledge and ask_user reports summarised in `TODO.md`.

> **For agentic workers:** Use `implement-spec` with `test-driven-development` per task. Keep each workstream in its own commit/PR slice when practical. Run `implementation-review` before landing and `verification-before-completion` with the quoted command output. Do not claim device-only wiring is proved by a JVM test.

> **Goal:** Close every actionable residue in the 2026-12-15 `TODO.md` — real failure branches in five screens, saveable plan sheet, habit deep link, real-transport `RemoteAnswerTest` conflict cases, folder-scoped Portuguese translation allowlist, explicit 48 dp chips, honest proof boundaries for Chat search and wiring, self-knowledge claims that match code, the native stateful `ask_user` card, and upstream hygiene — while preserving the existing dirty-tree work and all compatibility contracts.

> **Architecture:** Extend the existing pure engines/state owners instead of adding parallel systems: `ui/Loads.kt` gets an explicit failure-carrying flow envelope; `PlanSheetState` gets a codec-backed `Saver`; Settings metadata gets one visibility/label contract shared by `Settings`, `SettingsGuide`, `SettingsStatusTool` and `OpenSettingsTool`; `AppKnowledge`/`SettingsGuide` remain canonical English sources with localized UI labels resolved at the Android edge; `ask_user` moves from stateless OpenUI buttons to a Compose-native, stateful card while keeping the existing `meta.answer`/RPC/watch strings compatible.

> **Tech Stack:** Kotlin 2.2.10, Jetpack Compose (BOM 2026.09.00, Material 3 1.5.0-alpha29), Navigation Compose 2.8.9, Room 2.7.0 + KSP, WorkManager, kotlinx-coroutines-test 1.10.2, Robolectric 4.16.1, Roborazzi 1.75.0, OkHttp MockWebServer, JUnit 4; Python translation checker (`scripts/check-translations.py`, stdlib); GitHub Actions; Bash (`tools/upstream-sync.sh`).

> **Decisions to veto:** D3, D18, D19 and D20 are product-visible defaults (`default — vetoable`): Calendar habit deep link, single-choice answers on first tap, multi/custom Send, keeping the injected No as an exclusive last option, answered cards staying expanded, multiple/custom phone-first, option limit staying 2–4, and `meta.answer` formatting. Flip paths are written in §3. All other decisions are evidence-backed, judgment calls or user-confirmed as labelled in §3.
>
> **Review Focus:** (1) no secret in `settings_status`/`open_settings` output; (2) first-answer-wins and failure rollback in `submitQuestionAnswer`; (3) hidden Settings visibility and localized labels; (4) translated allowlist locale isolation; (5) no false wiring claims from JVM/source-grep tests; (6) prompt budgets and `PromptCoverageTest`/`SettingsGuideTest` stay green after capability text changes; (7) multi/custom compatibility on notification/watch/remote.
>
> **Global Constraints:**
> - Do not modify `app/src/main/jniLibs/`, runtime assets or generated schema files by hand; no new Room schema is required by this plan.
> - Keep `targetSdk = 28`, the release-signing guard, and phone/watch shared `applicationId`/signing key untouched.
> - Never add, rename or remove a tool, capability, drawer screen, Settings section or Settings row without updating `agent/AppKnowledge.kt`, `agent/SettingsGuide.kt`, prompts and `docs/features.md` in the same commit; `PromptCoverageTest` and `SettingsGuideTest` are the gates.
> - Mutating setting tools remain exactly the documented set; this plan adds `inbox_mute` to that set. Every other Settings row stays UI-only and `settings_status` is read-only.
> - No secret values in tool output, logs, tests or docs: no API key, automation token/URL with token, macro webhook id, or pairing secret.
> - Keep canonical prompt text English; user-visible labels come from Android string resources and may differ by locale.
> - Existing dirty tree is user work: do not reset, rebase, force-push or discard unrelated changes. Stage only files owned by the active workstream.
> - New user-visible strings must pass `python3 scripts/check-translations.py`; preserve placeholders/HTML/escaped apostrophes.

---

## 1. Context

`TODO.md` (updated 2026-12-15) still lists four kinds of open work on top of an already delivered, uncommitted tree:

1. **Reliability batch 3 closure** (§16 manual device checks, commit by workstream, PR with D5 risk note, mark the reliability plan and move it to `docs/plans/history/` after the PR).
2. **UI/UX audit residues** from 2026-12-07 (plan closed 2026-12-14): five screens with no failure branch, `planState` lost on rotation, calendar habit lines opening the Habits list instead of the habit, false-transport `RemoteAnswerTest` conflicts, a `pt` translation allowlist that relaxes both Portuguese locales, raw `FilterChip`s without an explicit 48 dp floor, screenshots already human-reviewed, JVM wiring-proof limits, and `ChatSearchTest` injecting `olderHidden`.
3. **Self-knowledge audit residues** (read-only report, 2026-12-15): P0 contradictions (`inbox_mute` writes Settings while prompts/docs call Inbox UI-only; `settings_status` incomplete and reports the wrong subscription model/routes; `quiet_hours` missing from the `settings` capability tool list; guide labels English vs localized UI and no search mention), P1 drift (allowlist justifications not matching actual prompt bullets; `open_settings` claiming success for hidden sections; partial screens list; fixed VOICE/CALL prose not derived from capabilities), P2 gaps (POWER guide omits OpenCode/Antigravity; tests guarantee registration not truth; helpers/routines have no Settings/screens handoff).
4. **`ask_user` card report** (2026-12-15): current OpenUI buttons cannot express selected/disabled/checkbox/radio/input/submit; single-tap cards stay tappable and answered cards collapse to a chip; no multiple choice or custom “Other” answer; notification/watch/remote fallbacks need explicit behaviour.
5. **Upstream follow-ups** (2026-11-29): no `.gitattributes` (LF normalisation), no weekly `upstream-drift` workflow, and no decision recorded for the existing opt-in `tools/hooks/pre-commit` and `.gitleaks.toml`.

Current code evidence:

- `ui/Loads.kt:1-80`: `rememberLoaded` runs `withContext(Loads.io) { load() }` with no catch; `rememberLoad` catches into `Loaded.Failed`; `flowArrived` calls `flow.first()` with no catch and only yields a boolean. Focus (`MainActivity.kt:1022-1055`), Inbox (`:1081-1116`), Places (`:1117+`), Habits (`:1538-1578`) and Routines (`:1842-1857`) therefore have loading/empty states but no failure or retry state.
- `MainActivity.kt:760-799`: `planState` uses `remember`, not `rememberSaveable`; `planEpochDay` (`:763`) is already saveable. `PlanSheetState` lives at `ui/cards/PlanProposalCard.kt:42-49`; `PlanPreview` at `plan/PlanApply.kt:14-31`; `TaskRow` at `data/Db.kt:72-119`.
- `ui/screens/Calendar.kt:316-317` calls `onOpenHabit(entry.habit)`; `MainActivity.kt:1413-1414` navigates to `Routes.Habits` (`launchSingleTop`) and `PlanWiringGuardTest.kt:34-38` pins that source string. `Habits.kt` already has a detail sheet (`editingId`/`HabitDetailSheet`), but no route argument selects a habit.
- `RemoteAnswerTest.kt:1-112` already drives real `RemoteSession.answer` with `RpcClient`/MockWebServer for one successful answer and a settled second tap. Missing: conflict RPC errors for every `CardConflict` variant (`ui/screens/ApprovalCard.kt:294-324`) and the ordinary-failure branch (`RemoteSession.kt:727-775`).
- `scripts/check-translations.py`: `lang_of` reduces `values-pt-rBR` and `values-pt-rPT` to `pt`; allowlist lines are `<lang-or-*> <key>`; only these two folders are `STRICT` (one-word English threshold). `scripts/translation-allowlist.txt:7310-7338` currently has 29 `pt ` lines (TODO says 33; implementation must audit the real values, not trust either count). R7 means no blanket exemption for `pt`, not “no `pt` keys”.
- Raw `FilterChip` appears 26 times; those without an explicit floor include `ui/screens/Habits.kt:622`, `Reliability.kt:219`, `ReliabilityQuietHours.kt:156,165`, `Voice.kt:85`; app `ChoiceChips` already declares the target.
- `agent/AppKnowledge.kt:1-141`, `agent/SettingsGuide.kt:1-150`, `tools/SettingsStatusTool.kt:1-75`, `tools/OpenSettingsTool.kt:1-42`, `agent/AgentRuntime.kt:560-669`, `ui/screens/Settings.kt:250-545,895-899`, `data/Settings.kt:1-580`, `tools/InboxTools.kt:53-66`, `docs/features.md:109`, and the flat tests `PromptCoverageTest`, `SettingsGuideTest`, `AppKnowledgeTest`, `VoiceKnowledgeTest`, `SettingsStatusToolTest` carry the self-knowledge state described in `TODO.md`.
- `tools/CoreTools.kt:24-33`, `agent/AgentLoop.kt:20-38`, `agent/AgentRuntime.kt:1275-1329,2164-2215`, `ui/openui/AskCard.kt`, `ui/screens/Chat.kt:1710-1727`, `system/Phone.kt:34-60`, `wear/WatchStateBuilder.kt:40-61`, `tools/DeviceTools.kt:197-260` and `remote/CommandQuestions.kt:19-43` carry the current stateless ask implementation.
- Upstream: `.gitattributes` is absent; `.github/workflows/secret-scan.yml` is the only workflow; `tools/hooks/pre-commit` and `.gitleaks.toml` exist but `core.hooksPath` is unset; `tools/upstream-sync.sh` defines exit codes 0/10/11/20/1 with 10/11 meaning behind/ahead-with-conflicts.

## 2. Goal / Non-Goals

**Goals**

- Give Focus, Lugares (Places), Inbox, Hábitos and Rotinas a real loading/failed/ready path with a retry action that retries the actual load, covered by tests with throwing loaders/flows.
- Keep the plan sheet open and populated across configuration changes for Ready/Failed/Unavailable, and never restore a stuck Loading state.
- Make a Calendar habit line open that habit's detail (falling back to the Habits list only if the habit no longer exists), with a navigation test and updated wiring guard.
- Add false-transport conflict and ordinary-failure cases to `RemoteAnswerTest` using the real `RemoteSession.answer`/`RpcClient`/MockWebServer path.
- Split Portuguese allowlist exemptions by exact folder, remove exemptions that are not genuinely needed, and keep strict English checks for both Portuguese folders.
- Put every chip behind an explicit 48 dp minimum (shared wrapper or `ChoiceChips`) and prevent raw regressions.
- Replace `ChatSearchTest`'s injected `olderHidden` with a Room-backed result; explicitly mark the proof boundary of unit/source-grep wiring tests in comments and docs without pretending they are end-to-end tests.
- Make self-knowledge claims true and testable: `inbox_mute` as the fourth mutating tool everywhere; complete, mode-correct, secret-free `settings_status`; `quiet_hours` listed in `settings`; localized UI labels plus Settings search in `open_settings`; hidden-section check; synced allowlist justifications; complete screens list; capability-derived VOICE/CALL blocks; all `SubKind` entries in the guide; truth tests instead of registration-only tests; concise non-main Settings/screens handoff.
- Deliver a native, accessible, stateful `ask_user` card supporting single-choice, multiple-choice and custom “Other…” with sending/failure/locked semantics, while notifications/watch/remote/desktop remain backward-compatible and multi/custom is phone-first.
- Record decisions for upstream LF normalisation, a weekly upstream-drift issue workflow, and the opt-in gitleaks hook.
- Close batch 3 operationally once the manual device checks are recorded and the PR carries the D5 risk note.

**Non-Goals**

- No new Room schema version, no data migration, no new dependency (no serialization library; use existing `org.json`/primitives).
- No new Settings mutation tools beyond documenting `inbox_mute`; no ability to change API keys, provider, model, subscription, routing, voice, wake word, retention, browser profiles, automation allowlists, pairing, permissions, reset, etc. from tools.
- No new `device.ask` / Wear Data Layer protocol for multiple-choice or custom answers in this pass; computer/watch/notification route multi/custom to the phone card.
- No desktop/repository changes outside this repo; no change to the remote contract beyond the phone-side handling described here.
- No new screenshot review round: 2026-12-14 human review is accepted as recorded; screenshots are evidence artifacts, not semantic layout assertions.
- No conversion of all source-grep wiring guards into device tests; only the explicitly listed Room-backed Chat-search proof and new integration tests are added.
- No rebase, force-push, history rewrite, upstream merge or mass line-ending commit mixed with functional changes.
- No edits to `TODO.md` or project code as part of writing this plan; the slices below do that during implementation.

## 3. Decisions

Each decision is closed for implementation; `evidence` citations, `judgment` calls and `user-confirmed` facts are labelled, and every product-visible choice is `default — vetoable` with a flip path. No decision is `assumed`.

| ID | Decision | Basis |
| --- | --- | --- |
| D1 | Add one reusable failure-carrying flow envelope (`FlowLoad`/`Loaded.Failed` reuse) and migrate all five screens to it; `flowArrived` is not extended with a side-channel failure boolean. Failed state renders existing `ErrorState` with Retry wired to the real loader/flow key. | `judgment` (`ui/Loads.kt:1-80`, `ui/Components.kt:300-379`) |
| D2 | Persist `PlanSheetState` with a custom `Saver<PlanSheetState, String>` backed by an `org.json` codec covering every `PlanPreview`/`Block`/`NotFit`/`TaskRow` field; restored `Loading` restarts the preview load once. `Closed` is saved as null. | `judgment` (`MainActivity.kt:760-799`, `PlanProposalCard.kt:42-49`; no new dependency) |
| D3 | Calendar habit click navigates to a Habits route with an optional `habitId` argument that opens `HabitDetailSheet` for that habit; if not found (or already deleted) it opens the Habits tab as today. The existing `Routes.Habits` navigation remains valid. | `default — vetoable` (`MainActivity.kt:1413-1414`, `Habits.kt` detail sheet). Flip path: keep the current list navigation and document the declared plan limit instead of deep-linking. |
| D4 | Expand `RemoteAnswerTest` on the real `RemoteSession.answer` + `RpcClient` + MockWebServer path. Cover each `CardConflict` variant returned as `ok:false` and the ordinary failure branch; do not add a test-only transport seam. | `evidence app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt:727-775`, `evidence app/src/main/java/com/past9/phoneaos/ui/screens/ApprovalCard.kt:294-324` |
| D5 | Allowlist syntax supports exact Android folder qualifiers first (`values-pt-rBR <key>`, `values-pt-rPT <key>`), then language (`pt <key>`), then `* <key>`. Audit every current `pt` line against both folder values; use exact-folder lines whenever only one locale is genuinely identical to English. R7 is preserved: no blanket `pt` exemption. | `evidence scripts/check-translations.py:106-126,241-264,294-366` |
| D6 | Introduce an app-level chip wrapper (or migrate to `ChoiceChips`) that always applies `Modifier.heightIn(min = MinTarget)` (48.dp). Migrate all raw `FilterChip` call sites; add a source/audit test forbidding unwrapped raw `FilterChip` in `app/src/main`. | `judgment` (`TargetSizeTest.kt:42`, raw `FilterChip` call sites) |
| D7 | Keep `ChatSearchTest` as the pure UI test and add a Robolectric Room-backed test that computes `olderHidden` from `db.chat().olderCount(window)` and drives `ChatScreen` through Show older. No production API change unless a small extraction is needed to share the paging calculation. | `judgment` (`MainActivity.kt:268-270`, `data/Db.kt:372`, `ChatSearchEscapeTest.kt`) |
| D8 | Accept source-grep and direct-composable tests as unit/UI proofs only. Add comments at the top of `PlanWiringGuardTest`, `DestructiveUndoWiringTest`, `LoadingFirstFrameTest`, `HomeDestinationsTest`, `ShellTest` stating their proof boundary, and record end-to-end wiring as device-only (covered by batch 3 manual checks). Do not add a fake NavHost integration harness that duplicates wiring. | `evidence docs/plans/todo-residues-and-ask-user-2026-12-15.md` (TODO residue 8; existing tests) |
| D9 | `inbox_mute` is the fourth mutating Settings tool. Update `AgentRuntime` SETTINGS sentence, `AppKnowledge` capability/tools and inbox capability, `SettingsGuide` Inbox summary/note, `docs/features.md`, and all mutation-contract tests. Inbox auto-task, retention, allowed apps remain UI-only. | `evidence app/src/main/java/com/past9/phoneaos/tools/InboxTools.kt:53-66`, `evidence app/src/main/java/com/past9/phoneaos/agent/SettingsGuide.kt:94-96`, `evidence docs/features.md:109` |
| D10 | `settings_status` reports only live non-secret state and is mode-correct: in SUBSCRIPTION use `s.subModel`/`s.subHelperModel`; API_KEY uses `s.model`/`s.helperModel`; `routes` are returned only in API_KEY (null otherwise); add the missing fields listed in §5. Never return keys, tokens, webhook ids or tokenised URLs. | `evidence app/src/main/java/com/past9/phoneaos/tools/SettingsStatusTool.kt:22-36`, `evidence app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt:317-441,2053-2059` |
| D11 | Keep canonical English labels in `SettingsGuide`/prompt block, but add a single Settings metadata/localization contract used by `Settings`, the guide and tools so `open_settings` returns localized section/row labels (from the same string resources as the UI) plus the English effect/key. `open_settings` checks visibility before launching; a hidden section is not opened and returns a clear explanation, not “Opened”. Guide/tool text mentions the Settings search field. Closed approach: `SettingsCatalog` owns visibility predicates and a `key -> @StringRes titleRes` map for all 43 rows; `Settings.kt` uses the same visibility predicates and continues to read the same resources, and a Robolectric test asserts each rendered row's title equals the catalog resource in English and pt-BR (no full row rewrite required). | `judgment` (`Settings.kt:495-520,895-899`, `OpenSettingsTool.kt:18-42`, `SettingsTitles.kt:13-30`) |
| D12 | Complete the screens capability list (add Chat, Report, Recordings, Mini-apps/project chats, call surface) and sync every `elsewhere` justification with the actual prompt surface. Where a tool is actually reachable on a surface, name it in that surface's capability/bullet; otherwise rewrite the reason to state its real non-prompt ownership. Add a test that allowlist reasons cannot claim a naming that is absent from the prompt/catalog. | `evidence app/src/main/java/com/past9/phoneaos/agent/AppKnowledge.kt:48,62-118`, `evidence app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt:601-627` |
| D13 | Generate VOICE and CALL blocks from capability texts filtered by surface, then append the fixed safety sentences (voice cannot act in session and must hand over; call says `start_work`/`work_status` are the only truth and never claims a result). Capability text becomes the single source; `VoiceKnowledgeTest` binds to generated output. | `judgment` (`AppKnowledge.kt:132-139`) |
| D14 | POWER guide text derives all subscription labels from `SubKind.entries` (Claude, ChatGPT, OpenCode, Antigravity) so future kinds cannot drift. | `evidence app/src/main/java/com/past9/phoneaos/agent/SettingsGuide.kt:51`, `evidence app/src/main/java/com/past9/phoneaos/data/Settings.kt:15-20` |
| D15 | Add truth tests: `settings_status` vs Settings rows (config rows mapped, action-only rows documented), mutators vs the four-tool rule by static scan of `settings.set*` calls in tools, guide keys/labels/visibility vs Settings metadata, `SubKind` coverage, allowlist staleness (including prefixes), Voice/Call derivation. Keep existing coverage tests. | `judgment` (P2 j) |
| D16 | Non-main helper/routine prompts get one short handoff line for Settings/screens questions (“The main chat answers Settings and app-screen questions; hand the user there; you cannot see or change settings here.”), not the full maps. `PromptCoverageTest` continues to assert helpers/routines do not carry main maps. | `judgment` (`AgentRuntime.kt:604-612`; P2 k) |
| D17 | Native `AskUserCard` replaces OpenUI `AskCard` on question surfaces (Chat, Home needs-you, ProjectChat, Voice, AssistSheet, LiveSheet). Keep `meta.options` and existing `meta.answer` string; add optional `meta.multiple`, `meta.allowCustom`, `meta.answers`, `meta.custom`. Existing cards without flags remain single-choice no-custom. | `evidence app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt:1710-1727`, `evidence app/src/main/java/com/past9/phoneaos/ui/openui/AskCard.kt` |
| D18 | Interaction policy: single-choice (default) answers on first tap; multiple-choice and allowCustom show a Send button. “No” injected by `AskOptions.withNo` stays the last option and is **mutually exclusive** in multiple mode (choosing No clears other picks and vice versa); No alone resolves to `TURNED_DOWN`. The custom “Other…” field is a choice that counts as a selected answer; trimmed non-empty text is required when used. Send is enabled only when a valid selection exists. While sending, all controls disable; failures before the answer is accepted roll back to retryable controls with the prior selection; after an answer is accepted, keep the card expanded in history with the chosen option(s) marked and all controls disabled. | `default — vetoable` (TODO line 58). Flip path: require Send for single too, drop auto-No from multiple-choice, and/or collapse answered history back to a chip; change D18 before coding and update tests/prompt accordingly. |
| D19 | Keep the `ask_user` option schema limit at 2–4 asked options (plus the injected No, at most 5 displayed); do not add an inline “Other” option to the options array. Multiple/custom are phone-card-first: notification shows an “Open on phone” action instead of inline buttons; watch exposes no answer options and directs to the phone; computer/remote falls back to the phone card (no `device.ask` protocol change). Single-choice notifications/watch/remote keep current inline string-option behaviour. | `default — vetoable` (TODO line 58: multiple+custom phone-only initially; protocol compatibility `AskUserTool` 2–4 labels). Flip path: raise the limit (and update schema/notification `fit`/tests) or add protocol fields for remote/watch multiple-choice as a separate plan. |
| D20 | `meta.answer` for multiple/custom stays a human-readable string for existing chips/notifications/model result (selected option labels joined, custom appended as `<localized Other>: <text>`), while `meta.answers` stores the structured array and `meta.custom` the raw text. Single-choice `meta.answer` remains the exact option string for wire compatibility. `AskAnswers` pure helper owns validation/format/parse. | `default — vetoable` (TODO line 55 asks readable model result and old `meta.answer` compatibility). Flip path: use a stable English delimiter/separator or a JSON-only structured result while keeping a legacy string writer; update display/tests. |
| D21 | Upstream: add `.gitattributes` with `* text=auto eol=lf` in its own commit after one `git add --renormalize .`; add a weekly `upstream-drift` workflow (schedule + `workflow_dispatch`) that runs `tools/upstream-sync.sh status`, exits successfully on 0/10/11, opens/updates a single labelled issue when behind (exit 10/11), and fails visibly on unexpected errors (1/20). Keep `tools/hooks/pre-commit` opt-in and `.gitleaks.toml`; document `git config core.hooksPath tools/hooks` in `README.md`/`docs/upstream.md` (whichever owns setup), do not force-install hooks. | `evidence TODO.md:65-67`, `evidence tools/upstream-sync.sh`, `evidence .github/workflows/secret-scan.yml:6-20` |
| D22 | Batch 3 closure is operational: run/record the seven manual device checks in `docs/plans/reliability-batch3-2026-12-05.md` §16, add the D5 risk note to the PR, commit by workstream, mark the reliability plan done and move it to `docs/plans/history/` after the PR merges. This plan does not silently mark checks passed. | `evidence TODO.md:1-15` |
| D23 | Screenshots stay image artifacts; 2026-12-14 human review is accepted. No semantic-layout assertion is promised from `ScreensTest`/`Screens360Test`; future UI changes still require visual review/screenshot refresh. | `user-confirmed` (TODO.md:22: review done, no pending) |
| D24 | Acceptance uses `./gradlew testDebugUnitTest`, `python3 scripts/check-translations.py`, `python3 scripts/test_check_translations.py`, and `./gradlew assembleDebug`; known Windows baseline failures (`HandoffTest`, `MachinesTest`, `RuntimePacksTest`, `ScreenSessionTest` per `.laudo-16.md`) are compared against the baseline, not counted as new regressions. | `evidence AGENTS.md:8, .laudo-16.md` |

## 4. Architecture

```
UI routes (MainActivity)
 ├─ Focus/Inbox/Places/Habits/Routines ──> Loads.kt FlowLoad / rememberLoad ──> ErrorState(retry)
 ├─ PlanSheetHost ──> rememberSaveable(planState, PlanSheetStateSaver) ──> plan/PlanPreviewCodec (org.json)
 ├─ Calendar habit line ──> Routes.habitsWith(id) ──> HabitsScreen(initialHabitId) ──> HabitDetailSheet
 ├─ SettingsScreen ──> SettingsCatalog (entries, visibility, localized labels) ──> SettingsGuide / SettingsStatusTool / OpenSettingsTool
 └─ Question surfaces ──> native AskUserCard ──> AskAnswers/QuestionAnswer ──> runtime answer/record

Agent/runtime
 ├─ AppKnowledge (capabilities, surfaces, elsewhere) ──> block(MAIN/VOICE/CALL) generated + safety suffix
 ├─ SettingsGuide (canonical English, SubKind-derived POWER, Inbox mutator note)
 ├─ AgentRuntime prompt: main maps; non-main short Settings/screens handoff
 └─ ChatContext.askUser -> meta flags -> notification/watch/remote adapters (single inline; multi/custom open phone)

Data/tools
 ├─ SettingsStore (Settings.kt) getters are the only source for SettingsStatusTool JSON
 ├─ OpenSettingsTool checks SettingsCatalog visibility before launching; localized title/labels on success
 └─ docs/features.md updated with all prompt/mutator claims

Tooling
 ├─ scripts/check-translations.py folder-specific allowlist lookup + tests
 ├─ .github/workflows/upstream-drift.yml + .gitattributes
 └─ test suites: loading flows, plan saver, habit nav, remote conflicts, chips, Chat Room search, truth tests, ask cards
```

Design principles: pure logic stays in pure Kotlin (`PlanPreviewCodec`/`AskAnswers`/`SettingsCatalog` data where possible); Android resources are resolved only at UI/tool boundaries; one canonical source per fact (`SettingsStore`, `AppKnowledge` capability text, `SubKind`); adapters that cannot render new controls degrade to “Open on phone” rather than truncating or breaking old protocols.

## 5. Contracts

### 5.1 Loading and failure (`ui/Loads.kt`)

- `sealed interface FlowLoad<out T> { data object Loading; data class Ready<T>(val value: T); data class Failed(val message: String?) }` (or reuse `Loaded<T>` consistently; do not add a second unrelated type if `Loaded` suffices). `Failed.message` must never be blank in UI; screens fall back to a generic localized error string when `message == null`.
- `@Composable fun <T> rememberFlowLoad(flow: Flow<T>, retryKey: Any? = null): FlowLoad<T>`: collects the flow in a coroutine, catches `Throwable` except `CancellationException`, emits `Failed`, and restarts collection when `retryKey` changes. Empty first emission is `Ready(empty)` (screens decide loading vs empty only via load completion, not by assuming Room emitted).
- For one-shot suspend loads, reuse `rememberLoad` (already catches to `Loaded.Failed`) and add retry keys; do not use raw `rememberLoaded` without a failure branch in the five screens.
- Screen contracts gain `error: String?` and `onRetry: () -> Unit` (or accept a single `load: FlowLoad<T>`); failed renders `ErrorState(title = …, detail = error, onRetry = onRetry)` with existing semantics tags. Retry increments a saveable/non-saveable key that restarts the real load; it must not merely clear an error flag.
- Inbox/Routines/Habits/Focus: one-shot or Room flow mapped to `Loading/Failed/Ready`; empty Ready shows the existing empty state. Places: both `placesFlow` and `triggers`/environment loads surface failure; any failed part shows an error with retry for the failed part(s), and `PlaceEnvironment(loading = true)` must not mask a failure.

### 5.2 Plan sheet persistence

- `PlanSheetStateSaver : Saver<PlanSheetState, String>` (or `mapSaver` with a string JSON) persists: `Closed`, `Loading`, `Ready(preview)`, `Failed(message)`, `Unavailable(linked)`.
- JSON codec `PlanPreviewCodec` round-trips `PlanPreview` (`date`, `blocks[taskId,title,start,end]`, `notFit[task: TaskRow, neededMin, windowMin]`, `workStart`/`workEnd` as ISO `HH:mm[:ss]`, `bufferMin`, `excluded`, `staleClears` as `[title,id]` pairs preserving order, `calendarRead`) and every `TaskRow` field (`data/Db.kt:72-119`). Unknown/corrupt payload returns null and restores `Closed` without crashing.
- `MainActivity` uses `rememberSaveable(stateSaver = PlanSheetStateSaver)`. On restore of `Loading`, start exactly one load for the saved `planEpochDay` (idempotent guard/request token); on a completed/failed/Ready state no reload occurs.
- `Closed` saves as `null`; `Loading` saves as a distinct token and triggers reload.

### 5.3 Habit navigation

- Routes: keep `Routes.Habits = "habits"`; add `Routes.HabitsPattern = "habits?habitId={habitId}"` and `Routes.habitsWith(id: Long)`; register the Habits composable with an optional `LongType` nav argument (`habitId`, default `-1L`). Navigating to `Routes.Habits` still resolves with default.
- `HabitsScreen` accepts `initialHabitId: Long?` (or reads nav argument in route wrapper) and opens the existing detail/edit sheet once the habits list is Ready and the id exists; consumes the argument (or keeps it in saved state) so rotation does not reopen a dismissed sheet unexpectedly. Missing id → existing list/tab with no crash.
- Calendar callback uses `onOpenHabit: (Long) -> Unit` → `nav.navigate(Routes.habitsWith(id))`. `PlanWiringGuardTest` expectation updates to the new route; add a navigation test through the real NavHost or route argument parsing (if NavHost test is impractical, test the route builder and `HabitsScreen(initialHabitId)` directly and document the boundary).

### 5.4 Remote conflict test contract

`RemoteAnswerTest` (or sibling test, same Robolectric config) uses real `RemoteSession.answer` with MockWebServer returning JSON-RPC `Result` frames with `ok:false`:

| Case | Server error | Expected meta | Expected side effects |
| --- | --- | --- | --- |
| Already decided/approve | `already decided: approve by Pixel 9` | `answer` winner value (`Approve` or wire equivalent), note text set, `decideFailed` absent | no notice, no second answer claim, notification cleared |
| Already decided/decline | `already decided: decline by desktop` | winner `Decline`/note | same |
| Already answered/question | `Already answered: Tuesday by desktop` | `answer = Tuesday`, note text | same |
| RPC-wrapped | `Error invoking remote method 'agent:chat.decide': Error: already decided: approve by Pixel 9` | winner preserved | same |
| No readable winner | `already answered` | existing answer preserved/absent per `CardConflict.applyTo`, note set | same |
| Ordinary failure | `computer offline` / non-conflict message | `answer` cleared, `decideFailed = true` | notice shown once |

Tests close rpc/session/sockets/server/db in `finally` like the existing test. No production change is required unless a conflict variant fails; if so, fix `CardConflict.applyTo` and pin it.

### 5.5 Translation allowlist

- Allowlist entry syntax: `<locale> <key>` where `<locale>` is `*`, a language token (`pt`), or an Android folder (`values-pt-rBR`, `values-pt-rPT`). Lookup precedence in `english_leak`: exact folder → language token → `*`.
- Strict Portuguese folders (`values-pt-rBR`, `values-pt-rPT`) still enforce the one-word English check; allowlist only exempts the exact key/locale, never the whole language.
- Audit of all 29/33 `pt` keys: for each, compare values in both folders. Emit `values-pt-rBR <key>` only if BR's value is genuinely identical to English; `values-pt-rPT <key>` only for PT; keep `pt <key>` only when both are genuinely identical (e.g. units, brand names, plurals). Remove any stale entry. Do not add translations to avoid removing an exemption unless the value truly needs translation; the goal is honest exemptions, not silent copy changes.
- Tests: BR-only exemption does not exempt PT and vice versa; language exemption still works; strict one-word rejections remain; Spanish 3-word floor unchanged; malformed/unknown folder entries fail validation.

### 5.6 Chip target contract

- `AppFilterChip` (or `ChoiceChips` migration) applies `Modifier.heightIn(min = MinTarget)` (48.dp) by default and forwards existing label/selected/onClick/leading icon semantics. No call site may lower it.
- All 26 `FilterChip(` usages in main source use the wrapper/ChoiceChips; a unit/source test fails on an unwrapped raw `FilterChip` import/call in `app/src/main` and `TargetSizeTest` asserts 48 dp semantics for representative screens/habit chips/quiet-hours/voice.

### 5.7 Settings metadata, visibility and labels

Introduce one metadata contract (pure Kotlin preferred, e.g. `agent/SettingsCatalog.kt` or `ui/screens/SettingsCatalog.kt` without Compose):

- Section visibility predicate `settingsSectionVisible(id: SettingsSectionId, settings: AgentSettings, installedBytes: Long): Boolean` / row visibility predicates:
  - `ROUTING` and its rows: only `PowerMode.API_KEY`.
  - `RUNTIME`: only `SUBSCRIBE` (`PowerMode.SUBSCRIPTION`) or `installedBytes > 0`; `runtime-model`/`runtime-helpers` only `SUBSCRIPTION`; `runtime-delete` only `installedBytes > 0`.
  - All other sections visible as today (keep existing conditions for individual rows identical to `ui/screens/Settings.kt:250-441`).
- `Settings` uses the same predicate (no duplicated condition drift); `OpenSettingsTool` calls it with current settings + installed runtime bytes before launching.
- Row metadata maps every guide `SettingNote.key` to `@StringRes titleRes` and canonical English label in `SettingsCatalog` (closed approach: no full row rewrite). A Robolectric localization test runs `SettingsScreen` in English and pt-BR contexts and asserts every rendered `settings-item-<key>` row's title matches `context.getString(catalog.titleRes(key))` and every guide key resolves; `OpenSettingsTool` output uses `context.getString(titleRes(key))` alongside canonical effect/key.
- `SettingsStatus` JSON contract (all values non-secret, mode-aware):

```json
{
  "power": {
    "mode": "API_KEY|SUBSCRIPTION|NONE",
    "provider": "…|null",
    "model": "active model or null",
    "helper_model": "active helper model or null",
    "has_key": true,
    "subscription": "Claude|ChatGPT|OpenCode|Antigravity|null"
  },
  "routes": "object only in API_KEY; null otherwise",
  "identity": {"user_name":"…","agent_name":"…","accent":"…","mascot":"…","language":"…"},
  "work_hours": "…", "prep_minutes": 0, "travel_minutes": 0,
  "spoken_alerts": false, "morning_summary": false, "morning_summary_at": "07:30",
  "next_only": false, "habit_week_start": 1,
  "wake_word": {"enabled":false,"phrase":"…","paused":false},
  "background_screen": {"enabled":false},
  "quiet_hours": "…", "quiet_mode": "…", "after_meeting": "…",
  "voice": {"tts_provider":"…","tts_voice":"…","live_enabled":false,"auto_play_earphones":false,"speak_replies":false},
  "assistant": {"is_default": false},
  "watch": {"paired": false},
  "runtime": {"installed": false, "installed_bytes": 0, "kind": "…|null"},
  "inbox_retention_days": 0, "inbox_auto_task": false, "inbox_muted": ["pkg"], "inbox_allowed_apps": ["pkg"],
  "chat_retention_days": 0,
  "automation": {"allowed": false, "allowed_macros": [], "allowed_intents": [], "running": false, "webhook_on": false},
  "media_apps": {"video": "…|null", "music": "…|null"},
  "browser_profiles": "…", "isolated_origins": "…",
  "screen": {"enabled": false, "state": "stopped|on|off"}
}
```

`habit_week_start` is the ISO day number 1–7 (`DayOfWeek.value`), `morning_summary_at` is `HH:mm`, `assistant.is_default` is `AssistRole.held(ctx)` (`AssistRole.kt:19`), `watch.paired` is `WatchPairing.bound(g) != null` without a network status call (`WatchPairing.kt:73,231`). Field groupings should preserve existing top-level keys used by current tests/consumers where practical (`inbox_retention_days`, `after_meeting`, `automation` existing keys) and add missing keys; implementation updates `SettingsStatusToolTest` and any prompt references. Never include `macroWebhookId`, automation token, full tokenised URL, API key or pairing code. `automation.running` comes from the existing automation status object (`MainActivity.kt:2053-2059`, `AutomationInfo`), never its token/URL; `webhook_on` is `macroWebhookOn()` boolean; `screen.state` derives from `Screens.on` + `Screens.session(ctx).state.value?.stopped`: off when screens are off, stopped when enabled with stopped state, otherwise on (`Settings.kt:431-439`). `runtime` uses the existing runtime info (`RuntimeInfo.available/installedBytes/note`, `Settings.kt:122`, `MainActivity.kt:2052`), and `media_apps` uses `mediaDefault(true)`/`mediaDefault(false)` (`Settings.kt:465`).

### 5.8 AppKnowledge / prompt contracts

- `capabilities`:
  - `settings.tools` includes `quiet_hours` (alongside `open_settings`, `settings_status`, `work_hours`, `commitment_defaults`, `inbox_mute` or inbox owns `inbox_mute`; ensure the tool is listed in at least its owning capability and mentioned in the mutability sentence).
  - `screens.text` / list completes Chat, Report, Recordings, Mini-apps/project chats, call surface; if any surface is intentionally excluded say so explicitly (D12 chooses complete).
  - `inbox` remains owner of `inbox_mute`; wording that inbox_mute stops an app reaching the inbox matches code.
- Mutability sentence in `AgentRuntime.kt` main maps and `docs/features.md:109`: only `work_hours`, `commitment_defaults`, `quiet_hours`, `inbox_mute` can change Settings; everything else is UI-only. `SettingsGuide` Inbox summary/note names `inbox_mute` as a tool that can mute apps, while auto-task/retention/allowed apps remain UI-only.
- `AppKnowledge.block(surface)`:
  - MAIN: existing bullets + generated capability list; ensure every capability tool (including `quiet_hours`) and full screens list appears.
  - VOICE/CALL: generated from capabilities where `surface in capability.surfaces`, with a compact per-surface wrapper if wording must differ, then guard sentences. Voice: cannot act in the session, must hand over; Call: never claim a result, `start_work` and `work_status` are the only truth. Every capability promised to voice/call must derive from its capability text so a text change propagates.
  - `elsewhere` map: each reason states the real surface/owner; reasons claiming a prompt/capability names a tool must be true. Prefix entries are documented as prefixes and must match at least one current `ToolSpec` or be marked dynamic with an owner; `PromptCoverageTest` fails stale exact keys and stale prefixes. `notification_act`, `receive_file`, `screen_`, `webapp_`, `play_media`/`media_control`, `android_`, `macrodroid_run`, `selfcheck_ping`, `phone_logs`, `app_share`, `app_` each get either a naming bullet/capability on their real surface or a corrected reason; no false claim remains.
- `SettingsGuide`:
  - POWER note includes all `SubKind` labels (derived).
  - INBOX note/summary reflects `inbox_mute`.
  - Main `block()`/`details()` mention Settings search and that canonical English labels may be localized in the UI; `OpenSettingsTool` returns localized UI title/labels + effect/key, and checks visibility. For hidden sections: do not start the Settings intent; reply `Not opened: <localized section title> is not shown in the current setup (<reason: Routing is shown only with an API key / Runtime is shown with a subscription or an installed runtime>).` with guidance to change mode in Settings (UI-only).
  - Visible: start intent, reply `Opened Settings at <localized title> (wire), scrolled to the section header. Use the search field to find a row; the agent cannot change this setting.` followed by localized row labels and effects/keys; comment corrected to say section header, not row.
- Non-main prompts (helpers/routines): one concise handoff line as D16; no full maps.
- Tests (truth, not just registration):
  - `SettingsMutationContractTest`: statically find `settings.set*` calls in `tools/` and assert the tool-owning mapping equals the four names and appears in `AgentRuntime` mutability sentence, `AppKnowledge`, `SettingsGuide`, `docs/features.md`; `inbox_mute` specifically pinned.
  - `SettingsStatusTruthTest`/extended `SettingsStatusToolTest`: seeded values for every JSON field in all three modes; SUBSCRIPTION uses `subModel`/`subHelperModel` (not `model`/`helperModel`), API_KEY uses main models; routes only in API_KEY; no secret sentinel values leak (`sk-…`, token, webhook id); row coverage table checks every config `SettingsEntry` key maps to a status field or explicit `actionOnly`/`notInStatus` reason.
  - `SettingsCatalogTest` / `SettingsGuideTest`: row keys, visibility, section titles, localized labels match Settings UI; every guide key resolves; all 13 sections; 43 rows (or updated count if entries legitimately change — update the pinned count only with an explicit note, never silently).
  - `PromptCoverageTest`/`AppKnowledgeTest`/`VoiceKnowledgeTest`: budgets after additions (<6000 chars; update only with evidence), helper/routine do not contain map headers but do contain handoff line, allowlist naming/prefix truth, voice/call generated equality and safety sentences, `SubKind` labels in guide.

### 5.9 ask_user contracts

- `meta` on question `ChatItem`:
  - existing `options: JSONArray<String>` includes injected No last; `why` optional.
  - new optional `multiple: Boolean` (default false), `allowCustom: Boolean` (default false).
  - on answer: existing `answer: String`; new optional `answers: JSONArray<String>` (selected labels including custom label if custom used, persisted in selection order or option order deterministically), `custom: String?` (trimmed raw custom text), existing `decideFailed`? no — question failure uses notice/rollback, not approval meta. `why`/`whyBy` unchanged.
- `QuestionAnswer` pure model: `selected: List<String>`, `customText: String?`; validation: at least one selected option or nonblank custom; no duplicate/invalid options; No exclusive when multiple; custom trimmed non-empty if `allowCustom` (and not just whitespace); label “Other…” is a UI action, not an option string sent to model.
- `AskAnswers` pure helper: `withNo` unchanged; `validate(question, answer)`; `format(context?, selected, custom)` returns `meta.answer`; single exact option; multiple join deterministic labels, custom appended as `<Other label>: <text>`; `parse` tolerates legacy rows; `matchesOption` for watch/notification validation.
- Runtime:
  - `AskUserTool` accepts optional schema flags? D19 keeps 2–4 options; extend schema only if model needs to request multiple/custom: add optional `multiple: Boolean`, `allow_custom: Boolean` to `AskUserTool` schema with descriptions, default false. `ToolContext.ask` / `askWithOrigin` / `ChatContext.askUser` gain defaulted flags (or a data class overload) so existing overrides compile and default single/no-custom; hidden/remote implementations that don’t support flags fall back to single/list or phone card per contract.
  - `ChatContext.askUser` stores flags in meta and inserts question/notification. Notification adapter: single no-custom → existing inline buttons via `AskOptions.fit(options, 3)` (including `Open browser` special case where applicable); multiple/custom → no inline option buttons, one "Open on phone" action/content intent that opens the question card in Chat using the existing deep-link pattern (`ChatFocus.id.value = itemId` + `nav.openChat()`; `HomeNeeds.kt:235`, `MainActivity.kt:998`, `Chat.kt:413-414`), keeping `approvals` fallback only for non-chat notifications; notification must not present an impossible inline answer.
  - `AgentRuntime` gets a suspend outcome API `suspend fun submitQuestionAnswer(itemId: Long, answer: QuestionAnswer): AnswerOutcome` (`Accepted(modelString)`, `Conflict`, `Invalid(message)`, `WriteFailed(message)`), and existing `fun answer(itemId: Long, option: String)` becomes a launcher for the String path that logs/notices failure. Under the existing answer lock: validate against stored meta (before consuming pending), claim pending (removing it and marking sending so a concurrent tap/watch/remote cannot enter), write `meta.answer`/`answers`/`custom` via `setMeta` **before** completing the deferred, format the model result via `AskAnswers`, and only then complete the deferred and run the existing focus outcome follow-up (`focus_advanced`/`focus_stuck`/`focus_partial`, Focus help) from `recordAnswer`. If `setMeta` fails, restore the pending deferred/item under the lock, do not complete the deferred, return `WriteFailed`, and show/allow the card's retry with its selection intact; a `Conflict` shows the existing `question_no_longer_waiting` notice/refresh. This intentionally replaces the current finally-completes-even-if-write-fails (`AgentRuntime.kt:1289-1293`) with write-then-complete so the reported failure rollback/retry is real; keep the one-answer lock and test concurrent UI/watch/remote taps so the deferred completes at most once. If focus follow-up bookkeeping fails after a successful write, keep the accepted answer and log/notice without reopening the card.
  - Watch: `WatchStateBuilder` includes inline options only for single no-custom questions; multi/custom show no inline options and a phone-only state (existing protocol unchanged; no new option type). `checkAnswer` rejects non-listed options as today (`WatchRelay.kt:130-135`, `WatchStateBuilder.kt:40-61`).
  - Remote/computer: single questions keep `device.ask` string-options flow; multi/custom do not send an answerable `device.ask` (or fall back immediately to the local phone card via `RemoteAsk` without inline notification buttons) so the user answers on the phone; no desktop repo change. `RemoteAsk` local card handles flags with native card/notification open-phone (`DeviceTools.kt:197-260`, `CommandQuestions.kt:19-43`). `RemoteSession.answer` remains the remote-card path and is tested separately (Slice 4).
- Native UI `AskUserCard`:
  - Props: question text, options, `multiple`, `allowCustom`, answered state (`meta.answer`), optional why line, `onSubmit: suspend (QuestionAnswer) -> AnswerOutcome`, `onOpenBrowser` special option. Use Compose `RadioButton`/`Checkbox` or `Modifier.selectable`/`toggleable` with correct `Role`; selected state and enabled/disabled semantics exposed via `Modifier.semantics`/`testTag`. Each call site invokes `g.runtime.submitQuestionAnswer` from a coroutine scope (or a route callback exposing that suspend operation) and derives Locked from persisted meta/`Accepted`.
  - State machine: `Idle(selection)` → `Sending(answer)` (all controls disabled, Send shows progress) → `Accepted` (render Locked from returned/persisted answer) or `Failed(message, selection)` for `WriteFailed`/`Invalid`/transport failure (error text + Retry button; controls restored/enabled; retry resubmits same selection; `Conflict` refreshes meta to Locked if answered elsewhere or shows not-waiting). Single tap transitions immediately to Sending; multiple/custom toggle locally and enable Send only when valid; No exclusivity clears others/custom and vice versa.
  - Answered cards in chat/history: remain expanded, show all options with chosen marked (radio/checkbox checked), custom text if any, all controls disabled, no Retry/Send. StatusChip-only rendering for questions is removed/limited to non-question chips; existing `chat_you_answered` label can prefix the locked card.
  - Replace all `AskCard`/`QuestionCard` call sites: `Chat.kt:608,1710`, `Home.kt:613`, `ProjectChat.kt:327`, `Voice.kt:264`, `AssistSheet.kt:177`, `LiveSheet.kt:119`. `ui/openui/AskCard.kt` and `LocalOpenUiPick` may be removed if no other consumer; update OpenUI tests accordingly. Do not let the model-emitted OpenUI language regrow a second interactive ask path.
- `AskNoTest` update: `aTappedButtonStaysTappable` becomes disabled-while-sending + tappable-after-failure/rollback (or replaced by explicit tests named for those states); old expectation of unlimited taps on a pending same card is removed only where sending lock changed, while server-side first-answer-wins for concurrent/remote taps remains tested.
- Accessibility: content descriptions/test tags for option rows, custom field, Send, Retry; minimum 48 dp touch target (use existing MinTarget); long option text wraps; narrow-width/landscape screenshot review.

## 6. Data Flow

1. **Screen loads:** route creates loader/flow → `rememberFlowLoad`/`rememberLoad` emits Loading → Ready (existing screens draw) or Failed(message) → `ErrorState(onRetry)` → retry key changes → new load runs → Loading → Ready/Failed. Cancelled collection/composable does not emit failure.
2. **Plan rotation:** `MainActivity` planState Saveable → state change saved via Saver JSON → Activity recreated → state restored (Ready/Failed/Unavailable/Closed) → sheet host redraws; restored Loading triggers one plan preview request for saved epoch day → Ready/Failed. Dismiss sets Closed and clears saved value on next save.
3. **Calendar habit:** Calendar entry click → `onOpenHabit(id)` → `Routes.habitsWith(id)` → Habits route parses `habitId` → Habits flow Ready → find habit → open `HabitDetailSheet(habit)` once; if missing → list remains.
4. **Question single tap:** native card Idle → single tap → Sending → runtime validates meta + claims pending under lock → `setMeta(answer)` → deferred completes with formatted string → card observes persisted meta and renders Locked expanded. Failure: no persisted answer → card shows Failed/Retry with selection intact; runtime notice if appropriate.
5. **Question multiple/custom:** toggle options/custom → Send enabled when valid → Sending → runtime writes `answer` + `answers` + `custom` → deferred model result formatted → Locked expanded. No option → Send disabled.
6. **Settings truth:** `SettingsStore` state/getters → `SettingsStatusTool` snapshot (mode-aware, secret-filtered) → model answer. `SettingsCatalog` visibility → `SettingsScreen` row filtering and `OpenSettingsTool` pre-check. `SettingsGuide` canonical English → prompt map; `OpenSettingsTool` resolves localized labels at Android edge.
7. **Prompt generation:** `AppKnowledge` capabilities/elsewhere → `block(MAIN/VOICE/CALL)` → `AgentRuntime.systemPrompt` (main gets both maps; non-main gets handoff line only; voice/call get generated blocks). Tests invoke the same functions, not duplicated prose.
8. **Translation gate:** allowlist folder key → checker lookup exact folder/language/`*` → `english_leak` strict thresholds → report errors.
9. **Upstream drift:** weekly GitHub Action runs `tools/upstream-sync.sh status` → exit 0 nothing; 10/11 parse behind/count → create or update one issue with label; 1/20 fail job with visible output.

## 7. Integrations

- **Settings screen/tool:** `ui/screens/Settings.kt`, `MainActivity.kt` pending focusSection, `tools/OpenSettingsTool.kt`, `tools/SettingsStatusTool.kt`, `agent/SettingsGuide.kt`, `agent/AppKnowledge.kt`, `AgentRuntime.kt`, `docs/features.md`.
- **Runtime prompt/ask:** `agent/AgentLoop.kt` ToolContext, `tools/CoreTools.kt`, `agent/AgentRuntime.kt`, `ui/screens/Chat.kt`/`Home.kt`/`ProjectChat.kt`/`Voice.kt`, `ui/AssistSheet.kt`/`LiveSheet.kt`, notification `system/Phone.kt`, `AnswerReceiver`.
- **Watch:** `wear/WatchStateBuilder.kt`, `wearproto` only if a field is added (plan keeps existing protocol; no field change expected), WatchRelay phone sink calls runtime answer. Watch UI may show “Answer on phone” using existing pending state.
- **Remote:** `tools/DeviceTools.kt` (`RemoteAsk`), `remote/CommandQuestions.kt`, `remote/RemoteSession.kt`, `RemoteAnswerTest`, `RpcClient`; no desktop repo change.
- **Plan:** `MainActivity.kt`, `ui/cards/PlanProposalCard.kt`, `plan/PlanApply.kt`, `plan/DayPlan.kt`, `data/Db.kt` TaskRow; new codec file under `plan/` (or `ui/cards/`).
- **Navigation:** `MainActivity.kt` Routes/NavHost; `ui/screens/Habits.kt`; `ui/screens/Calendar.kt`; `PlanWiringGuardTest`.
- **CI/upstream:** `tools/upstream-sync.sh` (read/run; only modify if output parsing needs a stable machine-readable line — prefer parsing existing output), `.github/workflows/upstream-drift.yml`, `.gitattributes`, `README.md`/`docs/upstream.md`, `.gitleaks.toml`, `tools/hooks/pre-commit`.
- **Scripts:** `scripts/check-translations.py`, `scripts/translation-allowlist.txt`, `scripts/test_check_translations.py`.

## 8. Business Rules

- Every failed load exposes retry; retry must call the loader/flow again, never fake success or leave a permanent spinner. A Room flow that never emits is an error only for one-shot loads; flows that throw are caught as failure.
- A plan sheet restored after rotation must show the same Ready preview/Failed message/Unavailable state without recalculating side effects; Loading may re-request, but must not hang; apply/confirm actions still use the preview date and existing confirmation guards.
- A Calendar habit line opens one habit; never silently opens a generic list when the habit exists. Deleted habits fall back safely.
- First answer wins: concurrent taps from UI, notification, watch and remote must never write two answers or two RPC answers. Conflicts returned by the brain preserve the winner and note; ordinary transport failures clear local answer and mark failure for retry/notice.
- `settings_status` never guesses and never leaks secrets; in subscription mode the reported model is the subscription model actually in use; routing is not reported as active when there is no API key. Hidden Settings sections are not reported as opened. The agent never claims it changed any setting other than the four mutating tools.
- Canonical prompt instructions stay English; user-facing labels follow the app locale, and `open_settings` gives the user the localized name they will see. Settings search is a real affordance and must be discoverable.
- Voice cannot perform day/settings actions in-session: it explains and hands over. Call never claims an action succeeded without an `start_work`/`work_status` result. Every capability promised on those surfaces has a matching AppKnowledge capability entry.
- Helpers/routines cannot see or change Settings and do not carry the full maps; they hand Settings/screen questions to the main chat.
- `ask_user` single-choice answers on first tap; multiple/custom require explicit Send valid selection; No is mutually exclusive in multiple and alone means turned down. Sending locks all controls; failure restores retryable controls; answered cards stay readable and locked. External surfaces without native controls do not offer inline answers for multi/custom and guide the user to the phone.
- Why/custom labels never allow empty custom text; invalid options are rejected at runtime even if a client sends them (watch/notification/remote).
- Translation exemptions are per exact folder/key and must reflect a genuinely English-identical value; strict Portuguese checks stay on.
- Screenshots are evidence only; no claim of semantic layout proof. No JVM claim of end-to-end route wiring.

## 9. Error Handling

- **Load failures:** catch non-cancellation exceptions from loaders/flows; keep message detail when safe, fallback localized generic error for null/blank; expose Retry; log nothing secret. Retry clears prior error and shows Loading. Empty is distinct from Failed; don’t show empty state after a failure.
- **Plan save/restore:** corrupt/partial/old Saver payload → return null → Closed; never crash on startup. Save failure from `TaskRow` fields (new fields added later) → codec ignores unknown/uses defaults where safe; add codec version marker if needed; test round-trip and malformed payload.
- **Habit not found:** no sheet, no crash; keep list tab. Invalid route id (`-1`) behaves as no id.
- **Remote answer:** conflict errors classified by existing `CardConflict.applyTo`; conflict keeps winner/note, clears local failed flag, suppresses failure notice; ordinary failure clears provisional answer, sets failure flag and shows notice once; RPC closed/timeout follows existing `RemoteSession.call` reconnect/error handling. Tests must not leave sockets/servers open.
- **SettingsStatus failures:** reading settings is synchronous Value; runtime/watch/assistant lookups that suspend or can fail must be caught per-field (report null/unknown rather than crashing the tool); missing runtime info → installed false/bytes 0; no watch pairing → paired false. Do not hide an unexpected exception silently — return a safe field failure marker only where a value is genuinely unavailable, and log without secrets.
- **OpenSettings:** invalid wire → existing error result; hidden section → do not launch, explain why + how to change in Settings UI; intent start failure (ActivityNotFound/SecurityException) → return failed result, never “Opened”; missing localization resource → fallback canonical label.
- **ask_user:** invalid options/meta → refuse submit with error and keep card retryable; second tap after another surface answered → refresh meta to locked/answered or no-longer-waiting notice; `setMeta` failure → restore pending under lock, do not complete deferred, rollback card to Failed with selection intact and Retry; focus follow-up failure after a successful write → keep Locked and log/notice; notification/watch/remote trying an option not valid for multi/custom → reject and do not resolve deferred; custom text empty/blank → Send disabled/invalid; crash-free legacy meta without flags.
- **CI drift workflow:** script exit 1/20 or network failure → job fails visibly with output; issue API failure → job fails (do not pretend issue created); do not auto-close/merge upstream.
- **Translation checker:** unknown qualifier syntax/malformed lines fail with clear message rather than silently ignored.

## 10. Security

- `settings_status` is strictly non-secret: never include API key, auth headers, automation token, tokenised URL, macro webhook id/token, signing/pairing material, encrypted shared-prefs values. Write tests with sentinel secrets seeded and assert serialized JSON does not contain them.
- `open_settings` launches only the app's own Settings screen with validated section enum; no external intents or arbitrary extras. Visibility check avoids claiming absent UI. Localized label mapping uses resource IDs only.
- Prompt rule remains: only four tools mutate Settings (`work_hours`, `commitment_defaults`, `quiet_hours`, `inbox_mute`); no new mutators without updating AppKnowledge/guide/docs/tests. No injection of settings into prompts beyond existing map.
- `ask_user` content is user/model-supplied text displayed as text, never compiled/HTML/interpolated; custom text stores trimmed plain string; no shell/intent use. Notification PendingIntent extras are immutable (`FLAG_IMMUTABLE` already used) and item ids are validated; open-phone deep link does not accept arbitrary routes. Watch/remote payloads validate option membership and flags before resolving.
- Upstream workflow uses least permissions (`contents: read`, `issues: write`), pinned action versions consistent with `secret-scan.yml`, no PR write/token echo. Issue body includes only status summary, not secrets. `tools/upstream-sync.sh` fetches read-only refs; no push/merge in workflow. Keep gitleaks hook opt-in; do not commit secrets or disable rules.
- `.gitattributes` line-ending normalisation is a separate commit so security/functional diffs remain reviewable; do not renormalise generated/binary assets unexpectedly (verify git status/attributes; exclude if needed).
- Native ask card respects Android accessibility semantics; do not use hidden disabled-only elements for interactive controls. External surfaces must not offer impossible actions.

## 11. Performance

- `rememberFlowLoad` collects once per flow/retry key; use lifecycle-aware collection at route boundary as today; no polling. Retry must not create duplicate collectors (cancel previous in `LaunchedEffect`).
- Plan saver serializes preview only on save; `TaskRow`/preview sizes are bounded by the plan sheet (small list of tasks); JSON codec linear and runs during state save/restore, acceptable. Avoid recomputing preview on every recomposition; restoration Loading starts one request keyed by epoch/request id.
- SettingsStatus reads in-memory state and lightweight suspend lookups (watch pair, runtime info, assistant, screen session). Catch and avoid blocking main thread: tool `run` is suspend, run any binder/IO lookup with existing suspend APIs/`Loads.io` as needed, do not add long scans. No file/network IO for status.
- Chip wrapper adds no extra layout passes beyond `heightIn`; avoid nested clickable semantics.
- Room-backed Chat search test uses in-memory Room and small seeded rows; production search remains DAO query with limits; no new N+1.
- Ask card updates local Compose state only on interaction; avoid writing meta continuously (only on submit), avoid recomposing all chat items on each checkbox toggle by scoping state inside the card/item.
- Upstream workflow runs weekly only (plus manual dispatch), fetches status without building/downloading Android dependencies; no test suite.
- Translation checker remains linear; folder-specific lookup is constant per key.

## 12. Observability

- No new analytics/telemetry service exists; keep local notices/UI feedback. Load failure shows visible `ErrorState` detail; retry visible. Plan restore failure silent fallback to Closed (no crash), optionally no user notice since sheet closed.
- `settings_status` returns JSON values; agents/tests inspect. No logging of secret values; if logging unavailable values, log field name only, no token/URL.
- Notification/watch/remote multi/custom show an explicit “Open on phone” state so users understand why no inline buttons; no silent drop. Runtime notice for failed answer remains (`chat_answer_failed` or existing localized notice) and tests assert notice count/paths.
- Upstream workflow logs `status` output and issue URL/number; job summary/step output shows exit code; failure on 1/20 is visible in Actions. Translation checker prints locale/key/value context for failures (existing style) including new folder qualifier diagnostics.
- Manual device checks in batch 3 are the end-to-end observability evidence; record pass/fail, device/Android version, build commit/APK, date and notes in the reliability plan/PR.

## 13. Migrations

- No Room schema change and no data migration. Room schema version stays 12.
- `ask_user` meta evolution is additive JSON: old question rows keep working (missing `multiple`/`allowCustom` default false; missing `answers`/`custom` derive from `answer`). No backfill required. If a legacy card is answered on a new client, writes existing `answer` string; new fields only for new answers.
- Saver migration: no persisted schema before (state was not saveable), so no old saved-state format to migrate. Codec returns null on malformed input. After implementation, future `PlanPreview` fields require updating codec and tests.
- Translation allowlist format: existing `pt`/`*` lines remain valid; folder-specific lines are additive. During the same PR, replace incorrect `pt` lines with folder-specific entries atomically. Any script consumed only by tests/CI (`scripts/check-translations.py`) updated with tests.
- Settings metadata: keep all existing Settings keys string IDs, 43 rows and section wire values (`SettingsSectionId.wire`) stable so pending `SettingsNav`/intents and tests keep working. Only title/label resources and visibility predicates are centralized.
- `AppKnowledge`/`SettingsGuide` prompt text changes alter prompt snapshots/hash if any; update tests intentionally. No wire protocol migration for watch/remote (string options remain).
- `.gitattributes` renormalisation is a separate migration commit; document in commit message that it is line endings only. Avoid mixing with functional changes. Check generated/binary attributes first.
- Upstream drift workflow is additive; no change to `tools/upstream-sync.sh` exit-code contract unless parsing needs a backward-compatible print (keep exit codes 0/10/11/20/1).

## 14. Implementation Steps

Each slice is independently testable and committable. Paths relative to repo root. Add failing tests first (TDD) for each task.

### Slice 0 — Baseline and worktree hygiene

- **What:** Record current failing tests (Windows baseline), changed files, and create a task ledger (outside code or in plan working notes) so unrelated dirty files are never staged. Run `python3 scripts/check-translations.py` baseline.
- **Where:** repo root, `app/src/test`, `.laudo-16.md`, `TODO.md` (read-only until execution).
- **How:** run focused/full test command once per baseline if not already known; note expected baseline failures and new tests; create branches/worktrees per workstream if using git, preserving dirty tree snapshots. Do not commit unrelated work.
- **Why:** tree is chronically dirty and Windows has known environment failures; prevents attributing baseline failures to this plan.
- **Dependencies/Impacts:** none; owner decides commit grouping.
- **Validation:** baseline test classes/results quoted; `git status --short` reviewed; no project edits from this slice.

### Slice 1 — Failure branches for Focus, Places, Inbox, Habits, Routines

- **What:** Implement flow/load failure envelope and migrate five routes/screens to loading/failed/ready with retry.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/Loads.kt`; `MainActivity.kt` routes Focus (~1022), Inbox (~1081), Places (~1117), Habits (~1538), Routines (~1842); screens `ui/screens/Focus.kt`, `Inbox.kt`, `Places.kt`, `Habits.kt`, `Routines.kt`; `ui/Components.kt` existing `ErrorState`; tests under `app/src/test/java/com/past9/phoneaos/` (e.g. new `LoadFailureRoutesTest`, `LoadsTest`).
- **How:** Add catch/retry envelope (D1). Use `rememberLoad` for suspend loads and new flow helper for Room flows; add `error`/`onRetry` UI paths before empty state; make retry key restart real loader/flow. Focus one-shot `FocusUi` can use `rememberLoad`; Inbox/Habits/Routines/Places flows use flow envelope. Places handles triggers/environment failure separately or combined with clear retry. Preserve existing loading/empty visual paths and tags.
- **Why:** failures currently hang on Loading forever; TODO requires real Failed in all five.
- **Dependencies/Impacts:** `LoadingFirstFrameTest` still tests direct flags; update if signatures change. No DB changes.
- **Validation:** unit tests with throwing flow/loader show Failed then retry succeeds; success/empty/loading tests pass; Compose semantic test finds retry and calls loader twice; no swallow of CancellationException.

### Slice 2 — Saveable plan sheet

- **What:** Persist PlanSheetState across rotation with custom Saver/JSON codec; restart restored Loading once.
- **Where:** `app/src/main/java/com/past9/phoneaos/MainActivity.kt` ~760-827; `ui/cards/PlanProposalCard.kt`; `plan/PlanApply.kt`; `plan/DayPlan.kt`; `data/Db.kt` TaskRow; new `plan/PlanPreviewCodec.kt` (or nearby); tests `PlanSheetStateSaverTest`/`PlanPreviewCodecTest`.
- **How:** Implement codec for every field (D2), `Saver` with null for Closed, corrupt→Closed, MainActivity `rememberSaveable(stateSaver=…)`, restore effect for Loading keyed to epoch/request. Ensure plan apply still validates preview.date. Add Robolectric/state restoration test simulating `StateRestorationTester` or direct Saver save/restore round-trip and Activity recreate/rotation if existing patterns support.
- **Why:** sheet closes on rotation; planEpochDay already survives and must stay aligned.
- **Dependencies/Impacts:** `PlanWiringGuardTest` checks `planEpochDay` saveable; update/extend guard for `planState` saveable if string check used. TaskRow serialization must include all fields.
- **Validation:** round-trip Ready with blocks/notFit/staleClears/calendarRead/time fields/TaskRow; Failed/Unavailable/Closed; Loading restored triggers one load; malformed payload closes; existing plan tests green.

### Slice 3 — Calendar habit deep link

- **What:** Open habit detail from Calendar habit line via optional route arg.
- **Where:** `MainActivity.kt` Routes/NavHost/Habits/Calendar wiring ~1413; `ui/screens/Habits.kt`; `ui/screens/Calendar.kt`; `PlanWiringGuardTest.kt`; new `HabitDeepLinkTest`.
- **How:** Add route pattern/builder and optional nav argument (D3); pass initialHabitId into HabitsScreen; open existing detail sheet when habit loads; consume once; missing id fallback; update Calendar action to pass id through; update wiring guard expected route and add test for route pattern parsing + detail sheet display/fallback.
- **Why:** TODO residue 3; currently opens list and test pins the limitation.
- **Dependencies/Impacts:** Navigation route string changes must keep `nav.navigate(Routes.Habits)` working; `HabitDetailSheet` existing editing state/saveable IDs.
- **Validation:** test navigating with id opens detail for that habit; navigating plain habits shows list; unknown id/list fallback; wiring guard passes; rotation with sheet open stays consistent.

### Slice 4 — RemoteAnswerTest false-transport conflicts

- **What:** Add real MockWebServer/RpcClient conflict variants and ordinary failure cases.
- **Where:** `app/src/test/java/com/past9/phoneaos/RemoteAnswerTest.kt` (or new sibling in same package); `remote/RemoteSession.kt`, `ui/screens/ApprovalCard.kt` CardConflict only if code changes needed.
- **How:** Parameterize conflict error strings per contract table (already decided/approve, already decided/decline, already answered, RPC-wrapped, no-readable-winner); assert winner meta/note/no failure flag/no notice and only one chat.answer call; add ordinary error case clearing answer/sets decideFailed/notice. Use real `RemoteSession.answer` + injected `RpcClient` as existing test; clean up all resources in finally.
- **Why:** TODO residue 4; conflict variants only unit-tested parser before.
- **Dependencies/Impacts:** Existing `CardConflict` regexes; if a wrapper/variant fails, fix parser and add both unit + transport coverage.
- **Validation:** focused Robolectric test class green; no leaked threads/sockets; existing RemoteAnswerTest cases still green.

### Slice 5 — Portuguese folder-scoped allowlist

- **What:** Extend checker allowlist to exact folders and re-audit Portuguese entries.
- **Where:** `scripts/check-translations.py`; `scripts/test_check_translations.py`; `scripts/translation-allowlist.txt`; possibly resource files only if a genuine wrong translation is found (avoid unnecessary copy edits).
- **How:** Implement lookup precedence exact folder → language → `*` (D5); validate qualifier format; write tests for BR-only/PT-only/language/*/strict one-word/Spanish floor; audit all current `pt` keys against both `values-pt-rBR` and `values-pt-rPT` values; replace with folder lines where only one is identical, remove stale entries, document any retained both-identical keys (units/brands/plurals). Reconcile TODO's 33 vs actual count in execution notes.
- **Why:** current `pt` qualifies both simultaneously; hidden test expects independent locale behaviour.
- **Dependencies/Impacts:** R7 semantic (no block exemption); translation gate stays green; no placeholder/tag changes.
- **Validation:** `python3 scripts/test_check_translations.py`; `python3 scripts/check-translations.py`; focused fixtures BR-only/PT-only; count/audit summary in PR.

### Slice 6 — FilterChip 48 dp floor

- **What:** Wrap/migrate chips with explicit `MinTarget` floor and forbid raw unwrapped chips.
- **Where:** `ui/Components.kt` or new `ui/AppChips.kt`; all 26 raw `FilterChip` call sites listed in audit (Habits, Reliability, ReliabilityQuietHours, Voice, ActivityScreen, AssistantSheet, BrowserUi, HelperRoster, MediaAppsSheet, ModelRoutingSheet, Onboarding, People, Profile, Profiles, Report, ScreenSheets, ScreenRunsSheets, Sheets, RecordingPlayer, MiniAppScreens); tests `TargetSizeTest`/new source audit test.
- **How:** Add shared wrapper applying `Modifier.heightIn(min = MinTarget)` by default (or replace with existing `ChoiceChips` where semantically appropriate) (D6); migrate all; add test scanning `app/src/main` for raw `FilterChip(` without explicit floor or import outside wrapper; add/extend Compose tests asserting height/touch target semantics ≥48dp on the previously missing screens. Check visual screenshots if layout changes.
- **Why:** TODO residue 6; consistent accessibility target declaration.
- **Dependencies/Impacts:** Component style consistency; Roborazzi snapshots may change if padding changes — inspect/verify intentionally.
- **Validation:** source audit test passes; TargetSizeTest additions pass; existing screenshot/semantics tests updated only for intended visual change.

### Slice 7 — Chat search Room-backed test and proof-boundary comments

- **What:** Close the `olderHidden` test residue with real Room count driving `ChatScreen`; annotate wiring-proof tests.
- **Where:** `ChatSearchTest.kt`; `ChatSearchEscapeTest.kt`; new `ChatSearchOlderTest.kt`; `LoadingFirstFrameTest.kt`, `HomeDestinationsTest.kt`, `ShellTest.kt`, `PlanWiringGuardTest.kt`, `DestructiveUndoWiringTest.kt`; optional small helper in `MainActivity.kt`/chat state if extraction is cleaner.
- **How:** Add Robolectric Room in-memory integration: seed > window messages including matches, collect `olderCount(window)`, derive `olderHidden`, render Chat/Search with real state, assert Show older appears and clicking expands window. Keep existing UI test for injected edge cases but rename/annotate that it is UI-only. Add proof-boundary header comments to the listed tests per D8; do not claim wiring coverage.
- **Why:** TODO residues 7–9; honest test boundaries.
- **Dependencies/Impacts:** ChatScreen signature unchanged unless small state helper; Room setup patterns from ChatSearchEscapeTest.
- **Validation:** new Room-backed test fails if olderHidden wiring/DAO count is wrong; existing tests green; comments clear.

### Slice 8 — Self-knowledge P0: inbox_mute, settings_status, quiet_hours, localization/search

- **What:** Fix all P0 contradictions and complete status/localized labels/visibility.
- **Where:** `agent/AppKnowledge.kt`; `agent/SettingsGuide.kt`; `agent/AgentRuntime.kt` ~604-611 and prompt bullets; `tools/InboxTools.kt` (no behavior change); `tools/SettingsStatusTool.kt`; `tools/OpenSettingsTool.kt`; `ui/screens/Settings.kt`; new `SettingsCatalog` metadata/localization; `docs/features.md`; tests `SettingsStatusToolTest`, `SettingsGuideTest`, `PromptCoverageTest`, new `SettingsMutationContractTest`, `OpenSettingsToolTest`, `SettingsCatalogTest`.
- **How:** 
  1. Treat `inbox_mute` as fourth mutating tool in prompt sentence, capability/guide/docs; qualify Inbox auto-task/retention/allowed UI-only.
  2. Expand `SettingsStatusTool` per §5.7 contract: mode-aware model/helper/subscription, gate routes to API_KEY, add spoken alerts/morning+time/week start/next-only/TTS+voice/default assistant/watch/runtime/inbox auto-task+muted+allowed/automation running+webhook_on/media apps/screen state; keep existing keys where possible; no secrets (D10).
  3. Add `quiet_hours` to `settings.tools` and ensure capability rendering/test includes it.
  4. Add `SettingsCatalog` visibility predicates used by Settings rows and OpenSettings; `OpenSettingsTool` checks before launch, returns “Not opened…” for hidden sections, corrects comment to section header, includes localized title/labels and Settings search hint on success; keep canonical English in `SettingsGuide` prompt, resolve UI labels from shared metadata/resources; add search mention to guide/details. Ensure SettingsScreen focusSection handles null safely and clears pending focus.
  5. Add truth tests: mutation scan, seeded status fields all modes, secret sentinels, row-to-status coverage table, localized labels (pt-BR/English) and visibility.
- **Why:** P0 a–d are direct contradictions; agents/users currently get wrong config/status.
- **Dependencies/Impacts:** May alter prompt budget; update `PromptCoverageTest` budget only with measured output. `SettingsGuideTest` pinned 43 rows: keep count unless adding/removing entries; document if changed. `SettingsStatusToolTest` expected JSON updated.
- **Validation:** focused tests + PromptCoverageTest/SettingsGuideTest; no secret strings in serialized output; pt-BR value from resources appears in open_settings success; hidden section returns not-opened and no Activity intent (use Robolectric shadow/Intent assertion where existing tests do).

### Slice 9 — Self-knowledge P1/P2: guide, capabilities, allowlist reasons, voice/call derivation, tests/handoff

- **What:** Fix P1 e–h and P2 i–k.
- **Where:** `agent/AppKnowledge.kt`; `agent/SettingsGuide.kt`; `agent/AgentRuntime.kt`; `docs/features.md`; tests `AppKnowledgeTest`, `VoiceKnowledgeTest`, `PromptCoverageTest`, `SettingsGuideTest`, new `KnowledgeTruthTest`.
- **How:** 
  1. Sync `elsewhere` reasons per D12; for each named divergence (`notification_act`, `receive_file`, `screen_`, `webapp_`, `play_media`/`media_control`, `android_`, `macrodroid_run`, `selfcheck_ping`, `phone_logs`, `app_share`, `app_`) either add real surface naming where tool is reachable or rewrite reason to real owner/surface. Add prefix staleness/existence checks.
  2. Complete `screens` list with Chat, Report, Recordings, Mini-apps/project chats, call; update prompt text/budget/tests.
  3. Generate VOICE/CALL blocks from capability texts + fixed guard sentences (D13); ensure key phrases tests map to generated capability content; keep budgets.
  4. POWER guide derives all SubKind labels (D14); helper/routine handoff line (D16) and test no main maps + handoff present.
  5. Add truth tests: guide ↔ catalog labels/visibility/SubKind; prefix/exact allowlist staleness; Voice/Call generation equality; docs/prompt mutation set alignment if feasible.
- **Why:** closes P1/P2 drift and makes tests enforce truth rather than registration.
- **Dependencies/Impacts:** prompt budgets may shift; update only measured budgets, keep under 6000 chars if possible; `PromptCoverageTest` expects helper/routine no main maps. Avoid new resource strings for pure agent code.
- **Validation:** all focused knowledge/prompt tests green; source scan for any remaining “only work_hours, commitment_defaults” style claim; run `PromptCoverageTest`/`SettingsGuideTest`/`VoiceKnowledgeTest`.

### Slice 10 — Native stateful ask_user card

- **What:** Implement QuestionAnswer/AskAnswers logic, native card, runtime/meta/adapters, backward compatibility and tests.
- **Where:** `agent/AgentLoop.kt` ToolContext; `tools/CoreTools.kt`; `agent/AgentRuntime.kt` askUser/answer/recordAnswer (~1275-1329, 1741, 2164-2215); new pure `agent/AskAnswers.kt` or `ui/openui` sibling; `ui/screens/Chat.kt`/`Home.kt`/`ProjectChat.kt`/`Voice.kt`; `ui/AssistSheet.kt`/`LiveSheet.kt`; new `ui/AskUserCard.kt`; `ui/openui/AskCard.kt` callers; `system/Phone.kt`/`AnswerReceiver`; `wear/WatchStateBuilder.kt`; `tools/DeviceTools.kt` (`RemoteAsk`), `remote/CommandQuestions.kt`; tests `AskNoTest`, new `AskAnswersTest`, `AskUserCardTest`, `AskUserRuntimeTest`, notification/watch/remote tests.
- **How:** implement contracts §5.9/D17–D20. Add defaulted flags through ToolContext/AskUserTool/ChatContext so old implementers compile; meta flags additive; `AskAnswers` validation/format; runtime `submitQuestionAnswer` sets answer meta before completing the deferred, restores pending on `WriteFailed`, splits focus follow-up out of `recordAnswer`, and keeps the one-answer lock; native card state machine and semantics; migrate all call sites; notification multi/custom open-phone action via `ChatFocus` + `openChat` with no inline options; watch no options for multi/custom; remote fallback to phone card for multi/custom without protocol change; answered cards expanded/locked; update `AskNoTest.aTappedButtonStaysTappable` to disabled-while-sending/retry semantics; ensure single path remains first-tap and `QuestionDoubleTapTest` still proves one accepted answer.
- **Why:** report says OpenUI lacks stateful controls and current cards cannot express required states/choices; TODO asks these product decisions.
- **Dependencies/Impacts:** `AskUserTool` schema adds optional flags (`multiple`, `allow_custom`) — update prompt/tool coverage/AppKnowledge if tool description/capability changes; `ToolContext` hidden test doubles may override only old `ask`; default overload must not break compilation. OpenUI AskCard removal may affect OpenUI tests; preserve unrelated OpenUI rendering. Notification deep link to chat question may need existing nav intent route; verify.
- **Validation:** pure validation/format tests; Compose semantics tests (selected/disabled/submit/rollback/locked/expanded); runtime tests for single/multi/custom/No/concurrency/failure; notification/watch/remote tests; old single-choice behavior and `Turns` tests green; manual device check for rotation/keyboard with custom field.

### Slice 11 — Upstream follow-ups

- **What:** LF attributes commit, weekly drift workflow, hook/.gitleaks decision docs.
- **Where:** new `.gitattributes`; new `.github/workflows/upstream-drift.yml`; `README.md` or `docs/upstream.md`; `tools/hooks/pre-commit`/`.gitleaks.toml` (likely no code change); maybe `tools/upstream-sync.sh` only stable status parsing if existing output insufficient.
- **How:** D21. Create `.gitattributes` with `* text=auto eol=lf` (check existing binaries/generated assets before); run `git add --renormalize .` in its own commit (do not mix with slices). Workflow on `schedule` (weekly) + `workflow_dispatch`, minimal permissions (`contents: read`, `issues: write`), checkout default branch, run `tools/upstream-sync.sh status --quiet` capturing exit code and output (`status --quiet` keeps `behind:`/`conflicts:` lines; exit 10 = upstream ahead/clean, 11 = ahead/conflict, 0 = current); if 10/11 create/update one open issue with exact title `Upstream drift detected` and label `upstream-drift` (find via `gh issue list --label upstream-drift --state open`; update existing body or create with `gh issue create`), include status output/commit and the fact that merging is manual; fail the job visibly on 1/20 or unexpected codes; no auto-merge/close. Document opt-in hook command and why `.gitleaks.toml` stays; no forced hook install.
- **Why:** TODO upstream follow-ups 2026-11-29.
- **Dependencies/Impacts:** Workflow needs `bash`, `git`, upstream remote configured by script; schedule doesn't run in PRs; line-ending commit large but isolated; check branch/remote permissions. Do not run workflow locally requiring network write; test with `act`/shell simulation of exit parsing and workflow YAML syntax (e.g. actionlint not configured; inspect valid YAML).
- **Validation:** `git status` after renormalise shows only intended line endings, no generated binaries; `python`/YAML parser or manual review validates workflow; document decision in `docs/upstream.md`/PR.

### Slice 12 — Batch 3 closure and final verification

- **What:** Run manual device checks from §16, verify PR/commit/plan closure, update TODO checkboxes and move reliability plan after PR.
- **Where:** real Android device(s) per plan §16; `docs/plans/reliability-batch3-2026-12-05.md`; `TODO.md`; git branches/PR; `docs/plans/history/`.
- **How:** Execute seven checks: geofence first-entry vs resync; reboot with future snooze; one-slot habit across day boundary; stale focus after force-stop; show older at 400 lines; slow SSH host; two parallel media searches + one client above cap. Record device/OS/commit/result/notes in plan and PR. Commit current work by workstream (separate from this plan's slices unless same workstream), open PR with D5 risk note; only after PR merge mark reliability plan done and `git mv` to `docs/plans/history/`; update TODO checkboxes for completed plan items. Do not claim manual checks without actual runs.
- **Why:** TODO batch 3 pending and all work is uncommitted.
- **Dependencies/Impacts:** must happen on real hardware; git tree dirty, use status carefully; history move must be git rename after PR per plan convention.
- **Validation:** recorded evidence for each check; PR link/checks; TODO/plan state matches; `git status` clean except intended plan tracking; no untracked build artifacts.

### Slice 13 — Final verification and review

- **What:** Full verification, implementation review, final report, update TODO for completed residues.
- **Where:** whole repo; tests; docs.
- **How:** Run `./gradlew testDebugUnitTest` (quote baseline vs new failures, known Windows baseline classes), `python3 scripts/check-translations.py`, `python3 scripts/test_check_translations.py`, `./gradlew assembleDebug`, focused tests for every slice. Run `implementation-review` against this plan and TODO; run `verification-before-completion`. Update TODO checkboxes only for items truly completed; leave manual/PR items open until Slice 12. Do not mark this plan complete until acceptance criteria met.
- **Why:** required proof; avoids claiming partial work.
- **Dependencies/Impacts:** test environment/time; baseline known failures; no formatter config.
- **Validation:** quoted outputs; no new failures; review findings resolved or explicitly recorded; TODO accurate.

## 15. Risks

| Risk | Likelihood | Impact | Mitigation |
| --- | --- | --- | --- |
| Room/Focus/Places UI regression from new load states (loading vs empty vs failed) | Medium | Medium | Preserve existing loading/empty states; add tests for zero-items Ready vs Failed; inspect Compose semantics/screenshots where changed. |
| Plan codec omits a `TaskRow` field or changes equality | Medium | High (wrong preview after rotation) | Exhaustive field round-trip test; include future-field-safe parsing/version; test full preview equality and apply/confirm guards. |
| Restored Loading duplicates a plan load or loops | Low/Medium | Medium | Single request token/LaunchedEffect keyed to epoch; test restore once; cancel on dismiss. |
| Habit route arg breaks existing `Routes.Habits` navigation/guard | Medium | Medium | Optional arg with default; test both routes through NavHost/argument parsing; update guard explicitly. |
| Remote conflict tests flaky/leak sockets or don't use real transport | Medium | Medium | Reuse existing MockWebServer/RpcClient lifecycle in finally; parameterize variants; run focused class repeatedly. |
| Allowlist audit removes a needed exemption or hides a real leak | Medium | Medium | Compare both folder values per key; tests for BR/PT independence + strict thresholds; run translation gate; document keys retained/removed. |
| Label localization refactor drifts from Settings UI or creates new strings needing 55 locales | Medium | Medium | Single metadata mapping; avoid new resources if possible, reuse existing; Robolectric pt-BR test compares rendered/returned labels; translation gate. |
| `settings_status` leaks a secret (webhook token/URL) or crashes on suspend lookups | Medium | High | Explicit whitelist fields; sentinel secret test; per-field safe lookups; review JSON output in tests. |
| Prompt budget/test failures from added capability/status/voice text | Medium | Medium | Measure block lengths; keep concise; update budgets only with measured evidence or shorten; test all gates. |
| OpenUI removal breaks other OpenUI surfaces | Medium | Medium | Grep all AskCard/LocalOpenUiPick users; migrate only question path; run OpenUI tests; keep unrelated renderer intact. |
| Multi/custom ask conflicts with notification/watch/remote old clients | Medium | High | Additive meta flags; no wire change for single; multi/custom open-phone path; tests for old meta and old string answers; runtime validation rejects invalid options. |
| `ToolContext` overload breaks test doubles/implementers | Medium | Medium | Default parameters/overload preserving old `ask(question, options)`; compile full test suite; use delegation internally. |
| UI ask card sending/failure race or double-answer | Medium | High | Runtime lock/first-wins; card scoped state; tests concurrent UI/remote/watch; failed `setMeta` rollback/retry. |
| `.gitattributes` renormalise touches huge/unintended files | High | Medium | Separate commit, inspect attributes/binary files and `git diff --stat`, do not mix with functional slices, coordinate with user's dirty tree. |
| Weekly workflow spams issues or fails due to upstream network/permissions | Medium | Medium | Dedupe by fixed title/label, update existing issue; permissions contents read/issues write; handle exit 10/11 as issue, 1/20 visible failure; no auto-close. |
| Dirty tree makes staging/commit conflate user work | High | High | Status-based selective staging by explicit paths; snapshots/separate branches; never reset/checkout unrelated files; separate line-endings commit. |
| Manual device checks unavailable | Medium | Medium | Keep TODO items open with explicit blocker; do not mark Slice 12 done; list as pending in final report. |

## 16. Test Strategy

- **Unit/Robolectric (`./gradlew testDebugUnitTest`, focused classes with `--tests` during development):**
  - `LoadsFlowTest`/route tests: throwing loader/flow → Failed message, retry re-executes, cancellation not failure, Loading→Ready/empty, Places partial failures.
  - `PlanPreviewCodecTest`/`PlanSheetStateSaverTest`: full round-trip including TaskRow all fields, times, staleClears, calendarRead; Failed/Unavailable/Closed/Loading; corrupt payload; restoration behavior.
  - Habit deep link test: route string/arg parsing, initialHabitId opens detail, unknown id falls back, plain route list.
  - `RemoteAnswerTest`: existing cases + parameterized CardConflict variants + ordinary failure; assertions on meta no decideFailed/winner note/notice count/one RPC call.
  - `test_check_translations.py`: BR-only/PT-only/language/wildcard precedence, strict one-word BR/PT rejections, Spanish 3-word floor, malformed qualifier; plus real `check-translations.py`.
  - Chip source audit test + `TargetSizeTest` semantics for previously missing chip call sites; screenshot tests only if visual change intended.
  - Room-backed `ChatSearchOlderTest`: `olderCount` drives `olderHidden` and Show older expands; existing ChatSearchEscape tests stay.
  - `SettingsMutationContractTest`, `SettingsStatusToolTest` (all fields/modes/secrets), `SettingsCatalogTest`/`SettingsGuideTest` (keys, rows, visibility, localized labels), `OpenSettingsToolTest` (visible/hidden, pt-BR labels, search hint, intent not launched when hidden), `PromptCoverageTest` (budgets, allowlist staleness/claims, helper handoff/no maps), `VoiceKnowledgeTest` (derived blocks/safety), `SubKind` guide coverage.
  - `AskAnswersTest`: single/multi/custom/No exclusivity/validation/format/legacy parse; `AskUserCardTest`: Compose semantics selected/disabled/checkbox/radio/input/Send enable/sending/failure retry/locked expanded; runtime tests: first-wins, concurrent, setMeta failure rollback; notification/watch/remote tests for single inline vs multi/custom open-phone; updated `AskNoTest`.
- **Commands (Windows-friendly; use wrapper from repo root):**
  ```bash
  ./gradlew testDebugUnitTest
  ./gradlew testDebugUnitTest --tests "com.past9.phoneaos.<FocusedTest>"
  ./gradlew assembleDebug
  python3 scripts/test_check_translations.py
  python3 scripts/check-translations.py
  ```
  If `python3` unavailable on Windows use installed Python (`py -3` or `python`) and report the substitution; no formatter/linter task exists. Known Windows baseline failures (`HandoffTest`, `MachinesTest`, `RuntimePacksTest`, `ScreenSessionTest` per `.laudo-16.md`) compare against baseline; any new failing class is a regression.
- **Screenshots:** Roborazzi records only when `roborazzi.test.record=true` (set in build; a green run may record nothing). Review changed screenshots for chip/card/plan/settings changes; do not claim semantic layout coverage from screenshot files. Existing 2026-12-14 human review stands for untouched screens.
- **Device manual checks (batch 3 §16):** run on real device/emulator with build from the branch; record evidence in `docs/plans/reliability-batch3-2026-12-05.md` and PR: geofence first-entry vs resync, reboot with future snooze, one-slot habit across day boundary, stale focus after force-stop, show older at 400 lines, slow SSH host, two parallel media searches + client above cap. Also manually verify on device: ask_user multiple/custom keyboard+rotation, notification open-on-phone, watch/remote single answer; failure branches with induced errors if practical.
- **Workflow/upstream tests:** validate YAML syntax and shell logic for exit codes 0/10/11/20/1 using a stub script/mock command in a temporary dir; do not trigger real issue creation from tests; inspect workflow diff. Verify `.gitattributes` with `git check-attr`.

## 17. Acceptance Criteria

- [ ] Focus, Lugares, Inbox, Hábitos and Rotinas each have Loading, Ready (incl. empty) and Failed states; Failed renders `ErrorState` and Retry re-runs the real loader/flow; tests prove throwing loaders and retries.
- [ ] Plan sheet survives rotation for Ready/Failed/Unavailable; restored Loading runs once and cannot hang; codec round-trips all PlanPreview/TaskRow fields; corrupt state closes safely.
- [ ] Tapping a Calendar habit line opens that habit's detail; missing habit falls back; existing Habits navigation still works; wiring/nav tests updated.
- [ ] `RemoteAnswerTest` covers every CardConflict variant and ordinary failure via real `RemoteSession.answer`/RpcClient/MockWebServer; winner/meta/notice/failure expectations pass.
- [ ] `scripts/translation-allowlist.txt` has no `pt` entry that falsely exempts one folder; checker supports folder-specific precedence; BR-only/PT-only tests and live gate pass.
- [ ] No raw `FilterChip` without explicit 48 dp floor in main; source audit + target-size tests pass; visual changes reviewed.
- [ ] Room-backed Chat search test derives `olderHidden` from real count and Show older works; proof boundaries documented for unit/source-grep tests; screenshot review decision recorded.
- [ ] `inbox_mute` is the documented fourth Settings mutator in prompt, AppKnowledge, guide, features and tests; Inbox UI-only wording corrected.
- [ ] `settings_status` is complete per contract, mode-correct (subscription uses sub models; routes only API_KEY), secret-free, tested across modes/fields.
- [ ] `quiet_hours` in `settings` capability; screens list includes Chat/Report/Recordings/Mini-apps/project chats/call; every `elsewhere` justification matches real prompt/capability or states actual owner; prefix staleness tested.
- [ ] `OpenSettingsTool` checks visibility, never claims opened for hidden section, returns localized section/row labels + search hint and correct comment; guide mentions Settings search; labels tested in English/pt-BR.
- [ ] VOICE/CALL blocks generated from capabilities with safety sentences; POWER guide includes all SubKind labels; helpers/routines have short Settings/screens handoff and no main maps.
- [ ] Native `AskUserCard` supports single first-tap, multiple, custom Other, No exclusivity, Send validation, sending lock, failure retry, answered expanded/locked; all surfaces migrated; single notification/watch/remote backward compatible; multi/custom phone-first with no inline answer; `AskNoTest` updated; tests green.
- [ ] Upstream: `.gitattributes` separate renormalise commit; `upstream-drift` workflow weekly/dispatch opens/updates issue for exit 10/11 and fails on other errors; hook/.gitleaks opt-in documented.
- [ ] Batch 3 manual device checks recorded, work committed by workstream, PR carries D5 risk note, reliability plan marked and moved to `docs/plans/history/` after PR; TODO checkboxes updated accurately.
- [ ] Full `./gradlew testDebugUnitTest` no new failures vs Windows baseline; translation test/check green; `./gradlew assembleDebug` succeeds; implementation review and verification completed.

## 18. Final Checklist

- [ ] All D1–D24 decisions implemented or explicitly vetoed with reason recorded.
- [ ] No edits to unrelated dirty files; plan file and changes staged per workstream; `.gitattributes` renormalise isolated.
- [ ] New/updated tests for every slice; no `test-only` production seams for Remote conflicts.
- [ ] Secrets checked absent in SettingsStatus/OpenSettings/notification/remote payloads.
- [ ] PromptCoverageTest/SettingsGuideTest/AppKnowledgeTest/VoiceKnowledgeTest and new truth tests pass; prompt budgets verified.
- [ ] Translation gate and test script pass; no placeholder/tag breakage; allowlist audit documented.
- [ ] Batch 3 manual device evidence captured; no unrun check marked done.
- [ ] README/docs/features/plan-history/TODO state consistent; plan moved only after PR per convention.
- [ ] Final verification commands run with output quoted; known Windows baseline failures listed rather than hidden; handoff notes include any remaining blockers.
