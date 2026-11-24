# Plan: Shell, Feedback and Tasks (TODO 9.1 + 9.6 + 9.2/9.7, P0/P1)

- **Status:** READY FOR IMPLEMENTATION
- **Date:** 2026-11-23
- **Scope:** Three TODO nodes that ship as one change: **9.1** (chat becomes the app's home and every top-level screen gets the bar and the sidebar), **9.6** (one feedback surface for the whole shell, selected state everywhere, stable list keys), **9.2 + 9.7** (the Tasks screen: swipe completes instead of hiding, tap opens the task instead of completing it, one rendering per task, delete, done paging, search and filters).
- **Goal:** A person opens the app on the chat, reaches Tarefas, Memoria, Rotinas, Conexoes or Configuracoes without ever seeing a back arrow that lies about where it goes, marks a task done by swiping it (and takes it back with one tap), taps a task to *read and change* it instead of ticking it by accident, and never sees the same task described two different ways on two screens.
- **Architecture:** One shell composable (`ui/AppUi.kt`) owning the drawer, the bar slot and the single transient surface; one pure presentation layer (`ui/TaskPresentation.kt`) that decides how a task reads everywhere; one row composable (`TodoLine`) used by Home, the Tasks list, the goal card and the done list; the existing `AppNotice` grows an action and a duration instead of a second snackbar system.
- **Tech Stack:** Kotlin 2.2.10, Compose Material 3 1.5.0-alpha29 (Navigation Compose 2.8.9, `PermanentNavigationDrawer`/`ModalNavigationDrawer`, `SwipeToDismissBox`), Room 2.7.0 (no schema change), JUnit 4 + Robolectric 4.16.1 + Roborazzi 1.75.0.
- **Spec:** `TODO.md` nodes "9.1 O chat nao e um destino", "9.6 Feedback e consistencia", "9.2 + 9.7 Tarefas", plus the appendix (transversal rules, product decisions 9-15).

## Decisions to veto

One line per row of section 3, in row order. The thirteen marked `default - vetoable` are the ones a flip turns into a sentence rather than a rewrite; the rest are recorded here so no row is invisible.

1. **Row 1 - back on the chat exits the app.** Chat is the start destination, so it is the one screen whose back leaves the app (platform convention for a home destination); every other top-level route pops to it first. Flip: trap back on chat with a `BackHandler` that does nothing (a home you cannot leave), or keep "home" as the start destination (9.1 undone).
2. **Row 2 - route ids do not change.** `chat`, `home`, `tasks`, `memory`, `routines`, `connections`, `browser`, `settings` stay, because `system/ChatOnScreen.kt:24` compares `route == "chat"` and three features read it (`Reminders.kt:190,281`, `ReminderRingService.kt:69`, `Phone.kt:67`). Flip: rename `home` to `today` now (safe for `ChatOnScreen`, but it is 9.5's job and touches every test fixture).
3. **Row 3 - the first tab keeps the label `home_tab_home` ("Home") until 9.5.** Flip: introduce `home_tab_today` in this change (8 more locale keys for a screen 9.5 redesigns anyway).
4. **Row 4 - ONE transient surface: `AppNotice` with an optional action**, not a Material `SnackbarHost`. `AppNotice` already *is* the app's toast replacement (`ui/Sheets.kt:212-233`, 20 call sites) and no `SnackbarHost` exists anywhere. Flip: add `Scaffold` + `SnackbarHost` and migrate 20 call sites to it in this change.
5. **Row 5 - 4 s for a plain notice, 10 s for one with undo.** Flip: 3 s / 6 s (matches nothing else) or "until dismissed" (a permanent banner for every tick).
6. **Row 6 - the bar shows on all eight drawer destinations, and highlights only the four.** Routines/Connections/Apps/Browser/Settings are top-level destinations reached from the sidebar; hiding the bar there would make the drawer the only way back to the chat. Flip: bar only on chat/home/tasks/memory and an empty gap elsewhere.
7. **Row 7 - the drawer is permanent from `widthClass() == EXPANDED`** (1280dp fixtures) and modal with edge drag below it. Flip: always modal (a floating hamburger on a tablet), or permanent from MEDIUM (840dp, where the pane width starts to hurt the chat).
8. **Row 8 - the done list is a growing render window** (`rememberSaveable` limit, +30 per tap) over the Flow that already holds every task, not a second DAO cursor. `TaskDao.tasks()` (`data/Db.kt:187`) already delivers the full list into `MainActivity`, so a cursor would add a second source of truth and a remote-sync ripple. Flip: `TaskDao.donePage(before, limit)` (correct long term, but it belongs to 9.3's data work).
9. **Row 9 - delete is confirmed, never undone; completion is undone, never confirmed.** A deleted row cannot come back with its id under remote sync (`remote/DataOps.kt:25-34` sends an upsert and the computer answers with a new id), so an "Undo delete" would lie. Flip: undo-delete locally and accept that a linked phone restores a copy with a new id.
10. **Row 10 - `TaskLine` is deleted and `TodoLine` becomes the only task row.** Flip: keep both and fix the strings twice (the divergence 9.7 exists to end).
11. **Row 11 - swipe is end-to-start only, at 40% of the width**, with a per-kind label behind it (`Done` / `Got it` / `Dismiss`). Flip: 25% (accidental ticks while scrolling) or both directions with different meanings.
12. **Row 12 - a task's hidden state no longer reaches disk.** `NeedStore` keeps `q`/`b` keys (a card, a block acknowledgement) and holds in-flight `t` keys in memory only, cleared by `prune` when the done row arrives. Flip: keep persisting `t` keys (the "cleared but not done" state 9.2 removes).
13. **Row 13 - task editing happens inside `TaskSheet`** (a mode switch: summary -> fields -> save), not on a new screen. Flip: a `TaskEditScreen` route (a second back-stack entry for one form).
14. **Row 14 - search and filter are client-side over the list already in memory**, `remember(tasks, query, filter)`, no DB query and no debounce. Flip: a `TaskDao.search(query)` query (needed only once someone has thousands of tasks).
15. **Row 15 - the notifications screen stops scanning packages on the main thread**: a new `system/AppIndex.kt` loads launcher apps on `Dispatchers.IO` and icons render through Coil's `rememberDrawablePainter`. Flip: leave `MainActivity.kt:601-611` alone (a `PackageManager` + 200 bitmap decodes inside `remember {}`).
16. **Row 16 - `SheetField` delegates to `AppTextField`** and therefore changes its look from the custom surface to the outlined field, keeping the uppercase eyebrow above it. Flip: keep the surface and re-implement `supportingText` + error border by hand (more code, same result).
17. **Row 17 - a top-level screen reached through a stack push keeps its arrow** (Settings -> Notifications, Memory -> page, People -> person). Only the six drawer destinations get the menu icon. Flip: a menu icon on every screen, so the arrow never appears twice, but a user who pushed from Settings can no longer go back.
18. **Row 18 - completion undo restores the exact previous status** (`doing`/`blocked`/`todo`), not always `todo`. Flip: always `todo` (silently demotes a task that was in progress).
19. **Row 19 - no database change at all**; `AppDb` stays `version = 4`, `4.json` is not regenerated. Flip: store the done window or the filter in the database (state that dies with the process anyway).
20. **Row 20 - completion and undo both go through `DataOps.updateTask`**, so a linked computer sees the tick and its reversal like any other edit. Flip: write straight to Room (the computer would drift from the phone until the next sync).
21. **Row 21 - Home's swipe calls the same `onToggle` completion path as the checkbox**, not a Home-only action. Flip: a separate `onCompleteFromHome` (two ways to mean "done", two places for the undo to be forgotten).
22. **Row 22 - the notice stays visual**; nothing announces it through TTS. Flip: speak every notice (noise on each tick, and the state change is already visible on screen).

## Review Focus

The seven ways this change goes wrong; each has a named test in section 16.

1. **A tab switch quietly loses what the user was doing** - the old `go(r)` popped to `home`, so the Tasks tab re-opened on "Mine" with a closed sheet. Now it is `popUpTo("chat") { saveState }` + `restoreState`. Test: `switchingTabsKeepsTheOtherTabsState`.
2. **The chat stops being treated as "in front of the user"** - `ChatOnScreen.showing()` (`system/ChatOnScreen.kt:24`) drives reply notifications and the reminder ring. Renaming the route, or navigating to `"chat"` with a different route id, silently starts buzzing the phone while the user reads the chat. Test: `chatRouteIsStillTheStringChat`.
3. **A swipe deletes data** - the pre-change gesture wrote a preference and removed the card while the task stayed open; the new gesture completes the task. Both are wrong done halfway: completing without undo, or acknowledging a block in a way that marks the task done. Tests: `swipeCompletesAndUndoRestoresThePreviousStatus`, `blockSwipeNeverChangesTaskStatus`.
4. **A tap completes a task by accident** - the exact defect of `Tasks.kt:75` + `Home.kt:407`. Test: `tappingTheRowOpensTheSheetAndOnlyTheBoxTicks`.
5. **The same task reads two ways** - Home says "2 days late" in red, the list says "Mon 3 Mar". Test: `latenessIsTheSameInEveryRendering`.
6. **The shell unmounts on every navigation** - if the drawer, the bar or the notice host live inside the `NavHost`, they are recreated (and their state lost) on each tab switch. Test: `barStaysMountedAcrossTabs`, and manually: switch tabs and watch the notice stay up.
7. **A disabled primary button with no reason** - `Routines.kt:188` and the new task form. Test: `disabledPrimaryAlwaysShowsWhy`.

## Global Constraints

Every step inherits these; none may be traded away for a shorter diff.

- **No visible literal in Kotlin** (product decision 15). Every new string goes into `app/src/main/res/values/strings_*.xml` and all 55 `values-<locale>/` folders, then `python scripts/check-translations.py` must exit 0 (it fails on a missing key, a changed placeholder, or English left over). Preserve `%1$s`, `%d`, `%%`, HTML tags and escaped apostrophes.
- **`targetSdk = 28` is deliberate**; no permission is added and `AndroidManifest.xml` is not touched by this plan.
- **`route == "chat"` is load-bearing** (`system/ChatOnScreen.kt:24`, read by `triggers/Reminders.kt:190,281`, `triggers/ReminderRingService.kt:69`, `system/Phone.kt:67`, `remote/RemoteSession.kt:957`).
- **`DesignTokensTest` fails the build** on a `ModalBottomSheet`/`AlertDialog`/`Toast` outside `ui/Sheets.kt` or a stock `OutlinedTextField`/`TextField` outside `ui/Sheets.kt`. Every new sheet goes through `AppSheet`/`ConfirmSheet`; every new field through `AppTextField`/`SheetField`.
- **Touch targets**: 48dp minimum. `ChoiceChips` currently fixes 40dp (`ui/Sheets.kt:275`) and is used by every date/reminder picker - this plan raises it.
- **Lists**: every `items()` gets a `key`; no unbounded list renders every row; no `PackageManager`, disk or bitmap work inside `remember {}` or a composable body.
- **No new dependency.** No Paging, no navigation library change, no icon set beyond `material-icons-extended` (already a dependency).
- **"Done"** = `./gradlew testDebugUnitTest` green, diff reviewed, `python scripts/check-translations.py` exit 0. There is no CI.
- **Roborazzi** records only with `roborazzi.test.record=true` (already set in `app/build.gradle.kts`); a green run can still write no images, so the files are checked on disk.
- Do not revert or rewrite the uncommitted reminder work on this branch (`data/Db.kt`, `ui/screens/Tasks.kt`, `triggers/Reminder*`, `tools/TaskTools.kt`, `remote/DeviceTools.kt`, strings in `values-*/strings_app.xml`): this plan edits the same files on top of it.

## 1. Context

**Today the chat is one destination among eight, and it is not the first one.**

- `MainActivity.kt:571` `NavHost(nav, startDestination = "home")`; `MainActivity.kt:543` `fun go(r: String) { if (r == "home") nav.popBackStack("home", false) else nav.navigate(r) { popUpTo("home"); launchSingleTop = true } }` - every tab switch throws away the previous tab's state.
- `MainActivity.kt:553` `val barRoutes = setOf("home", "tasks", "memory", "routines", "connections")`; `MainActivity.kt:1046-1049` renders `HomeBar` inside `AnimatedVisibility(route in barRoutes)`. Chat is *not* in the set, so from the chat there is no bar at all.
- `ui/screens/Home.kt:475-496` `HomeBar(current, onGo, onTalk, modifier)` = a `HorizontalFloatingToolbar` with five icon-only `ToggleButton`s (home/tasks/memory/routines/connections) and a `VibrantFloatingActionButton(onTalk)` that navigates to the chat. Five places plus a talk button was the pre-9.1 answer to "where do I go".
- `ui/AppUi.kt` (57 lines) is a complete `AppDrawer`: header, six `NavigationDrawerItem`s built from existing `ui_nav_*` strings and a `NavCounts` badge. **It has zero call sites**; `MainActivity.kt:18-19` imports `ModalNavigationDrawer` and `rememberDrawerState` and uses neither. `ui/AppUi.kt:51-57` hardcodes `selected = false`.
- Back from a top-level screen is the platform's: `MainActivity.kt:294-295` derives `route` from the back stack, and nothing intercepts it, so back from `home` finishes the activity.
- `system/ChatOnScreen.kt:24` `fun showing() = (resumed && route == "chat") || assistShowing`; `MainActivity.kt:298-301` writes `ChatOnScreen.route` from the nav graph on every route change. This string is the difference between "a reply buzzes the phone" and "the user is reading it".

**Every screen draws its own top bar, and the one shared composable is `SubScreen`.**

- `ui/Components.kt:186` `fun SubScreen(title, subtitle, onBack, actions, fab, content)` = `Scaffold` + `LargeFlexibleTopAppBar` with `navigationIcon = IconButton(onBack) { ArrowBack }`. Used by Tasks, Memory (list and page), Routines, Connections, Settings, People, Person, Notifications, Report, LinkUi (two), SubSetup, MiniApps and MainActivity's style screen (`MainActivity.kt:980`) - sixteen call sites, one seam.
- `ui/screens/Chat.kt:414-451` `ChatTopBar(...)` draws its own `Surface` row whose first child (`:418`) is `IconButton(onClick = actions.onMenu) { Icon(ArrowBack, chat_back_to_home) }`; `MainActivity.kt:654` binds `onMenu = { nav.popBackStack() }`.

**There is no transient feedback surface at all.**

- `ui/Sheets.kt:212-233`: `object AppNotice { val text = MutableStateFlow<Pair<String, Long>?>; fun say(line) }` and `@Composable fun AppNoticeHost(modifier)` (4 s auto clear, `inverseSurface` surface, tap to dismiss). **`AppNoticeHost` has zero call sites** and there is no `SnackbarHost`/`SnackbarHostState`/`Snackbar` anywhere in `app/src/main`. So all ~20 `AppNotice.say(...)` calls are invisible today.
- Consequence for 9.2: `TaskActions.onDelete` exists and is wired to a working `ops.deleteTask` (`MainActivity.kt:678`), but no screen renders a button for it, and no surface could confirm or undo it.

**Tasks is a read-mostly list with two ways to lose data and one way to get stuck.**

- `ui/screens/Tasks.kt:75` `item { AppCard { todo.forEach { TodoLine(it, today, actions.onToggle) } } }` - `onOpen`/`onMore` omitted, so `ui/screens/Home.kt:407` falls into `Modifier.clickable { onToggle(t) }`: **tapping a task's text completes it**. The same line proves the intended behaviour for the Home cards, where `onOpen` is passed (`Home.kt:224`).
- `ui/screens/Tasks.kt:79` `done.take(30).forEach { TaskLine(it, actions) }` - silent truncation, no count, no "more".
- `ui/screens/Tasks.kt:129` `TaskLine(t, actions)` is a second row rendering: no lateness, no `onOpen`, its own sub-line. `GoalCard` (`:124`) and the agent tab (`:90`) use it too.
- `ui/screens/Tasks.kt:150-189` `TaskSheet` is the only place with the reminder intensity, escalation state, "later 1 hour" and "stop" - and it is reachable **only** from Home, through `TaskFocus` (`ui/screens/HomeNeeds.kt:184-187`, taken at `Tasks.kt:55`). From the Tasks list there is no path to it.
- No search, no filter beyond Mine/Agent, no completion undo, no delete, no edit: `dueLabel` (`Tasks.kt:47`) is the only lateness signal in the list, and it is a plain date.
- `ui/screens/Home.kt:394-417` `TodoLine(t, today, onToggle, onOpen = null, onMore = null)` already has the right contract - a tap opens, a hold or the more button opens the sheet, only the box ticks - with `home_overdue_on` in red for late items (`:400-406`). That colour logic lives nowhere else.

**The Home gestures are the 9.2 defect in place.**

- `ui/screens/HomeNeeds.kt:191-211` `NeedSwipe(label, onCleared, modifier, content)` builds `SwipeToDismissBox` with default direction flags, so **both** directions dismiss, and its background always says `home_need_clear` ("Clear") with a `Close` icon (`:200-207`). The card inside also answers tap and long-press (`Home.kt:188-200`), so a diagonal drag during a vertical scroll can dismiss it.
- `clear(n)` (`Home.kt:128`) calls `store.dismiss(n)`, which writes `key -> sig` into `SharedPreferences("home_needs")` (`HomeNeeds.kt:141`). The Room row is untouched; Tasks reads the unfiltered flow, so the task reappears there - "cleared" and "done" are two different things, and only one of them is visible to the user.
- `home_need_drop_task` (`strings_more.xml:241`) says the quiet part out loud: "Clear it from Home without ticking it off".

**9.6's smaller debts, with current lines.**

- `ui/screens/Memory.kt:123` `items(kinds) { FilterChip }` - no key; `:97-100` `shown = remember(memories, query, kind, unsortedOnly) { filter + Recall.rank(...) }` recomputes the ranking on the main thread on every keystroke.
- `ui/screens/Machines.kt:84` `LaunchedEffect(machines.map { it.id })` - a new list instance every recomposition restarts the effect.
- `ui/screens/People.kt:48-49` computes `daysQuiet` per row in `filter`, again in `sortedByDescending`, and again per membership test in `rest` - the same date maths three times per row.
- `MainActivity.kt:601-611`: the `notifications` route calls `packageManager.queryIntentActivities`, `getApplicationInfo`, `getApplicationLabel` and `getApplicationIcon(...).toBitmap(96, 96)` for ~200 packages **inside `remember {}` in composition**, on the main thread, and keeps every bitmap alive in `PhoneApp.icon: ImageBitmap?` (`ui/screens/Notifications.kt:27`).

**And the field/sheet vocabulary is missing the pieces 9.7 needs.**

- `ui/Sheets.kt:37-65` `AppSheet(icon, eyebrow, title, onDismiss, primary, primaryEnabled, onPrimary, shape, secondary, content)` - the `secondary` slot is the action row (text buttons) under the primary, already used for "ask the agent".
- `ui/Sheets.kt:166-180` `ConfirmSheet(icon, eyebrow, title, line, confirm, onConfirm, onDismiss, cancel, destructive)` - the delete confirmation primitive, already in the app.
- `ui/Sheets.kt:187-210` `AppTextField(... label, supportingText, isError, enabled ...)` - already carries everything a form needs.
- `ui/Sheets.kt:237-261` `SheetField(value, onChange, label, placeholder, big, minLines, singleLine, ...)` - `Column { Text(label.uppercase()); Surface { BasicTextField } }`: the label is a **sibling** `Text` with no `semantics`, and there is no error or supporting slot. TalkBack reads an unnamed text box.
- `ui/Sheets.kt:267-279` `ChoiceChips(options: List<Triple<String, String, ImageVector?>>, selected, onSelect, label)` - `Modifier.height(40.dp)` on every chip.

**Tests that pin the APIs this plan changes** (all in the flat `app/src/test/java/com/past9/phoneaos/` tree): `AuditShotsTest.kt:378,401,407,419,422`, `BackAndInsetsTest.kt:68`, `I18nShotsTest.kt:74`, `ScreensTest.kt:115,117,208,211,212,268`, `TabletScreensTest.kt:85`, `TaskShotsTest.kt:58,63`, `HomeNeedsTest.kt:94-113`, `HomeNeedsShotsTest.kt:95`.

## 2. Goal and Non-Goals

**Goal**

- Opening the app lands on the chat, with the four places (`Chat`, `Home`, `Tarefas`, `Memoria`) always one tap away and marked as the current one.
- The sidebar is the way to everything else (Rotinas, Conexoes/Apps, Browser, mini-apps, Configuracoes) with its badges, on every top-level screen, closing on navigate.
- One arrow idiom: the bar and the sidebar for top level, the arrow for a push.
- One transient surface for the whole app, mounted once, able to carry an action - so "Done - Undo" works on every screen.
- From Tarefas: tap a task to read and change it (title, notes, date/time, reminder intensity, snooze, stop), tick only with the box, delete with a confirmation, find with search and filters, and reach every done task.
- Swiping a to-do on Home completes it (with undo); swiping a block acknowledges it; swiping a card dismisses it. Nothing on Home leaves the Tasks list in a state the user cannot see or reverse.
- The same task reads identically on Home, in the list and in the sheet.

**Non-Goals**

- The "Hoje" redesign (9.5): Home keeps its structure, its greeting and its agent card; only its gestures and its row rendering change.
- "Nova conversa" with a 10 s undo (9.4), the chat overflow menu contents, memory search redesign, settings reorganisation.
- Bulk edit, multi-select, recurring tasks, drag-and-drop reordering, task priorities/estimates (nodes 4/5), Paging or any new dependency.
- Any database change; any permission; any manifest change.
- Renaming `home` to `today`, or the first bar tab to "Hoje" (9.5).

## 3. Decisions

| # | Decision | Source | Alternatives considered | Rationale |
|---|---|---|---|---|
| 1 | `startDestination = "chat"`; back on the chat exits the activity, back on any other top-level route lands on the chat (the bar's `popUpTo("chat")` chain gives this for free), back on a push pops to its parent | user-confirmed (TODO 9.1) | Keep `"home"` as the start | The node's whole point: the chat is where the app opens, and a home destination must be exitable |
| 2 | Route ids unchanged (`chat`, `home`, `tasks`, `memory`, `routines`, `connections`, `browser`, `settings`) | default - vetoable | Rename `home` -> `today` now | `ChatOnScreen.showing()` compares the literal `"chat"` (`system/ChatOnScreen.kt:24`) and four features depend on it |
| 3 | The first tab keeps the existing `home_tab_home` label until 9.5 renames the screen | default - vetoable | Add `home_tab_today` now | 8 locale keys for a label 9.5 rewrites with the screen |
| 4 | One transient surface: `AppNotice` gains `action`, `onAction` and `durationMs`; `AppNoticeHost` mounts once in the shell. No `SnackbarHost` | default - vetoable | Material `SnackbarHost` + migrate 20 call sites | `AppNotice` is already the app's toast replacement with its own inverse-surface look and 20 call sites; a second system would duplicate the decision and half the messages would stay invisible |
| 5 | Plain notice 4 s, notice with an action 10 s (the same window decision 12 gives "Nova conversa") | default - vetoable | 3 s / 6 s; dismiss-only | An undo nobody can reach is not an undo; 10 s is long enough to notice and short enough not to become a banner |
| 6 | The bar renders on all eight drawer destinations (chat, home, tasks, memory, routines, connections, browser, settings) and highlights only the four; pushes (settings sub-pages, person, memory page, recordings, style, report, call, `pchat/`) hide it | default - vetoable | Bar only on the four | Every drawer destination must offer a way back to the chat without the edge drag, and a push must not offer a tab bar that would abandon the parent screen |
| 7 | Drawer: `PermanentNavigationDrawer` when `widthClass() == EXPANDED`, `ModalNavigationDrawer` with edge drag below it; no hamburger where the drawer is permanent | user-confirmed (TODO 9.1 "sidebar fixa a partir de EXPANDED") | Always modal; permanent from MEDIUM | The chat pane already tops out at `Readable.CHAT` (760dp); 840dp is where a rail starts to cost the conversation |
| 8 | The done list is a growing render window (`rememberSaveable` limit = 30, +30 per tap) plus the total count, over the Flow that already holds every task | default - vetoable | `TaskDao.donePage(before, limit)`; keep `.take(30)` | `TaskDao.tasks()` (`data/Db.kt:187`) already delivers every row to `MainActivity`; a cursor adds a second source of truth and a `remote/DataOps` ripple for no user-visible win at current sizes |
| 9 | Delete has a confirmation (`ConfirmSheet`, `destructive = true`) and no undo; completion has undo and no confirmation | default - vetoable | Undo-delete | A reinserted row cannot keep its id under remote sync (`remote/DataOps.kt:25-34` upserts and the computer answers with a new id), so "Undo delete" would be a lie on a linked phone |
| 10 | `TodoLine` becomes the single task row for Home, the open list, the done list, the goal card and the agent tab; `TaskLine` is deleted | user-confirmed (TODO 9.7 "one rendering") | Keep both, fix the strings twice | Two renderings is the defect; one function with one label source cannot drift |
| 11 | Swipe is end-to-start only (`enableDismissFromStartToEnd = false`), `positionalThreshold = { it * 0.4f }`, and the background label comes from the caller: `Done` (to-do), `Got it` (agent block), `Dismiss` (card) | user-confirmed (product decision 10: drag = complete) + default - vetoable for the 40% | 25% threshold; both directions; keep "Clear" everywhere | One direction and a labelled background make the gesture legible before the finger lifts; the meaning must match what the row is |
| 12 | `NeedStore` persists only keys with no task behind them (`q` card, `b` block); a `t` key is held in memory as "in flight" and pruned when the done row arrives | default - vetoable | Keep persisting `t` keys | "Cleared but still open in Tasks" is the state 9.2 deletes; the in-memory entry only prevents a one-frame snap-back while the write lands |
| 13 | Editing a task happens inside `TaskSheet` (summary -> fields -> save), saved through a new `TaskActions.onSave(TaskRow)` | default - vetoable | A `TaskEditScreen` route | One form, one sheet, no extra back-stack entry, and the reminder controls stay in the same place |
| 14 | Search and filters are client-side over the in-memory list: `remember(tasks, query, filter)`, no debounce, no DAO query | default - vetoable | `TaskDao.search(query)`; `derivedStateOf` + debounce | Filtering a few hundred rows is cheaper than the first keystroke's frame budget; a debounce would make typing feel laggy, and a query belongs to 9.3 |
| 15 | The notifications screen loads launcher apps in a new `system/AppIndex.kt` on `Dispatchers.IO` (labels + icon `Drawable`s, cached and invalidatable) and renders icons with Coil's `rememberDrawablePainter` | evidence (transversal performance rule: no `PackageManager`/bitmap decode in composition) | Keep `MainActivity.kt:601-611` | ~200 `getApplicationInfo` + `toBitmap` calls on the main thread inside `remember {}` is a visible jank on cold start of that route |
| 16 | `SheetField` delegates to `AppTextField` (gaining `isError`, `supportingText`, `enabled` and `Modifier.semantics { contentDescription = label }`), keeping the uppercase eyebrow above it | evidence (TODO 9.7) | Keep the custom surface and re-implement error/supporting by hand | The TODO names this inheritance; one field implementation means the error style and the a11y contract exist once |
| 17 | `SubScreen` gains `topLevel: Boolean = false`; when true the nav icon is a menu (opening the drawer) instead of an arrow, and it disappears entirely where the drawer is permanent | default - vetoable | Menu icon on every screen | A push must keep its arrow or the user cannot return to the parent; the drawer destinations need the menu |
| 18 | Completion undo restores the exact previous `status` (`todo`/`doing`/`blocked`) | default - vetoable | Always restore `todo` | A task in progress must not be demoted by an undo |
| 19 | No database change: `AppDb` stays `version = 4`; the done window, the filter and the search text live in `rememberSaveable` | evidence (`data/Db.kt:221-238`, and the state is per-visit) | Store the window/filter in settings | Nothing here is per-user data |
| 20 | Completion writes through the existing `DataOps.updateTask` path (local or linked), so the undo is the mirror write with the previous row | evidence (`remote/DataOps.kt:19-23`) | Write straight to Room | A linked phone must see the completion and its undo like any other edit |
| 21 | Home's swipe for a to-do calls the same `onToggle` completion path as the checkbox (one status change, one undo), not a separate Home-only action | user-confirmed (product decision 10) | A separate `onCompleteFromHome` | One action, one state, one undo |
| 22 | No new voice/TTS behaviour: the notice is visual only, and every action it offers is also reachable from the screen it belongs to | evidence (transversal a11y rule: TTS never the only channel) | Speak the notice | An announcement for every tick is noise; the state change is already visible |

## 4. Architecture

```
MainActivity (Activity)
  drawerState = rememberDrawerState(Closed)
  AppShell(agentName, counts, current = route, onGo = ::go, drawer = drawerState,
           showBar = route in TOP_LEVEL, noticeBottom = barPad, bar = { HomeBar(route, ::go) })
    +- widthClass() == EXPANDED ? PermanentNavigationDrawer : ModalNavigationDrawer(gestures on)
    +- AppDrawer(agentName, counts, current, go)          // selected = route == current
    +- Column { RemoteTroubleBar?; Box(weight 1f) { NavHost(...) } }     // content
    +- bar()          // overlaid at BottomCenter, exactly as today
    +- AppNoticeHost(offset above the bar)
    +- AppNoticeHost(bottom = noticeBottom)              // the ONE transient surface
    +- CompositionLocalProvider(LocalDrawer provides drawerState)

NavHost(startDestination = "chat")
  chat | home | tasks | memory | routines | connections | browser | settings   <- TOP_LEVEL (bar + menu)
  style | notifications | people | person | memory page | recordings | report | call | pchat/<x>  <- push (arrow)

route -> ChatOnScreen.route (unchanged: "chat" still means the chat)

TasksScreen
  filter/search (rememberSaveable) -> TaskPresentation.filterTasks (pure)
  open list   : LazyColumn items(key = "t<id>") { TodoLine(onOpen -> TaskSheet, onMore -> TaskSheet) }
  done list   : LazyColumn items(key = "t<id>", limit = window) { TodoLine } + "n more" + total
  goal cards  : GoalCard { TodoLine }
  TaskSheet   : summary | edit (title, notes, due) | reminder chips | snooze/stop | Delete -> ConfirmSheet

TodoLine -> TaskPresentation.subFields(t, now) -> one label source for Home, list, sheet
             tick -> onToggle -> DataOps.updateTask(done) + AppNotice("Done", "Undo", 10 s)
```

## 5. Contracts

### 5.1 Shell (`ui/AppUi.kt`, modify)

```kotlin
data class NavCounts(val tasks: Int = 0, val memories: Int = 0, val routines: Int = 0, val apps: Int = 0)

/** The drawer, for a screen deep in the tree that needs to open it (SubScreen). Null where the drawer is permanent. */
val LocalDrawer = staticCompositionLocalOf<DrawerState?> { null }

/** The eight routes that get the bar and the menu icon. */
val TopLevelRoutes = setOf("chat", "home", "tasks", "memory", "routines", "connections", "browser", "settings")

/** The four the bar shows, in order. */
val BarRoutes = listOf("chat", "home", "tasks", "memory")

@Composable
fun AppShell(
    agentName: String,
    counts: NavCounts,
    current: String?,
    onGo: (String) -> Unit,
    drawer: DrawerState,
    showBar: Boolean,
    noticeBottom: Dp,
    bar: @Composable () -> Unit,
    content: @Composable () -> Unit,          // the column: RemoteTroubleBar + the NavHost box
)

/** The drawer's rows only, so both containers can use them. */
@Composable
fun AppDrawerContent(agentName: String, counts: NavCounts, current: String?, onGo: (String) -> Unit)

/** The modal shell used below EXPANDED. */
@Composable
fun AppDrawer(agentName: String, counts: NavCounts, current: String?, onGo: (String) -> Unit)
// = ModalDrawerSheet(drawerContainerColor = surfaceContainerLow) { AppDrawerContent(...) }
```

Behaviour: `AppShell` picks permanent vs modal from `widthClass()` - `PermanentNavigationDrawer(drawerContent = { PermanentDrawerSheet { AppDrawerContent(...) } })` or `ModalNavigationDrawer(drawerState = drawer, drawerContent = { AppDrawer(...) }, gesturesEnabled = true)`; `onGo` closes the drawer (`scope.launch { drawer.close() }`) before calling the host's navigation; `AppDrawerContent.row(route, label, badge)` passes `selected = route == current`.

**Layout parity with today:** the body is `Box(Modifier.fillMaxSize()) { content(); if (showBar) Box(Modifier.align(Alignment.BottomCenter)) { bar() }; AppNoticeHost(Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp).padding(bottom = noticeBottom)) }`. The bar **overlays** the content exactly as `MainActivity.kt:1046-1049` does today, so every screen keeps padding its own lists by `barClearance` (`ui/Components.kt:181-182`) and nothing gains or loses space. `noticeBottom` is `barPad` while the bar shows and `navInset + 12.dp` when it does not, computed in `MainActivity` where `barHeightPx`/`navInset` already live (`MainActivity.kt:556-560`).

### 5.2 Feedback (`ui/Sheets.kt`, modify)

```kotlin
data class Notice(
    val id: Long,
    val text: String,
    val action: String? = null,
    val onAction: (() -> Unit)? = null,
    val durationMs: Long = 4_000,
)

object AppNotice {
    val current = MutableStateFlow<Notice?>(null)
    fun say(text: String)                                                   // 4 s, no action (existing call sites unchanged)
    fun say(text: String, action: String, durationMs: Long = 10_000, onAction: () -> Unit)
    fun dismiss(id: Long)                                                   // ignores a newer notice
}

@Composable
fun AppNoticeHost(modifier: Modifier = Modifier)   // no internal navigationBarsPadding: the shell owns the offset
```

`AppNoticeHost` renders `Text(notice.text)` + `TextButton(notice.action) { onAction(); dismiss() }` inside the existing inverse-surface `Surface`; the auto-clear effect keys on `notice.id` (not on a timestamp pair) and re-arms for `durationMs`. Tap anywhere still dismisses.

```kotlin
@Composable
fun SheetField(
    value: String, onChange: (String) -> Unit, label: String, placeholder: String = "",
    big: Boolean = false, minLines: Int = 1, singleLine: Boolean = false,
    modifier: Modifier = Modifier, keyboard: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    secret: Boolean = false, mono: Boolean = false, maxLines: Int = Int.MAX_VALUE,
    isError: Boolean = false, supportingText: String? = null, enabled: Boolean = true,
)   // = Column { eyebrow Text(label.uppercase()); AppTextField(label = null, modifier = Modifier.semantics { contentDescription = label }, isError, supportingText, enabled, ...) }

@Composable
fun ChoiceChips(options: List<Triple<String, String, ImageVector?>>, selected: String?, onSelect: (String) -> Unit, label: String? = null)
// unchanged signature; chips become Modifier.heightIn(min = 48.dp)
```

### 5.3 Presentation (`ui/TaskPresentation.kt`, new, pure, no Android)

```kotlin
enum class Lateness { NONE, TODAY, TOMORROW, LATE }
enum class SubField { BLOCKED, LATE, DUE, NOTES, YOURS }

fun lateness(dueAt: Long?, now: Long, zone: ZoneId = ZoneId.systemDefault()): Lateness
fun subFields(t: TaskRow, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<SubField>
fun dueLabel(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String        // moved from Tasks.kt:47, same output

enum class TaskFilter { OPEN, TODAY, LATE, DONE }
fun filterTasks(tasks: List<TaskRow>, filter: TaskFilter, query: String, now: Long, zone: ZoneId): List<TaskRow>
fun nextWindow(shown: Int, total: Int, step: Int = 30): Int                   // min(total, shown + step)
```

Rules the pure tests pin: `LATE` when `dueAt` is before today's start; `TODAY` for today's date; `TOMORROW` for tomorrow; `NONE` for anything later or absent. `subFields` order is `BLOCKED`, `LATE`, `DUE`, `NOTES`, `YOURS`; `DUE` is omitted when `LATE` is present (the late label carries the date); `YOURS` only when `owner == "user" && goalId != null`. `filterTasks` sorts open tasks by `dueAt` (nulls last) then `createdAt`, done tasks by `updatedAt` descending; `query` matches title or notes, case-insensitive, trimmed.

### 5.4 Tasks (`ui/screens/Tasks.kt`, modify)

```kotlin
data class TaskActions(
    val onBack: () -> Unit = {},
    val onToggle: (TaskRow) -> Unit = {},
    val onSave: (TaskRow) -> Unit = {},                              // new
    val onAdd: (String, Long?, String) -> Unit = { _, _, _ -> },
    val onDelete: (TaskRow) -> Unit = {},
    val onAsk: (String) -> Unit = {},
    val onReminder: (TaskRow, String, Long?) -> Unit = { _, _, _ -> },
)

@Composable
fun TasksScreen(
    goals: List<GoalRow>, tasks: List<TaskRow>, actions: TaskActions,
    startTab: Int = 0, bottomPadding: Dp = 120.dp, states: List<ReminderStateRow> = emptyList(),
)

@Composable
internal fun TaskSheet(t: TaskRow, actions: TaskActions, state: ReminderStateRow? = null, onDismiss: () -> Unit)
```

`TasksScreen` keeps its signature (existing test call sites compile). `TaskSheet` gains an edit mode and a Delete button in its `secondary` slot; Apagar closes the sheet and raises `confirmDelete: TaskRow?` at screen level, rendered as `ConfirmSheet(destructive = true, confirm = stringResource(R.string.routines_delete), title = stringResource(R.string.tasks_delete_title, t.title), line = stringResource(R.string.tasks_delete_line), onConfirm = { actions.onDelete(t) })`.

`Home.kt`:

```kotlin
@Composable
fun TodoLine(
    t: TaskRow, today: LocalDate, onToggle: (TaskRow) -> Unit,
    onOpen: () -> Unit, onMore: () -> Unit,          // no longer nullable
    modifier: Modifier = Modifier,
)

@Composable
fun HomeBar(current: String, onGo: (String) -> Unit, modifier: Modifier = Modifier)   // onTalk removed
```

`ui/Components.kt`:

```kotlin
@Composable
fun SubScreen(
    title: String, subtitle: String?, onBack: () -> Unit,
    topLevel: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    fab: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
)
```

### 5.5 Home gestures (`ui/screens/HomeNeeds.kt`, modify)

```kotlin
/** What a swipe means for this need. */
sealed interface NeedSwipeAction { data class Complete(val task: TaskRow) : NeedSwipeAction; data object Acknowledge : NeedSwipeAction; data object Dismiss : NeedSwipeAction }

@Composable
fun NeedSwipe(
    label: String,                 // what the row is, for the a11y sentence
    actionLabel: String,           // what the swipe will do: Done / Got it / Dismiss
    icon: ImageVector,
    onSwiped: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
)

class NeedStore(load: () -> String?, save: (String) -> Unit) {
    val hidden: StateFlow<NeedHidden>
    fun dismiss(n: Need)                 // q/b -> persisted; t -> in-memory in-flight only
    fun snooze(n: Need, until: Long)
    fun restore(key: String)             // undo for a card dismissal
    fun prune(items: List<ChatItem>, tasks: List<TaskRow>, now: Long)   // clears in-flight t keys and closed q/b keys
}
```

`SwipeToDismissBox(state = rememberSwipeToDismissBoxState(positionalThreshold = { it * 0.4f }), enableDismissFromStartToEnd = false, enableDismissFromEndToStart = true, onDismiss = { onSwiped() }, ...)` - verified against material3 1.5.0-alpha29 (`SwipeToDismissBox` overload with both enable flags and a `(SwipeToDismissBoxValue) -> Unit` callback exists in the artifact this project resolves).

### 5.6 App index (`system/AppIndex.kt`, new)

```kotlin
object AppIndex {
    /** Launcher apps with their label and icon, read off the main thread and cached for the process. */
    suspend fun launcherApps(context: Context): List<PhoneApp>     // withContext(Dispatchers.IO)
    fun invalidate()
}
```

`PhoneApp` (`ui/screens/Notifications.kt:27`) changes `icon: ImageBitmap?` to `icon: Drawable?`; the screen renders `Image(rememberDrawablePainter(app.icon), null, Modifier.size(36.dp))`.

### 5.7 Host wiring (`MainActivity.kt`, modify)

```kotlin
val drawer = rememberDrawerState(DrawerValue.Closed)
fun go(r: String) {
    if (r == route) { scope.launch { drawer.close() }; return }
    nav.navigate(r) { popUpTo("chat") { saveState = true }; launchSingleTop = true; restoreState = true }
}
fun setStatus(t: TaskRow, status: String) {                 // the one completion path, with undo
    val before = t
    ops.updateTask(t.copy(status = status, updatedAt = now))
    if (status == "done") AppNotice.say(
        text = getString(R.string.tasks_done), action = getString(R.string.ui_undo),
        onAction = { ops.updateTask(before) },
    )
}
```

`NavHost(nav, startDestination = "chat")`; `barRoutes` deleted in favour of `TopLevelRoutes`/`BarRoutes`; the chat route binds `onMenu = { scope.launch { drawer.open() } }`; `HomeActions.onToggleTask` and `TaskActions.onToggle` both call `setStatus`.

## 6. Data Flow

**A tab switch.** `HomeBar`/`AppDrawer` -> `onGo(route)` -> `drawer.close()` -> `go(route)` -> `navigate(route) { popUpTo("chat") { saveState = true }; launchSingleTop = true; restoreState = true }` -> `nav.currentBackStackEntryAsState()` -> `route` -> `ChatOnScreen.route` (`MainActivity.kt:298-301`) + `AppShell(current)` + `showBar`.

**A completion (checkbox, row box or swipe).** `onToggle(t)` -> `setStatus(t, "done")` -> `DataOps.updateTask` (local Room, or the computer through `RemoteSession`) -> `TaskDao.tasks()` Flow re-emits -> the row leaves Home (`Needs.visible` no longer offers it, `prune` clears its in-flight key) and the Tasks open list at the same instant -> `AppNotice.say("Done", "Undo", 10 s)` -> Undo -> `DataOps.updateTask(before)` -> the row is back on both screens with its previous status.

**A swipe on Home.** `NeedSwipe.onSwiped` -> the caller's action from the `Need` kind (`t*` -> `setStatus(complete)`; `b*` -> `store.dismiss` + `AppNotice.say("Got it")`; `q*` -> `store.dismiss` + `AppNotice.say(..., "Undo") { store.restore(key) }`). Nothing about a task is written to `SharedPreferences`.

**A tap on a task.** `TodoLine(onOpen)` -> `openTask = t.id` -> `TaskSheet` -> edit -> `onSave(t.copy(...))` -> `DataOps.updateTask` -> Flow -> list and sheet both re-render from the new row. Delete: sheet -> confirm -> `onDelete(t)` -> `DataOps.deleteTask`.

**A notice.** `AppNotice.say(...)` -> `MutableStateFlow<Notice>` -> the one `AppNoticeHost` -> 4 s or 10 s timer keyed on `Notice.id` -> gone. Because the host is outside the `NavHost`, a navigation never cancels it.

## 7. Integrations and Dependencies

- **`system/ChatOnScreen`** (`resumed`, `route`, `assistShowing`, `showing()`): unchanged contract. Consumers that must keep working: `triggers/Reminders.kt:190,281` (does a reminder ring?), `triggers/ReminderRingService.kt:69` (stop on open), `system/Phone.kt:67`, `remote/RemoteSession.kt:957`, `automation/AndroidIntents.kt:274`, `MainActivity.kt:108-148`.
- **`Chat.kt`** (`ChatActions.onMenu`, `ChatTopBar` at `:414-451`): the icon becomes `Icons.Rounded.Menu` with `ui_open_menu`; `MainActivity.kt:654` binds it to `drawer.open()`.
- **`triggers/Reminders` + `TaskRow.reminder*`**: untouched. `TaskSheet` keeps its chips, the live escalation line and snooze/stop exactly as they are, now beside the edit fields.
- **`remote/DataOps`**: `updateTask`, `insertTask`, `deleteTask` are used as-is; no protocol change, and a linked phone sees a completion and its undo as two ordinary edits.
- **`remote/RemoteHub`**: `MainActivity.kt:673` `RemoteHub.session.value?.need("task","goal")` stays on the tasks route.
- **`system/Alarms` / `Rearm`**: untouched - a status change already re-arms through `App.kt`'s debounce.
- **Robolectric/Compose test rules**: `createAndroidComposeRule<ComponentActivity>` (`BackAndInsetsTest`), `createComposeRule` (`ScreensTest`, `TaskShotsTest`, `TabletScreensTest`).
- **Strings**: reused - `home_tab_*` (`strings_screens.xml:62-66`), `ui_nav_*`/`ui_drawer_*` (`strings_chat.xml:147-161`), `ui_open` (`strings_chat.xml:103`), `tasks_*` (`strings_screens.xml`), `home_need_*` (`strings_more.xml:218-242`), `routines_delete` (`strings_screens.xml:172`), `home_more` = "%1$d more" (`strings_screens.xml:24`), `camera_dismiss` ("Dismiss", already reused by `GoneNeedCard`), `tasks_done`, `tasks_today`. New - `ui_open_menu`, `ui_undo` (`strings_chat.xml`), `tasks_search`, `tasks_late`, `tasks_edit`, `tasks_delete_title` (`%1$s`), `tasks_delete_line`, `routines_need_fields` (Step 12) (`strings_screens.xml`), `home_need_got_it` (`strings_more.xml`) - nine keys, each needed in all 56 `values*` folders.

## 8. Business Rules

1. The chat is the start destination; a tab switch never discards another tab's state (`saveState`/`restoreState`); back from any top-level route lands on the chat; back on the chat leaves the app.
2. `route == "chat"` remains the only definition of "the user is looking at the chat".
3. Every top-level screen shows the bar and (below EXPANDED) a menu icon; every push shows an arrow; no screen shows both.
4. A drawer item is `selected` exactly when it is the current route; selecting one closes the drawer.
5. A completion is one status change to `done`, always announced with Undo, never a second "cleared" state; the undo restores the previous status verbatim.
6. A deletion is confirmed in a `ConfirmSheet` with `destructive = true`; there is no undo for it and the copy says so.
7. A swipe is end-to-start only, at 40% of the width, and its background names the action (`Done`, `Got it`, `Dismiss`).
8. Tapping a task row opens `TaskSheet`; only the checkbox (or the swipe on Home) completes it; a long press and the "more" button open the same sheet.
9. One task looks the same everywhere: the sub-line, the lateness colour and the blocked pill come from `TaskPresentation.subFields`/`lateness` on Home, in the list and in the sheet.
10. Nothing is hidden silently: the done list shows how many are done in total and how many are shown, with a button that shows 30 more.
11. A disabled primary button always states why, in the same sheet, in a `SheetField`/`supportingText`.
12. Every list item has a stable `key`; every effect that depends on a collection depends on a remembered value, not on a freshly allocated list.
13. No visible English outside `strings_*.xml`; no new permission; no manifest change; no schema change.

## 9. Error Handling

- **A write that fails** (linked phone offline, Room exception): `DataOps` swallows nothing today, it launches on `scope`; the plan adds a `runCatching` at the `setStatus` call site only to turn a failure into `AppNotice.say` with the failure string (`main_search_failed` style, reused), never a silent drop. The row simply does not change, which is the honest state.
- **Undo after the row changed again** (the agent edited the task in between): the undo writes the captured row only if `status` is still `done`; otherwise it says nothing and leaves the newer state alone.
- **A `Need` whose task disappeared** between the swipe and the write: `Needs.visible` already drops it (`HomeNeeds.kt:91-99`), and the notice is harmless.
- **A linked phone that answers with a different id** on some upsert: the list is rebuilt from the Flow, never from the local object.
- **A drawer navigation while it is animating**: `go` is idempotent for the current route (`if (r == route) return`), so a double tap cannot push the same route twice.
- **The notification-list load failing** (a package uninstalled between query and label): `AppIndex` skips that package (`runCatching` per package, exactly as `MainActivity.kt:606-609` does today) and returns the rest.
- **An empty task list with a filter on**: the empty state says the filter is why, with a button that clears it (`tasks_none` reused) - never "you have no tasks" while 40 are hidden by a filter.

## 10. Security

- No new permission, no new manifest entry, no exported component, no new intent. The drawer, the bar and the notice are in-process Compose.
- The package list read by `AppIndex` is the same `ACTION_MAIN`/`CATEGORY_LAUNCHER` query the app already performs (`MainActivity.kt:604-605`), moved off the main thread; it is cached in memory only, never written to disk.
- `AppNotice` text is always a string resource or an app-generated message; no user text is rendered as a link or an intent.
- The drawer exposes only existing routes; nothing new becomes reachable without the same screens' own permission gates (the notification-listener row, the screen-capture rows, etc.).
- Task deletion goes through the same `DataOps.deleteTask` the tools use, so a linked computer and the phone agree; no elevation.

## 11. Performance

- The shell (drawer, bar, notice host) renders once, outside the `NavHost`: a tab switch recomposes a `current` parameter, not the world.
- `filterTasks` runs inside `remember(tasks, query, filter)`, over an already-collected list; the ranking-free filter is O(n) with n in the hundreds.
- Every `LazyColumn` gets `items(key = { ... })` with `contentType` for the row, so a status change animates one item instead of rebuilding the list.
- The done list renders at most `window` rows (30, then 60, ...), never the whole history.
- `system/AppIndex.launcherApps` does its `PackageManager` work on `Dispatchers.IO` and is cached; the screen shows a placeholder while `produceState` has nothing.
- `Machines.kt`'s effect keys on `remember(machines) { machines.map { it.id } }`; `People.kt` computes `daysQuiet` once per person per composition.
- No `bitmap` decode in composition anywhere: icons are Coil painters, task/agent avatars already are.
- `sheet` content is a `Column` inside a scroll container; the edit fields are state, not recomposition sources for the list above them.

## 12. Observability

- No new telemetry exists in this app and none is added. The user-visible record is the notice itself: every destructive or surprising action leaves one line ("Done - Undo", "Deleted", "Got it").
- Debug visibility: `AppNotice.current` is a `MutableStateFlow`, so a test can assert the exact notice (`text`, `action`, `durationMs`) without reading the screen.
- `AppIndex` failures are per-package `runCatching`; the count of skipped packages is not surfaced (a missing icon is not worth a message).
- The nav change is observable through the existing `ChatOnScreen.route`, which `BackAndInsetsTest` can assert after a `go()`.

## 13. Migrations

- **None.** `AppDb` stays `version = 4`; `app/schemas/com.past9.phoneaos.data.AppDb/4.json` is not touched. No table, column or index changes.
- `SharedPreferences("home_needs")` (`HomeNeeds.kt:173-176`) is **read** with the old format and **written** with the same shape (`{dismissed, snoozed}`), so an installed device keeps its acknowledged cards and snoozes. Existing `t` keys in a stored `dismissed` map are dropped on the first `prune` (they can only describe tasks that are still open, which is exactly the state being removed) - a one-way, invisible cleanup with no schema version.
- No user data is deleted by this change: a completed task stays `done` in Room, and a previously "cleared" task simply reappears in Tasks, which is the bug being fixed.

## 14. Implementation Steps

### Step 1 - Presentation layer and its tests

- [ ] **What:** Add `ui/TaskPresentation.kt` (lateness, sub-fields, `dueLabel`, filter, window) and the pure test file that fixes it.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/ui/TaskPresentation.kt` (create); `app/src/test/java/com/past9/phoneaos/TaskPresentationTest.kt` (create); `ui/screens/Tasks.kt` (move `dueLabel` out, keep `internal fun dueLabel(ms: Long) = TaskPresentation.dueLabel(ms)` if a test imports it).
- [ ] **How:** Write the test first, with a fixed `now`, `zone = ZoneId.of("UTC")` and the assertion table of 5.3: `latenessLateTodayTomorrowNone`, `lateReplacesTheDueDateInSubFields`, `subFieldsOrderIsFixed`, `yoursOnlyForUserTasksInAGoal`, `filterKeepsOrderAndMatchesTitleOrNotes`, `nextWindowStopsAtTotal`. Then the file exactly as signed.
- [ ] **Why:** Every "the same task reads two ways" bug lives here; keeping it Android-free makes it a millisecond test.
- [ ] **Dependencies/Impacts:** None (new files). Produces `Lateness`, `SubField`, `TaskFilter`, `dueLabel`, `subFields`, `filterTasks`, `nextWindow`.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.TaskPresentationTest"` -> 6 tests pass.

### Step 2 - Shell: chat is home, drawer mounted, bar always outside the NavHost

- [ ] **What:** Grow `ui/AppUi.kt` into `AppShell` + `LocalDrawer` + `TopLevelRoutes`/`BarRoutes` + a `selected`-aware `AppDrawer`; wire it in `MainActivity` with `startDestination = "chat"`, the standard `go()`, and the notice host mounted once.
- [ ] **Where:** `app/src/main/java/com/past9/phoneaos/ui/AppUi.kt` (modify); `MainActivity.kt:18-19` (the two unused imports become used), `:286-301`, `:543`, `:553-571`, `:1046-1049` (modify); `ui/Adaptive.kt` (read only).
- [ ] **How:** Exactly as 5.1/5.7. `val drawer = rememberDrawerState(DrawerValue.Closed)` in `MainActivity`'s composition; `AppShell(...)` replaces the outer `Column(fillMaxSize())` at `:560` and the `AnimatedVisibility(HomeBar)` inside the content `Box` at `:1046-1049`: `content = { Column { RemoteTroubleBar(...); Box(Modifier.fillMaxWidth().weight(1f)) { NavHost(...) } } }` and `bar = { HomeBar(route, ::go, Modifier.onSizeChanged { barHeightPx = it.height }) }`. The bar therefore keeps its measured height and its bottom-centre overlay; only its parent changes. `AppDrawer` splits into `AppDrawerContent` + the modal wrapper so `PermanentNavigationDrawer` can reuse the rows. Delete `barRoutes`. Keep `LaunchedEffect(route) { ChatOnScreen.route = route; ... }` where it is, after `route` is derived. `AppDrawer`'s `Item` gains `route: String` and `selected = route == current`.
- [ ] **Why:** 9.1 is the root of the tree in the backlog; the drawer already exists and is unused, so the change is wiring, not construction.
- [ ] **Dependencies/Impacts:** `ui/AppUi.kt` had zero call sites, so nothing else moves; `HomeBar`'s signature changes in Step 4, so this step compiles against the current three-argument form only if Step 4 lands in the same pass - do Steps 2 and 4 as one commit.
- [ ] **Validation:** `./gradlew assembleDebug`; `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.BackAndInsetsTest"` still green; on a device: the app opens on the chat, the drawer opens from the chat's top-left icon, and going to Tarefas and back to Chat keeps the Tarefas tab at "Mine" after returning.

### Step 3 - Navigation semantics and back behaviour

- [ ] **What:** Pin the route contract: `go()` save/restore, back from a tab lands on the chat, back on the chat finishes, `ChatOnScreen.route` still `"chat"`.
- [ ] **Where:** `MainActivity.kt:543` (replace); `app/src/test/java/com/past9/phoneaos/BackAndInsetsTest.kt` (modify).
- [ ] **How:** `navigate(r) { popUpTo("chat") { saveState = true }; launchSingleTop = true; restoreState = true }`, plus the early return when `r == route`. Add `backFromATabLandsOnChat` and `chatRouteStillReadsAsChat` (set up a `TestNavHostController` with the same graph routes and assert the start destination id and `ChatOnScreen.route` after navigation) to the existing Robolectric test class, which already builds a `ComponentActivity` rule.
- [ ] **Why:** The old `popUpTo("home")` is also why the bar "blinks": the depot route is recreated on every switch.
- [ ] **Dependencies/Impacts:** Step 2. Nothing else reads `go` except the bar/drawer and three `onX = { go("tasks") }`-style bindings in `MainActivity` (`:586`, `:596`).
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.BackAndInsetsTest"` -> the four existing tests plus two pass.

### Step 4 - The bar: four destinations, no talk button

- [ ] **What:** Replace `HomeBar(current, onGo, onTalk, modifier)` with four `ToggleButton`s (Chat, Home, Tarefas, Memoria) and no FAB; update the five test call sites.
- [ ] **Where:** `ui/screens/Home.kt:475-496` (rewrite); `MainActivity.kt:1046-1049`; `AuditShotsTest.kt:419,422`, `BackAndInsetsTest.kt:68`, `I18nShotsTest.kt:74`, `ScreensTest.kt:208`, `TabletScreensTest.kt:85` (call sites).
- [ ] **How:** Keep the `HorizontalFloatingToolbar(expanded = true)` shell and the icon-only `ToggleButton`s; labels from `ui_nav_chat`, `home_tab_home`, `ui_nav_tasks`, `ui_nav_memory`; `selected = current == route`; `contentDescription` from the same strings. Remove the `VibrantFloatingActionButton`. Update every call to `HomeBar("x", {}, modifier = ...)`.
- [ ] **Why:** The talk button existed because the chat was not a tab; with chat in the bar it would be a second way to the same place.
- [ ] **Dependencies/Impacts:** `ui/Components.kt:181-182` `barClearance` is unchanged, so `BackAndInsetsTest`'s maths assertions stay valid; only the call shape changes.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.BackAndInsetsTest" --tests "com.past9.phoneaos.ScreensTest"`; the recorded bar image shows four icons and no FAB.

### Step 5 - `SubScreen` learns the menu, and the drawer becomes permanent on wide screens

- [ ] **What:** `SubScreen(topLevel = true)` draws a menu icon (or nothing when the drawer is permanent); the six drawer destinations pass it.
- [ ] **Where:** `ui/Components.kt:186-210` (modify); `ui/screens/Tasks.kt:61`, `ui/screens/Memory.kt:107`, `ui/screens/Routines.kt:73`, `ui/screens/Connections.kt:153`, `ui/screens/Settings.kt:118` (add `topLevel = true`); `ui/AppUi.kt` (permanent path).
- [ ] **How:** `navigationIcon = { if (topLevel) { if (LocalDrawer.current != null) IconButton(onClick = { scope.launch { LocalDrawer.current?.open() } }) { Icon(Icons.Rounded.Menu, stringResource(R.string.ui_open_menu)) } } else IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, ...) } }`. Leave every other call site (People, Person, Notifications, Report, LinkUi, SubSetup, MiniApps, style) at the default `false`. In `AppShell`, `widthClass() == EXPANDED` selects `PermanentNavigationDrawer` and provides `LocalDrawer = null`.
- [ ] **Why:** One idiom: the bar/drawer for top level, the arrow for pushes.
- [ ] **Dependencies/Impacts:** Step 2 (`LocalDrawer`). `DesignTokensTest` has no rule against `PermanentNavigationDrawer`.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.TabletScreensTest"` on the `w1280dp` fixture shows the drawer pinned open and no hamburger; the phone fixture shows the menu icon on Tarefas.

### Step 6 - One transient surface, with an action

- [ ] **What:** Turn `AppNotice` into `MutableStateFlow<Notice?>`, add the action slot and the duration, mount `AppNoticeHost` in the shell, and keep `say(text)` source-compatible.
- [ ] **Where:** `ui/Sheets.kt:212-233` (rewrite); `ui/AppUi.kt` (mount); `MainActivity.kt` (drop the bar-bottom duplication of the notice offset, keep the 20 call sites as they are).
- [ ] **How:** As 5.2. `AppNoticeHost` renders the action as a `TextButton` in `inversePrimary` inside the existing `Surface`; the timer is `LaunchedEffect(notice?.id) { delay(notice.durationMs); dismiss(notice.id) }`; `dismiss(id)` ignores a notice whose id is newer. Remove the `navigationBarsPadding()` from the host (the shell passes `noticeBottom`).
- [ ] **Why:** 9.6's single surface, and the precondition for every undo in this plan. Doing it first makes the 20 existing invisible messages appear, which is a visible win on its own.
- [ ] **Dependencies/Impacts:** Step 2 (the mount point). `DesignTokensTest`'s "no Toast" rule stays satisfied.
- [ ] **Validation:** `./gradlew assembleDebug`; on a device, copy an access token in Settings (`Settings.kt:323`) and see the line appear above the bar; navigate to another tab while it is up and watch it stay.

### Step 7 - The one completion path and its undo

- [ ] **What:** Add `setStatus(t, status)` to `MainActivity` and route Home's checkbox, the Tasks checkbox and the Home swipe through it; the undo restores the previous row.
- [ ] **Where:** `MainActivity.kt:574-590`, `:672-683` (bind `HomeActions.onToggleTask` and `TaskActions.onToggle` to `setStatus`).
- [ ] **How:** As 5.7. Capture `before = t` before the write; `onAction = { ops.updateTask(before) }`; text `tasks_done`, action `ui_undo`; when `status != "done"` (a reopen) say nothing.
- [ ] **Why:** Product decision 13: completion always offers undo. One function means one behaviour, one notice, one test.
- [ ] **Dependencies/Impacts:** Step 6. `DataOps.updateTask` already handles the linked case.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ScreensTest"`; manual: tick a task, undo within 10 s, the row returns with the same status (`doing` stays `doing`).

### Step 8 - One task row everywhere

- [ ] **What:** Make `onOpen`/`onMore` required on `TodoLine`, drive its sub-line and colour from `TaskPresentation`, delete `TaskLine`, and update all five call sites.
- [ ] **Where:** `ui/screens/Home.kt:394-417` (modify); `ui/screens/Tasks.kt:75,79,90,124,128-146` (replace `TaskLine` with `TodoLine`); `ui/screens/Home.kt:224` (unchanged call shape).
- [ ] **How:** `subFields(t, now)` -> `listOfNotNull(...)` of `stringResource` per field (`tasks_needs`, `tasks_late`/`home_overdue_on`, `dueLabel`, notes, `tasks_you`), joined with " - "; the lateness colour from `lateness()`: `LATE` -> `cs.error`, `TODAY` -> `cs.tertiary`, else `onSurfaceVariant`; the trailing `IconButton` shows "help me with this task" only when `owner == "user" && status != "done"`, and the "more" button is always present (it is the only affordance on a row whose tap already opens the sheet - keep it for TalkBack and for consistency with Home). The `if (onOpen == null) Modifier.clickable { onToggle(t) }` fallback (`Home.kt:407-408`) is deleted with the nullable parameter, which removes the "tapping the text completes it" defect at its root.
- [ ] **Why:** 9.7's "one rendering" is what makes the lateness test possible at all.
- [ ] **Dependencies/Impacts:** Step 1. `Home.kt:224` already passes both callbacks, so only `Tasks.kt` needs the new arguments (Tasks opens `openTask`, and the "more" also opens it, since the sheet already carries every action).
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ScreensTest" --tests "com.past9.phoneaos.TaskShotsTest"`; the Tasks screenshot shows a late task in red in both the open and the done section.

### Step 9 - Tasks: tap opens, box ticks, sheet edits, delete confirms

- [ ] **What:** Wire `openTask` from every row, add the edit mode and Delete to `TaskSheet`, wire `TaskActions.onSave`.
- [ ] **Where:** `ui/screens/Tasks.kt:52-102`, `:150-189` (modify); `MainActivity.kt:672-683` (`onSave = { ops.updateTask(it) }`).
- [ ] **How:** `TodoLine(..., onOpen = { openTask = t.id }, onMore = { openTask = t.id })`. `TaskSheet` gains `var editing by rememberSaveable { mutableStateOf(false) }`; in edit mode the content is three `SheetField`s (title, notes, due choice via the existing `dueChoice` chips) plus the reminder chips; the primary becomes `tasks_add`-style "Save" -> `onSave(t.copy(title = ..., notes = ..., dueAt = dueChoice(due)))` then `onDismiss()`; `secondary` keeps "ask the agent" and adds a `TextButton` with `routines_delete` in `cs.error` that sets `confirmDelete`. `TasksScreen` renders `ConfirmSheet` when `confirmDelete != null`.
- [ ] **Why:** From Tasks there is currently no path to notes, date, snooze, stop or delete - the node's acceptance criterion.
- [ ] **Dependencies/Impacts:** Steps 7, 8. `TaskActions` gains one field with a default, so `TaskActions()` in tests still compiles.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.TaskShotsTest"`; a screenshot of the edit mode and of the delete confirmation in both themes.

### Step 10 - Tasks: search, filters, paging, lazy rows

- [ ] **What:** Add the search field and the four filters, replace the two `forEach` blocks with keyed `items`, and give the done section a window, a total and a "more" button.
- [ ] **Where:** `ui/screens/Tasks.kt:64-100` (rewrite that block).
- [ ] **How:** `var query by rememberSaveable { mutableStateOf("") }`, `var filter by rememberSaveable { mutableStateOf(TaskFilter.OPEN) }`, `var window by rememberSaveable { mutableIntStateOf(30) }`; `val shown = remember(tasks, query, filter) { TaskPresentation.filterTasks(...) }`; `LaunchedEffect(filter, query) { window = 30 }`; `LazyColumn { items(open, key = { "t${it.id}" }, contentType = { "task" }) { t -> Row { TodoLine(...) } } }` (string keys are what `LazyListScope.items` takes). **The single `AppCard` per section goes away** - a card is one composable and cannot hold lazy items - so each row is wrapped in its own `Surface(shape = MaterialTheme.shapes.large, color = surfaceContainerLow)` with 8dp of spacing - the same `surfaceContainerLow` surface `Home.kt:224` already puts around `TodoLine` (that one carries no shape, because Home's card supplies it), plus `shapes.large` here. The done section renders `done.take(window)` as keyed `items`, then a `TextButton(stringResource(R.string.home_more, remaining))` that sets `window = nextWindow(window, done.size)`, plus the total ("30 of 45 done"). The `if (mine.isEmpty()) { EmptyState(...); return@Column }` early return at `Tasks.kt:71` moves **below** the search/filter row and tests `shown.isEmpty()`, so an empty filter result explains itself instead of hiding the controls that caused it.
- [ ] **Why:** `done.take(30)` silently truncates and 200 `Row`s inside one `item` compose all at once.
- [ ] **Dependencies/Impacts:** Step 1. `ScreensTest.kt:115,211,212` keeps compiling (signature unchanged); `startTab` still selects Mine/Agent.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.ScreensTest"`; a screenshot with a query typed, "Atrasadas" selected and the "more" button visible.

### Step 11 - Home gestures: swipe means something, and it is reversible

- [ ] **What:** Restrict the swipe, name its action, complete to-dos, acknowledge blocks, dismiss cards, and stop persisting task keys.
- [ ] **Where:** `ui/screens/HomeNeeds.kt:191-211` (rewrite `NeedSwipe`), `:138-178` (`NeedStore.dismiss/restore/prune`); `ui/screens/Home.kt:188-202` (call site + `clear(n)`), `:128`.
- [ ] **How:** As 5.5. `Home`'s call site picks the `actionLabel`/`icon`/`onSwiped` from the `Need` key prefix: `t*` -> `tasks_done` + `TaskAlt` + `onToggle`; `b*` -> `home_need_got_it` + `TaskAlt` + `store.dismiss` + a plain notice; `q*` -> `camera_dismiss` + `Close` + `store.dismiss` + a notice with `ui_undo` calling `store.restore(key)`. `NeedSwipe`'s a11y sentence becomes `home_need_swipe_cd(label)` + the action label (update that string's shape in every locale only if its placeholder count changes - it does not).
- [ ] **Why:** The current gesture removes a card while the task stays open, admits it in the string, and fires on a diagonal scroll.
- [ ] **Dependencies/Impacts:** Step 7 (`setStatus`), Step 6 (notice with action). `HomeNeedsTest.kt:94-113` keeps compiling; new tests for the store.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.HomeNeedsTest"`; manual: swipe a to-do right-to-left -> it leaves both screens; swipe the other way -> it snaps back with no message.

### Step 12 - Fields, chips and disabled reasons

- [ ] **What:** `SheetField` delegates to `AppTextField` with semantics and error support; `ChoiceChips` reach 48dp; `RoutineEditor` and the new task form explain a disabled primary.
- [ ] **Where:** `ui/Sheets.kt:237-261`, `:267-279`; `ui/screens/Routines.kt:183-188`; `ui/screens/Tasks.kt:205-233` (`AddTaskSheet`: `rememberSaveable` + `FocusRequester`).
- [ ] **How:** As 5.2. `AddTaskSheet`'s fields become `rememberSaveable` and the first field requests focus in a `LaunchedEffect(Unit)`; `AddTaskSheet`'s title field passes `isError = text.isBlank() && touched` with `supportingText = tasks_what_hint` (reuse) when the user tried to add without a title; `RoutineEditor` gains one new key, `routines_need_fields` ("Finish the name, the prompt and the schedule, and this will save"), rendered as the `supportingText` of the first field the existing `valid` check rejects (name -> prompt -> kind/spec) with `isError = true` on that field, so a disabled primary always carries its reason. No existing string covers this: searched `routines_(name|need|invalid|missing|spec|prompt|kind)` in `values/strings_screens.xml` (18 hits, all labels/titles, none explanatory).
- [ ] **Why:** Product decision 14, and the a11y acceptance criterion (TalkBack announces each field).
- [ ] **Dependencies/Impacts:** `DesignShotsTest` and every sheet screenshot will change; they are re-recorded in Step 15. `ScreensTest.kt:268`, `AuditShotsTest.kt:378`, `TaskShotsTest.kt:63` keep their call shape.
- [ ] **Validation:** `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.DesignShotsTest" --tests "com.past9.phoneaos.ScreenSheetsShotTest"`; new `SheetFieldTest` asserts `assertHeightIsAtLeast(48.dp)` on chips and the field's `contentDescription`.

### Step 13 - 9.6 leftovers and the off-thread app list

- [ ] **What:** `key` on Memory's chips, stable keys for the two effects, one pass in People, and `system/AppIndex.kt` behind a `produceState` with Coil icons.
- [ ] **Where:** `ui/screens/Memory.kt:123` (key), `:97-100` (ranking on `Dispatchers.Default`); `ui/screens/Machines.kt:84`; `ui/screens/People.kt:48-49`; `system/AppIndex.kt` (create); `MainActivity.kt:601-611` (replace the `remember {}` scan); `ui/screens/Notifications.kt:27,37` (icon type + render).
- [ ] **How:** As 5.6. `val apps by produceState(emptyList()) { value = AppIndex.launcherApps(context) }`; `PhoneApp(pkg, label, icon: Drawable?)`; `Image(rememberDrawablePainter(app.icon), contentDescription = null, modifier = Modifier.size(36.dp))`.
- [ ] **Why:** The transversal performance rule, and 9.6's list/effect debt, in the one node that owns "consistency".
- [ ] **Dependencies/Impacts:** `NotificationsScreen`'s signature is unchanged apart from `PhoneApp.icon`'s type; `AuditShotsTest`/`ScreensTest` fixtures build `PhoneApp` only in `Notifications`. Grep for `PhoneApp(` before editing.
- [ ] **Validation:** `./gradlew testDebugUnitTest`; manual: open Notificacoes on a phone with 150 apps - the first frame is not blocked.

### Step 14 - Strings in every locale

- [ ] **What:** Add the nine new keys to `values/` and translate them in all 55 `values-<locale>/` folders, then run the gate.
- [ ] **Where:** `app/src/main/res/values/strings_chat.xml` (`ui_open_menu`, `ui_undo`), `values/strings_screens.xml` (`tasks_search`, `tasks_late`, `tasks_edit`, `tasks_delete_title`, `tasks_delete_line`, `routines_need_fields`), `values/strings_more.xml` (`home_need_got_it`), then every `values-*/` counterpart of those three files.
- [ ] **How:** One file at a time. `tasks_delete_title` uses `%1$s`; `tasks_delete_line` has an escaped apostrophe if the translation uses one (`can\'t`); `home_need_swipe_cd` is unchanged, so its existing translations stay. `ui_undo` is a single short word and must not be left in English in any locale.
- [ ] **Why:** Product decision 15; `check-translations.py` exits 1 on a missing key, a changed placeholder, or English left over.
- [ ] **Dependencies/Impacts:** Steps 6, 9, 10, 11, 12 consume these keys. `LanguageGuardTest` requires `values-es` to hold every key of `strings_chat.xml` and `strings_screens.xml`, and counts resource reads per file (Tasks.kt currently above its floor of 40; this step only adds reads).
- [ ] **Validation:** `python scripts/check-translations.py` -> exit 0; `./gradlew testDebugUnitTest --tests "com.past9.phoneaos.LanguageGuardTest"`.

### Step 15 - Screenshots, a11y, full gate

- [ ] **What:** Record the new and changed scenes in both themes, assert the a11y contract, and run the whole suite.
- [ ] **Where:** `app/src/test/java/com/past9/phoneaos/TaskShotsTest.kt`, `ScreensTest.kt`, `TabletScreensTest.kt`, `BackAndInsetsTest.kt`, `HomeNeedsTest.kt` (modify/add); `app/src/test/java/com/past9/phoneaos/SheetFieldTest.kt` (create).
- [ ] **How:** The scenes of section 16. Use `LocalSheetPreview` for sheets (they render in place, which is what makes them capturable), `AppTheme(dark = false/true)` for the pair, and `onNodeWithContentDescription(...).assertHeightIsAtLeast(48.dp)` for the chips.
- [ ] **Why:** No CI: the diff and the recorded images are the review.
- [ ] **Dependencies/Impacts:** All steps.
- [ ] **Validation:** `./gradlew testDebugUnitTest` green; `Get-ChildItem app/build/screens*,app/build/**/*.png` shows the new files with a fresh timestamp; `python scripts/check-translations.py` exit 0.

## 15. Risks and Impacts

| Risk | Likelihood / impact | Mitigation |
|---|---|---|
| `ChatOnScreen` stops seeing the chat and reply notifications buzz while the user reads | Low / High | Route ids frozen (decision 2), `chatRouteIsStillTheStringChat` test, and a manual check: a reply arriving while the chat is open stays silent |
| A tab switch loses the sheet/search the user had open | Medium / Medium | `saveState`/`restoreState` in `go()` plus `rememberSaveable` for query/filter/window; `switchingTabsKeepsTheOtherTabsState` |
| The new swipe completes tasks the user only meant to look at | Medium / High | End-to-start only, 40% threshold, and a 10 s undo on every completion (decision 5, 11) |
| Undo restores a row that the agent has since changed | Low / Medium | The undo writes the captured row only while `status == "done"` (section 9) |
| `SheetField`'s change to `AppTextField` visually regresses every form in the app | High / Medium | One recorded scene per affected sheet in Step 15, reviewed before merge; the change is one wrapper, revertible in one file |
| The permanent drawer on tablets squeezes the chat | Medium / Medium | It only appears from `widthClass() == EXPANDED` (>= 840dp), where `Readable.CHAT` (760dp) still fits beside a 360dp drawer |
| `NeedStore`'s in-memory `t` keys leak across a process death | Low / Low | They are the cheapest possible state (a `Set<String>` in one instance); `prune` clears them as soon as the done row arrives |
| The done window's `rememberSaveable` count survives a filter change and shows 300 rows | Low / Low | Reset `window` to 30 when the filter or the query changes (`LaunchedEffect(filter, query) { window = 30 }`) |
| `AppNotice`'s timer survives a busy recomposition loop and the notice never leaves | Low / Medium | The effect keys on `Notice.id`, not on a timestamp; `dismiss(id)` compares ids |
| The notice shares the band of the screen's FAB and its action button loses the tap to the button underneath | Found on device (Galaxy S24 Ultra, 2026-11-24), Medium / High | Fixed: `ui/AppUi.kt` `FabRoutes`/`FabClearance` and `noticeClearance(...)` lift the notice above the FAB on tasks/memory/routines; `MainActivity` uses it for the notice's offset; `ShellTest.theNoticeClearsTheFabBand` pins the equation. Reproduced before the fix: tapping "Desfazer" at its centre opened the "Nova tarefa" sheet (the clearance started at 168dp with the dock, then 96dp and navigation-bar-inset relative once the dock was removed) |
| The floating dock covered the chat's composer and its Chat destination did not respond to a tap | Found on device (2026-11-24) after the fix above, High | Decided with the user: the dock was removed rather than patched. `HomeBar`, `barClearance`, `BarRoutes`/`TopLevelRoutes` and the shell's `bar`/`showBar` slots are gone; the sidebar (hamburger and edge drag) is the only top-level navigation and gained an "Início" row; `ChatRoute` is now one constant used by the graph, `goShell` and `ChatOnScreen`; `FabClearance` dropped to 96dp because the FAB sits at the screen edge again. `ShellTest.theSidebarReturnsToTheChat` and `theDrawerReachesEveryTopLevelPlace` cover the path the dock's button was meant to take. Review pass after the removal added the other two cases the dock used to mask: the notice clears the chat composer (`ComposerRoutes`/`ComposerClearance`, 84dp) and every clearance adds the navigation-bar inset, because a three-button bar can sit under a FAB that no longer has the dock's padding to lift it |
| Back with the drawer open navigated the page underneath and left the sheet sitting over it | Found on device (2026-11-24), Low | Fixed: `AppShell` composes `BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }` **after** the drawer call, because navigation installs its own back callback inside the `NavHost` and the last enabled one wins; `ShellTest.backClosesTheDrawerInsteadOfNavigating` opens the sheet, presses system back, and asserts the drawer closed while the route stayed on `tasks` |
| The notification-list screen loses icons on an OEM where `Drawable`s are not serialisable for Coil | Low / Low | `rememberDrawablePainter` takes the `Drawable` directly, no serialisation involved; a missing icon renders the placeholder |
| Someone keeps the old `popUpTo("home")` in a new navigation call | Medium / Low | `go` is the only navigation entry point for the bar and the drawer; the other `nav.navigate(...)` calls are pushes and are not affected |
| The bar hides on a new route nobody classified | Low / Medium | `TopLevelRoutes` is one explicit set next to `BarRoutes`; a route not in it is a push by definition, and the push screens all have an arrow |
| `strings_more.xml` keys are not covered by `LanguageGuardTest`'s translatable list | Low / Low | `check-translations.py` covers every `values-*` folder against `values/`; Step 14 runs it |

**Blast radius:** `MainActivity.kt` (shell wiring, `go`, `startDestination`, the notifications route), `ui/AppUi.kt`, `ui/Components.kt`, `ui/Sheets.kt`, `ui/screens/Home.kt`, `ui/screens/HomeNeeds.kt`, `ui/screens/Tasks.kt`, `ui/TaskPresentation.kt` (new), `ui/screens/Memory.kt`, `ui/screens/Machines.kt`, `ui/screens/People.kt`, `ui/screens/Routines.kt`, `ui/screens/Settings.kt`, `ui/screens/Connections.kt`, `ui/screens/Notifications.kt`, `system/AppIndex.kt` (new), three string files x 56 locales, and nine test files. **No** change to `data/Db.kt`, `triggers/`, `tools/`, `remote/`, `AndroidManifest.xml`, `app/build.gradle.kts`.

## 16. Test Strategy

**Pure (JVM, no Android)** - `TaskPresentationTest` (6): `latenessLateTodayTomorrowNone`, `lateReplacesTheDueDateInSubFields`, `subFieldsOrderIsFixed`, `yoursOnlyForUserTasksInAGoal`, `filterKeepsOrderAndMatchesTitleOrNotes`, `nextWindowStopsAtTotal`. `latenessIsTheSameInEveryRendering` lives here too: it asserts one `subFields`/`lateness` result is what Home, `TodoLine` and `TaskSheet` all read (the three call sites take their labels only from this pair - checked by grep in the same step).

**Robolectric + Compose** - `TasksBehaviourTest` (new, `createComposeRule`, `w390dp-h844dp`): `tappingTheRowOpensTheSheet`, `tappingTheBoxCompletes`, `undoRestoresThePreviousStatus`, `deletingAsksFirst`, `searchFiltersWithoutReordering`, `showMoreAddsThirtyAndKeepsTheTotal`. `ShellTest` (new, `createAndroidComposeRule<ComponentActivity>` with a real `rememberNavController()` over a five-route `NavHost` that mirrors the shell graph - `androidx.navigation:navigation-testing` is **not** a dependency (`gradle/libs.versions.toml:48` lists only `navigation-compose`), so `TestNavHostController` is unavailable and is not used): `chatIsTheStartDestination`, `chatRouteIsStillTheStringChat`, `backFromATabLandsOnChat`, `switchingTabsKeepsTheOtherTabsState`, `drawerMarksTheCurrentRoute`, `barStaysMountedAcrossTabs`. `BackAndInsetsTest` (modify): the four existing tests, `HomeBar` call shape updated, bar clearance maths unchanged. `HomeNeedsTest` (modify): +`swipeCompletesAndUndoRestoresThePreviousStatus`, `swipeTheOtherWayDoesNothing`, `blockSwipeNeverChangesTaskStatus`, `taskSwipeIsNotPersisted`, `cardDismissIsUndone`. `SheetFieldTest` (new): `fieldAnnouncesItsLabel`, `chipsAreAtLeast48dp`, `errorTextIsShownWhenInvalid`. `DisabledPrimaryTest` (new): `disabledPrimaryAlwaysShowsWhy` (Routines).

**Screenshots (Roborazzi, light + dark)** - `TaskShotsTest` (modify): `TasksScreen` with a query, "Atrasadas" selected, a late task and the "more" button; `TaskSheet` in view mode, in edit mode and in delete confirmation; `AddTaskSheet` with an invalid empty title. `ScreensTest` (modify): Home with a completed-card notice, and the Tasks done section with the total. `TabletScreensTest` (modify): the `w1280dp` landscape fixture with the permanent drawer. `HomeNeedsShotsTest` (modify): a card mid-swipe with the "Done" background.

**Regression that must stay green:** `DesignTokensTest`, `DesignShotsTest`, `ScreenSheetsShotTest`, `LanguageGuardTest`, `TaskToolsTest` (the reminder work on this branch), `Reminder*`, `TranslationsCheckTest`, `HomeNeedsTest`.

**Manual device pass** (Galaxy S24 Ultra, after Step 12 and again before release):

| # | Action | Expected |
|---|---|---|
| 1 | Cold start | lands on the chat, bar shows Chat/Home/Tarefas/Memoria with Chat marked |
| 2 | Chat -> drawer -> Rotinas -> back | Rotinas opens with the bar and no arrow; back returns to the chat |
| 3 | Tarefas -> tap a task | the sheet opens; nothing is ticked |
| 4 | Tarefas -> tick a task -> Undo within 10 s | row returns with its previous status |
| 5 | Tarefas -> open a task -> Apagar -> confirm | gone from every screen, nothing left in Home |
| 6 | Home -> swipe a to-do right-to-left | "Done" behind it, it leaves Home and Tarefas at once |
| 7 | Home -> swipe a to-do left-to-right | snaps back, no message |
| 8 | Home -> swipe an agent block | "Got it", card leaves, the task stays in Tarefas with its blocker |
| 9 | Tarefas -> 45 done tasks | 30 shown, "15 more", total correct |
| 10 | Rotate the phone with the add-task sheet open, then kill and reopen the app | the draft survives the font-scale change; it is gone after a process death (expected) |
| 11 | TalkBack on a sheet field and on a chip | the field announces its label; chips are >= 48dp |
| 12 | Tablet / 1280dp | the drawer is pinned open, no hamburger, the chat still fits |

**Commands**

```bash
./gradlew testDebugUnitTest
./gradlew testDebugUnitTest --tests "com.past9.phoneaos.TaskPresentationTest" --tests "com.past9.phoneaos.TasksBehaviourTest" --tests "com.past9.phoneaos.ShellTest"
python scripts/check-translations.py
./gradlew assembleDebug
```

No new test infrastructure: `AppDb.inMemory(context)`, `TestNavHostController`, `LocalSheetPreview` and the existing Robolectric qualifiers are what the project already uses.

## 17. Acceptance Criteria

- [ ] The app opens on the chat; Chat, Home, Tarefas and Memoria are one tap away from each other and from Routines, Connections, Browser and Settings, with the current destination marked.
- [ ] The sidebar opens from the menu icon on every top-level screen and from the screen edge below EXPANDED; it closes on navigate; on EXPANDED it is pinned open with no hamburger.
- [ ] Back from Tarefas, Memoria, Rotinas, Conexoes or Configuracoes lands on the chat; back on the chat leaves the app; back from a pushed screen (Notifications, a person, a memory page) returns to its parent.
- [ ] `ChatOnScreen.route == "chat"` while the chat is showing, so a reply notification stays silent and an `insistent` reminder does not ring.
- [ ] Switching tabs preserves the other tab's search text, filter and open sheet.
- [ ] There is exactly one transient surface in the app; `AppNotice.say` messages are visible; a notice with an action stays 10 s, a plain one 4 s, and neither is cancelled by navigation.
- [ ] Tapping a task's title on Home, in the open list or in the done list opens `TaskSheet`; only the checkbox completes it; a long press and the "more" button open the same sheet.
- [ ] Completing a task from any of those places shows "Done - Undo", and Undo restores the exact previous status.
- [ ] Swiping a to-do on Home completes it with the same undo; swiping the other way does nothing; an agent block's swipe says "Got it", leaves Home, keeps the task open, and comes back when the blocker text changes; a card's swipe can be undone.
- [ ] From Tarefas a user can read the notes, change the title, the notes and the date/time, change the reminder intensity, snooze one hour, stop the reminder, and delete the task after a confirmation.
- [ ] A deleted task stays deleted (the row is gone from Room and from a linked computer); the confirmation says it cannot be undone.
- [ ] The same task shows the same lateness, blocker, notes and "yours" line on Home, in the list and in the sheet, and a late task is red in all three.
- [ ] The done list shows the total, shows 30 at a time, and reaches every done task through "more".
- [ ] Search and the four filters work together, the list does not reorder on every keystroke, and clearing the filter is offered when it hides everything.
- [ ] Every list has stable keys; changing one task's status does not rebuild the others.
- [ ] Every sheet field announces its name to TalkBack and can show an error under itself; every chip is at least 48dp; a disabled primary button states why.
- [ ] No visible English literal remains in Kotlin (`grep` for `Text("` and `AppNotice.say("` in `app/src/main/java` returns nothing that is not a resource); `scripts/check-translations.py` exits 0.
- [ ] `AppDb` is still `version = 4`, no schema file changed, no permission and no manifest entry added.
- [ ] `./gradlew testDebugUnitTest` is green.

## 18. Final Checklist

- [ ] All 15 steps executed and validated in order.
- [ ] `TaskPresentationTest`, `TasksBehaviourTest`, `ShellTest`, `SheetFieldTest`, `DisabledPrimaryTest` present and passing; `BackAndInsetsTest`, `HomeNeedsTest`, `ScreensTest`, `TaskShotsTest`, `TabletScreensTest`, `HomeNeedsShotsTest` updated.
- [ ] `./gradlew testDebugUnitTest` green; `python scripts/check-translations.py` exit 0; `./gradlew assembleDebug` clean.
- [ ] `route == "chat"` still holds; `HomeBar` has four destinations and no FAB; `barRoutes` is gone.
- [ ] `AppNoticeHost` is mounted exactly once (grep), and no `SnackbarHost` was added.
- [ ] `TaskLine`, `home_need_clear`-as-the-only-swipe-word, `done.take(30)`, `popUpTo("home")` and the `remember { packageManager... }` scan no longer exist (grep each).
- [ ] `data/Db.kt`, `AndroidManifest.xml`, `app/build.gradle.kts` and `gradle/libs.versions.toml` are untouched by this change.
- [ ] Screenshots recorded in both themes and the files verified on disk, not just a green run.
- [ ] The manual device table of section 16 executed and its rows recorded in the pull request description.
- [ ] No `TODO`/`TBD` left in the diff; no visible English left in Kotlin.
