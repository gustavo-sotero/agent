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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.guardian.LocalGuardian
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.ui.AgentSheet
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.AppTextField
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.ui.SectionHeader
import com.past9.phoneaos.ui.SheetHead
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class GuardianReceiptView(val id: String, val merchant: String, val amount: String, val confidence: Double, val source: String, val status: String, val needsConfirmation: Boolean)
data class GuardianSubscriptionView(val id: String, val name: String, val amount: String, val cycle: String, val next: String, val status: String, val priceHistory: List<String> = emptyList(), val renewalAt: String = "")
data class GuardianObligationView(val id: String, val title: String, val kind: String, val due: String, val status: String, val source: String = "")

data class GuardianState(
    val local: List<LocalGuardian.Entry> = emptyList(),
    val serverConfigured: Boolean = false,
    val loading: Boolean = true,
    val receipts: List<GuardianReceiptView> = emptyList(),
    val subscriptions: List<GuardianSubscriptionView> = emptyList(),
    val obligations: List<GuardianObligationView> = emptyList(),
    val forecast: String? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

data class GuardianActions(
    val onBack: () -> Unit = {},
    val onAddLocal: (kind: String, name: String, amount: String, currency: String, due: String, note: String) -> Unit = { _, _, _, _, _, _ -> },
    val onRemoveLocal: (String) -> Unit = {},
    val onAckLocal: (String) -> Unit = {},
    val onSnoozeLocal: (String, String) -> Unit = { _, _ -> },
    val onRefresh: () -> Unit = {},
    val onConfirmReceipt: (String) -> Unit = {},
    val onAckObligation: (String) -> Unit = {},
    val onSnoozeObligation: (String) -> Unit = {},
)

@Composable
fun GuardianScreen(state: GuardianState, actions: GuardianActions) {
    var adding by remember { mutableStateOf(false) }
    SubScreen(stringResource(R.string.guardian_title), stringResource(R.string.guardian_sub), actions.onBack) { pad ->
        DetailColumn(pad) {
            if (state.loading) {
                com.past9.phoneaos.ui.LoadingState(Modifier.testTag("guardian-loading"))
                return@DetailColumn
            }
            ServerLine(state.error, isError = true)
            ServerLine(state.notice)
            SectionHeader(stringResource(R.string.guardian_local_title), stringResource(R.string.guardian_local_sub), Modifier.padding(start = 4.dp, top = 4.dp))
            LocalOnlyTag()
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("guardian-local")) {
                if (state.local.isEmpty()) {
                    Text(stringResource(R.string.guardian_local_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.local.forEachIndexed { index, e ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("guardian-local-${e.id}"), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(e.name, style = MaterialTheme.typography.titleSmall)
                                Text(localLine(e), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (e.state != "open") Text(e.state, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            if (e.kind == "obligation" && e.state == "open") {
                                TextButton(onClick = { actions.onAckLocal(e.id) }, modifier = Modifier.heightIn(min = MinTarget).testTag("guardian-local-ack-${e.id}")) { Text(stringResource(R.string.guardian_local_ack)) }
                                TextButton(onClick = { actions.onSnoozeLocal(e.id, "1d") }, modifier = Modifier.heightIn(min = MinTarget).testTag("guardian-local-snooze-${e.id}")) { Text(stringResource(R.string.guardian_local_snooze)) }
                            }
                            IconButton(onClick = { actions.onRemoveLocal(e.id) }, modifier = Modifier.testTag("guardian-local-delete-${e.id}")) {
                                Icon(Icons.Rounded.Close, stringResource(R.string.guardian_local_delete))
                            }
                        }
                    }
                }
            }
            Button(onClick = { adding = true }, modifier = Modifier.heightIn(min = MinTarget).testTag("guardian-local-add")) {
                Icon(Icons.Rounded.Add, null, Modifier.width(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.guardian_local_add))
            }
            if (!state.serverConfigured) {
                AppCard(modifier = Modifier.testTag("guardian-server-off")) {
                    Text(stringResource(R.string.guardian_server_off), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                return@DetailColumn
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SectionHeader(stringResource(R.string.guardian_forecast), state.forecast, Modifier.weight(1f).padding(start = 4.dp, top = 6.dp))
                TextButton(onClick = actions.onRefresh, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTarget).testTag("guardian-refresh")) { Text(stringResource(R.string.mail_refresh)) }
            }
            SectionHeader(stringResource(R.string.guardian_receipts), null, Modifier.padding(start = 4.dp, top = 6.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("guardian-receipts")) {
                if (state.receipts.isEmpty()) {
                    Text(stringResource(R.string.guardian_receipts_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.receipts.forEachIndexed { index, r ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("guardian-receipt-${r.id}")) {
                            Text(r.merchant.ifBlank { r.id }, style = MaterialTheme.typography.titleSmall)
                            Text("${r.amount} · ${r.status}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.guardian_confidence, "%.2f".format(r.confidence)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (r.source.isNotBlank()) Text(stringResource(R.string.guardian_source, r.source), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (r.needsConfirmation) {
                                Text(stringResource(R.string.guardian_low_confidence), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = { actions.onConfirmReceipt(r.id) }, modifier = Modifier.heightIn(min = MinTarget).testTag("guardian-confirm-${r.id}")) { Text(stringResource(R.string.guardian_confirm)) }
                            }
                        }
                    }
                }
            }
            SectionHeader(stringResource(R.string.guardian_subscriptions), null, Modifier.padding(start = 4.dp, top = 6.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("guardian-subscriptions")) {
                if (state.subscriptions.isEmpty()) {
                    Text(stringResource(R.string.guardian_subscriptions_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.subscriptions.forEachIndexed { index, s ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("guardian-subscription-${s.id}")) {
                            Text(s.name.ifBlank { s.id }, style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.guardian_price, s.amount), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (s.priceHistory.isNotEmpty()) Text(
                                stringResource(R.string.guardian_price_history, s.priceHistory.joinToString(" -> ")),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("guardian-subscription-history-${s.id}"),
                            )
                            if (s.next.isNotBlank()) Text(stringResource(R.string.guardian_next_charge, s.next), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("${s.status} · ${s.cycle}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            SectionHeader(stringResource(R.string.guardian_obligations), null, Modifier.padding(start = 4.dp, top = 6.dp))
            AppCard(padding = PaddingValues(vertical = 4.dp), modifier = Modifier.testTag("guardian-obligations")) {
                if (state.obligations.isEmpty()) {
                    Text(stringResource(R.string.guardian_obligations_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    state.obligations.forEachIndexed { index, o ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("guardian-obligation-${o.id}")) {
                            Text(o.title.ifBlank { o.id }, style = MaterialTheme.typography.titleSmall)
                            Text("${o.kind} · ${o.status}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (o.due.isNotBlank()) Text(stringResource(R.string.guardian_due, o.due), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { actions.onAckObligation(o.id) }, modifier = Modifier.heightIn(min = MinTarget).testTag("guardian-ack-${o.id}")) { Text(stringResource(R.string.guardian_ack)) }
                                TextButton(onClick = { actions.onSnoozeObligation(o.id) }, modifier = Modifier.heightIn(min = MinTarget).testTag("guardian-snooze-${o.id}")) { Text(stringResource(R.string.guardian_snooze)) }
                            }
                        }
                    }
                }
            }
        }
    }
    if (adding) {
        AddLocalSheet(onDismiss = { adding = false }, onSave = { kind, name, amount, currency, due, note ->
            actions.onAddLocal(kind, name, amount, currency, due, note); adding = false
        })
    }
}

private fun localLine(e: LocalGuardian.Entry): String {
    val parts = mutableListOf(e.kind)
    e.amountCents?.let { parts += "%.2f %s".format(it / 100.0, e.currency) }
    e.dueAt?.let { parts += it }
    if (e.note.isNotBlank()) parts += e.note
    return parts.joinToString(" · ")
}

@Composable
private fun AddLocalSheet(onDismiss: () -> Unit, onSave: (String, String, String, String, String, String) -> Unit) {
    var kind by remember { mutableStateOf("receipt") }
    var name by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf("EUR") }
    var due by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("guardian-add-dismiss")) { Icon(Icons.Rounded.Close, stringResource(R.string.ui_cancel)) }
                Spacer(Modifier.width(6.dp))
                SheetHead(Icons.Rounded.ReceiptLong, stringResource(R.string.guardian_title), stringResource(R.string.guardian_local_add), stringResource(R.string.guardian_local_sub))
            }
            Text(stringResource(R.string.guardian_local_kind), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
            com.past9.phoneaos.ui.ChoiceChips(listOf("receipt", "subscription", "obligation").map { Triple(it, it, null) }, kind, { kind = it })
            AppTextField(name, { name = it }, Modifier.fillMaxWidth().testTag("guardian-add-name"), label = { Text(stringResource(R.string.guardian_local_name)) }, singleLine = true)
            AppTextField(amount, { amount = it }, Modifier.fillMaxWidth().testTag("guardian-add-amount"), label = { Text(stringResource(R.string.guardian_local_amount)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            AppTextField(currency, { currency = it.take(3).uppercase() }, Modifier.fillMaxWidth().testTag("guardian-add-currency"), label = { Text(stringResource(R.string.guardian_local_currency)) }, singleLine = true)
            AppTextField(due, { due = it }, Modifier.fillMaxWidth().testTag("guardian-add-due"), label = { Text(stringResource(R.string.guardian_local_due)) }, singleLine = true)
            AppTextField(note, { note = it }, Modifier.fillMaxWidth().testTag("guardian-add-note"), label = { Text(stringResource(R.string.guardian_local_note)) }, singleLine = true)
            Button(
                onClick = { onSave(kind, name.trim(), amount.trim(), currency.trim(), due.trim(), note.trim()) },
                enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 8.dp).testTag("guardian-add-save"),
            ) { Text(stringResource(R.string.guardian_local_save)) }
            Spacer(Modifier.height(16.dp))
        }
    }
}

object GuardianParse {
    fun money(cents: Long, currency: String) = "%.2f %s".format(cents / 100.0, currency.ifBlank { "EUR" })
    fun receipts(root: JSONObject): List<GuardianReceiptView> {
        val arr = root.optJSONArray("receipts") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                val src = o.optJSONObject("source")
                GuardianReceiptView(
                    id = o.optString("id"), merchant = o.optString("merchant"),
                    amount = money(o.optLong("totalCents"), o.optString("currency", "EUR")),
                    confidence = o.optDouble("confidence", 0.0),
                    source = listOfNotNull(src?.optString("kind")?.takeIf { it.isNotBlank() }, src?.optString("id")?.takeIf { it.isNotBlank() }).joinToString(":"),
                    status = o.optString("status"), needsConfirmation = o.optBoolean("needsConfirmation"),
                )
            }
        }
    }
    fun subscriptions(root: JSONObject): List<GuardianSubscriptionView> {
        val arr = root.optJSONArray("subscriptions") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                GuardianSubscriptionView(
                    id = o.optString("id"), name = o.optString("name"),
                    amount = money(o.optLong("amountCents"), o.optString("currency", "EUR")),
                    cycle = o.optString("billingCycle"), next = shortStamp(o.optString("renewalAt")), status = o.optString("status"),
                    priceHistory = o.optJSONArray("priceHistory")?.let { arr ->
                        (0 until arr.length()).mapNotNull { j ->
                            arr.optJSONObject(j)?.let { h -> money(h.optLong("amountCents"), h.optString("currency", o.optString("currency", "EUR"))) }
                        }
                    }.orEmpty(),
                    renewalAt = o.optString("renewalAt"),
                )
            }
        }
    }
    fun obligations(root: JSONObject): List<GuardianObligationView> {
        val arr = root.optJSONArray("obligations") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                val src = o.optJSONObject("source")
                val source = listOfNotNull(src?.optString("kind")?.takeIf { it.isNotBlank() }, src?.optString("id")?.takeIf { it.isNotBlank() }).joinToString(":")
                GuardianObligationView(o.optString("id"), o.optString("title"), o.optString("kind"), shortStamp(o.optString("dueAt")), o.optString("status"), source)
            }
        }
    }
    fun forecast(root: JSONObject): String? {
        val f = root.optJSONObject("forecast") ?: return null
        val totals = f.optJSONObject("totalByCurrency") ?: return null
        val parts = totals.keys().asSequence().mapNotNull { key ->
            val o = totals.optJSONObject(key) ?: return@mapNotNull null
            money(o.optLong("cents"), key)
        }.toList()
        if (parts.isEmpty()) return null
        val count = f.optInt("subscriptionsCount")
        return parts.joinToString(", ")
    }
}

@Composable
fun GuardianRoute(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bump by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val loaded = rememberLoaded(bump) {
        val settings = App.graph(ctx).settings
        val local = LocalGuardian(settings).list()
        val link = ServerLink(settings)
        if (!link.configured) return@rememberLoaded GuardianState(local = local, serverConfigured = false, loading = false)
        val client = ServerClient(); val base = link.url!!; val token = link.token!!
        try {
            val receipts = GuardianParse.receipts(client.request(base, token, "GET", "/receipts"))
            val subs = GuardianParse.subscriptions(client.request(base, token, "GET", "/subscriptions"))
            val obs = GuardianParse.obligations(client.request(base, token, "GET", "/obligations"))
            val forecast = runCatching { GuardianParse.forecast(client.request(base, token, "GET", "/guardian/forecast")) }.getOrNull()
            GuardianState(local = local, serverConfigured = true, loading = false, receipts = receipts, subscriptions = subs, obligations = obs, forecast = forecast)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            GuardianState(local = local, serverConfigured = true, loading = false, error = e.message ?: e.javaClass.simpleName)
        }
    }
    val state = loaded?.copy(busy = busy, error = error ?: loaded.error) ?: GuardianState(loading = true, serverConfigured = false)
    GuardianScreen(state, GuardianActions(
        onBack = onBack,
        onAddLocal = { kind, name, amount, currency, due, note ->
            scope.launch {
                error = null
                val failure = withContext(Dispatchers.IO) {
                    val res = LocalGuardian(App.graph(ctx).settings).add(kind, name, amount, currency, due, note).exceptionOrNull()?.message
                    if (res == null) runCatching { com.past9.phoneaos.triggers.Reminders.syncAll(ctx) }
                    res
                }
                if (failure != null) error = failure
                bump++
            }
        },
        onRemoveLocal = { id ->
            scope.launch {
                withContext(Dispatchers.IO) {
                    LocalGuardian(App.graph(ctx).settings).remove(id)
                    runCatching { com.past9.phoneaos.triggers.Reminders.syncAll(ctx) }
                }
                bump++
            }
        },
        onAckLocal = { id ->
            scope.launch {
                withContext(Dispatchers.IO) {
                    LocalGuardian(App.graph(ctx).settings).acknowledge(id)
                    runCatching { com.past9.phoneaos.triggers.Reminders.syncAll(ctx) }
                }
                bump++
            }
        },
        onSnoozeLocal = { id, until ->
            scope.launch {
                withContext(Dispatchers.IO) {
                    LocalGuardian(App.graph(ctx).settings).snooze(id, if (until == "1d") java.time.LocalDate.now().plusDays(1).toString() else until)
                    runCatching { com.past9.phoneaos.triggers.Reminders.syncAll(ctx) }
                }
                bump++
            }
        },
        onRefresh = { bump++ },
        onConfirmReceipt = { id ->
            scope.launch {
                busy = true; error = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        ServerClient().request(link.url!!, link.token!!, "POST", "/receipts/${java.net.URLEncoder.encode(id, "UTF-8")}/confirm")
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false; if (failure != null) error = failure; bump++
            }
        },
        onAckObligation = { id ->
            scope.launch {
                busy = true; error = null
                val failure = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        ServerClient().request(link.url!!, link.token!!, "POST", "/obligations/${java.net.URLEncoder.encode(id, "UTF-8")}/ack")
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false; if (failure != null) error = failure; bump++
            }
        },
        onSnoozeObligation = { id ->
            scope.launch {
                busy = true; error = null
                val until = java.time.Instant.now().plusSeconds(86400).toString()
                val failure = withContext(Dispatchers.IO) {
                    try {
                        val link = ServerLink(App.graph(ctx).settings)
                        ServerClient().request(link.url!!, link.token!!, "POST", "/obligations/${java.net.URLEncoder.encode(id, "UTF-8")}/snooze", JSONObject().put("until", until))
                        null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                }
                busy = false; if (failure != null) error = failure; bump++
            }
        },
    ))
}
