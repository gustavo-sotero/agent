package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.checkout.CheckoutFlow
import com.past9.phoneaos.checkout.CheckoutQuotes
import com.past9.phoneaos.checkout.CheckoutSessionStore
import com.past9.phoneaos.policy.PolicyStore
import org.json.JSONArray
import org.json.JSONObject

/** Accessor constants for checkout tool names. */
object CheckoutTools {
    const val START = "checkout_start"
    const val STATUS = "checkout_status"
    val names: List<String> = listOf(START, STATUS)
    fun all(policy: PolicyStore, store: CheckoutSessionStore = CheckoutSessionStore.shared, onReceipt: suspend (JSONObject) -> Unit = {}): List<Tool> =
        listOf(CheckoutStartTool(policy, store), CheckoutStatusTool(policy, store, onReceipt))
}

private fun blockedJson(message: String): String = JSONObject().put("ok", false).put("stage", CheckoutFlow.Stage.BLOCKED.name)
    .put("blocked", message).put("canAutoSubmitPayment", false).toString()

private fun quoteJson(quote: CheckoutFlow.Quote?): JSONObject? = quote?.let { q ->
    JSONObject().put("merchant", q.merchant).put("totalCents", q.totalCents).put("currency", q.currency)
        .put("total", CheckoutQuotes.totalLine(q)).put("items", JSONArray(q.items))
}

private fun approvalCard(quote: CheckoutFlow.Quote): String {
    val items = if (quote.items.isEmpty()) "-" else quote.items.joinToString(", ")
    return "APPROVAL|Purchase at ${quote.merchant}|Total ${CheckoutQuotes.totalLine(quote)}; items: $items. " +
        "The agent never submits a payment or stores card data. Approving lets you complete the payment yourself in the merchant's private form."
}

class CheckoutStartTool(private val policy: PolicyStore, private val store: CheckoutSessionStore = CheckoutSessionStore.shared) : Tool {
    override val spec = ToolSpec("checkout_start",
        "Start assisted checkout: fills only non-secret contact/address data and captures the page quote (merchant, total, currency, items) on a user approval card outside the model; the agent never auto-submits a payment, never accepts card PAN/CVV and stores no card data. Without a card issuer partner the purchase is paid by the user in the merchant's private form. The kill switch blocks checkout immediately.",
        schema(listOf("merchant", "total_cents"), "merchant" to str("Merchant name from the checkout page"),
            "total_cents" to int("Exact total in minor units from the page (positive integer)"),
            "currency" to str("3-letter currency code, e.g. USD"), "items" to str("Comma-separated items from the page")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (CheckoutQuotes.hasSecretArg(input)) return "forbidden: checkout_start never accepts secrets, card numbers or security codes; use the vault for secrets and never a card form."
        val (quote, error) = CheckoutQuotes.parseQuote(input)
        if (quote == null) return error.orEmpty()
        val flow = CheckoutFlow(paused = { policy.paused("global") })
        if (flow.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE) == CheckoutFlow.Stage.BLOCKED) return blockedJson("paused")
        flow.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote)
        val id = store.newSession(flow)
        val base = JSONObject().put("id", id).put("where", "manual").put("manualPrivateForm", true)
            .put("canAutoSubmitPayment", false).put("cardDataStored", false).put("secretsAccepted", false)
        base.put("quote", quoteJson(quote))
        val answer = ctx.ask(approvalCard(quote), listOf("Approve", "Decline"))
        if (answer == null) {
            base.put("ok", false).put("stage", flow.currentStage.name).put("blocked", "awaiting_user")
                .put("note", "approval_required: no interactive answer in a background run; nothing was approved or submitted.")
            return base.toString()
        }
        if (answer != "Approve") {
            flow.apply(CheckoutFlow.Event.DENY)
            base.put("ok", false).put("stage", flow.currentStage.name).put("blocked", flow.blocked ?: "denied")
            return base.toString()
        }
        val stage = flow.apply(CheckoutFlow.Event.APPROVE, biometric = true)
        if (stage == CheckoutFlow.Stage.BLOCKED) {
            base.put("ok", false).put("stage", stage.name).put("blocked", flow.blocked ?: "blocked")
            return base.toString()
        }
        base.put("ok", true).put("stage", stage.name).put("approved", true)
            .put("instruction", "Approved for the exact quote only. No card issuer partner is configured: no card form exists here and the agent cannot pay. Complete the payment yourself in the merchant's own private checkout form, then confirm completion with checkout_status.")
        return base.toString()
    }
}

class CheckoutStatusTool(private val policy: PolicyStore, private val store: CheckoutSessionStore = CheckoutSessionStore.shared,
                         private val onReceipt: suspend (JSONObject) -> Unit = {}) : Tool {
    override val spec = ToolSpec("checkout_status",
        "Read an assisted checkout's stage (FILL, REVIEW, AWAIT_APPROVAL, MANUAL_PURCHASE, DONE, BLOCKED), quote merchant/total/currency/items and kill-switch state; never submits payment or accepts card data. action confirm_manual_purchase asks the user to confirm they completed the payment themselves after explicit approval.",
        schema(listOf("id"), "id" to str("Checkout id returned by checkout_start"),
            "action" to enumOf("Action to take", "status", "confirm_manual_purchase")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (CheckoutQuotes.hasSecretArg(input)) return "forbidden: checkout_status never accepts secrets, card numbers or security codes."
        val id = input.optString("id").trim()
        if (id.isEmpty()) return "invalid_input: id is required."
        val flow = store.get(id) ?: return JSONObject().put("ok", false).put("error", "not_found").put("id", id).toString()
        val action = input.optString("action", "status").ifBlank { "status" }
        if (action !in setOf("status", "confirm_manual_purchase")) return "invalid_input: action must be status or confirm_manual_purchase."
        val quote = flow.currentQuote
        val base = JSONObject().put("id", id).put("stage", flow.currentStage.name).put("blocked", flow.blocked)
            .put("canAutoSubmitPayment", false).put("cardDataStored", false).put("secretsAccepted", false)
        quoteJson(quote)?.let { base.put("quote", it) }
        if (flow.currentStage == CheckoutFlow.Stage.BLOCKED) base.put("ok", false).put("paused", policy.paused("global"))
        if (action == "confirm_manual_purchase") {
            if (flow.currentStage != CheckoutFlow.Stage.MANUAL_PURCHASE || quote == null) {
                base.put("ok", false).put("note", "confirm_manual_purchase is only available after an approved quote while the flow awaits the user's own payment.")
                return base.toString()
            }
            val answer = ctx.ask("APPROVAL|Confirm you completed the purchase yourself|Merchant ${quote.merchant}; total ${CheckoutQuotes.totalLine(quote)}; items: ${quote.items.joinToString(", ").ifBlank { "-" }}. Confirm only after you paid in the merchant's private form. The agent never submits payments.",
                listOf("Approve", "Decline"))
            if (answer == null) { base.put("ok", false).put("note", "approval_required: no interactive answer in a background run."); return base.toString() }
            if (answer != "Approve") { base.put("ok", false).put("completed", false); return base.toString() }
            val stage = flow.apply(CheckoutFlow.Event.CONFIRM_MANUAL_PURCHASE)
            base.put("stage", stage.name).put("ok", stage == CheckoutFlow.Stage.DONE).put("completed", stage == CheckoutFlow.Stage.DONE)
            if (flow.blocked != null) base.put("blocked", flow.blocked)
            if (stage == CheckoutFlow.Stage.DONE) {
                val receipt = JSONObject().put("merchant", quote.merchant).put("total", CheckoutQuotes.totalLine(quote))
                    .put("totalCents", quote.totalCents).put("currency", quote.currency).put("items", JSONArray(quote.items))
                    .put("source", "user_confirmed_manual_purchase")
                onReceipt(receipt)
                base.put("receipt", receipt)
            }
            return base.toString()
        }
        base.put("ok", flow.currentStage != CheckoutFlow.Stage.BLOCKED)
        return base.toString()
    }
}
