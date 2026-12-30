package com.past9.phoneaos.contracts

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

private enum class FType { STRING, NUMBER, INTEGER, BOOLEAN, OBJECT, ARRAY }

private fun assertField(name: String, obj: JSONObject, key: String, type: FType) {
    assertTrue("$name lacks $key", obj.has(key) && !obj.isNull(key))
    val value = obj.get(key)
    val ok = when (type) {
        FType.STRING -> value is String
        FType.NUMBER -> value is Number
        FType.INTEGER -> value is Number && value.toDouble() == Math.rint(value.toDouble())
        FType.BOOLEAN -> value is Boolean
        FType.OBJECT -> value is JSONObject
        FType.ARRAY -> value is JSONArray
    }
    assertTrue("$name.$key has unexpected type ${value.javaClass.simpleName} (expected $type)", ok)
}

private fun checkFields(name: String, obj: JSONObject, spec: Map<String, FType>) {
    spec.forEach { (key, type) -> assertField(name, obj, key, type) }
}

private fun assertFixtureShape(name: String, value: JSONObject) {
    assertTrue("$name must carry a positive integer version", value.optInt("version", 0) > 0)
    when (name) {
        "activity_report" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "from" to FType.STRING, "to" to FType.STRING,
                "actions" to FType.ARRAY, "costs" to FType.OBJECT, "denials" to FType.ARRAY,
                "outputs" to FType.ARRAY, "summary" to FType.OBJECT, "weekly" to FType.OBJECT,
            ))
            checkFields("$name.costs", value.getJSONObject("costs"), mapOf("tokens" to FType.NUMBER, "cents" to FType.NUMBER))
            val summary = value.getJSONObject("summary")
            checkFields("$name.summary", summary, mapOf(
                "actionsCount" to FType.NUMBER, "denialsCount" to FType.NUMBER,
                "outputsCount" to FType.NUMBER, "events" to FType.OBJECT, "costs" to FType.OBJECT,
            ))
            checkFields("$name.summary.costs", summary.getJSONObject("costs"), mapOf("tokens" to FType.NUMBER, "cents" to FType.NUMBER))
            val weekly = value.getJSONObject("weekly")
            checkFields("$name.weekly", weekly, mapOf(
                "from" to FType.STRING, "to" to FType.STRING, "actions" to FType.NUMBER,
                "denials" to FType.NUMBER, "outputs" to FType.NUMBER, "costs" to FType.OBJECT,
            ))
            checkFields("$name.weekly.costs", weekly.getJSONObject("costs"), mapOf("tokens" to FType.NUMBER, "cents" to FType.NUMBER))
        }
        "approval_decision" -> {
            checkFields(name, value, mapOf("version" to FType.INTEGER, "approval" to FType.OBJECT, "decision" to FType.OBJECT))
            checkFields("$name.approval", value.getJSONObject("approval"), mapOf(
                "id" to FType.STRING, "userId" to FType.STRING, "tool" to FType.STRING, "action" to FType.STRING,
                "state" to FType.STRING, "expires_at" to FType.STRING, "nonce" to FType.STRING,
            ))
            checkFields("$name.decision", value.getJSONObject("decision"), mapOf("decision" to FType.STRING, "action_hash" to FType.STRING))
        }
        "automation_run_request" -> checkFields(name, value, mapOf(
            "version" to FType.INTEGER, "id" to FType.NUMBER, "context" to FType.STRING, "clientMessageId" to FType.STRING,
        ))
        "browser_dialog_result" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "pending" to FType.OBJECT, "action" to FType.STRING, "result" to FType.OBJECT,
            ))
            checkFields("$name.pending", value.getJSONObject("pending"), mapOf("kind" to FType.STRING, "message" to FType.STRING, "defaultValue" to FType.STRING))
            checkFields("$name.result", value.getJSONObject("result"), mapOf("answered" to FType.BOOLEAN))
        }
        "browser_script" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "steps" to FType.ARRAY, "stopOnError" to FType.BOOLEAN, "result" to FType.OBJECT,
            ))
            val steps = value.getJSONArray("steps")
            assertTrue("$name.steps must not be empty", steps.length() > 0)
            checkFields("$name.steps[0]", steps.getJSONObject(0), mapOf("op" to FType.STRING))
        }
        "browser_snapshot_contract" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "limits" to FType.OBJECT,
                "snapshotCases" to FType.ARRAY, "staleCases" to FType.ARRAY, "dialogCases" to FType.ARRAY,
            ))
            checkFields("$name.limits", value.getJSONObject("limits"), mapOf(
                "maxRefs" to FType.NUMBER, "maxText" to FType.NUMBER, "maxDiff" to FType.NUMBER,
                "maxBytes" to FType.NUMBER, "maxChars" to FType.NUMBER, "dialogTimeoutMs" to FType.NUMBER,
            ))
            val snapshots = value.getJSONArray("snapshotCases")
            assertTrue("$name.snapshotCases must not be empty", snapshots.length() > 0)
            checkFields("$name.snapshotCases[0]", snapshots.getJSONObject(0), mapOf(
                "name" to FType.STRING, "mode" to FType.STRING, "current" to FType.OBJECT, "expected" to FType.OBJECT,
            ))
            checkFields("$name.snapshotCases[0].current", snapshots.getJSONObject(0).getJSONObject("current"), mapOf(
                "url" to FType.STRING, "title" to FType.STRING, "els" to FType.STRING, "text" to FType.STRING, "refs" to FType.ARRAY,
            ))
            val stale = value.getJSONArray("staleCases")
            assertTrue("$name.staleCases must not be empty", stale.length() > 0)
            checkFields("$name.staleCases[0]", stale.getJSONObject(0), mapOf(
                "name" to FType.STRING, "snapshot" to FType.OBJECT, "attemptRef" to FType.STRING, "expected" to FType.OBJECT,
            ))
            val dialogs = value.getJSONArray("dialogCases")
            assertTrue("$name.dialogCases must not be empty", dialogs.length() > 0)
            checkFields("$name.dialogCases[0]", dialogs.getJSONObject(0), mapOf(
                "name" to FType.STRING, "action" to FType.STRING, "expected" to FType.OBJECT,
            ))
        }
        "browser_session_summary" -> checkFields(name, value, mapOf(
            "version" to FType.INTEGER, "id" to FType.STRING, "site" to FType.STRING, "status" to FType.STRING,
        ))
        "library_item" -> checkFields(name, value, mapOf(
            "version" to FType.INTEGER, "id" to FType.STRING, "title" to FType.STRING, "origin" to FType.STRING,
            "sha256" to FType.STRING, "status" to FType.STRING, "chunks" to FType.NUMBER,
        ))
        "mail_inbound" -> checkFields(name, value, mapOf(
            "version" to FType.INTEGER, "message_id" to FType.STRING, "from" to FType.STRING, "to" to FType.STRING,
            "subject" to FType.STRING, "body" to FType.STRING, "headers" to FType.OBJECT,
        ))
        "mail_thread" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "id" to FType.STRING, "subject" to FType.STRING,
                "label" to FType.STRING, "messages" to FType.ARRAY,
            ))
            val messages = value.getJSONArray("messages")
            assertTrue("$name.messages must not be empty", messages.length() > 0)
            checkFields("$name.messages[0]", messages.getJSONObject(0), mapOf(
                "id" to FType.STRING, "from" to FType.STRING, "untrusted" to FType.BOOLEAN,
            ))
        }
        "mcp_call" -> checkFields(name, value, mapOf(
            "version" to FType.INTEGER, "name" to FType.STRING, "arguments" to FType.OBJECT,
        ))
        "mcp_tools_list" -> {
            checkFields(name, value, mapOf("version" to FType.INTEGER, "tools" to FType.ARRAY))
            val tools = value.getJSONArray("tools")
            assertTrue("$name.tools must not be empty", tools.length() > 0)
            checkFields("$name.tools[0]", tools.getJSONObject(0), mapOf(
                "name" to FType.STRING, "description" to FType.STRING, "inputSchema" to FType.OBJECT,
            ))
        }
        "meeting_summary" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "id" to FType.STRING, "title" to FType.STRING,
                "consentAt" to FType.STRING, "suggestions" to FType.OBJECT,
            ))
            checkFields("$name.suggestions", value.getJSONObject("suggestions"), mapOf("tasks" to FType.ARRAY, "memories" to FType.ARRAY))
        }
        "oauth_callback" -> checkFields(name, value, mapOf(
            "version" to FType.INTEGER, "state" to FType.STRING, "code" to FType.STRING,
            "provider" to FType.STRING, "pkceVerifier" to FType.STRING,
        ))
        "obligation" -> checkFields(name, value, mapOf(
            "version" to FType.INTEGER, "id" to FType.STRING, "kind" to FType.STRING,
            "dueAt" to FType.STRING, "title" to FType.STRING, "status" to FType.STRING,
        ))
        "policy_document" -> {
            checkFields(name, value, mapOf("version" to FType.INTEGER, "rules" to FType.ARRAY))
            val rules = value.getJSONArray("rules")
            assertTrue("$name.rules must not be empty", rules.length() > 0)
            for (i in 0 until rules.length()) {
                val rule = rules.getJSONObject(i)
                checkFields("$name.rules[$i]", rule, mapOf(
                    "id" to FType.STRING, "scope" to FType.STRING, "tool" to FType.STRING, "action" to FType.STRING,
                    "decision" to FType.STRING, "limits" to FType.OBJECT, "quiet_hours" to FType.OBJECT,
                    "approval_ttl_s" to FType.NUMBER, "on_timeout" to FType.STRING,
                ))
                checkFields("$name.rules[$i].limits", rule.getJSONObject("limits"), mapOf(
                    "money_cents" to FType.NUMBER, "tokens" to FType.NUMBER,
                    "messages" to FType.NUMBER, "jobs_per_day" to FType.NUMBER,
                ))
                checkFields("$name.rules[$i].quiet_hours", rule.getJSONObject("quiet_hours"), mapOf(
                    "start" to FType.STRING, "end" to FType.STRING, "timezone" to FType.STRING,
                ))
            }
        }
        "receipt" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "id" to FType.STRING, "merchant" to FType.STRING,
                "totalCents" to FType.NUMBER, "currency" to FType.STRING, "confidence" to FType.NUMBER,
                "source" to FType.OBJECT,
            ))
            checkFields("$name.source", value.getJSONObject("source"), mapOf("kind" to FType.STRING, "id" to FType.STRING))
        }
        "room_summary" -> checkFields(name, value, mapOf(
            "version" to FType.INTEGER, "id" to FType.STRING, "title" to FType.STRING,
            "agentCount" to FType.NUMBER, "maxAgents" to FType.NUMBER, "status" to FType.STRING,
        ))
        "sync_pull_command", "sync_pull_handoff" -> {
            checkFields(name, value, mapOf("version" to FType.INTEGER, "query" to FType.OBJECT, "response" to FType.OBJECT))
            checkFields("$name.query", value.getJSONObject("query"), mapOf(
                "since" to FType.NUMBER, "entity" to FType.STRING, "wait" to FType.NUMBER,
            ))
            val response = value.getJSONObject("response")
            checkFields("$name.response", response, mapOf("changes" to FType.ARRAY, "cursor" to FType.NUMBER))
            val changes = response.getJSONArray("changes")
            assertTrue("$name.changes must not be empty", changes.length() > 0)
            checkFields("$name.changes[0]", changes.getJSONObject(0), mapOf(
                "seq" to FType.NUMBER, "id" to FType.STRING, "entity" to FType.STRING,
                "deleted" to FType.BOOLEAN, "stamp" to FType.STRING, "payload" to FType.OBJECT,
            ))
        }
        "sync_push_command_result" -> {
            checkFields(name, value, mapOf("version" to FType.INTEGER, "request" to FType.OBJECT, "response" to FType.OBJECT))
            checkFields("$name.request", value.getJSONObject("request"), mapOf("entity" to FType.STRING, "payload" to FType.OBJECT))
            checkFields("$name.request.payload", value.getJSONObject("request").getJSONObject("payload"), mapOf(
                "commandId" to FType.STRING, "state" to FType.STRING, "result" to FType.STRING, "endedAt" to FType.STRING,
            ))
            checkFields("$name.response", value.getJSONObject("response"), mapOf("ok" to FType.BOOLEAN, "seq" to FType.NUMBER))
        }
        "tool_browser_fill_request" -> {
            checkFields(name, value, mapOf("version" to FType.INTEGER, "fields" to FType.ARRAY, "submit" to FType.BOOLEAN))
            val fields = value.getJSONArray("fields")
            assertTrue("$name.fields must not be empty", fields.length() > 0)
            checkFields("$name.fields[0]", fields.getJSONObject(0), mapOf("ref" to FType.STRING, "value" to FType.STRING))
        }
        "tool_browser_open_result" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "url" to FType.STRING, "title" to FType.STRING,
                "refs" to FType.ARRAY, "text" to FType.STRING,
            ))
            val refs = value.getJSONArray("refs")
            assertTrue("$name.refs must not be empty", refs.length() > 0)
            checkFields("$name.refs[0]", refs.getJSONObject(0), mapOf("ref" to FType.STRING, "role" to FType.STRING, "name" to FType.STRING))
        }
        "tool_browser_read_result" -> {
            checkFields(name, value, mapOf("version" to FType.INTEGER, "mode" to FType.STRING, "snapshot" to FType.OBJECT))
            val snapshot = value.getJSONObject("snapshot")
            checkFields("$name.snapshot", snapshot, mapOf(
                "url" to FType.STRING, "title" to FType.STRING, "text" to FType.STRING,
                "refs" to FType.ARRAY, "diff" to FType.OBJECT,
            ))
            checkFields("$name.snapshot.diff", snapshot.getJSONObject("diff"), mapOf(
                "added" to FType.ARRAY, "changed" to FType.ARRAY, "removed" to FType.ARRAY, "wordChanges" to FType.NUMBER,
            ))
        }
        "tool_web_search_result" -> {
            checkFields(name, value, mapOf("version" to FType.INTEGER, "provider" to FType.STRING, "results" to FType.ARRAY))
            val results = value.getJSONArray("results")
            assertTrue("$name.results must not be empty", results.length() > 0)
            checkFields("$name.results[0]", results.getJSONObject(0), mapOf("title" to FType.STRING, "url" to FType.STRING, "snippet" to FType.STRING))
        }
        "vault_fill_grant" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "grantId" to FType.STRING, "userId" to FType.STRING,
                "deviceId" to FType.STRING, "browserSessionId" to FType.STRING, "origin" to FType.STRING,
                "selector" to FType.STRING, "ttlSeconds" to FType.NUMBER,
            ))
            val ttl = value.getInt("ttlSeconds")
            assertTrue("$name.ttlSeconds must be <= 120", ttl in 1..120)
        }
        "watcher_state" -> checkFields(name, value, mapOf(
            "version" to FType.INTEGER, "fire" to FType.BOOLEAN, "message" to FType.STRING, "state" to FType.OBJECT,
        ))
        "watch_evidence" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "id" to FType.STRING, "topicId" to FType.STRING,
                "changed" to FType.BOOLEAN, "citations" to FType.ARRAY,
            ))
            val citations = value.getJSONArray("citations")
            assertTrue("$name.citations must not be empty", citations.length() > 0)
            checkFields("$name.citations[0]", citations.getJSONObject(0), mapOf(
                "source" to FType.STRING, "time" to FType.STRING, "sha256" to FType.STRING, "digest" to FType.STRING,
            ))
        }
        "webhook_delivery" -> {
            checkFields(name, value, mapOf(
                "version" to FType.INTEGER, "headers" to FType.OBJECT, "deliveryId" to FType.STRING, "body" to FType.OBJECT,
            ))
            checkFields("$name.headers", value.getJSONObject("headers"), mapOf(
                "webhook-id" to FType.STRING, "webhook-timestamp" to FType.STRING, "webhook-signature" to FType.STRING,
            ))
        }
        else -> throw AssertionError("missing shape assertions for fixture $name")
    }
}

class ContractFixturesTest {
    private val expected = listOf(
        "sync_pull_handoff", "sync_pull_command", "sync_push_command_result",
        "tool_browser_open_result", "tool_browser_read_result", "tool_browser_fill_request",
        "browser_dialog_result", "browser_script", "browser_snapshot_contract", "tool_web_search_result",
        "automation_run_request", "watcher_state", "policy_document", "approval_decision",
        "webhook_delivery", "mail_inbound", "mail_thread", "library_item", "watch_evidence",
        "receipt", "obligation", "meeting_summary", "room_summary", "browser_session_summary",
        "vault_fill_grant", "oauth_callback", "mcp_tools_list", "mcp_call", "activity_report",
    )

    @Test fun everyFixtureParsesAndCarriesVersion() {
        expected.forEach { name ->
            val json = ContractFixtures.load(name)
            assertTrue("$name must carry a positive version", json.optInt("version", 0) > 0)
            assertFixtureShape(name, json)
        }
        assertTrue(expected.all { it in ContractFixtures.names() })
        assertEquals(expected.sorted(), ContractFixtures.names())
    }

    @Test fun activityReportFixtureMatchesTheVersionedResponseShape() {
        val report = ContractFixtures.load("activity_report")
        checkFields("activity_report", report, mapOf(
            "version" to FType.INTEGER, "from" to FType.STRING, "to" to FType.STRING,
            "actions" to FType.ARRAY, "costs" to FType.OBJECT, "denials" to FType.ARRAY,
            "outputs" to FType.ARRAY, "summary" to FType.OBJECT, "weekly" to FType.OBJECT,
        ))
        assertEquals(1, report.getInt("version"))
        checkFields("activity_report.weekly", report.getJSONObject("weekly"), mapOf(
            "from" to FType.STRING, "to" to FType.STRING, "actions" to FType.NUMBER,
            "denials" to FType.NUMBER, "outputs" to FType.NUMBER, "costs" to FType.OBJECT,
        ))
    }

    @Test fun handoffPayloadMatchesTheKotlinReader() {
        val payload = ContractFixtures.load("sync_pull_handoff").getJSONObject("response").getJSONArray("changes").getJSONObject(0).getJSONObject("payload")
        listOf("jobId", "ref", "title", "state", "result", "host", "endedAt").forEach {
            assertTrue("handoff payload lacks $it", payload.has(it))
        }
    }

    @Test fun browserAndPolicyFixturesMatchTheirContracts() {
        val fill = ContractFixtures.load("tool_browser_fill_request")
        assertTrue(fill.getJSONArray("fields").length() in 1..16)
        assertTrue(fill.has("submit") && !fill.getBoolean("submit"))

        val script = ContractFixtures.load("browser_script")
        assertTrue(script.getJSONArray("steps").length() in 1..20)
        assertTrue(script.has("stopOnError"))

        val policy = ContractFixtures.load("policy_document")
        val rules = policy.getJSONArray("rules")
        assertTrue(rules.length() > 0)
        (0 until rules.length()).forEach { i ->
            val r = rules.getJSONObject(i)
            listOf("id", "scope", "decision").forEach { assertTrue("policy rule lacks $it", r.has(it)) }
        }
        val approval = ContractFixtures.load("approval_decision")
        assertTrue(approval.getJSONObject("approval").has("id"))
        val decision = approval.getJSONObject("decision")
        assertTrue(decision.getString("decision").isNotBlank())
        assertTrue(decision.has("action_hash"))
    }

    @Test fun browserSnapshotContractFixtureCarriesDiffStaleDialogsAndLimits() {
        val contract = ContractFixtures.load("browser_snapshot_contract")
        val cases = contract.getJSONArray("snapshotCases")
        assertTrue(cases.length() > 0)
        val current = cases.getJSONObject(0).getJSONObject("current")
        assertTrue(current.getString("url").startsWith("https://"))
        assertTrue(current.getJSONArray("refs").length() > 0)
        assertTrue((0 until cases.length()).any { cases.getJSONObject(it).getJSONObject("expected").has("diff") })
        assertTrue(contract.getJSONArray("staleCases").length() > 0)
        assertTrue(contract.getJSONArray("dialogCases").length() > 0)
        assertTrue(contract.getJSONObject("limits").getInt("maxRefs") <= 600)
    }

    @Test fun webhookVaultAndMcpFixturesMatchTheirContracts() {
        val webhook = ContractFixtures.load("webhook_delivery")
        listOf("headers", "deliveryId", "body").forEach { assertTrue("webhook fixture lacks $it", webhook.has(it)) }

        val grant = ContractFixtures.load("vault_fill_grant")
        val ttl = grant.getInt("ttlSeconds")
        assertTrue("fill grant TTL must be <= 120s", ttl in 1..120)
        listOf("grantId", "userId", "deviceId", "browserSessionId", "origin", "selector").forEach {
            assertTrue("fill grant lacks $it", grant.has(it))
        }

        val tools = ContractFixtures.load("mcp_tools_list").getJSONArray("tools")
        assertTrue(tools.length() > 0)
        val call = ContractFixtures.load("mcp_call")
        assertTrue(call.getString("name").isNotBlank() && call.has("arguments"))
    }

    @Test fun browserSessionAndSearchFixturesMatchTheirContracts() {
        val session = ContractFixtures.load("browser_session_summary")
        listOf("id", "site", "status").forEach { assertTrue("browser session lacks $it", session.has(it)) }

        val web = ContractFixtures.load("tool_web_search_result")
        assertTrue(web.getString("provider").isNotBlank() && web.getJSONArray("results").length() > 0)

        val watcher = ContractFixtures.load("watcher_state")
        listOf("fire", "message", "state").forEach { assertTrue("watcher fixture lacks $it", watcher.has(it)) }
    }
}

private fun assertEquals(expected: Any?, actual: Any?) {
    org.junit.Assert.assertEquals(expected, actual)
}
