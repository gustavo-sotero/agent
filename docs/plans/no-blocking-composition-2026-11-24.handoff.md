# Handoff — no-blocking-composition (2026-11-24)

Written by the implementing session for a cold audit in a new session. Read only this file and the
spec; do not ask for the implementing session's transcript.

## SPEC

`docs/plans/no-blocking-composition-2026-11-24.md` (the whole plan, including decisions D1–D4,
global constraints, steps 1–10 and acceptance criteria §17).

## BASE

`72ab2308217086c710f1b80f473b8bfde1cdfad6` (recorded with `git rev-parse HEAD` before this work).

## HEAD

`72ab2308217086c710f1b80f473b8bfde1cdfad6` — **the work is uncommitted**. BASE == HEAD on purpose:
this plan was implemented in place on top of a large pre-existing working-tree change-set from
`docs/plans/smart-insistent-reminders-2026-11-23.md`. Audit the **working tree**, not `BASE..HEAD`.

The pre-existing change-set is not part of this spec: modified `README.md`, `AndroidManifest.xml`,
`data/Db.kt`, `triggers/*`, `tools/ReminderTools.kt`, `ui/TaskPresentation.kt`, reminder tests,
`app/schemas/.../4.json`, `TODO.md`, `CORE.md`, `docs/reminders.md`, `opencode.json`,
`skills-lock.json`, and the `*.xml` translation strings. Do not attribute those to this work.

## CHECKS

Run from the repository root on Windows. Gradle is invoked through Git Bash
(`& 'C:\Program Files\Git\bin\bash.exe' -lc "cd /c/Users/gusta/Desktop/portfolio-projects/agent && ./gradlew ..."`).

| Command | Last result |
|---|---|
| `./gradlew :app:compileDebugKotlin` | BUILD SUCCESSFUL |
| `./gradlew :app:compileDebugUnitTestKotlin` | BUILD SUCCESSFUL |
| `./gradlew :app:testDebugUnitTest` | 2710 tests, **23 failed, 9 skipped** — all 23 in 7 environment-dependent classes, none in a touched file: `HandoffTest` (sshj `SFTPException: No such file or directory`), `MachinesTest` (ssh count), `NeedSwipeTest` (Robolectric `Failed to inject touch input`), `RuntimePacksTest` (`Couldn't place bin/node` — Windows), `ScreenSessionTest` (app not installed in the shadow PM), `TakesTest` (assertion), `TranslationsCheckTest` (`Python was not found` — the alias is `py`, see below). These were present before this work and are unrelated to composition loading. |
| New tests alone (`LoadsTest`, `AppIndexTest`, `SettingsLinesTest`, `MainThreadReadsTest`, `ConnectionsGroupingTest`, `PeopleDerivedTest`, `ScreenRunsSheetsTest`) | all pass; `MainThreadReadsTest` = 3 tests |
| Shot tests (`AuditShotsTest`, `DraftScreensTest`, `ScreensTest`, `ScreenSheetsShotTest`, `AssistShotsTest`, `I18nShotsTest`, `TabletScreensTest`, `ScreenshotsTest`) | pass with `roborazzi.test.record=true`; `git status` shows **no changed PNG** |
| `py scripts/check-translations.py` | exit 0, `54 locale folder(s) checked, 0 problem(s)` (the plan says `python`, which is not on PATH here; `py` is the same interpreter) |
| `git status` under `app/schemas/` | only the pre-existing untracked `4.json`; this plan added no schema change |

## TOUCHED

New source:
- `app/src/main/java/com/past9/phoneaos/ui/Loads.kt` — `object Loads { @VisibleForTesting @Volatile var io }`, `rememberLoaded`.
- `app/src/test/java/com/past9/phoneaos/LoadsTest.kt`
- `app/src/test/java/com/past9/phoneaos/AppIndexTest.kt`
- `app/src/test/java/com/past9/phoneaos/SettingsLinesTest.kt`
- `app/src/test/java/com/past9/phoneaos/MainThreadReadsTest.kt`
- `app/src/test/java/com/past9/phoneaos/ConnectionsGroupingTest.kt`
- `app/src/test/java/com/past9/phoneaos/PeopleDerivedTest.kt`
- `app/src/test/java/com/past9/phoneaos/ScreenRunsSheetsTest.kt`
- `docs/screen-performance.md`

Modified source:
- `app/src/main/java/com/past9/phoneaos/system/AppIndex.kt` (was an untracked pre-existing file; now `apps(): Flow<List<PhoneApp>>` + cached `launcherApps` + `invalidate()`)
- `app/src/main/java/com/past9/phoneaos/MainActivity.kt` (notifications route; settings route; sub route; `NeedStore`; `phoneFilesAllowed`)
- `app/src/main/java/com/past9/phoneaos/ui/screens/Notifications.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/ScreenRunsSheets.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/Recordings.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/People.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/Memory.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/Report.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/MediaAppsSheet.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/MacroSheet.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/AssistantSheet.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/Reliability.kt`
- `app/src/main/java/com/past9/phoneaos/handoff/HandoffSheet.kt`
- `app/src/main/java/com/past9/phoneaos/remote/LiveCardsUi.kt`
- `app/src/main/java/com/past9/phoneaos/App.kt`
- `AGENTS.md` (one bullet in §5)
- `app/src/test/java/com/past9/phoneaos/AuditShotsTest.kt`, `DraftScreensTest.kt` (set `Loads.io = Dispatchers.Unconfined` for loaded-state shots)

## GAPS

Each is a lead to re-verify in the code, not a verdict.

1. **Deferred by decision D1 (as planned):** DAO windowing of `ChatDao.all`, `MemoryDao.all`,
   `TaskDao.tasks` is not implemented. Re-check `docs/screen-performance.md` "Deferred" and §2/§15
   of the plan.
2. **Extra parameter, not in the plan:** `SettingsScreen(..., onReload: () -> Unit = {})`. It
   exists so the reliability sheet's dismiss and the automation rotate ask the route to re-read
   the route-loaded lines. Verify it is defaulted and that the route passes
   `{ problemsBump++; tokenBump++ }`.
3. **Scope extension, not named in step 4/9:** `MediaAppsSheet` now loads its rows, session access
   and music/video seeds through `rememberLoaded` (the same scan the media line loads). Verify no
   `actions.rows()` or `actions.hasSessionAccess()` remains in a `remember {}`.
4. **Known remaining synchronous preference seeds (gap vs the global rule):** `BrowserSheet`
   (`origins`, `testNumbers`, `callVoiceOn`, `testCallingOn`) and the `AssistPrefs.*` option seeds
   in `AssistantSheet` are still read synchronously in `remember {}`. They are SharedPreferences
   reads, not PackageManager/disk scans, and converting them needs a seed-once pattern per editable
   field. The plan's step 9 named only `MacroSheet`, `AssistantSheet.held`, `Reliability.check` and
   `HandoffSheet.peek`, all of which were moved. Decide whether this is acceptable or must be
   closed in this plan.
5. **`MainThreadReadsTest` covers 3 surfaces, not 6:** Settings, Notifications and BlockedHost.
   `RunsHost`, the `sub` route and `ReportScreen` are covered by code inspection plus the debug
   StrictMode diagnostic, not by the counting test. Verify §17's "four covered surfaces" reading.
6. **No `SettingsSheetReadsTest`:** `SettingsLinesTest` checks one load per entry and no reload on
   recomposition, but the sheet-close bump (`macroBump`/`mediaBump`/`browserBump` in the dismiss
   callbacks) is verified by inspection only.
7. **`ScreenRunsTest.pictureIsDecodedOncePerRunAndFrame` was not written.** `ScreenRunsSheetsTest`
   checks the player draws the picture the call site supplies; the once-per-(run, frame) decode is
   a `produceState` keyed on `(playing.id, n)` inside `RunsHost` and is verified by inspection.
8. **`PeopleDerivedTest`/`ConnectionsGroupingTest` test the pure derivations**
   (`peopleBuckets`, `accountRows`, `duplicateGroups`, `identityOf`), not the number of
   recompositions. The memoization itself is `remember(people, minute)` / `remember(state.connected)`
   and is verified by inspection.
9. **`AppIndex` cold-cache semantics:** it emits `emptyList()` then the list; the route uses
   `loading = apps.isEmpty()`, so a phone with zero launchable apps would show the spinner
   indefinitely. Low impact; flip path is a separate `loaded` flag.
10. **`ScreenRunsSheet` signature:** `loading: Boolean = false` sits **before** `onDismiss` so the
    existing trailing-lambda call sites in `ScreenSheetsShotTest` keep compiling. `ScreenRunPlayerSheet`
    deliberately has no `loading` parameter: `RunsHost` shows a spinner sheet while `steps` is null.
11. **Environment-only failures** listed under CHECKS. If the auditor's environment has `python`
    and SSH/device support, re-run the full suite; the 23 failures should change on their own.
