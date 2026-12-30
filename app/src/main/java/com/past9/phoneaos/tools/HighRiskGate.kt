package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.vaultgate.BiometricConfirmRequest
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import org.json.JSONObject

/**
 * High-risk actions always need both the user's approval card and a fresh phone-local biometric confirmation.
 * A policy allow never bypasses this. The request text is generic context only (never secrets or card data).
 */
internal suspend fun highRiskConfirmed(
    gate: BiometricGate,
    card: String,
    options: List<String>,
    title: String,
    details: List<String>,
    ctx: ToolContext,
): String? {
    val answer = ctx.ask(card, options)
    if (answer != "Approve") return if (answer == null) "approval_required: no interactive answer in a background run." else "policy_denied: the user declined."
    return when (val outcome = gate.confirm(BiometricConfirmRequest(title = title, details = details))) {
        BiometricOutcome.APPROVED -> null
        else -> "biometric_denied: platform confirmation $outcome; the action was not performed."
    }
}

/**
 * Sends a server request that policy may gate. A first 202 approvalRequired is approved only after the local
 * confirmation has already passed, then the request is retried with the single-use grant and its action hash.
 */
internal suspend fun routeCallWithApproval(route: ServerRoute, method: String, path: String, body: JSONObject? = null, key: String? = null): String {
    var result = route.call(method, path, body, key)
    val first = runCatching { JSONObject(result) }.getOrNull() ?: return result
    val approvalId = first.optString("approvalId").trim()
    if (!first.optBoolean("approvalRequired", false) || approvalId.isEmpty()) return result
    if (!route.approveApproval(approvalId)) {
        return JSONObject().put("error", JSONObject().put("code", "approval_failed").put("message", "Could not approve the request on the server.")).toString()
    }
    val retry = JSONObject(body?.toString() ?: "{}").put("grantId", approvalId)
    first.optString("actionHash").trim().takeIf { it.isNotEmpty() }?.let { retry.put("approvedActionHash", it) }
    result = route.call(method, path, retry, key)
    return result
}
