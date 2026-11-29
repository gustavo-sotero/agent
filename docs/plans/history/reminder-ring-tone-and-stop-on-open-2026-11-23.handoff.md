# Handoff — reminder ring tone and stop on open

Inputs for an independent analysis session (`analyze-implementation` contract). Read the spec and re-derive everything from the code; this file is a pointer list, not a verdict.

## SPEC

`docs/plans/reminder-ring-tone-and-stop-on-open-2026-11-23.md`

## BASE

`72ab2308217086c710f1b80f473b8bfde1cdfad6`, from `git rev-parse HEAD` at the start of the work.

## HEAD

`72ab2308217086c710f1b80f473b8bfde1cdfad6` — nothing was committed. The work is the **uncommitted working tree** on branch `feat/smart-insistent-reminders`, which also carried the earlier, also uncommitted reminder feature. Use `git status` and `git diff` plus a read of the files: `git diff 72ab230` will not show the untracked new files.

## CHECKS

Commands, last result, run on this Windows machine (Gradle through Git Bash with JDK 17):

- `./gradlew :app:compileDebugKotlin` — BUILD SUCCESSFUL (59 s), only pre-existing warnings.
- `./gradlew :app:testDebugUnitTest --tests '*Reminder*'` — BUILD SUCCESSFUL (54 s), and again after the last edits: BUILD SUCCESSFUL, 49 reminder tests in the six `Reminder*` suites, 0 failures (the test XMLs under `app/build/test-results/testDebugUnitTest` are newer than the compiled classes).
- `./gradlew :app:testDebugUnitTest` (full) — two runs: 2629 tests then 2630 (the second includes the new test-button case), 14 failed, 9 skipped, BUILD FAILED (7 m 32 s / 7 m 18 s), the same 14 both times. All of them live in suites that never reference reminder code and fail for environment reasons here: `TranslationsCheckTest` shells out to `python`/`python3`, which resolves to the Microsoft Store alias ("Python was not found", exit 9009) — the checker itself passes with a real interpreter; `MachinesTest` and `HandoffTest` drive a real local sshd server with `/tmp` paths; `ScreenSessionTest` (in `ScreenTest.kt`) drives the fake screen-session harness. Confirm on a clean checkout that they already failed before this change.
- One reminder run was started while the full run was still executing and died on a file lock (`classes.jar` in use); that run is invalid and was discarded, not a code failure. Gradle must not run twice at once here.

- `scripts/check-translations.py` with `C:\Program Files\Python314\python.exe` — 54 locale folders ok, 0 problems, exit 0.
- Manual device table rows 8–14 in `docs/reminders.md` were **not run**: no device was attached.

## TOUCHED

Modified:

- `app/src/main/java/com/past9/phoneaos/triggers/Reminders.kt` — `soundUri` internal with the notification/alarm fallback chains, `reconcileVolume` (beside `reconcileDnd`, called from `syncAll`), `bypassReport` reads the default insistent DND channel, ring guards in `fire` and the missed branch of `syncAll`, dedicated FSI `PendingIntent` marked with `MainActivity.EXTRA_FSI`.
- `app/src/main/java/com/past9/phoneaos/triggers/ReminderDnd.kt` — `RING_MS = 10_000L`, `VOLUME_KEY = "alarm_volume"`.
- `app/src/main/java/com/past9/phoneaos/triggers/ReminderEscalation.kt` — `defaultSound`: `insistent` uses `SOUND_DEFAULT`.
- `app/src/main/java/com/past9/phoneaos/triggers/ReminderRingService.kt` — tone by profile through `Reminders.soundUri`, `USAGE_ALARM` kept, volume raised only for `default`/`alarm` and persisted, prefs fallback on restore, app-on-screen skip in `begin`, default sound `SOUND_DEFAULT`.
- `app/src/main/java/com/past9/phoneaos/MainActivity.kt` — `EXTRA_FSI`, `fsiLaunch`, `settleReminderRing()` from `onResume`/`onNewIntent`, reset in `onPause`/`handle`.
- `app/src/main/java/com/past9/phoneaos/tools/TaskTools.kt`, `app/src/main/java/com/past9/phoneaos/tools/ReminderTools.kt` — `sound` description says what each profile plays.
- `app/src/main/java/com/past9/phoneaos/ui/screens/Reliability.kt` — the test button asks for its one ring through `Reminders.requestRing`.
- `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt` — prompt: ring lasts about ten seconds, stops when the app opens, tone meanings.
- `docs/reminders.md` — intensity table, Sound bullet, ring paragraph, Stop/open paragraph, manual rows 8–14, force-stop note.
- `app/src/test/java/com/past9/phoneaos/ReminderChannelTest.kt`, `ReminderEscalationTest.kt`, `ReminderRingTest.kt`, `ReminderFlowTest.kt` — expectations moved to the `_default_` channel; new ring-service, volume-reconcile and app-on-screen tests.
- `app/src/test/java/com/past9/phoneaos/ReminderDndTest.kt` — ring-length test renamed and updated.

Created in this pass (already untracked before it):

- `app/src/main/java/com/past9/phoneaos/triggers/ReminderDnd.kt`, `ReminderEscalation.kt`, `ReminderRingService.kt`, `app/src/main/java/com/past9/phoneaos/tools/ReminderTools.kt`, the five `Reminder*Test.kt` files, `docs/reminders.md`, this handoff.

## GAPS

Known deviations and unverified points, as hints to check — not conclusions:

- **`ReminderDndTest` was changed although the spec's test list omitted it.** Its old assertion pinned `RING_MS` at 45 s, so it had to follow D2. It now asserts `10_000L`.
- **`onNewIntent` settles only when the activity is already resumed.** The spec asked for "the same two statements, including the reset"; doing that unconditionally lets the `onResume` that follows an FSI launch stop the ring and breaks D8. The paused case is settled by the `onResume` that follows, with the same result.
- **`ReminderDnd.VOLUME_KEY`** holds the prefs key next to `PREV_FILTER` instead of a literal in `Reminders`.
- **`reconcileVolume` lives in `Reminders`** beside `reconcileDnd`, per the spec's step 5 wording; it is called at the top of `syncAll`.
- **No test covers `MainActivity`'s `fsiLaunch` path.** The spec's test list has no such case, and a MainActivity test needs the full Compose graph. D6/D8 therefore rest on code reading and manual rows 9, 10 and 13 — treat the automatic-FSI behavior as unverified until a device run.
- **`Reminders.soundUri` can still return null** when no tone resolves; `startPlayer` then returns without a player and the notification/vibration/timer continue. No test forces that path.
- **Robolectric cannot set the actual default ringtone URI** (`ShadowRingtoneManager.setActualDefaultRingtoneUri` is protected static), so the tone tests assert against the same fallback chain expression instead of a fixed URI.
- **`Reminders.requestRing` was added beyond the spec.** The in-app test button ("Test a reminder now" in Settings → Background) schedules a real reminder while the app is on screen by definition; the new app-on-screen skip would have swallowed the ring and left the diagnostic showing nothing. `Reliability.kt` now stores the one test task id in the `ring_request` pref and `fire`/the missed branch of `syncAll` consume it once. This is the only exception to the skip; an ordinary reminder with the app visible still does not ring (`ReminderFlowTest.fireWhileTheAppIsOnScreenPostsAPlainNotification`).
- **Manual device rows 8–14 are unrun**, including the two behaviors this change exists for (ten-second notification tone, stop on app open).
- **The full JVM suite is red on this machine** for the four environment-bound suites listed under CHECKS; the reminder suites are green.

## Audit pass (independent session, same day)

Two defects found and fixed against the spec's own rule that a volume the user changed wins (§8, §9):

1. `ReminderRingService.restoreVolume()` restored the persisted `alarm_volume` unconditionally, so a record left by a killed ring overwrote a volume set since. It now restores only while the alarm stream is still at the raised maximum, the rule `onDestroy` already applies to the interruption filter and `Reminders.reconcileVolume` applies on the next sync.
2. `ReminderRingService.raiseVolume()` adopted that persisted record unconditionally too, with the same effect one ring later. It now takes it only while the stream is still at the maximum.

Tests added to `ReminderRingTest` (now 11): `staleVolumeIsNotImposedByTheNextRing` (default profile, must raise then give the user's value back), `softRingLeavesTheUsersVolumeAlone`, `fullScreenLaunchIsMarkedSoItDoesNotSilenceTheRing` (source guard for `MainActivity`, since no JVM test builds an Activity). Red before each fix, green after. `docs/reminders.md` needed one sentence; `TODO.md` had a stale "45 s".

Final gate: `:app:testDebugUnitTest` — 2633 tests, 14 failed, 9 skipped, the same four environment suites (`HandoffTest`, `MachinesTest`, `ScreenSessionTest`, `TranslationsCheckTest`); all six reminder suites green (52 tests). `scripts/check-translations.py` — 54 locales, 0 problems.
