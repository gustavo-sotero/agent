# Plan: General screen, habit windows/cadence and one-line creation sheets

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-11-27
- **Scope:** Deliver the approved backlog in `docs/ui-ux-audit-2026-11-27.md` — the General screen repagination, single-control dates, habit windows with cadence and a daily target, and the three creation sheets — in the nine approved phases, each ending with a green suite.

> **For agentic workers.** Branch `feat/smart-insistent-reminders`. The working tree is already dirty: every file this plan touches is uncommitted work from earlier sessions (` M`), alongside untracked files such as `ui/TaskDraft.kt`, `ui/ReminderContract.kt`, `ui/DateTimeSheets.kt` and `app/schemas/.../6.json`. **Never revert, stash or "clean" the tree.** Change only the files a step names, run the step's validation before moving on, and commit one phase at a time with the history's area-prefixed subject (`General: …`, `Habits: …`, `Tasks: …`). Do not edit `docs/ui-ux-audit-2026-11-27.md`; it is the approved record.

## Decisions to veto

Each line is a `default — vetoable` decision from §3, with the sentence that flips it.

- **Non-empty `windowEnd` must be later than `preferredTime`** (no overnight windows 22:00→06:00); say "allow windows that cross midnight" and Step 5 drops the DB check and Step 6 adds an end-before-start branch with a "next day" marker.
- **Tapping the habit card adds one step (`+1`), and a long press opens the editor; undo and "Concluir" live in the detail sheet**; say "long press must undo" and Step 9 moves the long press to `onStep(…, -1)` and finds another surface for the editor.
- **Reminders during the window always use the habit's gentle/normal/insistent channel; there is no extra ticking sound and no escalation loop**; say "habits should escalate like tasks" and Step 8 adds `ReminderEscalation.rule` to `Channels.habit`, plus new tests.
- **The daily cap is a fixed 96 slots per habit, with no settings screen for it**; say "let me set a global limit" and the cap becomes a settings value read by `HabitSchedule` in Step 5, with its own test and string.

## 1. Context

The audit approved on 27/11/2026 is the source of truth; this section only records the code facts the steps rely on.

**General screen.** `HomeScreen` (`ui/screens/Home.kt:143-391`) draws eight blocks. Its header carries a back arrow on a drawer destination (`:195-197`) and a date that duplicates the greeting (`:199-200`). "Suas tarefas" is a `SectionHeader` whose `trailing` slot holds two `TextButton`s (`:320-325`) inside a `Row` whose title column is `weight(1f)` (`ui/Components.kt:150-160`), so four items fight for ~328 dp; the pt-BR `home_open_focus` is the 27-character noun "Temporizador de foco aberto" (`res/values-pt-rBR/strings_more.xml`) against the English verb "Open focus timer" (`res/values/strings_more.xml:899`). The next-commitment card is wired to an empty lambda (`MainActivity.kt:842`). `HomeState` already carries `routines`, `notifications24h`, `miniApps` and `people` (`Home.kt:63-88`) that the screen never draws.

**Dates and estimates.** A task's `dueAt` is edited by four preset chips with `selected = ""` (`ui/screens/Tasks.kt:428-437`), a "Sem data" button placed *before* the value it clears (`:438-441`), and an eyebrow + exact-date button (`:443-449`) — three controls for one field, all at 09:00 (`chipInstant`, `:501-510`). `estimateStep` (`ui/TaskPresentation.kt:133-141`) returns a non-null `Int` with a floor of 5, so the minus button at 5 does nothing; the data model already allows `null` (`data/Db.kt:96`).

**Creation sheets.** `TaskDraftFields` (`Tasks.kt:401-499`) shows nine blocks for one required decision, with Notes always open (`:423`) and a half-screen reminder block (`:517-571`). `HabitEditor` (`ui/screens/Habits.kt:327-441`) asks for a full date to keep only the hour (`:397-420`) and duplicates "no reminder" between the time and the intensity chips (`:422-433`). `RoutineEditor` (`ui/screens/Routines.kt:177-233`) opens on 5–7 "when" cards before any time field.

**Habits.** `HabitRow` stores one `preferredTime` and no target (`data/Db.kt:158-175`); `HabitCheckinRow` has a unique `(habitId, date)` index and no counter (`:177-188`). `HabitReminders` arms one exact alarm per habit and re-arms the next day (`triggers/HabitReminders.kt:109-123`), posting with a fixed id and `setOnlyAlertOnce(true)` (`:157`), so a second post is silent. `ack` ends the day on any answer (`:74-92`). Snooze is a single date string per habit (`:99-100`). Quiet hours already exist as a real setting (`triggers/Proactive.kt:21-47`, read at `triggers/Reminders.kt:114`).

**Tests and gates.** `./gradlew testDebugUnitTest` runs everything, including the translation check (`TranslationsCheckTest`) and Roborazzi (`roborazzi.test.record=true`). `scripts/check-translations.py` compares every `values-<locale>` with `values/` (keys, placeholders, escaping, plural categories, no English left). Room is at version 6 with `fallbackToDestructiveMigration(true)` (`data/Db.kt:468-509`); `room-ktx` is already a dependency (`app/build.gradle.kts:135-136`), so `withTransaction` needs no new artifact.

## 2. Goal and Non-Goals

**Goal.** The user can (a) open a General screen that is short, starts something, and shows their day; (b) create a task from one screen where only the title is required; (c) say "water, 08:00–22:00, every 2 h, 8 glasses" and have the app keep reminding until 8/8, without extra toasts after completion and never inside quiet hours; (d) pick a date in one control and reach "no estimate" again.

**Not in scope.** Merging habits and routines into one model; location/sensor-adaptive reminders; syncing habits to the paired computer; the app widget and the quick-settings tile (the audit lists them under Phase 9 but states they are not a prerequisite, so they get their own plan after this one); redesigning the watch, host, `tools/` scripts or `openui` output. `"Início" → "Geral"` changes the visible label only; route `"home"` and `Home.kt` keep their names.

## 3. Decisions

`Source` is one of `user-confirmed`, `evidence <path:line>`, `judgment`, `default — vetoable`. Every vetoable row is listed in **Decisions to veto** above.

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| 1 | Task header: title + count pill, one `MoreVert` menu with "Abrir foco"/"Ver todas" | user-confirmed (audit A.1) | keep two buttons, move to a second line | the slot is where the line breaks; a menu removes both competitors |
| 2 | Fix `home_open_focus` to a verb in all 55 locales | evidence `res/values/strings_more.xml:899` vs pt-BR | leave translation, shrink layout | the pt-BR string alone is the widest item on the line |
| 3 | Estimate: minus at the floor yields `null` (drawn `—`), no extra chip | user-confirmed (audit A.2) | "Sem estimativa" chip | the data already models `null`; one control, one path back |
| 4 | One date control: "Quando" row opens a sheet with presets, exact date and "Sem data" | user-confirmed (audit A.3) | real chip selection + "Outra data…" | one visible value; no preset-detection rule to maintain |
| 5 | Sheet presets compute 09:00 on the chosen day, exactly as `chipInstant` does today | evidence `ui/screens/Tasks.kt:501-510` | keep chips async with the sheet | behaviour must not change, only its container |
| 6 | "Início" → "Geral"; the screen keeps the back arrow to the chat | user-confirmed, reversed on 2026-11-28 (the chat is the app's main page, so every other page carries the way back) | no arrow ("root destination", the original decision) | the chat is where the app starts and returns to; a page beside it still needs a visible way back, the same one the other drawer pages have |
| 7 | Label translation uses each locale's natural word (Overview/Übersicht/Panorama), not a literal "general" | judgment (copy) | literal translation | 55 locales; a literal reads like a settings category |
| 8 | General layout: short header, status line, "Agora", needs (2 + N), to-dos (3 + N), quick capture, "your day in numbers" | user-confirmed (audit A.5) | reskin of the current eight blocks | the screen exists to start the day, not to summarize everything |
| 9 | The digest reuses `HomeState`, extended with `habits`/`habitMarks`; no new query and no new screen | evidence `ui/screens/Home.kt:63-88` + `MainActivity.kt:277-286` | load habits inside the screen | the flows already loaded in `MainActivity` feed the new fields; no extra DAO call |
| 10 | Next commitment opens the tasks route, and Step 10 adds `Routes.Tasks = "tasks"` (`ui/Routes.kt` has no such constant today) | evidence `MainActivity.kt:842` (empty lambda) + `ui/Routes.kt`; constant name `judgment` | open the plan sheet | the card's content is a task; the plan is already a button away |
| 11 | `TaskDraft`/`TaskDraftSaver` and every DB column stay untouched by the sheet work | evidence `ui/TaskDraft.kt:15-108` | rewrite the draft model | the change is presentation; keeping the draft keeps undo/save semantics |
| 12 | Habit target and cadence live in `HabitRow` (`dailyTarget`, `unit`, `windowEnd`, `everyMin`, `maxPerDay`) | user-confirmed (audit B.3) | separate "recurring reminder" entity | one habit type in UI, scheduler and agent |
| 13 | `preferredTime` is the window start when `windowEnd` is set | user-confirmed (audit B.3) | new `windowStart` column | no data migration of existing times; empty `windowEnd` means single time |
| 14 | A non-empty `windowEnd` must be later than `preferredTime` | default — vetoable | allow crossing midnight | keeps slot math and the editor free of day-boundary rules |
| 15 | Check-in counts `count`, and `state` stays stored for compatibility | evidence `data/Db.kt:177-188` + `HabitPlan.rate()` | derive state only | old rows keep meaning; `count` is additive |
| 16 | `dailyTarget = 1` reproduces today exactly, including stored `state` | user-confirmed (audit B.3) | new default 8 for water-like titles | nobody's habit changes behaviour on upgrade |
| 17 | Meta suggested = number of slots in the window; a target above it only warns | user-confirmed (audit B.3) | block the target | the user may want two glasses per reminder |
| 18 | Quiet hours always win over the window, including "insistent" — reversed on 2026-11-29 for the one habit the user marks urgent (see 26) | user-confirmed (audit B.4.3) | let insistent break through | overnight silence stays the app's promise for every habit that does not explicitly ask to break it |
| 19 | Card tap = `+1` when the target is above 1, done/undo toggle when it is 1; a long press opens the editor; "Concluir" and "−1" live in the detail sheet | default — vetoable | long press undoes | the card is currently one `AppCard(onClick)` whose MoreVert also opens the editor (`Habits.kt:180,199`), so long press is free and the ring stays a read-only indicator |
| 20 | `+1`/`Concluir` write `count` and re-derive `done`/`partial`; undo restores the previous count | user-confirmed (audit B.4.2) | keep `pset partial` | "partial" alone cannot say 3 of 8 |
| 21 | Snooze becomes `snooze_at_$id` (epoch ms) and silence is `silenced_date_$id` | evidence `HabitReminders.kt:94-103` | reuse the date key | two snoozes in a day must not overwrite each other |
| 22 | Cadence re-posts on the same notification id with `onlyAlertOnce = false` for multi-slot habits | evidence `HabitReminders.kt:157` | per-slot ids + group | one live card per habit, and it must actually alert |
| 23 | Ignoring two consecutive slots doubles the interval (max ×4) until the end of the window, reset next day | user-confirmed (audit B.4.3) | fixed interval all day | anti-fatigue without a new setting |
| 24 | Cap of 96 slots per habit-day, and the editor warns when the target and the slot count look like spam | default — vetoable | no cap, or a user-set cap | a 30-minute cadence over 18 h is 36; 96 is a hard ceiling, not a feature |
| 25 | The window is a "how to remind" mode available for any target; with `dailyTarget = 1` it keeps reminding until the first answer of the day | evidence `docs/ui-ux-audit-2026-11-27.md` B.7.1 (mode, not a target feature) | hide the window when target is 1 | "remind me every hour until I do it once" is a legitimate habit, and rule 7 already ends the day on the first answer |
| 26 | Habit reminders never escalate by sound or ring; the channel follows `reminderIntensity` only — since 2026-11-29 an insistent habit may also carry `urgent` (user request), which picks a `_dnd` channel twin and keeps its quiet-hour slot, with no ring and no repeat | default — vetoable | reuse `ReminderEscalation.rule` | the audit's copy promise ("never a scolding") and DND trust hold: urgency is one switch, offered only by the insistent profile |
| 27 | New strings go through `values/` only in this plan; translations land in Step 2 for renames and in each feature step for new keys | evidence `scripts/check-translations.py` + test gate | translate at the end | a green suite requires every locale to carry every key |
| 28 | Agent parity (`habit_add/update/list`) ships in Phase 9, but the tools accept the new fields form day one of Phase 4 | user-confirmed (audit B.8/D) | wait for Phase 9 | otherwise the agent creates habits the editor silently rewrites |
| 29 | Drawer grouping is Phase 9 and uses two eyebrow labels; no route changes | user-confirmed (audit C.3) | restructure navigation | grouping is presentational; deep links stay valid |
| 30 | Roborazzi baselines are re-recorded once per phase with `roborazzi.test.record=true` | evidence `app/build.gradle.kts` (record flag) | record at the end | a phase review needs the picture of that phase |
| 31 | A routine's "Lembrete" is the alert its run posts, using the task reminder engine (intensity, sound, tries, gap, ring, DND), stored on `TriggerRow` and honoured by `RoutineWorker`/`runBackground`; `none` keeps today's plain notification | user request, decided by the orchestrator on 2026-11-28 | a separate routine-reminder engine; a pre-run heads-up; reminders task-only | the routine creation screen offered no reminder settings at all, and a routine's own notification is the one reminder it can honestly own |

## 4. Architecture

One pure scheduling core, one presentation layer per surface, and the existing alarm/notification plumbing unchanged in shape.

```mermaid
flowchart TD
  subgraph data
    HR[HabitRow + window/target/cadence]
    HC[HabitCheckinRow + count]
    MIG[MIGRATION_6_7]
  end
  subgraph pure
    HP[HabitPlan: applies, count, reached]
    HS[HabitSchedule: slots, nextSlot, intervalFor]
    QH[QuietHours]
  end
  subgraph runtime
    SYNC[HabitReminders.syncAll]
    FIRE[HabitReminders.fire]
    POST[post + actions]
    ACK[HabitActionReceiver -> ack/snooze/silence]
  end
  subgraph ui
    ED[HabitEditor: target + window + preview]
    CARD[TodayCard: ring + plus pill]
    GEN[HomeScreen: digest]
    TASK[TaskDraftFields: Quando/Nota/Mais]
  end
  HR --> HP
  HC --> HP
  HR --> HS
  QH --> HS
  HS --> SYNC
  SYNC --> FIRE
  HP --> FIRE
  FIRE --> POST
  POST --> ACK
  ACK --> HC
  ACK --> SYNC
  ED --> HR
  HC --> CARD
  HP --> CARD
  HP --> GEN
```

New/changed units:

| Unit | File | Role |
|---|---|---|
| `HabitSchedule` (new) | `habits/HabitSchedule.kt` | pure slot math: `slots`, `nextSlot`, `slotCount`, `intervalFor`; no Android, no DB |
| `HabitPlan` (extend) | `habits/HabitPlan.kt` | `count(mark)`, `reached(habit, mark)`, `dayProgress(habit, marks)` next to `applies` |
| `HabitWhenSheet` (new) | `ui/HabitSheets.kt` | the window mode's start/end/interval editor plus its slot-count preview; the target chips stay in `HabitEditor` |
| `TaskWhenSheet` (new) | `ui/TaskWhenSheet.kt` | presets + exact + none over `dueAt` |
| `TimeSheet` (move) | `ui/TimeSheet.kt` | the current `private TimeSheet` in `ReliabilityQuietHours.kt:202-217`, now public |
| `TaskDraftFields` (reshape) | `ui/screens/Tasks.kt` | title, Quando row, Lembrete row, `+ Notas`, `+ Mais opções` |
| `HomeDigest` (new) | `ui/HomeDigest.kt` | pure `build(HomeState): List<DigestItem>` for the "day in numbers" strip |
| `SectionHeader` (strengthen) | `ui/Components.kt` | optional `trailing` contract: single item, `maxLines = 1` |
| `HabitReminders` (rework internals) | `triggers/HabitReminders.kt` | slot-based `nextAt`, count-aware skip, silent-once off for cadence, silence action |
| `AppDrawerContent` (regroup) | `ui/AppUi.kt` | two labeled groups, habits badge |

The reason for the pure `HabitSchedule` split: slot rules (window inclusive, quiet hours, cap, doubling) are the part most likely to be wrong, and they must be tested without Robolectric, alarms or a database. `HabitReminders` keeps its public surface (`syncAll`, `fire`, `ack`, `snooze`, `notificationId`) so `Alarms` (`system/Alarms.kt:111-117`) and the receiver stay untouched except for the new action.

## 5. Contracts

### 5.1 Database (version 6 → 7)

```kotlin
// data/Db.kt — HabitRow
val preferredTime: String = "08:00", // single time, or window start when windowEnd is set
val windowEnd: String = "",          // "22:00"; "" = no window (today's behaviour)
val everyMin: Int = 0,               // 0 = one reminder; 15..720 (presets are 30/60/120/180/240, a custom value is any integer in range)
val dailyTarget: Int = 1,            // 1 = binary (today); 8 = eight glasses
val unit: String = "",               // "glasses", "pages"; "" = no unit
val maxPerDay: Int = 0,              // 0 = derive from the window; never above 96

// data/Db.kt — HabitCheckinRow
val count: Int = 0, // done/partial are presentation; count is the truth for target > 1
```

Normalisation on save (UI and tools): `windowEnd` trimmed to `HH:mm` or `""`; `everyMin == 0` clears `windowEnd`; `dailyTarget` in `1..99`; `unit` trimmed, max 12 chars; `maxPerDay` in `0..96`. Room's `@ColumnInfo(defaultValue = …)` is not needed for correctness because every insert comes from the model defaults, but the migration SQL carries `DEFAULT` values for old rows.

### 5.2 Pure scheduling API

```kotlin
object HabitSchedule {
    const val MAX_SLOTS = 96
    /** Slot instants for [date], ascending, inclusive of windowEnd, never inside [quiet]. */
    fun slots(habit: HabitRow, date: LocalDate, quiet: QuietHours): List<LocalDateTime>
    /** First slot after [now] on an applicable day whose target is not reached and that is not silenced/paused. */
    fun nextSlot(habit: HabitRow, now: ZonedDateTime, date: LocalDate, mark: HabitMark?, quiet: QuietHours): ZonedDateTime?
    /** Interval used at [slotIndex], after the ignore-doubling rule. */
    fun intervalFor(habit: HabitRow, ignoredInARow: Int): Int
}

/** "done" | "partial" | "paused" | "not_applicable" plus the counter. */
data class HabitMark(val state: String?, val count: Int) {
    val answered: Boolean get() = state == HabitPlan.PAUSED || state == HabitPlan.NOT_APPLICABLE
}
```

`HabitMark` replaces the raw `String?` in `HabitMarks` (`ui/screens/Habits.kt:71`) and in `TodayCard`/`WeekCard`/`HabitDetailSheet`; `HabitPlan.rate`, `dayStreak` and `weeklyProgress` accept the mark and treat `count >= dailyTarget` as done, so streaks keep working with targets.

### 5.3 Editor and card API

```kotlin
// ui/screens/Habits.kt
HabitEditor(habit: HabitRow?, onSave: (HabitRow) -> Unit, onDismiss: () -> Unit,
            quiet: QuietHours = QuietHours())

// ui/HabitSheets.kt — the window mode's editor; the only place that writes start/end/everyMin
HabitWhenSheet(
    start: String, end: String, everyMin: Int, slotCount: Int,
    onDismiss: () -> Unit,
    onSave: (start: String, end: String, everyMin: Int) -> Unit,
)

// ui/screens/Habits.kt — two new callbacks next to the existing ones (all defaulted, as today)
data class HabitActions(
    val onBack: () -> Unit = {},
    val onCheck: (HabitRow, LocalDate, String) -> Unit = { _, _, _ -> }, // pause/skip
    val onUndo: (HabitRow, LocalDate) -> Unit = { _, _ -> },
    val onStep: (HabitRow, LocalDate, Int) -> Unit = { _, _, _ -> },     // +1 / -1, backed by HabitReminders.record
    val onSilence: (HabitRow, LocalDate) -> Unit = { _, _ -> },
    val onSave: (HabitRow) -> Unit = {},
    val onArchive: (HabitRow) -> Unit = {},
)
```

### 5.4 Task presentation API

```kotlin
// ui/TaskPresentation.kt
fun estimateStep(current: Int?, up: Boolean): Int?   // up: null -> 5, capped at 480; down: null -> null, 5 -> null, else -5
fun whenLabel(dueAt: Long?, now: ZonedDateTime): String
// "No date" | "Today, 09:00" | "Tomorrow, 09:00" | "Sat 29 Nov, 09:00" | "Thu 3 Dec, 09:00"

// ui/screens/Tasks.kt — the sheet's row, used by both create and edit
@Composable fun WhenRow(dueAt: Long?, onChange: (Long?) -> Unit)
@Composable fun ReminderRow(draft: TaskDraft, onChange: (TaskDraft) -> Unit)
```

`estimateStep`'s only call site is `Tasks.kt:454/458`; the import at `Tasks.kt:27` and the assertions in `TasksBehaviourTest:170-175` are its other references (`TaskPresentationTest` has none today).

### 5.5 Home digest and drawer counts

```kotlin
// ui/HomeDigest.kt
data class DigestItem(val key: String, val value: Int, val target: Int?)
fun digest(state: HomeState, habits: List<HabitRow>, marks: HabitMarks, today: LocalDate): List<DigestItem>

// ui/screens/Home.kt — new field, same rendering budget
data class HomeState(..., val habits: List<HabitRow> = emptyList(), val habitMarks: HabitMarks = emptyMap())

// ui/AppUi.kt
data class NavCounts(..., val habits: Int = 0) // shown as "3/5" via habits_day_count
```

`HomeState.habits` is filled in `MainActivity.kt:681-684` from the flow already loaded at `:277-286` — no new DAO call.

## 6. Data Flow

**Water, 08:00–22:00, every 2 h, target 8, quiet 23:00–07:00.**

1. `HabitEditor` saves `preferredTime=08:00, windowEnd=22:00, everyMin=120, dailyTarget=8, unit="glasses"`; `onSave` → `insert/update` → `HabitReminders.syncAll(force = true)` (`MainActivity.kt:1183-1188`).
2. `syncAll` cancels the habit's alarm (`Alarms.ACTION_HABIT`, id) and asks `HabitSchedule.nextSlot`. No check-in today → 08:00 if now < 08:00, else the next multiple of 2 h ≤ 22:00; inside quiet hours → next day's first slot.
3. `Alarms` fires → `HabitReminders.fire` reads `silenced_date_$id`/`snooze_at_$id`, re-derives `mark`, checks `HabitPlan.reached`; if reached, re-arms tomorrow and returns without posting.
4. Otherwise `post` with `onlyAlertOnce = (slotCount == 1)`, title `"Water"`, text `"3 of 8"`, progress, actions `[+1] [Concluir] [Silenciar hoje] [Adiar 30 min]`; before posting, `fire` arms the **next slot of today** (or tomorrow's first when the window is done), so a killed process never loses the day.
5. `+1` → `HabitActionReceiver` → `ack(count = old + 1)` inside `withTransaction`: read today's row (or a zero row), write `count`, derive `state` (`done` when `count >= target`, else `partial`), cancel the notification, and re-arm: if `done`, tomorrow's first slot; else the next slot. Response `Concluir` writes `count = target, state = done`; `Pular`/`Pausar` write the state as today with `count` unchanged; `Silenciar hoje` writes `silenced_date_$id` and cancels the rest of the day; `Adiar 30 min` writes `snooze_at_$id = now + 30 min` and arms exactly that instant.
6. The screen observes `checkinsFlow` (`MainActivity.kt:277-286`) → `HabitMarks` map → `TodayCard` draws `3/8` and the ring. Tapping the card calls `onStep(habit, today, +1)`; the same `ack` path runs, so screen and notification cannot drift.
7. Midnight: `date` changes, `nextSlot` starts from the new date, `snooze_at` is in the past and ignored, `silenced_date` no longer matches. Streak and rate read counts through `HabitPlan`.
8. Undo and `Concluir` live in the detail sheet: `onUndo` deletes the row when `count ≤ 1`, otherwise `onStep(…, -1)`; `Concluir` writes the target. The card's long press opens the editor, and undo does not re-post a notification.

Task side: the "Quando" row writes `draft.dueAt` (preset, exact or null) and the "Lembrete" row writes `draft.reminder*`; nothing is committed until the primary action, which still calls `TaskDraft.applyTo`/`toNewRow`.

## 7. Integrations and Dependencies

| Dependency | Use | Failure mode / handling |
|---|---|---|
| Room 2.7.0 / KSP | new columns + `MIGRATION_6_7` | migration test fails the build; `fallbackToDestructiveMigration` stays as the last resort |
| `AlarmManager` exact alarms (`system/Alarms.kt`, `system/ExactAlarms.kt`) | one alarm per habit | permission denied → `syncAll` keeps the habit inactive and the existing permission UI stays the only prompt |
| Notification channels (`system/Channels.kt:17-35`) | same channel per intensity | channel deleted by the user → Android drops the post silently; no retry loop |
| Settings `quiet_hours` (`triggers/Proactive.kt`, `triggers/Reminders.kt:114`) | filter slots | malformed value → `QuietHours()` default (23:00–07:00) |
| Compose Material 3 / `LinearProgressIndicator`/`CircularProgressIndicator` | ring and progress | no new library |
| `room-ktx` | `withTransaction` for read-modify-write of `count` | already present (`app/build.gradle.kts:135-136`) |
| 55 locale folders + `scripts/check-translations.py` | every new key | missing key fails `TranslationsCheckTest` |

No new Gradle dependency, no manifest change beyond the existing receiver's new action constant, no new exported component.

## 8. Business Rules

1. `applies(habit, date)` keeps meaning "the frequency predicts this day"; the window never changes `applies`, so `rate`, `dayStreak` and `weeklyProgress` keep their definitions.
2. Slots start at `preferredTime`, step by `everyMin`, and the last slot is `<= windowEnd` (end inclusive). 08:00–22:00 at 60 min = 15 slots; at 120 min = 8.
3. `everyMin == 0` or `windowEnd == ""` → exactly one slot at `preferredTime`.
4. A slot inside quiet hours is dropped, never shifted; if the whole window is quiet, the day has no reminders and the next one is computed normally.
5. A non-empty `windowEnd` must be strictly later than `preferredTime` (same day, `HH:mm` lexicographic compare after `parseClock`).
6. `slots(...).size` is capped at `maxPerDay` when `maxPerDay > 0`, and at 96 always; the editor preview shows the resulting count.
7. `dailyTarget = 1` with `count` absent behaves as today: any answer stores the state and ends the day's cadence.
8. `count >= dailyTarget` → `state = done`; `0 < count < dailyTarget` → `partial`; `count` never exceeds `dailyTarget` through the UI (`+1` at target is a no-op that opens the card detail instead).
9. `paused` and `not_applicable` end the day for that habit; editing the habit later the same day does not resurrect it.
10. `silenced_date_$id == today` suppresses posts but not manual `+1`.
11. `snooze_at_$id` wins over the cadence for exactly that instant, then the cadence resumes at the next natural slot greater than `now`.
12. Two consecutive ignored slots (no answer for slot *n* and *n+1*) double the interval from slot *n+2* (×2, then ×4 max) until tomorrow; any answer resets the counter.
13. The notification title is the habit title and the body is `count of target · unit`; the generic `habit_due` is used only when `dailyTarget == 1` and no unit exists.
14. Undo from the screen removes one increment; at `count == 1` it deletes the row, which is exactly today's `deleteCheckin`.
15. The digest counts: tasks open, tasks overdue (today), habits done/expected today, and the next reminder among habits whose day is not done. Values are integers; `target` is non-null only for habits.

## 9. Error Handling

| Failure | Behaviour |
|---|---|
| Malformed `preferredTime`/`windowEnd` | fall back to 08:00 / no window; log at debug level; never throw from `fire` |
| Window end ≤ start after a manual DB edit | `slots` returns the single `preferredTime` slot; editor refuses to save with `habits_time_invalid` |
| `nextSlot` null (no applicable day in 366) | cancel the alarm, keep the row; `syncAll` logs once |
| Alarm fires with the habit archived/deleted | existing guards (`HabitReminders.kt:50-56`) return before posting |
| Notification blocked / channel gone | `notify` is wrapped by the platform; do not retry, do not crash; the next slot still arms |
| Room write fails inside `ack` | `withTransaction` rolls back; receiver finishes without acknowledging the action, so the notification stays and the user can retry |
| Two rapid `+1` taps (notification + screen) | the transaction reads the row after acquiring the write lock, so increments serialise; no lost count |
| Clock/timezone change or DST | all math on `LocalDate`/`LocalTime`/`ZonedDateTime`; never add milliseconds to compute a slot |
| `estimateStep` at `null` with minus | stays `null`; no-op, not 5 |
| Task sheet saved with a reminder and no date | primary disabled by `canCommit` (`ui/TaskDraft.kt:31`), unchanged |

## 10. Security

No new attack surface: no exported component, no new permission, no network. `HabitActionReceiver` stays as declared; the new action constant goes through the same `PendingIntent` (`FLAG_IMMUTABLE`, existing code) and carries only `habit.id`/`date`. Habit titles are user text rendered through Compose `Text` (no HTML). Notification content on the lock screen stays governed by the channel's existing visibility. The agent tools validate the same ranges as the editor (§5.1) so a model cannot persist a 10 000-slot window.

## 11. Performance

- Slot computation is at most 96 iterations per `syncAll` call, versus up to 366 day checks in `nextAt` today; no allocation of a 366-element list.
- `syncAll` is called on save/check/archive, not per frame; `HomeState`/marks stay `Flow`-driven.
- The digest is computed in `remember(state, habits, marks)` in the screen, from already-loaded lists — no new query, no N+1.
- `TodayCard` with a target adds one small progress drawable per visible habit (≤ 20 active habits typical).
- Notification posts are one per slot per habit, bounded by 96/day/habit; the doubling rule cuts the realistic maximum.
- The tasks sheet keeps one `TaskDraft` state object; collapsing Notes/More options does not add recomposition scope.

## 12. Observability

No telemetry sink exists in this project, and this plan does not add one. Add debug-only log lines in `triggers/HabitReminders.kt` using the same logging call the file already uses: arming `habitId`, slot instant, `count/target`, and the reason for skipping (reached, quiet, silenced, snoozed). Never log habit titles at info level. Tests assert behaviour, not log text.

## 13. Migrations

`AppDb` version 6 → 7, exported schema `app/schemas/com.past9.phoneaos.data.AppDb/7.json` committed.

```sql
ALTER TABLE habits ADD COLUMN windowEnd TEXT NOT NULL DEFAULT '';
ALTER TABLE habits ADD COLUMN everyMin INTEGER NOT NULL DEFAULT 0;
ALTER TABLE habits ADD COLUMN dailyTarget INTEGER NOT NULL DEFAULT 1;
ALTER TABLE habits ADD COLUMN unit TEXT NOT NULL DEFAULT '';
ALTER TABLE habits ADD COLUMN maxPerDay INTEGER NOT NULL DEFAULT 0;
ALTER TABLE habit_checkins ADD COLUMN `count` INTEGER NOT NULL DEFAULT 0;
UPDATE habit_checkins SET `count` = 1 WHERE state = 'done';
```

Room quotes `count` in its generated SQL because the name is also a SQL aggregate; the Kotlin property keeps the name with no `@ColumnInfo`.

Register `MIGRATION_6_7` in `AppDb.open()` next to `MIGRATION_5_6` (`data/Db.kt:503-509`); keep `fallbackToDestructiveMigration(true)` (the app is sideloaded and the fallback already exists — removing it would be a separate decision). Ordering: ship the migration and the model change in the same commit (Step 5), before any UI writes the new columns. Rollback: a downgrade is destructive by design; the rehearsal test asserts the upgrade path only. Existing rows: `windowEnd=''`, `everyMin=0`, `dailyTarget=1`, `count=1` for `done`, `0` otherwise — behaviour identical to today.

## 14. Implementation Steps

Each step maps to the approved phase id in `docs/ui-ux-audit-2026-11-27.md` §Parte D. Every step ends with `./gradlew testDebugUnitTest` green on the modules it touches.

### Step 1 — Task section header on one line (Phase 1 / A.1)
- **What:** Replace the two trailing buttons with a count pill on the title line and one `MoreVert` menu ("Abrir foco", "Ver todas"); make `SectionHeader` refuse to squeeze (trailing max one item, `maxLines = 1` on the line); fix `home_open_focus` to a verb in all 55 locales.
- **Where:** `ui/screens/Home.kt:320-348` (modify), `ui/Components.kt:150-160` (modify), `res/values/strings_more.xml` + 54 `values-*/strings_more.xml` (modify). No new string: the pill shows the bare number and its `contentDescription` reuses `plurals home_todos_open`.
- **How:** `SectionHeader` gains `count: Int? = null` and renders a `Surface(shape = CircleShape, color = primaryContainer)` pill with `labelMedium` text; the todos block passes `myTodos.size` and a `trailing` of one `IconButton(MoreVert)` opening a `DropdownMenu` with two `DropdownMenuItem`s calling `actions.onFocus` / `actions.onTasks`. The `home_all` key stays in every locale even though this header stops using it (deleting it would touch 55 files, and an unused key is allowed). Translation: keep the key, change the pt-BR value to "Abrir foco" and audit the other 53 locales for noun forms (the checker only catches English leftovers, so this is a manual read of the diff).
- **Why:** the header is the single widest collision on the screen and the pt-BR string is its widest item; a menu also removes the "mode vs. list exit" ambiguity.
- **Dependencies/Impacts:** none. Affects the "Precisa de você" header only through the stricter component contract (it already passes one trailing `TextButton`, so it keeps compiling).
- **Validation:** `HomeBlocksTest` asserts one count pill and one menu; `HomeShotsTest` re-records light/dark; `TranslationsCheckTest` green; `./gradlew testDebugUnitTest`.

### Step 2 — "Início" → "Geral" and root-destination behaviour (Phase 2 / A.4)
- **Reversed 2026-11-28 (decision 6):** the arrow stays. The chat is the app's main page, so Geral is a page beside it; `MainActivity` passes `onBack = { go(ChatRoute) }` and the header draws the arrow again. The rest of this step (the rename) stands.
- **What:** Rename the visible label in 55 locales; the screen keeps its back arrow to the chat.
- **Where:** `res/values/strings_screens.xml:67` and 54 locale files (modify), `ui/screens/Home.kt:125-126, 193-204` (modify: the `onBack` field and its doc comment, plus the header row), `MainActivity.kt:842-846` (modify: drop the `onBack` argument).
- **How:** `home_tab_home` keeps its key and gets the natural word per locale (`Overview`, `Geral`, `Visão geral`, `Übersicht`, `Panorama`, `概要`, …). `HomeActions.onBack` becomes `(() -> Unit)? = null`, and the header `Row` (`Home.kt:193-204`, drawn by the screen itself, not `SubScreen`) renders the arrow only when it is non-null; the comment at `:125-126` ("Home is a page under the chat…") is rewritten to say the drawer is the way back. `MainActivity` stops passing `onBack`, and system back still pops the pushed `home` entry to chat. Keep the route `"home"` and the file name.
- **Why:** the app opens in chat, so this screen is a destination, not a page; the arrow is one of four header targets the audit flagged.
- **Dependencies/Impacts:** Step 1's header edit is in the same file — rebase locally, do not reorder. `ShellTest:130` clicks the label through `app.getString(R.string.home_tab_home)`, so it reads the resource and needs no expectation change.
- **Validation:** `TranslationsCheckTest` + `LanguageGuardTest` green; `ShellTest` still opens the screen from the drawer; `HomeShotsTest` shows no arrow; `TabletScreensTest` unchanged.

### Step 3 — Estimate back to "no estimate" and one date control (Phase 3 / A.2 + A.3)
- **What:** `estimateStep` returns `Int?` (minus at 5 → `null`); the four chips + "Sem data" + eyebrow become one "Quando" row that opens `TaskWhenSheet`; the row shows the preset name and the hour (`"Amanhã, 09:00"`).
- **Where:** `ui/TaskPresentation.kt:128-141` (modify), `ui/screens/Tasks.kt:401-510` (modify), `ui/TaskWhenSheet.kt` (create), `ui/DateTimeSheets.kt:49-88` (modify: remove `onClear`), `res/values/strings_screens.xml` (add `tasks_other_date`; reuse `tasks_today`, `tasks_tomorrow`, `tasks_weekend`, `tasks_next_week`, `tasks_when_exact`, `tasks_no_date`, `tasks_when`) + 54 locales (modify).
- **How:** `estimateStep(current, up)`: `up` → `(current ?: 0) + STEP` rounded to the grid, clamped to 480; `down` → `current == null` → `null`; `current <= 5` → `null`; else `current - 5`. The estimate row appends `stringResource(R.string.ui_span_min, n)` next to the number. `WhenRow` is a `Surface` row (label `tasks_when`, value `whenLabel(dueAt, now)`, `ChevronRight`, `MinTarget` height, `role = Button`) opening `TaskWhenSheet`: six `ListItem`s (Hoje, Amanhã, Este fim de semana, Semana que vem, Outra data…, Sem data) with a check on the matching preset computed from `dueAt` and `now`; the first four call `chipInstant` unchanged; "Outra data…" pushes the existing `DateTimeSheet`; "Sem data" is shown only when `dueAt != null`. `whenLabel` uses the stored instant and the same date formatting as `dueLabel`, so 09:00 is visible.
- **Why:** one field deserves one control; the data already supports `null`, and the preset math already exists — this moves it, it does not re-invent it.
- **Dependencies/Impacts:** removes the `ChoiceChips` import if unused. `DateTimeSheet` loses its `onClear` parameter: its only caller with `onClear` was `Tasks.kt:491-497`, and the habit editor never passed it, so "Sem data" now lives in `TaskWhenSheet` alone. Edit mode (`TaskDetailSheet`/`TasksScreen`) uses the same `WhenRow`.
- **Validation:** `TasksBehaviourTest` — the `estimateStep` assertions at `:170-175` change (`0, down` → `null`; `7, down` → 5) and gain the null path, plus the sheet cases (open sheet, pick Amanhã, row reads "Amanhã, 09:00"; pick Sem data, row reads "Sem data", primary still enabled with reminder off). `TaskPresentationTest` gains `whenLabel` cases for null/today/tomorrow/other. `TaskShotsTest` light/dark.

### Step 4 — Task creation sheet, format A (Phase 3b / E.3)
- **What:** Reorder `TaskDraftFields` to title → Quando → Lembrete → `+ Notas` → `+ Mais opções`; Notes and the reminder internals collapse behind their rows; keep the primary action and the "O agente faz para mim" secondary.
- **Where:** `ui/screens/Tasks.kt:401-499` and `:599-626` (modify), `ui/ReminderSheet.kt` (create, holding the body of `ReminderFields:517-571`), `ui/TaskDraft.kt` (read-only reference), `res/values/strings_screens.xml` + 54 locales (add `tasks_notes`, `tasks_more_options`, `tasks_more_summary`).
- **How:** `notesOpen = rememberSaveable { mutableStateOf(draft.notes.isNotBlank()) }`; collapsed state is a 48 dp `TextButton`-styled row with `+` and `tasks_notes`; on expand, the same `SheetField` renders in place and requests focus. `MoreRow` toggles `moreOpen`; inside: estimate, difficulty, prerequisite (unchanged controls), and the row label appends a summary when any differs from default (`25 min · difícil`). `ReminderRow` shows `ReminderContract.summary(...)` or `tasks_reminder_none`, opens `ReminderSheet` with the three cards, off, insistent extras, Adjust + preview; without a date it shows the needs-date line and opens `WhenRow` instead. `TaskDraft`, `applyTo`, `toNewRow` and the Saver are untouched.
- **Why:** one required decision should be one screen; the repo already uses this pattern (prerequisite row, Adjust sheet) and the audit chose format A explicitly.
- **Dependencies/Impacts:** needs Step 3's `WhenRow`; `ReminderFields` callers are only `TaskDraftFields`. Accessibility: each collapsed row is a single button with `stateDescription` for expanded/collapsed; the reminder cards keep their own semantics inside the sheet.
- **Validation:** `TasksBehaviourTest` (empty title → primary disabled; reminder without date opens Quando; editing a task with notes shows the field open; editing with a reminder shows the real summary; More options closed with defaults shows no summary), `TaskShotsTest` light/dark re-recorded, semantics assertion for the two expandable rows.

### Step 5 — Schema, migration and pure slot engine (Phase 4 / B.0)
- **What:** Add the six columns, bump Room to 7 with `MIGRATION_6_7`, and introduce `HabitSchedule` + count-aware `HabitPlan` helpers, with no UI change.
- **Where:** `data/Db.kt:158-188, 468-509` (modify), `app/schemas/com.past9.phoneaos.data.AppDb/7.json` (generated, commit), `habits/HabitSchedule.kt` (create), `habits/HabitPlan.kt:16-100` (modify), `tools/HabitTools.kt` (accept/persist the fields, §B.8) (modify), tests (create/modify).
- **How:** exact SQL from §13; `HabitMark` + `count`/`reached` in `HabitPlan`; `slots` builds `LocalTime` steps from `preferredTime` to `windowEnd`, filters quiet hours via `QuietHours.isQuiet`, truncates at `min(maxPerDay, 96)`; `nextSlot` walks today then up to 366 applicable days; `intervalFor` applies the ×2/×4 doubling. `HabitAddTool`/`HabitUpdateTool`/`HabitListTool` gain `window_end`, `every_min`, `daily_target`, `unit`, `max_per_day` with the §5.1 validation and the same normalisation helper the editor will use (place it in `HabitSchedule.normalise(row): HabitRow`, called by both).
- **Why:** the migration and the pure rules must exist before any writer touches the columns; tools are included here so the agent never creates a habit the editor would rewrite.
- **Dependencies/Impacts:** nothing reads the new fields yet; `fallbackToDestructiveMigration` stays. `Schema6MigrationTest` stays as-is; a new `Schema7MigrationTest` copies its harness.
- **Validation:** `./gradlew testDebugUnitTest` with `Schema7MigrationTest` (old rows get defaults, `done` → count 1, column defaults on insert), `HabitPlanTest` (slots 08–22 @60 = 15, @120 = 8, end inclusive, quiet-hours drop, cap 96, DST day, reached-day → null nextSlot), `HabitToolsTest` (new fields round-trip; validation rejects end ≤ start and everyMin 10). Regenerate and commit `7.json`.

### Step 6 — Habit editor: target, window, cadence, preview (Phase 5 / B.1)
- **What:** Rebuild `HabitEditor` around three answers — how often, how many, how to be reminded — with one-time / window / off as one mode control, a live one-line preview, and the shared `TimeSheet`.
- **Where:** `ui/screens/Habits.kt:327-441` (modify), `ui/HabitSheets.kt` (create), `ui/TimeSheet.kt` (create; move from `ui/screens/ReliabilityQuietHours.kt:202-217`, make public and keep the caller working), `ui/screens/ReliabilityQuietHours.kt:180-187` (modify import/call), `res/values/strings_screens.xml` + 54 locales (add `habits_target`, `habits_unit`, `habits_window`, `habits_every`, `habits_preview`, `habits_cadence_count` plural, `habits_target_suggested`, `habits_target_mismatch`; reuse `habits_time_invalid` for an end before the start, `habits_at`, `habits_reminder`, `habits_off`, `tasks_when_exact`).
- **How:** order stays title → frequency → (days/times when the frequency asks, existing behaviour) → **Meta do dia** chips `1 2 3 5 8 outro` + unit field → **Como lembrar** with three `ChoiceChip`s mapping to `(everyMin=0, windowEnd="")`, `(everyMin>0, windowEnd set)`, `(intensity="none")` → preview line built by `HabitSchedule.slots(...).size` and the target (`"Hoje: 08:00–22:00, a cada 2h · 8 lembretes · meta 8 copos"`) → intensity chips (off chip removed, now the mode) → existing `ReminderContract.summary`. Suggested target = slot count, shown as a `TextButton` "usar 8"; a target above slots shows the mismatch line. `HabitWhenSheet` owns the start/end `TimeRow`s and the interval chips (30 min, 1h, 2h, 3h, 4h) plus a custom minutes field; Save returns the three values. The window mode is offered for every target (decision 25). Save stays disabled on blank title or missing start time.
- **Why:** the literal request ("08:00–22:00, every hour or two") is an editor decision, and the preview is the anti-spam contract: the user sees 15 reminders before saving.
- **Dependencies/Impacts:** Step 5's `HabitSchedule.normalise` and `slots`; `HabitTimeTest` drives this composable and its one-text-field assertion must be updated (target unit field is new). `DateTimeSheet` stops being used by the habit editor.
- **Validation:** `HabitTimeTest` (water preset: 08–22/2h/8 → preview text, save enabled; end ≤ start → error, save disabled; target 8 with 4 slots → mismatch line; target 1 with a window keeps the cadence preview), `HabitShotsTest` (editor light/dark, window mode), `TranslationsCheckTest`.

### Step 7 — Routine editor: one "Quando" row (Phase 5b / E.4)
- **What:** Replace the 5–7 kind cards with a single "Quando" row showing the chosen form; the sheet lists the forms with their existing explanations; the form for the chosen kind stays below.
- **Where:** `ui/screens/Routines.kt:214-233` (modify), `ui/RoutineWhenSheet.kt` (create), `res/values/strings.xml`/`strings_screens.xml` (reuse `routines_when`, `routines_kind_*`, `routines_kind_*_sub`; add none if the row can read the existing labels) + locales only if a new key is added.
- **How:** `RoutineWhenSheet(kind, onPick)` renders the same `buildList` (including conditional nightly/watch) as `ChoiceCard`s inside an `AgentSheet`; the row shows `kindIcon(kind)` + `routines_kind_*` + chevron. The spec default logic at `:227` moves into the sheet so picking a kind still initialises `spec`. The template chips (`:201-210`) stay untouched.
- **Why:** five cards answer one question; the audit's rule — never the derived field beside the field that generates it — applies here too.
- **Dependencies/Impacts:** none on habits; `RoutinesTest` asserts the saved trigger shape, which must not change.
- **Validation:** `RoutinesTest` green unchanged, new Roborazzi baseline for the editor, manual check that picking "weekly" still writes `SUN 18:00`.

### Step 8 — Slot-based cadence, silence and per-instant snooze (Phase 6 / B.2)
- **What:** Re-arm per slot instead of per day, post a fresh alert at every slot for multi-slot habits, add "Silenciar hoje", move snooze to a timestamp, and apply the ignore-doubling.
- **Where:** `triggers/HabitReminders.kt:27-202` (modify), `res/values/strings_screens.xml` + 54 locales (add `habits_silence_today`, `habits_progress` "%1$d of %2$d"), `system/Alarms.kt` (unchanged). No manifest change: `HabitActionReceiver` is already declared `android:exported="false"` (`AndroidManifest.xml:605`), the new action travels in the same explicit `PendingIntent`, and `RECEIVE_BOOT_COMPLETED` is already present (`:19`).
- **How:** `syncAll` reads marks and calls `HabitSchedule.nextSlot`; `fire` computes `mark` and the slot list first, returns when reached/silenced/paused, arms the *next* slot before posting, and posts with `onlyAlertOnce = (slots.size == 1)` and `setProgress(target, count, false)` when `target > 1`. `ack` gains `count` in the intent extra; it runs `withTransaction { read → count = min(target, old+delta) → derive state → upsert }`. `snooze` writes `snooze_at_$id` and arms that instant; `fire` deletes the key when consumed. `silence` writes `silenced_date_$id` and cancels today's alarm; `syncAll` clears stale `silenced_date`/`snooze_at` values for other days. The doubling counter lives in prefs `ignored_$id` (increment in `fire` when the slot was posted and the previous slot had no answer; reset in `ack`).
- **Why:** without this, the window feature "works in tests and is silent on the phone" (`setOnlyAlertOnce`), and a second snooze overwrites the first.
- **Dependencies/Impacts:** Steps 5/6 supply the fields; `HabitReminderFlowTest` is a Robolectric harness — real `AlarmManager`/`NotificationManager` through `shadowOf`, `ShadowAlarmManager.setCanScheduleExactAlarms(true)`, `ExactAlarms.intent(ACTION_HABIT, id, 0)` to inspect the armed alarm (`HabitReminderFlowTest.kt:26-70`). Reboot re-arm already exists: `Rearm.all` (`system/Alarms.kt:150-157`) calls `HabitReminders.syncAll(force = true)`, invoked from `Phone.kt:215` on `ACTION_BOOT_COMPLETED`; the test exercises that path rather than adding one.
- **Validation:** `HabitReminderFlowTest` (three posts in a row at 08/10/12; stop at 8/8; no post inside quiet hours; reboot re-arms; interval doubles after two ignored slots and resets after an answer; snooze at 09:15, not 09:00), `HabitPlanTest` unchanged, `HabitShotsTest` unaffected.

### Step 9 — Target counting in the UI and notification (Phase 7 / B.3)
- **What:** `3 of 8` on the card and the notification, `+1` on the card, "Concluir" reaching the target, progress ring, "Silenciar hoje" surfaced in the detail sheet.
- **Where:** `ui/screens/Habits.kt:71, 169-204, 266-325` (modify), `ui/HabitProgress.kt` (create: the ring/segments composable), `ui/Components.kt:162-174` (modify: `AppCard` gains an optional `onLongClick`), `MainActivity.kt:277-286, 1157-1197` (modify: marks carry counts; new `onStep`/`onSilence`), `res/values/strings_screens.xml` + locales (reuse `habits_progress`, `habits_silence_today` from Step 8).
- **How:** `HabitMarks` becomes `Map<Long, Map<LocalDate, HabitMark>>`; the loader groups `state` + `count`. `TodayCard` draws `HabitProgress(count, target)` (a `CircularProgressIndicator` 22 dp for one habit, `LinearProgressIndicator` elsewhere), subtitle `"08:00–22:00 · a cada 2h · 3 de 8"`; the trailing `CheckCircle` becomes a read-only indicator with no click target; the card uses `AppCard(onClick = onStep(+1) when target > 1 else today's toggle, onLongClick = onOpen)`; the detail sheet carries "Concluir" (writes the target) and "−1" (deletes the row at 1). `onStep` in `MainActivity` mirrors `ack` through the same helper (extract `HabitReminders.record(context, habit, date, delta)` and call it from both). Detail sheet shows `3 de 8` per history row and relative dates.
- **Why:** a target habit is a counter; the gesture the user repeats eight times must be one tap that never means "undo by accident".
- **Dependencies/Impacts:** Step 8's `record`/`ack`; `WeekCard` and streaks read counts through `HabitPlan`. `HabitsBehaviourTest` existing toggle assertions change to the pill.
- **Validation:** `HabitsBehaviourTest` (card tap → partial, taps to target → done, tap at target no-op, long press opens the editor, detail "−1" decrements and deletes at 1, "Concluir" writes the target from screen and notification), `HabitShotsTest` (card with 3/8, card done), `HabitToolsTest` unchanged.

### Step 10 — General repagination and "your day in numbers" (Phase 8 / A.5)
- **What:** Rebuild the General screen: short header, agent status line, "Agora" (clickable next commitment), needs (2 + N), to-dos (3 + N), quick capture, digest strip with habits; remove the eight-block pile-up.
- **Where:** `ui/screens/Home.kt:143-391, 456-569` (modify), `ui/HomeDigest.kt` (create), `MainActivity.kt:681-684, 822-855` (modify), `ui/Routes.kt` (modify: add `const val Tasks = "tasks"`), `res/values/strings_screens.xml` + 54 locales (add `home_digest`, `home_digest_tasks`, `home_digest_overdue`, `home_digest_habits`, `home_digest_next`, `home_capture`).
- **How:** header = short date (`qui, 27 nov`) + greeting + settings; agent card becomes a `Surface` row (48 dp avatar, `nowLine`, call icon) and the focus goal becomes its own strip with progress; "Agora" renders `CommitmentBlock`/`TimelineBlock` with `onClick = { actions.onTasks() }` — add `const val Tasks = "tasks"` to `ui/Routes.kt` and wire `MainActivity.kt:842` to `go(Routes.Tasks)`; needs `.take(2)`; to-dos `.take(3)` with Step 1's header; a `FloatingActionButton` (or a 48 dp `Button` above the digest when a FAB would collide with the shell) opens `AddTaskSheet` through a new `HomeActions.onCapture`; digest = `digest(state, habits, marks, today)` rendered as four count chips (label + number). `miniApps` and `people` stay in `HomeState` (other callers may read them) and simply stop being drawn here.
- **Why:** the screen is the first thing the user sees and today it summarizes more than it enables; the digest is the "more interesting for the user" the audit approved, built entirely from data already loaded.
- **Dependencies/Impacts:** depends on Step 9's counts for the habits chip and Step 1's header; `HomeShotsTest` baselines change wholesale, `HomeBlocksTest` gets a digest assertion; `TabletScreensTest` needs the EXPANDED layout re-check.
- **Validation:** `HomeDigestTest` (new, pure: counts, empty state, target), `HomeBlocksTest`, `HomeShotsTest` light/dark (phone + tablet), `MainThreadReadsTest` green (no DB read in composition).

### Step 11 — Agent parity, templates, drawer, empty states (Phase 9 / B.8 + C)
- **What:** Finish the audit's C list: habit tool parity, ready-made habit templates, habits badge in the drawer, grouped drawer, empty states with actions, `habits_sub` showing today's count, relative history dates. The widget/tile stays out (Non-Goals).
- **Where:** `tools/HabitTools.kt` (already partly done in Step 5; add `habit_list` output + descriptions), `ui/screens/Habits.kt:117-125, 94-101` (empty state + templates), `ui/AppUi.kt:154-186` (groups + badge), `MainActivity.kt:735` (counts), `res/values/strings_screens.xml` + locales (`habits_template_water`, `habits_template_walk`, `habits_template_read`, `habits_day_count`, `ui_drawer_your_day`, `ui_drawer_agent`, `habits_empty_action`).
- **How:** templates are three `AssistChip`s in the empty state that open `HabitEditor` with a pre-filled `HabitRow` (water: 08–22/120/8/"copos"; walk: 18:00 target 1; read: 21:00 target 1); `EmptyState`'s existing `action` slot (`ui/Components.kt:241-255`) carries the button. Drawer: two eyebrow labels ("Seu dia": chat, general, tasks, habits; "Agente": memory, routines, browser, connections; settings stays at the bottom) reusing the `Item()` signature. Habit badge = `digest` habit count as `"3/5"` via `habits_day_count`; `NavCounts.habits` filled in `MainActivity.kt:735`.
- **Why:** the audit approved all ten C items; most are one-liners once the data exists, and the badge removes a screen open per day.
- **Dependencies/Impacts:** needs Steps 5–10; `MainThreadReadsTest` guards the counts. The drawer grouping adds two eyebrow rows but changes no item label, so `ShellTest`'s label clicks keep working.
- **Validation:** `HabitToolsTest` (list returns the new fields; add via tool then edit in the editor keeps the window), new `HabitsEmptyTest` (three templates open a pre-filled editor), `TranslationsCheckTest`, `HomeShotsTest`/drawer screenshot, `./gradlew testDebugUnitTest`.

## 15. Risks and Impacts

| Risk | Likelihood / impact | Mitigation |
|---|---|---|
| Silent cadence on device (`onlyAlertOnce`) | high if missed / feature looks broken | Step 8 changes it explicitly; `HabitReminderFlowTest` counts posts; manual device check in Step 8 |
| Migration loses check-in meaning | medium / high | add-only SQL, `done → 1`, rehearsal test on a v5-created DB; destructive fallback already present |
| Streak/rate regressions once counts exist | medium / medium | `HabitPlan` tests extended; `applies` untouched |
| Header/General redesign breaks screenshots for unrelated tests | high / low | re-record baselines per phase; `HomeShotsTest` is the only consumer |
| 55-locale churn blocks a phase | medium / low | `TranslationsCheckTest` catches missing keys; `home_tab_home` values are short and unambiguous |
| Agent creates a habit the editor rewrites | medium / medium | tools and editor share `HabitSchedule.normalise` from Step 5 |
| Task sheet hides a control the user needs | low / medium | the "Mais opções" row always summarizes non-default values |
| Dirty tree mixes plan changes with earlier work | high / medium | change only listed files; commit per phase; never revert |

Blast radius: `Home`, `Tasks`, `Habits`, `AppUi`, `TaskPresentation`, `HabitPlan`, `HabitReminders`, `HabitTools`, `Db`, three new UI files, one new pure file, strings in 55 locales. No change to `wear/`, `host/`, `tools/`, `scripts/`, `openui`, remote or the watch faces.

## 16. Test Strategy

- **Pure JVM (no Robolectric):** `HabitScheduleTest` (slots, inclusive end, quiet hours, cap, DST, nextSlot with reached/silenced/paused, interval doubling), `HomeDigestTest`, `TaskPresentationTest` (`whenLabel` only — the `estimateStep` assertions live in `TasksBehaviourTest`).
- **Robolectric + Compose:** `HabitTimeTest` (editor modes/preview/mismatch), `HabitsBehaviourTest` (+1/undo/concluir/long press), `TasksBehaviourTest` (Quando row, notes collapse, reminder row, primary enabled), `HabitsEmptyTest` (templates), `HabitShotsTest`/`TaskShotsTest`/`HomeShotsTest`/`RoutinesTest` screenshots re-recorded light and dark.
- **Room:** `Schema7MigrationTest` mirroring `Schema6MigrationTest` (v6 DB → migrate → defaults + `done → count 1`; insert with model defaults).
- **Scheduling:** `HabitReminderFlowTest` (consecutive slots, target reached, quiet hours, snooze timestamp, silence, reboot/re-arm, doubling).
- **Tools:** `HabitToolsTest` (new fields round-trip, validation ranges, list output).
- **Gates:** `./gradlew testDebugUnitTest` per step; `python3 scripts/check-translations.py` after every string change; Roborazzi record flag confirmed on before re-recording (`roborazzi.test.record=true`).

Fixtures: none new beyond a `HabitRow.water()` test factory and a fixed `now` passed into pure functions; notification tests keep `HabitReminderFlowTest`'s Robolectric harness (real `AlarmManager`/`NotificationManager` through `shadowOf`, `ShadowAlarmManager.setCanScheduleExactAlarms(true)`, `ExactAlarms.intent(ACTION_HABIT, id, 0)` to read the armed alarm).

## 17. Acceptance Criteria

- [ ] "Suas tarefas" renders on one line with a count and one menu; `home_open_focus` is a verb in all locales; no `SectionHeader` trailing can push the title to two lines.
- [ ] The drawer shows "Geral"/"Overview" per locale, the screen carries a back arrow to the chat like the other drawer pages, and back navigation from a pushed page still returns to chat.
- [ ] Minus at 5 turns the estimate into `—`; `+` from `—` gives 5; 480 is the ceiling; the number shows its unit.
- [ ] The task sheet has exactly one date control; its sheet offers today/tomorrow/weekend/next week/exact/none, marks the current preset, and shows the hour in the row.
- [ ] Creating a task requires typing only a title; notes and estimate/difficulty/prerequisite are behind two `+` rows; editing a task with notes opens them.
- [ ] A habit can be created as 08:00–22:00 every 2 h with target 8 "copos"; the editor previews the slot count before saving; a target above the slot count only warns.
- [ ] Reminders fire at every slot, show `3 de 8` with a progress bar, never fire inside quiet hours, stop at 8/8, survive reboot, and re-alert on each slot (device check).
- [ ] Tapping the habit card adds one glass and long-pressing it opens the editor; the detail sheet carries "−1" and "Concluir"; "Pular", "Pausar", "Silenciar hoje" and "Adiar 30 min" all behave as specified; snoozing twice in a day does not overwrite.
- [ ] `dailyTarget = 1` and an untouched habit behave exactly as before the change, including stored state and streaks.
- [ ] The General shows the short header, a working next-commitment card, needs (2 + N), to-dos (3 + N), a quick-capture entry and a digest including habits.
- [ ] The routine editor opens on one "Quando" row; picking a form still writes the same spec as today.
- [ ] Migration 6→7 preserves every row; new columns have the documented defaults.
- [ ] `./gradlew testDebugUnitTest` green at every phase; `scripts/check-translations.py` clean.

## 18. Final Checklist

- [ ] All eleven steps executed in the approved order; each committed on its own with an area-prefixed subject.
- [ ] Tests added/updated and passing (`./gradlew testDebugUnitTest`), screenshots re-recorded for every changed surface in light and dark.
- [ ] `VisualDocumentation`/`docs` touched only where a decision changed; the audit file untouched.
- [ ] `app/schemas/.../7.json` committed; `MIGRATION_6_7` registered.
- [ ] No dependency added, no repository added, no `targetSdk` change, no generated asset edited.
- [ ] Every `default — vetoable` decision either kept or flipped with its replacement test in place.
