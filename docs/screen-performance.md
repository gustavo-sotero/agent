# Screen performance: nothing blocking while composing

The rule this file exists for: **no `PackageManager` query, file read, Binder call,
`EncryptedSharedPreferences` access or bitmap decode runs inside `remember {}` or a composable
body.** A route loads such a value off the main thread and publishes it; the screen draws what it
was handed.

The primitive is `ui/Loads.kt`: `rememberLoaded(keys) { load() }` (one load per key set, cancelled
when the keys change or the composable leaves) plus `Loads.io`, the dispatcher seam tests swap to
`Dispatchers.Unconfined`. `system/AppIndex.kt` is the process cache behind the notifications app
list (`AppIndex.apps(context): Flow<List<PhoneApp>>`).

A value that has not landed is `null`; the screen shows the spinner (lists) or the row's own
existing subtitle (settings lines), never an invented value and never an empty state that says
"nothing here" while the answer is still on its way.

## Measuring

Debug builds install a `penaltyLog`-only `StrictMode` policy in `App.onCreate`, so a regression is
visible while testing and never crashes a release build:

```bash
adb logcat -s StrictMode:*
adb shell dumpsys gfxinfo com.past9.phoneaos framestats
```

Open the route cold, then again warm. A `StrictMode` line names the call site; a frame over 32 ms
shows in `framestats`. On Robolectric, disk reads go through the host JVM, so `BlockGuard` does not
fire: the deterministic gate is the JVM suite (`LoadsTest`, `AppIndexTest`, `MainThreadReadsTest`,
`SettingsLinesTest`, `SettingsSheetReadsTest`, `ConnectionsGroupingTest`, `PeopleDerivedTest`,
`ScreenRunsSheetsTest`), and the StrictMode log is a device diagnostic. `ConnectionsGroupingTest`
and `PeopleDerivedTest` pin the derivations themselves, not a recomposition count.

## Baseline and targets

Targets to verify on a phone with 150+ launcher apps, not measurements taken here (no benchmark
module, no CI, and this work was not profiled on a device).

| Route | Blocking calls before | Target after | Proven by |
|---|---|---|---|
| `settings` | ~12 (folder walks, EncryptedSharedPreferences, ~5 `queryIntentActivities`, `PackageManager`, Binder sessions, prefs) | 0 on the main thread | `MainThreadReadsTest.settingsMakesNoSystemCallWhileComposing`; clean StrictMode log |
| `notifications` | 1 Binder call + one icon decode per app | 0 | `AppIndexTest`, `MainThreadReadsTest`; clean log |
| `recordings` | one directory listing (plus audio probes) | 0 | shot with `Loads.io = Unconfined`; clean log |
| screen runs / blocked apps | 2 `PackageManager` scans + a bitmap per frame | 0 | `ScreenRunsSheetsTest`, `MainThreadReadsTest`; clean log |
| `connections` | `O(n*m)` filters per recomposition | one grouping per state | `ConnectionsGroupingTest` |
| `people` | full list recompute per recomposition | once per minute | `PeopleDerivedTest` |
| `sub`, `report`, settings sheets | folder walk, `File.readText`, one read per sheet | 0 | `MainThreadReadsTest`; clean log |
| `memory`, `chat`, `tasks`, `home` | already off-main / remembered | keep | existing tests; clean log |

Frame targets on that phone: settings first frame under 400 ms cold and 150 ms warm; notifications
under 250 ms cold; no frame over 32 ms while scrolling the app list or the run list.

## Deferred

DAO windowing/pagination is **not** part of this work: `ChatDao.all`, `MemoryDao.all` and
`TaskDao.tasks` still read whole tables. Windowing them changes cross-row semantics (quote
resolution through `replyTo`, the new-message marker, wikilink resolution and search ranking over
the full memory set), so it needs its own plan.
