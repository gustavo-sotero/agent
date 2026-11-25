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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.DrawerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.theme.Eyebrow
import kotlinx.coroutines.launch

data class NavCounts(val tasks: Int = 0, val memories: Int = 0, val routines: Int = 0, val apps: Int = 0)

/** The drawer, for a top-level screen that needs to open it. Null where the drawer is permanent. */
val LocalDrawer = staticCompositionLocalOf<DrawerState?> { null }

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

/**
 * The notice's bottom offset: above whatever the screen keeps at its bottom edge, and always above the system inset
 * (a three-button bar is 48dp, and the FAB's own position is not something this shell can read).
 */
fun noticeClearance(route: String?, navInset: Dp): Dp = navInset + when (route) {
    in FabRoutes -> FabClearance
    in ComposerRoutes -> ComposerClearance
    else -> 12.dp
}

/**
 * The one navigation entry point for the sidebar: the chat stays underneath, the screen being left keeps its saved
 * state, a second tap on the same route never stacks a copy, and nothing pops to the old home destination. Returns
 * false when the tap was on the route already showing, so the caller can just close the drawer.
 */
fun androidx.navigation.NavHostController.goShell(route: String, current: String?): Boolean {
    if (route == current) return false
    navigate(route) { popUpTo(ChatRoute) { saveState = true }; launchSingleTop = true; restoreState = true }
    return true
}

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
                gesturesEnabled = true,
            ) {
                ShellBody(current, content)
            }
            // Composed after the content on purpose: navigation installs its own back callback inside the NavHost, and
            // the last enabled one wins. With the drawer open, back has to close it, not navigate the page underneath
            // and leave the sheet sitting over the chat.
            BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
        }
    }
}

@Composable
private fun ShellBody(current: String?, content: @Composable () -> Unit) {
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(Modifier.fillMaxSize()) {
        content()
        AppNoticeHost(Modifier.align(Alignment.BottomCenter).padding(bottom = noticeClearance(current, navInset)))
    }
}

/** The drawer's rows only, so the modal and the permanent sheet build the same list. */
@Composable
fun AppDrawerContent(agentName: String, counts: NavCounts, current: String?, onGo: (String) -> Unit) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 20.dp)) {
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
            stringResource(R.string.ui_drawer_your_agent),
            style = Eyebrow,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Item(Icons.Rounded.ChatBubble, stringResource(R.string.ui_nav_chat), null, "chat", current, onGo)
        Item(Icons.Rounded.Home, stringResource(R.string.home_tab_home), null, "home", current, onGo)
        Item(Icons.Rounded.TaskAlt, stringResource(R.string.ui_nav_tasks), counts.tasks.takeIf { it > 0 }?.let { stringResource(R.string.ui_nav_tasks_open, it) }, "tasks", current, onGo)
        Item(Icons.Rounded.Loop, stringResource(R.string.ui_nav_habits), null, "habits", current, onGo)
        Item(Icons.Rounded.Psychology, stringResource(R.string.ui_nav_memory), counts.memories.takeIf { it > 0 }?.toString(), "memory", current, onGo)
        Item(Icons.Rounded.Schedule, stringResource(R.string.ui_nav_routines), counts.routines.takeIf { it > 0 }?.let { stringResource(R.string.ui_nav_routines_on, it) }, "routines", current, onGo)
        Item(Icons.Rounded.Language, stringResource(R.string.ui_nav_browser), null, "browser", current, onGo)
        HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Item(Icons.Rounded.Apps, stringResource(R.string.ui_nav_connections), counts.apps.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.ui_nav_apps_count, it, it) }, "connections", current, onGo)
        Item(Icons.Rounded.Settings, stringResource(R.string.ui_nav_settings), null, "settings", current, onGo)
    }
}

/**
 * The drawer's menu, for a top-level screen that draws its own bar instead of using [SubScreen]. Draws nothing
 * where the drawer is permanent: there the sheet is already on screen and the state is null.
 */
@Composable
fun DrawerMenuButton(tint: Color = LocalContentColor.current) {
    val drawer = LocalDrawer.current ?: return
    val scope = rememberCoroutineScope()
    IconButton(onClick = { scope.launch { drawer.open() } }) {
        Icon(Icons.Rounded.Menu, stringResource(R.string.ui_open_menu), tint = tint)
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
        selected = route == current,
        onClick = { onGo(route) },
        modifier = Modifier.height(56.dp),
    )
}
