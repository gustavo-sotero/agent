package com.past9.phoneaos.server

import android.content.Context
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffClient
import com.past9.phoneaos.handoff.HandoffStore
import org.json.JSONObject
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
    /** True after a 401/revocation cleared the local session and the user must sign in again. */
    val repairRequired: Boolean get() = settings.extra("server_repair_needed") == "true"

    /** Shared file-backed cache for read-only server summaries; the same file [ServerLink.cache] reads. */
    val cache: ServerCache by lazy { ServerCache(File(settings.filesDir, CACHE_FILE)) }

    fun signIn(
        url: String,
        email: String,
        password: String,
        create: Boolean = false,
        inviteToken: String? = null,
        deviceName: String? = null,
    ): String {
        val signed = client.signInDevice(url, email.trim(), password, create, inviteToken, deviceName)
        val token = signed.token
        store.save(normalize(url), email.trim(), token, signed.deviceId)
        settings.setExtra("server_repair_needed", null)
        // A different account must never see the previous account's summaries.
        cache.clear()
        // Register a token received while signed out (or before sign-in) now that credentials exist.
        PushTokenStore(settings).token?.let { rememberPushToken(it) }
        // A library upload queue paused by a 401 resumes after the fresh sign-in; callers schedule the drain.
        runCatching { com.past9.phoneaos.library.LibraryUploadQueue(settings).resume() }
        return token
    }

    /** Creates an invite for another account on this server; requires an authenticated link. */
    fun createInvite(): Result<String> = runCatching {
        val base = url ?: throw ServerException("server_not_configured", "No personal server is configured.")
        val tok = token ?: throw ServerException("server_not_configured", "No personal server is configured.")
        val response = ServerClient(client).createInvite(base, tok)
        val code = response.optString("token").trim().ifBlank {
            response.optJSONObject("invite")?.optString("token").orEmpty().trim()
        }
        code.takeIf { it.isNotBlank() }
            ?: throw ServerException("invalid_response", "The server did not return an invite code.")
    }

    /**
     * Registers a new account on [baseUrl] using [invite] when registration is closed after the first account.
     * Returns the device token and stores the link like [signIn].
     */
    fun register(
        baseUrl: String,
        email: String,
        password: String,
        invite: String? = null,
        deviceName: String? = null,
    ): String = signIn(baseUrl, email, password, create = true, inviteToken = invite, deviceName = deviceName)

    /** Shareable invite code (the server stores only its hash; there is no GET invite route). */
    fun inviteCode(inviteToken: String): String? = inviteToken.trim().takeIf { it.isNotBlank() }

    /** No-arg sign-out clears credentials, local push state, cached summaries and cancels the fallback wake. */
    fun signOut() {
        store.signOut()
        settings.setExtra("server_repair_needed", null)
        PushTokenStore(settings).clear()
        cache.clear()
        clearLocalGrants()
        PushWakeHandler.lastAppContext()?.let { app -> runCatching { PushRegistration.clear(app) } }
        PushWakeHandler.cancelFallback()
    }

    /**
     * Handles a 401/revoked bearer exactly once: clears the stale session, cache, grants and push state, then marks
     * the link as needing re-pair instead of retrying forever with a dead token.
     */
    fun handleUnauthorized() {
        if (!configured && !repairRequired) return
        store.signOut()
        PushTokenStore(settings).clear()
        cache.clear()
        clearLocalGrants()
        PushWakeHandler.lastAppContext()?.let { app -> runCatching { PushRegistration.clear(app) } }
        PushWakeHandler.cancelFallback()
        settings.setExtra("server_repair_needed", "true")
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
        settings.setExtra("server_repair_needed", null)
        PushTokenStore(settings).clear()
        PushRegistration.clear(app)
        PushWakeHandler.cancelFallback(app)
        cache.clear()
        clearLocalGrants()
    }

    /** Clears in-memory server grants/sessions tied to this account (never local user secrets). */
    private fun clearLocalGrants() {
        runCatching { RemoteTakeoverGrants.clearAll() }
        runCatching { com.past9.phoneaos.checkout.CheckoutSessionStore.shared.clear() }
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
                cache.clear()
                clearLocalGrants()
                PushWakeHandler.lastAppContext()?.let { app -> runCatching { PushRegistration.clear(app) } }
                PushWakeHandler.cancelFallback()
            }
        } else {
            // Device list/status summaries changed even when the current device stays signed in.
            cache.clear()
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

    // ---- cached read-only summaries (status, dashboard, activity, meetings, rooms) ---------------------

    /**
     * Returns a cached summary, fetching it through [fetch] when missing/expired or [refresh] is true.
     * A successful fetch is persisted to [cache]; failed fetches never overwrite the previous summary.
     */
    fun cachedJson(key: String, ttlMs: Long = DEFAULT_TTL_MS, refresh: Boolean = false, fetch: () -> JSONObject): JSONObject {
        if (!refresh) cache.get(key)?.let { return it }
        val fresh = fetch()
        runCatching { cache.put(key, fresh, ttlMs) }
        return fresh
    }

    fun status(refresh: Boolean = false): JSONObject = cachedJson(ServerCacheKeys.STATUS, STATUS_TTL_MS, refresh) {
        val (base, tok) = requireLink()
        ServerClient(client).status(base, tok)
    }

    fun dashboard(refresh: Boolean = false): JSONObject = cachedJson(ServerCacheKeys.DASHBOARD, DASHBOARD_TTL_MS, refresh) {
        val (base, tok) = requireLink()
        val status = ServerClient(client).status(base, tok)
        val now = System.currentTimeMillis()
        val activity = runCatching { ServerClient(client).activity(base, tok, now - 7L * 86_400_000, now) }.getOrNull()
        JSONObject().put("status", status).apply { if (activity != null) put("activity", activity) }
    }

    fun activity(from: Long, to: Long, refresh: Boolean = false): JSONObject =
        cachedJson("${ServerCacheKeys.ACTIVITY}:$from:$to", ACTIVITY_TTL_MS, refresh) {
            val (base, tok) = requireLink()
            ServerClient(client).activity(base, tok, from, to)
        }

    fun meetings(refresh: Boolean = false): JSONObject = cachedJson(ServerCacheKeys.MEETINGS, LIST_TTL_MS, refresh) {
        val (base, tok) = requireLink()
        ServerClient(client).meetings(base, tok)
    }

    fun rooms(refresh: Boolean = false): JSONObject = cachedJson(ServerCacheKeys.ROOMS, LIST_TTL_MS, refresh) {
        val (base, tok) = requireLink()
        ServerClient(client).rooms(base, tok)
    }

    /** Drops cached summaries after a write (meetings/rooms/etc. call this with the affected key). */
    fun invalidateCache(vararg keys: String) {
        if (keys.isEmpty()) cache.clear() else keys.forEach { runCatching { cache.invalidate(it) } }
    }

    private fun requireLink(): Pair<String, String> {
        val base = url ?: throw ServerException("server_not_configured", "No personal server is configured.")
        val tok = token ?: throw ServerException("server_not_configured", "No personal server is configured.")
        return base to tok
    }

    /** Feature flags stored in Settings; advanced capabilities stay off until the user enables them. */
    fun flag(name: String): Boolean = settings.extra("server_flag_$name") == "true"
    fun setFlag(name: String, on: Boolean) = settings.setExtra("server_flag_$name", if (on) "true" else "false")

    private fun normalize(raw: String): String = raw.trim().trimEnd('/')

    companion object {
        internal const val CACHE_FILE = "server-cache.json"
        const val DEFAULT_TTL_MS = 5 * 60_000L
        const val STATUS_TTL_MS = 60_000L
        const val DASHBOARD_TTL_MS = 60_000L
        const val ACTIVITY_TTL_MS = 2 * 60_000L
        const val LIST_TTL_MS = 2 * 60_000L

        /** A small file-backed cache for server-owned summaries; never holds tokens or secrets. */
        fun cache(context: Context): ServerCache = ServerCache(File(context.filesDir, CACHE_FILE))
    }
}

data class DeviceInfo(val id: String, val name: String, val platform: String, val lastSeen: Long, val revoked: Boolean)

class ServerException(val code: String, message: String, val retryAfterSec: Int? = null) : Exception(message)
