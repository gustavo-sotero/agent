package com.past9.phoneaos.data

/**
 * A provider setup as the user is editing it, before anything is committed. [apiKey] is memory-only: it is never a
 * saveable value and is cleared when the process is recreated. Validation here does no I/O, so a bad draft can be
 * rejected before a network call or a single preference write.
 */
data class ProviderConfig(
    val provider: Provider,
    val apiKey: String = "",
    val baseUrl: String = "",
    val model: String = "",
    val allowHttp: Boolean = false,
)

/** What is wrong with a custom server's address, before any request is sent. */
enum class ProviderTransportProblem { NO_ADDRESS, NEEDS_OPT_IN, NOT_HTTPS }

/** The first reason a provider draft cannot be committed. */
enum class ProviderConfigProblem { KEY_TOO_SHORT, BASE_URL_REQUIRED, MODEL_REQUIRED, URL_NOT_HTTPS, HTTP_OPT_IN_REQUIRED }

/** True for http(s)://localhost, 127.x.x.x and [::1]; plain HTTP there never leaves the device. */
fun isLoopbackProviderUrl(url: String): Boolean {
    val host = runCatching { java.net.URI(url.trim()).host }.getOrNull()?.lowercase()?.removeSurrounding("[", "]") ?: return false
    return host == "localhost" || host == "::1" || host.matches(Regex("""127(\.\d{1,3}){3}"""))
}

/** Classifies a server address: null when it may be used, otherwise the exact transport problem. */
fun providerTransportProblem(baseUrl: String, allowHttp: Boolean): ProviderTransportProblem? {
    val u = baseUrl.trim()
    return when {
        u.isEmpty() -> ProviderTransportProblem.NO_ADDRESS
        u.startsWith("https://", ignoreCase = true) -> null
        u.startsWith("http://", ignoreCase = true) -> if (allowHttp || isLoopbackProviderUrl(u)) null else ProviderTransportProblem.NEEDS_OPT_IN
        else -> ProviderTransportProblem.NOT_HTTPS
    }
}

/**
 * A key needs 11 characters (the app's existing boundary); "Other" also needs a usable address and a model. A failed
 * check must never overwrite the configuration that was already working.
 */
fun ProviderConfig.validate(): ProviderConfigProblem? {
    if (apiKey.trim().length <= 10) return ProviderConfigProblem.KEY_TOO_SHORT
    if (provider != Provider.CUSTOM) return null
    if (baseUrl.trim().isEmpty()) return ProviderConfigProblem.BASE_URL_REQUIRED
    when (providerTransportProblem(baseUrl, allowHttp)) {
        ProviderTransportProblem.NO_ADDRESS -> return ProviderConfigProblem.BASE_URL_REQUIRED
        ProviderTransportProblem.NEEDS_OPT_IN -> return ProviderConfigProblem.HTTP_OPT_IN_REQUIRED
        ProviderTransportProblem.NOT_HTTPS -> return ProviderConfigProblem.URL_NOT_HTTPS
        null -> Unit
    }
    if (model.trim().isEmpty()) return ProviderConfigProblem.MODEL_REQUIRED
    return null
}
