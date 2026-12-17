# Plan: Calendar redesign with selected-day panel, habits toggle, drawer closure, and native calendar_read tool

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-12-16
- **Scope:** Close the already-implemented drawer work in the working tree, and deliver the two 2026-12-16 calendar tasks from `TODO.md:21-24`: the task-chip calendar with selected-day panel and default-hidden habits, and the read-only native `calendar_read` tool with native-first prompt guidance.
- **Goal:** Make the app calendar show tasks (and, when enabled, habits) directly inside the grid as coloured chips with overflow, replace the 14-day agenda with a full selected-day panel and add actions, keep habits hidden until the user opts in with a persisted toggle, and let the agent read the phone's calendar through a bounded, read-only native tool instead of going to Composio for ordinary agenda questions.
- **Architecture:** (A) Drawer verification only, because the working tree already contains the previous plan's implementation, tests, strings and docs. (B) `CalendarPlan` gains a habit-visibility filter, a per-cell preview window and an isolated `dayCell`; `CalendarScreen` renders a scrollable page with fixed controls, six-row month (seven-row week) chip grid, selected-day panel and habits chip; `MainActivity` owns the persisted screen preference through `SettingsStore` extras. (C) `Wakes.Calendar` gains a windowed read with three distinct outcomes; a new `tools/CalendarTools.kt` exposes `calendar_read` through a pure window parser/formatter and a testable event source; `AgentRuntime` registers it for main and helper agents and adds an explicit native-first preference to the prompt.
- **Tech Stack:** Kotlin 2.2.10, Jetpack Compose Material 3 (`AppFilterChip`, `LazyColumn`, `SubScreen`), Room 2.7.0 unchanged, Android `CalendarContract.Instances`/`ContentResolver`, JUnit 4 + Robolectric 4.16.1 + Roborazzi 1.75.0, XML string resources in 54 locale folders, Python translation checker.
- **Spec:** `TODO.md:19` (drawer), `TODO.md:23` (calendar grid/panel/habits), `TODO.md:24` (native `calendar_read`); prior decisions `docs/plans/ask-user-quiet-hours-and-drawer-2026-12-16.md` D11-D18 and `docs/plans/ask-user-quiet-hours-and-drawer-2026-12-16.handoff.md`.
- **Review Focus:** (1) The app calendar stays distinct from the device calendar: no device events in the grid/panel, while `calendar_read` is the only new native reading surface; (2) habits are absent from every calendar surface by default and only appear when the persisted toggle is on, including count semantics and the selected-day list; (3) native `calendar_read` is preferred over Composio except permission failure, provider failure, an explicit online-account request, or non-native create/edit actions, and an empty native window never triggers fallback; (4) the existing uncommitted drawer implementation remains intact and every prior calendar invariant (swipe, arrows, Today, jump, midnight, weekStart, 48 dp, selected day in grid) is covered by rewritten tests.
- **Global Constraints:**
  - Do not modify `TODO.md` or `docs/todo-archive.md`; they contain owner edits. The only file created by planning is this plan.
  - No Room schema migration, no new Android permission, no new dependency, no new Settings row or section. `SettingsGuideTest` must keep counting the existing 43 `SettingsEntry` rows and 13 sections; the calendar habits control is a screen-level extra, not a Settings row.
  - Model prompts and tool outputs stay English. Every user-visible string lives in `app/src/main/res/values*/`; all 54 locale folders must be updated and `scripts/check-translations.py` plus `scripts/test_check_translations.py` must pass.
  - Any capability, screen, prompt or tool change updates `agent/AppKnowledge.kt`, `docs/features.md`, and the prompt in the same change. `PromptCoverageTest`, `SettingsGuideTest`, `AppKnowledgeTest`, `TargetSizeTest` and `LanguageGuardTest` are gates; `AppKnowledge.block(MAIN).length` must remain below 6000 characters.
  - Preserve `TopLevelRoutes` (18 routes), no tab bar (`ShellTest`), all routes reachable (`DrawerReachTest`), and the drawer layout already implemented in the working tree.
  - Keep blocking work out of composition; the calendar clock continues to use `LaunchedEffect`/lifecycle re-read and a single `now` instant per screen. New Compose UI needs light and dark screenshot checks.
  - The known Windows full-suite baseline failures are documented in `TODO.md`/`AGENTS.md`; a new failing test class is a regression, not baseline. Use `./gradlew.bat` on Windows.

## Decisions to veto
- **D2:** Device calendar events stay out of the app calendar; the app calendar remains tasks + optionally habits. Flip: add `CalendarEntry.DeviceEvent` mapped from `Calendar.read` when `READ_CALENDAR` is granted, render a third chip/row style, and extend model/UI/error tests.
- **D5:** Use a single vertically scrollable calendar page (`LazyColumn`) with fixed toolbar controls, instead of a pinned grid with only the day panel scrolling. Flip: hoist the grid above a `weight(1f)` panel `LazyColumn` and reduce `CELL_PREVIEW` to 2 with shorter cells (minimum 72 dp) so the panel still fits a 360x640 phone.
- **D6:** Month grid keeps six fixed rows (42 cells, D34); only week view has seven cells. Flip: make `monthCells` return 35 or 42 cells by month length/weekStart and update the 42-cell assertions, swipe behavior and screenshots.
- **D7:** When habits are shown, each habit is a compact chip with the repeat icon and `tertiaryContainer` colour, participating in the same three-chip preview and `+N` overflow as tasks; the selected-day panel lists every habit as a full row. Flip: keep cells task-only and show a compact "Habits · N" count line in cells while the selected-day panel still lists habits.
- **D11:** `calendar_read` window defaults and bounds: `from` defaults to now; plain dates mean local midnight; `to` is exclusive; omitted `to` uses `days` (default 7, 1-60); `limit` defaults to 50 (1-100); window span is capped at 366 days. Flip: change constants in `CalendarReadWindow` and update the boundary tests.
- **D12:** An empty native window is a successful result `{"ok":true,"empty":true,"count":0,"message":"No events in this window."}`; permission denial, provider failure and invalid input are errors with `code` values. Flip: return an error object with `code:"empty_agenda"` instead of the successful empty result.
- **D18:** Declined calendar events are included in `calendar_read` output with `declined:true` rather than filtered out. Flip: filter `EventInfo.declined` rows in `Calendar.read` and update the declined test to assert exclusion.
- **D19:** Do not add a new in-app permission prompt/card; when `READ_CALENDAR` is missing `calendar_read` returns `permission_denied`, and the existing app permission flow remains the place to grant it. Flip: add a tool result card/button that opens the system or app permission settings for `READ_CALENDAR` and test the flow.

## 1. Context
- The drawer task (`TODO.md:19`) is already implemented in the working tree by the 2026-12-16 batch: fixed primary rows Chat/Hoje/Inbox/Tarefas, collapsible "Seu dia"/"Seu agente" groups with auto-open current group, aggregate approvals badge, fixed Settings footer, subtitles/icons (`CheckCircle`/`Schedule`/`Map`/`People`), 54-locale strings, `agent/AppKnowledge.kt` screens capability, `docs/features.md` drawer section and tests (`AppRoutesTest`, `DrawerReachTest`, `DrawerScrollTest`, `ShellTest`). The handoff (`docs/plans/ask-user-quiet-hours-and-drawer-2026-12-16.handoff.md`) reports targeted suites green, 15 full-suite failures all in the documented Windows baseline, `assembleDebug` OK, translations clean and no tracked screenshot changes. This plan verifies and closes that work rather than re-implementing it.
- Calendar model today (`app/src/main/java/com/past9/phoneaos/calendar/CalendarPlan.kt`): `CalendarCell(date, entries)`, `monthCells` always 42 cells (`CalendarPlanTest.kt:47-56`), `weekCells` 7, `agenda(from, days, ...)` walks up to 14 days and caps at 30 entries (`CalendarPlanTest.kt:127-199`); habits are included whenever `active` and `HabitPlan.applies`, with no visibility flag.
- Calendar screen today (`app/src/main/java/com/past9/phoneaos/ui/screens/Calendar.kt:92-503`): `CalendarScreen(tasks, habits, habitMarks, weekStart, actions, modifier, clock)`; top controls with month/week toggle, prev/Today/next and jump action; grid cells show day number + count badge (`DayCell`), below is a `LazyColumn` continuous agenda with sticky day headers and task/habit rows. `CalendarActions` has `onBack`, `onOpenTask`, `onOpenHabit`, `onNewTask(date)`, `onPlanDay(date)`.
- `MainActivity.kt:1439-1469` passes `tasks`, `habits.filter { it.active }`, `habitMarks`, `weekStart`, and callbacks (`CaptureNav.ask(dueAt = date.atStartOfDay(zone)...)` for new task, `openPlan(date)` for plan day). `SettingsStore` extras are in `data/Settings.kt:96` (class) and `:579-587`; `extra`/`setExtra` do not update `_state`, so the route keeps its own `rememberSaveable` boolean and writes through.
- Strings for the calendar are in `app/src/main/res/values/strings_screens.xml:136-150`: `calendar_title`, `calendar_month`, `calendar_week`, `calendar_today`, `calendar_previous`, `calendar_next`, `calendar_empty_day`, `calendar_empty_day_line`, `calendar_jump`, `calendar_go`, `calendar_plan_day`, and plural `calendar_day_count`; reusable keys include `tasks_add_todo`, `tasks_state_done`, `tasks_state_todo`, `habits_title`, `date_today`, `ui_cancel`. Translation checker requires every translatable key in every locale (see `scripts/check-translations.py:7-17`).
- Native calendar today: `triggers/Wakes.kt:203-254` `Calendar.allowed` checks `READ_CALENDAR`; `eventsOrNull(context, now)` returns `emptyList()` when not allowed, queries `CalendarContract.Instances.CONTENT_URI` in the fixed window `[now - 5h, now + WakePlan.HORIZON]` (`WakePlan.HORIZON = 36h`), skips `STATUS_CANCELED`, maps `EventInfo` (`triggers/Proactive.kt:191-197`, including `allDay`), queries attendees per event (N+1) and returns `null` on any exception; `events()` turns null into empty. All-day events and subscribed holidays are exposed through the same `Instances` query with `ALL_DAY=1`.
- Agent tools today: `AgentRuntime.kt:400-454` registers `TimeUntilTool`, `CommitmentPlanTool(context)` and `planner.planDay/apply/show` for the main agent; helpers use `workerTools()` at `AgentRuntime.kt:485-531`, where Composio/`apps_*` tools are added (`:504-509`). `tools/TimeTools.kt:85-116` is the existing native calendar consumer pattern (`Calendar.allowed`, error object, ISO local date-time). `tools/PlanTools.kt:41-101` reads `Calendar.events` with a runCatching fallback. No tool returns a general agenda.
- Prompt today (`AgentRuntime.kt:535-689`): Composio guidance at `:643-645` says connected apps run through `COMPOSIO_*` or `apps_find_tools`/`apps_run`. `AppKnowledge.kt` `calendar_app` capability (`:45-47`) has no tools and says the app calendar has a count per day and an agenda of at most 30 entries over 14 days; `AppKnowledgeTest.kt:67-79` and `PromptCoverageTest.kt` assert those strings and tool coverage. `docs/features.md:88-90,111-113` describe the old calendar and the two-calendar distinction.
- Existing tests to rewrite or extend: `CalendarPlanTest.kt`, `CalendarBehaviourTest.kt`, `CalendarAgendaTest.kt`, `CalendarWeekTest.kt`, `CalendarSwipeTest.kt`, `CalendarShotsTest.kt`, `TargetSizeTest.kt`; prompt/coverage gates `PromptCoverageTest.kt`, `SettingsGuideTest.kt`, `AppKnowledgeTest.kt`; native calendar tests around `Wakes`/`TimeToolsTest` patterns.

## 2. Goal and Non-Goals
- **Deliver:**
  - A verified/closed drawer implementation matching `TODO.md:19` (no redesign unless verification finds a gap).
  - Calendar cells with larger touch area, up to 3 coloured chips showing item titles plus `+N` overflow, today/selected/weekend emphasis, and accessibility count text.
  - A selected-day panel directly below the grid with the full, isolated day list (no 14-day/30-entry cap), empty state, always-visible quick actions, and `Adicionar em <data>` / plan-day actions.
  - Habits hidden by default in model, grid counts, cells and day list; a visible ≥48 dp `AppFilterChip` with selected semantics toggles habits; preference persisted as `calendar_show_habits` in `SettingsStore` (default false) and wired through `MainActivity`.
  - Existing calendar rules preserved: month/week, swipe in month only, arrows, Today, jump-to-date, midnight rollover, lifecycle clock refresh, habit `weekStart`, 48 dp targets, selected-day membership in the shown grid, inactive-habit filter, routines absent.
  - `calendar_read`: read-only native tool with configurable window (`from`/`to` dates or moments, `days`, `limit`), all-day events included and formatted as ISO dates, deterministic chronological output, distinct permission/provider/empty outcomes, bounded results with `truncated`, and a testable source seam.
  - Native-first prompt guidance: use `calendar_read` first; use Composio/online calendar only when native permission is missing or native read fails, the user explicitly asks for an online account/calendar, or the action is one native lacks (create/edit/delete/invite).
  - Updated `AppKnowledge` calendar capability, `docs/features.md`, string locales, tests and screenshots.
- **Non-Goals:**
  - Re-implementing or changing the drawer layout from the prior plan.
  - Showing device calendar events inside the app calendar (see D2).
  - Changing `commitment_plan`, `time_until`, `plan_day`, wake prompts marks, or the fixed -5h/+36h wake window.
  - Creating/editing/deleting device calendar events, adding `WRITE_CALENDAR`, adding accounts, or replacing Composio integration.
  - A new Settings row/section, Room schema change, dependency, or Android permission.
  - Backlog bookkeeping or committing unrelated working-tree files.

## 3. Decisions
| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| D1 | Verify and close the drawer implementation already in the working tree under the prior plan; do not redesign it. | `evidence docs/plans/ask-user-quiet-hours-and-drawer-2026-12-16.handoff.md; TODO.md:19` | Rebuild drawer from scratch; ignore drawer | The working tree already contains the exact requested fixed rows, groups, footer, icons, subtitles, strings, AppKnowledge and tests; redoing it risks regressions and duplicate work. |
| D2 | Exclude device calendar events from the app calendar; it stays a projection of tasks and optionally habits. | `default — vetoable` (`TODO.md:23` asks to decide; `CalendarPlan.kt` entries; `Wakes.kt:208-236`) | Include device events as a third entry type | The app calendar is documented as a view of tasks/habits with no event editing; mixing account calendar events adds permission/account semantics, duplicates the device calendar, and broadens every grid/panel test. Native reading is delivered separately by `calendar_read`. |
| D3 | Habits are hidden by default and persisted in `SettingsStore` extra `calendar_show_habits` (`"true"` means shown; `null`/other means false), with `calendarShowHabits()` and `setCalendarShowHabits(Boolean)`; this is a screen-level filter, not a Settings row or `settings_status` field. | `user-confirmed` (`TODO.md:23`; `data/Settings.kt:96,579-580`) | Default on; a Settings screen row; DataStore key | `TODO.md:23` explicitly requires default false and an extra; adding a Settings row would break the 43-row self-knowledge contract and require a guide note. |
| D4 | `CalendarScreen` is controlled for the preference: append `showHabits: Boolean = false` and `onShowHabitsChange: (Boolean) -> Unit = {}` after `clock`; `MainActivity` owns `rememberSaveable` seeded from `g.settings.calendarShowHabits()` and writes each change through the callback. | `evidence MainActivity.kt:1439-1469; data/Settings.kt:579-580; TODO.md:23` | Keep preference state inside `CalendarScreen` only | Keeps the screen stateless about persistence, lets tests drive both states directly, and makes navigation/process recreation read the saved value while callbacks persist immediately. |
| D5 | Use one vertically scrollable page (`LazyColumn`, `testTag("calendar-page")`) containing toolbar-fixed controls and then the grid and selected-day panel; the grid is not pinned independently. | `default — vetoable` (`TODO.md:23` asks to decide; `Calendar.kt:182-503`) | Pinned grid with only the panel scrolling | Taller six-row cells with three chips would consume most of a 360x640 phone and hide the selected-day actions; one page keeps the panel reachable and adapts to font scale. |
| D6 | Keep six fixed rows for month (42 cells, D34) and seven cells for week. | `default — vetoable` (`TODO.md:23` asks 6 fixed (D34) vs 5/6 dynamic; `CalendarPlanTest.kt:47-56`) | Dynamic 5/6 rows by month length | Preserves the existing invariant and stable grid height; dynamic rows are a separate layout decision with more test churn. |
| D7 | When habits are shown, render them as compact chips with a Repeat icon and `tertiaryContainer` styling, mixed chronologically with tasks in the same three-chip preview and `+N` overflow; the selected-day panel shows full habit rows with done/paused state. | `default — vetoable` (`TODO.md:23` asks to decide; `Calendar.kt:421-466`) | Task-only cells plus a habit count line; dots for habits | Unified chips keep the cell contract simple and make titles readable; default-hidden plus the three-chip cap prevents daily-habit clutter. |
| D8 | `CalendarPlan` gets `CELL_PREVIEW = 3`, derived `CalendarCell.preview`/`overflow`, an `includeHabits: Boolean = false` parameter on `monthCells`/`weekCells`, a new isolated `dayCell(...)`, and removes the old 14-day/30-entry `agenda` plus `AGENDA_DAYS`/`AGENDA_MAX`. | `user-confirmed` (`TODO.md:23` requires preview limit + isolated day list; grep callers `Calendar.kt:93-154`, `CalendarPlanTest.kt`) | Keep `agenda` as dead code; cap the selected-day list at 30 | The panel is a single day's complete list; retaining an unused capped agenda would keep contradictory business rules and stale AppKnowledge copy. |
| D9 | The habits control is an `AppFilterChip` labelled with existing `habits_title`, leading `Icons.Rounded.Repeat`, `testTag("calendar-habits-toggle")`, `heightIn(min = MinTarget)` via `AppFilterChip`, and selected state exposed by Material 3 `FilterChip` semantics; place it in a fixed second toolbar row so it stays visible on narrow phones and large fonts. | `user-confirmed` (`TODO.md:23` requires visible chip/button ≥48 dp with accessible selected state and reuse of existing strings); `evidence ui/AppFilterChip.kt:20-39` | A plain IconToggleButton; a new label string | `AppFilterChip` already enforces 48 dp and selected semantics, and `habits_title` is already translated in all locales. A second toolbar row avoids crowding month/week + arrows + Today in localized text. |
| D10 | Selected-day panel shows `DateText.longDate` with ` · Hoje` when selected is today, an always-visible actions row (`calendar_add_on` formatted with `DateText.shortDate`, and `calendar_plan_day`), and either full entry rows or `calendar_empty_day`/`calendar_empty_day_line`; no auto-scroll on day tap. | `user-confirmed` (`TODO.md:23`); `evidence Calendar.kt:382-417`; `DateText.kt:23-55` | Show actions only on empty days; auto-scroll panel on tap | Actions must be reachable on busy days too; scrolling away from the grid on every tap would hide the selector and break the swipe/selection mental model. |
| D11 | `calendar_read` input contract: optional `from` (plain `YYYY-MM-DD` = local midnight, otherwise `TimeTools.parseMoment`), optional `to` (plain date = exclusive next local midnight, otherwise `parseMoment`), `days` default 7 and 1-60 used only when `to` is absent, `limit` default 50 and 1-100, max span 366 days; `to` wins over `days`; invalid values return error code `invalid_window` or `invalid_limit`. | `default — vetoable` (`TODO.md:24` requires configurable window/limit; `TimeTools.kt:35-50`) | Only `days`; only `from`/`to`; unbounded queries | Explicit local-date semantics handle all-day windows and DST cleanly, while bounded days/limit/span protect the provider and the model context. |
| D12 | `Calendar.read` returns sealed `Events(events, truncated)`, `NoPermission` or `ProviderFailed`; `calendar_read` returns `{"ok":true,"empty":true,...,"message":"No events in this window."}` for success with zero rows, and error objects with `code` `invalid_window`, `invalid_limit`, `permission_denied` or `provider_failure` otherwise. | `default — vetoable` (`TODO.md:24` requires distinct permission/provider/empty outcomes; `tools/TimeTools.kt:95-106`, `PlanTools.kt` error style) | Throw exceptions; collapse permission and failure into empty list; treat empty as an error | A failure must never read as an empty calendar; the model needs distinct actions (ask permission vs report provider issue vs say the window is empty). |
| D13 | All-day events are included from `CalendarContract.Instances` (`ALL_DAY == 1`) and formatted with dates derived from their UTC provider values (`Instant.ofEpochMilli(x).atZone(ZoneOffset.UTC).toLocalDate()`, end exclusive); timed events use `TimeTools.iso(millis, zone)`. The query uses a ±2 day padded window and filters by actual overlap in `zone` so all-day edges/DST are correct. | `evidence Wakes.kt:214-229; TimeTools.kt:52-54`; `judgment` for the ±2-day padding | Trust provider window only; format all-day as local clock times | CalendarContract stores all-day begin/end in UTC; explicit overlap filtering reliably includes subscribed holidays and excludes adjacent-day events. |
| D14 | Add `Calendar.read(...)` and a testable `CalendarEventsSource`/`CalendarReadWindow` seam; register `CalendarReadTool(context)` in both the main `own` list and `workerTools()`, and add the native-first rule once to the shared text prompt after the Composio bullets. | `evidence AgentRuntime.kt:403-425,485-531,643-645; TimeTools.kt:85-116` | Main-only registration; prompt-only preference without AppKnowledge; separate helper prompt only | Helpers delegated calendar reading should also stay native, while one shared prompt sentence covers main/helpers/routines and avoids duplicating policy. |
| D15 | Do not call `Calendar.eventsOrNull` from the new tool as-is; add a separate read path that avoids per-event attendee queries (`withAttendees=false`), preserves `eventsOrNull` semantics for wakes/commitments, and reads `limit + 1` matching rows to compute `truncated`. | `evidence Wakes.kt:208-241`; `judgment` | Reuse `eventsOrNull` with fixed window and post-filter | The fixed window is too small for configurable reads and the attendee query is N+1; keeping legacy behavior avoids regressions in wakes and `commitment_plan`. |
| D16 | `calendar_read` output fields: top-level `ok`, `from`, `to`, `zone`, `count`, `truncated`, `empty`, `events`, optional `message`; each event has `id`, `title`, `all_day`, `start`, `end`, `online`, `declined`; events sorted by effective start in `zone`, then title, then id. | `judgment` (`TimeTools.kt:52-114` output conventions) | Nested date objects; separate start_date/end_date keys; raw epoch millis | One consistent shape for timed and all-day rows is easier for the model to read and test; ISO local values match existing tools. |
| D17 | Update the calendar capability text and `calendar_app` tool list (`["calendar_read"]`), add explicit prompt coverage assertions for the new calendar copy and `calendar_read`, and update `docs/features.md` Calendar and self-knowledge paragraphs; keep `SettingsGuideTest` untouched. | `user-confirmed` (`TODO.md:24`; `AGENTS.md` self-knowledge rule); `evidence AppKnowledge.kt:45-47; AppKnowledgeTest.kt:67-79; PromptCoverageTest.kt` | Leave old "30 entries over 14 days" text and only add tool name | The model must know habits are hidden by default, the panel replaced the agenda, and native-first fallback conditions; stale copy would cause wrong instructions and fail updated gates. |
| D18 | Include declined calendar events in `calendar_read` output with `declined:true` instead of hiding them. | `default — vetoable` (`TODO.md:24` does not ask to filter declined; `Wakes.kt:228-229` already records `declined`) | Filter declined events out | The user may want to know they declined something or that a declined meeting still occupies the calendar; exposing the existing flag is truthful and lets the model explain it. |
| D19 | Do not build a new runtime-permission prompt/card; `calendar_read` returns `permission_denied` and the existing permission flow remains responsible for granting `READ_CALENDAR`. | `default — vetoable` (`TODO.md:24` asks for distinct errors and prompt fallback, not a new permission UI; `Wakes.kt:204`) | Add a permission request card/button from the tool result | Keeping permission handling unchanged avoids new UI/state machinery and matches the restrictive default; the model can tell the user to grant calendar access and report `permission_denied`. |

## 4. Architecture
Components and responsibilities:
- **Drawer (existing, verify):** `ui/AppUi.kt`, `MainActivity.kt`, tests and strings already implement task 1. No new architecture; Step 1 gates it.
- **Calendar model (`calendar/CalendarPlan.kt`):** pure, Android-free computation of cells/day entries, filtering (`includeHabits` + active habits), sorting, preview window (`preview`/`overflow`), isolated `dayCell`, plus existing month arithmetic, midnight helper and `routineSlots`.
- **Calendar screen (`ui/screens/Calendar.kt`):** controlled composable; fixed toolbar (mode/arrows/Today + habits chip), scrollable page containing grid and selected-day panel; date picker; clock/lifecycle behavior preserved; callbacks remain in `CalendarActions`.
- **Preference boundary:** `data/Settings.kt` extra accessors; `MainActivity.kt` route state and callback; no Room/DataStore schema change.
- **Native read layer (`triggers/Wakes.kt` `Calendar`):** permission check, bounded `Instances` query, all-day/timed filtering, cancellation skip, limit/truncation, sealed result.
- **Tool layer (`tools/CalendarTools.kt`):** `CalendarReadWindow` parsing/formatting, `CalendarEventsSource` seam, `CalendarReadTool` implementing `Tool`; errors as JSONObject.
- **Agent surface (`agent/AgentRuntime.kt`, `agent/AppKnowledge.kt`):** tool registration (main + helpers), native-first prompt rule, capability text/tool list; `tools/TimeTools.kt`/`PlanTools.kt` untouched.

```mermaid
flowchart LR
  MA[MainActivity calendar route] -->|showHabits + onShowHabitsChange| CS[CalendarScreen]
  MA -->|calendarShowHabits / setCalendarShowHabits| ST[Settings extra x_calendar_show_habits]
  CS --> CP[CalendarPlan monthCells/weekCells/dayCell]
  CP -->|preview/overflow/full entries| UI[Grid chips + selected-day panel]
  AR[AgentRuntime tools/prompt] --> CRT[CalendarReadTool]
  CRT --> CRW[CalendarReadWindow parse/format]
  CRT --> SRC[CalendarEventsSource]
  SRC --> CAL[Wakes.Calendar.read]
  CAL --> RES[ContentResolver CalendarContract.Instances]
  AR --> AK[AppKnowledge calendar_app + prompt]
```

## 5. Contracts
### 5.1 `CalendarPlan` (`app/src/main/java/com/past9/phoneaos/calendar/CalendarPlan.kt`)
```kotlin
sealed interface CalendarEntry {
    data class Task(val task: TaskRow) : CalendarEntry
    data class Habit(val habit: HabitRow, val at: String, val dueAt: Long) : CalendarEntry
}

object CalendarPlan {
    const val CELL_PREVIEW = 3

    data class CalendarCell(val date: LocalDate, val entries: List<CalendarEntry>) {
        val preview: List<CalendarEntry> get() = entries.take(CELL_PREVIEW)
        val overflow: Int get() = (entries.size - CELL_PREVIEW).coerceAtLeast(0)
    }

    fun monthCells(
        month: YearMonth, weekStart: DayOfWeek, tasks: List<TaskRow>, habits: List<HabitRow>,
        now: Long, zone: ZoneId, includeHabits: Boolean = false,
    ): List<CalendarCell> // always 42 cells starting at weekStart

    fun weekCells(
        anchor: LocalDate, weekStart: DayOfWeek, tasks: List<TaskRow>, habits: List<HabitRow>,
        now: Long, zone: ZoneId, includeHabits: Boolean = false,
    ): List<CalendarCell> // 7 cells

    fun dayCell(
        date: LocalDate, tasks: List<TaskRow>, habits: List<HabitRow>,
        now: Long, zone: ZoneId, includeHabits: Boolean = false,
    ): CalendarCell // one cell, all entries for date, same filter/sort rules

    fun monthStep(selected: LocalDate, months: Long): LocalDate
    fun millisUntilDayChange(now: Long, zone: ZoneId): Long
    fun routineSlots(trigger: TriggerRow, from: Long, to: Long, zone: ZoneId): List<Long>
}
```
Rules: tasks with `dueAt` land on `Instant.ofEpochMilli(dueAt).atZone(zone).toLocalDate()`; habits only when `includeHabits && habit.active && HabitPlan.applies(habit, date)`; entries sorted by instant (task `dueAt`, habit `dueAt`) with stable tie order; `dayCell` returns all entries uncapped; `preview` first 3, `overflow = max(0, entries.size - 3)`. Delete `agenda` and the screen's `AGENDA_DAYS`/`AGENDA_MAX`.

### 5.2 `SettingsStore` (`data/Settings.kt`)
```kotlin
fun calendarShowHabits(): Boolean = extra("calendar_show_habits") == "true"
fun setCalendarShowHabits(show: Boolean) {
    setExtra("calendar_show_habits", if (show) "true" else null)
}
```
Default absent/null -> false; no `_state` update (same as other extras); no Settings row.

### 5.3 `CalendarScreen` (`ui/screens/Calendar.kt`)
```kotlin
@Composable
fun CalendarScreen(
    tasks: List<TaskRow>,
    habits: List<HabitRow>,
    habitMarks: HabitMarks,
    weekStart: DayOfWeek,
    actions: CalendarActions,
    modifier: Modifier = Modifier,
    clock: () -> Long = System::currentTimeMillis,
    showHabits: Boolean = false,
    onShowHabitsChange: (Boolean) -> Unit = {},
)
```
`CalendarActions` unchanged. `MainActivity.kt` calendar route owns:
```kotlin
var showHabits by rememberSaveable { mutableStateOf(g.settings.calendarShowHabits()) }
CalendarScreen(..., showHabits = showHabits, onShowHabitsChange = { on ->
    showHabits = on
    g.settings.setCalendarShowHabits(on)
})
```
UI test tags/semantics: `calendar-page` root LazyColumn; fixed toolbar controls retain content descriptions/strings and 48 dp; `calendar-habits-toggle` chip; `calendar-grid`; `day-cell` per day with selected semantics and contentDescription `longDate, <plural calendar_day_count>`; `day-chip-<date>-<index>` chips; `day-overflow-<date>` `+N`; panel `calendar-day` with `calendar-day-title`, `calendar-add-on`, `calendar-plan-day`, `day-row-task-<id>`, `day-row-habit-<id>`.
String additions: `calendar_add_on` = `Add on %1$s` in `values/strings_screens.xml`, translated into every `values-*/strings_screens.xml`; reuse `habits_title`, `calendar_plan_day`, `tasks_add_todo`, `date_today`, `calendar_empty_day`, `calendar_empty_day_line`, `calendar_day_count`.

### 5.4 Native calendar (`triggers/Wakes.kt`)
```kotlin
object Calendar {
    sealed interface ReadResult {
        data class Events(val events: List<EventInfo>, val truncated: Boolean) : ReadResult
        data object NoPermission : ReadResult
        data object ProviderFailed : ReadResult
    }

    fun read(
        context: Context, from: Long, to: Long, limit: Int = 50,
        zone: ZoneId = ZoneId.systemDefault(), withAttendees: Boolean = false,
    ): ReadResult
}
```
`read` first checks `allowed(context)` -> `NoPermission`; queries `Instances` with padded window `[from - 2 days, to + 2 days]`; catches `SecurityException` -> `NoPermission`, other `Exception`/null cursor -> `ProviderFailed`; skips `STATUS_CANCELED`; returns events overlapping `[from, to)`; all-day overlaps computed from UTC dates at local start-of-day in `zone`; timed uses `begin < to && end > from` (zero-length included if `begin in [from, to)`); sorted by effective start, title, id; reads `limit + 1` matches to set `truncated`; only queries attendees when `withAttendees=true`. Existing `eventsOrNull`/`events` behavior and fixed wake window stay unchanged for wakes/commitment marks.

### 5.5 `calendar_read` (`tools/CalendarTools.kt`)
```kotlin
fun interface CalendarEventsSource {
    fun read(from: Long, to: Long, limit: Int, zone: ZoneId): Calendar.ReadResult
}

class CalendarReadTool(
    private val source: CalendarEventsSource,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : Tool {
    constructor(context: Context) : this(CalendarEventsSource { from, to, limit, zone ->
        Calendar.read(context, from, to, limit, zone)
    })
    override val spec: ToolSpec
    override suspend fun run(input: JSONObject, ctx: ToolContext): String
}

object CalendarReadWindow {
    const val DEFAULT_DAYS = 7; const val MAX_DAYS = 60
    const val DEFAULT_LIMIT = 50; const val MAX_LIMIT = 100
    const val MAX_SPAN_DAYS = 366
    data class Window(val from: Long, val to: Long, val limit: Int)
    sealed interface Parsed { data class Ok(val window: Window) : Parsed; data class Bad(val code: String, val message: String) : Parsed }
    fun parse(input: JSONObject, now: Long, zone: ZoneId): Parsed
}
```
Tool spec name `calendar_read`, description says read-only native phone calendar including all-day holidays; schema properties `from` (string), `to` (string), `days` (integer), `limit` (integer) using `schema(emptyList(), ...)` and existing `str`/`int` helpers (`Model.kt:103-108`). Parsing: `from`: plain `LocalDate` -> `atStartOfDay(zone)`, else `TimeTools.parseMoment(raw, now, zone)`; blank/missing -> `now`. `to`: plain `LocalDate` -> `date.plusDays(1).atStartOfDay(zone)`, else `parseMoment`; if absent -> `ZonedDateTime.ofInstant(from, zone).plusDays(days)` (preserves local wall time across DST; plain-date from yields local midnight). `days` and `limit` validated when present (`optInt` and range checks; invalid -> `Bad("invalid_window", ...)` / `Bad("invalid_limit", ...)`). Reject `to <= from` or span > 366 days as `invalid_window`. Output JSON:
- Errors: `{"error":"<English message>","code":"<invalid_window|invalid_limit|permission_denied|provider_failure>"}`.
- Empty: `{"ok":true,"from":"...","to":"...","zone":"...","count":0,"truncated":false,"empty":true,"message":"No events in this window.","events":[]}`.
- Non-empty: `{"ok":true,"from":"...","to":"...","zone":"...","count":N,"truncated":bool,"empty":false,"events":[{"id":Long,"title":String,"all_day":Boolean,"start":String,"end":String,"online":Boolean,"declined":Boolean}]}`; timed start/end via `TimeTools.iso(millis, zone)`, all-day start/end via UTC date `LocalDate.toString()`; `from`/`to` via `TimeTools.iso(..., zone)`.

## 6. Data Flow
- **Calendar UI:** `MainActivity` reads `g.settings.calendarShowHabits()` into saved state -> passes `showHabits` to `CalendarScreen`; `CalendarScreen` computes `now`, `today`, `selected`, `month`, `anchor`, then `cells = monthCells/weekCells(..., includeHabits = showHabits)` and `day = dayCell(selected, ..., includeHabits = showHabits)`. Toggling the chip calls `onShowHabitsChange(!showHabits)` -> `MainActivity` updates state and calls `SettingsStore.setCalendarShowHabits` -> recomposition filters grid cells, counts, and panel rows consistently. Day tap updates `selectedText` (and month in month mode); toolbar arrows/Today/jump update selection/month/anchor as today; clock midnight/lifecycle updates `now`, `today`, and selected fallback.
- **Native read tool:** model calls `calendar_read` -> `CalendarReadWindow.parse` -> `CalendarEventsSource.read` -> `Calendar.read` checks permission, queries padded `Instances`, filters/sorts/caps, returns `ReadResult` -> `CalendarReadTool` formats JSON or error/empty -> model answers. On `permission_denied`/`provider_failure` only, prompt permits trying connected-app calendar tools for an explicitly online request; empty result is reported as empty and does not trigger Composio.

## 7. Integrations and Dependencies
- Android `CalendarContract.Instances` provider (`Calendars`, `Events`, `Attendees` authorities) with existing `READ_CALENDAR` permission (`AndroidManifest.xml:25`); no provider writes. Provider failures are provider-dependent and mapped to `ProviderFailed`/`permission_denied`.
- Compose Material 3 `FilterChip` via existing `AppFilterChip` (`ui/AppFilterChip.kt:20-39`, 48 dp floor) and `SubScreen` actions; existing `DateText` helpers; existing Room flows in `MainActivity` unchanged.
- `TimeTools.parseMoment`/`iso` reused for date parsing/formatting; `TimeTools` and `PlanTools` behavior unchanged.
- Prompt generation/coverage gates (`AppKnowledge.kt`, `PromptCoverageTest`, `AppKnowledgeTest`, `SettingsGuideTest`); translation script/allowlist; Roborazzi recording enabled by `app/build.gradle.kts` (`roborazzi.test.record=true`). Windows full-suite baseline listed in `TODO.md`/`AGENTS.md`.

## 8. Business Rules
- Calendar grid: month always 42 cells starting on `weekStart`; week 7 cells anchored on selected week; selected day always belongs to displayed month/week; routines never appear.
- Habits: default hidden everywhere (preview chips, count semantics, panel list); archived habits never appear even when shown; inactive filter remains at call site; when shown, only `HabitPlan.applies` days appear; done state still comes from `HabitMarks`/`HabitPlan.reached`.
- Cells: `preview = entries.take(3)`, `overflow = max(0, entries.size - 3)`; `+N` shown only when overflow > 0; count contentDescription counts all entries (`entries.size`), not just preview; chips are non-clickable; whole cell selects day.
- Panel: full day entries, no 30-entry/14-day cap, selected day only; empty day shows empty message but still shows actions; new task callback receives selected date; plan-day callback receives selected date. Quick action label uses localized short date; habits hidden removes habit rows and button still remains.
- Clock/swipe: single `now` drives grid/panel/today; `LaunchedEffect` sleeps until next local midnight and lifecycle `ON_RESUME` refreshes; month swipe only, week ignores horizontal drag; arrows/Today/jump preserve existing selection behavior; midnight rollover invalidates unpicked selection to new today.
- Preference: `calendar_show_habits` absent/false hides; `"true"` shows; toggling updates UI immediately and persists; resetAll clears it (existing behavior).
- Native window: plain date `from` local midnight; plain date `to` next local midnight (exclusive); `days` only when `to` omitted; window span max 366 days; limit 1-100; all-day events included (including subscribed holidays), canceled events skipped; declined events included with `declined:true`; online flag from existing `online` domain detection; deterministic order.
- Errors: empty native agenda is not a failure; permission denied/provider failure/invalid input are distinct error codes; never claim events exist when provider failed.

## 9. Error Handling
- `Calendar.read`: permission not granted or `SecurityException` -> `NoPermission`; null cursor or any other exception -> `ProviderFailed`; query never throws to the tool. Existing `eventsOrNull` keeps `null` on provider failure and `emptyList()` when disallowed.
- `CalendarReadWindow.parse`: unparseable `from`/`to`, `to <= from`, invalid `days`/`limit` range, span > 366 days -> `Bad` with stable code and English message; tool returns JSON with `error` + `code` and does not query provider.
- UI: no new crash paths; if filtered lists change while screen open, derived state recomputes; toggle callback exceptions are not swallowed by UI (`SettingsStore.setExtra` writes with `prefs.edit().apply()`).
- Translations: missing/mismatched placeholders, untranslated English or wrong plural categories fail `scripts/check-translations.py`; fix resources rather than allowlisting calendar text.

## 10. Security
- Native tool is read-only; no `WRITE_CALENDAR`, no mutations; only queries the app's own content provider with `READ_CALENDAR`; respects Android runtime permission and returns `permission_denied` without provider access when missing. All-day/desc/location data only used for already-approved authorized calendar reads; tool output only exposes id/title/start/end/online/declined, no location/description/attendees details. Window and limit bounds prevent large exfiltration/DoS. Prompt keeps existing rule to ask before online calendar mutations via Composio; native preference never authorizes a write. No secrets or URLs added.

## 11. Performance
- `CalendarPlan`: O(cells * entries) with small lists (42 cells, tasks/habits in memory); `preview`/`overflow` computed lazily; `dayCell` scans only one date; no allocations per recomposition beyond derived `remember` keys.
- `CalendarScreen`: derived cells/day wrapped in `remember(tasks, habits, showHabits, selected, month, anchor, week, weekStart, now)`; grid is a single LazyColumn item with 42 lightweight cells; panel rows are lazy items; no blocking in composition.
- `Calendar.read`: single padded query, no attendee query by default (avoids N+1), reads at most `limit + 1` matching rows after filtering; bounded window (≤366 days), projection limited, cancellation checked at cursor mapper boundary if easy; don't load all-day beyond limit after filtering.
- Prompt budget: `AppKnowledge.block(MAIN).length < 6000` preserved; tests assert.

## 12. Observability
- No new logging/metrics infrastructure; keep existing behavior silent on success. Optional no new log lines to respect privacy of calendar data; failures surface through tool JSON error codes so the model and tests can observe them. Tool/UI behavior is covered by deterministic unit/UI tests and manual device verification.

## 13. Migrations
- No Room schema change, no DataStore change; one new SharedPreferences extra key `x_calendar_show_habits` written only when user toggles; absent means false so existing installs default to hidden habits. Rollback: removing the key/accessors restores old always-show-habits behavior only if model default/UI calls are reverted; no data migration. Strings are additive (`calendar_add_on`); existing keys unchanged. Working tree drawer changes are already uncommitted; no migration for them.

## 14. Implementation Steps
### Step 1 — Verify and close the drawer implementation in the working tree
- **What:** Confirm the existing uncommitted drawer work implements `TODO.md:19` and the prior plan decisions D11-D18; do not redesign it; fix only a concrete failing gate.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt` (inspect only unless a bug is found), `MainActivity.kt:853-861`, `agent/AppKnowledge.kt:48-50`, `docs/features.md:92-94`, strings in `values*/strings_chat.xml`/`strings_screens.xml`, tests `AppRoutesTest`, `DrawerReachTest`, `DrawerScrollTest`, `ShellTest`.
- **How:** Read the working-tree diff for drawer files and compare against prior plan D11-D18 and handoff. Verify fixed header/primary rows/badges (Inbox count via `InboxDao.newCountFlow()`, Tarefas open tasks), collapsible groups with independent saveable booleans and auto-open effect, collapsed "Seu dia" approvals count, fixed Settings footer, subtitles/icons (`CheckCircle`/`Schedule`/`Map`/`People`), `TopLevelRoutes` 18, and `AppKnowledge` screens copy. Run targeted tests and translation checks. If clean, record closure in implementation handoff/commit with calendar changes or a separate drawer commit; do not rewrite existing drawer decisions.
- **Why:** The drawer task is already delivered in the working tree; replanning it would risk regressions and duplicate commits.
- **Dependencies/Impacts:** None; independent of calendar code. Any gap fix must stay within drawer scope and not change routes or `SettingsGuide` row count.
- **Validation:** `./gradlew.bat :app:testDebugUnitTest --tests "com.past9.phoneaos.AppRoutesTest" --tests "com.past9.phoneaos.DrawerReachTest" --tests "com.past9.phoneaos.DrawerScrollTest" --tests "com.past9.phoneaos.ShellTest"` passes; `python scripts/check-translations.py` and `python scripts/test_check_translations.py` pass; `git diff --name-only` shows no unintended drawer edits.

### Step 2 — Add the calendar model preview, habits filter and isolated day cell (test-first)
- **What:** Extend `CalendarPlan` and rewrite `CalendarPlanTest` for preview/overflow, default-hidden habits, `includeHabits=true`, isolated `dayCell`, and removal of the 14-day/30-entry agenda.
- **Where:** `app/src/test/java/com/past9/phoneaos/calendar/CalendarPlanTest.kt` (modify), `app/src/main/java/com/past9/phoneaos/calendar/CalendarPlan.kt` (modify).
- **How:** First update tests: keep existing month/week/routine/midnight tests; add `habitsAreHiddenByDefaultInCellsAndDayCells` (daily habit + tasks, `monthCells(... includeHabits=false)` has no `CalendarEntry.Habit`, `dayCell(... includeHabits=false)` has only tasks); update habit tests (`aDailyHabitAppearsOnEveryDayInTheGrid`, `aWeeklyHabitAppearsOnlyOnItsWeekday`, `aTimesPerWeekHabitCountsOnEveryDay`, `anUnreadablePreferredTimeStillLandsOnItsDay`, `theSpringForwardDayKeepsTheLocalTime`, `aWeekShowsSevenDaysFromTheAnchor`) to pass `includeHabits = true`; keep `anArchivedHabitIsOnNoDay` passing both flags; add `aCellKeepsThreePreviewEntriesAndCountsTheRest` with 5 entries asserting `preview.size == 3`, `overflow == 2`, `entries.size == 5`; add `aDayCellListsEveryEntryOfOnlyThatDay` with >30 same-day tasks and another day asserting all entries returned and no other date; replace agenda tests (`theAgendaNeverWalksMoreThanFourteenDays`, `theAgendaCapHolds...`, `theAgendaIsCappedAtThirtyEntries`, `theAgendaStartsOn...`) with day-cell equivalents (or remove old agenda cases) and update `theAgenda...` references. Implement `CalendarCell.preview`/`overflow`, `CELL_PREVIEW = 3`, `includeHabits` filter in private `cells`, public `monthCells`/`weekCells`, `dayCell`, and delete `agenda`.
- **Why:** Pure model is the single source for grid counts/preview and panel list; default false and removed agenda must be enforced in the engine, not only the UI.
- **Dependencies/Impacts:** Impacts calendar screen and all calendar tests; affects `AppKnowledge`/README copy later (Step 7). No Android imports in model.
- **Validation:** `./gradlew.bat :app:testDebugUnitTest --tests "com.past9.phoneaos.calendar.CalendarPlanTest"` passes; `CalendarPlan.kt` has no `agenda` or Android imports.

### Step 3 — Persist the calendar habits preference in SettingsStore
- **What:** Add `calendarShowHabits()`/`setCalendarShowHabits(Boolean)` and a focused persistence test.
- **Where:** `app/src/test/java/com/past9/phoneaos/CalendarHabitsPrefTest.kt` (create), `app/src/main/java/com/past9/phoneaos/data/Settings.kt` (modify near extras `:579-587`).
- **How:** Write test first using Robolectric `SettingsStore(ApplicationProvider.getApplicationContext())` (same setup as other settings tests, constructor at `data/Settings.kt:96-100`): default is false; `setCalendarShowHabits(true)` -> true and `extra("calendar_show_habits") == "true"`; `setCalendarShowHabits(false)` -> false and removes/null value; a fresh `SettingsStore(app)` instance reads persisted true; `resetAll` returns false. Implement methods exactly as §5.2, using `setExtra`, without adding any Settings row or `_state` update.
- **Why:** `SettingsStore.extra` does not update `_state`; explicit accessors centralize the key/default and make MainActivity wiring trivial and testable.
- **Dependencies/Impacts:** None on model; Step 6 consumes it. Must not touch `SettingsEntry` / `SettingsGuideTest` 43-row contract.
- **Validation:** `./gradlew.bat :app:testDebugUnitTest --tests "com.past9.phoneaos.CalendarHabitsPrefTest" --tests "com.past9.phoneaos.SettingsGuideTest"` passes.

### Step 4 — Add the calendar quick-action string to all locales
- **What:** Add `calendar_add_on` and translations; keep all existing calendar strings and placeholders intact.
- **Where:** `app/src/main/res/values/strings_screens.xml` (add `<string name="calendar_add_on">Add on %1$s</string>` near `calendar_plan_day`), every `app/src/main/res/values-*/strings_screens.xml` (54 locale folders; add translated string with `%1$s` preserved), and `scripts/translation-allowlist.txt` only if an existing brand/token requires it (no allowlisting of untranslated calendar text).
- **How:** Add English key, then add locale translations (short date argument; e.g. Portuguese "Adicionar em %1$s", Spanish "Añadir el %1$s", French "Ajouter le %1$s"; preserve `%1$s` order/type and XML escaping rules from checker). Reuse `habits_title`, `calendar_plan_day`, `tasks_add_todo`, `date_today`, `calendar_empty_day`, `calendar_empty_day_line`; do not duplicate existing keys. Run the checker before UI work.
- **Why:** Translation gate requires every translatable key in every locale and rejects English leftovers; adding the string before screen implementation keeps UI tests compiling against resources.
- **Dependencies/Impacts:** Step 5 uses the key; translation checker must pass before final gate.
- **Validation:** `python scripts/check-translations.py` exit 0 with 54 locales and 0 problems; `python scripts/test_check_translations.py` exit 0; grep confirms `calendar_add_on` in `values/` and all `values-*/`.

### Step 5 — Redesign CalendarScreen grid and selected-day panel (TDD)
- **What:** Replace count-badge grid/continuous agenda with chip cells, fixed controls + habits chip, single scrollable page, and full selected-day panel with actions; rewrite calendar UI tests.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Calendar.kt` (modify), `app/src/test/java/com/past9/phoneaos/CalendarBehaviourTest.kt`, `CalendarAgendaTest.kt`, `CalendarWeekTest.kt`, `CalendarSwipeTest.kt`, `CalendarShotsTest.kt`, `TargetSizeTest.kt` (modify).
- **How:** Update the composable signature per §5.3; keep `CalendarActions`, `now`/midnight/lifecycle logic, `week`/`monthText`/`anchorText`/`selectedText`/`picking`, navigation/date-picker semantics. Build:
  - Fixed toolbar Row 1 (month/week toggle, spacer, previous, Today, next) with 48 dp targets; fixed Row 2 containing `AppFilterChip(selected = showHabits, onClick = { onShowHabitsChange(!showHabits) }, label = { Text(stringResource(R.string.habits_title)) }, leadingIcon = { Icon(Icons.Rounded.Repeat, null, Modifier.size(18.dp)) }, modifier = Modifier.testTag("calendar-habits-toggle"))`; chip is always visible and Material semantics report selected.
  - `LazyColumn(Modifier.fillMaxSize().testTag("calendar-page"))`: item `calendar-grid` (weekday header + chunked 7-cell rows) with horizontal swipe `pointerInput` only in month mode (keyed on `week, monthText, anchorText, selected` as today); item spacer; item panel header/actions; item rows or empty state. Keep `selected` always derived from saved text/today so it is in grid; Tap day updates `selectedText` and `monthText` in month mode.
  - `DayCell(date, entries, isToday, isSelected, isWeekend, zone, onClick)`: `Modifier.weight(1f).heightIn(min = 84.dp)` in each row; rounded shape; background precedence selected `primaryContainer`, today `surfaceContainerHighest` with primary border, weekend `surfaceContainerLow`, else transparent; day number row (today/selected emphasis; weekend day number uses `tertiary`), then `entries.take(3)` compact chips (`Surface`/rounded small, `labelSmall`, `maxLines=1`, `TextOverflow.Ellipsis`, title + optional tiny repeat glyph/icon for habit), colors: pending task `secondaryContainer`/`onSecondaryContainer`, done task `surfaceVariant`/`onSurfaceVariant` with `lineThrough`, habit `tertiaryContainer`/`onTertiaryContainer`; then `+${overflow}` compact `Text` (`testTag("day-overflow-${date}")`) when >0. Cell `testTag("day-cell")`, clickable, min target 48 via existing `minimumInteractiveComponentSize`/`heightIn`, `semantics` with contentDescription `longDate, plural calendar_day_count(entries.size)` and `selected = isSelected`; use `clearAndSetSemantics`/merge so child chip texts don't produce separate focusable nodes (keep existing merged semantics test shape). Add chip testTags `day-chip-${date}-${index}`; title for habit/ task from `TaskRow.title`/`HabitRow.title`.
  - Selected-day panel: `val day = remember(..., showHabits) { CalendarPlan.dayCell(selected, tasks, habits, now, zone, includeHabits = showHabits) }`; header `calendar-day-title` with `DateText.longDate` + ` · Hoje` when `selected == today`; actions Row always present: `OutlinedButton(onClick = { actions.onNewTask(selected) }, modifier = Modifier.heightIn(min = MinTarget).testTag("calendar-add-on")) { Icon(Icons.Rounded.Event, null); Text(stringResource(R.string.calendar_add_on, DateText.shortDate(context, selected.atStartOfDay(zone).toInstant().toEpochMilli(), zone))) }` and `TextButton(onClick = { actions.onPlanDay(selected) }, modifier = Modifier.heightIn(min = MinTarget).testTag("calendar-plan-day")) { Text(stringResource(R.string.calendar_plan_day)) }`; if entries empty render `EmptyState` with `calendar_empty_day`/`calendar_empty_day_line` (no duplicate buttons); else render full `DayTaskLine`/`DayHabitLine` rows with existing TaskLine/HabitLine look (done strike/`tasks_state_done` vs `tasks_state_todo`, done habit state via `HabitPlan.reached`, task opens `actions.onOpenTask(task)`, habit opens `actions.onOpenHabit(habit.id)`); testTags `day-row-task-${task.id}`/`day-row-habit-${habit.id}`; panel wrapper `testTag("calendar-day")`; remove sticky headers and old `TaskLine`/`HabitLine` single-day assumptions.
  - Tests: rewrite `CalendarBehaviourTest` using `showHabits = false` defaults; assert selected panel contains only selected day and not day+20; `habitsAreHiddenByDefaultUntilTheToggleIsTapped` asserts no habit title/chip/row and count contentDescription ignores habits, click `calendar-habits-toggle` with callback state wrapper, assert habit appears in chip/panel and toggle selected semantics, tap again hides; task/habit selected panel opening; empty day message; actions use selected date; arrows/Today/jump/month labels; midnight fake-clock rollover (including existing Jan31->Feb1 and swipe after midnight); ON_RESUME reread; week across midnight keeps selection in grid; `CalendarAgendaTest` rewritten for full panel list/empty day/actions/task/habit rows/done/paused habit (enable habits first), merged count semantics and five-things count; `CalendarWeekTest` asserts 42/7 cells, habits chip, arrows/swipe/jump/selection; `CalendarSwipeTest` updated signature and still month-only; `TargetSizeTest` add `calendar-habits-toggle` height >=48 and quick action buttons >=48 in the same render; `CalendarShotsTest` pass state for habits hidden month/week and add a shown-habits shot. Keep tests deterministic with fixed zone/clock as existing.
- **Why:** Implements the visible product change while preserving all calendar invariants; test-first updates pin hidden-by-default and panel replacement behavior.
- **Dependencies/Impacts:** Requires Steps 2-4; all calendar tests and screenshots change; `MainActivity` cannot pass new params until Step 6, so update call sites in Step 6 immediately after (or pass defaults so project compiles). `CalendarShotsTest` produces images under `app/build/design/calendar-*.png`.
- **Validation:** Targeted Gradle tests for `CalendarPlanTest`, `CalendarBehaviourTest`, `CalendarAgendaTest`, `CalendarWeekTest`, `CalendarSwipeTest`, `TargetSizeTest`, `CalendarShotsTest` pass; inspect recorded light/dark PNGs for `calendar-month-{light,dark}.png`, `calendar-week-{light,dark}.png`, and `calendar-habits-{light,dark}.png`.

### Step 6 — Wire the calendar preferences and callbacks in MainActivity; finish calendar screenshots/gates
- **What:** Connect `SettingsStore.calendarShowHabits()` and `setCalendarShowHabits()` through `CalendarScreen` in the main navigation route; ensure process/config recreation preserves the user's choice.
- **Where:** `app/src/main/java/com/past9/phoneaos/MainActivity.kt:1439-1469` (modify calendar route), `CalendarShotsTest.kt`/UI tests if any remaining call sites.
- **How:** Inside the `composable(Routes.Calendar)` lambda add `var calendarHabits by rememberSaveable { mutableStateOf(g.settings.calendarShowHabits()) }` (or equivalent state imported already in file); pass `showHabits = calendarHabits` and `onShowHabitsChange = { on -> calendarHabits = on; g.settings.setCalendarShowHabits(on) }`; leave `tasks`, `habits.filter { it.active }`, `habitMarks`, `weekStart`, and all `CalendarActions` unchanged. Update any other `CalendarScreen` call sites (including tests/previews) to named arguments; confirm no `CalendarPlan.agenda` references remain. Add/execute a screenshot test case that toggles `calendar-habits-toggle` and captures `calendar-habits-{light,dark}.png` (or use `CalendarShotsTest` parameterized case with `showHabits=true` and `onShowHabitsChange` captured).
- **Why:** The model/UI are controlled; persistence happens only if MainActivity writes the callback, and `rememberSaveable` keeps the route consistent across rotation/process recreation while Settings remains source of truth on fresh launch.
- **Dependencies/Impacts:** Requires Steps 2-5. No other navigation changes; do not alter drawer route handling.
- **Validation:** Target calendar tests pass; Roborazzi images recorded (`roborazzi.test.record=true`); verify `calendar-habits-*` light/dark differs from default-hidden shots and toggle persists after fresh route composition (test or manual).

### Step 7 — Update self-knowledge, docs and prompt gates for the app calendar
- **What:** Update `AppKnowledge.kt` `calendar_app` copy to describe chips, selected-day panel, habit default/toggle, no device events, and no old 30-entry/14-day agenda; update `docs/features.md`; adjust prompt-coverage tests for changed copy.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AppKnowledge.kt:45-47`, `docs/features.md:88-90,111-113`, `app/src/test/java/com/past9/phoneaos/AppKnowledgeTest.kt:67-79`, `app/src/test/java/com/past9/phoneaos/PromptCoverageTest.kt` (modify).
- **How:** Replace `calendar_app` text with concise English under the 6000-char budget: app calendar shows tasks and, only after the user enables the habits chip, habits as up to three coloured chips per day with `+N` and a selected-day full list with add/plan actions; habits are hidden by default, routines and device events never appear, nothing is stored; `calendar_read` reads the phone's calendar separately. Keep `"Say which one you mean"` and `"routines never appear"` acceptance phrases; update `AppKnowledgeTest` expected strings (remove `"30 entries over 14 days"`, add e.g. `"up to three"`, `"hidden by default"`, `"calendar_read"` as appropriate) and `PromptCoverageTest` explicit list/meeting assertions to match new text; verify budget `< 6000`. Rewrite `docs/features.md` Calendar section for grid chips, panel actions, habits toggle/default, no device events, and add native `calendar_read` summary; adjust self-knowledge paragraph.
- **Why:** `AGENTS.md` requires app self-description and docs in the same change; stale old agenda text would mislead the model and fail coverage tests.
- **Dependencies/Impacts:** Depends on final calendar copy from Step 5; `PromptCoverageTest`, `AppKnowledgeTest`, `SettingsGuideTest`, `LanguageGuardTest` gates; `SettingsGuideTest` must stay at 43 rows/13 sections.
- **Validation:** `./gradlew.bat :app:testDebugUnitTest --tests "com.past9.phoneaos.PromptCoverageTest" --tests "com.past9.phoneaos.AppKnowledgeTest" --tests "com.past9.phoneaos.SettingsGuideTest" --tests "com.past9.phoneaos.LanguageGuardTest"` passes; `AppKnowledge.block(MAIN).length < 6000`.

### Step 8 — Add bounded native calendar reading in Wakes.Calendar (test-first)
- **What:** Implement `Calendar.ReadResult` and `Calendar.read(...)` with configurable window, all-day support, limit/truncated, distinct permission/failure outcomes, and deterministic ordering; keep existing `eventsOrNull` behavior.
- **Where:** `app/src/test/java/com/past9/phoneaos/WakesCalendarReadTest.kt` (create), `app/src/main/java/com/past9/phoneaos/triggers/Wakes.kt:202-241` (modify).
- **How:** Write tests first using `MatrixCursor` with the existing `Instances` projection columns (EVENT_ID, TITLE, BEGIN, END, ALL_DAY, EVENT_LOCATION, DESCRIPTION, SELF_ATTENDEE_STATUS, STATUS) through an internal cursor-mapping helper if needed + Robolectric permission shadows: denied permission -> `NoPermission`; disabled/canceled row skipped; timed event inside/overlap/boundary included, outside excluded; all-day event overlapping window included with UTC-midnight begin/end and formatted date semantics (e.g. 2026-12-25 to 2026-12-26); recurring/adjoining all-day edge with partial-day window; limit+1 matching rows -> `truncated=true` and exactly `limit` events; provider returns null/throws RuntimeException -> `ProviderFailed`; SecurityException -> `NoPermission`; `withAttendees=false` does not issue attendee queries; sorting by effective start/title/id; existing `eventsOrNull` still returns `emptyList()` when denied and `null` on failure (regression test). Implement sealed `ReadResult` and `read(...)` per §5.4 with ±2 day padded query, filter overlap, all-day interval helpers, single projection, attendee count only when `withAttendees=true` (migrate existing mapping or keep legacy method untouched; ensure no duplicate logic drift). Do not change `events()` fixed window, `allowed()` behavior, `Calendar.watch`, or `CalendarChangedWorker`.
- **Why:** Native data layer must not be built atop the 5h/36h window or N+1 attendees, and must separate denied/failure/empty for the tool contract; keeping legacy wrappers avoids breaking wake/commitment tests.
- **Dependencies/Impacts:** Step 9 consumes `Calendar.read`; existing Wakes/Commitment tests must stay green. No new permission.
- **Validation:** `./gradlew.bat :app:testDebugUnitTest --tests "com.past9.phoneaos.WakesCalendarReadTest" --tests "com.past9.phoneaos.TimeToolsTest"` passes; grep confirms existing `eventsOrNull` call sites unchanged.

### Step 9 — Add `calendar_read` tool, pure window parser and tests
- **What:** Create `tools/CalendarTools.kt` with `CalendarReadWindow`, `CalendarEventsSource`, `CalendarReadTool` and test all window/format/error behaviors.
- **Where:** `app/src/main/java/com/past9/phoneaos/tools/CalendarTools.kt` (create), `app/src/test/java/com/past9/phoneaos/CalendarReadToolTest.kt` (create).
- **How:** Write tests first with fake `CalendarEventsSource` capturing args and injected `now`/`zone` (e.g. `Europe/Lisbon` fixed instant): default call has `from=now`, `to=from+7 local days`, `limit=50`; `from:"2026-12-16"` = local midnight; `to:"2026-12-20"` = 2026-12-21 00:00 local exclusive; `to` wins over `days`; `days` 1/60 accepted, 0/61/negative -> `invalid_window`; bad date/moment -> `invalid_window`; `to <= from`/span >366 days -> `invalid_window`; `limit` 1/100 accepted, 0/101/-1 -> `invalid_limit`; source `NoPermission` -> error JSON with `code:"permission_denied"`; `ProviderFailed` -> `code:"provider_failure"`; `Events(emptyList(), false)` -> `ok:true, empty:true, count:0, message:"No events in this window.", events:[]`; non-empty timed/all-day/declined/online fields exact JSON and ISO strings; truncated passes through; DST transition day window keeps local wall time for `days` from a timed `from` and midnight for date `from`. Implement schema/description per §5.5 using `ToolSpec`, `schema`, `str`, `int`; parse using `LocalDate.parse` before `TimeTools.parseMoment`; validate raw JSON types/ranges; format JSON with `JSONObject`/`JSONArray` (explicit `put` fields; no raw string concat); convert all-day begin/end via `Instant.ofEpochMilli(...).atZone(ZoneOffset.UTC).toLocalDate().toString()`; timed via `TimeTools.iso(..., zone)`; use `withAttendees` default false via source. Empty result includes the top-level fields; error objects include `error` and `code`. Keep `run` not throwing for any input.
- **Why:** Tool schema and parsing are where model inputs become provider queries; pure tests guarantee bounds, local date semantics, all-day formatting and distinct error/empty outputs without needing a device calendar.
- **Dependencies/Impacts:** Requires Step 8; Step 10 registers it and adds coverage. No composable/Room impact.
- **Validation:** `./gradlew.bat :app:testDebugUnitTest --tests "com.past9.phoneaos.CalendarReadToolTest"` passes.

### Step 10 — Register the tool, add native-first prompt guidance, update AppKnowledge/docs and gates
- **What:** Register `CalendarReadTool(context)` in main and helper tool lists; add native-first calendar preference to the shared prompt; update `AppKnowledge` calendar capability tool list/text and `docs/features.md`; update prompt coverage tests.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt:403-425,485-531,643-645` (modify), `app/src/main/java/com/past9/phoneaos/agent/AppKnowledge.kt:45-47` (modify), `docs/features.md:88-90,111-113` (modify), `app/src/test/java/com/past9/phoneaos/AppKnowledgeTest.kt`, `PromptCoverageTest.kt`, `SettingsGuideTest.kt` (modify tests only where assertions change).
- **How:** Add `com.past9.phoneaos.tools.CalendarReadTool(context)` to `own` near `CommitmentPlanTool` and to `workerTools()` near other read-only worker tools; ensure helpers still get gated wrapper automatically. Add one English prompt bullet immediately after the Composio guidance branches at `AgentRuntime.kt:643-645` (shared prompt block): `calendar_read` reads the phone's own calendar, is read-only, covers a configurable window and includes all-day events; use it first for calendar/agenda questions; use connected-app calendar tools (`COMPOSIO_*` or `apps_*`) only when native `READ_CALENDAR` permission is missing (calendar_read returns `permission_denied`) or the native read fails (`provider_failure`), when the user explicitly asks about an online account or another calendar, or for actions the native tool cannot do (create/edit/delete/invite); an empty native window is an answer, not a reason to try Composio. Update `calendar_app` capability tools to `listOf("calendar_read")` and text per Step 7/§5.5 native-first rules; keep `"Say which one you mean"`; keep `AppKnowledge.block(MAIN).length < 6000`. Update `AppKnowledgeTest` expected facts: add `"calendar_read"` and new native preference phrase, remove stale agenda strings; update `PromptCoverageTest` explicit expected phrases to new calendar copy and verify `calendar_read` appears in capability tool names/main prompt and runtime registry coverage; ensure helper/routine prompt assertions still pass (no AppKnowledge map in helper/routine; shared prompt rule may appear). Update `docs/features.md` native calendar read paragraph (read-only, window/all-day/limit/errors, native-first fallback). Do not add any SettingsEntry or SettingsGuide row; `SettingsGuideTest` stays 43/13.
- **Why:** The model needs the tool registered on the surfaces that reason about the calendar and a clear rule to prefer native over Composio; self-knowledge gates enforce both.
- **Dependencies/Impacts:** Requires Steps 7-9; changes prompt text and tool registry; affects `PromptCoverageTest`, `AppKnowledgeTest`, `SettingsGuideTest`; `commitment_plan`/`time_until`/`plan_day` remain unchanged.
- **Validation:** `./gradlew.bat :app:testDebugUnitTest --tests "com.past9.phoneaos.PromptCoverageTest" --tests "com.past9.phoneaos.AppKnowledgeTest" --tests "com.past9.phoneaos.SettingsGuideTest" --tests "com.past9.phoneaos.CalendarReadToolTest"` passes; `AppKnowledge.block(MAIN).length < 6000`.

### Step 11 — Full verification, device validation and handoff
- **What:** Run the complete gates, record correct screenshots, verify on a real device/emulator that the agent calls `calendar_read` instead of `apps_run`, and document any baseline-only failures.
- **Where:** Repository root; device via `adb`; handoff note if the execution workflow expects one (do not edit `TODO.md`/`docs/todo-archive.md`).
- **How:** Run translations, focused calendar/prompt/target tests, then full `./gradlew.bat testDebugUnitTest` and compare failures against the documented Windows baseline (HandoffTest/MachinesTest/RuntimePacksTest/ScreenSessionTest); a new failing class is a regression. Run `./gradlew.bat :app:assembleDebug`. Verify Roborazzi outputs include updated light/dark month/week and habits-shown images and inspect them for overlap/contrast/overflow. On a device with test calendar events (timed event, overlapping all-day holiday in a subscribed calendar): grant `READ_CALENDAR`, ask the agent a natural question such as "o que tenho na agenda amanhã?" (or English equivalent) and observe the tool call is `calendar_read` and not `apps_run`/`COMPOSIO_*`; ask for a window/limit case and verify all-day event appears; deny/revoke permission and verify `permission_denied` (and only then permitted fallback when an online calendar is connected); simulate provider failure where feasible and verify `provider_failure`; verify empty window returns `empty:true` and no Composio fallback. Note manual checks not run in final report if no device is available rather than claiming completion.
- **Why:** The project has no CI build/test workflow; unit tests, translation gates, screenshots and device tool-call behavior are the acceptance evidence.
- **Dependencies/Impacts:** All previous steps; final commit(s) must include Step 1 drawer closure only if verified, plus calendar/native work, docs, strings, AppKnowledge and tests. Do not commit unrelated files or owner edits.
- **Validation:** `python scripts/check-translations.py`; `python scripts/test_check_translations.py`; targeted suites from Steps 1-10; `./gradlew.bat testDebugUnitTest` with only documented baseline failures or zero; `./gradlew.bat :app:assembleDebug` succeeds; device check recorded; no `TODO.md`/`docs/todo-archive.md` diff; `PromptCoverageTest`/`SettingsGuideTest`/`AppKnowledgeTest`/`TargetSizeTest` green.

## 15. Risks and Impacts
- **Drawer work uncommitted and mixed with prior batch:** risk of accidentally reverting or duplicating owner/uncommitted changes. Mitigation: Step 1 inspection-only unless a gate fails; use selective staging; do not modify drawer design.
- **Calendar UI height/clipping on 360x640 and large fonts:** taller chip cells may push the panel below fold. Mitigation: single scrollable page (D5), `heightIn` not fixed height, maxLines/ellipsis chips, test light/dark screenshots and TargetSize, prefer max 3 chips with `+N`.
- **Rewriting many calendar tests:** existing habit tests will fail until they enable `showHabits = true`; hidden-by-default assertions must cover count/list/grid. Mitigation: Step 2 model tests first, Step 5 systematic rewrite, keep midnight/swipe/jump regressions.
- **All-day timezone/provider variance:** provider UTC semantics for all-day and subscribed holiday calendars. Mitigation: UTC date formatting, ±2 day padding, local-date overlap in `read`, MatrixCursor tests, device check with all-day holiday.
- **Native permission/failure vs Composio fallback ambiguity:** model might fall back on empty or misreport failure. Mitigation: distinct JSON codes, prompt explicitly forbids fallback on empty and limits fallback conditions, tests for fake source outcomes and PromptCoverage.
- **Prompt budget/coverage gates:** adding capability copy/tool could exceed 6000 chars or contradict old assertions. Mitigation: concise text, update PromptCoverageTest/AppKnowledgeTest intentionally, run gates before final.
- **Locale quality:** 54 translations of `calendar_add_on` and placeholder preservation. Mitigation: checker + review diff; no allowlisting.
- **N+1/provider performance:** existing attendees query in legacy path unchanged; new path avoids attendees, caps limit/window. Risk of large window query still bounded at 366 days.
- **Existing `eventsOrNull` behavior drift:** refactor must preserve wake/commitment semantics; keep legacy wrapper behavior tested.
- **Windows baseline test failures:** don't misclassify as regression; compare class names/counts.

## 16. Test Strategy
- **Pure unit tests (JVM, no Android):** `CalendarPlanTest` (month/week/habits default/filter/preview/overflow/dayCell/no agenda/routines/midnight); `CalendarReadWindow` tests inside `CalendarReadToolTest` (window parsing, DST, bounds, error codes, formatting via fake `CalendarEventsSource`); Settings persistence `CalendarHabitsPrefTest` (Robolectric).
- **Robolectric cursor/provider tests:** `WakesCalendarReadTest` with `MatrixCursor`/permissions (canceled skip, overlap, all-day, limit/truncated, permission/provider failure, ordering, legacy `eventsOrNull` regression).
- **Compose/Robolectric UI tests:** rewritten `CalendarBehaviourTest`, `CalendarAgendaTest`, `CalendarWeekTest`, `CalendarSwipeTest` covering hidden-by-default, toggle selected state and persistence callback, chips/+N, selected panel full list/actions/empty, existing navigation/clock rules; `TargetSizeTest` with habits chip and quick actions; `CalendarShotsTest` light/dark screenshots for month/week/default and habits-shown states.
- **Gates:** `PromptCoverageTest` (tool coverage, runtime registry, main prompt facts, helper isolation, block budget, meeting sentence), `AppKnowledgeTest` (acceptance facts, budget), `SettingsGuideTest` (43 rows/13 sections unchanged), `LanguageGuardTest`; translation script checks all 54 locales; full `./gradlew.bat testDebugUnitTest` compared to Windows baseline.
- **Manual device validation:** `calendar_read` invoked instead of `apps_run`/`COMPOSIO_*`, all-day holiday included, permission-denied and empty/provider-error behavior visible; inspect generated screenshots.

## 17. Acceptance Criteria
- [ ] Drawer working-tree implementation is verified against `TODO.md:19` with targeted tests and translation checks; no regression to fixed rows/groups/footer/routes.
- [ ] Month cells show day number plus up to 3 coloured title chips and `+N` overflow; cells are taller with today/selected/weekend styling and ≥48 dp targets; week mode shows 7 cells; six fixed month rows preserved.
- [ ] Clicking a day selects it and shows the full isolated day list in the panel below (no 14-day/30-entry agenda), with quick add-on-date and plan-day actions using the selected date and localized `calendar_add_on`.
- [ ] Habits are hidden by default from grid chips, grid counts/content descriptions and panel list; a visible ≥48 dp `AppFilterChip` with accessible selected state shows/hides them, persists via `calendar_show_habits` default false, and reads initial value through MainActivity; inactive/archived habits never appear; existing habit tests enable the toggle first.
- [ ] Existing rules remain: month/week toggle, month swipe only, arrows/Today/jump, midnight rollover with single `now`, lifecycle refresh, `weekStart`, selected day in grid, task/habit row navigation, routines omitted.
- [ ] `calendar_read` registered for main and helpers: read-only, configurable from/to/days/limit with bounds, all-day events (including subscribed holidays) formatted as ISO dates, timed events ISO local date-time, chronological output, `truncated`, distinct `permission_denied`/`provider_failure`/`invalid_window`/`invalid_limit` errors and successful empty result.
- [ ] Prompt tells the model to use native `calendar_read` first and fall back to Composio/online calendar only for missing/failed native permission, explicit online account request, or non-native actions; AppKnowledge `calendar_app` and tool coverage updated; `docs/features.md` updated; PromptCoverageTest/SettingsGuideTest/AppKnowledgeTest pass; AppKnowledge main block < 6000 chars.
- [ ] Strings in all 54 locales pass checkers; light/dark screenshots recorded and inspected; full suite has only documented baseline failures; `assembleDebug` succeeds; device check confirms native tool use and no unintended `apps_run`.
- [ ] Only plan file was created during planning; implementation does not modify `TODO.md`/`docs/todo-archive.md` or unrelated files.

## 18. Final Checklist
- [ ] All steps executed and validated with commands quoted in the implementation handoff.
- [ ] Tests added/updated and passing (targeted, full suite vs baseline, translations, prompt/settings gates).
- [ ] Build clean: `./gradlew.bat :app:assembleDebug`; no new lint/format tooling exists; no project convention violated.
- [ ] Docs updated: `agent/AppKnowledge.kt`, `docs/features.md`, this plan's calendar copy consistency; no stale "30 entries over 14 days" or count-only agenda references remain in app copy/tests/docs.
- [ ] Roborazzi screenshots refreshed/recorded light and dark; device validation recorded or explicitly listed as pending with evidence.
- [ ] No `TODO.md`/`docs/todo-archive.md` edits; drawer closure and calendar/native changes scoped cleanly.
