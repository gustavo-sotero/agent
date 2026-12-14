# Plan: Tasks, lists, capture and approvals

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-12-04
- **Scope:** Deliver the P1/P2 items in `TODO.md` that are still open: recurring tasks (#26), lists (#37), the approvals screen (#29), task origin (#24), the task editor (#25), quick capture (#28), image paste (#22), the calendar (#23), plain-text copy/share/notification (V2/V3) and persistent error dismissal (V7), on one Room 10 → 11 migration.
- **Goal:** Make the day surface complete: tasks that repeat, user lists, a calendar derived from what already exists, one capture destination reachable from widget, shortcut and voice, one approvals queue, and chat output that leaves the app as readable text.
- **Architecture:** Four independently shippable workstreams share one schema version and one task-domain vocabulary. A pure `tasks/` package owns recurrence, completion and explanation; Room stores lists and the new task columns; Compose screens stay thin; `remote/DataOps` remains the screen write path so linked mode keeps working.
- **Tech Stack:** Kotlin 2.2.10, Jetpack Compose (BOM 2026.09.00), Room 2.7.0 + KSP, AGP 9.1.1, minSdk 28, targetSdk 28, compileSdk 37, JDK 17.
- **Spec:** `TODO.md` (items #26, #37, #29, #24, #25, #28, #22, #23, V2/V3, V7).

## Decisions to veto

- **Completion of a recurring task creates the next occurrence as a new row** (the completed occurrence stays `done`), rather than rolling `dueAt` on one row. Flip: roll the same row and add a completion log table.
- **Recurring occurrences share a `seriesId` UUID** used to find the next row for undo. Flip: match on title + due date + rule within the 10-second undo window.
- **List items reorder with explicit up/down buttons**, not drag-and-drop. Flip: add a drag handle on `LazyColumn` items.
- **Approvals reuse `chat_items` as the queue; no new approvals table.** Flip: add an `approvals` table and a background writer.
- **Approvals whose asking turn died are shown as expired and can only be cleared**, never approved. Flip: add durable deferred execution (large separate feature).
- **Risk is a derived badge** (`Command`, `Spends money`, `Sends`, `Deletes`) plus an optional `risk` meta key; it is a label, not a security boundary. Flip: require a risk field on every approval and hide rows without one.
- **The capture widget is one button that opens the sheet**; RemoteViews cannot host a usable text field. Flip: a widget with a `RemoteInput` notification flow.
- **Paste lives as a “Paste image” row in the Attach sheet**, one image per paste. Flip: a dedicated paste icon and multi-image paste up to 4.
- **Dismissed turn errors are stored as `meta.dismissed=true` on the row**, not in settings. Flip: a `chat_dismissed_errors` settings set with conversation-epoch pruning.
- **New widget/shortcut labels reuse existing strings** (`home_capture`, `tasks_new_todo`, `tasks_add_to_list`) to avoid 55-locale churn. Flip: add dedicated `capture_*` keys to every locale.
- **Recurrence, series and origin are hidden and rejected while a computer is linked**, until the desktop protocol carries them. Flip: ship the desktop field change, remove the linked-mode guard, and let workstream A run in linked mode.
- **Lists are local to the phone in this version** and are not mirrored to a linked computer. Flip: extend `RemoteRows`/`DataOps` and the desktop protocol with `list` and `list_item` entities.

## Global Constraints

- `targetSdk = 28` is deliberate (`app/build.gradle.kts:46-49`); do not raise it or enable newer widget/shortcut behaviour that depends on it.
- Room schema is version 10 at the start (`data/Db.kt:511`). This plan bumps to 11 once and must add `MIGRATION_10_11` to both builders: `AppDb.open` (`data/Db.kt:596`) and the linked mirror in `remote/RemoteSession.kt:1738-1741`.
- `app/schemas/com.past9.phoneaos.data.AppDb/10.json` is currently untracked; commit it and the generated `11.json`.
- Screen-side task writes go through `remote/DataOps` (`remote/DataOps.kt:48-63`) so unlinked and linked modes behave the same; tools and `Reminders.finish` write through `TaskDao` and use the atomic completion method from §5.3.
- `TaskRow.reminder` defaults to `"normal"`; a captured task must set `"none"` or it starts ringing (`triggers/Reminders.kt:213`).
- Pure domain logic lives outside Compose and is tested on the JVM (pattern: `plan/`, `habits/`, `inbox/`). Screens receive data and callbacks; no blocking load in a composable or `remember {}` (`docs/screen-performance.md`).
- New user-visible strings go into `values/` and all 55 `values-*` folders, then `scripts/check-translations.py` must pass. On Windows use `py scripts/check-translations.py`; there is no `python3`.
- Tests: `./gradlew testDebugUnitTest` is the gate. Roborazzi screenshots are recorded in light and dark; a green run only records when `roborazzi.test.record=true` (already set, `app/build.gradle.kts:91`).
- No new Gradle dependencies. The widget uses `AppWidgetProvider` + `RemoteViews`; Glance is not in the version catalog.
- Workstream boundaries: A (tasks + calendar), B (lists), C (capture), D (approvals + chat output). Each can land separately after the shared migration; the migration itself is step 1.

## Review Focus

These are the inputs most likely to break; each has a dedicated test in §14.

1. **A completion that repeats twice or skips a period** — early completion, late completion, DST, and 31st-of-month. Pinned by `TaskRepeatTest` and `RecurringTaskBehaviourTest`.
2. **A linked computer round-trip erasing new task fields** — D31 hides and rejects repeat/origin while linked, and the limitation is surfaced; `RemoteRowsTaskTest` pins the serializer, and the desktop field change is an explicit prerequisite before linked recurrence is enabled.
3. **Intent replay duplicating a capture** — `handle()` runs on every `onCreate`; extras must be stripped and `onNewIntent` must call `setIntent`. Pinned by `CaptureIntentTest`.
4. **An approval decided after the asking process died** — must render as expired and never write an approval. Pinned by `ApprovalsBehaviourTest`.
5. **Markdown leaking into the clipboard or notification** — `plainForCopy` on a table, link, bold heading and synthetic attachment block. Pinned by `PlainForCopyTest` and `ReplyNotificationTest`.

## 1. Context

### 1.1 Task layer today

- `TaskRow` (`data/Db.kt:70-109`) has title, notes, status (`todo|doing|done|blocked`), `dueAt`, owner, blocker, reminder fields, estimate, difficulty, prerequisite, `order`, priority and `scheduledAt`. It has **no recurrence and no origin**: only `TriggerRow` repeats (`data/Db.kt:134-162`).
- `TaskDao` (`data/Db.kt:398-414`) exposes `tasks()`, `openTasks()`, `allTasks()`, `task(id)`, `insertTask`, `updateTask`, `deleteTask`. There is no recurrence-aware query.
- `TaskDraft` (`ui/TaskDraft.kt:16-32`) mirrors the editable fields but **omits priority and scheduledAt**. `applyTo` (`:48-62`), `toNewRow` (`:65-82`), `from` (`:85-98`) and `Saver` (`:101-122`) must be extended together; `canCommit` (`:32`) allows a reminder only with a due date.
- `TaskDraftFields` (`ui/screens/Tasks.kt:406-503`) already shows title, due and reminder first, with notes and “Mais opções” collapsed (`:429-503`). “Mais opções” holds estimate, difficulty and prerequisite; priority, schedule and recurrence are missing. The progressive-disclosure item is therefore an **audit and completion**, not a rewrite.
- `TaskSheet` (`ui/screens/Tasks.kt:286-400`) saves through `TaskDraft.applyTo`, offers done/reopen, focus, plan, ask, break-into-steps and delete; it has no “Explain” action.
- Completion is centralized for screens in `MainActivity.setStatus` (`MainActivity.kt:747-764`): copy status, `ops.updateTask`, undo by re-reading and `undoCompletion`. The agent path is `TaskUpdateTool` (`tools/TaskTools.kt:97-159`), which does the same write without undo. Both must share one completion rule.
- `TaskAddTool`/`TaskUpdateTool` (`tools/TaskTools.kt:49-159`) accept title, owner, notes, goal, due, reminder, urgency, sound, repeat gap, tries, ring, estimate, difficulty, prerequisite and order. They do not accept priority, scheduledAt, recurrence, source or sourceRef.
- `TaskPresentation` (`ui/TaskPresentation.kt:22-178`) owns date labels (`dueLabel`, `whenLabel`), `lateness`, `subFields`, `filterTasks`, `undoCompletion`, `dayKey` and `NextStep`. The calendar and explanation can reuse `whenLabel`, `dayKey` and `NextStep`.
- `RemoteRows.task` (`remote/RemoteRows.kt:267-284`) and `taskInput` (`:369-380`) already drop estimate, difficulty, prerequisite, order, priority and scheduledAt; new fields need the same treatment. `DataOps` (`remote/DataOps.kt:48-63`) writes the mirror, then `upsert("task", …)`.

### 1.2 Lists

- No user list model exists. `CardListTool` (`cards/CardTools.kt:100-106`) lists agent cards, `InboxItemRow` (`data/Db.kt:255-273`) is notification triage, and tasks carry due/reminder semantics. None can be reused.
- The closest entity/DAO pattern is habits (`data/Db.kt:435-451`): a Flow, `insert`/`update`, explicit child cleanup, no `ForeignKey` anywhere in the repo.
- No drag/reorder exists in the phone UI. The house rule is “order need not be contiguous; deleting a step never renumbers” (`ui/TaskPresentation.kt:104`), with `compareBy(order, id)`.

### 1.3 Approvals

- An approval is a `chat_items` row with `kind="question"` or `"approval"`, text `APPROVAL|summary|details`, and `meta.answer` empty (`ui/screens/ApprovalCard.kt:42-98`; `assist/AssistCore.kt:153-157`).
- `HomeNeeds` already derives a “needs you” list (`ui/screens/HomeNeeds.kt:82-122`), but its `waiting()` only accepts `kind=="question"` (`:79`), and Home renders an approval with a single **Review** button that opens chat (`ui/screens/Home.kt:588-599`).
- The runtime's live waiters are private: `pending` (`agent/AgentRuntime.kt:132`) and `pendingQuestionId()` returns only the newest (`:1071`). `answer(itemId, option)` writes `meta.answer` and completes a waiter if one exists (`:1074-1108`).
- Background runs cannot ask: `runBackground` builds `ChatContext(interactive=false)` (`AgentRuntime.kt:1747`) and `ask` returns null (`:1916-1921`), so a routine is told “No answer (background run)” (`tools/AgentTools.kt:126-129`). The only durable approvals created while the app is closed come from a linked computer, pulled by `reloadAll` (`remote/RemoteSession.kt:828-866`).
- After process death a local approval row survives but its waiter does not; `answer` then only writes `meta.answer`, and nothing runs. There is also no notification cancellation on answer (TODO D10).
- `Phone.notify` uses `questionItemId.toInt()` as the notification id but its content intent carries no `open` route (`system/Phone.kt:33-54`).

### 1.4 Capture, paste and chat output

- No widget, no `res/layout/`, no `res/xml/shortcuts.xml`, no capture route. `MainActivity` is `singleTask` and exported (`AndroidManifest.xml:74-92`); `onNewIntent` calls `handle` but never `setIntent` (`MainActivity.kt:153-159`), so `handle` re-runs on rotation and re-appends shared text to the chat draft (`:449-456`) — TODO #47.
- `AddTaskSheet` is rendered only inside `composable("home")` (`MainActivity.kt:860-864`) and has no initial draft (`ui/screens/Tasks.kt:531-559`). `TaskDraft.toNewRow` already sets `owner="user"`, `status="todo"`, `reminder` from the draft (`ui/TaskDraft.kt:65-82`).
- `TaskAddTool(skipDuplicates=true)` is the only duplicate guard: same title, owner and due date among open tasks (`tools/TaskTools.kt:45-70`).
- Voice: `DictationHub` (`voice/LongDictation.kt:329-395`), `SystemDictation` (`voice/SystemDictation.kt:33-42`) and `MainActivity.toggleMic` (`:567-577`) provide on-device dictation with no model. `AssistActivity` sends every utterance to the model and must not be used for capture (`AndroidManifest.xml:143-144`; `assist/AssistActivity.kt:253-296`).
- Static shortcuts attach to the launcher component, which here is one of 100+ activity aliases, not `MainActivity`; the aliases are generated by `IconGen.kt:63-66`.
- Composer attachments are local JPEG paths in a `SnapshotStateList<String>` (`ui/Composer.kt:72-95`); `importImage` copies a `content://` to `filesDir/uploads/<ts>.jpg` at 1568 px / quality 85 (`MainActivity.kt:2062-2074`); `ComposerPhotos` already draws a 72 dp tile with a 48 dp remove target (`ui/ComposerPhotos.kt:64-97`). There is no image clipboard reader and no key handling in `MessageComposer`.
- Copy/share/notification use raw `ChatItem.text`: `MainActivity.kt:1096-1107` and `system/Phone.kt:64-84`. The markdown grammar lives in `ui/Markdown.kt` (`token` at `:89`, `MdTable.split` at `:155`), and `visibleText` trims only synthetic attachment blocks (`ui/screens/Chat.kt:915-917`).
- Dismissed turn errors live in `rememberSaveable` only (`ui/screens/Chat.kt:282-290`), so a cold open redraws every `notice` row whose meta has `error:true` (`:600-602`). `ChatActions` has no dismiss callback (`:95-147`).

## 2. Goal and Non-Goals

**Goal.** A user can create a task that repeats and see the correct next occurrence, keep checklists, see tasks and routines on a calendar, capture a task from a widget, a launcher shortcut or voice, approve or decline anything waiting from one screen with a counter, paste an image into the composer, and copy or be notified of a reply as clean text that stays dismissed.

**In scope**

- Recurrence rules `none | daily | everyNDays | monthlyDay | weekdays`, editing, completion roll-over, history-as-done-rows, DST/month-end rules, agent tools.
- A `lists` + `list_items` schema, a Lists screen and detail, add/check/reorder/delete, agent tools `list_add`, `list_check`, `list_items`.
- An Approvals screen with counter, inline decide, expired handling, and notification routing.
- Task origin plus an Explain sheet derived from fields.
- Task editor completion: priority, schedule, recurrence in “Mais opções”, draft survives cancel.
- One capture destination fed by a widget, a static shortcut and voice dictation; duplicate guard.
- Paste image from the clipboard through the Attach sheet.
- A month/week calendar derived from `TaskRow.dueAt` and `TriggerRow` schedules.
- `plainForCopy` in copy, share and reply notifications; persistent error dismissal.

**Out of scope**

- Durable deferred execution of actions requested by a background run that has already ended (approvals are shown as expired instead).
- Drag-and-drop reordering, shared/collaborative lists, list reminders.
- Recurrence exceptions (“skip this one”, “until date”, “count”).
- iCal/CalDAV export, calendar editing.
- Rewriting chat storage, markdown rendering, or notification grouping (D10 remains separate).

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| D1 | One plan with four workstreams and **one** Room 10 → 11 migration | judgment | Four plans with versions 11/12/13/14 | The items share `TaskRow`, the Tasks screen and one schema bump; one migration removes merge order conflicts and lets lists/tasks land together. Workstreams remain independently shippable after step 1. |
| D2 | Recurrence is one TEXT column `repeatRule` with grammar `none|daily|every:N|monthly:D|weekdays` | judgment | Three columns (kind/every/day); JSON | One value round-trips through `TaskInput` and is validated by one parser. `monthly:D` keeps the chosen day when a short month clamps it to 28–30. |
| D3 | A recurring task also carries `seriesId` (UUID string) copied to each occurrence | judgment | Match title+due; parent id chain | Undo needs to find exactly the occurrence created seconds ago; title+due can collide. A UUID needs no id pre-allocation and survives the linked mirror. |
| D4 | Completion of a recurring task marks the occurrence `done` and inserts the next occurrence as a new `TaskRow` | default — vetoable | Roll `dueAt` on the same row + completion log | Preserves every completed occurrence as a normal done row, needs only existing `updateTask`/`insertTask`, and works in local mode; linked mode keeps repeat hidden (D31), so it never inserts there. |
| D5 | Undo deletes the open occurrence with the same `seriesId` and the computed next `dueAt`, then reopens the completed row | judgment | Keep the next occurrence and only reopen (duplicates) | Restores exactly the pre-completion state without a new DAO. |
| D6 | Recurrence uses `ZoneId.systemDefault()`, preserves the local time of day, and `ZonedDateTime` gap/overlap rules | evidence `ui/TaskPresentation.kt:99-100`, `tools/TaskTools.kt:22-27` | Fixed UTC; `LocalDate` only | The app already groups days with the system zone; `ZonedDateTime` is the only correct DST resolution. |
| D7 | `monthly:D` clamps to the last day of a short month but remembers `D` | judgment | Clamp permanently to 28/30 | “Todo dia 31” must fire on 31 January after February, not silently become the 28th forever. |
| D8 | Next due is anchored on the task's due date, advanced at least one period, then advanced until it is after `now` | judgment | Anchor on completion time; always next after now | Completing early keeps the schedule; completing late skips missed occurrences instead of producing a past date. |
| D9 | Task origin is `source` + `sourceRef` on `TaskRow`, written only on create | default — vetoable | Separate history table; `source` rewritten on every edit | Origin answers “where did this come from”; an edit is not an origin. Values: `you`, `agent`, `routine`, `capture`, `geofence`, `inbox`. |
| D10 | “Explain” is a derived sheet (`tasks/TaskExplain.kt`), never a stored explanation | judgment | Store a generated paragraph | The task changes; a stored paragraph goes stale. Fields are factual; unknown origin says so. |
| D11 | Editor keeps the current first section and adds priority, schedule and repeat to “Mais opções” | evidence `ui/screens/Tasks.kt:429-503` | Second screen; wizard | The disclosure already exists; only three controls are missing. One column keeps the save contract unchanged. |
| D12 | Lists use `position` with gaps and no foreign key; deletes are explicit | evidence `data/Db.kt:288`, `:435-451`, `ui/TaskPresentation.kt:104` | `ForeignKey` cascade; contiguous renumbering | Matches every existing child table and avoids SQLite `order` keyword and cascade surprises. |
| D13 | Reordering uses up/down buttons in the row's overflow sheet | default — vetoable | Drag handle | The repo has no drag code; explicit controls are accessible and testable. |
| D14 | Approvals read `chat_items`; no new table | evidence `ui/screens/ApprovalCard.kt:70-98`, `data/Db.kt:318-324` | New `approvals` table | The row is already the durable queue and the linked mirror. A second store would need reconciliation. |
| D15 | A local approval with no live waiter is `Expired`: visible, clearable, not decidable | default — vetoable | Approve anyway (writes meta only); hide it | Writing an answer that executes nothing is a lie. Hiding loses the record. |
| D16 | Risk is a badge: explicit `meta.risk` when present, otherwise derived from the details (`Command`, `Spends money`, `Sends`, `Deletes`) | judgment | Block rows without a risk | Honest and useful without pretending to be a security classifier. |
| D17 | The counter counts only live local approvals plus linked/remote pending approvals | judgment | Count every unanswered row | Orphaned local rows would inflate the badge forever. |
| D18 | Capture opens the existing `AddTaskSheet` with an initial draft; there is no new route | evidence `MainActivity.kt:860-864`, `ui/screens/Tasks.kt:531-559` | A dedicated capture activity/screen | Reuses the tested fields, save path and duplicate guard; works from any screen once hoisted. |
| D19 | Capture intents carry `ACTION_CAPTURE` + optional text/due extras, are consumed once, and `onNewIntent` calls `setIntent` | evidence `MainActivity.kt:81`, `:153-159`, `:449-456` | Reuse `incoming`/chat draft; data URI only | Extras work from a widget `PendingIntent`; the custom action works from a static shortcut. Stripping prevents #47-style replay. |
| D20 | The widget is one button that opens the sheet | evidence `AndroidManifest.xml` has no widget; `res/layout` absent | Editable RemoteViews; Glance | RemoteViews cannot host a usable text field, and Glance adds a dependency. |
| D21 | Static shortcut metadata is added to every launcher alias and to `IconGen.kt` | evidence `IconGen.kt:63-66`; official alias rule | Metadata on `MainActivity` only | The launcher component is the alias; otherwise the shortcut never appears. |
| D22 | Voice capture dictates into the capture sheet, never through `AssistActivity` | evidence `AndroidManifest.xml:143-144`, `voice/SystemDictation.kt:33-42` | New assist command parser | The assist sheet deliberately sends every utterance to the model; capture must work offline. |
| D23 | Capture rejects a duplicate with the same title + due date among the user's open tasks | evidence `tools/TaskTools.kt:68-70` | No guard; unique index | Same rule the routine tool already uses; no migration risk. |
| D24 | Paste is offered only when the clipboard holds an image; the row lives in the Attach sheet; one image per paste | default — vetoable | Always-visible paste button; multi-image paste | No clipboard polling, no text-field interception, and no unbounded attachment growth. |
| D25 | A pasted `content://` is copied immediately through the existing image import, never stored as a URI | evidence `agent/Model.kt:43`, `remote/RemoteSession.kt:1149-1153`, `share/ShareStore.kt:59` | Store the URI and resolve at send time | The read grant ends with the clipboard; downstream requires a real file path. |
| D26 | `plainForCopy` lives in `ui/Markdown.kt` and is used by copy, share and reply notifications | evidence `ui/Markdown.kt:89`, `:155`, `system/Phone.kt:64-84` | A second parser in `Phone.kt`; strip in the model | One grammar owner; the file's pure parts are already unit-tested. |
| D27 | Dismissed turn errors persist as `meta.dismissed=true` on the row | default — vetoable | Settings set of ids | No migration, self-prunes with the conversation, and follows `HelperLive`'s dismissal precedent (`ui/HelperLive.kt:204-217`). |
| D28 | New strings are added to every locale; widget/shortcut labels reuse existing strings | evidence `scripts/check-translations.py:288-291` | English-only; machine translate now | The gate fails on a missing key; reusing `home_capture` avoids 55 pointless translations. |
| D29 | The calendar is derived; no event table | evidence `ui/TaskPresentation.kt:99-100`, `data/Db.kt:134-162` | Materialise occurrences | One source of truth for tasks and routines; recurrence already computes occurrences. |
| D30 | The phone serializes every task field, including the new ones, and the desktop protocol must preserve them before linked recurrence is enabled | evidence `remote/RemoteRows.kt:267-284`, `:369-380` | Phone-only recurrence | A linked round-trip would otherwise erase recurrence and priority; the serializer change is safe on the phone, while the desktop contract change remains an external prerequisite (§7). |
| D31 | While a computer is linked, repeat/explain-origin controls are hidden and the tool rejects them, because the desktop protocol cannot preserve the new fields yet | default — vetoable | Send them and accept a silent round-trip loss; shadow-copy them locally | Silent loss is worse than a visible limitation. Local mode (the default) gets the whole feature; linked mode keeps its current contract. A linked row that already carries `repeatRule` is completed as a one-off (no next occurrence) rather than inserting a row the desktop cannot store. |
| D32 | Lists are local to the phone and are not mirrored while a computer is linked | default — vetoable | Extend the desktop protocol now | Lists have no desktop counterpart or protocol entity; inventing one would double the scope. The screen still works in linked mode, off `g.db`. |
| D33 | A capture with no date is still captured as an undated task; the duplicate guard compares title + due date (`null` equals `null`) among the user's open tasks | evidence `tools/TaskTools.kt:45-70`, `ui/TaskDraft.kt:65-82` | Require a date; no duplicate guard | Capturing first and scheduling later is the point of quick capture; the guard matches the routine tool. |
| D34 | The calendar month grid is always six weeks, starts on `SettingsStore.habitWeekStart()`, and opens on the current month | evidence `data/Settings.kt:269`, `ui/screens/Habits.kt:317-350` | Five-row grid; fixed Monday | A stable six-row grid avoids layout jumps; reusing the week-start setting respects the user's existing choice. |
| D35 | The approvals counter appears in the drawer next to Approvals and on the Home “Needs you” card; there is no new bottom bar | evidence `ui/AppUi.kt:154-192`, `ui/screens/Home.kt:588-599` | Floating badge on every screen | Two existing entry points are enough; a global overlay would cover content. |
| D36 | `plainForCopy` removes Markdown syntax but keeps list markers and code content | judgment | Strip code; render Markdown to HTML | Copy is for pasting into messages and notes; syntax noise goes, meaning stays. |

## 4. Architecture

Four workstreams share one schema bump and one task vocabulary. Workstream A owns the task domain (`tasks/`), its Room columns, its tools and the calendar; B owns lists; C owns the capture destination and clipboard paste; D owns approvals and chat output. They meet only at the schema (step 1), the drawer/routes and the translation gate, so A–D can land in any order after step 1.

```mermaid
flowchart TB
    subgraph UI[Compose]
        Tasks[Tasks / TaskSheet / Explain]
        Calendar[Calendar]
        Lists[Lists / List detail]
        Approvals[Approvals]
        Composer[Composer]
    end
    subgraph Domain[Pure Kotlin]
        Repeat[tasks/TaskRepeat]
        Complete[tasks/TaskCompletion]
        Explain[tasks/TaskExplain]
        Cal[calendar/CalendarPlan]
        Plain[ui/Markdown.plainForCopy]
        Clip[ui/ClipboardPicture]
        Capture[capture/CaptureNav]
    end
    subgraph Data[Room 11]
        TaskRow[(tasks + repeatRule/seriesId/source)]
        ListRow[(lists / list_items)]
        Chat[(chat_items)]
    end
    Tools[tools/TaskTools, ListTools] --> Repeat
    Tools --> Complete
    Tasks --> Repeat
    Tasks --> Complete
    Tasks --> Explain
    Calendar --> Cal
    Lists --> ListRow
    Approvals --> Chat
    Composer --> Clip
    Capture --> Tasks
    Complete --> DataOps[remote/DataOps] --> TaskRow
    DataOps -. linked .-> Desktop[(desktop /v1/rpc)]
    Plain --> Chat
```

**New files (single responsibility each)**

| File | Responsibility |
|------|----------------|
| `app/src/main/java/com/past9/phoneaos/tasks/TaskRepeat.kt` | Parse/encode the repeat grammar and compute the next due instant. No Android imports. |
| `app/src/main/java/com/past9/phoneaos/tasks/TaskCompletion.kt` | Turn a completed task into `(done occurrence, next occurrence)` and find the inserted row for undo. No Android imports. |
| `app/src/main/java/com/past9/phoneaos/tasks/TaskExplain.kt` | Derive the factual explanation list from a `TaskRow`. No Android imports. |
| `app/src/main/java/com/past9/phoneaos/calendar/CalendarPlan.kt` | Build month/week cells from tasks and routines. No Android imports. |
| `app/src/main/java/com/past9/phoneaos/ui/ClipboardPicture.kt` | Detect an image in the clipboard and return its URI + MIME. Android types only. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/Lists.kt` | Lists index and list detail screens. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/Calendar.kt` | Month/week calendar screen. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/Approvals.kt` | Pending/expired approvals queue with inline decisions. |
| `app/src/main/java/com/past9/phoneaos/ui/screens/TaskExplainSheet.kt` | Render `ExplainFact` values as localized sentences. |
| `app/src/main/java/com/past9/phoneaos/tools/ListTools.kt` | `list_add`, `list_check`, `list_items`. |
| `app/src/main/java/com/past9/phoneaos/capture/CaptureNav.kt` | One-shot capture request state shared by Home, widget, shortcut and voice. |
| `app/src/main/java/com/past9/phoneaos/capture/CaptureWidgetProvider.kt` | One-button widget that opens the capture sheet. |
| `app/src/main/res/layout/capture_widget.xml` | Widget layout (one label, one button). |
| `app/src/main/res/xml/capture_widget_info.xml` | Widget metadata. |
| `app/src/main/res/xml/shortcuts.xml` | Static “Capture” shortcut. |

**Modified files**

| File | Change |
|------|--------|
| `data/Db.kt` | Four task columns, two list entities, `ListDao`, `MIGRATION_10_11`, version 11. |
| `remote/RemoteSession.kt` | Add `MIGRATION_10_11` to the linked mirror builder. |
| `remote/RemoteRows.kt`, `remote/DataOps.kt` | Carry existing + new task fields; error callback on insert. |
| `ui/TaskDraft.kt`, `ui/TaskPresentation.kt`, `ui/screens/Tasks.kt` | Draft fields, labels, repeat/priority/schedule controls, Explain action, initial draft. |
| `tools/TaskTools.kt` | Origin, repeat, priority, schedule; shared completion; linked-mode rejection. |
| `triggers/Reminders.kt` | Completion from a reminder uses the shared plan and inserts the next occurrence. |
| `agent/AgentRuntime.kt` | Register list tools; expose `pendingIds`; keep background-approval behavior honest. |
| `remote/DeviceTools.kt` | Mark list tools phone-only. |
| `ui/Routes.kt`, `ui/AppUi.kt`, `MainActivity.kt` | New routes, drawer rows/counters, flows, callbacks, capture handling. |
| `ui/Composer.kt`, `ui/screens/Chat.kt` | Paste action and attach-sheet row. |
| `ui/Markdown.kt`, `system/Phone.kt` | `plainForCopy` and its call sites. |
| `AndroidManifest.xml`, `app/src/test/.../IconGen.kt` | Widget receiver; shortcuts metadata on every launcher alias. |
| `app/src/main/res/values*/strings*.xml` | New keys in every locale. |
| `tools/upstream-sync.sh` | Schema check 9 → 11, including the stale `MIGRATION_8_9` grep beside `version = 9`. |
| `docs/features.md`, `docs/reminders.md` | Recurrence is now a task property, not a routine property. |

**Why this decomposition.** Recurrence, completion and explanation are date/field logic, so they belong in a pure package that JVM tests can drive with a fixed zone and clock. `DataOps` stays the only task write path, which keeps linked mode honest. Lists are a separate aggregate with their own DAO and tools; folding them into tasks would pollute reminder semantics. Capture is a navigation concern, not a new screen: one state object feeds the already-tested sheet. Approvals reuse `chat_items` because that row is already the durable queue and the linked mirror.

## 5. Contracts

### 5.1 Schema 11

`TaskRow` gains four columns at the end (defaults keep every existing constructor valid):

```kotlin
val repeatRule: String = "none",   // none | daily | every:N | monthly:D | weekdays
val seriesId: String = "",         // UUID shared by occurrences; blank for non-recurring
val source: String = "",           // you | agent | routine | capture | geofence | inbox
val sourceRef: String = ""         // opaque origin detail (place id, inbox item id, ...)
```

```kotlin
@Entity(tableName = "lists")
data class ListRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(tableName = "list_items", indices = [Index("listId")])
data class ListItemRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val listId: Long,
    val text: String,
    val checked: Boolean = false,
    val position: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
)
```

```kotlin
@Dao
interface ListDao {
    @Query("SELECT * FROM lists ORDER BY updatedAt DESC, id DESC") fun lists(): Flow<List<ListRow>>
    @Query("SELECT * FROM lists WHERE id = :id") fun list(id: Long): Flow<ListRow?>
    @Query("SELECT * FROM list_items WHERE listId = :listId ORDER BY position, id") fun items(listId: Long): Flow<List<ListItemRow>>
    @Query("SELECT * FROM list_items WHERE listId = :listId ORDER BY position, id") suspend fun itemsOnce(listId: Long): List<ListItemRow>
    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM list_items WHERE listId = :listId") suspend fun nextPosition(listId: Long): Int
    @Insert suspend fun insertList(row: ListRow): Long
    @Update suspend fun updateList(row: ListRow)
    @Query("DELETE FROM list_items WHERE listId = :listId") suspend fun deleteItems(listId: Long)
    @Query("DELETE FROM lists WHERE id = :id") suspend fun deleteList(id: Long)
    @Transaction suspend fun deleteListWithItems(id: Long) { deleteItems(id); deleteList(id) }
    @Insert suspend fun insertItem(row: ListItemRow): Long
    @Update suspend fun updateItem(row: ListItemRow)
    @Query("DELETE FROM list_items WHERE id = :id") suspend fun deleteItem(id: Long)
    @Query("UPDATE list_items SET position = :position WHERE id = :id") suspend fun setPosition(id: Long, position: Int)
    @Transaction suspend fun moveItem(listId: Long, itemId: Long, up: Boolean): Boolean {
        val rows = itemsOnce(listId)
        val i = rows.indexOfFirst { it.id == itemId }
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j < 0 || j >= rows.size) return false
        setPosition(rows[i].id, rows[j].position)
        setPosition(rows[j].id, rows[i].position)
        return true
    }
}
```

`AppDb` version 11, entities list adds `ListRow::class`, `ListItemRow::class`; `abstract fun lists(): ListDao` (name it `listDao()` to avoid clashing with an entity name; the plan uses `listDao()`).

### 5.2 Repeat domain

```kotlin
sealed interface RepeatRule {
    data object None : RepeatRule
    data object Daily : RepeatRule
    data class Every(val days: Int) : RepeatRule
    data class Monthly(val day: Int) : RepeatRule
    data object Weekdays : RepeatRule

    fun encode(): String
    companion object { fun parse(raw: String?): RepeatRule } // invalid -> None
}

object TaskRepeat {
    /** Next occurrence strictly after the due date's cadence and after [now] (§8.6). Null for None. */
    fun nextDue(rule: RepeatRule, dueAt: Long, now: Long, zone: ZoneId): Long?
}
```

`parse` accepts exactly `none`, `daily`, `weekdays`, `every:<1..365>`, `monthly:<1..31>`; anything else returns `None` (and the caller logs once). `encode` is the inverse.

### 5.3 Completion domain

```kotlin
data class CompletionPlan(
    val before: TaskRow,   // exact pre-completion row, for undo
    val done: TaskRow,     // status=done, seriesId filled, updatedAt=now
    val next: TaskRow?,    // id=0, status=todo, dueAt=next, createdAt=now; null when rule=None
)

fun planCompletion(
    task: TaskRow,
    now: Long,
    zone: ZoneId,
    newSeriesId: () -> String = { UUID.randomUUID().toString() },
): CompletionPlan

/** The open row this plan inserted, or null if the insert has not landed yet. */
fun findInserted(plan: CompletionPlan, rows: List<TaskRow>): TaskRow?
```

Rules: only a transition whose old status is `todo|doing|blocked` and new status is `done` produces a plan. `done` gets the same `seriesId` as `next`; `next` copies title, notes, owner, goalId, urgency, reminder fields, estimate, difficulty, priority, order, repeatRule, source, sourceRef and clears `id`, `status` (set `todo`), `blocker`, `prereq`, `scheduledAt`, `createdAt`/`updatedAt` (both `now`). `findInserted` matches `seriesId == plan.next.seriesId && status != "done" && dueAt == plan.next.dueAt`.

Both writes must be atomic. `TaskDao` gains one transaction method; the tools and `Reminders.finish` use it:

```kotlin
@Transaction suspend fun applyCompletion(done: TaskRow, next: TaskRow?) {
    updateTask(done)
    next?.let { insertTask(it) }
}
```

`DataOps` keeps its signatures and gains an optional failure callback so a lost next occurrence is visible. Screen completion and undo go through two atomic local operations; while linked they only update the row (D31):

```kotlin
fun insertTask(t: TaskRow, onError: (Throwable) -> Unit = {})
fun completeTask(plan: CompletionPlan, onError: (Throwable) -> Unit = {})
fun undoCompletion(plan: CompletionPlan, insertedId: Long?, onError: (Throwable) -> Unit = {})
```

`completeTask` runs `g.db.withTransaction { applyCompletion(plan.done, plan.next) }` when `remote == null`; linked, it calls `updateTask(plan.done)` and never inserts `plan.next`. `undoCompletion` runs `g.db.withTransaction { insertedId?.let { deleteTask(it) }; updateTask(plan.before) }`; linked, it calls `updateTask(plan.before)`.

### 5.4 Explanation domain

```kotlin
sealed interface ExplainFact {
    data class State(val status: String) : ExplainFact
    data class Due(val dueAt: Long, val late: Boolean) : ExplainFact
    data class Reminder(val mode: String, val repeatMin: Int) : ExplainFact
    data class Repeat(val rule: RepeatRule) : ExplainFact
    data class Blocked(val reason: String) : ExplainFact
    data class Origin(val source: String, val sourceRef: String) : ExplainFact
    data object OriginUnknown : ExplainFact
}

fun explain(task: TaskRow, now: Long, zone: ZoneId): List<ExplainFact>
```

The sheet renders each fact with `stringResource`; it never writes.

### 5.5 Calendar domain

```kotlin
sealed interface CalendarEntry {
    data class Task(val task: TaskRow) : CalendarEntry
    data class Routine(val trigger: TriggerRow, val nextAt: Long) : CalendarEntry
}

data class CalendarCell(val date: LocalDate, val entries: List<CalendarEntry>)

object CalendarPlan {
    fun monthCells(month: YearMonth, weekStart: DayOfWeek, tasks: List<TaskRow>, routines: List<TriggerRow>, now: Long, zone: ZoneId): List<CalendarCell>
    fun weekCells(anchor: LocalDate, weekStart: DayOfWeek, tasks: List<TaskRow>, routines: List<TriggerRow>, now: Long, zone: ZoneId): List<CalendarCell>
    fun routineSlots(trigger: TriggerRow, from: Long, to: Long, zone: ZoneId): List<Long>
}
```

`monthCells` always returns 42 cells. A task appears on `dayKey(task.dueAt, zone)` when `dueAt != null`. A routine appears on every slot returned by `routineSlots`, which starts its cursor at `from - 1` and iterates `Routines.nextSlot(trigger, zoned(cursor))` until `>= to` (cap 1 000 iterations), so a slot exactly at the range start is included. Disabled routines are excluded.

### 5.6 Approvals

`AgentRuntime` exposes a reactive set of live local waiter ids:

```kotlin
val pendingIds: StateFlow<Set<Long>>   // updated on ask, answer and stop
```

```kotlin
enum class ApprovalRisk { Command, SpendsMoney, Sends, Deletes }

data class ApprovalView(
    val item: ChatItem,
    val approval: Approval,
    val live: Boolean,
    val expired: Boolean,
    val risks: List<ApprovalRisk>,
)

object Approvals {
    fun views(items: List<ChatItem>, liveIds: Set<Long>): List<ApprovalView>
}
```

`live` = `item.id in liveIds` or `meta.rid` is present (linked). `expired` = pending, not live, and no `rid`. `risks` = explicit `meta.risk` (comma-separated names) or derived from `approval.details`; it is a badge only. Clearing writes `meta.cleared=true`; `Approval` gains `cleared: Boolean = false` at the end of its constructor (filled by `Approval.of` from the row meta, so existing positional call sites compile) and `pending` becomes `answer.isEmpty() && !cleared`. Add `Phone.clear(context, itemId)` (cancel notification id `itemId.toInt()`); the existing `clearReply` only cancels `NID_REPLY`.

### 5.7 Capture

```kotlin
object CaptureNav {
    data class Ask(val text: String = "", val dueAt: Long? = null)
    val asks: MutableStateFlow<Ask?>
    fun ask(text: String = "", dueAt: Long? = null)
    fun take(): Ask?
}

const val ACTION_CAPTURE = "com.past9.phoneaos.action.CAPTURE"
const val EXTRA_CAPTURE_TEXT = "capture_text"
const val EXTRA_CAPTURE_DUE = "capture_due" // epoch millis
```

`AddTaskSheet` gains `initial: TaskDraft = TaskDraft()` and keeps its existing callbacks.

### 5.8 Clipboard and plain text

```kotlin
data class ClipboardPicture(val uri: Uri, val mime: String)
fun clipboardPicture(clipboard: ClipboardManager, typeOf: (Uri) -> String?): ClipboardPicture?

fun plainForCopy(markdown: String): String
```

`clipboardPicture` returns null unless the primary clip advertises `image/*` (or its first URI resolves to an `image/*` type) and a URI item exists. It never reads bytes.

## 6. Data Flow

### 6.1 Completing a recurring task

```mermaid
sequenceDiagram
    participant U as User/Agent
    participant S as setStatus / TaskUpdateTool / Reminders.finish
    participant C as TaskCompletion
    participant D as DataOps
    participant R as Room
    U->>S: status = done
    S->>C: planCompletion(task, now, zone)
    C-->>S: done + next?
    S->>D: updateTask(done)
    S->>D: insertTask(next)
    D->>R: update / insert
    S-->>U: Undo notice (10 s)
    U->>S: Undo
    S->>R: read tasks
    S->>C: findInserted(plan, rows)
    S->>D: deleteTask(next.id)
    S->>D: updateTask(before)
```

The same three call sites use `planCompletion`; no path writes `status="done"` for a recurring task without also inserting the next occurrence. The screen path writes both rows in one `g.db.withTransaction`; the tool path uses `TaskDao.applyCompletion`; `Reminders.finish` finishes its lock and then calls `Reminders.syncAll` itself, because a background process may have no collector on the tasks flow (`App.kt:48`).

### 6.2 Capture

Home “Capture”, the widget and the shortcut converge on `CaptureNav.ask(text, dueAt)`. Root collects `asks`, opens one `AddTaskSheet(initial = TaskDraft(title = text, dueAt = dueAt, reminder = OFF))`, and on Add calls `TaskDraft.toNewRow(now)` with `source="capture"`, `reminder=OFF`, then `DataOps.insertTask`. Voice dictation appends to the sheet's title field through the existing `SystemDictation` callback; it never enters the model loop.

### 6.3 Approvals

`ChatDao.all()` → `Approvals.views(items, liveIds)` → screen. Decide → the same `onAnswer` lambda the chat uses → `meta.answer` → Flow re-emits → row disappears from pending. Clear → `meta.cleared=true` → Flow re-emits. Counter = views.count { !expired } (live local + linked), exposed through `NavCounts`.

### 6.4 Copy and notify

`ChatItem.text` → `plainForCopy` → clipboard / `ACTION_SEND` / `NotificationCompat.MessagingStyle`. `Phone.replyPosted` and `Phone.notify` call the same function. A dismissed error writes `meta.dismissed=true`; the Flow re-emits and both `isTurnError` and the visible-list filter drop the row before composition.

## 7. Integrations and Dependencies

- **Room 2.7.0/KSP**: schema 11, `MIGRATION_10_11`, exported JSON. No new dependency.
- **Linked computer (`/v1/rpc`)**: `RemoteRows.task`/`taskInput` must carry `repeatRule`, `seriesId`, `source`, `sourceRef` plus the currently dropped `estimateMin`, `difficulty`, `prereq`, `order`, `priority`, `scheduledAt`. The desktop contract lives in the desktop repo (`docs/devices-protocol.md`); this repo cannot change it. Guard: while `remote != null`, hide repeat/origin controls and have `TaskAddTool`/`TaskUpdateTool` reject `repeat`/`source` input with a clear tool error. Lists are local-only (D32). This is the one external dependency of the plan.
- **Android widget/shortcut**: `AppWidgetProvider` + `RemoteViews` (no Glance), static `res/xml/shortcuts.xml`, `PendingIntent.FLAG_IMMUTABLE`. Widget updates are launcher-driven; no background work.
- **Clipboard**: `ClipboardManager` + `ContentResolver.getType`; no permission. The URI grant is transient, so the bytes are copied immediately through `importImage`.
- **Speech**: existing `voice/SystemDictation` (on-device) only; no network, no model.
- **Notifications**: existing `Phone` channel and `NID_REPLY`; content intent adds `open=approvals`.

## 8. Business Rules

**Recurrence**

1. A repeat other than `none` requires a due date; `TaskDraft.canCommit` is false otherwise and the tool returns an error.
2. The grammar is closed: `none|daily|every:N|monthly:D|weekdays`; unknown text parses as `none`.
3. The next due keeps the local wall-clock time of the original due instant. Date arithmetic uses `LocalDate.plusDays`/`plusMonths` in `ZoneId.systemDefault()`, never `+86_400_000`.
4. `monthly:D` uses `min(D, lengthOfMonth)` for the target month but keeps `D` in the rule, so 31 January → 28/29 February → 31 March.
5. `weekdays` advances one day at a time until Monday–Friday.
6. The first candidate is the next occurrence strictly after the task's due date within the rule's own cadence: `daily`, `weekdays` and `every:N` advance one step; `monthly:D` uses day `min(D, lengthOfMonth)` of the due date's month when that day is still after the due date, otherwise the following month (so a `monthly:25` task due 10 January next falls on 25 January, not 25 February). If that candidate is not after `now`, advance again until it is (cap 10 000 steps; beyond that return null and log). Completing early therefore keeps the schedule; completing late skips missed occurrences rather than creating past ones.
7. Completion of a recurring task sets the occurrence `done` and inserts exactly one open occurrence. A second completion call on an already-`done` row does nothing.
8. The next occurrence clears `blocker`, `prereq` and `scheduledAt`; it keeps title, notes, owner, goal, reminder configuration, estimate, difficulty, priority, order, repeat and source.
9. Undo runs in one local transaction: it deletes the inserted open occurrence if it has landed and restores the exact `before` row, so a failure leaves both steps unapplied. Linked mode never inserted a next occurrence (D31), so undo only restores the row.
10. Recurrence never creates or edits a `TriggerRow`.

**Origin and explanation**

11. `source`/`sourceRef` are written only on create: UI `you`, agent tool `agent`, routine-created tasks `routine`, capture `capture`, geofence `geofence`, inbox triage `inbox`. Edits never rewrite them.
12. The Explain sheet lists only facts derivable from fields. With blank `source` it says the origin was not recorded; it never guesses.

**Lists**

13. Positions are sparse and increasing (`nextPosition`), never renumbered on delete. Reordering swaps two positions in one transaction.
14. Checking writes immediately and persists; unchecked items sort before checked ones? No — the list keeps creation/reorder order regardless of check state, so checking does not make an item jump. The row strikes through in place.
15. A list title and item text are trimmed and must be non-blank; a blank item is rejected.
16. Deleting a list deletes its items in the same transaction.
17. Lists are local (`g.db`) even when a computer is linked.

**Capture**

18. Capture creates one task with `owner=user`, `status=todo`, `reminder=none`, `source=capture`.
19. The same title + due date among the user's open tasks is a duplicate; the sheet shows “Already captured” and does not insert.
20. Capture extras are consumed once and stripped; the action itself is cleaned to `Intent.ACTION_MAIN` so rotation and task recreation cannot re-open the sheet or duplicate the task.
21. Capture works offline and never calls a model.

**Approvals**

22. Pending = approval/question row with blank `answer` and no `cleared` flag.
23. A local row is decidable only while its waiter is live; otherwise it is Expired and can only be cleared.
24. A linked row (`meta.rid`) is decidable through the remote path; a failed decision reopens it and shows the failure.
25. The counter counts pending, non-expired rows. Deciding or clearing removes the row from the list immediately.
26. The risk badge is informational; the decision path still enforces liveness.

**Output**

27. `plainForCopy` never returns Markdown syntax for bold, italics, code fences, headings, links or tables; it keeps list markers, code content and line breaks.
28. It removes only synthetic blocks the app itself appended: attached document, shared-with-you, assistant sheet and `[[image:...]]` markers. User-authored text is untouched.
29. Dismissing a turn error persists on the row and survives process death; it never deletes the turn.

## 9. Error Handling

| Failure | Behavior |
|---------|----------|
| Invalid `repeatRule` from an old row or the model | Parse as `none`, keep the row usable, log `TaskRepeat: invalid rule` once per value. |
| No due date with a repeat | Save blocked in the sheet; tool returns “A repeating task needs a due date.” |
| Next-occurrence computation exceeds the step cap | Return null, mark the occurrence done, show `AppNotice` “Could not schedule the next occurrence”; no partial insert. |
| `insertTask(next)` fails locally | `DataOps.insertTask` catches, calls `onError`, shows the notice; the done row remains and the user can reopen it. |
| Linked-mode repeat/origin attempted | UI hides it; tool returns “Recurring tasks are available in local mode until the computer app is updated.” |
| Undo after the inserted row has not synced | `findInserted` returns null; reopen the done row only, and log; no delete of an unknown row. |
| Capture intent with malformed due extra | Ignore the due value, open the sheet undated; never crash. |
| Duplicate capture | Keep the sheet open with the existing task's title; do not insert. |
| Clipboard has text, not an image | No Paste row; if the user pastes anyway, `AppNotice` “Clipboard has no image.” |
| Clipboard URI cannot be read/decoded | `AppNotice` “Could not read that image”, keep attachments unchanged. |
| Approval decided after process death | Row is Expired; Approve/Decline disabled; Clear works. |
| Remote decision fails | Row reopens (`meta.decideFailed`), error text shown; retry allowed. |
| `meta` is malformed JSON | Treat as no dismissal/no risk; never throw while rendering. |
| Notification content intent missing | `Phone` still posts; tapping opens the app at Home; log once. |
| Translation key missing | `check-translations.py` fails the build gate; no silent English fallback in a localized folder. |

## 10. Security

- **Widget**: the provider is `android:exported="false"`, the `PendingIntent` targets `MainActivity` explicitly, and uses `FLAG_IMMUTABLE | FLAG_UPDATE_CURRENT`. No widget extras are trusted beyond opening the sheet.
- **Capture intent**: `MainActivity` is already exported for share/pairing (`AndroidManifest.xml:74-92`). `ACTION_CAPTURE` only prefills a local sheet; nothing is saved until the user presses Add. Extras are typed (string + long), length-capped (text 2 000 chars), and stripped before `setIntent`. A third-party app cannot create a task silently.
- **Clipboard**: read only on an explicit Attach tap; require `image/*` from the description or resolver; copy the bytes immediately through `importImage`; never persist or forward the `content://` URI. No clipboard polling.
- **Approvals**: the risk badge is a label, not an authorization check. The decision still goes through `AgentRuntime.answer`/the remote decide path, which only completes a live waiter or a linked request. Expired rows cannot be approved. Clearing only writes `meta.cleared`.
- **Linked mode**: new fields are serialized with the row (`RemoteRows.taskInput`) so a future desktop can preserve them, but they are hidden in the UI and rejected as tool input while linked (D31), avoiding a silent overwrite of user data; the desktop protocol must carry them before recurrence is enabled. Lists stay on `g.db` (D32).
- **SQL**: all list access goes through Room with bound parameters; no raw string concatenation.
- **Logs**: log ids and rule names, never task titles, approval details, clipboard paths or notification bodies.
- **Plain text**: `plainForCopy` produces text, not HTML; no script or URL is executed. Links are reduced to their label, so a copied message cannot smuggle a hidden target into a chat that auto-links labels.

## 11. Performance

- Recurrence is O(periods skipped) with a hard cap; normal completion is one or two steps.
- `monthCells` is O(tasks + routines × slots in range); 42 cells and a few hundred tasks are trivial. Compute it in `remember(tasks, routines, month, weekStart, zone)` and never inside the draw loop.
- Lists use a Flow and an index on `listId`; reorder swaps two rows. Positions stay sparse, so no renumbering writes.
- Approvals filter an already-collected `chat_items` flow; no per-row queries. `pendingIds` is a `StateFlow`, not a poll.
- `plainForCopy` runs on the click/notification path over one message; the Markdown parser is already linear. Do not run it for every row in the chat list.
- The calendar reuses the task and routine flows already collected in `Root`; no new Room query and no N+1.
- Widget `updatePeriodMillis=0`: updates only when the launcher asks; no wakeups.

## 12. Observability

- `Log.w("TaskRepeat", "invalid rule=<raw>")` once per invalid value; `Log.w("TaskComplete", "next insert failed task=<id>")` on failure.
- `Log.w("Capture", "bad due extra")`; `Log.w("Clipboard", "unreadable image")`.
- `Log.w("Approvals", "expired decision id=<id>")` if a stale decision reaches the runtime.
- User-visible failures use `AppNotice.say` (existing snackbar host) with the localized strings above; no silent failure.
- No metrics/tracing infrastructure exists in the app; do not invent one. Acceptance relies on tests and the manual device checks in §14.

## 13. Migrations

- `AppDb` version 10 → 11. Entity array adds `ListRow` and `ListItemRow`; `TaskRow` appends four columns with defaults.
- `MIGRATION_10_11` executes, in order:
  1. `ALTER TABLE tasks ADD COLUMN repeatRule TEXT NOT NULL DEFAULT 'none'`
  2. `ALTER TABLE tasks ADD COLUMN seriesId TEXT NOT NULL DEFAULT ''`
  3. `ALTER TABLE tasks ADD COLUMN source TEXT NOT NULL DEFAULT ''`
  4. `ALTER TABLE tasks ADD COLUMN sourceRef TEXT NOT NULL DEFAULT ''`
  5. `CREATE TABLE IF NOT EXISTS lists (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)`
  6. `CREATE TABLE IF NOT EXISTS list_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, listId INTEGER NOT NULL, text TEXT NOT NULL, checked INTEGER NOT NULL DEFAULT 0, position INTEGER NOT NULL DEFAULT 0, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)`
  7. `CREATE INDEX IF NOT EXISTS index_list_items_listId ON list_items(listId)`
- Use the exact SQL from the generated `11.json`, not the list above, if they differ (Room validates the schema identity hash; `11.json` is authoritative).
- Register the migration in both builders: `AppDb.open` (`data/Db.kt:596`) and the linked mirror (`remote/RemoteSession.kt:1738-1741`). Missing the second one crashes linked mode on open.
- Commit the currently untracked `app/schemas/com.past9.phoneaos.data.AppDb/10.json` and the generated `11.json` in the same change.
- Update `tools/upstream-sync.sh:351-353` from schema 9 to 11 so `verify` stops failing.
- No data backfill: existing tasks get `repeatRule='none'`, blank `seriesId`/`source`/`sourceRef`, which is the correct “non-recurring, origin unknown” state. Lists start empty.
- Rollback: pre-release the builder uses `fallbackToDestructiveMigration(true)` (`data/Db.kt:597`), so a downgrade wipes rather than corrupts. Do not remove that fallback in this change.

## 14. Implementation Steps

Each step is a test cycle: write the failing test, run it (expected failure), implement, run it green. Run the full suite at the end of every workstream. Do not start step 2 before step 1 is green.

### Step 1 — Schema 11: task columns and list tables

- **What:** Add `repeatRule`, `seriesId`, `source`, `sourceRef` to `TaskRow`; add `ListRow`, `ListItemRow`, `ListDao`; bump `AppDb` to 11 and add `MIGRATION_10_11` to both builders. Write the migration test first.
- **Where:** `app/src/test/java/com/past9/phoneaos/Schema11MigrationTest.kt` (create), `app/src/main/java/com/past9/phoneaos/data/Db.kt` (modify), `app/src/main/java/com/past9/phoneaos/remote/RemoteSession.kt` (modify), `app/schemas/com.past9.phoneaos.data.AppDb/10.json` and `11.json`, `tools/upstream-sync.sh` (modify).
- **How:** Copy the `Schema10MigrationTest` harness (`app/src/test/java/com/past9/phoneaos/Schema10MigrationTest.kt:22-96`), create a version-10 database, insert one task, run `MIGRATION_10_11`, then assert the four defaults and that `lists`/`list_items` exist with the index. Add the entities to the `@Database(entities = [...])` array (`data/Db.kt:504-513`) and `abstract fun listDao(): ListDao`. Append the columns with defaults exactly as §13. Register the migration in `AppDb.open` and in the mirror builder. Run `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.Schema11MigrationTest"` once to generate `11.json`, then copy the exact `createSql` into the migration if KSP normalized it differently.
- **Why:** One migration keeps tasks, lists and the calendar on the same schema and avoids four competing version bumps. Adding defaults at the end of `TaskRow` keeps every existing positional/named constructor source-compatible.
- **Dependencies/Impacts:** Blocks every other step. `data/Db.kt` is already modified in the working tree; preserve those edits. `RemoteSession` mirror must share the migration or linked mode crashes on open.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.Schema11MigrationTest"` passes; `11.json` exists with all six columns/tables; `git status` shows both schema files; `tools/upstream-sync.sh verify` no longer reports schema 9.

### Step 2 — Repeat rule parser and next-due engine

- **What:** Implement `RepeatRule` and `TaskRepeat.nextDue` with the grammar, timezone, DST, month-clamp and early/late rules from §8.
- **Where:** `app/src/main/java/com/past9/phoneaos/tasks/TaskRepeat.kt` (create), `app/src/test/java/com/past9/phoneaos/tasks/TaskRepeatTest.kt` (create).
- **How:** Write the table-driven tests first: parse/encode all five forms plus invalid input; daily over the Lisbon spring-forward (2026-03-29 09:00 local stays 09:00, elapsed 23 h); `monthly:31` from 2026-01-31 → 2026-02-28 → 2026-03-31; `monthly:25` due 2026-01-10 → 2026-01-25 (same month, not February); leap 2028-01-31 → 2028-02-29; `weekdays` Friday → Monday; `every:2`; early completion (due 2026-01-10, now 2026-01-08 → 2026-01-11); late completion (due 2026-01-01, now 2026-01-05 → 2026-01-06); `None` → null. Implement with `ZonedDateTime.ofInstant`, `LocalDate.plusDays/plusMonths`, `ZonedDateTime.of(date, time, zone)` and a 10 000-step cap. Parse invalid to `None` and log once.
- **Why:** All correctness risk lives here; a pure function with fixed `now` and `zone` is the only way to test DST and month ends deterministically.
- **Dependencies/Impacts:** Step 1 (column exists, though the engine itself only needs `TaskRow`). Used by steps 3, 5, 8.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.tasks.TaskRepeatTest"` passes; the test names include `dstSpringForward`, `monthly31ClampsAndRecovers`, `earlyCompletionKeepsSchedule`, `lateCompletionSkipsMissed`.

### Step 3 — Completion planner and undo lookup

- **What:** Implement `CompletionPlan`, `planCompletion` and `findInserted`.
- **Where:** `app/src/main/java/com/past9/phoneaos/tasks/TaskCompletion.kt` (create), `app/src/test/java/com/past9/phoneaos/tasks/TaskCompletionTest.kt` (create).
- **How:** Tests: daily task produces `done.status="done"`, `next.status="todo"`, `next.id=0`, same non-blank `seriesId`, `next.dueAt` from step 2, copied title/reminder/priority/estimate, cleared `blocker`/`prereq`/`scheduledAt`; non-recurring `next=null`; an already-done row yields `next=null`; `findInserted` returns the open row matching series + due and ignores the done occurrence. Use a fixed `newSeriesId = { "series-1" }`.
- **Why:** Centralizes the exact row transformation both the screen and the tools need, so they cannot drift.
- **Dependencies/Impacts:** Steps 1–2. Called by steps 4, 5.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.tasks.TaskCompletionTest"` passes.

### Step 4 — Task tools, remote rows and the linked-mode guard

- **What:** Teach `TaskAddTool`/`TaskUpdateTool` the new fields and origin, use the completion plan for status `done`, and carry every task field through `RemoteRows`. Add the linked-mode rejection for repeat/origin.
- **Where:** `app/src/main/java/com/past9/phoneaos/tools/TaskTools.kt` (modify), `app/src/main/java/com/past9/phoneaos/remote/RemoteRows.kt` (modify), `app/src/main/java/com/past9/phoneaos/remote/DataOps.kt` (modify), `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (construct tools), `app/src/test/java/com/past9/phoneaos/TaskToolsTest.kt` (extend), `app/src/test/java/com/past9/phoneaos/RemoteRowsTaskTest.kt` (create).
- **How:** Add spec keys `repeat`, `priority`, `scheduled_at`, `source`, `source_ref`. `TaskAddTool` defaults `source="agent"`; the routine construction at `AgentRuntime.kt:442` passes `defaultSource="routine"`. `TaskUpdateTool` accepts `repeat`/`priority`/`scheduled_at` but never `source`. On status `done`, call `planCompletion`, then `dao.applyCompletion(plan.done, if (isLinked()) null else plan.next)` (one transaction); return the existing confirmation text plus “Next: <date>” when inserted. `RemoteRows.taskInput` writes all `TaskRow` fields (add the six currently dropped) and `task()` reads them with safe defaults. `DataOps` gains the atomic `completeTask`/`undoCompletion` helpers from §5.3. `DataOps.insertTask(t, onError)` catches local and remote failures. Guard: constructors take `isLinked: () -> Boolean = { RemoteHub.session.value != null }`; if true and the **raw input object** contains `repeat`, `source` or `source_ref` (an explicitly passed key, not the tool's `agent` default), return a tool error with the linked-mode string.
- **Why:** The agent path and the screen path must produce identical rows; the linked mirror must not erase fields; hiding fields the desktop cannot store prevents silent data loss.
- **Dependencies/Impacts:** Steps 1–3. `LentToolsTest` scans tool names but does not change here. `AgentRuntime` tool construction is the only registration site (`AgentRuntime.kt:398`).
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.TaskToolsTest" --tests "com.past9.phoneaos.RemoteRowsTaskTest"` passes. `RemoteRowsTaskTest` asserts a full row survives `taskInput` → JSON → `task` with every field, and that a linked `TaskAddTool` rejects `repeat`.

### Step 5 — Completion at every call site (screen, tool, reminder)

- **What:** Route `MainActivity.setStatus`, `TaskUpdateTool` (already in step 4) and `Reminders.finish` through `planCompletion`; implement undo by finding and deleting the inserted occurrence.
- **Where:** `app/src/main/java/com/past9/phoneaos/MainActivity.kt` (modify `setStatus` `:747-764`), `app/src/main/java/com/past9/phoneaos/triggers/Reminders.kt` (modify `finish` `:496-506`), `app/src/test/java/com/past9/phoneaos/RecurringTaskBehaviourTest.kt` (create).
- **How:** In `setStatus`, when the new status is `done` and the old is not, build the plan; call `ops.completeTask(plan) { e -> AppNotice.say(...) }`. Capture `plan` in the undo closure; on undo, read the current `tasks` state, `findInserted(plan, rows)`, then `ops.undoCompletion(plan, insertedId = found?.id) { e -> AppNotice.say(...) }`. Both DataOps calls run one local transaction (`g.db.withTransaction`), so the done row and its next occurrence cannot diverge; linked, the plan's `next` is ignored (D31). In `Reminders.finish`, build the plan and call `g.db.tasks().applyCompletion(plan.done, plan.next)` inside the existing lock; after the lock is released, call `Reminders.syncAll(context)` once when a next occurrence was inserted, so a background process with no flow collector still arms it. Non-recurring tasks keep the exact current behavior.
- **Why:** There are three completion entrances today; leaving one behind creates a task that never repeats depending on how it was completed.
- **Dependencies/Impacts:** Steps 3–4. Undo must not delete an unrelated row; `findInserted` is the guard. Reminder sync debounce is 1 500 ms (`App.kt:48`).
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.RecurringTaskBehaviourTest"` passes: complete via screen → one done + one open; complete via tool → same; complete via reminder → same; undo → one open at the original date and no duplicate; complete a non-recurring task → no extra row.

### Step 6 — Task origin and the Explain sheet

- **What:** Write origin on create, derive `ExplainFact`s, and add the “Explain” action/menu sheet.
- **Where:** `app/src/main/java/com/past9/phoneaos/tasks/TaskExplain.kt` (create), `app/src/main/java/com/past9/phoneaos/ui/screens/TaskExplainSheet.kt` (create), `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt` (modify `TaskSheet`), `app/src/main/java/com/past9/phoneaos/ui/TaskDraft.kt` (modify `toNewRow`), `app/src/main/java/com/past9/phoneaos/places/Geofences.kt` (`:179`), `app/src/main/java/com/past9/phoneaos/inbox/InboxTriage.kt` (`:65`), `app/src/main/java/com/past9/phoneaos/inbox/InboxActions.kt` (`:30`), `app/src/main/java/com/past9/phoneaos/tools/TaskTools.kt` (`GoalCreateTool` `:38`), `app/src/test/java/com/past9/phoneaos/tasks/TaskExplainTest.kt` and `app/src/test/java/com/past9/phoneaos/TaskExplainSheetTest.kt` (create).
- **How:** `TaskDraft.toNewRow(now, source = "you", sourceRef = "")` fills the columns. Every other creator passes its own value: routine `routine` with an empty ref (the tool context exposes the label but not the trigger id), `GoalCreateTool` `agent`, geofence `geofence` + place id, inbox `inbox` + item id, capture `capture`. `explain` returns facts in a fixed order: State, Due (with `late` from `TaskPresentation.lateness` or a local day comparison), Reminder, Repeat, Blocked, Origin/OriginUnknown. The sheet maps each fact to one localized sentence; it is read-only and has only Close. Add a secondary “Explain” menu row in `TaskSheet` (next to Ask/Break into steps) that opens it.
- **Why:** The TODO explicitly forbids inventing an origin; deriving facts keeps the sheet honest when fields are blank.
- **Dependencies/Impacts:** Steps 1, 4 (source written). `TaskSheet` already owns sheet state; do not add a callback to `TaskActions`.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.tasks.TaskExplainTest" --tests "com.past9.phoneaos.TaskExplainSheetTest"` passes. Tests assert: a routine-origin task shows “routine”; a blank-source task shows the unknown sentence; opening Explain changes no row (fake DAO records zero writes).

### Step 7 — Task editor: priority, schedule and repeat in “Mais opções”

- **What:** Complete the progressive-disclosure editor: add priority, scheduled date/time and repeat controls, and extend the draft/saver.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/TaskDraft.kt`, `app/src/main/java/com/past9/phoneaos/data/DraftStore.kt` (use, no change), `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt` (`TaskDraftFields` `:406-503`, `AddTaskSheet` `:531-559`), `app/src/test/java/com/past9/phoneaos/TaskDraftTest.kt` (create/extend), `app/src/test/java/com/past9/phoneaos/TaskEditorTest.kt` (create).
- **How:** Add `priority: String = "normal"`, `scheduledAt: Long? = null`, `repeatRule: String = "none"` to `TaskDraft`; update `applyTo`, `toNewRow`, `from` and the positional `Saver` (append three values, bump the restore indices). Add `toJson()`/`fromJson()` (org.json) and persist the in-progress draft in `DraftStore.cell("task-draft:<id>")` on every change; initialize the sheet draft from that cell (falling back to the row), and clear the cell on Save or Delete. `rememberSaveable` still covers rotation; DraftStore covers closing the sheet, process death and reopening the same task. Use key `task-draft:new` for an unsaved row (`id == 0`) and `task-draft:<id>` for an existing one, and clear the key on Save or Delete. `canCommit` adds `(repeatRule == "none" || dueAt != null)`. In “Mais opções”, add a priority chip row, a schedule date/time row with clear, and a repeat row: chips None/Daily/Every N/Monthly day/Weekdays; Every N reveals a stepper 1..365; Monthly reveals 1..31; show `tasks_repeat_needs_date` when no due. Hide repeat and origin while `remote != null` with the linked notice. Keep one column and the existing Save contract.
- **Why:** The first section and the disclosure already exist; only three controls are missing. Changing the save contract would force a second save path.
- **Dependencies/Impacts:** Steps 1, 2, 4. The `Saver` order is positional; a missed value silently restores the wrong field, so test every field round-trip.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.TaskDraftTest" --tests "com.past9.phoneaos.TaskEditorTest"` passes. Tests assert all fields survive `from`→`Saver`→restore→`applyTo`; repeat with no date disables Save; Cancel then reopening the same task restores the in-progress draft; every previously editable field is still present.

### Step 8 — Calendar engine

- **What:** Build month/week cells from tasks and routines.
- **Where:** `app/src/main/java/com/past9/phoneaos/calendar/CalendarPlan.kt` (create), `app/src/test/java/com/past9/phoneaos/calendar/CalendarPlanTest.kt` (create).
- **How:** Tests: February 2026 with Monday start returns 42 cells starting 2026-01-26; Sunday start starts 2026-02-01; a task due 2026-02-10 appears only on that cell; a daily routine appears on every day in range; a weekly routine on its weekday; a disabled routine appears nowhere; a task with null `dueAt` appears nowhere; a DST day keeps the routine's local time. Implement `routineSlots` with `Routines.nextSlot` and the 1 000-step cap. Sort entries: tasks by `dueAt`, routines by `nextAt`.
- **Why:** The calendar is derived; the engine is the testable half, and it reuses the routine scheduler instead of re-parsing specs.
- **Dependencies/Impacts:** Steps 1–2 (day keys), existing `Routines.nextSlot` (`triggers/Routines.kt:94`), `SettingsStore.habitWeekStart()` for the default. No schema.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.calendar.CalendarPlanTest"` passes.

### Step 9 — Calendar screen and route

- **What:** Add the Calendar screen, route, drawer row and month/week toggle.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Calendar.kt` (create), `app/src/main/java/com/past9/phoneaos/ui/Routes.kt`, `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt`, `app/src/main/java/com/past9/phoneaos/MainActivity.kt`, `app/src/test/java/com/past9/phoneaos/CalendarShotsTest.kt` and `CalendarBehaviourTest.kt` (create).
- **How:** `CalendarScreen(tasks, routines, weekStart, actions)` holds only UI state: selected month/anchor, Month/Week toggle, selected day. Render a 7-column grid with weekday headers, day numbers, a dot/count per entry, and today outlined. Tapping a day shows a `LazyColumn` below (or a sheet on compact height) with task title + time + done/open and routine title + next time; tapping a task opens its `TaskSheet` through the existing `TaskFocus`/open path. Arrows move month/week; “Today” resets. Add `Routes.Calendar = "calendar"`, a drawer item under “Your day”, the route in `NavHost` with `listPad + navInset` bottom padding, and no FAB.
- **Why:** The screen must stay a projection of the two flows; no editing and no materialized occurrences.
- **Dependencies/Impacts:** Step 8. Drawer order: Chat, Home, Tasks, Calendar, Lists, Habits. `current route` fallback is `"chat"` (`MainActivity.kt:330-331`).
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.CalendarBehaviourTest" --tests "com.past9.phoneaos.CalendarShotsTest"` passes; screenshots recorded light/dark; manual: rotate, change week start in Settings, confirm the grid follows.

### Step 10 — List DAO and in-memory tests

- **What:** Implement `ListDao` behavior over the step-1 tables.
- **Where:** `app/src/main/java/com/past9/phoneaos/data/Db.kt` (modify; DAO already declared in step 1 if preferred, otherwise here), `app/src/test/java/com/past9/phoneaos/ListDaoTest.kt` (create).
- **How:** Tests: insert a list and two items; `nextPosition` returns 0 then 1 then 2; `moveItem(up/down)` swaps positions and returns false at the ends; check/uncheck persists across a new DAO read; `deleteListWithItems` removes both; item text survives exactly (no trim in the DAO); deleting an item leaves a position gap that `nextPosition` does not reuse. Use `AppDb.inMemory(context)` (`data/Db.kt:599-600`).
- **Why:** Reorder and cascade are the two places a hand-written child table breaks; test them at the DAO, not through Compose.
- **Dependencies/Impacts:** Step 1. No RemoteRows/DataOps work (D32).
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ListDaoTest"` passes.

### Step 11 — List tools

- **What:** Add `list_add`, `list_check`, `list_items` and register them.
- **Where:** `app/src/main/java/com/past9/phoneaos/tools/ListTools.kt` (create), `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (`:398`), `app/src/main/java/com/past9/phoneaos/remote/DeviceTools.kt` (`PHONE_ONLY` `:61`), `app/src/test/java/com/past9/phoneaos/ListToolsTest.kt` (create).
- **How:** `list_add(list, items: string[])`: find a case-insensitive list title or create it (`updatedAt=now`), append each non-blank item at `nextPosition`, return “Added N to <list>”. `list_check(list, item, checked=true)`: exact case-insensitive match first, else a unique `contains` match, else an error listing candidates; reject a blank/ambiguous item. `list_items(list)`: return unchecked then checked? Per rule 14 keep position order and prefix `[x]`/`[ ]`; include the list title. All tools use `Tool`/`ToolSpec`/`run(JSONObject, ToolContext)` (`tools/HabitTools.kt:22-83`) and touch the list's `updatedAt`. Mark all three `PHONE_ONLY` with the reason “local lists”.
- **Why:** The agent must operate the same rows the screen shows; a separate card list would diverge.
- **Dependencies/Impacts:** Step 10. `LentToolsTest` scans literal `ToolSpec("name"`; add the names to `DeviceTools.PHONE_ONLY` or the test fails.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ListToolsTest" --tests "com.past9.phoneaos.LentToolsTest"` passes; tool tests cover create/append, check/uncheck, ambiguous name, empty list, blank item.

### Step 12 — Lists screens, routes and drawer

- **What:** Add the lists index and list detail, with add/check/reorder/delete.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Lists.kt` (create), `ui/Routes.kt`, `ui/AppUi.kt`, `MainActivity.kt`, `app/src/test/java/com/past9/phoneaos/ListsBehaviourTest.kt` and `ListsShotsTest.kt` (create).
- **How:** `Routes.Lists = "lists"`, `Routes.ListDetail = "list/{id}"`. Index: `SubScreen` + `LazyColumn` of `AppCard` rows showing title and “N items”, a FAB/new-list sheet (title field), and a delete confirmation. Detail: items in `LazyColumn`, `Checkbox`/row tap toggles, checked rows use `TextDecoration.LineThrough` + muted color in place; overflow per item has Move up, Move down, Delete; an add-item field pinned above the list. All writes go through `g.db.listDao()` and `rememberCoroutineScope`; flows re-emit, so no optimistic copy. Empty states use `EmptyState`. Wire the drawer under “Your day” and the `NavHost` routes; `NavCounts` unchanged (no badge).
- **Why:** The TODO's acceptance is visual immediacy and persistence; a Flow plus DAO writes gives both without a state holder.
- **Dependencies/Impacts:** Steps 10–11. Drawer item uses `ui_nav_lists`. `FabRoutes` must not include lists (the screen has its own add field) unless the FAB is desired; keep it out.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ListsBehaviourTest" --tests "com.past9.phoneaos.ListsShotsTest"` passes: check strikes immediately, uncheck reverts, reorder persists after leaving and returning, delete list removes its items, adding an item appends at the end.

### Step 13 — Capture destination and intent handling

- **What:** Add `CaptureNav`, hoist `AddTaskSheet`, implement `ACTION_CAPTURE`, and fix intent replay.
- **Where:** `app/src/main/java/com/past9/phoneaos/capture/CaptureNav.kt` (create), `MainActivity.kt` (`onCreate` `:78-101`, `onNewIntent` `:153-159`, `handle` `:171-220`, `captureTask` `:658`, Home `:833/860-864`), `ui/screens/Tasks.kt` (`AddTaskSheet`), `app/src/test/java/com/past9/phoneaos/CaptureIntentTest.kt` and `CaptureNavTest.kt` (create).
- **How:** `CaptureNav.take()` returns and clears the ask in one call. In `handle`, before any other branch: if `intent.action == ACTION_CAPTURE`, read text (cap 2 000) and due long, then build a clean copy with both extras removed **and** `action = Intent.ACTION_MAIN`, `setIntent(clean)`, `CaptureNav.ask(text, due)`, and return. In `onNewIntent`, `setIntent(intent)` then `handle(intent)`. In `Root`, collect `CaptureNav.asks`, open one `AddTaskSheet(initial = TaskDraft(title = ask.text, dueAt = ask.dueAt, reminder = ReminderEscalation.OFF))`, and on Add set `source="capture"`, `reminder=OFF`, call `ops.insertTask`, then clear. Home's capture button calls `CaptureNav.ask()` and `go("home")` (or stays; the sheet is global). Duplicate check: before insert, query `tasks` flow for an open `owner=user` row with the same trimmed title and `dueAt`; show `capture_duplicate` and keep the sheet.
- **Why:** One state object means widget, shortcut and Home cannot diverge; stripping extras and calling `setIntent` kills the rotation replay behind #47.
- **Dependencies/Impacts:** Steps 1, 4, 7. `AddTaskSheet` currently lives inside `composable("home")`; move it to `Root` above the `NavHost`. `ReminderEscalation.OFF` is the existing constant used by `TaskDraft`.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.CaptureIntentTest" --tests "com.past9.phoneaos.CaptureNavTest"` passes. Tests: action + extras opens exactly one sheet; recreating the activity with the same intent does not reopen it; a duplicate title+due does not insert; an undated capture inserts with `reminder="none"` and `source="capture"`.

### Step 14 — Voice into the capture sheet

- **What:** Let the capture sheet dictate its title with the existing on-device speech path.
- **Where:** `MainActivity.kt` (next to `toggleMic` `:567-577`), `ui/screens/Tasks.kt` (`AddTaskSheet`), `app/src/test/java/com/past9/phoneaos/CaptureVoiceTest.kt` (create).
- **How:** Add `onDictate: (() -> Unit)? = null` to `AddTaskSheet`; render a mic icon button next to the title when non-null. MainActivity implements it with the same `SystemDictation`/`DictationHub` call `toggleMic` uses, a dedicated `ComposerBoxes.box("capture")` and `BoxWriter`, concatenating the final text into the title (space-separated, capped 2 000). On error, `AppNotice.say`. Do not route through `AssistActivity`.
- **Why:** Voice capture must work offline and must not become a model turn; reusing the dictation path keeps one microphone implementation.
- **Dependencies/Impacts:** Step 13. The sheet is already open; dictation only edits the title, so Save still validates.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.CaptureVoiceTest"` passes with a fake dictation callback appending text; manual on device with airplane mode: speak, text appears, Save creates the task.

### Step 15 — Capture widget, static shortcut and manifest

- **What:** Add the one-button widget, the static shortcut, and attach shortcuts metadata to every launcher alias.
- **Where:** `app/src/main/java/com/past9/phoneaos/capture/CaptureWidgetProvider.kt`, `app/src/main/res/layout/capture_widget.xml`, `app/src/main/res/xml/capture_widget_info.xml`, `app/src/main/res/xml/shortcuts.xml` (create); `AndroidManifest.xml`, `app/src/test/java/com/past9/phoneaos/IconGen.kt` (modify); `app/src/test/java/com/past9/phoneaos/CaptureWidgetTest.kt` and `ShortcutsXmlTest.kt` (create).
- **How:** Widget: `RemoteViews(packageName, R.layout.capture_widget)` with a label (`home_capture`) and a button; `setOnClickPendingIntent` with an explicit `Intent(context, MainActivity::class.java).setAction(ACTION_CAPTURE)`, `FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT`. `capture_widget_info.xml`: `minWidth=110dp`, `minHeight=40dp`, `updatePeriodMillis=0`, `initialLayout`, `resizeMode="none"`, `widgetCategory="home_screen"`. Manifest: `<receiver android:name=".capture.CaptureWidgetProvider" android:exported="false">` with `APPWIDGET_UPDATE` and the meta-data. Shortcut XML: one `<shortcut android:shortcutId="capture" android:enabled="true" android:icon="@mipmap/ic_launcher" android:shortcutShortLabel="@string/home_capture">` whose intent uses `ACTION_CAPTURE`, target package/class. Add `<meta-data android:name="android.app.shortcuts" android:resource="@xml/shortcuts" />` to `MainActivity` and to the alias template in `IconGen.kt:63-66`, then regenerate the aliases (`$env:GEN_ICONS='true'; ./gradlew testDebugUnitTest --tests "*IconGen*"`), which splices between the manifest markers. Verify the enabled alias has the metadata.
- **Why:** Static shortcuts attach to the launcher component (the alias), not to `MainActivity`; RemoteViews cannot host a usable text field, so the widget opens the tested sheet.
- **Dependencies/Impacts:** Steps 13. Regenerating icons rewrites many files; review the diff and keep the marker block intact. `targetSdk=28` supports both APIs.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.CaptureWidgetTest" --tests "com.past9.phoneaos.ShortcutsXmlTest"` passes; Robolectric asserts the widget's saved intent action is `ACTION_CAPTURE`; XML asserts exactly one shortcut. Manual: add the widget, tap → sheet; long-press the launcher icon → Capture → sheet.

### Step 16 — Paste an image from the clipboard

- **What:** Detect an image clip and import it through the existing attachment pipeline.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/ClipboardPicture.kt` (create), `ui/Composer.kt`, `ui/screens/Chat.kt` (attach sheet `:1726-1736` and `ChatActions` `:95`/`composer()` builder), `MainActivity.kt` (`composerTools` `:578-590` and the chat route callbacks), `app/src/test/java/com/past9/phoneaos/ClipboardPictureTest.kt` and `ComposerPasteTest.kt` (create).
- **How:** Tests first with a Robolectric `ClipboardManager`: text clip → null; `image/png` + URI → picture; description without MIME but resolver says `image/jpeg` → picture; non-image URI → null. Implement `clipboardPicture`. Add `ComposerActions.onPasteImage: ((Uri) -> Unit)? = null` and `ComposerTools.pasteImage(box, uri) {}`; map it in both `composerActionsFor` and `ChatActions.composer()`, and pass the MainActivity implementation from the chat route. In the Attach sheet, add a first row “Paste image” only when `clipboardPicture(...) != null`; tapping calls `onPasteImage(uri)`. MainActivity's `pasteImage` calls `importImage(uri)` and `box.addPhoto(path)`; null result → `AppNotice.say(composer_paste_failed)`. Do not read the clipboard on every recomposition; check on Attach tap and pass the result into the sheet state.
- **Why:** The clipboard grant is transient and downstream code needs a real file path; copying immediately is the only reliable path. Reading only on tap avoids Android 10+ focus prompts and battery cost.
- **Dependencies/Impacts:** Step 1 no schema. Existing photo tile shows/removes the attachment; `addPhoto` dedupes. Gallery picker behavior is unchanged.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ClipboardPictureTest" --tests "com.past9.phoneaos.ComposerPasteTest"` passes; Compose test taps Attach → Paste image → thumbnail appears → remove → gone; a text clip shows no Paste row.

### Step 17 — Approvals queue, counter and routing

- **What:** Expose live approval ids, build the Approvals screen, add the counter, and route the notification.
- **Where:** `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (pending flow), `ui/screens/Approvals.kt` (create), `ui/screens/ApprovalCard.kt` (`pending` `:58`), `ui/screens/HomeNeeds.kt` (`waiting`), `ui/AppUi.kt`, `MainActivity.kt`, `system/Phone.kt`, `ui/Routes.kt`, `app/src/test/java/com/past9/phoneaos/ApprovalsBehaviourTest.kt`, `ApprovalsShotsTest.kt`, `ReplyNotificationTest.kt` (extend).
- **How:** Add `pendingIds: StateFlow<Set<Long>>` updated in `ask`, `answer` and `stop` (the same places `pending` changes at `AgentRuntime.kt:1071-1108`). Change `Approval.pending` to `answer.isEmpty() && !cleared`, adding `cleared: Boolean = false` to the data class and filling it in `Approval.of(item)` from `meta.optBoolean("cleared")`. `Approvals.views` uses `Approval.pending`, `liveIds`, `meta.rid`, `meta.cleared`; derive risks. Screen: header count, pending cards first, expired section with Clear, inline `ApprovalDecisionButtons`; tapping a card opens the existing `ApprovalSheet`/details, not chat. Empty state. Route `approvals`; drawer row with count `NavCounts(approvals=…)`; Home `waiting` includes approvals and `NeedsYouCard` opens `approvals`. `Phone.notify` adds `open=approvals` to the content intent; add `Phone.clear(context, itemId)` (cancel id `itemId.toInt()`) and call it from `AgentRuntime.answer`/the remote decision path for that item id. Clearing writes `meta.cleared=true` via `ChatDao.update`.
- **Why:** `chat_items` is already durable and mirrored; a second table would need reconciliation. Expired handling is the honest behavior after process death; background local approvals cannot exist today (`interactive=false`), so the screen documents reality instead of promising them.
- **Dependencies/Impacts:** Steps 1 (none), existing `ApprovalCard` composables. `HomeNeeds.NeedStore` prune must not drop approval keys; verify the `when` branch. `ChatActions` unchanged.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ApprovalsBehaviourTest" --tests "com.past9.phoneaos.ApprovalsShotsTest" --tests "com.past9.phoneaos.ReplyNotificationTest"` passes. Tests: live local row decidable; stale local row expired and Clear removes it; linked `rid` row decidable; risk badges; counter drops on decide; notification intent has `open=approvals`.

### Step 18 — `plainForCopy` in copy, share and notifications

- **What:** One Markdown-to-plain function used by every text exit.
- **Where:** `app/src/main/java/com/past9/phoneaos/ui/Markdown.kt` (modify), `MainActivity.kt` (`onCopyResponse` `:1096-1100`, `onShareResponse` `:1101-1107`), `system/Phone.kt` (`notify` `:33-54`, `replyPosted` `:64-84`), `app/src/test/java/com/past9/phoneaos/PlainForCopyTest.kt` (create), `ReplyNotificationTest.kt`/`ChatActionsTest.kt` (extend).
- **How:** Tests: bold/italic/inline code removed; `# Heading` loses the hashes; `[label](https://x)` → `label`; a table becomes rows joined with ` · `; a fenced code block keeps its code and loses the fence; `[[image:/a.jpg]]` removed; `\n\n[Attached document: …]` removed; `\n\n[Shared with you …]` removed; `[Assistant sheet …` removed; ordinary paragraphs and `-` bullets survive. Implement in `Markdown.kt` using the existing `token`/`MdTable.split`; call `OpenUiLang.plainText` first. Replace the two MainActivity callbacks with `plainForCopy(item.text)`, and `Phone.notify`/`replyPosted` with the same. Leave the machine terminal copy (`Chat.kt:1216-1218`) raw.
- **Why:** One grammar owner prevents copy, share and notification from diverging, and the parser is already tested.
- **Dependencies/Impacts:** Step 1 none. `visibleText` remains for quotes/own messages but should delegate to `plainForCopy`? No: quotes may keep Markdown; do not change them.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.PlainForCopyTest" --tests "com.past9.phoneaos.ReplyNotificationTest" --tests "com.past9.phoneaos.ChatActionsTest"` passes.

### Step 19 — Persistent dismissal of turn errors

- **What:** Persist a dismissed error on its row and honor it on cold open.
- **Where:** `ui/screens/Chat.kt` (`isTurnError` `:600-602`, `hidden` `:282-309`, `ChatActions` `:95-147`, `TurnError` `:611-625`), `MainActivity.kt` (chat route callbacks), `app/src/test/java/com/past9/phoneaos/ChatActionsTest.kt` (extend), `app/src/test/java/com/past9/phoneaos/DismissedErrorTest.kt` (create).
- **How:** `isTurnError(item)` returns false when `meta.optBoolean("dismissed")`, **and** the `visible` filter drops any row whose meta has `dismissed=true` before composition (otherwise a dismissed error would fall through and render as a plain notice). Add `onDismissTurnError: (Long) -> Unit` to `ChatActions`; `TurnError` calls it instead of only hiding. MainActivity reads `dataDb.chat().get(id)`, copies `meta` with `dismissed=true`, and calls `update`. Keep a local optimistic hide so the card disappears before the Flow re-emits. Do not delete the turn. Malformed meta → not dismissed.
- **Why:** `rememberSaveable` dies with the process; the row is the durable record and already carries `meta.error`.
- **Dependencies/Impacts:** Step 18 touches the same chat callbacks but not the same lines. `HelperLive` already writes `meta.dismissed` (`ui/HelperLive.kt:204-217`), so follow that shape.
- **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.DismissedErrorTest" --tests "com.past9.phoneaos.ChatActionsTest"` passes: dismiss → row meta true; rebuild with the same items → no error card; a normal notice without `meta.error` is untouched.

### Step 20 — Translations, docs and the full gate

- **What:** Add every new string to `values/` and all 55 locales, update docs, run the full suite and the translation gate.
- **Where:** `app/src/main/res/values/strings_screens.xml`, `strings_chat.xml`, all `values-*` equivalents; `docs/features.md`, `docs/reminders.md`; `TODO.md` (mark items done only after the gate).
- **How:** New keys (reuse existing `cancel`, `delete`, `add`, `close`, `done`): `tasks_repeat`, `tasks_repeat_none/daily/every/monthly/weekdays`, `tasks_repeat_needs_date`, `tasks_priority`, `tasks_priority_high/normal/low`, `tasks_schedule`, `tasks_explain`, `tasks_explain_state/due/late/reminder/repeat/blocked/origin/origin_unknown`, `tasks_explain_source_you/agent/routine/capture/geofence/inbox`, `tasks_linked_repeat_unavailable`, `lists_title`, `lists_new`, `lists_name`, `lists_add_item`, `lists_empty`, `lists_delete_confirm`, `lists_move_up/down`, `ui_nav_lists`, `calendar_title`, `calendar_month`, `calendar_week`, `calendar_today`, `calendar_empty_day`, `ui_nav_calendar`, `approvals_title`, `approvals_empty`, `approvals_expired`, `approvals_expired_hint`, `approvals_clear`, `approvals_risk_command/spends/sends/deletes`, `ui_nav_approvals`, `capture_dictate`, `capture_duplicate`, `capture_widget_button`, `composer_paste_image`, `composer_paste_no_image`, `composer_paste_failed`. Keep `%1$d` placeholders, apostrophes escaped, no HTML. Update `docs/reminders.md:102` (recurrence is a task property now) and `docs/features.md` with a short section per feature. Run `py scripts/check-translations.py` then `./gradlew testDebugUnitTest`. Check that Roborazzi wrote light/dark images for Calendar/Lists/Approvals (`git status` shows them); a green run without new images is not evidence.
- **Why:** The translation gate is part of the unit suite (`TranslationsCheckTest.kt:43-46`); missing keys fail everything. Docs that say recurrence belongs to routines would become false.
- **Dependencies/Impacts:** All previous steps. Do not mark TODO items done before this passes.
- **Validation:** `py scripts/check-translations.py` exits 0; `./gradlew testDebugUnitTest` is green; `git status` shows the new screenshots; manual smoke on a device: create a daily task, complete it, see tomorrow's occurrence; capture from widget/shortcut/voice; check a list item; approve from the screen; copy a table reply.

## 15. Risks and Impacts

| Risk | Likelihood / impact | Mitigation |
|------|---------------------|------------|
| Linked desktop drops the new task fields on a round-trip | High if sent / data loss | D31: hide repeat/origin and reject explicit new fields while `RemoteHub.session.value != null`; ship the desktop field change before enabling. |
| Migration SQL differs from what Room expects | Medium / crash on open | Generate `11.json` first, copy the exact `createSql`, register in both builders, run `Schema11MigrationTest` plus a manual upgrade of a populated 10 database. |
| Completion inserts twice (double tap, tool retry) | Medium / duplicate tasks | `planCompletion` returns `next=null` for an already-`done` row; the UI disables the button while the write runs; test double-complete. |
| Undo deletes the wrong row | Low / data loss | `findInserted` matches `seriesId` + exact `dueAt` + non-done; if no match, only reopen the done row. Never delete by title. |
| Reminder completion re-enters the lock or drops the next occurrence | Medium / missed reminder | Write both rows inside the lock, re-arm after it; test `RecurringTaskBehaviourTest` with an insistent task. |
| Widget/shortcut never appears | Medium / feature invisible for some launchers | Metadata on every alias via `IconGen`, verify the enabled alias, manual test on the device; static shortcut is rank 0. |
| `exported=false` blocks widget updates on an OEM launcher | Low / widget stale | The initial layout still opens the sheet; manual test; if an OEM requires it, set `exported=true` with the explicit component and no sensitive extras. |
| 55-locale string churn introduces a broken placeholder | Medium / gate failure | Only `%1$d` in repeat/count strings; run `check-translations.py` before the full suite; no HTML in new keys. |
| Clipboard URI becomes unreadable between tap and copy | Medium / silent no-op | Copy immediately inside `pasteImage`, show `composer_paste_failed`, keep attachments unchanged. |
| Android 10+ shows a clipboard-access toast | Certain / cosmetic | Read only on explicit tap; one read per tap, never poll. |
| Approvals screen promises background approvals that cannot exist | Medium / misleading UX | Expired section is explicit; background runs still return “No answer”; TODO D10 remains separate. |
| Risk badge mistaken for a security boundary | Low / trust | Copy says “Likely”; decisions still enforce liveness; no auto-approve. |
| Lists diverge in linked mode | Low / confusion | D32 states local-only; the screen reads `g.db`, never the mirror; no remote tool. |
| Calendar cost with many routines | Low / jank | Cache per month, 1 000-step cap, no Room query per cell; measure with 200 tasks/50 routines. |
| `plainForCopy` strips user-authored bracket text | Low / data loss in copy | Only exact synthetic markers at the tail are removed; tests include a user paragraph starting with `[` and a real `[[wiki]]` link. |
| Dismissed meta conflicts with a retry that reuses the row | Low / error hidden forever | Retry deletes the error row (`AgentRuntime.kt:722-727`); a new error is a new row; clearing meta on reuse is not needed. |
| Schema version bump collides with the dirty working tree | Medium / merge pain | Land step 1 alone first; commit the untracked `10.json` with `11.json`; do not rebase or rewrite `main`. |

**Blast radius:** `TaskRow` is read by Home, Tasks, reminders, the plan sheet and the linked mirror; adding defaulted columns is source-compatible, but any code that compares whole rows (`undoCompletion`) must include the new fields or undo will treat a recurrence change as a difference. Lists are additive. Capture touches `MainActivity.handle`, the highest-traffic intent path; the early return and `setIntent` fix must not swallow share/pairing intents. Approvals reuse chat rows, so a wrong filter could hide a real question or show a decided one.

## 16. Test Strategy

**Pure JVM (no Robolectric)**

- `TaskRepeatTest`: grammar, DST, month clamp/recovery, weekdays, early/late, cap.
- `TaskCompletionTest`: plan shape, copies/clears, non-recurring, already-done, `findInserted`.
- `TaskExplainTest`: fact order, late flag, blank origin.
- `CalendarPlanTest`: 42 cells, week starts, task/routine placement, disabled routine, DST.
- `PlainForCopyTest`: every Markdown construct and synthetic block.

**Robolectric / Room**

- `Schema11MigrationTest`: 10 → 11 columns, tables, index, defaults.
- `ListDaoTest`: CRUD, positions, reorder boundaries, cascade, checked persistence.
- `RemoteRowsTaskTest`: full field round-trip and defaults.
- `ClipboardPictureTest`: text, image MIME, resolver fallback, non-image.
- `CaptureWidgetTest`: RemoteViews click intent action.
- `ShortcutsXmlTest`: one shortcut, action, target class.

**Compose / behaviour**

- `TaskToolsTest`, `ListToolsTest`: tool input/output against in-memory DAOs.
- `RecurringTaskBehaviourTest`: screen/tool/reminder completion + undo.
- `TaskDraftTest`, `TaskEditorTest`: draft round-trip, Save gating, cancel/back.
- `ListsBehaviourTest`, `ListsShotsTest`: strike/unstrike, reorder persistence, light/dark shots.
- `CalendarBehaviourTest`, `CalendarShotsTest`: navigation, day list, shots.
- `CaptureIntentTest`, `CaptureNavTest`, `CaptureVoiceTest`: one-shot extras, replay, duplicate, dictation.
- `ComposerPasteTest`: attach sheet row, thumbnail, remove.
- `ApprovalsBehaviourTest`, `ApprovalsShotsTest`: live/expired/linked, clear, counter, notification intent.
- `DismissedErrorTest`, extended `ChatActionsTest`: cold reopen.
- Extended `ReplyNotificationTest`, `ChatActionsTest`: plain copy/share/notify.

**Manual device checks (not automatable here)**

- Widget on the home screen, shortcut from the launcher, airplane-mode voice capture.
- Upgrade an installed 0.15.x build with tasks and a linked computer: open, create a task, confirm no crash and no field loss.
- Notification tap opens Approvals; decide from the notification path and from the screen.

**Existing conventions:** fixed zones (`TaskPresentationTest.kt:22-32`), explicit `now`/`zone` instead of `Clock.fixed`, `roborazzi.test.record=true` for screenshots, `AppDb.inMemory` for DAO tests, and the translation gate inside `testDebugUnitTest`. No new test dependency.

## 17. Acceptance Criteria

- [ ] A task can be created and edited with `none`, `daily`, `every:N`, `monthly:D` and `weekdays`; a repeat without a due date cannot be saved.
- [ ] Completing a daily task creates exactly one open occurrence at the next date and keeps the completed occurrence as `done`; completing early and late both follow §8.
- [ ] `monthly:31` fires on 28/29 February and returns to 31 March; DST days keep the local time.
- [ ] Undo within the notice window restores the original task and removes the new occurrence; no duplicate remains.
- [ ] No recurrence creates or edits a `TriggerRow`.
- [ ] A task shows a factual Explain sheet; a task with no recorded origin says so; opening it writes nothing.
- [ ] The editor exposes title/due/reminder first and priority/schedule/repeat under “Mais opções”; every previous field is still editable and saves the same; cancel/back preserves the draft.
- [ ] Lists: create, add, check (immediate strikethrough), uncheck, reorder up/down, delete item, delete list; all persist across leaving and returning.
- [ ] The agent can `list_add`, `list_check` and `list_items` against the same list the screen shows.
- [ ] The Approvals screen lists every pending approval/question, shows summary/details/risk, decides inline, removes the row immediately, and counts the same rows in the drawer/Home.
- [ ] A stale local approval is shown as Expired and cannot be approved; a linked approval still decides through the remote path.
- [ ] A capture from the widget, the static shortcut, Home and voice all open the same sheet and create one task in Tasks/Hoje according to its date; offline voice works; replay/rotation does not duplicate.
- [ ] A pasted clipboard image becomes a normal attachment thumbnail that can be removed and sent; text-only clips show no Paste row.
- [ ] The calendar month view is derived from task due dates and routine schedules, has 42 cells, respects the week start, and a day lists complete/open tasks and the routine's next time.
- [ ] Copy, share and the reply notification contain plain text (no `**`, `#`, table pipes, `[label](url)`, image markers or synthetic attachment blocks); the machine terminal copy is unchanged.
- [ ] Dismissing a turn error survives app restart and does not delete the turn.
- [ ] `py scripts/check-translations.py` exits 0; `./gradlew testDebugUnitTest` is green; new screenshots are recorded.
- [ ] Linked mode visibly hides repeat/origin and never silently drops them; lists remain available locally.

## 18. Final Checklist

- [ ] All 20 steps executed in order; each step's test ran red then green.
- [ ] `AppDb` version 11, both builders registered, `10.json` and `11.json` committed.
- [ ] `TaskRow` new fields survive `TaskDraft` round-trip and `RemoteRows` round-trip (or are guarded in linked mode).
- [ ] Every task completion path (screen, tool, reminder) uses `planCompletion`; no direct `status="done"` write remains for recurring tasks.
- [ ] List tools are registered and marked phone-only; `LentToolsTest` passes.
- [ ] Capture action is consumed once, `onNewIntent` calls `setIntent`, and `#47` replay is covered by a test.
- [ ] Widget/shortcut metadata is on every alias and the generator template.
- [ ] Approvals counter, Home entry, drawer entry and notification route all agree.
- [ ] `plainForCopy` is the only text exit for copy/share/notify; no raw Markdown remains in those paths.
- [ ] Dismissed errors persist via `meta.dismissed`; no deletion of the turn.
- [ ] New strings exist in all 55 locales; `check-translations.py` passes.
- [ ] `docs/features.md` and `docs/reminders.md` describe recurrence as a task property; `tools/upstream-sync.sh` expects schema 11.
- [ ] `./gradlew testDebugUnitTest` green; Roborazzi images for Calendar/Lists/Approvals present in light and dark.
- [ ] Manual smoke on a device: recurring task, list, capture (widget/shortcut/voice), paste, approvals, plain copy/notification, error dismissal, restart.
- [ ] No project convention violated; no unrelated file touched; working-tree edits preserved.




