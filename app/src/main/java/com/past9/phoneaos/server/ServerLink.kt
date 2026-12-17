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
        return token
    }

    fun signOut() = store.signOut()
    fun signOut(context: Context) {
        store.signOut()
        cache(context).clear()
    }

    fun devices(): List<DeviceInfo> {
        val base = url ?: throw ServerException("server_not_configured", "No personal server is configured.")
        val tok = token ?: throw ServerException("server_not_configured", "No personal server is configured.")
        return ServerClient(client).devices(base, tok)
    }

    fun revokeDevice(deviceId: String) {
        val base = url ?: throw ServerException("server_not_configured", "No personal server is configured.")
        val tok = token ?: throw ServerException("server_not_configured", "No personal server is configured.")
        ServerClient(client).revokeDevice(base, tok, deviceId)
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
