package com.past9.phoneaos.ui.screens

import com.past9.phoneaos.ui.relativeTimeL
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.data.NotificationRow
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SubScreen
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.runtime.saveable.rememberSaveable
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.MinTarget
import java.util.Locale

data class PhoneApp(val pkg: String, val label: String, val icon: android.graphics.drawable.Drawable?)

data class NotificationsActions(
    val onBack: () -> Unit = {},
    /** Leads to the inbox: the same notifications, triaged. */
    val onInbox: (() -> Unit)? = null,
    val onToggle: (String, Boolean) -> Unit = { _, _ -> },
    val onGrantAccess: () -> Unit = {},
)

/** Which apps the agent may read notifications from, and what it has seen. */
@Composable
fun NotificationsScreen(access: Boolean, apps: List<PhoneApp>, allowed: Set<String>, recent: List<NotificationRow>, actions: NotificationsActions,
                        loading: Boolean = false) {
    var query by remember { mutableStateOf("") }
    // Six is what fits without scrolling; the rest is one tap away, and the exact count is always visible.
    var expanded by rememberSaveable { mutableStateOf(false) }
    val visibleRecent = if (expanded) recent else recent.take(6)
    // Turning an app off deletes its saved history: the sheet explains that before anything is removed.
    var offApp by remember { mutableStateOf<PhoneApp?>(null) }
    // Allowed apps first, then alphabetical: computed once per input change, not inside the row loop.
    val shown = remember(apps, query, allowed) { apps.filter { query.isBlank() || it.label.contains(query, true) }.sortedWith(compareBy({ it.pkg !in allowed }, { it.label.lowercase() })) }
    SubScreen(stringResource(R.string.notif_title), pluralStringResource(R.plurals.notif_sub, allowed.size, allowed.size), actions.onBack) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp), end = com.past9.phoneaos.ui.sidePad(16.dp), bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(stringResource(R.string.notif_intro_days, com.past9.phoneaos.system.NotificationReader.RETENTION_DAYS),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp))
            }
            // The inbox is where the same notifications get a state; this is its door.
            actions.onInbox?.let { open ->
                item {
                    AppCard(onClick = open) {
                        Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.inbox_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null)
                        }
                    }
                }
            }
            if (!access) item {
                AppCard(container = MaterialTheme.colorScheme.tertiaryContainer) {
                    Text(stringResource(R.string.notif_access_off), style = com.past9.phoneaos.ui.theme.Eyebrow, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.notif_access_body), color = MaterialTheme.colorScheme.onTertiaryContainer, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = actions.onGrantAccess, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.notif_open_settings)) }
                }
            }
            if (recent.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.notif_lately), stringResource(R.string.notif_lately_sub), Modifier.padding(start = 4.dp, top = 6.dp)) }
                item {
                    AppCard(padding = PaddingValues(vertical = 6.dp)) {
                        visibleRecent.forEach { n ->
                            Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
                                Text(stringResource(R.string.notif_meta_line, n.app.uppercase(Locale.getDefault()), relativeTimeL(n.postedAt).uppercase(Locale.getDefault())), style = com.past9.phoneaos.ui.theme.Eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(n.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(n.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.notif_shown_count, visibleRecent.size, recent.size),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        if (recent.size > 6) TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = MinTarget)) {
                            Text(stringResource(if (expanded) R.string.notif_show_less else R.string.notif_show_all))
                        }
                    }
                }
            }
            item { SectionHeader(stringResource(R.string.notif_apps), stringResource(R.string.notif_apps_sub), Modifier.padding(start = 4.dp, top = 6.dp)) }
            item {
                com.past9.phoneaos.ui.AppTextField(query, { query = it }, placeholder = { Text(stringResource(R.string.notif_search)) }, leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge)
            }
            if (loading && apps.isEmpty()) item(key = "apps-loading") {
                Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(28.dp)) }
            }
            items(shown, key = { it.pkg }) { a ->
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        val icon = a.icon
                        if (icon != null) Image(coil.compose.rememberAsyncImagePainter(icon), null, Modifier.size(36.dp).clip(MaterialTheme.shapes.small)) else Icon(Icons.Rounded.Apps, null, Modifier.size(36.dp))
                        Spacer(Modifier.width(14.dp))
                        Text(a.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        // One named switch with its own 48dp target: the label belongs to it, not to the whole row.
                        Switch(
                            checked = a.pkg in allowed,
                            onCheckedChange = { on -> if (on) actions.onToggle(a.pkg, true) else offApp = a },
                            modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).semantics { contentDescription = a.label },
                        )
                    }
                }
            }
        }
    }
    offApp?.let { a ->
        com.past9.phoneaos.ui.ConfirmSheet(Icons.Rounded.NotificationsOff, a.label,
            stringResource(R.string.notif_history_confirm_title), stringResource(R.string.notif_history_confirm_line),
            confirm = stringResource(R.string.chat_remove),
            onConfirm = { offApp = null; actions.onToggle(a.pkg, false) }, onDismiss = { offApp = null }, destructive = true)
    }
}
