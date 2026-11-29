# UI/UX Audit Remediation Implementation Plan

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-11-25
- **Scope:** Deliver the complete `docs/ui-ux-audit.md` remediation as one implementation plan with eight ordered workstream phases and normative task-level annexes in this file.

> **For agentic workers:** REQUIRED SUB-SKILL: Use the `implement-spec` skill — delegated mode
> (recommended, one fresh implementer subagent per task plus a task reviewer) or inline mode —
> to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make every audited phone-app workflow recoverable, accessible, localized, and explicit about the effects of user actions without changing deliberately constrained platform behavior.

**Architecture:** Ship shared interaction and accessibility primitives first, then tasks/reminders and the remaining product workstreams. Each workstream has its own normative annex, tests, migration decision, and acceptance criteria; this file is the single executable plan.

**Tech Stack:** Kotlin 2.2.10, Jetpack Compose, Material 3, Room 2.7.0/KSP, WorkManager 2.10.0, JUnit4, Robolectric 4.16.1, Roborazzi 1.75.0, Android SDK 37/minSdk 28/targetSdk 28.

**Spec:** `docs/ui-ux-audit.md`; normative workstream annexes A-H in this file.

**Plan structure:** This file is the single canonical plan. The main body defines the program goal, constraints, decisions, contracts, phase gates, risks, and acceptance criteria; Appendices A-H at the end contain the normative task-level detail and must be read with the main body. Annex task references use the workstream letter (A=Tasks, B=Shared Foundations, C=Onboarding, D=Home, E=Settings, F=Watch, G=Memory, H=Voice); the appendix letter is the document/execution-order container, not the task-reference prefix. A reference such as Task A3 means the third task in the Tasks workstream, which is in Appendix B; Task B1 means the first Shared Foundations task, which is in Appendix A. Appendices C, E, G and H label their tasks `Task N` without a workstream letter: cite them as `Appendix C Task 6`, never as `C6` or `C Tasks 6`.


## Global Constraints

- Modify only the phone app and its tests; `wear/`, `wearproto/`, `watchface/`, `host/`, top-level `tools/` helper scripts, `scripts/`, remote server-side code, and model-generated OpenUI remain outside the audit. The app package `app/src/main/java/com/past9/phoneaos/tools/` remains in scope.
- Keep `targetSdk = 28`; runtime download behavior depends on it (`app/build.gradle.kts`).
- Preserve exact-alarm scheduling through `system/Alarms.kt`; do not add a parallel scheduler.
- Preserve bounded reminder escalation, the 6-hour escalation cap, the current 3.5-second default ring, and the 120-second ring cap; do not add unbounded “ring until open” behavior.
- No blocking disk, Binder, PackageManager, encrypted-preference, or bitmap work in composition; preserve `Loads.io` and `rememberLoaded` (`ui/Loads.kt`).
- Use 48dp Android interactive targets unless a documented platform control supplies an equivalent accessible target; never globally set `LocalMinimumInteractiveComponentSize` to zero.
- Every user-visible string and accessibility description goes through `app/src/main/res/values/` plus locale resources; tool descriptions and model prompts stay English.
- Reversible destructive actions use the single `AppNotice` surface with a 10-second undo; irreversible actions use `ConfirmSheet`.
- Keep stable list keys, bounded reads/pagination, and no new Paging3 dependency.
- Add no new permission, exported component, dependency, or repository unless an annex proves it unavoidable and validates it explicitly.
- Device QA uses the side-by-side `.test` application id and “Agent Teste” name; never replace or uninstall the real app without explicit user approval.
- The full-suite baseline is recorded per machine before the first task runs; the last recorded Windows run was 3685 tests, 9 skipped, and 18 known environmental failures (2026-11-25). A run with a new failing class is a regression. Do not reuse the older 2907/9/25 figure. The real translation gate is `python scripts/check-translations.py --quiet` (54 locales, 0 problems).
- Appendices A-H repeat the 2026-11-25 snapshot of that baseline (2907 tests / 9 skipped / 25 failures, with a per-class breakdown) inside their own Global Constraints and verification steps. Those repeats are historical evidence, not gates: this section wins where they differ, and the gate is always "no new failing class relative to the machine's recorded run".

## Review Focus

- Saving, rotating, backgrounding, and reopening an exact task timestamp must preserve both date and time — pinned by Tasks workstream Task A3.
- TalkBack must discover and invoke every primary action with the correct role, name, enabled/selected state, and target size — pinned by Shared Foundations Tasks B1 and B5.
- Destructive and batch actions must either offer a bounded undo or require explicit confirmation, including plan replacement and recording deletion — pinned by Shared Foundations Task B4, Home Task D6, Memory Task G1, and Recordings Task H2.
- Permission denial, network failure, and invalid input must preserve entered state and provide a concrete recovery action — pinned by Onboarding Task C1, Connections Task C5, Voice Task H3, and shared ErrorState tests in B2.
- Reminder/media/automation resource use must stay bounded and visible instead of escalating silently — pinned by Tasks Task A5, Screen Automation Task F6, and Recordings Task H2.

---

## Decisions to veto

- R1: Use one unified plan with normative workstream annexes; flip with “Split the audit into eight child plans and accept larger cross-plan coordination.”
- R2: Ship Shared Foundations before product workstreams; flip with “Start Tasks first and duplicate the required primitives locally.”
- R5/R6: Keep ring duration bounded and default it to the current 3.5 seconds; flip with “Add an explicitly confirmed unbounded ring mode and redesign service/audio-focus semantics.”
- R10: Keep configure-later onboarding available and expose setup as a recoverable banner; flip with “Require a working credential before entering Home.”
- R11: Keep destructive defaults reversible with 10-second undo where a prior state exists; flip with “Require confirmation for every reversible deletion.”
- R9: Keep hidden limits unchanged unless a workflow exposes or bounds them; flip with “Change the specific product limit named in the annex.”
- R12: Keep the existing Room migration chain and reject destructive fallback for new shipped schema changes; flip with “Use destructive migration for speed and accept data loss on upgrade.”

## 1. Context

`docs/ui-ux-audit.md` covers 42 phone screens plus shared chassis and identifies data loss, inaccessible primary actions, unrecoverable errors, hidden defaults, destructive actions without safeguards, hardcoded English, and reminder behavior that is not truthfully described. The audit excludes Wear, host, tools, scripts, remote server-side code, and generated OpenUI.

The repository already contains delivered foundations that must not be reimplemented:

- Chat header/composer structure and model-chip behavior were delivered by `user-confirmed 2026-11-25 (delivered before this plan; not stored in this repo)`; the audit’s remaining send-semantics and interaction findings are follow-ups.
- Off-main loading through `ui/Loads.kt` and `rememberLoaded` was delivered by `docs/plans/history/no-blocking-composition-2026-11-24.md`.
- `AppNotice`, `ConfirmSheet`, `SheetField`, `ChoiceChips`, and `ChoiceCard` exist in `ui/Sheets.kt:218-338`; `EmptyState` has no action slot in `ui/Components.kt:209-218`.
- Room is at schema version 5 and `TaskRow` already contains reminder sound/repeat/tries/urgency plus planning fields (`data/Db.kt:64-100,427-434`).
- Current source and `TODO.md:858` supersede both the audit and the older reminder plan: the default insistent sound is the notification tone with explicit alarm opt-in, the user-selected ring is 3.5 seconds, the cap is 120 seconds, and opening the app stops playback while escalation remains armed (`triggers/ReminderDnd.kt:11-19`; `triggers/ReminderEscalation.kt:113-120`).

## 2. Goal and Non-Goals

### Goal

- Remediate every numbered Part 1, Part 2, Part 3, accessibility, localization, and systemic finding.
- Preserve existing data and user work through explicit migrations, validation-before-save, bounded undo, and recoverable errors.
- Produce independently testable increments with current-code evidence and complete validation.

### Non-Goals

- Redesign the app’s visual identity or replace its existing Compose design system.
- Reimplement already delivered chat-header, off-main-loading, alarm-registry, or bounded-escalation work.
- Add Wear, desktop-host, server-side, tool-script, or generated-OpenUI remediation.
- Implement any fix in this planning session.

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| R1 | Use one unified plan with eight normative workstream annexes | user-confirmed | Eight separate child plans | The user explicitly requested one plan; annexes preserve subsystem detail, review, test, and migration gates. |
| R2 | Shared Foundations is the first implementation workstream | evidence `docs/ui-ux-audit.md:432-469` | Start each screen independently | Accessibility, localization, error/empty states, and undo are cross-cutting prerequisites. |
| R3 | Tasks/reminders follows Shared Foundations | evidence `docs/ui-ux-audit.md:15-109,480-587` | Defer tasks behind lower-risk polish | It contains the only confirmed silent data-loss bug and reminder-contract gaps. |
| R4 | Later workstreams may run in parallel after Shared Foundations, except Home consumes the shared snooze control from Tasks | evidence `docs/ui-ux-audit.md:211-244` | Fully serial execution | Most later surfaces do not share schema or engine code. |
| R5 | No unbounded ring-until-open option | default — vetoable | Add “until open” from the audit direction | Conflicts with the delivered bounded ring/audio-focus design and foreground-service lifecycle. |
| R6 | Preserve the user-selected 3.5-second default ring and 120-second cap | evidence `app/src/main/java/com/past9/phoneaos/triggers/ReminderDnd.kt:11-19`; `TODO.md:858` | Restore the older 10-second plan or the audit’s unbounded direction | Current source and the later user correction are authoritative. |
| R7 | Preserve targetSdk 28 and existing permission set | evidence `app/build.gradle.kts:11-101`; `docs/plans/history/backlog-2026-11-24.md` | Raise targetSdk or add media permissions | Runtime compatibility and sideloading are deliberate constraints. |
| R8 | Treat 25 environmental test failures as baseline, not waive new failures | evidence `user-confirmed 2026-11-25 (delivered before this plan; not stored in this repo)` | Require a zero-failure suite on this machine | Existing failures are unrelated and documented; regressions still block delivery. |
| R9 | Keep existing numeric limits unless an annex task makes them visible or changes them explicitly | default — vetoable | Silently raise every audited limit | Changing limits can increase memory, network, storage, or privacy exposure. |
| R10 | Keep configure-later onboarding and recoverable setup entry | default — vetoable | Force credential setup before Home | A denied/missing credential must not make local app data unusable. |
| R11 | Default reversible destructive actions to 10-second undo | evidence `docs/plans/history/backlog-2026-11-24.md` | Confirm every reversible action | Existing app contract already defines this behavior. |
| R12 | Use the existing Room migration chain; no destructive fallback for new shipped schema changes | default — vetoable | Destructive migration for speed | User tasks, memory, and automation data must survive upgrades. |

## 4. Architecture

```mermaid
flowchart TD
  Audit[ui-ux-audit.md] --> Roadmap[Coverage and dependency map]
  Roadmap --> B[Shared Foundations]
  B --> A[Tasks / reminders / date-time]
  B --> C[Onboarding / remote / project / connections]
  B --> D[Home / inbox / focus / planning]
  B --> E[Settings / machines / browser]
  B --> F[Watch / screen / wakeups]
  B --> G[Memory / profiles / people / places]
  B --> H[Voice / recordings / assistant / reports]
  A --> D
  C --> D
```

Each annex owns one coherent subsystem and its tests. Shared changes stay in Shared Foundations; domain annexes consume those contracts rather than creating parallel buttons, dialogs, error states, or localization helpers.

## 5. Contracts

| Contract | Owner | Consumers |
|----------|-------|-----------|
| Accessible `ChoiceCard` selection semantics and 48dp interactive behavior | B1 | Tasks, onboarding, settings, watch, screen |
| Actionable `EmptyState` and recoverable `ErrorState` | B2 | All workstreams |
| Localized relative time, errors, and accessibility descriptions | B3 | All workstreams |
| `AppNotice` undo and `ConfirmSheet` destructive-action contract | B4 | Planning, memory, recordings, settings, browser, watch |
| Chat send/stop/record semantics | B5 | Chat and voice entry points |
| Shared date/time and snooze controls | A3 | Tasks, Home, Inbox, Routines, Habits, People |
| Typed remote approval row/sheet contract | C3 | Home and HomeNeeds |
| Structured machine/screen rule validation | E4/F4 | Settings and automation |
| Recording playback lifecycle and management contract | H1/H2 | Voice and recordings |

## 6. Data Flow

1. Read the audit row and select its owning workstream annex from the audit coverage matrix in §14.
2. Execute the annex's TDD tasks in order; each task commits a working increment.
3. Run targeted tests and screenshot/semantic checks, then the full suite and translation gate.
4. Compare failures with the baseline recorded for this machine; reject new failures.
5. Run `plan-validator` against the annex section before implementation and again after plan edits.
6. Perform device QA with the side-by-side test app for lifecycle, TalkBack, permissions, and audio behavior.
7. Update this roadmap’s coverage matrix only if ownership changes; never close an audit row without annex acceptance evidence.

## 7. Integrations and Dependencies

- Room/KSP migrations are owned by the annex that introduces the field; schema5 evidence is in `data/Db.kt:427-434`.
- Exact alarms and rearming remain centralized in `system/Alarms.kt:31-166`.
- UI state remains Compose `StateFlow` plus lifecycle-aware collection; off-main reads use `ui/Loads.kt`.
- Playback uses platform `MediaPlayer`/audio focus unless an annex proves a maintained media dependency is necessary; no media3 dependency is currently present in `gradle/libs.versions.toml`.
- External providers, OAuth, SSH, browser WebView, Shizuku, Wearable Data Layer, and camera remain existing integrations; annexes specify their failure behavior without adding new privileges.

## 8. Business Rules

- A save operation must not silently change a field the user did not edit.
- A visible preset must disclose the actual value or contract it applies.
- A primary action has one accessible name and one behavior.
- A reminder is offered only when an effective due time exists; its summary must match the persisted escalation fields.
- A destructive action must be reversible for 10 seconds or explicitly confirmed before execution.
- An error must preserve entered state and offer retry, settings navigation, detail, or cancellation as appropriate.
- Empty states must explain why they are empty and provide the next valid action when one exists.
- Resource caps must be bounded numerically and visible when they affect user data.
- A denied permission must not dead-end the workflow.

## 9. Error Handling

- Annexes define exact per-step retry, fallback, abort, and compensation behavior.
- No catch block may convert failure into a silent empty success.
- No sheet may remain logically open with no content after a failed load.
- Provider/network failures retain drafts and credentials input locally until the user retries or cancels.
- Migration failure aborts startup with a recoverable diagnostic; it never triggers an implicit destructive fallback for newly shipped data.

## 10. Security

- Keep secrets in existing encrypted stores; never log credentials, OAuth tokens, SSH private keys, pairing material, or full approval payloads.
- Validate structured machine, macro, screen, URL, and model inputs before persistence or execution.
- Remote approvals must use typed row kinds and explicit approve/reject callbacks, not text-prefix inference.
- Deleting credentials, pairing, recordings, memory, or browser isolation data requires undo or confirmation and clears only the intended scope.
- Preserve app sandboxing, pinned TLS, opaque media tokens, and existing permission boundaries.

## 11. Performance

- Keep all reads bounded; reuse keyset pagination and existing cached flows.
- No new `Paging3` dependency is introduced.
- Do not perform PackageManager, disk, Binder, encrypted-preference, or bitmap work during composition.
- Debounce search and throttle high-frequency screen gesture RPCs instead of sending one unlimited request per `MotionEvent.MOVE`.
- Playback and recording UI release players, audio focus, receivers, and coroutine scopes on disposal.

## 12. Observability

- Reuse existing crash/error reporting for unexpected failures; do not log sensitive payloads.
- Add user-visible operation outcomes for save, test, apply-plan, delete, restore, import/export, playback, and automation changes.
- Tests must assert semantic announcements and error recovery, not only visual presence.
- Device QA records the route, action, accessibility node/state, and resulting persisted state for each P0 workflow.

## 13. Migrations

- The Tasks annex introduces exactly one additive Room migration, 5 to 6, adding `reminderRingMs INTEGER NOT NULL DEFAULT 3500` (clamped 1..120000) to `TaskRow` for both `agent.db` and `linked.db`; Appendix B Task A1 defines the columns, defaults, validation, and migration tests. No due-time precision column is added: `dueAt` already stores an exact epoch.
- No other annex may change Room without updating the same migration chain and all schema tests.
- Existing schema5 data remains readable; migrations are additive and preserve user data.
- Rollback is forward-fix only for Room schema; UI/network changes use feature-safe defaults and reversible data snapshots where required.

## 14. Implementation Steps

This section defines phase gates R0-R7. The normative task-level breakdown for each phase is in the corresponding appendix at the end of this file. Execute the annex tasks in order; use the phase gate as the review and commit boundary.

| Phase | Annex | Workstream | Tasks |
|---|---|---|---|
| R0 | Appendix A | Shared Foundations | 6 |
| R1 | Appendix B | Tasks, Reminders, and Date/Time Controls | 14 |
| R2 | Appendix C | Onboarding, Remote Approvals, Project Chat, Connections, and Models | 11 |
| R3 | Appendix D | Home, Inbox, Focus, and Day Planning | 11 |
| R4 | Appendix E | Settings, Machines, and Browser | 12 |
| R5 | Appendix F | Watch Pairing, Screen Automation, Wakeups, and Media Apps | 9 |
| R6 | Appendix G | Memory, Profiles, People, and Places | 12 |
| R7 | Appendix H | Voice, Recordings, Assistant, Reports, and Helper Roster | 15 |

### Audit coverage matrix

Every numbered audit row belongs to exactly one annex. An empty cell is a blocker, not a follow-up. Tasks marked "new" were added by this revision.

| Audit row | Owning annex | Task(s) |
|---|---|---|
| Part 1 items 1-8, the free-text table, the P2 items, and systemic 1-5 (`docs/ui-ux-audit.md:15-107`) | B | A1-A14 |
| Part 1 item 3 stored-but-unconfigurable fields (`:35-39`) | B | A6, A9 (urgent, difficulty) |
| Part 2 P0 1, 10 (`:138-209`) | A | B1-B6 |
| Part 2 P0 2-4 (`:144-160`) | C | Appendix C Tasks 1-9 |
| Part 2 P0 5, 9 (`:161-167,189-194`) | H | Appendix H Tasks 1-8 |
| Part 2 P0 6 (`:168-176`) | F | F1-F5 |
| Part 2 P0 7-8 (`:177-188`) | E | Appendix E Tasks 3-9 |
| Part 2 P1 11-13 (`:211-255`) | D | D1-D5 |
| Part 2 P1 14 visible numbers (`:259-272`) | A, C, D, E, G | B6 (600 chars, 8-line tail, 240dp chip, 11-min give-up, 30,000 chars/12 pages), Appendix C Task 11 (80/150), D11 (5), Appendix E Task 12 (6), Appendix G Task 12 (6 goals); Memory 200-row pages in Appendix G Task 1/D1, Places 50 in Appendix G §11, model 150-day recency in Appendix C Task 9 |
| Part 2 P1 15, 16, 17, 19 (`:274-331`) | A, B, C, E, F, H | A/B shared, Appendix C Tasks 4-6, Appendix E Tasks 5-8, F2-F6, Appendix H Tasks 12-15 |
| Part 2 P1 18, 20, 21 (`:311-345`) | B, C, E | A9-A11, Appendix C Tasks 1-9, Appendix E Tasks 3-9 |
| Part 2 P1 22-27 (`:347-382`) | E, F, G | Appendix E Tasks 1-12, F1-F9, Appendix G Tasks 1-12 |
| Part 2 P2 polish, accessibility, i18n, systemic 6-12 (`:384-469`) | A plus every annex locale | B1-B6 and each annex translation task |
| Part 3 items 1-6 (`:480-587`) | B | A1, A4, A5, A6 |

### Task R0: Shared Foundations

- **What:** Execute Appendix A.
- **Where:** Shared `ui/` primitives, Chat/Composer follow-ups, resources, semantics and interaction tests.
- **How:** Land accessibility, error/empty-state, localization, destructive-action, and Chat interaction contracts before domain screens consume them.
- **Why:** Every later workstream otherwise duplicates or contradicts the same behavior.
- **Dependencies/Impacts:** None. Establishes contracts consumed by R1–R7.
- **Validation:** Annex validator READY; targeted tests/screenshots green; no new full-suite failures; translation gate clean.

- [ ] Review and approve the annex.
- [ ] Execute its tasks in delegated or inline mode.
- [ ] Run targeted, full-suite, translation, and accessibility validation.
- [ ] Commit the validated increment.

### Task R1: Tasks, Reminders, and Date/Time Controls

- **What:** Execute Appendix B.
- **Where:** Tasks/TaskSheet, reminder engine/service/channels, Routines, Habits, People birthday, shared snooze/date-time controls, Room migration if required.
- **How:** Fix timestamp round-trip loss, make one-sheet commits atomic, expose truthful reminder controls, replace free-text date/time entry, and preserve bounded escalation.
- **Why:** Contains the confirmed P0 data-loss bug and the largest hidden-default cluster.
- **Dependencies/Impacts:** Requires R0 shared controls; provides snooze/date-time contracts to R3.
- **Validation:** Timestamp round-trip, schema migration, escalation/channel/audio, UI semantics, screenshots, and Reliability tests pass.

- [ ] Review and approve the annex.
- [ ] Execute its tasks in order.
- [ ] Validate migration, alarms, UI, localization, and device lifecycle behavior.
- [ ] Commit the validated increment.

### Task R2: Onboarding, Remote Approvals, Project Chat, Connections, and Models

- **What:** Execute Appendix C.
- **Where:** Onboarding, MainActivity access gate, Home/HomeNeeds approval rendering, ProjectChat, Connections, subscription/model setup, resources and tests.
- **How:** Restore access without credentials, render typed approvals and project messages, and make OAuth/model setup resumable and validation-first.
- **Why:** These are task-completion blockers with privacy and credential implications.
- **Dependencies/Impacts:** Requires R0; supplies typed approval rows to R3.
- **Validation:** Access-gate, approval, ProjectChat, OAuth resume, model validation, error recovery, semantics, and screenshot tests pass.

- [ ] Review and approve the annex.
- [ ] Execute its tasks in order.
- [ ] Validate access, approvals, OAuth, drafts, and failure recovery.
- [ ] Commit the validated increment.

### Task R3: Home, Inbox, Focus, and Day Planning

- **What:** Execute Appendix D.
- **Where:** Home, HomeNeeds, Inbox, Focus, PlanProposalCard, plan apply path, MainActivity callbacks, resources and tests.
- **How:** Expose full focus duration range, standardize snooze/stop/dismiss semantics, and make plan provenance, effects, empty/error states, and undo explicit.
- **Why:** These workflows silently choose durations, overwrite schedules, or hide why an action happened.
- **Dependencies/Impacts:** Requires R0; consumes R1 snooze and R2 approval contracts.
- **Validation:** Focus range/extend, plan snapshot/undo, empty/error state, origin feedback, semantics, and screenshot tests pass.

- [ ] Review and approve the annex.
- [ ] Execute its tasks in order.
- [ ] Validate plan replacement/undo, focus lifecycle, inbox paging, and Home semantics.
- [ ] Commit the validated increment.

### Task R4: Settings, Machines, and Browser

- **What:** Execute Appendix E.
- **Where:** Settings, Reliability, Machines/MachineSheets, Browser/BrowserSheet, MainActivity callbacks, resources and tests.
- **How:** Add search/typed controls, validate and test machines before save, expose status/retry/history, and restore browser navigation and recoverable page states.
- **Why:** These surfaces combine hidden defaults, raw free text, credential risk, and navigation dead ends.
- **Dependencies/Impacts:** Requires R0.
- **Validation:** Settings hierarchy, machine validation/secret transitions, browser navigation/back semantics, errors, and screenshot tests pass.

- [ ] Review and approve the annex.
- [ ] Execute its tasks in order.
- [ ] Validate machine failure paths, credential handling, browser navigation, and Settings recovery.
- [ ] Commit the validated increment.

### Task R5: Watch Pairing, Screen Automation, Wakeups, and Media Apps

- **What:** Execute Appendix F.
- **Where:** WatchPair, WakeWord, MediaApps, ScreenSheets/ScreenRuns/ScreenModel, WakeupsSheet/WakeModel, resources and tests.
- **How:** Validate structured rules, expose bounded recording controls/storage lifecycle, restore permission recovery, and add user-facing wake scheduling.
- **Why:** Automation currently accepts malformed rules, silently degrades, hides destructive lifecycle actions, and excludes users from wake management.
- **Dependencies/Impacts:** Requires R0.
- **Validation:** Rule parser, recording caps/deletion, watch lifecycle, wake recurrence, permission recovery, RPC throttling, semantics, and screenshots pass.

- [ ] Review and approve the annex.
- [ ] Execute its tasks in order.
- [ ] Validate automation failure paths, resource caps, permissions, and watch/wake behavior.
- [ ] Commit the validated increment.

### Task R6: Memory, Profiles, People, and Places

- **What:** Execute Appendix G.
- **Where:** Memory, Profiles/ProfileProjects, People/people, Places, resources and tests.
- **How:** Add selection/row operations, profile portability, place address/edit flows, contact fields, and searchable/virtualized lists with recoverable errors.
- **Why:** Personal data currently lacks basic management, portability, contact context, and safe list behavior.
- **Dependencies/Impacts:** Requires R0.
- **Validation:** Undo/delete scope, import/export validation, location lifecycle, contact actions, bounded list performance, semantics, and screenshots pass.

- [ ] Review and approve the annex.
- [ ] Execute its tasks in order.
- [ ] Validate deletion/restore, portability, contacts, search, and large-list behavior.
- [ ] Commit the validated increment.

### Task R7: Voice, Recordings, Assistant, Reports, and Helper Roster

- **What:** Execute Appendix H.
- **Where:** Voice/LiveCallParts, Recordings/DictationFolder, AssistantSheet, ApprovalCard, Report, HelperRoster, resources and tests.
- **How:** Add playback and recording management, recover from mic denial, preserve call/assistant state, make approval/report content usable, and surface helper errors.
- **Why:** Media is currently unmanageable and voice/permission failures can strand the user.
- **Dependencies/Impacts:** Requires R0.
- **Validation:** Audio focus/player lifecycle, recording CRUD/caps, mic settings recovery, call stop/duration, report rendering, semantics, and screenshots pass.

- [ ] Review and approve the annex.
- [ ] Execute its tasks in order.
- [ ] Validate audio lifecycle, media deletion/restore, permission recovery, and assistant/report behavior.
- [ ] Commit the validated increment.

## 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|------|------------|--------|------------|
| Reminder plan repeats stale audit behavior | Medium | High | Verify current engine/tests before editing; preserve the user-selected 3.5s ring and 120s cap. |
| Shared primitive changes regress many screens | High | High | Semantic and screenshot suites across light/dark, font scale, and landscape. |
| Room migration loses task/reminder data | Low | High | Additive migration, schema tests, upgrade fixture, no destructive fallback. |
| OAuth/machine validation changes strand existing entries | Medium | High | Keep existing valid entries; invalid entries remain editable with exact recovery. |
| Plan-apply undo restores an incomplete snapshot | Medium | High | Snapshot both day plan and affected task scheduledAt values transactionally. |
| Playback/recording leaks audio focus or storage | Medium | High | Lifecycle tests, becoming-noisy handling, bounded retention, explicit deletion. |
| Localization expansion misses placeholders | Medium | Medium | Translation gate plus plural/format tests. |
| Parallel workstreams edit the same resource/MainActivity region | High | Medium | Shared Foundations first; sequential integration review after each workstream. |

## 16. Test Strategy

- Unit: parsers, validation, migrations, escalation policy, plan snapshot/undo, retention/caps, model/OAuth state machines.
- Compose/Robolectric: semantics, click actions, enabled/selected state, error/empty recovery, state preservation, light/dark screenshots.
- Integration: Room upgrade, exact-alarm rearm, OAuth resume, SSH test-before-save, browser commands, playback/audio focus, Wear/Data Layer lifecycle.
- Device: TalkBack, permission denial/settings return, process death/rotation, exact alarm/DND, audio output, browser back, screen gesture cancellation.
- Regression: targeted tests per annex task, then `:app:testDebugUnitTest`; compare with the baseline recorded for this machine (last recorded 3685/9/18).
- Localization: `python scripts/check-translations.py --quiet` plus screenshot/format checks.

## 17. Acceptance Criteria

- [ ] Every row of the §14 audit coverage matrix maps to an executed annex task with validation evidence.
- [ ] No P0 finding remains reproducible.
- [ ] Exact task date/time can be chosen when a task is created and survives every save path without silent mutation.
- [ ] Reminder UI describes the persisted behavior and cannot create a reminder without a due time.
- [ ] TalkBack can invoke Chat send/stop/record and all primary screen actions with correct semantics.
- [ ] Remote approvals offer both approve and reject; ProjectChat renders all audited message kinds.
- [ ] Browser has working back/forward/reload and recoverable blank/error states.
- [ ] Plan apply shows provenance/effects, rejects empty plans, and supports bounded undo.
- [ ] Destructive actions provide undo or confirmation; errors preserve state and offer recovery.
- [ ] Recordings can be played and managed; voice mic denial leads to Settings.
- [ ] Machine/screen rules are structurally validated before save/execution.
- [ ] Search, selection, pagination, and list performance issues in audited screens are resolved.
- [ ] Hardcoded English and accessibility strings are localized; translation gate is clean.
- [ ] Full suite has no new failing class beyond the baseline recorded for this machine (last recorded 3685/9/18).
- [ ] Device QA passes on the side-by-side test app without altering the real app.

## 18. Final Checklist

- [ ] All eight annexes exist in this file and each has a recorded READY validation trace.
- [ ] Shared Foundations is integrated before dependent workstreams.
- [ ] Every annex task has tests, validation evidence, and a reviewed commit.
- [ ] Migrations preserve existing data and have upgrade tests.
- [ ] Full suite and translation gate meet the baseline and acceptance criteria.
- [ ] Device QA covers TalkBack, lifecycle, permissions, alarms/DND, audio, and back navigation.
- [ ] Audit coverage matrix has no unmapped or unverified row.
- [ ] No excluded module or deliberate platform constraint was changed.

# Part II - Normative Workstream Annexes

The annexes below are normative parts of this single plan. They contain the task-level detail; the main body retains the program constraints, decisions, gates, and acceptance criteria. Where an annex and the main body differ, the stricter constraint wins.

# Appendix A - Shared Foundations

> Normative annex. Execute only after the main body gates and the listed predecessor tasks are satisfied.

**Goal:** Make shared controls accessible and recoverable, make destructive actions undoable or explicitly confirmed, localize the audited shared surfaces, and finish the remaining Chat/Composer interaction gaps without redesigning delivered work.

**Architecture:** Extend the existing Compose primitives in `ui/Components.kt` and `ui/Sheets.kt`, then make Composer and Chat state explicit and testable. Destructive actions use exact in-memory snapshots with conflict checks or the existing `ConfirmSheet`; no Room schema, permission, dependency, or remote protocol change is introduced.

**Tech Stack:** Kotlin 2.2.10, Jetpack Compose, Material 3 1.5.0-alpha29, Room 2.7.0/KSP, kotlinx-coroutines 1.10.2, JUnit4, Robolectric 4.16.1, Roborazzi 1.75.0, Android SDK 37/minSdk 28/targetSdk 28.

**Spec:** `docs/ui-ux-audit.md`; ownership and dependency contract in `docs/plans/ui-ux-audit-remediation-2026-11-25.md`.

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-11-25
- **Scope:** shared accessibility and recovery primitives, audited localization, destructive-action safety, and the remaining main Chat/Composer follow-ups.

### Global Constraints

- Keep `targetSdk = 28`; runtime download behavior depends on it (`app/build.gradle.kts`).
- Add no permission, exported component, Gradle dependency, repository, Room schema, or remote RPC. This annex itself adds no Room change; Appendix B Task A1 owns the single 5-to-6 migration defined in section 13.
- Preserve the delivered chat-header/composer structure in `user-confirmed 2026-11-25 (delivered before this plan; not stored in this repo)`; only its accessibility and interaction contracts change.
- Preserve off-main loading through `ui/Loads.kt` and `rememberLoaded`; add no disk, Binder, PackageManager, encrypted-preference, or bitmap decode in composition.
- Use 48dp interactive targets unless a documented platform control supplies an equivalent target; never globally set `LocalMinimumInteractiveComponentSize` to zero.
- Keep compact visuals where specified; a 32dp visual may sit inside a 48dp accessible target.
- Every `items()`/`LazyColumn` key remains stable; reads stay bounded and no Paging3 dependency is added.
- Every user-visible string and accessibility description comes from `app/src/main/res/values/` plus locale resources; tool descriptions and model prompts remain English.
- Reversible destructive actions use the single `AppNotice` surface with a 10-second undo; irreversible actions use `ConfirmSheet` before execution.
- Preserve existing numeric limits unless this plan explicitly exposes them. The main Chat remains a 120-message composition window; ProjectChat remains 20 rows per page. Task B6 discloses the Chat/Composer numbers the audit lists without changing any of them.
- ModelPicker behavior and Home limits remain owned by other plans. ProjectChat message kinds, model access, search/paging, mention privacy, and network-delay policy remain owned by the Onboarding/Remote/Project workstream.
- The dated full-suite baseline is 2907 tests, 9 skipped, and 25 known environmental failures: HandoffTest 3, MachinesTest 4, NeedSwipeTest 3, RuntimePacksTest 1, ScreenSessionTest 7, TakesTest 5, and TranslationsCheckTest 2 (`the 2026-11-25 baseline recorded before this plan (not stored in this repo)`). Compare failing test IDs and counts; any new failure is a regression.
- The translation gate is `python scripts/check-translations.py --quiet` and must report 54 locale folders with 0 problems.

### Review Focus

- TalkBack must discover one state-correct Send/Stop action with the correct role, name, enabled state, and 48dp target, while the model chip keeps its compact visual and secondary Chat controls remain reachable — pinned by `ChatAccessibilityTest.sendStateSemanticsAndTargets`, `ChatAccessibilityTest.modelChipVisualIsCompactAndTargetIs48dp`, and `ChatAccessibilityTest.stepsAndMentionTargetsAre48dp`.
- A second send, a newly added attachment, a document-only message, or a voice send must not be deduplicated as the first message or cleared by its completion — pinned by `ComposerConcurrencyTest.acceptedKeepsNewAttachmentsAndDedupeIncludesDocsAndVoice`.
- Undo must not overwrite a newer edit, invoke after expiry, or dismiss a newer notice — pinned by `AppNoticeTest.staleActionCannotDismissNewerNotice`, `AppNoticeTest.expiredNoticeCannotInvokeAction`, and `DestructiveUndoTest.completionUndoRejectsConcurrentEdit`.
- Long-history navigation must never compose more than 120 messages, must report its real position, and must make the first page reachable without loading the whole chat — pinned by `ChatHistoryTest.windowNeverExceeds120AndBeginningShowsFirstPage`.
- A narrow locale, long label, failed load, or missing screenshot must remain readable and recoverable rather than showing raw English or a dead end — pinned by `SharedI18nTest.auditedLiteralsAreGone`, `RecoverableStatesTest.errorStateOffersRetryDetailsDismiss`, and `ChatActionsTest.fileShareAndFullScreenshotAndErrorRecovery`.

---

### Decisions to veto

- D7: Regenerate keeps the existing answer and sends the preceding user message again; flip with “Replace the old answer in place and define how its id, quotes, and branch history are rewritten.”
- D8: History search returns the first 50 matching messages; flip with “Return every match and accept the unbounded CPU/memory cost.”
- D10: A tall screenshot opens the existing full-screen pinch/pan viewer instead of adding a crop editor; flip with “Add an actual crop interaction and persist the cropped result.”
- D11: Screen-run deletion is treated as irreversible and requires `ConfirmSheet`; flip with “Add a durable trash/restore format for run folders before offering undo.”
- D15: Notification-history deletion uses `ConfirmSheet` because no durable or bounded exact snapshot exists; flip with “Add a durable backup or a bounded exact snapshot and 10-second undo.”

- **D9:** Keep “Beginning” bounded to messages 1–120; flip with “Change the beginning window to <n> messages and update the bounded-history tests.”

### 1. Context

The audit identifies cross-cutting failures rather than a new screen: inaccessible primary actions, errors without recovery, one-tap deletion, hardcoded English, and Chat polish that still exposes hidden state (`docs/ui-ux-audit.md:384-469`). The remediation roadmap makes Shared Foundations the prerequisite for every later workstream (`docs/plans/ui-ux-audit-remediation-2026-11-25.md:62-66,123-135`).

| Current surface | Evidence | Consequence |
|---|---|---|
| `ChoiceCard` and `MorphIconButton` have no explicit selection semantics; `MorphIconButton` accepts a caller-supplied size below 48dp. | `app/src/main/java/com/past9/phoneaos/ui/Sheets.kt:326-337`; `ui/Components.kt:163-175` | Shared controls cannot guarantee role/state/target behavior. |
| `EmptyState` has no action slot and there is no shared `ErrorState`. | `ui/Components.kt:209-218`; searched `fun ErrorState` under `app/src/main/java/com/past9/phoneaos/ui` with no match | Empty and failed states cannot offer a consistent next action. |
| `AppNoticeHost` invokes the action before dismissal, has no exception boundary, and only the text is visible to accessibility. | `ui/Sheets.kt:218-269` | A throwing or stale undo can crash, fire after expiry, or affect a newer notice. |
| `ComposerBox.accepted` clears every document, and the send dedupe key omits documents and voice mode. | `ui/Composer.kt:60-74,154-191` | Attachments added during an in-flight send are lost; valid sends can be suppressed. |
| The main Chat draws a tail window but has no explicit window object, position, beginning shortcut, or history search. | `ui/screens/Chat.kt:156-157,246-265,351-361` | The 120-message bound is hard to reason about and old history is awkward to reach. |
| Send is a 44dp `Box` with `pointerInput` and no click semantics; the model chip is a 32dp clickable row. | `ui/screens/Chat.kt:1403-1450,1452-1465` | TalkBack cannot send, stop, or switch models reliably. |
| Chat errors are plain text, suggestions send immediately, responses have no actions, files lack Share, and tall screenshots are cropped without a full-view action. | `ui/screens/Chat.kt:497-529,700-715,845-857,1055-1103,1135-1142` | The audited P2 follow-ups remain reproducible. |
| Destructive callbacks execute directly across notifications, runtime, connections, profiles, helpers, screen runs, origins, wake word, watch, memory, places, and routines. | `MainActivity.kt:753-764,825-831,1032-1069,1096-1152,1209`; `ui/screens/Profile.kt:109-122`; `ui/screens/ScreenRunsSheets.kt:126-163` | A mistaken tap can delete data or stop work with no safeguard. |
| Hardcoded English remains in the audited shared files, and `relativeTime` embeds English outside resources. | `docs/ui-ux-audit.md:450-457`; `ui/Components.kt:227-243`; `ui/Composer.kt:168-188`; `ui/ComposerPhotos.kt:75-87` | Locale switching leaks English and accessibility descriptions. |
| The existing test stack already covers Compose semantics, screenshots, Room, and translations. | `app/src/test/java/com/past9/phoneaos/ChatHeaderAndComposerTest.kt:49-125`; `CameraAttachmentsTest.kt:109-220`; `TaskPresentationTest.kt:81-94`; `TranslationsCheckTest.kt:8-28` | The work can be pinned with current JUnit4/Robolectric/Roborazzi conventions. |

### 2. Goal and Non-Goals

#### Goal

- Shared controls expose correct semantics and 48dp targets without bloating every visual.
- Empty and error states preserve user work and offer retry, detail, dismiss, or a valid next action.
- Every audited destructive action is either conflict-safe and undoable for 10 seconds or explicitly confirmed before execution.
- The audited shared strings, accessibility descriptions, relative times, units, statuses, and call titles are resource-backed and locale-safe.
- Chat/Composer send, attachment, history, search, response, file, screenshot, suggestion, and error behaviors match the closed product defaults.

#### Non-Goals

- Redesigning the delivered chat header, composer surface, model-chip placement, attach sheet, drawer/back rule, or `ui/Loads.kt`.
- Changing ModelPicker behavior, Home limits, ProjectChat message kinds/model access/search/paging, or any other workstream-owned product behavior.
- Adding a crop editor, media player, remote approval protocol, Room migration, new permission, or new dependency.
- Re-implementing existing confirmations for Tasks, Machines, Person deletion, Settings reset, Link, or ProjectChat new chat.
- Implementing any project source, resource, schema, config, or test change in this planning session.

### 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| D1 | Shared accessibility lives in `ChoiceCard`, `MorphIconButton`, and the Chat/Composer controls rather than a global zero-minimum override. | evidence `ui/Sheets.kt:326-337`; `ui/Components.kt:163-175`; `ui/screens/Chat.kt:1413-1450` | Set `LocalMinimumInteractiveComponentSize` to zero and fix visuals later. | A local 48dp target preserves accessibility without changing unrelated screens. |
| D2 | Add optional `EmptyState.action` and a new `ErrorState` with inline detail, Retry, and Dismiss. | judgment | Add separate empty/error composables per screen. | One tested primitive prevents later workstreams from inventing incompatible recovery UI. |
| D3 | Represent Composer failures as `ComposerFailure(summaryRes, detail)` until UI composition. | judgment | Keep English strings in `ComposerBox` and translate at each caller. | Resource ids keep non-composable send logic localizable and make the retained state explicit. |
| D4 | `AppNotice.dismiss(id)` returns whether it cleared the matching notice; the host dismisses before invoking the action and catches action failures. | judgment | Invoke first, then dismiss; let callbacks catch their own failures. | This makes stale, expired, replaced, and throwing actions safe by construction. |
| D5 | Reversible actions use a 10-second `AppNotice` undo; irreversible actions use `ConfirmSheet`. | evidence `ui/Sheets.kt:218-269`; `docs/plans/history/backlog-2026-11-24.md` | Confirm every deletion or use undo for external effects. | Matches the closed product contract and never fakes undo for work already done outside the app. |
| D6 | Completion undo compares the full expected mutated row, not only `status == "done"`. | evidence `ui/TaskPresentation.kt:85-90`; `MainActivity.kt:624-637` | Keep the status-only guard. | A concurrent edit that leaves the task done must not be overwritten. |
| D7 | Regenerate keeps the old answer and sends the preceding user message again. | default — vetoable | Delete/replace the old answer and rewrite branch/quote history. | Non-destructive regeneration is implementable without schema or history rewrites. |
| D8 | History search is debounced 150ms, runs off the main thread, and returns at most 50 matches. | default — vetoable | Search synchronously over all items or return every match. | Bounded work keeps a long chat responsive; the cap is disclosed in the UI. |
| D9 | “Beginning” shows messages 1–120 and does not compose the full history. | default — vetoable | Scroll to index 0 after expanding the window to all items. | Preserves the explicit 120-message composition bound. |
| D10 | Tall screenshots use the existing full-screen pinch/pan viewer with a visible “View full screenshot” action. | default — vetoable | Add a stateful crop editor and output file. | Makes the cropped area reachable without a new editing feature or storage contract. |
| D11 | Screen-run folders are deleted irreversibly and therefore use `ConfirmSheet` for one or all runs. | default — vetoable | Implement a durable trash folder and 10-second restore. | `ScreenRuns.delete` recursively removes files immediately (`screen/ScreenRuns.kt:85-86`); no restore format exists. |
| D12 | ProjectChat remains outside this plan except for consuming shared Composer behavior. | evidence `docs/plans/ui-ux-audit-remediation-2026-11-25.md:364-365` | Add ProjectChat model access and search here. | The roadmap assigns those behaviors to the Onboarding/Remote/Project workstream. |
| D13 | No Room schema or DAO changes in this annex (Appendix B Task A1 owns the 5-to-6 migration); use existing insert/update/upsert methods for exact local restore. | judgment | Add version columns, undo tables, or new queries. | Existing rows already carry ids and timestamps; snapshots can be compared without persistence. |
| D14 | Full-suite success means no new failures beyond the exact 25-test environmental baseline. | evidence `user-confirmed 2026-11-25 (delivered before this plan; not stored in this repo)` | Require a zero-failure suite on this machine. | The baseline is documented and unrelated; new failures still block delivery. |
| D15 | Notification-history deletion uses `ConfirmSheet`, not snapshot undo. | default — vetoable | Capture every package row and offer undo. | The table keeps a rolling week rather than a hard row cap (`system/NotificationReader.kt:16-18,58`); an exact snapshot would be an unbounded read. |

### 4. Architecture

```mermaid
flowchart TD
    A[Shared Components and Sheets] --> B[Composer state and actions]
    A --> C[Chat history and response UI]
    D[Localized resources] --> B & C
    E[AppNotice and exact snapshots] --> F[Reversible destructive actions]
    G[ConfirmSheet] --> H[Irreversible destructive actions]
    B --> I[MainActivity callbacks]
    C --> I
    F --> I
    H --> I
    I --> J[Room / ProfileStore / WakeWordStore / existing remote DataOps]
```

| File/group | Single responsibility after this plan |
|---|---|
| `ui/Components.kt` | Accessible shared controls, optional empty action, `ErrorState`, localized relative time and size formatting. |
| `ui/Sheets.kt` | Accessible choice semantics and one exception-safe, expiry-safe `AppNotice` host. |
| `ui/Composer.kt` | Explicit send failure state, structural revision, exact attachment/document snapshots, dedupe and acceptance. |
| `ui/ComposerPhotos.kt` | Localized photo semantics, 48dp remove/retry targets, off-main thumbnail decode. |
| `ui/screens/Chat.kt` | State-correct Send/Stop, bounded history window/search, suggestions, timestamps, response/file/screenshot/error actions. |
| `ui/screens/LiveCallParts.kt` and `voice/CallCore.kt` | Structured call facts rendered with localized plurals instead of English string replacement. |
| `MainActivity.kt` | User-action callbacks, exact undo snapshots, confirmation state, and linked-mode-safe writes. |
| `remote/DataOps.kt` | Restore existing memory/routine rows through the same local/remote path as other edits. |
| `data/Profiles.kt`, `wakeword/WakeWordStore.kt` | Narrow restore methods; no schema or persisted undo log. `data/Db.kt` remains unchanged. |
| Audited destructive screens | Initiate undo or `ConfirmSheet`; do not own parallel notice/dialog primitives. |
| `res/values/strings_more.xml` and every `values-*/strings_more.xml` | Exact new shared keys and reviewed translations. |

### 5. Contracts

#### 5.1 Shared UI

```kotlin
@Composable
fun EmptyState(
    title: String,
    line: String,
    modifier: Modifier = Modifier,
    shape: RoundedPolygon = MaterialShapes.Clover4Leaf,
    action: (@Composable () -> Unit)? = null,
)

@Composable
fun ErrorState(
    title: String,
    line: String,
    modifier: Modifier = Modifier,
    shape: RoundedPolygon = MaterialShapes.Clover4Leaf,
    detail: String? = null,
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
)

@Composable
fun humanSize(bytes: Long): String
```

- `EmptyState.action` is invoked after the explanatory text and is omitted entirely when null.
- `ErrorState` shows a Details button only when `detail` is nonblank; `showDetail` is `rememberSaveable(title, line, detail)` and toggles inline selectable text in a `heightIn(max = 240.dp).verticalScroll` container. Actions use a wrapping `FlowRow` of 48dp buttons. Retry is the primary action when present. Dismiss is secondary and hides only the local error presentation.
- `ChoiceCard` keeps its current signature and adds `Role.Button`, `selected`, merged descendants, and a minimum 48dp target.
- `MorphIconButton` keeps its signature and compact inner visual, but its clickable outer node is at least 48dp in both dimensions.
- `relativeTime(ms, now)` is removed. UI uses `relativeTimeL`; non-composable callers pass an already localized time string.

#### 5.2 Notices

```kotlin
data class Notice(
    val id: Long,
    val text: String,
    val action: String? = null,
    val onAction: (() -> Unit)? = null,
    val durationMs: Long = 4_000,
)

fun dismiss(id: Long): Boolean
```

- `AppNotice.say(text, action, durationMs = 10_000, onAction)` remains the undo entry point.
- `AppNotice.dismiss(id)` uses `MutableStateFlow.compareAndSet` so only one caller can clear a matching id.
- `AppNoticeHost` exposes the notice as a polite live region, dismisses the exact id before running `onAction`, ignores a stale click, catches action exceptions, and replaces the notice with `ui_action_failed` on failure.
- The existing id-checked expiry timer remains; an exit animation may not make an expired action invokable.

#### 5.3 Composer

```kotlin
data class ComposerFailure(@StringRes val summary: Int, val detail: String? = null) {
    fun text(context: Context): String
}

data class DocSnapshot(
    val name: String,
    val text: Pair<String, List<String>>,
    val filePath: String?,
)

data class PhotoRemoval(val path: String, val index: Int, val revision: Long)
data class DocRemoval(
    val snapshot: DocSnapshot,
    val index: Int,
    val revision: Long,
)

class ComposerBox {
    var revision: Long = 0L
    var failed: ComposerFailure? = null
    fun tryBeginSend(key: String): Boolean
    fun finishSend(key: String)
    fun accepted(words: String, pics: List<String>, docs: List<DocSnapshot>)
    fun removePhoto(path: String): PhotoRemoval?
    fun restorePhoto(snapshot: PhotoRemoval): Boolean
    fun removeDoc(name: String): DocRemoval?
    fun restoreDoc(snapshot: DocRemoval): Boolean
}
```

- `revision` changes on every attachment/document structural mutation and on `accepted`; typing does not change it. Removal snapshots store the post-removal revision so an immediate undo can match it.
- `accepted` removes only the accepted photo paths and document snapshots whose current name/text/file path still match. A new or replaced document with the same name remains.
- Restore succeeds only when the captured revision is still current and the item is absent; otherwise it returns false and the caller announces `ui_undo_conflict`.
- `ComposerFailure.text(context)` returns the localized summary and appends nonblank detail on a new line; callers never format the resource id themselves.
- `composerActionsFor` gains `context: Context`, changes `onFailed` to `(ComposerFailure) -> Unit`, captures the exact document snapshots/files, and includes voice mode in its in-flight key:

```kotlin
val docKey = docs.sortedBy { it.name }.joinToString("|") {
    "${it.name}\u0001${it.filePath}\u0001${it.text.first.hashCode()}"
}
val key = listOf(
    words.trim(),
    pics.sorted().joinToString("|"),
    docKey,
    voice.toString(),
).joinToString("\u0000")
```

- In-flight dedupe lives on `ComposerBox`, not in a recomposition-local closure: `tryBeginSend` accepts one key and `finishSend` releases only that key in `finally`.
- Retry preserves the original words, photos, documents, voice mode, and dictation take.
- `MessageComposer` gains `focusRequest: FocusRequester? = null`; the main Chat uses it to focus a prefilled suggestion.

#### 5.4 Chat

```kotlin
data class ChatActions(
    // existing fields...
    val onSuggest: (String) -> Unit = {},
    val onCopyResponse: ((ChatItem) -> Unit)? = null,
    val onShareResponse: ((ChatItem) -> Unit)? = null,
    val onRegenerateResponse: ((ChatItem) -> Unit)? = null,
    val onRetryTurn: ((ChatItem) -> Unit)? = null,
)

data class ChatWindow(val start: Int, val endExclusive: Int) {
    fun earlier(page: Int = CHAT_PAGE): ChatWindow
    fun later(total: Int, page: Int = CHAT_PAGE): ChatWindow
    fun beginning(total: Int, page: Int = CHAT_PAGE): ChatWindow
    fun latest(total: Int, page: Int = CHAT_PAGE): ChatWindow
    fun around(index: Int, total: Int, page: Int = CHAT_PAGE): ChatWindow
}

data class ChatHistoryPosition(val first: Int, val last: Int, val total: Int)
fun chatHistoryPosition(total: Int, window: ChatWindow): ChatHistoryPosition
```

- Every `ChatWindow` is clamped to `0 <= start <= endExclusive <= total` and `endExclusive - start <= CHAT_PAGE`; an empty chat is exactly `0..0`.
- Initial placement uses the unread message as the anchor when one exists; otherwise it uses `latest(total)`.
- Earlier/Later move by one page. Beginning is `0..min(total,120)`. Latest is `max(0,total-120)..total`.
- `around(index,total,page)` uses `start = (index - page/2).coerceIn(0, max(0,total-page))` and `end = min(total,start+page)`; `earlier` ends at the old start, and `later` starts at the old end.
- `stick` is true only when `endExclusive == items.size`; an unread anchor not at the tail starts with `stick = false`. New items replace the window only while sticking; otherwise the current window stays put and the existing New-below pill counts arrivals. A user send restores `latest` and `stick = true`.
- Quote/search jump uses `around(index,total)` and sets `stick = false` unless the chosen window reaches the tail; a missing id announces `chat_message_not_loaded` instead of waiting silently.
- Search is internal to `ChatScreen`: 150ms debounce, `Dispatchers.Default`, first 50 matches, stable result keys, and a disclosed cap. `ChatTopBar` gains `onSearchHistory: () -> Unit`; its overflow is shown when search or New conversation is available.
- `ChatSearchResults` replaces the conversation while open; each stable-keyed row shows `messageTimestamp` plus the first matching line, and tapping it closes search and jumps.
- History controls use stable keys `history-earlier`, `history-position`, `history-beginning`, and `history-later`.
- `ChatActions.composerFailed` changes from `String?` to `ComposerFailure?`; `onComposerRetry` remains `(() -> Unit)?`.
- `fun regenerationPrompt(item: ChatItem, items: List<ChatItem>): ChatItem?` returns the latest earlier `kind == "user"` row. `MainActivity` computes it on `Dispatchers.Default`, then sends its text for Regenerate and turn Retry; no row is deleted or rewritten.
- Each agent message gains a 48dp overflow action labelled `chat_response_actions` when at least one response callback exists; its `ChoiceSheet` offers only the available Copy/Share/Regenerate actions. Open state is keyed by `item.id`. Copy/share success and failure use `ui_copied` and `report_share_failed`.
- `@Composable fun messageTimestamp(ms: Long, now: Long = System.currentTimeMillis()): String` shows localized time for today and localized date+time otherwise; `ui_message_time` is its accessibility description.
- File Share adds a 48dp `IconButton` beside Open, uses the existing `FileProvider` authority and `ACTION_SEND`, and reports `report_share_failed`; `FullImage` becomes `internal` so `ImageActivity` can offer the existing pinch/pan viewer.
- Suggestion selection sets `mainBox.draft`, requests `focusRequest`, then calls `LocalSoftwareKeyboardController.show()`; it never invokes Send.
- Turn errors use `ErrorState`; local dismissed error ids are held in saveable state and filtering them never deletes the underlying `ChatItem`.

#### 5.5 Restore adapters

```kotlin
// remote/DataOps.kt
fun restoreMemory(row: MemoryRow): Boolean
fun restoreRoutine(row: TriggerRow): Boolean

// data/Profiles.kt
fun restore(profile: AgentProfile, index: Int): Boolean

// wakeword/WakeWordStore.kt
fun restoreLearnedIfEmpty(phrase: String, spellings: List<List<String>>): Boolean

// ui/TaskPresentation.kt
fun undoCompletion(before: TaskRow, mutated: TaskRow, current: TaskRow?): TaskRow?
```

- Memory restore inserts the captured id only when absent; a different row with that id is a conflict. The Boolean reports local acceptance; linked RPC failures continue through the existing `RemoteSession` notice (`remote/RemoteSession.kt:728-735`).
- Routine restore returns false when a different row already owns the id; otherwise it follows `DataOps.saveRoutine`: schedule locally when unlinked, or upsert the remote row/mirror when linked.
- Profile restore reinserts the exact profile at its original index only when the id is absent.
- Wake restore succeeds only when no new learned spellings exist for the phrase.
- Completion undo succeeds only when `current == mutated`, where `mutated` is the exact row written by the completion action.

#### 5.6 Localization helper contracts

```kotlin
// voice/CallCore.kt
data class CallTitle(val seconds: Int, val messages: Int)
fun rowTitle(messages: Int, firstAt: Long, lastAt: Long): CallTitle

// ui/screens/LiveCallParts.kt
@Composable fun title(title: CallTitle, live: Boolean, hands: Int): String

// ui/ProjectSwitcher.kt
fun switcherLine(text: String, time: String): String

// remote/MeshDevices.kt
data class MeshDevice(val id: String, val name: String, val kind: String, val roles: List<String>, val lastSeen: Long, val state: State)
@Composable fun deviceLine(device: MeshDevice): String

// screen/ScreenLearned.kt
sealed interface SaveResult {
    data class Saved(val id: String, val message: String) : SaveResult
    data class Failed(val message: String) : SaveResult
}
suspend fun saveResult(
    session: ScreenSession,
    store: LearnedStore,
    apps: ScreenApps,
    blocklist: ScreenBlocklist,
    ctx: ToolContext,
    name: String,
    description: String,
    inputs: Map<String, String>,
    readOnly: Boolean,
    by: String = "agent",
    expect: String = "",
    returns: Map<String, String> = emptyMap(),
    types: Map<String, String> = emptyMap(),
    autoApprove: Boolean = false,
): SaveResult
suspend fun save(
    session: ScreenSession,
    store: LearnedStore,
    apps: ScreenApps,
    blocklist: ScreenBlocklist,
    ctx: ToolContext,
    name: String,
    description: String,
    inputs: Map<String, String>,
    readOnly: Boolean,
    by: String = "agent",
    expect: String = "",
    returns: Map<String, String> = emptyMap(),
    types: Map<String, String> = emptyMap(),
    autoApprove: Boolean = false,
): String // retained wrapper for tool callers
```

- `CallTitle` removes English/plural construction from `CallCore`; `title` composes localized call kind, duration, message count, and hand-off count.
- `MeshDevice.line` is removed; `Connections` renders kind/role/last-seen from resources and `relativeTimeL`.
- `Sensitivity` keeps stable enum names for persistence but no longer stores display `label`/`line`; `WakeWordSheet` maps all three values to resources.
- `saveResult` lets `ScreenRunsSheets` distinguish success without `startsWith("Saved")`; existing tool callers keep the string-returning `save` API.

#### 5.7 Resource contract

Add these keys to `res/values/strings_more.xml` and reviewed translations to every `values-*/strings_more.xml`. Reuse existing keys for Copy (`settings_copy`), Share (`report_share`), plain Send (`share_send`), Retry (`ui_retry`), Dismiss (`camera_dismiss`), Details (`sub_details`), Undo (`ui_undo`), Remove (`chat_remove`), and Stop (`chat_stop`).

| Group | Exact new keys and English source copy |
|---|---|
| Shared recovery/size | `ui_action_failed` = “That action didn’t work. Try again.”; `ui_undo_conflict` = “Too late to undo: that changed again.”; `ui_copied` = “Copied”; `ui_size_kb` = “%1$d KB”; `ui_size_mb` = “%.1f MB”; `ui_size_gb` = “%.1f GB”; `ui_message_time` = “Message time: %1$s”; `ui_search` = “Search”. |
| Composer | `chat_sending` = “Sending”; `chat_preparing_voice` = “Preparing your voice message”; `chat_send_timeout_words` = “That took too long to send after 11 minutes. Your words are still here.”; `chat_send_timeout_files` = “That took too long to send after 11 minutes. Your photos and files are still here.”; `chat_send_failed` = “That didn’t send. Your words and attachments are still here.”; `chat_photo_removed` = “Photo removed.”; `chat_document_removed` = “Document removed.”; `chat_voice_hint` = “Swipe up for a voice reply”; `chat_photo_to_send` = “Photo %1$d to send”; `chat_photo_retry` = “Try again”; `chat_photo_failed_retry` = “Photo %1$d did not send. Try again”; `chat_remove_photo_n` = “Remove photo %1$d”; `chat_remove_document_n` = “Remove %1$s”; `chat_send_to_n` = “Send to %1$s”. |
| Chat history/actions | `chat_history_position` = “%1$d–%2$d of %3$d”; `chat_history_beginning` = “Beginning”; `chat_history_later` = “Later messages”; `chat_history_search` = “Search history”; `chat_history_search_hint` = “Search messages”; `chat_history_search_empty` = “No messages found”; `chat_history_search_limit` = “First 50 matches”; `chat_response_actions` = “Message actions”; `chat_response_regenerate` = “Regenerate”; `chat_response_regenerated` = “Asked for a fresh answer.”; `chat_regenerate_unavailable` = “No earlier message to regenerate from.”; `chat_share_file` = “Share file”; `chat_view_full_screenshot` = “View full screenshot”; `chat_message_not_loaded` = “That message isn’t loaded.”; `chat_turn_failed` = “That turn didn’t finish.”; `chat_turn_failed_line` = “Your message is still here. Try again or dismiss this error.”; `chat_take_refining` = “Refining”; `chat_take_sent_as_heard` = “Sent as heard”. |
| Destructive safety | `settings_delete_runtime_confirm_title` = “Delete runtime data?”; `settings_delete_runtime_confirm_line` = “This removes the downloaded runtime from this phone. You can download it again later, but these files cannot be restored.”; `conn_remove_key_confirm_title` = “Remove Composio key?”; `conn_remove_key_confirm_line` = “This disconnects every app using this key. Add the key and reconnect apps to use them again.”; `conn_keep_one_confirm_title` = “Keep one %1$s account?”; `conn_keep_one_confirm_line` = “%1$d duplicate connections will be disconnected. Their profiles and rules move to the account you keep. This cannot be undone.”; `conn_keep_one_partial` = “Some duplicate accounts could not be disconnected: %1$s”; `conn_disconnect_confirm_title` = “Disconnect %1$s?”; `conn_disconnect_confirm_line` = “This account stops working for your agent and leaves its profiles. You can connect it again, but its settings are not restored.”; `profile_helper_stop_confirm_title` = “Stop and dismiss %1$s?”; `profile_helper_stop_confirm_line` = “Work already done outside this app cannot be undone.”; `screen_delete_recording_confirm_title` = “Delete this recording?”; `screen_delete_recording_confirm_line` = “The pictures and steps are removed from this phone. This cannot be undone.”; `screen_delete_all_confirm_title` = “Delete all recordings?”; `screen_delete_all_confirm_line` = “Every screen recording on this phone is removed. This cannot be undone.”; `watch_unpair_confirm_title` = “Unpair this watch?”; `watch_unpair_confirm_line` = “The watch loses its connection to this phone. Pair it again to use it.”; `notif_history_confirm_title` = “Clear notification history?”; `notif_history_confirm_line` = “All saved notifications for this app are deleted. This cannot be undone.”; `memory_forgotten` = “Memory page forgotten.”; `place_removed` = “Place and its triggers removed.”; `routine_deleted` = “Routine deleted.”; `profile_deleted` = “Profile deleted.”; `wake_forgotten` = “Learned wake word forgotten.”; `site_removed` = “Site removed from the isolated list.” |
| Assistant/Live/People/Recordings | `assist_this_app` = “this app”; `assist_role_on` = “On: the assistant shortcut opens it over any app”; `assist_role_off` = “Off: tap to make it the phone’s assistant”; `assist_guide_open` = “Tap Open Settings below, then tap Digital assistant app (some phones call it Device assistance app).”; `assist_guide_choose` = “Choose %1$s and confirm.”; `assist_guide_samsung` = “Press and hold the side button. If it opens something else, set it in Settings, Advanced features, Side button, Long press: Digital assistant.”; `assist_guide_google_power` = “Press and hold the power button. If it shows the power menu, set it in Settings, System, Gestures, Press and hold power button: Digital assistant.”; `assist_guide_google_gesture` = “With gesture navigation, swipe up from a bottom corner.”; `assist_guide_other` = “Use your phone’s assistant shortcut: on most phones, holding the power or home button, or a swipe up from a bottom corner.”; `assist_live_screen_title` = “Live sees your screen”; `assist_live_screen_line` = “While live voice is on, %1$s looks at your screen about once a second, so ‘what is this?’ is answered at once. Needs ‘read the screen’ above. Never banking or money apps.”; `assist_live_turns_title` = “How Live takes turns”; `assist_live_patience_line` = “How long it waits in silence before it answers. Takes effect on the next Live session.”; `assist_patience_quick` = “Quick”; `assist_patience_patient` = “Patient”; `assist_patience_very` = “Very patient”; `assist_wait_for_me_title` = “Wait for me”; `assist_wait_for_me_line` = “Live only listens between Tap to talk and I’m done, so it never answers before you say so.”; `assist_follow_language_title` = “Follow my language”; `assist_follow_language_line` = “Understands several languages in one sentence instead of pinning English. Off keeps English pinned.”; `chat_voice_call` = “Voice call”; `chat_live_voice` = “Live voice”; plurals `chat_call_seconds` = one “%1$d sec” / other “%1$d sec”; plurals `chat_call_minutes` = one “%1$d min” / other “%1$d min”; plurals `chat_live_handoffs` = one “%1$d hand-off” / other “%1$d hand-offs”; `chat_handed_to_agent` = “Handed to your agent: %1$s”; `chat_sent_to_agent` = “Sent to your agent”; `people_in_days` plural = one “%1$d day” / other “%1$d days”; `rec_duration_long` = “%1$d min %2$d s”; `rec_duration_short` = “%1$d s”. |
| Wake/Connections/Mesh | `wake_sensitivity_strict` = “Strict”; `wake_sensitivity_balanced` = “Balanced”; `wake_sensitivity_easy` = “Easy”; `wake_sensitivity_strict_line` = “Fewest false wake-ups. You may need to speak up.”; `wake_sensitivity_balanced_line` = “Right for most rooms.”; `wake_sensitivity_easy_line` = “Hears you from further away. Wakes by mistake more often.”; `wake_up_test_failed` = “Test failed: %1$s”; `wake_severity_critical` = “Critical”; `wake_severity_urgent` = “Urgent”; `wake_severity_heads_up` = “Heads-up”; `conn_status_failed` = “Failed”; `conn_status_expired` = “Expired”; `conn_status_unknown` = “Unknown”; `conn_device_phone` = “Phone”; `conn_device_tablet` = “Tablet”; `conn_device_server` = “Server”; `conn_device_computer` = “Computer”; `conn_device_answers` = “answers for you”; `conn_device_tools` = “its tools can be used”; `conn_device_window` = “a window onto your agent”; `conn_device_self` = “this one”; `conn_device_last_seen` = “last seen %1$s”; `conn_device_not_seen` = “not seen yet”. |

### 6. Data Flow

#### Accessible Composer action

1. `MessageComposer` derives one state from `canSend`, `sending`, `waiting`, and `working`.
2. The outer 48dp node exposes `Role.Button`, the localized state name, and `enabled`/`disabled` semantics.
3. A touch tap and an accessibility click share the same normal-tap callback: no action while waiting, Send when content exists, Stop only when empty and working, otherwise no action.
4. Swipe-up remains a separate voice path and is never invoked by an accessibility click.
5. The visible voice hint appears only while the finger lifts the Send control.

#### Send and attachment lifecycle

1. `composerActionsFor` snapshots words, photos, document names/files, voice mode, and dictation take.
2. A duplicate in-flight key is ignored; a different document set or voice mode is a different message.
3. Success calls `accepted` with the exact snapshot; concurrent additions remain.
4. Failure stores `ComposerFailure`, retains all content, and offers Retry with the original snapshot.
5. Removing a photo/document increments `revision` and offers a 10-second undo; restore rejects stale revisions.

#### Destructive action

1. The screen classifies the action as reversible or irreversible.
2. Reversible: capture exact prior state, execute the narrow mutation, then show `AppNotice` with Undo.
3. Undo: validate the current state/snapshot, restore through the owning store or `DataOps`, and announce conflict or failure without overwriting newer state.
4. Irreversible: set local confirmation state and render `ConfirmSheet`; cancellation performs no mutation; confirmation performs the action once and reports partial/external failure honestly.

#### Chat history

1. `ChatScreen` keeps a `ChatWindow` and renders only `items.subList(start,endExclusive)`.
2. The top control reports the real 1-based range and total; Earlier/Later/Beginning/Latest transition the window without changing the page size.
3. Search debounces and filters off-main, shows at most 50 results, and jumps by anchoring a 120-message window around the chosen id.
4. Quote jump uses the same window transition and reports a missing target instead of timing out silently.

### 7. Integrations and Dependencies

- **Compose Material 3:** use `minimumInteractiveComponentSize()` or an equivalent 48dp outer layout; never disable enforcement globally. Current API documentation confirms the modifier reserves the minimum interactive size.
- **Room 2.7.0:** use existing insert/update/upsert methods for exact row restore. No DAO, schema version, table, column, index, or schema JSON changes.
- **Remote `DataOps`:** memory/routine restore uses the existing local/remote branches (`remote/DataOps.kt:36-68`); no direct `linked.db` write is added.
- **Android clipboard/share:** use `ClipboardManager` and `Intent.ACTION_SEND`/chooser only from explicit user actions; no permission is required.
- **Coil/Compose imaging:** retain Coil for full-screen remote/image viewing; move local thumbnail and screenshot decoding to `Dispatchers.IO` through `rememberLoaded`/`produceState`.
- **Robolectric/Roborazzi:** new semantics tests use `createComposeRule`; changed screens are recorded in light and dark with `roborazzi.test.record=true`.
- **Translation tooling:** `scripts/check-translations.py --quiet` enforces keys, placeholders, plurals, escaping, scripts, and untranslated-English leakage.
- No new library, service, permission, repository, scheduler, or background job.

### 8. Business Rules

#### Send state

| Condition | Visible primary state | Accessibility action |
|---|---|---|
| `waiting == true` | Disabled spinner: Preparing | No click action |
| `canSend == true` | Send, even while working or another send is in flight | Send normally; never voice |
| `sending == true` | Disabled spinner: Sending | No click action |
| `working == true` | Stop | Stop |
| Otherwise | Disabled-looking Send | Disabled Send; no click action |

#### Destructive-action matrix

| Action | Policy | Exact safeguard |
|---|---|---|
| Notification app switch off | `ConfirmSheet` | Explain that all saved history for the app is deleted; cancel leaves the switch and history unchanged. |
| Runtime delete | `ConfirmSheet` | Disclose re-download and non-restorability. |
| Composio key removal | `ConfirmSheet` | Disclose all connections are lost. |
| Keep one duplicate | `ConfirmSheet` | Name app/count; move profiles/rules only after each successful disconnect; report partial failure. |
| Account disconnect | `ConfirmSheet` | Keep local account/rules if remote disconnect fails. |
| Profile delete | 10-second undo | Restore exact profile at original index if id is still absent. |
| Helper swipe/dismiss | `ConfirmSheet` | Remove destructive swipe; provide a visible Stop/Dismiss action that confirms first. |
| One/all screen-run delete | `ConfirmSheet` | Recursive file deletion is irreversible. |
| Isolated-origin removal | 10-second undo | Re-add the origin if absent and reapply browser isolation. |
| Wake-word forget | 10-second undo | Restore learned spellings only if none were added meanwhile. |
| Watch unpair | `ConfirmSheet` | Explain pairing must be repeated. |
| Memory forget | 10-second undo | `DataOps.restoreMemory` with id conflict check. |
| Place delete | 10-second undo | Restore exact place and triggers, then resync geofences. |
| Routine delete | 10-second undo | `DataOps.restoreRoutine`; reschedule locally only when unlinked. |

#### Other invariants

- A primary action has one accessible name and one behavior.
- No undo may overwrite a newer user or agent mutation.
- No irreversible action may display a fake Undo.
- Every list keeps stable keys, including search results and confirmation targets.
- Hidden limits remain unchanged and are disclosed where they affect user data.
- Locale-sensitive casing uses `Locale.getDefault()`, never locale-invariant `uppercase()`/`lowercase()` for display.

### 9. Error Handling

| Failure | Required behavior |
|---|---|
| Notice action throws | Dismiss the stale notice first, catch the exception, show `ui_action_failed`; never crash. |
| Notice expires or is replaced | `dismiss(id)` returns false; the old action cannot run or clear the newer notice. |
| Undo snapshot conflicts | Do not mutate; show `ui_undo_conflict`. |
| Send timeout | Store `chat_send_timeout_words` or `chat_send_timeout_files`; retain content; Retry uses the original snapshot. |
| Send exception | Store `chat_send_failed` plus non-secret detail; retain content; Retry remains available. |
| History search failure/no match | Show `chat_history_search_empty`; keep the query and conversation intact. |
| Quote target missing | Show `chat_message_not_loaded`; do not wait silently. |
| Chat turn error | Render `ErrorState` with Retry, Details, and Dismiss; Dismiss hides the local row only and does not delete history. |
| Screenshot decode/load failure | Show loading until decode completes, then the existing unavailable message on failure; full-screen action is offered only for a valid bitmap. |
| External disconnect failure | Keep the local account, profiles, and rules; show the localized error and refresh. |
| Keep-one partial failure | Keep failed duplicates, move only successful ones, and show `conn_keep_one_partial`. |
| Runtime/screen/watch deletion failure | Keep the confirmation state closed only after the attempt; show a localized notice and preserve remaining data. |

No catch block may convert failure into a silent empty success. `CancellationException` is always rethrown.

### 10. Security

- Undo snapshots live in memory for at most 10 seconds and are never persisted or logged.
- Notification text, memory bodies, profile membership, and pairing data are not included in logs or crash messages.
- Clipboard and share actions are user-initiated and expose only the selected message/file.
- Confirmation copy names the affected scope but never includes API keys, OAuth tokens, SSH private keys, pairing secrets, or full approval payloads.
- Remote mutations continue through `DataOps` or existing versioned RPCs; this plan adds no direct `linked.db` write.
- No new permission, exported component, network endpoint, or secret store is introduced.

### 11. Performance

- Chat renders at most 120 `ChatItem`s at once; search returns at most 50 rows and runs off-main after a 150ms debounce.
- Search and history filtering are keyed on their real inputs and never repeated inside `items()`.
- Composer photo thumbnails and screenshot bitmaps decode off-main and are cached by path/size.
- Undo captures only the affected row or bounded place triggers; notification history is confirmed rather than read into an unbounded snapshot.
- `AppNoticeHost` keeps one id-keyed timer; replacing a notice cancels the previous effect.
- No new Paging3 dependency, full-history composition, unbounded search result, or synchronous disk/Binder work is added.

### 12. Observability

- User-visible outcomes cover save, delete, restore, conflict, send failure, retry, share failure, and partial disconnect.
- Semantic tests assert live-region announcement, role, selected/enabled state, and action labels rather than only screenshots.
- Unexpected exceptions continue through the existing crash recorder; no sensitive payload is logged.
- Device QA records route, action, accessibility node/state, and resulting persisted state for Send/Stop, undo, confirmation, history, and search.
- No telemetry or server-side reporting is added.

### 13. Migrations

None. No Room schema/version/table/column/index change, no settings-key rename, no data backfill, and no remote protocol change. `app/schemas/com.past9.phoneaos.data.AppDb/` remains untouched. The only persistence additions are existing-row insert/upsert calls. Rollback is unnecessary because no on-disk format changes; UI changes are reversible through the existing source history.

### 14. Implementation Steps

#### Task B1: Accessible shared controls

- **What:** Add explicit selection/button semantics and guaranteed 48dp targets to `ChoiceCard` and `MorphIconButton` while preserving compact visuals.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/Sheets.kt`, `app/src/main/java/com/past9/phoneaos/ui/Components.kt`, `app/src/test/java/com/past9/phoneaos/SharedComponentsTest.kt`, relevant Roborazzi shot tests.
- **How:** Add `Role.Button`/`selected`/merged semantics to `ChoiceCard`; give `MorphIconButton` a 48dp clickable outer box with the existing visual centered inside; use `minimumInteractiveComponentSize()` where the platform control does not already guarantee it.
- **Why:** Later workstreams inherit one accessible contract instead of repeating screen-specific fixes.
- **Dependencies/Impacts:** None. Existing callers keep their signatures; screenshots may show transparent target space but no visual redesign.
- **Validation:** New semantics/target tests and existing shared-component screenshots pass in light and dark.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/Sheets.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/Components.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/SharedComponentsTest.kt`
- **Interfaces:**
  - Consumes: existing `ChoiceCard` and `MorphIconButton` signatures.
  - Produces: same signatures with guaranteed semantics and target bounds.

- [ ] **Step 1: Write failing shared-control tests**
  - `choiceCardExposesSelectedRoleAnd48dpTarget`: selected and unselected nodes expose `Role.Button` and `Selected`; both bounds are at least 48dp.
  - `morphIconButtonKeepsCompactVisualAnd48dpTarget`: a 32dp requested visual remains centered while the clickable node is at least 48dp.

- [ ] **Step 2: Run the tests and verify they fail**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.SharedComponentsTest"`
  - Expected: FAIL because explicit selection semantics and guaranteed target bounds do not exist.

- [ ] **Step 3: Implement the shared semantics and target wrapper**
  - Change only `ChoiceCard` and `MorphIconButton`; do not alter colors, shapes, spacing, or callers. `EmptyState.action` belongs to Task B2.

- [ ] **Step 4: Run the tests and verify they pass**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.SharedComponentsTest"`
  - Expected: PASS.

- [ ] **Step 5: Re-record and inspect affected shared screenshots**
  - Run the existing shared/choice/card shot suites with `roborazzi.test.record=true`; inspect light and dark outputs for unchanged visuals and no overlap.

- [ ] **Step 6: Commit**
  - `git commit -m "UI: make shared controls accessible"`

#### Task B2: Recoverable states and safe notices

- **What:** Add `ErrorState`, optional empty-state action behavior, and an exception-safe, expiry-safe, accessible `AppNoticeHost`.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/Components.kt`, `app/src/main/java/com/past9/phoneaos/ui/Sheets.kt`, `app/src/test/java/com/past9/phoneaos/RecoverableStatesTest.kt`, `app/src/test/java/com/past9/phoneaos/AppNoticeTest.kt`.
- **How:** Implement the §5.1/§5.2 contracts; Details toggles inline text, Retry is primary, Dismiss is secondary; the notice host uses a polite live region and `dismiss(id)` before action invocation.
- **Why:** Errors must preserve work and offer a way forward, and undo must be safe under replacement, expiry, and callback failure.
- **Dependencies/Impacts:** Task B1 target conventions. Existing `AppNotice.say` callers keep compiling; `dismiss` return value may be ignored.
- **Validation:** Recovery and notice tests pass; existing notice/habit/new-chat tests still pass; screenshots show the new states.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/Components.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/Sheets.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/RecoverableStatesTest.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/AppNoticeTest.kt`
- **Interfaces:**
  - Consumes: B1 48dp conventions; existing `AppNotice.current`.
  - Produces: `ErrorState`, `EmptyState.action`, `AppNotice.dismiss(id): Boolean`.

- [ ] **Step 1: Write failing recovery and notice tests**
  - `errorStateOffersRetryDetailsDismiss`: title/line remain visible; Details toggles detail; Retry and Dismiss invoke once and have 48dp targets.
  - `emptyStateWithoutActionRemainsUnchanged`: no action means no extra semantics node.
  - `actionDismissesBeforeRunningAndAnnounces`: inside `onAction`, `AppNotice.current.value` is null; the host exposes a polite live region.
  - `staleActionCannotDismissNewerNotice`: click action A, replace it with B, then invoke A’s captured callback; B remains.
  - `expiredNoticeCannotInvokeAction`: advance past `durationMs`; invoking the rendered action does nothing.
  - `actionFailureShowsLocalizedNotice`: a throwing action yields `ui_action_failed` and no crash.

- [ ] **Step 2: Run the tests and verify they fail**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.RecoverableStatesTest" --tests "com.past9.phoneaos.AppNoticeTest"`
  - Expected: FAIL because `ErrorState`, action slot, and safe host behavior are absent.

- [ ] **Step 3: Implement `ErrorState` and the empty action slot**
  - Use existing Details/Retry/Dismiss resources from §5.7; keep detail selectable and local.

- [ ] **Step 4: Implement id-checked notice dismissal and safe action handling**
  - Add the live region, `dismiss(id): Boolean`, dismiss-before-action ordering, and exception boundary; preserve the existing duration timer.

- [ ] **Step 5: Run targeted and existing undo tests**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.RecoverableStatesTest" --tests "com.past9.phoneaos.AppNoticeTest" --tests "com.past9.phoneaos.HabitsBehaviourTest" --tests "com.past9.phoneaos.NewChatTest"`
  - Expected: PASS.

- [ ] **Step 6: Capture the new error/notice states in light and dark, then commit**
  - `git commit -m "UI: add recoverable states and safe notices"`

#### Task B3: Localize audited shared surfaces

- **What:** Add the full shared resource set, localize the audited non-Chat surfaces, and establish localized formatting helpers; Task B5 migrates Chat/Composer literals to these resources.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/Components.kt`, `app/src/main/java/com/past9/phoneaos/ui/ProjectSwitcher.kt`, `app/src/main/java/com/past9/phoneaos/remote/MeshDevices.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/AssistantSheet.kt`, `app/src/main/java/com/past9/phoneaos/assist/AssistRole.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/LiveCallParts.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Voice.kt`, `app/src/main/java/com/past9/phoneaos/voice/CallCore.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/People.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Recordings.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/ScreenRunsSheets.kt`, `app/src/main/java/com/past9/phoneaos/screen/ScreenLearned.kt`, `app/src/main/java/com/past9/phoneaos/wakeword/WakeDetector.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/WakeWordSheet.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/WakeupsSheet.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt`, every locale `app/src/main/res/values-*/strings_more.xml`, and `app/src/test/java/com/past9/phoneaos/SharedI18nTest.kt`.
- **How:** Add the exact §5.7 keys, replace each B3-owned audited literal, make call titles structured data, map wake sensitivity/status enums at the UI boundary, replace `Â·` with ` · `, and use `uppercase(Locale.getDefault())` only where all-caps styling is intentional.
- **Why:** Locale switching must not leak English, raw enum names, corrupted separators, or inaccessible English descriptions.
- **Dependencies/Impacts:** Task B2 resources for recovery. `CallCore.rowTitle` and `switcherLine` signatures change as specified; `Voice.kt`, the `Chat.kt` call-title call site, and `RunningListTest` update together. No tool prompt changes.
- **Validation:** Source guard, locale-format tests, screenshot suites, and `python scripts/check-translations.py --quiet` pass.
- **Files:**
  - Modify: all files listed above.
  - Test: `app/src/test/java/com/past9/phoneaos/SharedI18nTest.kt`
  - Modify: `app/src/test/java/com/past9/phoneaos/RunningListTest.kt` for the new `switcherLine` time parameter.
- **Interfaces:**
  - Consumes: B2 recovery resources and existing locale infrastructure.
  - Produces: the §5.7 resource set, localized `callTitle`, `switcherLine(text,time)`, `deviceLine`, `humanSize`, and resource-backed sensitivity/status labels for B5.

- [ ] **Step 1: Add the exact resource keys and write failing i18n tests**
  - `auditedLiteralsAreGone`: scan the B3-owned files for the audited literals, raw `relativeTime(`, `Â·`, `startsWith("Saved")`, and locale-invariant display casing; expect no matches. Task B5 extends this test to `Composer.kt`, `ComposerPhotos.kt`, and `Chat.kt`.
  - `relativeTimeUsesResourcesAndLocaleCasing`: `relativeTimeL` returns resource text for fixed timestamps; display uppercase uses the current locale.
  - `callTitleAndSensitivityUseResources`: call duration/messages/hand-offs and all three sensitivity labels/lines resolve resources and plurals.
  - `newStringKeysMatchAllLocales`: every §5.7 key exists in all locale folders with matching placeholders.

- [ ] **Step 2: Run the tests and translation gate and verify they fail**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.SharedI18nTest"`
  - Run: `python scripts/check-translations.py --quiet`
  - Expected: FAIL for missing keys/old literals.

- [ ] **Step 3: Implement shared formatting and remove raw relative time**
  - Delete `relativeTime`; make `ProjectSwitcher` pass `relativeTimeL`; make `Connections` render `MeshDevice` state/last-seen from structured fields and resources; add `humanSize`.

- [ ] **Step 4: Localize Assistant, Live, People, Recordings, ScreenRuns, Wake, and Connections**
  - Replace the exact audited literals with §5.7 resources; introduce `CallCore.CallTitle(seconds,messages)` and composable `LiveCallParts.title`; map `Sensitivity`, wake severity, and connection statuses in UI.
  - Replace `ScreenRunsSheets`’ `startsWith("Saved")` with a typed `ScreenLearned.SaveResult` while retaining the existing string-returning `save` wrapper for tool callers.

- [ ] **Step 5: Fix Settings separators and locale-safe display casing**
  - Replace all `Â·` with ` · `; use `Locale.getDefault()` in shared all-caps labels, Settings model/problem labels, and Connections `prettySlug`/initial rendering.

- [ ] **Step 6: Run targeted tests, screenshots, and the translation gate**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.SharedI18nTest" --tests "com.past9.phoneaos.RunningListTest" --tests "com.past9.phoneaos.I18nShotsTest"`
  - Run: `python scripts/check-translations.py --quiet`
  - Expected: PASS; 54 locale folders, 0 problems.

- [ ] **Step 7: Commit**
  - `git commit -m "UI: localize shared foundations"`

#### Task B4: Destructive-action safety

- **What:** Make every audited destructive action outside Composer attachment removal conflict-safe undo or explicit confirmation, and prevent partial external failures from being reported as success.
- **Where:** `app/src/main/java/com/past9/phoneaos/MainActivity.kt`, `app/src/main/java/com/past9/phoneaos/remote/DataOps.kt`, `app/src/main/java/com/past9/phoneaos/data/Profiles.kt`, `app/src/main/java/com/past9/phoneaos/wakeword/WakeWordStore.kt`, `app/src/main/java/com/past9/phoneaos/ui/TaskPresentation.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Notifications.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Profiles.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Profile.kt`, `app/src/main/java/com/past9/phoneaos/ui/Helpers.kt`, `app/src/main/java/com/past9/phoneaos/remote/LiveCardsUi.kt`, `app/src/main/java/com/past9/phoneaos/remote/RunningListUi.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/ScreenRunsSheets.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/BrowserSheet.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/WakeWordSheet.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/WatchPair.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Memory.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Places.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Routines.kt`, and new destructive tests.
- **How:** Add the narrow restore adapters in §5.5, capture exact snapshots in `MainActivity`, wire the §8 matrix, replace helper swipe dismissal and the helper sheet’s direct Stop action with visible confirmed actions, and use `ConfirmSheet` for notification history/runtime/key/keep-one/disconnect/helper/screen-run/watch actions.
- **Why:** A mistaken tap must not silently destroy data or stop work, and undo must never overwrite a newer mutation.
- **Dependencies/Impacts:** Task B2 safe notices and Task B3 confirmation strings. Existing Tasks/Machines/Person/Settings-reset/Link/ProjectChat confirmations remain unchanged. Linked writes use `DataOps`.
- **Validation:** Restore/confirmation tests, existing profile/place/screen/watch tests, and full-suite baseline comparison pass.
- **Files:**
  - Modify: all files listed above.
  - Test: `app/src/test/java/com/past9/phoneaos/DestructiveUndoTest.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/DestructiveConfirmationTest.kt`
- **Interfaces:**
  - Consumes: B2 `AppNotice`; B3 strings; existing stores/DataOps.
  - Produces: §5.5 restore methods and exact completion-undo signature.

- [ ] **Step 1: Write failing restore and completion-undo tests**
  - `completionUndoRejectsConcurrentEdit`: exact `mutated` restores `before`; any field/status/timestamp change returns null.
  - `completionFailureDoesNotOfferUndo`: a failed completion write shows the existing failure notice and no Undo action.
  - `memoryRoutineProfileAndPlaceRestoreExactSnapshots`: ids, fields, order, triggers, and local scheduling survive restore; an id collision returns conflict.
  - `wakeAndOriginUndoAreConflictSafe`: new learned spellings or an already-restored origin rejects or no-ops without erasing newer state.

- [ ] **Step 2: Run the tests and verify they fail**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.DestructiveUndoTest" --tests "com.past9.phoneaos.TaskPresentationTest"`
  - Expected: FAIL because restore adapters and exact completion token are absent.

- [ ] **Step 3: Implement restore adapters and wire reversible actions**
  - Add `DataOps.restoreMemory/restoreRoutine`, `ProfileStore.restore`, `WakeWordStore.restoreLearnedIfEmpty`, and exact `undoCompletion`.
  - Wire memory, place, routine, profile, isolated origin, wake learned spellings, and completion to 10-second undo with conflict notices. Completion shows Undo only after the write succeeds. Place restore first verifies the place id and every trigger id are absent or unchanged, then inserts the exact rows and calls `Geofences.syncNow`. Composer attachment undo is implemented in Task B5.

- [ ] **Step 4: Write failing confirmation tests**
  - `irreversibleActionsRequireConfirmSheet`: notification history, runtime, key, keep-one, disconnect, local/remote helper swipe surfaces, screen-run one/all, and watch unpair do not mutate before confirmation.
  - `confirmCancelDoesNotMutate`: cancel/outside dismiss leaves data and pairing unchanged.
  - `notificationSwitchHasNameAnd48dpTarget`: the app switch exposes the app label, Switch role/state, and a 48dp target before opening confirmation.
  - `remoteDisconnectFailureKeepsAccount`: failed external disconnect preserves local account/profile/rules and shows an error.
  - `keepOneReportsPartialFailure`: successful duplicates move; failed duplicates remain and the partial message names them.

- [ ] **Step 5: Run the tests and verify they fail**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.DestructiveConfirmationTest"`
  - Expected: FAIL because direct callbacks still execute.

- [ ] **Step 6: Implement `ConfirmSheet` gates and honest external failure handling**
  - Add local confirmation state to each owning screen; a confirmation replaces the current sheet content rather than nesting another `ModalBottomSheet`. `NotificationsScreen` gives its switch a named 48dp Switch target and opens confirmation before `onToggle(pkg,false)`; `WatchPairSheet` and screen-run sheets swap their content for confirmation; `ConnectionsScreen` owns account-disconnect confirmation above `AccountSheet`.
  - Remove `SwipeToDismissBox` from local and remote helper dismissal, expose a visible 48dp Stop/Dismiss action that opens confirmation, and make `HelperSheet` replace itself with `ConfirmSheet` before Stop.
  - In `MainActivity`, only forget/move local connection state after remote success; copy a removed account’s rules to the kept account when the kept account has none, then forget the removed account; collect per-duplicate failures and refresh.

- [ ] **Step 7: Run all destructive and adjacent regression tests**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.DestructiveUndoTest" --tests "com.past9.phoneaos.DestructiveConfirmationTest" --tests "com.past9.phoneaos.TaskPresentationTest" --tests "com.past9.phoneaos.ProfilesTest" --tests "com.past9.phoneaos.PlacesScreenTest" --tests "com.past9.phoneaos.ScreenRunsSheetsTest" --tests "com.past9.phoneaos.WatchPairShotsTest"`
  - Expected: PASS.

- [ ] **Step 8: Capture confirmation states in light/dark and commit**
  - `git commit -m "UI: protect destructive actions"`

#### Task B5: Chat and Composer follow-ups

- **What:** Finish send semantics, attachment concurrency/undo, 48dp targets, bounded history/search, suggestions, timestamps, response actions, file Share, full screenshot access, and recoverable Chat errors.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/Composer.kt`, `app/src/main/java/com/past9/phoneaos/ui/ComposerPhotos.kt`, `app/src/main/java/com/past9/phoneaos/ui/Images.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt`, `app/src/main/java/com/past9/phoneaos/MainActivity.kt`, `app/src/test/java/com/past9/phoneaos/ComposerConcurrencyTest.kt`, `app/src/test/java/com/past9/phoneaos/ChatAccessibilityTest.kt`, `app/src/test/java/com/past9/phoneaos/ChatHistoryTest.kt`, `app/src/test/java/com/past9/phoneaos/ChatActionsTest.kt`, and existing Chat screenshot suites.
- **How:** Implement §5.3/§5.4; use one normal-tap callback for touch/accessibility, exact send snapshots, revision-safe undo, a `ChatWindow` state machine, off-main bounded search, a response action sheet, Android clipboard/share, and `ErrorState` for turn failures.
- **Why:** These are the remaining audited Chat P0/P2 failures and must be fixed without undoing the delivered header/composer design.
- **Dependencies/Impacts:** Tasks B1–B4. `ChatActions`, `ComposerFailure`, `composerActionsFor`, and `MainActivity` callbacks change together; B3 already changed the `CallCore`/`LiveCallParts` title contract. ProjectChat consumes the shared Composer but its owned features stay out of scope.
- **Validation:** Composer/Chat tests, existing camera/dictation/chat screenshots, full suite, and translation gate pass with no new baseline failures.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/Composer.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/ComposerPhotos.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/Images.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ComposerConcurrencyTest.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ChatAccessibilityTest.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ChatHistoryTest.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ChatActionsTest.kt`
- **Interfaces:**
  - Consumes: B1 targets, B2 `ErrorState`/notices, B3 resources, B4 undo rules.
  - Produces: §5.3 Composer contracts and §5.4 Chat window/action contracts.

- [ ] **Step 1: Write failing Composer concurrency tests**
  - `acceptedKeepsNewAttachmentsAndDedupeIncludesDocsAndVoice`: add a second photo/document during an in-flight send; acceptance leaves it. Replacing a document with the same name also remains. Same words with different docs or voice mode sends twice; an exact duplicate in flight sends once even after the Composer actions are recomposed.
  - `attachmentRemovalUndoIsRevisionSafe`: removal restores at the original index within 10 seconds; a later structural change produces `ui_undo_conflict`.
  - `failedSendKeepsWordsPhotosDocsAndRetrySnapshot`: timeout/exception retains all content and Retry sends the original snapshot once.

- [ ] **Step 2: Run Composer tests and verify they fail**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.ComposerConcurrencyTest" --tests "com.past9.phoneaos.CameraAttachmentsTest"`
  - Expected: FAIL for document clearing, incomplete dedupe, and missing undo.

- [ ] **Step 3: Implement Composer failure/revision/snapshot contracts**
  - Add `ComposerFailure`, `revision`, box-owned `tryBeginSend/finishSend`, exact `accepted`, photo/document removal snapshots, document/voice-aware dedupe, localized failure resources, and 10-second removal undo.
  - Migrate the remaining `Composer.kt`, `ComposerPhotos.kt`, and `Chat.kt` audited literals to B3 resources, use locale-safe display casing in Chat labels, and extend `SharedI18nTest.auditedLiteralsAreGone` to those files.
  - Update `ChatActions.composerFailed`, `ProjectChat`, and reply-composer call sites to the new failure type.

- [ ] **Step 4: Write failing Chat accessibility tests**
  - `sendStateSemanticsAndTargets`: waiting is a disabled Preparing spinner even with content; content+working is enabled Send; empty+working is Stop; sending is a disabled Sending spinner; idle empty is disabled Send; every interactive node is at least 48dp.
  - `accessibilityClickUsesNormalTapOnly`: semantic Send invokes `onSend`, never `onSendVoice`; repeated invocation does not double-send.
  - `modelChipVisualIsCompactAndTargetIs48dp`: the visible pill remains 32dp high while its clickable node is at least 48dp.
  - `stepsAndMentionTargetsAre48dp`: StepsRow exposes Button/expanded state and a 48dp target; MentionChip removal and MentionSent open actions are named and at least 48dp.
  - `voiceGestureIsVisible`: lifting the Send control shows `chat_voice_hint`; releasing below threshold sends normally.

- [ ] **Step 5: Run accessibility tests and verify they fail**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.ChatAccessibilityTest"`
  - Expected: FAIL because Send lacks semantics and targets are 44/32dp.

- [ ] **Step 6: Implement state-correct Composer semantics and compact 48dp targets**
  - Add a 48dp Send outer node with dynamic role/name/enabled semantics and shared normal-tap callback; use `chat_send` only when voice swipe is available and `share_send` otherwise. Retain the swipe-up voice path only when `!waiting`; show the hint while lifting; wrap the model pill in a 48dp clickable target. Key the gesture detector on `canSend/working/sending/waiting/hasVoice` and read callbacks/draft through `rememberUpdatedState` to avoid stale sends.
  - Give `StepsRow` Button/expanded semantics and a 48dp target; give `MentionChip` removal and `MentionSent` open actions 48dp targets; localize `MentionList`’s action label with `chat_send_to_n`; raise TakeMark Retry to 48dp.
  - Move `ComposerPhotos` thumbnail decode off-main and localize/raise its remove/retry targets.

- [ ] **Step 7: Write failing Chat history tests**
  - `windowNeverExceeds120AndBeginningShowsFirstPage`: 900 items yield `1–120 of 900`; Earlier/Later clamp; Beginning renders the first 120; Latest renders the last 120.
  - `unreadAndQuoteJumpStayBounded`: an old unread/quote target anchors a 120-item window and never expands beyond it.
  - `searchIsDebouncedBoundedAndJumps`: 150ms debounce, off-main filtering, at most 50 results, disclosed cap, stable keys, and selecting a result jumps to a bounded window.
  - `missingQuoteShowsRecovery`: an unknown id shows `chat_message_not_loaded`.

- [ ] **Step 8: Run history tests and verify they fail**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.ChatHistoryTest"`
  - Expected: FAIL because the current tail-window state has no explicit transitions, position, beginning, or search.

- [ ] **Step 9: Implement `ChatWindow`, history controls, and bounded search**
  - Replace the `window` integer/`Row_.Earlier` tail logic with §5.4 transitions; render position/Beginning/Later controls; add overflow Search history, debounced off-main results, and jump selection.

- [ ] **Step 10: Write failing Chat action/recovery tests**
  - `suggestionPrefillsWithoutSending`: tapping a suggestion fills and focuses the draft, opens the keyboard, and sends nothing.
  - `timestampsAreLocalized`: user and agent bubbles expose a localized time today and date+time for older messages.
  - `responseActionsCopyShareRegenerate`: the action sheet copies plain text, opens Android share, and regenerate sends the preceding user message while retaining the old answer.
  - `fileShareAndFullScreenshotAndErrorRecovery`: file Share opens a chooser; tall screenshot exposes full-screen zoom/pan; a turn error offers Retry/Details/Dismiss and preserves history.
  - `quoteJumpNeverFailsSilently`: known targets jump; missing targets announce recovery.

- [ ] **Step 11: Run action tests and verify they fail**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.ChatActionsTest"`
  - Expected: FAIL for immediate suggestion send, missing actions/timestamps/share/full-view/error recovery.

- [ ] **Step 12: Implement Chat actions and recovery UI**
  - Pass `onSuggest` from `MainActivity` to `mainBox.draft` and request focus; add timestamps and a response action sheet; wire clipboard/share/regenerate/retry callbacks.
  - Add file Share, make the full-image viewer reusable, render screenshots with `ContentScale.Fit` plus a full-view action, and decode off-main into explicit Loading/Ready/Failed state so a pending decode never claims the screenshot is gone.
  - Replace error `Notice` text with `ErrorState`; local dismiss hides only that error row.

- [ ] **Step 13: Run targeted regression and screenshot suites**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --tests "com.past9.phoneaos.ComposerConcurrencyTest" --tests "com.past9.phoneaos.ChatAccessibilityTest" --tests "com.past9.phoneaos.ChatHistoryTest" --tests "com.past9.phoneaos.ChatActionsTest" --tests "com.past9.phoneaos.ChatHeaderAndComposerTest" --tests "com.past9.phoneaos.CameraAttachmentsTest" --tests "com.past9.phoneaos.DictationSendTest" --tests "com.past9.phoneaos.ScreensTest" --tests "com.past9.phoneaos.AuditShotsTest" --tests "com.past9.phoneaos.I18nShotsTest"`
  - Expected: PASS; changed screenshots recorded and inspected in light/dark.

- [ ] **Step 14: Run full validation and commit**
  - Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest`
  - Run: `python scripts/check-translations.py --quiet`
  - Expected: no new failing test beyond the exact 25-test environmental baseline; 54 locale folders, 0 problems.
  - `git commit -m "Chat: finish accessible recoverable interactions"`

### 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| Shared semantics changes alter many screenshots | High | Medium | Keep visuals unchanged, re-record light/dark, and run shared shot suites after B1/B2. |
| A stale undo overwrites a concurrent user/agent edit | Medium | High | Exact row/revision/list snapshots and conflict notices; no status-only checks. |
| External disconnect partially succeeds | Medium | High | Per-account failure collection, local state preserved on failure, explicit partial message. |
| Chat window rewrite breaks unread/stick/quote behavior | Medium | High | Pure `ChatWindow` tests for 900 items, old unread, quote jump, earlier/later/beginning/latest. |
| Search over a very long chat drops frames | Medium | Medium | 150ms debounce, `Dispatchers.Default`, 50-result cap, no work in `items()`. |
| Localization expansion misses placeholders/plurals | High | Medium | Exact key table, all-locale additions, translation gate, source guard, narrow-locale screenshots. |
| Confirmation state leaks across sheet dismissal/rotation | Medium | Medium | Key confirmation state by target id and use `rememberSaveable` where the target is stable. |
| Parallel workstreams edit the same resource/MainActivity regions | High | Medium | Shared Foundations lands first; later plans consume these contracts and avoid duplicate primitives. |
| Full-image viewer becomes a new design inconsistency | Low | Medium | Reuse the existing pinch/pan viewer and app tokens; no new editor. |

### 16. Test Strategy

- **Unit/Robolectric:** `ChatWindow` transitions, completion token, restore conflict checks, Composer dedupe/acceptance, notice expiry/replacement, localized call/sensitivity/status formatting.
- **Compose semantics:** role, content description, selected/enabled state, live region, 48dp bounds, normal-tap vs swipe-up behavior, suggestion focus, error/empty actions.
- **Room/store integration:** exact memory/routine/profile/place restore, id conflicts, linked `DataOps` paths, geofence reschedule, wake learned-state conflict, and notification confirmation with no pre-confirmation mutation.
- **External-action integration:** fake Composio disconnect failure and partial keep-one; prove local account/rules are retained on failure.
- **Screenshots:** shared controls, notices/errors, destructive confirmations, Chat empty/working/history/search/response/error/file/screenshot states in light/dark and a narrow locale.
- **Regression:** targeted task tests, then `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest`; compare failing test ids/counts with the 25-test environmental baseline.
- **Build/type-check:** `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:compileDebugKotlin`; the repository has no standalone lint/formatter task (`AGENTS.md` sections 6 and 12).
- **Localization:** `python scripts/check-translations.py --quiet` plus `SharedI18nTest` and `I18nShotsTest`.
- **Device QA:** TalkBack Send/Stop/model/attachment/undo/confirm/history/search, keyboard focus, rotation/process death, and real share chooser using the side-by-side `.test` app.

### 17. Acceptance Criteria

- [ ] Shared choice/icon controls expose correct role/state and 48dp targets without changing their compact visuals.
- [ ] `EmptyState` has an optional accessible action; `ErrorState` offers Retry, Details, and Dismiss while preserving entered state.
- [ ] `AppNotice` announces politely, dismisses before action, ignores stale/expired actions, survives newer notices, and catches callback failures.
- [ ] Composer acceptance removes only sent attachments/documents; dedupe includes documents and voice mode; failed sends retain an exact retry snapshot.
- [ ] Attachment/document removal offers a revision-safe 10-second undo.
- [ ] TalkBack can invoke Send or Stop with one state-correct action and never triggers hidden swipe-up voice.
- [ ] The model chip keeps a compact visual and a 48dp accessible target.
- [ ] Chat never composes more than 120 messages, displays its real range/total, and Beginning/Latest work without full-history composition.
- [ ] History search is debounced, off-main, capped at 50 disclosed results, keyed stably, and jumps to a bounded window.
- [ ] Suggestions open a focused prefilled draft and do not send.
- [ ] User/agent bubbles show localized timestamps; responses support Copy, Share, and non-destructive Regenerate.
- [ ] Files support Share; tall screenshots expose full-screen zoom/pan; missing quote targets and turn errors provide recovery.
- [ ] Every audited destructive action follows the §8 undo/confirmation matrix; cancellation mutates nothing; conflicts never overwrite newer state.
- [ ] Hardcoded audited English, `Â·`, raw enum labels, raw relative time, and locale-invariant display casing are gone.
- [ ] `python scripts/check-translations.py --quiet` reports 54 locale folders and 0 problems.
- [ ] `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest` has no new failure beyond the exact 25-test environmental baseline.
- [ ] No permission, dependency, repository, Room schema, remote RPC, or `targetSdk` change was introduced.
- [ ] Delivered chat-header/composer structure and `ui/Loads.kt` off-main loading remain intact.

### 18. Final Checklist

- [ ] All steps executed and validated
- [ ] Tests added/updated and passing
- [ ] Lint/type-check/build clean
- [ ] Docs updated (README, ADRs if a decision changed)
- [ ] No project convention violated
- [ ] Only the intended phone-app source/resources/tests changed
- [ ] No schema, permission, dependency, repository, or remote protocol change
- [ ] Full suite compared by failing test id/count with the documented baseline
- [ ] Translation gate clean and changed screenshots inspected in light/dark
- [ ] Device QA passed on the side-by-side test app without altering the real app

#### Task B6: Expose the Chat and Composer numeric limits

- **What:** Make the audited Chat/Composer bounds visible and reversible: the 600-character message preview, the 8-line command-output tail, the 240dp "Sent to" chip, the 11-minute composer give-up timeout, and the 30,000-character/12-page document cap.
- **Where:** `ui/screens/Chat.kt`, `ui/Composer.kt`, `MainActivity.kt`, `res/values/`, tests.
- **How:** Add a localized "Show more" expansion for truncated message text and command output (with copy for the output), let the chip wrap to two lines instead of clipping, disclose the give-up deadline in the composer status line, and state the accepted character/page count before attaching. No bound value changes.
- **Why:** Audit item 14 lists these as numbers the user never sees, so a cut answer, a stalled send, or a trimmed document looks like a bug (`docs/ui-ux-audit.md:259-272`).
- **Dependencies/Impacts:** B1/B2 primitives; the global constraint keeps every numeric limit.
- **Validation:** `ChatLimitDisclosureTest` covers expansion, copy, chip wrap, give-up copy, and the document-cap text; light and dark shots cover the chip.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/Composer.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ChatLimitDisclosureTest.kt`

- [ ] **Step 1:** Write `truncatedMessageAndOutputExpand`, `sentToChipWrapsInsteadOfClipping`, `giveUpDeadlineIsDisclosed`, and `documentCapIsStatedBeforeAttach`.
- [ ] **Step 2:** Run and confirm the current surfaces truncate silently.
- [ ] **Step 3:** Implement the disclosure and expansion without changing any bound.
- [ ] **Step 4:** Re-run the chat suites, the translation check, and the shots.
- [ ] **Step 5:** Commit with `Chat: expose truncation and limits`.

# Appendix B - Tasks, Reminders, and Date/Time Controls

**Spec:** `docs/ui-ux-audit.md` - Part 1 at `:15-107`, Part 3 at `:480-587`, and the visible-numbers row at `:259-272`; shared prerequisite `this file, Appendix A`.

> Normative annex. Execute after Appendix A. This annex owns the exact task timestamp, the reminder contract, the Room 5-to-6 migration, and the shared date/time controls.

## Tasks, Reminders, and Date/Time Controls

### Context

- Current `TaskDraft`-equivalent UI derives the due chip from the date only and saves through a fixed-time chip, so a 14:00 reminder becomes 09:00 or another hidden preset (`app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`).
- `TaskRow` already stores urgency, sound, repeat, tries, estimate, difficulty, prerequisite, and scheduled time; the UI exposes only an immediate intensity write (`app/src/main/java/com/past9/phoneaos/data/Db.kt`).
- Current ring behavior is 3.5 seconds by default and 120 seconds maximum; the default insistent sound is the notification tone with explicit alarm opt-in (`app/src/main/java/com/past9/phoneaos/triggers/ReminderDnd.kt`; `TODO.md`).
- Habit reminders are a separate one-notification path and must not be described as task escalation.

### Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| T1 | `TaskRow.reminderRingMs` defaults to 3500 and clamps to 1-120000; the 5-to-6 migration is additive for `agent.db` and `linked.db`. | default - vetoable | Keep the ring fixed at 3.5 s; store the duration in preferences | Per-reminder duration needs durable storage; preferences would desynchronize from the task row and the linked mirror. |
| T2 | The `insistent` adjective keeps the alarm stream and the maximum stream volume; the summary and Adjust sheet state that effect instead of offering a stream or volume choice. | default - vetoable | Offer a per-task stream and volume choice | The delivered ring service owns audio focus and the 3.5 s default was a user correction; a per-task stream choice needs a new service and audio-focus contract. |
| T3 | The per-task "Break through Do Not Disturb" switch writes the existing `urgent` field; the adjective keeps its current escalation pattern. | evidence `app/src/main/java/com/past9/phoneaos/data/Db.kt:79`; `app/src/main/java/com/past9/phoneaos/triggers/ReminderEscalation.kt:113-130` | Fold `urgent` into the adjective presets | DND bypass must stay an explicit user choice, and the sheet never exposed it (`docs/ui-ux-audit.md:505-511`). |
| T4 | Reminder controls stay disabled until a date/time exists, with a one-line explanation and an inline date/time action. | default - vetoable | Allow a reminder with no `dueAt` and schedule nothing | A reminder that cannot fire is a silent no-op (`docs/ui-ux-audit.md:52-55`). |
| T5 | Difficulty is a bounded 1-5 control that writes `TaskRow.difficulty`; the estimate stays 5-480 minutes. | default - vetoable | Keep difficulty UI-less | Audit item 3 lists the field as stored but not configurable (`docs/ui-ux-audit.md:35-39`). |

#### Decisions to veto

- T1: Ring duration is stored per task at 3500 ms and clamped to 1-120000. Flip with "Keep the fixed 3.5-second ring and drop Task A1".
- T2: `insistent` keeps the alarm stream and maximum stream volume, now disclosed in the Adjust sheet. Flip with "Add a per-task stream and volume choice and redesign the ring service audio focus".
- T4: A reminder requires a date/time and is explained instead of scheduled blind. Flip with "Allow reminders with no due time and define what the engine should do".
- T5: Difficulty stays a bounded 1-5 control. Flip with "Leave `TaskRow.difficulty` UI-less and drop it from Task A9".


### Implementation Steps

#### Task A1: Room 6 ring duration and migration

- **What:** Add `TaskRow.reminderRingMs: Int = 3500`, Room version 6 column `reminderRingMs INTEGER NOT NULL DEFAULT 3500`, and additive migrations from every exported schema 1-5 for both `agent.db` and `linked.db`.
- **Where:** `app/src/main/java/com/past9/phoneaos/data/Db.kt`, `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt`, `app/schemas/com.past9.phoneaos.data.AppDb/`, migration tests.
- **How:** Append the field, export schema 6, register explicit `Migration(5, 6)` and earlier chains, remove destructive fallback for shipped upgrades, and clamp supplied values to `1..120000` with no null sentinel.
- **Why:** The per-reminder duration needs durable storage without losing existing tasks.
- **Dependencies/Impacts:** None. Existing rows read 3500; the linked mirror uses the same schema.
- **Validation:** Migration tests create schemas 1-5, open version 6, assert 3500 for existing and new rows, round-trip 20000, and prove both databases preserve a task.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/data/Db.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/Schema6MigrationTest.kt`

- [ ] **Step 1:** Add `schema6MigrationPreservesTasksAndDefaultsRing` and the linked-database equivalent; assert 3500, SQL default 3500, and a 20000 round trip.
- [ ] **Step 2:** Run the migration tests and confirm they fail because version 6 and the column do not exist.
- [ ] **Step 3:** Add the field, migration chain, schema export, and remove the destructive fallback for shipped upgrades.
- [ ] **Step 4:** Re-run the tests and the existing `Schema5Test`; both must pass.
- [ ] **Step 5:** Commit with `Tasks: add bounded ring duration storage`.

#### Task A2: Exact timestamp draft and one full-row save

- **What:** Replace the lossy due-chip round trip with a `TaskDraft` that stores the exact `dueAt` and a single full-row `onSave(TaskRow)` callback.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`, new `app/src/main/java/com/past9/phoneaos/ui/TaskDraft.kt`, `app/src/main/java/com/past9/phoneaos/ui/DateTimeContract.kt`, `MainActivity.kt`, tests.
- **How:** Keep date, time, and epoch in the draft; initialize from `dueAt`; render the exact value; save once; remove the immediate `onReminder` write and the `dueId`/`dueChoice` conversion. Shortcut chips may stay as *labels* only: selecting one writes an explicit epoch into the draft and never re-derives the time on save, so an unchanged 14:00 is saved as 14:00.
- **Why:** A user must not lose a chosen time, and reminder edits must not commit before Save.
- **Dependencies/Impacts:** A1 storage; Shared Foundations B2 recoverable error state. Creation sheet is Task A7, not this task.
- **Validation:** `TasksBehaviourTest` cases `editingTomorrowAt1400Keeps1400OnSave` (open, rotate, background, save) and `reminderEditDoesNotPersistBeforeSave`; a grep gate proves no `dueChoice(` or `dueId(` symbol remains in `ui/`. **Not done:** keeping `dueChoice` alive and only changing its call sites.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
  - Create: `app/src/main/java/com/past9/phoneaos/ui/TaskDraft.kt`
  - Create: `app/src/main/java/com/past9/phoneaos/ui/DateTimeContract.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/TasksBehaviourTest.kt`

- [ ] **Step 1:** Write `editingTomorrowAt1400Keeps1400OnSave` and `reminderEditDoesNotPersistBeforeSave`.
- [ ] **Step 2:** Run them and confirm the current chip round trip fails.
- [ ] **Step 3:** Implement the exact draft and single save path; keep the same visual chip when the value is unchanged.
- [ ] **Step 4:** Re-run the tests plus `TaskShotsTest`; verify light/dark screenshots.
- [ ] **Step 5:** Commit with `Tasks: preserve exact due timestamps`.

#### Task A3: Shared date, time, and snooze sheets

- **What:** Add a shared `DateTimeSheet` using Material 3 date and time pickers and a shared `SnoozeSheet` with 10 minutes, 1 hour, and custom up to 24 hours.
- **Where:** new `app/src/main/java/com/past9/phoneaos/ui/DateTimeSheets.kt`, `Tasks.kt`, `Inbox.kt`, `HomeNeeds.kt`, tests.
- **How:** Render Material 3 `DatePicker` and `TimeInput` **inside `AppSheet`** (the app has no centred platform dialogs and `DesignTokensTest` pins every sheet to `AppSheet`), respect `isInputValid`, localize every label, guarantee 48dp targets, and return one exact epoch from the A2 contract module.
- **Why:** Hidden presets and free-text HH:mm cannot express the user's intent safely.
- **Dependencies/Impacts:** A2 contract; Shared Foundations B1 target and semantics.
- **Validation:** `DateTimeContractTest` covers date-only, exact time, invalid input, clear, and snooze bounds; existing shots remain stable.
- **Files:**
  - Create: `app/src/main/java/com/past9/phoneaos/ui/DateTimeSheets.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/DateTimeContract.kt` (A2's epoch helpers; extend them, never create a second contract module)
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Inbox.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/HomeNeeds.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/DateTimeContractTest.kt`

- [ ] **Step 1:** Write `dateTimeSheetReturnsExactEpoch` and `snoozeRejectsMoreThan24Hours`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the sheets and replace the fixed chip logic.
- [ ] **Step 4:** Re-run the tests and record the affected screenshots.
- [ ] **Step 5:** Commit with `Tasks: add shared date and snooze controls`.

#### Task A4: Reminder engine and ring-service duration

- **What:** Propagate the stored duration through `ReminderEscalation`, `ReminderDnd`, `Reminders`, and `ReminderRingService` without unbounded playback.
- **Where:** `app/src/main/java/com/past9/phoneaos/triggers/ReminderEscalation.kt`, `ReminderDnd.kt`, `Reminders.kt`, `ReminderRingService.kt`, tests.
- **How:** Extend `rule(...)` and `ringMs(rule)` with non-null `Int = 3500`; pass an extra millisecond value to the service; clamp to `1..120000`; keep the 120-second cap and the existing notification channel.
- **Why:** The UI must control duration without creating a parallel alarm path.
- **Dependencies/Impacts:** A1 storage; exact-alarm registry remains unchanged.
- **Validation:** `ReminderEscalationTest`, `ReminderDndTest`, and `ReminderRingTest` cover absent, 3500, 20000, 0, and 999999.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/ReminderEscalation.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/ReminderDnd.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/Reminders.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/ReminderRingService.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ReminderFlowTest.kt`

- [ ] **Step 1:** Write `ringDurationFlowsFromTaskToService` and `ringDurationClampsAt120Seconds`.
- [ ] **Step 2:** Run and confirm the service receives no duration today.
- [ ] **Step 3:** Implement the propagation and keep the existing `USAGE_ALARM`/volume behavior.
- [ ] **Step 4:** Re-run all reminder suites.
- [ ] **Step 5:** Commit with `Reminders: propagate bounded ring duration`.

#### Task A5: Six-hour cap, foreground race, and truthful test

- **What:** Apply the six-hour cap after quiet-hour deferral, make the Reliability test actually play **the row's own reminder** (sound, duration, tries, interval, `urgent`), and add the same per-reminder preview entry point in the task sheet.
- **Where:** `ReminderEscalation.kt`, `Reminders.kt`, `ReminderRingService.kt`, `MainActivity.kt`, `ui/screens/Reliability.kt`, `ui/screens/Tasks.kt`, tests.
- **How:** Centralize post-adjustment cap logic; add a test-mode service exception; make foreground/background and FSI races deterministic; build the test/preview task from the selected row's persisted fields instead of a hardcoded `INSISTENT` + `urgent = true`.
- **Why:** The current test can pass without hearing the ring, the cap can be exceeded after deferral, and a hardcoded worst case proves nothing about what the user configured.
- **Dependencies/Impacts:** A4; A6 owns the reminder block that hosts the preview control, so A5 provides the playback entry point and A6 places it. No new scheduler.
- **Validation:** `ReminderFlowTest` asserts quiet deferral never exceeds six hours; `ReminderRingTest` asserts the test sound reaches the service; `reliabilityTestUsesPersistedReminderSettings` and `taskSheetPreviewUsesPersistedSettings` assert the preview plays the row's sound/duration/tries/interval and `urgent` value, never a fixed worst case.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/ReminderEscalation.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/Reminders.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/ReminderRingService.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Reliability.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ReminderFlowTest.kt`

- [ ] **Step 1:** Write `capIsCheckedAfterQuietDeferral` and `reliabilityTestReachesRingService`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the cap and test-mode playback; keep opening the app as the stop action.
- [ ] **Step 4:** Re-run the reminder suites and the Reliability screen test.
- [ ] **Step 5:** Commit with `Reminders: enforce cap and verify playback`.

#### Task A6: Reminder contract block and Adjust sheet

- **What:** Replace raw gentle/normal/insistent chips with a one-line truthful contract, an Adjust sheet for sound, duration, tries, and interval, and a per-task "Break through Do Not Disturb" switch bound to `TaskRow.urgent`. The block exists in **both** `TaskSheet` and `AddTaskSheet` (A7 wires the add sheet), and it is unavailable until a date/time exists (T4).
- **Where:** `ui/screens/Tasks.kt`, new `ui/ReminderContract.kt`, `res/values/` strings, tests.
- **How:** Show default/soft/alarm, 3.5/10/20/60 seconds, tries 1-10, interval 2/5/10/15 minutes, and a plain-language DND/quiet-hours effect; use `ChoiceCard` with descriptions and 48dp targets. Add an `urgent` switch (default off) that writes `TaskRow.urgent` with a one-line "bypasses Do Not Disturb" description, and name the alarm stream and maximum stream volume when `insistent` is selected. When `dueAt == null`, render the block disabled with a one-line reason and an inline date/time action that opens A3's `DateTimeSheet`; enabling a time enables the block, and Save must reject `reminder != OFF` with no `dueAt` as a second guard.
- **Why:** The current adjectives do not explain the actual 1/5/2 behavior or the urgent exception, and a reminder without a due time schedules nothing.
- **Dependencies/Impacts:** A4/A5; strings in all locales. The `urgent` switch must agree with the Reliability screen wording, which owns the global DND bypass.
- **Validation:** `TasksBehaviourTest` asserts the summary and Adjust values; `TaskShotsTest` records light/dark. New cases `urgentSwitchWritesTaskRow`, `reminderRequiresADueTime`, and `reminderControlsDisabledWithoutDueTime` pin the switch, the disabled state, the inline date/time action, and the save guard.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`
  - Create: `app/src/main/java/com/past9/phoneaos/ui/ReminderContract.kt`
  - Modify: `app/src/main/res/values/strings.xml`
  - Test: `app/src/test/java/com/past9/phoneaos/TasksBehaviourTest.kt`

- [ ] **Step 1:** Write `reminderSummaryDescribesActualEscalation` and `adjustSheetExposesBoundedChoices`.
- [ ] **Step 2:** Run and confirm the raw chips fail.
- [ ] **Step 3:** Implement the block and sheet; keep the current 3.5-second default.
- [ ] **Step 4:** Re-run tests, translation check, and shots.
- [ ] **Step 5:** Commit with `Tasks: explain and adjust reminders`.

#### Task A7: Creation-sheet parity, atomic save, and Inbox snooze

- **What:** Give `AddTaskSheet` the same controls as `TaskSheet` (exact date/time through A3's `DateTimeSheet`, A6's reminder contract/Adjust/`urgent` block gated on a due time, estimate, difficulty, prerequisite), make both sheets and Inbox commit once through one draft, remove the immediate reminder write, and show the exact snooze duration.
- **Where:** `Tasks.kt` (`TaskSheet` and `AddTaskSheet`), `MainActivity.kt` (the `onAdd` callback), `Inbox.kt`, `res/values/` strings, tests.
- **How:** `AddTaskSheet` holds a full `TaskDraft` (title, notes, `dueAt` epoch, reminder fields, estimate, difficulty, prerequisite) and renders the exact chosen time; replace the `onAdd(text, due, intensity)` signature with `onAdd(TaskRow)` so `MainActivity` inserts every draft field in one call; delete `dueChoice` usage from both sheets; `SnoozeDraft` drives Inbox and its label states the chosen duration. **This task is the only owner of `AddTaskSheet`**: it is not satisfied by A2 (edit sheet) and must not be folded into D7 (Inbox-only).
- **Why:** Mixed commits surprise the user, and a creation path that cannot express a time or an adjustable reminder is exactly the P0 the audit reported; the plan otherwise passes while manual creation stays unfixed.
- **Dependencies/Impacts:** A2/A3/A6.
- **Validation:** `TasksBehaviourTest` and `InboxTriageTest` assert no write before Save and exact snooze; new cases `addSheetKeepsExactChosenTime` (pick tomorrow 14:00 → save → row has 14:00), `addSheetReminderGateMatchesEditSheet` (no due time → reminder disabled with the inline action), `addSheetWritesPlanningFields` (estimate/difficulty/prerequisite land in the inserted row), and `manualTaskRowPersistsEveryDraftField`. Grep gate: `onAdd(` takes a `TaskRow`, and no `dueChoice(` remains.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Inbox.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/TasksBehaviourTest.kt`

- [ ] **Step 1:** Write `taskSheetHasOneCommit`, `inboxSnoozeShowsChosenTime`, `addSheetKeepsExactChosenTime`, `addSheetReminderGateMatchesEditSheet`, and `addSheetWritesPlanningFields`.
- [ ] **Step 2:** Run and confirm the current chip-only add sheet and the immediate write fail.
- [ ] **Step 3:** Implement the shared draft, the creation-sheet parity, and the atomic save; the add sheet must contain no raw reminder adjectives and no chip-derived epoch.
- [ ] **Step 4:** Re-run the task and Inbox suites plus `TaskShotsTest`; record the new light/dark shots of the add sheet.
- [ ] **Step 5:** Commit with `Tasks: give creation the same controls and one commit`.

#### Task A8: Tools and remote round-trip

- **What:** Add `ring_ms` to task/reminder tools, keep `RemoteRows.task/taskInput` lossless, and disable unsupported linked task/reminder mutations until a versioned RPC exists.
- **Where:** `tools/TaskTools.kt`, `tools/ReminderTools.kt`, `remote/RemoteRows.kt`, `remote/RemoteSession.kt`, tests.
- **How:** Absent add uses 3500; absent update or `reminder_set` preserves the stored value; missing/null inbound normalizes 3500; malformed values clamp; linked writes stay behind the existing `DataOps` guard.
- **Why:** Agent and remote paths must not erase duration or bypass the mirror contract.
- **Dependencies/Impacts:** A1/A4; parent linked-mode restriction.
- **Validation:** `TaskToolsTest` and a new `RemoteRowsTest` round-trip 20000 and reject a linked mutation.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/tools/TaskTools.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/tools/ReminderTools.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/remote/RemoteRows.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/TaskToolsTest.kt`

- [ ] **Step 1:** Write `ringMsRoundTripsThroughToolsAndRemote` and `linkedReminderMutationIsRejected`.
- [ ] **Step 2:** Run and confirm the field is absent or lost.
- [ ] **Step 3:** Implement the tool and remote mapping.
- [ ] **Step 4:** Re-run tool, remote, and schema tests.
- [ ] **Step 5:** Commit with `Tasks: round-trip reminder duration`.

#### Task A9: Estimate and prerequisite controls

- **What:** Replace the free-text estimate, the arbitrary prerequisite title, and the empty difficulty slot with a bounded estimate control, a searchable task picker, and a bounded 1-5 difficulty control.
- **Where:** `ui/TaskDraft.kt`, `ui/screens/Tasks.kt`, tests.
- **How:** Estimate 5-480 minutes in 5-minute steps; prerequisite searches open tasks and stores the selected id; show a clear empty state. Difficulty is 1-5 and writes `TaskRow.difficulty`, with the label order matching the engine (1 is easiest). Because the controls live in the shared draft, **both** `TaskSheet` and `AddTaskSheet` render them (A7 owns the add-sheet wiring), so a manually created task can set them too.
- **Why:** The current controls accept values the engine cannot represent.
- **Dependencies/Impacts:** A2.
- **Validation:** `TasksBehaviourTest` covers bounds, search, clear, rotation, and `difficultyControlWritesTaskRow`.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/TaskDraft.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/TasksBehaviourTest.kt`

- [ ] **Step 1:** Write `estimateRejectsOutOfRange`, `prerequisitePickerStoresTaskId`, and `difficultyControlWritesTaskRow`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the controls.
- [ ] **Step 4:** Re-run the task suite.
- [ ] **Step 5:** Commit with `Tasks: bound planning fields`.

#### Task A10: Routine date and time controls

- **What:** Replace ISO/free-text routine dates, times, and intervals with shared pickers and a validating parser that still serializes the existing routine spec.
- **Where:** `ui/screens/Routines.kt`, `ui/DateTimeContract.kt`, `triggers/Routines.kt`, tests.
- **How:** Parse `HH:mm`, weekly, ISO, and interval forms; reject impossible times inline; serialize back to the same storage format.
- **Why:** The current regex accepts times that cannot run.
- **Dependencies/Impacts:** A3.
- **Validation:** `WeeklyTest` and `RoutinesTest` cover valid, invalid, and round-trip cases.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Routines.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/Routines.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/WeeklyTest.kt`

- [ ] **Step 1:** Write `invalidRoutineTimeIsRejectedInline` and `routineRoundTripKeepsSpec`.
- [ ] **Step 2:** Run and confirm the current regex passes bad input.
- [ ] **Step 3:** Implement the parser and pickers.
- [ ] **Step 4:** Re-run routine tests.
- [ ] **Step 5:** Commit with `Routines: validate date and time`.

#### Task A11: Habit time control and independent reminder label

- **What:** Replace the free-text habit `HH:mm` field with a picker, show an inline error instead of falling back to 08:00, and replace the raw gentle/normal/insistent chips with a plain-language description of the separate habit-reminder path (audit Part 1 item 4 cites `Habits.kt:396-405`).
- **Where:** `ui/screens/Habits.kt`, `triggers/HabitReminders.kt`, `res/values/` strings, tests.
- **How:** Render Material 3 `TimeInput` inside `AppSheet` and keep no editable `HH:mm` text field; the picker writes `HH:mm`. Validate on change and disable Save while invalid; never substitute 08:00. For intensity, either a single line stating the habit reminder is one notification (no task escalation) or an A6-style contract summary — bare adjectives are not acceptable in either case.
- **Why:** Silent fallback changes the user's schedule, and an adjective the screen never explains tells the user nothing.
- **Dependencies/Impacts:** A3; do not reuse task intensity copy.
- **Validation:** `HabitsBehaviourTest` and `HabitReminderFlowTest` cover invalid, valid, and independent behavior; `invalidHabitTimeDoesNotBecome0800`, `habitTimeComesFromPicker` (the stored value is the picked one and no free-text time field exists), and `habitReminderCopyIsPlainLanguage` (no `svc_reminder_intensity_*` label is rendered in Habits).
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Habits.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/HabitReminders.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/HabitsBehaviourTest.kt`

- [ ] **Step 1:** Write `invalidHabitTimeDoesNotBecome0800`, `habitTimeComesFromPicker`, and `habitReminderCopyIsPlainLanguage`.
- [ ] **Step 2:** Run and confirm the fallback.
- [ ] **Step 3:** Implement the picker and label.
- [ ] **Step 4:** Re-run habit tests.
- [ ] **Step 5:** Commit with `Habits: validate reminder time`.

#### Task A12: Important-date picker

- **What:** Replace natural-language birthday input with a date picker and keep a visible parse error for pasted text.
- **Where:** `ui/screens/Person.kt`, `people/People.kt`, tests.
- **How:** Store the existing date string, show lead chips, validate leap day and year bounds.
- **Why:** Free text silently misparses.
- **Dependencies/Impacts:** A3.
- **Validation:** `PeopleTest` covers valid, invalid, leap day, and clear.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Person.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/PeopleTest.kt`

- [ ] **Step 1:** Write `birthdayPickerRejectsInvalidDate`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the picker and error.
- [ ] **Step 4:** Re-run People tests.
- [ ] **Step 5:** Commit with `People: use a birthday picker`.

#### Task A13: Presentation and vocabulary

- **What:** Always show an exact 09:00 time, distinguish date-only from timed tasks, and use one Tasks/to-do vocabulary with one primary action.
- **Where:** `ui/TaskPresentation.kt`, `Tasks.kt`, `Inbox.kt`, strings, tests.
- **How:** Remove the 09:00 hiding rule; add an explicit date-only label; make Save/Mark done primary and move secondary actions behind More.
- **Why:** The current presentation hides a real time and mixes task vocabulary.
- **Dependencies/Impacts:** A2.
- **Validation:** `TaskPresentationTest` and `TaskShotsTest` assert exact time, date-only, and hierarchy.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/TaskPresentation.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/TaskPresentationTest.kt`

- [ ] **Step 1:** Write `exact0900IsShown` and `onePrimaryActionPerSheet`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the presentation and hierarchy.
- [ ] **Step 4:** Re-run tests and shots.
- [ ] **Step 5:** Commit with `Tasks: clarify time and actions`.

#### Task A14: Documentation and gates

- **What:** Correct stale reminder docs and prompts to 3.5 seconds, 120 seconds, notification tone default, explicit alarm opt-in, and schema 6.
- **Where:** `docs/reminders.md`, `agent/AgentRuntime.kt`, tool descriptions, plan docs.
- **How:** Remove 10-second and unbounded claims; document finite duration choices and the linked-mode restriction.
- **Why:** The model prompt and docs currently describe behavior the app does not have.
- **Dependencies/Impacts:** A1-A13.
- **Validation:** Translation gate and full suite; no stale 10-second claim remains in current docs.
- **Files:**
  - Modify: `docs/reminders.md`
  - Modify: `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt`

- [ ] **Step 1:** Grep for `10 second`, `10s`, `until open`, and nullable ring references; update each.
- [ ] **Step 2:** Run the translation gate and the full unit suite against the baseline recorded for this machine (last recorded 3685/9/18).
- [ ] **Step 3:** Commit with `Docs: align reminder contract`.

### Validation gate

- [ ] Tasks A1-A14 are merged in order.
- [ ] `Schema6MigrationTest`, `TasksBehaviourTest`, `DateTimeContractTest`, `TaskPresentationTest`, reminder suites, tool/remote tests, and translation gate pass.
- [ ] No exact timestamp is derived from a chip, no reminder write occurs before Save, and no ring can exceed 120 seconds.
- [ ] Manual creation (`AddTaskSheet`) offers the exact date/time picker and the same reminder contract as editing, with reminders unavailable until a due time exists; no `dueChoice(` symbol remains in `ui/`.
- [ ] The full-suite result matches the baseline recorded for this machine with no new failing class.

# Appendix C - Onboarding, Remote Approvals, Project Chat, Connections, and Models

> Normative annex. Execute only after the main body gates and the listed predecessor tasks are satisfied.

**Goal:** Let people enter and recover the app without a credential, answer remote project cards through the existing typed approval/question path, resume or restart bounded OAuth attempts, and commit only validated provider/model configuration.

**Architecture:** Keep the existing Room and remote protocols. Add small domain contracts for provider drafts, project-card replies, pending OAuth, and subscription-login state; adapt existing Compose screens to those contracts and to Shared Foundations. Provider credentials and OAuth URLs remain in the existing encrypted preferences, while nonsecret drafts use saveable Compose state.

**Tech Stack:** Kotlin 2.2.10, Jetpack Compose/Material 3, Room 2.7.0/KSP, kotlinx.coroutines 1.10.2, OkHttp 4.10.0, EncryptedSharedPreferences, JUnit4, Robolectric 4.16.1, Roborazzi 1.75.0; AGP 9.1.1, JDK 17, compileSdk 37/minSdk 28/targetSdk 28 (`gradle/libs.versions.toml:2-25`; `app/build.gradle.kts:13-20`).

**Spec:** `docs/ui-ux-audit.md:136-160,292-346,432-469`; governing workstream map `docs/plans/ui-ux-audit-remediation-2026-11-25.md:228-235`; shared prerequisite `this file, Appendix A`.

### Global Constraints

- Shared accessibility, actionable empty/error states, localization helpers, Connections destructive-action safety, Composer/Chat interaction contracts, and shared resources are owned by `this file, Appendix A` (Shared Foundations); consume them and do not create local replacements.
- Preserve `targetSdk = 28`; runtime download behavior depends on it (`app/build.gradle.kts:18,47`).
- Add no permission, exported component, dependency, repository, Paging dependency, or Room schema/version change.
- Keep API keys, OAuth redirect URLs, tokens, and rollback snapshots in the existing encrypted secret store; never put them in `rememberSaveable`, logs, crash reports, screenshots, or plain preferences.
- No blocking disk, encrypted-preference, Binder, PackageManager, bitmap, or network work in composition; use `rememberLoaded`, `LaunchedEffect`, and `Dispatchers.IO` (`app/src/main/java/com/past9/phoneaos/ui/Loads.kt:28`).
- Every user-visible string and accessibility description comes from `app/src/main/res/values/` and all locale counterparts; model instructions and tool descriptions remain English.
- Every interactive target is at least 48dp unless it is a documented platform control with an equivalent accessible target.
- Validate before save; a failed check leaves the previous committed configuration and the current draft intact.
- Keep reads and polling bounded numerically; no unbounded project-chat, catalogue, OAuth, or model request.
- Preserve the delivered main-chat remote-approval mapping and `chat.decide` versus `chat.answer` routing; do not reimplement it (`app/src/main/java/com/past9/phoneaos/remote/RemoteRows.kt:91-135`; `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt:635-660`).
- Full-suite baseline: 2907 tests, 9 skipped, 25 known environmental failures (`the 2026-11-25 baseline recorded before this plan (not stored in this repo)`). A new failing class is a regression; the translation gate is `python scripts/check-translations.py --quiet` and must report 54 locale folders and 0 problems.
- The checkout already contains unrelated modified and untracked files. Before each task, inspect `git diff`; edit only the files owned by that task and stage only those paths.

### Review Focus

- Invalid, rotated, or unavailable credentials must never replace the last working provider configuration, and retry must preserve the draft — pinned by Task 1 `ProviderConfigTest.invalidCommitLeavesThePreviousConfigurationUntouched` and `ProviderConfigTest.retiredModelReturnsTheTestedDefaultWithoutWritingSettings`.
- A project or main-chat question/approval must use the correct remote RPC exactly once, including conflict and transport failure — pinned by Task 4 `MentionsTest.projectCardsUseAnswerAndDecide` and `ProjectChatCardsTest.aFailedProjectReplyKeepsTheCardActionable`.
- Offline, unlinked, expired, empty, and failed states must explain what happened and offer a bounded recovery action rather than a spinner or dead end — pinned by Task 5 `ProjectChatStateTest.unlinkedAndReadFailureHaveDifferentRecovery`, Task 6 `PendingAuthTest.expiredPendingAuthCannotResume`, and Task 7 `ConnectionsAuthUiTest.remoteRowsOpenReadOnlyDetails`.
- TalkBack, large text, and narrow locales must expose equally usable approval and setup actions without a press-and-hold gesture — pinned by Task 2 `OnboardingAccessibilityTest.progressAndChoicesExposeNamedSelected48DpTargets` and Task 3 `ApprovalSheetPillTest.approvalActionsHaveEqualWidthAndSingleTapSemantics`.
- Rotation, back navigation, process death, and restart must preserve nonsecret drafts and valid pending work without reviving expired OAuth or leaking a key — pinned by Task 2 `BackAndInsetsTest.keyDraftSurvivesBackButNotProcessRecreation`, Task 6 `PendingAuthStoreTest.restartReadsOnlyUnexpiredEncryptedEntries`, and Task 8 `SubSetupFlowTest.interruptedLoginOffersRestartInsteadOfAPermanentSpinner`.

---

### Decisions to veto

- D2: A failed or empty provider model list may continue with the model that just passed the key check, shown explicitly; flip with “Disable Continue until the provider returns a selectable model.”
- D1: Configure later enters Home/App and preserves only a valid active API/subscription/link, otherwise `PowerMode.NONE`; flip with “Require setup before Home.”
- D3: User and agent names are optional; flip with “Require a nonblank user name.”
- D5: Notification denial is nonblocking with Continue and Settings; flip with “Block onboarding until notifications are granted.”
- D6: Use `Provider.defaultModel` unless absent or the user picks another model; flip with “Default to the newest or cheapest catalogue row.”
- D9: Nonsecret provider fields use `rememberSaveable`; the API key is memory-only and cleared on process recreation; flip with “Persist the key inside the draft.”
- D12: Unsupported project kinds show a localized notice with no action; flip with “Render every unsupported kind as raw text.”
- D17: Resume only a valid HTTPS, unexpired local URL; remote pending says Finish on computer; flip with “Allow stale/HTTP URLs or phone-side remote resume.”
- D18: Check connection performs only status/list reads; flip with “Reconnect or mutate account state during the check.”
- D13: ProjectChat search covers only already loaded pages and never broadens the remote query; flip with “Add a server-side search RPC and define its privacy/limit contract.”
- D14: Approve and Decline are equal-width, neutral, single-tap actions; flip with “Restore a dominant Approve button or a hold gesture.”
- D16: OAuth attempts expire after 15 minutes, poll every 5 seconds only while Connections is resumed, and retain at most 10 pending entries; flip with “Use a different lifetime, poll interval, or pending-entry cap.”
- D20: Existing catalogue display caps stay 80 remote/150 local and become visible; flip with “Raise the caps and accept larger reads/composition.”
- D21: Subscription login times out after 5 minutes and can then be cancelled or restarted; flip with “Use a different finite login timeout.”

### 1. Context

#### 1.1 Remote approval: delivered P0 and residual interaction defects

The audit's original P0 is stale. `RemoteRows.chat` already converts a computer approval into the phone's local question shape with `APPROVAL|` text plus `remoteKind`, `rid`, and options (`app/src/main/java/com/past9/phoneaos/remote/RemoteRows.kt:91-135`). Home derives that approval as a need (`app/src/main/java/com/past9/phoneaos/ui/screens/HomeNeeds.kt:74-85`), Home and Chat render it (`app/src/main/java/com/past9/phoneaos/ui/screens/Home.kt:431-469`; `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt:365-374`), and `RemoteSession.answer` chooses `chat.decide` for approvals and `chat.answer` for questions (`app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt:635-660`). `CardsNeedsYouTest` and `CardFirstWinsTest` already pin conversion, pending state, and first-answer-wins behavior.

Residual defects are interaction, not missing approval transport: Home says “Review and approve,” which prejudges the outcome (`app/src/main/res/values/strings_screens.xml:56`); the sheet gives Approve weight 1.4 (`app/src/main/java/com/past9/phoneaos/ui/screens/ApprovalCard.kt:174-180`); the call screen still uses the 900ms `HoldToApprove` (`app/src/main/java/com/past9/phoneaos/ui/screens/Voice.kt:313-335`; `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt:1116-1132`), as does the assistant sheet (`app/src/main/java/com/past9/phoneaos/assist/AssistSheet.kt:247-276`); and the private fact row fixes its label column at 84dp (`app/src/main/java/com/past9/phoneaos/ui/screens/ApprovalCard.kt:205-209`).

#### 1.2 Onboarding/access and provider commit order

The whole-app credential gate is already gone: `Root` checks only `settings.onboarded` (`app/src/main/java/com/past9/phoneaos/MainActivity.kt:217-220`). The remaining access defects are no Configure later path, no persistent Finish setup entry, and premature power selection: choosing a subscription writes `SUBSCRIPTION` before sign-in (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:130-137`), and unavailable-subscription Continue advances without changing that false state (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:571-579`). `AgentSettings.ready` also treats every subscription as ready (`app/src/main/java/com/past9/phoneaos/data/Settings.kt:84-87`). Runtime has a plain no-provider notice (`app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt:1116-1123`) but no setup action.

Provider setup currently persists custom settings before testing (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:478-483`). `testKey` reads persisted settings and can write a fallback model on HTTP 404 (`app/src/main/java/com/past9/phoneaos/MainActivity.kt:1474-1486`). Picking a model saves immediately (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:540`), while Continue can save a different first/newest model (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:476-477`). Model loading collapses failure to `emptyList()` (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:469-470`), and the catalogue itself falls back from a failed provider response to public models (`app/src/main/java/com/past9/phoneaos/agent/ModelCatalog.kt:45-66`). `CustomProviderSettingsTest.kt:29-36` codifies the old save-before-test order.

Onboarding also has unnamed progress dots (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:110-120`), reuses KEY's progress index for SUB (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:114`), requires the cosmetic user name (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:242-250`), uses unexplained >10 API and >8 Composio thresholds (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:474,647`), forces provider chips to 40dp (`app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:486-491`), and discards the notification permission result (`app/src/main/java/com/past9/phoneaos/MainActivity.kt:1418-1432`; `app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:676`).

#### 1.3 ProjectChat

The project query asks only for `user`, `agent`, and `notice` (`app/src/main/java/com/past9/phoneaos/remote/Mentions.kt:54-56`), then ProjectChat filters and flattens raw rows (`app/src/main/java/com/past9/phoneaos/ui/screens/ProjectChat.kt:73-85,168-183`). Questions and approvals therefore cannot use `QuestionCard`/`ApprovalCard`. Raw failures are red text (`app/src/main/java/com/past9/phoneaos/ui/screens/ProjectChat.kt:81-85,163-167`), stop swallows failure (`app/src/main/java/com/past9/phoneaos/ui/screens/ProjectChat.kt:145-150`), photo failure becomes an empty list (`app/src/main/java/com/past9/phoneaos/ui/screens/ProjectChat.kt:233-248`), a missing session leaves the initial spinner (`app/src/main/java/com/past9/phoneaos/ui/screens/ProjectChat.kt:99-102`), most state is unkeyed (`app/src/main/java/com/past9/phoneaos/ui/screens/ProjectChat.kt:59-71`), and there is no search or visible page/loaded limit.

The main-chat preview query is separately narrow (`app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt:1027-1032`) and must not be broadened blindly. Project cards also are not rows in the phone DB, so the DB-backed `RemoteSession.answer` path cannot be reused unchanged for a project approval.

#### 1.4 Connections and OAuth

Consumer-key refresh drops every non-ACTIVE account (`app/src/main/java/com/past9/phoneaos/MainActivity.kt:547-555`), while row grouping also keeps only ACTIVE accounts (`app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt:106-121`). A pending row opens account rules rather than OAuth (`app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt:305-324`), and remote rows have an empty `onOpen` (`app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt:193-195`). Local sign-in stores neither account id nor resume URL (`app/src/main/java/com/past9/phoneaos/tools/ComposioConnect.kt:242-247`); the REST client discards `connected_account_id` even though the existing test fixture returns it (`app/src/main/java/com/past9/phoneaos/tools/Composio.kt:132-136`; `app/src/test/java/com/past9/phoneaos/ComposioGuardTest.kt:56-67`). Current polling is an in-memory `repeat(60)` after opening the browser (`app/src/main/java/com/past9/phoneaos/MainActivity.kt:1122-1144`). There is no Test action, connected/remote descriptions are absent, the header counts account rows as apps (`app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt:151-162`), catalogue results are silently capped at 80/150 (`app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt:202,241`), unknown statuses are English enum text (`app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt:320`), and Keep one, Disconnect, and Remove key execute with one tap (`app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt:223,261`; `app/src/main/java/com/past9/phoneaos/ui/screens/Profiles.kt:269-273`).

#### 1.5 Subscription setup and models

The browser-waiting subscription state has no cancel, reopen, timeout, or durable process state (`app/src/main/java/com/past9/phoneaos/ui/screens/SubSetup.kt:99-106`). The runtime's process/stdin state is instance-local and `cancelLogin` is unused (`app/src/main/java/com/past9/phoneaos/runtime/SubscriptionRuntime.kt:151-201`); MainActivity duplicates `signingIn`/`verifying` booleans (`app/src/main/java/com/past9/phoneaos/MainActivity.kt:1385-1414`).

Model routing shows dead text with no accounts and raw exception messages with no retry (`app/src/main/java/com/past9/phoneaos/ui/screens/ModelRoutingSheet.kt:63-95`); `RoutingActions` has no add-key or retry operation (`app/src/main/java/com/past9/phoneaos/ui/screens/ModelRoutingSheet.kt:23-31`). The model picker compares ISO dates as strings for its 150-day “New” badge (`app/src/main/java/com/past9/phoneaos/ui/screens/ModelPicker.kt:30,54`).

### 2. Goal and Non-Goals

#### Goal

- Configure later is available without creating a fake subscription, and Finish setup remains reachable from Chat.
- Provider validation, model discovery, model choice, and commit are separate; only a successful Continue commits.
- ProjectChat renders and answers typed questions/approvals, exposes unsupported kinds honestly, and recovers from read/stop/photo/link failures.
- OAuth sign-in is resumable while valid, expires after a finite lifetime, polls only while visible, and can be explicitly restarted.
- Connections shows truthful account/app counts, descriptions, localized statuses, bounded catalogue limits, read-only checks, and confirmed destructive actions.
- Subscription login survives screen reopening within the process and offers cancel/reopen/timeout/restart.
- Routing/model errors and empty states have concrete actions; “New” uses parsed dates.
- All affected UI consumes Shared Foundations and passes semantics, screenshot, localization, and regression gates.

#### Non-Goals

- Reimplement the delivered main-chat approval conversion, Home/Chat card rendering, or first-answer-wins logic.
- Add project renderers for proposal/card/report/activity kinds; they remain explicitly unsupported until their real renderers exist.
- Add desktop/server RPCs, remote OAuth resume, Wear/host/tools/scripts changes, or a second scheduler.
- Change Room schema/version, targetSdk, permissions, signing, application id, or dependencies.
- Redesign the visual identity or replace `AppSheet`, `AgentSheet`, `AppNotice`, or `ConfirmSheet` with parallel components.
- Execute implementation in this planning session.

### 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| D1 | Configure later enters Home/App immediately; preserve a valid active API/subscription source, otherwise write `PowerMode.NONE`; a valid link also counts as usable. | default — vetoable | Force setup; preserve a stale SUBSCRIPTION mode | Local data must remain reachable and an unsigned subscription must not look ready. |
| D2 | On failed/empty model discovery, keep the model that passed `checkProviderKey` as an explicit tested default and allow Continue. | default — vetoable | Block Continue; silently choose newest | A successful key ping proves one usable model; hiding that fact creates a dead end. |
| D3 | User and agent names are optional; blank uses existing generic copy/defaults. | default — vetoable | Require user name | Names are cosmetic and already have blank-safe rendering. |
| D4 | Keep API key length >10 and Composio key length >8, with visible “at least 11/9 characters” explanations. | evidence `app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:474,647` | Change provider validation boundaries | The requested close defaults preserve existing boundaries. |
| D5 | Notification denial is nonblocking and offers Continue plus Settings; Ready does not finish merely because the prompt was launched. | default — vetoable | Auto-finish after launch; block on grant | Android returns asynchronously and denial must not strand onboarding. |
| D6 | Default to `Provider.defaultModel`, not the newest catalogue row; use a returned model only when the default is absent or the user picks one. | default — vetoable | Newest first; cheapest first | The current known-good default avoids silently selecting a newer/costlier model. |
| D7 | Test the exact `ProviderConfig` without persistence; HTTP 404 may retry `provider.defaultModel` and return it as the successful model, never write it. | evidence `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1474-1486` | Keep persisted fallback mutation | Removes the current mixed commit and makes the result testable. |
| D8 | Commit provider/key/model once through `SettingsStore.commitProviderConfig`; encrypted key, plain settings transaction, rollback marker, and state publication are coordinated. | judgment | Separate existing setters; plain-only atomic transaction | Validation/network failure must leave the old active configuration intact, including same-provider key rotation. |
| D9 | Nonsecret provider fields use `rememberSaveable`; the API key uses memory-only state and is cleared on process recreation. | default — vetoable | Save the whole draft, including key | Meets the encrypted-secret and lifecycle requirements. |
| D10 | ProjectChat asks for exactly `user`, `agent`, `notice`, `question`, `approval`, 20 rows per page; the main preview remains the existing narrow three-kind query. | evidence `app/src/main/java/com/past9/phoneaos/remote/Mentions.kt:54-56`; `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt:1027-1032` | Broaden every project/preview query | Full project windows need cards; previews must not acquire unbounded/privacy-sensitive payloads. |
| D11 | Normalize project rows with `RemoteRows.chat`; route project replies through a new DB-independent `RemoteSession.replyToChatCard`. | evidence `app/src/main/java/com/past9/phoneaos/remote/RemoteRows.kt:91-135`; `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt:635-660` | Reuse DB-backed `answer`; infer approval from text only | Project rows are not mirrored locally and approvals require `chat.decide`. |
| D12 | Unsupported project kinds show a localized unsupported-type notice with no action. | default — vetoable | Render every kind as plain text | Plain text incorrectly implies the interaction is complete. |
| D13 | ProjectChat search filters loaded normalized rows only; paging remains 20 rows and reports loaded count/older availability. | default — vetoable | Remote full-text search; unlimited local history | Preserves mention privacy and bounded reads. |
| D14 | Approval decision buttons are equal-width neutral single taps; remove `HoldToApprove` from Voice and Assistant. | default — vetoable | Dominant Approve; 900ms hold | One action must have one accessible behavior across cards, calls, and sheets. |
| D15 | Replace the private fixed-width approval fact row with a wrapping label-over-value layout that follows Shared Foundations' typography/target conventions; do not add a shared Fact primitive. | judgment | Keep 84dp label column | Long translations and large font must not truncate labels, and Shared Foundations does not own this domain layout. |
| D16 | Persist `PendingAuth(accountId, toolkit, redirectUrl, createdAt, expiresAt)` in encrypted preferences; TTL 15 minutes, poll every 5 seconds while resumed, cap 10. | default — vetoable | Memory-only; five-minute in-memory loop; unlimited pending | A restart must be recoverable without retaining unbounded sensitive URLs. |
| D17 | Only a valid HTTPS, unexpired local URL can be resumed; expiry requires Start again. Remote pending says Finish on computer until desktop resume exists. | default — vetoable | Resume stale/HTTP URL; phone-resume remote URL | Restrictive OAuth handling avoids leaked or dead links. |
| D18 | Check connection performs only status/list reads and never connects, disconnects, or changes rules. | default — vetoable | Auto-reconnect during check | A diagnostic must not mutate the account. |
| D19 | Consume Shared Foundations B4's `ConfirmSheet` gates and partial-failure handling for Disconnect, Remove key, and Keep one; do not reimplement them or offer a false undo for external OAuth revocation. | evidence `this file, Appendix A:436-444,639-685` | One tap; 10-second undo for remote deletion; duplicate confirmation code in this workstream | These effects cannot be reliably reversed locally, and the shared plan already owns the exact safeguard/copy. |
| D20 | Keep catalogue caps 80 remote/150 local and display “Showing X of Y”; search narrows the bounded list. | default — vetoable | Raise/remove caps | Makes current resource bounds visible without increasing read/composition cost. |
| D21 | Subscription login is process-owned per `SubKind`, survives screen recreation, and times out after 5 minutes with cancel/reopen/restart. | default — vetoable | Compose-only boolean; unbounded CLI wait | A new screen must attach to the real process rather than start or wait forever. |
| D22 | Routing and model picker distinguish loading, error, and empty; retry and add-key are explicit. Parse `released` as `LocalDate`; invalid/future dates are not New. | judgment | Raw error text; string date comparison | Gives each state a deterministic, testable behavior. |
| D23 | No Room migration is needed. OAuth/provider recovery metadata lives in existing encrypted preferences and is self-pruning. | evidence `app/src/main/java/com/past9/phoneaos/data/Settings.kt:95-110,272-280` | Add pending-auth/provider tables | The data is small, sensitive, and unrelated to Room's mirrored domain rows. |

### 4. Architecture

```mermaid
flowchart TD
    SF[Shared Foundations] --> ONB[Onboarding and provider draft]
    SF --> APR[Approval interactions]
    SF --> PC[ProjectChat]
    SF --> CONN[Connections]
    SF --> SUB[Subscription setup]
    SF --> MOD[Model routing and picker]
    CFG[ProviderConfig + Settings commit] --> ONB
    CFG --> MOD
    RR[RemoteRows normalization] --> PC
    RS[RemoteSession card reply] --> PC
    PA[Encrypted PendingAuthStore] --> CONN
    LOG[Process-owned subscription login] --> SUB
    ONB --> MAIN[MainActivity access and Finish setup]
    CONN --> MAIN
    PC --> MAIN
```

| File/unit | Single responsibility |
|---|---|
| `data/ProviderConfig.kt` (new) | Secret-bearing in-memory draft value, structural/transport validation, no persistence. |
| `agent/ProviderKeyCheck.kt` (new) | Network key check and 404 fallback result; cannot access `SettingsStore`. |
| `data/Settings.kt` | One coordinated provider commit and encrypted pending-auth JSON storage. |
| `runtime/PowerSetup.kt` (new) | Pure readiness/keep-mode decision from already loaded facts. |
| `ui/screens/ProviderDraft.kt` (new) | Saveable nonsecret form plus memory-only key state. |
| `ui/screens/Onboarding.kt` | Draft lifecycle, configure-later, model states, accessible steps, notification result. |
| `ui/screens/ApprovalCard.kt` | One domain approval action row used by sheet, call, and assistant. |
| `remote/Mentions.kt` | Separate full project-page and narrow preview query contracts. |
| `remote/RemoteRows.kt` | Existing normalization plus pure card-reply method/value selection. |
| `remote/RemoteSession.kt` | DB-independent project-card reply and typed photo fetch result. |
| `ui/screens/ProjectChat.kt` | Keyed project window, typed renderers, search, paging, and recoverable errors. |
| `connections/PendingAuthStore.kt` (new) | Bounded encrypted JSON serialization, TTL, URL validation, restart behavior. |
| `ui/screens/Connections.kt` | Account/status presentation, resume/restart, read-only checks, limits, and consumption of Shared Foundations' confirmation behavior. |
| `runtime/SubscriptionLogin.kt` (new) | Process-owned login handles/state shared by runtime instances. |
| `ui/screens/SubSetup.kt` | Login-state presentation and cancel/reopen/retry actions. |
| `ui/screens/ModelRoutingSheet.kt` | Actionable loading/error/no-account/no-model states. |
| `ui/screens/ModelPicker.kt` | Recoverable picker states and parsed recency. |

Shared Foundations remains the only owner of generic semantics, error/empty, localization, and destructive-action primitives. This plan adds domain state and domain composition, not a parallel design system.

### 5. Contracts

#### 5.1 Provider configuration and onboarding

```kotlin
data class ProviderConfig(
    val provider: Provider,
    val apiKey: String = "",
    val baseUrl: String = "",
    val model: String = "",
    val allowHttp: Boolean = false,
)

enum class ProviderTransportProblem { NO_ADDRESS, NEEDS_OPT_IN, NOT_HTTPS }
fun providerTransportProblem(baseUrl: String, allowHttp: Boolean): ProviderTransportProblem?

enum class ProviderConfigProblem { KEY_TOO_SHORT, BASE_URL_REQUIRED, MODEL_REQUIRED, URL_NOT_HTTPS, HTTP_OPT_IN_REQUIRED }
fun ProviderConfig.validate(): ProviderConfigProblem?

enum class ProviderCheckError { REJECTED, MODEL_UNAVAILABLE, NO_CREDIT, NETWORK, BLOCKED }
sealed interface KeyCheckResult {
    data class Success(val model: String) : KeyCheckResult
    data class Failure(val error: ProviderCheckError, val detail: String?) : KeyCheckResult
}

suspend fun checkProviderKey(
    config: ProviderConfig,
    providerFactory: (Provider, String, String, Boolean) -> LlmProvider?,
    message: (ProviderCheckError, String?) -> String,
): KeyCheckResult

sealed interface ModelLoadState {
    data object Loading : ModelLoadState
    data class Loaded(val models: List<ModelInfo>, val selected: ModelInfo) : ModelLoadState
    data class Empty(val testedDefault: ModelInfo) : ModelLoadState
    data class Failed(val detail: String?, val testedDefault: ModelInfo) : ModelLoadState
    data class TestedDefault(val model: ModelInfo) : ModelLoadState
}
```

- `validate()` requires a trimmed API key length >10; CUSTOM additionally requires nonblank base URL/model and the existing HTTP policy. `providerTransportProblem` classifies blank/non-HTTPS/plain-HTTP-without-opt-in, `ProviderConfig.validate` maps that classification to `ProviderConfigProblem`, and `HttpPolicy.blockReason` maps it back to the existing English compatibility messages. It does not perform I/O.
- `checkProviderKey` tests `config.model.ifBlank { config.provider.defaultModel }`. On 404 for a nondefault model with a nonblank provider default, it retries that default and returns `Success(defaultId)`; it never calls settings.
- After a successful list, selection is the first model whose id equals the tested id, else the first whose id equals `provider.defaultModel`, else the first returned row, else the tested model. `Loaded` displays that exact selection; `Empty` displays the tested model; `Failed` retains it for Retry or explicit `TestedDefault`; picker onPick changes only the selection.
- `SettingsStore.commitProviderConfig(config: ProviderConfig, model: String)` validates, writes the encrypted key, commits provider/baseUrl/model/helperModel/allowHttp/mode in one plain-preferences transaction, publishes state only after success, and rolls back on failure. Invalid input throws `IllegalArgumentException` before any write. An encrypted `provider_commit_backup` marker restores the prior active configuration after an interrupted cross-store commit.
- `SettingsStore` gains optional internal `prefs`/`secrets` constructor parameters for fault-injection tests; existing `SettingsStore(context)` callers remain valid.
- `ModelCatalog.forKey` stops substituting the public catalogue when the provider's `/models` call fails or returns no rows. `models.dev` enriches successful provider rows only.

`OnboardingActions` removes `choosePower` and replaces `saveKey`, `saveCustom`, `saveModel`, and the old `testKey` with:

```kotlin
val checkKey: suspend (ProviderConfig) -> KeyCheckResult
val listModels: suspend (ProviderConfig) -> List<ModelInfo>
val commitProvider: suspend (ProviderConfig, String) -> Unit
val configureLater: suspend () -> Unit
```

`OnboardingScreen` gains `initialProvider`, `initialBaseUrl`, `initialModel`, `onClose`, `notificationResult`, and `onNotificationResult`. `ProviderDraft` exposes `config(): ProviderConfig`; only its `ProviderFormSaveable(provider, baseUrl, model, allowHttp)` is saveable. Back within onboarding retains the in-memory key; process recreation restores the form with an empty key.

```kotlin
object PowerSetup {
    fun keepMode(mode: PowerMode, hasActiveApiKey: Boolean, subscriptionSignedIn: Boolean, linked: Boolean): PowerMode
    fun ready(mode: PowerMode, hasActiveApiKey: Boolean, subscriptionSignedIn: Boolean, linked: Boolean): Boolean
}
```

`keepMode` preserves API_KEY only with its active key and SUBSCRIPTION only when signed in; otherwise it returns NONE. `ready` additionally returns true for a live link. “Active key” means a nonblank encrypted key for the current provider; Configure later does not perform a network revalidation. Main loads file-backed subscription readiness off-main.

#### 5.2 Approval interaction

```kotlin
@Composable
fun ApprovalDecisionButtons(
    onDecide: (String) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
)
```

- Produces tags `approval-decline` and `approval-approve`, equal weight, minimum 56dp height, neutral `OutlinedButton` styling, localized names, and ordinary click semantics. Each surface disables both buttons while its reply is in flight and re-enables them on failure/conflict.
- `ApprovalSheet`, `CallApprovalCard`, and `ApprovalInSheet` consume it. Home consumes neutral `chat_review` copy and opens the sheet; it does not approve from the card.
- `Approval.isApproval(item)` is the single detector used by Home, Chat, Voice, and `CallController`; the existing `APPROVAL|` compatibility remains.
- The private approval `Fact` becomes a wrapping label-over-value `Column` aligned to Shared Foundations' type/target conventions; no 84dp fixed label width and no new shared Fact primitive remain.

#### 5.3 ProjectChat and remote card replies

```kotlin
data class ProjectPage(val rows: List<JSONObject>, val fetched: Int, val oldest: Long, val hasMore: Boolean)
data class ProjectChatMessage(val raw: JSONObject, val item: ChatItem)

data class CardReply(val method: String, val value: String)
fun RemoteRows.replyCall(remoteKind: String, option: String): CardReply

sealed interface CardReplyResult {
    data object Sent : CardReplyResult
    data class Conflict(val text: String, val answer: String) : CardReplyResult
    data class Failed(val detail: String?) : CardReplyResult
}
suspend fun RemoteSession.replyToChatCard(remoteId: String, remoteKind: String, option: String): CardReplyResult // 15_000ms RPC timeout

data class PictureFetch(val local: List<String>, val failed: Int, val deferred: Int)
suspend fun RemoteSession.picturesOf(meta: JSONObject, force: Boolean): PictureFetch

enum class ProjectChatProblemKind { READ, OLDER, STOP, SEND, PHOTOS, CARD_REPLY, NEW_CHAT }
data class ProjectChatProblem(
    val kind: ProjectChatProblemKind,
    val detail: String? = null,
    val rowId: String? = null,
    val retry: (() -> Unit)? = null,
    @StringRes val summaryRes: Int? = null,
)
fun projectComposerProblem(failure: ComposerFailure, retry: (() -> Unit)?): ProjectChatProblem

data class ProjectChatUiState(
    val rows: List<ProjectChatMessage> = emptyList(),
    val loading: Boolean = true,
    val loadingOlder: Boolean = false,
    val hasOlder: Boolean = false,
    val working: Boolean = false,
    val sessionLinked: Boolean = false,
    val problem: ProjectChatProblem? = null,
    val search: String = "",
    val replyingId: String? = null,
)
fun projectSearchMatches(message: ProjectChatMessage, query: String): Boolean
```

- `Mentions.pageWhere(chat, limit, before)` uses exactly `[user, agent, notice, question, approval]`; `Mentions.previewWhere(chat, limit)` preserves `[user, agent, notice]` for `RemoteSession.chatRows`.
- `replyCall("approval", "Approve")` returns `chat.decide/approve`. Approval accepts a trimmed, lowercase prefix of `approve`, `yes`, `allow`, `ok`, `go`, `send`, `do it`, or `confirm`; every other approval option declines. Questions always return `chat.answer/<trimmed option>`. Move the existing yes-prefix helper from `RemoteSession` into `RemoteRows` and have main `answer` call the same helper without changing its RPC behavior.
- `replyToChatCard` does not read or write the phone DB. It uses the existing `CardConflict` parser and returns the winning answer on conflict.
- Project renderers consume `RemoteRows.chat(raw, session.ids, session.notes)`; approval uses `ApprovalCard`, question uses `QuestionCard`, user/agent/notice keep their existing renderers, and any other kind renders `proj_unsupported_kind`.
- `PictureFetch` distinguishes downloaded files, failed paths, and metered paths deferred until tap; an empty successful list is not a failure.
- `projectSearchMatches` trims a blank query to match-all and performs case-insensitive matching over `item.text` plus normalized meta `summary`, `details`, `why`, `by`, and string `options`; it never changes `Mentions.pageWhere` or reads another chat.
- `projectComposerProblem` maps B5 `ComposerFailure.summaryRes/detail` to SEND with the same retry closure; ProjectChat renders that resource as the ErrorState title and `proj_send_failed` as the retained-draft line.

#### 5.4 Pending OAuth and Connections

```kotlin
data class PendingAuth(
    val accountId: String,
    val toolkit: String,
    val redirectUrl: String,
    val createdAt: Long,
    val expiresAt: Long,
)

data class ConnectStart(val redirectUrl: String, val accountId: String)

class PendingAuthStore(private val read: () -> String?, private val write: (String?) -> Unit) {
    fun all(now: Long = System.currentTimeMillis()): List<PendingAuth>
    fun put(pending: PendingAuth)
    fun remove(toolkit: String, accountId: String)
    fun resumeUrl(pending: PendingAuth, now: Long = System.currentTimeMillis()): String?
    companion object {
        const val TTL_MS = 15 * 60_000L
        const val MAX_PENDING = 10
        const val POLL_MS = 5_000L
    }
}

sealed interface PendingAuthPoll {
    data class Active(val accountId: String) : PendingAuthPoll
    data object StillPending : PendingAuthPoll
    data class Failed(val detail: String?) : PendingAuthPoll
    data object Expired : PendingAuthPoll
}
suspend fun pollPendingAuth(
    pending: PendingAuth,
    now: Long,
    check: suspend (PendingAuth) -> PendingAuthPoll,
): PendingAuthPoll

sealed interface ConnectionCheckResult {
    data class Active(val account: Connection) : ConnectionCheckResult
    data object Pending : ConnectionCheckResult
    data class Failed(val detail: String?) : ConnectionCheckResult
}
```

- `SettingsStore.pendingAuthJson()`/`setPendingAuthJson(json)` use the encrypted `secrets` preferences, never plain settings.
- `PendingAuthStore.put` requires a valid HTTPS URL and normalizes `expiresAt` to `createdAt + TTL_MS`; callers cannot extend the 15-minute lifetime. It prunes expired entries on every read/write, keeps the newest 10, and replaces the same toolkit/account pair. A blank account id is allowed only while the provider has not returned one; the first successful poll fills it and replaces that toolkit's blank-id entry rather than creating a duplicate.
- `resumeUrl` accepts only an unexpired `https://` URL with a host and no user-info. HTTP, malformed, blank, and expired links return null.
- `pollPendingAuth` returns Expired without invoking `check` when `now >= expiresAt`; otherwise it performs exactly one `check` and returns its result.
- `ComposioClient.connect` and `ComposioConnect.connectLink` return `ConnectStart`, parsing `connected_account_id`, then `account_id`, then `id`. `ComposioConnect.connectStartFrom(data: JSONObject, slug: String): ConnectStart` is the pure parser used by the client and tests. The existing REST fixture already proves `connected_account_id` is available. Both clients and `RemoteSession.connectApp` reject a malformed, user-info-bearing, or non-HTTPS redirect before opening a browser or writing pending state.
- `ConnectionsState` gains `pendingAuth: List<PendingAuth> = emptyList()`. `ConnectionsActions` gains `onCheck: suspend (Connection) -> ConnectionCheckResult` and `onResumePending: (PendingAuth) -> Unit`; `onConnect` starts a new attempt, while resume never creates another OAuth attempt.
- `accountRows` deduplicates ids, groups only ACTIVE accounts by `(toolkit, identityOf(account).lowercase())`, emits each non-ACTIVE account separately, and orders active groups before pending/failed rows while preserving input order inside each group. `duplicateGroups` remains ACTIVE-only.
- `ComposioConnect.accounts` preserves ACTIVE/INITIATED/FAILED/EXPIRED status (normalizing case and INITIALIZING to INITIATED) instead of mapping every nonactive account to INITIATED; unknown provider statuses remain uppercase data for the shared localized fallback.
- Check matches a nonblank account id first, otherwise any account of that toolkit; no match is `Failed`, pending statuses are `Pending`, and ACTIVE is `Active`. It performs no mutation.

#### 5.5 Subscription login

```kotlin
sealed interface SubscriptionLoginState {
    data object Idle : SubscriptionLoginState
    data class Running(val startedAt: Long, val url: String?, val needsCode: Boolean) : SubscriptionLoginState
    data object Succeeded : SubscriptionLoginState
    data object Cancelled : SubscriptionLoginState
    data object TimedOut : SubscriptionLoginState
    data object Interrupted : SubscriptionLoginState
    data class Failed(val cause: LoginFailure, val detail: String?) : SubscriptionLoginState
}
enum class LoginFailure { PROCESS, SIGN_IN, TIMEOUT, CANCELLED, INTERRUPTED }

internal class SubscriptionLoginRegistry(
    private val processFactory: (SubKind) -> Process,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val timeoutMs: Long = 300_000L,
) {
    val state: StateFlow<SubscriptionLoginState>
    fun start(kind: SubKind): SubscriptionLoginState
    fun cancel()
    fun reopen(onUrl: (String) -> Unit)
    fun succeed()
    fun fail(cause: LoginFailure, detail: String?)
}
```

- `SubscriptionRuntime.loginState: StateFlow<SubscriptionLoginState>` is backed by a per-`SubKind` process registry in `SubscriptionLogin.kt`; a second screen/instance observes the same handle instead of starting a second CLI.
- `cancelLogin()` closes stdin, destroys the process, completes the shared result, and reaches Cancelled. `reopenLogin(onUrl)` reopens the current valid URL without starting a process.
- A plain private preference stores only kind/start time while a process is expected. After process death, the next off-main restore exposes Interrupted. No token or URL is persisted there.
- Login has a 300,000ms timeout. Timeout/cancel/failure destroys the process and returns the UI to an actionable state.
- `SubSetupScreen` accepts `login: SubscriptionLoginState`, `onCancelLogin`, and `onReopenLogin`; it no longer owns duplicate signing/verifying booleans.

#### 5.6 Model routing and picker

```kotlin
data class RoutingActions(
    val accounts: () -> List<Provider> = { emptyList() },
    val models: suspend (Provider) -> List<ModelInfo> = { emptyList() },
    val retry: suspend (Provider) -> List<ModelInfo> = models,
    val set: (ModelRoute, Provider, String) -> Unit = { _, _, _ -> },
    val clear: (ModelRoute) -> Unit = {},
    val onAddKey: () -> Unit = {},
)

fun isRecent(released: String, today: LocalDate = LocalDate.now()): Boolean
```

`isRecent` returns true only for a parseable date in `[today.minusDays(150), today]`; blank, malformed, and future dates are false. `ModelPickerSheet` gains `onRetry: () -> Unit = {}` and uses Shared Foundations' recoverable error/empty states.

#### 5.7 New localized copy

Add these base keys in the named files, then translate them in every locale in Task 10. XML-escape apostrophes/quotes at implementation time. Existing keys reused include `ui_retry`, `ui_back`, `ui_undo`, `onb_continue`, `onb_not_now`, `chat_loading`, `chat_review`, `chat_approve`, `chat_decline`, `models_no_models`, `models_search`, `conn_refresh`, `conn_connect`, `conn_remove_key`, `conn_keep_one`, `profiles_disconnect`, `sub_try_again`, `sub_details`, `link_link`, and `settings_linked`.

| Resource file | New key and exact English source copy |
|---|---|
| `strings_onboarding.xml` | `onb_configure_later` = “Configure later”; `onb_names_optional` = “Both names are optional. You can change them later.”; `onb_step_progress` = “Step %1$d of %2$d: %3$s”; `onb_key_min_api` = “Use at least 11 characters.”; `onb_key_min_composio` = “Use at least 9 characters.”; `onb_tap_to_approve` = “Tap to approve” |
| `strings_onboarding.xml` | `onb_models_empty` = “No models came back. We’ll use the tested default: %1$s.”; `onb_models_failed` = “Couldn’t load the model list.”; `onb_use_tested_default` = “Use tested default”; `onb_notifications_denied` = “Notifications are off. You can continue and turn them on later in Settings.” |
| `strings_onboarding.xml` | `onb_url_required` = “Enter the server address.”; `onb_http_opt_in` = “This server uses plain HTTP. Use HTTPS, or explicitly allow unencrypted HTTP for this server.”; `onb_https_required` = “The server address must start with https:// (or http:// with the opt-in).” |
| `strings_onboarding.xml` | `sub_cancel_sign_in` = “Cancel sign-in”; `sub_reopen_sign_in` = “Reopen sign-in page”; `sub_sign_in_timed_out` = “Sign-in timed out after 5 minutes. Start again.”; `sub_sign_in_cancelled` = “Sign-in cancelled. Start again when you’re ready.”; `sub_sign_in_interrupted` = “Sign-in was interrupted. Start again.” |
| `strings_app.xml` | `main_finish_setup` = “Finish setup”; `main_finish_setup_body` = “Choose an API key or subscription to start chatting. Your memory, tasks and settings are still here.”; `routing_load_failed` = “Couldn’t load models”; `routing_add_api_key` = “Add API key” |
| `strings_more.xml` | `proj_search_messages` = “Search loaded messages”; `proj_search_hint` = “Search this loaded conversation”; `proj_page_limit` = “%1$d messages per page”; `proj_search_empty` = “No loaded message matches ‘%1$s’.” |
| `strings_more.xml` | `proj_not_linked_title` = “Link a computer to open this project”; `proj_read_failed_title` = “Couldn’t read this chat”; `proj_stop_failed_title` = “Couldn’t stop this chat”; `proj_photos_failed_title` = “Couldn’t load all photos”; `proj_unsupported_kind` = “This message type isn’t supported here yet: %1$s”; `proj_reply_failed_title` = “Couldn’t send that answer” |
| `strings_more.xml` plurals | `proj_loaded_count`: one “%1$d loaded message”, other “%1$d loaded messages”; `proj_search_results`: one “%1$d result in loaded messages”, other “%1$d results in loaded messages” |
| `strings_accounts.xml` plurals | `conn_accounts_connected`: one “%1$d account connected”, other “%1$d accounts connected”; `conn_pending_sign_ins`: one “%1$d sign-in unfinished”, other “%1$d sign-ins unfinished” |
| `strings_accounts.xml` | `conn_resume_sign_in` = “Resume sign-in”; `conn_sign_in_expired` = “This sign-in link expired. Start again.”; `conn_start_again` = “Start again”; `conn_finish_on_computer` = “Finish on your computer”; `conn_finish_on_computer_body` = “Open this app’s Connections on your computer and finish the sign-in there.”; `conn_pending_expires_at` = “Expires at %1$s” |
| `strings_accounts.xml` | `conn_check_connection` = “Check connection”; `conn_checking` = “Checking connection…”; `conn_check_ok` = “%1$s is connected.”; `conn_check_pending` = “%1$s still needs sign-in.”; `conn_check_failed_title` = “Couldn’t check this connection” |
| `strings_accounts.xml` | `conn_connected_about` = “Connected account”; `conn_remote_about` = “This account is on your computer.”; `conn_details_title` = “Connection details”; `conn_catalog_limit` = “Showing %1$d of %2$d apps. Search to narrow the list.” |

Shared Foundations already owns `conn_status_failed`, `conn_status_expired`, `conn_status_unknown`, `conn_remove_key_confirm_title/line`, `conn_keep_one_confirm_title/line`, `conn_disconnect_confirm_title/line`, and `conn_keep_one_partial` (`this file, Appendix A:377-379`). Reuse those exact keys/copy and do not add duplicates in Task 10.

### 6. Data Flow

#### 6.1 Onboarding/provider setup

1. Power selection only chooses a path; it does not persist API_KEY or SUBSCRIPTION. Configure later loads link/API/subscription facts off-main, applies `PowerSetup.keepMode`, marks onboarding complete, and enters the app.
2. KeyStep edits `ProviderDraft`. Back retains in-memory secret state; rotation/process recreation restores only `ProviderFormSaveable`.
3. Check validates locally, then calls `checkProviderKey(draft.config())`. No settings write occurs. Failure keeps the draft and old committed configuration.
4. Success returns the tested model. Standard providers load `/models` with that exact config; loading/error/empty are distinct. The displayed selection is always the id that Continue will commit.
5. Continue calls `commitProvider(config, selected.id)` once on IO. Only after success does it advance. Model-picker Back/onPick never commits.

#### 6.2 Finish setup and notifications

1. Chat receives a tri-state `setupReady`; false shows the shared actionable Finish setup banner, null waits for the off-main readiness read, true hides it.
2. Finish setup opens onboarding at POWER with an onClose route back to Chat. Configure later and successful setup both return to Chat.
3. Ready requests notifications and waits for the Activity Result. Grant or denial enables Continue; denial remains nonblocking and offers Settings. Not now still finishes immediately.

#### 6.3 ProjectChat

1. A keyed `(chat, session)` window requests 20 full project rows and running state. `ProjectPage.oldest` comes from raw fetched rows, not filtered rows.
2. Each raw row becomes `ProjectChatMessage` through `RemoteRows.chat`. Search filters those loaded messages locally.
3. A card answer uses `meta.rid`/`meta.remoteKind` and `replyToChatCard`; no phone-DB row is required. Sent/conflict/failure updates only the project window and triggers a bounded authoritative reload.
4. Read, older-page, stop, send, photo, and reply failures retain content/drafts and expose their own retry. A missing session shows link recovery instead of loading forever.

#### 6.4 OAuth

1. Start creates `ConnectStart`, persists a 15-minute `PendingAuth` on IO before opening the URL, and displays pending state.
2. While Connections is RESUMED and the original expiry is in the future, one coroutine polls every 5 seconds. Each status read is bounded; no poll starts after expiry or while stopped.
3. Active removes pending, refreshes accounts, and opens Add to profile. Expiry removes the stale entry and offers Start again. Resume reopens only the stored valid local URL.
4. Remote pending polls computer status but directs completion to the computer; it never exposes a phone resume action.

#### 6.5 Subscription login

1. Sign in asks the per-kind registry to start one process and records only a nonsecret interruption marker.
2. Every SubSetup instance collects the same `loginState`; reopen reopens its URL, cancel terminates it, and code submission targets the same process.
3. Success commits subscription mode only after `signedIn` is true. Timeout/cancel/failure clears transient UI and offers retry. Process death restores Interrupted, not Running.

### 7. Integrations and Dependencies

- **Hard prerequisite:** Shared Foundations Tasks B1–B5 must be integrated first. This plan consumes the exact contracts in `this file, Appendix A:144-191`: `EmptyState(title, line, modifier, shape, action: (@Composable () -> Unit)?)`, `ErrorState(title, line, modifier, shape, detail, onRetry, onDismiss)`, safe `AppNotice`, and existing `ConfirmSheet`. It also consumes B1's 48dp/selected semantics conventions, B3's localized `conn_status_*`/`ui_search`/`sub_details` resources and `relativeTimeL`, B4's Connections confirmation/partial-failure behavior, and B5's `ComposerFailure`/`composerActionsFor(context, onFailed: (ComposerFailure) -> Unit)` contract. Do not add fallback local copies if the prerequisite is absent; stop before Task 2 and report the missing dependency.
- **Existing provider APIs:** `AgentRuntime.providerFor`, `LlmProvider.complete`, `ModelCatalog`, and `HttpPolicy` remain the integration points (`app/src/main/java/com/past9/phoneaos/MainActivity.kt:1474-1486`; `app/src/main/java/com/past9/phoneaos/agent/HttpPolicy.kt:7-32`).
- **Composio REST:** `/connected_accounts/link`, `/connected_accounts`, and `/auth_configs` remain unchanged; only the client return shape carries the already returned account id (`app/src/main/java/com/past9/phoneaos/tools/Composio.kt:99-157`).
- **Composio Connect:** MCP `COMPOSIO_MANAGE_CONNECTIONS` remains unchanged; account id and redirect URL are parsed rather than discarded (`app/src/main/java/com/past9/phoneaos/tools/ComposioConnect.kt:187-251`).
- **Remote protocol:** Existing `data.where`, `chat.state`, `chat.stop`, `chat.answer`, `chat.decide`, `apps.connectLink`, and `apps.status` are sufficient. No desktop RPC or contract change is planned.
- **Subscriptions:** Existing downloaded CLIs and `SubscriptionRuntime` remain; login process ownership/timeout is added without changing runtime packs or targetSdk.
- **No new external dependency:** Compose semantics, `java.time.LocalDate`, existing coroutines/OkHttp/JSON, and existing encrypted preferences cover the work.

### 8. Business Rules

- No credential is required to read local memory/tasks/settings or to open the app after onboarding.
- A subscription is ready only when its runtime reports signed-in; selecting a subscription is not signing in.
- Configure later preserves a valid active source; otherwise it writes NONE, including when an unfinished subscription was previously selected.
- API keys require >10 characters and Composio keys >8; custom providers require a valid transport and nonblank model.
- The model shown at Continue is exactly the model committed. Picker interaction alone never writes settings.
- A failed key/model/provider commit leaves the old provider, URL, model, helper model, HTTP setting, mode, and key intact.
- Project pages contain at most 20 rows. Search never sends project content or mention names to a new endpoint.
- Project approvals always use `chat.decide`; questions always use `chat.answer`. A conflict displays the winner and a transport failure keeps the card actionable.
- Unsupported project row kinds are visibly unsupported, never silently rendered as actionable text.
- Every newly opened or resumed OAuth URL is valid HTTPS with a host and no user-info; invalid provider responses fail before browser launch or pending write.
- OAuth pending entries expire 15 minutes after creation, are at most 10, and resume only as valid HTTPS local URLs.
- Remote OAuth completion stays on the computer until a desktop resume contract exists.
- Check connection is read-only. Disconnect, Remove key, and Keep one require confirmation before any external mutation.
- Approval and decline have the same tap semantics and visual width; no approval path requires a 900ms hold.
- Loading, empty, error, unlinked, expired, cancelled, interrupted, and timed-out are distinct states with distinct recovery.
- Catalogue display remains capped at 80 remote/150 local and discloses the cap.

### 9. Error Handling

| Operation | Failure behavior | Recovery |
|---|---|---|
| Local provider validation | Inline field error; no network call or write | Correct draft; thresholds explained |
| Key check/network/401/403/404/429 | `KeyCheckFailure`, draft retained, old config unchanged | Edit/retry; 404 may return tested default |
| Model list | `ModelLoadState.Failed`, never converted to empty | Retry or explicit Use tested default |
| Provider commit/rollback | Restore encrypted key and plain snapshot; publish no partial active state | ErrorState plus draft retained; retry commit |
| Project initial read | Existing rows remain; shared ErrorState replaces terminal red text | Retry read; link action if unlinked |
| Older page | Keep current pages and oldest cursor; show row-level error | Retry older page |
| Stop | Surface `ProjectChatProblem.STOP`; do not claim stopped | Retry stop or read state |
| Photo fetch | Show downloaded subset plus failed count; deferred remains tappable | Retry failed/deferred fetch |
| Card reply | Keep card pending; conflict shows winner/note, ordinary failure offers same-answer retry | Retry or authoritative reload |
| OAuth start | No pending entry/no browser open if URL/account response invalid | ErrorState and Connect retry |
| OAuth poll | Keep pending until expiry; show nonterminal check failure | Next bounded poll or manual Refresh |
| OAuth expiry | Remove stale entry; never reopen URL | Start again creates a new attempt |
| Check connection | Read-only failure with localized title and optional detail | Retry check |
| Disconnect / Keep one / Remove key | Consume Shared Foundations B4: no local account/rule/key cleanup before external success; Keep one moves only successful duplicates and reports `conn_keep_one_partial` | Confirmation retry/Refresh; failed accounts remain intact |
| Subscription login | Shared state becomes Cancelled/TimedOut/Failed/Interrupted; process destroyed | Reopen while Running, otherwise Sign in again |
| Routing/model load | Shared ErrorState with friendly summary and optional detail | Retry; Add API key when no accounts |

No catch block may convert a failure into an empty success. Raw exception text may appear only as optional technical detail, never as the sole localized explanation.

### 10. Security

- API keys stay in `EncryptedSharedPreferences`; `ProviderConfig` is memory-only and is never a `rememberSaveable` value.
- OAuth redirect URLs and provider rollback snapshots stay in the encrypted secret store. Pending metadata contains no token and is pruned at expiry.
- Resume accepts HTTPS only and rejects user-info, malformed URLs, and expired entries.
- Project search is local to loaded rows; it does not broaden `data.where`, send search terms remotely, or expose another project's mention list.
- Project replies use the row's opaque remote id and typed kind; no text-prefix inference or cross-chat id guessing.
- Logs may include operation name, row kind, count, duration, and sanitized failure category; never keys, full OAuth URLs, account email, approval payload, or auth JSON.
- Destructive confirmation names the exact account/key/copy count before mutation. Check connection cannot call connect/disconnect/rule setters.
- Existing app sandboxing, encrypted settings, pinned remote TLS, opaque media tokens, and permission boundaries remain unchanged.

### 11. Performance

- Provider/model network calls run off-main and only on explicit check/retry/open; models.dev remains a one-day cache and only enriches provider data.
- ProjectChat reads 20 rows per page, uses raw timestamps for cursors, stable row keys, and local search over loaded rows. It never loads the whole chat table.
- Live project events keep the existing 400ms/900ms debounce (`app/src/main/java/com/past9/phoneaos/ui/screens/ProjectChat.kt:99-104`).
- OAuth polling walks pending entries sequentially, performs at most one status request at a time across the whole screen, waits 5 seconds between passes, runs only while RESUMED, and stops each entry at its original expiry. Expiry bounds total attempts to at most 180 per pending entry.
- Pending OAuth storage is capped at 10 entries; project state, model state, and connection state are keyed to their owner to avoid stale recomposition/read amplification.
- Catalogue reads keep current 80/150 display caps and expose counts. No `Paging3` or unbounded `Flow` is introduced.
- Photo downloads retain existing cache behavior and report failures; no bitmap decode occurs in composition.
- Settings commit and pending-auth disk access run on IO; Compose receives immutable state after completion.

### 12. Observability

- Reuse existing `Log.i`/`Log.w` tags (`Mentions`, subscription/runtime tags) with sanitized event names such as `project page`, `card reply`, `oauth poll`, and `login transition`.
- Record counts and outcome categories only: page size, loaded count, pending count, poll result, login terminal state, and commit success/failure. Do not log URLs, keys, email, row text, or approval details.
- User-visible outcomes use shared ErrorState/EmptyState/AppNotice: save success, reply conflict/failure, OAuth active/expired, check result, login cancel/timeout/interruption.
- Tests assert semantics and recovery actions, not only screenshots. Device QA records route, action, accessibility role/name, target size, and resulting persisted state for each P0 path.

### 13. Migrations

- **Room:** none. No entity, column, index, schema JSON, or database version changes are necessary or permitted by this plan.
- **Provider commit recovery:** add one encrypted JSON rollback marker. It is written before a cross-store commit, removed after success, and consumed on next store initialization after interruption. It contains the previous active key only inside encrypted preferences.
- **Pending OAuth:** add one encrypted JSON list. Reads prune expired entries and enforce the 10-entry cap; no plaintext migration is needed.
- **Subscription login:** add a plain private preference containing only `SubKind` and start time. It is cleared on every terminal state and restored as Interrupted after process death.
- **Rollback:** reverting UI code leaves encrypted metadata harmless and self-pruning. Existing Room data and current valid provider settings remain readable; no destructive migration/fallback is introduced.

### 14. Implementation Steps

#### Task 1: ProviderConfig, pure key check, and one validated commit

- **What:** Replace save-before-test with a validated in-memory provider draft, a persistence-free key check, strict model discovery, and one coordinated commit that preserves the previous configuration on every failure.
- **Where:** `app/src/main/java/com/past9/phoneaos/data/ProviderConfig.kt`, `agent/ProviderKeyCheck.kt`, `agent/HttpPolicy.kt`, `agent/ModelCatalog.kt`, `data/Settings.kt`; tests `app/src/test/java/com/past9/phoneaos/ProviderConfigTest.kt`, `CustomProviderSettingsTest.kt`.
- **How:** Implement §5.1 exactly. Move transport classification into the data-layer validation used by `HttpPolicy` without changing existing English `blockReason` outputs. Make `/models` failure throw and empty stay empty. Add encrypted rollback-marker recovery and optional preference injection to `SettingsStore`; publish `_state` only after a successful commit.
- **Why:** Current custom setup writes before validation, and the 404 path mutates the active model (`Onboarding.kt:478-483`; `MainActivity.kt:1474-1486`). A single commit removes the mixed state and makes the tested model authoritative.
- **Dependencies/Impacts:** None beyond existing code. Task 2 consumes these contracts; Task 9 consumes strict model discovery. Existing `CustomProviderSettingsTest` must be rewritten from the old sequence. Preserve unrelated dirty changes in `MainActivity.kt` and `Settings.kt`.
- **Validation:** `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ProviderConfigTest" --tests "com.past9.phoneaos.CustomProviderSettingsTest"` passes with no new failure class.

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/data/ProviderConfig.kt`
- Create: `app/src/main/java/com/past9/phoneaos/agent/ProviderKeyCheck.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/agent/HttpPolicy.kt:7-32`
- Modify: `app/src/main/java/com/past9/phoneaos/agent/ModelCatalog.kt:44-66`
- Modify: `app/src/main/java/com/past9/phoneaos/data/Settings.kt:47-110,155-195,272-280`
- Test: `app/src/test/java/com/past9/phoneaos/ProviderConfigTest.kt` (create), `app/src/test/java/com/past9/phoneaos/CustomProviderSettingsTest.kt:19-80`

**Interfaces:**
- Consumes: `Provider`, `LlmProvider`, `ProviderException`, `ModelInfo`, existing encrypted/plain preference stores.
- Produces: `ProviderConfig`, `ProviderTransportProblem`, `providerTransportProblem`, `ProviderConfigProblem`, `KeyCheckResult`, `checkProviderKey`, `SettingsStore.commitProviderConfig`, strict `ModelCatalog.forKey`.

- [ ] **Step 1: Write failing tests for validation, pure checking, strict models, and commit rollback.**

```kotlin
@Test fun invalidCommitLeavesThePreviousConfigurationUntouched() {
    val before = store.state.value
    val bad = ProviderConfig(Provider.CUSTOM, "12345678901", "", "", false)
    assertEquals(ProviderConfigProblem.BASE_URL_REQUIRED, bad.validate())
    assertThrows(IllegalArgumentException::class.java) { store.commitProviderConfig(bad, "") }
    assertEquals(before, store.state.value)
}

@Test fun retiredModelReturnsTheTestedDefaultWithoutWritingSettings() = runBlocking {
    val calls = mutableListOf<String>()
    val result = checkProviderKey(
        ProviderConfig(Provider.GEMINI, "12345678901", model = "gemini-retired"),
        factory = { _, _, _, _ -> object : LlmProvider {
            override val name = "fake"
            override suspend fun complete(s: String, m: List<Msg>, t: List<ToolSpec>, model: String, maxTokens: Int): Completion {
                calls += model
                if (model == "gemini-retired") throw ProviderException("gone", 404)
                Completion("OK", "end_turn")
            }
        }},
        message = { error, detail -> "$error:$detail" },
    )
    assertEquals(KeyCheckResult.Success("gemini-flash-latest"), result)
    assertEquals(listOf("gemini-retired", "gemini-flash-latest"), calls)
    assertEquals("old-model", store.state.value.model)
}
```

Also assert key length 10 fails/11 passes, custom blank model fails, plain HTTP requires opt-in except loopback, provider `/models` HTTP failure throws rather than returning public models, provider empty data returns `emptyList()`, same-provider key rotation commits the new encrypted key and model together, and injected plain-commit failure restores the old key/config.

- [ ] **Step 2: Run the new tests and verify they fail for the missing contracts.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ProviderConfigTest" --tests "com.past9.phoneaos.CustomProviderSettingsTest"`.
  Expected: compilation/test failure identifying absent `ProviderConfig`, `checkProviderKey`, strict model behavior, and coordinated commit.

- [ ] **Step 3: Implement the contracts and update `CustomProviderSettingsTest` to commit once after a successful check.**
  Remove the old `saveCustom → test → saveKey → setProvider` helper. Keep the LM Studio `/v1/models` request assertion and the existing provider-switch reset assertion, but drive both through the new commit.

- [ ] **Step 4: Run the targeted tests and verify all Task 1 assertions pass.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ProviderConfigTest" --tests "com.past9.phoneaos.CustomProviderSettingsTest"`.
  Expected: PASS; no Room schema file changed.

- [ ] **Step 5: Commit the validated increment.**
  `git add -- app/src/main/java/com/past9/phoneaos/data/ProviderConfig.kt app/src/main/java/com/past9/phoneaos/agent/ProviderKeyCheck.kt app/src/main/java/com/past9/phoneaos/agent/HttpPolicy.kt app/src/main/java/com/past9/phoneaos/agent/ModelCatalog.kt app/src/main/java/com/past9/phoneaos/data/Settings.kt app/src/test/java/com/past9/phoneaos/ProviderConfigTest.kt app/src/test/java/com/past9/phoneaos/CustomProviderSettingsTest.kt`
  `git commit -m "Onboarding: validate and commit provider config atomically"`

#### Task 2: Configure later, Finish setup, provider draft, and accessible onboarding

- **What:** Make onboarding skippable without a fake power mode, keep Finish setup reachable, preserve provider drafts correctly, distinguish model states, explain validation, and make onboarding controls accessible/localized.
- **Where:** `runtime/PowerSetup.kt` (create), `ui/screens/ProviderDraft.kt` (create), `ui/screens/Onboarding.kt`, `ui/screens/Chat.kt`, `MainActivity.kt`, `data/Settings.kt`; resources in `values/strings_onboarding.xml`, `values/strings_app.xml` and tests `OnboardingFlowTest.kt`, `OnboardingAccessibilityTest.kt`, `BackAndInsetsTest.kt`, `ChatHeaderAndComposerTest.kt`, `ScreensTest.kt`.
- **How:** Implement §5.1/§5.7. Remove `choosePower` and early `SUBSCRIPTION` persistence; make unavailable-subscription Continue call Configure later. Add a Chat banner driven by off-main `PowerSetup.ready`; Finish setup opens onboarding at POWER with onClose. Hoist `ProviderDraft` outside `AnimatedContent`; save only nonsecret fields. Continue commits the selected id once. Apply B1's named/selected/48dp conventions directly to onboarding progress, swatches, mascots, and provider chips (without adding a shared selector), make names optional, explain thresholds, handle the Activity Result, and change the style preview's hold copy to `onb_tap_to_approve`.
- **Why:** Current onboarding strands users without a credential, can commit an unsigned subscription, loses KeyStep state on Back, and may display one model while saving another (`Onboarding.kt:90-140,455-540,571-579`; `MainActivity.kt:1418-1433`).
- **Dependencies/Impacts:** Requires Task 1 and integrated Shared Foundations B1–B5. Changes `OnboardingActions` and both call sites (onboarding and Settings key route). Settings key route must stop calling `setProvider` again after KeyStep. Add the setup banner/action without changing B5's `ChatWindow`, `ComposerFailure`, or `ChatActions` contracts. No key is prefilled on process recreation.
- **Validation:** Targeted onboarding/back/chat tests pass; Configure later never writes a power mode before the readiness decision, and path selection never commits API_KEY/SUBSCRIPTION; notification denial reaches Continue; screenshots cover POWER, KEY loading/error/empty/fallback, and Finish setup.

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/runtime/PowerSetup.kt`
- Create: `app/src/main/java/com/past9/phoneaos/ui/screens/ProviderDraft.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Onboarding.kt:60-140,242-340,455-557,571-679`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:217-220,348-369,849-893,1215-1217,1288-1301,1383-1449`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt:65-140,335-350,497-537`
- Modify: `app/src/main/res/values/strings_onboarding.xml`, `app/src/main/res/values/strings_app.xml`
- Test: `app/src/test/java/com/past9/phoneaos/OnboardingFlowTest.kt` (create), `OnboardingAccessibilityTest.kt` (create), `BackAndInsetsTest.kt:30-64`, `ChatHeaderAndComposerTest.kt`, `ScreensTest.kt:67-94`

**Interfaces:**
- Consumes: Task 1 `ProviderConfig`, `KeyCheckResult`, `commitProvider`; Shared Foundations semantics/error/empty primitives.
- Produces: `PowerSetup.keepMode/ready`, `ProviderDraft`, revised `OnboardingActions`, `setupReady`/`onFinishSetup` Chat parameters, tags `onb-configure-later`, `onb-progress`, `onb-accent-<id>`, `onb-mascot-<id>`, `onb-models-loading`, `onb-models-error`, `onb-models-empty`, `onb-use-tested-default`, `onb-key-continue`, `main-finish-setup`.

- [ ] **Step 1: Write failing access, draft, model-state, notification, and semantics tests.**

```kotlin
@Test fun configureLaterFinishesWithoutChoosingFakePower() {
    val calls = mutableListOf<String>()
    val actions = OnboardingActions(configureLater = { calls += "configure" })
    show(OnboardingScreen(actions, start = OnbStep.POWER))
    rule.onNodeWithTag("onb-configure-later").performClick()
    rule.waitForIdle()
    assertEquals(listOf("configure"), calls)
}

@Test fun emptyModelsShowAndCommitTheTestedDefault() {
    val committed = mutableListOf<Pair<ProviderConfig, String>>()
    val cfg = ProviderConfig(Provider.OPENAI, "12345678901", baseUrl = Provider.OPENAI.baseUrl, model = "gpt-5")
    val actions = OnboardingActions(
        checkKey = { KeyCheckResult.Success("gpt-5") },
        listModels = { emptyList() },
        commitProvider = { c, m -> committed += c to m },
    )
    showKey(actions, Provider.OPENAI)
    rule.onNodeWithTag("onb-models-empty").assertExists()
    rule.onNodeWithText("gpt-5").assertExists()
    rule.onNodeWithTag("onb-key-continue").performClick()
    assertEquals(listOf(cfg to "gpt-5"), committed)
}

@Test fun failedModelsCanUseTheTestedDefault() {
    val committed = mutableListOf<Pair<ProviderConfig, String>>()
    val cfg = ProviderConfig(Provider.OPENAI, "12345678901", baseUrl = Provider.OPENAI.baseUrl, model = "gpt-5")
    val actions = OnboardingActions(
        checkKey = { KeyCheckResult.Success("gpt-5") },
        listModels = { throw java.io.IOException("offline") },
        commitProvider = { c, m -> committed += c to m },
    )
    showKey(actions, Provider.OPENAI)
    rule.onNodeWithTag("onb-models-error").assertExists()
    rule.onNodeWithTag("onb-use-tested-default").performClick()
    rule.onNodeWithTag("onb-key-continue").performClick()
    assertEquals(listOf(cfg to "gpt-5"), committed)
}

@Test fun progressAndChoicesExposeNamedSelected48DpTargets() {
    var step by mutableStateOf(OnbStep.POWER)
    rule.setContent { AppTheme(dark = false) { key(step) { OnboardingScreen(OnboardingActions(), start = step, initialAccent = "iris", initialMascot = "scout") } } }
    rule.onNodeWithTag("onb-progress").assertContentDescriptionEquals("Step 3 of 6: Power")
    step = OnbStep.STYLE
    rule.onNodeWithTag("onb-accent-iris").assertIsSelected().assertHasClickAction().assertHeightIsAtLeast(48.dp)
    rule.onNodeWithTag("onb-mascot-scout").assertIsSelected().assertHasClickAction().assertHeightIsAtLeast(48.dp)
}
```

Add exact assertions that blank name leaves Continue enabled, Back from KEY retains the in-memory key, Activity recreation restores URL/model but clears key, failed model load offers Retry and Use tested default, notification denial shows Continue/Settings and does not call finish before continuation, `PowerSetup.keepMode(SUBSCRIPTION, false, false, false) == NONE`, a live link is ready, and `setupReady == false` renders a persistent Finish setup action.

- [ ] **Step 2: Run the tests and verify the old onboarding behavior fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.OnboardingFlowTest" --tests "com.past9.phoneaos.OnboardingAccessibilityTest" --tests "com.past9.phoneaos.BackAndInsetsTest" --tests "com.past9.phoneaos.ChatHeaderAndComposerTest"`.
  Expected: failures for absent Configure later/draft/model tags, mandatory name, premature finish, and missing setup banner.

- [ ] **Step 3: Implement the revised onboarding/access flow and shared-semantics consumption.**
  Use `withContext(Dispatchers.IO)` for commit/readiness. Keep `PowerMode.NONE` when no valid active source exists. Do not put `ProviderConfig.apiKey` in any Saver. Map transport problems to the new localized keys instead of showing `HttpPolicy`'s English strings.

- [ ] **Step 4: Run targeted tests and record the affected light/dark screenshots.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.OnboardingFlowTest" --tests "com.past9.phoneaos.OnboardingAccessibilityTest" --tests "com.past9.phoneaos.BackAndInsetsTest" --tests "com.past9.phoneaos.ChatHeaderAndComposerTest" --tests "com.past9.phoneaos.ScreensTest"`.
  Expected: PASS and fresh onboarding/setup PNGs; all interactive nodes meet 48dp and expose selected/progress state.

- [ ] **Step 5: Commit the validated increment.**
  Stage only Task 2 paths and locale counterparts, then `git commit -m "Onboarding: add recoverable setup and validated drafts"`.

#### Task 3: One neutral, single-tap approval interaction

- **What:** Remove prejudicial/dominant/hold approval behavior and fixed-width fact labels while preserving the delivered remote approval transport.
- **Where:** `ui/screens/ApprovalCard.kt`, `ui/screens/Voice.kt`, `ui/screens/Home.kt`, `ui/screens/HomeNeeds.kt`, `ui/screens/Chat.kt`, `voice/CallController.kt`, `assist/AssistSheet.kt`; tests `ApprovalSheetPillTest.kt`, `CallAgentTest.kt`, `CardsNeedsYouTest.kt`, `HomeNeedsTest.kt`, `CardFirstWinsTest.kt`, `AssistTest.kt`, `AssistShotsTest.kt`.
- **How:** Add §5.2 `ApprovalDecisionButtons`; use it in sheet/call/assistant, delete `HoldToApprove`, use `Approval.isApproval` consistently, change Home to neutral Review, and make the private `Fact` wrap as label over value. Keep `RemoteRows.card` and `RemoteSession.answer` unchanged.
- **Why:** The P0 transport already works; residual UI biases or hides the decision (`ApprovalCard.kt:174-180`; `Voice.kt:313-335`; `AssistSheet.kt:269`; `ApprovalCard.kt:205-209`).
- **Dependencies/Impacts:** Requires Shared Foundations B1/B2/B5; preserve B5's Chat history/composer changes while removing the approval hold. Task 4 reuses the same approval renderer in ProjectChat. No RPC or row-shape change.
- **Validation:** Approval, call, assistant, Home, and conflict tests pass; equal-width/single-tap semantics and long-label layout are asserted.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ApprovalCard.kt:65-86,130-190,205-209`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Voice.kt:184-190,308-337`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Home.kt:431-472`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/HomeNeeds.kt:74-85`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt:365-374,1116-1133`
- Modify: `app/src/main/java/com/past9/phoneaos/voice/CallController.kt:61-70`
- Modify: `app/src/main/java/com/past9/phoneaos/assist/AssistSheet.kt:247-276`
- Test: `app/src/test/java/com/past9/phoneaos/ApprovalSheetPillTest.kt`, `CallAgentTest.kt`, `CardsNeedsYouTest.kt`, `HomeNeedsTest.kt`, `CardFirstWinsTest.kt`, `AssistTest.kt`, `AssistShotsTest.kt`

**Interfaces:**
- Consumes: existing `Approval`, `ApprovalCard`, `ApprovalSheet`, Shared Foundations B1 semantics/target conventions.
- Produces: `ApprovalDecisionButtons`, tags `approval-approve`/`approval-decline`, one `Approval.isApproval` detector.

- [ ] **Step 1: Write failing interaction and typed-detection tests.**

```kotlin
@Test fun approvalActionsHaveEqualWidthAndSingleTapSemantics() {
    val answers = mutableListOf<String>()
    showSheet(Approval.of(remoteApproval("Send it", "Details")), onDecide = { answers += it })
    val approve = rule.onNodeWithTag("approval-approve").fetchSemanticsNode().boundsInRoot
    val decline = rule.onNodeWithTag("approval-decline").fetchSemanticsNode().boundsInRoot
    assertEquals(approve.width, decline.width, 1f)
    rule.onNodeWithTag("approval-approve").performClick()
    rule.onNodeWithTag("approval-approve").assertIsNotEnabled()
    rule.onNodeWithTag("approval-approve").performClick()
    assertEquals(listOf("Approve"), answers)
}

@Test fun typedRemoteApprovalIsRecognizedWithoutTextPrefix() {
    val item = ChatItem(7, "question", "Send it", JSONObject().put("remoteKind", "approval").toString(), 1)
    assertTrue(Approval.isApproval(item))
    assertEquals("approval", Needs.needs(listOf(item), emptyList()).single().kind)
}
```

Add call/assistant tests that one tap records Approve immediately and no node/text says Hold to approve. Assert Home exposes Review but records no answer before the sheet decision. Assert long localized fact labels remain fully present at 360dp/large font.

- [ ] **Step 2: Run the targeted tests and verify they fail on weight/hold/prefixed detection.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ApprovalSheetPillTest" --tests "com.past9.phoneaos.CallAgentTest" --tests "com.past9.phoneaos.CardsNeedsYouTest" --tests "com.past9.phoneaos.HomeNeedsTest" --tests "com.past9.phoneaos.CardFirstWinsTest" --tests "com.past9.phoneaos.AssistTest"`.
  Expected: failures identifying dominant/hold behavior or text-only detection.

- [ ] **Step 3: Implement the shared domain action row and replace all approval detectors/call sites.**
  Do not alter `RemoteRows.card` or the main `RemoteSession.answer` RPC selection. Use existing localized Approve/Decline/Review resources.

- [ ] **Step 4: Run tests and record approval/call/assistant screenshots in both themes.**
  Run the same targeted set plus `AssistShotsTest`.
  Expected: PASS; no 900ms approval gesture remains; fact labels wrap.

- [ ] **Step 5: Commit the validated increment.**
  Stage only Task 3 paths, then `git commit -m "Approvals: use equal single-tap decisions"`.

#### Task 4: ProjectChat typed query, normalization, and card replies

- **What:** Fetch project questions/approvals, normalize them through `RemoteRows`, render the existing cards, and route project replies through the correct DB-independent RPC.
- **Where:** `remote/Mentions.kt`, `remote/RemoteRows.kt`, `remote/RemoteSession.kt`, `ui/screens/ProjectChat.kt`; tests `MentionsTest.kt`, `CardsNeedsYouTest.kt`, `ProjectChatCardsTest.kt` (create), `CardFirstWinsTest.kt`.
- **How:** Split `pageWhere` and `previewWhere`; add `ProjectChatMessage`, `replyCall`, and `replyToChatCard`. Keep the preview query narrow. Replace ProjectChat's raw `else` with normalized typed renderers and an explicit unsupported notice. A failed project reply keeps the card pending; conflict applies the existing winner/note behavior. Update the existing Composer call to B5's `context`/`ComposerFailure` signature without changing send/stop semantics.
- **Why:** Current project query excludes cards and raw flattening makes them unanswerable (`Mentions.kt:54-56`; `ProjectChat.kt:168-183`). DB-backed answer cannot safely handle an unmirrored project approval.
- **Dependencies/Impacts:** Requires Task 3 and Shared Foundations B1/B5 semantics plus the revised Composer call signature. Task 5 consumes `ProjectChatMessage`/`ProjectChatProblem`. No desktop protocol or main-chat answer behavior changes.
- **Validation:** Query, normalization, answer/decide, conflict, failure, and unsupported-kind tests pass.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/remote/Mentions.kt:51-63`
- Modify: `app/src/main/java/com/past9/phoneaos/remote/RemoteRows.kt:91-136`
- Modify: `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt:635-660,1027-1032`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ProjectChat.kt:45-85,145-183`
- Modify: `app/src/main/res/values/strings_more.xml` (`proj_unsupported_kind`, `proj_reply_failed_title`)
- Test: `app/src/test/java/com/past9/phoneaos/MentionsTest.kt:127-138`, `CardsNeedsYouTest.kt`, `CardFirstWinsTest.kt`, `ProjectChatCardsTest.kt` (create)

**Interfaces:**
- Consumes: Task 3 `ApprovalCard`/`ApprovalSheet`; existing `QuestionCard`, `RemoteIds`, `CardConflict`.
- Produces: `Mentions.previewWhere`, `ProjectChatMessage`, `RemoteRows.replyCall`, `RemoteSession.replyToChatCard`, `CardReplyResult`, project card callbacks.

- [ ] **Step 1: Write failing query and reply-routing tests.**

```kotlin
@Test fun projectCardsUseAnswerAndDecide() {
    val full = Mentions.pageWhere("pc1", 20)
    val kinds = full.getJSONArray("kinds").let { a -> (0 until a.length()).map { a.getString(it) } }
    assertEquals(listOf("user", "agent", "notice", "question", "approval"), kinds)
    assertEquals(20, full.getInt("limit"))
    assertEquals(CardReply("chat.decide", "approve"), RemoteRows.replyCall("approval", "Approve"))
    assertEquals(CardReply("chat.decide", "decline"), RemoteRows.replyCall("approval", "Decline"))
    assertEquals(CardReply("chat.answer", "Blue"), RemoteRows.replyCall("question", " Blue "))
    assertEquals(listOf("user", "agent", "notice"),
        Mentions.previewWhere("pc1", 40).getJSONArray("kinds").let { a -> (0 until a.length()).map { a.getString(it) } })
}

@Test fun aFailedProjectReplyKeepsTheCardActionable() {
    val raw = approvalRow("a1")
    val message = ProjectChatMessage(raw, RemoteRows.chat(raw, RemoteIds()))
    val result = CardReplyResult.Failed("offline")
    assertTrue(Approval.of(message.item).pending)
    assertTrue(result is CardReplyResult.Failed)
    assertEquals("a1", JSONObject(message.item.meta).getString("rid"))
}
```

Add a fake-session test proving project approval invokes only `chat.decide`, question only `chat.answer`, neither reads `db.chat().get`, conflict returns the winner, a second tap while `replyingId` is set is ignored, and unsupported `proposal` produces no actionable button.

- [ ] **Step 2: Run tests and verify current three-kind/raw rendering fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MentionsTest" --tests "com.past9.phoneaos.CardsNeedsYouTest" --tests "com.past9.phoneaos.ProjectChatCardsTest" --tests "com.past9.phoneaos.CardFirstWinsTest"`.
  Expected: missing kinds/contracts and missing DB-independent reply failures.

- [ ] **Step 3: Implement query split, normalization, typed renderers, and reply result handling.**
  Keep `RemoteSession.chatRows` on `previewWhere`. Do not infer kind from display text when `remoteKind` exists. Preserve `options`, `rid`, `summary`, and `details`.

- [ ] **Step 4: Run targeted tests and verify the project card screenshots.**
  Run the same targeted set.
  Expected: PASS; an approval presents both decisions and a question presents its supplied options.

- [ ] **Step 5: Commit the validated increment.**
  Stage only Task 4 paths, then `git commit -m "Project chat: render and answer typed remote cards"`.

#### Task 5: ProjectChat recovery, keyed state, local search, paging, and photos

- **What:** Replace terminal/swallowed failures with recoverable states, reset all state per chat/session, add loaded-message search and visible bounded paging, and expose photo failures.
- **Where:** `ui/screens/ProjectChat.kt`, `remote/RemoteSession.kt`, `MainActivity.kt`; resources `values/strings_more.xml`; tests `ProjectChatStateTest.kt` (create), `MentionsTest.kt`, `ScreensTest.kt`, `AuditShotsTest.kt`.
- **How:** Implement §5.3 `ProjectPage`, `PictureFetch`, and `ProjectChatProblem`. Wrap the session pane in `key(chat, session)`. Use raw page counts/timestamps for older cursors. Add local search over normalized loaded text/meta, result count, and no-results state. Route stop/send/photo/read failures to shared ErrorState. Add `onLinkDevice` from Main. Do not broaden the remote query for search.
- **Why:** Current failures are red text, silent stop/photo errors, or an unlinked spinner; state leaks across chats and limits are invisible (`ProjectChat.kt:59-112,145-167,233-248`).
- **Dependencies/Impacts:** Requires Task 4 and Shared Foundations B1/B2/B5. Pass `context` to `composerActionsFor` and map `ComposerFailure.summaryRes/detail` into the SEND ErrorState; never use the removed String-based `onFailed` shape. Preserves existing 400/900ms event debounce and mobile-data photo-on-tap behavior.
- **Validation:** Retry/reset/search/paging/photo/unlinked tests pass; screenshots show error, empty search, loaded count, and photo failure recovery.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ProjectChat.kt:45-250`
- Modify: `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt:1121-1139`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:890-893`
- Modify: `app/src/main/res/values/strings_more.xml`
- Test: `app/src/test/java/com/past9/phoneaos/ProjectChatStateTest.kt` (create), `MentionsTest.kt`, `ScreensTest.kt`, `AuditShotsTest.kt`

**Interfaces:**
- Consumes: Task 4 `ProjectChatMessage`, `CardReplyResult`; Shared Foundations ErrorState/EmptyState.
- Produces: `ProjectPage`, `PictureFetch`, `ProjectChatProblem`, `projectComposerProblem`, `ProjectChatUiState`, `projectSearchMatches`, tags `project-chat-search`, `project-chat-error`, `project-chat-page-status`, `project-chat-photo-retry`, `project-chat-link`.

- [ ] **Step 1: Write failing state, retry, search, paging, and photo tests.**

```kotlin
@Test fun unlinkedAndReadFailureHaveDifferentRecovery() {
    var retries = 0
    val unlinked = ProjectChatUiState(sessionLinked = false, loading = false)
    assertNull(unlinked.problem)
    val failed = unlinked.copy(sessionLinked = true,
        problem = ProjectChatProblem(ProjectChatProblemKind.READ, retry = { retries++ }))
    assertEquals(ProjectChatProblemKind.READ, failed.problem?.kind)
    failed.problem?.retry?.invoke()
    assertEquals(1, retries)
}

@Test fun olderCursorUsesRawRowsEvenWhenFilteredRowsAreEmpty() {
    val page = ProjectPage(rows = emptyList(), fetched = 20, oldest = 123L, hasMore = true)
    assertEquals(123L, page.oldest)
    assertTrue(page.hasMore)
}

@Test fun searchStaysLocalAndSeesCardText() {
    val before = Mentions.pageWhere("pc1", 20)
    val card = ProjectChatMessage(questionRow("q1", "Use staging?"), RemoteRows.chat(questionRow("q1", "Use staging?"), RemoteIds()))
    assertTrue(projectSearchMatches(card, "staging"))
    assertEquals(before.toString(), Mentions.pageWhere("pc1", 20).toString())
}

@Test fun composerFailureUsesSharedResourceAndRetry() {
    var retries = 0
    val problem = projectComposerProblem(ComposerFailure(R.string.chat_send_failed, "offline")) { retries++ }
    assertEquals(ProjectChatProblemKind.SEND, problem.kind)
    assertEquals(R.string.chat_send_failed, problem.summaryRes)
    assertEquals("offline", problem.detail)
    problem.retry?.invoke()
    assertEquals(1, retries)
}
```

Add a keyed pane test that changing `chat` from A to B removes A's rows/search/problem/scroll state; stop failure offers Stop retry; photo `failed=2, deferred=1` shows both counts and retry; 20-row pages show “20 messages per page” and loaded count; no search match shows the localized empty state.

- [ ] **Step 2: Run tests and verify current unkeyed/silent behavior fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ProjectChatStateTest" --tests "com.past9.phoneaos.MentionsTest"`.
  Expected: failures for absent state contracts, raw cursor behavior, local search, and typed photo outcome.

- [ ] **Step 3: Implement keyed state and all recovery/local-search/paging/photo paths.**
  Missing session renders link recovery. Search icon/field, error retry, older button, and photo retry all use shared accessible components and 48dp targets. Keep unsupported kinds from Task 4.

- [ ] **Step 4: Run targeted tests and record ProjectChat screenshots.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ProjectChatStateTest" --tests "com.past9.phoneaos.MentionsTest" --tests "com.past9.phoneaos.ScreensTest" --tests "com.past9.phoneaos.AuditShotsTest"`.
  Expected: PASS and fresh light/dark project states.

- [ ] **Step 5: Commit the validated increment.**
  Stage only Task 5 paths and locale counterparts, then `git commit -m "Project chat: add bounded search and recoverable states"`.

#### Task 6: Encrypted pending OAuth, resume/expiry, and bounded polling

- **What:** Carry account id and redirect URL from both Composio clients, persist bounded pending attempts securely, and replace the in-memory five-minute loop with expiry-aware visible polling.
- **Where:** `connections/PendingAuthStore.kt` (create), `tools/Composio.kt`, `tools/ComposioConnect.kt`, `data/Settings.kt`, `MainActivity.kt`; tests `PendingAuthTest.kt`, `PendingAuthStoreTest.kt` (create), `ComposioGuardTest.kt`.
- **How:** Implement §5.4. Persist pending before opening the browser. Poll only in a RESUMED `LaunchedEffect`, one request at a time, every 5 seconds until the original 15-minute expiry. Resume opens only `resumeUrl`; expired removes and starts a new attempt. Remote pending uses computer status and no phone URL action.
- **Why:** Current clients discard resume metadata and current polling cannot survive navigation/restart (`ComposioConnect.kt:242-247`; `Composio.kt:132-136`; `MainActivity.kt:1122-1144`).
- **Dependencies/Impacts:** Requires Task 1's preference-injection pattern plus Shared Foundations B2 recovery UI and B4's success-only connection cleanup; Task 7 consumes pending state. No Room/schema or new permission. `AppsConnectTool` and `AppsConnectTool`-style callers must use `ConnectStart.redirectUrl`; do not regress B4 while replacing the adjacent polling loops.
- **Validation:** URL/TTL/cap/restart/account parsing/poll-bound tests pass; no poll occurs after expiry or while Connections is stopped.

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/connections/PendingAuthStore.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/tools/Composio.kt:20-21,132-140,173-195`
- Modify: `app/src/main/java/com/past9/phoneaos/tools/ComposioConnect.kt:187-251,275-307`
- Modify: `app/src/main/java/com/past9/phoneaos/data/Settings.kt:95-110,272-280`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:521-569,1072-1152`
- Test: `app/src/test/java/com/past9/phoneaos/PendingAuthTest.kt` (create), `PendingAuthStoreTest.kt` (create), `ComposioGuardTest.kt:56-67`

**Interfaces:**
- Consumes: existing Composio clients, `RemoteSession.connectApp/connectedApps`, encrypted preferences.
- Produces: `PendingAuth`, `ConnectStart`, `PendingAuthStore`, `pollPendingAuth`, `ComposioConnect.connectStartFrom`, `PendingAuthPoll`, `SettingsStore.pendingAuthJson/setPendingAuthJson`.

- [ ] **Step 1: Write failing account-link, TTL, URL, cap, restart, and poll tests.**

```kotlin
@Test fun expiredPendingAuthCannotResume() {
    val now = 1_800_000_000_000L
    val p = PendingAuth("ca_1", "gmail", "https://connect.example/oauth", now, now + PendingAuthStore.TTL_MS)
    assertEquals("https://connect.example/oauth", PendingAuthStore({ null }, {}).resumeUrl(p, now + PendingAuthStore.TTL_MS - 1))
    assertNull(PendingAuthStore({ null }, {}).resumeUrl(p, now + PendingAuthStore.TTL_MS))
    assertNull(PendingAuthStore({ null }, {}).resumeUrl(p.copy(redirectUrl = "http://insecure.example/x"), now))
}

@Test fun connectStartKeepsProviderAccountId() = runBlocking {
    val start = ComposioConnect.connectStartFrom(JSONObject().put("results", JSONObject().put("gmail",
        JSONObject().put("redirect_url", "https://connect.example/gmail").put("connected_account_id", "ca_9"))), "gmail")
    assertEquals(ConnectStart("https://connect.example/gmail", "ca_9"), start)
}
```

Add exact assertions that 11 pending entries retain the newest 10, expired entries are pruned on read, a restart reads the encrypted list, poll at `expiresAt` makes zero network calls, only one poll is in flight, invalid/HTTP/user-info redirects write no pending entry and open no browser, and the existing REST fixture returns `ConnectStart("https://connect.composio.dev/x", "ca_1")`.

- [ ] **Step 2: Run tests and verify current String-only/no-persistence behavior fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.PendingAuthTest" --tests "com.past9.phoneaos.PendingAuthStoreTest" --tests "com.past9.phoneaos.ComposioGuardTest"`.
  Expected: missing `ConnectStart`/store/TTL behavior and old String assertion failure.

- [ ] **Step 3: Implement link parsing, encrypted storage, and lifecycle-aware polling.**
  Replace both `repeat(60)` loops. A failed poll retains pending and sets a recoverable check error; expiry removes pending. Never log or screenshot the redirect URL.

- [ ] **Step 4: Run targeted tests and verify resume/expiry UI states compile.**
  Run the same targeted set.
  Expected: PASS; no pending write occurs on plain preferences; no poll after expiry.

- [ ] **Step 5: Commit the validated increment.**
  Stage only Task 6 paths, then `git commit -m "Connections: persist bounded resumable OAuth attempts"`.

#### Task 7: Connections statuses, descriptions, read-only checks, and visible limits

- **What:** Show pending accounts truthfully, make every remote row useful, expose read-only checks/descriptions, localize statuses/counts, disclose catalogue caps, and preserve Shared Foundations' existing destructive-action safeguards.
- **Where:** `ui/screens/Connections.kt`, `MainActivity.kt`, `remote/RemoteSession.kt`; resources `values/strings_accounts.xml`; tests `ConnectionsGroupingTest.kt`, `ConnectionsAuthUiTest.kt` (create), `ConnectionsTallTest.kt`, `ScreensTest.kt`; Shared Foundations `DestructiveConfirmationTest.kt` as a regression gate.
- **How:** Keep non-ACTIVE consumer accounts, include pending rows in `accountRows`, retain ACTIVE-only duplicate grouping, map statuses through Shared Foundations B3 keys, merge catalogue descriptions, add `ConnectionsState.pendingAuth` plus read-only detail/check UI, and name caps `REMOTE_CATALOG_CAP=80`/`LOCAL_CATALOG_CAP=150` with X-of-Y labels. Do not recreate B4 confirmation state/copy; adapt pending/check actions around it and preserve its success-only local cleanup/partial-failure behavior.
- **Why:** Pending sign-in currently opens rules or disappears, remote chevrons do nothing, descriptions/checks are absent, and account/app counts/statuses mislead (`Connections.kt:106-121,151-162,187-261,305-324`; `MainActivity.kt:547-555`). B4 already owns the one-tap destructive defect.
- **Dependencies/Impacts:** Requires Task 6 and integrated Shared Foundations B1–B5. `Profiles.AccountSheet` remains the local rules editor with B4's disconnect confirmation above it; remote uses a new read-only detail sheet. Check uses existing list/status reads only. Preserve B3's `MeshDevice.line` removal/`deviceLine` and B4's `conn_*_confirm_*`/`conn_keep_one_partial` contracts.
- **Validation:** Pending/grouping/status/check/detail/cap tests and Shared Foundations `DestructiveConfirmationTest` pass; light/dark tall screenshots show descriptions and limits.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt:32-99,106-162,187-261,305-343`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:521-569,1072-1172`
- Modify: `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt:1311-1349`
- Modify: `app/src/main/res/values/strings_accounts.xml`
- Test: `app/src/test/java/com/past9/phoneaos/ConnectionsGroupingTest.kt:11-46`, `ConnectionsAuthUiTest.kt` (create), `ConnectionsTallTest.kt:21-54`, `ScreensTest.kt`
- Regression only: `app/src/test/java/com/past9/phoneaos/DestructiveConfirmationTest.kt` (owned by Shared Foundations; do not duplicate)

**Interfaces:**
- Consumes: Task 6 `PendingAuth`, `ConnectionCheckResult`; Shared Foundations B3 status resources, B4 confirmation/partial-failure behavior, B1/B2 semantics and recovery UI.
- Produces: revised `ConnectionsActions.onCheck`, `ConnectionsState.pendingAuth`, `accountRows` pending behavior, `ConnectionDetailSheet`, tags `connection-check`, `connection-details`, `catalog-limit`.

- [ ] **Step 1: Write failing grouping, status, remote-detail, read-only-check, and cap tests.**

```kotlin
@Test fun pendingAccountsRemainVisibleButAreNotDuplicates() {
    val active = c("1", "gmail", "me@gmail.com")
    val pending = c("2", "gmail", "me@gmail.com", "INITIATED")
    assertEquals(2, accountRows(listOf(active, pending)).size)
    assertTrue(duplicateGroups(listOf(active, pending)).isEmpty())
}

@Test fun remoteRowsOpenReadOnlyDetails() {
    var checks = 0
    showConnections(remote = true, onCheck = { checks++; ConnectionCheckResult.Active(it) })
    rule.onNodeWithTag("connection-details-ca_1").performClick()
    rule.onNodeWithText("Connection details").assertExists()
    rule.onNodeWithTag("connection-check-ca_1").performClick()
    assertEquals(1, checks)
}
```

Add assertions that Check never invokes connect/disconnect/rule callbacks, connected and remote descriptions are displayed, the header says accounts rather than apps, unknown status renders Shared Foundations' localized `conn_status_unknown`, 80-of-120 and 150-of-200 limits are visible, and B4's confirmation/partial-failure tests remain green without a second confirmation implementation.

- [ ] **Step 2: Run tests and verify current ACTIVE-only/no-op behavior fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ConnectionsGroupingTest" --tests "com.past9.phoneaos.ConnectionsAuthUiTest" --tests "com.past9.phoneaos.ConnectionsTallTest"`.
  Expected: failures for dropped pending rows, missing details/check, status/count copy, and hidden limits; B4 regression failures are owned by Shared Foundations and block this workstream too.

- [ ] **Step 3: Implement truthful rows, read-only details/checks, descriptions, and limit labels.**
  Resume/Start again come from Task 6. Remote pending shows Finish on computer. Keep existing search/caps and B4 confirmation code; only the domain presentation/actions change.

- [ ] **Step 4: Run targeted plus shared destructive regression tests and record tall/light/dark screenshots.**
  Run the same targeted set plus `ScreensTest` and `DestructiveConfirmationTest`.
  Expected: PASS; every row has a real action or explicit read-only explanation, and no destructive callback fires before B4 confirmation.

- [ ] **Step 5: Commit the validated increment.**
  Stage only Task 7 paths and locale counterparts, then `git commit -m "Connections: add recoverable status and read-only checks"`.

#### Task 8: Process-owned subscription login with cancel, reopen, timeout, and restart

- **What:** Replace Compose-only waiting booleans with durable per-kind process state and give every waiting/failure state a concrete action.
- **Where:** `runtime/SubscriptionLogin.kt` (create), `runtime/SubscriptionRuntime.kt`, `ui/screens/SubSetup.kt`, `MainActivity.kt`; resources `values/strings_onboarding.xml`; tests `SubscriptionPathTest.kt`, `SubSetupFlowTest.kt` (create), `ScreensTest.kt`.
- **How:** Implement §5.5. Registry owns process/stdin/result/state per `SubKind`; runtime reads/writes it. Add a 5-minute timeout that destroys the process, an interruption marker restored off-main, reopen-current-URL, and cancel. Main collects state and commits SUBSCRIPTION only after signedIn; Settings/onboarding no longer preselect it before success.
- **Why:** Current waiting cannot be cancelled/reopened and a recreated screen can lose the process (`SubSetup.kt:99-106`; `SubscriptionRuntime.kt:151-201`; `MainActivity.kt:1385-1414`).
- **Dependencies/Impacts:** Requires Shared Foundations B2 recovery UI and B3 localized copy. Keeps runtime packs, targetSdk, and CLI commands unchanged. Sign-out cancels login and clears SUBSCRIPTION mode when it was active.
- **Validation:** Running/Cancelled/TimedOut/Interrupted/Failed/Succeeded tests pass; no second process starts for the same kind; success alone commits subscription mode.

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/runtime/SubscriptionLogin.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/runtime/SubscriptionRuntime.kt:69-114,151-201`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/SubSetup.kt:30-147`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1215-1217,1299-1301,1383-1414,1430`
- Modify: `app/src/main/res/values/strings_onboarding.xml`
- Test: `app/src/test/java/com/past9/phoneaos/SubscriptionPathTest.kt:124-159`, `SubSetupFlowTest.kt` (create), `ScreensTest.kt`

**Interfaces:**
- Consumes: existing `SubscriptionRuntime`, CLI `Process`, Shared Foundations ErrorState.
- Produces: `SubscriptionLoginState`, `LoginFailure`, per-kind login registry, `loginState`, `cancelLogin`, `reopenLogin`.

- [ ] **Step 1: Write failing process-state and UI recovery tests.**

```kotlin
@Test fun runningLoginCanCancelAndReopenWithoutStartingAnotherProcess() = runTest {
    val fake = FakeLoginProcess()
    val registry = SubscriptionLoginRegistry(processFactory = { fake }, scope = backgroundScope, now = { clock })
    val first = registry.start(SubKind.CODEX)
    assertTrue(first is SubscriptionLoginState.Running)
    registry.reopen { opened += it }
    assertEquals(listOf("https://provider.example/oauth"), opened)
    registry.cancel()
    runCurrent()
    assertTrue(fake.destroyed)
    assertTrue(registry.state.value is SubscriptionLoginState.Cancelled)
    assertEquals(1, fake.starts)
}

@Test fun timeoutIsFiniteAndActionable() = runTest {
    val fake = FakeLoginProcess()
    val registry = SubscriptionLoginRegistry(processFactory = { fake }, scope = backgroundScope, now = { clock })
    registry.start(SubKind.CODEX)
    advanceTimeBy(300_000L)
    runCurrent()
    assertTrue(registry.state.value is SubscriptionLoginState.TimedOut)
    assertTrue(fake.destroyed)
}

@Test fun interruptedLoginOffersRestartInsteadOfAPermanentSpinner() {
    var starts = 0
    rule.setContent {
        SubSetupScreen(
            kind = SubKind.CODEX, signInHelp = "", info = RuntimeInfo(true, 0L, false, ""),
            installed = true, log = emptyList(), installing = false,
            onBack = {}, onInstall = {}, onSaveToken = {}, onUseKey = {},
            login = SubscriptionLoginState.Interrupted, onSignIn = { starts++ },
        )
    }
    rule.onNodeWithText("Sign-in was interrupted. Start again.").assertExists()
    rule.onNodeWithText("Sign in with ChatGPT").performClick()
    assertEquals(1, starts)
}
```

Add UI assertions that Running shows Cancel and Reopen, TimedOut/Cancelled/Interrupted show Sign in again, a recreated SubSetup observes the same Running state, and unsigned login never writes `PowerMode.SUBSCRIPTION`.

- [ ] **Step 2: Run tests and verify current boolean/unused-cancel behavior fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.SubscriptionPathTest" --tests "com.past9.phoneaos.SubSetupFlowTest"`.
  Expected: missing registry/state/actions and duplicate-process risks.

- [ ] **Step 3: Implement process ownership, timeout/cancel/reopen, marker restore, and state-driven UI.**
  All marker/file operations run on IO. `submitCode` targets only the current Running process. Do not persist URL/token in the interruption marker.

- [ ] **Step 4: Run targeted tests and record waiting/cancel/timeout screenshots.**
  Run the same targeted set plus `ScreensTest`.
  Expected: PASS; every non-Succeeded state has a valid next action.

- [ ] **Step 5: Commit the validated increment.**
  Stage only Task 8 paths and locale counterparts, then `git commit -m "Subscriptions: make sign-in process state recoverable"`.

#### Task 9: Actionable model routing/picker states and parsed recency

- **What:** Add no-account/add-key and retry actions to routing, replace raw errors/empty dead ends, and parse model release dates.
- **Where:** `ui/screens/ModelRoutingSheet.kt`, `ui/screens/ModelPicker.kt`, `MainActivity.kt`; tests `ModelRoutingUiTest.kt`, `ModelRoutingTest.kt`, `ModelPickerDateTest.kt` (create), `CustomProviderSettingsTest.kt`.
- **How:** Implement §5.6. Initial load uses `models`; Retry uses the explicit `retry` callback. Friendly summary comes from `AgentRuntime.friendlyError`, raw detail is optional. No accounts offers Add API key. Empty models offers Retry and never silently sets a route. Add `isRecent` and use it in the picker. Main wires retry to the same config-aware catalogue call and add-key to the key route.
- **Why:** Current routing has dead no-account text/raw errors and the picker compares dates lexically (`ModelRoutingSheet.kt:63-95`; `ModelPicker.kt:30,54`).
- **Dependencies/Impacts:** Requires Task 1 strict model discovery and Shared Foundations B2/B3 recovery/localization contracts. Preserves existing route persistence/reset semantics and subscription routing visibility rules.
- **Validation:** No-account, initial failure, retry success, empty, reset, and date-boundary tests pass.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ModelRoutingSheet.kt:23-31,56-121`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ModelPicker.kt:23-63`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:348-364,1250-1255,1361-1369,1446`
- Modify: `app/src/main/res/values/strings_app.xml`
- Test: `app/src/test/java/com/past9/phoneaos/ModelRoutingUiTest.kt:88-158`, `ModelRoutingTest.kt`, `ModelPickerDateTest.kt` (create), `CustomProviderSettingsTest.kt`

**Interfaces:**
- Consumes: Task 1 strict `ModelCatalog.forKey`; Shared Foundations ErrorState/EmptyState.
- Produces: revised `RoutingActions.retry/onAddKey`, `ModelPickerSheet.onRetry`, `isRecent`, tags `routing-add-key`, `routing-retry`.

- [ ] **Step 1: Write failing routing recovery and date tests.**

```kotlin
@Test fun noAccountsOffersAddKey() {
    var added = 0
    showSheet(actions(accounts = emptyList(), onAddKey = { added++ }))
    rule.onNodeWithTag("routing-add-key").performClick()
    assertEquals(1, added)
}

@Test fun retryUsesTheExplicitRetryOperation() = runBlocking {
    var initial = 0; var retried = 0
    val actions = RoutingActions(
        accounts = { listOf(Provider.OPENAI) },
        models = { initial++; throw IllegalStateException("offline") },
        retry = { retried++; listOf(ModelInfo("gpt-5", "GPT 5", true, "2026-11-01")) },
    )
    showSheet(actions)
    rule.onNodeWithTag("routing-retry").performClick()
    rule.onNodeWithTag("routing-model-gpt-5").assertExists()
    assertEquals(1, initial); assertEquals(1, retried)
}

@Test fun newBadgeUsesParsedInclusiveDates() {
    val today = LocalDate.of(2026, 11, 25)
    assertTrue(isRecent("2026-11-25", today))
    assertTrue(isRecent("2026-06-28", today))
    assertFalse(isRecent("2026-06-27", today))
    assertFalse(isRecent("not-a-date", today))
    assertFalse(isRecent("2026-11-26", today))
}
```

Also assert a failed initial load never calls `set`, empty models offers Retry but no selectable row, reset still clears the route, and subscriptions still hide Model routing.

- [ ] **Step 2: Run tests and verify current raw-error/no-action/string-date behavior fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ModelRoutingUiTest" --tests "com.past9.phoneaos.ModelRoutingTest" --tests "com.past9.phoneaos.ModelPickerDateTest"`.
  Expected: missing add-key/retry contracts and malformed/future recency failures.

- [ ] **Step 3: Implement actionable load states and parsed recency.**
  Keep raw exception text only in optional Details. Wire Main's retry to the same current config-aware model call, not a different provider/default.

- [ ] **Step 4: Run targeted tests and record routing/picker screenshots.**
  Run the same targeted set.
  Expected: PASS in light/dark at 360/390dp; no raw English error is the sole visible explanation.

- [ ] **Step 5: Commit the validated increment.**
  Stage only Task 9 paths and locale counterparts, then `git commit -m "Models: add recoverable routing and parsed recency"`.

#### Task 10: Localization, screenshot coverage, and whole-suite regression gate

- **What:** Translate every new key in all 54 locale folders, verify placeholders/plurals/escaping, record final screenshots, and prove no regression beyond the documented environmental baseline.
- **Where:** `app/src/main/res/values/strings_onboarding.xml`, `strings_app.xml`, `strings_more.xml`, `strings_accounts.xml` and every `app/src/main/res/values-*/` counterpart; tests `ScreensTest.kt`, `AuditShotsTest.kt`, `DesignTokensTest.kt`, `ApprovalSheetPillTest.kt`, `ConnectionsTallTest.kt`, `ModelRoutingUiTest.kt`, `I18nShotsTest.kt`, `TabletScreensTest.kt`.
- **How:** After Shared Foundations B3/B4 is merged, add real translations for exactly this plan's §5.7 keys; preserve indexed placeholders, plural categories, HTML, escaped apostrophes, and all shared-owned keys/translations already in those files. Reuse existing keys rather than adding synonyms. Re-record only affected Roborazzi images in light/dark, including 360dp/large-text cases. Run the translation gate, targeted screenshot/semantic suites, full unit suite, and debug assembly; compare failures by class/count with baseline.
- **Why:** The translation checker rejects missing keys, placeholder drift, and leftover English (`scripts/check-translations.py:348-385`). Visual changes span shared approval/setup/connection/model surfaces and need both semantic and screenshot evidence.
- **Dependencies/Impacts:** Requires Tasks 1–9 and Shared Foundations. Does not edit the translation script, allowlist, build config, schemas, or unrelated user files.
- **Validation:** `python scripts/check-translations.py --quiet` reports `54 locale folder(s) checked, 0 problem(s)`; full suite has no new failing class beyond the 25-test baseline; `assembleDebug` succeeds; reviewed diff contains no schema/permission/dependency change.

**Files:**
- Modify: `app/src/main/res/values/strings_onboarding.xml`, `strings_app.xml`, `strings_more.xml`, `strings_accounts.xml`
- Modify: all corresponding `app/src/main/res/values-*/strings_onboarding.xml`, `strings_app.xml`, `strings_more.xml`, `strings_accounts.xml`
- Test/record: `app/src/test/java/com/past9/phoneaos/ScreensTest.kt`, `AuditShotsTest.kt`, `DesignTokensTest.kt`, `ApprovalSheetPillTest.kt`, `ConnectionsTallTest.kt`, `ModelRoutingUiTest.kt`, `I18nShotsTest.kt`, `TabletScreensTest.kt`

**Interfaces:**
- Consumes: final UI/tags/strings from Tasks 2–9; Shared Foundations' final resource keys.
- Produces: localized resource parity, final screenshot evidence, baseline comparison, release-candidate debug APK.

- [ ] **Step 1: Add failing locale/semantic coverage for every new visible state and long-copy layout.**
  Assert English source keys exist in all locale folders through the repository gate; add narrow/large-text semantic checks for progress, swatches/mascots, approval buttons, project search/errors, OAuth actions, login actions, and routing recovery.

- [ ] **Step 2: Run locale/semantic tests and verify missing translations or inaccessible states fail.**
  Run: `python scripts/check-translations.py --quiet` and the targeted `DesignTokensTest`, `ApprovalSheetPillTest`, `ConnectionsTallTest`, `ModelRoutingUiTest`.
  Expected: nonzero/missing-key or semantics failure until Task 10 translations/layout fixes are complete.

- [ ] **Step 3: Translate all new keys and fix semantic/layout failures without adding local shared primitives.**
  Keep exact source copy/placeholders from §5.7. Do not mark product copy `translatable="false"` or add broad allowlist exemptions.

- [ ] **Step 4: Run final targeted, screenshot, full-suite, translation, and build gates.**
  Commands: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ScreensTest" --tests "com.past9.phoneaos.AuditShotsTest" --tests "com.past9.phoneaos.DesignTokensTest" --tests "com.past9.phoneaos.ApprovalSheetPillTest" --tests "com.past9.phoneaos.ConnectionsTallTest" --tests "com.past9.phoneaos.ModelRoutingUiTest" --tests "com.past9.phoneaos.I18nShotsTest" --tests "com.past9.phoneaos.TabletScreensTest"`; then `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest`; then `python scripts/check-translations.py --quiet`; then `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:assembleDebug`.
  Expected: targeted suites PASS; the full suite keeps every known-failure class of the recorded baseline, has 9 skipped, and adds no new failing class (the 2026-11-25 snapshot was HandoffTest 3, MachinesTest 4, NeedSwipeTest 3, RuntimePacksTest 1, ScreenSessionTest 7, TakesTest 5, TranslationsCheckTest 2); translation gate 54/0; build successful.

- [ ] **Step 5: Review the complete diff and commit the release-candidate increment.**
  Confirm `git diff --name-only` contains no `app/schemas/`, manifest permission, dependency catalog, targetSdk, or unrelated file change. Review regenerated PNGs, then stage only Task 10 resource/test artifacts and `git commit -m "UI UX: localize and verify setup connection flows"`.

### 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| Shared Foundations is not integrated before domain work | Medium | High | Task 2 has a hard stop; no local ErrorState/semantics/confirmation fallback. |
| Dirty checkout causes unrelated edits to be overwritten or committed | High | High | Inspect diff before every task; exact owned paths; selective `git add`; reviewer checks whole diff. |
| Cross-store provider commit is interrupted | Low | High | Encrypted rollback marker, restore on initialization, fault-injection test, state publication only after success. |
| Strict `/models` behavior removes an offline fallback users relied on | Medium | Medium | Explicit error + Retry + tested default; no silent public-catalogue substitution. |
| Project search is mistaken for full-history search | Medium | Medium | Label “loaded messages,” show loaded count, keep remote query unchanged. |
| Project reply duplicates a decision already made elsewhere | Medium | High | Existing `CardConflict`, one in-flight reply per card, authoritative reload, no DB-backed shortcut. |
| OAuth URL retention exposes a stale credential | Low | High | Encrypted storage, HTTPS validation, 15-minute expiry, cap 10, no logs/screenshots. |
| Polling continues in background or after expiry | Medium | Medium | RESUMED-only effect, one in-flight request, original expiry deadline, max 180 polls. |
| Remote pending cannot resume on phone | High | Low | Explicit Finish on computer copy; no dead chevron or fake resume. |
| Login process survives cancellation/timeout | Medium | High | Registry owns process/stdin, destroys on terminal transition, tests assert destruction/no duplicate start. |
| Equal approval styling reduces accidental approvals but changes familiar UI | Medium | Medium | Both choices remain prominent, localized, 56dp, and single tap; screenshots/semantics reviewed. |
| New strings inflate the 54-locale diff | High | Medium | One exact key list, reuse existing keys, Task 10 translation gate, no broad exemptions. |
| Catalogue descriptions vary by provider/desktop version | Medium | Low | Merge catalogue data when available; localized fallback copy; never show a blank clickable row. |
| Full suite has pre-existing environmental failures | High | Medium | Compare exact class/count baseline; new failures block, known classes are not waived blindly. |

Blast radius is the phone app's onboarding/access, approval surfaces, project-chat window, Connections, subscription setup, model routing/picker, existing settings/preferences, resources, and tests. Room, Wear, host, desktop, permissions, signing, and runtime-pack architecture are untouched.

### 16. Test Strategy

- **Unit/JVM:** provider validation/check/commit rollback; strict model parsing; power readiness; project query/reply method; pending OAuth TTL/URL/cap/serialization; subscription login registry/timeout/cancel; parsed model recency.
- **Room/Robolectric:** existing `CustomProviderSettingsTest`, `SubscriptionPathTest`, `ModelRoutingTest`, `CardsNeedsYouTest`, `CardFirstWinsTest`, `HomeNeedsTest`, `ConnectionsGroupingTest`; no migration test is needed because no schema changes.
- **Compose semantics:** Configure later, Finish setup, optional name, progress/selection state, 48dp chips, notification denial, approval equal buttons/single tap, ProjectChat search/error/link actions, Connections pending/check/confirm, SubSetup cancel/reopen/retry, routing add-key/retry.
- **Screenshots:** light/dark `ScreensTest`, `AuditShotsTest`, `DesignTokensTest`, `ApprovalSheetPillTest`, `ConnectionsTallTest`, `ModelRoutingUiTest`, `I18nShotsTest`, `TabletScreensTest`; include 360dp/large-text/long-label cases.
- **Integration:** fake provider and MockWebServer prove no persistence during checks and correct `/models`/Composio requests; fake remote gateway proves `chat.answer`/`chat.decide`; fake login process proves shared ownership/destruction.
- **Lifecycle/device QA:** rotate/back/process-death onboarding; reopen browser during OAuth; kill/relaunch during OAuth and subscription login; TalkBack on approval/setup/connections; denied notifications; offline project chat; remote Finish on computer.
- **Regression:** run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest`, compare against the recorded baseline (no new failing class), run `python scripts/check-translations.py --quiet`, and run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:assembleDebug`.

No new fixture framework or dependency is required. Use existing `createComposeRule`, `createAndroidComposeRule`, `MockWebServer`, Robolectric `@Config(sdk=[34])`, `runTest`/virtual time where coroutines are involved, and Roborazzi recording already enabled in `app/build.gradle.kts:91`.

### 17. Acceptance Criteria

- [ ] A person can configure later, enter the app with no credential, and later reopen Finish setup from Chat.
- [ ] Configure later preserves a valid active credential/link and otherwise writes `PowerMode.NONE`; unsigned subscription selection never appears ready.
- [ ] User/agent names are optional; API/Composio thresholds are explained; progress, swatches, mascots, and provider chips have localized accessible names/state and 48dp targets.
- [ ] Notification denial does not block completion and provides Settings recovery.
- [ ] Invalid key/config/model/commit failure leaves the previous provider configuration and current draft intact.
- [ ] The model shown at Continue equals the committed model; Back/picker interaction does not save; loading/error/empty are distinct.
- [ ] Existing main-chat remote approval tests remain green; no approval transport is reimplemented.
- [ ] Home says Review without prejudging; sheet/call/assistant Approve and Decline are equal-width single taps; no 900ms approval hold remains.
- [ ] ProjectChat fetches questions/approvals, normalizes through `RemoteRows`, uses `QuestionCard`/`ApprovalCard`, and routes decide/answer correctly.
- [ ] ProjectChat unsupported kinds are explicit; unlinked/read/older/stop/send/photo/reply failures have recovery and preserve content/drafts.
- [ ] ProjectChat state resets per chat/session; search is local to loaded messages; pages are 20 rows with visible loaded/older limits.
- [ ] OAuth stores account id and encrypted redirect URL, resumes only valid unexpired HTTPS local links, expires at 15 minutes, polls every 5 seconds only while resumed, and caps pending entries at 10.
- [ ] Remote pending says Finish on computer and has no dead phone action.
- [ ] Connections includes pending rows, localizes all statuses, shows app/account counts and descriptions, exposes read-only Check, and confirms Disconnect/Remove key/Keep one.
- [ ] Catalogue limits show 80-of-N remote and 150-of-N local without increasing the caps.
- [ ] Subscription login has one process per kind, durable screen-reopen state, cancel/reopen, a 5-minute timeout, interruption recovery, and commits mode only after signed-in success.
- [ ] Routing offers Add API key/Retry, model picker errors/empty states recover, and New uses parsed inclusive dates.
- [ ] Shared Foundations is consumed; no duplicate generic primitive, schema, permission, dependency, or targetSdk change exists.
- [ ] Translation gate reports 54 locale folders/0 problems; full suite has no new failing class; debug assembly succeeds; screenshots/semantics are reviewed.

### 18. Final Checklist

Planning self-review completed for this document:

- [x] Scope covers Part 2 items 2–4 and 17–21 plus the named related surfaces; already-fixed main-chat approval transport is explicitly excluded from reimplementation.
- [x] Every `default — vetoable` decision in §3 appears in Decisions to veto with a one-sentence flip path.
- [x] Exactly five Review Focus modes are present and each is pinned to named tests in its owning task.
- [x] Every Task N has Files, Interfaces, all six required fields, and checkbox TDD steps with exact assertions/commands.
- [x] No unresolved decision, placeholder, schema change, new permission, or new dependency remains.
- [x] Type/function names are consistent across Tasks 1–9; Shared Foundations is a hard prerequisite rather than a duplicated implementation.

Implementation completion gate:

- [ ] All ten tasks executed in order and validated by a fresh reviewer.
- [ ] Tests added/updated and passing; no new full-suite failure beyond the documented baseline.
- [ ] `python scripts/check-translations.py --quiet` reports 54 locale folders and 0 problems.
- [ ] `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:assembleDebug` succeeds and `git diff` contains no schema/manifest-permission/dependency/targetSdk change.
- [ ] Documentation review confirms the README's existing setup/connections instructions remain accurate; no ADR is added because no schema or platform contract changed.
- [ ] No project convention, Shared Foundations ownership boundary, encrypted-secret rule, or unrelated dirty file was violated.
- [ ] Device QA covers TalkBack, rotation/back/process death, notification denial, offline ProjectChat, OAuth return/expiry, remote Finish on computer, and subscription cancel/timeout.

#### Task 11: Connection list counts

- **What:** Replace the silent `take(80)` and `take(150)` connection lists with an exact shown/total count and a localized "Show all" action.
- **Where:** `ui/screens/Connections.kt`, `res/values/`, tests.
- **How:** Keep the same bounds and reads; add the count and the expansion, with no new pagination dependency.
- **Why:** Audit item 14 lists both cuts as invisible, so hidden accounts and toolkits look like missing data (`docs/ui-ux-audit.md:259-272`).
- **Dependencies/Impacts:** Tasks 5-6 connection states; no bound changes.
- **Validation:** `ConnectionsLimitsTest` asserts both counts and the expansion.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ConnectionsLimitsTest.kt`

- [ ] **Step 1:** Write `accountsAndToolkitsShowExactCounts`.
- [ ] **Step 2:** Run and confirm the silent cuts.
- [ ] **Step 3:** Implement the counts and expansion.
- [ ] **Step 4:** Re-run the Connections suites.
- [ ] **Step 5:** Commit with `Connections: disclose list limits`.

# Appendix D - Home, Inbox, Focus, and Day Planning

**Spec:** `docs/ui-ux-audit.md` - Part 2 items 11-13 at `:211-255`, the shared visible-numbers row at `:259-272`, and the Home/Inbox P2 findings at `:384-430`; shared prerequisite `this file, Appendix A`.

> Normative annex. Execute after Appendix A and Appendix B. This annex owns Home/HomeNeeds, Inbox, Focus, and Plan my day.

## Home, Inbox, Focus, and Day Planning

### Context

- Plan my day currently applies a model proposal with no preview contract, clears scheduled times before the selected day for every task, and offers no undo (`tools/PlanTools.kt`).
- Focus exposes only 25/50, although the engine supports 5-120; the extend action silently stops at 120 (`ui/screens/Focus.kt`, `triggers/FocusAlarms.kt`).
- Home task snooze/dismiss is session-only; Inbox has four equal actions and a fixed 60-minute snooze.
- Linked mode uses a mirror database; unsupported planning mutations must stay disabled until a versioned RPC exists.

### Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| H1 | Plan application replaces only the rows it lists, keeps every unlisted `scheduledAt`, and undo restores only rows whose current values still match the snapshot. | default - vetoable | Keep the pre-day sweep and add a full schedule backup | The sweep deletes schedules the user never asked to change; exact-row undo is bounded and conflict-safe. |
| H2 | Snooze offers 10 minutes, 1 hour, and a custom value up to 24 hours, replacing every fixed 60-minute path. | default - vetoable | Keep the fixed 60-minute snooze and add one more preset | The fixed duration is invisible today (`docs/ui-ux-audit.md:61-65`); a bounded custom value covers the real need. |
| H3 | Focus exposes the engine range of 5-120 minutes with 25/50 as shortcuts, and the extend action reports the 120-minute ceiling instead of stopping silently. | default - vetoable | Add more fixed presets | The engine already supports the range; presets alone cannot express 90 minutes (`docs/ui-ux-audit.md:211-216`). |
| H4 | Linked mode keeps planning mutations disabled until a versioned RPC exists, and the UI explains why. | evidence `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt` | Mirror the mutation into the linked database | The mirror is not authoritative; a local write would diverge from the computer. |

#### Decisions to veto

- H1: Plan application replaces only listed rows and undo restores only unchanged rows. Flip with "Keep the pre-day sweep and add a full schedule backup with manual restore".
- H2: Snooze is 10 minutes, 1 hour, or a custom value up to 24 hours. Flip with "Keep the fixed 60-minute snooze".
- H3: Focus accepts 5-120 minutes with 25/50 shortcuts. Flip with "Keep only the 25/50 presets".


### Implementation Steps

#### Task D1: Strict plan preview, transaction, and conflict-safe undo

- **What:** Add a preview contract with date, counts, time range, work hours, buffer, exclusions, stale clears, and ownership; apply in one transaction; return a receipt; undo only unchanged rows.
- **Where:** `tools/PlanTools.kt`, `ui/cards/PlanProposalCard.kt`, `MainActivity.kt`, `triggers/DayPlan.kt`, `triggers/PlanSignals.kt`, tests.
- **How:** Validate every supplied block (ids, status, duplicates, day, work hours, end > start); disable Apply for an empty proposal; snapshot prior plan and every changed `scheduledAt`; remove the broad pre-day sweep; restore only rows whose current values match the snapshot; report conflicts.
- **Why:** Plan application can destroy schedules and has no recovery.
- **Dependencies/Impacts:** Shared Foundations B4 undo/confirm; Tasks A2 scheduled times.
- **Validation:** `DayPlanTest`, `PlanApplyTest`, and a new `PlanUndoTest` cover empty, valid, stale, conflict, and undo.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/tools/PlanTools.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/cards/PlanProposalCard.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/PlanApplyTest.kt`

- [ ] **Step 1:** Write `emptyProposalCannotApply`, `applyReturnsReceipt`, and `undoRestoresOnlyUnchangedRows`.
- [ ] **Step 2:** Run and confirm the current generic Apply fails.
- [ ] **Step 3:** Implement validation, transaction, receipt, and undo.
- [ ] **Step 4:** Re-run the plan suites.
- [ ] **Step 5:** Commit with `Planning: make apply reversible`.

#### Task D2: Preview loading, error, origin, calendar, and linked guard

- **What:** Add loading, error, retry, empty, and origin states; make calendar denial explicit; disable Plan my day in linked mode with an explanation.
- **Where:** `MainActivity.kt`, `PlanProposalCard.kt`, `ui/screens/Home.kt`, `Settings.kt`, tests.
- **How:** Replace `planSheet=true` with a state machine; catch proposal failures; offer Retry and Plan without calendar; keep Apply disabled until a valid proposal exists.
- **Why:** The current sheet can open with no content and calendar denial looks like an empty day.
- **Dependencies/Impacts:** D1; linked-mode parent restriction.
- **Validation:** `PlanShotsTest` and a new `PlanFlowTest` cover loading, failure, retry, empty, and linked disabled.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/cards/PlanProposalCard.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/PlanShotsTest.kt`

- [ ] **Step 1:** Write `openPlanFailureShowsRetry` and `linkedModeDisablesPlanning`.
- [ ] **Step 2:** Run and confirm the blank-sheet behavior.
- [ ] **Step 3:** Implement the state machine and calendar notice.
- [ ] **Step 4:** Re-run tests and record shots.
- [ ] **Step 5:** Commit with `Planning: add recoverable preview states`.

#### Task D3: Focus state machine, alarms, and tools

- **What:** Support 5-120 minutes, a custom value, +5, a calculated end time, and distinct End-with-outcome versus Abandon.
- **Where:** `focus/FocusPlan.kt`, `triggers/FocusAlarms.kt`, `tools/FocusTools.kt`, `data/Db.kt`, tests.
- **How:** Persist start/planned/end/paused state; schedule one exact alarm; at 120 disable extend; shortening below the deadline finishes without a past alarm; notification STOP is Abandon.
- **Why:** The current 25/50-only UI and silent extend no-op contradict the engine.
- **Dependencies/Impacts:** Exact alarm registry; Shared Foundations B4 confirm.
- **Validation:** `FocusPlanTest` and `FocusFlowTest` cover 5, 25, 50, 120, custom, +5, end, and abandon.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/focus/FocusPlan.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/FocusAlarms.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/FocusPlanTest.kt`

- [ ] **Step 1:** Write `focusAcceptsFiveTo120` and `extendAt120IsDisabled`.
- [ ] **Step 2:** Run and confirm the current 25/50 limitation.
- [ ] **Step 3:** Implement the state machine and alarm.
- [ ] **Step 4:** Re-run focus suites.
- [ ] **Step 5:** Commit with `Focus: support bounded custom duration`.

#### Task D4: Focus UI, end, and stop-abandon behavior

- **What:** Show 25/50/custom, the end time, +5, and two explicit commands: End with outcome and Abandon.
- **Where:** `ui/screens/Focus.kt`, `MainActivity.kt`, strings, tests.
- **How:** Use chips and a primary End; confirm Abandon; make notification STOP use the same abandon path; explain the difference in one line.
- **Why:** The current Stop action has two meanings.
- **Dependencies/Impacts:** D3.
- **Validation:** `FocusShotsTest` and `FocusFlowTest` assert both commands and confirmation.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Focus.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/FocusFlowTest.kt`

- [ ] **Step 1:** Write `endAndAbandonAreDistinct`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the UI and confirmation.
- [ ] **Step 4:** Re-run tests and shots.
- [ ] **Step 5:** Commit with `Focus: separate end from abandon`.

#### Task D5: Persisted Home task visibility and need context

- **What:** Persist Home task snooze/dismiss, show 5 of N with a full-list action, and include who/why in the need sheet.
- **Where:** `ui/screens/HomeNeeds.kt`, `Home.kt`, `Settings.kt`, tests.
- **How:** Store task keys alongside question/inbox keys; show exact snooze times; add a visible More action and the requester/reason lines.
- **Why:** Task snoozes currently reappear after restart and the sheet hides context.
- **Dependencies/Impacts:** Shared Foundations B1/A2.
- **Validation:** `HomeNeedsTest` asserts persistence across restart; `HomeNeedsShotsTest` records both themes.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/HomeNeeds.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Home.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/HomeNeedsTest.kt`

- [ ] **Step 1:** Write `taskSnoozeSurvivesRestart` and `needSheetShowsRequesterAndReason`.
- [ ] **Step 2:** Run and confirm the session-only behavior.
- [ ] **Step 3:** Implement persistence and context.
- [ ] **Step 4:** Re-run tests and shots.
- [ ] **Step 5:** Commit with `Home: persist task triage`.

#### Task D6: Home hierarchy and focus labels

- **What:** Add a 5-of-N explanation, a focus-next banner with Show all, visible More on every card, a labeled task checkbox, and distinct Home "Open focus timer" versus Task "Start 25-minute focus".
- **Where:** `Home.kt`, `HomeNeeds.kt`, strings, tests.
- **How:** Use one primary action per card; keep long-press as an optional shortcut, never the only route; localize labels.
- **Why:** Hidden gestures and unexplained limits make the home screen unpredictable.
- **Dependencies/Impacts:** D5.
- **Validation:** `HomeBlocksTest` and `DesignTokensTest` cover labels, target sizes, and visible actions.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Home.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/HomeBlocksTest.kt`

- [ ] **Step 1:** Write `everyHomeCardHasVisibleMore` and `taskCheckboxHasAccessibleName`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the hierarchy and labels.
- [ ] **Step 4:** Re-run tests and shots.
- [ ] **Step 5:** Commit with `Home: expose actions and limits`.

#### Task D7: Inbox hierarchy, snooze, archive, and mute

- **What:** Make Make task primary, open the shared snooze sheet, put Archive and Mute app behind More, and confirm mute.
- **Where:** `Inbox.kt`, `inbox/InboxActions.kt`, strings, tests.
- **How:** Archive offers 10-second undo; Mute app confirms because it suppresses current and future notifications; show the exact snooze time.
- **Why:** Four equal actions and a hidden irreversible mute are unsafe.
- **Dependencies/Impacts:** A3 snooze; Shared Foundations B4.
- **Validation:** `InboxTriageTest` and `InboxShotsTest` cover hierarchy, undo, confirm, and exact time.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Inbox.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/inbox/InboxActions.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/InboxTriageTest.kt`

- [ ] **Step 1:** Write `inboxHasOnePrimaryAction` and `muteRequiresConfirmation`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the hierarchy and safety.
- [ ] **Step 4:** Re-run tests and shots.
- [ ] **Step 5:** Commit with `Inbox: clarify triage actions`.

#### Task D8: Task snooze display and completion undo

- **What:** Show the chosen snooze duration and make completion undo restore the exact prior row without overwriting concurrent edits.
- **Where:** `Tasks.kt`, `ui/TaskPresentation.kt`, tests.
- **How:** Use the shared snooze sheet; capture the full row; restore only if the row still matches the completed snapshot; report a conflict otherwise.
- **Why:** The current label hides 60 minutes and undo can clobber edits.
- **Dependencies/Impacts:** A2/A3; Shared Foundations B2.
- **Validation:** `TasksBehaviourTest` and `TaskPresentationTest` cover exact label, undo, conflict, and expiry.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/TaskPresentation.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/TaskPresentationTest.kt`

- [ ] **Step 1:** Write `snoozeLabelShowsChosenTime` and `completionUndoRejectsConcurrentEdit`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the snapshot and conflict check.
- [ ] **Step 4:** Re-run tests.
- [ ] **Step 5:** Commit with `Tasks: make snooze and undo explicit`.

#### Task D9: Equal-tap approvals

- **What:** Make approval buttons equal-width neutral single taps and remove `HoldToApprove` from Voice and Assistant.
- **Where:** `ui/screens/ApprovalCard.kt`, `Voice.kt`, `AssistantSheet.kt`, tests.
- **How:** One callback per decision; no dominant Approve; no 900 ms hold; preserve the same semantics in cards, calls, and sheets.
- **Why:** One action must have one accessible behavior.
- **Dependencies/Impacts:** Onboarding C3.
- **Validation:** `ApprovalSheetPillTest` and `CallAgentTest` assert equal taps and no hold.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ApprovalCard.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Voice.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/CallAgentTest.kt`

- [ ] **Step 1:** Write `approveAndDeclineAreSingleTaps`.
- [ ] **Step 2:** Run and confirm the hold behavior.
- [ ] **Step 3:** Implement equal taps.
- [ ] **Step 4:** Re-run tests.
- [ ] **Step 5:** Commit with `Approvals: use one tap everywhere`.

#### Task D10: Whole-workstream verification

- **What:** Run the Home, Inbox, Focus, planning, task, screenshot, and translation gates.
- **Where:** Test suites and device QA.
- **How:** Compare the full suite against the baseline recorded for this machine; record light/dark shots; verify 48dp targets and linked-mode disabled planning.
- **Why:** The workstream crosses four screens and a background planner.
- **Dependencies/Impacts:** D1-D9.
- **Validation:** All named suites pass; no new failing class; device QA on the `.test` app.
- **Files:**
  - Test: `app/src/test/java/com/past9/phoneaos/`

- [ ] **Step 1:** Run the full unit suite and translation gate.
- [ ] **Step 2:** Inspect recorded screenshots in both themes.
- [ ] **Step 3:** Verify plan undo, focus end/abandon, Inbox mute, and Home persistence on the device.
- [ ] **Step 4:** Commit the final workstream changes.

### Validation gate

- [ ] Plan apply is previewed, transactional, and undoable.
- [ ] Linked mode cannot mutate planning.
- [ ] Focus supports 5-120 and distinguishes End from Abandon.
- [ ] Home task snooze/dismiss persists; Inbox has one primary action and confirmed mute.
- [ ] Full suite matches the baseline with no new failures.

#### Task D11: Home list limit and the hidden General collapse

- **What:** Disclose the Home task limit and the single-item General focus, and make both actionable.
- **Where:** `ui/screens/Home.kt`, `ui/screens/HomeNeeds.kt`, `res/values/`, tests.
- **How:** Show the exact shown/total count with a localized "Show all" action instead of the silent `take(5)`, and turn `focusNextOnly` into a visible toggle with a one-line explanation (`Home.kt:150,153-156`).
- **Why:** Audit item 14 names both as invisible numbers: the user cannot tell that more tasks exist or why General shows one row.
- **Dependencies/Impacts:** D3/D4 card surfaces; no bound changes, disclosure only.
- **Validation:** `HomeLimitsTest` asserts the count, the expansion, and the toggle state after rotation.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Home.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/HomeLimitsTest.kt`

- [ ] **Step 1:** Write `homeShowsExactHiddenCountAndExpands` and `generalFocusIsAToggleWithExplanation`.
- [ ] **Step 2:** Run and confirm the silent `take(5)`/`focusNextOnly` behavior.
- [ ] **Step 3:** Implement the count, expansion, and toggle.
- [ ] **Step 4:** Re-run the Home suites and shots.
- [ ] **Step 5:** Commit with `Home: disclose task limits`.

# Appendix E - Settings, Machines, and Browser

> Normative annex. Execute only after the main body gates and the listed predecessor tasks are satisfied.

**Goal:** Make Settings findable and safe to edit, quiet hours precise, machine connections validation-first and secret-safe, and the browser navigable and recoverable without weakening existing isolation or exact-alarm behavior.

**Architecture:** Keep domain rules in pure Kotlin types and stores, stage machine drafts until a successful probe, and expose browser WebView state through a typed `StateFlow` consumed by a small Compose UI layer. Shared Foundations remains the sole owner of accessible controls, load-error reporting, empty/error states, localization helpers, undo, and confirmation surfaces; this plan only consumes them.

**Tech Stack:** Kotlin 2.2.10, Jetpack Compose, Material 3 1.5.0-alpha29, Android SDK 37/minSdk 28/targetSdk 28, existing Room/DataStore/EncryptedSharedPreferences storage, sshj 0.39.0, Android WebView, JUnit4, Robolectric 4.16.1, and Roborazzi 1.75.0.

**Spec:** `docs/ui-ux-audit.md:168-205,259-269,292-329,347-350,384-446`; `docs/plans/ui-ux-audit-remediation-2026-11-25.md:267-279,331-390`; required predecessor `this file, Appendix A`.

### Global Constraints

- Modify only the phone app under `app/` and its tests/resources; do not change `wear/`, `wearproto/`, `watchface/`, `host/`, top-level `tools/`, `scripts/`, remote server-side code, or generated OpenUI. The app package `app/src/main/java/com/past9/phoneaos/tools/` remains in scope where browser workflows require it (`tools/BrowserTools.kt`); machine tools live in `app/src/main/java/com/past9/phoneaos/machines/MachineTools.kt`, which is also in scope. There is no `com/past9/phoneaos/tools/MachineTools.kt`. This is a direct user clarification from the 2026-11-25 validation request, not an interpretation of the top-level exclusion.
- Keep `targetSdk = 28`; downloaded-runtime execution depends on it (`app/build.gradle.kts:17-18,47`).
- Preserve exact alarms through `system/Alarms.kt` and `Wakes.rearm`; do not add a parallel scheduler or weaken the exact-alarm fallback (`system/Alarms.kt:46-70`; `triggers/Wakes.kt:177-180`).
- Add no permission, exported component, dependency, repository, or Room schema.
- Keep passwords, private keys, passphrases, API keys, and pairing material in existing encrypted storage; never place them in `Machine`, logs, notices, screenshots, or command history. Every new secret-bearing value (`MachineDraft`, `GeneratedKey`, `MachineCredentialBlob`, and `KeyImportResult.Validated` included) must redact its `toString()` and fail a secret-leak test.
- Do no blocking disk, Binder, PackageManager, encrypted-preference, SAF-stream, bitmap, or network work in composition; use `Loads.io`/`rememberLoaded` and coroutine dispatchers (`ui/Loads.kt:14-30`).
- Every interactive target is at least 48dp unless an existing platform control supplies an equivalent accessible target; never disable the global minimum interactive size.
- Every user-visible string, validation message, status reason, and accessibility description is localized through resources; model instructions and tool descriptions remain English.
- Reversible removals use the single `AppNotice` surface with a 10-second undo; irreversible removals use `ConfirmSheet` before execution (`ui/Sheets.kt:168-181,218-240`). Undo is conflict-safe: it never overwrites a newer edit, and the one-notice replacement rule commits the older action rather than accumulating callbacks.
- Keep stable list keys and bounded reads; expose the new caps: 50 commands per machine, 1,000 characters per redacted command, 64 KiB per imported/pasted key, and 2,048 characters per browser URL. Command history is process-memory only under D6; no raw output or unredacted command is an allowed alternative.
- Keep all existing numeric limits unless a task explicitly exposes one; in particular, isolated origins remain capped at 40 and test numbers at 5 (`browser/IsolatedOrigins.kt:16`; `browser/WhatsAppCall.kt:15`).
- Notification history remains 7 days; Inbox retention remains the separate 7/30/90 setting with default 30 (`system/NotificationReader.kt:58`; `data/Settings.kt:251-252`).
- Reminder test playback, per-reminder controls, `TaskSheet`, `DateTimeSheets`, `ReminderDnd`, `ReminderRingService`, `Reminders.kt`, and `ReminderEscalation.kt` belong to the Tasks plan. This plan changes only the global Reliability quiet-hours editor/read-write contract and their Settings entry; it may run Tasks-owned regression tests but must not edit those files.
- Wake word, media apps, screen automation, `WakeupsSheet`, and local-wake editors belong to the Watch/Screen plan; preserve their existing Settings rows without changing behavior. This plan owns the single global `quiet_hours` editor in Reliability. The roadmap names `this file, Appendix F` for that work, but it is not present in this checkout; when it lands it must consume `Wakes.quiet` read-only or route to Reliability. If a second quiet-hours writer exists by Task 3, stop for owner alignment; there is no second quiet-hours editor in current source.
- Preserve the machine “run without asking” risk copy in both states (`strings_accounts.xml:50-52`).
- Full-suite baseline: compare against the machine's recorded run (2026-11-25 snapshot: HandoffTest 3, MachinesTest 4, NeedSwipeTest 3, RuntimePacksTest 1, ScreenSessionTest 7, TakesTest 5, and TranslationsCheckTest 2). Any new or renamed failing class is a regression, and any reduction must be explained. Translation gate: `python scripts/check-translations.py --quiet`.
- Non-vetoable safety invariants: machine validation/probe precedes encrypted save; changed SSH host keys are refused; Open URL and handoff accept HTTP(S) without userinfo only; handoff is exact-engine/exact-host/exact-question and single-active; no history stores output or unredacted secrets. A veto path may change a finite bound or normalization rule, never remove these invariants.
- Before every task commit, inspect `git status` and stage only that task's owned paths; never use `git add .` or broad resource staging that could capture another workstream's dirty files. Review `git diff --cached` before committing.

### Review Focus

- A failed machine test or auth-mode switch could overwrite a working row or leave a stale password/key — pinned by Task 4 tests `failedTestPreservesPriorMachineAndSecret`, `passwordToKeyClearsOldPassword`, and `keyToPasswordClearsOldKey`.
- Imported keys or command history could persist secrets or grow without bound — pinned by Task 6 tests `historyKeepsNewestFifty`, `historyRedactsSecretsAndNeverStoresOutput`, and Task 7 tests `oversizedKeyRejectedBeforeEncryptedSave`, `validOpenSshKeyLoadsWithPassphrase`.
- Equal or malformed quiet-hours endpoints could silence the wrong window or skip rearming — pinned by Task 3 tests `equalStartAndEndCannotSave` and `overnightRangePersistsAndRearmsOnce`.
- Browser Back or Hand back could navigate the web or answer the wrong pending question — pinned by Task 8 test `screenBackDoesNotNavigateWeb` and Task 9 tests `redirectedHostRejectsHandBackAndDoesNotAnswerQuestion` and `handBackAnswersOnlyMatchingQuestion`.
- Settings could save a blank identity or delete a runtime before the user understands the effect — pinned by Task 1 test `blankNameCannotSave` and Task 2 test `runtimeDeleteWaitsForConfirmationAndDisclosesSignOut`.

---

### Decisions to veto

- **D1:** Settings search immediately filters localized title, summary, and section text case-insensitively, with stable section/item keys and a clear-action empty state. Flip with: “Make Settings search section titles only.”
- **D2:** Quiet-hours edits are staged and committed only by an explicit Save, unlike the current immediate-write chips. Flip with: “Persist each picker change immediately.”
- **D3:** Android system Back leaves the Browser screen; only the separate Web back control navigates web history. Flip with: “Make system Back navigate web history before leaving the screen.”
- **D4:** Browser Open URL accepts only normalized HTTP/HTTPS URLs without userinfo, capped at 2,048 characters; bare hosts normalize to HTTPS. Flip with: “Use a different finite URL cap or normalization rule.” Schemes and userinfo are non-vetoable safety invariants.
- **D5:** A browser handoff is exact-engine/exact-host/exact-question, single-active, process-local, and invalidated by a profile switch, redirect to another host, or process death. Flip with: “Persist an encrypted exact-owner/exact-host handoff with a finite expiry and revalidation.” Cross-host or simultaneous handoffs remain prohibited.
- **D6:** Redacted machine command history is process-memory only, newest 50 per machine, with each command shortened to 1,000 characters and no output stored. Flip with: “Persist redacted command text in existing preferences” after explicit acceptance of the residual privacy risk and a documented deletion/retention policy. Unredacted commands or output are never permitted.
- **D7:** SAF/pasted OpenSSH private keys are capped at 64 KiB and validated by sshj before any encrypted write. Flip with: “Use a different finite key-byte cap or another explicitly validated key envelope while retaining bounded off-main reading and validation-before-save.” Saving before validation is not a permitted flip.
- **D8:** Duplicate machine endpoints are compared by normalized host plus port, excluding the machine being edited. Flip with: “Treat usernames or gateways as part of endpoint identity.”
- **D9:** A machine probe has a 40-second total deadline in addition to the existing 15-second connect and 20-second command timeouts. Flip with: “Use a different finite total deadline while retaining all three bounds.”
- **D10:** New machine credential commits use a versioned encrypted blob plus an atomic plain-preference pointer; downgrade to an older build after such a commit is unsupported and requires forward-fix. Flip with: “Design and test a backward-compatible dual-read/dual-write format before enabling downgrade support.”

### 1. Context

The audit was generated from an older branch and several findings are stale. This plan follows current source, not the audit's obsolete line references.

| Current fact | Evidence and excerpt |
|---|---|
| Settings has no generic value editor. Only user name and agent name open the editor. | `ui/screens/Settings.kt:186-187` binds `setUserName`/`setAgentName`; `:366-368` renders one `SheetField` and currently hard-codes `primaryEnabled = true`. The audit's generic editor claim at `docs/ui-ux-audit.md:82,319` is stale. |
| Settings is one long scroll with existing section headers, corrupted separators, and immediate runtime deletion. | `ui/screens/Settings.kt:181-351`; `Â·` occurs at `:189,195,198`; runtime deletion calls `actions.onDeleteRuntime()` directly at `:221`. |
| Runtime deletion removes the shared runtime directory, including sign-in files. | `runtime/SubscriptionRuntime.kt:53-57,74-87,102-113`; `delete()` is `dir.deleteRecursively()` at `:103`. The confirmation copy must disclose both download removal and sign-out. |
| Quiet hours are only Off plus three presets. | `ui/screens/Reliability.kt:139-151`; the stored/default rule is `23:00-07:00`, with `start == end` meaning off (`triggers/Proactive.kt:21-45`). |
| Notification retention is 7 days; Inbox retention is separate and defaults to 30. | `system/NotificationReader.kt:15-17,58`; `data/Settings.kt:251-252`; `inbox/InboxCollect.kt:39-40`. No task changes these values. |
| Machine detail already exists as `MachineSheet`; the defect is commit/test order and incomplete feedback, not a missing detail screen. | `ui/screens/Machines.kt:153-259`; `connect()` saves at `:187-189` before `onTest` at `:189`. |
| Auth transitions can retain stale encrypted secrets. | `MainActivity.kt:1454-1463` calls `setCredentials` only when a new password/key is nonblank; `MachineStore.setCredentials` already supports clearing all three slots (`machines/Machines.kt:71-73`). |
| Machine status discards the real reason and timestamp in the tile. | `ui/screens/Machines.kt:81-99,141-145` stores only `String?`; `MachineService.test` returns a raw message (`machines/MachineTools.kt:24-32`), and SSH errors are English (`machines/Ssh.kt:51-64,93-96`). |
| Browser already has exactly one screen-level Back exit. | `ui/screens/Browser.kt:53-54` calls `onClose`; `MainActivity.kt:1328` pops the route; `ChatHeaderAndComposerTest.kt:121-124` asserts one Back and no Close. Do not replace this with another exit. |
| Browser has no web back/forward/reload UI and does not render blank/error/notice recovery. | Negative search in `ui/screens/Browser.kt` for `forward|reload|lastError|notice|canGo` returns no matches. `BrowserEngine` has only `back()` (`browser/BrowserEngine.kt:520-523`) and volatile `notice`/`lastError` (`:47-52`) that the screen never collects. |
| BrowserSheet already has inline validation; its remaining defects are raw English and immediate isolated-site removal. | `ui/screens/BrowserSheet.kt:61-65,96-99`; removal executes at `:82-85`; English validation originates in `browser/IsolatedOrigins.kt:28-44`. |
| Existing low-level patterns exist, but Shared Foundations exports remain a hard predecessor. | `IsolatedOrigins.Parsed` is sealed (`browser/IsolatedOrigins.kt:18-20`); `SheetField` supports inline errors (`ui/Sheets.kt:274-303`); `ConfirmSheet` is the destructive gate (`:168-181`); `AppNotice.say` supports a 10-second undo (`:238-240`); `rememberLoaded` runs off-main (`ui/Loads.kt:20-30`). Negative searches `fun ErrorState|class ErrorState` under `app/src/main` and `actionLabel: String? = null` under `ui/Components.kt` found no matches; current `EmptyState` has no action slot (`ui/Components.kt:209-218`). |
| Exact alarms and targetSdk are deliberate safety contracts. | `app/build.gradle.kts:17-18,47`; `system/Alarms.kt:46-70`. |
| The full-suite and translation baselines are documented. | `the 2026-11-25 baseline recorded before this plan (not stored in this repo)` records 2,907 tests, 25 failed, 9 skipped; `docs/plans/ui-ux-audit-remediation-2026-11-25.md:32` records the translation gate. |
| Automation allowlists are free text saved as typed, and malformed macro/intent lines are never surfaced. | `ui/screens/MacroSheet.kt:81,101` writes on each edit; `automation/MacroDroid.kt:88-90` splits macro names; `automation/AndroidIntents.kt:215-221` accepts a bare action as `*` and never reports a malformed package. |

Negative searches that shape scope:

- `TimePicker|rememberTimePickerState` has no match under `ui/screens/`; the quiet-hours picker must be added locally.
- `history|OpenDocument|ActivityResultContracts.OpenDocument` has no match in `ui/screens/Machines.kt`; command history and key import are new.
- `this file, Appendix A` exists and fixes the shared `EmptyState.action`, `ErrorState`, accessible choice/icon, safe `AppNotice`, and destructive-action contracts (`:138-188,316-322,358-376`). Implementation must verify its READY validator verdict and landed exports with a consumer-contract test before Task 1. The load-error channel required by this workstream remains a Shared Foundations owner contract; if it is not exported by B2, stop for owner alignment rather than adding a screen-local channel.

### 2. Goal and Non-Goals

#### Goal

- Add searchable, grouped Settings with stable keys, safe name editing, localized summaries, and explicit destructive confirmation.
- Replace quiet-hour presets with staged start/end `TimePicker` controls, overnight validation, a visible `23:00–07:00` summary, and exact-alarm-safe rearming.
- Stage machine edits in `MachineDraft`; validate and probe before commit; preserve prior rows/secrets on failure; show typed status reasons, timestamps, Retest, bounded redacted history, and SAF key import.
- Add distinct Screen back and Web back, web forward/reload, blank/error/notice recovery, validated handoff targeting, localized validation, accessible security/helper semantics, and undo-or-confirm removal in Browser settings.
- Validate Automation's macro and app-intent allowlists line-by-line before they are saved; a malformed line shows a localized inline error and is not persisted.

#### Non-Goals

- Do not redo Browser's existing screen-level Back exit, `MachineSheet` detail screen, or BrowserSheet's inline-validation layout.
- Do not introduce a generic Settings value editor; the only name editor remains user name and agent name, and the existing Automation allowlist fields keep their current shape.
- Do not change reminder playback, per-reminder controls, notification retention, Inbox retention, or exact-alarm scheduling policy.
- Do not remediate wake word, media apps, screen automation, Wear, host, top-level `tools/` scripts, or generated OpenUI. Required app-side changes under `com.past9.phoneaos.tools` remain in scope.
- Do not change machine command execution or approval policy; preserve the existing trusted/off risk copy.
- Do not add a Room schema, migration, permission, dependency, repository, or new scheduler.
- Do not redesign the app's visual identity or replace existing shared components.

### 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|---|---|---|---|
| S1 | Consume Shared Foundations for accessibility, load errors, empty/error states, localization, undo, and confirmation; do not create local substitutes. | evidence `docs/plans/ui-ux-audit-remediation-2026-11-25.md:121-135,211-218` | Duplicate primitives in each screen | The roadmap assigns these contracts to Shared Foundations, preventing divergent behavior. |
| S2 | Blank user/agent names show inline error and disable Save; valid names are trimmed and saved once. | evidence `docs/ui-ux-audit.md:328`; `ui/screens/Settings.kt:366-368` | Keep blank names or silently restore the old value | Prevents accidental identity loss and makes the disabled action explicable. |
| D1 | Settings search filters title, summary, and section text immediately and case-insensitively; stable keys identify sections/items. | default — vetoable | Search section titles only; debounce a remote search | The list is local and about 40 rows, so immediate local filtering is simple and predictable. |
| S3 | Runtime deletion uses the existing one-step `ConfirmSheet`, not typed/phrase confirmation. | evidence `ui/Sheets.kt:168-181`; negative search `typed confirmation|phrase confirmation|confirmPhrase` under `app/src/main` and `docs/` found no existing pattern | Add a new typed-confirmation component | Reuse the project's destructive gate; no direct user evidence requires typed confirmation. |
| S4 | Reversible Settings/Browser removals use `AppNotice` undo for exactly 10 seconds; irreversible fallback uses `ConfirmSheet`. | evidence `docs/plans/ui-ux-audit-remediation-2026-11-25.md:28,99`; `ui/Sheets.kt:238-240` | Confirm every reversible removal | Matches the existing destructive-action contract and 10-second action overload. |
| S5 | Quiet hours retain the current `23:00–07:00` default and `off` representation; equal endpoints are invalid while editing. | evidence `triggers/Proactive.kt:22,37-44` | Treat equal endpoints as 24-hour quiet | Existing engine semantics define equal endpoints as off, so silently changing them would be unsafe. |
| D2 | Quiet-hours picker edits are staged until Save. | default — vetoable | Persist each picker change immediately | Avoids mixed commits and lets validation/rearm finish before the UI reports success. |
| S6 | Notification retention remains 7 days; Inbox remains 7/30/90 with default 30. | evidence `system/NotificationReader.kt:58`; `data/Settings.kt:251-252` | Correct the audit by changing notification retention to 30 | The audit is stale; changing policy silently would delete or retain different user data. |
| S7 | Machine edits use a local `MachineDraft`; the draft is normalized/validated, probed without store writes, and committed only after success. | evidence `docs/ui-ux-audit.md:177-181,321-329`; `ui/screens/Machines.kt:181-190` | Save then test, or test the persisted row | A failed attempt must not alter a working machine or its encrypted credentials. |
| D8 | Duplicate endpoint identity is normalized host plus port, excluding the current machine id. | default — vetoable | Include username or gateway in identity | Two SSH endpoints at the same host/port are operationally duplicate even when accounts differ; the inline error explains the collision. |
| S8 | Password→key clears the password; key→password clears the key; inactive passphrases are cleared on every commit. | evidence `docs/ui-ux-audit.md:179-181`; `machines/Machines.kt:68-73` | Clear only when a replacement secret is typed | `MachineStore.setCredentials` already writes all three slots and supports explicit nulls; the same rule must survive failed probes and commits. |
| D6 | Keep redacted command history in process memory: newest 50 per machine, at most 1,000 characters each, no output. | default — vetoable | Persist redacted text in preferences/Room; keep metadata only | The restrictive default avoids a new plaintext privacy store while retaining bounded, useful session history. Persistence requires the explicit D6 flip and a retention/deletion contract; unredacted text/output is never allowed. |
| D7 | Import/paste OpenSSH private keys, at most 64 KiB, and validate with sshj before encrypted save. | default — vetoable | Accept another validated envelope; require pasted text only; use another finite cap | A narrow envelope plus SAF avoids storage permission and prevents malformed material from replacing a working secret. Validation ordering is non-vetoable. |
| S9 | Keep host-key pinning and refuse changed host keys. | evidence `machines/Ssh.kt:40-44,82-96` | Auto-accept a changed key | Existing SSH identity protection is a security invariant. |
| S10 | Preserve machine trusted/off copy and behavior exactly. | evidence `strings_accounts.xml:50-52` | Rewrite the risk explanation | The current copy already explains both states correctly. |
| S11 | Browser keeps one Screen back exit and adds separate Web back/forward/reload controls with enabled semantics. | evidence `ui/screens/Browser.kt:53-54`; `ChatHeaderAndComposerTest.kt:121-124`; `docs/ui-ux-audit.md:183-187` | Replace the header Back with web navigation | Screen navigation and page navigation have different effects and must remain distinguishable. |
| D3 | Android system Back continues to leave the Browser screen. | default — vetoable | Web back first, screen exit only at history start | Preserves current navigation behavior and avoids hidden web navigation from a system gesture. |
| D4 | Open URL accepts only HTTP/HTTPS, no userinfo, maximum 2,048 characters; bare hosts normalize to HTTPS. | default — vetoable | Another finite cap or normalization rule; unsafe schemes/userinfo are rejected | Restrictive parsing prevents local-file/script injection and accidental credential exposure. Only the finite bound/normalization is vetoable. |
| S12 | Blank/error pages offer Reload and Open URL; notices show localized detail with Dismiss while keeping the page visible. | evidence `docs/ui-ux-audit.md:183-187`; `browser/BrowserEngine.kt:47-52,225-234` | Keep the WebView's raw error page or a dead blank screen | Gives every terminal state a concrete recovery action without replacing a usable page for a transient notice. |
| D5 | Handoff requires an existing exact selected owner/profile engine and HTTP(S) host; one process-local handoff is active; profile switch, host redirect, or process death invalidates Hand back. | default — vetoable | Persist an encrypted exact-owner/exact-host snapshot with a finite expiry and revalidation; allow cross-host redirects | The restrictive default avoids acting on the wrong profile or host after a process/profile change. Unsafe cross-host or simultaneous-handoff alternatives are not permitted. |
| S13 | Isolated-site and test-number removal use conflict-safe undo when a restorable snapshot exists; otherwise confirmation precedes removal. | evidence `docs/plans/ui-ux-audit-remediation-2026-11-25.md:28,162,181` | Always confirm, or always remove immediately | Preserves recoverability while keeping an explicit gate for non-restorable cases and never clobbering a newer edit. |
| S14 | No Room/schema change is necessary. | evidence `machines/Machines.kt:34-76`; `data/Settings.kt:251-256,378-429` | Add machine history/status columns | Existing machine JSON, preference extras, and encrypted secret keys cover the required state; credential version pointers are additive preferences, not Room fields. |
| S15 | Keep existing numeric limits unchanged except the new explicitly exposed caps in Global Constraints. | evidence `docs/plans/ui-ux-audit-remediation-2026-11-25.md:29,53,97` | Silently raise audited caps | Hidden policy changes increase resource/privacy exposure and are outside this remediation. |
| S16 | Extract focused domain/UI files rather than expanding every existing screen without boundaries. | judgment | Put all new logic into the existing large files | Pure validation/state types and small UI surfaces are independently testable and easier to review. |
| S17 | Top-level `tools/` is excluded, but the app package `com.past9.phoneaos.tools` remains in scope for browser tool changes, and `com.past9.phoneaos.machines` for machine tool changes. | evidence `docs/plans/ui-ux-audit-remediation-2026-11-25.md:21`; `docs/ui-ux-audit.md:589-593` | Forbid all directories named `tools` | The audit excludes repository-level tooling scripts, not the phone app's tool implementations. |
| S18 | Automation allowlists validate each macro/intent line before persistence; malformed lines show an inline error and are not saved, while `*` and exact packages stay accepted. | evidence `docs/ui-ux-audit.md:311-319`; `ui/screens/MacroSheet.kt:81,101`; `automation/AndroidIntents.kt:215-221` | Keep saving free text and rely on silent non-matches | Item 18's allowlist row otherwise lets a rule look active while it can never match. |
| D9 | A machine probe has a 40-second total deadline in addition to the existing 15-second connect and 20-second command timeouts. | default — vetoable | No total deadline; a different finite deadline | `Ssh.kt:67` and `machines/MachineTools.kt:27` bound individual phases, but DNS/setup and combined work still need a finite user-visible timeout. |
| D10 | New machine credential commits use a versioned encrypted blob plus an atomic plain-preference pointer; downgrade after such a commit is unsupported and requires forward-fix. | default — vetoable | Best-effort writes to the two existing files; backward-compatible dual-write | `SettingsStore` keeps plain prefs and encrypted prefs separate (`data/Settings.kt:95-107`), so snapshot/rollback alone cannot guarantee a complete old-or-new state after process death. |

### 4. Architecture

```mermaid
flowchart TD
    SF[Shared Foundations] --> SET[Settings search/name/confirm]
    SF --> REL[Reliability quiet hours]
    SF --> MACH[Machine draft/status/history/import]
    SF --> BUI[Browser UI/recovery]
    SF --> BSH[Browser settings undo/i18n]
    SF --> AUTO[Automation allowlist validation]
    AUTO --> MSHEET[MacroSheet inline errors]
    DRAFT[MachineDraft + validation] --> PROBE[Store-free deadline-bounded SSH probe]
    PROBE -->|success only| COMMIT[Versioned crash-consistent MachineStore commit]
    DRAFT --> MACH
    ENGINE[BrowserEngine typed UI state] --> BUI
    HANDOFF[BrowserHandoff target/validator] --> BUI
    ORIGINS[Typed origin/number errors] --> BSH
```

#### File structure

| File | Single responsibility after this plan |
|---|---|
| `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt` | Searchable grouped row model, name editor, runtime confirmation, existing row behavior. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/MacroSheet.kt` | Inline macro/app-intent allowlist errors; saves only clean lines; webhook and test behavior unchanged. |
| `app/src/main/java/com/past9/phoneaos/automation/MacroDroid.kt` | `MacroRules.problems` for macro-name lines; execution and approval behavior unchanged. |
| `app/src/main/java/com/past9/phoneaos/automation/AndroidIntents.kt` | `IntentRules.problems` for action/package lines; dispatch and approval behavior unchanged. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/Reliability.kt` | Existing reliability checks plus consumption of the quiet-hours editor; reminder self-test remains untouched. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/ReliabilityQuietHours.kt` | Pure quiet-hours draft validation and embedded TimePicker editor. |
| `app/src/main/java/com/past9/phoneaos/machines/MachineDraft.kt` | Draft normalization/validation, typed test/commit results, credential-transition rules. |
| `app/src/main/java/com/past9/phoneaos/machines/MachineHistory.kt` | Redaction, 50-entry process-memory ring, 1,000-character bound, serialized record/load; no JSON preference store. |
| `app/src/main/java/com/past9/phoneaos/machines/MachineKeyImport.kt` | Bounded SAF/pasted-key read and key-file shape validation. |
| `app/src/main/java/com/past9/phoneaos/machines/MachineProbe.kt` | Store-free, deadline-bounded SSH probe; cannot persist a row, pin, or secret. |
| `app/src/main/java/com/past9/phoneaos/machines/Machines.kt` | Existing machine JSON plus serialized, crash-consistent versioned credential commit and load-error state. |
| `app/src/main/java/com/past9/phoneaos/machines/MachineTools.kt` | Existing agent command/approval behavior plus process-memory history recording around execution. |
| `app/src/main/java/com/past9/phoneaos/machines/Ssh.kt` | Typed SSH failure kinds and private-key validation without network access. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/Machines.kt` | Draft editor, typed status/Retest, bounded history, SAF import UI. |
| `app/src/main/java/com/past9/phoneaos/browser/BrowserUiState.kt` | Typed browser error/notice state, URL parsing, blank/security classification. |
| `app/src/main/java/com/past9/phoneaos/browser/BrowserEngine.kt` | Main-thread WebView navigation and reactive UI state; legacy agent-facing fields remain. |
| `app/src/main/java/com/past9/phoneaos/browser/BrowserHandoff.kt` | Handoff target, single-active claim, profile/host/question validation. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/BrowserUi.kt` | Testable browser scaffold, controls, recovery states, security/helper semantics. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/Browser.kt` | Engine/profile selection and action wiring around `BrowserUi`. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/BrowserSheet.kt` | Localized inline errors, undo/confirm removal, localized warning. |
| `app/src/main/java/com/past9/phoneaos/browser/IsolatedOrigins.kt` | Same origin policy with typed validation reasons instead of English UI strings. |
| `app/src/main/java/com/past9/phoneaos/browser/WhatsAppCall.kt` | Typed test-number validation reasons; agent-facing `why()` text stays English. |
| `app/src/main/java/com/past9/phoneaos/data/Settings.kt` | Restore helpers plus synchronous secret/plain-preference commit primitives for versioned machine credentials; existing retention/quiet/origin keys remain unchanged. |
| `app/src/main/java/com/past9/phoneaos/triggers/Wakes.kt` | Clear the quiet-hours rearm marker only after the existing rearm path completes; no scheduler policy change. |
| `app/src/main/java/com/past9/phoneaos/MainActivity.kt` | Wire machine commit/probe/history, browser navigation/handoff, runtime deletion, and restore actions. |
| `app/src/main/java/com/past9/phoneaos/tools/BrowserTools.kt` | Strict handoff engine/profile/URL validation before asking the user. |
| `app/src/main/res/values/strings_*.xml` and locale counterparts | All new copy, plurals, errors, status reasons, and accessibility descriptions. |

### 5. Contracts

#### 5.1 Shared Foundations contracts consumed, not implemented here

- Consume the landed Shared Foundations API: `EmptyState(..., action: (@Composable () -> Unit)?)` and `ErrorState(title, line, ..., detail, onRetry, onDismiss)` (`this file, Appendix A:142-168`), accessible `ChoiceCard`/`MorphIconButton`, safe `AppNotice`, shared localization/semantics, and the owner-provided load-error channel.
- Entry gate: the predecessor has a READY `plan-validator` verdict, its exports have landed, and a consumer-contract test compiles/executes against them. Adapt call sites to the landed API only; never fork behavior or invent a screen-local substitute.
- Existing exact primitives remain `AppNotice.say(text, action, durationMs = 10_000, onAction)` (`ui/Sheets.kt:238-240`), `ConfirmSheet(...)` (`:168-181`), `SheetField(..., isError, supportingText)` (`:274-303`), and off-main `rememberLoaded` (`ui/Loads.kt:20-30`). Loader exceptions must reach the Shared Foundations load-error channel, never a silent catch.

#### 5.2 Settings

```kotlin
enum class SettingsSectionId { YOU, POWER, ROUTING, RUNTIME, VOICE, BACKGROUND, INBOX, PLACES, AUTOMATION, SCREEN, BROWSER, LINKED, DATA }

data class SettingsEntry(
    val key: String,
    val section: SettingsSectionId,
    val title: String,
    val summary: String,
    val icon: ImageVector,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val trailing: (@Composable () -> Unit)? = null,
    val onClick: () -> Unit,
)

enum class NameField { USER_NAME, AGENT_NAME }
data class NameDraft(val value: String) {
    val trimmed: String get() = value.trim()
    val canSave: Boolean get() = trimmed.isNotEmpty()
}
```

- Stable item keys are: YOU `you-name`, `you-agent-name`, `you-pin-home`, `you-style`, `you-language`; POWER `power-api-key`, `power-subscription`, `power-provider`, `power-model`, `power-helpers`, `power-change-key`; ROUTING `routing-chat`, `routing-routine`, `routing-watcher`; RUNTIME `runtime-open`, `runtime-model`, `runtime-helpers`, `runtime-delete`; VOICE `voice-open`, `voice-assistant`, `voice-watch`; BACKGROUND `background-reliability`, `background-handoffs`, `background-wakeups`, `background-next-only`, `background-wake-word`, `background-week-start`, `background-spoken`, `background-morning`, `background-battery`; INBOX `inbox-open`; PLACES `places-open`; AUTOMATION `automation-open`, `macro-open`, `media-open`; SCREEN `screen-open`, `screen-runs`; BROWSER `browser-open`; LINKED `linked-open`; DATA `data-recordings`, `data-clear-chat`, `data-reset`. Compose test tags are `settings-item-<key>`, and section keys/tags are `settings-section-<id>`.
- `SettingsLoaders.browser` changes from `suspend () -> String` to `suspend () -> List<String>` so the Composable can localize the summary.
- `SettingsLines` adds `weekStartDay: DayOfWeek? = null`; `MainActivity` loads it through `rememberLoaded`, replacing the composition-time read at `Settings.kt:178`. Until loaded, the week-start row shows no invented day and is disabled via `SettingsEntry.enabled`.
- `InboxSettingsSnapshot(autoTask, days, muted, apps)` is loaded through `rememberLoaded` when the Inbox sheet opens, replacing the composition-time preference reads at `Settings.kt:414-418`; writes are dispatched off-main.
- `SettingsActions` keeps its existing field names; `onDeleteRuntime` becomes `val onDeleteRuntime: suspend () -> Boolean = { true }` so confirmation can distinguish success from failure. Runtime confirmation remains local UI state around that callback.
- Search query, open name field, and nonsecret name draft use `rememberSaveable`; recomposition does not reset them, and rotation/process restoration preserves them. Confirmation/busy state is process-local and never auto-confirms after restoration.
- A row whose row click would duplicate its trailing Switch/RadioButton exposes one merged accessible action: the control changes the value and the row does not fire a second click. The Screen row is the exception: its row click opens setup/allows the session, so it keeps that distinct action as a separately named 48dp control. Every visible `SettingsEntry` has a unique nonblank key; tests cover API-key, subscription, and no-power conditional inventories rather than only the named examples.

#### 5.3 Reliability quiet hours

```kotlin
data class QuietHoursDraft(
    val enabled: Boolean,
    val start: LocalTime,
    val end: LocalTime,
) {
    val valid: Boolean get() = !enabled || start != end
    fun toQuietHours(): QuietHours =
        if (enabled) QuietHours(start, end) else QuietHours(LocalTime.MIDNIGHT, LocalTime.MIDNIGHT)
}

sealed interface QuietHoursSaveResult {
    data class Saved(val exactAlarmAvailable: Boolean) : QuietHoursSaveResult
    data object StorageFailed : QuietHoursSaveResult
    data object RearmFailed : QuietHoursSaveResult
}

@Composable
internal fun QuietHoursEditor(
    initial: QuietHours,
    onSave: suspend (QuietHours) -> QuietHoursSaveResult,
    onRetryRearm: suspend () -> QuietHoursSaveResult,
)
```

- Missing/corrupt stored values continue to resolve to `QuietHours()` = 23:00–07:00 (`triggers/Proactive.kt:22,41-45`; `triggers/Wakes.kt:27`).
- The editor stages changes, shows `HH:mm` values, allows overnight ranges, rejects equal endpoints, and persists the existing `quiet_hours` key only on Save. Non-secret draft/picker state is saveable across rotation.
- Save is single-flight through a `Mutex.tryLock`/busy guard. It sets additive marker `quiet_hours_rearm_pending=1`, commits `quiet_hours`, then calls `Wakes.rearm` exactly once. `Wakes.rearm` clears the marker only after its existing path completes; boot/update/time-change `Rearm.all` therefore also drains a crash-interrupted save. Retry calls only `onRetryRearm`, never rewrites the setting.
- `Saved(exactAlarmAvailable=false)` is a truthful saved-with-inexact-fallback result, not an exact-alarm success claim. The existing `ExactAlarms.set` fallback remains unchanged (`system/Alarms.kt:61-70`); no new scheduler is introduced.

#### 5.4 Machines

```kotlin
data class MachineDraft(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val user: String,
    val auth: MachineAuth,
    val via: String?,
    val trusted: Boolean,
    val hostKey: String?,
    val about: String,
    val password: String?,
    val privateKey: String?,
    val passphrase: String?,
    val publicKey: String?,
    val savedSecretAvailable: Boolean = false,
) {
    fun validate(others: List<Machine>): MachineValidation
    fun toMachine(probe: MachineTestResult.Success): Machine
}

enum class MachineField { HOST, PORT, USER, AUTH, SECRET, ENDPOINT }
enum class MachineValidationError { HOST_REQUIRED, HOST_INVALID, PORT_INVALID, USER_REQUIRED, SECRET_REQUIRED, ENDPOINT_DUPLICATE }
enum class MachineFailure { UNREACHABLE, TIMEOUT, AUTH, HOST_KEY_CHANGED, KEY_INVALID, STORAGE, CONFLICT, UNKNOWN }
sealed interface MachineValidation {
    data object Valid : MachineValidation
    data class Invalid(val field: MachineField, val reason: MachineValidationError) : MachineValidation
}
sealed interface MachineTestResult {
    data class Success(val about: String, val hostKey: String, val testedAt: Long, val durationMs: Long) : MachineTestResult
    data class Failure(val reason: MachineFailure, val testedAt: Long, val durationMs: Long) : MachineTestResult
}
data class MachineTestAttempt(val draft: MachineDraft, val result: MachineTestResult, val before: Machine? = null)
sealed interface MachineCommitResult {
    data class Saved(val machine: Machine) : MachineCommitResult
    data class Failed(val reason: MachineFailure) : MachineCommitResult
}
data class GeneratedKey(val privateKey: String, val publicKey: String) {
    override fun toString(): String = "GeneratedKey(publicKey=$publicKey)"
}
data class MachineCredentialBlob(
    val version: Int = 1,
    val ptr: String,
    val machineId: String,
    val password: String?,
    val privateKey: String?,
    val passphrase: String?,
) {
    override fun toString(): String = "MachineCredentialBlob(version=$version, ptr=$ptr, machineId=$machineId)"
}
data class MachineCommand(val at: Long, val command: String, val exit: Int?, val timedOut: Boolean, val durationMs: Long)
data class MachineStatus(val result: MachineTestResult, val checkedAt: Long)
data class MachineAbout(val os: String, val cores: Int?) {
    companion object {
        fun parse(stored: String): MachineAbout {
            val match = Regex("^(.*?)(?: · (\\d+) cores)?$").matchEntire(stored.trim()) ?: return MachineAbout(stored.trim(), null)
            return MachineAbout(match.groupValues[1], match.groupValues[2].toIntOrNull())
        }
    }
}

enum class KeyImportError { TOO_LARGE, EMPTY, NUL, UNSUPPORTED_ENVELOPE, MALFORMED, PASSPHRASE, READ_FAILED }
sealed interface PrivateKeyValidation {
    data object Valid : PrivateKeyValidation
    data class Invalid(val reason: KeyImportError) : PrivateKeyValidation
}
sealed interface KeyImportResult {
    data class Validated(val privateKey: String, val passphrase: String?) : KeyImportResult {
        override fun toString(): String = "Validated"
    }
    data class Invalid(val reason: KeyImportError) : KeyImportResult
}
```

- `MachineDraft.toString()` never includes password, private key, or passphrase.
- Host normalization trims whitespace/trailing dot, lowercases DNS, unbrackets IPv6, and rejects schemes/paths/userinfo/whitespace. DNS accepts a single label or dotted labels up to 63 characters each and 253 total, each matching `[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?`; IPv4 requires four 0–255 octets; IPv6 is accepted only in brackets and validated syntactically through `URI("https://[$host]")`. No DNS lookup occurs.
- `MachineActions` becomes:

```kotlin
data class MachineActions(
    val onPrepareKey: suspend (String) -> GeneratedKey = { error("not configured") },
    val onTest: suspend (MachineDraft) -> MachineTestAttempt = { MachineTestAttempt(it, MachineTestResult.Failure(MachineFailure.UNKNOWN, 0, 0)) },
    val onCommit: suspend (MachineTestAttempt) -> MachineCommitResult = { MachineCommitResult.Failed(MachineFailure.STORAGE) },
    val onRetest: suspend (Machine) -> MachineTestResult = { MachineTestResult.Failure(MachineFailure.UNKNOWN, 0, 0) },
    val onHistory: suspend (String) -> List<MachineCommand> = { emptyList() },
    val onPublicKey: suspend (String) -> String? = { null },
    val onSavedSecretAvailable: suspend (String, MachineAuth) -> Boolean = { _, _ -> false },
    val onDelete: (String) -> Unit = {},
    val onCopy: (String) -> Unit = {},
    val reload: (String) -> Machine? = { null },
)
```

- `MachineProbe.probe(draft, gateway: Pair<Machine, Creds>?)` (a separate object in `machines/MachineProbe.kt`, not a method on `MachineService`) performs SSH and the existing `uname/nproc` check but never calls `MachineStore` or `SettingsStore`.
- `MainActivity.onSavedSecretAvailable(id, auth)` returns true only when the persisted machine's auth still equals `auth` and the corresponding encrypted secret is nonblank; stale inactive secrets never count. `MachineSheet` loads it through `rememberLoaded` keyed by id/auth and disables Test until the check lands.
- `MainActivity.onTest` resolves blank same-auth secrets off-main, returns the resolved draft plus `before = store.get(id)` in `MachineTestAttempt`, and performs no persistence.
- `Machine` gains optional nonsecret `credVersion: Int? = null` and `credPtr: String? = null`; `toJson`/`fromJson` omit/read them compatibly. `MachineCredentialBlob(version = 1, ptr, machineId, password, privateKey, passphrase)` is encrypted under `machine_creds_v1_<ptr>` and masks `toString`; a new UUID pointer means a failed publish never overwrites the prior blob.
- `MachineService.creds` and secret-availability checks use blob-aware `MachineStore.credentials(id)`: a matching version/id/pointer reads the blob; a pointer with a missing/corrupt/mismatched blob fails closed rather than using stale legacy secrets; only old rows without a pointer read `machine_pw_*`/`machine_key_*`/`machine_pass_*`. Legacy setters remain for old-row tests/callers.
- `SettingsStore.setSecretNow(key, value): Boolean` performs the existing encrypted edit with `commit()`, and `setExtraNowResult(key, value): Boolean` performs the existing plain edit with `commit()`; both are called only on IO. Existing Unit-returning setters remain compatible, and `MachineStore.commit` requires both results to succeed before/at pointer publish.
- `MainActivity.onCommit` accepts only `MachineTestResult.Success`; `MachineStore.commit` runs on IO under the same synchronized monitor as `save`/`update`/`remove`, rejects with `CONFLICT` when `store.get(id) != attempt.before` (the snapshot taken before the store-free probe; a new machine has `before = null`), writes the complete encrypted blob durably under a fresh `machine_creds_v1_<ptr>` key first, then atomically publishes the machine row plus `credVersion = 1`/`credPtr` with `setExtraNowResult`, pins `result.hostKey`, and stores the generated public key only for `NEW_KEY`. The pointer publish is the commit point: failure before it leaves the old row/blob/legacy secrets usable and only an orphan new blob; failure after it leaves a complete new blob/row. Legacy secrets and the prior blob key are cleared best-effort only after publish, and downgrade after a new-style commit is unsupported under D10.
- `MachinesSheet(initialStatus: Map<String, MachineStatus>)` and `MachineSheet(initialResult: MachineTestResult?)` replace the current raw-string status/result parameters; screenshot fixtures use these typed values.
- `Machine.about` keeps its legacy agent-facing format; UI parses it with `MachineAbout.parse` and renders `cores` through a localized plural instead of raw stored English.
- `MachineStore.remove` removes the row first, then best-effort deletes legacy secret keys and the current `machine_creds_v1_<credPtr>` blob; unrelated orphan blob keys are not scanned, and cleanup failure can leave only an encrypted orphan, never a usable row.
- `onRetest` probes a persisted machine; success may update `about`/`hostKey`, failure changes only in-memory UI status.
- `MachineHistory.redact(command: String): String` is pure. `MachineService` owns one process-memory `MachineHistory`; `record(machineId, command)` and `load(machineId): List<MachineCommand>` serialize through a `Mutex`, keep only the newest 50 redacted/truncated entries, and store no output. `remove(machineId)` evicts the in-memory ring; process death clears all history. No preference/Room history key exists.

#### 5.5 Browser

```kotlin
enum class BrowserErrorCode { HOST_LOOKUP, CONNECTION, TIMEOUT, SSL, HTTP, UNKNOWN }
enum class BrowserNoticeCode { DOWNLOAD_STARTED, EXTERNAL_LINK, GOOGLE_SIGN_IN_REFUSED }
data class BrowserError(val code: BrowserErrorCode, val httpStatus: Int? = null)
data class BrowserNotice(val code: BrowserNoticeCode, val arg: String? = null)
data class BrowserUiState(
    val page: PageState,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val error: BrowserError?,
    val notice: BrowserNotice?,
)
data class BrowserHandoffTarget(
    val engineKey: String,
    val owner: String,
    val profile: String,
    val url: String,
    val host: String,
    val question: String,
) {
    override fun toString(): String = "BrowserHandoffTarget(engineKey=$engineKey, host=$host)"
}
enum class BrowserUrlError { EMPTY, TOO_LONG, SCHEME, USER_INFO, HOST, PORT, WHITESPACE }
sealed interface BrowserUrl {
    data class Ok(val url: String) : BrowserUrl
    data class Bad(val reason: BrowserUrlError) : BrowserUrl
}
enum class HandoffFailure { PROFILE, ENGINE, URL, HOST, ACTIVE, QUESTION }
sealed interface HandoffValidation {
    data class Valid(val target: BrowserHandoffTarget, val questionId: Long) : HandoffValidation
    data class Invalid(val reason: HandoffFailure) : HandoffValidation
}
```

- `BrowserUi` is the testable scaffold: `@Composable internal fun BrowserUi(state: BrowserUiState, selectedKey: String?, profiles: List<String>, handoff: BrowserHandoffTarget?, actions: BrowserActions, onSelect: (String) -> Unit, onAddProfile: () -> Unit, content: @Composable (PaddingValues) -> Unit)`. Blank/error states render recovery instead of calling `content`; a notice is a dismissible overlay that keeps `content` visible. `BrowserScreen` supplies the `AndroidView` content.
- `BrowserEngine.ui: StateFlow<BrowserUiState>` is updated on the main thread from WebView callbacks and after `back()`, `forward()`, `reload()`, `goto()`, popup push/pop, and dismiss actions.
- Existing `page`, `notice`, `lastError`, and `lastStatus` remain for agent tools/site health; UI renders typed codes rather than raw English.
- `BrowserActions` gains `onWebBack(engineKey)`, `onWebForward(engineKey)`, `onReload(engineKey)`, `onOpenUrl(engineKey, url)`, and changes `onHandBack` to `(target: BrowserHandoffTarget?, selectedEngineKey: String?) -> Unit`.
- `BrowserHandoff.HANDOFF_OPTIONS = listOf("Open browser", "Done", "Skip")`; exactly one unresolved row may match, with `kind == "question"`, no answer, `text == target.question`, and options equal to that triple with only an optional trailing `AskOptions.NO` added by `AskOptions.withNo`; zero or multiple matches are rejected.
- No new `AgentRuntime` accessor is added. The Browser route passes its already-loaded active chat rows (`dataDb.chat()`, `MainActivity.kt:229,239`, which is the linked database when a computer is driving) to `BrowserHandoffNav`; `AgentRuntime.answer` already answers a local row by id and delegates to the linked session when linked (`AgentRuntime.kt:998-999`), so local and lent questions share one answer path with no transcript/schema change.
- `BrowserHandoffNav.pending: StateFlow<BrowserHandoffTarget?>` stores one validated target; `claim(target): Boolean`, `clear(target)`, and `validateCurrent(target, selectedEngineKey: String?, engines: Map<String, BrowserEngine>, currentUrl: String, pendingQuestions: List<ChatItem>): HandoffValidation` are pure/atomic operations. `Valid` carries the id of the single unresolved row whose text and options match; zero matches, two identical matches, a changed host, a different selected engine, or a missing target all fail without answering.
- `BrowserSettingsActions` adds `canRestore: () -> Boolean`, `restoreOrigin(origin, index)`, and `restoreTestNumber(number, index, wasEnabled)`; add callbacks return typed errors instead of raw strings.
- `enum class OriginError { EMPTY, WHITESPACE, WILDCARD, HTTPS_ONLY, INVALID, USER_INFO, PATH, PORT, DUPLICATE, FULL }` and `enum class TestNumberError { EMPTY, NON_DIGIT, COUNTRY_CODE, LENGTH, DUPLICATE, FULL }` back `Parsed.Bad`/`add`; UI resources supply the words.

#### 5.6 Automation allowlists

```kotlin
enum class MacroRuleError { TOO_LONG, CONTROL }
enum class IntentRuleError { EMPTY_ACTION, INVALID_ACTION, INVALID_PACKAGE }
sealed interface RuleProblem {
    val line: Int
    data class Macro(override val line: Int, val reason: MacroRuleError) : RuleProblem
    data class Intent(override val line: Int, val reason: IntentRuleError) : RuleProblem
}
fun MacroRules.problems(text: String?): List<RuleProblem.Macro>
fun IntentRules.problems(text: String?): List<RuleProblem.Intent>
```

- Macro tokens are split on newline/comma exactly as `parseAllowlist` does; blank tokens are skipped, so a trailing newline is not an error, and the reported line is the source line. A nonblank name over 80 characters or containing an ISO control character is a problem. Duplicate names are de-duplicated, not errors.
- Intent lines skip blank and `#` lines; the action field is a nonblank action (`[A-Za-z0-9_.-]+`) or a `package/class` component (as `IntentRules.pairLine` emits), with `/` allowed only in the component form; the package is `*` or a dotted package (`[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+`). A line with no `|` keeps the existing `*` meaning; an extra `|` is an invalid package.
- `parseAllowlist` remains the tolerant reader for already-stored text; `problems` is the strict editor gate. `MacroSheet` shows the first problem as a localized line-numbered `SheetField` error and calls `setAllowlist`/`setIntents` only when that list is clean; on dismiss it saves only clean fields, so an invalid edit is visible but not persisted. Existing stored invalid lines are not deleted or rewritten until edited.
- Macro execution/approval and intent dispatch/approval behavior are unchanged; only the editor's validation and persistence gate changes.

### 6. Data Flow

#### Settings

1. `SettingsScreen` builds the same conditional entries as today, including the untouched Wake Word/Media/Screen rows.
2. Search filters entries locally by localized title, summary, and section title; `LazyColumn` renders section headers and rows with stable keys.
3. Name editing stages `NameDraft`; blank input shows `SheetField` error and disables Save.
4. Runtime deletion opens `ConfirmSheet`; only confirmation invokes `onDeleteRuntime`.

#### Reliability

1. `ReliabilitySheet` loads `Wakes.quiet(context)` through `rememberLoaded`.
2. `QuietHoursEditor` stages enabled/start/end state; each TimePicker is embedded in an `AgentSheet`, not a platform dialog.
3. Valid Save sets `quiet_hours_rearm_pending=1`, writes/reads back `quiet_hours` with `setExtraNowResult`, returns `StorageFailed` on false/mismatch/exception, and otherwise calls `Wakes.rearm(context)` exactly once; successful rearm clears the marker, while existing `Rearm.all` drains a crash-interrupted marker after restart.
4. Rearm failure keeps the saved value/marker, shows a localized recoverable error, and offers rearm-only Retry; it never rewrites the setting or reports exact success when `ExactAlarms.canExact` is false.

#### Machines

1. `MachineSheet` creates `MachineDraft` locally; editing any endpoint/auth/secret field clears the prior successful attempt.
2. Validation normalizes host/port and rejects duplicate endpoint before Test is enabled.
3. Test resolves same-auth saved secrets off-main and calls the store-free probe.
4. Failure renders typed reason/time and leaves the prior row, secret, pin, and `about` unchanged.
5. Success renders details and enables Save; Save commits the exact tested draft, clears inactive secret slots, and pins the observed host key.
6. `NEW_KEY` generates in memory, displays the public key, and is tested with the private key before any persistence; SAF import uses the same staged path.
7. List Retest probes a persisted machine and updates only status on failure; success may refresh metadata.
8. Command execution records only redacted command/status/time/duration in the 50-entry ring; history reads happen off-main.

#### Browser

1. `BrowserScreen` collects `BrowserEngine.ui`; `BrowserUi` renders controls and recovery without owning WebView.
2. Screen back calls `onClose`; Web back/forward/reload call engine-specific actions and update enabled state from `BrowserUiState`.
3. Blank/error states hide the WebView and render shared recovery UI; Retry reloads. A notice renders a localized dismissible overlay while keeping the usable WebView visible; Dismiss clears only the transient message.
4. `browser_handoff` validates the exact existing engine/profile and current HTTP(S) host, claims the single pending target, then asks the user.
5. Opening Browser selects that exact engine; Hand back revalidates that it is still the selected engine, its current host, and that exactly one unresolved row matches the claimed text/options, then answers that row id. Any mismatch leaves the question unanswered and the screen open.

#### Automation

1. `MacroSheet` loads the saved macro/intent allowlists through `rememberLoaded` and keeps edits local.
2. Each edit runs `MacroRules.problems`/`IntentRules.problems`; the first problem renders a localized line-numbered inline error and blocks persistence.
3. A clean field calls the existing `setAllowlist`/`setIntents`; dismissing saves only clean fields, so an invalid line stays visible but never replaces the saved valid list.
4. Stored valid lines keep working; stored invalid lines remain readable and are only replaced after the user fixes them.

#### Async boundaries

- Compose performs no disk, encrypted-preference, SAF, PackageManager, or network reads.
- SSH probes, key validation/import, history snapshot rendering, and preference writes use `Dispatchers.IO`.
- WebView creation/navigation/callbacks stay on the main looper because WebView requires it.
- `rememberLoaded` keys are stable; recomposition does not retrigger reads.

### 7. Integrations and Dependencies

- **Required predecessor:** Shared Foundations must land its accessible controls, `ErrorState`, actionable `EmptyState`, load-error channel, localization helpers, `AppNotice` undo, and `ConfirmSheet` behavior before Task 1. Its plan now exists; execution stops for owner alignment if the load-error channel or any required export is missing rather than duplicating it.
- **Material 3 TimePicker:** use the existing Compose dependency inside `AgentSheet`; do not use `TimePickerDialog` because `DesignTokensTest` bans stock dialogs (`DesignTokensTest.kt:23-33`).
- **SAF:** use `ActivityResultContracts.OpenDocument` with `*/*`; read through `ContentResolver` on IO with a 65,537-byte probe. No manifest/storage permission is added.
- **sshj:** reuse `SSHClient.loadKeys` for offline key validation and existing `Ssh.open` for probes; no new SSH dependency.
- **WebView:** reuse `BrowserEngine`/`BrowserService`; add navigation/state only, preserving profile cookies, popup stack, isolation allowlist, and the existing UA/client-hint handling (`BrowserEngine.kt:74-93,151-158,391-398`).
- **Exact alarms:** quiet-hours Save calls existing `Wakes.rearm`; no alarm type or permission changes.
- **Room:** no integration change; existing notification/Inbox retention code remains untouched.
- **Failure modes:** inaccessible Shared Foundations blocks all tasks; failed SSH/import preserves drafts and old secrets; WebView feature absence disables unsupported behavior without crashing; rearm failure is visible and retryable.

### 8. Business Rules

- Settings search never invokes a row action; clearing search restores all conditional rows.
- Blank names cannot save; nonblank names are trimmed before the existing setter is called.
- Runtime deletion cannot execute before confirmation and copy states that every downloaded runtime is removed and Claude/ChatGPT/Antigravity runtime sign-ins are deleted, while chats/settings/API keys (including OpenCode)/machine credentials remain.
- Quiet hours are `[start, end)` local time; overnight is valid; the stored equal-start/end form is the Off form (the editor writes it only through Off, never by saving two equal pickers); missing/corrupt storage falls back to 23:00–07:00.
- Quiet-hours Save is single-flight and crash-recoverable through `quiet_hours_rearm_pending`; Retry rearms without rewriting the value.
- Quiet-hours changes do not alter reminder playback, urgent bypass, or exact-alarm permission behavior; saved-with-inexact-fallback is labeled truthfully.
- A machine endpoint is invalid if host/port/user is malformed or another id owns the normalized host:port; a blank machine name retains the existing host-label fallback (`ui/screens/Machines.kt:184`).
- A machine is tested only after valid input; no machine or credential write occurs before a successful test. The complete probe has a 40-second total deadline in addition to the existing phase timeouts.
- Commit is optimistic: when `store.get(id)` no longer equals the `attempt.before` snapshot captured by `onTest`, it returns `CONFLICT` and writes nothing rather than overwriting newer metadata. New credentials publish through the D10 encrypted-blob/atomic-pointer sequence; old rows remain legacy-readable.
- Failed tests preserve the previous machine row, encrypted password/key/passphrase, host-key pin, and `about`.
- Password auth commits only a password; key auth commits only key plus optional passphrase; new-key auth commits only the staged generated key/public key. Non-`NEW_KEY` commits clear any stale saved public key.
- Host-key changes always refuse connection.
- Machine history is current-session only, contains at most 50 entries newest first; each command is at most 1,000 characters; output is never stored; secrets are redacted before the in-memory record and the session-only bound is disclosed in the UI.
- Imported keys are at most 64 KiB, contain no NUL, have the exact `-----BEGIN OPENSSH PRIVATE KEY-----`/`-----END OPENSSH PRIVATE KEY-----` envelope, and load with sshj before save.
- Screen back never navigates web history; system back also leaves the screen under D3.
- Web back/forward are enabled only when the engine reports history; Reload is enabled when an engine exists.
- Blank page means blank URL or `about:blank`, not loading, with no error/notice; it offers Reload and Open URL.
- Browser Open URL rejects non-HTTP(S), userinfo, whitespace, missing host, invalid port, and input over 2,048 characters.
- Handoff requires an existing exact engine/profile that is still selected and a current HTTP(S) host; switching profile, cross-host redirect, or process death invalidates it; only the single unresolved row whose text/options match can be answered, identified by its row id. Two matches, none, or a cleared target never answer the question; the user can request a fresh handoff.
- Isolated origins remain exact HTTPS origins, never wildcard/path/userinfo, capped at 40; test numbers remain 8–15 digits with country code, capped at 5.
- Reversible origin/number removal restores exact prior position/switch state within 10 seconds when unchanged; on a newer edit it restores only the missing item without overwriting newer state and announces conflict. Non-restorable removal requires confirmation before mutation.
- An Automation allowlist line is persisted only when `MacroRules.problems`/`IntentRules.problems` is empty for that list; the error names the line and leaves the saved valid list untouched. `*`, a bare action, and exact dotted packages remain accepted.
- Notification retention stays 7 days; Inbox stays 7/30/90 with default 30.

### 9. Error Handling

| Failure | Required behavior |
|---|---|
| Settings loader fails | Shared load-error channel plus `ErrorState` Retry; preserve search/name draft; no silent empty success. |
| Blank name | Inline localized `settings_name_required`; Save disabled; setter not called. |
| Runtime deletion fails | Keep sheet/draft, show localized failure with Retry; do not claim data was removed. |
| Quiet-hours equal endpoints | Inline localized error; Save disabled; stored value unchanged. |
| Quiet-hours storage write fails | Return `StorageFailed`, show localized error with Retry, and do not rearm or report success. |
| Quiet-hours rearm fails | Keep saved setting and pending marker, show localized error with rearm-only Retry; do not rewrite the setting, report exact success falsely, or create another scheduler. |
| Invalid/duplicate machine | Inline field error; Test/Save disabled; no network call or write. |
| SSH host lookup/connection/auth/timeout/host-key failure | Typed localized reason plus checked time and Retest; preserve old row/secrets; no raw exception text in UI. |
| Machine blob/pointer/storage/conflict failure | Typed `STORAGE`/`CONFLICT` error with Retry; keep tested draft and do not close sheet. Failure before pointer publish leaves the old row/legacy credentials usable. |
| Key import too large/malformed/wrong passphrase | Localized inline error; preserve prior draft and saved key; no encrypted write. |
| Browser main-frame error | Localized typed detail plus Retry/Dismiss; WebView hidden while recovery is shown. |
| Browser notice | Localized detail plus Dismiss; no raw engine English. |
| Invalid browser URL | Inline localized error; no navigation. |
| Invalid/stale handoff | Do not answer or pop; show localized reason and Dismiss/retry path. |
| Origin/number add validation | Existing inline `SheetField` error, now localized from typed reason; list unchanged. |
| Automation allowlist line invalid | Localized line-numbered `SheetField` error; the invalid text stays in the editor but `setAllowlist`/`setIntents` is not called and the saved list is unchanged. |
| Undo unavailable | `ConfirmSheet` explains the irreversible effect; no removal before confirmation. |

No catch block may convert cancellation or failure into success; `CancellationException` is rethrown.

### 10. Security

- **Machine secrets:** remain in `EncryptedSharedPreferences` via `SettingsStore.setSecret`; new commits use the versioned encrypted blob/atomic pointer in D10, old rows retain legacy reads, and `MachineDraft`/`MachineCredentialBlob` mask `toString`. Inactive credential fields are explicitly null in the blob.
- **Test-before-save:** `MachineProbe.probe` (a separate object with no `MachineStore` reference) cannot pin/update/write; only `onCommit` persists a successful attempt.
- **SSH identity:** preserve `Ssh.Pin` and changed-host-key refusal (`Ssh.kt:40-44,93-96`).
- **Key import:** SAF grants one URI only; read at most 65,537 bytes on IO; reject oversized/NUL/malformed material; validate offline with sshj; never copy the key to a temporary project file.
- **History:** keep redacted commands only in process memory; store no output; redact environment/CLI credential assignments, authorization headers, URL userinfo, sensitive query keys, and PEM blocks before the 1,000-character cap; evict the ring on machine removal and clear it on process death.
- **Automation rules:** reject malformed macro/intent lines before persistence; keep `*` and exact packages as the only wildcard/package shapes; never widen a rule by silently turning a malformed package into `*`; dispatch/approval behavior stays unchanged.
- **Logging:** no password, key, passphrase, full command, URL query, or approval payload is added to logs/crash reports. Typed failure code and machine id are sufficient for diagnostics.
- **Browser URLs:** HTTP(S) only, no userinfo, bounded length; never route Open URL to `file:` or `javascript:`.
- **Browser isolation:** preserve exact-origin cleaning/apply behavior and the 40-site cap (`IsolatedOrigins.kt:16,23-75`); removal/restore never introduces wildcard values.
- **Handoff:** exact owner/profile engine and exact current host; no fallback to Personal or another helper; one active target and a single matching row id prevent cross-question completion.
- **Permissions:** SAF and existing WebView/SSH APIs require no new manifest permission; `AndroidManifest.xml` remains unchanged.
- **Destructive effects:** runtime/machine deletion uses confirmation; reversible list removals use bounded undo; no fake undo for external or irreversible effects.

### 11. Performance

- Settings uses one `LazyColumn`; filtering about 40 in-memory entries is O(n) and requires no debounce or database query.
- Stable keys preserve row/editor state and avoid recomposing unrelated sections.
- Machine history is capped at 50 × 1,000 characters plus metadata (roughly 50 KiB per machine), loaded once per detail open through `rememberLoaded`.
- Key import reads at most 65,537 bytes and validates off-main; no full-file buffering or disk copy.
- SSH probes run on IO with a 40-second total deadline plus existing 15-second connect and 20-second command timeouts (`Ssh.kt:67`; `machines/MachineTools.kt:27`).
- Browser navigation uses direct WebView calls and callback-driven `StateFlow`; no polling loop or per-frame recomposition.
- Blank/error recovery replaces `AndroidView`; notices overlay the live page instead of replacing it.
- All existing list/read caps remain unchanged; no Paging3 dependency is introduced.

### 12. Observability

- User-visible outcomes cover Settings save/delete, quiet-hours save/rearm, machine test/commit/retest/import/history, browser navigation/recovery/handoff, origin/number undo, and Automation allowlist validation.
- Machine status records `testedAt` and duration; history records command time, exit/timed-out state, and duration without output.
- Browser typed error/notice codes are sufficient for support diagnostics; raw WebView exception text remains agent-facing only. Automation problems carry a line number and typed reason, never the raw rule text in logs.
- No new secret-bearing logs or analytics are added.
- Compose tests assert semantics/enabled state and Roborazzi captures light/dark states for Settings, Reliability, Machines, Browser, and BrowserSheet.

### 13. Migrations

- **Room/schema:** none. `data/Db.kt`, `app/schemas/`, and Room version remain unchanged.
- **Existing keys:** `machines`, `machine_pw_*`, `machine_key_*`, `machine_pass_*`, `machine_pub_*`, `quiet_hours`, `isolated_origins`, `x_call_test_numbers`, `x_call_test_on`, and retention keys keep their names and formats for old-row reads.
- **Additive credential format:** `machine_creds_v1_<ptr>` stores an encrypted blob; optional `credVersion`/`credPtr` fields inside the existing `machines` JSON atomically publish it. No Room field/table is added.
- **Quiet hours:** same `HH:mm-HH:mm`/`off` format plus additive `quiet_hours_rearm_pending` recovery marker; old presets and the default remain readable.
- **Machine JSON:** only the two optional nonsecret pointer fields are added; draft/test/status/history state is not serialized into `Machine`.
- **Rollback:** old builds read old rows through legacy keys. After a new-style credential commit, downgrade is unsupported and requires forward-fix (D10); there is no destructive migration or fallback.
- **Regression evidence:** `SettingsCarryOverTest` must continue to pass unchanged in behavior, including old browser preference keys (`SettingsCarryOverTest.kt:27-97`).

### 14. Implementation Steps

#### Task 1: Searchable Settings, safe name editing, and localized summaries

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1194-1201,1273-1285`
- Modify: `app/src/main/res/values/strings_onboarding.xml` and all locale counterparts
- Test: `app/src/test/java/com/past9/phoneaos/SettingsInteractionTest.kt` (create)
- Test: `app/src/test/java/com/past9/phoneaos/SettingsLinesTest.kt`, `SettingsSheetReadsTest.kt`, `MainThreadReadsTest.kt`, `ScreensTest.kt`, `AuditShotsTest.kt`, `I18nShotsTest.kt` (update)

**Interfaces:**
- Consumes: Shared Foundations `EmptyState`, `SheetField`, load-error channel, `rememberLoaded`.
- Produces: `SettingsSectionId`, `SettingsEntry`, `NameField`, `NameDraft`, stable item/section keys; Tasks 2 and 10 reuse the grouped row model.

- **What:** Replace the single unscrolled Settings column with a searchable grouped `LazyColumn`, add blank-name inline validation, and remove corrupted `Â·` summaries without changing row behavior.
- **Where:** `ui/screens/Settings.kt:149-387`; new resources for search, no-results, required-name, and formatted style/key/subscription summaries.
- **How:** Build `SettingsEntry` values with the exact stable keys in §5.2, including existing conditional API/runtime rows and unchanged Wake Word/Media/Screen rows. Filter by `title`, `summary`, and localized section title using `contains(ignoreCase = true)`. Keep search query and name draft in `rememberSaveable`. A trailing Switch/RadioButton owns the value change and the row exposes one merged accessible action rather than firing a second click; the Screen row keeps its distinct setup/allow row action as a separately named control. Use `SheetField` for the name editor with `isError`/`supportingText`; Save is enabled only when `NameDraft.canSave`. Move week-start and Inbox sheet reads to `rememberLoaded` and dispatch their writes off-main.
- **Why:** Directly resolves item 22 and item 19 while preserving the current name-only editor and all existing actions.
- **Dependencies/Impacts:** Requires Shared Foundations. Changes Settings layout/screenshot baselines; no callback or storage contract changes.
- **Validation:** Targeted Settings, design-token, off-main, screenshot, and localization tests pass; `MainThreadReadsTest.settingsMakesNoSystemCallWhileComposing` remains green.

- [ ] **Step 1: Write failing Settings interaction tests.**
  - `searchFiltersRowsAndKeepsSectionHeaders`: enter `reminders` (matches `settings_reminders_on_time`); assert `settings-item-background-reliability` exists, `settings-item-you-name` does not, and `settings-section-BACKGROUND` exists.
  - `searchNoMatchOffersClearAction`: enter `zzzz`; assert localized no-results text and Clear search; tap it and assert `settings-item-you-name` returns.
  - `blankNameCannotSave`: open Your name, replace text with spaces, assert `Enter a name.`, Save disabled, and `setUserName` call count 0.
  - `validNameIsTrimmedAndSavedOnce`: enter `  Sam  `; click Save; assert one call with `Sam`.
  - `settingsSummariesUseLocalizedSeparator`: assert no node text contains `Â·`; assert style/key/subscription summaries equal their formatted string resources.
  - `settingsRowsKeepStableKeys`: assert the keys listed in §5.2 exist when their conditions are visible.
  - `weekStartAndInboxReadsHappenOffMainAndOnce`: count preference reads; assert 0 during composition, 1 after each load, and no increase on unrelated recomposition.
  - `conditionalInventoriesHaveUniqueStableKeys`: API-key, subscription, and no-power fixtures each expose unique nonblank `settings-item-*` keys and preserve their conditional rows.
  - `trailingControlsExposeOneMergedActionAnd48dp`: a Switch/RadioButton row has one actionable semantic node, correct checked state/name, at least 48dp target, and no duplicate row callback.
  - `rotationRestoresSearchAndNameDraftButNotConfirmation`: recreate with saved state; query/name draft return, while runtime/reset confirmation and busy state remain closed.

- [ ] **Step 2: Run the new tests and verify they fail for the current monolithic/unvalidated screen.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.SettingsInteractionTest"`
  Expected: FAIL on missing search/keys, blank Save, and separator assertions.

- [ ] **Step 3: Implement `SettingsEntry`/`SettingsSectionId`, the searchable `LazyColumn`, and the off-main week-start/Inbox loads.**
  Keep every existing action and conditional row; add only search/empty-state behavior and stable keys. Move `habitWeekStart()` and the Inbox sheet's preference reads into `rememberLoaded`/`InboxSettingsSnapshot` and dispatch their writes off-main.

- [ ] **Step 4: Implement `NameDraft` validation and localized formatted summaries.**
  Replace only the three corrupted `Â·` interpolations; do not add a generic editor.

- [ ] **Step 5: Run targeted tests and record updated light/dark screenshots.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.SettingsInteractionTest" --tests "com.past9.phoneaos.SettingsLinesTest" --tests "com.past9.phoneaos.SettingsSheetReadsTest" --tests "com.past9.phoneaos.MainThreadReadsTest" --tests "com.past9.phoneaos.DesignTokensTest" --tests "com.past9.phoneaos.ScreensTest" --tests "com.past9.phoneaos.AuditShotsTest" --tests "com.past9.phoneaos.I18nShotsTest"`
  Expected: PASS; new Settings/search/name images exist under `app/build/screens/` (`ScreensTest`), `app/build/audit/<width>/` (`AuditShotsTest`), and `app/build/i18n/<qualifier>/` (`I18nShotsTest`).

- [ ] **Step 6: Commit the validated Settings increment.**
  `git add app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt app/src/main/java/com/past9/phoneaos/MainActivity.kt ':(glob)app/src/main/res/values*/strings_onboarding.xml' app/src/test/java/com/past9/phoneaos/SettingsInteractionTest.kt app/src/test/java/com/past9/phoneaos/SettingsLinesTest.kt app/src/test/java/com/past9/phoneaos/SettingsSheetReadsTest.kt app/src/test/java/com/past9/phoneaos/MainThreadReadsTest.kt app/src/test/java/com/past9/phoneaos/ScreensTest.kt app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt app/src/test/java/com/past9/phoneaos/I18nShotsTest.kt`
  `git commit -m "Settings: add search and safe name editing"`

#### Task 2: Explicit runtime-deletion confirmation

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/runtime/SubscriptionRuntime.kt:102-103`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1204-1210`
- Modify: `app/src/main/res/values/strings_more.xml` and all locale counterparts (Shared Foundations runtime-confirmation keys)
- Test: `app/src/test/java/com/past9/phoneaos/SettingsDestructiveTest.kt` (create)
- Test: `app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt` (update)

**Interfaces:**
- Consumes: Task 1 `runtime-delete` entry; Shared Foundations B4 runtime confirmation/`ConfirmSheet` mechanism. This task supplies the exact effect copy and failure contract; it does not implement a parallel confirmation primitive.
- Produces: `SettingsActions.onDeleteRuntime: suspend () -> Boolean`; local confirmation state and retryable failure around that callback.

- **What:** Gate runtime deletion behind `ConfirmSheet` and disclose the full shared-runtime/sign-out effect.
- **Where:** `ui/screens/Settings.kt` runtime row and sheet state; `runtime/SubscriptionRuntime.kt:102-113` supplies the effect truth.
- **How:** Reuse Shared Foundations keys `settings_delete_runtime_confirm_title` and `settings_delete_runtime_confirm_line`, setting the title to `Delete downloaded runtimes?` and the body to `This removes every downloaded runtime and signs you out of Claude, ChatGPT, and Antigravity. Your chats, settings, API keys (including OpenCode), and machine credentials stay. You can download and sign in again later.` Confirm calls the callback once; Cancel/dismiss leaves it untouched. Change `SubscriptionRuntime.delete()` to return the recursive delete result, run it off-main, close on true, and keep the sheet with Retry on false/exception. Use the existing simple confirmation, not typed text.
- **Why:** Item 10's Settings action is irreversible and currently executes in one tap.
- **Dependencies/Impacts:** Requires Task 1 and Shared Foundations B4. If B4 already wired a Unit callback, adapt it to the Boolean result here; runtime directory layout and stored data formats remain unchanged.
- **Validation:** No deletion before confirmation; exact effect copy is visible; Cancel and dismiss execute nothing.

- [ ] **Step 1: Write failing destructive-action tests.**
  - `runtimeDeleteWaitsForConfirmationAndDisclosesSignOut`: with `installedBytes = 412_000_000`, tap Delete runtime data; assert callback count 0 and the exact sign-out/removal body; cancel and assert 0; reopen, confirm, assert 1.
  - `runtimeDeleteDismissDoesNotExecute`: dismiss the sheet and assert callback count 0.
  - `runtimeDeleteFailureKeepsConfirmationAndOffersRetry`: callback returns false; assert sheet remains, failure text is visible, and a second confirmation attempt can retry.

- [ ] **Step 2: Run the tests and verify the current one-tap row fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.SettingsDestructiveTest"`
  Expected: FAIL because deletion runs before a confirmation exists.

- [ ] **Step 3: Add confirmation state and localized copy around the existing callback.**
  Change `SubscriptionRuntime.delete()` to return the recursive delete result and run it off-main; keep the sheet open with retryable failure copy. Do not add typed confirmation or an undo for this irreversible action.

- [ ] **Step 4: Run targeted tests and capture the confirmation sheet in light/dark.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.SettingsDestructiveTest" --tests "com.past9.phoneaos.AuditShotsTest" --tests "com.past9.phoneaos.DesignTokensTest"`
  Expected: PASS and runtime-delete screenshot evidence.

- [ ] **Step 5: Commit.**
  `git commit -m "Settings: confirm runtime deletion"`

#### Task 3: Reliability quiet-hours TimePicker and overnight validation

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/ui/screens/ReliabilityQuietHours.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Reliability.kt:138-152`
- Modify: `app/src/main/java/com/past9/phoneaos/triggers/Wakes.kt:27,177-182`
- Modify: `app/src/main/java/com/past9/phoneaos/data/Settings.kt:426-429`
- Modify: `app/src/main/res/values/strings_onboarding.xml` and all locale counterparts
- Test: `app/src/test/java/com/past9/phoneaos/ReliabilityQuietHoursTest.kt` (create)
- Test: `app/src/test/java/com/past9/phoneaos/QuietHoursRecoveryTest.kt` (create)
- Test: `app/src/test/java/com/past9/phoneaos/ProactiveTest.kt`, `ReminderEscalationTest.kt`, `ScreensTest.kt`, `SheetFieldTest.kt` (update/add assertions)

**Interfaces:**
- Consumes: Shared Foundations `AgentSheet` conventions, `SheetField`, error/undo surfaces; existing `QuietHours`, `Wakes.quiet`, `Wakes.rearm`.
- Produces: `QuietHoursDraft`, `QuietHoursEditor`, `QuietHoursSaveResult`, `SettingsStore.setExtraNowResult`, `quiet_hours_rearm_pending` recovery marker, and rearm-only retry; no change to reminder playback or per-reminder controls.

- **What:** Replace Off + three presets with Off, staged Start/End TimePickers, overnight validation, a visible `23:00–07:00` summary, and Save/rearm feedback.
- **Where:** new `ReliabilityQuietHours.kt`; replace only `Reliability.kt:139-151`; leave the reminder self-test at `:103-134` unchanged.
- **How:** Embed Material 3 `TimePicker` in `AgentSheet` for each endpoint, backed by `rememberTimePickerState(initialHour, initialMinute)`; copy `state.hour`/`state.minute` into the draft only when that picker sheet is confirmed. Keep the quiet draft in `rememberSaveable` via an hour/minute saver. Save is single-flight: set `quiet_hours_rearm_pending=1`, commit/read back `quiet_hours` through `setExtraNowResult`, call `Wakes.rearm` once, and let `Wakes.rearm` clear the marker only on success so existing `Rearm.all` drains a crash-interrupted save. Retry calls only `onRetryRearm`. Return `Saved(exactAlarmAvailable)` using `ExactAlarms.canExact`; never claim exact scheduling when the existing fallback is inexact. Equal endpoints show inline error and disable Save. Overnight summary uses an en dash and localized “overnight” suffix.
- **Why:** Fixes Part 1's typed-control finding and Part 2's hidden-preset problem without touching reminder behavior.
- **Dependencies/Impacts:** Requires Shared Foundations and exact-alarm code; coordinate serially with the Watch/Screen owner so it consumes `Wakes.quiet` read-only or routes here instead of keeping a second quiet-hours writer. No schema, permission, or scheduler changes.
- **Validation:** Default remains 23:00–07:00; equal endpoints never save; valid overnight/off values rearm exactly once; crash recovery drains the marker; inexact fallback is truthful; 48dp controls and localized semantics pass.

- [ ] **Step 1: Write failing quiet-hours tests.**
  - `defaultQuietHoursRemain2300To0700`: missing initial value renders `23:00` and `07:00`.
  - `equalStartAndEndCannotSave`: set both to `07:00`; assert `Start and end must be different.`, Save disabled, and save count 0.
  - `overnightRangePersistsAndRearmsOnce`: choose 23:00/07:00; assert summary `23:00–07:00`; Save; assert one `QuietHours(23:00,07:00)` callback and one rearm callback.
  - `offPersistsOffAndRearmsOnce`: turn Off; Save; assert `QuietHours(MIDNIGHT,MIDNIGHT)` and one rearm.
  - `timePickerRowsAre48dpAndLocalized`: assert Start/End row bounds and content descriptions.
  - `quietHoursStorageFailureDoesNotRearm`: callback returns `StorageFailed`; assert failure text, Save still available, and rearm count 0.
  - `saveIsSingleFlight`: double-tap Save; assert one setting write and one rearm.
  - `retryRearmDoesNotRewriteQuietHours`: after `RearmFailed`, retry; assert another rearm, zero additional setting writes, and success only after rearm completes.
  - `savedWithoutExactAlarmPermissionDoesNotClaimExact`: `Saved(false)` renders saved-with-inexact-fallback copy, not exact-alarm success.
  - `crashAfterCommitDrainsMarkerOnRearm`: persist setting plus marker, simulate process restart, run `Rearm.all`; assert the new quiet value is used and marker clears only after successful rearm.

- [ ] **Step 2: Run tests and verify preset-only UI fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ReliabilityQuietHoursTest"`
  Expected: FAIL on missing pickers/validation/summary.

- [ ] **Step 3: Implement pure `QuietHoursDraft` validation and `toString` compatibility tests.**
  Keep `QuietHours.parse`/`toString` unchanged; add tests for overnight and equal-endpoint semantics in `ProactiveTest`.

- [ ] **Step 4: Implement `SettingsStore.setExtraNowResult`, `QuietHoursEditor`, recovery marker, and rearm-only Retry; replace the preset chips.**
  Load through `rememberLoaded`; require a true synchronous write plus read-back; set/clear the marker around `Wakes.rearm`; expose `Saved(exactAlarmAvailable)`, `StorageFailed`, and `RearmFailed` honestly.

- [ ] **Step 5: Run targeted tests and screenshot Reliability.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ReliabilityQuietHoursTest" --tests "com.past9.phoneaos.QuietHoursRecoveryTest" --tests "com.past9.phoneaos.ProactiveTest" --tests "com.past9.phoneaos.ReminderEscalationTest" --tests "com.past9.phoneaos.ScreensTest" --tests "com.past9.phoneaos.SheetFieldTest"`
  Expected: PASS; `reliabilitySheet` captures updated quiet-hours UI.

- [ ] **Step 6: Commit.**
  `git commit -m "Reliability: add precise quiet hours"`

#### Task 4: MachineDraft validation, pure probe, and validated commit

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/machines/MachineDraft.kt`
- Create: `app/src/main/java/com/past9/phoneaos/machines/MachineProbe.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/machines/Machines.kt:46-76`
- Modify: `app/src/main/java/com/past9/phoneaos/machines/MachineTools.kt:13-32`
- Modify: `app/src/main/java/com/past9/phoneaos/machines/Ssh.kt:21,51-96`
- Modify: `app/src/main/java/com/past9/phoneaos/data/Settings.kt:378-380`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Machines.kt:37-46,151-259`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1451-1471`
- Modify: `app/src/main/res/values/strings_accounts.xml` and all locale counterparts
- Test: `app/src/test/java/com/past9/phoneaos/MachineDraftTest.kt` (create)
- Test: `app/src/test/java/com/past9/phoneaos/MachineSheetTest.kt` (create)
- Test: `app/src/test/java/com/past9/phoneaos/MachinesTest.kt` (update)
- Test: `app/src/test/java/com/past9/phoneaos/ScreensTest.kt` (update machine fixtures for the new `MachineActions`/typed result)

**Interfaces:**
- Consumes: existing `Machine`, `MachineAuth`, `MachineStore`, `Ssh`, Shared Foundations `SheetField`/`ErrorState`.
- Produces: `MachineDraft`, `MachineValidation`, `MachineTestResult`, `MachineTestAttempt`, `MachineCommitResult`, `GeneratedKey`, `MachineCredentialBlob`; Tasks 5–7 reuse them.

- **What:** Stage all machine fields locally, normalize/validate before network use, probe the exact draft without persistence, and commit only a successful tested draft.
- **Where:** the files above; replace `connect()` at `Machines.kt:181-190` and save logic at `MainActivity.kt:1454-1464`.
- **How:** Add pure host/port/user/duplicate validation; preserve existing host-key pin only when endpoint is unchanged; resolve blank same-auth secrets off-main through blob-aware `credentials`; return the resolved draft with the store-free, 40-second-deadline probe result. Commit writes the versioned encrypted blob first and publishes the machine row/pointer atomically only after success, with inactive fields null and stale public key cleared. Generate `NEW_KEY` in memory and show its public key before test; load any existing public key through `onPublicKey`/`rememberLoaded`, never directly in composition. Keep nonsecret draft fields saveable across rotation, but keep passwords/keys/passphrases in non-saveable memory and clear them on dismiss; do not persist until success.
- **Why:** Fixes items 7, 18, and 19 and the stale-secret defect without changing machine execution/approval behavior.
- **Dependencies/Impacts:** Requires Shared Foundations and existing SSH tests; changes `MachineActions` and all `ScreensTest` machine fixtures; no Room change.
- **Validation:** Invalid/duplicate/failed attempts never call commit; old row/secrets survive failure; auth transitions clear stale slots; successful commit pins the observed host key.

- [ ] **Step 1: Write failing pure validation tests.**
  - `hostNormalizationAcceptsDnsIpv4AndIpv6WithoutDnsLookup`.
  - `invalidHostNeverTestsOrPersists`: `https://host/path`, whitespace, userinfo, invalid IPv4, and invalid DNS are rejected.
  - `duplicateEndpointNeverTestsOrPersists`: `SERVER.Example.COM.` + 22 duplicates `server.example.com` + 22; current id is excluded.
  - `portMustBe1To65535` and `userIsRequired`.
  - `authSwitchWithoutReplacementSecretCannotTest`: password→key with blank key and key→password with blank password are invalid even when a stale inactive secret exists.

- [ ] **Step 2: Write failing store/UI commit-order tests.**
  - `failedTestPreservesPriorMachineAndSecret`: snapshot old `Machine` and blob-aware credentials; return `Failure(AUTH)`; assert all equal and commit count 0.
  - `successfulTestCanCommitAndPinsObservedHostKey`.
  - `passwordToKeyClearsOldPassword`: commit key success; assert blob password null, new key present, and stale legacy password cleared after publish.
  - `keyToPasswordClearsOldKey`: commit password success; assert blob key/passphrase null, new password present, and stale legacy key/passphrase cleared.
  - `newKeyIsNotPersistedBeforeSuccessfulTest`.
  - `legacyMachineWithoutPointerStillReadsLegacyCredentials`.
  - `encryptedBlobCommitFailureDoesNotPublishPointer`: `setSecretNow` returns false; assert no pointer/row change and old credentials still work.
  - `commitFailureBeforePointerLeavesPriorMachineAndSecret`: fail the machine-row publish after writing a fresh blob key; assert old row/prior blob or legacy credentials still work and only an orphan new blob exists.
  - `pointerPublishActivatesCompleteBlob`: after row/pointer publish, `credentials` reads the new blob even if legacy cleanup failed.
  - `pointerWithCorruptBlobFailsClosed`: corrupt/remove the pointed blob while stale legacy secrets exist; assert no credentials are returned and no connection uses the stale secret.
  - `probeStopsAtFortySecondTotalDeadline`: a stuck gateway/probe returns `TIMEOUT` by 40 seconds without store writes.
  - `concurrentMachineChangeRejectsCommit`: change the stored row after test; assert `CONFLICT`, no blob/pointer publish, and unchanged newer row.
  - `machineSheetLoadsPublicKeyOffMainAndNotOnRecomposition`: count reads, assert 0 during composition, 1 after load, and still 1 after unrelated recomposition.
  - `draftToStringDoesNotContainSecrets`.

- [ ] **Step 3: Run the new tests and verify current save-before-test behavior fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MachineDraftTest" --tests "com.past9.phoneaos.MachineSheetTest"`
  Expected: FAIL on validation, commit-order/conflict, and stale-secret assertions.

- [ ] **Step 4: Implement `MachineDraft`, typed SSH failures, and the store-free `MachineProbe.probe` in `machines/MachineProbe.kt`.**
  Wrap the complete gateway/connect/auth/command probe in `withTimeout(40_000)` while retaining the 15-second connect and 20-second command bounds. Keep agent-facing `SshException` messages English; UI consumes `MachineFailure` resources only.

- [ ] **Step 5: Implement `SettingsStore.setSecretNow`/`setExtraNowResult`, blob-aware `MachineStore.commit`, `MainActivity` wiring, and the staged `MachineSheet` flow.**
  Durably write the encrypted blob before the atomic row/pointer publish; keep legacy reads for old rows. Capture `before = store.get(id)` in `onTest` and reject the commit when `store.get(id) != attempt.before`. Test button validates first; success enables Save; any edit invalidates the prior attempt; commit rejects non-success defensively.

- [ ] **Step 6: Run targeted tests, including real SSH coverage.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MachineDraftTest" --tests "com.past9.phoneaos.MachineSheetTest" --tests "com.past9.phoneaos.MachinesTest" --tests "com.past9.phoneaos.ScreensTest"`
  Expected: PASS except the documented environmental `MachinesTest` baseline; no new failing class.

- [ ] **Step 7: Commit.**
  `git commit -m "Machines: validate and test drafts before save"`

#### Task 5: Machine status reason, timestamp, and Retest

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Machines.kt:79-149,253-257`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1451-1471`
- Modify: `app/src/main/res/values/strings_accounts.xml` and all locale counterparts
- Test: `app/src/test/java/com/past9/phoneaos/MachineSheetTest.kt` (extend)
- Test: `app/src/test/java/com/past9/phoneaos/ScreensTest.kt:157-161` (update typed status fixtures)

**Interfaces:**
- Consumes: Task 4 `MachineTestResult`, `MachineFailure`, `MachineActions.onRetest`; shared localized `relativeTimeL`.
- Produces: `MachineStatus(result, checkedAt)` UI state; typed status resources used by Tasks 6–7.

- **What:** Show the real localized failure reason and checked time in list/detail, with a 48dp Retest action.
- **Where:** `MachineTile`, `MachinesSheet` status map, and `MachineSheet` result area.
- **How:** Replace `Map<String,String?>` with typed `MachineStatus`; preserve check-on-open; Retest calls `onRetest`; failure updates only UI status, while success may refresh metadata. Render `about` through `MachineAbout.parse` plus localized plurals. Keep trusted/off copy unchanged and add a regression assertion for both strings.
- **Why:** Item 17's machine error currently has no reason, time, or recovery; item P2 asks for Retest.
- **Dependencies/Impacts:** Requires Task 4; changes screenshot fixtures only; no persistence/status schema.
- **Validation:** Reason/time/Retest visible; raw exception text absent; trusted risk copy still matches `strings_accounts.xml:50-52`.

- [ ] **Step 1: Write failing status tests.**
  - `statusShowsLocalizedReasonAndCheckedTime`: `Failure(TIMEOUT)` renders `Timed out` and a localized checked time.
  - `retestRunsAndUpdatesStatus`: click Retest; assert one callback and new result/time.
  - `failedRetestLeavesRowAndSecretUntouched`.
  - `statusDoesNotRenderRawExceptionText`.
  - `trustedRiskCopyStillExplainsBothStates`: assert exact current on/off resource strings after toggling.
  - `machineAboutUsesLocalizedPlural`: stored `Linux 6.8 · 16 cores` renders the localized 16-core plural; unparsed text remains visible without invented metadata.

- [ ] **Step 2: Run tests and verify current “Can't reach” tile fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MachineSheetTest"`
  Expected: FAIL on missing reason/time/Retest.

- [ ] **Step 3: Implement typed status state and localized reason mapping.**
  Use `relativeTimeL(checkedAt)`; never display `SshException.message`.

- [ ] **Step 4: Add Retest to list/detail and preserve check-on-open.**
  Keep Retest outside the row's primary click target and at least 48dp.

- [ ] **Step 5: Run targeted tests and machine screenshots.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MachineSheetTest" --tests "com.past9.phoneaos.ScreensTest" --tests "com.past9.phoneaos.DesignTokensTest"`
  Expected: PASS with updated online/failure/detail images.

- [ ] **Step 6: Commit.**
  `git commit -m "Machines: show status reasons and retest"`

#### Task 6: Bounded, redacted machine command history

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/machines/MachineHistory.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/machines/MachineTools.kt:13-43,100-135`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Machines.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1467`
- Modify: `app/src/main/res/values/strings_accounts.xml` and all locale counterparts
- Test: `app/src/test/java/com/past9/phoneaos/MachineHistoryTest.kt` (create)
- Test: `app/src/test/java/com/past9/phoneaos/MachineSheetTest.kt`, `SettingsSheetReadsTest.kt` (extend)
- Test: `app/src/test/java/com/past9/phoneaos/ScreensTest.kt` (add a history fixture)

**Interfaces:**
- Consumes: Task 4 `MachineCommand`, `MachineActions.onHistory`, existing `MachineService`.
- Produces: `MachineHistory.redact`, `record`, `load`, `remove`; one process-memory ring per machine, no persistence.

- **What:** Record and display the newest 50 redacted commands per machine in process memory, each shortened to 1,000 characters, without output.
- **Where:** new `MachineHistory.kt`, `MachineService`, `MachineRunTool`/`MachineJobStartTool`, and machine detail.
- **How:** Record after approval and execution attempt with exit/timed-out/duration; redact before truncation and use the same redacted command in machine activity title/meta; serialize each read-modify-write with a `Mutex` so parallel commands cannot lose entries; snapshot once per detail open through `rememberLoaded`; evict the ring from `MachineActions.onDelete` when a machine is removed. Existing tool output/transcript behavior is unchanged.
- **Why:** Resolves the Machines P2 history gap with bounded memory and no plaintext command store or Room migration.
- **Dependencies/Impacts:** Requires Task 4; no command execution/approval change; process death intentionally clears history under D6.
- **Validation:** 51st command evicts the oldest; secrets/output absent; limits disclosed in UI; concurrent records do not lose entries; removing a machine evicts its ring; a fresh process has no history.

- [ ] **Step 1: Write failing history tests.**
  - `historyKeepsNewestFifty`: insert 51; assert size 50, newest at index 0, oldest retained is command 2.
  - `historyShortensEachCommandToThousandCharacters`: assert stored length 1,000 and ellipsis.
  - `historyRedactsSecretsAndNeverStoresOutput`: input `TOKEN=sk-secret curl -H "Authorization: Bearer abc" "https://u:p@example.test/?api_key=hidden"`; assert none of `sk-secret`, `Bearer abc`, `u:p`, or `hidden` persists in history or activity title/meta and `[redacted]` appears; assert output is not stored in history.
  - `processDeathClearsHistory`: create a fresh `MachineHistory`/`MachineService`; assert empty history and no persisted key.
  - `concurrentRecordsKeepNewestFiftyWithoutLostUpdates`: launch 60 distinct records concurrently; assert 50 unique newest entries.
  - `historyLimitsAreDisclosed`: UI shows “Current session only · last 50 commands · shortened to 1,000 characters · secrets redacted.”
  - `removingMachineEvictsItsHistory`: record two entries, remove the machine, assert `load(id)` is empty.

- [ ] **Step 2: Run tests and verify history is absent.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MachineHistoryTest"`
  Expected: FAIL because no history contract exists.

- [ ] **Step 3: Implement redaction, the 50-entry ring, and the process-memory registry.**
  Redact credential assignments, authorization headers, URL userinfo, sensitive query keys, and PEM blocks before truncation.

- [ ] **Step 4: Record execution outcomes and render history from a stable snapshot.**
  Do not store stdout/stderr or write history to preferences/Room; call `history.remove(id)` from `MachineActions.onDelete` in `MainActivity` so removing a machine evicts its ring.

- [ ] **Step 5: Run targeted tests and screenshots.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MachineHistoryTest" --tests "com.past9.phoneaos.MachineSheetTest" --tests "com.past9.phoneaos.SettingsSheetReadsTest" --tests "com.past9.phoneaos.ScreensTest"`
  Expected: PASS; history/empty/error states captured.

- [ ] **Step 6: Commit.**
  `git commit -m "Machines: add bounded redacted command history"`

#### Task 7: SAF private-key import and secret hardening

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/machines/MachineKeyImport.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/machines/Ssh.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Machines.kt`
- Modify: `app/src/main/res/values/strings_accounts.xml` and all locale counterparts
- Test: `app/src/test/java/com/past9/phoneaos/MachineKeyImportTest.kt` (create)
- Test fixture: `app/src/test/resources/fixtures/ssh/encrypted_ed25519` (create; disposable test key, known test passphrase)
- Test: `app/src/test/java/com/past9/phoneaos/MachineSheetTest.kt`, `MachinesTest.kt` (extend)
- Test: `app/src/test/java/com/past9/phoneaos/ScreensTest.kt` (add a key-import fixture)

**Interfaces:**
- Consumes: Task 4 staged draft/commit and `GeneratedKey`; existing `ActivityResultContracts.OpenDocument`, `ContentResolver`, sshj.
- Produces: `MachineKeyImport.read(context, uri, passphrase: String?): KeyImportResult`, `Ssh.validatePrivateKey(privateKey, passphrase: String?): PrivateKeyValidation`.

- **What:** Add optional private-key import through SAF with bounded read, offline validation, inline errors, and encrypted save only after successful machine test/commit.
- **Where:** new import helper, `Ssh`, key-auth section of `MachineSheet`.
- **How:** Launch `OpenDocument("*/*")`; read at most 65,537 bytes on IO; reject NUL or any envelope other than exact OpenSSH BEGIN/END markers; validate with `SSHClient.loadKeys` (map passphrase/decrypt failures to `PASSPHRASE`, other parse failures to `MALFORMED`); stage private key/passphrase in `MachineDraft`; clear temporary URI/bytes after validation; never write a temp key file.
- **Why:** Resolves the Machines P2 key-import gap without adding storage permission or weakening secret handling.
- **Dependencies/Impacts:** Requires Task 4; no manifest/dependency change; imported key follows the same test-before-save path.
- **Validation:** Malformed/oversized/wrong-passphrase keys never write; valid OpenSSH key validates and can commit; old key survives failed import.

- [ ] **Step 1: Write failing import tests.**
  - `malformedKeyRejectedBeforeEncryptedSave`.
  - `oversizedKeyRejectedBeforeEncryptedSave`: 65,537 bytes is rejected; 65,536-byte boundary is covered by shape validation.
  - `validOpenSshKeyLoadsWithPassphrase`: load the disposable encrypted OpenSSH fixture with its known test passphrase and assert `PrivateKeyValidation.Valid`; also assert an unencrypted `Crypto.newKey` fixture loads with null passphrase.
  - `wrongPassphraseRejectedAndOldKeyPreserved`: use the encrypted fixture with a wrong passphrase and assert `KeyImportError.PASSPHRASE` plus unchanged prior secret.
  - `importReadIsBoundedAndOffMain`.
  - `privateKeyNeverLogged`: inspect Robolectric `ShadowLog` for fixture key/passphrase.
  - `secretBearingTypesMaskToString`: assert `GeneratedKey`, `KeyImportResult.Validated`, `MachineDraft`, and `MachineCredentialBlob` string forms omit fixture key/passphrase/password.

- [ ] **Step 2: Run tests and verify import is absent.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MachineKeyImportTest"`
  Expected: FAIL on missing import/validation contract.

- [ ] **Step 3: Implement bounded SAF read and offline sshj validation.**
  Do not add a manifest permission or copy bytes to project storage.

- [ ] **Step 4: Add Import private key UI and stage validated material in `MachineDraft`.**
  Keep pasted-key support; both paths share validation and commit.

- [ ] **Step 5: Run targeted tests and key-state screenshots.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MachineKeyImportTest" --tests "com.past9.phoneaos.MachineSheetTest" --tests "com.past9.phoneaos.MachinesTest" --tests "com.past9.phoneaos.ScreensTest"`
  Expected: PASS except documented environmental SSH baseline; no secret appears in logs/screenshots.

- [ ] **Step 6: Commit.**
  `git commit -m "Machines: import private keys through SAF"`

#### Task 8: Browser navigation, recovery, and accessible controls

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/browser/BrowserUiState.kt`
- Create: `app/src/main/java/com/past9/phoneaos/ui/screens/BrowserUi.kt`
- Create: `app/src/main/java/com/past9/phoneaos/browser/BrowserHandoff.kt` (the `BrowserHandoffTarget` type only; claim/validation land in Task 9)
- Modify: `app/src/main/java/com/past9/phoneaos/browser/BrowserEngine.kt:25-52,213-235,464-523`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Browser.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1325-1335`
- Modify: `app/src/main/res/values/strings_screens.xml` and all locale counterparts
- Test: `app/src/test/java/com/past9/phoneaos/BrowserNavigationTest.kt` (create)
- Test: `app/src/test/java/com/past9/phoneaos/ChatHeaderAndComposerTest.kt`, `ScreensTest.kt`, `AuditShotsTest.kt`, `SheetFieldTest.kt` (update)

**Interfaces:**
- Consumes: Shared Foundations `EmptyState`/`ErrorState`; existing `BrowserEngine.page`, WebView callbacks, profile keys.
- Produces: `BrowserUiState`, `BrowserErrorCode`, `BrowserNoticeCode`, `BrowserUrl`, and `BrowserHandoffTarget` (type only); `BrowserActions` navigation callbacks; Task 9 consumes the same state and extends the handoff file.

- **What:** Add Web back/forward/reload with enabled semantics, blank/error/notice recovery, Open URL validation, 48dp localized lock semantics, and meaningful helper labels while preserving the one Screen back exit.
- **Where:** new state/UI files, `BrowserEngine`, `Browser.kt`, and route actions.
- **How:** Publish typed UI state on main; add `forward()`/`reload()` and update state after navigation; extract testable `BrowserUi`; hide `AndroidView` under blank/error recovery but keep it visible under a dismissible notice overlay; use distinct content descriptions `Back` (screen) and `Web back`; parse Open URL locally before invoking the engine. Derive lock state from a parsed case-insensitive `https` scheme, never `startsWith("https")`. A `main/<profile>` key displays the full profile name; any other key displays localized `Helper: <full owner>` from the text before the first slash, ellipsized only by layout, never `substringBefore('/')` as the final label.
- **Why:** Fixes item 8 and Browser P2/a11y without redoing the delivered header Back behavior.
- **Dependencies/Impacts:** Requires Shared Foundations; no WebView permission/profile/isolation change; system Back behavior follows D3.
- **Validation:** Screen Back never calls web back; web controls reflect history; blank/error/notice recover; lock is 48dp with localized description; helper label is not a raw substring.

- [ ] **Step 1: Write failing browser state/parser tests.**
  - `screenBackDoesNotNavigateWeb`: state has history; click Back; assert `onClose = 1`, `onWebBack = 0`.
  - `webBackForwardReloadEnabledSemantics`: flags false/false disable both; flags true/true enable; clicks pass the selected engine key.
  - `blankPageOffersReloadAndOpenUrl`: `about:blank` shows both actions.
  - `loadErrorShowsLocalizedDetailRetryDismiss`: `HOST_LOOKUP` renders localized detail; Retry calls reload; Dismiss clears error.
  - `noticeShowsLocalizedDetailAndDismiss`: notice text and Dismiss are visible, the page content remains composed, and Dismiss clears only the notice.
  - `lockHas48dpBoundsAndLocalizedDescription`: HTTPS shows Secure HTTPS connection; HTTP shows Not a secure HTTPS connection.
  - `lockUsesParsedSchemeNotPrefix`: `httpx://example.com` is not reported secure.
  - `helperProfileHasLocalizedLabelNotRawSubstring`.
  - `urlParserRejectsFileJavascriptUserinfoAndOver2048`.

- [ ] **Step 2: Run tests and verify current Browser lacks controls/recovery.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.BrowserNavigationTest"`
  Expected: FAIL on missing controls/states/semantics.

- [ ] **Step 3: Implement typed `BrowserUiState`, URL parser, and engine navigation/state updates.**
  Preserve legacy `page`/`notice`/`lastError`/`lastStatus` for tools.

- [ ] **Step 4: Implement `BrowserUi`, route actions, recovery states, and localized semantics.**
  Keep exactly one screen-exit control; Retry/Dismiss are 48dp and named.

- [ ] **Step 5: Run targeted and screenshot/semantic tests.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.BrowserNavigationTest" --tests "com.past9.phoneaos.ChatHeaderAndComposerTest" --tests "com.past9.phoneaos.ScreensTest" --tests "com.past9.phoneaos.AuditShotsTest" --tests "com.past9.phoneaos.SheetFieldTest" --tests "com.past9.phoneaos.DesignTokensTest"`
  Expected: PASS; blank/error/notice/navigation images exist in light/dark.

- [ ] **Step 6: Commit.**
  `git commit -m "Browser: add navigation and recoverable page states"`

#### Task 9: Validated browser handoff targeting

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/browser/BrowserHandoff.kt` (add claim/validation; the `BrowserHandoffTarget` type landed in Task 8)
- Modify: `app/src/main/java/com/past9/phoneaos/browser/BrowserService.kt:77-99`
- Modify: `app/src/main/java/com/past9/phoneaos/tools/BrowserTools.kt:21-31,158-166`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Browser.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1325-1335`
- Modify: `app/src/main/res/values/strings_screens.xml` and all locale counterparts
- Test: `app/src/test/java/com/past9/phoneaos/BrowserHandoffTest.kt` (create)
- Test: `app/src/test/java/com/past9/phoneaos/BrowserNavigationTest.kt` (extend)

**Interfaces:**
- Consumes: Task 8 `BrowserUiState`/actions/`BrowserHandoffTarget`; an exact `"$owner/$profile"` engine lookup in `BrowserService` (extend `existing` at `BrowserService.kt:98`, which currently takes only `owner`, via an overload or a defaulted `profile` so the existing `existing(ctx.agentLabel)` caller in `WebAppTools.kt:46` keeps compiling; never `await`/create one); the route's active chat rows (`dataDb.chat()`, `MainActivity.kt:229,239`) and existing `AgentRuntime.answer` (which delegates to `RemoteSession.answer`, `AgentRuntime.kt:998-999`).
- Produces: `BrowserHandoffNav`, `HandoffValidation`; exact `onHandBack(target)` behavior.

- **What:** Bind a handoff to the exact current engine/profile/host and exact pending question; reject stale or invalid handoffs without answering.
- **Where:** `browser/BrowserHandoff.kt` (claim/validation), Browser tool/service, the Browser route (which already holds the active chat rows), and no `AgentRuntime` change.
- **How:** `browser_handoff` strictly resolves the agent's current profile, verifies an existing engine at `"$owner/$profile"` and an HTTP(S) host, claims the single pending target, then asks; it clears the target in `finally` only when that ask completes or cancels. Browser selects `engineKey`. Hand back revalidates the selected engine key, the current host, and that exactly one unresolved row in the passed active-chat list matches the claimed text/options; it answers that row's id only. Two identical matches, no match, or any mismatch leaves the question unanswered; Screen back leaves it pending.
- **Why:** Prevents wrong-profile browsing and wrong-question completion, which the current generic `lastOrNull question` path can cause (`MainActivity.kt:1329-1331`).
- **Dependencies/Impacts:** Requires Task 8; adds no question schema, permission, or browser navigation policy.
- **Validation:** Unknown profile/blank URL/host redirect rejected; valid target selects exact engine; only the one matching row id is answered (local or linked); second active handoff rejected.

- [ ] **Step 1: Write failing handoff tests.**
  - `validHandoffSelectsExactOwnerProfileAndCurrentHost`.
  - `unknownProfileRejectedBeforeAsk`.
  - `blankOrAboutBlankUrlRejectedBeforeAsk`.
  - `redirectedHostRejectsHandBackAndDoesNotAnswerQuestion`.
  - `profileSwitchRejectsHandBackAndDoesNotAnswerQuestion`.
  - `handBackAnswersOnlyMatchingQuestion`: two pending questions; target matches one; assert only that id receives Done.
  - `validateCurrentMatchesLinkedChatRows`: pass a linked-style active-chat list whose row ids are absent from the local pending map; assert `Valid` carries that row id, so the route can answer it through the existing `AgentRuntime.answer` delegation.
  - `secondHandoffRejectedWhileOneActive`.
  - `screenBackLeavesHandoffPendingWithoutAnswer`.
  - `processDeathClearsTargetAndDoesNotAnswer`: simulate a fresh process with the question still pending; assert no target, no answer, and a localized fresh-handoff required state.

- [ ] **Step 2: Run tests and verify current generic handoff fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.BrowserHandoffTest"`
  Expected: FAIL on missing target/validation/matching.

- [ ] **Step 3: Implement `BrowserHandoffNav` claim/clear, the exact `"$owner/$profile"` engine lookup, and strict tool-side validation.**
  Do not fall back to another profile, create a browser, or synthesize a URL.

- [ ] **Step 4: Implement exact engine selection, matching-row resolution, and guarded Hand back.**
  Require exactly one unresolved row matching the target text/options and answer its row id; invalid handback shows a localized reason, does not answer, and does not pop.

- [ ] **Step 5: Run targeted tests and handoff screenshots.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.BrowserHandoffTest" --tests "com.past9.phoneaos.BrowserNavigationTest" --tests "com.past9.phoneaos.AuditShotsTest" --tests "com.past9.phoneaos.DesignTokensTest"`
  Expected: PASS; valid/invalid handoff states captured.

- [ ] **Step 6: Commit.**
  `git commit -m "Browser: validate handoff targets"`

#### Task 10: Browser settings undo/confirm and localized validation

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/browser/IsolatedOrigins.kt:18-64,78-83`
- Modify: `app/src/main/java/com/past9/phoneaos/browser/WhatsAppCall.kt:14-50`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/BrowserSheet.kt:28-43,51-119,127-204`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt` browser summary
- Modify: `app/src/main/java/com/past9/phoneaos/data/Settings.kt:387-422`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1256-1271`
- Modify: `app/src/main/res/values/strings_more.xml` and all locale counterparts
- Test: `app/src/test/java/com/past9/phoneaos/BrowserSheetTest.kt` (update)
- Test: `app/src/test/java/com/past9/phoneaos/IsolatedOriginsTest.kt`, `WhatsAppCallTest.kt`, `SettingsCarryOverTest.kt`, `SettingsLinesTest.kt` (update)

**Interfaces:**
- Consumes: Task 1 grouped Settings model; Shared Foundations B4 conflict-safe isolated-origin undo plus `AppNotice`/`ConfirmSheet`/`SheetField`. This task adds typed validation, test-number behavior, and the non-restorable fallback; it does not reimplement the shared undo host.
- Produces: typed origin/test-number errors, restore actions, localized browser summary; no storage-key changes.

- **What:** Localize Browser settings validation/warning/summary and make isolated-site/test-number removal reversible for 10 seconds or explicitly confirmed when restore is unavailable.
- **Where:** `IsolatedOrigins`, `CallTestAccounts`, `BrowserSheet`, Settings browser loader/summary, and route actions.
- **How:** Replace UI-facing `Bad.why` strings with enums mapped in `BrowserSheet`; keep agent-facing `CallTestAccounts.why()` English. Capture removal index and a list revision; show `AppNotice.say(..., stringResource(R.string.ui_undo), 10_000)`. Undo restores exact order/switch state only when the revision is unchanged; if a newer edit exists, it re-adds only the missing origin/number without dropping newer entries or overriding a newer switch choice, and announces `ui_undo_conflict`. If `canRestore` is false, open destructive `ConfirmSheet` before mutation.
- **Why:** Resolves item 10, BrowserSheet P2, raw-validation i18n, and the remaining Settings summary localization without changing origin/number policy.
- **Dependencies/Impacts:** Requires Tasks 1 and Shared Foundations; `SettingsLoaders.browser` returns origins; existing preference keys/caps remain.
- **Validation:** Undo restores exactly when unchanged and merges safely on conflict; fallback confirms before removal; typed errors render localized text; no English validation literals remain in parser UI paths.

- [ ] **Step 1: Write failing Browser settings tests.**
  - Update existing add/refuse/wildcard tests to assert resource text, not parser literals.
  - `originRemovalShowsTenSecondUndoAndRestoresAtOriginalIndex`: remove middle origin; inspect `AppNotice.current.durationMs == 10_000`; invoke Undo; assert original order.
  - `originRemovalFallsBackToConfirmWhenRestoreUnavailable`: `canRestore = false`; tap remove; assert list unchanged and ConfirmSheet visible; confirm; assert removal.
  - `testNumberRemovalUndoRestoresSwitchState`: remove last enabled number; Undo with no newer edit; assert number order and enabled state restored.
  - `undoDoesNotOverwriteNewerOriginNumberOrSwitchEdit`: remove an origin/number, make a newer list/switch edit, then Undo; assert the removed item returns once, newer items/switch choice remain, and `ui_undo_conflict` is announced.
  - `browserSettingsSummaryIsLocalized`: zero/one/many origins use resources; no `None ·`/`sites ·` Kotlin literals.
  - `validationParsersExposeTypedReasonsNotEnglish`: source scan finds no UI-validation `Bad("...")` literals in `IsolatedOrigins`/`CallTestAccounts.normalise/add`.

- [ ] **Step 2: Run tests and verify current immediate removal/raw strings fail.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.BrowserSheetTest" --tests "com.past9.phoneaos.IsolatedOriginsTest" --tests "com.past9.phoneaos.SettingsLinesTest"`
  Expected: FAIL on undo/confirm and typed/localized assertions.

- [ ] **Step 3: Implement typed validation reasons and resource mapping.**
  Preserve all existing accepted/rejected inputs, caps, and stored formats.

- [ ] **Step 4: Implement restore actions, 10-second undo, fallback confirmation, and localized summaries/warning.**
  Keep inline validation directly under the existing fields.

- [ ] **Step 5: Run targeted tests, carry-over tests, screenshots, and translation gate.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.BrowserSheetTest" --tests "com.past9.phoneaos.IsolatedOriginsTest" --tests "com.past9.phoneaos.WhatsAppCallTest" --tests "com.past9.phoneaos.SettingsCarryOverTest" --tests "com.past9.phoneaos.SettingsLinesTest" --tests "com.past9.phoneaos.AuditShotsTest" --tests "com.past9.phoneaos.I18nShotsTest" --tests "com.past9.phoneaos.DesignTokensTest"`
  Run: `python scripts/check-translations.py --quiet`
  Expected: PASS and `54 locales, 0 problems`.

- [ ] **Step 6: Commit.**
  `git commit -m "Browser settings: localize validation and add safe removal"`

#### Task 11: Structured Automation allowlist validation

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/MacroSheet.kt:81,101`
- Modify: `app/src/main/java/com/past9/phoneaos/automation/MacroDroid.kt:88-94`
- Modify: `app/src/main/java/com/past9/phoneaos/automation/AndroidIntents.kt:215-221`
- Modify: `app/src/main/res/values/strings_more.xml` and all locale counterparts
- Test: `app/src/test/java/com/past9/phoneaos/MacroSheetTest.kt` (create)
- Test: `app/src/test/java/com/past9/phoneaos/MacroDroidTest.kt`, `AndroidIntentTest.kt` (extend)
- Test: `app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt` (add an invalid-line screenshot)

**Interfaces:**
- Consumes: existing `MacroActions`, `MacroRules`, `IntentRules`, Shared Foundations `SheetField` and localized `stringResource`.
- Produces: `MacroRuleError`, `IntentRuleError`, `RuleProblem`, `MacroRules.problems`, `IntentRules.problems`; no execution/approval/storage-key change.

- **What:** Validate macro names and `action | package` intent lines one by one; show a localized line-numbered inline error and persist only a clean list.
- **Where:** `MacroSheet` editors, the pure `MacroRules`/`IntentRules` parsers, and `strings_more.xml`.
- **How:** `MacroSheet` keeps edits local, computes `problems` on each change, passes the first problem to `SheetField(isError, supportingText)`, and calls `setAllowlist`/`setIntents` only when that list has no problems; the dismiss `save()` writes only clean fields. `MacroRules.problems` rejects names over 80 characters or containing a control character (blank tokens/trailing newlines are skipped); `IntentRules.problems` rejects blank/invalid actions or components and packages other than `*` or a dotted package, while preserving the existing bare-action-as-`*` rule and the `package/class` component form that `pairLine` emits. `parseAllowlist` stays tolerant for already-stored text. No change to macro execution, intent dispatch, approval, or stored keys.
- **Why:** Item 18's Automation row otherwise lets a malformed rule look active while it can never match.
- **Dependencies/Impacts:** Requires Shared Foundations `SheetField`; no schema, permission, or scheduler change. Existing macro/intent tests and stored formats remain.
- **Validation:** A malformed line shows the localized error with its line number, the setter is not called, and the saved list is unchanged; a clean list saves once; `*`, bare actions, and exact packages still work; translation gate clean.

- [ ] **Step 1: Write failing Automation allowlist tests.**
  - `invalidMacroLineShowsInlineErrorAndDoesNotSave`: enter an 81-character macro name; assert the localized line error and setter count 0.
  - `invalidIntentLineShowsInlineErrorAndDoesNotSave`: enter `com.example.DO | bad package`; assert the localized error and setter count 0.
  - `validMacroAndIntentLinesPersist`: `Wifi off` and `android.intent.action.SEND | com.whatsapp`; assert the setters receive the clean text and no problem is shown.
  - `bareActionAndStarRemainValid`: `c.D` and `a.B | *` produce no problem and keep their existing `*` meaning.
  - `componentOnlyIntentLineRemainsValid`: `com.example/.Main | *` (the `pairLine` component form) produces no problem.
  - `storedInvalidLineIsShownButNotDeleted`: load an old invalid list; assert the error is visible and the stored text is not rewritten until edited.
  - `problemsReportLineNumbers`: a malformed second line reports line 2.

- [ ] **Step 2: Run tests and verify the current save-on-each-edit behavior fails.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MacroSheetTest"`
  Expected: FAIL on missing `problems`/inline error and on the setter being called with invalid text.

- [ ] **Step 3: Implement `MacroRuleError`/`IntentRuleError`/`RuleProblem` and the pure `problems` functions.**
  Keep `parseAllowlist` tolerant; do not change execution, dispatch, approval, or stored keys.

- [ ] **Step 4: Wire inline errors and clean-only persistence in `MacroSheet`; add the localized `strings_more` resources.**
  Invalid text stays visible in the editor but never replaces the saved valid list.

- [ ] **Step 5: Run targeted tests, screenshots, and the translation gate.**
  Run: `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MacroSheetTest" --tests "com.past9.phoneaos.MacroDroidTest" --tests "com.past9.phoneaos.AndroidIntentTest" --tests "com.past9.phoneaos.AuditShotsTest" --tests "com.past9.phoneaos.DesignTokensTest"`
  Run: `python scripts/check-translations.py --quiet`
  Expected: PASS; invalid/valid allowlist states captured; `54 locales, 0 problems`.

- [ ] **Step 6: Commit.**
  `git commit -m "Automation: validate macro and intent allowlists"`

### 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| Shared Foundations lands after this work or with different signatures | Medium | High | Task 1 has a hard predecessor gate; consume contracts and do not fork primitives. |
| Settings refactor drops a conditional row or changes an out-of-scope control | Medium | High | Exact key inventory, screenshot matrix, and unchanged Wake Word/Media/Screen assertions. |
| Runtime confirmation understates shared-runtime effects | Low | High | Copy is derived from `SubscriptionRuntime.dir/delete/signOut`; test exact disclosure. |
| Quiet-hours Save persists but rearm fails | Medium | High | Keep value, show retryable error, reuse `Wakes.rearm`; no parallel scheduler. |
| Machine probe accidentally writes through `MachineService.open` | Medium | High | `probe` has no store reference; test store snapshot before/after failure/success. |
| Auth transition leaves a stale secret | Medium | High | Commit always writes all three slots; explicit transition tests. |
| History redaction misses an unusual secret shape | Medium | High | No output stored; broad credential/header/URL/PEM redaction; 50×1,000 bound; security tests. |
| SAF import reads a huge or malicious file | Low | High | 65,537-byte bounded read, NUL/envelope checks, offline sshj validation, no temp copy. |
| Browser navigation controls confuse Back semantics | Medium | Medium | Distinct `Back`/`Web back` labels and tests; system Back preserved under D3. |
| Handoff answers a different question after redirect/profile change | Low | High | Single active target, exact engine/host/question matching, no generic `lastOrNull`. |
| Automation allowlist validation rejects a line that previously matched | Low | Medium | Preserve bare-action-as-`*` and `*` package; validate only blank/control/over-length and package shape; legacy-line tests. |
| Origin/number undo clobbers a newer edit | Low | Medium | Restore by index/merge, bounded 10 seconds, test switch-state restoration. |
| Localization expansion misses placeholders/plurals | Medium | Medium | Translation gate plus I18nShots and formatted-copy tests. |
| Environmental SSH/Robolectric failures obscure regressions | High | Medium | Compare failing classes with the documented 25-test baseline; no new class allowed. |

Blast radius is limited to `app/` UI, machine/browser/automation domain code, resources, and tests. Room, manifest, Gradle, Wear, host, top-level `tools/`, and `scripts/` remain unchanged.

### 16. Test Strategy

- **Pure unit:** Settings filter/key inventory, name draft, quiet-hours semantics, machine normalization/duplicate detection, history redaction/caps, key-file validation, URL parsing, handoff matching, macro/intent allowlist problems.
- **Store/Robolectric:** machine failed-test snapshots, credential transitions, process-memory history isolation/concurrency, carry-over preferences, no main-thread reads.
- **Compose/Robolectric:** blank-name Save, runtime confirmation, TimePicker/overnight summary, machine status/Retest/history/import, browser navigation/recovery/lock/helper semantics, handoff invalid states, Automation allowlist inline errors, undo/confirm.
- **SSH integration:** existing `MachinesTest` covers password/key/pin/gateway/files/jobs/approval; update it for store-free probe and successful commit. Environmental baseline failures remain documented.
- **Screenshots:** update `ScreensTest`, `AuditShotsTest`, `I18nShotsTest`, and `BrowserSheetTest` for light/dark Settings, Reliability, Machines, Browser blank/error/notice/navigation/handoff, Browser settings undo/confirm, and Automation invalid/valid allowlists.
- **Static guards:** `DesignTokensTest`, `MainThreadReadsTest`, `LoadsTest`, `SheetFieldTest`, and a targeted source scan for raw UI-validation literals.
- **Regression:** `SettingsCarryOverTest`, `ProactiveTest`, `ReminderEscalationTest`, `IsolatedOriginsTest`, `MacroDroidTest`, `AndroidIntentTest`, and all existing Browser/Machine tests.
- **Full gate:** `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest`; compare with 2,907/9 skipped/25 environmental baseline and reject new failing classes.
- **Localization:** `python scripts/check-translations.py --quiet` must report 54 locales and 0 problems.
- **Device QA:** side-by-side `.test` app only; verify TalkBack names/roles/states, 48dp bounds, rotation/process death, real WebView back/forward/reload/error recovery, exact handoff profile/host (local and lent), SSH failure preservation, SAF import, quiet-hours rearm, Automation inline allowlist errors, and 10-second undo.

### 17. Acceptance Criteria

- [ ] Settings search filters localized rows, preserves hierarchy/stable keys, and offers a clear-action no-results state.
- [ ] Blank user/agent names show inline error and cannot save; valid names save trimmed exactly once.
- [ ] Settings summaries contain no `Â·`; all new copy and accessibility text is localized.
- [ ] Runtime deletion cannot execute before confirmation and discloses download removal plus subscription sign-out.
- [ ] Quiet hours use Start/End TimePickers, show `23:00–07:00`, allow overnight, reject equal endpoints, retain the current default, save once, rearm once, recover a crash-interrupted rearm, and label inexact fallback truthfully.
- [ ] Reminder playback/per-reminder controls and 7-day notification/30-day default Inbox retention are unchanged.
- [ ] Invalid or duplicate machine endpoints never test or persist.
- [ ] A failed machine test preserves the prior row, password/key/passphrase, host-key pin, and `about`.
- [ ] Password→key and key→password clear the inactive stale secret; secrets never appear in logs/history/screenshots.
- [ ] New machine credentials publish through the versioned encrypted blob/atomic pointer; old rows remain legacy-readable, corrupt pointed blobs fail closed, and the downgrade limitation is documented.
- [ ] Machine detail/list show localized real status reason, checked time, and Retest; trusted risk copy remains unchanged.
- [ ] Command history is newest-first, capped at 50, each command capped at 1,000 characters, output-free, secret-redacted, loaded off-main, and evicted when its machine is removed.
- [ ] SAF key import is bounded at 64 KiB, validated before encrypted save, preserves old keys on failure, and adds no permission.
- [ ] Browser retains one Screen back exit; Web back/forward/reload have correct enabled semantics; system Back follows D3.
- [ ] Blank/error/notice browser states have localized Reload/Open URL/Retry/Dismiss recovery as appropriate.
- [ ] Browser lock has a 48dp accessible target and localized description; helper profiles have meaningful localized labels.
- [ ] Invalid browser URLs and invalid/stale/cross-host handoffs are rejected without navigation or answering a question.
- [ ] Isolated-site/test-number removal offers conflict-safe 10-second undo when restorable, otherwise confirms before mutation.
- [ ] Automation macro/intent allowlists show a localized line-numbered error for a malformed line and do not persist it; `*`, bare actions, and exact packages remain accepted.
- [ ] No Room schema, manifest permission, dependency, repository, targetSdk, retention, or out-of-scope Watch/Screen behavior changes.
- [ ] Targeted tests/screenshots, full suite baseline comparison, and translation gate pass with evidence.

### 18. Final Checklist

- [ ] Shared Foundations predecessor is landed and its contracts are consumed without duplication.
- [ ] All eleven tasks executed in order and validated.
- [ ] Tests added/updated and passing; no new failing class beyond the 25 environmental failures.
- [ ] `DesignTokensTest`, `MainThreadReadsTest`, `LoadsTest`, `SheetFieldTest`, and translation gate pass.
- [ ] Light/dark screenshots and semantic assertions cover every changed state.
- [ ] No Room/schema, manifest, Gradle, dependency, permission, or targetSdk change.
- [ ] Notification/Inbox retention, exact alarms, machine risk copy, Automation dispatch/approval behavior, and out-of-scope Watch/Screen behavior remain unchanged.
- [ ] No README/ADR change is required; user-visible behavior is documented by resources and this plan.
- [ ] Diff reviewed for secret leakage, blocking composition, unbounded reads, missing localization, and Back/undo regressions.
- [ ] Final evidence includes commands, outputs, screenshot paths, and environmental-baseline comparison.

#### Task 12: Notification history count and retention copy

- **What:** Show the real notification-history count instead of a silent `take(6)`, and make the retention copy match the one-week retention the reader keeps.
- **Where:** `ui/screens/Notifications.kt`, `ui/screens/Settings.kt`, `res/values/`, tests.
- **How:** Render the exact shown/total count with a localized "Show all", and derive the retention string from the actual retention so no "a week"/30-day mismatch remains.
- **Why:** Audit item 14 lists the silent six-row cut; the audit also reads the retention as 30 days, while `system/NotificationReader.kt:16` keeps one week and Inbox retention is the separate 7/30/90 setting (`docs/ui-ux-audit.md:259-272`).
- **Dependencies/Impacts:** Task 1 notification-history confirmation; decision S6 is unchanged.
- **Validation:** `NotificationsLimitsTest` asserts the count and expansion; `TranslationsCheckTest` covers the new strings.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Notifications.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/NotificationsLimitsTest.kt`

- [ ] **Step 1:** Write `notificationHistoryShowsExactCountAndExpands` and `retentionCopyMatchesSevenDays`.
- [ ] **Step 2:** Run and confirm the six-row cut and the ambiguous copy.
- [ ] **Step 3:** Implement the count and the aligned copy.
- [ ] **Step 4:** Re-run the settings and notification suites plus the translation check.
- [ ] **Step 5:** Commit with `Notifications: disclose history limits`.

# Appendix F - Watch Pairing, Screen Automation, Wakeups, and Media Apps

**Spec:** `docs/ui-ux-audit.md` - Part 2 items 6, 16, 22, 26, and 27 at `:168-176,286-291,347-353,371-382`, plus the related P2 findings at `:384-430`; shared prerequisite `this file, Appendix A`.

> Normative annex. Execute after Appendix A. This annex owns the watch pairing surface, wake-word controls, Media Apps, screen automation, screen recording, and local wakeups.

## Watch Pairing, Screen Automation, Wakeups, and Media Apps

### Context

- Watch pairing has no pair-another or live status, unpair is a primary one-tap action, and permanent camera denial has no Settings route (`ui/screens/WatchPair.kt`).
- Screen and macro rules are stored as unvalidated pipe-delimited text; a bad package is silently dropped or treated as ASK (`ui/screens/ScreenSheets.kt`, `screen/ScreenModel.kt`).
- Screen recording has fixed caps (150 MiB, 40 runs, 400 frames, 600 steps) but no visible usage, quality, playback, or selection; some save errors appear only at the end.
- Wakeups are agent-tool-only; there is no local list/create/cancel surface. Media Apps hides automatic behavior behind a gesture and uses undersized chips.
- Wake-word sensitivity descriptions are hardcoded English and forgetting the model discards failure silently.

### Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| W1 | Recording caps stay at 150 MiB, 40 runs, 400 frames, and 600 steps; the surface shows current usage and the effect of the next write. | default - vetoable | Raise the caps or add automatic pruning | The user needs to see the bound, not a larger one; pruning recorded evidence needs its own retention contract. |
| W2 | A screen recording starts only after an explicit selection sheet (target app, duration, quality) and every save failure surfaces before the recording ends. | default - vetoable | Keep the single Start gesture and report failures at the end | The audit names the missing choices and the late errors (`docs/ui-ux-audit.md:376-382`). |
| W3 | Wakeups get a local list/create/cancel surface backed by the existing alarm registry, with no new permission or scheduler. | evidence `app/src/main/java/com/past9/phoneaos/system/Alarms.kt` | Leave wakeups agent-only and document the tool | The registry already schedules them; the audit lists the missing surface (`docs/ui-ux-audit.md:371-375`). |
| W4 | Watch unpair uses `ConfirmSheet`, one active pairing panel remains, and camera denial offers Open Settings after the second denial. | default - vetoable | Keep unpair as a one-tap primary action | Unpairing is irreversible for the user and appears in the one-tap table (`docs/ui-ux-audit.md:195-209`). |

#### Decisions to veto

- W1: Recording caps stay unchanged and become visible. Flip with "Raise the caps or add automatic pruning with a retention contract".
- W2: Screen recording requires an explicit choice sheet and reports failures early. Flip with "Keep the single Start gesture".
- W4: Watch unpair is confirmed and camera denial routes to Settings. Flip with "Keep unpair as a one-tap primary action".


### Implementation Steps

#### Task F1: Watch pairing status, pair-another, and camera recovery

- **What:** Show live pairing status, add Pair another, confirm unpair, and route permanent camera denial to app Settings.
- **Where:** `ui/screens/WatchPair.kt`, `AndroidManifest.xml`, strings, tests.
- **How:** Keep one active pairing panel; unpair uses `ConfirmSheet`; camera denial offers Open Settings after the second denial; flashlight target is at least 48dp.
- **Why:** The current screen has dead ends and an irreversible primary action.
- **Dependencies/Impacts:** Shared Foundations B1/A4.
- **Validation:** `WatchPairTest` and `WatchPairShotsTest` cover status, pair another, confirm, and denial.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/WatchPair.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/WatchPairTest.kt`

- [ ] **Step 1:** Write `unpairRequiresConfirmation` and `permanentCameraDenialOpensSettings`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the status and recovery routes.
- [ ] **Step 4:** Re-run tests and shots.
- [ ] **Step 5:** Commit with `Watch: recover pairing and camera`.

#### Task F2: Wake-word contracts, failure, and forget

- **What:** Localize sensitivity descriptions, explain the effect of each level, confirm forget, and surface a retryable failure.
- **Where:** `ui/screens/WakeWordSheet.kt`, `wakeword/WakeDetector.kt`, strings, tests.
- **How:** Use `ChoiceCard` descriptions; forget uses `ConfirmSheet`; failure keeps the current model and offers Retry.
- **Why:** Raw adjectives and silent discard leave the user guessing.
- **Dependencies/Impacts:** Shared Foundations B2/A4.
- **Validation:** `WakeWordTest` and `WakeWordShotsTest` cover descriptions, forget, failure, and retry.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/WakeWordSheet.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/WakeWordTest.kt`

- [ ] **Step 1:** Write `forgetRequiresConfirmation` and `failedModelLoadOffersRetry`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the copy and safety.
- [ ] **Step 4:** Re-run tests and shots.
- [ ] **Step 5:** Commit with `Wake word: explain and recover`.

#### Task F3: Media Apps search, target size, and automatic reset

- **What:** Add search, 48dp chips, generic icon fallback, and an explicit automatic-mode reset; refresh permission state on resume.
- **Where:** `ui/screens/MediaAppsSheet.kt`, `Settings.kt`, strings, tests.
- **How:** Search by app name; keep the automatic gesture as a shortcut but add a visible switch/action; explain what automatic mode changes.
- **Why:** Hidden gestures and 40dp chips are inaccessible.
- **Dependencies/Impacts:** Shared Foundations B1.
- **Validation:** `MediaAppsTest` and `MediaAppsShotsTest` cover search, targets, permission resume, and reset.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/MediaAppsSheet.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/MediaAppsTest.kt`

- [ ] **Step 1:** Write `mediaAppsSearchFindsByName` and `automaticModeHasVisibleReset`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement search, targets, and reset.
- [ ] **Step 4:** Re-run tests and shots.
- [ ] **Step 5:** Commit with `Media Apps: expose automatic behavior`.

#### Task F4: Typed automation rules and one staged Save

- **What:** Replace pipe-delimited macro, screen, and intent text with typed rows, inline validation, and one Save per sheet.
- **Where:** `ui/screens/MacroSheet.kt`, `ScreenSheets.kt`, `AndroidIntents.kt`, `automation/`, tests.
- **How:** Parse on edit into a typed model; reject unknown packages/actions; show the parsed summary; commit once; keep existing serialized storage compatible.
- **Why:** Silent drops and ASK fallbacks change automation behavior without notice.
- **Dependencies/Impacts:** Shared Foundations B2; existing `IsolatedOrigins` parser pattern.
- **Validation:** `MacroSheetTest`, `ScreenSheetTest`, and `AndroidIntentsTest` cover valid, invalid, and staged save.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/MacroSheet.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ScreenSheets.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/automation/AndroidIntents.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ScreenSheetTest.kt`

- [ ] **Step 1:** Write `invalidRuleDoesNotSave` and `unknownIntentActionIsRejected`.
- [ ] **Step 2:** Run and confirm the current silent behavior.
- [ ] **Step 3:** Implement typed parsing and staged Save.
- [ ] **Step 4:** Re-run the automation suites.
- [ ] **Step 5:** Commit with `Automation: validate rules before save`.

#### Task F5: Screen vocabulary, throttling, and learned save

- **What:** Explain Locked, throttle MotionEvent streaming to one RPC per 16 ms with a bounded queue, and move learned save errors and the 60-step limit to the point of action.
- **Where:** `ui/screens/ScreenSheets.kt`, `screen/ScreenModel.kt`, `screen/ScreenSession.kt`, `ScreenRunsSheets.kt`, tests.
- **How:** Coalesce moves; use `Channel` capacity 1 and drop stale moves; show progress; name learned apps from the real label; keep Save disabled only with an explained slug error.
- **Why:** The current path floods RPC and reports failure too late.
- **Dependencies/Impacts:** F4.
- **Validation:** `ScreenSessionTest` covers throttling, cancel, 60-step limit, and save failure at the action.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ScreenSheets.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/screen/ScreenSession.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ScreenSessionTest.kt`

- [ ] **Step 1:** Write `moveEventsAreCoalesced` and `sixtyStepLimitIsShownBeforeAction`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement throttling and inline progress.
- [ ] **Step 4:** Re-run the screen suites.
- [ ] **Step 5:** Commit with `Screen: bound event streaming`.

#### Task F6: Recording policy, storage, and error handling

- **What:** Expose resolution, quality, and duration; preserve the 150 MiB/40-run/400-frame/600-step caps; show usage and warn at 80%; never discard a failed run silently.
- **Where:** `ui/screens/ScreenRunsSheets.kt`, `screen/ScreenRuns.kt`, `ScreenSheets.kt`, strings, tests.
- **How:** Add bounded choices; show counts/bytes; preflight storage; keep the last recoverable run; surface an inline error with Retry.
- **Why:** Silent caps and late errors lose work.
- **Dependencies/Impacts:** F5; Shared Foundations B2.
- **Validation:** `ScreenRunsSheetsTest` covers caps, warning, failure, and settings.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ScreenRunsSheets.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/screen/ScreenRuns.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ScreenRunsSheetsTest.kt`

- [ ] **Step 1:** Write `recordingCapsAreVisible` and `failedSaveKeepsRunAndOffersRetry`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the policy and error state.
- [ ] **Step 4:** Re-run tests and shots.
- [ ] **Step 5:** Commit with `Screen recording: make limits visible`.

#### Task F7: Recording management, playback, app picker, and learned navigation

- **What:** Add select/delete with confirmation, playback controls, searchable app picker, and clickable learned-app rows; keep the test app choice explicit.
- **Where:** `ScreenRunsSheets.kt`, `ScreenRuns.kt`, `ScreenSheets.kt`, tests.
- **How:** Delete requires `ConfirmSheet`; one foreground player with play/pause/seek/speed; app search; learned rows navigate to the learned detail; test uses the selected app, not always Settings.
- **Why:** The current screen can record but cannot manage the result.
- **Dependencies/Impacts:** F6; Shared Foundations B4.
- **Validation:** `ScreenRunsShotsTest` covers delete, playback, search, learned row, and test app.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ScreenRunsSheets.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ScreenRunsShotsTest.kt`

- [ ] **Step 1:** Write `deleteRunRequiresConfirmation` and `learnedAppRowOpensDetail`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement management and playback.
- [ ] **Step 4:** Re-run tests and shots.
- [ ] **Step 5:** Commit with `Screen recording: add management`.

#### Task F8: Local one-off wakeups

- **What:** Add a local wake list/create/cancel surface using the existing exact-alarm registry; one-off by default, `maxTries=1`, non-urgent, quiet 23:00-07:00, retry at least 15 minutes, at most 24 active wakes.
- **Where:** `ui/screens/WakeupsSheet.kt`, `triggers/Wakes.kt`, `system/Alarms.kt`, tests.
- **How:** Create/cancel local rows; require exact-alarm capability; show live channel state; keep computer-driven `WakeModel` unchanged.
- **Why:** Wakeups are currently agent-tool-only and have no feedback.
- **Dependencies/Impacts:** Exact alarms; no new scheduler.
- **Validation:** `WakeModelTest` and `WakeupsTest` cover create, cancel, cap, quiet hours, and unavailable exact alarm.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/WakeupsSheet.kt`
  - Modify: `app/src/main/java/com/past9/phoneaos/triggers/Wakes.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/WakeModelTest.kt`

- [ ] **Step 1:** Write `localWakeRequiresExactAlarm` and `wakeListCapsAt24`.
- [ ] **Step 2:** Run and confirm failure.
- [ ] **Step 3:** Implement the local editor and list.
- [ ] **Step 4:** Re-run tests.
- [ ] **Step 5:** Commit with `Wakeups: add local control`.

#### Task F9: Accessibility, localization, screenshots, and full verification

- **What:** Apply 48dp targets, localized strings, light/dark shots, and the full regression gate to every touched watch, screen, wake, and media surface.
- **Where:** All files in F1-F8 and their tests.
- **How:** Replace hardcoded English; add content descriptions; record shots; run the baseline recorded for this machine.
- **Why:** These screens currently mix raw English, 40dp targets, and hidden gestures.
- **Dependencies/Impacts:** F1-F8.
- **Validation:** Translation gate 54 locales/0 problems; no new failing class; device QA on the `.test` app.
- **Files:**
  - Test: `app/src/test/java/com/past9/phoneaos/`

- [ ] **Step 1:** Grep touched files for user-visible literals and add resources.
- [ ] **Step 2:** Run the translation gate and full suite.
- [ ] **Step 3:** Inspect light/dark shots and device QA.
- [ ] **Step 4:** Commit the final workstream changes.

### Validation gate

- [ ] Watch pairing and camera have no dead ends.
- [ ] Screen and macro rules are typed, validated, and staged.
- [ ] Recording caps and failures are visible and recoverable.
- [ ] Local wakeups are bounded and exact.
- [ ] No new permission, scheduler, or dependency was added.

# Appendix G - Memory, Profiles, People, and Places

> Normative annex. Execute only after the main body gates and the listed predecessor tasks are satisfied.

**Goal:** Make personal data manageable, portable where appropriate, private by default, accessible, and recoverable without silently losing user work or hiding the scope and limits of an operation.

**Architecture:** Add bounded read models and typed mutation results beneath the existing Compose screens, keeping Room schema 5 unchanged. Local reversible changes use transactional snapshots and the existing 10-second `AppNotice` undo contract; linked memory writes go through result-completing `DataOps` methods, while unsupported linked mutations are disabled. People contact data remains inside the existing AES-GCM sealed JSON, profile transfer is validated JSON over the system file picker, and Places gains an editor plus typed trigger/location state around the existing geofence engine.

**Tech Stack:** Kotlin 2.2.10, Jetpack Compose/Material 3, Room 2.7.0/KSP, Android `java.time`, Play Services Location 21.3.0 with `kotlinx-coroutines-play-services`, JUnit4, Robolectric 4.16.1, Roborazzi 1.75.0, and the repository's translation checker.

**Spec:** `docs/ui-ux-audit.md` — Part 2 items 22–25 at `:347-369`, related P2 findings at `:384-430`, accessibility at `:432-448`, i18n at `:450-457`, and systemic findings at `:459-469`.

### Global Constraints

- Keep `targetSdk = 28`; the downloaded-runtime route depends on it (`app/build.gradle.kts:18,47`). Do not raise it or change the expired-SDK lint workaround.
- Add no Android permission, exported component, repository, or dependency. Reuse existing `READ_CONTACTS`, location permissions, Play Services, SAF, `AppSheet`, `SheetField`, `AppTextField`, `ConfirmSheet`, and `AppNotice`; implicit contact/map intents must use `ACTION_DIAL`, `ACTION_SENDTO`, or `ACTION_VIEW`, never `CALL_PHONE`.
- No blocking disk, Binder, PackageManager, encrypted-preference, location, geocoder, or bitmap work in composition. Loads go through `ui/Loads.kt:28-30` or an explicit `withContext(Loads.io)`; CPU-only filtering/ranking uses `Dispatchers.Default`.
- Every interactive target is at least 48dp. Custom rows use `toggleable`/`selectable`, `Role`, a localized content description, and checked/selected semantics; nested decorative icons do not create duplicate click targets.
- Every list touched by this plan has stable keys and bounded reads. Memory pages are 200 rows; People renders 50 rows at a time; search and scan ceilings are explicit and disclosed when reached. No Paging3 dependency.
- Every user-visible string, plural, error, empty state, and accessibility description comes from `app/src/main/res/values/` and every existing `values-*` folder. Tool descriptions and model prompts remain English. Run `python scripts/check-translations.py --quiet` on Windows.
- Reversible deletion uses `AppNotice.say(text, action = undo, durationMs = 10_000)`. Irreversible or externally visible actions use `ConfirmSheet` with the exact target/count/effect. A newer notice supersedes an older undo, committing the older operation.
- Make no Room entity, column, index, version, or migration change. `AppDb` stays at version 5 (`data/Db.kt:427-454`). New People fields live in sealed JSON; profile portability lives in preferences-backed JSON. If another workstream lands schema 6 first, rebase serially and do not replace its migration chain.
- In linked mode, mirrored mutations use `DataOps` or an existing versioned RPC. Disable memory bulk delete and memory import while linked because no atomic remote contract exists. People and Places are phone-local stores (`MainActivity.kt:794,827,978-1003`) and must never write `linked.db`; label them as phone-local rather than pretending they synchronize.
- Preserve delivered Memory search/filter/new/edit/pin/backlinks/ask-agent/single delete/import/export, profile reconnect behavior, People encryption/reminders, Places reverse-geocoded addresses, and existing geofence rules. Correct stale audit statements rather than rebuilding these features.
- This plan owns Profiles/ProfileProjects and the Profile header stats, Projects section, About-memory rows, and goals section. It does not plan AssistantSheet, recordings, report, helper roster, helper rows/actions, or voice changes. Shared Foundations B4 lands first and owns the Profile helper state/swipe/Stop lines at `Profile.kt:69-77,105-123` (`this file, Appendix A:645-673`); R7's voice/assistant plan owns `HelperRoster.kt`, not this file. If `Profile.kt` is edited, rebase after B4 and apply only the disjoint hunks. Reuse B4's `DataOps.restoreMemory`, `ProfileStore.restore(profile, index)`, and place-restore conflict check instead of adding a second restore path.
- Planning does not run Gradle or modify source/config/tests/schemas. Implementation tasks below run the targeted tests, full suite, translation gate, and screenshot recording before claiming completion.

### Review Focus

- **New phone/email PII escapes its sealed boundary through a prompt, reminder, log, export, or `toString()`:** pinned by Task 7's `PeopleTest.contactDetailsAreSealedAndNeverLeaveThePhoneUnlessTheUserActs`.
- **Bulk memory deletion removes the wrong rows, reports the wrong count, or undo overwrites newer work:** pinned by Task 2's `MemoryMutationTest.bulkDeleteIsExactAndUndoRestoresOnlyMissingRows` and Task 3's `MemoryScreenTest.bulkDeleteShowsTheExactSelectedCount`.
- **A corrupt import writes anything, a well-formed oversized import escapes the 20k-entry/page ceiling or is not one bounded transaction, or corrupt People rows disappear silently:** pinned by Task 2's `MemoryTransferTest.importCapsEveryEntryAndReportsTruncationAtomically`, Task 4's `ProfileTransferTest.invalidOrOversizedImportWritesNothing`, and Task 7's `PeopleTest.corruptRowsAreReportedAndNeverSilentlyDeleted`.
- **A large list drops query/sort/selection/scroll state, composes whole buckets, or issues per-row reads:** pinned by Task 1's `MemoryReadTest.keysetPagesAndSearchLimitsStayStable`, Task 8's `PeopleDerivedTest.fiftyRowPagesPreserveQuerySortAndFavoriteState`, and Task 8's `PeopleScreenTest.fiveHundredPeopleComposeFiftyLazyRowsAtATime`.
- **A denied permission, disabled location service, missing map handler, or failed fence sync closes the editor or looks successful:** pinned by Task 9's `PlacesScreenTest.nullFixKeepsTheEditorOpenAndOffersRecovery` and `GeofencesTest.failedSyncIsReportedAndRetryableWithoutLosingThePlace`, with Task 10's trigger/delete resync tests covering the same contract after later mutations.

---

### Decisions to veto

- D1: Memory shows 200 rows per page and searches at most 20,000 scanned rows, disclosing the ceiling. Flip with “Use a different page/scan bound and update the count/load-more tests.”
- D2: Local memory deletion of 1–20 rows is reversible for 10 seconds; 21+ rows requires exact-count confirmation and has no undo. Flip with “Change the undo threshold to N and update local/linked deletion tests.”
- D3: In the app UI, a case-insensitive memory-title collision never auto-merges; the user must open the existing page or explicitly save a separate page (the agent's `memory_save` by-title update is preserved). Flip with “Auto-merge UI title collisions and define conflict precedence in `MemorySaveResult`.”
- D4: Phone/email are optional, bounded (64/254), masked until revealed, and never reach prompts, reminders, logs, or export by default; flip with “Include contacts in assistant surfaces after an explicit privacy review.”
- D5: Phone/email values are masked until revealed, and phone input accepts 3–20 digits with common punctuation inside the 64-character cap. Flip with “Show contacts by default or allow a different phone format, then update privacy and validation tests.”
- D7: People scans at most 5,000 sealed rows, renders 50 at a time, searches names only, defaults to name sort, and starts with favorites filter off. Flip with “Change the scan/page bound or search fields, then update performance and privacy tests.”
- D8: Profile transfer is capped at 1 MiB, 100 profiles, 50 accounts per profile, 80-character names/browser names, and excludes rules, tokens, secrets, and unknown accounts. Flip with “Change the named bounds or include additional fields after a privacy review and atomic-import tests.”
- D9: Profile duplicate/import name collisions become uniquely named copies with localized “copy”/“imported” suffixes; existing profiles are never overwritten. Flip with “Replace matching profiles by id and define an explicit conflict preview before import.”
- D10: Profile activity stats default to 30 days with 1/7/30/all-time choices; goals/routines are current, while steps/memories use their last update in the selected period. Flip with “Change the default/range choices or add a completion timestamp migration.”
- D15: Memory import/export reads the active `dataDb`; linked import is disabled and linked export reads the mirror. Flip with “Keep writing `g.db`, add a versioned remote per-page import, or change linked export ownership.”
- D16: New Places text bounds are name 80, address 300, trigger text 200, and cooldown 1–1,440 minutes; radius remains 100–500m with 150m default. Flip with “Change the named text/cooldown bounds and update editor/tool validation tests.”
- D17: “Open map” hands a `geo:` URI to an installed map app; coordinate fields and current location provide editing without an embedded map SDK. Flip with “Add a maintained embedded map SDK, API-key/privacy design, and dependency review.”
- D18: Simulating a place trigger always confirms; a confirmation containing task/wake effects is destructive. Flip with “Allow reminder-only simulation without confirmation while retaining exact trigger/action disclosure.”
- D20: Corrupt People rows are retained and reported until the user explicitly confirms deletion of the exact unreadable count. Flip with “Add an automatic encrypted backup/export recovery path before changing retention.”
- D24: Profile edits are limited to stats/projects/About/goals and integrate serially with the helper/assistant workstream; flip with “Give this workstream ownership of Assistant/recordings/report/helper/voice sections.”

### 1. Context

The audit was written before several delivered changes. Current source and tests, not stale audit wording, are the baseline.

#### 1.1 Memory

- `MemoryScreen` already provides search, kind/unsorted filters, new-page creation, row navigation, pinned/rest grouping, and import/export (`ui/screens/Memory.kt:88-146`). `WikiPageScreen` already provides pin, edit, backlinks, wiki-link navigation, ask-agent, and single delete (`ui/screens/Memory.kt:233-284`). `MemoryTransferScreenTest:52-97` pins the delivered transfer card and light/dark behavior. Item 23's “no operations” statement is therefore stale.
- `MemoryRow.source` is persisted (`data/Db.kt:47-50`) but not drawn. Its comment says only `agent | user`, while imports actually write `import` (`data/MemoryTransfer.kt:191`); update the comment and show localized You/Agent/Imported/Unknown labels.
- `MemoryDao.byTitle` is not unused: `MemorySaveTool` and `MemoryGetTool` use it (`tools/MemoryTools.kt:85,103`), and import collision handling uses it (`data/MemoryTransfer.kt:193-197`). The real gap is that UI inserts do not check it and the schema has no uniqueness constraint (`data/Db.kt:38-51,315-318`), so duplicate titles already may exist.
- There is no multi-select or bulk delete. Delete currently calls `DataOps.deleteMemory` and immediately pops the page (`MainActivity.kt:1036,1059`); `PageEditor` invokes it without confirmation or undo (`ui/screens/Memory.kt:271-284`).
- Search ranks on `Dispatchers.Default` but silently truncates to 200 (`ui/screens/Memory.kt:100-107`). `MemoryDao.all()` reads the whole table (`data/Db.kt:311`), and `MainActivity` collects it process-wide (`MainActivity.kt:287`). The earlier performance plan explicitly deferred memory windowing because ranking, wikilinks, and backlinks need cross-row semantics (`docs/screen-performance.md:53-58`); this plan resolves that deferral with a bounded query store.
- Local `DataOps.saveMemory/deleteMemory` launch writes without completion or error callbacks (`remote/DataOps.kt:36-49`). `RemoteSession.upsert/remove` also swallow failures into a notice (`remote/RemoteSession.kt:728-735`). A screen cannot currently distinguish success from failure.
- Existing import bounds are 8MiB per file, 64MiB total, 20k entries, 30k body characters, and 8 pins (`data/MemoryTransfer.kt:27-36`). `MemoryTransferTest:81-86` pins the pin ceiling. Two gaps need closing without weakening the bounds: directory entries do not advance the ZIP loop counter (`MemoryTransfer.kt:50-57`), and one JSON array can expand beyond 20k pages (`MemoryTransfer.kt:88-100`). Body/title truncation is currently silent (`MemoryTransfer.kt:182`).

#### 1.2 Profiles and ProfileProjects

- Profiles are name/accounts/browser/color records in plain preferences, explicitly containing no secrets (`data/Profiles.kt:20-24,57-73`). `ProfileStore` has create/update/delete/member/reconnect operations (`data/Profiles.kt:75-127`) but no duplicate/import/export.
- Profile delete and account disconnect execute on one tap (`ui/screens/Profiles.kt:177,272`). A new `ProfileSheet` has no explicit Cancel because `secondary` is null (`ui/screens/Profiles.kt:170-178`); inline profile creation likewise has only a check button (`ui/screens/Profiles.kt:257-265`).
- The account list has no search (`ui/screens/Profiles.kt:190-206`). Browser/profile chips are forced to 40dp (`ui/screens/Profiles.kt:213-216,248-255`).
- The audit's swatch claim is partly stale: the selected check icon already has a content description (`ui/screens/Profiles.kt:143`), but the 44dp swatch itself has no `selectable` role/state and unselected swatches have no accessible name (`ui/screens/Profiles.kt:134-145`). Fix the control, not just the icon.
- `rememberProfileProjects` catches nothing; a failed `api.list()` leaves `loaded = false` and the section saying Reading forever (`ui/screens/ProfileProjects.kt:45-55`). `openNewChat` puts a raw exception message into a text line (`ui/screens/ProfileProjects.kt:59-64`).
- `PROFILE_GOALS_MAX = 3` and `profileGoals(...)` exist (`ui/screens/Profile.kt:52-57`) and are tested (`ProjectsApiTest:125-132`), but `ProfileScreen` bypasses them and renders every open goal (`ui/screens/Profile.kt:66-67,143-147`). Do not call the helper unused; wire it into the screen and update `ProjectsShotsTest:98-99`, which currently asserts the old all-goals behavior.
- Profile stats are passive all-time counts (`ui/screens/Profile.kt:94-96`), and About-memory rows have no click action (`ui/screens/Profile.kt:125-140`).
- Linked Profiles are already read-only and sourced from the computer (`ui/screens/Connections.kt:184-185`; `ComputerProfilesTest:20-30`). Keep duplicate/import/export/delete unavailable there.

#### 1.3 People and Person

- `Person` currently has name, note, dates, gifts, and timestamps but no phone/email/favorite (`people/People.kt:47-57`). Serialization reads/writes only name/note/dates/gifts (`people/People.kt:172-191`). “Call” opens a logging sheet rather than dialing (`ui/screens/Person.kt:82-85,119`).
- The actual repository class is `PeopleRepository` in `people/People.kt:80`, not a separate `PeopleRepository.kt`. Its `add` comment claims duplicate refusal, but `add` inserts directly (`people/People.kt:108-114`). Duplicate checking happens only in `PersonAddTool` (`tools/PersonTools.kt:41-47`), not at the repository boundary.
- People rows and logs are AES-256-GCM sealed with a non-exportable Android Keystore key (`people/PersonCipher.kt:15-60`). `PeopleTest:86-98` proves names/notes/log text are not plaintext. Names, dates, and gifts already reach tools/reminders (`tools/PersonTools.kt:79-98`; `people/PersonReminders.kt:121-154`); new phone/email must not join those paths.
- `people()` and `logs()` silently omit rows that fail to open (`people/People.kt:86-105`). No UI reports data loss.
- Import reads names only, asks permission on demand, and adds at most 500 (`people/ContactsImport.kt:9-40`). Denial currently produces only an English notice (`MainActivity.kt:981-989`) with no Settings route.
- The outer `LazyColumn` composes each entire quiet/rest bucket inside one item (`ui/screens/People.kt:84-93`). There is no search, sort, or favorite filter. `PeopleDerivedTest:16-35` pins the delivered quiet/rest derivation and must remain valid beneath the new view model.

#### 1.4 Places

- `PlaceRow` already persists latitude, longitude, radius, kind, address, and creation time (`data/Db.kt:237-248`). Add reverse-geocodes off-main (`places/PlaceAddress.kt:9-17`) and MainActivity stores the address (`MainActivity.kt:805-819`); the card displays it (`ui/screens/Places.kt:120-123`). The audit's “address always comes from GPS and cannot be edited” is stale as a persistence claim; editing remains absent.
- Add is disabled when Play Services/background location is unavailable and the body explains those two cases (`ui/screens/Places.kt:71-95`). The 50-place cap is enforced silently (`ui/screens/Places.kt:75`; `places/Plan.kt:17`). A null location fix closes the editor because the save callback clears `adding` unconditionally (`ui/screens/Places.kt:107-109`), while MainActivity simply does nothing when `fix == null` (`MainActivity.kt:805-823`).
- The editor exposes only name and radius (`ui/screens/Places.kt:157-183`). Existing places have no edit/map/coordinate/address/kind/trigger UI. Only task triggers have a switch (`ui/screens/Places.kt:128-147`), delete is immediate (`ui/screens/Places.kt:124-126`), and simulation is enter-only (`ui/screens/Places.kt:150-152`).
- Exit simulation is supported by the engine: `Geofences.handle` filters triggers by event (`places/Geofences.kt:112-140`), and `GeofencesTest:53-60` pins exit behavior. Radius 100–500m/default 150m, 50 places, 100 triggers, and 30-minute cooldown are current code, not merely backlog wishes (`places/Plan.kt:12-20`; `docs/places.md:14-23`).
- `Geofences.sync` does not await Play Services tasks and returns the same `0` for “cannot enable” and “registration failed” (`places/Geofences.kt:73-105`). The screen cannot report a failed fence update even though the database save succeeded.

#### 1.5 Shared baseline

- Off-main loading is delivered through `Loads.io`/`rememberLoaded` (`ui/Loads.kt:14-30`) and guarded by `MainThreadReadsTest:39-134`.
- `ConfirmSheet` (`ui/Sheets.kt:168-181`) and the one-slot, timed `AppNotice` undo surface (`ui/Sheets.kt:218-255`) already exist. `EmptyState` still has no action slot (`ui/Components.kt:209-218`); this plan uses explicit adjacent buttons or a plan-scoped error/empty component rather than inventing a second dialog.
- Design-system gates already reject stock dialogs/text fields/Toasts and off-token corners/type (`DesignTokensTest:18-64`), and `SheetFieldTest:28-69` pins labels, error text, 48dp chips, and disabled-primary explanations.

### 2. Goal and Non-Goals

#### Goal

- Memory: exact-scope bulk delete with undo/confirmation, visible provenance, explicit duplicate-title collisions in the app UI, honest 200-of-N/load-more behavior, and completed local/linked writes with recoverable errors.
- Profiles: duplicate/import/export with bounded atomic validation, explicit Cancel, searchable accounts/profiles, accessible 48dp controls, reversible profile deletion, confirmed account disconnection, truthful time-ranged/actionable stats, and retry/detail for project failures.
- People: optional sealed phone/email/favorite, repository-enforced unique names, reported corrupt rows, lazy/searchable/sortable/favorite-filtered 50-row pages, real dial/email/SMS handoff, and permission-denial recovery.
- Places: add/edit name/radius/kind/address/coordinates, external map handoff, current-location and permission recovery, full trigger CRUD/toggles, enter+exit simulation, reversible deletion, cap explanations, and observable fence-sync failure.

#### Non-Goals

- No AssistantSheet, recording, report, helper roster, helper row/action, or voice work. Shared Foundations B4 owns `Profile.kt:69-77,105-123`; R7 owns `HelperRoster.kt`. This plan integrates serially after both.
- No embedded map SDK, map tile network fetch, location tracking, new permission, or `CALL_PHONE`.
- No automatic import of phone/email from device contacts; the delivered names-only import remains the privacy-preserving default.
- No Room schema change, destructive migration, new Paging3 dependency, new account-rule portability, or secret/token export.
- No redesign of the visual identity, global chat/composer, task/reminder engine, Wear, host, desktop server, or generated OpenUI.
- No implementation or Gradle execution during planning.

### 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| D1 | Memory uses 200-row keyset pages and a disclosed 20,000-scanned-row search ceiling. | default — vetoable | Unbounded table flow; smaller page; FTS/schema migration | Preserves Recall ranking and wikilink/backlinks while making reads and the old 200 cap explicit. |
| D2 | Local memory deletion of 1–20 rows gets 10-second undo; 21+ gets exact-count `ConfirmSheet` and no undo. Linked delete always confirms; linked bulk delete/import are disabled. | default — vetoable | Undo every size; confirm every delete; remote bulk RPC | Bounds in-memory snapshots and avoids claiming an atomic remote rollback that does not exist. |
| D3 | In the app UI, case-insensitive title collisions require an explicit open-existing/save-separate/cancel choice; the agent's delivered `memory_save` by-title update is preserved. Existing duplicates get a chooser. | default — vetoable | Silent insert; automatic merge; unique index/migration | Fixes ambiguity without deleting or merging existing user work. |
| D4 | Phone is optional and at most 64 characters; email is optional and at most 254; neither reaches prompts, reminders, logs, or export by default. | default — vetoable | Required contact fields; include contacts in `person_get`; export contacts | Matches the requested privacy boundary and preserves backward compatibility. |
| D5 | Contact values are masked until revealed; phone accepts 3–20 digits with common punctuation inside the 64-character cap; email uses structural validation. | default — vetoable | Always visible; arbitrary strings; strict E.164 only | Prevents shoulder-surfing and malformed implicit intents without excluding normal local formatting. |
| D6 | Device-contact import remains names-only and capped at 500. | evidence app/src/main/java/com/past9/phoneaos/people/ContactsImport.kt:9-40 | Import phone/email automatically | Existing behavior is the restrictive privacy default; no new consent/copy design is needed for this audit. |
| D7 | People scans at most 5,000 sealed rows, renders 50 at a time, searches names only, defaults to name sort, and starts favorites filter off. | default — vetoable | Unbounded decryption; search notes/contacts; SQL plaintext index | Keeps encrypted storage and bounded reads while making the loaded/search scope visible. |
| D8 | Profile transfer: JSON, 1MiB, 100 profiles, 50 accounts/profile, name/browser 80, unknown accounts omitted and counted, no rules/secrets/tokens. | default — vetoable | ZIP; unlimited import; export account rules; preserve unknown accounts | Preferences contain no secrets, but account labels are still personal data; the bounded explicit file is sufficient and avoids privilege portability. |
| D9 | Duplicate/import name collisions become uniquely named copies with localized suffixes, every imported row gets a fresh id, and no existing profile is overwritten. | default — vetoable | Replace by id; reject whole file on one name collision | Supports portability while preserving delivered profiles and reconnect semantics. |
| D10 | Profile stats default to 30 days; choices are 1/7/30/all time; goals/routines are current and steps/memories use `updatedAt`. | default — vetoable | All-time only; add `completedAt`; interpret every stat as ranged | Gives the requested status range without a Room migration and states the timestamp semantics honestly. |
| D11 | Use `profileGoals(...)`/`PROFILE_GOALS_MAX` to show three goals plus See all. | evidence app/src/main/java/com/past9/phoneaos/ui/screens/Profile.kt:52-57 | Keep every goal; remove helper | The helper and its test already define the intended product behavior; the screen simply bypasses it. |
| D12 | Profile project state is typed Loading/Loaded/Failed with retry and expandable sanitized detail; start-chat failures keep the sheet open. | judgment | Raw exception text; empty success; permanent Reading | Separates user-facing recovery from technical detail and preserves user input. |
| D13 | Existing `MemoryDao.byTitle` remains the collision authority; no unique title index is introduced. | evidence app/src/main/java/com/past9/phoneaos/data/Db.kt:315-318 | Unique index; title normalization table | Tools/import already depend on it, and existing duplicates must survive. |
| D14 | `DataOps` gains result-completing memory methods backed by local transactions or existing `data.upsert/data.remove`; remote mirror updates happen only after remote success. | evidence app/src/main/java/com/past9/phoneaos/remote/DataOps.kt:36-49 | Optimistic mirror write; new RPC; silent notice | Uses the established linked contract and makes failure observable to the screen. |
| D15 | Memory import/export reads the active `dataDb`; linked import is disabled, while linked export remains a read of the mirror. | default — vetoable | Keep writing `g.db`; remote per-page import; change linked export ownership | Prevents split-brain local/mirror imports and preserves safe backup of mirrored memory while making the linked product choice explicit. |
| D16 | Place name/address/trigger limits are 80/300/200 characters and cooldown is 1–1,440 minutes; radius stays 100–500m/default 150m. | default — vetoable | Unlimited text; reuse tool cooldown silently; change radius | Gives the editor bounded validation aligned with existing geofence rules. |
| D17 | Map support is an external `geo:` `ACTION_VIEW` handoff plus editable coordinates/current location. | default — vetoable | Embedded map SDK; Web map tiles; no map action | No new dependency/key/network privacy surface; missing handlers get a recoverable message. |
| D18 | Simulation always confirms and discloses trigger count/actions; task/wake simulation is destructive. | default — vetoable | One-tap simulation; reminder-only no-confirm | Simulation can create tasks or agent work, so it must not look harmless. |
| D19 | People and Places remain explicitly phone-local while linked and never write `linked.db`. | evidence app/src/main/java/com/past9/phoneaos/MainActivity.kt:794,827,978-1003 | Disable all phone-local features while linked; mirror them remotely | These stores have no remote source of truth; the linked-mirror bypass rule applies to mirrored entities. |
| D20 | Corrupt People rows are retained and counted until exact-count confirmed deletion. | default — vetoable | Silent omission; automatic deletion; automatic raw-row export | Makes recovery visible without destroying unreadable user data. |
| D21 | A plan-scoped `MemoryQueryStore` walks parameterized filtered keyset pages, applies the existing Recall score formula with bounded top-K retention, and resolves page/backlink/title lookups. | judgment | Full-table client search; SQL candidate prefilter; FTS; one DAO method per filter | Keeps search semantics while avoiding unbounded reads, Unicode candidate misses, and N+1 lookups. |
| D22 | Profile transfer uses a versioned JSON envelope and validates the complete file before one preferences commit. | judgment | ZIP/manifest; incremental writes | Matches the existing preferences JSON model and gives atomic all-or-nothing import. |
| D23 | Location, import, transfer, and project errors use typed failures mapped to localized UI copy; raw exception text appears only in opt-in Details. | judgment | Raw exception in primary UI; silent empty state | Users get a next action; diagnostics remain available without exposing PII. |
| D24 | Profile edits are limited to stats/projects/About/goals and integrated serially with the helper/assistant workstream. | default — vetoable | Edit all of `Profile.kt`; parallel conflicting hunks | Prevents this plan from taking ownership of Assistant/recordings/report/helper/voice work. |

### 4. Architecture

```mermaid
flowchart TB
    subgraph Reads
      MQ[MemoryQueryStore\n200-row pages + bounded search]
      PR[ProfileStore + ProfileTransfer\nvalidated JSON]
      PP[ProfileProjects state\nLoading/Loaded/Failed]
      PE[PeopleRepository.load\nsealed rows + corrupt report]
      PL[PlaceStore + PlaceLocation\neditor drafts + recovery]
    end
    subgraph Writes
      MM[MemoryMutations\nlocal transactions / DataOps]
      PS[ProfileStore\natomic import + undo snapshots]
      PW[PeopleRepository\nsealed JSON + unique names]
      PG[PlaceStore\ntransactional place/trigger snapshots]
    end
    subgraph UI
      MEM[Memory / Wiki]
      PROF[Profiles / ProfileProjects / owned Profile sections]
      PEOPLE[People / Person]
      PLACES[Places / editors / trigger sheet]
    end
    MQ --> MEM
    MM --> MEM
    PR --> PROF
    PS --> PROF
    PP --> PROF
    PE --> PEOPLE
    PW --> PEOPLE
    PL --> PLACES
    PG --> PLACES
    MEM -->|local or DataOps| MM
    PROF -->|local prefs only| PS
    PEOPLE -->|phone-local sealed writes| PW
    PLACES -->|phone-local Room + geofence sync| PG
```

- **Read models, not composable queries.** `MainActivity` loads one immutable view state per route through `rememberLoaded`; screens render state and send typed intents/callbacks. Query/filter/selection state is hoisted with `rememberSaveable`.
- **Mutation results, not fire-and-forget.** Every save/delete/import/sync returns success, typed failure, or unsupported-linked. Editors/sheets stay open on failure and retain drafts.
- **Snapshots are narrow and in memory.** Local undo captures only affected rows, lives for 10 seconds, and restores only missing ids. Permanent actions never advertise undo.
- **Privacy stays at the repository boundary.** `Person` may carry contact fields for the UI, but tools, reminders, logs, and transfer code consume explicit projections that omit them.
- **Geofences remain the engine.** `PlaceStore` changes rows and asks `Geofences` for a typed sync result; it does not register a second fence mechanism.

### 5. Contracts

#### 5.1 Memory read contracts

`MemoryRow`, `MemoryTransfer`, `Recall`, and existing export format remain compatible. Add to `data/Db.kt`/`data/MemoryQuery.kt`:

```kotlin
data class MemoryFilter(val kind: String? = null, val unsortedOnly: Boolean = false, val query: String = "")
data class MemoryCursor(val pinned: Boolean, val updatedAt: Long, val id: Long)
data class MemoryPage(val rows: List<MemoryRow>, val total: Int, val next: MemoryCursor?)
data class MemorySearchPage(val rows: List<MemoryRow>, val matchCount: Int?, val scannedCount: Int, val totalCount: Int, val capped: Boolean, val hasMore: Boolean)

interface MemoryQueryStore {
    suspend fun page(filter: MemoryFilter, after: MemoryCursor?, limit: Int = 200): MemoryPage
    suspend fun search(filter: MemoryFilter, offset: Int = 0, limit: Int = 200): MemorySearchPage
    suspend fun preview(limit: Int = 6): MemoryPage
    suspend fun countUpdatedSince(from: Long): Int
    suspend fun titlesFor(page: MemoryRow): Set<String>
    suspend fun backlinks(page: MemoryRow, afterId: Long, limit: Int = 50): MemoryPage
    suspend fun titleMatches(title: String, limit: Int = 20): List<MemoryRow>
}
```

- `page` orders `pinned DESC, updatedAt DESC, id DESC`; the cursor includes all three keys. `total` is the exact filtered count.
- `search` walks filtered keyset pages of 200, scores each row with the existing Recall formula on `Dispatchers.Default`, counts every score >=1, and retains only the best `offset + limit` rows in a bounded min-heap. It scans at most 20,000 rows. `matchCount` is exact when `capped == false`; when capped it is null and UI says the search covered 20,000 of `totalCount` pages rather than inventing an exact result count. `hasMore` refers only to ranked rows inside that disclosed scope. Stop-word-only queries retain current `Recall.rank` behavior by taking the first rows in page order.
- `preview` returns the current pinned-first six rows plus exact total for Profile. `countUpdatedSince(from)` returns the exact memory count for the selected Profile stats range (`from = 0` means all time). `titlesFor` resolves only wiki targets present in the current page; `backlinks` uses exact `[[title]]`/`[[title|...]]` SQL candidates and `linksIn` verification, ordered by id with a 50-row cursor.
- `MainActivity` no longer collects `MemoryDao.all()` for the Memory route. It collects a count for navigation/profile totals and loads page/search state per route.

#### 5.2 Memory mutation contracts

```kotlin
sealed interface MemorySaveResult {
    data class Saved(val row: MemoryRow) : MemorySaveResult
    data class Collision(val matches: List<MemoryRow>) : MemorySaveResult
    data class Failed(val reason: MemoryFailure) : MemorySaveResult
}
sealed interface MemoryDeleteResult {
    data class Deleted(val rows: List<MemoryRow>, val undo: () -> Unit) : MemoryDeleteResult
    data class Permanent(val count: Int) : MemoryDeleteResult
    data class StaleSelection(val expected: Int, val actual: Int) : MemoryDeleteResult
    data class UnsupportedLinked(val reason: String) : MemoryDeleteResult
    data class Failed(val reason: MemoryFailure) : MemoryDeleteResult
}
enum class MemoryFailure { LOCAL_WRITE, REMOTE_WRITE, NO_REMOTE_ID, CONFLICT }
```

- `MemoryMutations` exposes `save(row, allowDuplicate, db)`, `delete(ids, expectedCount, db)`, and `restore(rows, db)`. Local operations use `AppDb.withTransaction`; delete requires `rows.size == expectedCount` before deleting anything. Single-row undo keeps Shared Foundations B4's `DataOps.restoreMemory(row)`; `restore(rows, db)` is the bulk-only path and shares its id-conflict rule.
- `DataOps.saveMemory(row, allowDuplicate): MemorySaveResult` and `deleteMemory(id): MemoryDeleteResult` become suspend/result-completing. Remote save calls `data.upsert`, validates the returned row, preserves `source`, and updates `linked.db` only after success. Remote delete requires `RemoteIds.remote(id)` before `data.remove`.
- `MemoryActions.onSave` receives `(MemoryRow, allowDuplicate, callback)`; `onDelete` receives `(List<MemoryRow>, callback)`. The callback runs exactly once for every terminal success/failure while the screen's coroutine scope is active. `CancellationException` is rethrown, and the route clears busy state in `finally`; it is not reported as a write failure.
- `MemoryTransfer.Result` gains `truncatedTitles: Int = 0`, `truncatedBodies: Int = 0`, and `limitDropped: Int = 0`; `Summary`/`TransferNote` disclose all three. ZIP entry count includes directories; parsed pages across all files and direct JSON are capped at 20,000. Add `importFrom(name, input, db: AppDb)` that parses fully before one `db.withTransaction { write(...) }`; keep the existing DAO overload for focused parser tests, and make production import use the transactional overload.

#### 5.3 Profile contracts

```kotlin
data class ProfileTransferFile(val format: String = "agent-profiles", val version: Int = 1, val profiles: List<AgentProfile>)
data class ProfileTransferResult(val added: Int, val copied: Int, val skipped: Int, val unknownAccounts: Int)
sealed interface ProfileTransferError { Malformed, TooLarge, TooManyProfiles, InvalidField, CapReached }
sealed interface ProfileImportOutcome { Imported(result: ProfileTransferResult); Rejected(error: ProfileTransferError) }

interface ProfileTransfer {
    fun export(profiles: List<AgentProfile>, knownAccounts: List<AccountRef>, out: OutputStream)
    fun read(name: String, input: InputStream): ProfileTransferFile
}
```

- `ProfileStore.duplicate(id, copySuffix: String): AgentProfile?`, B4's `restore(profile: AgentProfile, index: Int): Boolean`, and `importProfiles(file, knownAccounts: List<AccountRef>, importedSuffix: String): ProfileImportOutcome` are synchronized. UI passes localized suffix strings. Import validates the complete envelope, mints a fresh `p`-prefixed id for every imported profile so an exported id can never overwrite or alias a local profile, computes the final list, then uses one preferences `commit()` before publishing `StateFlow`. `duplicate` returns null at the 100-profile cap; the UI disables create/duplicate with a localized reason, and import rejects an over-cap file.
- Export excludes `AgentProfile.GENERAL`, account rules, API keys, OAuth tokens, and account ids absent from `knownAccounts`. Export copy explains that profile names, browser names, and connected-account labels are personal data.
- `AccountProfileActions` gains `onDuplicate`, `onExport(uri, callback)`, and `onImport(uri, callback)`; `onDelete` receives the full profile snapshot. In `readOnly` mode these controls are absent/disabled with “Managed on your computer.”
- `ProfileProjects(api, rows, loaded, loading, error, reload)` carries `ProfileProjectError(kind, detail)`. `openNewChat` returns `ProjectOpenResult.Opened(ref)` or `Failed(kind, detail)`; `TimeoutCancellationException`, `RpcException`, null API, and empty response map to distinct localized messages.

#### 5.4 People contracts

`PersonRow`, `PersonLogRow`, `PeopleDao` table shape, and `PersonCipher` remain unchanged. Extend:

```kotlin
data class Person(
    val id: Long, val name: String, val note: String = "",
    val dates: List<ImportantDate> = emptyList(), val gifts: List<GiftIdea> = emptyList(),
    val lastLogAt: Long? = null, val createdAt: Long = 0, val updatedAt: Long = 0,
    val phone: String? = null, val email: String? = null, val favorite: Boolean = false,
) {
    override fun toString(): String // redacts phone/email
}
data class PeopleReadResult(val people: List<Person>, val corruptIds: List<Long>, val totalCount: Int, val scanCapped: Boolean)
sealed interface PersonLookup { Found(Person); Missing; Corrupt(id: Long) }
sealed interface ContactValidation { Valid(phone: String?, email: String?); InvalidPhone; InvalidEmail }
sealed interface PersonWriteResult { Added(person: Person); Duplicate(existing: Person); Invalid }
sealed interface ContactsImportResult { Added(count: Int); Denied; Failed }
```

- Phone validation trims blank to null, permits only a leading `+` followed by digits/spaces/`()`/`-`/`.`, requires 3–20 digits, and caps the string at 64 characters. Email validation trims blank to null, caps at 254 with local part at most 64, requires exactly one `@`, no whitespace/control characters, and a dotted domain whose labels are 1–63 characters.
- `open` uses `optString(...).takeIf { it.isNotBlank() }` and `optBoolean("favorite", false)`, so old sealed rows load unchanged. `body` writes phone/email only when present and always writes favorite.
- `add`/`rename` enforce exact case-insensitive trimmed-name uniqueness under a repository mutex. Direct repository duplicate calls throw `DuplicatePersonException(existing: Person)`; `PersonAddTool` catches it and keeps its delivered "Already there as #id name" sentence, the UI keeps the add sheet open with Open existing/Edit name, and device import already wraps `add` in `runCatching`.
- `load(limit = 5_000)` uses a bounded DAO read and returns corrupt ids instead of dropping them. `personLookup(id)` distinguishes missing from corrupt. `deleteCorrupt(ids)` deletes only after UI confirmation.
- `PeopleDao.page(afterId, limit)`, `count()`, `logsPage(personId, afterAt, afterId, limit)`, and `logCount(personId)` provide 50-row keyset reads.
- `PeopleActions` gains `onAdd(name, note, result: (PersonWriteResult) -> Unit)`, `onFavorite`, `onLoadMore`, `onOpenSettings`, and typed import-denial state fed by `ContactsImportResult`; `PersonActions` gains `onSaveContact`, `onDial`, `onSendMessage`, `onEmail`, and `onLoadMoreLogs`; existing logging/date/gift/delete actions remain.

#### 5.5 Places contracts

`PlaceRow` and `GeofenceTriggerRow` remain unchanged. Add:

```kotlin
data class PlaceDraft(val id: Long?, val name: String, val lat: Double, val lng: Double,
    val radiusM: Int = 150, val kind: String = "custom", val address: String = "")
data class TriggerDraft(val id: Long?, val placeId: Long, val event: String, val action: String,
    val text: String, val enabled: Boolean = true, val cooldownMin: Int = 30)
data class PlaceEnvironment(val loading: Boolean, val playServices: Boolean, val fineLocation: Boolean,
    val backgroundLocation: Boolean, val locationEnabled: Boolean)
sealed interface PlaceLocationResult { Located(fix, address); PermissionDenied; LocationOff; Timeout; Failed }
sealed interface PlaceSaveResult { Saved(row, fenceSync); Invalid(code); CapReached(limit); Failed }
sealed interface FenceSyncResult { Registered(count); Unavailable(reason); Failed }
```

- `PlaceStore.save/delete/restore/saveTrigger/deleteTrigger/toggleTrigger` wraps Room writes in transactions, enforces 50/100 caps at write time (counting only rows other than the one being edited, so the 50th place or 100th trigger stays editable), then calls `Geofences.syncNowResult`. `restore` follows B4's rule: the place id and every trigger id must be absent or unchanged before reinserting.
- `PlaceEditor(initial: PlaceRow?, draft state, locationState, onLocate, onOpenSettings, onOpenMap, onLookupAddress, onSave, onDismiss)` is used for both add and edit. Cancel is always explicit. A null fix never dismisses it.
- `PlaceMap` builds `geo:lat,lng?q=lat,lng(label)` with encoded label and reports `ActivityNotFoundException`; there is no embedded map or coordinate-return contract.
- `Geofences.syncNowResult` awaits `removeGeofences` and `addGeofences` tasks using the already-present coroutine Play Services dependency. Keep the existing `syncNow(): Int` wrapper for tool compatibility.

### 6. Data Flow

1. **Memory list/search.** Route-held query/kind/unsorted state → `MemoryQueryStore.page/search` off-main → immutable page state → LazyColumn with pinned/rest grouping and stable ids. Load more advances the cursor or re-ranks with a larger display limit. Selection is pruned to the current loaded scope whenever filters change.
2. **Memory save.** Editor draft → `DataOps.saveMemory` → local transaction or remote `data.upsert` → result callback. Collision keeps the editor open with Open existing/Save separate/Cancel. Failure keeps the draft and offers Retry.
3. **Memory delete.** Explicit selected ids + exact expected count → local transaction or linked single-delete confirmation → snapshot only for local reversible sizes → `AppNotice` undo. Undo reinserts only missing ids and reports conflicts.
4. **Profile transfer.** SAF picker → bounded stream read → full validation → collision/cap computation → one preferences commit → result card with added/copied/skipped/unknown counts. Export writes a user-named JSON file from a stable profile snapshot.
5. **Profile projects.** Remote session → `ProjectsApi.list/startChat` → Loading/Loaded/Failed state. Failure preserves prior rows, shows Retry/Details, and never leaves the section in Reading. A failed new-chat attempt keeps `NewChatChoice` open.
6. **People list.** Bounded sealed-row read → off-main decrypt → valid people + corrupt-id report → name query/sort/favorite derivation on `Dispatchers.Default` → 50-row LazyColumn pages. Favorite/contact writes reseal the same row; no plaintext index is created.
7. **Person contact.** Optional fields → validation → `PeopleRepository.edit` → AES-GCM seal. Dial/SMS/email buttons launch implicit intents only on explicit tap. Logging remains a separate action and never records the contact address.
8. **Places add/edit.** Editor opens → environment/location load → current fix or manual coordinates → optional reverse geocode → validation/cap check → Room transaction → typed fence-sync result. Database success plus fence failure shows “Saved, reminders not updated” with Retry, not a false success.
9. **Place triggers/delete/simulation.** Trigger editor → transactional row change → fence resync. Delete snapshots place+triggers for 10-second undo. Simulation confirms exact enabled trigger/action count and calls existing `Geofences.handle(placeId, event)`.

### 7. Integrations and Dependencies

| Integration | Hook | Failure behavior |
|---|---|---|
| Room 2.7.0 | New DAO queries and `AppDb.withTransaction` around local mutations | Stale count aborts before write; exception becomes typed failure; schema unchanged (`data/Db.kt:427-454`). |
| Linked data RPC | `DataOps` → `RemoteSession.call("data.upsert"/"data.remove")`; existing `RemoteIds` | Missing remote id, timeout, RPC error, or malformed response is reported; mirror is not optimistically changed. |
| Memory import/export | Existing `MemoryTransfer` ZIP/JSON/Markdown format (`data/MemoryTransfer.kt:18-36`) | Bounds remain 8MiB/64MiB/20k/30k/8; truncation/corruption is counted; no partial transaction on parse failure. |
| SAF | Existing `CreateDocument`/`OpenDocument` patterns (`ui/screens/Memory.kt:112-115`) | Null uri cancels; read/write exceptions produce a retryable result card and retain import choices. |
| Profile preferences | `ProfileStore` SharedPreferences (`data/Profiles.kt:57-73`) | Import validates first and commits once; failure leaves existing `StateFlow` and stored JSON unchanged. |
| Computer projects | `ProjectsApi` (`remote/ProjectsApi.kt:28-67`) and RemoteSession events (`ProfileProjects.kt:52-54`) | Typed retry/detail; prior rows remain visible on refresh failure. |
| Android Keystore AES-GCM | Existing `PersonCipher` (`people/PersonCipher.kt:35-60`) | Corrupt/unopenable rows are reported by id, never logged or silently removed. |
| Contacts provider | Existing names-only `ContactsImport` (`people/ContactsImport.kt:18-40`) | Denial offers app Settings; provider failure is distinct from “nobody new”; 500 cap stays visible. |
| Implicit contact/map intents | New thin `ContactIntents`/`PlaceMap` launchers | Missing handler returns false and localized recovery; no direct call or embedded map. |
| Play Services geofences | Existing `Geofences` and `PlaceDao` (`places/Geofences.kt:73-140`; `data/Db.kt:410-425`) | Awaited task failure becomes `FenceSyncResult.Failed`; database rows remain and Retry re-syncs. |
| Localization | `scripts/check-translations.py:2-15` | Missing keys, placeholders, escaping, plural categories, or untranslated English block completion. |

No external documentation change is required to implement these repository-local APIs. Room transaction/keyset and Compose `selectable`/48dp patterns follow the currently installed library APIs; no version upgrade is planned.

### 8. Business Rules

- **M1 — Memory page:** initial page 200; load more adds 200; exact filtered total is shown. Search scores rows with the existing Recall formula, shows exact “200 of N matches” only when all filtered rows were scanned, and otherwise discloses the 20,000-scanned-row ceiling.
- **M2 — Memory selection:** selection contains only loaded ids in the current filter. Changing query/kind/unsorted clears selection. Delete button and confirmation use `selection.size`, then the transaction verifies the same count.
- **M3 — Memory undo:** local 1–20 row deletion snapshots full rows in memory for 10 seconds. Undo inserts only missing ids; existing/newer ids are not overwritten. 21+ and all linked deletes are permanent and confirmed.
- **M4 — Memory titles:** compare trimmed titles case-insensitively. Same-id edit is allowed. Different-id collision requires explicit user choice; existing duplicate links offer a chooser capped at 20 with a count.
- **M5 — Memory provenance:** display You/Agent/Imported/Unknown. Unknown source values are not guessed.
- **M6 — Memory import:** 8MiB/file, 64MiB total, 20k ZIP entries including directories, 20k parsed pages, 30k body characters, 8 pins. Pending memory-pack files use the same 8MiB cap. Excess entries/pages and truncated bodies/titles are reported. Parse/validation failure writes nothing; production file/pack writes use one Room transaction.
- **P1 — Profile duplicate:** new id; same accounts/browser/color; unique name using the UI-supplied localized copy suffix; 100-profile cap; no rules copied; `General` cannot be duplicated.
- **P2 — Profile import:** 1MiB and field/count caps; whole-file validation; no overwrite (every imported profile gets a fresh id, and a colliding name gets the imported suffix); accounts absent from the current live `knownAccounts` list are omitted and counted; `General` excluded; one commit; import is all-or-nothing.
- **P3 — Profile export:** user-named JSON contains profile name, account id/slug/label, browser, and color only. No rules, tokens, keys, helper configuration, or unknown account references.
- **P4 — Profile destructive actions:** delete is reversible for 10 seconds if the id is still absent; disconnect is externally irreversible and confirms account identity plus removal from profiles/rules.
- **P5 — Profile controls:** new sheet and inline creation have Cancel; account/profile searches retain hidden selections; swatches are 48dp radio-style controls; chips use `heightIn(min = 48.dp)`.
- **P6 — Profile stats:** default 30 days; 1/7/30/all choices. Open goals and enabled routines are current; done agent steps and memories use `updatedAt >= from`. Explain this distinction in the UI.
- **P7 — Profile goals:** show `profileGoals(...)` (maximum three, blocked first) and See all when more exist. About shows six memories with “6 of N” and opens the selected page.
- **P8 — Project errors:** Loading is distinct from empty; failure retains rows/draft and offers Retry/Details. Raw detail is opt-in and never the primary message.
- **E1 — People contact:** optional trimmed phone≤64/email≤254; blank clears; invalid input never writes. Phone allows only leading `+` plus digits/spaces/`()`/`-`/`.` and requires 3–20 digits. Email requires one `@`, no whitespace/control characters, local≤64, and a dotted domain with 1–63-character labels. Phone/email are encrypted, masked by default, and absent from prompts/notifications/logs/export/`toString()`.
- **E2 — People uniqueness:** exact trimmed case-insensitive name uniqueness is enforced for add and rename, excluding the same person. Existing duplicates are preserved and disambiguated in UI.
- **E3 — People recovery:** unreadable sealed rows remain stored and are counted by id. Delete requires exact-count confirmation. Missing and corrupt are different route states.
- **E4 — People list:** scan at most 5,000 rows, disclose capping, render 50/page, search names only, sort Name/Recently contacted/Quietest, favorites filter off by default. Quiet/rest section semantics remain.
- **E5 — Contact actions:** Call uses `ACTION_DIAL`, SMS uses `ACTION_SENDTO` with `smsto:`, email uses `ACTION_SENDTO` with `mailto:`. No `CALL_PHONE`; no automatic call/message log.
- **E6 — Contact import:** names only, at most 500, permission requested on tap; denial offers Settings and manual add remains available.
- **L1 — Place bounds:** name≤80, address≤300, trigger text≤200, latitude −90..90, longitude −180..180, radius 100–500m/default 150, kind home/work/custom, cooldown 1–1,440/default 30. `GeofencePlan` owns the text and cooldown checks, so the editor and `geofence_add` enforce the same limits.
- **L2 — Place caps:** at most 50 places and 100 triggers. UI explains both caps and write-time validation repeats them.
- **L3 — Place recovery:** null fix, denied permission, disabled location, missing Play Services, missing map handler, or failed sync never closes the editor or reports unqualified success.
- **L4 — Place address:** existing/geocoded address is preserved on edit. Manual address edits are not silently overwritten; lookup is explicit. Geocoder failure leaves the draft intact with an explanation.
- **L5 — Place deletion:** place+triggers or one trigger can be undone for 10 seconds locally; fence sync runs after delete and restore. Bulk permanent deletion, if later added, must confirm.
- **L6 — Simulation:** enter/exit choice is available only when an enabled matching trigger exists. Confirmation names count and actions; engine cooldown/task-day idempotency remains authoritative.
- **L7 — Linked ownership:** memory mirror writes use DataOps; People/Places are labeled On this phone and never touch `linked.db`.

### 9. Error Handling

| Failure | Required behavior |
|---|---|
| Memory local save/delete throws | Callback returns `MemoryFailure.LOCAL_WRITE`; editor/selection stays; inline Retry; no success notice. |
| Linked save has no remote id / RPC fails | Typed `NO_REMOTE_ID`/`REMOTE_WRITE`; mirror unchanged; retry uses the same draft/id. |
| Memory selected row disappears before delete | `StaleSelection(expected, actual)`; transaction deletes nothing; refresh selection and show the new exact count. |
| Memory undo finds a newer row with the same id | Skip that row, restore the others, and report conflict count; never overwrite. |
| Memory import malformed/oversized | No Room write; localized error with file bound; user can pick another file. |
| Memory import exceeds a bound | A well-formed import writes the in-bound subset in one Room transaction and reports exact dropped/truncated counts; malformed input writes nothing. |
| Profile import malformed/oversized/over cap | No preferences write; preserve current profiles; show first actionable validation reason and field/count bound. |
| Profile import has collisions/unknown accounts | Copy with unique name; omit unknown accounts; result card gives copied/skipped/unknown counts. |
| Profile duplicate/delete/import write fails | Keep sheet/result state; no published `StateFlow` change; Retry. |
| Project list/start-chat timeout/RPC/empty response | Loading ends; prior rows/draft remain; Retry + opt-in Details; new-chat sheet stays open. |
| People row cannot decrypt | Include id in corrupt report; valid rows still load; Retry/Details/confirmed Delete unreadable; no ciphertext/error text in logs. |
| Duplicate person add/rename | No write; show existing person and Open existing/Edit name. |
| Contact validation fails | Inline field error; Save disabled with explanation; draft retained. |
| Contacts permission denied | Persistent People banner with Open settings/Not now; re-check on resume; manual add remains. |
| Contacts provider throws | “Couldn't read contacts,” distinct from zero new; no import count success. |
| Dial/SMS/email/map handler absent | Localized “No app can open this” message; editor/person remains; contact value is not copied to logs. |
| Place permission denied/location off/no fix | Editor remains; specific Retry/Allow location/Open location settings/Enter coordinates actions. |
| Geocoder unavailable/fails | Keep manual/current address; explain lookup failure; save remains available. |
| Place/trigger save fails | Typed failure; draft stays; no fence-sync success claim. |
| Database save succeeds but fence sync fails | Show “Saved, reminders not updated” with Retry sync; do not roll back valid user data. |
| Undo snapshot expires/process dies | No undo is offered; operation remains committed. Permanent paths never fake undo. |

`CancellationException` is rethrown by loaders and RPC wrappers; it is never converted into an empty success. User-facing primary errors are localized. Raw technical details are bounded to 1,000 characters, shown only after Details, and never include contact values, coordinates, memory bodies, tokens, or sealed blobs.

### 10. Security

- **Contact PII:** phone/email are optional fields inside `PersonCipher.seal` JSON. `Person.toString()` redacts them. `PersonTools`, `PersonReminders`, activity logging, notices, and any future export consume projections that omit them. Tests inspect sealed rows, tool output, notification extras, logs, and `toString()`.
- **Existing PII:** names/dates/gifts already appear in prompts/notifications; this plan does not expand that exposure. Contact import remains names-only.
- **Implicit intents:** only `ACTION_DIAL`, `ACTION_SENDTO`, and `ACTION_VIEW` are used. Phone/email/address are URI-encoded; no `CALL_PHONE`, no direct call, no exported component, and no intent logging.
- **Memory import:** retain compressed/uncompressed byte bounds, count directory entries, cap parsed pages, reject malformed ZIP/JSON without writing, and never extract ZIP paths to disk. Bound title/body truncation and disclose it.
- **Profile transfer:** preferences contain no secrets, but exports contain personal names/account labels and require an explicit SAF destination. No account rules or credentials are portable. Validate types/lengths/counts/colors/ids before one commit; do not execute imported data.
- **Linked memory:** remote id mapping is mandatory for update/delete. Mirror writes follow acknowledged RPC success only. Bulk/import remain disabled until an atomic versioned remote contract exists.
- **Location:** coordinates/address stay in local `places`; list tools remain coordinate/address-free (`places/PlaceTools.kt:44-52,87-98`; `docs/places.md:27-31`). External map handoff occurs only on explicit tap.
- **Undo:** snapshots are in memory only, scoped to affected ids, and expire after 10 seconds. Restore is conflict-safe and never writes a broad table snapshot.
- **Logging:** operation names/counts/typed reasons only. Never log memory title/body, profile account labels, person name/contact, coordinates/address, tokens, URI contents, or sealed blobs. Unexpected failures may use `Crashes.record` with a sanitized operation label (`agent/Crashes.kt:7-16`).
- **Validation:** all external JSON/string/numeric input is trimmed, type-checked, length/count bounded, and parameterized in SQL. No string concatenation of user values into SQL; only fixed SQL fragments plus bind arguments.

### 11. Performance

- **Memory reads:** no process-wide `MemoryDao.all()` for the Memory route. Keyset pages avoid OFFSET drift; count queries are separate and exact. Search walks at most 20,000 filtered rows, scores on `Dispatchers.Default`, and retains only top `offset + limit` rows; it never materializes the whole table. Backlinks/title lookups resolve only the current page's targets.
- **Memory writes:** one transaction for local bulk delete/restore; no per-row UI read. Undo snapshot size is bounded by the 20-row reversible threshold.
- **Profiles:** preferences lists are capped at 100 through create/duplicate/import validation; at 100 the create/duplicate control is disabled with a localized reason. Search/filter is computed once per state, not inside each row. Account/profile lookups are in-memory maps; no Composio call per keystroke.
- **Profile projects:** one `data.list` per load/event tick, existing five-project folded row, and no per-project chat query until the user opens/starts a chat (`ProfileProjects.kt:40-41,95-109`; `ProjectsApi.kt:48-66`).
- **People:** DAO reads at most 5,000 sealed rows once per load; decryption is off-main. Name query/sort/favorite derivation runs once on `Dispatchers.Default`; UI renders 50 `PersonLine` items with stable keys instead of whole buckets. Logs use 50-row keyset pages.
- **Places:** at most 50 place rows and 100 trigger rows. Group triggers by place once, not `filter` per card. The main list shows a bounded trigger summary; full trigger management uses its own keyed LazyColumn.
- **State preservation:** query, kind, unsorted, page limit/selection, profile search, stats range, People query/sort/favorites/visible count, and editor drafts use `rememberSaveable`; LazyListState preserves scroll across load-more and rotation.
- **No main-thread platform work:** contacts query, file transfer, geocoder, location request, Play Services tasks, and Room writes run off-main. `MainThreadReadsTest` gains these routes; StrictMode remains a device diagnostic, not the only gate.

### 12. Observability

- User-visible outcomes are the primary observability: memory save/delete/restore/import counts and failures, profile transfer counts, project retry/detail, People corrupt count/import result, place save plus fence-sync status, and simulation fired/skipped count.
- `AppNotice` announces exact reversible deletion counts and Undo. Confirmation sheets state exact permanent counts/effects. Cap banners state current/max values.
- Add sanitized operation labels to existing crash/error reporting only for unexpected exceptions: `memory.save`, `memory.bulkDelete`, `profile.import`, `people.load`, `place.save`, and `geofence.sync`. Counts and typed reason codes are allowed; personal values are not.
- Preserve existing geofence/task idempotency stamps (`places/Geofences.kt:120-131`) and add no telemetry that sends personal data off-device.
- Tests assert semantic announcements, exact counts, retry actions, and persistent state, not just visual text. Screenshots cover loading/empty/error/success and light/dark.

### 13. Migrations

- **Room:** none. No entity/column/index/version/schema JSON changes. `AppDb` remains version 5 (`data/Db.kt:427-454`). DAO methods and transactions are code-only.
- **People:** existing sealed JSON without `phone`, `email`, or `favorite` opens with null/null/false. New writes add those keys inside the same AES-GCM blob. No plaintext backfill and no key rotation.
- **Profiles:** existing preferences JSON remains readable. Transfer is a separate versioned file envelope; import never rewrites unrelated rules. Rollback is a forward fix; local profile delete undo uses an in-memory snapshot.
- **Memory:** existing rows/duplicate titles/source values remain untouched. Export format/version remains 1; new result counters are runtime-only. Undo restores exact missing rows; rollback does not require a schema downgrade.
- **Places:** existing `kind`, `address`, `lat`, and `lng` values populate the editor. No data conversion is needed. Fence registration remains rebuildable from current rows.
- **Concurrent work:** if the tasks/reminders workstream lands an additive schema 6 migration first, rebase this plan on that migration and keep this plan's DAO-only changes. Never delete or replace another workstream's migration or user changes.

### 14. Implementation Steps

#### Task 1 — Bounded Memory reads, search, titles, and backlinks

- **What:** Add the bounded Memory query/read layer and route state without changing mutation behavior yet.
- **Where:** Create `app/src/main/java/com/past9/phoneaos/data/MemoryQuery.kt`; modify `data/Db.kt` (`MemoryDao`), `MainActivity.kt` (memory count/preview and memory routes), and `ui/screens/Memory.kt`; create `app/src/test/java/com/past9/phoneaos/MemoryReadTest.kt`. Do not edit `Profile.kt` in this task; Task 6 owns its signature change.
- **How:** Implement parameterized filtered keyset SQL, exact count, capped row-by-row search using the existing Recall score formula with bounded top-K retention, current-page wiki-title resolution, cursor-paged exact backlinks, and a six-row Profile preview with total. Hoist query/kind/unsorted/display limit with `rememberSaveable`; expose 200-of-N or the explicit scan-cap message.
- **Why:** Fixes the silent 200 cap and unbounded table flow while preserving delivered ranking/wiki semantics.
- **Dependencies/Impacts:** Requires no earlier task. Produces `MemoryQueryStore`/`MemoryPage`/`MemorySearchPage` for Tasks 2–3. Changes Memory read signatures and the MainActivity/profile-preview fixtures; Task 6 changes `ProfileScreen`'s signature.
- **Validation:** `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MemoryReadTest" --tests "com.past9.phoneaos.MemoryTransferTest" --tests "com.past9.phoneaos.ProjectsApiTest"` passes; 201-row fixture returns 200 plus a stable next cursor; a second page has no duplicate; 201 search matches show 200-of-201; 20,001 filtered rows disclose the scan cap; Unicode/stop-word/tag/plural scores match `Recall.rank` on the same fixture.

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/data/MemoryQuery.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/data/Db.kt:309-319`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:229,287,1027-1060`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Memory.kt:88-146,233-316`
- Test: `app/src/test/java/com/past9/phoneaos/MemoryReadTest.kt` (create), `MemoryTransferTest.kt`, `ProjectsApiTest.kt`

**Interfaces:**
- Consumes: existing `MemoryDao`, `MemoryRow`, `Recall`, `linksIn`, `Loads.io`.
- Produces: `MemoryFilter`, `MemoryCursor`, `MemoryPage`, `MemorySearchPage`, `MemoryQueryStore` exactly as §5.1, including `preview(limit = 6)` and `countUpdatedSince(from)`.

- [ ] **Step 1: Write failing read-model tests.** Add fixtures for pinned/newest cursor ordering, kind/unsorted exact counts, 201 search matches, 20,001-row scan disclosure, duplicate-title matches, current-page wiki targets, and 51 backlinks. Assert top-K order/count equals `Recall.rank` for raw/stem/tag/plural/Unicode/stop-word queries and page two has no repeated id.
- [ ] **Step 2: Run the new tests and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MemoryReadTest"`; expect missing `MemoryQueryStore`/methods.
- [ ] **Step 3: Implement DAO queries and `MemoryQueryStore`.** Use bound SQL only; count directories/pages is handled in Task 2. Extract/reuse the exact Recall score formula with one fixed `now`, move scoring off-main, and retain only top `offset + limit` rows.
- [ ] **Step 4: Wire route read state.** Replace the Memory route's whole-table flow with page/search state and count; keep profile preview reads bounded. Preserve phone/two-pane behavior and stable keys.
- [ ] **Step 5: Verify read tests and existing regressions.** Run the Validation command; expect PASS, including existing import and profile-goal tests.
- [ ] **Step 6: Commit the increment.** Stage only Task 1 files and use `feat(memory): add bounded memory read model`; leave unrelated dirty work untouched.

#### Task 2 — Memory mutations, exact undo/confirmation semantics, and import bounds

- **What:** Make local and linked memory writes result-completing; add exact transactional bulk delete/restore; close import entry/body bounds without changing the export format.
- **Where:** Create `data/MemoryMutations.kt`; modify `data/Db.kt`, `data/MemoryTransfer.kt`, `data/MemoryPack.kt`, `remote/DataOps.kt`, `remote/RemoteRows.kt`, `MainActivity.kt`; create `MemoryMutationTest.kt` and `DataOpsMemoryTest.kt`; extend `MemoryTransferTest.kt` and `MemoryPackTest.kt`.
- **How:** Snapshot selected rows and verify exact count inside one local transaction. Restore only missing ids. Add `DataOps` suspend results using existing RPCs; preserve source and update mirror after acknowledgement. Count every ZIP entry, cap all parsed pages at 20k, and return truncation/drop counters. Route direct pack writes through the same bounded writer and cap pending pack files at 8MiB. Production file/pack import parses fully, then writes through the new `AppDb` transaction overload.
- **Why:** Prevents wrong-scope deletion, silent write failure, mirror split-brain, and import bound bypass.
- **Dependencies/Impacts:** Consumes Task 1 ids/read contracts. Produces mutation results for Task 3. `RemoteRows.memoryInput` must stop forcing every UI save to `source="user"` (`remote/RemoteRows.kt:316-319`).
- **Validation:** Targeted mutation/DataOps/import tests pass; stale selection deletes zero; undo restores 19 missing rows and skips one conflict; remote failure leaves mirror unchanged; oversized directory/JSON imports write no more than 20k pages and report exact drops; an 8MiB+ pending pack is renamed failed without a Room write.

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/data/MemoryMutations.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/data/Db.kt:309-319`
- Modify: `app/src/main/java/com/past9/phoneaos/data/MemoryTransfer.kt:24-68,177-239`
- Modify: `app/src/main/java/com/past9/phoneaos/data/MemoryPack.kt:20-33`
- Modify: `app/src/main/java/com/past9/phoneaos/remote/DataOps.kt:36-49`
- Modify: `app/src/main/java/com/past9/phoneaos/remote/RemoteRows.kt:316-319`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1032-1060`
- Test: `app/src/test/java/com/past9/phoneaos/MemoryMutationTest.kt` (create), `DataOpsMemoryTest.kt` (create), `MemoryTransferTest.kt`, `MemoryPackTest.kt`

**Interfaces:**
- Consumes: Task 1 `MemoryQueryStore`, `AppDb`, `RemoteSession`, `RemoteIds`.
- Produces: `MemoryMutations`, §5.2 result types, result-completing `DataOps.saveMemory/deleteMemory`, extended `MemoryTransfer.Result`.

- [ ] **Step 1: Write failing mutation/import tests.** Assert exact-count stale abort, 20-row undo, 21-row permanent policy at the caller, conflict-safe restore, local failure callback, remote id requirement, remote failure mirror preservation, source round-trip, 20,001 directory entries, 20,001 JSON pages, 201-character title, 30,001-character body, and eight-pin ceiling.
- [ ] **Step 2: Run tests and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MemoryMutationTest" --tests "com.past9.phoneaos.DataOpsMemoryTest" --tests "com.past9.phoneaos.MemoryTransferTest" --tests "com.past9.phoneaos.MemoryPackTest"`; expect missing result APIs/bounds.
- [ ] **Step 3: Implement local transactions and result-completing `DataOps`.** Rethrow cancellation; never update `linked.db` before RPC success; preserve source. Keep existing non-memory `DataOps` methods intact.
- [ ] **Step 4: Enforce import bounds and counters.** Count directories, cap total parsed pages, disclose title/body truncation and dropped pages, and keep malformed input all-or-nothing. `MemoryPack.importPending` opens each pending file through the same 8MiB capped stream before parsing and renames it only after the transactional result.
- [ ] **Step 5: Run targeted tests.** Expect PASS with exact counts from the Validation command.
- [ ] **Step 6: Commit the increment.** Use `fix(memory): make mutations exact and imports bounded`.

#### Task 3 — Memory selection, provenance, collision UX, paging, and errors

- **What:** Deliver the visible Memory remediation on top of Tasks 1–2.
- **Where:** Modify `ui/screens/Memory.kt`, `MainActivity.kt`, relevant `strings_screens.xml`/locale files; extend `MemoryTransferScreenTest.kt`, `ScreensTest.kt`, `AuditShotsTest.kt`, `SheetFieldTest.kt`; create `MemoryScreenTest.kt`.
- **How:** Add selection mode with 48dp checkbox rows, exact selected count, 1–20 local undo versus 21+ confirmation, linked single-delete confirmation/bulk disable, visible source labels, duplicate collision sheet, 200-of-N/load-more, and inline retryable save/delete/import errors. Use the existing transfer card and `AppNotice`/`ConfirmSheet`.
- **Why:** Converts data-layer correctness into an understandable, accessible user workflow.
- **Dependencies/Impacts:** Requires Tasks 1–2. Produces final Memory UI contracts. Preserve import/export screenshots and update only assertions made stale by visible counts/selection.
- **Validation:** Compose semantics/click/state-restoration tests and light/dark screenshots pass; TalkBack role/name/checked state and 48dp targets are asserted; linked mode never invokes bulk/import; duplicate collision performs no write before explicit choice.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Memory.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1027-1060`
- Modify: `app/src/main/res/values/strings_screens.xml` and every existing locale folder
- Test: `app/src/test/java/com/past9/phoneaos/MemoryScreenTest.kt` (create), `MemoryTransferScreenTest.kt`, `ScreensTest.kt`, `AuditShotsTest.kt`, `SheetFieldTest.kt`

**Interfaces:**
- Consumes: Task 1 page/search state and Task 2 mutation results.
- Produces: final `MemoryActions`, `PageEditor` collision state, `MemorySelectionState`, localized source/error/count presentation.

- [ ] **Step 1: Write failing Compose tests.** Assert “200 of 201,” Load more, source=Imported, exact “Delete 20 selected,” 20-row Undo, 21-row destructive confirmation, linked bulk disabled, collision choices, draft retained on failure, checkbox role/name/state, and 48dp targets.
- [ ] **Step 2: Run tests and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MemoryScreenTest" --tests "com.past9.phoneaos.MemoryTransferScreenTest"`; expect missing controls/state.
- [ ] **Step 3: Implement selection/collision/paging/error UI.** Keep decorated icons non-clickable inside toggleable rows; clear selection on filter change; use `rememberSaveable` for query/filter/selection/limit.
- [ ] **Step 4: Wire callbacks and linked guards.** Save/delete callbacks always resolve busy/error state. Import is disabled linked; export reads `dataDb`. Single linked delete uses `ConfirmSheet` and no undo.
- [ ] **Step 5: Record screenshots and run regressions.** Run Memory screens plus `ScreensTest`, `AuditShotsTest`, `SheetFieldTest`, and `DesignTokensTest`; confirm new light/dark images are written.
- [ ] **Step 6: Commit the increment.** Use `feat(memory): add safe bulk operations and visible provenance`.

#### Task 4 — Bounded profile duplicate/import/export store

- **What:** Add profile portability with atomic validation and collision-safe store operations.
- **Where:** Create `data/ProfileTransfer.kt`; modify `data/Profiles.kt`; create `ProfileTransferTest.kt`; extend `ProfilesTest.kt`.
- **How:** Implement the versioned JSON envelope, 1MiB/100/50/80 bounds, field/type/color/id validation, `General` exclusion, live-account filtering and omission counts, UI-supplied localized unique copy naming, duplicate, B4's `restore(profile, index)`, fresh ids for every imported row, and one-commit import. Export no rules/secrets/tokens.
- **Why:** Gives profiles portability without overwriting delivered configuration or expanding credentials/permissions.
- **Dependencies/Impacts:** No earlier task. Produces store/transfer contracts for Task 5. Existing `followReconnected` behavior (`ProfilesFollowReconnectTest`) must remain unchanged.
- **Validation:** Round-trip, malformed/oversized/over-cap, collision, unknown-account, duplicate-name suffix, commit-failure, and no-secret/no-rule tests pass; invalid imports leave preferences byte-identical.

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/data/ProfileTransfer.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/data/Profiles.kt:57-127`
- Test: `app/src/test/java/com/past9/phoneaos/ProfileTransferTest.kt` (create), `ProfilesTest.kt`, `ProfilesFollowReconnectTest.kt`

**Interfaces:**
- Consumes: `AgentProfile`, `AccountRef`, `ProfileStore`, existing preferences.
- Produces: §5.3 `ProfileTransferFile`, `ProfileTransferResult`, `ProfileTransferError`, `ProfileImportOutcome`, `ProfileStore.duplicate(id, copySuffix)/importProfiles(file, knownAccounts, importedSuffix)`; consumes B4's `restore(profile, index)`.

- [ ] **Step 1: Write failing transfer/store tests.** Assert 1MiB+1 rejection, 100-profile success/101 rejection, 50-account success/51 rejection, 80-character names, malformed types/colors/ids, no partial write, malformed/oversized/over-cap input returns `ProfileImportOutcome.Rejected` with the right `ProfileTransferError`, imported ids are regenerated (a crafted file carrying a local id cannot overwrite or alias it), duplicate/import copy suffixes, unknown account count, `General` exclusion, and absence of rule/token keys.
- [ ] **Step 2: Run tests and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ProfileTransferTest" --tests "com.past9.phoneaos.ProfilesTest" --tests "com.past9.phoneaos.ProfilesFollowReconnectTest"`; expect missing APIs.
- [ ] **Step 3: Implement bounded parser/writer and atomic store methods.** Read at most limit+1 bytes, validate whole input, compute final list, `commit()` once, then publish `StateFlow`. UI supplies localized copy/imported suffix strings; stored names use those strings and remain user-editable.
- [ ] **Step 4: Verify existing reconnect and guard behavior.** Run the Validation command plus `ComputerProfilesTest`; expect PASS and unchanged account-following behavior.
- [ ] **Step 5: Commit the increment.** Use `feat(profiles): add bounded atomic profile transfer`.

#### Task 5 — Profiles UI: Cancel, search, accessible controls, destructive safety, transfer

- **What:** Expose profile duplicate/import/export and fix account/profile management accessibility and destructive behavior.
- **Where:** Modify `ui/screens/Profiles.kt`, `ui/screens/Connections.kt`, `MainActivity.kt`, profile strings/locales; create `ProfilesScreenTest.kt`; extend `ScreensTest.kt`, `SheetFieldTest.kt`, `DesignTokensTest.kt`.
- **How:** Add explicit Cancel to new sheet/inline creation, searchable profiles/accounts with hidden-selection counts, 48dp radio-style swatches and chips, profile delete undo, account disconnect `ConfirmSheet`, SAF transfer controls/result card, linked read-only explanation, and a disabled create/duplicate control at the 100-profile cap with a localized reason.
- **Why:** Resolves items 10/22/24 and the swatch/chip accessibility findings without changing remote profile ownership.
- **Dependencies/Impacts:** Requires Task 4 and the existing `AppSheet`/`ConfirmSheet` contracts (`ui/Sheets.kt:39-66,168-181`); it does not depend on an unlanded shared-foundations file. Consumes `AccountProfileActions` additions; remote Profiles remain read-only.
- **Validation:** Compose tests assert Cancel, search retention, 48dp/selected/radio semantics, exact undo/confirmation scope, transfer result counts, and linked disabled controls; light/dark screenshots pass.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Profiles.kt:36-43,52-220,243-285`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt:127-150,182-185`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:377-383,1089-1105`
- Modify: `app/src/main/res/values/strings_accounts.xml` and every existing locale folder
- Test: `app/src/test/java/com/past9/phoneaos/ProfilesScreenTest.kt` (create), `ScreensTest.kt`, `SheetFieldTest.kt`, `DesignTokensTest.kt`

**Interfaces:**
- Consumes: Task 4 transfer/store APIs; existing `ProfileStore` StateFlows and Connections state.
- Produces: final `AccountProfileActions`, `ProfileTransferNote`, searchable Profiles/Account UI, profile undo and disconnect confirmation.

- [ ] **Step 1: Write failing UI tests.** Assert explicit Cancel in new/inline flows, search matches app/slug/label, hidden selected count, 48dp swatch/chip bounds, `Role.RadioButton` and selected state, delete Undo, disconnect destructive ConfirmSheet, import/export result counts, create/duplicate disabled at 100 profiles, and no remote mutation controls.
- [ ] **Step 2: Run tests and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ProfilesScreenTest" --tests "com.past9.phoneaos.SheetFieldTest"`; expect missing behavior.
- [ ] **Step 3: Implement UI/store wiring.** Use `rememberSaveable` for searches; never drop hidden selected accounts. Snapshot only the deleted profile and its index; restore through B4 only if its id is absent.
- [ ] **Step 4: Add SAF/result/error handling.** Export/import callbacks always clear busy state; failures preserve the sheet and offer Retry. Read-only mode explains computer ownership.
- [ ] **Step 5: Record screenshots and run design gates.** Run Profiles scenes in `ScreensTest`, `AuditShotsTest`, `SheetFieldTest`, and `DesignTokensTest`; verify light/dark output.
- [ ] **Step 6: Commit the increment.** Use `feat(profiles): make management accessible and recoverable`.

#### Task 6 — Owned Profile sections and ProfileProjects recovery

- **What:** Make Profile stats time-ranged/actionable, memory rows open pages, goals honor the existing cap, and project loads/chat starts recover visibly.
- **Where:** Modify `ui/screens/Profile.kt` only in header stats, Projects invocation, About, and goals; modify `ui/screens/ProfileProjects.kt`, `remote/ProjectsApi.kt` for typed failure mapping, `MainActivity.kt`; modify profile/project strings/locales; extend `ProjectsApiTest.kt`, `ProjectsShotsTest.kt`, `ScreensTest.kt`; create `ProfileProjectsStateTest.kt`.
- **How:** Add pure profile-stat derivation with 1/7/30/all ranges and explanatory copy; load range-specific memory counts through `MemoryQueryStore.countUpdatedSince`; make stat cards and memory rows actionable (`ProfileActions.onOpenMemory(id)` navigates to `page/{id}`); use `profileGoals` plus See all; add typed Loading/Loaded/Failed project state with Retry/Details and keep new-chat sheet open on failure.
- **Why:** Fixes passive/dead Profile UI and the permanent Reading/raw-error project paths while preserving delivered goal helper and project API.
- **Dependencies/Impacts:** Requires Task 1 for bounded memory preview/count. Shared Foundations B4 owns the helper state/swipe/Stop rows in the same file: rebase on B4's diff and apply only disjoint hunks; never edit `Profile.kt:69-77,105-123`.
- **Validation:** Stats boundary tests, project failure/retry tests, memory navigation, three-goal cap/See all, raw-detail opt-in, and light/dark/360dp screenshots pass. Old `ProjectsShotsTest` all-goals assertion is intentionally updated.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Profile.kt:38-58,64-68,78-103,124-160`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ProfileProjects.kt:35-150`
- Modify: `app/src/main/java/com/past9/phoneaos/remote/ProjectsApi.kt:28-67,124-129`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:590,654-657,748-751`
- Modify: `app/src/main/res/values/strings_screens.xml` and every existing locale folder
- Test: `app/src/test/java/com/past9/phoneaos/ProfileProjectsStateTest.kt` (create), `ProjectsApiTest.kt`, `ProjectsShotsTest.kt`, `ScreensTest.kt`

**Interfaces:**
- Consumes: Task 1 `MemoryQueryStore.preview/countUpdatedSince`; existing `ProfileActions`, `ProfileProjects`, `ProjectsApi`.
- Produces: `ProfileStats`, `ProfileMemoryState`, `ProfileActions.onOpenMemory(id)`, typed `ProfileProjectError`/`ProjectOpenResult`, actionable owned Profile sections.

- [ ] **Step 1: Write failing pure/state tests.** Assert 1/7/30/all boundaries using `updatedAt` and `countUpdatedSince`, current goals/routines, six-of-N memory preview, a memory row calls `onOpenMemory(id)`, `profileGoals` returns three blocked-first plus See all, list failure leaves Loading, start-chat failure keeps sheet open, and detail is not shown until requested.
- [ ] **Step 2: Run tests and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.ProfileProjectsStateTest" --tests "com.past9.phoneaos.ProjectsApiTest" --tests "com.past9.phoneaos.ProjectsShotsTest"`; expect old all-goals/raw-error behavior.
- [ ] **Step 3: Implement owned Profile sections.** Keep helper/Assistant/recordings/report/roster code untouched. Add explicit range explanation, `onOpenMemory` navigation for About rows, and clickable stats/goals.
- [ ] **Step 4: Implement typed project recovery.** Catch timeout/RPC/empty response separately, preserve prior rows, add Retry/Details, and localize project relative time instead of `ProjectsApi.ago` English.
- [ ] **Step 5: Integrate serially and record screenshots.** Rebase disjoint Profile hunks against Shared Foundations B4; run `ProjectsShotsTest`, `ScreensTest`, and `AuditShotsTest`, confirming new light/dark/360dp images.
- [ ] **Step 6: Commit the increment.** Use `fix(profile): add ranged stats and recoverable projects`.

#### Task 7 — Sealed People contacts/favorites, uniqueness, corrupt recovery, and bounded reads

- **What:** Extend the encrypted Person model and repository without a Room migration; enforce unique names and surface unreadable rows.
- **Where:** Modify `people/People.kt`, `data/People.kt`, and `people/ContactsImport.kt`; in `tools/PersonTools.kt` change only `PersonAddTool` to catch `DuplicatePersonException` and return its existing sentence, leaving every projection untouched; do not modify `people/PersonReminders.kt`; extend `PeopleTest.kt`, `PeopleDerivedTest.kt`; create `PeopleReadTest.kt`.
- **How:** Add optional phone/email/favorite in sealed JSON, contact validation, repository mutex and duplicate exception, redacted `toString`, bounded page/count/log queries, `PeopleReadResult`, `PersonLookup`, and confirmed corrupt-row deletion. Keep device import names-only and return a typed provider result.
- **Why:** Delivers contact context and management without plaintext storage, silent row loss, or accidental PII propagation.
- **Dependencies/Impacts:** No earlier task. Produces repository/read/validation contracts for Task 8. Existing date/gift/reminder behavior and AES-GCM tests remain green.
- **Validation:** Old sealed JSON compatibility, contact sealing/redaction/privacy, duplicate add/rename, 50-row cursor, 5,000 scan cap, corrupt-vs-missing, 500-name import, provider-failure, and `PersonAddTool` duplicate-sentence tests pass.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/people/People.kt:47-57,80-192`
- Modify: `app/src/main/java/com/past9/phoneaos/data/People.kt:41-56`
- Modify: `app/src/main/java/com/past9/phoneaos/people/ContactsImport.kt:14-40`
- Modify: `app/src/main/java/com/past9/phoneaos/tools/PersonTools.kt:38-49` (only `PersonAddTool`'s duplicate catch)
- Test: `app/src/test/java/com/past9/phoneaos/PeopleReadTest.kt` (create), `PeopleTest.kt`, `PeopleDerivedTest.kt`

**Interfaces:**
- Consumes: existing `PeopleDao`, `PersonCipher`, `PersonReminders`, `ContactsImport`.
- Produces: §5.4 `Person` fields, `PeopleReadResult`, `PersonLookup`, `ContactValidation`, `ContactsImportResult`, `DuplicatePersonException(existing)`, paged repository methods.

- [ ] **Step 1: Write failing repository/privacy tests.** Assert old JSON loads null/false; new phone/email are absent from raw sealed text, `toString`, `personLine`, `person_get`, notification extras, and activity text; direct duplicate add/rename writes nothing and `PersonAddTool` returns its existing-person sentence; 50-row pages are stable; 5,001st row is disclosed; corrupt and missing differ; 500-name import stays names-only; provider failure returns `ContactsImportResult.Failed`.
- [ ] **Step 2: Run tests and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.PeopleReadTest" --tests "com.past9.phoneaos.PeopleTest" --tests "com.past9.phoneaos.PeopleDerivedTest"`; expect missing fields/results.
- [ ] **Step 3: Implement sealed fields, validation, uniqueness, and bounded reads.** Defaults preserve old rows; mutex serializes name checks/writes; no plaintext column/index; corrupt ids are returned, not logged.
- [ ] **Step 4: Keep privacy projections explicit.** Tools/reminders continue using name/note/dates/gifts only. Add `ContactsImportResult` so provider failure and denial are not “zero new,” and let `PersonAddTool` catch `DuplicatePersonException` with its existing sentence.
- [ ] **Step 5: Run targeted tests.** Expect PASS, including existing encryption/date/gift/reminder tests.
- [ ] **Step 6: Commit the increment.** Use `feat(people): seal optional contacts and report unreadable rows`.

#### Task 8 — Lazy People/Person UI, search/sort/favorites, contact actions, and denial recovery

- **What:** Replace whole-bucket composition with 50-row lazy pages and deliver searchable/sortable/favorite People plus real contact handoff.
- **Where:** Modify `ui/screens/People.kt`, `ui/screens/Person.kt`, `MainActivity.kt`; create `people/ContactIntents.kt`; modify People/Person strings/locales; extend `PeopleShotsTest.kt`, `MainThreadReadsTest.kt`; create `PeopleScreenTest.kt`.
- **How:** Add saveable query/sort/filter/page state, pure view derivation on `Dispatchers.Default`, keyed per-person LazyColumn items, paged logs, corrupt banner, import-denial Settings banner, contact editor, masked contact values, favorite toggles, and implicit dial/SMS/email actions. `onAdd`'s result callback receives `PersonWriteResult`: a duplicate keeps the add sheet open with Open existing/Edit name and never lets an exception escape the route. Keep logging as a separate explicit action.
- **Why:** Makes 500-person lists usable and accessible, fixes the fake Call behavior, and prevents permission denial from dead-ending import.
- **Dependencies/Impacts:** Requires Task 7. Uses existing `Background.openAppDetails` (`system/Background.kt:74`) for app Settings. No `CALL_PHONE` and no contact auto-log.
- **Validation:** 500-person fixture composes 50 lazy rows; query/sort/favorite/page/scroll survive recreation; a duplicate add keeps the sheet and offers Open existing/Edit name; contact intents have correct action/data; denial opens Settings; corrupt banner retains data; light/dark screenshots and main-thread guards pass.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/People.kt:34-145`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Person.kt:41-125,178-204`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:975-1024`
- Create: `app/src/main/java/com/past9/phoneaos/people/ContactIntents.kt`
- Modify: `app/src/main/res/values/strings_people.xml` and every existing locale folder
- Test: `app/src/test/java/com/past9/phoneaos/PeopleScreenTest.kt` (create), `PeopleShotsTest.kt`, `PeopleDerivedTest.kt`, `MainThreadReadsTest.kt`

**Interfaces:**
- Consumes: Task 7 read/validation/mutation APIs and `ContactValidation`.
- Produces: final `PeopleActions`/`PersonActions` (including `onAdd`'s `PersonWriteResult`), `PeopleViewState`, `ContactSheet`, `ContactIntents`, and the import-denial state fed by `ContactsImportResult`.

- [ ] **Step 1: Write failing UI/intent tests.** Assert 500 people render 50 rows, Load more reaches 100 without losing query/sort/favorite/scroll, quiet/rest semantics remain, name-only search excludes contact matches, favorite has selected semantics, a duplicate add keeps the sheet open with Open existing/Edit name and writes nothing, contact Save validates and retains draft, Call uses `ACTION_DIAL`, SMS/email use `ACTION_SENDTO`, and no contact auto-log occurs.
- [ ] **Step 2: Run tests and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.PeopleScreenTest" --tests "com.past9.phoneaos.PeopleDerivedTest"`; expect missing UI/actions.
- [ ] **Step 3: Implement lazy view state and paged logs.** Derive once off-main, use stable `quiet-${id}`/`rest-${id}` keys, and render section headers separately. Preserve prior results while a new query is computing.
- [ ] **Step 4: Implement contact/intent/permission/corrupt UI.** Contact fields are masked until Reveal; Cancel/Save explicit; logging remains separate. Duplicate add keeps the sheet and draft open with Open existing/Edit name; no coroutine throws out of `MainActivity`. Denial banner offers app Settings and re-checks on resume.
- [ ] **Step 5: Record screenshots and run main-thread/design gates.** Run `PeopleShotsTest`, `ScreensTest`, `AuditShotsTest`, `MainThreadReadsTest`, `SheetFieldTest`, and `DesignTokensTest`; verify light/dark images and 48dp semantics.
- [ ] **Step 6: Commit the increment.** Use `feat(people): add lazy management and contact handoff`.

#### Task 9 — Places add/edit, address/map/coordinates/kind, location recovery, and typed fence sync

- **What:** Build the full Place editor and typed environment/location recovery while preserving stored address and geofence limits; make place-save fence registration observable.
- **Where:** Create `places/PlaceStore.kt`, `places/PlaceLocation.kt`, `places/PlaceMap.kt`; modify `ui/screens/Places.kt`, `MainActivity.kt`, `places/Plan.kt` for editing-aware validation, `places/PlaceTools.kt` for the name/address bounds, and `places/Geofences.kt:73-109`; extend `PlacesScreenTest.kt`, `PlacesShotsTest.kt`, `GeofencePlanTest.kt`, `GeofencesTest.kt`; create `PlaceEditorTest.kt` and `PlaceStoreTest.kt`.
- **How:** Use one add/edit draft with name/radius/kind/address/lat/lng, explicit lookup/current-location/map actions, environment-specific recovery, write-time cap validation, and save results. A null fix leaves the editor open. Existing address/kind/coordinates round-trip unchanged. Keep `GeofencePlan.validationError` source-compatible (new edit-aware parameter with a default) so `PlaceAddTool` and the tool tests compile unchanged; `PlaceAddTool` applies the name bound and truncates its geocoded address to 300. Await Play Services add/remove tasks and return `FenceSyncResult`; database success plus sync failure shows Saved/not updated with Retry.
- **Why:** Fixes the incomplete editor and silent null-location close without adding a map SDK or schema, and prevents a saved place from pretending its fence registered.
- **Dependencies/Impacts:** No earlier task. Produces `PlaceStore`/draft/location/map/`FenceSyncResult` contracts for Task 10. Existing `PlaceAddress`, `PhoneLocationTool.current`, and coroutine Play Services dependency (`app/build.gradle.kts:166-168`) are reused.
- **Validation:** Add/edit round-trip, manual coordinate/address preservation, invalid bound inline errors, 50-place explanation, null/denied/off/timeout recovery, missing map handler, off-main environment/location tests, and awaited sync failure/retry pass.

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/places/PlaceStore.kt`
- Create: `app/src/main/java/com/past9/phoneaos/places/PlaceLocation.kt`
- Create: `app/src/main/java/com/past9/phoneaos/places/PlaceMap.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Places.kt:47-184`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:792-844`
- Modify: `app/src/main/java/com/past9/phoneaos/places/PlaceTools.kt:20-42` (name/address bounds)
- Modify: `app/src/main/java/com/past9/phoneaos/places/Plan.kt:44-59`
- Modify: `app/src/main/java/com/past9/phoneaos/places/Geofences.kt:73-109`
- Modify: Place strings/locales
- Test: `app/src/test/java/com/past9/phoneaos/PlaceEditorTest.kt` (create), `app/src/test/java/com/past9/phoneaos/PlaceStoreTest.kt` (create), `PlacesScreenTest.kt`, `PlacesShotsTest.kt`, `GeofencePlanTest.kt`, `GeofencesTest.kt`, `PlaceToolsTest.kt`

**Interfaces:**
- Consumes: existing `PlaceDao`, `PlaceAddress`, `PhoneLocationTool`, `GeofencePlan`, and Play Services tasks.
- Produces: §5.5 drafts/environment/location/save contracts, `PlaceStore.save`, and `FenceSyncResult`/`Geofences.syncNowResult`.

- [ ] **Step 1: Write failing editor/location/sync tests.** Assert edit preserves id/address/kind/coordinates, manual address survives failed lookup, invalid latitude/longitude/name/address show inline errors, a geocoded address is capped at 300, adding the 51st place is refused visibly while editing the 50th still saves, null fix keeps editor open, permission/off/timeout each offer the right recovery, missing map handler reports failure, and failed add/remove Tasks return `Failed` without losing the saved row.
- [ ] **Step 2: Run tests and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.PlaceEditorTest" --tests "com.past9.phoneaos.PlaceStoreTest" --tests "com.past9.phoneaos.PlacesScreenTest" --tests "com.past9.phoneaos.GeofencePlanTest" --tests "com.past9.phoneaos.GeofencesTest" --tests "com.past9.phoneaos.PlaceToolsTest"`; expect missing draft/store/sync behavior.
- [ ] **Step 3: Implement editor/store/environment/location/map and typed sync.** All platform work is off-main. Replace the production `PlaceEditor(onSave: (String, Int))` call and update its screenshot fixture to `PlaceDraft`; no compatibility overload remains.
- [ ] **Step 4: Wire MainActivity and recovery.** Re-check environment on resume; never clear editor state on null result; save callback resolves after Room write and typed fence-sync result. Keep `syncNow(): Int` as a compatibility wrapper.
- [ ] **Step 5: Record add/edit/sync-error screenshots and run tests.** Run Validation plus `MainThreadReadsTest`, `SheetFieldTest`, and `DesignTokensTest`.
- [ ] **Step 6: Commit the increment.** Use `feat(places): add recoverable editing and typed fence sync`.

#### Task 10 — Trigger management, enter/exit simulation, and reversible delete

- **What:** Complete Places trigger CRUD/toggles, deletion safety, cap disclosure, and simulation using Task 9's typed sync contract.
- **Where:** Modify `places/PlaceStore.kt`, `places/Plan.kt`, `places/PlaceTools.kt`, `ui/screens/Places.kt`, `MainActivity.kt`; extend `PlaceToolsTest.kt`, `GeofencesTest.kt`, `PlacesScreenTest.kt`, `PlacesShotsTest.kt`.
- **How:** Add keyed trigger sheet/editor for event/action/text/enabled/cooldown, switches for every action, 100-trigger explanation, place/trigger snapshots with 10-second undo, exact simulation confirmation, and enter+exit choice. Put the 200-character trigger text and 1–1,440-minute cooldown checks in `GeofencePlan` so `geofence_add` and the sheet agree. Every mutation and restore calls `Geofences.syncNowResult` and offers Retry on failure.
- **Why:** Makes the existing geofence engine controllable and truthful about failures while retaining cooldown/task-day idempotency.
- **Dependencies/Impacts:** Requires Task 9. Existing caps and `Geofences.handle` remain authoritative; the shared plan validation gains the trigger text/cooldown bounds so the tool cannot write outside the editor's limits.
- **Validation:** Trigger CRUD/toggle/cap tests, exit-only simulation, task once/day, place+trigger undo, missing matching-event explanation, destructive simulation confirmation, post-mutation sync failure/retry, and screenshots pass.

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/places/PlaceStore.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/places/Plan.kt:44-59`
- Modify: `app/src/main/java/com/past9/phoneaos/places/PlaceTools.kt:68-84`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Places.kt:112-184`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:803-842`
- Test: `app/src/test/java/com/past9/phoneaos/PlaceToolsTest.kt`, `GeofencesTest.kt`, `PlacesScreenTest.kt`, `PlacesShotsTest.kt`

**Interfaces:**
- Consumes: Task 9 `PlaceStore`, drafts/environment/`FenceSyncResult`, existing `Geofences.handle/planFences`.
- Produces: `TriggerDraft`, trigger UI, place/trigger delete snapshots, simulation result.

- [ ] **Step 1: Write failing trigger/delete tests.** Assert all actions toggle, enter/exit/text/cooldown validation shared with `geofence_add` (201-character text refused), 100-trigger cap with the 100th still editable, place delete snapshots triggers, undo restores missing rows and re-syncs, exit simulation does not fire enter triggers, task remains once/day, confirmation discloses actions, and trigger/delete sync failure offers Retry without deleting the saved draft.
- [ ] **Step 2: Run tests and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.PlaceToolsTest" --tests "com.past9.phoneaos.GeofencesTest" --tests "com.past9.phoneaos.PlacesScreenTest"`; expect missing trigger/delete UI.
- [ ] **Step 3: Implement trigger store/UI and deletion snapshots.** Group triggers once; full list is lazy and keyed; main card shows bounded summary. Keep undo in memory for 10 seconds and restore only missing ids.
- [ ] **Step 4: Report sync after every trigger/delete/restore mutation.** Use Task 9's `syncNowResult`; database success plus sync failure shows Saved/not updated and Retry. Simulation calls existing handler only after confirmation.
- [ ] **Step 5: Record trigger/simulation/error screenshots and run tests.** Run Validation plus `PlacesShotsTest`, `GeofencePlanTest`, `MainThreadReadsTest`, and `DesignTokensTest`.
- [ ] **Step 6: Commit the increment.** Use `feat(places): add safe triggers and reversible deletion`.

#### Task 11 — Localization, accessibility, full regression, and device verification

- **What:** Close cross-cutting copy/semantics/performance gaps and prove the whole plan against the repository's gates.
- **Where:** All files touched by Tasks 1–10; all existing locale folders; `MainThreadReadsTest.kt`, `SheetFieldTest.kt`, `DesignTokensTest.kt`, `ScreensTest.kt`, `AuditShotsTest.kt`; `docs/places.md` and user-facing Memory/Profiles/People documentation only where behavior changed.
- **How:** Replace scoped hardcoded UI English (People relative/log labels, contact notices, project relative time, place validation presentation), add semantic/48dp/state-restoration tests, record light/dark and 360dp screens, run translation checker and full unit suite, then perform device QA for permissions, TalkBack, rotation/process recreation, linked mode, undo expiry, geofence sync, and implicit intents.
- **Why:** Audit accessibility/i18n/systemic findings cross every task; a feature is not complete if only its happy-path unit test passes.
- **Dependencies/Impacts:** Requires Tasks 1–10. Shared resource/MainActivity/Profile edits integrate serially. No Wear/host/server/tool-script changes.
- **Validation:** Full `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest` has no new failures; `python scripts/check-translations.py --quiet` exits 0; new Roborazzi images exist in light/dark; device checklist has evidence for every Review Focus mode; diff contains no secret/PII log or schema change.

**Files:**
- Modify: only Task 1–10 source/resources/tests and relevant docs
- Test: `MainThreadReadsTest.kt`, `SheetFieldTest.kt`, `DesignTokensTest.kt`, `ScreensTest.kt`, `AuditShotsTest.kt`
- Docs: `docs/places.md`, README/feature docs only for changed user-visible behavior

**Interfaces:**
- Consumes: all prior task contracts.
- Produces: validated branch, screenshot evidence, translation evidence, and device QA record.

- [ ] **Step 1: Add failing cross-cutting tests.** Assert localized People/project/place presentation, no scoped hardcoded UI English, 48dp custom controls, selected/checked/role semantics, saveable filter/page/selection/scroll state, and no platform read during composition.
- [ ] **Step 2: Run targeted gates and verify failure.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "com.past9.phoneaos.MainThreadReadsTest" --tests "com.past9.phoneaos.SheetFieldTest" --tests "com.past9.phoneaos.DesignTokensTest"`; fix only new failures.
- [ ] **Step 3: Implement localization/semantics fixes.** Add every key to all existing locale folders; preserve `%1$s`/`%d`, HTML, escaping, and plural categories. Keep tool/model English unchanged.
- [ ] **Step 4: Record screenshots and run the full suite.** Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest`; confirm new screenshots were written, not merely that the run was green. Run `python scripts/check-translations.py --quiet`.
- [ ] **Step 5: Perform device QA.** Use the side-by-side test app; verify TalkBack, 200/500-row lists, rotation/process recreation, 10-second undo expiry, linked memory guards, contacts permission denial/Settings return, location off/denied/timeout, map/dial/SMS/email missing handlers, and fence-sync failure/retry.
- [ ] **Step 6: Review and commit.** Run the in-session implementation review, confirm no schema/secret/unrelated changes, and use `fix(personal-data): complete audit remediation`.

### 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| Memory search scan cost or top-K merging changes Recall behavior at the 20k ceiling | Medium | Medium | Reuse the exact Recall score formula and `now`, test raw/stem/tag/plural/Unicode/stop-word cases, bound retained rows, disclose cap, and offer narrower queries; FTS is a future explicit migration choice. |
| Bulk delete/undo restores stale work over a newer row | Low | High | Exact-count transaction, insert-only-missing restore, conflict count, 20-row snapshot threshold, tests for stale ids. |
| Linked memory save/delete partially updates the mirror | Medium | High | RPC acknowledgement first, required remote id, typed result, no optimistic mirror write, linked bulk/import disabled. |
| Profile import overwrites configuration or widens account permissions | Low | High | Whole-file validation, copy-on-collision, no rules/secrets/tokens, one commit, byte-identical failure test. |
| Contact PII leaks through data-class `toString`, tools, reminders, or logs | Medium | High | Explicit projections, redacted `toString`, privacy tests across every output path, names-only contact import. |
| Corrupt People rows are destroyed or hidden | Medium | High | Return corrupt ids, retain by default, exact-count confirmed delete, no ciphertext logging. |
| 5,000-row People decryption/search causes jank | Medium | Medium | Off-main bounded read, previous results retained, 50-row lazy rendering, `Dispatchers.Default`, 500-row screenshot/performance fixture. |
| Parallel Profile edits conflict with helper/assistant workstream | High | Medium | Disjoint hunks only, rebase before edit, serial integration review; no helper/Assistant/recordings/report/roster/voice changes. |
| Place editor silently loses draft on permission/location failure | Medium | High | Saveable draft, typed location result, explicit recovery, null fix never dismisses, Compose tests. |
| Database save appears successful while fences fail | Medium | High | Await Play Services tasks, typed `FenceSyncResult`, Saved/not updated copy, Retry sync. |
| External map/contact intent has no handler | Medium | Low | Thin launcher returns false, localized recovery, no direct-call permission or crash. |
| New strings/plurals break locales | High | Medium | Resource-only UI copy, all locale folders, translation gate, placeholder/plural tests. |
| Dirty working tree contains unrelated user work | High | High | Stage only task files, inspect every diff, never reset/checkout unrelated modifications, no release/signing action. |

Blast radius is the phone app's personal-data screens, their DAO/repository helpers, memory DataOps, profile/project state, locale resources, and tests. Room schema, Wear, host, desktop server, permissions, and visual identity remain unchanged.

### 16. Test Strategy

#### 16.1 Exact current test classes to preserve and extend

| Test | Required coverage after this plan |
|---|---|
| `MemoryTransferTest` | Existing export/import/tag/pin behavior plus every-entry/page/body bounds and no partial write. |
| `MemoryTransferScreenTest` | Transfer card remains inline; add source/count/error/selection-adjacent states without dialogs. |
| `MemoryPackTest` | Pending pack/reimport/failure behavior remains; direct packs obey page/body/pin bounds. |
| `ProfilesTest` | Existing account/helper/rule behavior remains; add duplicate/import/export store coverage. |
| `ProfilesFollowReconnectTest` | Reconnect and ambiguous-account behavior unchanged after transfer/collision changes. |
| `ComputerProfilesTest` | Linked read-only profile mapping unchanged. |
| `ProjectsApiTest` | Existing payload/start-chat/list/goal-helper behavior plus stats boundaries and typed failures. |
| `ProjectsShotsTest` | Update old all-goals assertion; add Loading/Failed/Retry/Details and three-goal/See-all shots. |
| `PeopleTest` | Existing AES-GCM/date/gift/reminder/tool behavior plus contacts, uniqueness, corrupt recovery, privacy. |
| `PeopleDerivedTest` | Existing quiet/rest derivation remains; add query/sort/favorite/50-row view tests. |
| `PeopleShotsTest` | Add contact/masked/favorite/search/load-more/corrupt/denial states in light/dark. |
| `PlacesScreenTest` | Existing unavailable explanations plus null-fix/permission/off/cap/edit/trigger/simulation recovery. |
| `PlacesShotsTest` | Add edit/map/address/kind/trigger/simulation/error states in light/dark. |
| `GeofencePlanTest` | Existing cooldown/radius/fence-id/cap rules remain; add edit-aware place-cap behavior. |
| `PlaceToolsTest` | Existing coordinate-free lists/caps/removal remain; no tool regression from UI/store changes. |
| `GeofencesTest` | Existing idempotency/exit/notification behavior plus awaited sync failure/retry and delete/restore resync. |
| `ScreensTest` | All changed screens/sheets render in light/dark with stable keys and new controls. |
| `AuditShotsTest` | 390/360dp stress, long names/counts, empty/loading/error and new personal-data states. |
| `DesignTokensTest` | No stock dialogs/text fields/Toasts/off-brand corners/type introduced. |
| `SheetFieldTest` | Existing labels/errors/48dp chips plus swatches/contact/coordinate fields and disabled explanations. |
| `MainThreadReadsTest` | Existing guards plus Memory/People/Places/ProfileProjects loaders make no platform/disk call during composition. |

#### 16.2 New test classes

- `MemoryReadTest`: keyset page/count/search cap/wiki/backlink semantics.
- `MemoryMutationTest` and `DataOpsMemoryTest`: exact delete/undo/conflict/local failure/remote acknowledgement/mirror safety.
- `MemoryScreenTest`: selection/count/collision/paging/linked guards/semantics/state restoration.
- `ProfileTransferTest`: bounds/atomicity/collisions/no secrets/no rules.
- `ProfilesScreenTest`: Cancel/search/48dp/swatches/undo/disconnect/transfer/linked read-only.
- `ProfileProjectsStateTest`: Loading/Failed/Retry/Details/start-chat draft retention.
- `PeopleReadTest`: old/new sealed JSON, uniqueness, paging, corrupt-vs-missing, import result/privacy.
- `PeopleScreenTest`: 500-row lazy paging/state, contact validation/intents, denial Settings, corrupt banner.
- `PlaceEditorTest`: add/edit/address/map/coordinate/kind/location recovery/caps.
- `PlaceStoreTest`: place/trigger snapshots, edit-aware caps, conflict-safe restore, and sync-result persistence.

#### 16.3 Test levels and fixtures

- **Pure JVM:** query/filter/count derivations, profile stat boundaries, People view derivation, validation, collision naming, geofence caps/cooldowns.
- **Robolectric Room:** in-memory `AppDb`, 201/20,001 memory fixtures, exact delete/restore, 50-row People/log cursors, corrupt sealed rows, place/trigger transactions, existing `TestKey` AES-GCM path from `PeopleTest:54-65`.
- **Compose/Robolectric:** semantics role/name/checked/selected, 48dp bounds, clicks, state restoration, exact count/copy, loading/empty/error/success, no dialogs outside `AppSheet`.
- **Remote contract:** fake `ProjectsApi` call lambdas and a fake memory RPC gateway; assert payload/source/id mapping and no mirror write before success.
- **Screenshots:** Roborazzi light/dark plus 360dp audit scenes; confirm files exist after recording. A green run alone is not screenshot evidence.
- **Device:** TalkBack, font scale, rotation/process death, permission denial and Settings return, location off/indoor timeout, missing external handlers, linked/unlinked mode, undo expiry, and real Play Services fence registration/failure.
- **Regression commands:** targeted task tests first, then `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest`, `python scripts/check-translations.py --quiet`, and `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain assembleDebug`. Compare any failure ids with the current branch baseline; do not waive new failures.

### 17. Acceptance Criteria

- [ ] Memory shows 200-of-N/load more for lists and exact search counts when complete; capped searches disclose that 20,000 of N filtered rows were scanned.
- [ ] Memory rows show localized source; duplicate-title collision performs no write until Open existing/Save separate/Cancel is chosen; existing duplicates remain accessible.
- [ ] Local memory delete of 1–20 rows has exact-count 10-second Undo; 21+ has exact-count destructive confirmation; linked bulk/import are disabled and linked single delete confirms.
- [ ] Memory save/delete/import callbacks always complete; local/linked failures preserve drafts/selection and offer Retry; linked mirror changes only after RPC success.
- [ ] Memory import still enforces 8MiB/file, 64MiB total, 20k entries including directories, 20k pages, 30k body, and 8 pins, and reports truncation/drops without partial malformed writes.
- [ ] Profiles can duplicate/import/export within 1MiB/100/50/80 bounds; imports are atomic, copy-on-collision, rule/secret/token-free, and report unknown accounts.
- [ ] New/inline profile creation has Cancel; profile/account search retains hidden selections; swatches/chips are 48dp with selected/radio semantics.
- [ ] Profile delete has scoped Undo; account disconnect confirms exact external effect; linked Profiles expose no mutation.
- [ ] Profile stats expose 1/7/30/all ranges with truthful timestamp semantics and working navigation; About shows six-of-N and opens a memory; goals show three plus See all using the existing helper.
- [ ] ProfileProjects never remains Reading after failure and offers Retry/Details; start-chat failure keeps the sheet/draft and has localized primary copy.
- [ ] Person phone/email/favorite round-trip in sealed JSON with no Room migration; old rows remain readable; phone≤64/email≤254 validation works.
- [ ] Phone/email never appear in prompts, reminders, logs, exports, or `toString`; device-contact import remains names-only/500 and denial offers Settings.
- [ ] Repository add/rename reject exact case-insensitive duplicate names without writing; UI offers Open existing/Edit name.
- [ ] Corrupt People rows are reported by id and retained until exact-count confirmed deletion; valid rows remain usable.
- [ ] People renders lazy per-person rows 50 at a time, scans at most 5,000 with disclosure, supports name search/sort/favorites, and preserves query/sort/filter/page/scroll state.
- [ ] Person Call/SMS/email use `ACTION_DIAL`/`ACTION_SENDTO`, require no CALL permission, handle missing apps, and never auto-log contact values.
- [ ] Places add/edit round-trips name/radius/kind/address/coordinates; map is an explicit external handoff; manual address is not overwritten silently.
- [ ] Null fix, denied permission, location off, timeout, missing Play Services, and missing map handler keep the editor/draft and offer specific recovery.
- [ ] Place/trigger text/cooldown/radius/caps validate in UI and at write time; 50-place and 100-trigger limits are explained.
- [ ] Every trigger action has an enabled switch and full add/edit/delete UI; enter/exit simulation confirms exact effects and preserves cooldown/task-day idempotency.
- [ ] Place/trigger delete has scoped 10-second Undo and re-syncs fences; database-save/fence-sync failure is shown as Saved/not updated with Retry.
- [ ] No Room schema/version/migration change, new permission, exported component, dependency, Paging3, or embedded map SDK is introduced.
- [ ] People/Places remain explicitly phone-local while linked; memory mirror mutations use DataOps or are disabled.
- [ ] All new UI copy/accessibility text exists in every locale folder; translation gate exits 0.
- [ ] All 21 current test classes above and new task tests pass with no new failures; light/dark and 360dp screenshots are present.
- [ ] Device QA covers all five Review Focus modes; diffs contain no unrelated user work, secrets, PII logs, or helper/Assistant/recordings/report/roster/voice changes.

### 18. Final Checklist

- [ ] All steps executed and validated
- [ ] Tests added/updated and passing
- [ ] Lint/type-check/build clean
- [ ] Docs updated (README, ADRs if a decision changed)
- [ ] No project convention violated
- [ ] No schema/migration/permission/dependency change slipped in
- [ ] No linked mirror bypass or fake external undo
- [ ] No contact PII in prompts/notifications/logs/export/`toString`
- [ ] Translation gate and screenshot recording verified
- [ ] Device QA and serial Profile integration review complete
- [ ] Only intended files staged; unrelated dirty work preserved

#### Task 12: Profile goal limit disclosure

- **What:** Disclose the silent six-goal cut on the Profile surface instead of `take(6)`.
- **Where:** `ui/screens/Profile.kt`, `res/values/`, tests.
- **How:** Show the exact shown/total count with a localized "Show all" action; keep the stored bound unchanged.
- **Why:** Audit item 14 names this cut as invisible (`Profile.kt:78`).
- **Dependencies/Impacts:** D24 profile scope; no schema or bound changes.
- **Validation:** `ProfileLimitsTest` asserts the count and expansion.
- **Files:**
  - Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Profile.kt`
  - Test: `app/src/test/java/com/past9/phoneaos/ProfileLimitsTest.kt`

- [ ] **Step 1:** Write `sixGoalCutIsDisclosedAndExpandable`.
- [ ] **Step 2:** Run and confirm the silent cut.
- [ ] **Step 3:** Implement the count and expansion.
- [ ] **Step 4:** Re-run the profile suites.
- [ ] **Step 5:** Commit with `Profile: disclose goal limit`.

# Appendix H - Voice, Recordings, Assistant, Reports, and Helper Roster

> Normative annex. Execute only after the main body gates and the listed predecessor tasks are satisfied.

**Goal:** Make saved dictations playable and manageable, keep voice and helper failures recoverable, preserve active-call context, and make assistant, approval, report, and helper content accessible, localized, and bounded.

**Architecture:** Add one lifecycle-owned recording player and pure storage/queue policies, then integrate them into the existing screens and runtime entry points. Calls gain duration, stop-speaking, confirmed back, and an accessible transcript toggle; reports gain a parsed document model; helpers gain recoverable loading and confirmed dismissal. Shared Foundations lands first and remains the sole owner of common interaction primitives.

**Tech Stack:** Kotlin 2.2.10, Jetpack Compose, Material 3, Android `MediaPlayer`/`AudioManager`, Room 2.7.0/KSP (unchanged), JUnit4, Robolectric 4.16.1, Roborazzi 1.75.0, Android SDK 37/minSdk 28/targetSdk 28.

**Spec:** `docs/ui-ux-audit.md` (Part 2 items 5, 9, 17 and the P2 findings); `this file, Appendix A` (prerequisite shared contracts).

### Global Constraints

- Shared Foundations must land first. Before Task 1, verify `this file, Appendix A` and B1–B4 are implemented; if either is absent, stop this workstream rather than inventing APIs. Consume its `ErrorState`, actionable `EmptyState`, 10-second `AppNotice` undo, `ConfirmSheet`, localized-copy, and semantics contracts; do not create local replacements. Shared Foundations explicitly excludes a media player (`this file, Appendix A:86`), so this plan owns `RecordingPlayer` and applies the shared semantics/i18n rules to its audio actions.
- Keep `targetSdk = 28` and `minSdk = 28`; do not change runtime-download behavior (`app/build.gradle.kts:15-18,46-48`).
- Add no permission, dependency, repository, exported component, or media service. Reuse the existing FileProvider (`app/src/main/AndroidManifest.xml:66-67`; `app/src/main/res/xml/file_paths.xml:3`).
- Make no Room schema, version, DAO, or migration change. Recording display names use a backward-compatible `<id>.name` sidecar, not a database or JSON-schema field.
- No blocking disk, Binder, PackageManager, encrypted-preference, or bitmap work in composition; use `Loads.io`/`rememberLoaded` (`ui/Loads.kt:14-30`).
- Visible recording caps are exactly 50 audio files, 500 notes, and 600 MiB. Never delete the last recoverable blank audio; block a new dictation with a cleanup route instead of deleting untranscribed audio.
- Every user-visible string, error, accessibility description, plural, duration, and byte count is localized. Model instructions and tool descriptions remain English. Reuse Shared Foundations' exact action keys (`ui_retry`, `sub_details`, `camera_dismiss`, `ui_undo`, `settings_copy`, `report_share`, `chat_response_regenerate`) and B3 formatting/call/assistant keys; add only domain-specific missing copy.
- Every interactive target is at least 48dp unless an existing platform control provides an equivalent accessible target.
- Recording playback is foreground-sheet only: no autoplay, no background service, and release on dismiss, stop, completion, error, or lifecycle stop.
- Full-suite baseline is 2907 tests, 9 skipped, and 25 known environmental failures (`the 2026-11-25 baseline recorded before this plan (not stored in this repo)`). No new failing class is acceptable.
- Translation gate: `python scripts/check-translations.py --quiet`.
- Start implementation in a clean task worktree; this checkout already contains unrelated modifications. Never stage or commit those changes, and treat the resource paths in each commit step as task-owned only.

### Review Focus

- **Media interruption and lifecycle:** dismissal, backgrounding, completion, corrupt files, focus loss, and unplugged headphones must never leak a player or resume after the user stopped — pinned by `RecordingPlayerTest` in Task 1.
- **Storage and recovery boundaries:** exact caps, a sole blank recording, silent cancellation, and 24-hour terminal takes must preserve recoverable speech — pinned by `DraftSafeTest` in Tasks 2–3 and `TakesTest` in Task 4.
- **Active-call control and context:** permanent mic denial, Back during a call, Stop speaking, and compact approval/question mode must remain operable and understandable — pinned by `CallControlsTest`, `CallShotsTest`, and `DraftScreensTest` in Tasks 6–8.
- **Long, localized content:** Unicode report titles, narrow screens, large font scale, long approval labels, and 25-character helper tags must not clip, silently truncate, or lose actions — pinned by `ScreensTest`, `AuditShotsTest`, `ApprovalSheetPillTest`, and `I18nShotsTest` in Tasks 10–15.
- **Recoverable external failures:** model-list errors, missing/unreadable reports, and helper dismissal must expose retry/detail or honest confirmation without pretending external work can be undone — pinned by `ScreensTest`, `AuditShotsTest`, `DestructiveConfirmationTest`, `RuntimeTest`, and `StaleHelpersTest` in Tasks 12–14.

---

### Decisions to veto

Each bullet restates the flip path of the numbered decision row below it; the number is that row's number in `### 3. Decisions`.

- **Decision 8:** Queue bounds are 64 MiB per take, 256 MiB pending PCM, and 20 pending/failed records; flip with “Use different explicit queue constants in Task 4.”
- **Decision 5:** Recording caps are 50 audio files, 500 notes, and 600 MiB, and a recording that reaches the remaining byte budget stops at that limit and preserves its partial WAV; flip with “Use different cap numbers, or reserve a fixed recording allowance before starting and block instead of stopping mid-take.”
- **Decision 17:** A report without a period says “Period not specified,” and Regenerate creates a new report rather than overwriting the old one; flip with “Require a period and regenerate in place.”
- **Decision 12:** Call duration starts when the call screen begins connecting, not only when audio becomes live; flip with “Start the duration at `CallCore.live`.”
- **Decision 10:** A full instant-send queue sends the live caption, keeps the saved dictation, and shows a localized notice instead of blocking Send; flip with “Block Send until queue capacity is available.”
- **Decision 23:** Queued/running takes older than 24 hours become retryable failed takes and retain their PCM for another 24 hours; flip with “Keep stale active takes queued until a link returns.”
- **Decision 6:** Recording names are limited to 1–80 Unicode code points and stored in a sidecar; flip with “Use a different name limit or persistence mechanism.”
- **Decision 24:** Recording storage warns at 80% of any cap (40 audio, 400 notes, or 480 MiB); flip with “Use a different warning threshold or warn only at the cap.”
- **Decision 1:** Recording playback uses one foreground-sheet player, no autoplay, 1× default with 1/1.25/1.5/2 choices, and 250 ms position polling; flip with “Use a different player ownership, speed set, poll interval, or autoplay contract.”
- **Decision 3:** Blank-audio recordings are protected from automatic cleanup, while a silent cancellation may be discarded immediately because it has no recoverable speech; flip with “Retain every silent cancellation or delete all blank audio.”
- **Decision 4:** Cleanup is preflighted and confirmed because permanent file deletion has no honest undo; flip with “Automate pruning with a recoverable trash.”
- **Decision 7:** Delete-audio keeps words and name, while delete-recording removes WAV, JSON, and name; both confirm and rename gets 10-second undo; flip with “Use one ambiguous delete action or offer undo for permanent file deletion.”
- **Decision 9:** Terminal take metadata is aged after 24 hours while failed PCM is retained for Retry; flip with “Use different terminal retention or remove failed PCM before Retry.”
- **Decision 11:** First microphone denial offers Try again and permanent denial offers Open Settings; flip with “Relaunch the permission prompt forever or open Settings on every denial.”
- **Decision 14:** Compact question/approval calls keep controls pinned but expose an accessible Show transcript toggle; flip with “Always show captions.”
- **Decision 16:** A report title uses the first H1, otherwise the first meaningful non-period line, and only an actual H1 is removed from the body; flip with “Always drop line one or require an H1.”
- **Decision 20:** Helper tags show N/24 and disable Add above the limit or on a duplicate without truncating input; flip with “Silently truncate to 24 characters or use a different cap.”

### 1. Context

| Area | Verified current behavior and evidence | Consequence |
| --- | --- | --- |
| Recordings UI | The sheet only offers Insert, Copy, and Transcribe (`ui/screens/Recordings.kt:153-192`); there is no player, rename, share, or delete. | Audit Part 2.5 is reproducible. |
| Recording storage | `forget(id)` exists but has no UI caller (`voice/Recordings.kt:109`). `prune()` silently deletes audio/notes before a new dictation (`voice/Recordings.kt:93-107`; `voice/LongDictation.kt:313-317`). | Storage can discard user work without warning. |
| Prune defects | Blank text protects an audio item by count, not bytes; accumulated bytes can exceed 600 MiB; delete failures are swallowed (`voice/Recordings.kt:97-106`). | Existing libraries can exceed the advertised cap. |
| Cancellation | Cancellation writes a `cancelled` note and keeps the WAV (`voice/LongDictation.kt:384-390`), while the row falls through to blank-audio wording (`ui/screens/Recordings.kt:72-80`). | A cancelled blank take is mislabeled; silent cancelled takes accumulate. |
| Instant-send queue | Queue files live under `filesDir/takes` (`voice/TakesApp.kt:85`). `tidy()` ages only done/failed JSON, never handed JSON, and there are no count/byte caps (`voice/Takes.kt:40-77,137-141`). | Terminal metadata and pending PCM are not bounded as documented. |
| Stale queue documentation | The doc says takes older than a day are tidied and audio goes on hand-off/done (`docs/dictation-whole-audio.md:58`), but handed metadata is never aged (`voice/Takes.kt:70-74`). | Documentation overstates actual cleanup. |
| Existing playback | Chat audio has a private MediaPlayer with autoplay, position polling, and error handling, but no seek/speed/focus (`ui/ChatMedia.kt:248-297`). `ShareActivity` owns one basic player (`share/ShareActivity.kt:143-159`); `Tts` owns another (`voice/Tts.kt:98-104`). | A reusable recording player must not autoplay or couple to chat/TTS ownership. |
| Microphone denial | The call retry always relaunches `RECORD_AUDIO` (`ui/screens/Voice.kt:145-149`); MainActivity call/dictation launchers have the same gap (`MainActivity.kt:430-434,497-506`). Camera already offers Settings after denial (`camera/Camera.kt:173-176`). | Permanent denial becomes a loop; audit Part 2.9 applies. |
| System TTS choice | Selecting the system provider hides all voice controls (`ui/screens/Voice.kt:62-80`). | Users cannot discover where the phone-wide voice is chosen. |
| Call state and controls | `CallState` has no start time (`voice/CallCore.kt:7-24`); the controller keeps a private `callStart` (`voice/CallController.kt:267,368`). `CallScreen` has no duration or Stop speaking (`ui/screens/Voice.kt:134-150,226-249`), although `PlaybackQueue.interrupt()` exists (`voice/PlaybackQueue.kt:47-52`). | Users cannot see call length or stop current speech. |
| Call navigation and compact mode | Back ends immediately (`ui/screens/Voice.kt:144-145`). A question/approval deliberately hides captions and latest reply (`ui/screens/Voice.kt:157-180,220-222`). | Preserve compact controls but expose transcript/history accessibly. |
| Call rows and copy | `CallLogRow` is always clickable even without details (`ui/screens/Voice.kt:344-365`). Call titles/errors and live hand-offs contain English (`voice/CallCore.kt:97-133`; `ui/screens/LiveCallParts.kt:60-82`). | Shared Foundations B3 owns title/hand-off localization; this workstream owns dead-click removal, transcript access, and error recovery. |
| Assistant switches | Toggles already persist (`ui/screens/AssistantSheet.kt:94-102`; `assist/ScreenContext.kt:63-71`) and read off-main (`ui/screens/AssistantSheet.kt:43-64`); the audit claim that they do not persist is stale. | Preserve this behavior; do not rework persistence. |
| Assistant role and disabled controls | The held role only exposes Try it now (`ui/screens/AssistantSheet.kt:66-69`). Live turn-taking is disabled without a reason (`ui/screens/AssistantSheet.kt:103,143-169`); several labels/guides are English (`assist/AssistRole.kt:42-65`). | Role release and disabled-state recovery are missing. |
| Approval Fact | `Fact` fixes its label width to 84dp (`ui/screens/ApprovalCard.kt:204-209`). | Long translations and large fonts clip; both decision actions must remain. |
| Report reading | Loading collapses missing/unreadable/blank into one state and drops the first line (`ui/screens/Report.kt:22-35,65-67`). Success and failure share one color (`ui/screens/Report.kt:60-63`). | Content can disappear and failures look successful. |
| Report output | The tool creates an ASCII-only slug (`tools/ReportTool.kt:24-34`); Downloads strips non-ASCII (`ui/screens/Report.kt:47-56`). There is no index, period, or regenerate action. | Unicode titles are damaged and long reports lack navigation/regeneration. |
| HelperRoster | Load errors are raw text (`ui/screens/HelperRoster.kt:65-69`); search has no empty result or count (`ui/screens/HelperRoster.kt:62-89`); custom tags silently truncate at 24 (`ui/screens/HelperRoster.kt:154-158`). Preset keys are English (`data/Settings.kt:43`). | Audit Part 2.17 and the P2 helper findings remain. |
| Helper dismissal | Local dismissal cancels the helper job and marks the row stopped (`agent/AgentRuntime.kt:987-992`); remote dismissal also asks the computer to stop (`remote/RemoteSession.kt:717-723`). | This is not undoable; the UI must confirm “stop work and dismiss.” |

The shared plan supplies common error/empty/undo/i18n/semantics behavior plus B3 call/assistant/recording formatting and B4 helper confirmation. This plan consumes those contracts and does not reproduce them; the media player remains domain-owned because Shared Foundations lists it as a non-goal.

### 2. Goal and Non-Goals

#### Goal

- Deliver all Part 2.5, 2.9, and in-scope 2.17 outcomes and every listed P2 screen finding.
- Preserve existing instant-send, call, assistant, approval, and helper semantics while adding recovery and management controls.
- Keep storage bounded without silent deletion of untranscribed speech.
- Add exact unit/Compose/screenshot assertions for lifecycle, permissions, localization, destructive actions, and failures.

#### Coverage map

| Requirement | Owning tasks |
| --- | --- |
| Part 2.5 — recordings cannot be heard/managed | Tasks 1–5 |
| Part 2.9 — mic denial, call duration/stop, compact transcript | Tasks 6–8 |
| Part 2.17 — HelperRoster retry/detail; P2 Report load/feedback errors | Tasks 12–13 |
| P2 Recordings/Voice/LiveCall | Tasks 1–8 |
| P2 Assistant | Task 9 |
| P2 Approval Fact | Task 10 |
| P2 Report | Tasks 11–12 |
| P2 HelperRoster and helper dismissal | Tasks 13–14 |
| Localization, lifecycle, screenshots, and final gates | Task 15 plus each owning task |

#### Non-goals

- No Room schema change, data migration, new permission, dependency, media service, or background playback.
- No redesign of chat audio, TTS, ShareActivity playback, subscription runtimes, Wear, host, remote server code, or generated OpenUI.
- No change to assistant preference persistence, approval decision protocol, helper stop RPC, or the deliberate compact call layout.
- No fake undo for permanent file deletion, system assistant-role changes, or stopped external helper work.
- No implementation in this planning session.

### 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| 1 | Use one foreground-sheet `RecordingPlayer`, default speed 1x, speeds 1/1.25/1.5/2, 250ms polling, and no autoplay. | default — vetoable | Reuse autoplay chat `SoundCard`; add media3/background service | Existing private players have incompatible ownership and no focus/seek/speed contract. |
| 2 | Request `AUDIOFOCUS_GAIN` with media/speech attributes; pause on permanent, transient, or duckable loss; resume on gain only when the user did not stop; abandon/release deterministically. | judgment | Ignore focus; duck instead of pausing | This is the technical playback-lifecycle implementation of the audited recovery requirement and avoids talking over other apps. |
| 3 | Protect every blank-audio recording from automatic cleanup; a silent blank cancellation may be discarded immediately because it contains no recoverable speech. | default — vetoable | Delete all blank audio; keep every silent cancellation | Preserves the last recoverable take while avoiding meaningless silent files. |
| 4 | Replace silent pruning with a preflight cleanup plan and explicit irreversible confirmation. | default — vetoable | Keep automatic prune; offer undo after file deletion | File deletion cannot be honestly undone; untranscribed audio must never be auto-deleted. |
| 5 | Enforce 50 audio/500 notes/600 MiB with visible usage and a runtime byte ceiling that preserves the partial WAV. | default — vetoable | Preflight count checks only; silently trim during recording | A preflight alone cannot stop an existing below-cap recording from exceeding the byte cap. |
| 6 | Persist a renamed recording in `<id>.name`; allow 1–80 Unicode code points and reject controls/path separators. | default — vetoable | Add a Room column; add a JSON `name` field; rename IDs | A sidecar preserves sync identity and avoids any schema change; the numeric name bound is explicit. |
| 7 | Delete-audio keeps words and name; delete-recording removes WAV, JSON, and name. Both use confirmation and no undo; rename uses 10-second undo. | default — vetoable | One ambiguous Delete action; fake undo for files | The two destructive scopes have materially different data-loss effects. |
| 8 | Bound takes at 64 MiB each, 256 MiB pending PCM, and 20 queued/running/failed records. | default — vetoable | No cap; only terminal metadata cleanup | Numeric admission limits prevent a down link or repeated failures from growing storage without bound. |
| 9 | Age all terminal take metadata (`done`, `handed`, `failed`) after 24h; delete done/handed PCM immediately but retain failed PCM until cleanup so Retry still has audio; retry resets `acceptedAt`. | default — vetoable | Keep handed metadata forever; delete failed PCM before Retry | This fixes handed aging without breaking the existing failed-take retry path (`voice/Takes.kt:69-74,143-149`). |
| 10 | When take admission is full/too large, finish the dictation normally, keep its WAV, send the live caption, and show a localized notice. | default — vetoable | Block Send; drop the take silently | Preserves “Send never waits” and never loses the saved audio. |
| 11 | First mic denial offers Try again; permanent denial offers Open Settings using the existing app-details route. | default — vetoable | Relaunch permission forever; open Settings on every denial | Matches the Camera recovery pattern and Android rationale behavior. |
| 12 | Start call duration at `CallCore.begin`, including connecting; preserve it after end and reset on the next call. | default — vetoable | Start only at live audio | The user experiences the call from the moment its screen/control starts. |
| 13 | Stop speaking drops queued/current-turn audio and ignores late chunks until `turnComplete`, then permits the next turn. | judgment | Call `PlaybackQueue.interrupt()` only | A plain interrupt clears existing chunks but future chunks from the same turn could still play. |
| 14 | Compact question/approval mode keeps controls pinned and adds an accessible Show transcript toggle containing captions and latest reply. | default — vetoable | Always show captions; remove compact mode | Preserves the deliberate compact layout without hiding conversation context. |
| 15 | Assistant-role release opens system Settings and explains the external change; no in-app undo is offered because the app cannot clear/restore the role without a new role request flow. | evidence `assist/AssistRole.kt:11-39` | Fake one-tap undo; add a new permission/request flow | Android owns the role and the current code only opens Settings. |
| 16 | Report title uses the first H1, otherwise the first meaningful non-period line; only an actual H1 line is removed from the body. | default — vetoable | Always drop line one; require H1 | Prevents content loss in plain-text or metadata-first reports. |
| 17 | Report period is read from a `Period:`/`Reporting period:` line; absence is explicit, and Regenerate creates a new report through the agent. | default — vetoable | Require period in the tool schema; overwrite the existing file | No schema change is needed and old reports remain available for comparison. |
| 18 | Approval `Fact` stacks label above value and exposes one merged accessibility node; Approve and Decline remain unchanged. | judgment | Fixed 84dp; weighted two-column row | Stacking is robust for long translations and large font scales. |
| 19 | Helper preset English strings remain stable persisted keys; only their displayed labels are localized. Custom tags remain user-authored. | judgment | Persist translated tags; replace preset keys | Avoids breaking existing rosters and model instructions. |
| 20 | Helper tag input is not truncated: show `N/24`, disable Add above 24 or for a duplicate, and preserve the typed value. | default — vetoable | Silent `take(24)` | Users can see and correct the limit instead of losing text. |
| 21 | Consume Shared Foundations B4's visible confirmed helper Stop/Dismiss action; do not add a second dismissal UI or undo. | evidence `this file, Appendix A:560-600` | Reuse Stop; add swipe-back with undo | B4 owns the confirmation safeguard; this workstream verifies the existing runtime effects. |
| 22 | Keep call transcript merging at 40 entries and existing helper/model/list bounds; no new pagination dependency. | evidence `voice/CallCore.kt:108-113`; `ui/screens/HelperRoster.kt:33,69-89` | Unbounded transcript/model list; add Paging3 | Existing bounds are sufficient for these screens and avoid dependency growth. |
| 23 | Queued/running takes older than 24h become `failed` with a localized stale reason and `acceptedAt = now`; their PCM remains retryable for another 24h. | default — vetoable | Leave stale active takes queued forever; delete them immediately | Active state becomes age-bounded without destroying the only audio needed for Retry. |
| 24 | Warn at 80% of any recording cap: 40 audio files, 400 notes, or 480 MiB; warning offers cleanup but deletes nothing itself. | default — vetoable | Warn only at the cap; silently continue below it | A visible early warning gives the user time to transcribe or delete before dictation is blocked. |

### 4. Architecture

```mermaid
flowchart TD
    SF[Shared Foundations] --> REC[Recordings policy + player]
    SF --> VOICE[Voice permission + call controls]
    SF --> ASSIST[Assistant + Approval]
    SF --> REPORT[Report document + screen]
    SF --> HELP[HelperRoster + dismissal]
    REC --> RS[RecordingsScreen]
    TAKES[TakeQueue policy] --> RS
    REC --> HUB[DictationHub preflight/runtime cap]
    TAKES --> HUB
    VOICE --> CALL[CallScreen + MainActivity]
    CALL --> LOG[Call rows + localized live parts]
    REPORT --> MAIN[MainActivity regenerate route]
    HELP --> RUNTIME[Existing local/remote helper stop]
```

- `voice/` owns durable recording/take policy and call state; `ui/` owns Compose state and accessible presentation.
- `RecordingPlayerController` is testable without Android media and owns one backend/focus pair per sheet.
- `ReportDocument` is a pure parser; `ReportScreen` only renders load results and user actions.
- Existing runtime/remote cancellation paths remain unchanged; Shared Foundations B4 adds the confirmation gate, and Task 14 verifies the domain wiring.

### 5. Contracts

| Contract | Exact shape used by this plan |
| --- | --- |
| Playback | `enum class PlaybackSpeed(val rate: Float)` with `NORMAL(1f)`, `ONE_AND_QUARTER(1.25f)`, `ONE_AND_HALF(1.5f)`, `DOUBLE(2f)`; `enum class RecordingPlaybackStatus { IDLE, PREPARING, READY, PLAYING, PAUSED, COMPLETED, ERROR }`; `enum class RecordingPlaybackError { MISSING, CORRUPT, FOCUS_DENIED, PLAYBACK_FAILED }`; `RecordingPlaybackState(status, positionMs, durationMs, speed, error)`; `RecordingPlayerController(scope, backend, focus, pollMs = 250)`. |
| Player backend | `prepare(file: File, events: RecordingPlayerEvents)`, `start()`, `pause()`, `seekTo(Long)`, `setSpeed(Float)`, `currentPositionMs(): Long`, `durationMs(): Long`, `release()`; `RecordingPlayerEvents.onPrepared(durationMs: Long)`, `onCompletion()`, `onError(error: RecordingPlaybackError)`. |
| Audio focus | `RecordingAudioFocus.request(listener: AudioManager.OnAudioFocusChangeListener): Int` and `abandon()`; controller methods `suspend load(file: File?)`, `toggle()`, `seekTo(Long)`, `setSpeed(PlaybackSpeed)`, `stop()`, `release()`, `onFocusChange(Int)`, `onBecomingNoisy()`, plus `resumeOnFocusGain: Boolean` set only when a focus loss (not the user) paused playback. |
| Recording metadata | Append runtime-only `SavedDictation.name: String = ""` after `syncedState`; `DictationFolder.rename(id, name): SavedDictation`, `deleteAudio(id): Boolean`, `forget(id): Boolean`, `usage(): RecordingUsage`. |
| Recording storage | `RecordingUsage(audioCount, noteCount, audioBytes)`; `RecordingCleanupPlan(audioIds, recordingIds, reclaimableBytes)`; `RecordingStorageDecision { Ready, NeedsCleanup(plan), Blocked(reason) }`; `RecordingStorageBlock { AUDIO_COUNT, NOTE_COUNT, AUDIO_BYTES, PROTECTED_AUDIO }`; `preflight(extraAudio = 1, extraNotes = 1)`; `applyCleanup(plan): RecordingUsage`. |
| Dictation start | `DictationHub.start(...): DictationStart` with `Started`, `NeedsCleanup(plan)`, `Blocked(reason)`, `Failed`; a `sealed interface DictationHubEvent { data object StorageFull; data object TakeQueueFull }` published on `DictationHub.events: MutableSharedFlow<DictationHubEvent>(replay = 0, extraBufferCapacity = 4)`, collected once in `MainActivity`, which renders each as a localized `AppNotice` and holds no new persisted state. |
| Tape ceiling | `DictationTape(file, maxDataBytes = Long.MAX_VALUE, onLimit: () -> Unit = {})`; append clamps to remaining bytes, seals a valid WAV, and invokes `onLimit` once. |
| Takes | `TakeAdmission { ALLOWED, TOO_LARGE, COUNT_LIMIT, BYTE_LIMIT }`; `TakeQueue.admission(pcmBytes): TakeAdmission`; `TakeQueueUsage(pendingCount, pendingBytes, oldestPendingAgeMs)`; `TakeTidyResult(removedMetadata, removedAudio, failedIds)`; `TakeQueue(dir, delete: (File) -> Boolean = { it.delete() })`; `tidy(now, keepMs): TakeTidyResult`; `TakeFlow.admission/usage` and `tidyProblems: StateFlow<List<String>>`. |
| Mic recovery | `MicRecoveryAction { NONE, ASK, SETTINGS }`; `micRecovery(granted, asked, rationale): MicRecoveryAction`; `MicRecoverySheet` consumes shared `ErrorState` and existing `Background.openAppDetails`. |
| Call | Append `CallState.startedAt: Long = 0` after `route`; `CallState.elapsedMs(now: Long): Long`; `CallCore.begin(now: Long = System.currentTimeMillis())`; `CallController.stopSpeaking()`; `LiveSession.stopSpeaking()`; `PlaybackQueue.stopTurn()`; append `CallScreen(..., onStopSpeaking: () -> Unit = {})` after `onRoute`. |
| Call presentation | Consume Shared Foundations B3 `CallCore.CallTitle(seconds, messages)` and composable `LiveCallParts.title`/localized hand-off copy; this workstream adds only `CallCore.plainError(raw: String, context: Context? = null): String`, transcript toggle state, and non-clickable detail-free `CallLogRow`. |
| Assistant | Consume B3 assistant Live keys; add `AssistRole.line(held, context: Context? = null)`, `guide(..., context: Context? = null)`, `releaseSettingsIntents(context)`, `openReleaseSettings(context): Boolean`, and `LiveTurnTaking(enabled, disabledReason: String? = null)`. |
| Report parsing | `ReportDocument(title: String, period: String?, intro: String, sections: List<ReportSection>, body: String, wordCount: Int)`; `ReportSection(id: String, heading: String, level: Int, markdown: String)`; `ReportDocument.parse(text: String, fallbackTitle: String): ReportDocument`; `reportSlug(title: String): String`; `reportDownloadName(title: String): String`. |
| Report screen | `ReportLoadResult { Ready(file: File, text: String), Missing(file: File), Unreadable(file: File, reason: String) }`; `enum ReportOperation { SAVE, SHARE }`; `ReportFeedback { Success(operation), Error(operation, message, detail) }`; `ReportScreen(path: String, onBack: () -> Unit, onRegenerate: (String) -> Unit = {})`. |
| Helpers | Append `onRetry: () -> Unit = {}` after `kept` in `HelperRosterSheet`; `helperPresetLabel(context: Context, tag: String): String`; consume B4's confirmed helper Stop/Dismiss action without a new `HelperSheet` API. |

All common UI contracts are imported from Shared Foundations; their signatures are deliberately not redefined here.

### 6. Data Flow

1. **Open Recordings:** load rows and usage on `Loads.io`; render shared loading/error/empty states; opening a row creates exactly one player; dismissing the sheet disposes it.
2. **Manage a recording:** rename writes the sidecar and offers 10-second undo; share grants a read URI; delete-audio/delete-recording wait for `ConfirmSheet`, run off-main, report failure, then refresh usage.
3. **Start dictation:** `DictationHub.start` runs preflight. Ready starts immediately; NeedsCleanup shows counts and irreversible scope; Blocked routes to Recordings. Cleanup is confirmed and rerun before start.
4. **Record to the byte ceiling:** `DictationTape` clamps the final PCM chunk, seals the WAV, publishes `DictationHubEvent.StorageFull`, stops the mic, finishes transcription, and marks the preserved take `storage_full`.
5. **Cancel:** speech or words means keep; blank and no speech means delete the just-created silent take. The row labels retained cancelled audio explicitly.
6. **Instant send:** capacity is checked before hand-off. Accepted PCM is queued durably; done/handed PCM is removed immediately; failed PCM remains for Retry; all terminal JSON ages after 24h; resume first cancels stale active jobs, tidies queued/running older than 24h into failed with a fresh retention window, publishes tidy failures, and only then submits eligible queued/running takes.
7. **Call:** `begin` records start time; the screen ticks once per second; Stop speaking suppresses the current playback turn; Back asks for confirmation; compact cards expose transcript on demand.
8. **Assistant:** platform role state refreshes on resume; release/try/open actions have distinct outcomes; dependent switches explain why they are disabled.
9. **Report:** load off-main into Ready/Missing/Unreadable; parse title/period/sections; index scrolls stable sections; save/share/regenerate preserve typed feedback and old content.
10. **Helper roster/dismissal:** model errors use retry/detail; roster edits remain saveable; live-helper dismissal is confirmed before invoking existing local/remote cancellation.

### 7. Integrations and Dependencies

- **Shared Foundations:** prerequisite for `ErrorState`/`EmptyState.action`, safe `AppNotice`, `ConfirmSheet`, `humanSize`, `rec_duration_*`, `CallCore.CallTitle`, composable `LiveCallParts.title`, assistant Live keys, and B4 helper confirmation (`this file, Appendix A:144-190,383-384,600-700`). Do not begin dependent screen work until B1–B4 are integrated.
- **Android MediaPlayer:** create on the main Looper, set `AudioAttributes` before `prepareAsync`, handle prepared/completion/error, seek and playback params, and release explicitly. Official reference: <https://developer.android.com/reference/kotlin/android/media/MediaPlayer>.
- **Audio focus:** `AudioFocusRequest.Builder(AUDIOFOCUS_GAIN)` with `USAGE_MEDIA`/`CONTENT_TYPE_SPEECH`; start only on grant; pause on loss variants; abandon on stop/completion/error/release. Official guide: <https://developer.android.com/media/optimize/audio-focus>.
- **Noisy route:** register `ACTION_AUDIO_BECOMING_NOISY` while playback owns focus and unregister with focus/player disposal; pause rather than auto-resume.
- **FileProvider:** reuse authority `<packageName>.files`; share WAV with `audio/wav` and `FLAG_GRANT_READ_URI_PERMISSION` (`app/src/main/AndroidManifest.xml:66-67`; `app/src/main/res/xml/file_paths.xml:3`).
- **MediaStore Downloads:** keep the existing no-storage-permission save path (`ui/screens/Report.kt:47-56`), with a Unicode-safe display name.
- **RoleManager/Settings:** assistant role remains externally managed (`assist/AssistRole.kt:17-39`); no new role permission.
- **Existing helper runtime:** local cancellation (`agent/AgentRuntime.kt:987-992`) and remote stop (`remote/RemoteSession.kt:694-723`) are invoked only after confirmation.
- **No new libraries:** platform media/focus APIs only; no media3, Paging3, or test dependency.
- **Rollout/rollback:** validate first with the side-by-side `.test` build, then use the existing signed release path; there is no server rollout. Roll back by stopping use of the new surface and shipping a forward fix, never by a destructive data fallback or a different signing key.

### 8. Business Rules

- A recording with blank text is protected from automatic audio deletion unless cancellation proves both blank text and no speech.
- A new dictation never starts by silently deleting user work; cleanup names the exact number of audio-only and whole-recording deletions.
- The byte cap includes WAV headers; a partial recording is valid and recoverable at the ceiling. Usage warns at 40 audio/400 notes/480 MiB and offers cleanup without deleting anything.
- Rename changes display metadata only; recording ID, sync identity, transcript, and audio remain unchanged.
- Delete-audio never deletes words; delete-recording deletes both; neither offers undo.
- Take duplicate IDs remain idempotent; admission checks happen before any PCM/JSON write.
- Terminal take states are `done`, `handed`, and `failed`; all lose JSON after 24h. Done/handed lose PCM immediately; failed keeps PCM until its 24h cleanup so Retry still has audio. Queued/running older than 24h become retryable failed takes with a fresh 24h retention window.
- Permanent mic denial never relaunches the system prompt; Settings is the recovery action.
- A call Back confirmation never calls End until confirmed; End itself remains direct.
- Stop speaking does not end the call and does not resume after focus gain unless playback was interrupted by focus rather than stopped by the user.
- Compact call mode may hide captions initially but must expose them and the latest reply through an accessible toggle.
- Assistant role release is external and non-undoable in-app; preference toggles remain persisted and reversible.
- Approval always preserves both Approve and Decline; no fixed-width fact label may clip.
- Report parsing never removes a non-H1 first line; missing, unreadable, and empty are distinct states.
- Helper tags are 1–24 Unicode code points after trim, compared case-insensitively for duplicates; both the counter and limit use code-point count, and input is never silently truncated.
- Dismissing a live helper means stop local work, request remote stop, and hide the row; no restart/undo is promised.

### 9. Error Handling

| Failure | Required behavior |
| --- | --- |
| Missing/corrupt recording | Inline player error with Retry; preserve row and words; no crash or silent empty player. |
| Focus request denied | Do not start; show recoverable playback error and allow Retry. |
| Focus loss/transient/duck | Pause; resume on gain only if `resumeOnFocusGain`; user stop clears it. |
| Player callback after disposal | Ignore callbacks; release is idempotent; no state update to a dead sheet. |
| Folder/list/usage read failure | Shared `ErrorState` with Retry and Detail; never render a false empty list. |
| Rename/delete/share failure | Keep sheet open, show shared error with Retry/Detail, refresh actual disk state; no success notice. |
| Cleanup partial failure | Report that cleanup is incomplete, refresh usage, and require a new preflight; never claim Ready. |
| Runtime storage ceiling | Seal partial WAV, stop mic, emit localized notice, mark `storage_full`; never delete another take to continue. |
| Take queue full/too large | Keep dictation audio, finish normally, send live caption, show localized notice. |
| Terminal tidy/delete failure | Surface failure to the queue owner; retry on next resume; do not age records falsely. |
| Permanent mic denial | Open app Settings; preserve draft/call state; no permission relaunch loop. |
| Call playback stop | Flush current audio and suppress late current-turn chunks; call remains active. |
| Assistant Settings unavailable | Shared error with Retry and manual route; role state remains unchanged. |
| Report missing/unreadable/blank | Distinct shared error/empty state; Retry reloads; share/save disabled until Ready. |
| Report save/share failure | Typed error feedback with Retry for the same operation and Detail; success uses distinct styling. |
| Helper model load failure | Shared `ErrorState` with Retry/Detail; the current roster remains saveable, while model rows return after a successful reload. |
| Helper dismissal | Confirm before side effects; if remote stop cannot be reached, do not claim external work was undone or restarted. |

### 10. Security

- Share only the selected recording/report through FileProvider with read permission; never expose raw `filesDir` paths in chooser metadata.
- Validate rename/tag/title inputs; reject path separators/control characters and keep all files under their existing app-owned directories.
- Keep API keys, pairing material, helper payloads, and transcript content out of logs; log operation IDs/state only.
- Do not add permissions or exported entry points; app-details intents target this package, while system voice/default-app Settings intents carry no app data.
- Preserve app sandboxing and existing remote approval/helper authorization; UI confirmation does not broaden tool authority.
- Treat report/helper/provider errors as untrusted display text; never execute them as markdown commands or shell input.

### 11. Performance

- One player and one 250ms poll per open recording sheet; no polling while paused/idle or after disposal.
- Compute recording/take usage in the same off-main refresh path as list loading; no per-row disk probes in composition.
- Keep `CallCore.merge` at 40 entries and helper roster at six visible selections; filter/search existing model lists with stable keys.
- Parse reports once per text/retry key; render sections as stable lazy items rather than one monolithic scroll body.
- Use `Dispatchers.IO` for file reads/writes/deletes and `Loads.io` for Compose loaders; media preparation remains asynchronous.
- No N+1 remote calls: helper dismissal uses the existing single stop path; report regeneration creates one agent turn.

### 12. Observability

- Emit user-visible outcomes for rename, deletion scope, cleanup, storage stop, queue admission failure, playback failure, permission recovery, report save/share, and helper dismissal.
- Add concise Logcat tags for player prepare/error/release, recording cleanup counts, take admission/tidy counts, call stop-speaking, and report parse/load failures; do not log transcripts, keys, or full error payloads.
- Tests assert semantic announcements and recovery actions, not only screenshots.
- Device QA records lifecycle route, focus change, permission state, persisted files, and resulting UI state for the P0 flows.

### 13. Migrations

None. Room schema version, tables, DAOs, and schema JSON remain unchanged. Recording names are optional `<id>.name` files; absent sidecars fall back to the existing localized date label. Existing WAV/JSON takes and dictations remain readable, and existing retry `acceptedAt` values provide the 24-hour aging basis.

### 14. Implementation Steps

#### Task 1: Lifecycle-owned recording player

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/ui/RecordingPlayer.kt`
- Create: `app/src/test/java/com/past9/phoneaos/RecordingPlayerTest.kt`
- Modify: `app/src/main/res/values/strings_more.xml` and matching `values-*/strings_more.xml`

**Interfaces:**
- Produces: `PlaybackSpeed`, `RecordingPlaybackState`, `RecordingPlayerBackend`, `RecordingPlayerEvents`, `RecordingAudioFocus`, `RecordingPlayerController`, and `@Composable RecordingPlayer(file: File?, title: String, onRetry: () -> Unit)`.

- **What:** Add the reusable private player with focus, seek, speed, progress, corrupt-file recovery, and deterministic release.
- **Where:** The new player/controller and its focused unit test; localized player labels in resources.
- **How:** Wrap platform MediaPlayer behind the backend; request media/speech focus only on user play; poll every 250ms while playing; release and abandon on stop/complete/error/dismiss/lifecycle stop; register becoming-noisy only while focus is held; test pure policy with fakes and Compose disposal with Robolectric.
- **Why:** The sheet needs full playback without adopting chat autoplay or adding a background media dependency.
- **Dependencies/Impacts:** Shared Foundations semantics/i18n contracts, gated as stated in Global Constraints; audio controls are domain-owned because B1–B4 exclude media players. Task 5 consumes this component; no chat/TTS/ShareActivity behavior changes.
- **Validation:** `RecordingPlayerTest` passes, including focus/noisy-route/release/seek/speed/corrupt/missing/no-autoplay and Compose lifecycle assertions.

- [ ] **Step 1: Write failing tests** — Assert load/prepared leaves `status == READY` and `backend.startCalls == 0`; play without focus starts zero times; granted focus starts once; permanent/transient/duck loss pause; gain resumes only after focus interruption; user pause prevents gain resume; `onBecomingNoisy()` pauses, abandons focus, and prevents automatic gain resume; seek clamps to `0..durationMs`; all four speeds call `setSpeed` with exactly `1f/1.25f/1.5f/2f`; polling advances at 250ms, not 249ms; missing/corrupt input becomes `ERROR` and releases; completion releases; replay reloads; repeated release is harmless; removing `RecordingPlayer` from composition or moving its host to STOP releases the backend, abandons focus, unregisters the noisy receiver, and ignores a late prepared callback.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*RecordingPlayerTest*"`; expected: compile/test failure because the controller does not exist.
- [ ] **Step 3: Implement the player** — Create the exact interfaces in §5, use `AudioAttributes.USAGE_MEDIA`/`CONTENT_TYPE_SPEECH` and `AUDIOFOCUS_GAIN`, and map errors to localized UI rather than raw exceptions.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all player tests pass.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/ui/RecordingPlayer.kt app/src/test/java/com/past9/phoneaos/RecordingPlayerTest.kt app/src/main/res && git commit -m "Voice: add lifecycle-safe recording playback"`.

#### Task 2: Recording metadata, deletion scopes, and cancellation semantics

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/voice/Recordings.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/voice/LongDictation.kt:384-390`
- Test: `app/src/test/java/com/past9/phoneaos/DraftSafeTest.kt:208-313`
- Modify: cancelled-state copy only in `app/src/main/res/values/` and `values-*/` (B3 owns `rec_duration_long`/`rec_duration_short`)

**Interfaces:**
- Consumes: existing `SavedDictation`, `DictationFolder`, `DictationTape`, `Quiet.hasSpeech`.
- Produces: runtime `SavedDictation.name`, `rename`, `deleteAudio`, `forget(): Boolean`, and `RecordingRetention.discardSilentCancellation(text: String, hasSpeech: Boolean): Boolean`.

- **What:** Add safe rename persistence, separate irreversible deletion scopes, and correct retained/silent cancellation behavior.
- **Where:** Dictation folder and hub cancellation, with pure/file tests in `DraftSafeTest`.
- **How:** Read/write `<id>.name` atomically; preserve name through `note`/`synced`; return deletion success instead of swallowing it; on cancel, keep speech or words and discard only blank/no-speech takes.
- **Why:** Recording management must not change sync IDs or Room, and cancelled blank audio must be labeled honestly.
- **Dependencies/Impacts:** Task 5 consumes these methods. Existing `forget` test callers remain source-compatible because ignoring a Boolean return is valid Kotlin.
- **Validation:** `DraftSafeTest` proves Unicode rename round-trip, validation, deletion scope/failure, and all cancellation branches.

- [ ] **Step 1: Write failing tests** — Assert `rename("t", "Reunião de 15 min")` survives a new `DictationFolder` and preserves id/text/audio; blank, 81-code-point, control, `/`, and `\\` names are rejected; `deleteAudio("t")` removes only WAV; `forget("t")` removes WAV/JSON/name; failed deletion returns false; blank/no-speech cancellation discards the take; blank/with-speech and nonblank/no-speech cancellation keep it; legacy rows have blank `name`.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*DraftSafeTest*"`; expected: new assertions fail against current `forget()`/`cancel()` behavior.
- [ ] **Step 3: Implement metadata and retention** — Add the sidecar and Boolean delete results; make `cancel()` flush the cancelled note before deciding retention; add explicit localized `cancelled — audio kept` state before blank-audio fallback.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all DraftSafe tests pass with no legacy-data regression.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/voice/Recordings.kt app/src/main/java/com/past9/phoneaos/voice/LongDictation.kt app/src/test/java/com/past9/phoneaos/DraftSafeTest.kt app/src/main/res && git commit -m "Voice: make recording metadata and cancellation explicit"`.

#### Task 3: Bounded recording storage and preflight cleanup

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/voice/Recordings.kt:93-107`
- Modify: `app/src/main/java/com/past9/phoneaos/voice/DictationTape.kt:13-48`
- Modify: `app/src/main/java/com/past9/phoneaos/voice/LongDictation.kt:264-421`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:473-506`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Recordings.kt` (storage cleanup sheet and `storage_full` row label; `ui/screens/Voice.kt` holds no dictation surface)
- Test: `app/src/test/java/com/past9/phoneaos/DraftSafeTest.kt`
- Modify: storage/cleanup resources in `app/src/main/res/values/` and `values-*/`

**Interfaces:**
- Produces: `RecordingUsage`, `RecordingCleanupPlan`, `RecordingStorageDecision`, `RecordingStorageBlock`, `preflight`, `applyCleanup`, `DictationStart`, and `DictationHubEvent` on `DictationHub.events`.
- Consumes: Task 2 deletion/retention methods; shared `ConfirmSheet`, `ErrorState`, and `EmptyState`.

- **What:** Replace silent prune with visible cleanup and enforce the byte cap during capture without deleting untranscribed audio.
- **Where:** Folder policy, tape append, dictation hub, MainActivity start path, and a storage recovery sheet.
- **How:** Plan minimal oldest-first cleanup with one extra audio/note slot; protect blank audio; block when cleanup cannot satisfy caps; confirm exact irreversible scope; clamp the active tape to remaining bytes; invoke `onLimit` once from the append thread, marshal it to the hub's main handler, set a `storageLimited` flag consulted by `noteState`, stop/finalize, and publish `DictationHubEvent.StorageFull` on `DictationHub.events` so MainActivity shows the localized notice; delete the now-unused `DictationFolder.prune()` so no silent path remains; add a localized `storage_full` branch to the recordings `stateLine`.
- **Why:** Count-only pruning is already unsound, and a preflight alone cannot guarantee a 600 MiB ceiling.
- **Dependencies/Impacts:** Task 2. MainActivity must handle all `DictationStart` branches; Task 5 displays usage/cleanup entry.
- **Validation:** `DraftSafeTest` pins caps, protected blanks, blocked cleanup, partial failures, and exact tape clamping.

- [ ] **Step 1: Write failing tests** — Assert 50 audio files plan the oldest transcribed audio, never an older blank one; 501 notes plan whole-recording deletion; `600 MiB + 1` requires enough oldest transcribed audio; `preflight(extraAudio = 1, extraNotes = 1)` is not Ready at a cap; a sole protected blank yields `Blocked(PROTECTED_AUDIO)`; `applyCleanup` failure throws and does not report Ready; `DictationTape(maxDataBytes = 100)` appending 150 bytes yields exactly 100 data bytes, a valid sealed header, and one limit callback.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*DraftSafeTest*"`; expected: cap/protection/tape-limit assertions fail.
- [ ] **Step 3: Implement storage policy** — Remove silent `prune()` from the start path and delete the method; add the §5 contracts; compute available data bytes as `600 MiB - other WAV bytes - HEADER`; publish `DictationHubEvent.StorageFull`, stop/finalize the active take, and persist `storage_full` with a localized `stateLine` label.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all storage tests pass, including legacy `pruningDropsOldAudioButKeepsTheWords` updated to the explicit cleanup API.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/voice/Recordings.kt app/src/main/java/com/past9/phoneaos/voice/DictationTape.kt app/src/main/java/com/past9/phoneaos/voice/LongDictation.kt app/src/main/java/com/past9/phoneaos/MainActivity.kt app/src/main/java/com/past9/phoneaos/ui/screens/Recordings.kt app/src/test/java/com/past9/phoneaos/DraftSafeTest.kt app/src/main/res && git commit -m "Voice: bound recording storage without silent data loss"`.

#### Task 4: Instant-send queue bounds and 24-hour terminal cleanup

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/voice/Takes.kt:40-94,137-154`
- Modify: `app/src/main/java/com/past9/phoneaos/voice/TakesApp.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/voice/LongDictation.kt:366-381`
- Test: `app/src/test/java/com/past9/phoneaos/TakesTest.kt`
- Modify: `docs/dictation-whole-audio.md:39-61`

**Interfaces:**
- Produces: `MAX_TAKE_BYTES = 64 MiB`, `MAX_QUEUE_BYTES = 256 MiB`, `MAX_PENDING_TAKES = 20`, `MAX_PENDING_AGE_MS = 24h`, `TakeAdmission`, `TakeQueueUsage`, `TakeTidyResult`, `admission`, `usage`, `tidyProblems`, and `TakeFlow.admission/usage`.
- Consumes: existing `TakeQueue`, `TakeFlow`, `TakeEnv`, and retry behavior; Task 3's `DictationHubEvent.TakeQueueFull` channel.

- **What:** Bound pending/failed PCM and records, age handed metadata, and expose queue usage.
- **Where:** Queue policy/flow, hand-off admission, tests, and the stale queue documentation.
- **How:** Check duplicate ID first, then admission before writes; count queued/running/failed records and their PCM; delete done/handed PCM immediately; retain failed PCM for Retry; delete all terminal JSON only after `now - acceptedAt > 24h`; return failed delete IDs instead of swallowing them; in `resume`, cancel stale active jobs before tidy, convert stale queued/running to failed with `acceptedAt = now`, replace `tidyProblems` with the latest result (empty after success), and then submit eligible work.
- **Why:** The current queue can grow indefinitely while handed metadata never expires, and deleting failed PCM would break Retry.
- **Dependencies/Impacts:** Task 3 storage notices; Task 5 displays queue usage. A full queue follows Decision 10 and does not block Send.
- **Validation:** `TakesTest` proves exact boundaries, active/failed 24-hour aging, retry renewal, done/handed PCM deletion, failed-PCM retention, and no premature queued/running data loss.

- [ ] **Step 1: Write failing tests** — Assert `admission(64 MiB)` is allowed when empty and `64 MiB + 1` is `TOO_LARGE`; projected `256 MiB` is allowed and `256 MiB + 1` is `BYTE_LIMIT`; the 21st pending/failed record is `COUNT_LIMIT`; done/handed PCM is deleted immediately while failed PCM remains for Retry; at exactly 24h terminal JSON remains and at 24h + 1ms handed/done/failed JSON and failed PCM are removed; queued/running younger than 24h remain untouched; queued/running at 24h + 1ms become failed with `acceptedAt = now` and keep PCM; a hung active job older than 24h is cancelled before tidy and cannot overwrite the failed state afterward; an injected delete failure appears in `TakeTidyResult.failedIds` and `TakeFlow.tidyProblems`; retry refreshes `acceptedAt`; duplicate IDs still return false without a second write.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*TakesTest*"`; expected: new bounds/aging assertions fail; distinguish the five known environmental baseline failures from new failures.
- [ ] **Step 3: Implement admission and tidy** — Add the constants/contracts and injectable delete result; include handed in terminal JSON cleanup; retain failed PCM; cancel stale active jobs before aging them into failed with a fresh `acceptedAt`; publish tidy failures and usage; check admission before `DictationHub.handOff()` stops the mic; rejected hand-off finishes normally, publishes `DictationHubEvent.TakeQueueFull`, and MainActivity shows the localized notice.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all new queue tests pass and no new failing class appears beyond baseline.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/voice/Takes.kt app/src/main/java/com/past9/phoneaos/voice/TakesApp.kt app/src/main/java/com/past9/phoneaos/voice/LongDictation.kt app/src/test/java/com/past9/phoneaos/TakesTest.kt docs/dictation-whole-audio.md && git commit -m "Voice: bound and age the instant-send take queue"`.

#### Task 5: Recordings screen playback, management, usage, and errors

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Recordings.kt`
- Create: `app/src/main/java/com/past9/phoneaos/share/RecordingShare.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt` recordings route/callbacks
- Test: `app/src/test/java/com/past9/phoneaos/DraftScreensTest.kt`
- Test: `app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt:193-215`
- Modify: only missing recording action/state/copy resources in `app/src/main/res/values/` and `values-*/`; reuse B3 duration/size keys and shared Copy/Share/Retry/Details/Undo/Dismiss keys

**Interfaces:**
- Consumes: Task 1 `RecordingPlayer`; Task 2 rename/delete/share data; Task 3 usage/cleanup; Task 4 `TakeFlow.usage/tidyProblems`; shared states/undo/confirmation/semantics; B3 `humanSize` and recording-duration resources.
- Produces: `RecordingsScreen(boxKey, onBack, onOpenComposer: () -> Unit = {})`, `recordingShareIntent(context, dictation): Intent`, and `@Composable TakeQueueStatus(usage: TakeQueueUsage, problems: List<String>, onRetry: () -> Unit)`.

- **What:** Turn the sheet into a complete recording workspace while preserving Insert/Copy/Transcribe.
- **Where:** Recordings list/sheet, a small FileProvider share helper, MainActivity wiring, and Compose/screenshot tests.
- **How:** Load rows/usage/take usage off-main with typed error state; one player per open sheet; add rename/share/delete actions; show exact caps and counts; render take tidy failures through shared `ErrorState` with Retry; wire the empty-state action to Chat without auto-starting the mic; confirm irreversible scopes; use 10-second undo only for rename.
- **Why:** This is the user-facing completion of Part 2.5 and the visible storage contract.
- **Dependencies/Impacts:** Tasks 1–4 and Shared Foundations. No changes to composer insertion or transcription behavior.
- **Validation:** `DraftScreensTest` and `AuditShotsTest` prove controls, semantics, confirmations, usage, share intent, errors, and light/dark screenshots.

- [ ] **Step 1: Write failing tests** — Assert an opened done recording shows Play, elapsed/total, all four speed choices, Share, Rename, Delete audio, and Delete recording while retaining Insert/Copy/Transcribe; cancelled speech-blank says “Cancelled — audio kept”; usage renders exact audio/note/byte counts and caps and warns at exactly 40 audio, 400 notes, or 480 MiB without deleting; queue usage appears when nonzero and `TakeQueueStatus` exposes tidy problems with Retry/Detail; load failure exposes Retry/Detail; empty state offers the open-composer callback; delete audio confirmation says words remain/no undo; delete recording says audio and words are permanent; no callback fires before confirmation; a `storage_full` row shows its own localized line instead of no state line or the blank-audio wording, and the cleanup sheet is reachable from the usage warning; rename posts a 10,000ms Undo notice restoring the old name; share uses authority `<package>.files`, `audio/wav`, and read permission.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*DraftScreensTest*" --tests "*AuditShotsTest*"`; expected: new semantics/action assertions fail.
- [ ] **Step 3: Implement the workspace** — Add typed load state and off-main mutations; render shared states; keep player ownership inside the sheet; replace local duration/byte formatting with B3 `rec_duration_*`/`humanSize`; add rename/delete sheets and FileProvider chooser; refresh real disk state after every mutation.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: behavior tests pass and Roborazzi records updated light/dark `a10`–`a12` and design shots.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/ui/screens/Recordings.kt app/src/main/java/com/past9/phoneaos/share/RecordingShare.kt app/src/main/java/com/past9/phoneaos/MainActivity.kt app/src/test/java/com/past9/phoneaos/DraftScreensTest.kt app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt app/src/main/res && git commit -m "Voice: complete the recordings workspace"`.

#### Task 6: Microphone recovery and system-voice Settings route

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/voice/MicRecovery.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Voice.kt:136-150,210-249`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:430-434,497-506`
- Test: `app/src/test/java/com/past9/phoneaos/CallShotsTest.kt`
- Test: `app/src/test/java/com/past9/phoneaos/DraftScreensTest.kt`
- Modify: mic recovery resources in `app/src/main/res/values/` and `values-*/`

**Interfaces:**
- Produces: `MicRecoveryAction`, `micRecovery(granted, asked, rationale)`, `MicRecoverySheet`, and append `VoiceActions.openSystemVoiceSettings: () -> Boolean = { false }` after `setAutoPlay`.
- Consumes: `Background.openAppDetails` (`system/Background.kt:74`), Android `Settings.ACTION_TEXT_TO_SPEECH_SETTINGS`, and shared `ErrorState`.

- **What:** Replace repeated permission prompts with first-denial retry/permanent-denial Settings, and expose the system TTS Settings route instead of hiding voice choice.
- **Where:** Pure policy, call screen, Voice sheet, MainActivity call/dictation launchers, and recovery sheets.
- **How:** Track whether permission was asked and whether rationale should be shown; resolve the Activity from Context for `ActivityCompat.shouldShowRequestPermissionRationale` outside composition; route call and dictation denials to one sheet; preserve draft/call state; recheck on resume without auto-starting the mic; for system TTS show localized explanatory copy and an Open system voice settings action.
- **Why:** Permanent denial is a dead end, and system-provider users currently cannot find the phone-wide voice setting.
- **Dependencies/Impacts:** Shared Foundations error semantics. Task 7 reuses the call screen error area; no manifest permission change.
- **Validation:** Policy unit assertions plus Compose tests prove Settings intent, Retry, state preservation, and the system-voice route.

- [ ] **Step 1: Write failing tests** — Assert `micRecovery(true, …) == NONE`; not-asked denial is `ASK`; denied with rationale is `ASK`; denied after ask without rationale is `SETTINGS`; a permanent-denial call screen displays Open Settings and does not relaunch permission; tapping it starts `ACTION_APPLICATION_DETAILS_SETTINGS` for this package; first denial retains Retry; dictation denial leaves the composer draft unchanged; `VoiceSheet` with `ttsProvider = "system"` shows the phone-voice explanation and Open system voice settings, invokes the callback once, and offers Retry if opening Settings returns false.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*CallShotsTest*" --tests "*DraftScreensTest*"`; expected: Settings/recovery assertions fail.
- [ ] **Step 3: Implement recovery** — Add the pure policy and shared-error sheet; update both MainActivity launchers and `CallScreen.again`; use the existing app-details Settings route; add the system-TTS explanation/action and wire `ACTION_TEXT_TO_SPEECH_SETTINGS` from MainActivity with localized copy.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all permission/recovery tests pass.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/voice/MicRecovery.kt app/src/main/java/com/past9/phoneaos/ui/screens/Voice.kt app/src/main/java/com/past9/phoneaos/MainActivity.kt app/src/test/java/com/past9/phoneaos/CallShotsTest.kt app/src/test/java/com/past9/phoneaos/DraftScreensTest.kt app/src/main/res && git commit -m "Voice: recover microphone and system voice settings"`.

#### Task 7: Call duration, Stop speaking, and confirmed Back

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/voice/CallCore.kt:7-24,36-41`
- Modify: `app/src/main/java/com/past9/phoneaos/voice/CallController.kt:217-245,506-519`
- Modify: `app/src/main/java/com/past9/phoneaos/voice/LiveSession.kt:395-427,639`
- Modify: `app/src/main/java/com/past9/phoneaos/voice/PlaybackQueue.kt:21-57`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Voice.kt:134-255`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1303-1309`
- Test: `app/src/test/java/com/past9/phoneaos/CallAgentTest.kt`
- Test: `app/src/test/java/com/past9/phoneaos/CallShotsTest.kt`
- Create: `app/src/test/java/com/past9/phoneaos/CallControlsTest.kt`
- Modify: call control resources in `app/src/main/res/values/` and `values-*/`

**Interfaces:**
- Produces: `CallState.startedAt`, deterministic `CallCore.begin(now)`, `elapsedMs`, `CallController.stopSpeaking`, `LiveSession.stopSpeaking`, `PlaybackQueue.stopTurn`, and `CallScreen.onStopSpeaking`.
- Consumes: existing call state machine, playback queue, MainActivity call route, and shared confirmation/semantics.

- **What:** Add visible elapsed time, a real Stop speaking control, and Back confirmation without changing End behavior.
- **Where:** Call core/controller/session/queue, call screen, route wiring, and unit/Compose tests.
- **How:** Tick once per second while active; add a fourth control in a wrapping row; suppress current-turn chunks until completion; use `ConfirmSheet` for active Back only.
- **Why:** Users currently cannot see duration or stop speech, and Back destroys the call accidentally.
- **Dependencies/Impacts:** Task 6 error recovery. Task 8 consumes the new control layout and start time; existing call tests must accept nonzero `startedAt`.
- **Validation:** `CallAgentTest`, `CallControlsTest`, and `CallShotsTest` prove timer, suppression, Back, semantics, and narrow/large-font layout.

- [ ] **Step 1: Write failing tests** — Assert `begin(1_000)` stores `startedAt = 1_000`, `elapsedMs(61_000) = 60_000`, end preserves it, and the next begin resets it; `stopTurn()` flushes pending audio, reports not speaking, ignores late chunks, and accepts the next turn only after `turnComplete()`; Stop speaking is shown only for active speaking and invokes once; Back while active opens confirmation without calling End; confirming End calls once; inactive Back does not confirm; all four controls remain visible at 360dp/font scale 2.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*CallAgentTest*" --tests "*CallControlsTest*" --tests "*CallShotsTest*"`; expected: new state/control assertions fail.
- [ ] **Step 3: Implement call controls** — Add start time and timer; add `stopTurn` suppression; implement `LiveSession.stopSpeaking()` as `speaker?.stopTurn()` or external/track flush plus `Event.Speaking(false)`; wire `g.call.stopSpeaking()` from MainActivity; wrap controls in a centered `FlowRow` with 48dp targets; add active-call Back confirmation.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all call control tests pass and updated shots record.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/voice/CallCore.kt app/src/main/java/com/past9/phoneaos/voice/CallController.kt app/src/main/java/com/past9/phoneaos/voice/LiveSession.kt app/src/main/java/com/past9/phoneaos/voice/PlaybackQueue.kt app/src/main/java/com/past9/phoneaos/ui/screens/Voice.kt app/src/main/java/com/past9/phoneaos/MainActivity.kt app/src/test/java/com/past9/phoneaos/CallAgentTest.kt app/src/test/java/com/past9/phoneaos/CallShotsTest.kt app/src/test/java/com/past9/phoneaos/CallControlsTest.kt app/src/main/res && git commit -m "Voice: add call duration stop-speaking and safe back"`.

#### Task 8: Accessible compact transcript, honest call rows, and call error recovery

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Voice.kt:157-180,220-222,344-377`
- Modify: `app/src/main/java/com/past9/phoneaos/voice/CallCore.kt:97-133` (error mapping only; B3 owns title data)
- Modify: `app/src/main/java/com/past9/phoneaos/voice/CallController.kt:481-484`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt:770-801`
- Test: `app/src/test/java/com/past9/phoneaos/CallShotsTest.kt`
- Test: `app/src/test/java/com/past9/phoneaos/LiveSeesTest.kt:198-239`
- Test: `app/src/test/java/com/past9/phoneaos/LiveSeesShotsTest.kt:89-122`
- Test: `app/src/test/java/com/past9/phoneaos/CallAgentTest.kt`
- Modify: only missing transcript/error/route copy in `app/src/main/res/values/` and `values-*/`; B3 owns call title/hand-off keys

**Interfaces:**
- Produces: contextual `CallCore.plainError`, transcript toggle state, and non-clickable detail-free `CallLogRow`.
- Consumes: Task 7 call state/control layout, existing transcript metadata, and Shared Foundations B3 `CallCore.CallTitle` plus composable `LiveCallParts.title`/hand-off resources.

- **What:** Preserve compact approval/question controls while making transcript/history reachable, remove dead call-row clicks, and recover localized call errors.
- **Where:** Call screen/rows, Chat call row, call error mapping, and tests/screenshots.
- **How:** Add Show/Hide transcript in compact mode; include captions and latest reply; make row click conditional on actual details; update `CallRow`/`CallLogRow` to consume B3 title helpers instead of the old English replacement path; route controller/screen errors through `plainError(raw, context)` with exact mappings for the existing `NO_MIC`/network/timeout/cut-off constants; move the remaining Bluetooth route label to a resource.
- **Why:** Compact mode must not hide context, a clickable row that does nothing is an accessibility defect, and raw call errors must remain understandable after B3 lands.
- **Dependencies/Impacts:** Task 7 and Shared Foundations B3. Existing `CallCore.merge` and live hand-off folding remain unchanged.
- **Validation:** Call/LiveSees tests prove toggle content, row semantics, B3 title integration, localized errors, and screenshots.

- [ ] **Step 1: Write failing tests** — Assert compact approval/question initially hides caption/reply text but shows Show transcript; clicking reveals both and changes the control to Hide transcript with selected/expanded semantics; a `CallLogRow` with no lines/handoffs has no OnClick action, shows “No saved transcript,” and has a 48dp target; a detailed row still toggles; `CallRow`/`CallLogRow` render through B3 `CallTitle`/`LiveCallParts.title` and preserve its localized plurals; the Bluetooth route label comes from resources; `plainError` returns localized known errors and caps unknown raw detail at 200 characters.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*CallShotsTest*" --tests "*LiveSeesTest*" --tests "*LiveSeesShotsTest*" --tests "*CallAgentTest*"`; expected: transcript/row/localization assertions fail.
- [ ] **Step 3: Implement accessible call presentation** — Add the toggle and conditional row click; update `CallRow`/`CallLogRow` to B3 title helpers; add contextual `plainError`; localize the Bluetooth route label without recreating B3 title/hand-off resources.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: behavior and light/dark 390/360 screenshots pass.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/ui/screens/Voice.kt app/src/main/java/com/past9/phoneaos/voice/CallCore.kt app/src/main/java/com/past9/phoneaos/voice/CallController.kt app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt app/src/test/java/com/past9/phoneaos/CallShotsTest.kt app/src/test/java/com/past9/phoneaos/LiveSeesTest.kt app/src/test/java/com/past9/phoneaos/LiveSeesShotsTest.kt app/src/test/java/com/past9/phoneaos/CallAgentTest.kt app/src/main/res && git commit -m "Voice: expose call transcripts and recover call rows"`.

#### Task 9: Assistant role release and disabled-state recovery

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/AssistantSheet.kt:38-107,143-170`
- Modify: `app/src/main/java/com/past9/phoneaos/assist/AssistRole.kt:32-65`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt:229`
- Test: `app/src/test/java/com/past9/phoneaos/SettingsSheetReadsTest.kt:100-127`
- Test: `app/src/test/java/com/past9/phoneaos/LiveTurnShotsTest.kt:83-105`
- Test: `app/src/test/java/com/past9/phoneaos/AssistShotsTest.kt:133-170`
- Test: `app/src/test/java/com/past9/phoneaos/AssistTest.kt:259-268`
- Modify: assistant role/disabled-reason resources in `app/src/main/res/values/` and `values-*/` (reuse B3 Live keys)

**Interfaces:**
- Produces: contextual `AssistRole.line/guide`, `releaseSettingsIntents` (same best-first order as the existing `settingsIntents`), `openReleaseSettings`, `LiveTurnTaking(enabled, disabledReason)`, explicit role-release UI, and new disabled-reason/role copy only.
- Consumes: existing `AssistPrefs`, `AssistEntry`, lifecycle resume reload, shared error/semantics contracts, and B3 `assist_live_*`/`assist_patience_*`/`assist_wait_for_me_*`/`assist_follow_language_*` resources.

- **What:** Add an explicit system-Settings role release path and explain every disabled assistant control without changing persisted toggles.
- **Where:** Assistant sheet/role helper/Settings row and their existing tests.
- **How:** Keep Try it now as the held primary; add Release assistant role as a separate action reusing the existing `AssistRole.settingsIntents` order (voice-input picker first, then default-apps and app-details fallbacks); localize role lines/guides with context while retaining English test fallbacks; consume B3 Live labels unchanged and add only missing dependent-control reasons.
- **Why:** Role release is missing and disabled Live controls are unexplained; B3 already owns the Live labels/descriptions.
- **Dependencies/Impacts:** Shared Foundations. Existing off-main preference reads and persistence must remain intact.
- **Validation:** Settings/read/turn/assist tests prove persistence, role actions, disabled reasons, resume refresh, and localized guides.

- [ ] **Step 1: Write failing tests** — Assert held state shows Try it now and Release assistant role; release invokes only the release-Settings callback; open failure exposes Retry; non-held state shows Open Settings and no release; screen-off disables Send picture with its reason; live-off disables turn-taking with its reason; Live sees explains whether Live voice or Read screen is missing; toggles still persist across recomposition/reopen; B3 Live labels render from their exact resource keys; pt-BR `AssistRole.line/guide` contain localized role steps/triggers rather than the English defaults.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*SettingsSheetReadsTest*" --tests "*LiveTurnShotsTest*" --tests "*AssistShotsTest*" --tests "*AssistTest*"`; expected: role/reason/localization assertions fail.
- [ ] **Step 3: Implement assistant recovery** — Add release intents/actions and contextual role/disabled-reason resources; preserve existing preference writes and B3 Live keys; pass explicit disabled reasons and use shared error recovery for failed Settings launches.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all assistant tests and 390/360 light/dark shots pass.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/ui/screens/AssistantSheet.kt app/src/main/java/com/past9/phoneaos/assist/AssistRole.kt app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt app/src/test/java/com/past9/phoneaos/SettingsSheetReadsTest.kt app/src/test/java/com/past9/phoneaos/LiveTurnShotsTest.kt app/src/test/java/com/past9/phoneaos/AssistShotsTest.kt app/src/test/java/com/past9/phoneaos/AssistTest.kt app/src/main/res && git commit -m "Assistant: add role release and disabled-state guidance"`.

#### Task 10: Responsive, semantic Approval Fact

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/ApprovalCard.kt:204-209`
- Test: `app/src/test/java/com/past9/phoneaos/ApprovalSheetPillTest.kt`
- Test: `app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt`
- Test: `app/src/test/java/com/past9/phoneaos/ScreensTest.kt`

**Interfaces:**
- Consumes: existing `Approval`, `ApprovalSheet`, and both decision callbacks.
- Produces: a responsive `Fact` with one merged accessibility node named `<label>: <value>`.

- **What:** Remove the fixed 84dp fact label while preserving all approval content and actions.
- **Where:** `Fact` composable and approval layout/semantic tests.
- **How:** Stack label above value; merge semantics; let long values wrap; keep the pinned Approve/Decline row unchanged.
- **Why:** Fixed widths fail in long locales and large font scales.
- **Dependencies/Impacts:** Shared Foundations semantics/48dp contract only.
- **Validation:** Approval tests assert no clipping, accessible label/value association, and both actions at 360dp/font scale 2.

- [ ] **Step 1: Write failing tests** — Assert a long localized Asked by/Why/On value wraps without ellipsis at 360dp/font scale 2; one semantics node exposes `"<label>: <value>"`; Approve and Decline are displayed, at least 48dp, and invoke exactly `"Approve"`/`"Decline"` once.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*ApprovalSheetPillTest*" --tests "*AuditShotsTest*" --tests "*ScreensTest*"`; expected: responsive/semantic assertions fail.
- [ ] **Step 3: Implement responsive Fact** — Replace the fixed-width Row with the stacked merged-semantics layout; do not alter decision protocol or copy.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all approval tests/screenshots pass.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/ui/screens/ApprovalCard.kt app/src/test/java/com/past9/phoneaos/ApprovalSheetPillTest.kt app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt app/src/test/java/com/past9/phoneaos/ScreensTest.kt && git commit -m "Approvals: make fact rows responsive and accessible"`.

#### Task 11: Pure report parsing and Unicode-safe report creation

**Files:**
- Create: `app/src/main/java/com/past9/phoneaos/ui/screens/ReportDocument.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/tools/ReportTool.kt:24-34`
- Test: `app/src/test/java/com/past9/phoneaos/ScreensTest.kt:299-313`
- Test: `app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt:374`

**Interfaces:**
- Produces: `ReportDocument`, `ReportSection`, `ReportDocument.parse`, `reportSlug`, and `reportDownloadName`.
- Consumes: existing report Markdown/tool output and `ChatItem` metadata.

- **What:** Parse title/period/intro/heading index without dropping content, and preserve Unicode in report and Downloads names.
- **Where:** New pure parser, report tool filename generation, and unit tests.
- **How:** Prefer first H1 outside fenced code; otherwise use first meaningful non-period line while retaining it in body; surface a recognized period line in metadata and omit it from `intro` while retaining it in `body`/share text; collect H2/H3 outside fenced code; replace only path/control characters in display names; use Unicode letter/number slugging.
- **Why:** Current parsing drops line one and current filename logic strips accents/non-ASCII.
- **Dependencies/Impacts:** Task 12 consumes the parser. Tool schema and chat summary contract remain unchanged.
- **Validation:** `ScreensTest`/`AuditShotsTest` assert exact parsed fields, Unicode paths/names, and unchanged full text.

- [ ] **Step 1: Write failing tests** — Assert metadata-first `"\n\n**Period:** 1–30 Nov 2026\n# Relatório São Tomé — 财务\n\nFirst meaningful line.\n## A\n...\n### B\n..."` yields that H1 title, that period, both indexed sections, and a body retaining “First meaningful line”; plain `"Plain title\nBody"` uses Plain title as title and still keeps it in body; headings inside triple-backtick fences are neither title nor index candidates; `reportSlug("Relatório São Tomé — 财务")` retains Unicode letters; `reportDownloadName(...)` retains accents/CJK and appends `.md`; `"../"` falls back safely; `ReportTool` writes `# <title>` and a Unicode filename.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*ScreensTest*" --tests "*AuditShotsTest*"`; expected: parser/Unicode assertions fail.
- [ ] **Step 3: Implement parser and safe names** — Add the pure §5 types/functions; update only filename generation in `ReportTool` with `Locale.ROOT` lowercasing, Unicode `\p{L}`/`\p{N}` slugging, code-point-safe limits, and path/control sanitization; keep full source Markdown unchanged for share.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all report parser/Unicode tests pass.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/ui/screens/ReportDocument.kt app/src/main/java/com/past9/phoneaos/tools/ReportTool.kt app/src/test/java/com/past9/phoneaos/ScreensTest.kt app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt && git commit -m "Reports: preserve content and Unicode report names"`.

#### Task 12: Report loading, index, feedback, retry, and regenerate

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Report.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:894-899`
- Test: `app/src/test/java/com/past9/phoneaos/ScreensTest.kt:310-313`
- Test: `app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt:374`
- Modify: only missing report-state/index/period copy in `app/src/main/res/values/` and `values-*/`; reuse `chat_response_regenerate`, `report_share`, `ui_retry`, and `sub_details`

**Interfaces:**
- Consumes: Task 11 `ReportDocument`; shared `ErrorState`/`EmptyState`; existing FileProvider and MediaStore.
- Produces: `ReportLoadResult`, `ReportOperation`, `ReportFeedback`, lazy section index, and `ReportScreen(..., onRegenerate: (String) -> Unit)`.

- **What:** Distinguish missing/unreadable/empty reports, add period/index/regenerate, and make save/share outcomes honest and retryable.
- **Where:** Report screen and MainActivity regenerate route.
- **How:** Load via `rememberLoaded(path, retryTick)`; render stable lazy intro/index/section items, using one body item when no headings exist; retain last failed operation for Retry; show Detail through shared error UI; send one regeneration turn and return to Chat without overwriting the old file.
- **Why:** A blank error currently looks like a missing success, and long reports have no navigation or regeneration path.
- **Dependencies/Impacts:** Task 11 and Shared Foundations. Existing share/save mechanisms and OpenUI send locals remain intact.
- **Validation:** `ScreensTest`/`AuditShotsTest` prove load states, index scrolling, typed feedback, Unicode save, and regenerate callback.

- [ ] **Step 1: Write failing tests** — Assert missing and unreadable files produce distinct shared errors with Retry/Detail and disabled share/save; an empty Ready file produces actionable `EmptyState`; valid text shows title, explicit period or “Period not specified,” and index buttons; tapping an index item scrolls to its stable section; the first content line remains visible; success and error feedback use different containers/icons; failed save/share Retry repeats the same operation; Downloads `DISPLAY_NAME` preserves `"Relatório São Tomé — 财务.md"`; Regenerate invokes the callback with the title and does not modify the old file.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*ScreensTest*" --tests "*AuditShotsTest*"`; expected: report state/index/feedback assertions fail.
- [ ] **Step 3: Implement report screen** — Add typed loader/feedback, lazy document rendering, retry counters, Unicode display name, and regenerate action; wire MainActivity to one English model instruction and navigate back to Chat.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all report tests and light/dark screenshots pass.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/ui/screens/Report.kt app/src/main/java/com/past9/phoneaos/MainActivity.kt app/src/test/java/com/past9/phoneaos/ScreensTest.kt app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt app/src/main/res && git commit -m "Reports: add recoverable reading index and regeneration"`.

#### Task 13: HelperRoster errors, search states, localized presets, and tag counter

**Files:**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/HelperRoster.kt:40-99,119-164`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt:348-365,1357-1360`
- Test: `app/src/test/java/com/past9/phoneaos/ScreensTest.kt:245-258`
- Test: `app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt`
- Modify: only missing helper search/count/preset/tag-limit copy in `app/src/main/res/values/` and `values-*/`; reuse shared Retry/Details/Dismiss keys

**Interfaces:**
- Produces: `HelperRosterSheet(..., onRetry: () -> Unit = {}, ...)`, `helperPresetLabel(context, tag)`, search count/empty state, and validated custom-tag input.
- Consumes: existing model reload state, `HelperModel.PresetTags` stable keys, six-helper cap, and shared error/empty/semantics contracts.

- **What:** Make model-load failure recoverable, search legible, presets localized, and tag limits visible.
- **Where:** Roster sheet and MainActivity model reload extraction.
- **How:** Extract `reloadModels()` and pass it as Retry; keep current roster saveable on error; show result count and clear-search empty action; map stable English preset keys to localized labels; stop truncating custom input.
- **Why:** These are the direct Part 2.17 and P2 HelperRoster findings.
- **Dependencies/Impacts:** Shared Foundations. Existing roster JSON/tags and six-visible cap remain unchanged.
- **Validation:** `ScreensTest`/`AuditShotsTest` assert retry/detail, count/no-results, cap reason, 24-character counter, and localized preset display with stable persistence.

- [ ] **Step 1: Write failing tests** — Assert a load error renders shared ErrorState, Retry increments one callback, Detail reveals the raw reason, and Save remains enabled for the current roster; nine models plus a no-match query show “No matching helpers,” Clear search, and a localized result count; a seventh selected model is disabled with a reason until one is removed; typing 25 characters keeps all 25, shows `25/24`, and disables Add; 24 unique trimmed Unicode code points enable Add and a 24-emoji tag counts as 24; a case-insensitive duplicate is rejected with a reason; pt-BR shows “Pesquisa na web” while the saved tag remains `"Web research"`; chips/actions have 48dp targets.
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*ScreensTest*" --tests "*AuditShotsTest*"`; expected: roster recovery/search/tag assertions fail.
- [ ] **Step 3: Implement roster recovery** — Extract reload, add shared states/count/reasons, localize preset labels only, and validate rather than truncate custom tags.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all roster tests/screenshots pass.
- [ ] **Step 5: Commit** — `git add app/src/main/java/com/past9/phoneaos/ui/screens/HelperRoster.kt app/src/main/java/com/past9/phoneaos/MainActivity.kt app/src/test/java/com/past9/phoneaos/ScreensTest.kt app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt app/src/main/res && git commit -m "Helpers: recover roster loading and expose tag limits"`.

#### Task 14: Verify confirmed helper dismissal and runtime effects

**Files:**
- Test: `app/src/test/java/com/past9/phoneaos/RuntimeTest.kt`
- Test: `app/src/test/java/com/past9/phoneaos/StaleHelpersTest.kt:246-264`
- Test: `app/src/test/java/com/past9/phoneaos/DestructiveConfirmationTest.kt` (Shared Foundations B4)

**Interfaces:**
- Consumes: Shared Foundations B4 visible confirmed Stop/Dismiss action and `profile_helper_stop_confirm_*` copy; existing `LocalDismissHelper`, `AgentRuntime.dismissHelper`, `RemoteSession.dismissHelper`, and `HelperLive.dismissed`.
- Produces: no new production API; regression coverage proving the confirmed action reaches the correct runtime path.

- **What:** Verify the B4 confirmation gate and this domain's local/remote cancellation effects without adding a second dismissal UI.
- **Where:** Existing destructive-confirmation, runtime, and stale-helper tests.
- **How:** Assert no callback before B4 confirmation, exactly one dismissal after confirmation, no Undo action, local job cancellation/stopped metadata, and removal from running counts/lists; leave remote RPC semantics unchanged.
- **Why:** Existing dismissal has real external side effects and cannot be honestly undone; B4 owns the safeguard, while this workstream owns the runtime proof.
- **Dependencies/Impacts:** Shared Foundations B4. No changes to `Helpers.kt`, `Chat.kt`, resources, `AgentRuntime`, or `RemoteSession` in this task.
- **Validation:** B4 `DestructiveConfirmationTest` plus `RuntimeTest`/`StaleHelpersTest` pass with no duplicate confirmation implementation.

- [ ] **Step 1: Write failing domain regression tests** — Assert the B4 confirmed action invokes `LocalDismissHelper` exactly once and only after confirmation; no Undo is offered; local runtime dismissal cancels the active job and leaves `state = stopped`, `endedAt`, and dismissed metadata; the row leaves running counts/lists. Verify by code review that the unchanged remote path still calls stop before writing the local stopped row (`remote/RemoteSession.kt:717-723`).
- [ ] **Step 2: Run tests to verify red** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*DestructiveConfirmationTest*" --tests "*RuntimeTest*" --tests "*StaleHelpersTest*"`; expected: domain wiring assertions fail until B4 and the existing callback path agree.
- [ ] **Step 3: Fix integration only if needed** — Adjust the callback wiring or tests to consume B4; do not add another sheet, confirmation string, swipe path, Undo, or remote protocol change.
- [ ] **Step 4: Run tests to verify green** — Run the same command; expected: all confirmation/runtime/stale-helper tests pass.
- [ ] **Step 5: Commit** — `git add app/src/test/java/com/past9/phoneaos/RuntimeTest.kt app/src/test/java/com/past9/phoneaos/StaleHelpersTest.kt app/src/test/java/com/past9/phoneaos/DestructiveConfirmationTest.kt && git commit -m "Helpers: verify confirmed dismissal runtime effects"`.

#### Task 15: Localization, lifecycle regression, documentation, and final gates

**Files:**
- Modify: `app/src/test/java/com/past9/phoneaos/I18nShotsTest.kt`
- Modify: `app/src/test/java/com/past9/phoneaos/MainThreadReadsTest.kt`
- Modify: `app/src/test/java/com/past9/phoneaos/LanguageGuardTest.kt`
- Modify: `docs/dictation-whole-audio.md`
- Modify: all affected `app/src/main/res/values*/strings*.xml`

**Interfaces:**
- Consumes: all task outputs and the documented baseline/translation commands.
- Produces: localized screenshots and final verification evidence; no new production API.

- **What:** Prove the combined work in long/RTL locales and lifecycle/off-main regressions, update stale documentation, and run final gates.
- **Where:** Existing i18n/main-thread/language guards, dictation documentation, resources, and the full test task.
- **How:** Add recording/report/helper/assistant/approval/call shots to `I18nShotsTest`; extend main-thread guards for new loaders; verify every new key/plural/placeholder across locales; compare full-suite failures to baseline.
- **Why:** Individual tasks can pass while combined navigation, locale, lifecycle, or resource integration regresses.
- **Dependencies/Impacts:** Tasks 1–14. No excluded module or platform constraint may change.
- **Validation:** Targeted suite, full suite, `assembleDebug`, translation gate, and side-by-side device QA meet §17.

- [ ] **Step 1: Write failing regression tests** — Add i18n shots for the recording sheet, report index/error, helper roster/tag counter, assistant disabled state, approval facts, and call transcript at 390dp; add main-thread assertions that new folder/report screen loads occur through `Loads.io` and that helper reload remains in the existing coroutine path; extend the language guard only for new voice/report/helper literals, leaving B3's shared literal guard in `SharedI18nTest`.
- [ ] **Step 2: Run targeted tests to verify red, then green** — First run the targeted command from Validation and confirm the new guards fail; after fixing any integration/localization defects, rerun until all non-baseline tests pass and screenshots are recorded.
- [ ] **Step 3: Run build and full suite** — Run `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:assembleDebug` and `java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest`; expected: build succeeds and the only failures are the documented environmental baseline classes, with 9 skipped and no new class.
- [ ] **Step 4: Run translation gate** — Run `python scripts/check-translations.py --quiet`; expected: exit 0, 54 locale folders, zero problems.
- [ ] **Step 5: Run device QA and update docs** — Use the side-by-side `.test` app to verify focus/noisy route, background/dismiss release, permanent denial/Settings return, the storage-ceiling and queue-full notices and cleanup confirmation, active-call Back/Stop/transcript, FileProvider share, Unicode Downloads, and helper confirmation; update `docs/dictation-whole-audio.md` with actual queue/storage behavior.
- [ ] **Step 6: Commit** — `git add app/src/test/java/com/past9/phoneaos/I18nShotsTest.kt app/src/test/java/com/past9/phoneaos/MainThreadReadsTest.kt app/src/test/java/com/past9/phoneaos/LanguageGuardTest.kt docs/dictation-whole-audio.md app/src/main/res && git commit -m "Voice: verify localization lifecycle and audit remediation"`.

### 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
| --- | --- | --- | --- |
| Shared Foundations lands late or changes contract names | Medium | High | Tasks consuming it stop at the dependency boundary; do not fork primitives. |
| MediaPlayer callbacks race disposal/focus changes | Medium | High | Single controller owner, idempotent release, fake-backend lifecycle tests, becoming-noisy handling. |
| Cleanup deletes more than intended | Low | High | Pure minimal plan, protected blank set, exact confirmation counts, post-clean usage recheck. |
| Active tape exceeds cap by one chunk/header | Medium | Medium | Clamp data bytes before write, include header in budget, seal and test exact boundaries. |
| Queue limits reject a legitimate long dictation | Medium | Medium | Explicit notice, preserved WAV, live-caption send, visible queue usage; constants are vetoable. |
| Stop-speaking suppression persists into the next reply | Medium | High | Reset suppression only on `turnComplete`; test late chunks and next-turn playback. |
| Four call controls crowd narrow/large-font screens | High | Medium | Wrapping FlowRow, 48dp targets, 360dp/font-scale-2 shots. |
| Assistant role cannot be changed programmatically | High | Low | Open the correct system page, explain external ownership, offer no fake undo. |
| Report parser removes meaningful content | Low | High | Remove only actual H1; plain-title body retained; fixture assertions. |
| Unicode filename handling differs by filesystem/provider | Medium | Medium | Unicode code-point-safe sanitizer, MediaStore test, device save/share QA. |
| Localized preset labels accidentally change persisted keys | Medium | Medium | Keep `PresetTags` stable; test displayed pt-BR label and stored English key. |
| Helper confirmation is mistaken for guaranteed remote cancellation | Medium | High | Copy says remote stop is requested; never promise undo/restart. |
| Baseline failures mask a regression | Medium | High | Compare failing class sets and quote counts after every targeted/full run. |

### 16. Test Strategy

- **Pure/JVM:** player state/focus policy, recording cleanup/retention, tape ceiling, take admission/tidy, mic recovery, call timer/stop-turn, report parser/Unicode names.
- **Robolectric/Compose:** semantics/roles/selected/disabled states, 48dp targets, confirmations, undo duration, Settings/FileProvider intents, transcript toggle, roster retry/counter, report feedback/index.
- **Existing suites:** `DraftSafeTest`, `TakesTest`, `DraftScreensTest`, `AuditShotsTest`, `CallAgentTest`, `CallShotsTest`, `LiveSeesTest`, `LiveSeesShotsTest`, `SettingsSheetReadsTest`, `LiveTurnShotsTest`, `AssistShotsTest`, `ScreensTest`, `RuntimeTest`, and `StaleHelpersTest`; prerequisite integration suites are `RecoverableStatesTest`, `AppNoticeTest`, `SharedI18nTest`, and `DestructiveConfirmationTest`.
- **New suites:** `RecordingPlayerTest` for backend/focus/lifecycle and `CallControlsTest` for Back/control semantics.
- **Screenshots:** record light/dark, 390/360 where existing, large-font/narrow approval, and `I18nShotsTest` locales including RTL/CJK/long Latin. Roborazzi recording is already enabled (`app/build.gradle.kts:84-92`).
- **Fixtures:** tiny valid WAVs, corrupt WAV bytes, sparse `RandomAccessFile.setLength` files for 600 MiB cap boundaries (never write hundreds of MiB), fixed clocks for 24h aging, scripted player/focus backends and delete functions, temporary report Markdown, and model/helper lists; clear the temporary dictation folder between cancellation tests (retention is decided by the pure `RecordingRetention` function, so no `DictationHub` singleton reset is needed).
- **Device:** real audio focus/noisy route, Settings return, FileProvider chooser, MediaStore Downloads, process death/rotation, TalkBack, and side-by-side `.test` installation only.
- **Regression gate:** targeted command below, full `:app:testDebugUnitTest`, `assembleDebug`, and translation gate.

```bash
java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest --tests "*RecordingPlayerTest*" --tests "*DraftSafeTest*" --tests "*TakesTest*" --tests "*DraftScreensTest*" --tests "*AuditShotsTest*" --tests "*CallAgentTest*" --tests "*CallShotsTest*" --tests "*CallControlsTest*" --tests "*LiveSeesTest*" --tests "*LiveSeesShotsTest*" --tests "*SettingsSheetReadsTest*" --tests "*LiveTurnShotsTest*" --tests "*AssistShotsTest*" --tests "*AssistTest*" --tests "*ApprovalSheetPillTest*" --tests "*ScreensTest*" --tests "*RuntimeTest*" --tests "*StaleHelpersTest*" --tests "*RecoverableStatesTest*" --tests "*AppNoticeTest*" --tests "*SharedI18nTest*" --tests "*DestructiveConfirmationTest*" --tests "*I18nShotsTest*" --tests "*MainThreadReadsTest*" --tests "*DesignTokensTest*" --tests "*LanguageGuardTest*"
java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:assembleDebug
java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:testDebugUnitTest
python scripts/check-translations.py --quiet
```

### 17. Acceptance Criteria

- [ ] A recording plays/pauses, shows elapsed/total, seeks, changes among exactly 1/1.25/1.5/2x, never autoplays, and releases on every terminal/lifecycle path.
- [ ] Audio focus request/loss/transient/duck/gain/abandon and becoming-noisy behavior match Decision 2 and have tests.
- [ ] Recordings support rename with 10-second undo, FileProvider share, confirmed delete-audio-keep-words, and confirmed delete-recording-plus-words.
- [ ] Usage visibly reports counts/bytes against 50 audio/500 notes/600 MiB, warns at 80%, and never silently prunes.
- [ ] A sole blank recoverable recording is never auto-deleted; silent blank cancellation is discarded; retained cancellation is labeled correctly.
- [ ] A recording stops safely at the byte ceiling with a valid partial WAV and localized explanation.
- [ ] Takes enforce 64 MiB/256 MiB/20 bounds, preserve queued/running work until the 24h active-age limit, delete done/handed PCM immediately, retain failed PCM for Retry, and age all terminal metadata after 24h.
- [ ] Permanent mic denial opens Settings; first denial offers Retry; call/dictation state is preserved; system TTS exposes the phone-wide voice Settings route.
- [ ] Calls show duration, Stop speaking, confirmed active Back, and accessible transcript/reply in compact mode.
- [ ] Detail-free call rows are not clickable and explain why; call titles/errors/hand-offs are localized.
- [ ] Assistant role release is explicit and honest about system ownership; disabled controls have reasons; existing preference persistence still works.
- [ ] Approval facts wrap at narrow/large-font sizes with one accessible label/value node and both actions intact.
- [ ] Reports preserve Unicode and first meaningful content, show period/index/regenerate, distinguish missing/unreadable/empty, and provide typed retryable save/share feedback.
- [ ] HelperRoster exposes retry/detail, result count/no-results, six-helper reason, localized preset labels, and a visible 24-character tag counter without truncation.
- [ ] Live-helper dismissal confirms stop/dismiss effects and offers no fake undo; existing local/remote cancellation still runs.
- [ ] All new visible/accessibility copy passes the 54-locale translation gate with placeholders/plurals intact.
- [ ] No Room schema, targetSdk, permission, dependency, exported component, or excluded module changes.
- [ ] Full suite has no new failing class beyond the 25 environmental baseline failures; 9 tests remain skipped unless a documented test change intentionally alters that count.

### 18. Final Checklist

- [ ] All 15 tasks executed and validated in order, with Shared Foundations integrated first.
- [ ] Every task has its failing test, green test, reviewed diff, and conventional commit.
- [ ] No Room/schema/config/manifest dependency or permission change was introduced.
- [ ] Lint/type-check/build clean — use `:app:assembleDebug` and Kotlin compilation; this repo defines no separate lint/typecheck command.
- [ ] `:app:testDebugUnitTest` meets the documented baseline with no new failing class.
- [ ] `python scripts/check-translations.py --quiet` exits 0.
- [ ] Roborazzi images were actually recorded and reviewed in light/dark and required locales.
- [ ] Device QA passes on the side-by-side `.test` app for audio, permissions, lifecycle, sharing, Downloads, TalkBack, and Back navigation.
- [ ] `docs/dictation-whole-audio.md` matches delivered queue/storage behavior.
- [ ] No irreversible file deletion, role change, or external helper stop advertises undo.
- [ ] No project convention or deliberate platform constraint was violated.
