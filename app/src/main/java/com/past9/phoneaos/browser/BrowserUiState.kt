package com.past9.phoneaos.browser

import java.net.URI

enum class BrowserErrorCode { HOST_LOOKUP, CONNECTION, TIMEOUT, SSL, HTTP, UNKNOWN }
enum class BrowserNoticeCode { DOWNLOAD_STARTED, EXTERNAL_LINK, GOOGLE_SIGN_IN_REFUSED }

data class BrowserError(val code: BrowserErrorCode, val httpStatus: Int? = null)
data class BrowserNotice(val code: BrowserNoticeCode, val arg: String? = null)

/**
 * What the Browser screen draws. The engine publishes this on the main thread; the screen never reads WebView state
 * itself, and the agent keeps its own legacy `lastError`/`notice` strings untouched.
 */
data class BrowserUiState(
    val page: PageState = PageState(),
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val error: BrowserError? = null,
    val notice: BrowserNotice? = null,
    /** Element notes picker: waiting for a click, the captured element (awaiting the user's note), or a refused secret. */
    val noteMode: Boolean = false,
    val note: ElementNote.Capture? = null,
    val noteRefused: Boolean = false,
    /** Cheap browser teach-me recording indicator (text steps only). */
    val teach: TeachRecorder.UiState = TeachRecorder.UiState(),
) {
    /** A blank page is a blank address or about:blank that is not loading, with no error and no notice. */
    val blank: Boolean
        get() = error == null && notice == null && !page.loading && (page.url.isBlank() || page.url == "about:blank")

    /** Secure only when the parsed scheme is https: "httpx://…" is not. */
    val secure: Boolean get() = BrowserUrl.schemeOf(page.url) == "https"
}

enum class BrowserUrlError { EMPTY, TOO_LONG, SCHEME, USER_INFO, HOST, PORT, WHITESPACE }

/** An address the Open URL field accepts, normalized, or the typed reason it cannot. */
sealed interface BrowserUrl {
    data class Ok(val url: String) : BrowserUrl
    data class Bad(val reason: BrowserUrlError) : BrowserUrl

    companion object {
        const val MAX = 2_048

        /** The scheme of a parsed address, lowercased, or null. Used for the lock state (never a prefix test). */
        fun schemeOf(url: String): String? = runCatching { URI(url.trim()).scheme?.lowercase() }.getOrNull()

        private fun explicitScheme(input: String): String? {
            val colon = input.indexOf(':')
            if (colon <= 0) return null
            val prefix = input.substring(0, colon)
            if (prefix.isEmpty() || !prefix.first().isLetter()) return null
            if (!prefix.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null
            // "example.com:8080" is a host and a port, not a scheme: a dotted name is a scheme only with "://".
            if (prefix.contains('.') && !input.startsWith("$prefix://", ignoreCase = true)) return null
            return prefix.lowercase()
        }

        /** HTTP(S) only, no userinfo, bounded. A bare host becomes https. */
        fun parse(input: String): BrowserUrl {
            if (input.isEmpty()) return Bad(BrowserUrlError.EMPTY)
            if (input.length > MAX) return Bad(BrowserUrlError.TOO_LONG)
            if (input.any { it.isWhitespace() }) return Bad(BrowserUrlError.WHITESPACE)
            val scheme = explicitScheme(input)
            if (scheme != null && scheme != "http" && scheme != "https") return Bad(BrowserUrlError.SCHEME)
            val withScheme = if (scheme == null) "https://$input" else input
            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return Bad(BrowserUrlError.HOST)
            if (uri.rawUserInfo != null) return Bad(BrowserUrlError.USER_INFO)
            val host = uri.host
            if (host.isNullOrBlank()) return Bad(BrowserUrlError.HOST)
            if (uri.port == 0 || uri.port > 65535) return Bad(BrowserUrlError.PORT)
            return Ok(uri.toString())
        }
    }
}
