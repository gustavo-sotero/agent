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
class ServerLink(private val settings: SettingsStore, private val client: HandoffClient = HandoffClient(), private val cacheFile: File? = null) {
    private val store = HandoffStore(settings)

    val configured: Boolean get() = store.signedIn
    val url: String? get() = store.url
    val token: String? get() = store.token
    val email: String? get() = store.email
    val deviceId: String get() = store.device

    fun signIn(url: String, email: String, password: String, create: Boolean = false, inviteToken: String? = null): String {
        val token = client.signIn(url, email, password, create, inviteToken)
        store.save(normalize(url), email.trim(), token)
        return token
    }

    /** Creates a single-use 10-minute invite for a second account on the configured server; token shown once. */
    fun createInvite(): org.json.JSONObject {
        val base = url ?: throw ServerException("server_not_configured", "No personal server is configured.")
        val tok = token ?: throw ServerException("server_not_configured", "No personal server is configured.")
        return ServerClient(client).request(base, tok, "POST", "/auth/invite")
    }

    fun signOut() {
        McpTokenReveal.clear()
        RemoteBrowserBackend.clearShared()
        RemoteTakeoverGrants.clearAll()
        store.signOut()
        cacheFile?.let { runCatching { if (it.exists()) it.delete() } }
    }

    fun signOut(context: Context) {
        PushSync.forget(context)
        McpTokenReveal.clear()
        RemoteBrowserBackend.clearShared()
        RemoteTakeoverGrants.clearAll()
        store.signOut()
        cache(context).clear()
        cacheFile?.let { runCatching { if (it.exists()) it.delete() } }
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
        private const val DEVICES_KEY = "devices"

        /** A small file-backed cache for server-owned summaries; never holds tokens or secrets. */
        fun cache(context: Context): ServerCache = ServerCache(File(context.filesDir, "server-cache.json"))

        /** Stores the last read-only device list summary (id/name/platform/lastSeen/revoked; never tokens). */
        fun cacheDevices(context: Context, devices: List<DeviceInfo>) {
            val arr = org.json.JSONArray()
            devices.forEach { d ->
                arr.put(org.json.JSONObject().put("id", d.id).put("name", d.name).put("platform", d.platform)
                    .put("lastSeen", d.lastSeen).put("revoked", d.revoked))
            }
            cache(context).put(DEVICES_KEY, org.json.JSONObject().put("devices", arr))
        }

        /** Last cached device list within TTL, used only as a read-only fallback when the server is unreachable. */
        fun cachedDevices(context: Context): List<DeviceInfo>? {
            val arr = cache(context).get(DEVICES_KEY)?.optJSONArray("devices") ?: return null
            return (0 until arr.length()).mapNotNull { i ->
                val d = arr.optJSONObject(i) ?: return@mapNotNull null
                DeviceInfo(d.optString("id"), d.optString("name"), d.optString("platform"), d.optLong("lastSeen"), d.optBoolean("revoked"))
            }
        }

        fun clearCachedDevices(context: Context) = cache(context).clear()
    }
}

data class DeviceInfo(val id: String, val name: String, val platform: String, val lastSeen: Long, val revoked: Boolean)

class ServerException(val code: String, message: String, val retryAfterSec: Int? = null) : Exception(message)
