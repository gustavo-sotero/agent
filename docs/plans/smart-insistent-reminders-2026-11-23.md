# Plan: Smart Insistent Reminders (TODO item 1, P0)

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-11-23
- **Scope:** Turn the single "due time" reminder into a three-intensity reminder with per-intensity channels, full-screen for the insistent case, a bounded ring that is heard with Do Not Disturb on, bounded escalation until an explicit response, and three answers that are not the same thing: **Saw it**, **Doing it now**, **Done**.
- **Goal:** A user tells the agent "remind me to take my pills at 21:00" and gets a reminder that rings, keeps coming back, cuts through Do Not Disturb because it is medicine, stops after a bounded number of attempts, leaves the phone exactly as it found it, survives reboot, and never marks the task done just because the user looked at the notification.
- **Architecture:** A pure escalation engine (`ReminderEscalation`, no Android) + a pure DND rule (`ReminderDnd`) + one persisted state row per open reminder (`reminder_state`) + one notification channel per (intensity, sound profile) pair, with a `_dnd` variant that bypasses priority-only + a short foreground ring service (`ReminderRingService`) on the alarm stream for the insistent case + the existing `ExactAlarms` alarm path reused for every attempt + receiver actions that move state, not only task status.
- **Tech Stack:** Kotlin 2.2.10, Room 2.7.0 + KSP, Compose Material 3, `NotificationCompat` / `NotificationManagerCompat`, `AlarmManager` through `system/Alarms.kt`, JUnit 4 + Robolectric, Roborazzi.
- **Spec:** `TODO.md`, section "1. Lembretes insistentes inteligentes — P0" (objective, design, acceptance criteria, tests, out of scope).

## Decisions to veto

Each line is exactly one `default — vetoable` row of §3, in row order; flipping one is a sentence, not a rewrite.

1. **Row 2 — sound is a closed set of three profiles** (`default`, `soft`, `alarm`), not an arbitrary device ringtone URI, and the channel list is capped at twelve (`3 intensities × 3 sounds`, plus the `_dnd` twin of the `insistent` ones, created lazily). Flip: allow a device URI and create `reminders_<intensity>_u<sha1-8>` channels (unbounded, user-visible clutter), or fix one sound per intensity (three channels, and the `sound` parameter disappears).
2. **Row 3 — the legacy `reminders` channel is left in place** on installed devices and never written again. Flip: delete it in a one-time migration (drops any notification still posted in it).
3. **Row 4 — reminder settings live on `TaskRow`** (five columns), not in a separate `reminder_rules` table. Flip: move them into `reminder_rules` if a task ever needs more than one reminder.
4. **Row 8 — escalation stops six hours after `dueAt`** even with attempts left. Flip: let the cap be `null` and escalate until the task changes or the day ends.
5. **Row 10 — "Doing it now" uses a 25-minute check-in window** and one check-in attempt; no picker in v1. Flip: show a 10 / 25 / 60 chooser in the notification (needs an extra action or a dedicated activity).
6. **Row 14 — a deferred attempt does not spend a try.** Flip: count the deferral, so a task crossing one quiet night loses two of its budget slots.
7. **Row 16 — actions are four**, in the order `Doing it now`, `Saw it`, `Done`, `Snooze 1 h`; the fourth appears only when the shade is expanded on API < 31. Flip: drop `Snooze` from the notification and keep it only in `TaskSheet`.
8. **Row 17 — lock-screen visibility is `VISIBILITY_PRIVATE`** for every intensity. Flip: `VISIBILITY_PUBLIC` for `insistent` + `urgent` only.
9. **Row 18 — `reminder = "none"` keeps `dueAt`** and only disables the alarm. Flip: make "none" clear `dueAt` too (loses "due but silent").
10. **Row 21 — the end-of-escalation record is a low-importance notification** (`reminders_status`, no sound) plus the state row; no chat item in v1. Flip: also insert a chat activity line once a runtime entry point for background chat writes is agreed.
11. **Row 22 — `reminder_state` rows are pruned 30 days after their last write.** Flip: keep them forever (the table is read on every `syncAll`) or prune at 7 days.
12. **Row 24 — in "Total silence" the ring lifts the interruption filter to `PRIORITY` (never `ALL`) and restores the saved filter afterwards; the switch `dnd_lift` defaults to on.** Flip: default the switch off (rings only where the system already allows a sound), or never touch the global filter at all.
13. **Row 25 — the ring plays 45 seconds, with a 2-minute hard cap.** Flip: 15 s / 60 s, or ring until it is answered (still bounded by the six-hour cap).
14. **Row 28 — Reliability carries a "Test a reminder now" button** that schedules a real reminder 15 s ahead through the normal pipeline and shows what happened (time, filter before/after, bypass granted). Flip: keep only the diagnostic rows and drop the self-test.

## Review Focus

The seven ways this feature goes wrong; each has a named test in §16.

1. **The reminder never stops** — a repeat loop with no bound, or a bound read from the wrong field. Test: `escalationStopsAtSixHourCap`, `insistentRepeatsTwoMinutesUpToFiveTries`.
2. **"Saw it" quietly completes the task** — the exact confusion the item exists to remove. Test: `ackLeavesStatusTodoAndStopsAttempts`.
3. **A channel importance is "changed" and silently ignored** — the user thinks `gentle` is quiet while the channel stays HIGH. Test: `existingChannelImportanceIsNeverChanged`.
4. **Reboot or a task edit loses or duplicates an attempt** — the `armed` map and the state rows disagree. Test: `handledTasksAreNotArmedOrCancelled`, `aRebootRestoresOnePendingAttempt`, `receiverIsIdempotentOnDoubleDelivery`.
5. **A non-urgent insistent reminder rings at 03:00** — quiet hours bypassed because intensity was mistaken for urgency. Test: `quietHoursDeferWithoutSpendingATry`, `urgentBypassesQuietHours`.
6. **An unauthorised full-screen intent swallows the reminder** — `setFullScreenIntent` without the app op on Android 14+. Test: `insistentPostsHeadsUpOnSdk34WithoutFullScreenPermission`.
7. **The DND lift sticks** — the phone is left in "priority only" after the ring, or the ring plays over an unattended phone until the battery dies. Test: `ringServiceRestoresVolumeAndFilterOnStop`, `ringNeverExceedsTheCap`, `liftOnlyForUrgentInsistentWithAccess`.

## Global Constraints

Every step inherits these; none may be traded away for a shorter diff.

- `targetSdk = 28` is deliberate (the Termux route for downloaded runtimes); do not raise it, do not "fix" `ExpiredTargetSdkVersion`. It is also what keeps `setInterruptionFilter` able to change the global filter: from `targetSdk 35` that call only creates an `AutomaticZenRule` (§10).
- Notification channels are immutable: importance, sound and vibration are fixed at creation. A new behavior gets a new channel id, never an attempt to change an existing one.
- Notification actions and `BroadcastReceiver` bodies must be idempotent — the system may deliver the same intent twice and the process may be dead.
- Do Not Disturb belongs to the user: the app never edits the DND policy (categories, allowed contacts, schedules), never sets `INTERRUPTION_FILTER_ALL`, and lifts the filter to `PRIORITY` only while an `insistent` + `urgent` reminder rings, restoring the saved filter on every exit path.
- Tool descriptions, tool schemas and model prompts are English; every user-visible string is localized in `app/src/main/res/values/` **and all `values-<locale>/`**, then `scripts/check-translations.py` must pass (it fails on a missing key, a changed placeholder, or English left over).
- No new Android permission without: a justification line in the UI, a request flow, and a row in `ui/screens/Reliability.kt` / `system/Background.kt`. This plan adds **no** permission and **one** manifest entry (the ring service); `ACCESS_NOTIFICATION_POLICY`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `USE_FULL_SCREEN_INTENT` and `VIBRATE` are already declared.
- No user-facing copy that judges the user; reminders report what happened, never scold.
- "Done" = `./gradlew testDebugUnitTest` green, diff reviewed, translations gate green. There is no CI.
- Do not touch `app/src/main/jniLibs/`, `app/src/main/assets/runtime/`, or generated runtime assets.
- Roborazzi records screenshots only with `roborazzi.test.record=true` (already set); a green run can still write nothing.

## 1. Context

Today one reminder = one alarm = one notification.

- `triggers/Reminders.kt`: `object Reminders` with `const val CHANNEL = "reminders"`; `syncAll(context, force)` arms `ExactAlarms` for every open user task with a `dueAt`, and `fire(context, id, at)` posts one notification in the `reminders` channel (`IMPORTANCE_HIGH`) with two actions, `rt_done` and `svc_reminder_later`. `ReminderActionReceiver` handles `DONE` (status `done`) and `LATER` (`dueAt = now + 1 h`), then calls `Reminders.syncAll`.
- `triggers/ReminderPlan.kt` (29 lines, pure): `Due`, `Plan(arm, cancel, missed)`, `key(id, dueAt) = "$id@$dueAt"`, `MISSED_WINDOW = 24 h`. Tested by `app/src/test/java/com/past9/phoneaos/ReminderPlanTest.kt` (four tests, plain JUnit 4).
- `system/Alarms.kt`: `ExactAlarms.intent()` builds the `PendingIntent` with request code `0` and data `agent://alarm/$action/$id`, so one action + one id = exactly one pending alarm — re-arming replaces it. `set()` prefers `setAlarmClock` when `clock = true` and exact alarms are allowed. `AlarmReceiver` calls `Reminders.fire` for `ACTION_REMINDER` inside `CoroutineScope(Dispatchers.IO)` with `phone.workStarted()/workFinished()` to avoid a broadcast ANR.
- `system/Phone.kt:207-219`: `BootReceiver` → `Rearm.all(context)` — the one place that re-arms everything after reboot, app update and clock change. `Rearm.all` (`system/Alarms.kt`) already calls `Reminders.syncAll(context, force = true)`.
- `App.kt:47`: every task change re-runs `Reminders.syncAll` after a 1500 ms debounce.
- `triggers/Proactive.kt`: `QuietHours` (parse/serialize, `isQuiet`, `nextLoud`) is pure and tested; `WakePlan.effectiveAt` already shows the "urgent bypasses quiet hours" rule.
- `wakeup/WakePermissions.kt:23`: `val fsi = Build.VERSION.SDK_INT < 34 || nm?.canUseFullScreenIntent() == true` — the exact full-screen check this feature must reuse; `checks()` returns `Check("fullscreen", …)` and `fix()` opens `ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT`.
- `ui/screens/Reliability.kt`: rows for notifications / battery / exact alarms / calendar plus the quiet-hours chips; the natural home for the full-screen diagnostic.
- **Do Not Disturb, already in the app:** `AndroidManifest.xml:40` declares `ACCESS_NOTIFICATION_POLICY` and `:18` declares `FOREGROUND_SERVICE_MEDIA_PLAYBACK`; `wakeup/WakePermissions.kt:24` computes `nm?.isNotificationPolicyAccessGranted == true` and `:34` exposes it as `Check("dnd", …)` with `Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS`, rendered by `ui/screens/WakeupsSheet.kt:33,50`.
- **The working precedent for a ring:** `wakeup/WakeUpService.kt` is a `mediaPlayback` foreground service (manifest `:593`) that loops the alarm ringtone on `USAGE_ALARM` (`startPlayer`, `:137-149`), raises and restores `STREAM_ALARM` (`:153-165`), vibrates with `USAGE_ALARM` (`:167-176`), and creates its `wakeups_ring` channel with `setBypassDnd(true)` (`:198-209`). `system/ForegroundGuard.kt` is the guard that makes "start foreground, then notify" crash-free (its doc records the 22 Oct 2026 crash this prevents). `docs/wear.md:107,113` describes the same behavior on the watch.
- **What each DND filter does** (developer.android.com, `NotificationManager`): `INTERRUPTION_FILTER_NONE` ("Total silence") suppresses every notification and mutes every audio stream except calls; `INTERRUPTION_FILTER_ALARMS` ("Alarms only") lets `CATEGORY_ALARM` + `USAGE_ALARM` through; `INTERRUPTION_FILTER_PRIORITY` ("Priority only") lets channels with `setBypassDnd(true)` through. `setInterruptionFilter` needs policy access and stops changing the global filter for apps targeting API 35+.
- `data/Db.kt`: `AppDb` is `version = 3` with `fallbackToDestructiveMigration(true)` and the comment "Pre-release: no installed users yet, so schema changes simply rebuild." `TaskRow` has no reminder fields; `TaskDao.openTasks()` returns tasks with `status != 'done'`.
- `tools/TaskTools.kt`: `task_add` (title, owner, notes, goal_id, due) and `task_update` (id, status, title, notes, blocker, due) are the only ways a task is created or edited; `parseWhen` parses ISO dates.
- `agent/AgentRuntime.kt:372` registers the four task tools; `:538` holds the to-do bullet of the system prompt.
- `ui/screens/Tasks.kt`: `TaskSheet` (info + one primary button) and `AddTaskSheet` (title + due chips) are where reminder choice belongs; `MainActivity.kt:648` wires `TaskActions` and `MainActivity.kt:238-239` collects `goals`/`tasks`.

## 2. Goal and Non-Goals

**Goal**

1. A task carries an intensity (`gentle`, `normal`, `insistent`, or `none`) and optional overrides (urgent, sound profile, repeat minutes, max attempts).
2. Each intensity has its own channel because channel importance cannot change after creation; `insistent` adds a full-screen intent when the phone allows it.
3. An attempt sequence per reminder, stored in `reminder_state`, bounded by `maxTries` and by a six-hour cap, surviving reboot, app update and clock change.
4. Three explicit answers: `Saw it` stops this escalation and leaves the task open; `Doing it now` sets `doing`, pauses escalation and schedules one check-in; `Done` sets `done` and clears everything. `Snooze 1 h` stays secondary.
5. Quiet hours are respected by `gentle`/`normal` and by non-urgent `insistent`; only `urgent` rings through.
6. An `insistent` + `urgent` reminder is heard with Do Not Disturb on — in "Priority only", in "Alarms only", and (with the switch on) in "Total silence" — and the phone is left on its previous filter, volume and notification state afterwards.
7. The agent can set and adjust all of it through `task_add`, `task_update` and a new `reminder_set`, and is taught the difference between acknowledging and completing.

**Non-Goals**

- Changing the user's Do Not Disturb policy (categories, allowed contacts, schedules): the app only lifts the filter during a ring and restores it.
- A ring that outlives its answer: no "ring until dismissed" mode, no second ring service.
- Actions on the full-screen surface (needs a dedicated Activity; the full-screen intent opens the app).
- Per-reminder arbitrary ringtone URIs, per-reminder vibration patterns, custom snooze durations from the notification.
- Recurring reminders for the same task (a task keeps one reminder; recurrence belongs to routines, item 3 of the TODO).
- Calendar-driven reminders (item 2 of the TODO).

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|---|---|---|---|
| 1 | Three intensities with fixed defaults: `gentle` = 1 attempt, no repeat, `IMPORTANCE_DEFAULT`, no vibration; `normal` = every 5 min, max 3; `insistent` = every 2 min, max 5, `IMPORTANCE_HIGH`, full screen when allowed | user-confirmed (TODO §1 design) | One channel with a priority flag | Channel importance is immutable, so distinct loudness needs distinct channels |
| 2 | Channel id = `reminders_<intensity>_<sound>`, plus a `_dnd` suffix for the `insistent` variants created with notification-policy access; sound ∈ `default|soft|alarm`; created lazily, max 12 | default — vetoable | Arbitrary ringtone URI → one channel per URI; or a single sound per intensity | Keeps per-reminder sound possible inside a bounded, user-legible channel list |
| 3 | Legacy `reminders` channel kept, never written | default — vetoable | Delete it on upgrade | Deleting drops whatever is still posted in it; an unused channel is harmless |
| 4 | Reminder settings are five new `TaskRow` columns (`urgent`, `reminder`, `reminderSound`, `reminderRepeatMin`, `reminderMaxTries`) | default — vetoable (TODO leaves the table choice open) | A `reminder_rules` table keyed by task | One task has one reminder today; a join for five columns is cost without a use |
| 5 | Escalation state in a new `reminder_state` table, one row per task, primary key `taskId` | evidence — TODO §1 recommends it; `data/Db.kt` allows a cheap schema bump pre-release | Prefs map like `Reminders.armed/said` | Survives reboot and app update, is queryable by the UI, and can be pruned (`prune(before)`) |
| 6 | Attempts live on the existing `ACTION_REMINDER` alarm; `at` = the attempt time, guard = `state.nextAt == at` | evidence `system/Alarms.kt:ExactAlarms.intent` (one action + id = one pending alarm) | A new `ACTION_REMINDER_ESCALATION` | Only one attempt is ever pending per reminder, so reuse is safe and needs no manifest change |
| 7 | `ReminderPlan.plan` gains `handled: Set<Long>` excluding tasks under escalation from arm/cancel/missed | evidence `triggers/ReminderPlan.kt` | Let `syncAll` filter afterwards | Keeps the pure planner the single owner of "what is armed", so the rule stays testable |
| 8 | Escalation ends on `maxTries` **or** six hours after `dueAt`, whichever comes first | default — vetoable | Only `maxTries` | With 5 tries × 2 min the cap is unreachable; with a custom `repeat_min = 60` it is what stops an all-night ring |
| 9 | `Saw it` → `ack = "acked"`, `nextAt = null`, notification cancelled, task untouched | user-confirmed (TODO acceptance criterion) | Arm a follow-up | The requirement is explicit: acknowledging must not equal completing |
| 10 | `Doing it now` → status `doing`, `phase = "checkin"`, `tries = 1`, `nextAt = now + 25 min`; one check-in attempt in `gentle` loudness, then stop | default — vetoable | A duration picker; reusing the normal repeat budget | A single gentle "still on it?" is enough, and 25 min matches the default task estimate |
| 11 | `Done` → status `done`, state row deleted, alarm and notification cancelled | user-confirmed | Keep the row for history | Nothing reads a completed reminder; the task row is the history |
| 12 | `Snooze 1 h` → `dueAt = now + 1 h`, state row deleted, re-sync (exactly today's `LATER`) | evidence `triggers/Reminders.kt:ReminderActionReceiver` | Keep `dueAt`, move only `nextAt` | Preserves behavior users already have and keeps `said`/`armed` logic unchanged |
| 13 | Quiet hours: `gentle` and `normal` always defer to `QuietHours.nextLoud`; `insistent` defers unless `TaskRow.urgent` | user-confirmed (TODO §1) | Apply quiet hours to every intensity | Insistent + urgent is the only combination that must ring at night (medicine, flight) |
| 14 | A deferred attempt does not spend a try | default — vetoable | Count the deferred slot | The user never saw it, so the budget must not shrink; the six-hour cap still bounds it |
| 15 | Full screen only for `insistent`, only when `Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()`; otherwise heads-up plus the row in `Reliability` | evidence `wakeup/WakePermissions.kt:23` | Always call `setFullScreenIntent` | An unauthorised full-screen intent silently degrades on Android 14+, so the diagnostic is the only honest signal |
| 16 | Notification order `Doing it now`, `Saw it`, `Done`, `Snooze 1 h`; request codes `3, 2, 0, 1` (the existing `nid * 4 + code` stride) | default — vetoable | Keep `Done` first | The collapsed shade shows three actions on API < 31; the answer that is *not* "done" must be reachable without expanding |
| 17 | `VISIBILITY_PRIVATE` for every intensity | default — vetoable | Public for insistent | Task titles are personal; the icon and app name are enough on a locked screen |
| 18 | `reminder = "none"` disables the alarm but keeps `dueAt` | default — vetoable | Clear `dueAt` | "Due but silent" is a real state (a task with a soft deadline) |
| 19 | Task creation keeps `reminder = "normal"` by default, which reproduces today's behavior through `reminders_normal_default` | evidence `data/Db.kt:TaskRow.status = "todo"` default pattern | Opt-in reminders only | Existing users must not lose their reminders after the upgrade |
| 20 | `reminder_set` exists only to adjust an existing reminder; creation stays on `task_add` | user-confirmed (TODO §1 prefers extending the task tools) | Only new parameters, no new tool | Adjusting an attempt sequence (snooze, stop, re-intensify) is not a task edit |
| 21 | Escalation-end record = one `IMPORTANCE_LOW` notification on channel `reminders_status`, plus `ack = "exhausted"` in the state row | default — vetoable | A chat item via the runtime | There is no verified background-chat write entry point; a silent notification is a record the user can see |
| 22 | The end-of-escalation notification is the only thing posted on `reminders_status`; state rows are pruned 30 days after their last write | default — vetoable | Never prune; prune at 7 days | The table is read on every `syncAll`; pruning keeps that O(open tasks) |
| 23 | An `insistent` + `urgent` reminder is heard with Do Not Disturb on: `reminders_insistent_<sound>_dnd` channels are created with `setBypassDnd(true)` only when notification-policy access is granted, and the result is verified with `NotificationChannel#canBypassDnd()` instead of assumed; without access the plain channel is used and `Reliability` shows the missing access | user-confirmed (user asked for the DND override) | Never bypass DND and only document the limitation; route reminders through `WakeHub`/`WakeUpService` | Channel bypass is immutable, so the channel id has to differ by access; the read-back is the only evidence the OEM honored the flag; routing through the wake path would make a reminder a wake for every paired device (§27) |
| 24 | Under `INTERRUPTION_FILTER_NONE` the ring lifts the interruption filter to `PRIORITY` for the ring only and restores the saved filter; the switch `dnd_lift` defaults to on | default — vetoable | Never touch the global filter | Total silence mutes every stream by design (API reference), so only the filter makes the ring audible |
| 25 | The ring plays 45 s (alarm stream, looping) with a 2-minute hard cap | default — vetoable | Ring until answered | Long enough to notice, short enough never to fight the phone; any answer stops it earlier |
| 26 | Only `insistent` rings; `gentle` and `normal` keep a single system notification sound | evidence — TODO §1 (insistent is the intensity that carries the alarm sound) | Ring for `normal` too | A phone that rings must mean "this one matters", or the intensity scale means nothing |
| 27 | The ring runs in a short-lived foreground service `ReminderRingService` (`mediaPlayback`) that reuses the reminder's notification id | judgment (internal shape) | A channel sound; a `MediaPlayer` inside the receiver; `WakeHub.ring` / `WakeUpService` with a synthetic wake | A channel sound cannot loop, cannot be heard under total silence, and cannot be stopped by another action; `wakeup/WakeUpService.kt:198-209` proves the shape. The wake path is rejected because it would show a reminder as a wake on the watch and on the paired computer and inherit "ring until answered" against `maxTries` |
| 28 | `Reliability` carries a self-test: "Test a reminder now" schedules a real `insistent` + `urgent` task 15 s ahead through the normal pipeline and renders the recorded result (scheduled vs actual time, filter before/after, bypass granted) | default — vetoable | Diagnostics rows only, no self-test | A DND setup can only be trusted after a real ring; the button proves the path on the user's own phone and gives the OEM a chance to fail in front of them, not at the medicine reminder |

## 4. Architecture

```
AgentRuntime task_add / task_update / reminder_set
        │ writes TaskRow(reminder, urgent, sound, repeat, maxTries)
        ▼
App.kt debounce(1500) ─► Reminders.syncAll ──┬─► ReminderPlan.plan(open, armed, said, now, forced, handled)
   (any task change)                         │        └─► ExactAlarms.set/cancel  (ACTION_REMINDER)
                                             └─► for each active ReminderStateRow: arm state.nextAt
AlarmReceiver (ACTION_REMINDER)
        ▼
Reminders.fire(id, at) ─► state.nextAt == at ? ─► quiet? defer : show() + tries+1 + nextAt=afterFire(...)
        │                                                   │
        ▼                                                   ├─ insistent? ─► ReminderRingService (mediaPlayback, ≤45 s)
   state row upsert                                         │      ├─ filter NONE + access + dnd_lift ► dnd_prev, setInterruptionFilter(PRIORITY)
        ▲                                                   │      ├─ MediaPlayer USAGE_ALARM looping + STREAM_ALARM raised
        │                                                   │      └─ stop on ring end / ACK / DONE / START / dismiss ► restore volume + filter
        │                                                   ▼
        │                                     channel reminders_<intensity>_<sound>[_dnd]
        ▲                                                   │
        │                                     actions: START / ACK / DONE / LATER
ReminderActionReceiver ◄────────────────────────────────────┘
   (every action calls ReminderRingService.stop first)
   START → task.status=doing, phase=checkin, nextAt=now+25m
   ACK   → ack="acked", nextAt=null                (task untouched)
   DONE  → task.status=done, row deleted, alarm+notification cancelled
   LATER → dueAt=now+1h, row deleted, re-sync
```

Layers:

- **Pure** (`triggers/ReminderEscalation.kt`): the rule (defaults, clamps, channel id) and the attempt arithmetic (first attempt, next attempt, acknowledge, start, expire). No Android types except the Room entity it returns.
- **Pure** (`triggers/ReminderDnd.kt`): which interruption filter is audible, when to lift it, and how long a ring lasts. Integers in, booleans out.
- **Ring** (`triggers/ReminderRingService.kt`): the foreground `mediaPlayback` service that loops the alarm sound, raises and restores the alarm stream volume, lifts and restores the interruption filter, and stops on the ring length or on any answer.
- **Repository** (`triggers/Reminders.kt`): owns `armed`, `said`, channel creation, notification building, alarm calls, state persistence, and starting/stopping the ring.
- **Transport** (`system/Alarms.kt`, unchanged): one `ACTION_REMINDER` alarm per reminder, re-armed for each attempt.
- **Entry points**: `ReminderActionReceiver` (four actions), `AlarmReceiver` (attempt), `BootReceiver` → `Rearm.all` (restore), `App.kt` (task edits), `ReminderSetTool`.
- **Surface**: `TaskSheet`/`AddTaskSheet` (choice + live state), `Reliability` (full-screen, DND access, DND lift switch).

Why this decomposition: the time arithmetic is where the bugs live and it must be testable in milliseconds on the JVM; the Android glue must stay thin enough that Robolectric can drive one receiver and one channel.

## 5. Contracts

### 5.1 Database (`data/Db.kt`)

```kotlin
@Entity(tableName = "tasks")           // unchanged table, five new columns
data class TaskRow(
    /* existing: id, goalId, title, notes, status, dueAt, owner, blocker, createdAt, updatedAt */
    val urgent: Boolean = false,
    val reminder: String = "normal",      // "gentle" | "normal" | "insistent" | "none"
    val reminderSound: String? = null,    // "default" | "soft" | "alarm" | null (intensity default)
    val reminderRepeatMin: Int? = null,   // overrides the intensity default, clamped 1..60
    val reminderMaxTries: Int? = null,    // overrides the intensity default, clamped 1..10
)

@Entity(tableName = "reminder_state")
data class ReminderStateRow(
    @PrimaryKey val taskId: Long,
    val dueAt: Long,
    val phase: String = "escalation",   // "escalation" | "checkin"
    val tries: Int = 0,
    val nextAt: Long? = null,           // null = nothing armed
    val ack: String = "pending",        // "pending" | "acked" | "started" | "done" | "exhausted"
    val lastFiredAt: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Dao
interface ReminderStateDao {
    @Query("SELECT * FROM reminder_state") fun states(): Flow<List<ReminderStateRow>>
    @Query("SELECT * FROM reminder_state") suspend fun all(): List<ReminderStateRow>
    @Query("SELECT * FROM reminder_state WHERE taskId = :taskId") suspend fun state(taskId: Long): ReminderStateRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: ReminderStateRow)
    @Query("DELETE FROM reminder_state WHERE taskId = :taskId") suspend fun delete(taskId: Long)
    @Query("DELETE FROM reminder_state WHERE updatedAt < :before") suspend fun prune(before: Long)
}
```

`@Database(version = 4, entities = […, ReminderStateRow::class])`, `abstract fun reminders(): ReminderStateDao`. `open()` keeps `fallbackToDestructiveMigration(true)` and its comment.

### 5.2 Pure engine (`triggers/ReminderEscalation.kt`, new)

```kotlin
object ReminderEscalation {
    const val GENTLE = "gentle"; const val NORMAL = "normal"; const val INSISTENT = "insistent"; const val OFF = "none"
    val INTENSITIES: List<String> = listOf(GENTLE, NORMAL, INSISTENT)

    const val SOUND_DEFAULT = "default"; const val SOUND_SOFT = "soft"; const val SOUND_ALARM = "alarm"
    val SOUNDS: List<String> = listOf(SOUND_DEFAULT, SOUND_SOFT, SOUND_ALARM)

    const val ACK_PENDING = "pending"; const val ACK_ACKED = "acked"; const val ACK_STARTED = "started"
    const val ACK_DONE = "done"; const val ACK_EXHAUSTED = "exhausted"
    const val PHASE_ESCALATION = "escalation"; const val PHASE_CHECKIN = "checkin"

    const val MIN = 60_000L
    const val HARD_CAP = 6L * 60 * MIN       // no attempt past dueAt + 6 h
    const val CHECKIN_MIN = 25               // "still on it?" window after START
    const val SNOOZE_MIN = 60
    const val GENTLE_REPEAT_MIN = 0; const val NORMAL_REPEAT_MIN = 5; const val INSISTENT_REPEAT_MIN = 2
    const val GENTLE_TRIES = 1; const val NORMAL_TRIES = 3; const val INSISTENT_TRIES = 5
    const val MAX_REPEAT_CAP = 60; const val MAX_TRIES_CAP = 10

    data class Rule(
        val intensity: String = NORMAL,
        val sound: String = SOUND_DEFAULT,
        val repeatMin: Int = NORMAL_REPEAT_MIN,
        val maxTries: Int = NORMAL_TRIES,
        val urgent: Boolean = false,
    ) { val repeats: Boolean get() = repeatMin > 0 && maxTries > 1 }

    fun rule(intensity: String, sound: String? = null, repeatMin: Int? = null,
             maxTries: Int? = null, urgent: Boolean = false): Rule
    fun channelId(intensity: String, sound: String, dnd: Boolean = false): String
    // "reminders_normal_default" / "reminders_insistent_alarm_dnd"
    fun firstAt(rule: Rule, dueAt: Long, quiet: QuietHours, zone: ZoneId): Long
    fun afterFire(rule: Rule, state: ReminderStateRow, now: Long, quiet: QuietHours, zone: ZoneId): Long?
    fun acknowledge(state: ReminderStateRow, now: Long): ReminderStateRow
    fun start(state: ReminderStateRow, now: Long, windowMin: Int = CHECKIN_MIN): ReminderStateRow
    fun expire(state: ReminderStateRow, now: Long): ReminderStateRow
    fun active(state: ReminderStateRow): Boolean                        // ack == pending || ack == started
}
```

Exact semantics (the tests assert these):

- `rule(...)`: unknown intensity → `NORMAL`. `sound` null → intensity default (`gentle`→`soft`, `normal`→`default`, `insistent`→`alarm`). `repeatMin` clamped to `1..60`, `maxTries` to `1..10`. `gentle` forces `repeatMin = 0, maxTries = 1`.
- `channelId(..., dnd = true)` is used for `insistent` only, and only when `nm.isNotificationPolicyAccessGranted` is true; the suffix belongs to the id because channel bypass is immutable — a channel created without it can never gain it later. Without access, `fire` and `syncAll` pass `dnd = false` and `Reliability` shows the missing access.
- `firstAt`: `if (rule.urgent) dueAt else quiet.nextLoud(Instant.ofEpochMilli(dueAt).atZone(zone)).toInstant().toEpochMilli()`.
- `afterFire`: `null` when `!rule.repeats` or `state.tries >= rule.maxTries`; else `next = state.lastFiredAt + rule.repeatMin * MIN`; `null` when `next > state.dueAt + HARD_CAP`; else quiet-adjusted when `!rule.urgent`. A deferred time is returned unchanged in the try count — the caller only increments `tries` when it actually shows a notification.
- `start`: `phase = PHASE_CHECKIN`, `ack = ACK_STARTED`, `tries = 1`, `nextAt = now + windowMin * MIN`.
- `expire`/`acknowledge`: `nextAt = null`, `ack = ACK_EXHAUSTED` / `ACK_ACKED`.
- `Rule.repeats` for the check-in phase is deliberately overridden by the caller: the check-in is one `gentle`-loudness attempt regardless of the task's intensity.

### 5.3 Planner (`triggers/ReminderPlan.kt`)

```kotlin
fun plan(open: List<Due>, armed: Map<Long, Long>, said: Set<String>, now: Long,
         force: Boolean = false, handled: Set<Long> = emptySet()): Plan
```

`arm` excludes `handled`; `cancel = armed.keys - future - handled`; `missed` excludes `handled`. The default `handled = emptySet()` keeps all four existing tests untouched.

### 5.4 Reminders API (`triggers/Reminders.kt`)

```kotlin
object Reminders {
    const val CHANNEL = "reminders"        // legacy, never written again
    const val CHANNEL_STATUS = "reminders_status"   // IMPORTANCE_LOW, no sound

    suspend fun syncAll(context: Context, force: Boolean = false)
    suspend fun fire(context: Context, id: Long, at: Long)
    suspend fun ack(context: Context, id: Long)       // Saw it
    suspend fun start(context: Context, id: Long)     // Doing it now
    suspend fun finish(context: Context, id: Long)    // Done
    suspend fun later(context: Context, id: Long)     // Snooze 1 h
    fun ruleOf(task: TaskRow): ReminderEscalation.Rule
    fun channelId(context: Context, rule: ReminderEscalation.Rule): String   // creates it if absent
    fun buildNotification(context: Context, id: Long, title: String, body: String,
                          rule: ReminderEscalation.Rule, attempt: Int, maxTries: Int): Notification
    fun show(context: Context, id: Long, title: String, body: String,
             rule: ReminderEscalation.Rule, attempt: Int, maxTries: Int)     // build + notify
    fun reconcileDnd(context: Context)   // restores a filter left lifted by a killed process
}
```

Receiver actions (in `ReminderActionReceiver`'s companion), with request codes so the existing `nid * 4 + code` stride still holds:

| Action | Constant | Code | Effect |
|---|---|---|---|
| Doing it now | `com.past9.phoneaos.reminder.START` | 3 | status `doing`; `phase = checkin`; `nextAt = now + 25 min`; tries reset to 1 |
| Saw it | `com.past9.phoneaos.reminder.ACK` | 2 | `ack = "acked"`; `nextAt = null`; notification cancelled; task untouched |
| Done | `com.past9.phoneaos.reminder.DONE` | 0 | status `done`; row deleted; alarm and notification cancelled (unchanged name) |
| Snooze 1 h | `com.past9.phoneaos.reminder.LATER` | 1 | `dueAt = now + 1 h`; row deleted; `syncAll` (unchanged behavior) |

### 5.5 Tools (`tools/TaskTools.kt`, `tools/ReminderTools.kt`)

`task_add` and `task_update` gain: `reminder` (enum `none|gentle|normal|insistent`), `urgent` (bool), `sound` (enum `default|soft|alarm`), `repeat_min` (int 1..60), `max_tries` (int 1..10). `task_update` accepts `reminder: "none"` to silence a task without clearing `dueAt`.

New `reminder_set` (name `reminder_set`, English description):

```
required: task_id (int)
optional: reminder (none|gentle|normal|insistent), urgent (bool), sound (default|soft|alarm),
          repeat_min (int 1..60), max_tries (int 1..10), snooze_min (int 1..1440), stop (bool)
returns:  "Reminder for task #12: insistent, every 2 min, up to 5 tries, next at 21:04"
```

`stop = true` → `ack = "exhausted"`, `nextAt = null`, alarm cancelled, task untouched. `snooze_min` → `nextAt = now + n * 60_000` on the existing row (creating the row if absent).

### 5.6 Do Not Disturb rule (`triggers/ReminderDnd.kt`, new, pure)

```kotlin
object ReminderDnd {
    const val RING_MS = 45_000L
    const val RING_CAP_MS = 120_000L
    const val LIFT_KEY = "dnd_lift"          // SettingsStore extra: "on" | "off", default "on"
    const val PREV_FILTER = "dnd_prev"       // prefs "reminders": filter found before the lift, -1 = none

    fun audible(filter: Int): Boolean        // false only for INTERRUPTION_FILTER_NONE
    fun needsLift(filter: Int): Boolean      // filter == INTERRUPTION_FILTER_NONE
    fun shouldLift(rule: ReminderEscalation.Rule, access: Boolean, filter: Int, liftEnabled: Boolean): Boolean
    fun shouldRing(rule: ReminderEscalation.Rule): Boolean
    fun ringMs(rule: ReminderEscalation.Rule): Long
}
```

Semantics (the tests assert these):

- `audible`: `INTERRUPTION_FILTER_NONE` → false; `ALL`, `PRIORITY`, `ALARMS` and any value the platform adds later → true. An unknown filter is treated as audible so a future OEM mode never silences the ring by accident.
- `needsLift`: true only for `INTERRUPTION_FILTER_NONE`. `ALARMS` and `PRIORITY` already let `CATEGORY_ALARM` + `USAGE_ALARM` through, so they need no policy access (this is what `wakeup/WakeUpService.kt` relies on today).
- `shouldLift` = `rule.intensity == INSISTENT && rule.urgent && access && liftEnabled && needsLift(filter)`.
- `shouldRing` = `rule.intensity == INSISTENT` (regardless of DND: the ring is also what makes an insistent reminder audible in `PRIORITY`/`ALARMS` and what a later answer stops).
- `ringMs` = `RING_MS` for `insistent`, `0` otherwise, never above `RING_CAP_MS`.
- The filter is read with `nm.currentInterruptionFilter` and written with `nm.setInterruptionFilter(INTERRUPTION_FILTER_PRIORITY)` — never `ALL`, never a policy edit. From `targetSdk 35` that call stops changing the global filter (it activates an `AutomaticZenRule` instead), which is one reason `targetSdk = 28` must not be raised casually.

### 5.7 Ring service (`triggers/ReminderRingService.kt`, new)

```kotlin
class ReminderRingService : Service() {
    companion object {
        const val EXTRA_TASK = "taskId"
        fun ring(context: Context, taskId: Long, attempt: Int, maxTries: Int)
        fun stop(context: Context)
    }
}
```

- Foreground entry through `system/ForegroundGuard.enter(this, (200_000 + taskId).toInt(), FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) { Reminders.buildNotification(...) }`, so the service **reuses the reminder's notification id** that `fire` has already posted through `show(...)`: the shade replaces the entry instead of showing two, and `buildNotification` is called here only because `startForeground` needs a notification of its own — never as the first time the reminder appears.
- Player mirrors `wakeup/WakeUpService.kt:137-149`: `MediaPlayer` with `USAGE_ALARM` + `CONTENT_TYPE_SONIFICATION`, ringtone from `RingtoneManager.getActualDefaultRingtoneUri(TYPE_ALARM) ?: getDefaultUri(TYPE_ALARM) ?: getDefaultUri(TYPE_RINGTONE)`, `isLooping = true`, `AudioAttributes` on the alarm stream. Volume raised and restored exactly like `WakeUpService.raiseVolume/restoreVolume` (`:153-165`).
- Lift/restore: read the filter, persist it in `PREV_FILTER`, `setInterruptionFilter(PRIORITY)`, and on every exit path (ring end, `stop()`, `onDestroy`, answer) restore the saved value **only if the current filter is still `PRIORITY`** — if the user changed it meanwhile, their choice wins.
- Stops on: `ringMs` elapsed (a `Handler` delayed stop, capped at `RING_CAP_MS`), any of the four answers (the receiver calls `stop()` first), notification dismissal (`setDeleteIntent`), the task closing, or process death (`ForegroundGuard` + `ReminderActionReceiver` give up the notification anyway).
- `Reminders.reconcileDnd(context)` at the top of `syncAll`: if `PREV_FILTER` is set but `ForegroundGuard.isUp(ReminderRingService::class.java)` is false, restore it and clear the key.
- A bounded wake lock for the ring only (≤ 2 min), released in `onDestroy`.
- Read-back: `Reminders.bypassReport(context)` returns `nm.getNotificationChannel(id)?.canBypassDnd() == true && nm.isNotificationPolicyAccessGranted` for the `_dnd` channel in use (`null` when it does not exist yet). The channel flag survives losing the permission, so the flag alone is only half the answer: without access the system ignores it. The service and the diagnostic never assume the platform honored `setBypassDnd(true)`.
- Self-test record: on start the service writes prefs `reminders` key `dnd_test` with `scheduled`, `fired`, `filter`, `bypass`, so `Reliability` can show "scheduled 14:31:52, fired 14:32:07, filter NONE → NONE, bypass yes" instead of a hopeful checkmark.
- Manifest: `<service android:name=".triggers.ReminderRingService" android:exported="false" android:foregroundServiceType="mediaPlayback" />` — same shape as `wakeup/WakeUpService` (`AndroidManifest.xml:593`). No new permission.

## 6. Data Flow

1. **Task created/edited** (`task_add`, `task_update`, `TaskSheet`, `ReminderSetTool`) → `TaskRow` written → `App.kt` debounce → `Reminders.syncAll`.
2. **`syncAll`**: `reconcileDnd` restores a filter left lifted by a killed process; load open user tasks with `dueAt != null && reminder != "none"` → `open`; load `reminder_state` rows; `active = rows where active(state) && task still open`; `p = ReminderPlan.plan(open, armed, said, now, force, handled = active.map { it.taskId }.toSet())`; apply `p.cancel` then `p.arm` (`clock = true`); delete rows for tasks no longer open **or whose `task.dueAt != row.dueAt`** (a moved deadline is a new occurrence: drop the row, let the planner arm the new time); for each active row arm `max(nextAt, now + 2_000)` into `armed`; for rows whose `nextAt` is older than `MISSED_WINDOW`, post one status notification and mark `exhausted`; re-add each missed `p.missed` notice; prune `said`; `dao.reminders().prune(now - 30 days)`; commit prefs.
3. **Alarm fires** (`AlarmReceiver` → `Reminders.fire(id, at)`):
   - task missing, `status == "done"`, or `reminder == "none"` → cancel alarm, delete row if any, cancel notification, return.
   - `row == null`: proceed only when `task.dueAt == at` and `ReminderPlan.key(id, at) !in said`; create `row(phase = escalation, tries = 0)`.
   - `row.nextAt != at` → stale alarm, return (a newer attempt is already armed).
   - `!active(row)` (acked/exhausted) → cancel notification and return.
   - quiet and not urgent and not the check-in phase → arm the same `at` at `quiet.nextLoud(now)`, leave `tries` alone, return.
   - otherwise: `tries + 1`, `lastFiredAt = now`, `said += key`, `next = afterFire(...)`, `show(...)` — the attempt is always made visible, whatever else fails; when `ReminderDnd.shouldRing(rule)` → `ReminderRingService.ring(context, id, attempt, maxTries)`, whose `startForeground` replaces that same notification instead of adding a second one, so a refused foreground start costs the sound and never the notification; put row; `next == null` → post one status notice and `expire` the row; else arm `next`.
4. **User answers** → `ReminderActionReceiver` → `ReminderRingService.stop(context)` first (ring ends, volume and filter restored) → `Reminders.ack/start/finish/later` (mutex) → DB write → cancel the notification → `syncAll` for `later`, and for `ack`/`start`/`finish` when the row changed `nextAt`.
5. **Reboot / update / clock change** → `BootReceiver` → `Rearm.all` → `syncAll(force = true)` restores one alarm per active row (or fires immediately if `nextAt` already passed, within the missed window).

State machine (`ack` × `phase`):

```
pending ──fire──► pending (tries+1, nextAt)  ──maxTries/cap──► exhausted
pending ──ACK───► acked      (nextAt=null, task todo)
pending ──START─► started, phase=checkin, nextAt=now+25m
started ──fire──► started (check-in shown, nextAt=null)   // gentlest, one attempt
started ──DONE──► (row deleted, task done)
any     ──LATER─► (row deleted, dueAt=now+1h) ──► pending at the new dueAt
any     ──task done/deleted──► (row deleted)
```

## 7. Integrations and Dependencies

| Dependency | Version/source | Use | Failure mode → behavior |
|---|---|---|---|
| `androidx.core` `NotificationCompat` | already in the build (Compose/core deps) | channels, actions, big text | none |
| `AlarmManager` via `ExactAlarms` | `system/Alarms.kt` | one attempt per alarm | exact denied → `setAndAllowWhileIdle`; attempt may be late, never dropped |
| `QuietHours` | `triggers/Proactive.kt` (pure) | deferral | unparsable pref → `QuietHours()` default 23:00-07:00 |
| Room + KSP | 2.7.0 | `reminder_state` | destructive migration (pre-release) |
| `WakePermissions` | `wakeup/WakePermissions.kt` | full-screen check | API < 34 → allowed; 34+ → `canUseFullScreenIntent()` |
| `NotificationManager.currentInterruptionFilter` / `setInterruptionFilter` | platform, `ACCESS_NOTIFICATION_POLICY` already declared | DND lift around a ring | access revoked or absent → no lift, ring continues wherever the filter allows; the call throws → `runCatching`, ring unaffected; user changed the filter meanwhile → left alone |
| `MediaPlayer` + `RingtoneManager` | platform, same shape as `wakeup/WakeUpService.kt:137-149` | looping alarm sound | ringtone resolution is exactly `getActualDefaultRingtoneUri(TYPE_ALARM) ?: getDefaultUri(TYPE_ALARM) ?: getDefaultUri(TYPE_RINGTONE)`; if the player still cannot start, `runCatching` logs it and the attempt stays visible as the notification plus vibration — never a silent ring holding the phone awake |
| `ForegroundGuard` | `system/ForegroundGuard.kt` | `mediaPlayback` foreground entry | `startForeground` fails → the service stops itself; the notification is already posted by then, so the attempt still counts |
| `Rearm.all` | `system/Alarms.kt` | restore after reboot | each step wrapped in `runCatching` today; keep it |

No new Gradle dependency and no new permission. One new manifest entry: `<service android:name=".triggers.ReminderRingService" android:exported="false" android:foregroundServiceType="mediaPlayback" />`, mirroring `wakeup/WakeUpService` (`AndroidManifest.xml:593`).

## 8. Business Rules

1. Only user tasks (`owner == "user"`) with a `dueAt` and `reminder != "none"` produce reminders — unchanged from `syncAll` today.
2. `gentle` never repeats and never vibrates; a single notification at `dueAt`.
3. `normal` repeats every 5 minutes, at most 3 shows total.
4. `insistent` repeats every 2 minutes, at most 5 shows total, full screen when permitted.
5. No attempt is scheduled later than `dueAt + 6 h`; reaching either bound marks the row `exhausted` and posts one status notice.
6. A deferred attempt (quiet hours) does not spend a try and does not change `tries`.
7. `Saw it` leaves `status` byte-identical to what it was.
8. `Doing it now` sets `doing` and schedules exactly one check-in 25 minutes later; the check-in is posted at `gentle` loudness even for an `insistent` task, and after it the row becomes `exhausted`.
9. `Done` always clears the row, even when the row is missing or already `acked` (idempotent).
10. `Snooze 1 h` replaces `dueAt`; the new due time is a new occurrence with a fresh budget. A `dueAt` edited by any other path (chat, `task_update`, `TaskSheet`) resets the row on the next `syncAll` through the `task.dueAt != row.dueAt` check.
11. Changing the intensity or sound mid-escalation takes effect on the next attempt, because the rule is rebuilt from the task row at every fire.
12. A task marked done by any other path (chat, UI checkbox, `task_update`) removes its row on the next `syncAll` and cancels the notification.
13. Two deliveries of the same action intent produce the same DB state (idempotent reads, not increments).
14. `urgent` only matters together with `insistent`; setting it on `gentle`/`normal` changes nothing observable.
15. A reminder never outlives its task: `task_delete` leaves at most one stale row, removed by the next `syncAll`.
16. Only `insistent` rings. `gentle` and `normal` post the system notification sound once per attempt and never start `ReminderRingService`.
17. Only `insistent` **and** `urgent` may lift the interruption filter, only from `NONE` to `PRIORITY`, only for the ring (≤ 2 min), and it is restored on every exit path; with `dnd_lift = off` nothing is lifted at all.
18. `gentle` and `normal` never read or change the interruption filter.
19. Without notification-policy access there is no `_dnd` channel and no lift: the reminder sounds wherever the system already allows it, and `Reliability` shows the missing access. Nothing throws.
20. The ring ends on the ring length, any of the four answers, notification dismissal, the task closing, or process death — and in every case the alarm volume and the interruption filter return to what they were.
21. The ring never edits the DND policy (categories, allowed contacts, schedules) and never sets `INTERRUPTION_FILTER_ALL`.

## 9. Error Handling

| Failure | Where | Behavior |
|---|---|---|
| Task row deleted between alarm and fire | `Reminders.fire` | cancel alarm, delete row, cancel notification, return |
| `reminder_state` row present but task `done` | `fire`, `syncAll` | delete row, cancel notification |
| Notification post throws (permission revoked) | `show` | `runCatching` as today; attempt already counted, next attempt still armed — a revoked permission must not stop the schedule |
| `ExactAlarms.set` throws | `ExactAlarms.set` | existing `runCatching` fallback chain; if even `setAndAllowWhileIdle` fails, `Crashes.record` and the row keeps `nextAt` so the next `syncAll` retries |
| Receiver body throws | `ReminderActionReceiver` | `Crashes.record(context, "reminder action $action", t)` in the existing `catch`-free `try/finally` shape; `pending.finish()` always runs |
| Channel creation fails | `channelId` | fall back to `reminders_normal_default`, then to the legacy `reminders` id, logging once |
| Clock jumps backwards | `syncAll` | past `nextAt` within `MISSED_WINDOW` fires immediately; beyond it, `exhausted` + one notice |
| Two `syncAll` calls at once | `Reminders.lock` | mutex already serialises them; state reads happen inside the lock |
| `state.nextAt` is null but `ack == pending` | `syncAll`, `fire` | treat as a stale row: `expire` it, do not resurrect |
| `setInterruptionFilter` throws (access revoked mid-ring) | `ReminderRingService` | `runCatching`; the ring keeps playing wherever the filter allows, and `PREV_FILTER` is left unset so nothing needs restoring |
| Process killed while ringing | `ReminderRingService.onDestroy` may not run | the next `syncAll` calls `reconcileDnd`, which restores `PREV_FILTER` when `ForegroundGuard.isUp(ReminderRingService::class.java)` is false |
| `startForeground` fails for the ring | `ForegroundGuard.enter` | existing chain: typed `startForeground` → untyped → plain notification → `stopSelf()`; since `fire` has already posted the reminder through `show`, the refusal costs the ring sound only — the attempt stays visible and counted |
| No alarm ringtone on the device | `ReminderRingService` | resolution `getActualDefaultRingtoneUri(TYPE_ALARM)` → `getDefaultUri(TYPE_ALARM)` → `getDefaultUri(TYPE_RINGTONE)`, exactly as `WakeUpService.kt:137-149`; if the player still cannot start, `runCatching` logs it and the attempt stays visible as notification + vibration, never a silent ring that holds the phone awake |
| DND switch flipped while a ring is playing | `ReminderRingService` | the current ring finishes bounded; the next attempt reads the switch again |

## 10. Security

- **Exposure:** the notification is the only new surface that shows task titles. `VISIBILITY_PRIVATE` + `setCategory` + no `setPublicVersion` → the lock screen shows the app name and icon only.
- **Full-screen intent** is the riskiest surface (it draws over the lock screen). It is gated on `insistent` **and** `canUseFullScreenIntent()`; the intent is `MainActivity` with `FLAG_ACTIVITY_NEW_TASK`, so it shows the app, never a custom full-screen view with unvalidated data.
- **PendingIntents** are `FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT` with an explicit component (`ReminderActionReceiver`), never exported; the receiver stays `android:exported="false"` in the manifest.
- **Input validation:** tool params are clamped by `ReminderEscalation.rule` (`repeat_min` 1..60, `max_tries` 1..10, `snooze_min` 1..1440); unknown enum values are rejected by the tool schema and fall back to `normal` in `rule()`.
- **No new data leaves the device.** Reminder text, state and attempts stay in Room; the model only sees tool parameters it wrote itself.
- **Do Not Disturb is the user's setting, not the app's.** The app never edits the DND policy (allowed contacts, categories, schedules), never sets `INTERRUPTION_FILTER_ALL`, and lifts the filter to `PRIORITY` only while an `insistent` + `urgent` reminder rings — restored on every exit path. With `dnd_lift = off` nothing is lifted.
- **Notification-policy access is broad** (it would let the app silence or allow anything). The app uses exactly two methods — `currentInterruptionFilter` and `setInterruptionFilter(PRIORITY)` — and `Reliability` explains on screen why it asks. Revoking it degrades to "sound where the system allows", never to a crash.
- **`targetSdk` coupling:** from `targetSdk 35` `setInterruptionFilter` no longer changes the global filter (it activates or deactivates an `AutomaticZenRule`), so raising `targetSdk` breaks **both** the lift and its restore — the phone would be left in the temporary filter — and requires either dropping the "Total silence" path or building the rule-based one first. This is recorded next to the existing `targetSdk = 28` trap.
- **No permission change.** `POST_NOTIFICATIONS`, `USE_FULL_SCREEN_INTENT`, `VIBRATE`, `ACCESS_NOTIFICATION_POLICY`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `USE_EXACT_ALARM`/`SCHEDULE_EXACT_ALARM` are already declared (`AndroidManifest.xml`). The only manifest addition is the `<service>` entry, not exported.

## 11. Performance

- `syncAll` runs on any task edit (debounced 1500 ms). It reads one list of open tasks and one list of state rows (`SELECT *` on a table bounded by open reminders), plus one `prune`. No query inside a loop.
- `states()` is a Flow for the UI; `TaskSheet` reads at most one row per open sheet via `TasksScreen(states = …)`, never a per-item query.
- Notification building allocates one `NotificationCompat.Builder` per show; channel creation is guarded by `getNotificationChannel(id) == null`.
- `ReminderPlan` stays O(open tasks); `handled` is a `Set<Long>` built once.
- No polling and no always-on foreground service: the ring service lives at most 45 s (2 min hard cap) per `insistent` attempt, holds a wake lock only while ringing, and the alarm remains the only wake path (`AlarmReceiver` already wraps work in `phone.workStarted()`). `currentInterruptionFilter` is a single binder call read once per attempt.

## 12. Observability

- `Crashes.record(context, "reminder action $action", t)` in the receiver (existing pattern in `AlarmReceiver`).
- The state row itself is the record: `tries`, `lastFiredAt`, `nextAt`, `ack` are queryable and shown in `TaskSheet` ("Attempt 2 of 5 · next 21:14").
- One user-visible status notification per finished escalation (`reminders_status`, `IMPORTANCE_LOW`, text `svc_reminder_gave_up` with the try count) — the operator-visible trail on a phone with no logs.
- The ring service logs one line on start (task id, filter found, ring length) and one on restore (volume and filter value), tag `Reminders`. `dnd_prev` in the `reminders` prefs is the persisted marker of a lift that has not been restored yet, which makes a stuck lift diagnosable without logs.
- No metrics backend exists in this project; nothing to add.

## 13. Migrations

- `AppDb` 3 → 4: one new entity, five new columns on `tasks`. `fallbackToDestructiveMigration(true)` stays, with its pre-release comment — this wipes and rebuilds the DB on upgrade, which is accepted today (`data/Db.kt`).
- Commit the generated schema `app/schemas/com.past9.phoneaos.data.AppDb/4.json` in the same change (KSP writes it during the build because `exportSchema = true`).
- Channels are created lazily on first use; nothing is created at app start. The legacy `reminders` channel is not touched.
- No data backfill: existing tasks read the `TaskRow` defaults, which reproduce today's behavior (`reminder = "normal"`, `urgent = false` → `reminders_normal_default`).
- Rollback: revert the commit; the destructive migration rebuilds the schema on the next install. Reminder history is lost by design (pre-release).

## 14. Implementation Steps

### Step 1 — Pure escalation engine and its tests

- [ ] **What:** Add `ReminderEscalation` (rule resolution, channel id, attempt arithmetic, state transitions) and the test file that fixes its behavior.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/triggers/ReminderEscalation.kt` (create); `app/src/test/java/com/past9/phoneaos/ReminderEscalationTest.kt` (create).
- [ ] **How:** Write the test first with a fixed clock (`now = 1_600_000_000_000L`, `MIN = 60_000L`, `zone = ZoneId.of("UTC")`, `quiet = QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0))`) and the assertion table of §5.2; then the engine exactly as signed there. Reuse `QuietHours` from `triggers/Proactive.kt`; do not add a second quiet-hours type. `Rule.repeats` returns false for `gentle`, so `afterFire` returns null for it.
- [ ] **Why:** All the failure modes in Review Focus live in this arithmetic; keeping it Android-free makes them millisecond tests.
- [ ] **Dependencies/Impacts:** None (new files). Consumes `QuietHours`, `ReminderStateRow`. Produces `Rule`, `rule`, `channelId`, `firstAt`, `afterFire`, `acknowledge`, `start`, `expire`, `active`.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ReminderEscalationTest"` → 11 tests pass.

### Step 2 — Schema: task columns and `reminder_state`

- [ ] **What:** Add the five `TaskRow` columns, `ReminderStateRow`, `ReminderStateDao`, bump `AppDb` to 4 and expose `reminders()`.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/data/Db.kt` (modify); `app/schemas/com.past9.phoneaos.data.AppDb/4.json` (generated, commit).
- [ ] **How:** Append the columns at the end of the `TaskRow` constructor with defaults (never reorder — Room maps by name, but defaults keep the constructor call sites compiling). Add the entity and DAO exactly as in §5.1, `version = 4`, `entities = […, ReminderStateRow::class]`, `abstract fun reminders(): ReminderStateDao`. Keep `fallbackToDestructiveMigration(true)`.
- [ ] **Why:** The state must outlive the process and be readable by the UI in one Flow.
- [ ] **Dependencies/Impacts:** Step 1's `ReminderStateRow` type. Every `TaskRow(...)` call site keeps compiling because all new columns are defaulted (`MainActivity.kt:651` is the one literal construction).
- [ ] **Validation:** `./gradlew assembleDebug` compiles; `4.json` exists and contains `reminder_state` with the six columns; `./gradlew testDebugUnitTest` still green.

### Step 3 — Planner understands handled tasks

- [ ] **What:** Add `handled: Set<Long> = emptySet()` to `ReminderPlan.plan` and the test that pins it.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/triggers/ReminderPlan.kt` (modify); `app/src/test/java/com/past9/phoneaos/ReminderPlanTest.kt` (modify).
- [ ] **How:** `arm = future.filter { (id, at) -> id !in handled && (force || armed[id] != at) }`; `cancel = armed.keys.filter { it !in future && it !in handled }.toSet()`; `missed = … && it.id !in handled`. Add `handledTasksAreNotArmedOrCancelled` asserting `arm` empty, `cancel` empty and `missed` empty for a handled id, while an unhandled past-due task is still missed.
- [ ] **Why:** Otherwise `syncAll` re-arms the due alarm of a task already under escalation, and the six-hour loop fights the first alarm.
- [ ] **Dependencies/Impacts:** Step 1 (nothing at compile time); Step 4 consumes the new parameter.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ReminderPlanTest"` → 5 tests pass.

### Step 4 — Channels, notification and `Reminders` rewrite

- [ ] **What:** Replace the single-channel `show()` with per-intensity/per-sound channels, the four actions, full screen for `insistent`, `VISIBILITY_PRIVATE`, and `syncAll`/`fire` driven by state rows.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/triggers/Reminders.kt` (modify).
- [ ] **How:**
  - `ruleOf(task)` = `ReminderEscalation.rule(task.reminder, task.reminderSound, task.reminderRepeatMin, task.reminderMaxTries, task.urgent)`.
  - `channelId(context, rule)`: id = `ReminderEscalation.channelId(rule.intensity, rule.sound)` (Step 5 adds the `_dnd` decision and the read-back); if `NotificationManager.getNotificationChannel(id) == null`, create with `IMPORTANCE_DEFAULT` for `gentle` else `IMPORTANCE_HIGH`, `setSound(uri, AudioAttributes USAGE_NOTIFICATION for soft/default, USAGE_ALARM for alarm)`, `enableVibration(intensity != GENTLE)`, `vibrationPattern = longArrayOf(0, 200)` for `normal` / `longArrayOf(0, 700, 400, 700)` for `insistent`, `lockscreenVisibility = VISIBILITY_PRIVATE`, name = `getString(R.string.svc_reminder_channel_name, intensityLabel, soundLabel)`.
  - `buildNotification(context, id, title, body, rule, attempt, maxTries): Notification`: builder as today plus `setSubText(getString(R.string.svc_reminder_try, attempt, maxTries))`, `setCategory(if (insistent) CATEGORY_ALARM else CATEGORY_REMINDER)`, `setVisibility(VISIBILITY_PRIVATE)`, `setOnlyAlertOnce(false)`, four actions in the §5.4 order, `setDeleteIntent(ReminderActionReceiver) ` carrying `STOP = "com.past9.phoneaos.reminder.STOP"` with request code `900_000 + id` (its own space, so the `nid * 4 + code` stride of the four actions is untouched), and `setFullScreenIntent(contentIntent, true)` only when `intensity == INSISTENT && (Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent())`.
  - `show(...)` = `buildNotification(...)` + `NotificationManagerCompat.notify(200_000 + id, n)`; the ring service in Step 6 posts the very same notification object, so a reminder never shows twice.
  - `syncAll`: exactly the §6 step 2 algorithm, inside the existing `lock.withLock`.
  - `fire`: exactly §6 step 3, inside the lock.
  - `ack/start/finish/later`: DB write + `NotificationManagerCompat.cancel(200_000 + id)` + `syncAll` where the row's `nextAt` changed.
  - Check-in phase posts with `rule.copy(intensity = GENTLE, repeatMin = 0, maxTries = 1)` so it is quiet by construction.
  - `notice(...)`: `reminders_status` channel created with `IMPORTANCE_LOW`, no sound, no vibration; one notification id `300_000 + taskId`.
- [ ] **Why:** Everything Android-specific must be in one file that the receiver and the tools call, and every branch here mirrors a rule in §8.
- [ ] **Dependencies/Impacts:** Steps 1–3. `AlarmReceiver` keeps calling `Reminders.fire` unchanged — good, it is the only transport change and there is none.
- [ ] **Validation:** `./gradlew assembleDebug`; `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.AlarmsTest"` still green; manual smoke on a device: create a task due in 2 minutes with `insistent`, confirm the channel id in Settings shows "Reminders — insistent (alarm)".

### Step 5 — Do Not Disturb rule and the `_dnd` channel

- [ ] **What:** Add the pure DND rule, let `channelId` carry a `_dnd` suffix, and verify the bypass the platform actually granted.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/triggers/ReminderDnd.kt` (create); `app/src/test/java/com/past9/phoneaos/ReminderDndTest.kt` (create); `triggers/ReminderEscalation.kt` and `ReminderEscalationTest.kt` (modify); `triggers/Reminders.kt` (modify `channelId`).
- [ ] **How:** The rule exactly as signed in §5.6, taking the interruption filter as an `Int` parameter so the tests stay Android-free. `ReminderEscalation.channelId(intensity, sound, dnd = false)` appends `_dnd` only when `dnd && intensity == INSISTENT`; add `dndChannelIdIsSuffixed` (asserts `reminders_insistent_alarm_dnd`, and that `dnd = true` on `gentle` still yields `reminders_gentle_soft`) → 12 tests in that file. In `Reminders.channelId(context, rule)`: `val dnd = rule.intensity == INSISTENT && nm.isNotificationPolicyAccessGranted`, create with `setBypassDnd(dnd)`, then read back `getNotificationChannel(id)?.canBypassDnd()` **and** `isNotificationPolicyAccessGranted`, exposing the pair as `Reminders.bypassReport(context): Boolean?` (`null` when no `_dnd` channel exists yet) so `Reliability` can say "requested, not granted" instead of assuming it worked.
- [ ] **Why:** `setBypassDnd(true)` is a request, not a guarantee — the platform and the OEM can drop it, and only the read-back tells the truth (`NotificationChannel#canBypassDnd()`).
- [ ] **Dependencies/Impacts:** Step 1. Step 4's `channelId(context, rule)` gains the DND decision inside it; `syncAll`/`fire` need no change.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ReminderDndTest" --tests "com.past9.phoneaos.ReminderEscalationTest"` → 7 and 12 tests pass.

### Step 6 — Ring service: alarm stream, DND lift, bounded stop

- [ ] **What:** Add the short `mediaPlayback` service that rings an `insistent` reminder on the alarm stream, lifts `INTERRUPTION_FILTER_NONE` to `PRIORITY` when allowed, and restores both.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/triggers/ReminderRingService.kt` (create); `app/src/main/AndroidManifest.xml` (add the `<service>` right after `wakeup.WakeUpService` at line 593); `triggers/Reminders.kt` (modify: `buildNotification`, `reconcileDnd`, the `ring` call in `fire`); `app/src/test/java/com/past9/phoneaos/ReminderRingTest.kt` (create).
- [ ] **How:** As signed in §5.7. The player is copied from `wakeup/WakeUpService.kt:137-165` on purpose (≈40 lines, `startPlayer`/`raiseVolume`/`restoreVolume`), with a comment naming its twin: `WakeUpService` is the wake path (overlay, `WakeHub.ringing`, answers relayed to the watch and the paired computer), and routing reminders through it would make a reminder look like a wake to every device — rejected in §3 row 27, so the wake path is left untouched. Write the test record on start into prefs `reminders` key `dnd_test` (`scheduled`, `fired`, `filter`, `bypass`) so the test button of Step 14 can report what really happened. `ReminderRingTest` cases: `channelGetsBypassDndOnlyWhenAccessIsGranted` (assert the **not granted** branch only — Robolectric's default state — whatever its shadow exposes, asserting `canBypassDnd() == false` and no crash), `ringServiceStopsAtTheEndOfTheRing` (drive the handler with `shadowOf(Looper.getMainLooper()).idleFor(46, SECONDS)`), `ringServiceRestoresVolumeAndFilterOnStop` (set a `PREV_FILTER`, call `stop`, assert the filter and `STREAM_ALARM` volume are back).
- [ ] **Why:** Total silence mutes every stream by design, so no channel flag can win there; only the filter lift plus the alarm stream makes an urgent reminder audible, and both must be undone.
- [ ] **Dependencies/Impacts:** Steps 2, 4, 5. One manifest `<service>`, no permission. `fire` grows one branch; the attempt's notification is posted by `fire` and only rebuilt by the service so `startForeground` has one to show.
- [ ] **Validation:** `./gradlew assembleDebug`; `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ReminderRingTest"` → 3 pass; then run the manual device script of §16 rows 1-3 on the S24 Ultra and record the result in `docs/reminders.md`.

### Step 7 — Receiver actions

- [ ] **What:** Add `ACK` and `START`, route all four actions to `Reminders`, keep the idempotency of double delivery.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/triggers/Reminders.kt` (the `ReminderActionReceiver` class lives in this file, modify).
- [ ] **How:** companion adds `const val ACK = "com.past9.phoneaos.reminder.ACK"`, `const val START = "com.past9.phoneaos.reminder.START"`; `onReceive` resolves `id`/`nid`, cancels the notification, calls `ReminderRingService.stop(context)` first so the ring ends and the volume and filter are restored before any DB write, then in `CoroutineScope(Dispatchers.IO)` with `goAsync()`: `when (intent.action) { DONE -> Reminders.finish; ACK -> Reminders.ack; START -> Reminders.start; LATER -> Reminders.later }` inside `try { … } finally { pending.finish() }`. No status write in the receiver itself — the status change belongs to the `Reminders` function so it is one place. A fifth delivery path, `STOP` (the notification's delete intent, request code `900_000 + id`), only calls `ReminderRingService.stop(context)`: swiping the notification ends the ring and changes no task.
- [ ] **Why:** Today `DONE` and `LATER` each edit the task inline; three answers must not become three copies of the same DB logic, and an answer is also the moment the ring has to stop.
- [ ] **Dependencies/Impacts:** Steps 4, 6. No manifest change (`ReminderActionReceiver` is already registered, `exported="false"`).
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ReminderFlowTest"` (Step 12) green.

### Step 8 — Strings in the base locale

- [ ] **What:** Add every new user-visible string to `values/strings_app.xml`.
- [ ] **Where:** `app/src/main/res/values/strings_app.xml` (modify, keep the `svc_reminder_*` group together).
- [ ] **How:** `svc_reminder_channel_name` ("%1$s · %2$s"), `svc_reminder_channel_dnd` ("%1$s · %2$s · Do Not Disturb"), `svc_reminder_intensity_gentle` ("gentle"), `_normal` ("normal"), `_insistent` ("insistent"), `svc_reminder_sound_default` ("default sound"), `_soft` ("soft sound"), `_alarm` ("alarm sound"), `svc_reminder_try` ("Attempt %1$d of %2$d"), `svc_reminder_saw` ("Saw it"), `svc_reminder_doing` ("Doing it now"), `svc_reminder_gave_up` ("Reminder stopped after %1$d tries"), `svc_reminder_next` ("Next at %1$s"), `svc_reminder_ring_stop` ("Stop"), `tasks_reminder` ("Reminder"), `tasks_reminder_none` ("No reminder"), `tasks_reminder_stop` ("Stop reminding"), `tasks_urgent` ("Urgent"), `rel_fullscreen` ("Full-screen reminders"), `rel_dnd` ("Do Not Disturb access"), `rel_dnd_lift_on` ("Also ring in Total silence"), `rel_dnd_lift_off` ("Only where the system allows"), `rel_test_reminder` ("Test a reminder now"), `rel_test_task` ("Test reminder"), `svc_reminder_test_result` ("%1$s"). Reuse `rt_done` and `svc_reminder_later` for the other two actions.
- [ ] **Why:** The gate compares key sets across every locale, so base strings come first and translations follow as one mechanical pass.
- [ ] **Dependencies/Impacts:** Step 4 references these ids at compile time — do Step 8 before Step 4's build or in the same commit.
- [ ] **Validation:** `./gradlew assembleDebug` resolves every `R.string` used by `Reminders.kt`, `ReminderRingService.kt` and `Reliability.kt`.

### Step 9 — Translate every locale and pass the gate

- [ ] **What:** Add the same keys to all `values-<locale>/strings_app.xml` with real translations.
- [ ] **Where:** `app/src/main/res/values-*/strings_app.xml` (modify; enumerate with `ls app/src/main/res | grep '^values-'`).
- [ ] **How:** Preserve `%1$s`, `%2$d`, `%1$d` indexes and types, HTML tags and escaped apostrophes. If a translation must stay identical to English (a brand token), add `"<locale> <key>"` to `scripts/translation-allowlist.txt` instead of leaving English in place. Never translate the word "gentle/normal/insistent" into something that changes the channel name ambiguity — the channel name is `<intensity> · <sound>` and both parts are localized labels.
- [ ] **Why:** `scripts/check-translations.py` fails on a missing key, a broken placeholder or leftover English; a partial locale set fails the suite through `TranslationsCheckTest`.
- [ ] **Dependencies/Impacts:** Step 8.
- [ ] **Validation:** `python3 scripts/check-translations.py` (on Windows without `python3`: `python scripts/check-translations.py`) → exit 0, no output.

### Step 10 — Tool parameters and `reminder_set`

- [ ] **What:** Teach `task_add`/`task_update` the five reminder parameters and add `reminder_set`.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/tools/TaskTools.kt` (modify); `app/src/main/java/com/past9/phoneaos/tools/ReminderTools.kt` (create).
- [ ] **How:** In both task tools add optional schema entries built with the helpers in `agent/Model.kt:103-111`: `enumOf("none, gentle, normal or insistent", "none", "gentle", "normal", "insistent")` under the key `reminder`, `bool(...)` under `urgent`, `enumOf("default, soft or alarm", …)` under `sound`, `int(...)` under `repeat_min` and `max_tries`; write them into `TaskRow` after clamping with `ReminderEscalation.rule(...)` so the DB never stores an out-of-range value. `reminder_set` takes `TaskDao` and `ReminderStateDao`, resolves the task (return "No task #id" when absent), applies fields, handles `stop`/`snooze_min`, calls `ctx.activity(...)`, returns the one-line summary of §5.5.
- [ ] **Why:** The agent must be able to create and adjust a reminder in the same turn, without inventing a second creation path.
- [ ] **Dependencies/Impacts:** Steps 1, 2. `TaskAddTool(dao, skipDuplicates = true)` in `routineTools()` keeps its signature.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.TaskToolsTest"` (Step 12 adds it) green; `task_list` output unchanged for tasks without reminder fields.

### Step 11 — Register the tool and teach the prompt

- [ ] **What:** Register `reminder_set` in the main tool list and extend the to-do bullet of the system prompt.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` (modify at the task-tool registration block around line 372 and the to-do bullet around line 538).
- [ ] **How:** Add `ReminderSetTool(db.tasks(), db.reminders())` next to the four existing task tools. Append to the to-do bullet, verbatim English:
  "Reminders have three intensities: `gentle` for hydration and small routines (one soft notice, never repeats), `normal` for everyday tasks (repeats every 5 minutes, up to 3 times), `insistent` for medicine, flights, exams and anything with a hard deadline (full screen when the phone allows it, repeats every 2 minutes, up to 5 times). Set `urgent` only when a task must ring through quiet hours and through Do Not Disturb, including Total silence: an urgent insistent reminder rings on the alarm stream for a few seconds even when the phone is silenced, and only when the user would want the phone to interrupt them. `Saw it` is not `done`: when the user only acknowledges, never mark the task done; `Doing it now` moves the task to `doing`."
- [ ] **Why:** The behavior is only as good as the intensity the model picks; nothing else tells it when to use `insistent`, and `urgent` is the only thing allowed to interrupt a silenced phone.
- [ ] **Dependencies/Impacts:** Steps 5, 10. `phoneToolNames` picks the tool up automatically from `tools()`.
- [ ] **Validation:** `./gradlew assembleDebug`; a live chat asks "remind me to take my pills at 21:00" and the tool call shows `reminder=insistent, urgent=true`.

### Step 12 — JVM tests: receiver flow, channels, tools

- [ ] **What:** Three test files that pin the Android-adjacent behavior.
- [ ] **Where:** `app/src/test/java/com/past9/phoneaos/ReminderFlowTest.kt`, `ReminderChannelTest.kt`, `TaskToolsTest.kt` (create).
- [ ] **How:**
  - `ReminderFlowTest` (`@RunWith(RobolectricTestRunner::class)` and `@Config(sdk = [34])`, the exact pair used by `app/src/test/java/com/past9/phoneaos/AlarmsTest.kt`), in-memory `AppDb`, a task due in the past: `ackLeavesStatusTodoAndStopsAttempts`, `startSetsDoingAndSchedulesCheckInIn25Minutes`, `doneSetsDoneAndClearsState`, `laterPushesDueByOneHour`, `receiverIsIdempotentOnDoubleDelivery` (deliver the same intent twice, assert one row and the same `tries`), `aRebootRestoresOnePendingAttempt` (a row with `nextAt` 10 minutes ahead → `Reminders.syncAll(context, force = true)` arms exactly one alarm for that id, asserted through `shadowOf(alarmManager)`).
  - `ReminderChannelTest`: `eachIntensityHasItsOwnChannel` (show once per intensity, assert ids `reminders_gentle_soft`, `reminders_normal_default`, `reminders_insistent_alarm` exist with importance DEFAULT/HIGH/HIGH); `existingChannelImportanceIsNeverChanged` (pre-create `reminders_normal_default` with `IMPORTANCE_MIN`, call `show`, assert it is still `IMPORTANCE_MIN` — proving the code never pretends to change it); `legacyChannelIsNotWritten`; `insistentPostsHeadsUpOnSdk34WithoutFullScreenPermission` (Robolectric reports no full-screen app op by default on sdk 34, so assert through `shadowOf(nm).allNotifications` that the notification exists and carries no full-screen intent); `insistentUsesThePlainChannelWithoutPolicyAccess` (policy access is not granted in Robolectric, so assert `reminders_insistent_alarm` exists and `reminders_insistent_alarm_dnd` does not).
  - `TaskToolsTest`: `taskAddStoresClampedReminder` (`repeat_min = 999` → 60, `max_tries = 0` → 1), `taskUpdateNoneKeepsDueAt`, `reminderSetSnoozeMovesNextAtOnly`, `reminderSetStopKeepsTaskOpen`.
- [ ] **Why:** The receiver, the channels and the tool clamping are exactly where a passing pure test can coexist with a broken phone.
- [ ] **Dependencies/Impacts:** Steps 1–10.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.Reminder*" --tests "com.past9.phoneaos.TaskToolsTest"` green.

### Step 13 — UI: reminder choice in the sheets

- [ ] **What:** Add the intensity chips to `AddTaskSheet`, the reminder block to `TaskSheet`, and the `states`/`onReminder` wiring.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt` (modify); `app/src/main/java/com/past9/phoneaos/MainActivity.kt` (modify the `"tasks"` route, line 648).
- [ ] **How:**
  - `TaskActions` gains `val onReminder: (TaskRow, String, Long?) -> Unit = { _, _, _ -> }` (task, new intensity or `"none"`, snooze minutes or null) and `onAdd` becomes `(String, Long?, String) -> Unit` (title, due, intensity) with defaults so every existing call compiles.
  - `TasksScreen(goals, tasks, actions, startTab = 0, bottomPadding = 120.dp, states: List<ReminderStateRow> = emptyList())`; pass `states.firstOrNull { it.taskId == t.id }` into `TaskSheet`.
  - `AddTaskSheet`: a `ChoiceChips` row over `listOf("none", "gentle", "normal", "insistent")` with `tasks_reminder`/`tasks_reminder_none` labels, default `normal`, passed through `onAdd`.
  - `TaskSheet`: a reminder block after the due line — current intensity, `svc_reminder_try` when a state row exists, `svc_reminder_next` with `WakeClock.label(nextAt)`, chips to change intensity, a `Stop reminding` text button and a `Snooze 1 h` text button.
  - `MainActivity`: collect `val reminderStates by remember(dataDb) { dataDb.reminders().states() }.collectAsStateWithLifecycle(emptyList())` next to lines 238-239; pass it to `TasksScreen`; implement `onAdd = { text, due, intensity -> ops.insertTask(TaskRow(title = text.trim(), owner = "user", dueAt = due, reminder = intensity)) }` and `onReminder = { t, intensity, snooze -> ops.updateTask(t.copy(reminder = intensity, dueAt = snooze?.let { System.currentTimeMillis() + it * 60_000 } ?: t.dueAt, updatedAt = System.currentTimeMillis())) }`.
- [ ] **Why:** Without this the feature is only reachable through the agent; the item explicitly asks for the choice in the task UI.
- [ ] **Dependencies/Impacts:** Steps 2, 8. `dueChoice`, `AddTaskSheet`'s due chips and the `SubScreen` shell are unchanged.
- [ ] **Validation:** `./gradlew assembleDebug`; on device, create a task with each intensity and confirm `TaskSheet` shows "Attempt n of m · next HH:mm" after the first fire.

### Step 14 — Reliability: full screen, DND access, DND lift, test button

- [ ] **What:** Add the full-screen row, the Do Not Disturb access row, the lift switch and a local self-test to the reliability sheet.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Reliability.kt` (modify).
- [ ] **How:** (a) Read `val full = WakePermissions.checks(context).first { it.key == "fullscreen" }` inside the existing `remember(tick)` block; render `Row(Icons.Rounded.Fullscreen, stringResource(R.string.rel_fullscreen), full.ok, full.help, onClick = { if (!full.ok) WakePermissions.fix(context, full) })` between the exact-alarms row and the calendar row. (b) The same way, `val dnd = WakePermissions.checks(context).first { it.key == "dnd" }` → `Row(Icons.Rounded.NotificationsOff, stringResource(R.string.rel_dnd), dnd.ok, dnd.help, onClick = { if (!dnd.ok) WakePermissions.fix(context, dnd) })`. (c) Under it a two-chip block for the lift, copied from the quiet-hours chips in the same file: `FilterChip(selected = lift == "on", onClick = { settings.setExtra("dnd_lift", "on"); tick++ }) { Text(stringResource(R.string.rel_dnd_lift_on)) }` and the `off` twin, reading `App.graph(context).settings.extra("dnd_lift") ?: "on"`. (d) A `TextButton` with `stringResource(R.string.rel_test_reminder)` that uses `rememberCoroutineScope()` to `App.graph(context).db.tasks().insertTask(TaskRow(title = testTitle, owner = "user", dueAt = System.currentTimeMillis() + 15_000, reminder = "insistent", urgent = true))` and then calls `Reminders.syncAll(context)` — the real pipeline fires it 15 s later, so the test proves the path instead of imitating it. (e) A line under it rendering the last `dnd_test` record written by `ReminderRingService` (Step 6) as `svc_reminder_test_result` (`%1$s`): scheduled vs actual time, filter before and after, and whether the bypass was granted, so "I configured it" becomes "it rang at 14:32:07, filter NONE → NONE, bypass yes".
- [ ] **Why:** The TODO requires the full-screen diagnostic to appear where exact alarms and battery already are; in Total silence the policy access and the lift switch decide whether the ring is heard at all, and `setBypassDnd(true)` can be dropped by the OEM — all four facts must be visible and testable from one screen.
- [ ] **Dependencies/Impacts:** Steps 5, 6, 8 (`rel_dnd`, `rel_dnd_lift_on`, `rel_dnd_lift_off`, `rel_test_reminder`, `rel_test_task`, `svc_reminder_test_result`), `WakePermissions` (exists). The self-test leaves one ordinary task the user can delete; no background logic changes.
- [ ] **Validation:** `./gradlew assembleDebug`; on API 34+, deny full-screen for the app and confirm the row shows as failing and taps into the right settings page; with the phone in Total silence, "Test a reminder now" rings within 15 s and the record shows the filter leaving `NONE` and returning to it; with the lift switched to `off`, the same test stays silent and the record says so.

### Step 15 — Roborazzi screenshots

- [ ] **What:** Record the two sheets with the reminder block in light and dark.
- [ ] **Where:** `app/src/test/java/com/past9/phoneaos/TaskShotsTest.kt` (create).
- [ ] **How:** Follow the Roborazzi setup already used by `app/src/test/java/com/past9/phoneaos/ScreenSheetsShotTest.kt` — `createComposeRule()`, a `CompositionLocalProvider(LocalSheetPreview provides true)` wrapper (the sheets only lay out for capture inside it), and `captureRoboImage`; `@Config(sdk = [34])`. Capture `TaskSheet` with a `ReminderStateRow(tries = 2, nextAt = …)` and `AddTaskSheet` with `normal` selected, once per theme.
- [ ] **Why:** The sheet is dense now; a screenshot catches the clipped third chip and the lost 60 dp touch target.
- [ ] **Dependencies/Impacts:** Step 13.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.TaskShotsTest"` writes four PNGs under `app/build/outputs/roborazzi/` and the test fails if they differ from the recorded baselines.

### Step 16 — Full gate and release notes

- [ ] **What:** Run the whole suite, the translation gate, and update the user-facing docs, including the One UI setup and the manual DND script.
- [ ] **Where:** `README.md` (modify the reminders paragraph), `docs/reminders.md` (create, short: the three intensities, the three answers, the six-hour cap, where state lives, the DND behavior and its limits).
- [ ] **How:** `./gradlew testDebugUnitTest`, `python3 scripts/check-translations.py`, `./gradlew assembleDebug`; document that reminders are local, that `Saw it` never completes a task, that the escalation stops by itself, and how Do Not Disturb is handled: only `insistent` + `urgent` rings; in Priority only and Alarms only the alarm stream passes without help; in Total silence the app lifts the filter to `PRIORITY` for the ring and restores it; it never edits the user's DND policy. Add the phone setup the ring depends on (Settings → Notifications → Do Not Disturb → Allowed during DND → app notifications → Agent; Alarms and sounds → alarms allowed; special access: notifications, unrestricted battery, overlay, full-screen; alarm volume above zero) and paste the executed manual script of §16 with its results. Bump `versionCode`/`versionName` only if this ships alone.
- [ ] **Why:** Behavior the user sees changed; the project's rule is that docs follow behavior, and a DND claim that was never tested on the phone is exactly the kind of doc that misleads.
- [ ] **Dependencies/Impacts:** All steps.
- [ ] **Validation:** Suite green, gate exit 0, APK installs over the previous build (destructive migration rebuilds the DB once), and `docs/reminders.md` contains the completed script with a date.

## 15. Risks and Impacts

| Risk | Likelihood / impact | Mitigation |
|---|---|---|
| An escalation loop outlives the task and rings for hours | Medium / High | Six-hour cap + `maxTries` + `handled` set + row deletion on done/delete; Review Focus test 1 and 4 |
| Users perceive `normal` as "less loud" than today and miss reminders | Medium / Medium | `normal` is `IMPORTANCE_HIGH` with the default sound, i.e. today's behavior; only `gentle` is quieter, and it is opt-in |
| OEM battery managers delay the repeat alarms | High / Medium | Existing `ExactAlarms` chain (`setAlarmClock` when allowed) and the existing battery/exact-alarm diagnostics in `Reliability` |
| 12 channels clutter the system notification settings | Low / Low | Created lazily, only for pairs actually used (the `_dnd` ones only where policy access is granted); names are `<intensity> · <sound>` |
| A lifted interruption filter is left behind (process killed mid-ring, OEM ignores the restore) | Low / High | `dnd_prev` is persisted before the lift, every exit path restores it, and `syncAll` calls `reconcileDnd` on the next run; the Reliability self-test records the filter before and after (Review Focus 7) |
| The ring fights the user (meeting, church, sleeping partner) | Medium / Medium | Only `insistent` + `urgent` with `dnd_lift` on; 45 s per attempt, 2-minute cap; any of the four answers and swiping the notification stop it at once |
| Notification-policy access is broad: it can change DND for every app | Low / High | The code calls exactly two methods (`currentInterruptionFilter`, `setInterruptionFilter(PRIORITY)`), never `INTERRUPTION_FILTER_ALL`, never edits the policy; the switch sits next to the row that grants it |
| One UI re-applies its own DND and notification settings after a firmware update and can drop the `bypassDnd` flag | Medium / Medium | `canBypassDnd()` read-back surfaced in Reliability, setup steps documented in `docs/reminders.md`, and the alarm-stream ring does not depend on the channel flag |
| Destructive migration wipes chat/memory data on upgrade | Certain / High if anyone has real installs | Already the project's accepted state (`data/Db.kt` comment). If real installs exist, stop and write a real migration instead — this plan then needs a §13 rewrite |
| `TaskRow` grows from 10 to 15 columns and every `TaskRow.copy(...)` carries them | Low / Low | All new columns defaulted; no constructor reordering |
| Notification action order confuses on Android 15 (5 actions, no collapsed/expanded split) | Low / Low | Four actions only; the fourth is the one that is safe to miss |
| The agent sets `insistent` for everything | Medium / Medium | Explicit prompt guidance with examples; `rule()` clamps attempts and the cap bounds the noise |

Blast radius: `triggers/` (including the new `ReminderDnd.kt` and `ReminderRingService.kt`), `data/Db.kt`, `tools/TaskTools.kt`, `agent/AgentRuntime.kt` (one list, one prompt paragraph), `ui/screens/Tasks.kt`, `ui/screens/Reliability.kt`, `MainActivity.kt` (one route), one `<service>` in `AndroidManifest.xml`, the `dnd_lift` settings extra, strings and tests. No change to `system/Alarms.kt` and no permission.

## 16. Test Strategy

**Unit — pure (JVM, no Android):**

- `ReminderEscalationTest` (12): `gentleNeverRepeats`, `normalRepeatsFiveMinutesUpToThreeTries`, `insistentRepeatsTwoMinutesUpToFiveTries`, `escalationStopsAtSixHourCap`, `quietHoursDeferWithoutSpendingATry`, `urgentBypassesQuietHours`, `acknowledgeStopsAndKeepsTaskOpen`, `startMovesToCheckInWindow`, `ruleClampsRepeatAndTries`, `unknownIntensityFallsBackToNormal`, `channelIdIsStable`, `dndChannelIdIsSuffixed`.
- `ReminderDndTest` (7): `onlyInsistentRings`, `ringIsBoundedToFortyFiveSeconds`, `liftOnlyForUrgentInsistentWithAccess`, `liftNeverWhenFilterIsAlreadyAudible`, `liftRejectedWithoutPolicyAccess`, `unknownFilterIsTreatedAsAudible`, `ringNeverExceedsTheCap`.
- `ReminderPlanTest` (+1): `handledTasksAreNotArmedOrCancelled`.

**Robolectric — Android surface:**

- `ReminderFlowTest` (6): the receiver's four actions, double delivery, reboot restore.
- `ReminderChannelTest` (5): per-intensity channels, the immutability proof, legacy channel untouched, full-screen fallback, plain channel when policy access is missing.
- `ReminderRingTest` (3): `channelGetsBypassDndOnlyWhenAccessIsGranted`, `ringServiceStopsAtTheEndOfTheRing`, `ringServiceRestoresVolumeAndFilterOnStop`.
- `TaskToolsTest` (4): clamping, `none` keeps `dueAt`, snooze moves `nextAt` only, stop leaves the task open.

**Screenshots — Roborazzi:**

- `TaskShotsTest` (2 scenes × light/dark): `TaskSheet` with a live attempt, `AddTaskSheet` with intensity chips.

**Manual device script — DND (Galaxy S24 Ultra, One UI).** Run after Step 6 and again before release; record every row in `docs/reminders.md`, never "assume it works".

| # | Configuration | Expected | What to record |
|---|---|---|---|
| 1 | DND off | sound, vibration, screen lights up | scheduled vs actual fire time |
| 2 | DND on, Agent allowed under "Allowed during DND", alarms allowed | heard in all three filters (Priority only, Alarms only, Total silence) | filter before and after, `canBypassDnd()` answer |
| 3 | DND on, Agent **not** allowed, alarms allowed | Priority only: may ring through the channel bypass; Total silence: silent | what actually happened — do not presume success |
| 4 | Alarms blocked by DND | sound not guaranteed; the Reliability row flags an incompatible setup | the exact DND configuration used |
| 5 | Full-screen not allowed | still sounds as a heads-up, no full-screen UI | the row shows the denial and opens the settings page |
| 6 | Screen locked, app in background | fires on time and can be answered without unlocking | lock state, whether the notification was visible |
| 7 | Device rebooted before the time | rescheduled, fires exactly once | number of alarms after boot |

For every row also record: whether the audio service started (`ReminderRingService` line in `adb logcat`), whether the full-screen UI appeared, and whether the user confirms they heard it. `MediaPlayer.start()` in a log proves nothing — the confirmation is what counts. A forced stop (`adb shell am force-stop`) is not the same as closing the app, and only the latter is supported.

**Regression that must stay green:**

- `ReminderPlanTest`'s four existing tests, `AlarmsTest`, `ProactiveTest` (QuietHours), `TranslationsCheckTest`, `ScreensTest`, `ScreenSheetsShotTest`, `DesignShotsTest`.

**Commands**

```bash
./gradlew testDebugUnitTest --tests "com.past9.phoneaos.Reminder*" --tests "com.past9.phoneaos.TaskToolsTest"
./gradlew testDebugUnitTest
python3 scripts/check-translations.py
./gradlew assembleDebug
```

No new infrastructure: in-memory `AppDb` (`AppDb.inMemory(context)`) and the Robolectric shadows already used by `AlarmsTest`.

## 17. Acceptance Criteria

- [ ] `Saw it` stops the escalation and leaves `status` unchanged (a `todo` task stays `todo`).
- [ ] `Doing it now` sets `doing`, pauses the escalation, schedules one check-in 25 minutes later, and never completes the task.
- [ ] `Done` sets `done`, deletes the state row, cancels the alarm and the notification; nothing reappears afterwards.
- [ ] An `insistent` reminder with no answer repeats every 2 minutes, stops after 5 attempts, and leaves exactly one `reminders_status` notice.
- [ ] An `insistent` reminder with `repeat_min = 60` stops six hours after its due time even with attempts left.
- [ ] An `insistent` + `urgent` reminder is heard with DND in Priority only, in Alarms only and in Total silence (with the lift on and policy access granted).
- [ ] After every ring the phone is back on its previous interruption filter, alarm volume and notification state — including when the process was killed mid-ring, which the next `syncAll` reconciles.
- [ ] Without notification-policy access nothing crashes: the reminder is silent where the system forbids sound, and the Reliability row shows the missing access and opens the right settings page.
- [ ] With `dnd_lift = off`, Total silence stays silent; `gentle` and non-urgent `normal`/`insistent` never lift the filter.
- [ ] "Test a reminder now" rings within 15 s on a DND-configured phone and its record matches what happened (filter before/after, bypass granted).
- [ ] Reboot, app update and clock change keep exactly one pending attempt per reminder (no loss, no duplicate).
- [ ] Editing or deleting the task cancels its escalation; deleting a task removes its state row on the next sync.
- [ ] `gentle` and non-urgent `normal`/`insistent` defer to quiet hours without spending an attempt; `insistent` + `urgent` rings through.
- [ ] Without full-screen permission the reminder still appears as a heads-up, and the row in Reliability shows the denial and opens the right settings page.
- [ ] Each intensity uses its own channel; the app never tries to change an existing channel's importance.
- [ ] The task sheet shows the current intensity and, once escalating, "Attempt n of m · next HH:mm".
- [ ] All new strings exist in every locale and `scripts/check-translations.py` exits 0.
- [ ] `./gradlew testDebugUnitTest` is green.

## 18. Final Checklist

- [ ] All 16 steps executed and validated in order.
- [ ] `ReminderEscalationTest`, `ReminderDndTest`, `ReminderPlanTest` (+1), `ReminderFlowTest`, `ReminderChannelTest`, `ReminderRingTest`, `TaskToolsTest`, `TaskShotsTest` present and passing.
- [ ] `./gradlew testDebugUnitTest` green; `python3 scripts/check-translations.py` exit 0; `./gradlew assembleDebug` clean.
- [ ] `app/schemas/com.past9.phoneaos.data.AppDb/4.json` committed; `version = 4`.
- [ ] The only manifest change is the ring `<service>`; no permission and no `targetSdk` change; `system/Alarms.kt` untouched.
- [ ] Manual DND script executed on the S24 Ultra and recorded in `docs/reminders.md`.
- [ ] Screenshots recorded in both themes (verified files exist, not just a green run).
- [ ] `README.md` reminders paragraph and `docs/reminders.md` written, including the One UI setup steps.
- [ ] No `TODO`/`TBD` left in the diff; no judgemental copy in any locale.
