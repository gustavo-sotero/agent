# Plan: Agent self-knowledge — prompt covers the tool registry, one base for the app's description

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-12-09
- **Scope:** Make the agent's hand-written self-description cover every capability it has, keep it from drifting again, and stop the two voice fronts from carrying their own copies.
- **Goal:** A user who asks "what can you do?" gets the app as it is today (focus, day plan, inbox, places, lists, commitments, people, the app's own calendar, the screens); an ambiguous request makes the agent offer those unprompted; and a new tool cannot ship without someone deciding how the agent learns about it.
- **Spec:** `TODO.md`, section "Auto-conhecimento do agente (2026-12-06) — pendente", items 1–8.
- **Architecture:** New pure-Kotlin `agent/AppKnowledge.kt` holds the capability catalogue and the "described elsewhere" allowlist; `AgentRuntime.systemPrompt` embeds its main block, `assist/LiveAssistCore` and `voice/CallController` embed the voice/call blocks. Tool-side validation for weekly habits moves into `HabitSchedule`/`HabitTools`. Tests pin the catalogue against the real registry and against the prompt text.
- **Tech Stack:** Kotlin 2.2.10, Android Gradle Plugin 9.1.1, JUnit 4.13.2, Robolectric 4.16.1 (`app/build.gradle.kts`). No new dependency.
- **Global Constraints:**
  - Model instructions and tool descriptions stay English on purpose (`README.md`; `AGENTS.md` §5); user-visible strings are untouched, so `python scripts/check-translations.py` must stay green with no new keys.
  - No tool is added, renamed or removed: `docs/features.md` and the tool specs keep their current contract.
  - `AgentRuntime.systemPrompt` must keep returning one string; no caller may gain a suspend hop.
  - Public API of `AgentRuntime` (constructor, `tools()`, `systemPrompt(...)`) is unchanged; `RuntimeTest.kt:83` builds it positionally.
  - Do not raise prompt size without measuring: the main block is appended once per API turn.
  - The tree is chronically dirty (394 modified + 119 new files, `TODO.md` header); commit only the files this plan names.

## Decisions to veto

- **Vault is described, not armed.** The phone agent gets one sentence saying the Vault lives on a paired computer; it gets no Vault tool. *Flip:* drop the sentence and keep `vault_confirm`/`vault_enrol` only in the allowlist.
- **The block is for the main agent only.** Helpers and routines keep their per-request tool specs and get no capability map. *Flip:* render `block(Surface.MAIN)` for every role, at the cost of prompt size in each helper.

## 1. Context

The agent knows how to operate — every tool arrives as a spec in the request — but not what the app *is*, because the description is hand-written and nothing compares it with the registry.

- Registry: `AgentRuntime.tools(forHelper, turn)` at `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt:391`; the main agent's own list at `:394-437` includes `FocusStartTool`, `FocusStatusTool`, `FocusStopTool`, `FocusExtendTool`, `InboxListTool`, `InboxTriageTool`, `InboxMuteTool`, `PlaceAddTool`, `PlaceListTool`, `GeofenceAddTool`, `GeofenceListTool`, `GeofenceRemoveTool`, `PlanDayTool`/`PlanApplyTool`/`PlanShowTool`, `ListAddTool`/`ListCheckTool`/`ListItemsTool`, `CommitmentPlanTool`, `TimeUntilTool`, `PersonAddTool`/`PersonLogTool`/`PersonListTool`/`PersonGetTool`/`PersonDateAddTool`/`GiftAddTool`. `workerTools()` at `:474-520` adds browser, machines, files, media, cards, skills, schedules and the conditional app/PayPal/screen groups.
- Prompt: `suspend fun systemPrompt(...)` at `:524`, body `buildString` at `:534-673`. It has **no** line for focus, plan, inbox, places, lists, `commitment_plan`/`time_until`, people/dates/gifts, the app's own calendar, or the screens the user can open.
- Two false or hollow lines: `:588` cites three of the five habit tools (`habit_update` and `habit_archive` are missing), and `:609` claims "a heads-up 30 minutes before each meeting" while the code arms get ready / leave / start from `prepMinutes()` (20) and `travelMinutes()` (25), each overridable per event (`triggers/Proactive.kt:256-307`, `data/Settings.kt:213-216`, `triggers/Wakes.kt:145-163`).
- `:595` prints the header `WHAT YOUR HELPERS CAN DO (...)` and nothing under it — the shared bullets resume at `:604`, so the header dangles.
- The app's calendar is absent but is a different thing from the device calendar: `calendar/CalendarPlan.kt:27-30` projects task due dates and habits (`cells` at `:121-157`), `agenda` caps at 30 entries over 14 days (`:81-103`), routines are excluded by design, and nothing is stored (`docs/features.md:82-84`).
- UI-only surfaces have no ToolSpec and no prompt line: `capture/CaptureNav.kt:5-24`, the screens in `ui/screens/{Calendar,Lists,Approvals,StuckSheet,TaskExplainSheet}.kt`, and the drawer routes in `ui/AppUi.kt:127-143,261-310`.
- Two more hand-written app descriptions exist: `assist/LiveAssistCore.kt:351-367` and `voice/CallController.kt:87-103`. The call prompt claims "You can do ANYTHING they ask" with an open-ended list (`:95`).
- The weekly-habit rule lives on one door only: the screen refuses the save (`ui/screens/Habits.kt:584-585,637`) and `HabitWeeklyValidationTest.kt:35-53` pins it, but `HabitAddTool` (`tools/HabitTools.kt:40`) and `HabitUpdateTool` (`:131-136`) accept `frequency=weekly` with empty `days_of_week`; `HabitPlan.applies` then returns false forever (`habits/HabitPlan.kt:31-34`). `HabitSchedule.normalise` (`habits/HabitSchedule.kt:92-107`) does not touch `daysOfWeek`.
- The Vault tools exist only for a linked computer: `remote/DeviceTools.kt:45-58` lists `vault_confirm`/`vault_enrol` at `:53`; they are not in `AgentRuntime.tools()`.
- The pattern to copy for coverage already exists: `LentToolsTest.kt:13-30` scans every `ToolSpec("name"` in `src/main/java` and fails a tool that is neither lent nor phone-only with a reason (`remote/DeviceTools.kt:40-43`).

## 2. Goal and Non-Goals

**Goal**

1. A tested catalogue (`AppKnowledge`) that names every capability the app has and the tool each is reached through, plus the screens only the UI has.
2. `PromptCoverageTest` fails when a `ToolSpec` in the source, or a tool in the live registry, is neither in the catalogue nor in an explicit "described elsewhere / not ours" allowlist with a reason.
3. The main prompt carries the missing capabilities with "when to use", the correct commitment marks, all five habit tools, and the calendar/UI distinction.
4. Live voice and the call prompt read the same catalogue instead of their own copies, and a test keeps both wired.
5. A `weekly` habit with no day is refused by `habit_add`/`habit_update` with an error, never saved dead.

**Non-Goals**

- No new tool, no rename, no removal; the Vault stays computer-only.
- No Settings map, no `open_settings`, no `settings_status` — that is the separate TODO section "Configuração e manual do app".
- No change to quiet-hours behaviour or its copy (separate TODO sections).
- No translation work: the prompt is English and no resource string changes.
- No rewrite of the behaviour text (`YOUR JOB`, delegation rules); only the capability catalogue and the three wrong lines change.

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| 1 | One base = new pure-Kotlin `agent/AppKnowledge.kt` with `Capability(id, tools, text, surfaces)` | user-confirmed | Generate the prompt from `ToolSpec` descriptions only; keep three copies and test them | Specs say *how to call*, not *when to offer*; one data list can be rendered per surface and tested without Android |
| 2 | The catalogue covers the day capabilities plus the screens map; everything the prompt already describes stays in its existing line and is recorded in an `elsewhere` map | judgment | Duplicate every tool in both the block and the old bullets | Duplication is what drifts; `elsewhere` forces a reason per entry, like `DeviceTools.PHONE_ONLY` |
| 3 | Coverage test = source scan + live registry + rendered prompt | evidence `LentToolsTest.kt:14-16`, `RuntimeTest.kt:83` | Rendered prompt only | Source scan catches tools built behind a setting (`paypal_*`, `screen_*`); the registry catches a name that no longer exists; the rendered check catches a block that was written but never wired |
| 4 | Allowlist is `Map<String, String>` of name-or-prefix → why, prefixes allowed | evidence `remote/DeviceTools.kt:61-75` | Flat set of names | Dynamic families (`web_*`, `app_*`, `COMPOSIO_*`) cannot be enumerated; a prefix with a reason is one reviewable line |
| 5 | Vault: one prompt sentence, no phone tool | default — vetoable | Say nothing; give the phone a Vault tool | The fingerprint prompt appears on the phone, so the agent must be able to explain it; lending the tool would change permissions |
| 6 | Weekly habit is refused at the tool, not silently defaulted | evidence `habits/HabitPlan.kt:31-34` | Fill Monday when days are empty | A wrong default day is a habit that rings on the wrong day; the screen already refuses, so the tool must agree |
| 7 | `HabitSchedule.daysOfWeek(raw)` becomes the single ISO-day parser, used by `HabitPlan.chosenDays` and both tools | judgment | A private copy in `HabitTools` | Two parsers is how `normalise` and `applies` diverged from the editors |
| 8 | The block is appended after the role-specific main/helper branch, before the shared bullets | judgment | Put it before `YOUR JOB`; put it at the very end | It must not be buried under memory/task state, and it must not leak into the helper branch |
| 9 | Voice/call get short blocks rendered from the same capability list, not the main block | judgment | Give voice the full map | Speech prompts are read every turn; the voice only needs to know what can be handed over |
| 10 | The catalogue is not rendered for `PromptRole.HELPER` or `ROUTINE` | default — vetoable | Render for every role | Helpers get their own tool specs and have fewer tools; describing absent tools invites failed calls |

## 4. Architecture

```
AgentRuntime.systemPrompt (MAIN)
        │  appendLine(AppKnowledge.block(Surface.MAIN))
        ▼
agent/AppKnowledge.kt ── capabilities: List<Capability> ── text per surface
        │                  elsewhere: Map<String,String>   (why not in the block)
        │
        ├── LiveAssistCore.systemPrompt ── block(Surface.VOICE)
        └── CallController.systemPrompt ── block(Surface.CALL)

PromptCoverageTest ── spec scan (src/main/java) ─┐
                    ── rt.tools() registry ───────┼──► documented ∪ elsewhere
                    ── rt.systemPrompt("x") ──────┘

HabitTools ── HabitSchedule.daysOfWeek ── HabitPlan.chosenDays (same parser)
```

`AppKnowledge` is an `object` with no Android import, so `AppKnowledgeTest` runs as a plain JUnit test.

## 5. Contracts

### 5.1 `agent/AppKnowledge.kt` (new)

```kotlin
package com.past9.phoneaos.agent

/** Where a capability has to be described. */
enum class Surface { MAIN, VOICE, CALL }

data class Capability(
    /** Stable key used by the tests: tasks, lists, habits, focus, plan, inbox, places, commitments, people, calendar_app, screens, vault. */
    val id: String,
    /** The tools this capability is reached through; empty for a surface that has no tool. */
    val tools: List<String>,
    /** One to three lines, English: what it is and when to use it. */
    val text: String,
    val surfaces: Set<Surface> = setOf(Surface.MAIN),
)

object AppKnowledge {
    val capabilities: List<Capability>
    /** Tool name or prefix -> why it is not in the block (the prompt line that already covers it, or internal/conditional/computer-only). */
    val elsewhere: Map<String, String>
    /** True for a name the block documents, or a name/prefix in [elsewhere]. */
    fun covers(tool: String): Boolean
    /** The rendered list for a surface: one bullet per capability on it, empty when none. */
    fun block(surface: Surface): String
}
```

`block` returns bullets joined with `\n`, each `"- " + text`; it never returns null and never throws.

### 5.2 Catalogue content (final copy, English)

Order is the reading order of a day; each entry is one bullet in `block(MAIN)`.

1. **tasks** — `task_add, task_list, task_update, task_delete, task_breakdown` — "The user's own to-do list: what they must do or be reminded of, with due dates, repeats, owner user and, for anything vague or longer than 45 minutes, steps from task_breakdown."
2. **reminders** — `reminder_set` — "Reminders have three intensities (gentle, normal, insistent) and only insistent rings; `urgent` is for medicine, flights and hard deadlines, and it is the only thing that rings through quiet hours and Do Not Disturb."
3. **lists** — `list_add, list_check, list_items` — "Simple checklists with no date, no reminder and no owner: shopping, packing. Anything with a date belongs in task_add, and a list is never a task."
4. **habits** — `habit_add, habit_list, habit_checkin, habit_update, habit_archive` — "The user's own small routines. frequency is daily, weekly or times_per_week; weekly needs days_of_week (ISO 1-7) because a weekly habit with no day never rings; times_per_week needs per_week. Mark one done only when the user says they did it; partial, paused and not applicable are their own answers, and never mark a failure for them. `urgent` belongs to the insistent profile alone."
5. **focus** — `focus_start, focus_status, focus_stop, focus_extend` — "One block on the phone, 5 to 120 minutes, no break; starting on a task moves that task to doing, focus_extend adds five minutes, focus_stop ends it with advanced, stuck or partial. When the timer ends the phone asks the user advanced/stuck/partial and a 'stuck' sends the session back to you as a background job for one concrete next step. Offer it when someone is about to start work; never start one unasked."
6. **plan** — `plan_day, plan_apply, plan_show` — "plan_day proposes blocks around the phone's calendar, inside the work window and with a buffer, and writes nothing; plan_apply writes the blocks (the same rows the user's Apply button writes; applying a day again replaces it) and plan_show reads what was applied. Show the proposal and let the user apply it unless they already told you to."
7. **inbox** — `inbox_list, inbox_triage, inbox_mute` — "What arrived in the app's notification inbox from the apps the user allowed, newest first and already triaged locally; inbox_triage gives up to twenty new items a priority, a reason and a suggested task, and inbox_mute stops an app reaching the inbox. It holds notifications the user did not deal with, not the chat."
8. **places** — `place_add, place_list, geofence_add, geofence_list, geofence_remove` — "A saved place uses the phone's current position (150 m by default, 100 to 500) and never shows coordinates; a fence on it acts on enter or exit: remind, create a task, or wake you, with a cooldown of 30 minutes by default. Fences only work while location is allowed all the time."
9. **commitments** — `commitment_plan, time_until` — "time_until counts down to a moment, so never do clock arithmetic yourself. commitment_plan gives the get-ready, leave and start times of one event on the phone's calendar from the user's prep and travel minutes, and prep_min/travel_min save an override for that event; use it before telling the user when to leave."
10. **people** — `person_add, person_log, person_list, person_get, person_date_add, gift_add` — "Who someone is and what you know about them; person_date_add saves a birthday or anniversary and rings the phone that many days before (no routine), and gift_add records an idea or what was given. Look someone up before suggesting a present or a message."
11. **calendar_app** — no tools — "The app's own calendar (Calendário) is a view of tasks by due date and habits by the days they ask for, with a count per day and an agenda of at most 30 entries over 14 days; routines never appear there and nothing is stored in it. The phone's (device) calendar is the other one: commitments, time_until and its marks read it, and a meeting lives there. Say which one you mean when you send the user to look."
12. **screens** — no tools — "Screens you cannot open but can send them to by name: Hoje, Inbox, Focus, Places, People, Notifications, Approvals, Tasks, Calendar, Lists, Habits, Memory, Routines, Activity, Browser, Connections and Settings. Capture (the home-screen widget, the launcher shortcut and the capture button on Hoje) creates a task with source capture; Paste image is in the composer's paperclip; Explain is on the task sheet and Settings > Background has Stuck work to repair a stuck job."
13. **vault** — no tools — "The Vault is on a paired computer, not on this phone: when it unlocks, this phone shows the user a fingerprint prompt. You have no Vault tool; point them to the computer."

`block(VOICE)`:

```
- Once a job is handed over, the phone's agent can: run a focus session, propose and apply the day plan, read and triage the notification inbox, save places and geofenced reminders, keep checklists, habits, tasks and reminders, give the get-ready and leave times of a meeting, keep people and their dates and gifts, and see the app's own calendar of tasks and habits.
- You cannot do any of it in this session: hand the job over and say one short line.
```

`block(CALL)`:

```
- Once a job starts, it can do everything the phone's agent does: focus sessions, the day plan, the inbox, places and geofences, lists, habits, tasks and reminders, commitment times, people and their dates, files, cards, machines, the connected apps, and their computer when one is linked.
- Never claim a result; start_work and work_status are the only truth.
```

### 5.3 Prompt wiring

In `AgentRuntime.systemPrompt`, inside the `if (main)` branch, **delete** the line at `:588` (habits) and the dangling header at `:595`. Then after the `if/else` block closes (currently `:603`) and before the shared bullet at `:604`:

```kotlin
appendLine()
appendLine("WHAT THE APP CAN DO (yours; a helper gets its own tools and its brief names them)")
appendLine(AppKnowledge.block(Surface.MAIN))
appendLine()
```

`Surface.MAIN` block is emitted only when `role == PromptRole.MAIN`; for `ROUTINE`/`HELPER` the lines are skipped entirely.

`LiveAssistCore.systemPrompt` (`assist/LiveAssistCore.kt:366`) returns `... .trimIndent() + "\n\n" + AppKnowledge.block(Surface.VOICE) + contextBlock(...) + previousCall`.

`CallController.systemPrompt` (`voice/CallController.kt:95`) replaces the whole sentence that starts "You can do ANYTHING they ask:" with `"You can do far more than talk: " + AppKnowledge.block(Surface.CALL)`, keeping the following "So NEVER say you can't" sentence untouched.

### 5.4 Allowlist (`elsewhere`)

The source scan yields exactly **165** `ToolSpec("…")` names today (verified with the `LentToolsTest.kt:14` regex over `app/src/main/java`). The 37 names carried by the `BLOCK` capabilities above are documented there; every other name must appear in this map, by exact name or by a prefix key ending in `_`. Values state why and the prompt line that already covers the tool.

| Key (name or prefix) | Why / where it is described |
|---|---|
| `browser_` (17), `site_` (2) | `AgentRuntime.kt:601,607-608` |
| `webapp_` (5) | `AgentRuntime.kt:601` |
| `web_` | learned tools written at runtime from skills; family prefix, no literal spec (`connections/WebAppTools.kt:241` `learnedTools`) |
| `app_` | learned app tools written at runtime; family prefix (same builder) |
| `COMPOSIO_` | toolkit tools loaded dynamically; the prompt describes them in prose only (`AgentRuntime.kt:623-639`) |
| `apps_` (4) | `AgentRuntime.kt:623-625` |
| `paypal_` (11) | `AgentRuntime.kt:620`, rendered only while PayPal is connected |
| `machine_` (9) | `AgentRuntime.kt:618,621-622` |
| `media_` (3), `play_media`, `media_control` | `AgentRuntime.kt:616`; `LiveAssistCore.kt:357` |
| `memory_` (4) | `AgentRuntime.kt:586` |
| `goal_` (3) | `AgentRuntime.kt:587` |
| `card_` (8) | `AgentRuntime.kt:592,615` |
| `skill_` (2) | `AgentRuntime.kt:666` |
| `routine_` (4), `watcher_save` | `AgentRuntime.kt:590,612` |
| `wake_` (3), `quiet_hours` | `AgentRuntime.kt:610-611` |
| `notifications_` (4), `notification_act` | `AgentRuntime.kt:591,604` |
| `screen_` (15) | background screen: the tools only exist while it is on (`AgentRuntime.kt:507`), and the `screens` bullet names the feature to the user || `android_` (2), `macrodroid_run`, `phone_logs`, `selfcheck_ping` | platform tools; each names itself in its own spec |
| `run_code`, `web_fetch`, `now`, `phone_location`, `location_get`, `files_pick`, `photos_recent`, `phone_files`, `send_file`, `receive_file`, `app_share` | `AgentRuntime.kt:604-605,614,618` |
| `ask_user`, `request_approval`, `notify_user`, `report`, `voice_note` | `AgentRuntime.kt:585,599,643-651` |
| `delegate`, `helper_` (4), `helpers_status`, `escalation_triage`, `agent_pin`, `agent_unpin`, `agents_pinned`, `profile_create` | `AgentRuntime.kt:545-568,563` |
| `place_whatsapp_call`, `browser_call_voice` | voice-call helpers the main agent never calls; no prompt line needed |
| `vault_confirm`, `vault_enrol` | computer-only, `remote/DeviceTools.kt:53`; the `vault` bullet explains the prompt to the user |

Rules the test enforces: every exact key must still exist as a `ToolSpec`; a prefix key is exempt from staleness (a family may be empty at scan time). An `elsewhere` key may never also be documented by a capability.

### 5.5 Habit tool contract

`habit_add` and `habit_update` return, instead of writing:

```json
{"error":"A weekly habit needs days_of_week, e.g. \"1,3,5\": without one it never rings."}
```

Rules:

- `habit_add`: after `frequency` is validated and after `HabitSchedule.normalise`, if `row.frequency == "weekly" && HabitSchedule.daysOfWeek(row.daysOfWeek).isEmpty()` → error, nothing inserted.
- `habit_update`: after every field copy and before `normalise`/`update`, if the *resulting* `row.frequency == "weekly" && HabitSchedule.daysOfWeek(row.daysOfWeek).isEmpty()` → error, row untouched. This also covers `frequency=weekly` on a daily habit with no days, and `days_of_week=""` on a weekly habit.
- `HabitSchedule.daysOfWeek(raw: String): Set<Int>` parses comma-separated ints in 1..7, ignores blanks, never throws; `HabitPlan.chosenDays` (`habits/HabitPlan.kt:142-143`) delegates to it.

## 6. Data Flow

1. **Turn**: `AgentRuntime.send` → `systemPrompt` → `AppKnowledge.block(MAIN)` is a pure string build → provider request. No I/O added.
2. **Coverage test**: reads `src/main/java/**/*.kt` as text → `Regex("ToolSpec[(]\"([a-z][a-z0-9_]*)\"")` → set of names; builds an `AgentRuntime` on an in-memory DB (`AppDb.inMemory(ctx)`, `RuntimeTest.kt:79`) → `tools().map { spec.name }`; calls `systemPrompt("x")`; compares all three against `documented`/`elsewhere`.
3. **Habit write**: `habit_add` input → `frequency` check → `normalise` → weekly-days check → insert. `habit_update` → copies → weekly-days check → `normalise` → `update`.
4. **Voice**: assistant session start calls `LiveAssistCore.systemPrompt(...)`; the block is concatenated before the context block so the capability text is never buried after per-session state.

## 7. Integrations and Dependencies

- None external. `AppKnowledge` has no Android import and no coroutine.
- `AgentRuntime` already imports `com.past9.phoneaos.tools.*` and lives in the same package as `AppKnowledge`, so no new import for the block; `LiveAssistCore` is in `assist` and needs `import com.past9.phoneaos.agent.AppKnowledge` and `Surface`; `CallController` likewise.
- Failure modes: a missing catalogue entry fails the build (by design); a stale `elsewhere` key fails the build; a capability added with `surfaces = emptySet()` fails `AppKnowledgeTest`.

## 8. Business Rules

- Every `ToolSpec` name in `src/main/java` is either in a `Capability.tools` or in `elsewhere` (exact or prefix). No third state.
- Every name in `Capability.tools` appears verbatim in `block(MAIN)`.
- No key is both documented and in `elsewhere`.
- The Vault tools stay out of `AgentRuntime.tools()`; only the sentence describes them.
- `weekly` + empty `days_of_week` is invalid at every door: the screen (already), `habit_add`, `habit_update`, and `HabitPlan.applies` keeps returning false for such a legacy row (no migration of existing rows in this change).
- The commitment marks are: get ready at `prep_minutes` (default 20), leave at `travel_minutes` (default 25, urgent), start at the beginning, a late notice 10 minutes after the leave mark is dismissed, and `0` turns a mark off (`triggers/Proactive.kt:256-307`, `CommitmentMarks.LATE_MIN`).
- The app calendar shows tasks and habits only, at most 30 agenda entries over 14 days, and never routines.
- The prompt never tells the user to report an error to a developer (`AgentRuntime.kt:540`), and the new lines keep that tone.

## 9. Error Handling

| Failure | Behaviour |
|---|---|
| `habit_add` weekly without days | `{"error": ...}`, no row, no reminder sync (`HabitTools.kt:38-47` pattern) |
| `habit_update` weekly without days | `{"error": ...}`, row unchanged, no `HabitReminders.syncAll` |
| A tool shipped with no catalogue entry | `PromptCoverageTest` fails naming the tool and both ways to fix it |
| A catalogue entry whose tool was removed | `PromptCoverageTest` fails the stale-name assertion |
| `AppKnowledge.block` called for a surface with no capability | returns `""`; never throws, so the prompt build cannot fail |
| Prompt build in a `ROUTINE`/`HELPER` turn | block skipped; no behavioural change |

## 10. Security

- No secret, permission or credential is added or exposed. The Vault sentence says the phone has no Vault tool, so the model cannot promise one.
- Place coordinates stay out of the prompt (the catalogue says so and `place_list` already omits them, `places/PlaceTools.kt:45`).
- The coverage test reads source files only; it adds no runtime access.
- No new exported component, Intent or broadcast.

## 11. Performance

- Prompt cost: 11 bullets, roughly 400–550 tokens, once per main-agent API turn. That is the price of the feature. Bound it in the test with `AppKnowledge.block(Surface.MAIN).length < 4_000` (measure the block, not the whole prompt: `systemPrompt` already carries memory, tasks and the roster, so an absolute prompt length would be a brittle number).
- No new DB query, network call or coroutine hop.
- `HabitSchedule.daysOfWeek` allocates one set per call; negligible, and it replaces an existing private parse in `HabitPlan`.

## 12. Observability

- No new log line at runtime: a missing capability is a build failure, not something to discover in production.
- Test failure messages must name the tool, the catalogue file and both remedies (catalogue entry or `elsewhere` entry), mirroring `LentToolsTest.kt:22`.
- `docs/features.md` is not bundled in the APK (`app/src/main/assets/` does not contain it), so it is not an observability surface.

## 13. Migrations

None. No Room schema change (existing weekly habits with no day stay as they are and keep not firing; the tool stops new ones). No DataStore key. No prompt migration.

## 14. Implementation Steps

### Step 1 — The catalogue and its own test

- **What:** Create `AppKnowledge` with the 13 capabilities of §5.2, the `elsewhere` seed of §5.4 and `covers`/`block`; write `AppKnowledgeTest`.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AppKnowledge.kt` (create); `app/src/test/java/com/past9/phoneaos/AppKnowledgeTest.kt` (create).
- **How:** Plain JUnit 4, no Robolectric. `AppKnowledgeTest` asserts: ids unique and non-blank; every capability on at least one surface; every `tools` name matches `^[a-z][a-z0-9_]*$`; `block(MAIN)` contains every documented name and starts each bullet with `- `; `block(VOICE)`/`block(CALL)` are non-empty and name `focus_start`, `plan_day`, `inbox_list`, `list_add`; `vault_confirm` is in `elsewhere` and not in `documented`; no `elsewhere` key is documented; `covers("focus_start")` and `covers("screen_look")` are true.
- **Why:** The catalogue is the single source; its shape must be pinned before the prompt depends on it.
- **Dependencies/Impacts:** None; additive file. `Surface` lands here and is imported later by the prompt and the two voice fronts.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.AppKnowledgeTest"` green.

### Step 2 — Wire the block into the main prompt and fix the three wrong lines

- **What:** Embed `block(MAIN)` after the main/helper branch; delete the dangling header and the three-tool habit line; rewrite the commitment sentence with the real marks.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (modify, around `:588`, `:595`, `:603-604`, `:609`).
- **How:** Remove the `appendLine("- Habits are ...")` at `:588` (the block now carries habits), remove the `appendLine("WHAT YOUR HELPERS CAN DO ...")` at `:595`, and insert the four lines of §5.3 after the `else` branch ends at `:603`. Replace the `days` sentence at `:609` with: "For each meeting the phone's calendar arms three marks: get ready (prep minutes before, 20 by default), leave (travel minutes before, 25 by default, the only urgent one) and start (at the beginning); both minutes can be changed per event and 0 turns that mark off, and once the leave mark is dismissed one late notice follows ten minutes later." Keep the after-meeting transcript sentence unchanged. Guard the block with `if (main)`.
- **Why:** This is the user-visible fix: the app described as it is, and no more "30 minutes".
- **Dependencies/Impacts:** Depends on Step 1. The helper branch gains nothing; `RuntimeTest.kt:210-217` asserts strings that are untouched.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.RuntimeTest"` green; a scratch assertion (or the next step's test) shows `systemPrompt("x")` contains `focus_start`, `plan_day`, `inbox_list`, `place_add`, `list_add`, `commitment_plan`, `person_date_add`, `plan_apply`, and does not contain `30 minutes before each meeting`.

### Step 3 — `PromptCoverageTest`

- **What:** The gate: every tool is catalogued or explicitly excused, and the block is really in the prompt.
- **Where:** `app/src/test/java/com/past9/phoneaos/PromptCoverageTest.kt` (create).
- **How:** `@RunWith(RobolectricTestRunner::class) @Config(sdk = [34])`, flat package `com.past9.phoneaos` (same as `LentToolsTest`/`RuntimeTest`). Build the runtime exactly as `RuntimeTest.kt:77-83` does (`AppDb.inMemory`, `SettingsStore`, `ScriptedProvider` from the same file, `CoroutineScope(SupervisorJob() + Dispatchers.IO)`, `FakePhone`). Assertions:
  1. `specNames()` — `File("src/main/java").walkTopDown()` + the `LentToolsTest.kt:14` regex — has more than 80 names (guards a broken scan, `LentToolsTest.kt:20`).
  2. Every spec name satisfies `AppKnowledge.covers(it)`; the message lists the undecided names and both remedies.
  3. Every name in `rt.tools()` satisfies `covers`.
  4. `rt.systemPrompt("x")` contains `AppKnowledge.block(Surface.MAIN)` and every documented tool name.
  5. Every non-prefix `elsewhere` key still exists in `specNames()`, and every documented name does too.
  6. `AppKnowledge.block(Surface.MAIN).length < 4_000` — the block is paid on every turn, so a runaway line fails the build.
- **Why:** Without it the catalogue is another hand-written text that drifts; with it a new tool cannot ship silently.
- **Dependencies/Impacts:** Depends on Steps 1–2. Leftover names will surface here; fix each by adding a bullet or an `elsewhere` entry with the covering line — that decision is the test's purpose, not an open question.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.PromptCoverageTest"` green; deliberately renaming one tool in a scratch edit makes it fail with the name in the message (revert before committing).

### Step 4 — One base for live voice and calls

- **What:** Both voice fronts read the catalogue; a test pins the wiring.
- **Where:** `app/src/main/java/com/past9/phoneaos/assist/LiveAssistCore.kt` (modify `:366`), `app/src/main/java/com/past9/phoneaos/voice/CallController.kt` (modify `:95`), `app/src/test/java/com/past9/phoneaos/VoiceKnowledgeTest.kt` (create).
- **How:** Concatenate `AppKnowledge.block(Surface.VOICE)` before `contextBlock(...)` in `LiveAssistCore`; in `CallController` replace the sentence that starts "You can do ANYTHING they ask:" with `"You can do far more than talk:\n" + AppKnowledge.block(Surface.CALL)` (§5.3). `VoiceKnowledgeTest` is plain JUnit: both `systemPrompt("Agent", "Sam", false)` calls contain the first line of their block, and every capability carrying that surface is named in it.
- **Why:** Three hand-written descriptions drift apart; the call prompt currently promises "ANYTHING", which the phone cannot always do.
- **Dependencies/Impacts:** Depends on Step 1. Existing assertions that must survive: `CallAgentTest.kt:29-34,67-68` (the `where` words and the target wording), `LiveAssistTest.kt:36-40` ("on this phone", "the user's personal agent"), `MediaToolsTest.kt:1018` ("play_media"). Grep for `ANYTHING they ask` before editing: no test asserts that sentence today.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.VoiceKnowledgeTest"` and the existing voice tests green.

### Step 5 — Weekly habit refused at the tool

- **What:** `habit_add`/`habit_update` reject a weekly habit with no day; one ISO-day parser for tools and the plan.
- **Where:** `app/src/main/java/com/past9/phoneaos/habits/HabitSchedule.kt` (add `daysOfWeek`), `app/src/main/java/com/past9/phoneaos/habits/HabitPlan.kt` (delegate `chosenDays`), `app/src/main/java/com/past9/phoneaos/tools/HabitTools.kt` (two checks), `app/src/test/java/com/past9/phoneaos/HabitWeeklyToolTest.kt` (create).
- **How:** §5.5 exactly. Test cases, each on an in-memory DB with `App.graph` seeded as `HabitToolsTest.kt` does: add weekly with no days → `error` contains "weekly habit needs days_of_week", `db.habits().all()` empty; add weekly with `"1,3"` → row saved; update a daily habit to weekly with no `days_of_week` → error, row still daily; update a weekly habit's days to `""` → error, days unchanged; "3,9,x" parses to `{3}` (invalid entries ignored).
- **Why:** A habit that never rings is worse than a refused call: the user believes it is on.
- **Dependencies/Impacts:** `HabitAddTool` (`:50-57`) and `HabitUpdateTool` (`:173-177`) gain one branch each; `HabitPlan` keeps behaviour, gaining only the shared parser. The screen change and `HabitWeeklyValidationTest` stay as they are.
- **Validation:** `./gradlew :app:testDebugUnitTest --tests "com.past9.phoneaos.HabitWeeklyToolTest" --tests "com.past9.phoneaos.HabitPlanTest" --tests "com.past9.phoneaos.HabitScheduleTest"` green.

### Step 6 — Whole-suite and manual verification

- **What:** Prove no regression and that the agent now behaves as the TODO's verification asks.
- **Where:** repository root; `TODO.md` (mark the six items and the verification line).
- **How:** `./gradlew :app:testDebugUnitTest` and compare failures against the known Windows baseline in `TODO.md` (handoff, machines, swipe, runtime packs) — any new failing class is a regression. Then on a device: ask "o que você sabe fazer?" and check the answer against `docs/features.md`; give an ambiguous task ("preciso organizar o dia") and check it offers focus, the plan, the inbox, a place or a list unprompted; ask when to leave for a meeting and confirm the answer uses the marks, not 30 minutes; try `habit_add` with `frequency=weekly` and no days from the chat and confirm the error line.
- **Why:** The unit suite cannot prove the model uses the new lines; the manual pass is the acceptance evidence.
- **Dependencies/Impacts:** Needs a device with a provider key; the manual pass does not change code.
- **Validation:** Suite green with no new failures; the four manual answers quoted in the PR/commit note.

## 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| Prompt grows enough to cost latency or tokens | Medium | Low | Concise bullets; `PromptCoverageTest` bounds the prompt under 24k characters; measure before/after |
| The catalogue drifts from the tool specs' wording | Medium | Medium | Names are tested; the quality of "when to use" is reviewed in Step 2 and stays one file |
| A dynamic family (`web_*`, `COMPOSIO_*`) hides a real gap behind a prefix | Low | Medium | Prefix entries carry a reason and a line; review the `elsewhere` map as part of the diff |
| Voice prompts get too long for the live session | Low | Medium | Two lines per voice surface; `VoiceKnowledgeTest` names capabilities, not paragraphs |
| `habit_update` now rejects a call it used to accept | Low | Low | It rejected nothing that worked: the accepted call produced a dead habit; the error says what to pass |
| Existing weekly habits with no day stay dead | Certain | Low | Deliberate: no data migration; they never fired and the tool stops new ones |

Blast radius: `AgentRuntime.systemPrompt` (every main turn), two voice prompts, four habit files. No schema, no permission, no component.

## 16. Test Strategy

- **Unit (plain JUnit):** `AppKnowledgeTest` (catalogue shape and rendering), `VoiceKnowledgeTest` (both fronts wired).
- **Robolectric:** `PromptCoverageTest` (source scan + live registry + rendered prompt), `HabitWeeklyToolTest` (tool boundary on an in-memory DB).
- **Existing suites that must stay green:** `RuntimeTest` (prompt excerpts), `ProfilesTest:156-157` (profiles line), `HabitPlanTest`, `HabitScheduleTest`, `HabitToolsTest`, `HabitWeeklyValidationTest` (the screen), `CallAgentTest`/`CallBridgeTest` and `LiveFastTest` (voice prompts).
- **Manual:** the four device checks in Step 6.
- **Not needed:** new fixtures, a screenshot, or a translation case — no resource string changes.

## 17. Acceptance Criteria

- [ ] `PromptCoverageTest` fails when a `ToolSpec` is added without a catalogue entry or an `elsewhere` entry, and passes on the current tree.
- [ ] `systemPrompt("x")` names `focus_start`, `plan_day`, `plan_apply`, `inbox_list`, `place_add`, `geofence_add`, `list_add`, `commitment_plan`, `time_until`, `person_date_add`, `gift_add`, `habit_update`, `habit_archive`.
- [ ] The prompt no longer contains "30 minutes before each meeting"; it states 20/25/start, per-event override, 0 off, and the late notice.
- [ ] The prompt distinguishes the app's calendar (tasks and habits, 30 entries over 14 days, no routines) from the device calendar.
- [ ] The prompt names the screens the user can open, including Capture and Stuck work.
- [ ] `LiveAssistCore.systemPrompt` and `CallController.systemPrompt` both contain their capability block, and neither enumerates "ANYTHING" unchecked.
- [ ] `habit_add` and `habit_update` refuse a weekly habit with no day and leave the DB untouched; the error says what to pass.
- [ ] `./gradlew :app:testDebugUnitTest` shows no failure outside the documented Windows baseline.
- [ ] `python scripts/check-translations.py` still reports 0 problems (no string changed).

## 18. Final Checklist

- [ ] All six steps executed and each validated with its command.
- [ ] `AppKnowledgeTest`, `PromptCoverageTest`, `VoiceKnowledgeTest`, `HabitWeeklyToolTest` added and green.
- [ ] No new lint/format configuration introduced; the project has none (`AGENTS.md` §12).
- [ ] `docs/features.md` unchanged (no user-facing feature changed) and still the reference the manual pass compares against.
- [ ] `TODO.md` items marked; the section left only if the verification line passed.
- [ ] Commit touches only: `agent/AppKnowledge.kt`, `agent/AgentRuntime.kt`, `assist/LiveAssistCore.kt`, `voice/CallController.kt`, `habits/HabitSchedule.kt`, `habits/HabitPlan.kt`, `tools/HabitTools.kt`, the four test files, `TODO.md`.
