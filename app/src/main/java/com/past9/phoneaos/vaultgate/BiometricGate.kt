package com.past9.phoneaos.vaultgate

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Outcome of a phone-local platform-biometric confirmation. */
enum class BiometricOutcome { APPROVED, DENIED, UNAVAILABLE }

/**
 * Gate for high-risk actions started by the phone itself (vault fill/TOTP/payment, checkout approval and manual
 * purchase confirmation). Production uses the platform BiometricPrompt + Keystore signature through
 * VaultGateActivity; tests inject a fake. Fail closed: no gate means no confirmation.
 */
interface BiometricGate {
    suspend fun confirm(request: VaultGateLogic.Request): BiometricOutcome

    companion object {
        val Unavailable: BiometricGate = object : BiometricGate {
            override suspend fun confirm(request: VaultGateLogic.Request): BiometricOutcome = BiometricOutcome.UNAVAILABLE
        }
    }
}

/** Builds a well-formed gate request for a local action; the sheet shows exactly these fields. */
fun biometricRequest(
    kind: String = "use",
    itemId: String,
    itemName: String,
    action: String,
    host: String = "",
    merchant: String = "",
    amount: String = "",
    currency: String = "",
    purpose: String = "",
    fields: List<String> = emptyList(),
    requester: String = "main",
    now: Long = System.currentTimeMillis(),
    ttlMs: Long = 90_000L,
): VaultGateLogic.Request {
    val expires = now + ttlMs.coerceIn(1_000L, VaultGateLogic.MAX_TTL_MS)
    return VaultGateLogic.Request(
        kind = kind,
        itemId = itemId.ifBlank { "local" },
        itemName = itemName.ifBlank { "Vault item" },
        fields = fields,
        action = action,
        host = host,
        merchant = merchant,
        amount = amount,
        currency = currency,
        purpose = purpose,
        requester = requester,
        nonce = java.util.UUID.randomUUID().toString().replace("-", ""),
        issuedAt = now,
        expiresAt = expires,
    )
}

/** The exact payload shown and signed by VaultGateActivity after a strong biometric. */
fun VaultGateLogic.biometricPayload(r: VaultGateLogic.Request): String {
    val o = JSONObject().put("v", 1).put("kind", r.kind).put("itemId", r.itemId).put("itemName", r.itemName)
        .put("fields", org.json.JSONArray(r.fields)).put("action", r.action).put("host", r.host)
        .put("merchant", r.merchant).put("amount", r.amount).put("currency", r.currency)
        .put("purpose", r.purpose).put("requester", r.requester).put("nonce", r.nonce)
        .put("issuedAt", r.issuedAt).put("expiresAt", r.expiresAt)
    return PREFIX + o.toString()
}

/**
 * Production gate: opens the slide-up sheet (VaultGateActivity) over the app and runs platform BiometricPrompt with
 * the Keystore CryptoObject. The signing key is created if missing; every signature requires a fresh strong
 * biometric. Only an approved signed decision counts; cancel/back/expiry/failure counts as denied/unavailable.
 */
class PlatformBiometricGate(private val context: Context, private val now: () -> Long = System::currentTimeMillis) : BiometricGate {
    override suspend fun confirm(request: VaultGateLogic.Request): BiometricOutcome {
        val payload = VaultGateLogic.biometricPayload(request)
        val parsed = VaultGateLogic.parse(payload, now()).getOrElse { return BiometricOutcome.DENIED }
        return withContext(Dispatchers.Main) {
            runCatching {
                if (!VaultGateKey.exists()) VaultGateKey.create()
                val p = VaultGateRequests.open(false, payload, parsed)
                VaultGateRequests.show(context, p)
                val wait = (parsed.expiresAt + VaultGateLogic.SKEW_MS - now()).coerceIn(1_000L, VaultGateLogic.MAX_TTL_MS + VaultGateLogic.SKEW_MS)
                val answer = try {
                    withTimeoutOrNull(wait) { p.answer.await() }
                } finally {
                    VaultGateRequests.close(context, p)
                }
                val decision = answer?.let { runCatching { JSONObject(it).optString("decision") }.getOrNull() }
                if (decision == "approved") BiometricOutcome.APPROVED else BiometricOutcome.DENIED
            }.getOrElse { BiometricOutcome.UNAVAILABLE }
        }
    }
}
