# Plan: Reminder ring — notification tone and stop on app open

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-11-23
- **Scope:** Change what the `insistent` reminder ring plays and for how long, and make the ring stop when the app comes to the front, without touching the escalation rules.

## Decisions to veto

- **D2 — ring length 10 s.** Flip: change `ReminderDnd.RING_MS` to another value (8 s, 15 s).
- **D3 — no bundled audio asset; the ring reuses the device's own notification tone.** Flip: add `app/src/main/res/raw/reminder_chime.ogg`, play it for `SOUND_DEFAULT`/`SOUND_SOFT`, keep the resolver as the single branch point.
- **D5 — `soft` never raises the alarm stream; `default` and `alarm` do.** Flip: raise the volume for every profile in `ReminderRingService.begin`.
- **D8 — the full-screen intent launch is marked with an extra and does not stop the ring.** Flip: remove `setFullScreenIntent` from the reminder notification, or accept that the automatic full-screen launch stops the sound.

## 1. Context

An `insistent` task reminder today is audible through a short foreground service, not through its notification channel:

- `triggers/ReminderRingService.kt:27-34` documents the service as "loops the alarm ringtone on the alarm stream for `ReminderDnd.RING_MS`".
- `ReminderRingService.kt:95-114` resolves `RingtoneManager.getActualDefaultRingtoneUri(TYPE_ALARM)`, sets `USAGE_ALARM` + `CONTENT_TYPE_SONIFICATION`, `isLooping = true`. **The `sound` extra is read at `:54` and never reaches the player** — `startPlayer()` takes no argument.
- `ReminderDnd.kt:12-14` sets `RING_MS = 45_000` (cap `120_000`); `ReminderRingService.kt:77,85` posts `stopSelf()` at that length.
- `ReminderRingService.kt:121-131` raises the alarm stream to its maximum and restores it in `onDestroy`; the pre-ring value lives only in memory.
- `Reminders.kt:402-432` creates the insistent channel with `setSound(null)` (`:419`), so the notification channel contributes no sound; `:383-391` (`soundUri`) is used only by channels of `gentle`/`normal`.
- `ReminderEscalation.kt:113-117` defaults `insistent` to `SOUND_ALARM`; `:76-82` gives every (intensity, sound, dnd) triple its own channel id.
- `Reminders.kt:434-499` builds the notification: `setOngoing(ringing)` (`:486`), the Stop action only while ringing (`:492`), full-screen intent (`:497`).
- The ring stops on: the 45 s timer, the Stop action (also wired as the delete intent), or any of the four answers — `Reminders.kt:552-600`, `ReminderRingService.kt:156-184`.
- `MainActivity.kt:94-133` handles `onStart`/`onResume`/`onPause`/`onStop`; `:135` handles `onNewIntent`; neither references the ring. `chat` notifications already park an app-wide foreground flag in `system/ChatOnScreen.kt:9-16`, set at `MainActivity.kt:106` and cleared at `:120`.
- The agent prompt already promises "rings on the alarm stream for a few seconds" (`agent/AgentRuntime.kt:539`), which the 45 s loop contradicts.
- There is no `res/raw` directory in `app/src/main/res`, and `Reliability` starts a test ring through the normal pipeline (`ui/screens/Reliability.kt:91-107`), calling `ReminderRingService.stop(context)` at `:96`.

## 2. Goal and Non-Goals

**Goal:** an `insistent` reminder plays a notification-like tone (not the phone's alarm tune unless the task asked for it) for about ten seconds, and the sound stops as soon as the user opens the app, while the escalation stays exactly as it was so the next attempt still comes.

**Non-goals:** a bundled sound asset; per-reminder ringtone URIs; a dedicated full-screen activity with its own Stop button; changing `wakeup/WakeUpService` (the wake path keeps its alarm behavior); changing escalation budgets, DND policy handling, or the notification's four answers; Room changes.

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| D1 | `insistent` defaults to `SOUND_DEFAULT` (notification tone); `SOUND_ALARM` stays available per task | user-confirmed (the request: "som de notificação… não um alarme") | keep `SOUND_ALARM` as default | fixes every existing task whose `reminderSound` is null; an explicit `alarm` still rings the alarm |
| D2 | One ring lasts 10 s | default — vetoable | 8 s / 15 s / keep 45 s | "um pouco mais longa" than a notification, far from a 30 s alarm |
| D3 | No bundled asset; resolve the device's `TYPE_NOTIFICATION` URI (default/soft) or `TYPE_ALARM` URI (alarm) | default — vetoable | ship `res/raw/reminder_chime.ogg` | no binary in the repo, respects the tone the user chose in Android settings |
| D4 | All ring playback keeps `USAGE_ALARM` | evidence `ReminderRingService.kt:103-108`, `docs/reminders.md:50-51` | `USAGE_NOTIFICATION` for default/soft | "Alarms only" and the Total-silence lift only work on the alarm stream; changing usage would silently break DND |
| D5 | `soft` plays the notification tone without raising the stream; `default`/`alarm` raise it | default — vetoable | raise for every profile | gives `soft` a real meaning; a quiet profile is quiet by design |
| D6 | Opening the app stops the sound only; the escalation stays armed | user-confirmed ("se ele não fechar a task ele vai ser avisado novamente") | ack the escalation on open | `Reminders.ringStopped` (`:331-344`) already implements exactly this and is covered by `ReminderFlowTest:60-75` |
| D7 | The app-foreground test reuses `ChatOnScreen.resumed` | evidence `ChatOnScreen.kt:9-16`, `MainActivity.kt:106,120` | introduce `system/AppForeground.kt` | one source of truth for "a person is looking at the app" |
| D8 | The full-screen intent uses its own `PendingIntent` carrying `reminder_fsi=true`; that launch alone does not stop the ring | judgment (the FSI is an automatic launch, not a user action) | treat every resume as "opened"; remove the FSI | interrupting the ring the moment a locked phone shows the FSI would silence the reminder the feature exists for |
| D9 | The pre-ring alarm volume is persisted in the `reminders` prefs and reconciled on the next sync | judgment (mirrors `reconcileDnd`, `Reminders.kt:72-80`) | leave it in memory | a killed process during a ring otherwise leaves the alarm stream at maximum |
| D10 | No Room/schema change | evidence `data/Db.kt` (version 4) | store ring settings in the DB | prefs + constants are enough; channels are already immutable by id |

## 4. Architecture

One new internal resolver on `Reminders` (tone URI per profile), one behaviour change in `ReminderRingService` (profile-aware player, shorter timer, foreground guard, persisted volume), one lifecycle hook in `MainActivity`, and two ring-decision guards in `Reminders`. The notification, channels, escalation state and answers are unchanged.

```mermaid
flowchart TD
    A[AlarmManager ACTION_REMINDER] --> B[Reminders.fire]
    B --> C{app resumed?}
    C -- yes --> D[post notification, ringing=false]
    C -- no --> E[notification with Stop + FSI<br/>ReminderRingService.ring]
    E --> F[ReminderRingService.begin<br/>foreground entry]
    F --> G{app resumed?<br/>race guard}
    G -- yes --> H[stopSelf -> ringStopped]
    G -- no --> I[startPlayer sound profile<br/>RING_MS = 10 s]
    I --> J[onDestroy: stop player,<br/>restore volume + filter,<br/>silent repost]
    K[MainActivity onResume / onNewIntent<br/>not the FSI launch] --> L[ReminderRingService.stop]
    L --> J
```

## 5. Contracts

- `ReminderEscalation.defaultSound(intensity)`: `INSISTENT -> SOUND_DEFAULT` (was `SOUND_ALARM`). No signature change.
- `Reminders.soundUri(context: Context, sound: String): Uri?` — visibility `private -> internal`; same resolution, plus a final fallback to the alarm URI when the notification URI is unavailable. Used by `channelId` (unchanged) and by the ring service.
- `ReminderRingService.ring(... sound: String = ReminderEscalation.SOUND_DEFAULT ...)` (default parameter only).
- `ReminderRingService.startPlayer(sound: String)` — new parameter; resolves via `Reminders.soundUri`.
- `ReminderDnd.RING_MS: Long = 10_000` (public constant; tests read it).
- `MainActivity.EXTRA_FSI = "reminder_fsi"` (companion constant) and a private `fsiLaunch: Boolean` field.
- Prefs key `alarm_volume` (Int) in the existing `reminders` prefs.
- Notification `PendingIntent` request-code space gains `1_100_000 + taskId` for the FSI (existing: `nid`, `nid * 4 + code`, `900_000 + id`, `950_000 + id`).

## 6. Data Flow

1. `Reminders.fire` builds the rule (`ruleOf`). `ring = !checkin && !ChatOnScreen.resumed && ReminderDnd.shouldRing(shown) && ReminderRingService.ring(..., shown.sound, ...)`.
2. `ReminderRingService.begin` enters the foreground, then re-checks `ChatOnScreen.resumed` (race guard). If true: `stopSelf()`; `onDestroy` runs `ringStopped` and re-posts the plain notification.
3. Otherwise it resolves the tone, raises the volume (except `soft`), starts the player, and schedules `stopSelf()` at `ReminderDnd.ringMs(rule)` = 10 s.
4. `onDestroy` stops the player, restores the interruption filter and the volume (in-memory value, else the persisted one), clears the pref, drops the foreground flag, and calls `Reminders.ringStopped`.
5. `ringStopped` re-posts the notification silently with the four answers when the escalation is still open; otherwise it cancels the notification. Task status is untouched; `nextAt` stays armed.
6. App open: `MainActivity.onResume` stops the service unless the intent was the FSI launch; `onNewIntent` does the same after `handle(intent)`. The service's `onDestroy` performs step 4.

## 7. Integrations and Dependencies

- Android `RingtoneManager`, `MediaPlayer`, `AudioManager`, `NotificationManager`: no new APIs beyond what the service already uses, and no keyguard API (the FSI case is handled by the intent extra).
- `RingtoneManager.getActualDefaultRingtoneUri(TYPE_NOTIFICATION)` may be null when the user chose "None"; the fallback chain ends at the alarm URI, so an insistent reminder is never silent because of a settings hole.
- `ForegroundGuard` semantics unchanged: `startForeground` always happens before `stopSelf` (`system/ForegroundGuard.kt:26-30`).
- No new permission; the ring service already has `foregroundServiceType="mediaPlayback"` (`AndroidManifest.xml:594`) and `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (`:18`).

## 8. Business Rules

- Only `insistent` rings (`ReminderDnd.shouldRing`, `:32`).
- The sound profile selects the tone; it never changes intensity, attempts, or DND rules.
- The ring never exceeds 10 s (the hard cap `RING_CAP_MS` stays 120 s).
- No ring while the app is resumed; the notification is still posted and counted.
- Opening the app stops the sound and leaves the escalation armed; the task keeps its status.
- Every exit path restores the alarm volume and the interruption filter. A value left behind by a killed process is restored only when the stream is still at the raised maximum; if the user changed it, the user's value stands.
- The Stop action remains the in-shade way to end the sound early.

## 9. Error Handling

| Failure | Behaviour |
|---|---|
| Tone URI null | `startPlayer` returns without a player; the notification + channel vibration remain; the timer still ends the service |
| `MediaPlayer.prepare/start` throws | `runCatching` keeps today's behaviour (`ReminderRingService.kt:101-113`); logged, no crash |
| `startForeground` refused | `ForegroundGuard` chain: typed → untyped → plain → `stopSelf`; the notification was already posted by `fire` |
| App opens while the service is still pending | `ForegroundGuard.stop` records `stopAsked`; `enter` stops the service as soon as it is up (`ForegroundGuard.kt:54-61,72-80`) |
| Process killed mid-ring | persisted `alarm_volume` is restored by `Reminders.reconcileVolume` on the next `syncAll` **only when the stream is still the raised maximum**; a user change in the meantime wins and the key is dropped. The DND filter is already handled by `reconcileDnd` |
| FSI denied (Android 14+) | unchanged: heads-up notification (`Reminders.kt:472,497`) |

## 10. Security

No new attack surface: no new component, no exported surface, no permission, no network. The service stays `exported="false"`; the FSI `PendingIntent` stays `FLAG_IMMUTABLE` and targets the app's own activity. The new pref is a plain integer in app-private storage.

## 11. Performance

One `MediaPlayer` per ring for 10 s instead of 45 s (strictly less resource use). No extra database reads; `ChatOnScreen.resumed` is a volatile read. `reconcileVolume` adds one prefs read to `syncAll`, which already reads the `armed`/`said` prefs and the DND pref.

## 12. Observability

Keep the existing single log line and extend it with the profile and the resolved tone:
`Reminders: ring task=<id> filter=<f> access=<b> lift=<b> ms=10000 sound=default`.
Add one line when the ring is skipped because the app is on screen: `ring skipped: app on screen task=<id>`.
`adb logcat -s Reminders` remains the diagnostic command documented in `docs/reminders.md:57`.

## 13. Migrations

None. No Room change, no schema bump. Notification channels are immutable: the insistent channel for the new default is the new id `reminders_insistent_default_r2` (created lazily beside the old `reminders_insistent_alarm_r2`); the old channel is never written again. Existing tasks with an explicit `reminderSound = "alarm"` keep the alarm id.

## 14. Implementation Steps

### Step 1 — Resolve the ring tone from the sound profile
- **What:** Make the tone depend on the profile and expose the resolver to the ring service.
- **Where:** `app/src/main/java/com/past9/phoneaos/triggers/Reminders.kt` (modify `soundUri` visibility and fallback), `.../triggers/ReminderRingService.kt` (modify `startPlayer`, `begin`, `ring` default).
- **How:** `internal fun soundUri(context, sound)`: `alarm` → `getActualDefaultRingtoneUri(TYPE_ALARM) ?: getDefaultUri(TYPE_ALARM) ?: getDefaultUri(TYPE_RINGTONE)`; else → `getActualDefaultRingtoneUri(TYPE_NOTIFICATION) ?: getDefaultUri(TYPE_NOTIFICATION) ?: <alarm chain>`. `startPlayer(sound: String)` calls it; keep `USAGE_ALARM` and `CONTENT_TYPE_SONIFICATION` unchanged. Log the profile. Change both defaults that still name the alarm: the `ring(...)` parameter at `:210` and the intent fallback in `begin` at `:54` (`?: ReminderEscalation.SOUND_DEFAULT`).
- **Why:** today the profile is dead code for `insistent` (`ReminderRingService.kt:54` vs `:95-114`).
- **Dependencies/Impacts:** none; `channelId` keeps using the resolver.
- **Validation:** new Robolectric assertions on `Reminders.soundUri` (default/soft → notification URI, alarm → alarm URI); `./gradlew :app:testDebugUnitTest --tests "*ReminderRing*"`.

### Step 2 — Shorten the ring
- **What:** One ring lasts 10 s.
- **Where:** `.../triggers/ReminderDnd.kt` (modify `RING_MS` and its KDoc).
- **How:** `RING_MS = 10_000L`; `RING_CAP_MS` stays `120_000L`; `ringMs` unchanged.
- **Why:** a longer notification cue, not a 30–45 s alarm.
- **Dependencies/Impacts:** `ReminderRingService.kt:77,85` uses `ringMs`; tests read `RING_MS`.
- **Validation:** `ReminderRingTest.ringServiceStopsAtTheEndOfTheRing` (idles `RING_MS - 1_000` then `+2_000`) still passes; the log shows `ms=10000`.

### Step 3 — Default insistent reminders to the notification tone
- **What:** Flip the default and fix everything that hardcodes the alarm channel.
- **Where:** `.../triggers/ReminderEscalation.kt` (`defaultSound`), `.../triggers/Reminders.kt` (`bypassReport`, `:86-91`), tests below.
- **How:** `INSISTENT -> SOUND_DEFAULT`. `bypassReport` must read the `_dnd` twin of the *default* insistent sound (`ReminderEscalation.channelId(INSISTENT, SOUND_DEFAULT, dnd = true)`), otherwise `Reliability` reports the wrong channel.
- **Why:** the request is about the default behavior; `sound=alarm` stays the opt-in alarm.
- **Dependencies/Impacts:** `reminderSound = null` tasks change channel id to `reminders_insistent_default_r2`; the old channel id remains on disk, unused.
- **Validation:** updated `ReminderEscalationTest` and `ReminderChannelTest` (ids listed in §16); `ReminderRingTest.channelGetsBypassDndOnlyWhenAccessIsGranted`.

### Step 4 — Stop the ring when the app comes to the front
- **What:** No ring while the app is visible; stop a running ring on open; keep the FSI launch from cutting the ring.
- **Where:** `.../triggers/Reminders.kt` (`fire`, `syncAll` missed path), `.../triggers/ReminderRingService.kt` (`begin`), `app/src/main/java/com/past9/phoneaos/MainActivity.kt` (`onResume`, `onPause`, `onNewIntent`, `handle`, companion constant).
- **How:**
  - `val ring = !checkin && !ChatOnScreen.resumed && ReminderDnd.shouldRing(shown) && ReminderRingService.ring(...)` in `fire`; the same `!ChatOnScreen.resumed` term in `syncAll`'s missed branch.
  - In `begin`, immediately after `entered = true` and before reading or lifting the interruption filter: `if (ChatOnScreen.resumed) { Log.i(TAG, "ring skipped: app on screen task=$id"); stopSelf(); return }`.
  - `handle(intent)` sets `fsiLaunch = intent.getBooleanExtra(EXTRA_FSI, false)` first; `MainActivity` has no companion object today, so add one holding `const val EXTRA_FSI = "reminder_fsi"`.
  - `onResume`: after the existing flags, `if (!fsiLaunch) ReminderRingService.stop(this)`, then `fsiLaunch = false` (two statements, the reset outside the `if`).
  - `onNewIntent`: `handle(intent)`, then the same two statements.
  - `onPause`: `fsiLaunch = false` (defensive).
  - `Reminders.buildNotification`: build the FSI with a second `PendingIntent.getActivity(context, 1_100_000 + id.toInt(), Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_FSI, true).addFlags(FLAG_ACTIVITY_SINGLE_TOP), FLAG_IMMUTABLE)` and pass it to `setFullScreenIntent(fsi, true)`; `open` stays the content intent.
- **Why:** the ring must end when the user sees the reminder (the request), and the automatic FSI launch on a locked phone must not silence it.
- **Dependencies/Impacts:** `stop` is already safe before the service is up (`ForegroundGuard`); `onDestroy` re-posts the plain notification (`:181`) so no lingering "ringing" state.
- **Validation:** new Robolectric tests in §16; manual rows 9–11 there as well.

### Step 5 — Restore a stale alarm volume after a killed ring
- **What:** Persist the pre-ring alarm volume and reconcile it like the DND filter.
- **Where:** `.../triggers/ReminderRingService.kt` (`raiseVolume`, `restoreVolume`), `.../triggers/Reminders.kt` (`syncAll`, new `reconcileVolume`).
- **How:** in `raiseVolume` (skip entirely for `SOUND_SOFT`), read `alarm_volume` from prefs; if present, use it as `savedVolume`, else read the live stream; write `savedVolume` to prefs before raising. In `restoreVolume`, fall back to the pref when `savedVolume` is null, restore, then remove the key. In `syncAll`, next to `reconcileDnd()`, call `reconcileVolume(context)` which does nothing while the service is up and restores only when the current volume is still the raised maximum and the saved value is lower — the user's own later change wins, the same rule `reconcileDnd` uses for the filter. If the current value is neither, drop the key without touching the stream.
- **Why:** the current value lives only in memory (`:37`), so a killed process leaves the phone at maximum alarm volume.
- **Dependencies/Impacts:** none; the key lives beside `dnd_prev` in the same prefs file.
- **Validation:** a unit test seeds `alarm_volume`, sets the alarm stream to its maximum (the state a killed ring leaves), runs `Reminders.syncAll`, and asserts the stream is back to the seeded value and the key is gone; a second case with a different current volume asserts the key is dropped and the stream untouched.

### Step 6 — Tests and documentation
- **What:** Update the expectations and the docs that describe the old behaviour.
- **Where:** `app/src/test/java/com/past9/phoneaos/ReminderEscalationTest.kt`, `ReminderChannelTest.kt`, `ReminderRingTest.kt`, `ReminderFlowTest.kt`; `docs/reminders.md`; `app/src/main/java/com/past9/phoneaos/tools/TaskTools.kt:53,89`; `.../tools/ReminderTools.kt:27`; `.../agent/AgentRuntime.kt:539`.
- **How:** exact changes in §16; docs edits in `docs/reminders.md`: line 11 table cell `insistent` → `notification tone (or alarm when chosen), long vibration`; line 18 → `default`/`soft` are the phone's notification tone, `alarm` is the alarm tone, and an `insistent` task picks whichever it names; line 55 → "plays the chosen tone … for about ten seconds" and add **opening the app** to the list of exits; line 57 → say the app stopping the ring also leaves the task and attempt count as they were and the next attempt armed; lines 75-91 → append the seven manual rows from §16. Tool descriptions say "default and soft use the phone's notification tone, alarm uses the alarm tone"; the prompt adds that the ring lasts about ten seconds and stops when the app opens.
- **Why:** a green suite must not encode the old 45 s alarm; the docs are the only place a user learns the behavior.
- **Dependencies/Impacts:** none.
- **Validation:** `./gradlew testDebugUnitTest` (this Windows checkout has no `gradlew.bat`; run `bash ./gradlew …` from Git Bash or use Android Studio); `scripts/check-translations.py` with the available interpreter (`python`, or `py`) — no string changes expected.

## 15. Risks and Impacts

| Risk | Likelihood / impact | Mitigation |
|---|---|---|
| A user relied on "insistent = alarm" | medium / medium | `sound: "alarm"` stays; tool description and docs say so |
| Notification tone is set to "None" on the device | low / high (silent reminder) | fallback chain never returns null; for medicine the agent should pass `sound: "alarm"`; documented |
| The FSI still opens the app on a locked phone and the extra is not delivered | low / medium | extra on a dedicated PI; if it fails, the ring stops early — flagged in the manual table (row 13) |
| `onResume` stops a ring the user wanted to hear (e.g. music app in front) | low / low | only the reminder's own ring; the escalation stays armed |
| `ChatOnScreen.resumed` is cleared late (process death) | low / low | `begin` re-checks; worst case is one silent attempt, notification still posted |
| Volume reconcile writes while a ring is playing | low / low | guarded by `ForegroundGuard.isUp` |
| Windows checkout has no `gradlew.bat` | certain / low | run the wrapper from Git Bash (`bash ./gradlew …`) or Android Studio; documented in the final check |

Blast radius: reminder ring only. Wake, chat notifications, routines, tasks, and the watch are untouched.

## 16. Test Strategy

**Update**
- `ReminderEscalationTest:45` → `assertEquals(SOUND_DEFAULT, r.sound)`; add `insistentCanStillChooseTheAlarmTone` (`rule(INSISTENT, SOUND_ALARM).sound == SOUND_ALARM`). Lines `:113,117` keep the explicit-alarm ids.
- `ReminderChannelTest:42,59,67,68,74` → `reminders_insistent_default_r2` (the helper passes `rule(intensity)` with no sound).
- `ReminderRingTest:45,48` → `reminders_insistent_default_r2`.
- `ReminderRingTest.ringServiceStopsAtTheEndOfTheRing` reads `RING_MS`, so it follows automatically.

**Add (Robolectric, the project's existing style)**
- `ReminderRingTest.ringIsSkippedWhenTheAppIsOnScreen`: `ChatOnScreen.resumed = true`, build the service, `onStartCommand`; assert `shadowOf(service).isStoppedBySelf`; reset the flag in `@After`.
- `ReminderRingTest.ringUsesTheNotificationToneForDefaultAndSoft` / `…AlarmToneForAlarm`: assert `Reminders.soundUri` equals the same chain it reads (`getActualDefaultRingtoneUri(type) ?: getDefaultUri(type)`), using `ShadowRingtoneManager` where the actual URI cannot be set.
- `ReminderRingTest.staleVolumeFromAKilledRingIsRestored`: seed prefs `alarm_volume`, set the stream to `getStreamMaxVolume`, `Reminders.syncAll`, assert the stream and the cleared key; `staleVolumeIsNotImposedOnAUserChange` covers the other branch.
- `ReminderFlowTest.fireWhileTheAppIsOnScreenPostsAPlainNotification`: `ChatOnScreen.resumed = true`, fire an insistent task; the last notification has 4 actions, is not ongoing, and has no `svc_reminder_ring_stop` action. Reset the flag in `@After`.

**Manual device script (append rows 8-14 to the table in `docs/reminders.md:75-91`, all currently "not yet run")**
8. App closed, insistent default → notification tone, about 10 s, no alarm tune; volume and filter restored (`adb logcat -s Reminders`).
9. Tap the notification while it rings → sound stops in about a second; the notification loses the Stop action and becomes dismissible; the task stays open with the next attempt armed.
10. Open the app from the launcher/recents while it rings → same as 9.
11. App already open when the reminder fires → no sound; the notification is posted.
12. `sound: "alarm"` → the alarm tone, still about 10 s.
13. Locked phone with full-screen allowed → the FSI opens the app but the ring is not cut; unlocking and opening the app stops it.
14. `adb shell am force-stop` mid-ring, then open the app → the alarm stream is back to its previous value.

No instrumented test is needed; the AudioManager/NotificationManager assertions are Robolectric-compatible and the audible result is the manual table.

## 17. Acceptance Criteria

- [ ] An `insistent` reminder with no explicit sound plays the device notification tone, not the alarm tune, for about 10 s and stops by itself.
- [ ] `sound: "alarm"` still plays the alarm tune; `soft` plays the notification tone without raising the stream.
- [ ] Opening the app from the notification, launcher, or recents while it rings stops the sound; the notification returns to its plain dismissable shape with the four answers when the escalation still has a next attempt (otherwise it is cancelled as the escalation's end), and the task status and `nextAt` are unchanged.
- [ ] If the app is already visible when the reminder fires, no sound plays and the notification is still posted and counted.
- [ ] The automatic full-screen launch on a locked phone does not stop the ring.
- [ ] The alarm stream volume and interruption filter are restored on every exit path; after a killed process, the next sync restores the volume only if it is still the raised maximum, and never overrides a value the user changed.
- [ ] `./gradlew testDebugUnitTest` passes; `docs/reminders.md`, the tool descriptions, and the prompt describe the new behavior.

## 18. Final Checklist

- [ ] All steps executed and validated.
- [ ] Tests added/updated and passing (`./gradlew testDebugUnitTest`; on this Windows checkout run it via Git Bash or Android Studio).
- [ ] Build clean; no new lint suppressions.
- [ ] `docs/reminders.md` table, ring paragraph, Stop paragraph, and manual script updated.
- [ ] No string resources added or changed (translation checker unaffected).
- [ ] No project convention violated: one class per file, comments explain why, tools/prompt stay English.
- [ ] Temporary artifacts (none planned) removed.
