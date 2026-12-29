package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.agent.strList
import com.past9.phoneaos.automation.WebhookStore
import org.json.JSONArray
import org.json.JSONObject

/** Create a signed app webhook; returns URL and secret once. The secret is stored encrypted and only listed masked/absent. */
class WebhookCreateTool(
    private val store: WebhookStore,
    private val baseUrl: () -> String = { "http://127.0.0.1:${com.past9.phoneaos.automation.AutomationServer.PORT}" },
) : Tool {
    override val spec = ToolSpec("webhook_create",
        "Create an app webhook endpoint on this phone's automation server (127.0.0.1, local only; not public internet). External local tools POST to the returned URL with webhook-id, webhook-timestamp and webhook-signature (sha256=base64 HMAC-SHA256 of timestamp.deliveryId.rawBody). The secret is returned once here and then never again. target kind routine fires a routine (fixed note, body text ignored) or instruction runs the declared prompt (body text never becomes an instruction). Deliveries require an explicit allow rule in the autonomy policy (scope tool, tool webhook, action trigger); the default ask policy or any pause refuses with 403 and does not consume the delivery. Optional events/filter restrict deliveries. Feature-flagged off by default.",
        schema(listOf("name"),
            "name" to str("A short unique name for this webhook"),
            "kind" to enumOf("What the webhook triggers", "routine", "instruction"),
            "routine" to str("Routine name (or numeric id) to fire"),
            "routine_id" to str("Routine id to fire (alternative to routine name)"),
            "instruction" to str("Declared fixed instruction/prompt for kind=instruction; webhook bodies are never used as instructions"),
            "events" to strList("Optional allowed event_type values; other events are filtered without firing"),
            "filter" to JSONObject().put("type", "object").put("description", "Optional filter {event_type: string|array, pointers:[{pointer,equals?,exists?,contains?}]}"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val url = baseUrl().ifBlank { "http://127.0.0.1:${com.past9.phoneaos.automation.AutomationServer.PORT}" }
        return try {
            val created = WebhookStore.createFromJson(store, input, url)
            JSONObject()
                .put("id", created.record.id)
                .put("name", created.record.name)
                .put("kind", created.record.kind)
                .put("kind_target", created.record.routineId?.let { JSONObject().put("routineId", it) } ?: created.record.routineName?.let { JSONObject().put("routineName", it) }
                    ?: JSONObject().put("instruction", created.record.instruction.orEmpty()))
                .put("url", created.url)
                .put("secret", created.secret)
                .put("enabled", created.record.enabled)
                .put("events", JSONArray(created.record.events))
                .put("filter", created.record.filterJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject.NULL)
                .put("note", "The secret is shown once. Store it on the sender; it is never listed again.")
                .toString()
        } catch (e: IllegalArgumentException) {
            "invalid_input: ${e.message}"
        } catch (e: Exception) {
            "error: ${e.message ?: e::class.java.simpleName}"
        }
    }
}

class WebhookListTool(
    private val store: WebhookStore,
    private val baseUrl: () -> String = { "" },
) : Tool {
    override val spec = ToolSpec("webhook_list",
        "List app webhook endpoints (id, name, kind, url, enabled, filters). Secrets are never returned. Feature-flagged off by default.",
        schema(emptyList()),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val base = baseUrl().trim().trimEnd('/')
        val arr = JSONArray()
        store.list().forEach { r ->
            val o = WebhookStore.recordToJson(r)
            if (base.isNotEmpty()) o.put("url", "$base/v1/webhooks/${r.id}")
            arr.put(o)
        }
        return JSONObject().put("webhooks", arr).toString()
    }
}

class WebhookDeleteTool(private val store: WebhookStore) : Tool {
    override val spec = ToolSpec("webhook_delete",
        "Delete an app webhook by id or name and clear its secret so old signatures stop working. Feature-flagged off by default.",
        schema(listOf("id"),
            "id" to str("Webhook id or name"),
            "name" to str("Webhook name (alternative to id)"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val ref = input.optString("id").trim().ifEmpty { input.optString("name").trim() }
        if (ref.isEmpty()) return "invalid_input: id is required"
        val removed = store.remove(ref)
        return JSONObject().put("deleted", removed).put("id", ref).apply { if (!removed) put("error", "not_found") }.toString()
    }
}

/** The app webhook tool set, registered only while the P2.2 feature flag is on. */
object WebhookTools {
    fun all(store: WebhookStore, baseUrl: () -> String): List<Tool> =
        listOf(WebhookCreateTool(store, baseUrl), WebhookListTool(store, baseUrl), WebhookDeleteTool(store))
}
