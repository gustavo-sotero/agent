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
import com.past9.phoneaos.ui.AppCard
import com.past9.phoneaos.ui.MinTarget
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
    val readOnly: Boolean = true,
) {
    val totalLine: String get() = com.past9.phoneaos.checkout.MoneyFormat.formatMoney(totalCents, currency)
    val canApprove: Boolean get() = blocked == null && stage == "AWAIT_APPROVAL"
    val canAutoSubmitPayment: Boolean get() = false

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
            )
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
        Text(stringResource(R.string.checkout_no_card_storage), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.blocked?.let { Text(stringResource(R.string.checkout_blocked, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        when {
            state.stage == "MANUAL_PURCHASE" -> {
                Text(stringResource(R.string.checkout_manual_instruction), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                onConfirmManualPurchase?.let { confirm ->
                    Button(onClick = confirm, modifier = Modifier.fillMaxWidth().heightIn(min = MinTarget).padding(top = 8.dp).testTag("checkout-confirm-manual")) {
                        Text(stringResource(R.string.checkout_confirm_manual))
                    }
                }
            }
            state.stage == "DONE" -> Text(stringResource(R.string.checkout_done), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
            else -> if (onApprove != null || onDeny != null) Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
