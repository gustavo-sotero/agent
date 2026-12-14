package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.content.Context
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.inbox.InboxActions
import com.past9.phoneaos.system.StuckInputs
import com.past9.phoneaos.system.StuckItem
import com.past9.phoneaos.system.StuckKind
import com.past9.phoneaos.triggers.FocusActions
import com.past9.phoneaos.triggers.Routines
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.launch

/**
 * The four states that can outlive their job: a focus session nobody stopped, a snooze that expired while the phone
 * was off, a routine the ledger parked, and a helper row whose process is gone. Each repair is an existing action.
 */
@Composable
fun StuckSheet(
    onDismiss: () -> Unit,
    load: suspend (Context) -> StuckInputs = { StuckInputs.load(it) },
    repair: suspend (Context, StuckItem) -> Boolean = { c, s -> repairStuck(c, s) },
) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val found = rememberLoaded(tick) { load(context) }
    if (found == null) {
        AppSheet(Icons.Rounded.History, stringResource(R.string.stuck_title), "", onDismiss = onDismiss,
            primary = stringResource(R.string.rel_close), primaryEnabled = true, onPrimary = onDismiss) {
            Text(stringResource(R.string.stuck_loading), style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf<Long?>(null) }
    val rows = found.scan()
    val fix: suspend (StuckItem) -> Boolean = { s -> runCatching { repair(context, s) }.getOrDefault(false) }
    AppSheet(Icons.Rounded.History, stringResource(R.string.stuck_title),
        if (rows.isEmpty()) stringResource(R.string.stuck_all_clear) else stringResource(R.string.stuck_count, rows.size),
        onDismiss = onDismiss, primary = if (rows.isEmpty()) stringResource(R.string.rel_done) else stringResource(R.string.stuck_fix_all),
        primaryEnabled = rows.isNotEmpty(), onPrimary = {
            if (rows.isEmpty()) onDismiss() else scope.launch {
                var firstFail: Long? = null
                rows.forEach { if (!fix(it)) firstFail = firstFail ?: it.id }
                // Any failure keeps the list up with its reason instead of claiming everything was repaired.
                if (firstFail == null) tick++ else failed = firstFail
            }
        },
        secondary = { TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.rel_close)) } }) {
        if (rows.isEmpty()) {
            Text(stringResource(R.string.stuck_all_clear), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        rows.forEach { s ->
            val title = when (s.kind) {
                StuckKind.FOCUS -> stringResource(R.string.stuck_focus)
                StuckKind.SNOOZE -> stringResource(R.string.stuck_snooze)
                StuckKind.ROUTINE -> stringResource(R.string.stuck_routine)
                StuckKind.HELPER -> stringResource(R.string.stuck_helper)
            }
            Surface(onClick = { scope.launch { if (!fix(s)) failed = s.id else tick++ } },
                color = androidx.compose.ui.graphics.Color.Transparent) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(if (s.name.isBlank()) title else s.name, style = MaterialTheme.typography.titleSmall)
                        Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (failed == s.id) Text(stringResource(R.string.stuck_fix_failed),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Text(stringResource(R.string.rel_fix_it), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/** The real repairs: every one already exists behind its owning action, so the sheet only picks the right one. */
private suspend fun repairStuck(context: Context, s: StuckItem): Boolean = runCatching {
    when (s.kind) {
        StuckKind.FOCUS -> FocusActions(context).abandon()
        StuckKind.SNOOZE -> InboxActions.unsnooze(context, s.id, App.graph(context).db)
        StuckKind.ROUTINE -> Routines.runNow(context, s.id)
        StuckKind.HELPER -> App.graph(context).runtime.dismissHelper(s.id)
    }
}.isSuccess
