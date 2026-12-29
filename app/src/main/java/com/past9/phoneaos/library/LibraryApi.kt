package com.past9.phoneaos.library

import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerException
import com.past9.phoneaos.server.ServerLink
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Authenticated calls for the personal library screen. Every route stays behind [ServerLink.configured];
 * without a configured server these throw [ServerException] with code `server_not_configured` and touch no
 * network. Request bodies and responses hold metadata only; file content is never logged here.
 */
class LibraryApi(private val client: ServerClient = ServerClient()) {
    fun search(link: ServerLink, query: String, limit: Int = 10): JSONObject =
        call(link, "GET", "/library/search?q=${enc(query)}&limit=${limit.coerceIn(1, 20)}")

    fun share(link: ServerLink, itemId: String, ttlSeconds: Int): JSONObject =
        call(link, "POST", "/library/items/${enc(itemId)}/share", JSONObject().put("ttlSeconds", ttlSeconds))

    fun delete(link: ServerLink, itemId: String): JSONObject =
        call(link, "DELETE", "/library/items/${enc(itemId)}")

    fun usage(link: ServerLink): JSONObject = call(link, "GET", "/library/usage")

    fun retention(link: ServerLink): JSONObject = call(link, "GET", "/library/retention")

    fun purgeByOrigin(link: ServerLink, origin: String): JSONObject =
        call(link, "POST", "/library/purge-by-origin", JSONObject().put("origin", origin))

    fun shares(link: ServerLink, itemId: String? = null): JSONObject =
        call(link, "GET", "/library/shares" + (itemId?.takeIf { it.isNotBlank() }?.let { "?itemId=${enc(it)}" } ?: ""))

    fun revokeShare(link: ServerLink, shareId: String): JSONObject =
        call(link, "DELETE", "/library/shares/${enc(shareId)}")

    private fun call(link: ServerLink, method: String, path: String, body: JSONObject? = null): JSONObject {
        if (!link.configured) throw ServerException("server_not_configured", "No personal server is connected. Local features keep working.")
        val url = link.url ?: throw ServerException("server_not_configured", "No personal server is connected. Local features keep working.")
        val token = link.token ?: throw ServerException("server_not_configured", "No personal server is connected. Local features keep working.")
        return client.request(url, token, method, path, body)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
