package com.past9.phoneaos.browser

import org.json.JSONObject

/**
 * Backend-neutral browser contract shared by the phone WebView path and the optional persistent server
 * browser. Both speak the same snapshot/fill/script rules (BrowserFill/BrowserScript/BrowserSnapshot), so the
 * agent gets the same safety checks whichever backend runs the page.
 */
interface BrowserBackend {
    /** "phone" or "server". */
    val where: String

    suspend fun open(url: String, profile: String? = null): String
    suspend fun snapshot(mode: String = "auto", maxChars: Int = 14_000): String
    suspend fun fill(input: JSONObject): String
    suspend fun script(input: JSONObject): String
    suspend fun select(ref: String?, selector: String?, value: String?, label: String?): JSONObject
    suspend fun check(ref: String?, selector: String?, checked: Boolean): JSONObject
    suspend fun dialog(action: String, promptText: String?): JSONObject
}

/**
 * Pure routing rule for browser_open's optional `where` parameter: phone is the default, server needs a
 * configured personal server, and both "no server" and unknown values fall back to the phone with an honest note.
 */
object BrowserWhere {
    const val FALLBACK_NOTE = "Personal server is not configured; opened on the phone browser instead. Connect a server in Settings > Server to use the server browser."
    data class Decision(val useServer: Boolean, val where: String, val note: String?)

    fun decide(where: String?, serverConfigured: Boolean): Decision {
        val w = where.orEmpty().trim().lowercase().ifEmpty { "phone" }
        return when (w) {
            "phone" -> Decision(false, "phone", null)
            "server" -> if (serverConfigured) Decision(true, "server", null)
            else Decision(false, "phone", FALLBACK_NOTE)
            else -> Decision(false, "phone", "Unknown browser where '$where'; opened on the phone browser instead.")
        }
    }
}
