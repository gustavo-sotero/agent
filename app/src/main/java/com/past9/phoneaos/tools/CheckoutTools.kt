package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.checkout.CheckoutFlow
import com.past9.phoneaos.checkout.CheckoutPageBridge
import com.past9.phoneaos.checkout.CheckoutQuotes
import com.past9.phoneaos.checkout.CheckoutSessionStore
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.biometricRequest
import org.json.JSONArray
import org.json.JSONObject

/** Accessor constants for checkout tool names. */
object CheckoutTools {
    const val START = "checkout_start"
    const val STATUS = "checkout_status"
    val names: List<String> = listOf(START, STATUS)
    fun all(policy: PolicyStore, store: CheckoutSessionStore = CheckoutSessionStore.shared,
            gate: BiometricGate = BiometricGate.Unavailable,
            pageBridge: CheckoutPageBridge = NoCheckoutPageBridge,
            onCard: suspend (JSONObject) -> Unit = {},
            contact: () -> com.past9.phoneaos.checkout.CheckoutContact = { com.past9.phoneaos.checkout.CheckoutContact() },
            onReceipt: suspend (JSONObject) -> Unit = {}): List<Tool> =
        listOf(CheckoutStartTool(policy, store, gate, pageBridge, onCard, contact), CheckoutStatusTool(policy, store, onReceipt, gate))
}

private fun blockedJson(message: String): String = JSONObject().put("ok", false).put("stage", CheckoutFlow.Stage.BLOCKED.name)
    .put("blocked", message).put("canAutoSubmitPayment", false).toString()

private fun quoteJson(quote: CheckoutFlow.Quote?): JSONObject? = quote?.let { q ->
    JSONObject().put("merchant", q.merchant).put("totalCents", q.totalCents).put("currency", q.currency)
        .put("total", CheckoutQuotes.totalLine(q)).put("items", JSONArray(q.items))
}

private fun approvalCard(quote: CheckoutFlow.Quote): String {
    val items = if (quote.items.isEmpty()) "-" else quote.items.joinToString(", ")
    return "Purchase at ${quote.merchant}. Total ${CheckoutQuotes.totalLine(quote)}; items: $items. " +
        "The agent never submits a payment or stores card data. Approving lets you complete the payment yourself in the merchant's private form."
}

private fun quoteAmount(quote: CheckoutFlow.Quote): String = "%d.%02d".format(quote.totalCents / 100, quote.totalCents % 100)

object NoCheckoutPageBridge : CheckoutPageBridge {
    override suspend fun capture(): CheckoutFlow.Quote? = null
}

class CheckoutStartTool(private val policy: PolicyStore, private val store: CheckoutSessionStore = CheckoutSessionStore.shared,
                        private val gate: BiometricGate = BiometricGate.Unavailable,
                        private val pageBridge: CheckoutPageBridge = NoCheckoutPageBridge,
                        private val onCard: suspend (JSONObject) -> Unit = {},
                        private val contact: () -> com.past9.phoneaos.checkout.CheckoutContact = { com.past9.phoneaos.checkout.CheckoutContact() }) : Tool {
    override val spec = ToolSpec("checkout_start",
        "Start assisted checkout: prepares non-secret name/email/phone/address fields and optional checkout navigation through the browser backend (never submits or clicks pay, refuses secret/card fields), captures the quote (merchant, total, currency, items) directly from the live checkout page outside the model and shows it on a strong platform-biometric approval sheet. Accepts no quote, secret or card arguments; never auto-submits a payment, never accepts card PAN/CVV and stores no card data. Without a card issuer partner the purchase is paid by the user in the merchant's private form. The kill switch blocks checkout immediately.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (CheckoutQuotes.hasSecretArg(input)) return "forbidden: checkout_start never accepts secrets, card numbers or security codes; use the vault for secrets and never a card form."
        if (input.length() > 0) return "invalid_input: checkout_start accepts no arguments; the quote is captured from the live checkout page outside the model."
        val flow = CheckoutFlow(paused = { policy.paused("global") })
        if (flow.currentStage == CheckoutFlow.Stage.BLOCKED) return blockedJson("paused")
        val prep = pageBridge.prepare(contact().sanitized())
        if (prep.error != null) return JSONObject().put("ok", false).put("stage", flow.currentStage.name)
            .put("error", prep.error).put("canAutoSubmitPayment", false)
            .put("note", "${prep.error}: checkout preparation did not finish; nothing was approved or stored.").toString()
        if (flow.apply(CheckoutFlow.Event.FILL_NON_SECRET_DONE) == CheckoutFlow.Stage.BLOCKED) return blockedJson("paused")
        val quote = pageBridge.capture() ?: return JSONObject().put("ok", false).put("stage", flow.currentStage.name)
            .put("error", "no_page_quote").put("canAutoSubmitPayment", false)
            .put("note", "no_page_quote: checkout_start could not capture merchant, total, currency and items from the current checkout page; nothing was approved or stored.").toString()
        flow.apply(CheckoutFlow.Event.QUOTE_CAPTURED, quote = quote)
        val id = store.newSession(flow)
        val base = JSONObject().put("id", id).put("where", "manual").put("manualPrivateForm", true)
            .put("canAutoSubmitPayment", false).put("cardDataStored", false).put("secretsAccepted", false)
            .put("nonSecretPrepared", JSONObject().put("filled", JSONArray(prep.filled)).put("uncertain", JSONArray(prep.uncertain))
                .put("refused", JSONArray(prep.refused)).put("navigated", prep.navigated))
        base.put("quote", quoteJson(quote))
        base.put("stage", flow.currentStage.name)
        onCard(base)
        val outcome = gate.confirm(biometricRequest(
            kind = "payment", itemId = "checkout:$id", itemName = quote.merchant,
            action = approvalCard(quote), merchant = quote.merchant,
            amount = quoteAmount(quote), currency = quote.currency,
            purpose = "Approve this exact quote; no automatic payment or card storage. You pay manually in the merchant's private form.",
            fields = quote.items, requester = ctx.agentLabel,
        ))
        if (outcome == BiometricOutcome.UNAVAILABLE) {
            base.put("ok", false).put("stage", flow.currentStage.name).put("blocked", "awaiting_user")
                .put("note", "approval_required: strong biometric confirmation is unavailable on this phone or in a background run; nothing was approved or submitted.")
            onCard(base)
            return base.toString()
        }
        if (outcome != BiometricOutcome.APPROVED) {
            flow.apply(CheckoutFlow.Event.DENY)
            base.put("ok", false).put("stage", flow.currentStage.name).put("blocked", flow.blocked ?: "denied")
            onCard(base)
            return base.toString()
        }
        val stage = flow.apply(CheckoutFlow.Event.APPROVE, biometric = true)
        if (stage == CheckoutFlow.Stage.BLOCKED) {
            base.put("ok", false).put("stage", stage.name).put("blocked", flow.blocked ?: "blocked")
            onCard(base)
            return base.toString()
        }
        base.put("stage", stage.name).remove("blocked")
        onCard(base)
        base.put("ok", true).put("stage", stage.name).put("approved", true)
            .put("instruction", "Approved for the exact quote only. No card issuer partner is configured: no card form exists here and the agent cannot pay. Complete the payment yourself in the merchant's own private checkout form, then confirm completion with checkout_status.")
        return base.toString()
    }
}

class CheckoutStatusTool(private val policy: PolicyStore, private val store: CheckoutSessionStore = CheckoutSessionStore.shared,
                         private val onReceipt: suspend (JSONObject) -> Unit = {},
                         private val gate: BiometricGate = BiometricGate.Unavailable) : Tool {
    override val spec = ToolSpec("checkout_status",
        "Read an assisted checkout's stage (FILL, REVIEW, AWAIT_APPROVAL, MANUAL_PURCHASE, DONE, BLOCKED), quote merchant/total/currency/items and kill-switch state; never submits payment or accepts card data. action confirm_manual_purchase requires a fresh strong platform-biometric confirmation that the user completed the payment themselves after explicit approval.",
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
            val outcome = gate.confirm(biometricRequest(
                kind = "payment", itemId = id, itemName = quote.merchant,
                action = "Confirm you paid ${quote.merchant} ${CheckoutQuotes.totalLine(quote)} yourself in the merchant's private form. The agent never submits payments.",
                merchant = quote.merchant, amount = quoteAmount(quote), currency = quote.currency,
                purpose = "Manual purchase confirmation after explicit approval; creates the order receipt only.",
                fields = quote.items, requester = ctx.agentLabel,
            ))
            if (outcome == BiometricOutcome.UNAVAILABLE) {
                base.put("ok", false).put("note", "approval_required: strong biometric confirmation is unavailable on this phone or in a background run.")
                return base.toString()
            }
            if (outcome != BiometricOutcome.APPROVED) { base.put("ok", false).put("completed", false); return base.toString() }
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
