package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.checkout.CheckoutFillResult
import com.past9.phoneaos.checkout.CheckoutFlow
import com.past9.phoneaos.checkout.CheckoutReceipts
import com.past9.phoneaos.checkout.CheckoutSessionStore
import com.past9.phoneaos.checkout.MoneyFormat
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.MinTarget
import com.past9.phoneaos.vaultgate.BiometricConfirmRequest
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import org.json.JSONArray
import org.json.JSONObject

/**
 * Checkout approval card state shown outside the model: merchant, exact total, currency and items come from the
 * captured page quote. Approve opens the user's own manual payment path; there is no card form and no auto-submit.
 */
data class CheckoutApprovalState(
    val id: String,
    val merchant: String,
    val totalCents: Int,
    val currency: String,
    val items: List<String>,
    val stage: String = "AWAIT_APPROVAL",
    val blocked: String? = null,
    val readOnly: Boolean = false,
    val origin: String = "",
    val pageUrl: String = "",
    val capturedAt: Long = 0L,
    val domHash: String = "",
    val biometricConfirmed: Boolean = false,
) {
    val totalLine: String get() = MoneyFormat.formatMoney(totalCents, currency)
    val canApprove: Boolean get() = blocked == null && stage in setOf("AWAIT_APPROVAL", "CAPTURED")
    val isManualStage: Boolean get() = stage in setOf(
        "MANUAL_PURCHASE", "APPROVED", "FILLED", "NAVIGATION", "AWAITING_MANUAL_PURCHASE",
    )
    val canConfirmManualPurchase: Boolean get() = blocked == null && stage in setOf(
        "MANUAL_PURCHASE", "AWAITING_MANUAL_PURCHASE", "NAVIGATION", "FILLED",
    )
    val isDone: Boolean get() = stage == "DONE" || stage == "RECEIPT"
    val canAutoSubmitPayment: Boolean get() = false

    /** Round-trips the card through chat activity metadata; only captured quote fields and no secrets. */
    fun toCard(): JSONObject = JSONObject()
        .put("id", id).put("merchant", merchant).put("totalCents", totalCents).put("currency", currency)
        .put("items", JSONArray(items)).put("stage", stage)
        .put("origin", origin).put("pageUrl", pageUrl).put("capturedAt", capturedAt).put("domHash", domHash)
        .put("biometricConfirmed", biometricConfirmed)
        .also { out -> blocked?.let { out.put("blocked", it) } }

    companion object {
        /** Parses the card metadata stored in the chat activity row; returns null when the quote is incomplete. */
        fun fromCard(card: JSONObject?): CheckoutApprovalState? {
            if (card == null) return null
            val merchant = card.optString("merchant").trim()
            val cents = card.optInt("totalCents", -1)
            val currency = card.optString("currency").trim()
            if (merchant.isEmpty() || cents <= 0 || currency.isEmpty()) return null
            val arr = card.optJSONArray("items") ?: JSONArray()
            val items = (0 until arr.length()).mapNotNull { i -> arr.optString(i).trim().takeIf { it.isNotEmpty() } }.take(40)
            val blocked = if (card.has("blocked") && !card.isNull("blocked")) card.optString("blocked").takeIf { it.isNotBlank() } else null
            return CheckoutApprovalState(
                id = card.optString("id"),
                merchant = merchant,
                totalCents = cents,
                currency = currency,
                items = items,
                stage = card.optString("stage").ifBlank { "AWAIT_APPROVAL" },
                blocked = blocked,
                readOnly = false,
                origin = card.optString("origin"),
                pageUrl = card.optString("pageUrl"),
                capturedAt = card.optLong("capturedAt", 0L),
                domHash = card.optString("domHash"),
                biometricConfirmed = card.optBoolean("biometricConfirmed", false),
            )
        }
    }
}

/** Non-secret order tracking data derived by CheckoutReceipts; shown as a card outside the model. */
data class CheckoutTrackingState(
    val source: String,
    val merchant: String,
    val totalMinor: Int,
    val currency: String,
    val capturedOrigin: String,
    val receiptId: String,
    val libraryItemId: String? = null,
    val guardianId: String? = null,
) {
    val totalLine: String get() = MoneyFormat.formatMoney(totalMinor, currency)

    fun toJson(): JSONObject = JSONObject()
        .put("source", source).put("merchant", merchant).put("totalMinor", totalMinor)
        .put("currency", currency).put("capturedOrigin", capturedOrigin).put("receiptId", receiptId)
        .also { out ->
            libraryItemId?.takeIf { it.isNotBlank() }?.let { out.put("libraryItemId", it) }
            guardianId?.takeIf { it.isNotBlank() }?.let { out.put("guardianId", it) }
        }

    companion object {
        fun fromJson(json: JSONObject?): CheckoutTrackingState? {
            if (json == null) return null
            val merchant = json.optString("merchant").trim()
            val source = json.optString("source").trim()
            val total = json.optInt("totalMinor", -1)
            val currency = json.optString("currency").trim()
            val receiptId = json.optString("receiptId").trim()
            if (merchant.isEmpty() || source.isEmpty() || total < 0 || currency.isEmpty() || receiptId.isEmpty()) return null
            return CheckoutTrackingState(
                source = source,
                merchant = merchant,
                totalMinor = total,
                currency = currency,
                capturedOrigin = json.optString("capturedOrigin").trim(),
                receiptId = receiptId,
                libraryItemId = json.optString("libraryItemId").takeIf { it.isNotBlank() && !json.isNull("libraryItemId") },
                guardianId = json.optString("guardianId").takeIf { it.isNotBlank() && !json.isNull("guardianId") },
            )
        }

        fun fromMeta(meta: JSONObject?): CheckoutTrackingState? {
            if (meta == null) return null
            return fromJson(meta.optJSONObject("checkout_tracking"))
                ?: fromJson(meta.optJSONObject("tracking"))
                ?: fromJson(meta.optJSONObject("receipt")?.optJSONObject("tracking"))
                ?: if (meta.has("receiptId") && meta.has("merchant")) fromJson(meta) else null
        }
    }
}

@Composable
fun CheckoutApprovalCard(
    state: CheckoutApprovalState,
    onApprove: (() -> Unit)? = {},
    onDeny: (() -> Unit)? = {},
    onConfirmManualPurchase: (() -> Unit)? = null,
) {
    AppCard(modifier = Modifier.testTag("checkout-approval")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ShoppingCart, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.padding(start = 10.dp)) {
                Text(stringResource(R.string.checkout_approval_title), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text(state.merchant, style = MaterialTheme.typography.titleMedium)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.checkout_total, state.totalLine), style = MaterialTheme.typography.titleSmall)
        if (state.items.isNotEmpty()) Text(stringResource(R.string.checkout_items, state.items.joinToString(", ")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.origin.isNotBlank()) Text(stringResource(R.string.checkout_captured_origin, state.origin), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("checkout-captured-origin"))
        Text(stringResource(R.string.checkout_no_card_storage), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.blocked?.let { Text(stringResource(R.string.checkout_blocked, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        when {
            state.isDone -> Text(stringResource(R.string.checkout_done), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
            state.isManualStage -> {
                Text(stringResource(R.string.checkout_manual_instruction), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                if (onConfirmManualPurchase != null && state.canConfirmManualPurchase) {
                    Button(onClick = onConfirmManualPurchase, modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 8.dp).testTag("checkout-confirm-manual")) {
                        Text(stringResource(R.string.checkout_confirm_manual))
                    }
                }
            }
            else -> if (!state.readOnly && (onApprove != null || onDeny != null)) Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                onDeny?.let { deny ->
                    OutlinedButton(onClick = deny, enabled = state.blocked == null, modifier = Modifier.weight(1f).heightIn(min = MinTarget).testTag("checkout-deny")) {
                        Text(stringResource(R.string.checkout_deny))
                    }
                }
                onApprove?.let { approve ->
                    Button(onClick = approve, enabled = state.canApprove, modifier = Modifier.weight(1f).heightIn(min = MinTarget).testTag("checkout-approve")) {
                        Text(stringResource(R.string.checkout_approve))
                    }
                }
            }
        }
    }
}

@Composable
fun CheckoutTrackingCard(state: CheckoutTrackingState) {
    AppCard(modifier = Modifier.testTag("checkout-tracking")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ReceiptLong, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.padding(start = 10.dp)) {
                Text(stringResource(R.string.checkout_tracking_title), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text(state.merchant, style = MaterialTheme.typography.titleMedium)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.checkout_total, state.totalLine), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.checkout_tracking_source, state.source), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("checkout-tracking-source"))
        if (state.capturedOrigin.isNotBlank()) Text(stringResource(R.string.checkout_tracking_origin, state.capturedOrigin), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("checkout-tracking-origin"))
        Text(stringResource(R.string.checkout_tracking_receipt, state.receiptId), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("checkout-tracking-receipt"))
        state.guardianId?.let { Text(stringResource(R.string.checkout_tracking_guardian, it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        state.libraryItemId?.let { Text(stringResource(R.string.checkout_tracking_library, it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

enum class CheckoutCardAction { APPROVE, DENY, CONFIRM_MANUAL_PURCHASE }

data class CheckoutCardOutcome(
    val state: CheckoutApprovalState? = null,
    val receipt: JSONObject? = null,
    val tracking: JSONObject? = null,
    val error: String? = null,
)

private fun stateOf(id: String, flow: CheckoutFlow): CheckoutApprovalState? {
    val quote = flow.currentQuote ?: return null
    return CheckoutApprovalState(
        id = id,
        merchant = quote.merchant,
        totalCents = quote.totalCents,
        currency = quote.currency,
        items = quote.items,
        stage = flow.currentStage.name,
        blocked = flow.blocked,
        readOnly = false,
        origin = quote.origin,
        pageUrl = quote.pageUrl,
        capturedAt = quote.capturedAt,
        domHash = quote.domHash,
        biometricConfirmed = flow.currentApproval?.biometricConfirmed == true,
    )
}

/**
 * Runs the approval-card controls through the same CheckoutFlow and BiometricGate steps as the tool flow.
 * Approval and manual-purchase confirmation always require a fresh approved platform biometric result.
 */
suspend fun runCheckoutCardAction(
    state: CheckoutApprovalState,
    action: CheckoutCardAction,
    store: CheckoutSessionStore,
    gate: BiometricGate,
    fillContact: (suspend () -> CheckoutFillResult?)? = null,
    navigatePage: (suspend (String) -> Boolean)? = null,
    onReceipt: (suspend (JSONObject) -> CheckoutReceipts.Saved?)? = null,
): CheckoutCardOutcome {
    val flow = store.get(state.id) ?: return CheckoutCardOutcome(state = state, error = "not_found")
    val quote = flow.currentQuote ?: return CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state, error = "quote_missing")
    if (flow.approvalExpired()) flow.apply(CheckoutFlow.Event.EXPIRE)
    return when (action) {
        CheckoutCardAction.DENY -> {
            if (flow.currentStage != CheckoutFlow.Stage.BLOCKED) flow.apply(CheckoutFlow.Event.DENY)
            CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state, error = flow.blocked ?: "denied")
        }
        CheckoutCardAction.APPROVE -> {
            if (flow.currentStage != CheckoutFlow.Stage.CAPTURED && flow.currentStage != CheckoutFlow.Stage.AWAIT_APPROVAL) {
                return CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state, error = "invalid_stage")
            }
            val outcome = gate.confirm(BiometricConfirmRequest(
                title = "Approve purchase at ${quote.merchant}",
                details = com.past9.phoneaos.checkout.CheckoutCopy.approvalCard(quote),
            ))
            if (outcome != BiometricOutcome.APPROVED) {
                flow.apply(CheckoutFlow.Event.DENY)
                return CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state, error = "checkout_declined")
            }
            val stage = flow.apply(CheckoutFlow.Event.APPROVE, biometric = true)
            if (stage == CheckoutFlow.Stage.BLOCKED) return CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state, error = flow.blocked ?: "approval_invalid")
            runCatching { fillContact?.invoke() }
            flow.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE)
            CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state)
        }
        CheckoutCardAction.CONFIRM_MANUAL_PURCHASE -> {
            if (flow.currentStage == CheckoutFlow.Stage.BLOCKED) {
                return CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state, error = flow.blocked ?: "blocked")
            }
            // Card confirmation after approval/fill advances through the captured-URL navigation stage without
            // inventing any new destination; a different origin would have been refused by CheckoutFlow.
            if (flow.currentStage == CheckoutFlow.Stage.FILLED) {
                val target = quote.pageUrl.ifBlank { "/" }
                val nav = flow.navigate(target, userConfirmed = false)
                if (nav == CheckoutFlow.Stage.BLOCKED) return CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state, error = flow.blocked ?: "navigation_blocked")
            }
            if (flow.currentStage == CheckoutFlow.Stage.NAVIGATION) {
                val resolved = flow.navigationUrl ?: quote.pageUrl.ifBlank { "/" }
                val navigated = runCatching { navigatePage?.invoke(resolved) }.getOrNull() == true
                if (!navigated) {
                    return CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state, error = "navigation_unavailable")
                }
                flow.apply(CheckoutFlow.Event.NAVIGATION_DONE)
            }
            if (flow.currentStage != CheckoutFlow.Stage.AWAITING_MANUAL_PURCHASE && flow.currentStage != CheckoutFlow.Stage.MANUAL_PURCHASE) {
                return CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state, error = "invalid_stage")
            }
            val outcome = gate.confirm(BiometricConfirmRequest(
                title = "Confirm manual purchase at ${quote.merchant}",
                details = com.past9.phoneaos.checkout.CheckoutCopy.confirmCard(quote),
            ))
            if (outcome != BiometricOutcome.APPROVED) {
                return CheckoutCardOutcome(state = stateOf(state.id, flow) ?: state, error = "checkout_declined")
            }
            val stage = flow.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE, biometric = true)
            val newState = stateOf(state.id, flow) ?: state
            if (stage != CheckoutFlow.Stage.RECEIPT) {
                return CheckoutCardOutcome(state = newState, error = flow.blocked ?: "not_completed")
            }
            val receipt = CheckoutReceipts.receiptFor(quote)
            val saved = runCatching { onReceipt?.invoke(receipt) }.getOrNull()
            CheckoutCardOutcome(state = newState, receipt = saved?.receipt ?: receipt, tracking = saved?.tracking)
        }
    }
}
