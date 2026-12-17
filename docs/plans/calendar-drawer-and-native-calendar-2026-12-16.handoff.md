# Handoff: calendar drawer and native calendar

SPEC: `docs/plans/calendar-drawer-and-native-calendar-2026-12-16.md`
BASE: `0e4c03ceee32ad0334beb8a4294e7aa24145f37f`
HEAD: `0e4c03ceee32ad0334beb8a4294e7aa24145f37f` (working tree changes are uncommitted)

## CHECKS

- Drawer closure (existing working-tree drawer work, verified not redesigned):
  - `AppRoutesTest`, `DrawerReachTest`, `DrawerScrollTest`, `ShellTest` -> BUILD SUCCESSFUL.
  - `python -X utf8 scripts/check-translations.py` -> all 54 locale folders checked, 0 problems.
  - `python scripts/test_check_translations.py` -> 28 tests OK.
- Calendar model and UI:
  - `CalendarPlanTest`, `CalendarHabitsPrefTest`, `CalendarBehaviourTest`, `CalendarAgendaTest`, `CalendarWeekTest`, `CalendarSwipeTest`, `TargetSizeTest`, `CalendarShotsTest` -> BUILD SUCCESSFUL.
  - Screenshots recorded under `app/build/design/`: `calendar-month-{light,dark}.png`, `calendar-week-{light,dark}.png`, `calendar-habits-{light,dark}.png` (1170x2532 each, six distinct hashes).
- Native calendar read:
  - `WakesCalendarReadTest`, `TimeToolsTest` -> BUILD SUCCESSFUL.
  - `CalendarReadToolTest` -> BUILD SUCCESSFUL.
- Self-knowledge / prompt gates:
  - `PromptCoverageTest`, `AppKnowledgeTest`, `SettingsGuideTest`, `LanguageGuardTest` -> BUILD SUCCESSFUL after shortening `calendar_app` copy and making the `ToolSpec("calendar_read", ...)` call positional for the scanner.
  - `AppKnowledge.block(MAIN).length` = 5987 chars (< 6000); `SettingsGuideTest` still 43 rows / 13 sections.
  - Added `PromptCoverageTest.theNativeCalendarRuleIsInEveryPrompt` asserting main/helper/routine prompts carry the native-first rule; PASS.
- Full-suite regressions fixed:
  - `DesignTokensTest` (Calendar chip radius 4dp -> token 8dp) PASS.
  - `LentToolsTest` (`calendar_read` added to `DeviceTools.PHONE_ONLY`) PASS.
- Build: `:app:assembleDebug` -> EXIT=0, BUILD SUCCESSFUL; `app/build/outputs/apk/debug/app-debug.apk` exists.
- Full suite: `:app:testDebugUnitTest` -> EXIT=1, 4753 tests completed, 15 failed, 10 skipped (8m55s). All 15 failures are the documented Windows baseline classes: `HandoffTest` (3), `MachinesTest` (4), `RuntimePacksTest` (1), `ScreenSessionTest` (7). No new failing class.
- Emulator device validation (Android SDK): `adb.exe` at `C:\Users\gusta\AppData\Local\Android\Sdk\platform-tools\adb.exe`; AVD `Medium_Phone_API_37.0` booted headless (`emulator-5554`), APK installed (`adb install -r`), app launched (`am start -n com.past9.phoneaos/.MainActivity`). Drawer -> YOUR DAY -> Calendar opened the new screen on device: English locale, December 2026, 42 day cells (6 rows, Nov 30–Jan 10), controls Week/Previous/Today/Next and Habits chip, selected-day title `Wednesday, December 16 · Today`, actions `Add on Dec 16` and `Plan this day`; device screenshot saved to `C:\Users\gusta\AppData\Local\Temp\opencode\calendar-device.png`.
- Gradle note: repo has `gradlew` but no `gradlew.bat`; tests/build were run on Windows with `C:\Users\gusta\.gradle\wrapper\dists\gradle-9.3.1-bin\23ovyewtku6u96viwx3xl3oks\gradle-9.3.1\bin\gradle.bat` (Gradle 9.3.1). Emulator was stopped with `adb emu kill` after validation.

## TOUCHED

Created:
- `app/src/main/java/com/past9/phoneaos/tools/CalendarTools.kt`
- `app/src/test/java/com/past9/phoneaos/CalendarHabitsPrefTest.kt`
- `app/src/test/java/com/past9/phoneaos/CalendarReadToolTest.kt`
- `app/src/test/java/com/past9/phoneaos/WakesCalendarReadTest.kt`
- `docs/plans/calendar-drawer-and-native-calendar-2026-12-16.handoff.md`

Modified:
- `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
- `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt`
- `app/src/main/java/com/past9/phoneaos/agent/AppKnowledge.kt`
- `app/src/main/java/com/past9/phoneaos/calendar/CalendarPlan.kt`
- `app/src/main/java/com/past9/phoneaos/data/Settings.kt`
- `app/src/main/java/com/past9/phoneaos/remote/DeviceTools.kt`
- `app/src/main/java/com/past9/phoneaos/triggers/Wakes.kt`
- `app/src/main/java/com/past9/phoneaos/ui/screens/Calendar.kt`
- `app/src/main/res/values/strings_screens.xml` and all 54 `app/src/main/res/values-*/strings_screens.xml` (added `calendar_add_on`)
- `app/src/test/java/com/past9/phoneaos/AppKnowledgeTest.kt`
- `app/src/test/java/com/past9/phoneaos/CalendarAgendaTest.kt`
- `app/src/test/java/com/past9/phoneaos/CalendarBehaviourTest.kt`
- `app/src/test/java/com/past9/phoneaos/CalendarShotsTest.kt`
- `app/src/test/java/com/past9/phoneaos/CalendarWeekTest.kt`
- `app/src/test/java/com/past9/phoneaos/PromptCoverageTest.kt`
- `app/src/test/java/com/past9/phoneaos/TargetSizeTest.kt`
- `app/src/test/java/com/past9/phoneaos/calendar/CalendarPlanTest.kt`
- `docs/features.md`

Not touched by this work (pre-existing owner edits in the dirty tree): `TODO.md`, `docs/todo-archive.md`; `docs/plans/calendar-drawer-and-native-calendar-2026-12-16.md` was pre-existing from planning. No commit was made.

## GAPS

- Live agent tool-call device validation was not run: the emulator has no configured provider API key (no `DEEPSEEK_KEY`/`OPENCODE_KEY`/other provider key in the environment; onboarding asks for an API key/subscription). Therefore the natural-question checks (`calendar_read` invoked instead of `apps_run`/`COMPOSIO_*`, all-day holiday in a real subscribed calendar, permission-denied/provider-failure/empty-window behavior on device) remain manual/still-to-do checks. Provider-level behavior is covered by `WakesCalendarReadTest` and `CalendarReadToolTest` with Robolectric/provider fakes.
- Calendar UI was validated on emulator via uiautomator bounds/text and a device screenshot; Roborazzi light/dark PNGs were checked for presence, dimensions and distinct hashes, not manually visually reviewed for overlap/contrast/overflow.
- Cold-session `analyze-implementation` audit was not run; this handoff is the input for it. The implementation session's own checks are not a substitute for that independent pass.
- Full `testDebugUnitTest` exits nonzero only on the documented Windows baseline (15 failures in `HandoffTest`, `MachinesTest`, `RuntimePacksTest`, `ScreenSessionTest`); treat any additional failing class as a regression.
