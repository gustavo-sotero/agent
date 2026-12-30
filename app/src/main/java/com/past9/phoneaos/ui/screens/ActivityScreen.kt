package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.AgentEventRow
import com.past9.phoneaos.system.DateText
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.sidePad
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime

/** Read-only summary shown at the top of Activity: kill switch, policy version and waiting external requests. */
data class ActivityStatus(
    val policyVersion: Int?,
    val policyRules: Int,
    val paused: Boolean,
    val pendingApprovals: Int,
    val externalRequests: Int,
)

/** Result of loading the optional personal-server activity feed and pending approvals; error is shown inline. */
data class ActivityServerSnapshot(
    val report: JSONObject? = null,
    val pendingApprovals: Int = 0,
    val externalRequests: Int = 0,
    val error: String? = null,
)

/**
 * What the agent did while the phone was in a pocket: one line per background run, oldest history pruned so the feed
 * never grows without a bound. It reads the events it was handed; loading happens off the main thread in the route.
 */
@Composable
fun ActivityScreen(
    events: List<AgentEventRow>?,
    now: Long,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    policyVersion: Int? = null,
    policyRules: Int = 0,
    paused: Boolean = false,
    pendingApprovals: Int = 0,
    externalRequests: Int = 0,
    onOpenRooms: (() -> Unit)? = null,
    serverActivity: JSONObject? = null,
    serverError: String? = null,
) {
    var filter by remember { mutableStateOf<String?>(null) }
    val merged = remember(events, serverActivity, now) {
        events.orEmpty() + serverEvents(serverActivity, now)
    }
    val shown = remember(merged, filter) {
        merged.filter { filter == null || it.kind == filter }.sortedByDescending { it.at }
    }
    val days = remember(shown) { shown.groupBy { dayKey(it.at) } }
        SubScreen(stringResource(R.string.activity_title), stringResource(R.string.activity_sub), onBack, topLevel = true) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(start = sidePad(16.dp), end = sidePad(16.dp), bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "filters") {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActChip(filter == null, { filter = null }, stringResource(R.string.home_all))
                    ActChip(filter == "routine", { filter = "routine" }, stringResource(R.string.ui_nav_routines))
                    ActChip(filter == "watcher", { filter = "watcher" }, stringResource(R.string.activity_watchers))
                    ActChip(filter == "triage", { filter = "triage" }, stringResource(R.string.inbox_title))
                    ActChip(filter == "night", { filter = "night" }, stringResource(R.string.activity_overnight))
                    ActChip(filter == "policy", { filter = "policy" }, stringResource(R.string.autonomy_policy_title))
                }
            }
            item(key = "policy-status") {
                AppCard(modifier = Modifier.testTag("activity-policy")) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Shield, null, Modifier.size(18.dp),
                                tint = if (paused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(R.string.autonomy_kill_title),
                                style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
                            )
                            Text(
                                stringResource(if (paused) R.string.sentinel_paused else R.string.sentinel_active),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (paused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (policyVersion != null) {
                            Text(
                                stringResource(R.string.autonomy_policy_line, policyVersion, policyRules),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            stringResource(R.string.activity_pending_approvals, pendingApprovals),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            stringResource(R.string.activity_external_requests, externalRequests),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!serverError.isNullOrBlank()) {
                            Text(
                                "Server unavailable: $serverError",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("activity-server-error"),
                            )
                        }
                        if (onOpenRooms != null) {
                            OutlinedButton(
                                onClick = onOpenRooms,
                                modifier = Modifier.heightIn(min = MinTarget).testTag("activity-rooms"),
                            ) {
                                Icon(Icons.Rounded.Groups, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.rooms_title))
                            }
                        }
                    }
                }
            }
            when {
                events == null -> item(key = "loading") { com.past9.phoneaos.ui.LoadingState() }
                shown.isEmpty() -> item(key = "empty") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.History, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.activity_empty), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> days.forEach { (day, dayEvents) ->
                    item(key = "day-$day") {
                        SectionHeader(DateText.dayHeading(
                            androidx.compose.ui.platform.LocalContext.current, dayEvents.first().at, now,
                        ), "", Modifier.padding(start = 4.dp, top = 6.dp))
                    }
                    dayEvents.forEach { event ->
                        item(key = event.id) { EventRow(event, now) { onOpen(routeOf(event.kind)) } }
                    }
                }
            }
        }
    }
}

/**
 * The same pill the other screens filter with (Memory, People): a `FilterChip` is 32 dp by default, under the 48 dp
 * the app asks of every target, so the height and the pill shape are set here once for the five filters (C.13, C.14).
 */
@Composable
private fun ActChip(selected: Boolean, onClick: () -> Unit, label: String) {
    com.past9.phoneaos.ui.AppFilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        shape = RoundedCornerShape(50),
        modifier = Modifier.heightIn(min = MinTarget),
    )
}

/** Local calendar day, not the UTC day a raw millis division would give. */
private fun dayKey(at: Long): Long =
    java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()

private fun serverTime(raw: String?): Long {
    if (raw.isNullOrBlank()) return 0L
    return runCatching { Instant.parse(raw).toEpochMilli() }
        .recoverCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
        .getOrDefault(0L)
}

/** Server activity entries rendered in the same feed with a Server source label (redacted action/reason only). */
private fun serverEvents(report: JSONObject?, now: Long): List<AgentEventRow> {
    if (report == null) return emptyList()
    val out = mutableListOf<AgentEventRow>()
    val actions = report.optJSONArray("actions")
    if (actions != null) for (i in 0 until actions.length()) {
        val o = actions.optJSONObject(i) ?: continue
        val event = o.optString("event").ifBlank { "action" }
        val target = o.optString("target").takeIf { it.isNotBlank() }
        val at = serverTime(o.optString("createdAt")).takeIf { it > 0 } ?: now
        out += AgentEventRow(
            id = -1L - i, at = at, kind = "server", refId = 0,
            title = target ?: event,
            line = "Server · $event" + (target?.let { " · $it" } ?: ""),
            status = o.optString("status").ifBlank { "ok" },
        )
    }
    val denials = report.optJSONArray("denials")
    if (denials != null) for (i in 0 until denials.length()) {
        val o = denials.optJSONObject(i) ?: continue
        val event = o.optString("event").ifBlank { "denied" }
        val target = o.optString("target").takeIf { it.isNotBlank() }
        val reason = o.optString("reason").takeIf { it.isNotBlank() }
        val at = serverTime(o.optString("createdAt")).takeIf { it > 0 } ?: now
        out += AgentEventRow(
            id = -10000L - i, at = at, kind = "policy", refId = 0,
            title = target ?: event,
            line = "Server · $event" + (target?.let { " · $it" } ?: "") + (reason?.let { " · $it" } ?: ""),
            status = "failed",
        )
    }
    return out
}

private fun routeOf(kind: String): String = when (kind) {
    "routine", "watcher" -> "routines"
    "triage" -> "inbox"
    "night" -> "chat"
    "policy" -> "autonomy"
    "server" -> "server-connections"
    else -> "routines"
}

private fun iconOf(kind: String): ImageVector = when (kind) {
    "watcher" -> Icons.Rounded.Visibility
    "triage" -> Icons.Rounded.Inbox
    "night" -> Icons.Rounded.DarkMode
    "policy" -> Icons.Rounded.Shield
    "helper" -> Icons.Rounded.SmartToy
    else -> Icons.Rounded.Schedule
}

@Composable
private fun EventRow(event: AgentEventRow, now: Long, onOpen: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val tone = when (event.status) {
        "failed" -> MaterialTheme.colorScheme.error
        "ok" -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    AppCard(onClick = onOpen) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
            Icon(iconOf(event.kind), null, Modifier.size(20.dp).padding(top = 2.dp), tint = tone)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(event.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(DateText.time(context, event.at), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(event.line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).background(tone, CircleShape))
                    if (event.status == "failed") {
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.activity_failed), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}
