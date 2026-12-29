package com.past9.phoneaos.checkout

import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.guardian.LocalGuardian
import com.past9.phoneaos.tools.ServerRoute
import org.json.JSONObject

/**
 * Saves a user-confirmed checkout receipt. A phone-local encrypted guardian entry is always kept (works with no
 * server); when a personal server is configured and flag-enabled the receipt is also saved to the library and
 * extracted into the guardian, falling back locally on any server error. No card data or secret is accepted.
 */
class CheckoutReceipts(private val settings: SettingsStore, private val server: ServerRoute? = null) {
    data class Saved(
        val backend: String,
        val localId: String? = null,
        val serverItemId: String? = null,
        val serverReceiptId: String? = null,
        val error: String? = null,
    )

    suspend fun save(receipt: JSONObject): Saved {
        if (CheckoutQuotes.hasSecretArg(receipt)) {
            return Saved("rejected", error = "secret_forbidden: receipts never store card data or secrets")
        }
        val merchant = receipt.optString("merchant").trim().ifBlank { "Manual purchase" }
        val total = receipt.optString("total").trim()
        val currency = receipt.optString("currency").trim().ifBlank { "EUR" }
        val source = receipt.optString("source").trim().ifBlank { "user_confirmed_manual_purchase" }
        val items = receipt.optJSONArray("items")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        val totalCents = receipt.optInt("totalCents", -1)
        val amountText = if (totalCents > 0) "%d.%02d".format(java.util.Locale.US, totalCents / 100, totalCents % 100)
            else Regex("\\d+(?:[.,]\\d{1,2})?").find(total)?.value?.replace(',', '.').orEmpty()
        val local = runCatching {
            LocalGuardian(settings).add(
                kind = "receipt",
                name = merchant.take(160),
                amount = amountText,
                currency = currency.take(3),
                note = "source=$source; items=${items.joinToString(", ").take(400)}",
            )
        }.getOrNull()?.getOrNull()
        val route = server?.takeIf { it.configured() }
            ?: return Saved("local", localId = local?.id)
        return try {
            val text = buildString {
                appendLine("Checkout receipt")
                appendLine("Merchant: $merchant")
                appendLine("Total: $total")
                appendLine("Currency: $currency")
                if (items.isNotEmpty()) appendLine("Items: ${items.joinToString(", ")}")
                appendLine("Source: $source")
            }
            val itemRes = JSONObject(route.call("POST", "/library/items", JSONObject()
                .put("title", "Checkout receipt: ${merchant.take(120)}")
                .put("origin", "checkout")
                .put("text", text), key = "checkout-receipt-${receipt.hashCode()}"))
            if (itemRes.has("error") || itemRes.optBoolean("approvalRequired", false)) {
                return Saved("local", localId = local?.id, error = itemRes.optString("reason").ifBlank { "server_library_failed" })
            }
            val itemId = itemRes.optJSONObject("item")?.optString("id")?.takeIf { it.isNotBlank() }
                ?: itemRes.optJSONObject("data")?.optJSONObject("item")?.optString("id")?.takeIf { it.isNotBlank() }
                ?: return Saved("local", localId = local?.id, error = "server_library_no_id")
            val extract = JSONObject(route.call("POST", "/guardian/extract", JSONObject()
                .put("source", JSONObject().put("kind", "library").put("id", itemId))))
            if (extract.has("error")) return Saved("local", localId = local?.id, serverItemId = itemId, error = "server_extract_failed")
            val receiptId = extract.optJSONObject("receipt")?.optString("id")?.takeIf { it.isNotBlank() }
            Saved("server", localId = local?.id, serverItemId = itemId, serverReceiptId = receiptId)
        } catch (e: Exception) {
            Saved("local", localId = local?.id, error = e.message ?: e.javaClass.simpleName)
        }
    }
}
