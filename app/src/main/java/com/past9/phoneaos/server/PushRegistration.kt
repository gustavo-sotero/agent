package com.past9.phoneaos.server

import android.content.Context
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Registers the current push token with the server only when push delivery is configured and signed in.
 * A token arriving while signed out is still stored locally (never dropped) and registered on sign-in.
 * The last token sent is kept so a token rotation posts once; sign-out clears both token and marker.
 * No direct Firebase types live here; the optional transport is behind [PushProviderHolder.provider].
 */
object PushRegistration {
    const val KEY_SENT = "server_push_token_sent"

    fun lastSent(context: Context): String? = SettingsStore(context.applicationContext).extra(KEY_SENT)?.takeIf { it.isNotBlank() }

    /** Persists a push token locally before any sign-in check; returns the clean token. */
    fun persistToken(context: Context, token: String?): String? {
        PushProviderHolder.recordContext(context)
        val clean = token?.trim()?.takeIf { it.isNotBlank() } ?: return null
        PushTokenStore(SettingsStore(context.applicationContext)).remember(clean)
        return clean
    }

    fun register(context: Context, token: String? = null, link: ServerLink? = null): Boolean {
        PushProviderHolder.recordContext(context)
        val app = context.applicationContext
        val settings = SettingsStore(app)
        val store = PushTokenStore(settings)
        val l = link ?: ServerLink(settings)
        val incoming = token?.trim()?.takeIf { it.isNotBlank() }
        if (!FirebaseConfig.configured) {
            clearSent(settings)
            return false
        }
        val clean = incoming ?: store.token
        // Store the token even when signed out or no server is linked yet; sign-in registers it later.
        if (incoming != null) store.remember(incoming)
        if (clean == null) return false
        if (!l.configured) {
            clearSent(settings)
            return false
        }
        if (settings.extra(KEY_SENT) == clean && store.registered) return true
        val accepted = l.rememberPushToken(clean)
        if (accepted) settings.setExtra(KEY_SENT, clean) else store.markPending()
        return accepted
    }

    /**
     * Fetches the initial/current token on IO and registers it (or retries a pending stored token).
     * Safe to call at startup, on every foreground and after sign-in; failures leave the token pending.
     */
    suspend fun refresh(context: Context, link: ServerLink? = null, fetchToken: (suspend () -> String?)? = null): Boolean =
        withContext(Dispatchers.IO) {
            PushProviderHolder.recordContext(context)
            val app = context.applicationContext
            if (!FirebaseConfig.configured) return@withContext false
            val provider = PushProviderHolder.provider
            runCatching { provider.register(app) }
            val fetcher = fetchToken ?: { provider.token(app) }
            val fetched = try {
                fetcher()?.trim()?.takeIf { it.isNotBlank() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (fetched != null) register(app, fetched, link) else register(app, null, link)
        }

    fun clear(context: Context) {
        PushProviderHolder.recordContext(context)
        val app = context.applicationContext
        runCatching { PushProviderHolder.provider.clear(app) }
        clearSent(SettingsStore(app))
    }

    private fun clearSent(settings: SettingsStore) {
        settings.setExtra(KEY_SENT, null)
    }
}
