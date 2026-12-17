package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.sidePad

/**
 * Shown when a server-backed screen is opened without a configured personal server (for example from a stale
 * deep link). The local equivalents stay available from Settings.
 */
@Composable
fun ServerDisabledScreen(title: String, onBack: () -> Unit, onOpenServer: (() -> Unit)? = null) {
    SubScreen(title, null, onBack) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 48.dp),
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
        ) {
            EmptyState(
                stringResource(R.string.server_disabled_title),
                stringResource(R.string.server_disabled_body),
                modifier = Modifier.testTag("server-disabled"),
                action = onOpenServer?.let {
                    {
                        Button(onClick = it, modifier = Modifier.heightIn(min = MinTarget).testTag("server-disabled-open")) {
                            Text(stringResource(R.string.server_open_settings))
                        }
                    }
                },
            )
        }
    }
}

/** A short line under a form or list: error in the error colour, a plain result otherwise. */
@Composable
fun ServerLine(text: String?, isError: Boolean = false) {
    if (text.isNullOrBlank()) return
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
    )
}

/** A scrollable column inside a SubScreen, used by every server/autonomy detail screen. */
@Composable
fun DetailColumn(pad: PaddingValues, content: @Composable () -> Unit) {
    Column(
        Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = sidePad(16.dp), end = sidePad(16.dp)).padding(bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

/** A card with a small title and one line, used for read-only status rows. */
@Composable
fun ServerInfoCard(title: String, line: String, tag: String? = null) {
    AppCard(modifier = if (tag != null) Modifier.testTag(tag) else Modifier) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A compact offline marker reused where a section explains what stays local. */
@Composable
fun LocalOnlyTag() {
    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        androidx.compose.material3.Icon(Icons.Rounded.CloudOff, null, Modifier.padding(end = 6.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.server_local_only), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Short readable timestamp for server ISO strings without pulling a formatter into every row. */
fun shortStamp(raw: String?): String = raw.orEmpty().take(16).replace('T', ' ')
