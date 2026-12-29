package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.agent.AskField
import com.past9.phoneaos.agent.AskFieldType
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.browser.BrowserService
import com.past9.phoneaos.vault.LocalVault
import com.past9.phoneaos.vaultgate.BiometricConfirmRequest
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phone-local vault bridge into the agent's own browser. The bridge receives a decrypted secret only after the
 * exact-origin and user-consent checks in LocalVaultFillTool; it returns only whether the field accepted it.
 */
interface LocalVaultFillBridge {
    /** Top-level URL of the current browser page, or null when no page is open. */
    suspend fun currentUrl(): String?
    /** Fill one field with the secret and return whether the page accepted it. */
    suspend fun fillSecret(ref: String?, selector: String?, secret: String): Boolean
    /** True when the active browser page is part of an agent-scripted flow; forces fresh approval even after consent. */
    suspend fun scriptedFlow(url: String): Boolean = false
}

/** Production bridge: the agent's background BrowserEngine, with the vault-only fill path. */
class BrowserLocalVaultBridge(private val context: Context, private val owner: String = "main") : LocalVaultFillBridge {
    override suspend fun currentUrl(): String? = runCatching { BrowserService.await(context, owner).page.value.url }.getOrNull()?.takeIf { it.isNotBlank() }
    override suspend fun fillSecret(ref: String?, selector: String?, secret: String): Boolean =
        runCatching { BrowserService.await(context, owner).fillVaultSecret(ref, selector, secret) }.getOrDefault(false)
    override suspend fun scriptedFlow(url: String): Boolean = runCatching {
        val e = BrowserService.existing(owner) ?: return@runCatching false
        e.scriptedFlowActive || e.handoffTab || !e.page.value.url.equals(url, ignoreCase = false)
    }.getOrDefault(false)
}

/** Refuses any model-supplied secret-like argument: only a vault reference ever travels through tool arguments. */
private fun hasSecretArg(input: JSONObject): Boolean = input.keys().asSequence().any { key ->
    val k = key.lowercase()
    k in setOf("secret", "password", "pass", "value", "code", "totp", "cvv", "cvc", "pan", "passphrase") ||
        "secret" in k || "password" in k || "passphrase" in k || "cvv" in k || "pan" == k
}

private fun metaJson(m: LocalVault.Meta): JSONObject = JSONObject()
    .put("id", m.id).put("label", m.label).put("origin", m.origin).put("kind", m.kind).put("createdAt", m.createdAt)

private fun filled(v: Boolean): String = JSONObject().put("filled", v).toString()

private val LOGIN_FILL_KINDS = setOf("login", "generic", "password", "secret")

class LocalVaultListTool(private val vault: LocalVault) : Tool {
    override val spec = ToolSpec("vault_local_list",
        "List metadata of phone-local vault items (id, label, exact registered origin, kind, createdAt). Secrets, passwords, one-time codes and card data are never returned. Works without a server.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val arr = JSONArray()
        vault.list().forEach { arr.put(metaJson(it)) }
        return JSONObject().put("items", arr).toString()
    }
}

class LocalVaultAddTool(private val vault: LocalVault) : Tool {
    override val spec = ToolSpec("vault_local_add",
        "Save a generic/login secret in the phone-local vault. The model supplies only label, origin and kind; the secret is typed by the user on a masked secure sheet and is never accepted as a tool argument, returned, logged or put in chat. Card/PAN/CVV data is refused. Works without a server.",
        schema(listOf("label", "origin"), "label" to str("Short label, e.g. Mail"), "origin" to str("Exact site origin, e.g. https://mail.example.com"),
            "kind" to enumOf("Secret kind: login, generic, password, secret or totp", "login", "generic", "password", "secret", "totp")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (hasSecretArg(input)) return "forbidden: the model never supplies secret values; the user enters them on the secure sheet."
        val label = input.optString("label").trim()
        if (label.isEmpty()) return "invalid_input: label is required"
        val origin = input.optString("origin").trim()
        val canonical = LocalVault.originOf(origin) ?: return "invalid_input: origin must be an http(s) URL"
        val kind = input.optString("kind").trim().lowercase().ifBlank { "generic" }
        if (listOf("card", "pan", "cvv", "cvc", "payment", "credit", "debit").any { it in kind }) return "not saved: forbidden: card data is never stored"
        if (kind !in setOf("login", "generic", "password", "secret", "totp")) return "invalid_input: kind must be login, generic, password, secret or totp"
        val fields = listOf(AskField("secret", "Secret for $label", AskFieldType.SECRET, required = true))
        val answer = ctx.askFields("Enter the secret for $label ($canonical). It is stored encrypted on this phone and never shown in chat.", fields)
            ?: return "not saved"
        val secret = answer["secret"].orEmpty()
        if (secret.isBlank()) return "not saved"
        return vault.put(label, canonical, kind, secret).fold(
            { m ->
                ctx.activity("Saved a vault item for ${m.origin}", JSONObject().put("tool", "vault").put("vault_ref", m.id).put("origin", m.origin).put("kind", m.kind))
                metaJson(m).toString()
            },
            { "not saved: ${it.message ?: "invalid input"}" },
        )
    }
}

class LocalVaultFillTool(private val vault: LocalVault, private val bridge: LocalVaultFillBridge,
                         private val gate: BiometricGate = BiometricGate.Unavailable) : Tool {
    override val spec = ToolSpec("vault_local_fill",
        "Fill one login secret from the phone-local vault into the current browser field. Pass vault_ref, optional origin, and field_ref or selector; never a secret value. The item's exact registered origin (scheme, host and port) must equal the top-level page origin; every fill requires a strong platform biometric prompt, and first use also records per-origin consent after that prompt. Merchant/checkout or agent-scripted fills always show a fresh biometric prompt with that reason. Scripted means the explicit scripted/agent_scripted flag, a helper/routine caller, or a browser page the bridge reports as part of an automated flow or a human handoff tab. Returns only {\"filled\":true|false}. Works without a server.",
        schema(listOf("vault_ref"), "vault_ref" to str("Vault item id from vault_local_list"),
            "origin" to str("Exact page origin (checked against the item and the current browser page)"),
            "field_ref" to str("Element ref from the page outline"), "selector" to str("CSS selector of the field"),
            "merchant" to com.past9.phoneaos.agent.bool("True when the page is a merchant/checkout flow; always requires fresh confirmation"),
            "scripted" to com.past9.phoneaos.agent.bool("True when the fill is part of an agent-scripted flow; always requires fresh confirmation")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (hasSecretArg(input)) return "forbidden: vault_local_fill never accepts secret values."
        val ref = input.optString("vault_ref").trim().ifBlank { input.optString("item_id").trim() }
        if (ref.isEmpty()) return filled(false)
        val meta = vault.list().firstOrNull { it.id == ref } ?: return filled(false)
        if (meta.kind !in LOGIN_FILL_KINDS) {
            return "invalid_input: item kind '${meta.kind}' cannot be filled as a login secret."
        }
        val fieldRef = input.optString("field_ref").trim().ifBlank { input.optString("ref").trim() }.ifBlank { null }
        val selector = input.optString("selector").trim().ifBlank { null }
        if (fieldRef == null && selector == null) return filled(false)

        val bridgeUrl = try { bridge.currentUrl()?.trim()?.takeIf { it.isNotEmpty() } }
        catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        val originInput = input.optString("origin").trim()
        // Fail closed: never trust a model-supplied origin when the live page URL is unknown.
        val pageUrl = bridgeUrl ?: return filled(false)
        val pageOrigin = LocalVault.originOf(pageUrl) ?: return filled(false)
        if (originInput.isNotEmpty()) {
            val askedOrigin = LocalVault.originOf(originInput) ?: return filled(false)
            if (askedOrigin != pageOrigin) return filled(false)
        }
        if (pageOrigin != meta.origin) return filled(false)

        val merchant = input.optBoolean("merchant", false) || input.optBoolean("checkout", false) || looksMerchant(pageUrl)
        val flowScripted = try { bridge.scriptedFlow(pageUrl) } catch (e: CancellationException) { throw e } catch (e: Exception) { true }
        val scripted = input.optBoolean("scripted", false) || input.optBoolean("agent_scripted", false) || ctx.agentLabel != "main" || flowScripted
        val consent = vault.hasConsent(pageOrigin)
        val why = when {
            merchant -> "Merchant/checkout page."
            !consent -> "First use at this origin; consent is remembered only after this biometric confirmation."
            scripted -> "Agent-scripted fill."
            else -> "Fill one field; nothing is submitted."
        }
        val outcome = gate.confirm(BiometricConfirmRequest(
            title = "Confirm fill at $pageOrigin",
            details = listOf("Vault item: ${meta.label.ifBlank { meta.id }}", "Action: $why", "Origin: $pageOrigin", "Field: ${selector ?: fieldRef}", "Requested by: ${ctx.agentLabel}"),
        ))
        if (outcome != BiometricOutcome.APPROVED) return JSONObject().put("ok", false).put("error", "biometric_denied").toString()
        if (!consent) vault.grantConsent(pageOrigin)
        val secret = vault.secretForFill(meta.id, pageOrigin, confirmed = !consent) ?: return filled(false)
        val ok = try {
            bridge.fillSecret(fieldRef, selector, secret)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        if (ok) {
            ctx.activity("Filled a saved secret on $pageOrigin", JSONObject().put("tool", "vault").put("vault_ref", meta.id).put("origin", pageOrigin))
        }
        return filled(ok)
    }

    private fun looksMerchant(url: String): Boolean {
        val path = runCatching { java.net.URI(url.trim()).let { (it.rawPath.orEmpty() + "?" + it.rawQuery.orEmpty()) } }.getOrDefault(url)
        return Regex("(?i)(^|[/.?#&=_-])(checkout|cart|payment|pay|purchase|buy|order)([/.?#&=_-]|$)").containsMatchIn(path)
    }
}

class LocalVaultRevokeTool(private val vault: LocalVault) : Tool {
    override val spec = ToolSpec("vault_local_revoke",
        "Delete one phone-local vault item and its encrypted secret. Other items and sites are untouched. Works without a server.",
        schema(listOf("vault_ref"), "vault_ref" to str("Vault item id from vault_local_list")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val ref = input.optString("vault_ref").trim().ifBlank { input.optString("item_id").trim() }.ifBlank { input.optString("id").trim() }
        if (ref.isEmpty()) return "invalid_input: vault_ref is required"
        val removed = vault.revoke(ref)
        if (removed) ctx.activity("Removed a vault item", JSONObject().put("tool", "vault").put("vault_ref", ref))
        return JSONObject().put("revoked", removed).toString()
    }
}

object LocalVaultTools {
    /** P2.3 local vault tool set, registered by AgentRuntime only while SettingsStore.localVaultEnabled() is on. */
    fun all(vault: LocalVault, bridge: LocalVaultFillBridge, gate: BiometricGate = BiometricGate.Unavailable): List<Tool> = listOf(
        LocalVaultListTool(vault),
        LocalVaultAddTool(vault),
        LocalVaultFillTool(vault, bridge, gate),
        LocalVaultRevokeTool(vault),
    )
}
