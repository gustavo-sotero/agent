package com.past9.phoneaos.automation

import com.past9.phoneaos.system.Gate
import com.past9.phoneaos.system.NetLimits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * The socket under [AutomationApi]: MacroDroid, Tasker or any other app on this phone (GitHub issue #18).
 *
 * Routes (all JSON, all behind `Authorization: Bearer <token>`):
 *   GET  /v1/health            this endpoint is up, and whether outside runs are allowed
 *   GET  /v1/routines          every routine: id, name, enabled, schedule, lastResult
 *   POST /v1/routines/run      {"name":"..."} or {"id":12}, optional "context": fire it now, get a run id
 *   GET  /v1/runs/{id}         the status and the FULL result text of that run
 *   POST /v1/instruction       {"text":"..."}: send the agent an instruction, get a run id
 *   GET  /v1/instructions/{id} the status and the reply of that instruction
 *
 * 127.0.0.1 only, never 0.0.0.0: nothing off this phone can reach it. A request and its answer are short, so one
 * connection carries one request and closes. This file never calls the runtime: the handlers are supplied by it.
 */
class AutomationServer(
    /** The first port tried; the next free one is used when it is taken (another app, or a second copy running). */
    private val port: Int = PORT,
    private val idempotency: AutomationIdempotency = AutomationIdempotency(),
    /** P2.2 app webhook records/secrets/receipts; null keeps the original automation surface only. */
    private val webhooks: WebhookStore? = null,
    /** P2.2 flag: the webhook HTTP surface only exists while the feature is enabled. */
    private val webhooksOn: () -> Boolean = { true },
) {
    /** What the runtime gives the endpoint. Resolving a name to a routine happens here, with [routines]. */
    class Handlers(
        /** The user's switch: off means every call is refused instead of running anything. */
        val allowed: () -> Boolean,
        val routines: () -> List<AutomationRoutine>,
        /** Fire this routine now with an extra note; returns the run id to poll, or null when it cannot start. */
        val fire: (AutomationRoutine, String) -> String?,
        /** Send the agent an instruction with nobody watching; returns the run id to poll, or null. */
        val instruct: (String) -> String?,
        /** A run or instruction by id, or null when this process never started it. */
        val run: (String) -> AutomationRuns.State?,
        /** Optional policy/pause gate for webhook triggers; returns a refusal reason or null to allow. */
        val webhookGate: (WebhookRecord, String) -> String? = { _, _ -> null },
    )

    private var server: ServerSocket? = null
    private val gate = Gate(NetLimits.AUTOMATION_CONNECTIONS)
    internal var readTimeoutMs: Int = NetLimits.READ_TIMEOUT_MS

    @Volatile
    var boundPort: Int = -1
        private set

    val url: String get() = "http://127.0.0.1:$boundPort"
    val running: Boolean get() = server?.isClosed == false

    /** Start listening. Safe to call twice: the second call does nothing. */
    fun start(scope: CoroutineScope, token: () -> String?, handlers: () -> Handlers?): AutomationServer {
        if (running) return this
        var socket: ServerSocket? = null
        var p = port
        while (socket == null && p <= port + 10) {
            socket = try { ServerSocket(p, 16, InetAddress.getByName("127.0.0.1")) } catch (_: Exception) { null }
            if (socket == null) p++
        }
        val ss = socket ?: return this
        server = ss
        boundPort = ss.localPort
        scope.launch(Dispatchers.IO) {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (_: Exception) { break }
                if (!gate.enter()) {
                    NetLimits.log("automation: ${NetLimits.AUTOMATION_CONNECTIONS} connections in use, rejecting one")
                    runCatching { reply(s.getOutputStream(), 503, AutomationApi.error(503, "too many connections")) }
                    runCatching { s.close() }
                    continue
                }
                // Each request is short and answered in place; a stuck client must never hold the accept loop.
                scope.launch(Dispatchers.IO) {
                    try {
                        s.soTimeout = readTimeoutMs
                        handle(s, token, handlers)
                    } catch (e: Exception) {
                        if (e is java.net.SocketTimeoutException) NetLimits.log("automation: client idle past ${readTimeoutMs}ms")
                    } finally {
                        gate.leave()
                        runCatching { s.close() }
                    }
                }
            }
        }
        return this
    }

    /** Stop listening. Safe to call twice, and safe before [start]. */
    fun stop() {
        runCatching { server?.close() }
        server = null
        boundPort = -1
    }

    private fun handle(s: Socket, token: () -> String?, handlers: () -> Handlers?) {
        val inp = BufferedInputStream(s.getInputStream())
        val out = s.getOutputStream()
        val request = readLine(inp) ?: return
        var headBytes = request.length + 2
        val method = request.substringBefore(' ').ifBlank { "GET" }.uppercase()
        val path = request.split(' ').getOrElse(1) { "/" }.substringBefore('?')
        val headers = mutableMapOf<String, String>()
        while (true) {
            val h = readLine(inp) ?: break
            if (h.isEmpty()) break
            headBytes += h.length + 2
            if (headBytes > NetLimits.HEAD_MAX) return reply(out, 413, AutomationApi.error(413, "the headers are too large"))
            headers[h.substringBefore(':').trim().lowercase()] = h.substringAfter(':').trim()
        }
        val cleanPath = path.trimEnd('/').ifBlank { "/" }
        // Signed webhook ingress is authenticated by HMAC instead of the management bearer token, and allows 512 KiB.
        val ingressId = if (method == "POST" && cleanPath.startsWith("/v1/webhooks/")) {
            cleanPath.removePrefix("/v1/webhooks/").takeIf { it.isNotEmpty() && !it.contains('/') }
        } else null
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (ingressId != null) {
            readBody(inp, length, WEBHOOK_MAX_BODY) ?: return reply(out, 413, AutomationApi.error(413, "the body is over 512 KB"))
        } else {
            readBody(inp, length) ?: return reply(out, 413, AutomationApi.error(413, "the body is over 64 KB"))
        }
        if (ingressId != null) {
            val h = handlers() ?: return reply(out, 503, AutomationApi.error(503, "the agent is still starting"))
            val (code, json) = handleWebhook(ingressId, headers, body, h)
            return reply(out, code, json)
        }

        // The token comes first, before anything is looked at: no token, no answers.
        if (!AutomationApi.authorised(headers["authorization"], token().orEmpty())) {
            return reply(out, 401, AutomationApi.error(401, "unauthorized: send Authorization: Bearer <token> from Settings, Automation from other apps"))
        }
        val h = handlers() ?: return reply(out, 503, AutomationApi.error(503, "the agent is still starting"))
        // The user's switch comes before the routes: off means nothing runs, and the answer says why.
        if (cleanPath != "/v1/health" && !h.allowed()) {
            return reply(out, 403, AutomationApi.error(403, "automation is switched off: Settings, Automation from other apps"))
        }
        val (code, json) = route(method, cleanPath, body, h)
        reply(out, code, json)
    }

    private fun header(headers: Map<String, String>, vararg names: String): String =
        names.firstNotNullOfOrNull { headers[it]?.trim()?.takeIf { v -> v.isNotEmpty() } }.orEmpty()

    private fun activeWebhooks(): WebhookStore? = webhooks?.takeIf { webhooksOn() }

    /** Verifies a signed webhook delivery, dedupes receipts, applies filters and fires only the declared target. */
    private fun handleWebhook(id: String, headers: Map<String, String>, body: String, h: Handlers): Pair<Int, String> {
        val store = activeWebhooks() ?: return 404 to AutomationApi.error(404, "no such route")
        val now = System.currentTimeMillis()
        val record = when (val v = store.verify(id, headers, body, now)) {
            is WebhookVerify.Ok -> v.record
            is WebhookVerify.Rejected -> {
                val code = when (v.code) {
                    "unknown_webhook" -> 404
                    "webhook_disabled" -> 403
                    "invalid_signature" -> 401
                    else -> 400
                }
                return code to AutomationApi.error(code, "${v.code}: ${v.reason}")
            }
        }
        if (!h.allowed()) return 403 to AutomationApi.error(403, "automation is switched off: Settings, Automation from other apps")
        val payload = runCatching { JSONObject(body.trim().ifEmpty { "{}" }) }.getOrNull()
            ?: return 400 to AutomationApi.error(400, "the webhook body must be a JSON object")
        val deliveryId = header(headers, "webhook-id", "x-webhook-id", "x-delivery-id", "delivery-id")
        if (!WebhookFilter.matches(record.filterJson, payload)) {
            return 202 to JSONObject().put("accepted", true).put("filtered", true).put("dispatched", false).toString()
        }
        h.webhookGate(record, "trigger")?.let { reason ->
            return 403 to AutomationApi.error(403, "webhook blocked: $reason")
        }
        // Record only after filter and policy accept, so a denied delivery is not consumed and
        // can run once the user allows it. Accepted retries stay idempotent for 7 days.
        val duplicate = store.recordReceipt(record.id, deliveryId, now)
        if (duplicate) {
            return 200 to JSONObject().put("accepted", true).put("duplicate", true).put("dispatched", false).toString()
        }
        return when (record.kind) {
            "routine" -> {
                val all = h.routines()
                val found = record.routineId?.let { rid -> all.firstOrNull { it.id == rid } }
                    ?: record.routineName?.let { name ->
                        all.firstOrNull { it.name.equals(name, true) } ?: all.firstOrNull { it.name.contains(name, true) }
                    }
                if (found == null) {
                    val label = record.routineName ?: record.routineId?.toString().orEmpty()
                    return 404 to AutomationApi.error(404, if (label.isNotEmpty()) "no routine called \"$label\"" else "the webhook's routine is missing")
                }
                // Only the fixed target/note are used; the webhook body is never turned into an instruction.
                val runId = h.fire(found, "webhook") ?: run {
                    store.releaseReceipt(record.id, deliveryId)
                    return 503 to AutomationApi.error(503, "could not start \"${found.name}\"")
                }
                202 to JSONObject(AutomationApi.runAck(runId)).put("accepted", true).toString()
            }
            "instruction" -> {
                val text = record.instruction.orEmpty().trim()
                if (text.isEmpty()) return 400 to AutomationApi.error(400, "this webhook has no declared instruction")
                // Deliberately the declared prompt only: body text is untrusted data, never an instruction.
                val runId = h.instruct(text) ?: run {
                    store.releaseReceipt(record.id, deliveryId)
                    return 503 to AutomationApi.error(503, "the instruction could not be started")
                }
                202 to JSONObject(AutomationApi.runAck(runId)).put("accepted", true).toString()
            }
            else -> 400 to AutomationApi.error(400, "unsupported webhook target")
        }
    }

    /** The route table. Everything past the token check lands here. */
    private fun route(method: String, path: String, body: String, h: Handlers): Pair<Int, String> {
        val p = path.trimEnd('/').ifBlank { "/" }
        return when {
            p == "/v1/health" && method == "GET" ->
                200 to JSONObject().put("ok", true).put("app", "Agent").put("server", "automation")
                    .put("allowed", h.allowed()).toString()

            p == "/v1/routines" && method == "GET" -> 200 to AutomationApi.routines(h.routines())

            p == "/v1/routines/run" && method == "POST" -> {
                val b = parse(body) ?: return 400 to AutomationApi.error(400, "the body must be JSON: {\"name\":\"Morning brief\"} or {\"id\":12}")
                val id = b.optLong("id", 0L).takeIf { it > 0 }
                val name = b.optString("name").trim()
                val all = h.routines()
                val found = when {
                    id != null -> all.firstOrNull { it.id == id }
                    name.isNotEmpty() -> all.firstOrNull { it.name.equals(name, ignoreCase = true) }
                        ?: all.firstOrNull { it.name.contains(name, ignoreCase = true) }
                    else -> null
                } ?: return 404 to JSONObject(AutomationApi.error(404, if (name.isNotEmpty()) "no routine called \"$name\"" else "send a name or an id"))
                    .put("routines", org.json.JSONArray(all.map { it.name })).toString()
                val context = b.optString("context")
                val clientId = b.optString("clientMessageId").trim().takeIf { it.isNotEmpty() }
                val fp = idempotency.fingerprint("routine", found.id.toString(), context)
                if (clientId == null) {
                    val runId = h.fire(found, context) ?: return 503 to AutomationApi.error(503, "could not start \"${found.name}\"")
                    return 200 to AutomationApi.runAck(runId)
                }
                val (code, out) = idempotency.locked<Pair<Int, String>> {
                    when (val claim = idempotency.lookup(clientId, fp)) {
                        is AutomationIdempotency.Claim.Replay -> 200 to AutomationApi.runAck(claim.runId)
                        is AutomationIdempotency.Claim.Fresh -> 200 to AutomationApi.runAck(claim.runId)
                        AutomationIdempotency.Claim.Conflict -> 409 to AutomationApi.error(409, "clientMessageId was already used for a different request")
                        null -> {
                            val runId = h.fire(found, context)
                            if (runId == null) 503 to AutomationApi.error(503, "could not start \"${found.name}\"")
                            else { idempotency.remember(clientId, fp, runId); 200 to AutomationApi.runAck(runId) }
                        }
                    }
                }
                code to out
            }

            p == "/v1/instruction" && method == "POST" -> {
                val b = parse(body) ?: return 400 to AutomationApi.error(400, "the body must be JSON: {\"text\":\"...\"}")
                val text = b.optString("text").trim()
                if (text.isEmpty()) return 400 to AutomationApi.error(400, "the instruction is empty")
                val clientId = b.optString("clientMessageId").trim().takeIf { it.isNotEmpty() }
                val fp = idempotency.fingerprint("instruction", "", text)
                if (clientId == null) {
                    val runId = h.instruct(text) ?: return 503 to AutomationApi.error(503, "the instruction could not be started")
                    return 200 to AutomationApi.runAck(runId)
                }
                val (code, out) = idempotency.locked<Pair<Int, String>> {
                    when (val claim = idempotency.lookup(clientId, fp)) {
                        is AutomationIdempotency.Claim.Replay -> 200 to AutomationApi.runAck(claim.runId)
                        is AutomationIdempotency.Claim.Fresh -> 200 to AutomationApi.runAck(claim.runId)
                        AutomationIdempotency.Claim.Conflict -> 409 to AutomationApi.error(409, "clientMessageId was already used for a different request")
                        null -> {
                            val runId = h.instruct(text)
                            if (runId == null) 503 to AutomationApi.error(503, "the instruction could not be started")
                            else { idempotency.remember(clientId, fp, runId); 200 to AutomationApi.runAck(runId) }
                        }
                    }
                }
                code to out
            }

            p.startsWith("/v1/runs/") && method == "GET" -> {
                val id = p.removePrefix("/v1/runs/").trim()
                h.run(id)?.let { 200 to AutomationApi.runState(it) } ?: (404 to AutomationApi.error(404, "no such run: this process never started \"$id\""))
            }

            p.startsWith("/v1/instructions/") && method == "GET" -> {
                val id = p.removePrefix("/v1/instructions/").trim()
                h.run(id)?.let { 200 to AutomationApi.runState(it) } ?: (404 to AutomationApi.error(404, "no such instruction: this process never started \"$id\""))
            }

            p == "/v1/webhooks" && method == "GET" -> {
                val store = activeWebhooks() ?: return 404 to AutomationApi.error(404, "no such route")
                val arr = org.json.JSONArray()
                store.list().forEach { r ->
                    arr.put(WebhookStore.recordToJson(r).apply {
                        if (boundPort > 0) put("url", "http://127.0.0.1:$boundPort/v1/webhooks/${r.id}")
                    })
                }
                200 to JSONObject().put("webhooks", arr).toString()
            }

            p == "/v1/webhooks" && method == "POST" -> {
                val store = activeWebhooks() ?: return 404 to AutomationApi.error(404, "no such route")
                val b = parse(body) ?: return 400 to AutomationApi.error(400, "the body must be JSON")
                try {
                    val base = if (boundPort > 0) "http://127.0.0.1:$boundPort" else "http://127.0.0.1:$port"
                    val c = WebhookStore.createFromJson(store, b, base)
                    // Secret is shown once here, never listed again.
                    200 to JSONObject().put("id", c.record.id).put("name", c.record.name).put("kind", c.record.kind)
                        .put("url", c.url).put("secret", c.secret).put("enabled", c.record.enabled).toString()
                } catch (e: IllegalArgumentException) {
                    400 to AutomationApi.error(400, e.message ?: "invalid webhook")
                }
            }

            p.startsWith("/v1/webhooks/") && method == "DELETE" -> {
                val store = activeWebhooks() ?: return 404 to AutomationApi.error(404, "no such route")
                val id = p.removePrefix("/v1/webhooks/").trim()
                val removed = store.remove(id)
                if (removed) 200 to JSONObject().put("deleted", true).put("id", id).toString()
                else 404 to JSONObject(AutomationApi.error(404, "no such webhook")).put("deleted", false).toString()
            }

            p in ROUTES -> 405 to AutomationApi.error(405, "$p is $method only")
            p.startsWith("/v1/webhooks/") -> 405 to AutomationApi.error(405, "use POST (signed delivery) or DELETE (management)")
            else -> 404 to JSONObject(AutomationApi.error(404, "no such route"))
                .put("routes", org.json.JSONArray(ROUTES)).toString()
        }
    }

    private fun parse(body: String): JSONObject? = runCatching { JSONObject(body.trim().ifEmpty { "{}" }) }.getOrNull()

    /** The body, or null when it runs past the cap. 64 KB for rules/instructions, 512 KiB for signed webhooks. */
    private fun readBody(inp: InputStream, length: Int, maxBytes: Int = MAX_BODY): String? {
        if (length <= 0) return ""
        if (length > maxBytes) {
            // Drain a bounded amount so the client receives the 413 instead of a reset socket mid-write.
            var left = minOf(length, maxBytes + 1024 * 1024)
            val scratch = ByteArray(8192)
            while (left > 0) {
                val n = inp.read(scratch, 0, minOf(scratch.size, left))
                if (n < 0) break
                left -= n
            }
            return null
        }
        val bytes = ByteArray(length)
        var read = 0
        while (read < length) { val n = inp.read(bytes, read, length - read); if (n < 0) break; read += n }
        return String(bytes, 0, read, Charsets.UTF_8)
    }

    private fun readLine(inp: BufferedInputStream): String? {
        val line = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c < 0) return if (line.isEmpty()) null else line.toString()
            if (c == '\n'.code) return line.toString().trimEnd('\r')
            if (line.length > MAX_LINE) return null
            line.append(c.toChar())
        }
    }

    private fun reply(out: OutputStream, code: Int, json: String) {
        val bytes = json.toByteArray()
        val status = STATUS[code] ?: "OK"
        out.write(("HTTP/1.1 $code $status\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(bytes)
        out.flush()
    }

    companion object {
        /** Fixed so a macro's address never changes; the next free port is used if this one is taken. */
        const val PORT = 47321
        private const val MAX_BODY = 64 * 1024
        private const val WEBHOOK_MAX_BODY = 512 * 1024
        private const val MAX_LINE = 8 * 1024
        private val ROUTES = listOf("/v1/health", "/v1/routines", "/v1/routines/run", "/v1/instruction", "/v1/webhooks")
        private val STATUS = mapOf(
            200 to "OK", 202 to "Accepted", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found",
            405 to "Method Not Allowed", 409 to "Conflict", 413 to "Payload Too Large", 422 to "Unprocessable Entity", 503 to "Service Unavailable",
        )
    }
}
