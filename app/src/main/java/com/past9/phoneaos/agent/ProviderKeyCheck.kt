package com.past9.phoneaos.agent

import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.ProviderConfig

/** The category a failed key check belongs to, independent of the words shown to the user. */
enum class ProviderCheckError { REJECTED, MODEL_UNAVAILABLE, NO_CREDIT, NETWORK, BLOCKED }

/** A successful check names the model that actually answered, so Continue commits exactly that one. */
sealed interface KeyCheckResult {
    data class Success(val model: String) : KeyCheckResult
    data class Failure(val error: ProviderCheckError, val detail: String?) : KeyCheckResult
}

/**
 * One tiny completion with [config]'s key and model, without reading or writing settings. A 404 for a nondefault model
 * retries the provider's known-good default and returns it as the tested model: a retired model must not block setup,
 * and the fallback is never persisted here.
 */
suspend fun checkProviderKey(
    config: ProviderConfig,
    providerFactory: (Provider, String, String, Boolean) -> LlmProvider?,
    message: (ProviderCheckError, String?) -> String,
): KeyCheckResult {
    val provider = providerFactory(config.provider, config.apiKey, config.baseUrl, config.allowHttp)
        ?: return KeyCheckResult.Failure(ProviderCheckError.NETWORK, message(ProviderCheckError.NETWORK, null))
    val model = config.model.trim().ifBlank { config.provider.defaultModel }
    val base = config.baseUrl.ifBlank { config.provider.baseUrl }
    suspend fun ping(id: String): KeyCheckResult = try {
        provider.complete("Reply with OK.", listOf(com.past9.phoneaos.agent.Msg.user("ping")), emptyList(), id, 16)
        KeyCheckResult.Success(id)
    } catch (e: ProviderException) {
        val error = when (e.status) {
            401, 403 -> ProviderCheckError.REJECTED
            404 -> ProviderCheckError.MODEL_UNAVAILABLE
            429 -> ProviderCheckError.NO_CREDIT
            HttpPolicy.BLOCKED -> ProviderCheckError.BLOCKED
            else -> ProviderCheckError.NETWORK
        }
        KeyCheckResult.Failure(error, message(error, e.message))
    } catch (e: Exception) {
        KeyCheckResult.Failure(ProviderCheckError.NETWORK, message(ProviderCheckError.NETWORK, e.message))
    }
    val first = ping(model)
    if (first is KeyCheckResult.Failure && first.error == ProviderCheckError.MODEL_UNAVAILABLE &&
        model != config.provider.defaultModel && config.provider.defaultModel.isNotBlank()) {
        // The default is the model the provider itself recommends; test it, but only this call may use it.
        val retry = ping(config.provider.defaultModel)
        if (retry is KeyCheckResult.Success) return retry
    }
    return first
}
