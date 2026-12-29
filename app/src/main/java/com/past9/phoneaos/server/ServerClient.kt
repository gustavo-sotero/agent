package com.past9.phoneaos.server

import com.past9.phoneaos.handoff.HandoffClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Authenticated JSON client for the personal server's Rev 2 routes. One error mapper turns HTTP failures into
 * [ServerException] with the server's snake_case code, a readable message and Retry-After where given.
 */
class ServerClient(private val handoff: HandoffClient = HandoffClient(), private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS).readTimeout(75, TimeUnit.SECONDS).build()) {
    private val json = "application/json; charset=utf-8".toMediaType()

    fun devices(base: String, token: String): List<DeviceInfo> = ServerClient(handoff, http).let {
        val arr = call(base, token, Request.Builder().url("${clean(base)}/v1/devices").get()).optJSONArray("devices") ?: JSONArray()
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            DeviceInfo(o.optString("id"), o.optString("name"), o.optString("platform"), o.optLong("lastSeen"), o.optBoolean("revoked"))
        }
    }

    fun revokeDevice(base: String, token: String, deviceId: String) {
        call(base, token, Request.Builder().url("${clean(base)}/v1/devices/revoke").post(JSONObject().put("deviceId", deviceId).toString().toRequestBody(json)))
    }

    /** Registers or rotates the optional FCM token for this authenticated device; server stores it, app keeps only a hash. */
    fun registerPushToken(base: String, token: String, pushToken: String, platform: String = "android"): JSONObject =
        call(base, token, Request.Builder().url("${clean(base)}/v1/devices/me").patch(
            JSONObject().put("pushToken", pushToken).put("platform", platform).toString().toRequestBody(json)))

    fun pull(base: String, token: String, since: Long, entity: String, waitSec: Int = 0): JSONObject =
        call(base, token, Request.Builder().url("${clean(base)}/v1/sync/pull?since=$since&entity=${enc(entity)}&wait=$waitSec").get())

    fun ackCommand(base: String, token: String, commandId: String, state: String, result: String = "", endedAt: Long): JSONObject =
        call(base, token, Request.Builder().url("${clean(base)}/v1/commands/${enc(commandId)}/ack").post(
            JSONObject().put("commandId", commandId).put("state", state).put("result", result).put("endedAt", endedAt).toString().toRequestBody(json)))

    fun getPolicy(base: String, token: String): JSONObject =
        call(base, token, Request.Builder().url("${clean(base)}/v1/policies").get())

    fun putPolicy(base: String, token: String, version: Int, rules: JSONArray, ifMatch: Int? = null): JSONObject {
        val b = Request.Builder().url("${clean(base)}/v1/policies").put(JSONObject().put("version", version).put("rules", rules).toString().toRequestBody(json))
        if (ifMatch != null) b.header("If-Match", ifMatch.toString())
        return call(base, token, b)
    }

    fun approvals(base: String, token: String, state: String? = null): JSONObject =
        call(base, token, Request.Builder().url("${clean(base)}/v1/approvals" + (state?.let { "?state=${enc(it)}" } ?: "")).get())

    fun respondApproval(base: String, token: String, id: String, decision: String, reason: String = ""): JSONObject =
        call(base, token, Request.Builder().url("${clean(base)}/v1/approvals/${enc(id)}/respond").post(
            JSONObject().put("decision", decision).put("reason", reason).toString().toRequestBody(json)))

    fun pause(base: String, token: String, scope: String, id: String? = null): JSONObject =
        call(base, token, Request.Builder().url("${clean(base)}/v1/control/pause").post(JSONObject().put("scope", scope).apply { if (id != null) put("id", id) }.toString().toRequestBody(json)))

    fun resume(base: String, token: String, scope: String, id: String? = null): JSONObject =
        call(base, token, Request.Builder().url("${clean(base)}/v1/control/resume").post(JSONObject().put("scope", scope).apply { if (id != null) put("id", id) }.toString().toRequestBody(json)))

    fun activity(base: String, token: String, from: Long, to: Long): JSONObject =
        call(base, token, Request.Builder().url("${clean(base)}/v1/activity?from=$from&to=$to").get())

    /** Generic authenticated request for feature routes (path is relative to /v1, e.g. "/mail/threads"). */
    fun request(base: String, token: String, method: String, path: String, body: JSONObject? = null, idempotencyKey: String? = null): JSONObject {
        val b = Request.Builder().url("${clean(base)}/v1${if (path.startsWith("/")) path else "/$path"}")
        if (idempotencyKey != null) b.header("Idempotency-Key", idempotencyKey)
        when (method.uppercase()) {
            "GET" -> b.get()
            "DELETE" -> b.delete()
            "PUT" -> b.put((body ?: JSONObject()).toString().toRequestBody(json))
            "PATCH" -> b.patch((body ?: JSONObject()).toString().toRequestBody(json))
            else -> b.post((body ?: JSONObject()).toString().toRequestBody(json))
        }
        return call(base, token, b)
    }

    /** Streams one file as multipart/form-data to a feature route (e.g. library upload); never logs content. */
    fun uploadMultipart(base: String, token: String, path: String, file: File, mime: String, fields: Map<String, String>, idempotencyKey: String? = null): JSONObject {
        val type = mime.takeIf { it.isNotBlank() }?.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType()
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name, file.asRequestBody(type))
            .apply { fields.forEach { (k, v) -> addFormDataPart(k, v) } }
            .build()
        val b = Request.Builder().url("${clean(base)}/v1${if (path.startsWith("/")) path else "/$path"}")
        if (idempotencyKey != null) b.header("Idempotency-Key", idempotencyKey)
        return call(base, token, b.post(body))
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private fun call(base: String, token: String, builder: Request.Builder): JSONObject {
        val clean = clean(base)
        builder.header("Authorization", "Bearer $token")
        return try {
            http.newCall(builder.build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                val o = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
                if (!r.isSuccessful) {
                    val err = o.optJSONObject("error")
                    val code = err?.optString("code")?.takeIf { it.isNotBlank() } ?: when (r.code) {
                        401 -> "unauthorized"; 403 -> "policy_denied"; 404 -> "not_found"; 409 -> "conflict"
                        413 -> "too_large"; 422 -> "invalid_input"; 429 -> "rate_limited"; else -> "http_${r.code}"
                    }
                    throw ServerException(code, err?.optString("message")?.takeIf { it.isNotBlank() } ?: "The server said ${r.code}.",
                        r.header("Retry-After")?.toIntOrNull())
                }
                o
            }
        } catch (e: ServerException) { throw e } catch (e: java.io.IOException) {
            throw ServerException("network_error", "Couldn't reach the server: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun clean(url: String): String {
        val u = url.trim().trimEnd('/')
        val parsed = try { java.net.URI(u) } catch (_: Exception) { null }
        val scheme = parsed?.scheme?.lowercase()
        val host = parsed?.host?.lowercase()
        val local = host == "localhost" || host == "127.0.0.1" || host == "::1"
        if (parsed == null || host.isNullOrBlank() || parsed.userInfo != null || parsed.fragment != null ||
            (scheme != "https" && !(scheme == "http" && local))) {
            throw ServerException("invalid_input", "The server address must use https:// (http:// is allowed only for loopback tests).")
        }
        return u
    }
}
