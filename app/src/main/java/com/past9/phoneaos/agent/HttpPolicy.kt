package com.past9.phoneaos.agent

import com.past9.phoneaos.data.ProviderConfigProblem
import com.past9.phoneaos.data.ProviderTransportProblem
import com.past9.phoneaos.data.providerTransportProblem

/**
 * HTTPS by default. Plain http:// is only allowed to this phone itself (loopback) or when the
 * user has explicitly opted in for a self-hosted server on a network they trust.
 *
 * The classification lives in [com.past9.phoneaos.data.providerTransportProblem], so the draft form and the network
 * path agree; this object keeps the existing English messages byte-for-byte for the compatibility path.
 */
object HttpPolicy {
    /** ProviderException status for an address we refuse before sending anything: not a network failure. */
    const val BLOCKED = -1
    const val NO_ADDRESS = "No server address is saved for this provider. Open Settings, tap Change key, pick Other and enter the address, like https://your-server/v1."
    const val NEEDS_OPT_IN = "This server uses plain HTTP, which doesn't encrypt your requests or API key. Use an https:// address, or tick \"Allow unencrypted HTTP for this server\"."
    private const val NOT_HTTPS = "The base URL must start with https:// (or http:// with the opt-in)."

    fun isHttp(url: String) = url.trim().startsWith("http://", ignoreCase = true)

    /** True for http(s)://localhost, 127.x.x.x and [::1]. */
    fun isLoopback(url: String): Boolean = com.past9.phoneaos.data.isLoopbackProviderUrl(url)

    /** Null if the URL may be used; otherwise a message the user can act on. */
    fun blockReason(url: String, allowHttp: Boolean): String? = when (providerTransportProblem(url, allowHttp)) {
        null -> null
        ProviderTransportProblem.NO_ADDRESS -> NO_ADDRESS
        ProviderTransportProblem.NEEDS_OPT_IN -> NEEDS_OPT_IN
        ProviderTransportProblem.NOT_HTTPS -> NOT_HTTPS
    }

    fun check(url: String, allowHttp: Boolean) { blockReason(url, allowHttp)?.let { throw ProviderException(it, BLOCKED) } }

    /** The problem in the form's own enum, for a localized explanation. Null when the address is usable. */
    fun problem(url: String, allowHttp: Boolean): ProviderConfigProblem? = when (providerTransportProblem(url, allowHttp)) {
        null -> null
        ProviderTransportProblem.NO_ADDRESS -> ProviderConfigProblem.BASE_URL_REQUIRED
        ProviderTransportProblem.NEEDS_OPT_IN -> ProviderConfigProblem.HTTP_OPT_IN_REQUIRED
        ProviderTransportProblem.NOT_HTTPS -> ProviderConfigProblem.URL_NOT_HTTPS
    }
}
