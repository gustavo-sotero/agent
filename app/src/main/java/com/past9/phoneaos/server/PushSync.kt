package com.past9.phoneaos.server

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.BuildConfig
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.handoff.Handoffs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.security.MessageDigest

/** Optional push transport (FCM when built with `-Pfcm=true`); only hands out a token, never receives sync content. */
interface PushProvider {
    suspend fun token(): String?
    fun deleteToken() {}
}

/** The only push data the app understands is a data-only hint telling it to run its normal sync pull. */
object PushPayload {
    const val TYPE_SYNC = "sync"

    fun isSyncHint(data: Map<String, String?>): Boolean = data["type"]?.trim() == TYPE_SYNC
}

/**
 * Registers/rotates the optional push token with the server for the signed-in phone. The app stores only a SHA-256
 * hash of the token to skip unchanged re-registration; the token itself stays with the optional push provider.
 * A push message never carries a handoff, command or secret: it can only call [wake].
 */
class PushCoordinator(
    private val settings: SettingsStore,
    private val provider: PushProvider?,
    private val register: suspend (base: String, auth: String, pushToken: String, platform: String) -> Unit =
        { base, auth, pushToken, platform -> ServerClient().registerPushToken(base, auth, pushToken, platform) },
    private val wake: () -> Unit = {},
) {
    /** Returns true when a token was registered this call. Throws on provider/network failure without marking it registered. */
    suspend fun refresh(): Boolean {
        val store = HandoffStore(settings)
        val base = store.url ?: return false
        val auth = store.token ?: return false
        val push = provider?.token()?.trim()?.takeIf { it.isNotBlank() } ?: return false
        val hash = sha256(push)
        if (settings.extra(HASH_KEY) == hash) return false
        register(base, auth, push, "android")
        settings.setExtra(HASH_KEY, hash)
        return true
    }

    /** Accepts only the data-only `{type:"sync"}` hint and triggers a sync wake; everything else is ignored. */
    fun handleMessage(data: Map<String, String?>): Boolean {
        if (!PushPayload.isSyncHint(data)) return false
        if (!HandoffStore(settings).signedIn) return false
        wake()
        return true
    }

    /** Drops the local registration marker and asks the optional provider to discard the token. */
    fun forget() {
        settings.setExtra(HASH_KEY, null)
        runCatching { provider?.deleteToken() }
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object {
        const val HASH_KEY = "push_token_hash"
    }
}

/** Entry points used by the optional FCM service and the handoff foreground loop; safe no-ops when FCM is not built. */
object PushSync {
    private const val IMPLEMENTATION = "com.past9.phoneaos.server.FirebasePushProvider"

    /** True only when the APK was built with `-Pfcm=true` and Firebase config; no Firebase classes are loaded otherwise. */
    fun isConfigured(): Boolean = BuildConfig.FCM_ENABLED

    private fun provider(context: Context): PushProvider? {
        if (!BuildConfig.FCM_ENABLED) return null
        return runCatching {
            val cls = Class.forName(IMPLEMENTATION)
            cls.getMethod("create", Context::class.java).invoke(null, context.applicationContext) as? PushProvider
        }.getOrNull()
    }

    private fun coordinator(context: Context, override: PushProvider? = null): PushCoordinator {
        val app = context.applicationContext
        val settings = App.graph(app).settings
        return PushCoordinator(settings, override ?: provider(app), wake = { Handoffs.wakeSync(app) })
    }

    /** Registers or rotates the token if the phone is signed in; false when absent/disabled/unchanged/failed. */
    suspend fun refresh(context: Context): Boolean {
        if (!BuildConfig.FCM_ENABLED) return false
        return runCatching { coordinator(context).refresh() }.getOrDefault(false)
    }

    /** Fire-and-forget registration for UI/sign-in entry points; failures stay silent and retry next time. */
    fun refreshAsync(context: Context) {
        if (!BuildConfig.FCM_ENABLED) return
        val app = context.applicationContext
        App.graph(app).scope.launch(Dispatchers.IO) { runCatching { coordinator(app).refresh() } }
    }

    /** FCM token rotation callback: register the new token under the same signed-in device. */
    fun onTokenRefresh(context: Context, token: String?) {
        if (!BuildConfig.FCM_ENABLED) return
        val fresh = token?.trim()?.takeIf { it.isNotBlank() } ?: return
        val app = context.applicationContext
        val fixed = object : PushProvider {
            override suspend fun token(): String = fresh
        }
        App.graph(app).scope.launch(Dispatchers.IO) { runCatching { coordinator(app, fixed).refresh() } }
    }

    /** Sign-out: forget the local marker and delete the provider token (best effort, never blocks sign-out). */
    fun forget(context: Context) {
        val app = context.applicationContext
        runCatching {
            val settings = App.graph(app).settings
            PushCoordinator(settings, provider(app)).forget()
        }
    }
}
