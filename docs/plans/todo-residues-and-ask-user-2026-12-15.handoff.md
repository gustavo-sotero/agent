# Handoff — todo-residues-and-ask-user-2026-12-15

SPEC: `docs/plans/todo-residues-and-ask-user-2026-12-15.md` (plus `TODO.md`, `docs/plans/reliability-batch3-2026-12-05.md`, `docs/plans/history/ui-ux-audit-remediation-2026-12-07.md`, `docs/plans/agent-self-knowledge-and-app-manual-2026-12-14.md`)

BASE: `8fc960d790450aa379f1cb2a372e25049ea2b1ae`

HEAD: `4553c784` (last functional/docs commit; handoff file is untracked)

CHECKS:
- `./gradlew testDebugUnitTest --console=plain -q` -> exit 0 (`FULL_TEST_OK`)
- `./gradlew assembleDebug --console=plain -q` -> exit 0 (`ASSEMBLE_OK`)
- `python scripts/test_check_translations.py` -> `Ran 27 tests ... OK`
- `python scripts/check-translations.py --quiet` -> `54 locale folder(s) checked, 0 problem(s)`
- Focused suites passed during implementation: `LoadFailureRoutesTest`, `LoadingFirstFrameTest`, `LoadsTest`, `PlanPreviewCodecTest`, `PlanWiringGuardTest`, `PlanFlowTest`, `HabitDeepLinkTest`, `RemoteAnswerTest` (9 tests), `ChipTargetTest`, `TargetSizeTest`, `ChatSearchOlderTest`, `ChatSearchTest`, `ChatSearchEscapeTest`, `SettingsTruthTest`, `OpenSettingsToolTest`, `SettingsStatusToolTest`, `SettingsGuideTest`, `PromptCoverageTest`, `VoiceKnowledgeTest`, `AppKnowledgeTest`, `AskAnswersTest`, `AskUserCardTest`, `AskUserRuntimeTest`, `QuestionDoubleTapTest`, `AskNoTest`, `WatchStateBuilderTest`.

TOUCHED (commits after BASE):
- `740402f6` feat(ui): add failure and retry states to five day screens
- `fbf69d30` feat(plan): persist plan sheet state with a lossless saver
- `469a225d` feat(habits): deep-link calendar habit lines to their detail sheet
- `188ad890` test(remote): cover answer conflicts and failures over real transport
- `d1ccec5d` chore(i18n): scope Portuguese allowlist exemptions by exact locale folder
- `59564e95` fix(ui): route every FilterChip through a 48 dp wrapper
- `118a5693` test(chat): prove older search from Room and record wiring proof boundaries
- `ff850b65` feat(agent): make self-knowledge and settings status truthful
- `e0623399` feat(chat): native stateful ask_user card with multiple and custom answers
- `f00e0dd6` ci(upstream): weekly upstream drift issue workflow and hook documentation
- `59be9fbc` chore: add .gitattributes and normalize line endings to LF
- `4553c784` docs(todo): close delivered residues and align ask_user test wording

GAPS (re-verify in the fresh session; not a verdict):
- Slice 12 batch-3 manual device checks were NOT run (no device/emulator in this session) and no PR was opened; `TODO.md` keeps those three items open and the reliability plan was not moved to history.
- Notification multi/custom path is implemented in `AndroidPhone.notify` (no inline options + "Open on phone" action, hardcoded English label) and MainActivity maps `chat_item` to `ChatFocus`; it lacks a dedicated Robolectric notification-shape test.
- `AskUserCard` call sites all route through the native card (`Chat`, `Home`, `ProjectChat`, `Voice`, `AssistSheet`, `LiveSheet` via `QuestionCard`); only `Chat` and `Home` pass `onQuestionSubmit` to `runtime.submitQuestionAnswer`; other call sites use the legacy fallback string path (single-choice only; multi/custom relies on the main Chat/Home call sites or remote fallback).
- `AskUserCard` write-failure rollback was validated through the card state test with a fake submit outcome; the runtime rollback branch on `setMeta` failure was inspected but not forced through a failing DAO in a test.
- `SettingsCatalog` localization is verified by resource/value assertions in `SettingsTruthTest`; no full rendered `SettingsScreen` pt-BR screenshot/row-text assertion was added beyond existing screen tests.
- `.gradlew-lf.sh` and this handoff file remain untracked; the plan file `docs/plans/todo-residues-and-ask-user-2026-12-15.md` also remains untracked.
