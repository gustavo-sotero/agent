package com.past9.phoneaos.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.DrawerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.theme.Eyebrow
import kotlinx.coroutines.launch

data class NavCounts(val tasks: Int = 0, val memories: Int = 0, val routines: Int = 0, val apps: Int = 0, val habits: Int = 0, val habitsTarget: Int = 0, val approvals: Int = 0)

/** The drawer, for the chat's bar, the one screen that opens it. Null where the drawer is permanent. */
val LocalDrawer = staticCompositionLocalOf<DrawerState?> { null }

/**
 * The drawer's own way in, for every screen whose place in the stack is a row of the sidebar. A pushed page draws
 * Back instead; the browser keeps its page Back. Nothing here draws when the drawer is permanent or absent.
 */
@Composable
fun DrawerMenuButton() {
    val drawer = LocalDrawer.current ?: return
    val scope = rememberCoroutineScope()
    IconButton(onClick = { scope.launch { drawer.open() } }) {
        Icon(Icons.Rounded.Menu, stringResource(R.string.ui_open_menu))
    }
}

/** The route the app calls the chat. `system/ChatOnScreen` compares this literal, and four features read it. */
const val ChatRoute = "chat"

/** Top-level screens that float a FAB. The notice has to clear it on these. */
val FabRoutes = setOf("tasks", "memory", "routines")

/** The chat keeps its composer at the bottom edge: a notice there would sit on the box being typed in. */
val ComposerRoutes = setOf(ChatRoute)

/**
 * Room a notice needs above the system inset on the screens that keep something at their bottom edge: the FAB keeps a
 * 16dp margin and is 56dp tall, the composer is a 56dp box with 10dp under it. A notice lower than that shares their
 * band, and on the phone a tap on "Undo" opened the button underneath instead.
 */
val FabClearance = 96.dp
val ComposerClearance = 84.dp
/** How much taller each notice above the first makes the stack. */
val NoticeRise = 80.dp

/**
 * The notice's bottom offset: above whatever the screen keeps at its bottom edge, and always above the system inset
 * (a three-button bar is 48dp, and the FAB's own position is not something this shell can read). [count] is how many
 * lines are drawn, so a FAB clears the whole stack rather than the newest line only.
 */
fun noticeClearance(route: String?, navInset: Dp, count: Int = 1): Dp =
    navInset + NoticeRise * (count - 1).coerceIn(0, com.past9.phoneaos.ui.AppNotice.MAX_LIVE - 1) + when (route) {
        in FabRoutes -> FabClearance
        in ComposerRoutes -> ComposerClearance
        else -> 12.dp
    }

/**
 * The one way to the chat from anywhere: the chat is the bottom of the stack, everything opened above it is popped,
 * and a second call never stacks another copy. Every "go to chat" path goes through this.
 */
fun androidx.navigation.NavHostController.openChat() {
    navigate(ChatRoute) {
        popUpTo(ChatRoute) { inclusive = false }
        launchSingleTop = true
    }
}

/** Exactly the drawer's rows: the screens the sidebar navigates to. */
val TopLevelRoutes: Set<String> =
    setOf(ChatRoute, "home", "inbox", "focus", "places", "people", "notifications", "approvals", "tasks", "calendar", "lists", "habits", "memory", "routines", "activity", "browser", "connections", "settings")

/**
 * The row a destination belongs to, for selection and for collapsing a row before leaving it. Pushes that are not
 * mapped (a project chat's settings page, an inbox opened from Home) collapse to themselves: they highlight nothing,
 * but a row tap still leaves them cleanly.
 */
fun topLevelOf(route: String?): String? = when {
    route == null -> null
    route == ChatRoute || route.startsWith("pchat/") || route.startsWith("recordings") || route.startsWith("report") -> ChatRoute
    route == "home" || route == "profile" -> "home"
    route == "key" || route == "linked" || route == "sub" || route == "style" || route == "finish-setup" -> "settings"
    route.startsWith("page/") -> "memory"
    route.startsWith("person/") -> "people"
    route.startsWith("miniapp") -> ChatRoute          // a mini-app is a page over the chat, never a drawer row of its own
    route.startsWith("list/") -> "lists"
    route in TopLevelRoutes -> route
    // A route with no row of its own (a link, a call, a device page) still highlights the surface it was opened from,
    // so the drawer never shows an unselected app.
    else -> ChatRoute
}

/**
 * The one navigation entry point for the sidebar: the chat stays underneath, the screen being left keeps its saved
 * state, a second tap on the same route never stacks a copy, and nothing pops to the old home destination. Returns
 * false when the tap was on the route already showing, so the caller can just close the drawer.
 *
 * A tap lands on the row's root, never on a deep page the row was showing: a restored saved stack is collapsed to
 * its root after the navigation, so only the row itself comes back.
 */
fun androidx.navigation.NavHostController.goShell(route: String, current: String?): Boolean {
    val here = topLevelOf(current)
    if (route == here) {                      // same row: return to its root
        if (current != route) popBackStack(route, inclusive = false)
        return current != route
    }
    if (here != null && here != ChatRoute) popBackStack(here, inclusive = true, saveState = true) // save the row, not the stack above it
    navigate(route) { popUpTo(ChatRoute) { saveState = true }; launchSingleTop = true; restoreState = true }
    // The saved row can carry the deep page it was showing; a row always opens its own root (#41).
    if (currentBackStackEntry?.destination?.route != route) popBackStack(route, inclusive = false)
    return true
}

/**
 * Destinations that must not share drags with the drawer: a call, a report, a recording, the mini-app list and a
 * mini-app's own page. Destination routes are patterns (`report?path={path}`), so matching is by prefix.
 */
val ModalRoutes = setOf("call", "miniapps", "miniapp/", "report", "recordings")

/** Whether the drawer gesture is off here: the page keeps every horizontal gesture for itself (#48). */
fun isModalRoute(route: String?): Boolean =
    route != null && (route == "call" || route.startsWith("miniapps") || route.startsWith("miniapp/") ||
        route.startsWith("report") || route.startsWith("recordings"))

/** A live call ends when its screen is left for anything except the in-call browser (#49). */
fun endsCallOnLeave(from: String?, to: String?): Boolean = from == "call" && to != null && to != "call" && to != "browser"

/**
 * The app's one shell: the drawer and the single transient surface, mounted outside the NavHost so a screen change
 * never rebuilds them. There is no tab bar: the sidebar is the way to everything, and every screen lays out its own
 * content to the edge because nothing floats over it.
 */
@Composable
fun AppShell(
    agentName: String,
    counts: NavCounts,
    current: String?,
    onGo: (String) -> Unit,
    drawer: DrawerState,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    // The keyboard and the caret belong to the page, not to the sheet that just covered it: opening the drawer
    // dismisses both, and closing it does not bring either back (#42).
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(drawer.targetValue) {
        if (drawer.targetValue == androidx.compose.material3.DrawerValue.Open) {
            keyboard?.hide()
            focusManager.clearFocus(true)
        }
    }
    // Any route change that did not come from a drawer row (a deep link, a notification, the paired computer) must
    // leave no sheet behind: the sidebar is navigation, not a layer over the page.
    LaunchedEffect(current) {
        if (drawer.currentValue != androidx.compose.material3.DrawerValue.Closed) drawer.close()
    }
    val go: (String) -> Unit = { route ->
        scope.launch { drawer.close() }
        onGo(route)
    }
    val drawerContent: @Composable () -> Unit = { AppDrawerContent(agentName, counts, current, go) }
    if (widthClass() == WidthClass.EXPANDED) {
        CompositionLocalProvider(LocalDrawer provides null) {
            PermanentNavigationDrawer(
                drawerContent = {
                    PermanentDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow) { drawerContent() }
                },
            ) {
                ShellBody(current, content)
            }
        }
    } else {
        CompositionLocalProvider(LocalDrawer provides drawer) {
            ModalNavigationDrawer(
                drawerState = drawer,
                drawerContent = {
                    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow) { drawerContent() }
                },
                gesturesEnabled = !isModalRoute(current),
            ) {
                ShellBody(current, content)
            }
            // Composed after the content on purpose: navigation installs its own back callback inside the NavHost, and
            // the last enabled one wins. With the drawer open, back has to close it, not navigate the page underneath
            // and leave the sheet sitting over the chat.
            BackHandler(enabled = com.past9.phoneaos.ui.drawerBackEnabled(drawer.currentValue, drawer.targetValue)) { scope.launch { drawer.close() } }
        }
    }
}

@Composable
private fun ShellBody(current: String?, content: @Composable () -> Unit) {
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val liveNotices by AppNotice.current.collectAsState()
    Box(Modifier.fillMaxSize()) {
        content()
        AppNoticeHost(Modifier.align(Alignment.BottomCenter).padding(bottom = noticeClearance(current, navInset, liveNotices.size)))
    }
}

/** The drawer's rows only, so the modal and the permanent sheet build the same list. */
@Composable
fun AppDrawerContent(agentName: String, counts: NavCounts, current: String?, onGo: (String) -> Unit) {
    // The rows are taller than a short phone's viewport, so the column scrolls: a row that exists must be reachable.
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 20.dp)) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AgentAvatar(working = false, size = 44.dp)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(agentName, style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.ui_drawer_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.ui_drawer_your_day),
            style = Eyebrow,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Item(Icons.Rounded.ChatBubble, stringResource(R.string.ui_nav_chat), null, "chat", current, onGo)
        Item(Icons.Rounded.Home, stringResource(R.string.home_tab_home), null, "home", current, onGo)
        // Inbox, Focus, Places, People and Notifications are day screens with routes of their own; a screen nobody can
        // reach from the drawer may as well not exist (audit C.8).
        Item(Icons.Rounded.Inbox, stringResource(R.string.inbox_title), null, "inbox", current, onGo)
        Item(Icons.Rounded.Timer, stringResource(R.string.focus_title), null, "focus", current, onGo)
        Item(Icons.Rounded.Place, stringResource(R.string.places_title), null, "places", current, onGo)
        Item(Icons.Rounded.People, stringResource(R.string.people_title), null, "people", current, onGo)
        Item(Icons.Rounded.Notifications, stringResource(R.string.notif_title), null, "notifications", current, onGo)
        Item(Icons.Rounded.Security, stringResource(R.string.approvals_title), counts.approvals.takeIf { it > 0 }?.toString(), "approvals", current, onGo)
        Item(Icons.Rounded.TaskAlt, stringResource(R.string.ui_nav_tasks), counts.tasks.takeIf { it > 0 }?.let { stringResource(R.string.ui_nav_tasks_open, it) }, "tasks", current, onGo)
        Item(Icons.Rounded.Event, stringResource(R.string.calendar_title), null, "calendar", current, onGo)
        Item(Icons.Rounded.PlaylistAdd, stringResource(R.string.lists_title), null, "lists", current, onGo)
        Item(Icons.Rounded.Loop, stringResource(R.string.ui_nav_habits), counts.habitsTarget.takeIf { it > 0 }?.let { stringResource(R.string.habits_day_count, counts.habits, it) }, "habits", current, onGo)
        Text(
            stringResource(R.string.ui_drawer_agent),
            style = Eyebrow,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Item(Icons.Rounded.Psychology, stringResource(R.string.ui_nav_memory), counts.memories.takeIf { it > 0 }?.toString(), "memory", current, onGo)
        Item(Icons.Rounded.Schedule, stringResource(R.string.ui_nav_routines), counts.routines.takeIf { it > 0 }?.let { stringResource(R.string.ui_nav_routines_on, it) }, "routines", current, onGo)
        Item(Icons.Rounded.History, stringResource(R.string.ui_nav_activity), null, "activity", current, onGo)
        Item(Icons.Rounded.Language, stringResource(R.string.ui_nav_browser), null, "browser", current, onGo)
        Item(Icons.Rounded.Apps, stringResource(R.string.ui_nav_connections), counts.apps.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.ui_nav_apps_count, it, it) }, "connections", current, onGo)
        HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Item(Icons.Rounded.Settings, stringResource(R.string.ui_nav_settings), null, "settings", current, onGo)
    }
}

@Composable
private fun Item(
    icon: ImageVector,
    label: String,
    badge: String?,
    route: String,
    current: String?,
    onGo: (String) -> Unit,
) {
    NavigationDrawerItem(
        icon = { Icon(icon, null) },
        label = { Text(label, style = MaterialTheme.typography.titleSmall) },
        badge = badge?.let { { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
        selected = route == topLevelOf(current),
        onClick = { onGo(route) },
        modifier = Modifier.height(56.dp),
    )
}
