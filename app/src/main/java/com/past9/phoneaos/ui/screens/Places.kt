package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.places.GeofencePlan
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.SubScreen

data class PlaceActions(
    val onBack: () -> Unit = {},
    val onAdd: (String, Int) -> Unit = { _, _ -> },
    val onDelete: (PlaceRow) -> Unit = {},
    val onSimulate: (PlaceRow, String) -> Unit = { _, _ -> },
    val onOpenSettings: () -> Unit = {},
    val onToggleTask: (GeofenceTriggerRow, Boolean) -> Unit = { _, _ -> },
)

@Composable
fun PlacesScreen(
    places: List<PlaceRow>,
    triggers: List<GeofenceTriggerRow>,
    available: Boolean,
    canEnable: Boolean,
    actions: PlaceActions,
    bottomPadding: Dp = 120.dp,
) {
    var adding by remember { mutableStateOf(false) }
    SubScreen(
        stringResource(R.string.places_title),
        stringResource(R.string.places_sub),
        actions.onBack,
        actions = {
            IconButton(onClick = { adding = true }) {
                Icon(Icons.Rounded.Add, stringResource(R.string.places_new))
            }
        },
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad),
            contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp), end = com.past9.phoneaos.ui.sidePad(16.dp), top = 4.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!available || !canEnable) {
                item {
                    AppCard(container = MaterialTheme.colorScheme.tertiaryContainer) {
                        Text(
                            stringResource(if (!available) R.string.places_no_play else R.string.places_no_background),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = actions.onOpenSettings) { Text(stringResource(R.string.places_open_settings)) }
                    }
                }
            }
            if (places.isEmpty()) {
                item { Text(stringResource(R.string.places_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(places, key = { it.id }) { place ->
                    PlaceCard(place, triggers.filter { it.placeId == place.id }, actions)
                }
            }
        }
    }
    if (adding) {
        PlaceEditor(onSave = { name, radius -> actions.onAdd(name, radius); adding = false }, onDismiss = { adding = false })
    }
}

@Composable
private fun PlaceCard(place: PlaceRow, triggers: List<GeofenceTriggerRow>, actions: PlaceActions) {
    val cs = MaterialTheme.colorScheme
    AppCard(padding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Place, null, Modifier.size(22.dp), tint = cs.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(place.name, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.places_radius_value, place.radiusM), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            IconButton(onClick = { actions.onDelete(place) }) {
                Icon(Icons.Rounded.Delete, stringResource(R.string.places_remove), Modifier.size(20.dp), tint = cs.onSurfaceVariant)
            }
        }
        triggers.forEach { t ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(if (t.event == "exit") R.string.places_exit else R.string.places_enter) + " · " +
                            stringResource(
                                when (t.action) {
                                    "task" -> R.string.places_action_task
                                    "wake" -> R.string.places_action_wake
                                    else -> R.string.places_action_remind
                                }
                            ),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.primary,
                    )
                    Text(t.text, style = MaterialTheme.typography.bodyMedium)
                }
                if (t.action == "task") {
                    Switch(checked = t.enabled, onCheckedChange = { on -> actions.onToggleTask(t, on) })
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { actions.onSimulate(place, "enter") }) { Text(stringResource(R.string.places_simulate)) }
        }
    }
}

@Composable
fun PlaceEditor(onSave: (String, Int) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var radius by remember { mutableStateOf(GeofencePlan.DEFAULT_RADIUS_M.toFloat()) }
    AppSheet(
        Icons.Rounded.Place,
        stringResource(R.string.places_title),
        stringResource(R.string.places_new),
        onDismiss,
        primary = stringResource(R.string.settings_save),
        primaryEnabled = name.isNotBlank(),
        onPrimary = { onSave(name.trim(), radius.toInt()) },
    ) {
        SheetField(name, { name = it }, stringResource(R.string.places_name), "")
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.places_radius_value, radius.toInt()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = radius,
            onValueChange = { radius = it },
            valueRange = GeofencePlan.MIN_RADIUS_M.toFloat()..GeofencePlan.MAX_RADIUS_M.toFloat(),
            steps = 7,
        )
        Text(stringResource(R.string.places_use_location), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Section header used by Settings' Places row, kept here so the two screens share one wording. */
@Composable
fun PlacesHeader(modifier: Modifier = Modifier) {
    SectionHeader(stringResource(R.string.places_title), stringResource(R.string.settings_places_sub), modifier)
}
