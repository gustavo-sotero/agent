package com.past9.phoneaos.server

import android.content.Context
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Data-only sync hint entry point. The server payload carries only {type:"sync"};
 * any other data or notification content is ignored and never displayed.
 */
object PushWake {
    const val SYNC_TYPE = "sync"

    fun isSyncHint(data: Map<String, String>?): Boolean = data?.get("type") == SYNC_TYPE

    fun onDataMessage(context: Context, data: Map<String, String>?): Boolean {
        PushProviderHolder.recordContext(context)
        val settings = SettingsStore(context)
        val handled = PushWakeHandler.handleData(
            data,
            WorkManagerWakeScheduler(context),
            HandoffStore(settings),
        )
        if (handled) runCatching { PushProviderHolder.provider.onSyncWake(context.applicationContext) }
        return handled
    }

    fun onToken(context: Context, token: String) {
        PushProviderHolder.recordContext(context)
        val app = context.applicationContext
        val clean = token.trim()
        if (clean.isEmpty()) return
        if (!FirebaseConfig.configured) {
            // Keep a token received while the optional transport is disabled; it registers on a later sign-in/build.
            PushRegistration.persistToken(app, clean)
            PushRegistration.register(app, clean)
            return
        }
        // Persist before any sign-in/network check; the server registration (if signed in) runs off the main thread.
        PushRegistration.persistToken(app, clean)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { PushRegistration.register(app, clean) }
        }
    }
}

/** Legacy local token/registration metadata, kept for callers and diagnostics. */
class PushTokenStore(private val settings: SettingsStore) {
    val token: String? get() = settings.extra(KEY_TOKEN)?.takeIf { it.isNotBlank() }
    val pending: Boolean get() = settings.extra(KEY_PENDING) == "true"
    val registered: Boolean get() = settings.extra(KEY_REGISTERED) == "true"

    /** Stores the token without registering; a changed token drops stale registered/pending markers. */
    fun remember(token: String): String? {
        val clean = token.trim()
        if (clean.isEmpty()) return null
        val previous = settings.extra(KEY_TOKEN)
        settings.setExtra(KEY_TOKEN, clean)
        if (previous != clean) clearRegistration()
        return clean
    }

    fun onToken(token: String, configured: Boolean, registrar: ((String) -> Boolean)? = null): Boolean {
        val clean = token.trim()
        if (clean.isEmpty()) return false
        remember(clean)
        if (!configured) {
            clearRegistration()
            return false
        }
        if (registrar == null) {
            markPending()
            return false
        }
        val accepted = runCatching { registrar(clean) }.getOrDefault(false)
        if (accepted) markRegistered() else markPending()
        return accepted
    }

    fun markPending() {
        settings.setExtra(KEY_PENDING, "true")
        settings.setExtra(KEY_REGISTERED, null)
    }

    fun markRegistered() {
        settings.setExtra(KEY_PENDING, null)
        settings.setExtra(KEY_REGISTERED, "true")
    }

    fun clearRegistration() {
        settings.setExtra(KEY_PENDING, null)
        settings.setExtra(KEY_REGISTERED, null)
    }

    fun clear() {
        clearRegistration()
        settings.setExtra(KEY_TOKEN, null)
        settings.setExtra(PushRegistration.KEY_SENT, null)
    }

    companion object {
        const val KEY_TOKEN = "server_push_token"
        const val KEY_PENDING = "server_push_pending"
        const val KEY_REGISTERED = "server_push_registered"
    }
}
