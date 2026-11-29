package com.past9.phoneaos.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.ProviderConfig

/** Only the nonsecret provider fields survive rotation or process recreation; the key never does. */
data class ProviderFormSaveable(val provider: Provider, val baseUrl: String, val model: String, val allowHttp: Boolean)

/**
 * The provider setup as it is being edited. The nonsecret form is backed by saveable state, while [apiKey] is a plain
 * memory state: Back within onboarding keeps it, a recreated process starts it empty.
 */
class ProviderDraft(val form: MutableState<ProviderFormSaveable>) {
    var provider: Provider
        get() = form.value.provider
        set(value) { form.value = form.value.copy(provider = value) }
    var baseUrl: String
        get() = form.value.baseUrl
        set(value) { form.value = form.value.copy(baseUrl = value) }
    var model: String
        get() = form.value.model
        set(value) { form.value = form.value.copy(model = value) }
    var allowHttp: Boolean
        get() = form.value.allowHttp
        set(value) { form.value = form.value.copy(allowHttp = value) }
    /** Memory only, never a Saver value. */
    var apiKey by mutableStateOf("")

    fun config(): ProviderConfig = ProviderConfig(
        provider = provider,
        apiKey = apiKey.trim(),
        // A standard provider's address is its own constant; only Other carries one.
        baseUrl = if (provider == Provider.CUSTOM) baseUrl.trim() else "",
        model = if (provider == Provider.CUSTOM) model.trim() else "",
        allowHttp = allowHttp,
    )
}

private val FormSaver = listSaver<ProviderFormSaveable, Any>(
    save = { listOf(it.provider.name, it.baseUrl, it.model, it.allowHttp) },
    restore = { ProviderFormSaveable(Provider.valueOf(it[0] as String), it[1] as String, it[2] as String, it[3] as Boolean) },
)

@Composable
fun rememberProviderDraft(initialProvider: Provider, initialBaseUrl: String = "", initialModel: String = "", initialAllowHttp: Boolean = false): ProviderDraft {
    val form = rememberSaveable(stateSaver = FormSaver) {
        mutableStateOf(ProviderFormSaveable(initialProvider, initialBaseUrl, initialModel, initialAllowHttp))
    }
    return remember(form) { ProviderDraft(form) }
}
