package com.past9.phoneaos.connections

import org.json.JSONArray
import org.json.JSONObject

/** One OAuth attempt waiting for the person: its account, app and the local HTTPS link that can resume it. */
data class PendingAuth(
    val accountId: String,
    val toolkit: String,
    val redirectUrl: String,
    val createdAt: Long,
    val expiresAt: Long,
)

/** What a provider's "start connecting" answer carries: the link to open and, when it gave one, the account id. */
data class ConnectStart(val redirectUrl: String, val accountId: String)

/** One bounded status read while a sign-in waits. */
sealed interface PendingAuthPoll {
    data class Active(val accountId: String) : PendingAuthPoll
    data object StillPending : PendingAuthPoll
    data class Failed(val detail: String?) : PendingAuthPoll
    data object Expired : PendingAuthPoll
}

/** The read-only outcome of "Check connection": it never connects, disconnects or changes rules. */
sealed interface ConnectionCheckResult {
    data class Active(val account: com.past9.phoneaos.tools.Connection) : ConnectionCheckResult
    data object Pending : ConnectionCheckResult
    data class Failed(val detail: String?) : ConnectionCheckResult
}

/**
 * Bounded, self-pruning storage for OAuth attempts, over the app's encrypted preferences. No token is kept here: only
 * the account, the app, the local link and its 15-minute lifetime. Every read prunes expired entries; writing keeps the
 * newest [MAX_PENDING] and replaces the same toolkit/account pair.
 */
class PendingAuthStore(private val read: () -> String?, private val write: (String?) -> Unit) {
    fun all(now: Long = System.currentTimeMillis()): List<PendingAuth> {
        val raw = read().orEmpty()
        val list = runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                a.optJSONObject(i)?.let { o ->
                    PendingAuth(o.optString("accountId"), o.optString("toolkit"), o.optString("redirectUrl"),
                        o.optLong("createdAt"), o.optLong("expiresAt"))
                }
            }
        }.getOrDefault(emptyList())
        val live = list.filter { it.expiresAt > now }
        if (live.size != list.size) write(encode(live))
        return live.sortedByDescending { it.createdAt }
    }

    fun put(pending: PendingAuth) {
        require(isValidHttpsUrl(pending.redirectUrl)) { "An OAuth link must be a valid HTTPS address" }
        val created = pending.createdAt
        // Callers cannot extend the lifetime: expiry is always creation + TTL.
        val fresh = pending.copy(expiresAt = created + TTL_MS)
        val kept = all(created).filterNot { it.toolkit == fresh.toolkit && (
            it.accountId == fresh.accountId ||
                // The first successful poll fills a blank account id without leaving a duplicate behind.
                (fresh.accountId.isNotBlank() && it.accountId.isBlank()) ||
                (fresh.accountId.isBlank() && it.accountId.isBlank())
            ) }
        val next = (kept + fresh).sortedByDescending { it.createdAt }.take(MAX_PENDING)
        write(encode(next))
    }

    fun remove(toolkit: String, accountId: String) {
        val next = all().filterNot { it.toolkit == toolkit && (it.accountId == accountId || accountId.isBlank()) }
        write(encode(next))
    }

    /** Only an unexpired, valid HTTPS local link can be reopened. */
    fun resumeUrl(pending: PendingAuth, now: Long = System.currentTimeMillis()): String? =
        pending.redirectUrl.takeIf { pending.expiresAt > now && isValidHttpsUrl(it) }

    private fun encode(list: List<PendingAuth>): String = JSONArray().apply {
        list.forEach { p -> put(JSONObject().put("accountId", p.accountId).put("toolkit", p.toolkit).put("redirectUrl", p.redirectUrl)
            .put("createdAt", p.createdAt).put("expiresAt", p.expiresAt)) }
    }.toString()

    companion object {
        const val TTL_MS = 15 * 60_000L
        const val MAX_PENDING = 10
        const val POLL_MS = 5_000L

        /** HTTPS, a host, and no user-info: a link that cannot leak credentials or open a dead page. */
        fun isValidHttpsUrl(url: String): Boolean = runCatching {
            val u = java.net.URI(url.trim())
            u.scheme.equals("https", ignoreCase = true) && !u.host.isNullOrBlank() && u.userInfo == null
        }.getOrDefault(false)
    }
}

/** One pass: an expired attempt costs zero network calls; otherwise exactly one bounded check. */
suspend fun pollPendingAuth(pending: PendingAuth, now: Long, check: suspend (PendingAuth) -> PendingAuthPoll): PendingAuthPoll =
    if (now >= pending.expiresAt) PendingAuthPoll.Expired else check(pending)
