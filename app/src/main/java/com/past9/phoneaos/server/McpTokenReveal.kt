package com.past9.phoneaos.server

/**
 * One-time, in-memory hand-off for a newly created MCP bearer token. The plaintext token is never written to
 * preferences, files, logs, chat/turns or tool results: the tool stages it here and the Connections screen consumes
 * it once to show/copy it. Process death or sign-out discards it, so a lost token must be rotated.
 */
object McpTokenReveal {
    const val TTL_MS = 5 * 60_000L

    data class Revealed(val token: String, val tokenId: String, val clientId: String, val expiresAtMs: Long)

    private var current: Revealed? = null

    @Synchronized
    fun stage(token: String, tokenId: String, clientId: String, nowMs: Long = System.currentTimeMillis(), ttlMs: Long = TTL_MS) {
        if (token.isBlank()) return
        current = Revealed(token, tokenId, clientId, nowMs + ttlMs.coerceAtLeast(1L))
    }

    /** Returns the pending reveal while it is still fresh, without consuming it (for a UI preview/test). */
    @Synchronized
    fun peek(nowMs: Long = System.currentTimeMillis()): Revealed? {
        val c = current ?: return null
        if (nowMs >= c.expiresAtMs) { current = null; return null }
        return c
    }

    /** Takes the pending reveal exactly once; a second call returns null until another token is staged. */
    @Synchronized
    fun consume(nowMs: Long = System.currentTimeMillis()): Revealed? {
        val c = peek(nowMs) ?: return null
        current = null
        return c
    }

    @Synchronized
    fun clear() { current = null }
}
