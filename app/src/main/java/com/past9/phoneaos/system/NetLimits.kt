package com.past9.phoneaos.system

/**
 * The bounds every local listener and the Node host share.
 *
 * Each server gets its own connection ceiling: media and the helper serve one person at a time, the automation and
 * MCP endpoints a handful of callers, the proxy many short browser requests. The values are deliberately visible in
 * one place so a review can name the number it wants changed instead of finding a constant in each server.
 */
object NetLimits {
    const val READ_TIMEOUT_MS = 15_000
    const val MEDIA_READ_TIMEOUT_MS = 25_000
    const val HELPER_IDLE_TIMEOUT_MS = 120_000

    const val HEAD_MAX = 16 * 1024
    const val MCP_BODY_MAX = 4 * 1024 * 1024

    const val MEDIA_CONNECTIONS = 4
    const val AUTOMATION_CONNECTIONS = 8
    const val MCP_CONNECTIONS = 8
    const val PROXY_CONNECTIONS = 32
    const val HELPER_CONNECTIONS = 4
    const val WATCH_PAIR_CONNECTIONS = 2
    const val WATCH_PAIR_WINDOW_MS = 120_000

    const val SSH_HANDSHAKE_MS = 20_000
    const val HOST_MAX_CONNECTIONS = 64
    const val HOST_HEADERS_MS = 20_000
    const val HOST_REQUEST_MS = 60_000
    const val HOST_KEEPALIVE_MS = 5_000
    const val HOST_SSE_MAX = 32

    /**
     * One debug line per rejection or timeout. `android.util.Log` is not mocked by the plain-JVM tests that drive
     * these sockets, so failing to log must never take the accept thread down with it.
     */
    internal fun log(message: String) {
        runCatching { android.util.Log.d("NetLimits", message) }
    }
}
