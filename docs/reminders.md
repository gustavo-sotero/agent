# Reminders

A task can carry a reminder. The reminder is local to the phone: it lives in Room, runs through Android's alarm manager, and never leaves the device. Nothing here needs an account or a server.

## Three intensities

| Intensity | Repeats | Attempts | Sound | Full screen |
| --- | --- | --- | --- | --- |
| `gentle` | never | 1 | soft notification sound, no vibration | no |
| `normal` | every 5 minutes | up to 3 | default notification sound, short vibration | no |
| `insistent` | every 2 minutes | up to 5 | phone notification tone (or the alarm tone when chosen), long vibration | when Android allows it |

`normal` is what every task gets unless you say otherwise, so existing reminders behave as before.

Two switches refine an `insistent` reminder:

- **Urgent** lets it pass the app's quiet hours in **Let urgent through** mode, and an `insistent` urgent reminder can break through Do Not Disturb only with notification-policy access and the **Yes, on urgent reminders** answer on; in **Silence everything, including urgent** even urgent waits for the window to end. Use it for medicine, a flight, an exam - things where waking you is the point.
- **Sound** picks the tone. `default` and `soft` both play the phone's own notification sound — `soft` at whatever volume the phone is at, `default` with the alarm stream raised so it carries — and `alarm` plays the phone's alarm tone. The intensity picks a default (`soft` for gentle, `default` for the rest); an override gives the pair its own notification channel.

A reminder stops at whichever comes first: its attempt limit, or six hours after the task's due time. A deferred attempt (quiet hours) does not spend an attempt. Reaching the end posts one quiet "reminder stopped" notice and leaves the task exactly as it was.

Set `reminder = "none"` to keep the due date but disable the reminder. The task stays "due but silent", which is a real state for a soft deadline.

## Three answers, not one

The notification has four actions, and five while an `insistent` reminder is ringing (the ring adds **Stop** in front). The first three mean different things:

- **Saw it** acknowledges this escalation only. The task keeps its status — a `todo` task stays `todo`. This is deliberate: looking at a notification is not doing the thing.
- **Doing it now** moves the task to `doing`, stops the escalation, and schedules one gentle check-in 25 minutes later. After that check-in the reminder ends.
- **Done** sets the task to `done`, deletes its reminder state, and cancels the alarm and notification.
- **Snooze 1 h** (the fourth action, visible when the shade is expanded) moves the due time an hour ahead and starts a fresh budget.

The agent is taught the same distinction. `reminder_set` adjusts an existing reminder; `task_add` and `task_update` create and edit tasks with reminder fields.

## Where the state lives

- `tasks` carries `urgent`, `reminder`, `reminder_sound`, `reminder_repeat_min` and `reminder_max_tries`.
- `reminder_state` holds one row per open reminder: `phase`, `tries`, `nextAt`, `ack`, `lastFiredAt`. It survives reboot and app update, and is pruned 30 days after its last write.
- One `ACTION_REMINDER` alarm is armed per reminder, re-armed for each attempt. `AlarmReceiver` is unchanged.
- Notification channels are `reminders_<intensity>_<sound>`. An `insistent` one carries a `_r2` suffix (`reminders_insistent_<sound>_r2`, and `reminders_insistent_<sound>_r2_dnd` when notification-policy access is granted) because the first insistent channels had a sound of their own and a channel's sound can never be changed. They are created lazily and never edited: Android fixes a channel's importance and sound at creation, so a different loudness needs a different id. The old `reminders` channel is left in place and never written again.

`TaskSheet` shows the live state ("Attempt 2 of 5 · next 21:14") for an open reminder. The end of an escalation posts on `reminders_status`, importance low, no sound.

## Do Not Disturb

Do Not Disturb belongs to you. The app never edits your DND policy — no allowed contacts, no categories, no schedules — and never sets the phone to total silence.

What it does:

- **Priority only** and **Alarms only** already let the alarm stream through, so an `insistent` reminder rings there without any special access.
- **Total silence** mutes every stream by design. With notification-policy access granted and the **Yes, on urgent reminders** answer on (the default), an `insistent` + `urgent` reminder temporarily lifts the interruption filter to Priority only for the ring, then restores the filter it found. The saved filter is persisted before the lift, so a process killed mid-ring is repaired by the next sync. Quiet mode never changes this predicate: **Silence everything** only defers the reminder to the end of the app's quiet window.
- Without policy access, or with the switch off, nothing is lifted: the reminder sounds only where the system already allows it. The row in Settings → Background shows the missing access and opens the right page. Nothing crashes.
- `gentle`, `normal`, and non-urgent `insistent` reminders never lift the filter.

The ring itself is a short foreground service (`ReminderRingService`, media playback) that loops the tone its sound profile picks on the alarm stream for three and a half seconds by default, with a two-minute hard cap. A task can ask for a longer ring in its sheet (3.5, 10, 20 or 60 seconds, stored per task as `reminderRingMs`, schema 6; 1 ms..120 s bounds are enforced when the service starts), and the sheet states the length, the gap between attempts and whether the reminder breaks through Do Not Disturb. `default` and `alarm` raise the alarm stream first and put it back afterwards; `soft` plays the phone's notification tone at whatever volume the phone is already at. The volume found is written to prefs before it moves, so a process killed mid-ring is repaired by the next sync — and only while the stream is still at the raised maximum, so a volume you changed yourself wins. The interruption filter is restored on every exit path: the ring length, the **Stop** action, opening the app, any of the four answers, the task closing, or process death. While the ring is on, the notification belongs to the foreground service and cannot be swiped away — **Stop**, or opening the app, is the way out. Only `insistent` rings; `gentle` and `normal` use the channel's single system sound.

An `insistent` channel carries no sound of its own: the ring service is the only source, so one reminder never plays two sounds at once. While the ring is on, the notification leads with **Stop**, which ends the sound and leaves the task and its attempt count exactly as they were; the ring notification also loses its foreground lock, so it can be swiped away once the sound ends. Opening the app does the same without answering: the sound stops, the notification returns to its plain four-answer shape, and the next attempt stays armed, so closing the app again is not a way to silence the reminder for good. The automatic full-screen launch of a locked phone is not you opening the app, so it leaves the ring running. Each ring logs one line under the `Reminders` tag (`adb logcat -s Reminders`): task id, interruption filter found, whether the filter was lifted, the ring length and the sound profile; a ring that is skipped because the app is on screen logs `ring skipped: app on screen`.

Android 14+ can deny full-screen intents. The app checks `canUseFullScreenIntent()` and, when denied, posts a heads-up notification instead. Settings → Background has the row that shows the denial and opens the right page.

### Phone setup

The ring depends on settings only you can grant. On a Samsung phone (One UI), and similarly elsewhere:

1. Settings → Notifications → App notifications → Agent: allow notifications.
2. Settings → Notifications → Do Not Disturb → Allowed during DND → App notifications → Agent: allow, if you want reminders during DND.
3. In the same DND screen, Alarms and sounds: allow alarms.
4. Settings → Apps → Agent → Special access: allow full-screen notifications, and allow Do Not Disturb access if you want the Total silence path.
5. Battery: set Agent to Unrestricted (Samsung: also remove it from sleeping apps).
6. Alarms and reminders: allow exact alarms.
7. Alarm volume above zero. The ring raises it and restores it, but a phone at zero with the stream unavailable cannot be heard.

Settings → Background → **Test a reminder now** schedules the reminder you configured — its sound, duration, tries, gap and DND exception — 15 seconds ahead through the normal pipeline, then shows what happened: scheduled time, actual time, interruption filter before and after, and whether the channel bypass was honored. It is the one exception to the app-on-screen rule: the test ring is heard even while you are looking at the app, because a test nobody hears proves nothing. `setBypassDnd(true)` is a request, not a guarantee — the read-back is the only evidence an OEM honored it.

## Manual device script

Run this on a real phone after any change to the ring, and record the result. A log line from `MediaPlayer.start()` proves nothing; confirmation that the user heard it is what counts.

| # | Configuration | Expected | Result |
| --- | --- | --- | --- |
| 1 | DND off | sound, vibration, screen lights up | not yet run |
| 2 | DND on, Agent allowed under Allowed during DND, alarms allowed | heard in Priority only, Alarms only and Total silence | not yet run |
| 3 | DND on, Agent not allowed, alarms allowed | Priority only may ring through the bypass; Total silence silent | not yet run |
| 4 | Alarms blocked by DND | sound not guaranteed; the Background row flags the setup | not yet run |
| 5 | Full-screen not allowed | heads-up notification, no full-screen UI; row shows the denial | not yet run |
| 6 | Screen locked, app in background | fires on time, answerable without unlocking | not yet run |
| 7 | Device rebooted before the time | rescheduled, fires exactly once | not yet run |
| 8 | App closed, `insistent` with the default sound | about three and a half seconds of the phone's notification tone, no alarm tone; alarm volume and filter back afterwards | not yet run |
| 9 | Tap the notification while it rings | sound stops within a second, **Stop** gone, notification dismissible, task open, next attempt still armed | not yet run |
| 10 | Open the app from the launcher or recents while it rings | same as 9 | not yet run |
| 11 | App already on screen when the reminder fires | no sound; the notification is posted and counted | not yet run |
| 12 | `sound: "alarm"` | about three and a half seconds of the alarm tone, then silence | not yet run |
| 13 | Screen locked with full-screen allowed, app closed | the full-screen intent opens the app but does not cut the ring; unlocking and opening the app stops it | not yet run |
| 14 | `adb shell am force-stop` mid-ring, then open the app | alarm volume is back to what it was before the ring | not yet run |

No device was attached while this change was built (2026-11-23), so the table is intentionally unmarked. Run it before relying on the DND path.

For every row also record whether `ReminderRingService` started (`adb logcat -s Reminders`), whether the full-screen UI appeared, and whether the user confirms they heard it. A forced stop (`adb shell am force-stop`) kills the escalation with the process — the alarm volume it raised and the filter it lifted are repaired by the next sync, and nothing else — so closing the app, not force-stopping it, is the supported way to end a ring.

## Limits

- One reminder per task and one per routine. A task's reminder is tied to its due time; a routine's is the alert its run posts, and both use the same engine (intensity, sound, tries, gap, ring, Do Not Disturb). A task can now also repeat on its own (`repeatRule`, see `features.md`); the reminder belongs to the occurrence, so completing one occurrence arms the next one with the same settings. While a computer is linked, a task's repeat is hidden and rejected until the desktop protocol carries the field.
- No calendar-driven reminders.
- No per-reminder ringtone URI or custom vibration pattern.
- No actions on the full-screen surface; the full-screen intent opens the app.
- The ring never outlives its answer and is never unbounded.
- `targetSdk` stays 28. From targetSdk 35, `setInterruptionFilter` no longer changes the global filter (it activates an automatic DND rule), so raising it would break both the lift and its restore.
