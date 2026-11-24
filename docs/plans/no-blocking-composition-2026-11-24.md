# Plan: Nothing blocking on the main thread in composition (backlog 9.3)

- **Status:** IMPLEMENTED (2026-11-24) — cold audit handoff in `no-blocking-composition-2026-11-24.handoff.md`
- **Date:** 2026-11-24
- **Scope:** the load path of every route that today touches `PackageManager`, the disk, Binder IPC, `EncryptedSharedPreferences` or a bitmap decoder while composing, plus the per-recomposition filtering in `Connections`, `People` and `Notifications`. Touches `MainActivity.kt` (settings, notifications, `sub`, chat and files routes), `ui/screens/Settings.kt`, `ui/screens/ScreenRunsSheets.kt`, `ui/screens/Recordings.kt`, `ui/screens/Connections.kt`, `ui/screens/People.kt`, `ui/screens/Notifications.kt`, `ui/screens/Memory.kt`, `ui/screens/Report.kt`, `remote/LiveCardsUi.kt`, the settings sheets (`MacroSheet.kt`, `AssistantSheet.kt`, `Reliability.kt`, `handoff/HandoffSheet.kt`), `system/AppIndex.kt`, a new `ui/Loads.kt`, `App.kt` (debug-only StrictMode) and new tests. No Room schema change, no new dependency, no visible behaviour change.

## Decisions to veto

| # | Decision | Flip it by |
|---|---|---|
| D1 | Scope is main-thread blocking only. DAO windowing/pagination (`data/Db.kt:150`, `:174`, `:186`) is **not** in this plan. | Add the deferred step in section 15 ("Deferred: DAO windows") as section 14 step 11 and extend section 17 with its criteria. |
| D2 | A line that is still loading shows the **existing** subtitle string; no skeleton string is added. | Replace the fallback in step 4 with a new `settings_loading` string added to `res/values/strings*.xml` **and** the ~55 `values-*` locales, update the shots, run `python scripts/check-translations.py`. |
| D3 | `AppIndex` keeps its process cache and explicit `invalidate()`; no `PACKAGE_ADDED` receiver in this plan. | Add a `BroadcastReceiver` in `system/AppIndex.kt` calling `invalidate()`, registered in `App.onCreate` (`App.kt:159`), with a test that an install invalidates the cache. |
| D4 | `People`'s derived lists are keyed on the minute (`now / 60_000`), so the "quiet" bucket refreshes at most once a minute. | Pass a 5 s ticker (`produceState` + `delay(5_000)`, the pattern at `ui/screens/Chat.kt:638`) instead of the minute key. |

## Review Focus

The ways this change goes wrong, each with the test that catches it.

| Way it goes wrong | Caught by |
|---|---|
| The "off-main" loader still runs synchronously: `remember` key is unstable, so it re-runs on every recomposition (a loop, worse than before). | `LoadsTest.rememberLoadedRunsOncePerKey` and `LoadsTest.unstableKeyIsNotRetriggeredByRecomposition`. |
| The loader runs off the main thread but the first frame still blocks, because the *call site* kept the blocking call and only wrapped a copy. | `MainThreadReadsTest` (counting `PackageManager` behind `LocalContext`) for the runs sheets, the media line and the macro line: zero calls during composition, at least one after idle. |
| A line that used to refresh when its sheet closed now stays stale (today's `remember(mediaSheet)` / `remember(browserSheet)` behaviour at `ui/screens/Settings.kt:206` and `:225`). | `SettingsLinesTest.sheetCloseReloadsItsLine` for media, browser and macro. |
| The automation token is generated on a background thread but *twice*, so the token a macro just copied stops working. | `AutomationInfoTest.tokenIsLoadedOncePerEntry` (counter on a fake token source; the route must read it once per entry and once per rotate). |
| Screens start empty and the 33 Roborazzi baselines silently change. | `RecordingsScreen`/`NotificationsScreen`/`SettingsScreen` shot tests, run with `Loads.io = Dispatchers.Unconfined` so they render the loaded state (`roborazzi.test.record=true`). |
| The run player decodes a JPEG per frame of a scroll (`ui/screens/ScreenRunsSheets.kt:270`), and the decode moves off-main but stays per-composition. | `ScreenRunsTest.pictureIsDecodedOncePerRunAndFrame`. |
| Hoisting the grouping in `Connections` changes which accounts show as copies (`duplicateGroups`, `accountRows`). | `ConnectionsGroupingTest` (dupes, copies folded, `mine` per toolkit) over a fixed state. |
| `People`'s minute key recomputes the whole list on every recomposition because `now` is a default argument, not a state. | `PeopleDerivedTest` (recompose without time passing: one computation; cross a minute boundary: one more). |
| The test dispatcher override leaks and makes later tests flaky. | `LoadsTest.ioIsReset` (asserts the default after each test) plus `@After` in the base. |

## Global Constraints

Every step inherits these verbatim.

- **No visible literal in Kotlin.** Every user-visible string comes from `res/values*/strings_*.xml` (~55 locales). After any string change: `python scripts/check-translations.py` (Windows `python`, not `python3`) must exit 0, and `%1$s`/`%d`/HTML tags/escaped apostrophes must be preserved.
- **`targetSdk = 28` is deliberate** (Termux route for downloaded runtimes). Do not raise it, do not "fix" the expired-SDK lint.
- **`DesignTokensTest` forbids** `ModalBottomSheet`, `AlertDialog`, `Toast` and stock `OutlinedTextField` outside `ui/Sheets.kt`. Use `AppSheet`, `ConfirmSheet`, `AppTextField`, `SheetField`.
- **Touch targets:** 48 dp minimum; every `items()` keeps a stable `key`; drafts in sheets use `rememberSaveable`.
- **No new dependency.** Coil is already wired (`coil.compose` at `ui/screens/Connections.kt:284`, `ui/screens/Notifications.kt:77`); `App.newImageLoader()` (`App.kt:172`) already decodes SVGs.
- **No `PackageManager`, disk, network, `EncryptedSharedPreferences` or bitmap decode inside `remember {}` or a composable body.** That is the rule this plan enforces; the enforcement lives in `ui/Loads.kt`.
- **The route string `"chat"`** stays a literal string and stays the start destination (`system/ChatOnScreen.kt:24`, read by `triggers/Reminders.kt:190,281`, `triggers/ReminderRingService.kt:69`, `system/Phone.kt:67`, `remote/RemoteSession.kt:957`).
- **Roborazzi:** `roborazzi.test.record=true` is already set; a green run that recorded nothing is not evidence. New or changed shots must be regenerated and inspected in light and dark.
- **Done means:** `./gradlew testDebugUnitTest` green **and** `python scripts/check-translations.py` exit 0 **and** the diff reviewed. There is no CI.

## 1. Context

The app is a Compose single-activity shell whose routes are built in `MainActivity.kt` (`NavHost(nav, startDestination = "chat")` at `:604`). The shell and the Tasks gestures were delivered in `docs/plans/shell-navigation-feedback-tasks-2026-11-23.md`; that plan deliberately deferred this item ("the DAO-cursor paging belongs to 9.3's data work", and section 2 Non-Goals).

Backlog item 9.3 (`TODO.md:730-751`) states the problem as evidence, and the evidence is still true in the working tree, with drift in line numbers:

| Route / surface | Blocking work in composition | Evidence (working tree) |
|---|---|---|
| `settings` | `sub.info()` walks the runtime folder | `MainActivity.kt:911` -> `runtime/SubscriptionRuntime.kt:92-100`, `sizeBytes()` at `:90`, `installed` at `:72` |
| `settings` | `automationToken()` reads (and on first call writes) `EncryptedSharedPreferences` | `MainActivity.kt:976` -> `data/Settings.kt:256`, `:248-250` |
| `settings` | ~40-lambda `SettingsActions` plus `AutomationInfo` rebuilt every recomposition | `MainActivity.kt:912-979` |
| `settings` | `MacroRulesUi.allowedLine` runs `queryIntentActivities` (up to 4x) | `ui/screens/Settings.kt:203` -> `ui/screens/MacroSheet.kt:27` |
| `settings` | media line: `AndroidMediaDeps.sessions()` (Binder) + `deps.installed()` (`PackageManager`) | `ui/screens/Settings.kt:206` -> `MainActivity.kt:948-952` |
| `settings` | `Background.check(ctx)` + `problems(...)` | `ui/screens/Settings.kt:179` |
| `settings` | `HandoffStore.peek(ctx)` (`getSharedPreferences`) | `ui/screens/Settings.kt:183` -> `handoff/Handoff.kt:45` |
| `settings` | `Screens.on(ctx)` (`App.graph(ctx).settings.extra`, a SharedPreferences read under `extra`) | `ui/screens/Settings.kt:212` -> `screen/Screens.kt:87` |
| `settings` | `actions.browser.origins()` | `ui/screens/Settings.kt:225` |
| `settings` | `AssistRole.held(ctx)` (`RoleManager` IPC) | `ui/screens/Settings.kt:168` |
| `settings` | `AppLocale.machineLine(ctx, tag)` per language row | `ui/screens/Settings.kt:251` -> `system/AppLocale.kt:84` |
| `notifications` | `remember(backEntry)` re-reads the listener packages on every back-stack change | `MainActivity.kt:638` |
| `notifications` | `apps.filter{}.sortedWith{}` in the composition body, every recomposition | `ui/screens/Notifications.kt:72` |
| `recordings` | `folder.list()` on the first composition (disk) | `ui/screens/Recordings.kt:84` |
| screen runs | `runs.list()`, `runs.steps()`, `BitmapFactory.decodeFile`, `InstalledApps(context).everything()` (`PackageManager`), `Screens.config`/`blockAdded` | `ui/screens/ScreenRunsSheets.kt:262`, `:269`, `:270`, `:274`, `:294`, `:296` |
| `connections` | `rlist`/`list` filtered in the body; `state.connected.filter{}` inside every item (`O(n*m)`); `duplicateGroups`/`accountRows` recomputed | `ui/screens/Connections.kt:192`, `:194-195`, `:203-205`, `:181`, `:184`, `:224`, `:234`, `:236-238` |
| `people` | `now = System.currentTimeMillis()` default argument makes `remember(people, now)` recompute on every recomposition; filter and sort run again right after | `ui/screens/People.kt:46`, `:48-50` |
| `sub` (runtime setup) | `sub.info()` walks the runtime folder on entry **and** after every install/delete/repair | `MainActivity.kt:1083`, `:1099-1103` |
| `report` | `File(path).readText()` inside `remember(path)` (disk) | `ui/screens/Report.kt:24-25` |
| `chat` | `NeedStore.of(applicationContext)` inside `remember` (SharedPreferences) | `MainActivity.kt:552` |
| files route | `phoneFilesAllowed()` inside `remember(resumed)` | `MainActivity.kt:824` |
| live cards | `getSharedPreferences` inside `remember` | `remote/LiveCardsUi.kt:98` |
| settings sheets | each sheet re-reads its own source in `remember`: allowlist, assist role, background checks, handoff | `ui/screens/MacroSheet.kt:53`, `ui/screens/AssistantSheet.kt:45`, `ui/screens/Reliability.kt:44`, `handoff/HandoffSheet.kt:42` |
| `memory` | pinned/rest split recomputed inside the `LazyColumn` scope | `ui/screens/Memory.kt:135` |
| `settings` | `WakeWord.store(LocalContext.current)` rebuilt on every recomposition | `ui/screens/Settings.kt:189` |

Already correct in the working tree, and to be kept:

- `Memory` derives `kinds`/`unsorted`/`filtered` with `remember(memories, kind, unsortedOnly)` and ranks search off-main in a `LaunchedEffect` (`ui/screens/Memory.kt:95-107`).
- `Chat` windows the drawing at `CHAT_PAGE = 120` and remembers grouping (`ui/screens/Chat.kt:154`, `:243`, `:251`).
- `AppIndex` already exists and is already off-main (`system/AppIndex.kt`: `@Volatile` cache, `withContext(Dispatchers.IO)`), consumed by `produceState` in the notifications route (`MainActivity.kt:635-637`).
- `Recordings` re-reads the folder only while `RESUMED` (`ui/screens/Recordings.kt:88-89`).

Two facts that shape the design:

1. **Room DAO flows are not composition work.** `Flow` DAO methods (`data/Db.kt:140`, `:150`, `:174`, `:186`) are collected with `collectAsStateWithLifecycle` (`MainActivity.kt:233`, `:265`, `:267`, `:294`), and the query runs on Room's query executor, not the UI thread. What is left there is memory growth, not a blocked frame — hence the deferral (D1).
2. **`Settings.automationToken()` is documented as safe off the main thread** (`data/Settings.kt:252-256`) and caches after the first call, so moving it is safe and changes no value.

## 2. Goal and Non-Goals

**Goal.** From the first composition to the first frame, no route performs `PackageManager` queries, file IO, Binder IPC, `EncryptedSharedPreferences` access or bitmap decoding on the main thread; and no screen repeats a filter, sort or grouping inside the composition body or inside an `items()` lambda when its inputs did not change.

**Non-goals.**

- No change to what any screen shows. Same rows, same order, same words. The only visible difference is a spinner on screens that used to freeze.
- No Room schema change, no new table, no new query.
- No DAO pagination or windowing. Deferred with reason and flip path (D1); the cross-row semantics that make it expensive today are `Chat.quotedFor` resolving `replyTo` through the whole list (`ui/screens/Chat.kt:130-139`), `NewBelow.countNewMessages` against `readMark` (`:324`), and `Recall.rank` over every memory page (`ui/screens/Memory.kt:105`).
- No new screen, no new sheet, no redesign; the shell work is done.
- No new permission, no WorkManager job, no background service.
- No profiling library, no benchmark module (there is none: no CI, one instrumented test).

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|---|---|---|---|
| 1 | Scope stops at main-thread blocking; DAO windows are a separate plan. | default — vetoable (D1) | Window `chat_items`/`memories`/`tasks` now, with a `before` cursor and "load more" on every list. | Windowing chat changes quote/new-marker/search semantics (`ui/screens/Chat.kt:130-139`, `:324`); memory windowing breaks `[[wikilink]]` resolution against the full set (`ui/screens/Memory.kt:138-141`). Each needs its own product call; shipping them inside a perf plan hides regressions behind a scroll. |
| 2 | One loading primitive, `ui/Loads.kt` (`rememberLoaded`), used by every route that needs a value it cannot compute. | judgment (internal shape) | `produceState` written inline at each of ~10 call sites; a per-screen `ViewModel`; a global `StateFlow` registry. | The repo has no ViewModel layer and one `produceState` today (`MainActivity.kt:635`, `ui/screens/Chat.kt:638`). A single helper is one place to test, one place to swap the dispatcher in tests, and it keeps screens pure. |
| 3 | Screens receive plain data; the **route** loads it. `SettingsScreen`, `NotificationsScreen` and `RunsHost`'s children stop calling context services. | judgment (internal shape) | Keep loading inside each screen behind `rememberLoaded`. | A screen that cannot touch the system is provably non-blocking in a Robolectric test, and the Roborazzi shots keep passing data directly (`AuditShotsTest.kt:315`, `ScreensTest.kt:215`). |
| 4 | `AppIndex` exposes `Flow<List<PhoneApp>>` over a process cache, and keeps `suspend launcherApps`. | evidence `system/AppIndex.kt` (cache + IO already there), TODO 9.3 design ("`Flow<List<PhoneApp>>` com cache em memória") | Keep `produceState` at the call site. | One cache for every future consumer (9.8 smart inbox also lists apps), a stable `StateFlow` value so recomposition does not re-emit, and no per-route scan. |
| 5 | While a line loads, it shows its existing subtitle; no skeleton text. | default — vetoable (D2) | New `settings_loading` string across ~55 locales; shimmer placeholder. | Zero translation work for a sub-200 ms window, and the subtitle is already the honest description of the row. |
| 6 | `SettingsActions` and its sub-action objects are built once per entry with `remember`, keyed only on what the route owns (`g`, `nav`, `language`, `linkedLine`). The automation token and allowed flag travel in `AutomationInfo`; the sheet counters stay inside the screen. | evidence `MainActivity.kt:912-979`, `ui/screens/Settings.kt:109-113` | `remember(g)` for everything and pass volatile bits as separate parameters. | The lambdas capture `g` and `nav` only. `automationAllowedNow`/`automationTokenNow` are screen state and cannot be route keys; the two volatile strings are already read outside. This removes ~40 allocations per recomposition without changing the data class. |
| 7 | Refresh-on-sheet-close stays, expressed as an explicit counter bumped in each sheet's dismiss callback. | evidence `ui/screens/Settings.kt:204`, `:224` ("Read again each time the sheet closes") | Drop the refresh and re-read only on entry; observe Settings as a Flow. | The current behaviour is intentional and user-visible: flip a switch in the media sheet and the line must say so when it closes. A counter is the smallest thing that preserves it. |
| 8 | `remember(backEntry)` at `MainActivity.kt:638` becomes a remembered loader keyed on route entry, not on the back-stack object. | evidence `MainActivity.kt:638` | Leave it: the call is cheap. | `getEnabledListenerPackages` is a Binder call; entering the route is the only event that can change the answer, and `backEntry` changes for unrelated reasons (it is the one-shot pattern the backlog flags). |
| 9 | `AutomationInfo` is loaded off-main once per entry and refreshed by the rotate action; the token is never read in the composition body. | evidence `data/Settings.kt:248-259` | Read the token lazily in the sheet only. | The sheet shows the token and its QR/plain text on open, so the value has to exist by then; one off-main read serves both. |
| 10 | `Connections` groups once per state into `Map<toolkitSlug, List<Connection>>`, and remembers the filtered lists. | evidence `ui/screens/Connections.kt:192-238` | Keep per-item filtering but add `derivedStateOf`. | `derivedStateOf` still recomputes per reader; the map is computed once per `state.connected` change and read O(1) per item. |
| 11 | `People`'s `now` is a minute-bucketed key, not the current time on each call. | default — vetoable (D4) | `produceState` ticker every 5 s; compute inside `derivedStateOf`. | The quiet threshold is in days (`QUIET_DAYS`); recomputing 20 rows for every frame buys nothing. |
| 12 | `Recordings` keeps its 1.5 s RESUMED ticker and gains only an off-main first read. | evidence `ui/screens/Recordings.kt:88-89` | Poll from a service; observe the folder with a `FileObserver`. | The ticker is already lifecycle-bounded and cheap; `FileObserver` is a new mechanism with its own lifetime bugs. |
| 13 | Test gate is deterministic seam tests; StrictMode is a debug-only diagnostic, not a test. | judgment, with reason | Make `StrictMode.detectDiskReads` the gate. | On Robolectric disk reads go through the host JVM's `java.io`, so `BlockGuard` never fires: a StrictMode disk gate would be green and meaningless. `noteSlowCall`/`penaltyListener` do work, so the diagnostic stays useful on device. |
| 14 | `SettingsActions.linkedLine`'s English default becomes `""`, and the screen falls back to `settings_linked_sub`. | evidence `ui/screens/Settings.kt:71` (visible literal, decision 15 of the backlog) | Leave the default. | It is the only visible literal in that data class, it is what the shots render, and this plan already touches the file. |
| 15 | Shipping state: one plan, ten steps, no feature flag. | judgment | Split into "screens" and "settings" plans. | Every step is independent and reversible; a flag would double the paths in tests for no gain. |

## 4. Architecture

Loading moves from "inside the composable" to "the route publishes, the screen draws".

```mermaid
flowchart LR
    subgraph Route["MainActivity route (composition-scoped)"]
        A["rememberLoaded(keys) { withContext(Loads.io) { ... } }"]
        B["AppIndex.apps(ctx): Flow&lt;List&lt;PhoneApp&gt;&gt;"]
    end
    subgraph Loaders["Off-main sources"]
        C["sub.info() / RuntimePacks"]
        D["Settings.automationToken / automationAllowed"]
        E["Background.check + problems"]
        F["MacroRulesUi.allowedLine"]
        G["MediaAppsActions.rows (sessions + PackageManager)"]
        H["HandoffStore.peek / Screens.on / IsolatedOrigins"]
        I["ScreenRuns.list/steps/picture + BitmapFactory"]
        J["InstalledApps.everything()"]
        K["Dictations.list()"]
    end
    subgraph Screen["Screen (pure)"]
        L["SettingsScreen(s, runtime?, actions, automation, lines, loaders)"]
        M["NotificationsScreen(access, apps, allowed, recent, actions, loading)"]
        N["RunsHost -> ScreenRunsSheet(list, ...)"]
        O["RecordingsScreen -> rows from loader"]
    end
    A --> C & D & E & F & G & H & I & J & K
    B --> M
    A --> L & N & O
```

Rules the diagram encodes:

- A `rememberLoaded` value is `null` until the first load lands, and is replaced whenever its keys change. Keys are the only things that can change it: a sheet closing (counter), a rotate (counter), the route being entered.
- A screen never receives a `Context` it must call. `RunsHost`/`BlockedHost` keep their `Context` for the *actions* (the loaders they call), not for the composition body.
- `Loads.io` is a `@VisibleForTesting` dispatcher: `Dispatchers.IO` in the app, `Dispatchers.Unconfined` in tests so a shot renders the loaded state synchronously.

## 5. Contracts

New file `app/src/main/java/com/past9/phoneaos/ui/Loads.kt`:

```kotlin
package com.past9.phoneaos.ui

/** Where [rememberLoaded] runs its work. Tests set this to Dispatchers.Unconfined so a shot renders the loaded state. */
object Loads {
    @Volatile var io: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO
}

/**
 * [load] once per set of [keys], off the main thread; [initial] until it lands.
 * Keys are the only inputs: a recomposition with the same keys does not start another load.
 */
@androidx.compose.runtime.Composable
fun <T : Any> rememberLoaded(vararg keys: Any?, initial: T? = null, load: suspend () -> T): T? =
    androidx.compose.runtime.produceState<T?>(initial, *keys) {
        value = kotlinx.coroutines.withContext(Loads.io) { load() }
    }
```

`system/AppIndex.kt` (extend, keep the existing surface):

```kotlin
object AppIndex {
    /** Uncached one-shot, what the notifications route used to await. */
    suspend fun launcherApps(context: Context): List<PhoneApp>
    /** Cached; emits once per process (or after [invalidate]). Never does work on the caller's thread. */
    fun apps(context: Context): Flow<List<PhoneApp>>
    fun invalidate()
}
```

`ui/screens/Settings.kt` (screen becomes pure):

```kotlin
/** Values the route loads once, on entry. null = still loading, drawn as the row's own subtitle. */
data class SettingsLines(
    val handoff: String? = null,
    /** null = loading (the row draws no second line), empty = all set. */
    val problems: List<String>? = null,
    /** null = loading; the background-screen switch renders off and disabled until it lands. */
    val screensOn: Boolean? = null,
    /** null = loading; the assistant row renders off. */
    val assistantHeld: Boolean? = null,
    /** Tag -> its one-line machine-support note. A missing tag draws "" (as today). */
    val languageLines: Map<String, String> = emptyMap(),
)

/**
 * Values the screen loads itself, because the key that refreshes them is the screen's own sheet state
 * (a sheet closing, `ui/screens/Settings.kt:204`, `:224`). Each runs inside [rememberLoaded], so off the main thread.
 */
class SettingsLoaders(
    val macro: suspend () -> String,
    val media: suspend () -> String,
    val browser: suspend () -> String,
)

@Composable
fun SettingsScreen(
    s: AgentSettings,
    runtime: RuntimeInfo?,          // was non-null; null = loading
    version: String,
    actions: SettingsActions,
    automation: AutomationInfo = AutomationInfo(),
    lines: SettingsLines = SettingsLines(),
    // Defaulted so the existing shot tests keep compiling and render empty lines.
    loaders: SettingsLoaders = SettingsLoaders(macro = { "" }, media = { "" }, browser = { "" }),
)
```

`ui/screens/Notifications.kt`:

```kotlin
fun NotificationsScreen(
    access: Boolean,
    apps: List<PhoneApp>,           // unchanged, tests keep passing a list
    allowed: Set<String>,
    recent: List<NotificationRow>,
    actions: NotificationsActions,
    loading: Boolean = false,       // draws the app-list spinner in place of the rows
)
```

`ui/screens/Recordings.kt` keeps its public signature (`RecordingsScreen(boxKey, onBack)`); only the internal state changes (`List<SavedDictation>?` where `null` = first read in flight).

No other public signature changes. `SettingsActions`, `AutomationInfo`, `MacroActions`, `MediaAppsActions`, `BrowserSettingsActions`, `RoutingActions`, `VoiceActions` and `NotificationsActions` keep their fields; only `SettingsActions.linkedLine`'s default changes to `""` (decision 14).

## 6. Data Flow

Settings entry, today: composition -> `sub.info()` (folder walk) -> `automationToken()` (EncryptedSharedPreferences) -> 40 lambda allocations -> `SettingsScreen` body -> media scan + intents scan + prefs reads -> frame.

After:

1. Route composes: `val refresh by remember { mutableIntStateOf(0) }`, `val info = rememberLoaded(refresh) { sub.info() }`, `val auto = rememberLoaded(refresh, tokenBump) { AutomationInfo(...) }`, `val lines = SettingsLines(handoff = rememberLoaded(...), ...)`.
2. First frame draws the screen with `runtime = null`, `lines = SettingsLines()`: every affected row shows its subtitle, the background-screen switch is off and disabled.
3. Off-main loads complete and publish state -> recomposition with real values -> rows fill in. No main-thread IO in either frame.
4. User opens the media sheet, changes the default, dismisses: the dismiss callback bumps `mediaBump`; the `rememberLoaded(mediaBump)` for that line re-runs off-main; the line updates on arrival.
5. `onDeleteRuntime` (`MainActivity.kt:917`) no longer calls `sub.info()` synchronously; it deletes, then bumps `refresh`.

Notifications entry, after: `val apps by AppIndex.apps(this).collectAsStateWithLifecycle(emptyList())`; `val access = rememberLoaded(entry) { NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName) } ?: false`; the screen filters once per `(apps, query, allowed)`.

Recordings entry, after: `var rows by remember { mutableStateOf<List<SavedDictation>?>(null) }` plus `LaunchedEffect(life) { repeatOnLifecycle(RESUMED) { while (true) { rows = withContext(Loads.io) { folder.list() }; delay(1_500) } } }`; `null` draws the spinner, `emptyList()` draws the existing empty state.

## 7. Integrations and Dependencies

- **Room 2.7.0**: untouched; no DAO edit in this plan (`data/Db.kt` stays as is).
- **Coil 2.7.0**: already used for app icons and logos; no change needed beyond `AppIndex` handing the same `Drawable?` (`ui/screens/Notifications.kt:77`).
- **AndroidX WebKit / Shizuku / MediaSession**: reached only through the existing action objects (`MediaAppsActions.rows`, `Screens.session`), never from the composition body.
- **Robolectric 4.16.1 / Roborazzi 1.75.0 / compose-ui-test**: the test gate. `Loads.io` is the only test seam.
- **Kotlinx coroutines 1.10.2**: `produceState`, `withContext`, `repeatOnLifecycle` already in use.
- No new Gradle dependency, no version bump, no manifest change.

## 8. Business Rules

1. **A row's line is never invented while loading.** The subtitle is the honest placeholder; a value is shown only once loaded.
2. **Refreshing a line follows the sheet that changed it, never a timer.**
3. **A setting changed in a sheet is visible in the row when the sheet closes** (today's comment at `ui/screens/Settings.kt:204`, `:224` is a requirement, not a note).
4. **The automation token is stable** across recompositions and entries; only the explicit "new token" action changes it (`data/Settings.kt:259`).
5. **The background-screen switch keeps its off-by-default rule** (`ui/screens/Settings.kt:213`): while its state is loading it is off and not interactive, never optimistically on.
6. **Notifications keep their order**: allowed apps first, then alphabetical by label (`ui/screens/Notifications.kt:72`).
7. **Recordings keep newest-first and the 1.5 s refresh only while the screen is in front** (`ui/screens/Recordings.kt:86-89`).
8. **No screen shows an empty state while its data is still loading**; it shows the spinner.
9. **A failed load shows the same thing as "nothing there"** (empty list / subtitle), never a crash and never a stack trace in the UI. There is no retry button; leaving and re-entering the route retries (the `rememberLoaded` key is the entry).

## 9. Error Handling

- `rememberLoaded` wraps nothing: each `load` is responsible for its own `runCatching`, as the call sites do today (`runCatching { ... }.getOrDefault(...)`).
- `sub.info()` is already total (`runtime/SubscriptionRuntime.kt:92-100` returns strings; `sizeBytes()` returns 0 for a missing dir) — no change.
- `AppIndex.launcherApps` keeps its total behaviour: a `PackageManager` failure yields an empty list, which the screen renders as "no apps", not as an error card.
- `ScreenRuns.list()/steps()` return `emptyList()` for an unreadable folder (`screen/ScreenRuns.kt:75`, `:81`); the player sheet keeps its existing empty rendering.
- `InstalledApps.everything()` is wrapped in `runCatching` at the call site (new), falling back to `emptyList()`; a phone without the launcher intent yields the same list.
- `BitmapFactory.decodeFile` stays in `runCatching { ... }.getOrNull()` (as at `ui/screens/Chat.kt:821`) and returns `null` -> the frame is skipped, not a crash.
- A cancelled load (route left mid-flight) is silent: `produceState` cancels the coroutine; `CancellationException` must not be caught by the call-site `runCatching`. Call sites use `runCatching { ... }` **inside** the `withContext(Loads.io)` block only for the specific call, never around the whole block with `CancellationException` swallowed.
- No new user-facing error strings: this plan introduces no new failure mode that is visible.

## 10. Security

- **Automation token.** Today it is read (and on first use generated and persisted) from the composition thread (`MainActivity.kt:976` -> `data/Settings.kt:248-256`). Moving it off-main removes a UI-thread write to `EncryptedSharedPreferences`; the token itself, its lifetime and its rotation rule do not change. The token is never logged, never shown outside its sheet, and stays per-install.
- **Package visibility.** `AppIndex` reads launcher activities through the existing manifest queries; no new query is added, and the result stays inside the app (it already feeds the notifications allow-list).
- **Notification listener access.** `getEnabledListenerPackages` is read the same number of times per entry, just not on the main thread; the result drives which apps can be read, unchanged.
- **No new permission, no exported component, no network call.** `Screens.on`/`HandoffStore.peek` read app-private preferences.
- **Screen-run pictures** are app-private files (`filesDir/screen-runs`); decoding moves off-main, the path validation (`safe(id)`, `screen/ScreenRuns.kt:75-83`) is unchanged.

## 11. Performance

Baseline and targets for the routes this plan touches. Measurement is manual and repeatable: cold start, then open the route with `adb logcat -s StrictMode:*` running (the debug StrictMode from step 8) and `adb shell dumpsys gfxinfo com.past9.phoneaos framestats`.

| Route | Blocking calls before (estimate) | Target after | How it is proven |
|---|---|---|---|
| `settings` | ~12 (3 folder walks, 1 EncryptedSharedPreferences, ~5 `queryIntentActivities`, 2 `PackageManager`, 1 Binder sessions, 2 prefs) | 0 on the main thread | `MainThreadReadsTest.settingsMakesNoSystemCallWhileComposing`; StrictMode log empty |
| `notifications` | 1 Binder + n icons (`getApplicationIcon(...).toBitmap`) | 0 | `MainThreadReadsTest.notificationsMakesNoSystemCallWhileComposing` |
| `recordings` | 1 directory listing (plus audio file probes) | 0 | StrictMode log empty; `RecordingsScreen` shot with `Loads.io = Unconfined` |
| screen runs / blocked | 2 `PackageManager` scans + n bitmap decodes | 0 | `MainThreadReadsTest.runsHostMakesNoSystemCallWhileComposing`, `blockedHostMakesNoSystemCallWhileComposing` |
| `connections` | `O(n*m)` filters per recomposition, n <= 150 | one grouping per state | `ConnectionsGroupingTest` |
| `people` | full list recompute per recomposition | once per minute | `PeopleDerivedTest` |
| `sub` / `report` / settings sheets | folder walk (`sub.info`), `File.readText`, and one read per sheet (allowlist, assist role, background checks, handoff) | 0 | `MainThreadReadsTest` extended to `sub` and `report`; StrictMode log empty |
| `memory`, `chat`, `tasks`, `home` | already off-main / remembered (`ui/screens/Memory.kt:95-107`, `ui/screens/Chat.kt:243-252`) | keep | existing tests plus the StrictMode log |

Frame targets, on the maintainer's phone with 150+ launcher apps:

- First frame of `settings`: under 400 ms cold, under 150 ms warm.
- First frame of `notifications`: under 250 ms cold.
- No frame over 32 ms while scrolling the app list in `notifications` or the run list in the runs sheet.

These are targets, not gates: there is no benchmark module and no CI (see `AGENTS.md` section 12). The gate is the deterministic test list in section 16.

Allocation rules enforced by this plan:

- No lambda list rebuilt per recomposition on the settings route (`remember`).
- No `filter`/`sortedWith`/`groupBy` in a composition body or inside `items {}`.
- No `JSONObject` parsing added to any new path; the ones that exist in `Chat.group` are already behind `remember` (`ui/screens/Chat.kt:251`).

## 12. Observability

- **Debug StrictMode** in `App.onCreate` (`App.kt:159`), gated by `BuildConfig.DEBUG`: `ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectCustomSlowCalls().penaltyLog().build()`. `penaltyLog` only: no crash, no dialog, no effect on release builds. It makes a regression visible in `adb logcat` during manual testing.
- **No telemetry.** The project has no server, and this plan adds none.
- **Documentation:** a new `docs/screen-performance.md` holds the table above, the measurement recipe and the rule ("nothing blocking in `remember {}` or a composable body"), linked from `AGENTS.md`'s conventions section on the same commit.

## 13. Migrations

None. No Room schema change, no new table, no `AppDb` version bump, no settings key added or renamed, no data backfill. `app/schemas/com.past9.phoneaos.data.AppDb/` is untouched. Installs keep their data; a downgrade is not a concern because nothing changes on disk.

The only persisted behaviour that could look like a migration is the automation token being generated for the first time on a background thread instead of the UI thread — the value written is identical (`data/Settings.kt:248-250`).

## 14. Implementation Steps

### Step 1 — The loading primitive

**What:** add `ui/Loads.kt` with `object Loads { var io }` and `@Composable fun <T : Any> rememberLoaded(vararg keys: Any?, initial: T? = null, load: suspend () -> T): T?`, plus `app/src/test/java/com/past9/phoneaos/LoadsTest.kt`.

**Where:** `app/src/main/java/com/past9/phoneaos/ui/Loads.kt` (new), `app/src/test/java/com/past9/phoneaos/LoadsTest.kt` (new).

**How:** `produceState(initial, keys = keys) { value = withContext(Loads.io) { load() } }`. Document the contract in KDoc: one load per key set, cancelled when the key changes or the composable leaves, never on the caller's thread. The test uses `createComposeRule`, a counter in `load`, `Looper.myLooper()` captured inside `load`, and `Loads.io = Dispatchers.Unconfined` where a synchronous completion is wanted, `Dispatchers.IO` where the "not yet" state must be observed. `@After` resets `Loads.io = Dispatchers.IO`.

**Why:** every later step depends on one tested primitive instead of ten hand-rolled `produceState` blocks; the dispatcher seam is what makes the Roborazzi shots deterministic.

**Dependencies/Impacts:** none. No existing file changes.

**Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.LoadsTest"` green; tests cover: load runs once per key set, not during composition (counter is 0 immediately after `setContent`, 1 after `waitForIdle`), re-runs when a key changes, cancels on disposal, `load` never observes the main looper.

### Step 2 — `AppIndex` as a Flow, and the notifications route

**What:** add `fun apps(context): Flow<List<PhoneApp>>` to `AppIndex` (process-level `MutableStateFlow<List<PhoneApp>>?` cache filled once from `launcherApps` on `Dispatchers.IO`), keep `launcherApps` and `invalidate()`; move the notifications route to the Flow and delete the `remember(backEntry)` read; make `NotificationsScreen` filter once and show a spinner while the list is empty and loading.

**Where:** `app/src/main/java/com/past9/phoneaos/system/AppIndex.kt`, `MainActivity.kt:634-644`, `app/src/main/java/com/past9/phoneaos/ui/screens/Notifications.kt:36-83`.

**How:** `apps()` returns the cached flow immediately; on a cold cache it emits `emptyList()` and starts one IO scan, then emits the result (a `Mutex` or an `AtomicBoolean` guards the single scan). The route becomes `val apps by AppIndex.apps(this).collectAsStateWithLifecycle(emptyList())` plus `val access = rememberLoaded(Unit) { NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName) } ?: false`. The key is `Unit` on purpose: the destination composable is created again on every entry and disposed on leave, so re-entering re-reads the listener state without a counter and without a second load on the first frame. In the screen, `val shown = remember(apps, query, allowed) { apps.filter { ... }.sortedWith(...) }` and `loading` draws one `LoadingIndicator` item above the list when `loading && apps.isEmpty()`.

**Why:** this is the pattern TODO 9.3 names (`AppIndex` Flow, skeleton, Coil icons) and the only route that already half-implements it; finishing it also serves 9.8 (smart inbox lists apps).

**Dependencies/Impacts:** step 1 (`rememberLoaded`). Existing shots `AuditShotsTest.kt:315`, `:317` and `ScreensTest.kt:215` pass `apps` directly and keep compiling (new `loading` parameter defaults to `false`).

**Validation:** new `AppIndexTest` (one scan per process; `invalidate()` causes a second; concurrent callers share one scan) and `MainThreadReadsTest.notificationsMakesNoSystemCallWhileComposing` (counting `PackageManager` behind `LocalContext`: 0 during composition, the list appears after idle). Shots `a50-notifications-on` and `a51-notifications-empty` unchanged.

### Step 3 — Settings route loads off-main and builds its actions once

**What:** in the `settings` route, replace the eager reads with `rememberLoaded` values, build `SettingsActions` (and `VoiceActions`, `MacroActions`, `MediaAppsActions`, `BrowserSettingsActions`, `RoutingActions`) once with `remember`, and pass the loaded values into the screen.

**Where:** `MainActivity.kt:910-981` (route), `MainActivity.kt:948-957` (`MediaAppsActions.rows` stays as a lambda but is only ever called off-main now).

**How:**

```kotlin
composable("settings") {
    var runtimeBump by remember { mutableIntStateOf(0) }
    var tokenBump by remember { mutableIntStateOf(0) }
    val info = rememberLoaded(runtimeBump) { sub.info() }
    val automation by rememberLoaded(tokenBump) {
        AutomationInfo(
            url = g.automation.url.ifBlank { "http://127.0.0.1:" + g.settings.automationPort() },
            token = g.settings.automationToken(),
            allowed = g.settings.automationAllowed(),
            running = g.automation.running,
        )
    }
    val language = com.past9.phoneaos.system.AppLocale.current(this@MainActivity)
    val linkedLine = /* as today, from RemoteHub.link, already collected */
    // automationAllowedNow and automationTokenNow are screen state (ui/screens/Settings.kt:109-113), never route keys.
    val acts = remember(g, nav, language, linkedLine) {
        SettingsActions(/* every lambda exactly as today, but built once */)
    }
    SettingsScreen(settings, info, BuildConfig.VERSION_NAME, acts, automation ?: AutomationInfo(), lines = ...,
        loaders = SettingsLoaders(macro = { MacroRulesUi.allowedLine(...) }, media = { MediaAppsUi.line(...) }, browser = { g.settings.isolatedOrigins() }))
}
```

- `onDeleteRuntime = { sub.delete(); runtimeBump++ }`.
- `onRotate = { automationTokenNow = actions.rotateAutomationToken(); tokenBump++ }` (the sheet keeps its own copy, so a rotation is visible immediately, as today at `ui/screens/Settings.kt:265`).
- The route loads what only it can read: `info`, `automation`, and `lines` (handoff, problems, screensOn, assistantHeld, languageLines), each a `rememberLoaded` keyed on entry plus its own bump. The screen loads what only it knows — which sheet is open — so it receives `loaders: SettingsLoaders` (step 4) and calls `rememberLoaded(bump) { loaders.media() }` itself. That split keeps the sheet counters where they already live (`ui/screens/Settings.kt:109-113`) and still forbids the screen from touching a `Context`.

**Why:** the route is where `g`, `sub` and `nav` live; building the action objects there once removes ~40 allocations per recomposition and the two eager reads that cost frames.

**Dependencies/Impacts:** step 4 (screen contract). `MainActivity.kt:917` (`onDeleteRuntime`) changes shape. The `SettingsActions.linkedLine` value is still collected from `RemoteHub.link` (`MainActivity.kt:934`), which is a `StateFlow`, not IO.

**Validation:** `LoadsTest` covers the primitive; new `SettingsRouteTest.entriesReadTheRuntimeOnce` (fake `sub` counter: one read per entry, second after `onDeleteRuntime`, third after a rotate-free re-entry) — if a fake is impractical, `MainThreadReadsTest.settingsMakesNoSystemCallWhileComposing` covers the composition path and the manual StrictMode run covers the rest.

### Step 4 — `SettingsScreen` becomes data-in

**What:** remove every system read from the settings composition: the runtime folder, the automation token, `Background.check`, `MacroRulesUi.allowedLine`, the media scan, `HandoffStore.peek`, `Screens.on`, `IsolatedOrigins`, `AssistRole.held` and `AppLocale.machineLine` per row. Add `SettingsLines` + `SettingsLoaders` (suspend functions), with the sheet counters staying inside the screen.

**Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Settings.kt:102-275`.

**How:**

- `runtime: RuntimeInfo?` -> `null` while loading: `s.mode == PowerMode.SUBSCRIPTION` renders `settings_subscription_sub` in the row, `runtime?.installedBytes ?: 0` hides the delete-runtime row until known, `runtime?.note` falls back to the subtitle string (`ui/screens/Settings.kt:135`, `:153-157`).
- `problems`: `lines.problems == null` -> the row draws with no second line (`value = ""`), which is honest and needs no new string; `emptyList()` -> `settings_reminders_all_set`; otherwise `problems.first()` with the same capitalisation as today (`ui/screens/Settings.kt:180`). The reliability sheet's dismiss bumps the entry so the check runs again.
- `handoff`: `HandoffStore.peek` runs in the route's `rememberLoaded` and arrives as `lines.handoff`; while `null`, the row shows `settings_handoffs_sub` (already the fallback at `:183`).
- `macro`: `loaders.macro()` -> `MacroRulesUi.allowedLine(...)` run inside the loader (it needs `ctx`; the loader is created in the route, which has it).
- `media`: `loaders.media()` -> `MediaAppsUi.line(actions.media.rows(), ...)`; keep the "read again when the sheet closes" by bumping the counter in `MediaAppsSheet`'s dismiss callback.
- `browser`: `loaders.browser()` -> `actions.browser.origins()`; same counter treatment.
- `screensOn`: `lines.screensOn`, then `Screens.setOn` from the switch; while `null` the switch is `Switch(false, null)` (disabled).
- `assistantHeld`: `lines.assistantHeld`; while `null`, `AssistRole.line(false)`.
- `machineLine`: `lines.languageLines[tag]` from the route's single `rememberLoaded` over the supported tags; unknown tag -> `""` (as today, `:251` already tolerates empty).
- `linkedLine`: `actions.linkedLine.ifBlank { stringResource(R.string.settings_linked_sub) }` (decision 14).

**Why:** after this step the screen cannot block, which is what the tests assert and what every future screen copies.

**Dependencies/Impacts:** step 1 and 3. Existing `SettingsScreen` call sites: the route plus shots/tests (`AuditShotsTest`, `ScreensTest`, `DesignTokensTest` if it renders settings). All keep compiling: every new parameter has a default.

**Validation:** `./gradlew testDebugUnitTest` green; `MainThreadReadsTest.settingsMakesNoSystemCallWhileComposing` (counting `PackageManager` behind `LocalContext`, screen rendered with defaults: 0 calls) and `SettingsLinesTest` (a counter per loader: opening the media sheet and dismissing it re-runs exactly that loader once). Roborazzi shots for settings regenerate and must be visually identical.

### Step 5 — Screen runs and blocked apps load off-main

**What:** `RunsHost` and `BlockedHost` stop listing folders, reading run steps, decoding JPEGs and enumerating installed apps during composition.

**Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/ScreenRunsSheets.kt:255-320`.

**How:**

- `var list by remember { mutableStateOf<List<RunInfo>?>(null) }` + `LaunchedEffect(bump) { list = withContext(Loads.io) { runs.list() } }`; `null` draws `LoadingIndicator`, `emptyList()` the existing empty state.
- Player: `val steps = rememberLoaded(playing.id) { runs.steps(playing.id) }`; `ScreenRunPlayerSheet`'s `picture` parameter becomes `@Composable (Int) -> ImageBitmap?` (`ui/screens/ScreenRunsSheets.kt:122`) and the sheet reads it directly — `val img = step?.let { picture(it.frame) }`, replacing the `remember(step?.frame)` at `:131`, which cannot host a composable call inside its lambda. `RunsHost` passes `{ n -> rememberLoaded(playing.id, n) { runs.picture(playing.id, n)?.let { BitmapFactory.decodeFile(it.absolutePath)?.asImageBitmap() } } }`, so a frame is decoded once per (run, frame) and off-main.
- `apps` for the "show a job" chooser: `rememberLoaded(choose, blocklist) { InstalledApps(context).everything().filter { ... }.sortedBy { ... } }`, with `runCatching` -> `emptyList()`.
- `Screens.config(context).blocklist`, `Screens.blockAdded(context)`: `rememberLoaded(tick)` / `rememberLoaded()`; the `tick++` after adding stays.
- Delete actions keep `list = null; bump++` instead of the synchronous `runs.list()` at `:271` and `:283`.

**Why:** two `PackageManager` scans and a per-recomposition bitmap decode are the heaviest blockers left after settings.

**Dependencies/Impacts:** step 1. `ChoiceSheet` now receives an empty list for a frame; guard it (draw the spinner) so it does not show "nothing found".

**Validation:** `MainThreadReadsTest.runsHostMakesNoSystemCallWhileComposing`, `blockedHostMakesNoSystemCallWhileComposing`; `ScreenRunsTest.pictureIsDecodedOncePerRunAndFrame` (fake `ScreenRuns` counting `picture` calls, two recompositions, one call); `ScreenShotsTest`/`AuditShotsTest` shots of the runs sheet regenerate identically.

### Step 6 — Recordings: first read off-main

**What:** the dictation list starts empty-with-spinner and is filled by the existing RESUMED loop on `Loads.io`.

**Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Recordings.kt:81-115`.

**How:** `var rows by remember { mutableStateOf<List<SavedDictation>?>(null) }`; the `repeatOnLifecycle` block becomes `while (true) { rows = withContext(Loads.io) { folder.list() }; delay(1_500) }`; the body branches on `rows == null` -> `LoadingIndicator` inside the same `Scaffold`, `rows!!.isEmpty()` -> existing empty state, else the `LazyColumn`. The open-sheet lookup (`rows.firstOrNull { it.id == id }`) becomes null-safe.

**Why:** the first composition of the route currently lists a directory (and probes audio files) on the main thread; the ticker pattern stays, only the dispatcher changes.

**Dependencies/Impacts:** step 1; shots `a10-recordings-empty`, `a11-recordings-states`, `DraftScreensTest.kt:95` must render the loaded list, so they run with `Loads.io = Dispatchers.Unconfined` or `waitUntil` for the rows.

**Validation:** `RecordingsScreen` shots unchanged after the dispatcher seam; `MainThreadReadsTest.recordingsMakesNoDiskReadWhileComposing` is not mechanizable for a direct `File` call, so the evidence is the StrictMode log plus the shot that must show rows.

### Step 7 — `Connections` and `People`: compute once per state

**What:** group once, filter once, and stop re-deriving on every recomposition.

**Where:** `app/src/main/java/com/past9/phoneaos/ui/screens/Connections.kt:160-256`, `app/src/main/java/com/past9/phoneaos/ui/screens/People.kt:44-80`.

**How:**

- `val activeByToolkit = remember(state.connected) { state.connected.filter { it.status == "ACTIVE" }.groupBy { it.toolkit } }`, read as `activeByToolkit[t.slug].orEmpty()` inside `items {}` (replaces `:194` and `:236`).
- `val dupes = remember(state.connected) { duplicateGroups(state.connected) }` (moves `:204`); `val rows = remember(state.connected, dupes, state.profiles.., state.rules) { accountRows(...) / folded list }` (moves `:181`, `:224`).
- `val addList = remember(state.toolkits, query, state.searched, state.hits, appsOpen) { ... }` and the same for `rlist` (moves `:192`, `:234`), keeping `.take(80)` / `.take(150)`.
- `People`: `val minute = now / 60_000` (from a `now` the caller passes as today), `val derived = remember(people, minute) { Triple(days, quiet, rest) }`; `daysQuiet` is computed once per person per minute.
- `Memory`: `val (pinned, rest) = remember(shown, query) { shown.partition { it.pinned } }` computed once outside the lazy scope, replacing the two `filter`s at `ui/screens/Memory.kt:135` — the pinned/rest order stays exactly as today.

**Why:** `O(n*m)` filtering inside an `items()` lambda runs on every item's recomposition; hoisting makes it `O(n)` once per state change.

**Dependencies/Impacts:** none beyond the files. Behaviour must be identical: the folded copies list, the "keep one" grouping and the quiet/rest split stay the same.

**Validation:** `ConnectionsGroupingTest` (fixed state: two accounts of one toolkit, one duplicate pair, one inactive -> `activeByToolkit`, `dupes`, folded rows) and `PeopleDerivedTest` (recompose within a minute: one computation; cross a minute: two). Existing shots unchanged.

### Step 8 — Debug-only StrictMode and the performance doc

**What:** install a `penaltyLog`-only `ThreadPolicy` in debug builds and write the baseline/targets doc.

**Where:** `app/src/main/java/com/past9/phoneaos/App.kt:159-169`, `docs/screen-performance.md` (new), one line in `AGENTS.md` section 5 pointing at it.

**How:**

```kotlin
if (BuildConfig.DEBUG) {
    android.os.StrictMode.setThreadPolicy(
        android.os.StrictMode.ThreadPolicy.Builder()
            .detectDiskReads().detectDiskWrites().detectCustomSlowCalls().penaltyLog().build()
    )
}
```

Doc contents: the rule, the measurement recipe (`adb logcat -s StrictMode:*`, `dumpsys gfxinfo`), the per-route table from section 11 with the date and the device, and the deferral note (D1).

**Why:** the TODO asks for the diagnostic; with the seam tests it will not flake, and on a real phone it is the only signal that catches a read no test reaches.

**Dependencies/Impacts:** debug builds only; release is untouched. `BuildConfig` is already used in `MainActivity.kt:912`.

**Validation:** `./gradlew assembleDebug` succeeds; opening settings and notifications in a debug build prints no `StrictMode` line; the doc exists and is linked.

### Step 9 — The remaining composition reads

**What:** the smaller reads still sitting in composition on other routes and sheets: the `sub` runtime-setup route, `report`, the chat route's `NeedStore`, the files route, live cards, each settings sheet that re-reads its own state, and `WakeWord.store` being rebuilt per recomposition.

**Where:** `MainActivity.kt:552`, `:824`, `:1083-1103`; `ui/screens/Report.kt:24-25`; `remote/LiveCardsUi.kt:98`; `ui/screens/MacroSheet.kt:53`, `ui/screens/AssistantSheet.kt:45`, `ui/screens/Reliability.kt:44`; `handoff/HandoffSheet.kt:42`; `ui/screens/Settings.kt:189`.

**How:**

- `sub` route: `var info by remember { mutableStateOf(sub.info()) }` becomes `val info = rememberLoaded(runtimeBump) { sub.info() }`, with `runtimeBump++` replacing the three `info = sub.info()` re-reads (`:1099-1103`); a `null` renders as loading with the same rule as step 4.
- `report`: `val text = rememberLoaded(path) { file.readText() }`; `null` draws `LoadingIndicator` inside the existing scroll body (`ui/screens/Report.kt:25`).
- `chat`: `remember { NeedStore.of(applicationContext) }` -> `rememberLoaded(Unit) { NeedStore.of(applicationContext) }` (`MainActivity.kt:552`).
- files route: `remember(resumed) { phoneFilesAllowed() }` -> `rememberLoaded(resumed) { phoneFilesAllowed() } ?: false` (`MainActivity.kt:824`).
- The sheet reads (`remote/LiveCardsUi.kt:98`, `ui/screens/MacroSheet.kt:53`, `ui/screens/AssistantSheet.kt:45`, `ui/screens/Reliability.kt:44`, `handoff/HandoffSheet.kt:42`): each `remember { read() }` becomes `rememberLoaded(Unit) { read() }`; a `null` appends nothing to the sheet, never a placeholder line.
- `ui/screens/Settings.kt:189`: `WakeWord.store(LocalContext.current)` is rebuilt on every recomposition; hoist it to `val wakeWordStore = remember(ctx) { WakeWord.store(ctx) }` and collect `.state` unchanged. No IO moves here — the fix is doing the lookup once.

**Why:** these are the reads the audit found outside the first three routes. Left in place they make the "nothing blocking in composition" rule false and fill the StrictMode log, which is exactly how a diagnostic gets ignored.

**Dependencies/Impacts:** step 1; the `null`-while-loading convention from step 4.

**Validation:** `MainThreadReadsTest` extended to the `sub` and `report` routes; `./gradlew testDebugUnitTest` green; the settings, sub and report shots regenerate identically.

### Step 10 — Test sweep, shots and gates

**What:** run the sweep, regenerate the shots that gained a loading state, run the translation gate.

**Where:** `app/src/test/java/com/past9/phoneaos/*` (existing shot tests), `docs/plans/no-blocking-composition-2026-11-24.md` (this file, mark delivered at the end).

**How:** `./gradlew testDebugUnitTest`; inspect the regenerated PNGs for settings, notifications, recordings, runs; `python scripts/check-translations.py`; confirm `git status` shows no `app/schemas` change.

**Why:** "done" in this repo is a green suite plus a reviewed diff plus the translation gate (no CI).

**Dependencies/Impacts:** all previous steps.

**Validation:** the three commands above, quoted in the delivery message with their exit status.

## 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| A loading value arrives late and the user taps a row that is not there yet (e.g. the background-screen switch, the automation sheet). | Medium | Low | The switch renders disabled while loading; the automation sheet is opened by the user, and by then the load has landed (it is one preferences read). |
| The screenshots change because a screen draws its spinner at capture time. | High | Low | `Loads.io = Dispatchers.Unconfined` in the shot tests, plus `waitUntil` for rows where a real thread is used. |
| `rememberLoaded` with a lambda that captures changing values re-runs on every recomposition (silent loop). | Medium | High | Keys are primitives/counters only; `LoadsTest` asserts a stable key set runs `load` once; the review checks every call site for a lambda-key. |
| Hoisting the `Connections` grouping subtly changes the copies/duplicates rendering. | Medium | Medium | `ConnectionsGroupingTest` pins the shapes; the shots for the connections sheet are compared. |
| `AppIndex.apps` cache goes stale after an install/uninstall. | Medium | Low | Existing `invalidate()`; the notifications route re-reads the listener state on entry; D3 records the flip path (broadcast). |
| The settings route's `remember` keys miss a value, so a change does not reach an action. | Medium | Medium | The remembered block captures `g`/`nav` only; every volatile input is a key and enumerated in step 3; `SettingsRouteTest` covers the runtime/token bumps. |
| StrictMode log noise in debug confuses manual testing. | Low | Low | `penaltyLog` only, and the doc says what a line means. |
| Deferring the DAO windows leaves the backlog item partly open. | Certain | Low | Recorded as D1 with a flip path and a follow-up note in `docs/screen-performance.md`; the item's other bullets are all covered. |

Deferred (not in this plan, do not start here): `data/Db.kt:150` (`ChatDao.all`), `:174` (`MemoryDao.all`), `:186` (`TaskDao.tasks`) windowed with a `before` cursor and "load more". It needs its own plan because of the cross-row semantics listed in section 2.

## 16. Test Strategy

New tests, all JVM/Robolectric (no device needed):

1. `LoadsTest` (step 1): one load per key set; no load during composition; re-run on key change; cancellation on disposal; never on the main looper; dispatcher reset.
2. `AppIndexTest` (step 2): one scan per process, `invalidate()` rescans, concurrent callers share the scan.
3. `MainThreadReadsTest` (steps 2, 4, 5, 9): a counting `PackageManager` behind a `ContextWrapper` provided as `LocalContext`; assert zero calls while composing and the expected calls after idle, for `NotificationsScreen` (route path), `SettingsScreen`, `RunsHost`, `BlockedHost`, the `sub` route and `ReportScreen`.
4. `SettingsLinesTest` (step 4): per-loader counters; sheet open/close re-runs exactly one loader; a rotate re-runs the automation loader.
5. `ConnectionsGroupingTest` (step 7): the folded rows, duplicates and per-toolkit accounts for a fixed state.
6. `PeopleDerivedTest` (step 7): one computation per minute key.
7. `ScreenRunsTest` (step 5): one picture decode per (run, frame).
8. `SettingsSheetReadsTest` (step 9): opening and closing each settings sheet re-reads exactly its own source, on `Loads.io`, once per open.

Existing tests that must keep passing unchanged: `ShellTest`, `TaskPresentationTest`, `TasksBehaviourTest`, `DesignTokensTest` (the tokens rule: nothing from `ui/Sheets.kt`'s ban list), `DraftScreensTest`, `AuditShotsTest`, `ScreensTest`, `ScreenshotsTest` and the rest of the 163 files.

Roborazzi: every shot for settings, notifications, recordings and the runs sheet is regenerated with `roborazzi.test.record=true` and inspected; the diff must be empty except for the new loading-state shots (if any are added).

Manual, once per release: the measurement in section 11 on a device with 150+ apps, with the debug StrictMode log clean for `settings`, `notifications`, `recordings`, `people`, `connections` and `tasks`.

## 17. Acceptance Criteria

- [ ] `ui/Loads.kt` exists with `Loads.io` and `rememberLoaded`; `LoadsTest` is green.
- [ ] `AppIndex.apps(context): Flow<List<PhoneApp>>` exists, caches per process, and `AppIndexTest` is green.
- [ ] The notifications route no longer contains `remember(backEntry)` and no `produceState` for the app list.
- [ ] `NotificationsScreen` filters with `remember(apps, query, allowed)` and shows a spinner while loading.
- [ ] The settings route has no `sub.info()` or `automationToken()` in its composition body; `SettingsActions` is built inside a `remember`.
- [ ] `SettingsScreen` takes `runtime: RuntimeInfo?` and `SettingsLines`/`SettingsLoaders`; it contains no `LocalContext` read of `PackageManager`, `SharedPreferences`, `RoleManager` or the runtime folder.
- [ ] `RunsHost` and `BlockedHost` contain no `runs.list()`, `runs.steps()`, `BitmapFactory.decodeFile` or `InstalledApps(...).everything()` outside a loader.
- [ ] `RecordingsScreen` reads the folder only inside the RESUMED loop, on `Loads.io`.
- [ ] `Connections` has no `filter` inside an `items()` lambda; `People` derives once per minute key.
- [ ] `Memory` computes the pinned/rest split once per `shown`, outside the `LazyColumn` scope.
- [ ] The `sub` route, `ReportScreen`, `NeedStore`, `phoneFilesAllowed`, the live cards and the settings sheets contain no eager read in their composition body; `WakeWord.store` is looked up once per `Context`.
- [ ] Debug builds set the `penaltyLog` StrictMode policy; `docs/screen-performance.md` holds the baseline/target table and the recipe; `AGENTS.md` links it.
- [ ] `MainThreadReadsTest` reports zero main-thread `PackageManager` calls on the four covered surfaces.
- [ ] `./gradlew testDebugUnitTest` is green, and the recorded shots were inspected in light and dark.
- [ ] `python scripts/check-translations.py` exits 0 (no string changed, so it must be a no-op).
- [ ] `git status` shows no change under `app/schemas/`.
- [ ] No new dependency in `gradle/libs.versions.toml` or any `build.gradle.kts`.

## 18. Final Checklist

- [ ] Section 3 has no `assumed — confirm` row and no TBD; every `default — vetoable` row (D1, D2, D3, D4) appears in "Decisions to veto" with a flip path.
- [ ] Every step has What / Where / How / Why / Dependencies-Impacts / Validation, and its `Where` paths exist at the cited lines.
- [ ] Every load-bearing claim in section 1 cites a `path:line` verified in the working tree on branch `feat/smart-insistent-reminders`.
- [ ] Global Constraints were applied to every step: no visible literal added, `targetSdk` untouched, no banned component, 48 dp targets, keys kept, no new dependency.
- [ ] The ten steps can be merged in order with the suite green after each (steps 1-2 are independent of 3-4; step 7 is independent of 1-6).
- [ ] `Loads.io` is reset in tests and never shipped as `Unconfined`.
- [ ] Deferred work (D1) is stated in section 2, section 15 and `docs/screen-performance.md`, so the next plan picks it up deliberately.
- [ ] No file under `app/src/main/jniLibs/`, `app/src/main/assets/` or `app/schemas/` was touched.
- [ ] README/docs updated where user-visible behaviour changed: none changed, only the new `docs/screen-performance.md`.
