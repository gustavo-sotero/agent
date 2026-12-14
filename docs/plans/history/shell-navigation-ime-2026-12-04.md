# Shell, Keyboard and Navigation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: use `implement-spec` to implement this plan task by task. Steps use `- [ ]` checkboxes. Work inline or hand each task to a fresh implementer subagent; the task boundaries are sized for that. Run the test named in each step before writing the code it covers, and do not mark a step done without its command output.

**Goal:** Make the app shell predictable: a navigation stack that never shows a blank screen, one chat entry, sidebar rows that open themselves, a keyboard that leaves when the drawer/sheet opens and a composer that stops pretending it is focused after Back. Then land the surrounding family: gestures on modal screens, deep links, back destinations, loading states and the chat's main-thread I/O.

**Architecture:** The shell stays one `AppShell` (drawer + notice) around one `NavHost`. Correctness comes from four small contracts: a nullable current route plus an explicit empty-stack destination, one `openChat()` extension used by every "go to chat" call, a `topLevelOf(route)` mapping used by both the sidebar and `goShell`, and a route-classification helper (`isModalRoute`) that decides drawer gestures. Composer IME handling lives in `MessageComposer` and `AppShell`, driven by `WindowInsets.isImeVisible` and the drawer's target state. Data screens move from `null`-means-loading to a sealed `Loaded` type.

**Tech Stack:** Kotlin 2.2.10, Jetpack Compose (BOM 2026.09.00, Material 3 1.5.0-alpha29), Navigation Compose 2.8.9, Room 2.7.0, Robolectric 4.16.1, Roborazzi 1.75.0, JUnit 4.13.2.

**Spec:** `TODO.md`, section "UX, teclado e navegação (lote 4 — 2026-12-04)", items #39–#72.

**Status:** IMPLEMENTED 2026-12-05
**Date:** 2026-12-04
**Scope:** The shell, the navigation stack, the drawer, the chat composer's IME/focus behaviour, the person screen, and the gesture/deep-link/back/loading/IO family listed in lote 4.

## Decisions to veto

Each line is a `default — vetoable` row from §3; say the sentence and the decision flips.

- **Rows open their root, not their deep page.** Tapping a sidebar row collapses the row it leaves to its root before navigating; a row's root state (scroll, filters) is still restored. Flip: keep deep pages per row (tab-style), restoring the last page instead of collapsing.
- **A person that is missing or unreadable never pops itself.** It shows an explanatory state with a Back button. Flip: auto-pop after the first people emission.
- **Sending keeps the keyboard and the focus.** #72 is resolved as "no change", documented in the composer. Flip: clear focus and hide the IME after a successful send.
- **Modal routes are `call`, `miniapps`, `miniapp/{id}`, `report` and `recordings`** (prefix-matched: `report?path=…` and `recordings?box=…` are destination patterns). The drawer gesture is off there; `browser` and `pchat` keep it. Flip: add/remove a pattern from `ModalRoutes`/`isModalRoute`.
- **The browser keeps its page Back arrow and gets no drawer button.** Every other drawer row shows the menu. Flip: give the browser a menu and treat its Back as a push-only control.
- **An unknown `open=` value shows a notice, not a screen.** Flip: add a not-found route with a Chat action.
- **A pairing offer opens as the `link` route inside the shell.** Flip: keep the current behaviour of replacing the whole shell until dismissed.
- **The morning summary only auto-opens the chat from a top-level, foreground screen.** Inside a flow it stays put (the message waits in the chat). Flip: always navigate, or post an interrupting notice.
- **Drafts load asynchronously after app start.** The composer may show an empty box for the first frames instead of blocking the main thread. Flip: keep the synchronous read and accept the jank.
- **New UI strings are added in English only and fall back in the other locales.** Flip: translate all 55 locales in the same change.

## 1. Context

The shell is one `AppShell` around one `NavHost` (`app/src/main/java/com/past9/phoneaos/MainActivity.kt:855`, `:924`). `AppShell` owns the drawer and the transient notice (`ui/AppUi.kt:104–154`); the `NavHost` owns every screen. Several independent defects share that seam:

- **Blank "grey" screen.** `route = backEntry?.destination?.route ?: "chat"` (`MainActivity.kt:344`) claims the chat when the stack is empty. `goShell` then returns `false` for `("chat", "chat")` (`ui/AppUi.kt:92–96`) and nothing is drawn, while the drawer still marks Chat (`ui/AppUi.kt:201–217`). There is no fallback destination in the `NavHost` (`MainActivity.kt:924–1985`).
- **Duplicate chat entries.** The correct idiom already exists for card-opened chats (`MainActivity.kt:335`: `popUpTo("chat") { inclusive = false }; launchSingleTop = true`), but ~18 other sites call `nav.navigate("chat")` without it, including `startNewChat` (`:847`), profile chat (`:850`), Home (`:928`, `:939`), person (`:1499`), report (`:1278`), the pchat/report fallbacks (`:1255`, `:1266`) and the setup flow (`:1960`).
- **Sidebar restores a whole group.** `goShell` saves at `ChatRoute` and restores on every row (`ui/AppUi.kt:94`). Leaving Settings → Change key for Tasks and tapping Home restores Settings with the key page on top; Home is not even marked because the current route is `settings/key`, not `home`.
- **Keyboard/focus.** `LocalSoftwareKeyboardController` is declared in `ChatScreen` and never used (`ui/screens/Chat.kt:272`); no `clearFocus()` exists anywhere in `app/src/main`. The drawer is opened by `drawer.open()` (`MainActivity.kt:1195`) with no IME handling, and composer sheets open over a still-focused field (`Chat.kt:1751–1757`). After the system Back hides the IME, `focused` stays true (`Chat.kt:1856`), so `showModel` keeps the model chip (`:1944`) and the caret frames itself as if the keyboard were up.
- **Person screen.** The route draws nothing while `person == null` (`MainActivity.kt:1473–1508`), the removal guard runs with an empty `peopleRows` on the first frame (`:1481–1485`), and `PersonLookup` already distinguishes `Missing` from `Corrupt` (`people/People.kt:73–76`, `:191–196`) — the UI throws that distinction away. The loaded values are `remember` without a key (`:1476–1478`).
- **Quote jump.** `jumpTo` captures the current immutable `rows` list inside `scope.launch` and observes it with `snapshotFlow` (`Chat.kt:317–327`); the list never changes inside the captured lambda, so the flow emits `-1` until the 1.5 s timeout and shows "message not loaded" for a message that exists.
- **Header controls.** `SubScreen` always draws `ArrowBack` (`ui/Components.kt:267–291`); Home does the same when `onBack` is passed (`ui/screens/Home.kt:214–218`); the only menu button in the app is the chat's (`Chat.kt:741–747`). Outside the chat the drawer can only be opened by the edge gesture, which contradicts the shell decision recorded in the code comment at `ui/Components.kt:262–265` and the audit referenced by TODO #46.
- **Launch intent.** `handle(intent)` runs unconditionally in `onCreate` (`MainActivity.kt:81`); `onNewIntent` does call `setIntent` (`:153–161`), but the Activity declares no `configChanges` (`AndroidManifest.xml:74–78`), so rotation recreates it and `handle` replays the launch intent. `CaptureIntent.cleaned` (`MainActivity.kt:177–182`) is the existing precedent for consuming extras, but the other launch paths never strip theirs, so a shared text is appended to the draft again (`:230`, `:462–469`).
- **The rest of the family** (gestures, deep links, back destinations, loading vs empty, main-thread I/O) is itemised in TODO #48–#72 with the current line numbers in §14.

The shell is exercised by `app/src/test/java/com/past9/phoneaos/ShellTest.kt` (drawer selection, top-level reachability, start destination, Back from a screen, state preservation, drawer Back, notice clearance). That harness (`:61–95`) is the place for the new stack tests. `app/src/test/java/com/past9/phoneaos/ChatHeaderAndComposerTest.kt` is the composer/header harness; `ChatSearchTest`, `ChatClearTest` and `BackAndInsetsTest` cover neighbouring chat behaviour.

## 2. Goal and Non-Goals

**Goal**

- A stack that can never render nothing: an explicit fallback destination with a working Reload, and no inferred route.
- One chat entry, opened by one function, from every screen that means "the chat".
- Sidebar rows that always open themselves, mark themselves, and never restore a deep page from another row.
- IME and focus that follow the user: gone when the drawer or a composer sheet opens, and after Back; the model chip follows the same state.
- A header rule that matches the shell: top-level screens open the drawer, pushes go back.
- A person screen with `Loading`, `Ready`, `Missing` and `Corrupt` states; no first-frame pop, no stale person.
- Quote jumps that scroll to the message, in both directions, without a false "not loaded".
- A launch intent that is consumed once, so rotation never navigates twice or duplicates a shared text.
- The rest of lote 4: modal-route gestures, call lifetime, camera/Home/WebView touch, drawer close on external navigation, pairing offer inside the shell, back-to-origin, task focus, loading vs empty, main-thread I/O, quote indexing, and an explicit decision on send-and-keyboard.

**Non-goals**

- Reworking the drawer into a bottom bar or tabs.
- Redesigning screens or adding new features beyond the listed items.
- Changing `targetSdk` (28 is deliberate), the signing set-up, or the wear module.
- Touching `app/src/main/jniLibs/` or the runtime assets.
- Migrating the whole app to a new navigation library.

## 3. Decisions

`Source` is `evidence <path:line>` when the repository already answers it, `judgment` for internal shape, `default — vetoable` for a product call made here and listed in **Decisions to veto**.

| # | Decision | Source | Alternatives considered | Rationale |
|---|----------|--------|------------------------|-----------|
| 1 | The current route is nullable and is never defaulted to `"chat"`; the empty stack renders `EmptyStackScreen` with Reload. | evidence `MainActivity.kt:344`, `ui/AppUi.kt:92–96` | Default to home; finish the Activity; restart via `recreate()` | A fallback screen is recoverable and testable; finishing would look like a crash. |
| 2 | Reload recreates the `NavHost` through an epoch key (`key(epoch)`), not the Activity. | judgment | `recreate()`; `nav.setGraph(nav.graph)` | `key` forces `NavHost`'s `setGraph`, which restores the start destination, and keeps process state, drafts and the remote session. |
| 3 | One `NavHostController.openChat()` uses `popUpTo(ChatRoute) { inclusive = false }` + `launchSingleTop`, and every "go to chat" call uses it. | evidence `MainActivity.kt:335`, `:847–850`, `:1255`, `:1960` | A route wrapper per call; `popUpTo(0)` | The idiom is already the app's own; one function makes the invariant checkable by grep. |
| 4 | Sidebar selection compares `topLevelOf(route)` with the row, not the raw route. | evidence `MainActivity.kt:344`, `ui/AppUi.kt:201–217` | Keep raw comparison and add special cases in the drawer | One mapping serves selection, `goShell` and Back-to-origin. |
| 5 | `goShell` collapses the current row to its root before leaving, preserving root state through the existing `saveState`/`restoreState`. | evidence `ShellTest.kt:159–172` (state must survive), `ui/AppUi.kt:94` (deep pages restored) | Drop `saveState` (breaks the test); nest every row in a nav graph (large restructure) | Keeps the tested behaviour, removes the deep-page bug, and stays a local change. **Vetoable:** rows will not remember a deep page. |
| 6 | Tapping the row that is already current pops its deep pages and returns to its root. | evidence `ui/AppUi.kt:93` | Do nothing | "Tapping Home opens Home" must hold even when the row is already in the stack. |
| 7 | A missing or corrupt person never auto-pops; the screen explains the state and offers Back. | evidence `people/People.kt:73–76`, `:191–196`; TODO #44 ("nunca volta sozinha") | Auto-pop on `Missing`; blank screen on `Corrupt` | A row that exists but cannot be decrypted is not gone; silently leaving hides a real data problem. **Vetoable.** |
| 8 | Person data loads through `rememberLoaded` keyed by `id`; logs load keyed by the found person. | evidence `ui/Loads.kt:27–38`, `MainActivity.kt:1476–1479` | Keep `remember` and clear manually | `rememberLoaded` already exists and moves the read off the main thread. |
| 9 | Quote jump observes a `rememberUpdatedState(rows)` and waits up to 3 s for the row, instead of a captured list. | evidence `Chat.kt:322–325` | Re-run `jumpTo` on every `items` change | Keeps the current interaction and removes the stale capture. |
| 10 | The composer clears focus when the IME goes from visible to hidden; `focused` remains the source for `showModel`. | evidence `Chat.kt:1856`, `:1944`; `ChatHeaderAndComposerTest.kt:76–88` | Derive `showModel` directly from `WindowInsets.isImeVisible` (breaks the JVM test, which never reports an IME) | Clears the real stuck state and keeps the existing composer test meaningful. |
| 11 | Opening the drawer and opening a composer sheet hide the IME and clear focus; closing the drawer does not restore either. | evidence `ui/AppUi.kt:113–116`, `Chat.kt:1751–1757`; TODO #42 | Only hide the keyboard, keep focus | Focus is what keeps the caret and the model chip alive; both must go. |
| 12 | `SubScreen` gains `topLevel: Boolean = false`; top-level screens draw the drawer button, pushes draw Back; Home draws the drawer button and no arrow. | evidence `ui/Components.kt:267–291`, `Home.kt:214–218`; TODO #46 | Infer top-level from `LocalDrawer` alone (still true on pushes) | The distinction is the route, not the drawer's existence. |
| 13 | Sending keeps the keyboard and focus. | judgment; TODO #72 asks to decide | Hide the keyboard after send | Consecutive messages are the chat's main use; #42/#43 cover the cases where the keyboard must go. **Vetoable.** |
| 14 | `ModalRoutes`/`isModalRoute` match by prefix: `call`, `miniapps`, `miniapp/`, `report`, `recordings`; `browser` and `pchat` keep drawer gestures. | evidence `ui/AppUi.kt:135` (gestures always on), `MainActivity.kt:1142`, `:1258` (parameterized route patterns), TODO #48 | Disable the drawer on every push; keep it on every route | The drawer would otherwise steal drags from a call, a report or a sandboxed page, while the browser and project chat keep theirs. **Vetoable.** |
| 15 | The live call ends when the route leaves `call` for anything except `browser`; leaving via a link/notification is covered by the same guard. | evidence `MainActivity.kt:1963–1970`, `ui/screens/Voice.kt:190–192` | Only end on Back; block the drawer only | The drawer is disabled on `call` (#14), but the guard closes the remaining external paths. |
| 16 | A pairing offer becomes the `"link"` destination inside the `NavHost`; the early return in `Root` is removed. | evidence `MainActivity.kt:237–242`; TODO #61 | Keep the full-screen replacement; use a modal sheet | The shell stays mounted and dismissing returns to where the user was, not to a stack background. **Vetoable.** |
| 17 | Unknown `open=` values produce a notice naming the value; unknown destinations are not navigated. | evidence `MainActivity.kt:467` (`runCatching`) | Silent ignore; not-found route | Deep links are external input: say no instead of doing nothing. **Vetoable.** |
| 18 | A reminder/inbox notification carries `open=tasks` / `open=inbox` so the tap lands on the screen it is about. | evidence `triggers/Reminders.kt:698–702`, `inbox/InboxActions.kt:84–90` | Open the chat always | The notification already knows the row; landing on it is the useful action. |
| 19 | `TaskFocus` becomes a `MutableStateFlow<Long?>`; the Home need navigates with `launchSingleTop` and the Tasks screen collects the flow. | evidence `ui/screens/HomeNeeds.kt:231–234`, `ui/screens/Tasks.kt:105–107` | Keep the volatile and force a new Tasks entry | A one-shot volatile cannot reach an already-composed screen; a flow can. |
| 20 | The morning summary auto-opens the chat only when the app is resumed and the current route is not modal; otherwise it stays put. | evidence `MainActivity.kt:460`; TODO #54 | Always navigate; post an interrupting notice | A finished summary must not yank the user out of a call, camera or report. **Vetoable.** |
| 21 | `Loaded<T>` (`Loading`, `Ready`, `Absent`, `Failed`) replaces `null`-means-loading on the screens named in #63 (People, Memory, Notifications, Connections and the handoff surface). | evidence `ui/Loads.kt:27–38` | Per-screen booleans; keep `null` | One type removes the "empty while loading" ambiguity everywhere it is applied. |
| 22 | Drafts are preloaded on `Loads.io` at app start; `DraftFiles.cell` becomes memory-only. | evidence `data/DraftStore.kt:74–76`, `App.kt:215` | Keep the synchronous read; read lazily per key on first composition | Removes disk I/O from the chat's first frame; an empty box for a frame is preferable to a main-thread read. **Vetoable.** |
| 23 | Quote lookup is precomputed once per item list; `quotedFor` delegates to the indexed version. | evidence `Chat.kt:162–169` | Keep the per-bubble `items.filter` | O(n) per visible bubble becomes O(n) per page. |
| 24 | New strings go into `values/strings.xml` only (English fallback); existing strings are reused where possible. | evidence repo convention in `AGENTS.md` §5 | Translate every locale in this change | Keeps the diff reviewable; the translation gate must still pass. **Vetoable.** |
| 25 | The browser keeps its page Back arrow; every other drawer row shows the drawer button. | evidence `ui/screens/BrowserUi.kt:118` (page Back), `:137–143` (web controls) | Add a menu next to the page controls | The browser's bar is page chrome, and the drawer is one gesture away; adding a menu there would compete with the page controls. **Vetoable.** |

## 4. Architecture

```
MainActivity
 ├─ onCreate: savedInstanceState == null → LaunchIntent.handle(intent) → consume
 ├─ Root(g)
 │   ├─ onboarding gate (unchanged)
 │   ├─ AppShell(current = entry?.destination?.route)      ← nullable
 │   │   ├─ drawer gestures = !isModalRoute(current)
 │   │   ├─ LaunchedEffect(current): close drawer on external nav
 │   │   ├─ LaunchedEffect(drawer.targetValue): hide IME on open
 │   │   └─ ShellBody → AppNoticeHost
 │   └─ if (started && entry == null) EmptyStackScreen(reload)
 │       else key(epoch) { NavHost(nav, startDestination = "chat") { ... } }
 │            ├─ "chat"            → key(conversationEpoch) { ChatScreen(...) }
 │            ├─ "person/{id}"     → PersonUi states → PersonScreen
 │            ├─ "link"            → LinkScreen(offer)
 │            └─ every other screen (unchanged routes)
 ├─ goShell(target, current): topLevelOf + collapse current row + navigate
 └─ openChat(): popUpTo(chat, inclusive=false) + launchSingleTop
```

Contract surfaces (all in `ui/AppUi.kt` unless noted):

- `fun NavHostController.openChat()`.
- `fun topLevelOf(route: String?): String?` and `val TopLevelRoutes: Set<String>`.
- `fun isModalRoute(route: String?): Boolean` and `val ModalRoutes`.
- `fun goShell(route: String, current: String?): Boolean` (same signature, new body).
- `@Composable fun DrawerMenuButton()`.
- `sealed interface Loaded<out T>` + `rememberLoad` (`ui/Loads.kt`).
- `sealed interface PersonUi` (`ui/screens/Person.kt`).
- `object LaunchIntent` (`system/LaunchIntent.kt`).
- `object CallLeave` (pure predicate) and `ChatJump`/`QuoteIndex` helpers where noted.

## 5. Contracts

### Navigation

```kotlin
// ui/AppUi.kt
fun NavHostController.openChat() {
    navigate(ChatRoute) {
        popUpTo(ChatRoute) { inclusive = false }
        launchSingleTop = true
    }
}

/** The row a destination belongs to, for selection and for collapsing a row before leaving it. */
fun topLevelOf(route: String?): String? = when {
    route == null -> null
    route == ChatRoute || route.startsWith("pchat/") ||
        route.startsWith("recordings") || route.startsWith("report") -> ChatRoute
    route == "home" || route == "profile" -> "home"
    route == "key" || route == "linked" || route == "sub" || route == "style" || route == "finish-setup" -> "settings"
    route.startsWith("page/") -> "memory"
    route.startsWith("person/") -> "people"
    route.startsWith("miniapp/") -> "miniapps"
    route in TopLevelRoutes -> route
    else -> route           // pushes that are not mapped highlight nothing; they still collapse to themselves
}

/** Destination routes are patterns (`report?path={path}`), so match by prefix. */
fun isModalRoute(route: String?): Boolean =
    route != null && (
        route == "call" || route.startsWith("miniapps") ||
        route.startsWith("miniapp/") || route.startsWith("report") ||
        route.startsWith("recordings")
    )

fun NavHostController.goShell(route: String, current: String?): Boolean {
    val here = topLevelOf(current)
    if (route == here) {                       // same row: return to its root
        if (current != route) popBackStack(route, inclusive = false)
        return current != route
    }
    if (here != null && here != ChatRoute) popBackStack(here, inclusive = false) // drop deep pages before saving
    navigate(route) {
        popUpTo(ChatRoute) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    return true
}
```

`TopLevelRoutes` is exactly the drawer's rows: `chat`, `home`, `approvals`, `tasks`, `calendar`, `lists`, `habits`, `memory`, `routines`, `browser`, `connections`, `settings`.

### Shell state

```kotlin
// MainActivity.Root
val backEntry by nav.currentBackStackEntryAsState()
val route = backEntry?.destination?.route          // nullable, never defaulted
var started by remember { mutableStateOf(false) }
if (backEntry != null) started = true
var epoch by remember { mutableIntStateOf(0) }
...
if (started && backEntry == null) {
    EmptyStackScreen(onReload = {
        runCatching { nav.openChat() }   // works when a graph still exists
        epoch++                          // and recreates the NavHost when it does not
    })
} else {
    key(epoch) { NavHost(nav, startDestination = ChatRoute) { ... } }
}
```

Because `route` is nullable, `AppShell`, `ShellBody` and `noticeClearance` take `current: String?`/`route: String?`; `noticeClearance` guards the sets explicitly (`route?.let { it in FabRoutes } == true`) and falls to `navInset + 12.dp` for `null`. `ChatOnScreen.route` is already `String?` (`system/ChatOnScreen.kt:18`), so assign the route directly.

### IME / focus

```kotlin
// AppShell
val keyboard = LocalSoftwareKeyboardController.current
val focus = LocalFocusManager.current
LaunchedEffect(drawer.targetValue) {
    if (drawer.targetValue == DrawerValue.Open) { keyboard?.hide(); focus.clearFocus(true) }
}

// MessageComposer
val ime = WindowInsets.isImeVisible
var wasIme by remember { mutableStateOf(false) }
LaunchedEffect(ime) {
    if (wasIme && !ime && focused) focusManager.clearFocus(true)
    wasIme = ime
}
LaunchedEffect(attachMenu) { if (attachMenu) { keyboard?.hide(); focusManager.clearFocus(true) } }
```

### Data screens

```kotlin
// ui/Loads.kt
sealed interface Loaded<out T> {
    data object Loading : Loaded<Nothing>
    data class Ready<T>(val value: T) : Loaded<T>
    data object Absent : Loaded<Nothing>
    data class Failed(val message: String? = null) : Loaded<Nothing>
}

@Composable fun <T> rememberLoad(vararg keys: Any?, load: suspend () -> T?): Loaded<T>

// ui/screens/Person.kt
sealed interface PersonUi {
    data object Loading : PersonUi
    data class Ready(val person: Person) : PersonUi
    data object Missing : PersonUi
    data class Corrupt(val id: Long) : PersonUi
}
```

### Launch intent

```kotlin
// system/LaunchIntent.kt
object LaunchIntent {
    /** The state after the app has acted on [intent]: no extra is left for a recreation to replay. */
    fun consumed(intent: Intent): Intent
}
```

## 6. Data Flow

1. **Launch.** `onCreate` handles the intent only when `savedInstanceState == null`. `handle` acts, then replaces the Activity intent with `LaunchIntent.consumed(intent)`; `onNewIntent` does the same. A rotation now creates the Activity with the stripped intent, so `handle` (which does not run again) cannot replay it.
2. **Shell.** `currentBackStackEntryAsState` feeds `AppShell` and the selection. A drawer tap goes `AppShell.go` → `drawer.close()` + `onGo` → `goShell`: collapse the current row, navigate the target, save/restore at `ChatRoute`. Any other route change (deep link, notification, PC) closes the drawer through `LaunchedEffect(current)`.
3. **Chat opening.** Every feature that wants the chat calls `openChat()`: the chat is the bottom entry, everything above it is popped, no second copy. New conversation / restore conversation bumps `conversationEpoch`, and the chat route is keyed by it, so `phase`, `pinnedStart`, `markerId` and `seenIds` start clean.
4. **Back.** The system Back first reaches the drawer if it is open or opening (#70), then the chat's search panel if it is open (#53), then the NavHost, which pops to the previous entry. A pchat with no origin falls back to `openChat()`.
5. **Person.** The route collects `peopleRows` only as a refresh key; `rememberLoaded(id) { personLookup(id) }` returns `Loading` then one of `Ready/Missing/Corrupt`. Logs load after `Ready`, keyed by the person id. Nothing pops itself.
6. **Quote jump.** Tapping a quote resolves the id; if it is outside the window, `pinnedStart` moves; a `rememberUpdatedState`-backed `snapshotFlow` waits (3 s) for the row to appear, then scrolls; only a real timeout shows "message not loaded".
7. **Drafts.** `App` starts `DraftStore.preload(g.scope)` on `Loads.io`; `ComposerBoxes.box(key)` returns a memory cell immediately; the preload fills it if the user has not typed yet.

## 7. Integrations and Dependencies

- **Navigation Compose 2.8.9**: `NavHostController.navigate`, `popUpTo`, `saveState`/`restoreState`, `currentBackStack`, `currentBackStackEntryAsState`. No new dependency.
- **Material 3 drawer**: `DrawerState.targetValue/currentValue`, `ModalNavigationDrawer(gesturesEnabled)`. No new dependency.
- **WindowInsets**: `WindowInsets.isImeVisible` (Compose foundation) for the composer; `LocalSoftwareKeyboardController`, `LocalFocusManager`.
- **Android intents**: `PendingIntent` extras for reminders/inbox; `LaunchIntent.consumed` for replay safety. PendingIntents keep `FLAG_IMMUTABLE`.
- **Robolectric/Roborazzi**: existing JVM test stack; no new test dependency. Compose tests use `createAndroidComposeRule<ComponentActivity>()` or `createComposeRule()`.
- **Failure modes**: a NavHost that never receives a graph (fallback), an IME inset that never becomes visible on JVM (hence the pure predicate tests), a WebView that eats touches (route gating + touch fix), a notification whose screen no longer exists (unknown `open=` notice).

## 8. Business Rules

1. The current route is `null` only when the back stack is genuinely empty. It is never synthesized.
2. An empty stack always shows an error with a working Reload; Reload always lands on the chat.
3. There is at most one `chat` destination in the back stack, and it is always the bottom entry when present.
4. A sidebar row tap opens that row's root; it never shows another row's deep page.
5. The row matching the current `topLevelOf(route)` is marked selected; no row is marked when the route maps to nothing.
6. A top-level screen shows the drawer button when the drawer is modal — except the browser, which keeps its page Back — a pushed screen shows Back, and no screen shows both as the navigation icon.
7. The composer never keeps focus after the IME is dismissed; the model chip is visible only while the field is focused or has text.
8. Opening the drawer or a sheet from the composer dismisses the IME; closing them does not reopen it.
9. A missing or corrupt person is explained, never silently popped.
10. A quote jump either scrolls to the message or reports a real timeout; it never reports "not loaded" for an id present in `items`.
11. A launch intent is acted on once per launch; rotation is not a new launch.
12. A live call does not outlive its screen except through the in-call browser.
13. A drawer gesture is unavailable on modal routes; the pages there keep all their horizontal gestures.
14. Notification taps land on the screen the notification is about when that screen exists.
15. A screen that is still loading does not claim to be empty.

## 9. Error Handling

| Failure | Behaviour |
|---|---|
| Back stack empties unexpectedly | `EmptyStackScreen` with title/line and Reload; `Log.w("Shell", ...)` once per empty event; drawer selection shows nothing. |
| Reload cannot build the graph | The same fallback stays; Reload can be tapped again (epoch bump each time). |
| Unknown `open=` / bad deep link | `AppNotice.say("... %1$s")` naming the value; no navigation; drawer untouched. |
| Quote id not in `items` | Immediate `chat_message_not_loaded` (it truly is not loaded). |
| Row appears after the page pin | `snapshotFlow` waits up to 3 s; on timeout the same notice. |
| Person row missing | `Missing` state with Back; no pop. |
| Person row undecryptable | `Corrupt` state explaining the row cannot be opened, with Back; the row is not deleted automatically. |
| Draft preload fails | The cell stays empty; the user can type; the failure is logged, never surfaced as a crash. |
| Draft file is being written while preloading | Preload only fills a cell whose text is still empty and untouched. |
| Drawer opened on a modal route | The gesture is disabled; no error. |
| Call route left by an external link | `CallLeave` ends the call; the browser exception keeps it. |
| Task focus with Tasks already on top | `launchSingleTop` keeps one entry; the flow still delivers the id. |
| Unknown route passed to `navigate` | Only reachable through the validated `open=` path; the notice path handles it, and no `runCatching` swallows it silently. |

## 10. Security

- **Exported Activity inputs.** `MainActivity` is exported with `agent://pair`, `agent://miniapp`, `open=`, `person=`, `miniapp=` and `ACTION_SEND` inputs. Consuming the intent does not weaken validation: `open=` is checked against a known set (#68), the person id is parsed with `toLongOrNull`, URLs go through the existing browser handoff.
- **Pairing offer.** The offer text is moved into a route but still handled by `LinkScreen`; no new storage, no logging of the offer text. Dismissing clears `RemoteHub.pendingOffer`.
- **Notifications.** `PendingIntent`s stay `FLAG_IMMUTABLE`; adding `open=` does not expose data to other apps. Inbox content stays on the phone (the inbox is local by design).
- **Files.** Draft preload reads only the app's private drafts directory (`DraftStore.init(filesDir/drafts)`), on IO, and never logs contents.
- **WebViews.** The browser stays sandboxed by its engine; the new touch handling only calls `requestDisallowInterceptTouchEvent`, it does not expose JS bridges.
- **No new permissions.**

## 11. Performance

- **Chat first frame:** removes the synchronous `readText`/`isFile` from `DraftStore.cell` (`data/DraftStore.kt:74–76`) off the composition path.
- **Quote lookup:** `quotedFor` currently filters `items` for every visible bubble (O(visible × items)); the index makes it O(items) once (TODO #71).
- **Person route:** the logs page is only read after the person is `Ready`, and only when the id changes.
- **Drawer:** `topLevelOf` is a `when` on a short string; no allocation per frame.
- **No new polling, no new retries beyond the 3 s quote wait.**
- **Back stack:** `openChat` keeps the stack shallow, which also stops the unbounded growth of chat copies (each copy holds its own `LazyListState` and composition).

## 12. Observability

- `Log.w("Shell", "back stack empty; showing fallback")` when `started && backEntry == null` (once per transition, guarded by a `remember` flag).
- `Log.i("Shell", "reload after empty stack")` on Reload.
- `Log.i("Open", "unknown open=$value")` when a deep link names an unknown screen.
- `Log.i("Call", "ended by leaving the call screen")` when `CallLeave` fires.
- `Log.i("Drafts", "preloaded N drafts")` at app start (no contents).
- No new metrics/crash reporting: the project has no telemetry stack.

## 13. Migrations

- **No database migration.** No Room schema change is needed: the person state is derived, the draft loading is in-memory, and notification extras are not persisted.
- **Strings:** add the few new keys to `app/src/main/res/values/strings.xml`; other locales fall back to English. Run `python3 scripts/check-translations.py` (on Windows, `py -3 scripts/check-translations.py`).
- **Rollback:** every change is code-only and independent; reverting a task's commit restores the previous behaviour without data loss.

## 14. Implementation Steps

Each task is independently reviewable and leaves the app buildable. Tests come first where the behaviour is testable on the JVM.

### Task 1: An honest current route and a fallback destination (#39)

**Files**
- Create: `app/src/main/java/com/past9/phoneaos/ui/screens/EmptyStackScreen.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt`, `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
- Test: `app/src/test/java/com/past9/phoneaos/ShellTest.kt`

**Interfaces**
- Consumes: `NavHostController.currentBackStackEntryAsState()`.
- Produces: `EmptyStackScreen(onReload: () -> Unit)`, nullable `route`, `NavHostController.goShell(route, current: String?)` that navigates when `current == null` and returns `false` only when already on that root.

- [ ] **Step 1: Write the failing stack test.** In `ShellTest`, add `theEmptyStackCanBeReloadedIntoTheChat` and `chatIsReachableWhenTheStackIsEmpty`: in the harness, navigate to `chat`, `nav.popBackStack()`, wait for `nav.currentBackStackEntry == null`, then call `nav.goShell(ChatRoute, null)`; assert a non-null entry with route `chat`. Also assert `nav.goShell(ChatRoute, ChatRoute)` returns `false` without adding an entry.
- [ ] **Step 2: Run it and watch it fail.** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ShellTest"` (Windows: `gradlew.bat testDebugUnitTest ...`). The goShell test fails because the current body navigates even with `current == "chat"`? It returns `false`, which is correct; the first test fails because there is no fallback concept. Keep the failing output.
- [ ] **Step 3: Make `route` nullable in `Root`.** `MainActivity.kt:344` becomes `val route = backEntry?.destination?.route`; `ChatOnScreen.route` is already `String?` (`system/ChatOnScreen.kt:18`), so assign it directly. Change `AppShell`, `ShellBody` and `noticeClearance` to accept `String?` (selection and `noticeClearance` handle `null`).
- [ ] **Step 4: Add the fallback gate.** Add `var started` (set true on the first non-null entry) and `var epoch` to `Root`; wrap the `NavHost` in `key(epoch)`; render `EmptyStackScreen(onReload = { runCatching { nav.openChat() }; epoch++ })` when `started && backEntry == null` (the direct navigation covers a graph that still exists; the epoch covers one that does not). `EmptyStackScreen` uses `ErrorState` (already in `ui/Components.kt:321`) with `onRetry`, `retryTag = "shell-reload"`, an explanatory line and a second action back to the chat (calls the same callback). Add strings only to `values/strings.xml`.
- [ ] **Step 5: Update `goShell` for null.** Replace `if (route == current) return false` with the body in §5; it must navigate when `current == null` and collapse to the root when the target row is current.
- [ ] **Step 6: Log once.** Add the warning from §12, guarded so a recomposition does not repeat it.
- [ ] **Step 7: Re-run.** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ShellTest"` passes, including the existing `chatIsTheStartDestination` and `backFromAScreenLandsOnChat`.
- [ ] **Step 8: Commit.** `Shell: a fallback destination instead of an inferred chat route (#39)`.

**Why:** A route is an observation, not a guess. The fallback is the only screen that can recover from an empty stack, and it keeps the drawer usable.

**Validation:** the new tests, plus the whole `ShellTest`, green.

### Task 2: Consume the launch intent once (#47)

**Files**
- Create: `app/src/main/java/com/past9/phoneaos/system/LaunchIntent.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
- Test: create `app/src/test/java/com/past9/phoneaos/LaunchIntentTest.kt`

**Interfaces**
- Consumes: the extras handled by `MainActivity.handle` (`person`, `miniapp`, `open`, `url`, `Intent.EXTRA_TEXT`, `CaptureIntent` fields).
- Produces: `LaunchIntent.consumed(intent: Intent): Intent`; `onCreate` handles only when `savedInstanceState == null`; both entry points install the consumed intent.

- [ ] **Step 1: Write the failing pure test.** `LaunchIntentTest.consumeRemovesEveryLaunchExtra`: build an intent with `ACTION_SEND`, `EXTRA_TEXT`, `open`, `person`, `miniapp`, `url`; call `consumed`; assert `action == null`, `extras == null || extras.isEmpty`, `data == null`. Add `consumeIsIdempotent`.
- [ ] **Step 2: Run it.** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.LaunchIntentTest"` fails to compile (no object) — expected.
- [ ] **Step 3: Implement `LaunchIntent.consumed`.** Start from `CaptureIntent.cleaned(intent) ?: intent` (so capture extras are not reinstated by the `finally`), then `removeExtra` for each launch key, `action = null`, `data = null` (keep extras that other subsystems own only if a real consumer exists; today none do).
- [ ] **Step 4: Gate `onCreate`.** `if (savedInstanceState == null) handle(intent)`; do not call `handle` again on recreation.
- [ ] **Step 5: Consume in `handle`.** Wrap the body in `try { ... } finally { setIntent(LaunchIntent.consumed(i)) }`; keep the early returns for capture/pair. `onNewIntent` already calls `setIntent` (`MainActivity.kt:156`) — make it set the consumed intent after `handle`, and keep `fsiLaunch` handling.
- [ ] **Step 6: Clear the one-shot holders.** `PeopleNav.open`, `MiniAppsHub.pendingOpen`, `FocusNav` and `RemoteHub.pendingOffer` are cleared when their effect navigates (some already do); add the missing clear so a recomposition does not re-fire.
- [ ] **Step 7: Run the test and the shell tests.** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.LaunchIntentTest" --tests "com.past9.phoneaos.ShellTest"`.
- [ ] **Step 8: Manual rotation check (recorded in the PR description).** Share text into the app, rotate, confirm the draft contains the text once and the person/miniapp/browser route is not re-navigated.
- [ ] **Step 9: Commit.** `Launch: consume the intent so rotation cannot replay it (#47)`.

**Why:** The intent is a command, not state. Once acted on, it must not survive a configuration change.

### Task 3: One `openChat()` (#40, #55, #65)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt`, `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
- Test: `app/src/test/java/com/past9/phoneaos/ShellTest.kt`

**Interfaces**
- Produces: `fun NavHostController.openChat()`.
- Replaces: every `navigate("chat")`/`navigate(ChatRoute)` in `MainActivity` except inside `openChat` itself.

- [ ] **Step 1: Write the failing stack test.** `openingTheChatFromAnywhereKeepsOneEntry`: with the harness, `goShell("home", ...)` then `goShell("tasks", ...)` then `nav.openChat()`; assert `nav.currentBackStack.value.count { it.destination.route == ChatRoute } == 1` and the last entry is `chat`; assert the stack before chat is empty (`nav.previousBackStackEntry == null` in the harness where chat is the start).
- [ ] **Step 2: Run it.** Fails to compile (`openChat` missing).
- [ ] **Step 3: Implement `openChat`** exactly as §5.
- [ ] **Step 4: Replace the call sites.** Run `grep -n 'navigate("chat")' MainActivity.kt` and replace every hit except inside `openChat`. Known on 2026-12-04: 335 (card chat), 465 (shared text), 847 (`startNewChat`), 850 (profile chat), 889 (new-chat confirm), 904–908 (capture ask), 928 and 939 (Home), 1255/1266 (pchat/report fallbacks — replace the whole `popBackStack(); navigate` block), 1278 and 1499 (report/person ask), 1960 (`finish-setup`/`sub` onDone), 2036–2037 (card ask/act); the grep may also surface others — all of them use `openChat()`. Keep `navigate("pchat/...")` untouched. After the change, the grep returns nothing.
- [ ] **Step 5: Re-run** `ShellTest` (all of it) and `./gradlew :app:compileDebugKotlin`.
- [ ] **Step 6: Commit.** `Shell: one openChat for every route into the chat (#40, #55, #65)`.

**Why:** Duplicate chat entries are invisible until Back behaves oddly; a single function makes the invariant enforceable.

### Task 4: Sidebar rows, selection and drawer lifetime (#41, #60)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt`, `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
- Test: `app/src/test/java/com/past9/phoneaos/ShellTest.kt`

**Interfaces**
- Produces: `topLevelOf(route)`, `TopLevelRoutes`; `goShell` collapse; selection by `topLevelOf`; drawer closes on route change.

- [ ] **Step 1: Extend the shell harness.** Add `settings`, `key` and `pchat/{chat}` destinations to `showShell()` (each a simple `Text` with a tag) and buttons for them, so the tests can build a deep stack.
- [ ] **Step 2: Write the failing tests.** (a) `aRowOpensItsOwnRoot`: build `home → settings → key`, then `nav.goShell("tasks", "key")`, then `nav.goShell("home", "tasks")`; assert the current route is `home` and `previousBackStackEntry?.destination?.route == ChatRoute`. (b) `aRowTapOnItselfCollapses`: from `home → settings → key`, `nav.goShell("home", "key")`; assert route `home` and the key entry is gone. (c) `theDeepPageMarksItsRow`: with current `key`, assert the Settings drawer item is selected (`assertIsSelected`). (d) `externalNavigationClosesTheDrawer`: open the drawer, `nav.navigate("tasks")` outside `onGo`, wait, assert `drawer.currentValue == Closed`.
- [ ] **Step 3: Run and confirm failures** with the current `goShell` and raw-route selection.
- [ ] **Step 4: Implement `topLevelOf`/`TopLevelRoutes`** and the new `goShell` (§5). Change `AppDrawerContent`'s `Item(selected = ...)` to compare `topLevelOf(current)`; `ShellTest.drawerMarksTheCurrentRoute` must still pass.
- [ ] **Step 5: Close the drawer on any route change.** In `AppShell`, `LaunchedEffect(current) { if (drawer.currentValue != DrawerValue.Closed) drawer.close() }`; keep `go`'s close (it makes the tap feel immediate).
- [ ] **Step 6: Re-run the whole `ShellTest`**, including `switchingScreensKeepsTheOtherScreenState` (root state still restored) and `backClosesTheDrawerInsteadOfNavigating`.
- [ ] **Step 7: Commit.** `Shell: rows open themselves and the drawer closes on external navigation (#41, #60)`.

**Why:** The drawer is navigation, not tabs: it must land on the row the user tapped, while the row's own state (scroll, filters) is worth keeping.

### Task 5: IME and focus with the drawer, sheets and Back (#42, #43, #57)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt`, `app/src/main/java/com/past9/phoneaos/MainActivity.kt` (pass through nothing new unless a sheet needs it)
- Test: `app/src/test/java/com/past9/phoneaos/ShellTest.kt`, `app/src/test/java/com/past9/phoneaos/ChatHeaderAndComposerTest.kt`

**Interfaces**
- Produces: drawer-open focus clearing; composer IME-close focus clearing; sheet-open focus clearing; a pure predicate `shouldClearFocus(wasIme: Boolean, ime: Boolean, focused: Boolean): Boolean` for the JVM test.

- [ ] **Step 1: Write the failing focus test in `ShellTest`.** Put a `BasicTextField`/`OutlinedTextField` in the shell's content, click it (or request focus), assert it is focused; open the drawer with `drawer.open()`; wait; assert `assertIsNotFocused()` on the field and that the drawer is open.
- [ ] **Step 2: Write the pure test.** `ImeFocusTest` (or the composer test class) asserts `shouldClearFocus(true, false, true) == true`, false for `(false,false,true)`, `(true,true,true)`, `(true,false,false)`.
- [ ] **Step 3: Implement the drawer side.** In `AppShell`, add `LocalSoftwareKeyboardController`/`LocalFocusManager` and the `LaunchedEffect(drawer.targetValue)` from §5. Ensure the permanent drawer branch compiles without a keyboard controller call that would throw (it is a no-op on JVM).
- [ ] **Step 4: Implement the composer side.** Add the IME-transition effect and the `attachMenu` effect from §5. Replace the unused `keyboard` local at `Chat.kt:272` with the one used by the sheet effect, or remove it and declare it inside `MessageComposer`.
- [ ] **Step 5: #57 audit.** Confirm every composer-born sheet goes through `AppSheet`/`AgentSheet`, which already apply `imePadding` (`ui/Sheets.kt:57`). If `NewChatChoice` or the model sheet uses a raw `ModalBottomSheet`, wrap it in `AppSheet`; otherwise record in the PR that no change was needed beyond hiding the IME.
- [ ] **Step 6: Re-run.** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ShellTest" --tests "com.past9.phoneaos.ChatHeaderAndComposerTest"`; the existing `theModelChipAppearsWhileTheBoxIsInUseAndOpensTheSheet` must stay green (the Robolectric IME never reports visible, and the chip still follows `focused`).
- [ ] **Step 7: Commit.** `Composer: the keyboard and the focus leave with the drawer and the sheets (#42, #43, #57)`.

**Why:** The IME is a surface over the app; a focused field behind it keeps the caret and the model chip alive, which is exactly the reported "stuck" state.

### Task 6: A drawer button on top-level screens (#46)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt`, `app/src/main/java/com/past9/phoneaos/ui/Components.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Home.kt`, `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
- Test: `app/src/test/java/com/past9/phoneaos/ChatHeaderAndComposerTest.kt`

**Interfaces**
- Produces: `@Composable fun DrawerMenuButton()`; `SubScreen(title, subtitle, onBack, actions, fab, topLevel = false, content)` — `topLevel` goes immediately before `content` so the trailing lambda still binds; `HomeActions` without `onBack`.

- [ ] **Step 1: Write the failing header test.** `aTopLevelScreenOpensTheDrawer`: `CompositionLocalProvider(LocalDrawer provides rememberDrawerState(Closed)) { SubScreen("Tasks", null, {}, topLevel = true) { } }`; assert a node with content description "Open menu" exists and "Back" does not. Keep/extend `everyScreenButTheChatLeadsBack` (default `topLevel = false`): Back exists, no menu.
- [ ] **Step 2: Run it** — fails to compile (no `topLevel`).
- [ ] **Step 3: Add `DrawerMenuButton`** to `ui/AppUi.kt` next to `LocalDrawer`: returns early when `LocalDrawer.current == null`; otherwise an `IconButton` with `Icons.Rounded.Menu`, `stringResource(R.string.ui_open_menu)`, opening the drawer in a `rememberCoroutineScope`.
- [ ] **Step 4: Use it in `SubScreen`.** Add `topLevel: Boolean = false` immediately before `content` (the signature is `title, subtitle, onBack, actions, fab, content` — `ui/Components.kt:267`); `navigationIcon = { if (topLevel) DrawerMenuButton() else IconButton(onBack) { ArrowBack } }`. Change the stale comment at `Components.kt:262–265` to the new rule.
- [ ] **Step 5: Home.** Drop the `onBack?.let { ArrowBack }` block (`Home.kt:214–218`) and call `DrawerMenuButton()` in the header; in `MainActivity.kt:928–951` stop passing `onBack`, and remove `HomeActions.onBack` (`Home.kt:138`) plus its named-argument uses in tests.
- [ ] **Step 6: Chat stays as it is.** The chat's menu (`Chat.kt:741–747`) already goes through `ChatActions.onMenu` and is covered by `ChatHeaderAndComposerTest`; leave it unchanged (it satisfies #46). The browser keeps its page Back arrow (`ui/screens/BrowserUi.kt:118`) and gets no menu (decision 25).
- [ ] **Step 7: Set `topLevel = true`** on the `SubScreen` calls for the drawer rows: tasks, calendar, lists, habits, memory, routines, connections, settings, approvals. Leave pushes (person, key, linked, style, page, recordings, inbox, places, people, miniapps, notifications) at `false`; the browser and the chat have their own bars.
- [ ] **Step 8: Re-run the header tests and `ShellTest`.**
- [ ] **Step 9: Commit.** `Shell: top-level screens open the drawer; pushes go back (#46)`.

**Why:** The drawer button is the discoverable path to the sidebar; relying on an edge gesture contradicts the shell's own design.

### Task 7: Person states (#44)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Person.kt`
- Test: create `app/src/test/java/com/past9/phoneaos/PersonStatesTest.kt`

**Interfaces**
- Produces: `PersonUi` sealed interface and `@Composable fun PersonRoute(state: PersonUi, logs: List<PersonLog>, logCount: Int, actions: PersonActions, now: Long, ...)`; the route uses `rememberLoaded(id)`.
- Consumes: `People.personLookup(id)` (`people/People.kt:191–196`), `logsPage`, `logCount`.

- [ ] **Step 1: Write the failing state tests.** `PersonStatesTest` composes `PersonRoute(PersonUi.Loading, actions)`, asserts a loading indicator (tag `person-loading`) and no empty text; `Missing` shows `EmptyState` with a Back action that fires; `Corrupt` shows an `ErrorState` explaining the row cannot be opened and a Back action; `Ready` shows the person's name. Use a fake `Person` (the model is a data class; construct the minimum fields the screen reads).
- [ ] **Step 2: Run it** — fails to compile.
- [ ] **Step 3: Add `PersonUi` + `PersonRoute`** to `ui/screens/Person.kt`; `PersonScreen` stays as the `Ready` body. Add the `person-loading` test tag and strings (values only).
- [ ] **Step 4: Rewrite the route** at `MainActivity.kt:1473–1508`: collect `peopleRows`; `val ui = rememberLoaded(id, peopleRows) { when (val l = g.people.personLookup(id)) { is PersonLookup.Found -> PersonUi.Ready(l.person); PersonLookup.Missing -> PersonUi.Missing; is PersonLookup.Corrupt -> PersonUi.Corrupt(l.id) } } ?: PersonUi.Loading`; remove the auto-`popBackStack` block; load `logs`/`logCount` only when `ui is PersonUi.Ready`, with `rememberLoaded(ui.person.id)`; `onDelete` keeps its explicit pop.
- [ ] **Step 5: Ensure `rememberLoaded` never runs the lookup on the main thread** (`ui/Loads.kt:27–31` already hops to `Loads.io`).
- [ ] **Step 6: Re-run** `PersonStatesTest` and the full `testDebugUnitTest` subset that touches people (grep for `PersonScreen` tests).
- [ ] **Step 7: Commit.** `People: loading, missing and unreadable are different screens (#44)`.

**Why:** `PersonLookup` was designed to separate "gone" from "cannot open"; the UI must not collapse them into a blank screen.

### Task 8: Quote jump that sees the new page (#45, #59)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt`
- Test: create `app/src/test/java/com/past9/phoneaos/ChatJumpTest.kt`

**Interfaces**
- Produces: `private suspend fun awaitRow(rows: State<List<Row_>>, key: String, timeoutMs: Long = 3000): Int?`; `jumpTo` reads `rowsState.value`.

- [ ] **Step 1: Write the failing UI test.** Build 80 alternating user/agent items; the last agent item's meta has `replyTo` = the first user id and `late = true`; compose `ChatScreen(items, ...)`; wait for the first-open phase; click the quote card (locate by the quoted text or its content description); `rule.mainClock.advanceTimeBy(2000)`; assert the "message not loaded" string does not exist and the first message is displayed.
- [ ] **Step 2: Run it** — with the captured `rows` it times out and shows the notice (the failure the user reported).
- [ ] **Step 3: Replace the capture.** `val rowsState = rememberUpdatedState(rows)`; inside `scope.launch`, `withTimeoutOrNull(3000) { snapshotFlow { rowsState.value }.map { it.indexOfFirst { r -> r.key == "i$id" } }.first { it >= 0 } }`; on non-null, `animateScrollToItem`.
- [ ] **Step 4: Guard the -1 (#59).** In the phase-1 branch (`Chat.kt:348–351`), `if (rows.isEmpty()) return@LaunchedEffect` before `scrollToItem(rows.size - 1)`; keep the existing guard at `:356`.
- [ ] **Step 5: Re-run** `ChatJumpTest`, `ChatSearchTest` and `ChatOpenTest`.
- [ ] **Step 6: Commit.** `Chat: quote jumps follow the page that is loading (#45, #59)`.

**Why:** `rows` is recomputed from state; the coroutine must observe the state, not the list value captured when the click happened.

### Task 9: Back closes search; a new conversation starts clean; the send control keeps its gesture (#53, #58, #56, #66, #72)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt`, `app/src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt`, `app/src/main/java/com/past9/phoneaos/MainActivity.kt`
- Test: `app/src/test/java/com/past9/phoneaos/ChatSearchTest.kt`, `ChatHeaderAndComposerTest.kt`, `app/src/test/java/com/past9/phoneaos/ConversationEpochTest.kt`

**Interfaces**
- Produces: `AgentRuntime.conversationEpoch: StateFlow<Int>` incremented by `newConversation`, `clearConversation` and `restoreConversation`; `ChatScreen(conversationEpoch: Int = 0, ...)`; `BackHandler(enabled = searchOpen)`; `KeyboardOptions(imeAction = ImeAction.Send)`.

- [ ] **Step 1: Write the failing search/back test.** In `ChatSearchTest`, open the search panel, press Back, assert the panel is gone and the chat content is still there (the test composes `ChatScreen`, not the NavHost).
- [ ] **Step 2: Write the epoch test.** `ConversationEpochTest` asserts the flow starts at 0 and increments on each of the three calls (use a `TestScope`; `newConversation` is suspend, `clearConversation` launches).
- [ ] **Step 3: Implement the epoch** in `AgentRuntime` next to `clearConversation` (`AgentRuntime.kt:1862`) and `newConversation` (`:1875`); expose it; `MainActivity` collects it and passes it to `ChatScreen`; wrap the chat composable in `key(epoch)` or apply a `LaunchedEffect(epoch)` that resets `phase`, `pinnedStart`, `markerId`, `seenIds` and re-pins the baseline.
- [ ] **Step 4: Add the search `BackHandler`** immediately before `if (searchOpen) ChatSearchResults(...)` (`Chat.kt:426`): `BackHandler(enabled = searchOpen) { searchOpen = false; searchQuery = ""; searchHits = emptyList() }`.
- [ ] **Step 5: Send on the IME action (#56).** Hoist `canSend`/`normalTap` above the `BasicTextField` (they currently follow it at `:1862–1893`); add `keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send)`, `keyboardActions = KeyboardActions(onSend = { if (canSend) normalTap() })` to the field at `:1854`.
- [ ] **Step 6: Consume the horizontal flick (#66).** In the send control's `pointerInput` (`:1904–1922`), accumulate `dx = c.position.x - down.position.x` alongside `dy`; consume when `abs(dx) > viewConfiguration.touchSlop` or `dy > 8f`, so a horizontal flick cannot reach the drawer.
- [ ] **Step 7: Decide #72 and document it.** Keep focus/keyboard after send; add a comment beside `normalTap` explaining that consecutive messages are the use case, and that #42/#43 own the other exits. No behaviour change.
- [ ] **Step 8: Re-run** the four chat test classes plus `ShellTest`.
- [ ] **Step 9: Commit.** `Chat: search closes on Back, a new conversation resets, the box owns its gestures (#53, #56, #58, #66, #72)`.

**Why:** Each of these is a small state machine that currently ignores an input the user can see.

### Task 10: Modal routes, the call, the camera, the Home swipe and WebViews (#48, #49, #50, #51, #52)

**Files**
- Create: `app/src/main/java/com/past9/phoneaos/ui/DrawerSafeWebView.kt`
- Modify: `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt`, `app/src/main/java/com/past9/phoneaos/MainActivity.kt`, `app/src/main/java/com/past9/phoneaos/camera/Camera.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/HomeNeeds.kt`, `app/src/main/java/com/past9/phoneaos/miniapps/MiniAppScreens.kt`, `app/src/main/java/com/past9/phoneaos/browser/BrowserEngine.kt`
- Test: create `app/src/test/java/com/past9/phoneaos/ModalRoutesTest.kt`, `app/src/test/java/com/past9/phoneaos/NeedSwipeTest.kt`

**Interfaces**
- Produces: `ModalRoutes`, `isModalRoute(route)`, `endsCallOnLeave(from, to)`, `DrawerSafeWebView`, a direction-gated `NeedSwipe`.

- [ ] **Step 1: Write the pure tests.** `isModalRoute("call") == true`, `isModalRoute("miniapps")`, `isModalRoute("miniapp/3")`, `isModalRoute("report?path=/x")`, `isModalRoute("recordings?box=main")`; `isModalRoute("browser")`/`"pchat/1"`/`"chat"`/`"home"` == false. `endsCallOnLeave("call","home") == true`, `("call","browser") == false`, `("home","call") == false`.
- [ ] **Step 2: Write the swipe test.** Compose `NeedSwipe` around a card (make it `internal` if it is currently `private`, so the test can compose it); `swipeRight()` does not call `onDismiss`; `swipeLeft()` past the threshold does.
- [ ] **Step 3: Implement modal gating.** Add `ModalRoutes`/`isModalRoute` to `ui/AppUi.kt`; `ModalNavigationDrawer(gesturesEnabled = !isModalRoute(current))`. Keep the permanent-drawer branch untouched.
- [ ] **Step 4: End the call on leave.** In `Root`, track the previous route (`var prevRoute`); on each route change call `if (endsCallOnLeave(prev, route)) { g.call.end(); Log.i("Call", ...) }`. Keep the Back confirm sheet in `CallScreen` (`ui/screens/Voice.kt:190–192`).
- [ ] **Step 5: Camera one-finger drags.** In the overlay's `awaitEachGesture` (`camera/Camera.kt:262–274`), track `dx`/`dy`; when one pointer is down and `abs(dx) > viewConfiguration.touchSlop && abs(dx) > abs(dy)`, consume the change and keep the frozen frame.
- [ ] **Step 6: Home swipe direction gate.** Replace `SwipeToDismissBox` in `NeedSwipe` (`HomeNeeds.kt:238–261`) with a `Box` + `offset` + `pointerInput` that claims a drag only after it moves left past touch slop, animates back otherwise, and calls `onDismiss` past 40% width. Keep the visual threshold and the end-to-start-only behaviour.
- [ ] **Step 7: WebViews keep their drags.** Add `class DrawerSafeWebView(context: Context) : WebView(context)` overriding `onTouchEvent` (on `ACTION_DOWN`, `parent?.requestDisallowInterceptTouchEvent(true)`, then `super`), mirroring `CardSheetWebView` (`ui/CardViews.kt:189–201`). Use it in `BrowserEngine.newWebView()` (`browser/BrowserEngine.kt:82`, used at `:77` and `:158`) and in `MiniAppScreens.kt:238`.
- [ ] **Step 8: Re-run** the new tests plus `CameraAttachmentsTest`, `CallControlsTest`, `backClosesTheDrawerInsteadOfNavigating`.
- [ ] **Step 9: Commit.** `Shell: modal routes keep their gestures; the call, camera and WebViews behave (#48–#52)`.

**Why:** A full-window drawer gesture cannot be allowed to steal a call, a zoom, a dismiss or a page pan; the route classification is the one place that decides.

### Task 11: External navigation, deep links, pairing offer and drawer Back (#54, #61, #68, #69, #70)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt`, `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt`, `app/src/main/java/com/past9/phoneaos/triggers/Reminders.kt`, `app/src/main/java/com/past9/phoneaos/inbox/InboxActions.kt`
- Test: create `app/src/test/java/com/past9/phoneaos/OpenRouteTest.kt`, `app/src/test/java/com/past9/phoneaos/DrawerBackTest.kt`

**Interfaces**
- Produces: `parseOpen(value: String?): String?` with `KnownOpenRoutes`; `shouldAutoOpenChat(route: String?, resumed: Boolean): Boolean`; `drawerBackEnabled(current: DrawerValue, target: DrawerValue): Boolean`; `"link"` destination; `open=tasks`/`open=inbox` extras.

- [ ] **Step 1: Write the pure tests.** `parseOpen("tasks") == "tasks"`, `parseOpen("nonsense") == null`; `shouldAutoOpenChat("report", true) == false`, `("chat", true) == true`, `(any, false) == false`; `drawerBackEnabled(Closed, Open) == true`, `(Open, Open) == true`, `(Closed, Closed) == false`.
- [ ] **Step 2: Pairing offer route.** In `Root`, remove the `offer?.let { ...; return }` block (`MainActivity.kt:237–242`); add `LaunchedEffect(offer) { if (offer != null) nav.navigate("link") { launchSingleTop = true } else nav.popBackStack("link", inclusive = false) }` after `nav` exists; add `composable("link") { LinkScreen(onBack = { pendingOffer.value = null; nav.popBackStack() }, onLinked = { pendingOffer.value = null; nav.popBackStack() }, offerText = offer ?: "") }`, plus `BackHandler { pendingOffer.value = null; nav.popBackStack() }` inside the destination so system Back also clears the offer.
- [ ] **Step 3: Morning summary gate.** Replace `if (morningNow && route != "chat") nav.navigate("chat")` (`:460`) with `if (morningNow && shouldAutoOpenChat(route, ChatOnScreen.resumed)) nav.openChat()`.
- [ ] **Step 4: Give a bare `open` extra a consumer, then validate it.** Today `handle` (`:173–231`) only puts `open` into `incoming` for `ACTION_SEND` (`:229–230`), so a notification PendingIntent carrying only `open=tasks` would be ignored: at the end of `handle` (before the ACTION_SEND branch, so it cannot double-handle), add `if (i.action != Intent.ACTION_SEND) i.getStringExtra("open")?.let { incoming.value = null to it }`. In the `incoming` effect (`:462–469`), replace `runCatching { nav.navigate(open) }` with `val dest = parseOpen(open); if (open != null && dest == null) AppNotice.say(getString(R.string.open_unknown, open)) else dest?.let { nav.navigate(it) }`. `KnownOpenRoutes` lists the real destinations: `chat`, `home`, `tasks`, `calendar`, `lists`, `habits`, `memory`, `routines`, `settings`, `approvals`, `places`, `people`, `notifications`, `connections`, `miniapps`, `inbox`, `focus`, `browser`. `parseOpen` maps those values only; anything else returns `null` and logs.
- [ ] **Step 5: Notification extras.** In `Reminders.kt:698–702` add `.putExtra("open", "tasks")`; in `InboxActions.kt:84–90` add `.putExtra("open", "inbox")`. Both are consumed by the generic `open` branch from Step 4 (the intent has no `ACTION_SEND`, so the branch fires before the send check).
- [ ] **Step 6: Drawer Back during the animation.** `BackHandler(enabled = drawerBackEnabled(drawer.currentValue, drawer.targetValue))` in `AppShell` (replacing `drawer.isOpen`).
- [ ] **Step 7: Re-run** the new tests and `ShellTest`.
- [ ] **Step 8: Commit.** `Shell: offers, deep links and notifications land where they say (#54, #61, #68–#70)`.

**Why:** External entry points are the paths that bypass the drawer's own close and the user's current flow; they need explicit rules.

### Task 12: Back to the origin, and a task that opens when already on Tasks (#62, #67)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/MainActivity.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/HomeNeeds.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Tasks.kt`
- Test: `app/src/test/java/com/past9/phoneaos/ShellTest.kt`, create `app/src/test/java/com/past9/phoneaos/TaskFocusTest.kt`

**Interfaces**
- Produces: `TaskFocus.id: MutableStateFlow<Long?>` + `TaskFocus.open(id)`; `TasksScreen` collects it; pchat Back `if (!nav.popBackStack()) nav.openChat()`; Focus push from Home.

- [ ] **Step 1: Write the failing tests.** `TaskFocusTest`: `TaskFocus.open(7)` then `id.value == 7`, and a collector receives it. `ShellTest`: add a `pchat` destination, navigate chat → pchat, `nav.popBackStack()`, assert chat; simulate a pchat with no chat below by clearing and navigating `pchat` directly, then the fallback lands on chat.
- [ ] **Step 2: Implement `TaskFocus`** as a `MutableStateFlow` in `HomeNeeds.kt` (replace the volatile and `take()`), update `TasksScreen` to `LaunchedEffect(Unit) { TaskFocus.id.collect { t -> if (t != null) { tab = ...; openTask = t } } }` and clear after consuming; keep the initial value path for the first open.
- [ ] **Step 3: Home need navigation.** `MainActivity.kt:939` becomes `TaskFocus.open(t.itemId); nav.navigate(Routes.Tasks) { launchSingleTop = true }` — no `goShell`, so it works when Tasks is already current.
- [ ] **Step 4: pchat Back.** Replace the fallback block (`:1255`) with `onBack = { if (!nav.popBackStack()) nav.openChat() }`; keep `report`'s Back as `popBackStack()` and use `openChat()` for its ask/act (already in Task 3).
- [ ] **Step 5: Focus as a push.** `MainActivity.kt:944` (`onFocus = { go(Routes.Focus) }`) becomes `onFocus = { nav.navigate(Routes.Focus) { launchSingleTop = true } }`; from anywhere else that opens Focus, keep `goShell` only if it is a row (it is not).
- [ ] **Step 6: Re-run** the new tests and `ShellTest`.
- [ ] **Step 7: Commit.** `Shell: back returns to the origin and a task focus reaches Tasks (#62, #67)`.

**Why:** A one-shot volatile is invisible to an already-composed screen; a flow is the smallest observable replacement.

### Task 13: Loading is not empty (#63)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/Loads.kt`, `app/src/main/java/com/past9/phoneaos/MainActivity.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/People.kt` (`PeopleScreen` at `:106`), `ui/screens/Memory.kt` (`MemoryScreen` at `:170` and `:405`), `ui/screens/Notifications.kt` (`:43`), `ui/screens/Connections.kt` (`:148`), plus the handoff surface (locate it with `grep -n handoff MainActivity.kt`; if it renders inline, migrate only its loading flag — there is no `HandoffScreen` composable)
- Test: create `app/src/test/java/com/past9/phoneaos/LoadedTest.kt`, plus one state test per migrated screen

**Interfaces**
- Produces: `Loaded<T>` and `rememberLoad`; screens take `Loaded<...>` or a `loading`/`absent` distinction.

- [ ] **Step 1: Write the failing helper test.** `LoadedTest`: `rememberLoad` starts `Loading`, then `Ready(value)`; a null loader result becomes `Absent`; an exception becomes `Failed` (use a `TestScope`/Compose test with `runTest`).
- [ ] **Step 2: Implement `Loaded`/`rememberLoad`** in `ui/Loads.kt`, reusing `rememberLoaded`'s `produceState` + `Loads.io`; do not delete `rememberLoaded` (other call sites use it).
- [ ] **Step 3: Add a shared loading body.** `@Composable fun LoadingState(modifier)` with a centred `CircularProgressIndicator` and a test tag `state-loading`; place it in `ui/Components.kt` next to `EmptyState`.
- [ ] **Step 4: Migrate the screens.** For each: the state holder becomes `Loaded<X>`; `Loading` renders `LoadingState`; `Absent` renders the existing empty state; `Failed` renders `ErrorState` with retry; `Ready` renders the list. Update `MainActivity`'s `remember(...)`/`collectAsState` plumbing accordingly. Start with People (`MainActivity.kt:1437–1470`, `ui/screens/People.kt:106`) and Memory (`:1509`, `ui/screens/Memory.kt:170`/`:405`), then Notifications (`:1006`, `Notifications.kt:43`), Connections (`:1620`, `Connections.kt:148`) and the handoff surface (locate as described in Files).
- [ ] **Step 5: Write one state test per migrated screen**: with `Loaded.Loading`, the "nothing here" text must not exist; with `Absent`, it must.
- [ ] **Step 6: Re-run** the helper and screen tests.
- [ ] **Step 7: Commit.** `Screens: say loading instead of showing a false empty state (#63)`.

**Why:** `null` currently means both "not read yet" and "genuinely nothing", and a first frame that says "no memories" is a lie the user remembers.

### Task 14: Drafts and file checks off the main thread (#64)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/data/DraftStore.kt`, `app/src/main/java/com/past9/phoneaos/App.kt`, `app/src/main/java/com/past9/phoneaos/ui/Composer.kt`, `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt`
- Test: create `app/src/test/java/com/past9/phoneaos/DraftPreloadTest.kt`

**Interfaces**
- Produces: `DraftFiles.cell(key)` memory-only; `DraftFiles.preload(scope)`; `Cell.preloaded(text)`; `DraftStore.preload(scope)`.

- [ ] **Step 1: Write the failing test.** Write a draft file into a temp dir, `DraftStore.init(dir)`, assert `cell("main").value` no longer blocks (returns the empty initial value) and `preload` (with a test dispatcher) fills it; assert a cell the user typed into is not overwritten by the preload.
- [ ] **Step 2: Implement `Cell`/`cell`/`preload`.** `Cell` already implements `MutableState<String>` and saves on every setter write (`data/DraftStore.kt:60–71`). Keep that. Add a `touched` flag set in the `value` setter, and `fun preloaded(text: String)` that writes the backing `inner.value` directly (no save) only when `inner.value.isEmpty() && !touched`. `cell(key)` constructs `Cell(key, "")` and never reads disk; `preload` lists `*.txt`, decodes each name with `URLDecoder` (the writer uses `URLEncoder`, `:58`), reads each file inside `withContext(Loads.io)`, and calls `preloaded`.
- [ ] **Step 3: Start it at app start.** In `App.onCreate` after `DraftStore.init(...)` (`App.kt:215`), call `DraftStore.preload(scope)`.
- [ ] **Step 4: Remove the remaining main-thread exists checks on the chat path.** Grep the chat composition for `File(`/`exists()`; move any check (the screenshot path noted in TODO #64, `Chat.kt` around 800–820) into `Loads.io` or a `produceState`.
- [ ] **Step 5: Re-run** `DraftPreloadTest`, `ChatClearTest`, `ChatActionsTest`.
- [ ] **Step 6: Commit.** `Drafts: read on IO once instead of inside the chat's first frame (#64)`.

**Why:** The chat is the app's most-used screen; a synchronous file read in its composition is a guaranteed first-frame stall on a slow phone.

### Task 15: Quote lookup by index (#71)

**Files**
- Modify: `app/src/main/java/com/past9/phoneaos/ui/screens/Chat.kt`
- Test: `app/src/test/java/com/past9/phoneaos/ChatOpenTest.kt` (or a new `QuoteIndexTest.kt`)

**Interfaces**
- Produces: `fun quoteMap(items: List<ChatItem>, byId: Map<Long, ChatItem>): Map<Long, ChatItem>`; `quotedFor` delegates to it.

- [ ] **Step 1: Write the failing equivalence test.** Build 200 items with random `replyTo`/`late`/`branch` metadata; assert `quoteMap(items, byId)` equals the old per-item `quotedFor` results for every id.
- [ ] **Step 2: Extract `quotedFor`'s body** into a helper that takes the id→position index; `quotedFor` becomes `quoteMap(...)[item.id]`.
- [ ] **Step 3: Compute it once in `ChatScreen`.** `val quotes = remember(items, byId) { quoteMap(items, byId) }`; pass `quotes[item.id]` to the bubble composables instead of calling `quotedFor` per row.
- [ ] **Step 4: Re-run** the equivalence test and `ChatOpenTest`.
- [ ] **Step 5: Commit.** `Chat: quote lookup is one pass, not one per bubble (#71)`.

**Why:** The message list is long by design; an O(items) scan per visible bubble turns scrolling into a quadratic problem.

### Task 16: Strings, backlog and the written decisions

**Files**
- Modify: `app/src/main/res/values/strings.xml`, `TODO.md`, `docs/plans/history/` (move this plan when done), `README.md` only if a user-visible behaviour changed enough to document
- Test: `python3 scripts/check-translations.py`

**Interfaces**
- Produces: the final set of strings; the backlog reflects what landed.

- [ ] **Step 1: Collect the new strings.** From Tasks 1, 2, 7, 11: the empty-stack title/line, the unknown-open notice, the person loading/missing/corrupt lines and the reload label if `ui_retry` is not enough. Add them to `values/strings.xml` only; do not touch `%1$s` placeholders.
- [ ] **Step 2: Run the translation check.** `python3 scripts/check-translations.py` (Windows: `py -3 ...`); fix any placeholder/escaping error.
- [ ] **Step 3: Update `TODO.md`.** Remove the lote-4 items that landed, or move the section to `docs/plans/history/` if the whole lote is done; keep the follow-ups that remain (for example, any deliberately deferred item from #48–#72).
- [ ] **Step 4: Record the two vetoed defaults in the plan history:** rows open their root (#41) and send keeps the keyboard (#72), with their flip paths.
- [ ] **Step 5: Commit.** `Docs: lote 4 landed; translations and backlog updated`.

**Why:** The repository's own convention is that finished plans move to `docs/plans/history/`, and the translation gate is part of "done".

## 15. Risks and Impacts

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| `openChat()` changes the Back behaviour users rely on (e.g. returning from a card to the screen they came from) | Medium | Medium | It only pops destinations above the chat; opening the chat from a task pops the task. Accepted: the chat is the app's home, and the drawer reaches the task again. Cover it in the acceptance criteria. |
| Collapsing the current row loses a page the user expected to return to | Medium | Low | The row root's state is kept; the deep page is reachable again in two taps. Vetoable decision #5. |
| `key(epoch)` recreates the NavHost and loses the chat's scroll/focus on Reload | Low | Low | Reload is a recovery path, not a routine one; the chat re-opens and lands on the latest. |
| Disabling drawer gestures on a modal route strands a user who does not know Back | Low | Medium | Every modal route keeps its own Back/End control; the call's Back still asks. |
| Custom `NeedSwipe` regresses the task-completion gesture | Medium | Medium | The direction/threshold test mirrors the old `positionalThreshold = 0.4f`; run the Home/task UI tests and screenshot the state. |
| `WindowInsets.isImeVisible` differs across APIs (targetSdk 28, actual devices) | Medium | Medium | The focus clearing is guarded by a true→false transition and only when `focused`; no behaviour change if the inset never reports. |
| Draft preload races with a user typing immediately | Low | Low | `touched` guard; the preload never overwrites non-empty text. |
| Migrating five screens to `Loaded` touches many call sites | High | Medium | One screen per commit inside Task 13; `rememberLoaded` stays for the rest of the app. |
| The new strings without translations trip the translation gate | Medium | Low | Run `check-translations.py` before the commit; English fallback is the project's behaviour. |
| A test on an empty back stack is not representative of a real bug | Low | Low | The test also covers the `goShell(null)` path, which is the actual click a user makes on Chat when the stack is empty. |

Blast radius: `MainActivity`, `AppUi`, `Components`, `Home`, `Chat`, `Person`, `HomeNeeds`, `Tasks`, `Browser`, `MiniAppScreens`, `Camera`, `Voice` (read-only), `Reminders`, `InboxActions`, `AgentRuntime`, `DraftStore`, `App`, `Composer`, `Loads`, `strings.xml`, tests. No wear, no host, no schema.

## 16. Test Strategy

- **Unit (JVM, no Compose):** `testTopLevelOf` (null, chat, pchat, key, page, person, miniapp, unknown), `isModalRoute`, `endsCallOnLeave`, `parseOpen`, `shouldAutoOpenChat`, `drawerBackEnabled`, `LaunchIntent.consumed`, `DraftFiles.preload`, `quoteMap` equivalence, `Loaded` transitions.
- **Compose/Robolectric:** ShellTest (empty stack, openChat idempotence, row root, selection, external drawer close, drawer focus clearing, drawer Back mid-animation); ChatHeaderAndComposerTest (top-level menu vs push Back, attach sheet focus, model chip unchanged); ChatSearchTest (Back closes search); ChatJumpTest (quote scroll, old and new page); PersonStatesTest (four states); NeedSwipeTest (right vs left); screen state tests for the five `Loaded` migrations.
- **Instrumented:** none required; the existing `CrossOriginIsolationDeviceTest` stays the only device test. Manual checks: rotation after share/person/miniapp/browser link; call opened, drawer gesture attempted, Back; a WebView page panned horizontally.
- **New fixtures/infrastructure:** none beyond the shell harness extensions (settings/key/pchat routes) and a fake `Person`. No new dependency.
- **Commands:** `./gradlew testDebugUnitTest` (whole suite), `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ShellTest"` per task; `python3 scripts/check-translations.py`; `./gradlew :app:connectedDebugAndroidTest` only if a WebView behaviour is in doubt.

## 17. Acceptance Criteria

- [ ] With an empty back stack, the screen shows an explanation and a Reload action; Reload lands on the chat; the drawer never marks Chat while the fallback is showing.
- [ ] Tapping Chat from the drawer after visiting Home, a task and a profile always shows the chat, with exactly one `chat` entry in the back stack; Back from the chat leaves the app.
- [ ] Visiting Home → Settings → Change key, then Tasks, then tapping Home opens Home (not the key page), and Home is marked selected.
- [ ] With the composer focused, opening the drawer hides the keyboard and clears focus; closing the drawer does not reopen the keyboard.
- [ ] With the composer focused, opening the attach sheet hides the keyboard; the model sheet still opens.
- [ ] After the system Back hides the keyboard, the cursor and the model chip disappear together; tapping the field brings both back.
- [ ] Every drawer row below 840dp shows a menu button (the browser keeps its page Back, decision 25); every pushed screen shows Back; no screen shows both as its navigation icon.
- [ ] Opening a person shows loading then content; a missing row shows a Back action, never a blank screen; a corrupt row explains the problem; switching between two person routes never shows the previous person.
- [ ] Quoting an old message scrolls to it in both directions; the "message not loaded" notice appears only after a real timeout.
- [ ] Rotating after a share/person/miniapp/browser launch does not re-navigate or duplicate the draft text.
- [ ] The drawer cannot be dragged open on a call, miniapps, a report or recordings; a live call ends when left for anything except the browser.
- [ ] A pairing offer appears inside the shell; dismissing it returns to the screen the user was on.
- [ ] An unknown `open=` value shows a notice; a reminder notification opens Tasks; an inbox notification opens the inbox.
- [ ] Tapping a need's task while already on Tasks opens that task.
- [ ] People, memory, notifications, connections and handoff show a loading state before their first result, never a false empty state.
- [ ] `./gradlew testDebugUnitTest` is green; `python3 scripts/check-translations.py` passes.

## 18. Final Checklist

- [ ] All sixteen tasks executed and each validated by its command.
- [ ] Tests added/updated and passing; no existing shell/chat test deleted without a documented replacement.
- [ ] `./gradlew assembleDebug` clean (the debug build is the compile gate; there is no CI build).
- [ ] `python3 scripts/check-translations.py` passes.
- [ ] Strings follow the `values/` convention and preserve placeholders.
- [ ] No `targetSdk`, signing, wear, jniLibs or runtime-asset change.
- [ ] `TODO.md` updated; this plan moved to `docs/plans/history/` when the lote closes.
- [ ] No project convention violated (package-per-concern, one class per file, tools shape, work plans in `docs/plans/`).

## 19. Outcome (2026-12-05)

Every task landed. The two vetoable decisions were kept and are recorded here so the flip is cheap:

- **Rows open their root (#5, #41).** Leaving a row saves only that row's root (`popBackStack(here, inclusive = true, saveState = true)`); a row never restores another row's deep page. Flip: save the whole stack and restore the last page.
- **Sending keeps the keyboard and the focus (#13, #72).** Documented beside `normalTap` in `MessageComposer`; the keyboard leaves with the drawer and the composer sheets (#42, #43). Flip: clear focus and hide the IME in the send callback.

Deviations and their reasons are in `shell-navigation-ime-2026-12-04.handoff.md` (fields GAPS), next to this file.
