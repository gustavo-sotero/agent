package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.places.GeofencePlan
import com.past9.phoneaos.places.PlaceDraft
import com.past9.phoneaos.places.PlaceEnvironment
import com.past9.phoneaos.places.PlaceLocationResult
import com.past9.phoneaos.places.PlaceSaveResult
import com.past9.phoneaos.places.SimulationPlan
import com.past9.phoneaos.places.TriggerDraft
import com.past9.phoneaos.places.TriggerSaveResult
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.ChoiceChips
import com.past9.phoneaos.ui.EmptyState
import com.past9.phoneaos.ui.LoadingState
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.SubScreen

data class PlaceActions(
    val onBack: () -> Unit = {},
    val onAdd: (PlaceDraft, (PlaceSaveResult) -> Unit) -> Unit = { _, done -> done(PlaceSaveResult.Failed) },
    val onEdit: (PlaceDraft, (PlaceSaveResult) -> Unit) -> Unit = { _, done -> done(PlaceSaveResult.Failed) },
    val onDelete: (PlaceRow) -> Unit = {},
    val onSimulate: (PlaceRow, String) -> Unit = { _, _ -> },
    val onOpenSettings: () -> Unit = {},
    /** Reverse-geocode a point; the editor keeps whatever it had when the answer is null. */
    val onLookupAddress: (Double, Double, (String?) -> Unit) -> Unit = { _, _, done -> done(null) },
    val onAddTrigger: (PlaceRow, TriggerDraft, (TriggerSaveResult) -> Unit) -> Unit = { _, _, done -> done(TriggerSaveResult.Failed) },
    val onDeleteTrigger: (PlaceRow, GeofenceTriggerRow) -> Unit = { _, _ -> },
    val onToggleTrigger: (GeofenceTriggerRow, Boolean) -> Unit = { _, _ -> },
    /** What a simulation would fire, for the confirmation the screen shows first. */
    val simulatePlan: (Long, String, (SimulationPlan?) -> Unit) -> Unit = { _, _, done -> done(null) },
)

@Composable
fun PlacesScreen(
    places: List<PlaceRow>,
    triggers: List<GeofenceTriggerRow>,
    environment: PlaceEnvironment,
    actions: PlaceActions,
    bottomPadding: Dp = 120.dp,
    onLocate: (callback: (PlaceLocationResult) -> Unit) -> Unit = { it(PlaceLocationResult.Failed) },
    onOpenLocationSettings: () -> Unit = {},
    onOpenMap: (PlaceRow) -> Unit = {},
    syncMessage: String? = null,
    onRetrySync: () -> Unit = {},
    placesLoading: Boolean = false,
    triggersLoading: Boolean = false,
    error: String? = null,
    onRetry: () -> Unit = {},
) {
    // C.12: a rotation used to close every sheet and drop the half-filled place. Only identities are kept here; the
    // editor's own fields are saved, so the sheet reopens on what the user had typed.
    var adding by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var managingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var simulatingId by rememberSaveable { mutableStateOf<Long?>(null) }
    val editing = editingId?.let { id -> places.firstOrNull { it.id == id } }
    val managing = managingId?.let { id -> places.firstOrNull { it.id == id } }
    val simulating = simulatingId?.let { id -> places.firstOrNull { it.id == id } }
    // C.11: the places flow arrives after the first frame; an empty list before that is not "no places".
    val waiting = environment.loading || placesLoading
    // Group triggers once per list, not once per card.
    val byPlace = remember(triggers) { triggers.groupBy { it.placeId } }
    SubScreen(
        stringResource(R.string.places_title),
        stringResource(R.string.places_sub),
        actions.onBack,
        topLevel = true,
        actions = {
            // No capability or no room left: the add control says so by being disabled, and the body explains why.
            IconButton(onClick = { adding = true }, enabled = environment.playServices && environment.fineLocation && environment.backgroundLocation && places.size < GeofencePlan.MAX_PLACES) {
                Icon(Icons.Rounded.Add, stringResource(R.string.places_new))
            }
        },
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad),
            contentPadding = PaddingValues(start = com.past9.phoneaos.ui.sidePad(16.dp), end = com.past9.phoneaos.ui.sidePad(16.dp), top = 4.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (syncMessage != null) item(key = "sync-error") {
                AppCard(container = MaterialTheme.colorScheme.tertiaryContainer) {
                    Text(syncMessage, style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onRetrySync, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_retry)) }
                    }
                }
            }
            if (error != null) {
                item {
                    com.past9.phoneaos.ui.ErrorState(
                        title = stringResource(R.string.places_title),
                        line = stringResource(R.string.ui_action_failed),
                        detail = error.ifBlank { null },
                        onRetry = onRetry,
                    )
                }
            }
            if (error == null && !waiting && (!environment.playServices || !environment.fineLocation || !environment.backgroundLocation)) {
                item {
                    AppCard(container = MaterialTheme.colorScheme.tertiaryContainer) {
                        Text(stringResource(if (!environment.playServices) R.string.places_no_play else R.string.places_no_background), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = actions.onOpenSettings) { Text(stringResource(R.string.places_open_settings)) }
                    }
                }
            }
            if (places.size >= GeofencePlan.MAX_PLACES) item { Text(stringResource(R.string.places_cap_places, GeofencePlan.MAX_PLACES), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (error != null) {
                // The failure state above is the whole answer; never claim there are no places.
            } else if (waiting) {
                // The capabilities and the places are still being read: an empty list here is not "no places".
                item { LoadingState() }
            } else if (places.isEmpty()) {
                // C.13: one shape for an empty list everywhere; the places cap line above stays a line.
                item { EmptyState(stringResource(R.string.places_empty), stringResource(R.string.places_sub)) }
            } else {
                items(places, key = { it.id }) { place ->
                    PlaceCard(place, byPlace[place.id].orEmpty(), actions, triggersLoading = triggersLoading, onEdit = { editingId = place.id }, onManage = { managingId = place.id }, onSimulate = { simulatingId = place.id }, onOpenMap = { onOpenMap(place) })
                }
            }
        }
    }
    if (adding) PlaceEditor(null, environment, onDismiss = { adding = false }, onLocate = onLocate, onOpenSettings = actions.onOpenSettings,
        onOpenLocationSettings = onOpenLocationSettings, onOpenMap = { draft -> onOpenMap(PlaceRow(id = 0, name = draft.name, lat = draft.lat, lng = draft.lng, radiusM = draft.radiusM, kind = draft.kind, address = draft.address, createdAt = 0)) },
        onLookupAddress = actions.onLookupAddress, onSave = { draft, done -> actions.onAdd(draft) { r -> if (r is PlaceSaveResult.Saved) adding = false; done(r) } })
    editing?.let { place ->
        PlaceEditor(place, environment, onDismiss = { editingId = null }, onLocate = onLocate, onOpenSettings = actions.onOpenSettings,
            onOpenLocationSettings = onOpenLocationSettings, onOpenMap = { draft -> onOpenMap(place.copy(name = draft.name, lat = draft.lat, lng = draft.lng, radiusM = draft.radiusM, kind = draft.kind, address = draft.address)) },
            onLookupAddress = actions.onLookupAddress, onSave = { draft, done -> actions.onEdit(draft) { r -> if (r is PlaceSaveResult.Saved) editingId = null; done(r) } })
    }
    managing?.let { place ->
        TriggerSheet(place, byPlace[place.id].orEmpty(), actions, onDismiss = { managingId = null })
    }
    simulating?.let { place ->
        SimulateSheet(place, actions, onDismiss = { simulatingId = null })
    }
}

@Composable
private fun PlaceCard(place: PlaceRow, triggers: List<GeofenceTriggerRow>, actions: PlaceActions, triggersLoading: Boolean = false, onEdit: () -> Unit, onManage: () -> Unit, onSimulate: () -> Unit, onOpenMap: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    AppCard(padding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Place, null, Modifier.size(22.dp), tint = cs.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(place.name, style = MaterialTheme.typography.titleMedium)
                Text(placesKindLabel(place.kind) + " · " + stringResource(R.string.places_radius_value, place.radiusM), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                if (place.address.isNotBlank()) Text(place.address, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2)
            }
            IconButton(onClick = onOpenMap) { Icon(Icons.Rounded.Place, stringResource(R.string.places_open_map), Modifier.size(20.dp), tint = cs.primary) }
            IconButton(onClick = onEdit) { Icon(Icons.Rounded.Edit, stringResource(R.string.places_edit), Modifier.size(20.dp), tint = cs.onSurfaceVariant) }
            IconButton(onClick = { actions.onDelete(place) }) { Icon(Icons.Rounded.Delete, stringResource(R.string.places_remove), Modifier.size(20.dp), tint = cs.onSurfaceVariant) }
        }
        if (triggers.isEmpty() && !triggersLoading) {
            Text(stringResource(R.string.places_no_triggers), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        } else {
            Text(pluralStringResource(R.plurals.places_trigger_count, triggers.size, triggers.size), style = MaterialTheme.typography.labelMedium, color = cs.primary, modifier = Modifier.padding(top = 8.dp))
            // A bounded summary: full management is its own sheet.
            triggers.take(3).forEach { t ->
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(triggerLine(t), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (triggers.isNotEmpty()) TextButton(onClick = onManage, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.places_manage_triggers)) }
            if (triggers.any { it.enabled }) TextButton(onClick = onSimulate, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.places_simulate))
            }
        }
    }
}

@Composable
private fun placesKindLabel(kind: String): String = when (kind) {
    "home" -> stringResource(R.string.places_kind_home)
    "work" -> stringResource(R.string.places_kind_work)
    else -> stringResource(R.string.places_kind_custom)
}

@Composable
private fun typeLabel(event: String, action: String): String =
    stringResource(if (event == "exit") R.string.places_exit else R.string.places_enter) + " · " +
        stringResource(when (action) { "task" -> R.string.places_action_task; "wake" -> R.string.places_action_wake; else -> R.string.places_action_remind })

@Composable
private fun triggerLine(t: GeofenceTriggerRow): String = typeLabel(t.event, t.action) + " · " + t.text

/**
 * Add or edit a place: name, kind, radius, address and coordinates, with current-location, address lookup and the
 * external map as explicit actions. A null fix never closes it, and an invalid field says what to change.
 */
@Composable
fun PlaceEditor(
    initial: PlaceRow?,
    environment: PlaceEnvironment,
    onDismiss: () -> Unit,
    onLocate: ((PlaceLocationResult) -> Unit) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onOpenMap: (PlaceDraft) -> Unit,
    onLookupAddress: (Double, Double, (String?) -> Unit) -> Unit,
    onSave: (PlaceDraft, (PlaceSaveResult) -> Unit) -> Unit,
) {
    var name by rememberSaveable(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var kind by rememberSaveable(initial?.id) { mutableStateOf(initial?.kind ?: "custom") }
    var address by rememberSaveable(initial?.id) { mutableStateOf(initial?.address.orEmpty()) }
    var lat by rememberSaveable(initial?.id) { mutableStateOf(initial?.lat?.toString().orEmpty()) }
    var lng by rememberSaveable(initial?.id) { mutableStateOf(initial?.lng?.toString().orEmpty()) }
    var radius by rememberSaveable(initial?.id) { mutableStateOf((initial?.radiusM ?: GeofencePlan.DEFAULT_RADIUS_M).toFloat()) }
    var locationNote by remember { mutableStateOf<String?>(null) }
    var lookupNote by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var locating by remember { mutableStateOf(false) }
    val latValue = lat.trim().toDoubleOrNull()
    val lngValue = lng.trim().toDoubleOrNull()
    val textError = GeofencePlan.textError(name, address)
    val coordError = when {
        latValue == null || lngValue == null -> stringResource(R.string.places_coords_required)
        latValue !in -90.0..90.0 || lngValue !in -180.0..180.0 -> stringResource(R.string.places_coords_bad)
        else -> null
    }
    val draft = PlaceDraft(initial?.id, name, latValue ?: 0.0, lngValue ?: 0.0, radius.toInt(), kind, address)
    val canSave = textError == null && coordError == null && !saving
    fun locate() {
        locating = true; locationNote = null
        onLocate { result ->
            locating = false
            when (result) {
                is PlaceLocationResult.Located -> {
                    lat = result.lat.toString(); lng = result.lng.toString()
                    result.address?.let { address = it }
                }
                else -> Unit
            }
            locationNote = when (result) {
                is PlaceLocationResult.Located -> null
                PlaceLocationResult.PermissionDenied -> "denied"
                PlaceLocationResult.LocationOff -> "off"
                PlaceLocationResult.Timeout -> "timeout"
                PlaceLocationResult.Failed -> "failed"
            }
        }
    }
    AppSheet(
        Icons.Rounded.Place,
        stringResource(R.string.places_title),
        if (initial == null) stringResource(R.string.places_new) else stringResource(R.string.places_edit),
        onDismiss,
        primary = stringResource(R.string.settings_save),
        primaryEnabled = canSave,
        onPrimary = {
            if (canSave) {
                saving = true; failure = null
                onSave(draft) { result ->
                    saving = false
                    when (result) {
                        is PlaceSaveResult.Saved -> onDismiss()
                        is PlaceSaveResult.Invalid -> failure = result.code
                        is PlaceSaveResult.CapReached -> failure = "cap"
                        PlaceSaveResult.Failed -> failure = "failed"
                    }
                }
            }
        },
        secondary = {
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_cancel)) }
        },
    ) {
        SheetField(name, { name = it }, stringResource(R.string.places_name), "", singleLine = true)
        Spacer(Modifier.height(16.dp))
        ChoiceChips(listOf(Triple("home", stringResource(R.string.places_kind_home), null), Triple("work", stringResource(R.string.places_kind_work), null), Triple("custom", stringResource(R.string.places_kind_custom), null)),
            kind, { kind = it }, label = stringResource(R.string.places_kind))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.places_radius_value, radius.toInt()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(value = radius, onValueChange = { radius = it }, valueRange = GeofencePlan.MIN_RADIUS_M.toFloat()..GeofencePlan.MAX_RADIUS_M.toFloat(), steps = 7)
        Spacer(Modifier.height(12.dp))
        SheetField(address, { address = it }, stringResource(R.string.places_field_address), stringResource(R.string.places_field_address_hint), singleLine = true,
            isError = address.trim().length > GeofencePlan.MAX_ADDRESS, supportingText = if (address.trim().length > GeofencePlan.MAX_ADDRESS) stringResource(R.string.places_address_bad, GeofencePlan.MAX_ADDRESS) else null)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { val la = latValue; val ln = lngValue; if (la != null && ln != null) onLookupAddress(la, ln) { found -> if (found != null) address = found else lookupNote = "failed" } else lookupNote = "coords" },
                modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.places_lookup_address)) }
            TextButton(onClick = { if (latValue != null && lngValue != null) onOpenMap(draft) else lookupNote = "coords" }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.places_open_map)) }
        }
        lookupNote?.let { note ->
            Text(stringResource(if (note == "coords") R.string.places_coords_required else R.string.places_lookup_failed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) { SheetField(lat, { lat = it }, stringResource(R.string.places_field_lat), "0.0", singleLine = true, keyboard = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal)) }
            Column(Modifier.weight(1f)) { SheetField(lng, { lng = it }, stringResource(R.string.places_field_lng), "0.0", singleLine = true, keyboard = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal)) }
        }
        if (coordError != null) Text(coordError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { locate() }, enabled = !locating, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.MyLocation, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.places_locate))
            }
            if (locating) Text(stringResource(R.string.places_locating), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        locationNote?.let { note ->
            val line = when (note) {
                "denied" -> stringResource(R.string.places_locate_denied)
                "off" -> stringResource(R.string.places_locate_off)
                "timeout" -> stringResource(R.string.places_locate_timeout)
                else -> stringResource(R.string.places_locate_failed)
            }
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (note == "denied" || note == "off") TextButton(onClick = if (note == "off") onOpenLocationSettings else onOpenSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (note == "off") R.string.places_open_location_settings else R.string.places_open_settings))
                }
                TextButton(onClick = { locate() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_retry)) }
            }
        }
        if (!environment.playServices) Text(stringResource(R.string.places_no_play), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        failure?.let { f ->
            Spacer(Modifier.height(8.dp))
            Text(
                when (f) {
                    "cap" -> stringResource(R.string.places_cap_places, GeofencePlan.MAX_PLACES)
                    "failed" -> stringResource(R.string.places_save_failed)
                    else -> stringResource(R.string.places_invalid_field)
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
        }
        if (!canSave && textError != null) {
            Spacer(Modifier.height(6.dp))
            val line = when {
                name.isBlank() -> stringResource(R.string.places_name_required)
                name.trim().length > GeofencePlan.MAX_NAME -> stringResource(R.string.places_name_bad, GeofencePlan.MAX_NAME)
                else -> stringResource(R.string.places_address_bad, GeofencePlan.MAX_ADDRESS)
            }
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Every trigger of one place, keyed, with a switch for each action and edit/delete per row. */
@Composable
internal fun TriggerSheet(place: PlaceRow, triggers: List<GeofenceTriggerRow>, actions: PlaceActions, onDismiss: () -> Unit) {
    var editingId by rememberSaveable(place.id) { mutableStateOf<Long?>(null) }
    var adding by rememberSaveable(place.id) { mutableStateOf(false) }
    val editing = editingId?.let { id -> triggers.firstOrNull { it.id == id } }
    AppSheet(Icons.Rounded.Place, place.name, stringResource(R.string.places_manage_triggers), onDismiss,
        primary = stringResource(R.string.places_add_trigger), primaryEnabled = triggers.size < GeofencePlan.MAX_TRIGGERS, onPrimary = { adding = true },
        secondary = { TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_cancel)) } }) {
        if (triggers.isEmpty()) Text(stringResource(R.string.places_no_triggers), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        triggers.forEach { t ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(typeLabel(t.event, t.action), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(t.text, style = MaterialTheme.typography.bodyMedium)
                }
                Switch(checked = t.enabled, onCheckedChange = { actions.onToggleTrigger(t, it) })
                IconButton(onClick = { editingId = t.id }) { Icon(Icons.Rounded.Edit, stringResource(R.string.places_trigger_edit), Modifier.size(18.dp)) }
                IconButton(onClick = { actions.onDeleteTrigger(place, t) }) { Icon(Icons.Rounded.Delete, stringResource(R.string.places_trigger_delete), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        if (triggers.size >= GeofencePlan.MAX_TRIGGERS) Text(stringResource(R.string.places_cap_triggers, GeofencePlan.MAX_TRIGGERS), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (adding) TriggerEditor(place, null, actions, onDismiss = { adding = false }, onDone = { adding = false })
    editing?.let { t -> TriggerEditor(place, t, actions, onDismiss = { editingId = null }, onDone = { editingId = null }) }
}

/** Add or edit one trigger: event, action, text, cooldown and on/off, with the shared bounds. */
@Composable
internal fun TriggerEditor(place: PlaceRow, trigger: GeofenceTriggerRow?, actions: PlaceActions, onDismiss: () -> Unit, onDone: () -> Unit) {
    var event by rememberSaveable(trigger?.id) { mutableStateOf(trigger?.event ?: "enter") }
    var action by rememberSaveable(trigger?.id) { mutableStateOf(trigger?.action ?: "remind") }
    var text by rememberSaveable(trigger?.id) { mutableStateOf(trigger?.text.orEmpty()) }
    var cooldown by rememberSaveable(trigger?.id) { mutableStateOf((trigger?.cooldownMin ?: GeofencePlan.DEFAULT_COOLDOWN_MIN).toString()) }
    var enabled by rememberSaveable(trigger?.id) { mutableStateOf(trigger?.enabled ?: true) }
    var failure by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val cooldownValue = cooldown.trim().toIntOrNull()
    val error = GeofencePlan.triggerError(event, action, text, cooldownValue ?: -1, 0)
    AppSheet(Icons.Rounded.Place, place.name, if (trigger == null) stringResource(R.string.places_add_trigger) else stringResource(R.string.places_trigger_edit), onDismiss,
        primary = stringResource(R.string.settings_save), primaryEnabled = error == null && !saving,
        onPrimary = {
            if (error == null && !saving) {
                saving = true; failure = null
                actions.onAddTrigger(place, TriggerDraft(trigger?.id, place.id, event, action, text, enabled, cooldownValue ?: GeofencePlan.DEFAULT_COOLDOWN_MIN)) { result ->
                    saving = false
                    when (result) {
                        is TriggerSaveResult.Saved -> onDone()
                        is TriggerSaveResult.Invalid -> failure = result.code
                        is TriggerSaveResult.CapReached -> failure = "cap"
                        TriggerSaveResult.Failed -> failure = "failed"
                    }
                }
            }
        },
        secondary = { TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_cancel)) } }) {
        ChoiceChips(listOf(Triple("enter", stringResource(R.string.places_enter), null), Triple("exit", stringResource(R.string.places_exit), null)), event, { event = it }, label = stringResource(R.string.places_trigger_event))
        Spacer(Modifier.height(14.dp))
        ChoiceChips(listOf(Triple("remind", stringResource(R.string.places_action_remind), null), Triple("task", stringResource(R.string.places_action_task), null), Triple("wake", stringResource(R.string.places_action_wake), null)), action, { action = it }, label = stringResource(R.string.places_trigger_action))
        Text(
            stringResource(
                when (action) {
                    "task" -> R.string.places_action_help_task
                    "wake" -> R.string.places_action_help_wake
                    else -> R.string.places_action_help_remind
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp).testTag("places-action-help"),
        )
        Spacer(Modifier.height(16.dp))
        SheetField(text, { text = it }, stringResource(R.string.places_trigger_text), stringResource(R.string.places_trigger_text_hint), minLines = 2,
            isError = text.trim().length > GeofencePlan.MAX_TRIGGER_TEXT, supportingText = if (text.trim().length > GeofencePlan.MAX_TRIGGER_TEXT) stringResource(R.string.places_trigger_text_bad, GeofencePlan.MAX_TRIGGER_TEXT) else null)
        Spacer(Modifier.height(16.dp))
        SheetField(cooldown, { cooldown = it }, stringResource(R.string.places_trigger_cooldown), GeofencePlan.DEFAULT_COOLDOWN_MIN.toString(), singleLine = true,
            keyboard = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
            isError = cooldownValue == null || cooldownValue !in GeofencePlan.MIN_COOLDOWN_MIN..GeofencePlan.MAX_COOLDOWN_MIN,
            supportingText = if (cooldownValue == null || cooldownValue !in GeofencePlan.MIN_COOLDOWN_MIN..GeofencePlan.MAX_COOLDOWN_MIN) stringResource(R.string.places_trigger_cooldown_bad, GeofencePlan.MIN_COOLDOWN_MIN, GeofencePlan.MAX_COOLDOWN_MIN) else null)
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.places_trigger_enabled), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }
        failure?.let { f ->
            Spacer(Modifier.height(8.dp))
            Text(
                when (f) {
                    "cap" -> stringResource(R.string.places_cap_triggers, GeofencePlan.MAX_TRIGGERS)
                    "failed" -> stringResource(R.string.places_save_failed)
                    else -> stringResource(R.string.places_invalid_field)
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** Enter or exit, then the exact count/actions confirmation. Reminder-only simulation still confirms (D18). */
@Composable
internal fun SimulateSheet(place: PlaceRow, actions: PlaceActions, onDismiss: () -> Unit) {
    var event by remember { mutableStateOf<String?>(null) }
    var plan by remember { mutableStateOf<SimulationPlan?>(null) }
    var checking by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    AppSheet(Icons.Rounded.PlayArrow, place.name, stringResource(R.string.places_simulate), onDismiss,
        primary = stringResource(R.string.places_simulate_continue), primaryEnabled = event != null && !checking,
        onPrimary = {
            val e = event
            if (e != null) {
                checking = true
                actions.simulatePlan(place.id, e) { p -> checking = false; plan = p; if (p != null && p.triggers.isNotEmpty()) confirm = true }
            }
        },
        secondary = { TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_cancel)) } }) {
        Text(stringResource(R.string.places_simulate_line), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        ChoiceChips(listOf(Triple("enter", stringResource(R.string.places_enter), null), Triple("exit", stringResource(R.string.places_exit), null)), event.orEmpty(), { event = it }, label = stringResource(R.string.places_trigger_event))
        if (event != null && plan != null && plan!!.triggers.isEmpty()) Text(stringResource(R.string.places_simulate_none, event!!), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (confirm && plan != null) {
        val p = plan!!
        com.past9.phoneaos.ui.ConfirmSheet(Icons.Rounded.PlayArrow, place.name, stringResource(R.string.places_simulate_title, place.name),
            stringResource(R.string.places_simulate_effects, p.triggers.size, p.actions.joinToString(", ")), stringResource(R.string.places_simulate_confirm),
            onConfirm = { confirm = false; onDismiss(); actions.onSimulate(place, p.event) }, onDismiss = { confirm = false }, cancel = stringResource(R.string.ui_cancel), destructive = p.actions.any { it != "remind" })
    }
}
