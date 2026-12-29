package com.past9.phoneaos.server

import android.content.Context
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffClient
import com.past9.phoneaos.handoff.HandoffStore
import java.io.File

/**
 * One connection to the user's personal server (or a paired computer), reusing the same sign-in the handoff
 * sync already stores. Nothing here is configured until the user saves a server address and signs in: with no
 * server, every server-backed tool is not registered and every row stays disabled.
 */
class ServerLink(private val settings: SettingsStore, private val client: HandoffClient = HandoffClient()) {
    private val store = HandoffStore(settings)

    val configured: Boolean get() = store.signedIn
    val url: String? get() = store.url
    val token: String? get() = store.token
    val email: String? get() = store.email
    val deviceId: String get() = store.device

    fun signIn(url: String, email: String, password: String, create: Boolean = false): String {
        val token = client.signIn(url, email, password, create)
        store.save(normalize(url), email.trim(), token)
        // Register a token received while signed out (or before sign-in) now that credentials exist.
        PushTokenStore(settings).token?.let { rememberPushToken(it) }
        // A library upload queue paused by a 401 resumes after the fresh sign-in; callers schedule the drain.
        runCatching { com.past9.phoneaos.library.LibraryUploadQueue(settings).resume() }
        return token
    }

    fun signOut() {
        store.signOut()
        PushTokenStore(settings).clear()
    }

    /** Clears this device's server push token (best effort) before local sign-out state, then cancels the fallback. */
    fun signOut(context: Context) = signOut(context, clearServerPushToken = true)

    private fun signOut(context: Context, clearServerPushToken: Boolean) {
        val app = context.applicationContext
        if (clearServerPushToken) {
            val base = url
            val tok = token
            if (base != null && tok != null) {
                runCatching { ServerClient(client).updatePushToken(base, tok, null) }
            }
        }
        store.signOut()
        PushTokenStore(settings).clear()
        PushRegistration.clear(app)
        PushWakeHandler.cancelFallback(app)
        cache(app).clear()
    }

    fun devices(): List<DeviceInfo> {
        val base = url ?: throw ServerException("server_not_configured", "No personal server is configured.")
        val tok = token ?: throw ServerException("server_not_configured", "No personal server is configured.")
        return ServerClient(client).devices(base, tok)
    }

    fun revokeDevice(deviceId: String, context: Context? = null) {
        val base = url ?: throw ServerException("server_not_configured", "No personal server is configured.")
        val tok = token ?: throw ServerException("server_not_configured", "No personal server is configured.")
        ServerClient(client).revokeDevice(base, tok, deviceId)
        if (deviceId == this.deviceId) {
            if (context != null) signOut(context, clearServerPushToken = false)
            else {
                store.signOut()
                PushTokenStore(settings).clear()
            }
        }
    }

    /**
     * Stores an optional FCM token locally and, when a personal server is configured, registers it on the
     * signed-in device with PUT /v1/devices/self/push-token. Never logs the token; offline failures leave it pending.
     */
    fun rememberPushToken(token: String): Boolean {
        val registrar: ((String) -> Boolean)? = if (configured && url != null && this.token != null) {
            { clean ->
                val base = url
                val tok = this.token
                if (base == null || tok == null) false
                else try {
                    ServerClient(client).updatePushToken(base, tok, clean)
                    true
                } catch (_: Exception) { false }
            }
        } else null
        return PushTokenStore(settings).onToken(token, configured, registrar)
    }

    /** Feature flags stored in Settings; advanced capabilities stay off until the user enables them. */
    fun flag(name: String): Boolean = settings.extra("server_flag_$name") == "true"
    fun setFlag(name: String, on: Boolean) = settings.setExtra("server_flag_$name", if (on) "true" else "false")

    private fun normalize(raw: String): String = raw.trim().trimEnd('/')

    companion object {
        /** A small file-backed cache for server-owned summaries; never holds tokens or secrets. */
        fun cache(context: Context): ServerCache = ServerCache(File(context.filesDir, "server-cache.json"))
    }
}

data class DeviceInfo(val id: String, val name: String, val platform: String, val lastSeen: Long, val revoked: Boolean)

class ServerException(val code: String, message: String, val retryAfterSec: Int? = null) : Exception(message)
