package com.past9.phoneaos.remote

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.system.AndroidPhone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The tools this phone lends to the agent on a linked computer (protocol s11): its browser, the notifications the
 * person let it read, its files, notifications and questions with buttons. They are the phone's own tools, the same
 * code the phone's agent uses. Each group can be switched off in Settings > Linked devices.
 */
object DeviceTools {
    /** group -> on by default. Shell (run_code) is never lent. */
    val GROUPS = linkedMapOf("browser" to true, "notifications" to true, "files" to true, "approval" to true, "phone" to true, "location" to true, "automation" to true,
        // The app's own log lines (phone_logs), for diagnosing a bad call without a cable. Off until he switches it on.
        "logs" to false)
    val LABELS = mapOf("browser" to com.past9.phoneaos.R.string.settings_browser, "notifications" to com.past9.phoneaos.R.string.link_group_notifications, "files" to com.past9.phoneaos.R.string.link_group_files,
        "approval" to com.past9.phoneaos.R.string.link_group_approval, "phone" to com.past9.phoneaos.R.string.link_group_phone, "location" to com.past9.phoneaos.R.string.link_group_location,
        "automation" to com.past9.phoneaos.R.string.link_group_automation, "logs" to com.past9.phoneaos.R.string.link_group_logs)

    /**
     * Every tool this phone lends to a linked computer, by name. A tool the phone has must be either here or in
     * [PHONE_ONLY] with the reason: LentToolsTest fails the build on one that is in neither, so a new tool can never
     * be left unreachable from the computer by accident. Learned tools (web_<app>_<tool>, app_<app>_<tool>) are lent too.
     */
    val LENT = setOf(
        "browser_upload", "browser_open", "site_probe", "site_catalog", "browser_read", "browser_click", "browser_type", "browser_press_key", "browser_wait_for", "browser_scroll",
        "browser_back", "browser_show_user", "browser_look", "browser_handoff", "browser_eval", "browser_network", "browser_console", "browser_call_voice", "place_whatsapp_call",
        "browser_dialog", "browser_fill", "browser_script", "browser_select", "browser_check", "browser_hover", "browser_drag",
        "webapp_list", "webapp_test",
        "inbox_list", "inbox_triage", "inbox_mute", "inbox_unmute", "inbox_to_task", "inbox_snooze", "inbox_archive", "inbox_restore",
        "habit_add", "habit_list", "habit_checkin", "habit_update", "habit_archive",
    "place_add", "place_list", "place_update", "place_remove", "geofence_add", "geofence_list", "geofence_update", "geofence_remove",
        "receive_file", "notifications_read", "notifications_wait_code", "notification_act", "phone_files", "photos_recent", "ask_user", "request_approval", "notify_user", "phone_location",
        "vault_confirm", "vault_enrol",
        "android_intent", "android_apps", "macrodroid_run", "play_media", "media_control",
        "screen_open_app", "screen_look", "screen_tap", "screen_type", "screen_swipe", "screen_key", "screen_wait", "screen_close", "screen_status",
        "screen_skill_save", "screen_skill_list", "screen_skill_run", "screen_skill_undo", "app_share",
        "phone_logs",
    )

    /** Tools that stay on the phone on purpose, each with why. */
    val PHONE_ONLY: Map<String, String> = mapOf(
        "run_code" to "A shell on the phone is never lent.",
        "selfcheck_ping" to "The phone's own start-up check.",
        "now" to "The computer has its own clock tool.", "web_fetch" to "The computer fetches pages itself.", "report" to "Writes into the phone's own chat.",
        "time_until" to "Counts down to the phone's own calendar and clock.", "commitment_plan" to "Reads the phone's own calendar and saves its prep and travel minutes.", "calendar_read" to "Reads the phone's own calendar; agenda questions stay on the phone.",
        "task_breakdown" to "Validates the phone agent's own task steps; a computer holds its own tasks.",
        "list_add" to "Lists are local to the phone; a computer has no list entity.", "list_check" to "Lists are local to the phone; a computer has no list entity.",
        "list_items" to "Lists are local to the phone; a computer has no list entity.", "list_lists" to "Lists are local to the phone; a computer has no list entity.",
        "list_create" to "Lists are local to the phone; a computer has no list entity.", "list_rename" to "Lists are local to the phone; a computer has no list entity.",
        "list_delete" to "Lists are local to the phone; a computer has no list entity.", "list_item_update" to "Lists are local to the phone; a computer has no list entity.",
        "list_item_delete" to "Lists are local to the phone; a computer has no list entity.", "list_item_move" to "Lists are local to the phone; a computer has no list entity.",
        "focus_start" to "Runs the phone's own focus timer.", "focus_status" to "Reads the phone's own focus session.",
        "focus_stop" to "Ends the phone's own focus session.",
        "focus_extend" to "Adds five minutes to the phone's own focus session.",
        "plan_day" to "Proposes the phone's own day plan.",
        "plan_apply" to "Applies the phone's own day plan.",
        "plan_show" to "Reads the phone's applied day plan.",
        "files_pick" to "Opens a picker for the phone's own agent; a computer reads phone files with phone_files.",
        "media_frames" to "Works on files in the phone agent's own folders.", "media_transcribe" to "Works on files in the phone agent's own folders.",
        "voice_note" to "Speaks in the phone's own chat.", "profile_create" to "Profiles belong to the agent that runs; the computer has its own.",
        "location_get" to "Replaced for computers by phone_location.",
        "notifications_allow" to "Shows a permission prompt in the phone's own chat.", "notifications_stop" to "Changes the phone's own setting.",
        "webapp_guide" to "Teaching and saving a web app is done by the agent that owns it.", "webapp_save" to "Teaching and saving a web app is done by the agent that owns it.",
        "webapp_remove" to "Removing a learned app is the person's or the phone agent's call.",
        "watcher_save" to "Watchers run in the phone's own agent.",
        "open_settings" to "Opens the phone app's own Settings screen.",
        "settings_status" to "Reads the phone agent's own configuration.",
        "work_hours" to "Sets the phone day planner's work window.",
        "commitment_defaults" to "Sets the phone agent's default prep and travel minutes.",
    ) + listOf("paypal_create_invoice", "paypal_send_invoice", "paypal_get_invoice", "paypal_list_invoices", "paypal_cancel_invoice", "paypal_create_order", "paypal_get_order", "paypal_capture_order", "paypal_refund", "paypal_list_transactions", "paypal_recent")
        .associateWith { "PayPal keys live on the phone and money moves only with an approval in the phone's own chat." } + listOf("delegate", "helpers_status", "helper_steer", "helper_push", "helper_stop", "escalation_triage", "agent_pin", "agent_unpin", "agents_pinned").associateWith { "Runs the phone's own helpers; the computer has its own." } +
        listOf("routine_create", "routine_list", "routine_update", "routine_delete", "routine_run", "wake_schedule", "wake_list", "wake_cancel", "quiet_hours").associateWith { "The phone agent's own routines and wake-ups; the computer has its own." } +
        listOf("memory_search", "memory_save", "memory_get", "memory_update", "skill_save", "skill_find", "goal_create", "goal_update", "goal_delete", "task_add", "task_update", "task_delete", "task_list", "reminder_set").associateWith { "The phone agent's own memory and tasks; a linked computer is the one that holds them." } +
        listOf("card_guide", "card_save", "card_update", "card_list", "card_show", "card_pin", "card_delete").associateWith { "Cards in the phone's own chat." } +
        listOf("machine_list", "machine_run", "machine_job_start", "machine_job_status", "machine_upload", "machine_download", "send_file", "machine_handoff", "machine_handoff_status", "machine_host_setup").associateWith { "The phone agent reaching computers; a computer does not need the phone for that." } +
        listOf("apps_connected", "apps_connect", "apps_find_tools", "apps_run").associateWith { "Connected apps run on the computer's own account." } +
        listOf("person_add", "person_log", "person_list", "person_get", "person_update", "person_favorite", "person_delete", "person_date_add", "person_date_update", "person_date_remove", "gift_add", "gift_update", "gift_remove", "person_log_delete").associateWith { "People live in the phone's own sealed store, which a linked computer cannot open yet." } +
        listOf("connection_list", "connection_begin", "connection_revoke", "mcp_client_list", "mcp_client_add", "mcp_client_remove", "mcp_token_create", "mcp_token_list", "mcp_token_revoke").associateWith { "OAuth connections and MCP grants are held on the phone's personal server link; a linked computer uses its own tools." } +
        listOf("meeting_brief_prepare", "meeting_notes_upload", "meeting_get", "meeting_followup_draft").associateWith { "Meeting briefs and consent-gated notes live on the phone's personal server; a linked computer does not share that link." } +
        listOf("room_create", "room_list", "room_get", "room_agent_add", "room_agent_update", "room_message_send", "room_task_assign").associateWith { "Rooms are managed on the phone's personal server; a linked computer does not share that link." } +
        listOf("vault_item_list", "vault_fill", "vault_payment_request", "vault_totp", "vault_local_list", "vault_local_add", "vault_local_fill", "vault_local_revoke").associateWith { "Vault metadata and fills require the phone's platform biometric sheet and local encrypted store; secrets never travel to a linked computer." } +
        listOf("channel_send", "channel_reply", "channel_list", "channel_status", "checkout_start", "checkout_status").associateWith { "Channels and assisted checkout are phone-owned local state; checkout captures its quote from the live page and requires the phone's platform biometric sheet." } +
        listOf("crm_contact_upsert", "crm_deal_create", "crm_deal_update", "crm_deal_list", "crm_pipeline_summary").associateWith { "The lightweight CRM is stored in the phone's Room database." } +
        listOf("library_save", "library_search", "library_get", "library_share", "library_delete", "library_share_list", "library_share_revoke",
            "mail_identity_get", "mail_identity_set", "mail_thread_list", "mail_thread_get", "mail_reply_draft", "mail_inbox", "mail_send",
            "mail_draft_list", "mail_draft_cancel").associateWith { "Mail and library surfaces use the phone's personal server link and local account settings." } +
        listOf("mcp_server_add", "mcp_server_list", "mcp_server_remove", "mcp_client_call", "webhook_create", "webhook_list", "webhook_delete").associateWith { "Outbound MCP clients and signed app webhooks are loopback/phone-local features disabled by default." } +
        listOf("policy_get", "policy_set", "approval_list", "approval_respond", "agent_pause", "agent_resume", "activity_report").associateWith { "Autonomy policy, approvals and the kill switch belong to the phone's own agent." } +
        listOf("browser_session_list", "browser_session_forget", "browser_takeover_start", "browser_takeover_stop").associateWith { "Remote-browser sessions and takeover grants are server-gated and controlled from the phone." } +
        listOf("request_api_key", "web_search", "skill_read").associateWith { "Secure key storage, the phone's search key and skill reading stay on the phone." } +
        listOf("watch_topic_create", "watch_topic_list", "watch_topic_pause", "watch_topic_delete", "watch_topic_evidence", "receipt_list", "receipt_get", "subscription_list", "subscription_update", "subscription_cancel", "subscription_dispute", "obligation_list", "obligation_ack", "obligation_snooze").associateWith { "Sentinels, receipts, subscriptions and obligations live in the phone's local store or personal server link." } +
        listOf("workflow_create", "workflow_list", "workflow_run", "workflow_cancel").associateWith { "DAG workflows are a phone-local, feature-flagged scheduler feature." }

    fun groupOf(name: String): String? = when {
        name.startsWith("browser_") || name == "site_probe" || name == "site_catalog" || name == "place_whatsapp_call" -> "browser"
        name == "webapp_list" || name == "webapp_test" || name.startsWith("web_") -> "browser"
        name == "notifications_read" || name == "notifications_wait_code" || name == "notification_act" -> "notifications"
        name == "receive_file" || name == "phone_files" || name == "photos_recent" -> "files"
        name == "ask_user" || name == "request_api_key" || name == "request_approval" || name == "vault_confirm" || name == "vault_enrol" -> "approval"
        name == "notify_user" -> "phone"
        name == "phone_location" -> "location"
        name.startsWith("habit_") -> "phone"
        name == "place_add" || name == "place_list" || name == "place_update" || name == "place_remove" || name.startsWith("geofence_") -> "location"
        name.startsWith("inbox_") -> "notifications"
        name == "phone_logs" -> "logs"
        name == "macrodroid_run" || name == "android_intent" || name == "android_apps" || name == "play_media" || name == "media_control" -> "automation"
        name.startsWith("screen_") || name.startsWith("app_") -> "screen"
        else -> null
    }

    fun allowed(context: Context, group: String): Boolean = if (group == "screen") com.past9.phoneaos.screen.Screens.on(context) else
        App.graph(context).settings.extra("remote_share_$group")?.let { it == "1" } ?: (GROUPS[group] ?: false)

    fun setAllowed(context: Context, group: String, on: Boolean) = App.graph(context).settings.setExtra("remote_share_$group", if (on) "1" else "0")

    private fun all(context: Context): List<Tool> {
        val g = App.graph(context)
        return com.past9.phoneaos.tools.browserTools(context) + listOf(
            com.past9.phoneaos.tools.NotificationsTool(g.db.notifications()) { g.settings.state.value.notifApps },
            com.past9.phoneaos.tools.NotificationActTool { g.settings.state.value.notifApps },
            com.past9.phoneaos.tools.InboxListTool(context),
            com.past9.phoneaos.tools.InboxTriageTool(context),
            com.past9.phoneaos.tools.InboxMuteTool(context),
            com.past9.phoneaos.tools.InboxUnmuteTool(context),
            com.past9.phoneaos.tools.InboxToTaskTool(context),
            com.past9.phoneaos.tools.InboxSnoozeTool(context),
            com.past9.phoneaos.tools.InboxArchiveTool(context),
            com.past9.phoneaos.tools.InboxRestoreTool(context),
            com.past9.phoneaos.tools.HabitAddTool(context),
            com.past9.phoneaos.tools.HabitListTool(context),
            com.past9.phoneaos.tools.HabitCheckinTool(context),
            com.past9.phoneaos.tools.HabitUpdateTool(context),
            com.past9.phoneaos.tools.HabitArchiveTool(context),
            com.past9.phoneaos.places.PlaceAddTool(context),
            com.past9.phoneaos.places.PlaceListTool(g.db.places()),
            com.past9.phoneaos.places.PlaceUpdateTool(context, g.db.places()),
            com.past9.phoneaos.places.PlaceRemoveTool(context, g.db.places()),
            com.past9.phoneaos.places.GeofenceAddTool(context, g.db.places()),
            com.past9.phoneaos.places.GeofenceListTool(g.db.places()),
            com.past9.phoneaos.places.GeofenceUpdateTool(context, g.db.places()),
            com.past9.phoneaos.places.GeofenceRemoveTool(context, g.db.places()),
            com.past9.phoneaos.tools.PhoneFilesTool(context), ReceiveFileTool(context),
            com.past9.phoneaos.tools.AskUserTool { g.settings.askFormsEnabled() }, com.past9.phoneaos.tools.ApprovalTool(), com.past9.phoneaos.tools.NotifyTool(),
            com.past9.phoneaos.tools.PhoneLocationTool(context),
            // The computer's Vault lock: his fingerprint confirms each use of a locked item (vaultgate/).
            com.past9.phoneaos.vaultgate.VaultConfirmTool(context), com.past9.phoneaos.vaultgate.VaultEnrolTool(context),
            com.past9.phoneaos.tools.PhotosTool(context),
            com.past9.phoneaos.tools.PhoneLogsTool(),
            com.past9.phoneaos.tools.WaitForCodeTool(g.db, g.settings, com.past9.phoneaos.tools.NotificationsAllowTool(context, g.settings)),
            // The web apps this phone's agent taught itself, run in the phone's own signed-in browser.
            com.past9.phoneaos.connections.WebAppListTool(g.runtime.learned), com.past9.phoneaos.connections.WebAppTestTool(g.runtime.learned, g.runtime.pageRunner),
            com.past9.phoneaos.automation.AndroidIntentTool(context, g.settings.intentSettings), com.past9.phoneaos.automation.AndroidAppsTool(context),
            com.past9.phoneaos.automation.MacroDroidRunTool(context, g.settings.macroSettings),
        ) + com.past9.phoneaos.media.MediaTools.tools(context) + g.runtime.learned.apps.value.filter { !it.isScreen }.flatMap { a -> a.tools.map { com.past9.phoneaos.connections.LearnedCallTool(a.id, it, g.runtime.learned, g.runtime.pageRunner) } } +
            (if (com.past9.phoneaos.screen.Screens.on(context)) com.past9.phoneaos.tools.screenTools(context) + com.past9.phoneaos.tools.screenLearnedTools(context) else emptyList())
    }

    /** The tools this phone offers right now (only switched-on groups). */
    fun tools(context: Context): List<Pair<Tool, String>> =
        all(context).mapNotNull { t -> groupOf(t.spec.name)?.takeIf { allowed(context, it) }?.let { t to it } }

    private val READS = listOf("read", "look", "screenshot", "console", "catalog", "list", "search", "wait")

    /** DeviceTool[] for hello: { name, description, params, group, readOnly }. */
    fun catalogue(context: Context): JSONArray = JSONArray(tools(context).map { (t, group) ->
        JSONObject().put("name", t.spec.name).put("description", t.spec.description).put("params", t.spec.schema).put("group", group)
            .put("readOnly", group == "notifications" || group == "location" || t.spec.name == "android_apps" || t.spec.name == "screen_status" || t.spec.name == "screen_recordings" || t.spec.name == "screen_flow_list" || READS.any { t.spec.name.contains(it) })
    })

    /** Run one lent tool. Returns (ok, value or error); a value with pictures is a list of text and image parts. */
    suspend fun run(context: Context, name: String, args: JSONObject, deadlineMs: Long, session: RemoteSession? = null, command: JSONObject? = null): Pair<Boolean, Any> {
        val (tool, _) = tools(context).firstOrNull { it.first.spec.name == name }
            ?: return false to "This phone doesn't lend $name (it's off in its settings, or it has no such tool)."
        val lentCtx = LentContext(context, session, command, name, args)
        // Linked-computer commands pass the phone's own kill switch and policy gate; asks are refused, never silently allowed.
        val g = App.graph(context)
        val enforcer = com.past9.phoneaos.policy.PolicyEnforcer(g.settings, audit = { toolName, decision, code, message, rule, scope, target ->
            com.past9.phoneaos.system.AgentLog.record(g.db, "policy", 0, toolName,
                "$decision: $message${rule?.let { " (rule $it)" }.orEmpty()} [$scope:$target; $code]",
                if (decision == "deny" || decision == "ask") "denied" else "info", context)
        })
        enforcer.check(name, args, lentCtx, "agent", "linked computer", interactive = false)?.let { refusal ->
            return false to JSONObject().put("ok", false).put("denied", true).put("error", JSONObject().put("code", "policy_refused").put("message", refusal)).toString()
        }
        val out = withTimeoutOrNull(deadlineMs.coerceIn(1_000, 600_000)) { runCatching { tool.run(args, lentCtx) } }
            ?: return false to "The phone didn't finish $name in time."
        return out.fold({ true to withImages(it) }, { false to (it.message ?: it::class.java.simpleName) })
    }

    private val IMAGE = Regex("""\[\[image:([^\]]+)]]""")

    /**
     * The phone's tools hand pictures over as [[image:/path]] lines. Over the wire they travel as parts
     * (protocol s11): { type: "text", text } and { type: "image", mime, data (base64) }.
     */
    fun withImages(text: String): Any {
        val paths = IMAGE.findAll(text).map { it.groupValues[1] }.toList()
        if (paths.isEmpty()) return text
        val parts = JSONArray().put(JSONObject().put("type", "text").put("text", IMAGE.replace(text, "").trim()))
        for (p in paths) {
            val f = File(p)
            if (!f.isFile) continue
            val mime = if (p.endsWith(".png", true)) "image/png" else if (p.endsWith(".webp", true)) "image/webp" else "image/jpeg"
            parts.put(JSONObject().put("type", "image").put("mime", mime).put("data", java.util.Base64.getEncoder().encodeToString(f.readBytes())))
        }
        return parts
    }

    /** A lent tool returns questions to its originating brain; unavailable older brains use the phone sheet. */
    private class LentContext(private val context: Context, private val session: RemoteSession?, command: JSONObject?, name: String, args: JSONObject) : ToolContext {
        private var verifiedRequest: JSONObject? = null
        private val questions = CommandQuestions(command?.optString("id").orEmpty(), JSONObject().put("tool", name).put("input", args),
            call = { method, values, timeout ->
                val connected = session ?: throw RpcException("Not connected to a computer right now.")
                connected.inFlight.during { connected.call(method, values, timeout) }
            },
            fallback = { question, options -> RemoteAsk.ask(context, question, options, session = session, request = verifiedRequest) },
            verifiedFallbackRequest = { verifiedRequest = it })
        override val agentLabel = "linked computer"
        override val policyTarget = "linked computer"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = questions.ask(question, options)
        override suspend fun ask(question: String, options: List<String>, multiple: Boolean, allowCustom: Boolean): String? {
            // Multi/custom is phone-first: skip device.ask and fall straight to the phone card (no new protocol).
            if (multiple || allowCustom) return RemoteAsk.ask(context, question, options, session = session, request = verifiedRequest, multiple = multiple, allowCustom = allowCustom)
            return questions.ask(question, options)
        }
        override suspend fun askWithOrigin(question: String, options: List<String>, origin: JSONObject): String? = questions.ask(question, options, origin)
        override suspend fun notify(title: String, body: String) = App.graph(context).phone.notifyLegacy(title, body)
    }
}

/** A question from the agent on another device: a notification with buttons, and the app's own question card in the chat. */
object RemoteAsk {
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    /** Chat row id -> notification id, for questions shown in the chat. */
    private val rows = ConcurrentHashMap<Long, Int>()
    private val next = AtomicInteger(7_100)

    fun itemIds(): Set<Long> = rows.keys.toSet()

    /** True while [itemId] is a chat card owned by a lent question on this phone. */
    fun owns(itemId: Long): Boolean = rows.containsKey(itemId)

    /** Answered by tapping the card in the chat. False when the row isn't one of these questions. */
    fun answerItem(itemId: Long, option: String): Boolean {
        val id = rows[itemId] ?: return false
        answer(id, option); return true
    }

    /** Structured answer from the native card: validates, writes answers/custom, then wakes the lent tool. */
    suspend fun submitItem(itemId: Long, answer: com.past9.phoneaos.agent.QuestionAnswer, db: com.past9.phoneaos.data.AppDb, otherLabel: String): com.past9.phoneaos.agent.AnswerOutcome {
        val id = rows[itemId] ?: return com.past9.phoneaos.agent.AnswerOutcome.Conflict
        val row = db.chat().get(itemId) ?: return com.past9.phoneaos.agent.AnswerOutcome.Conflict
        val q = com.past9.phoneaos.agent.AskQuestion.from(JSONObject(row.meta))
        if (q.answered) return com.past9.phoneaos.agent.AnswerOutcome.Conflict
        com.past9.phoneaos.agent.AskAnswers.validate(q, answer)?.let { return com.past9.phoneaos.agent.AnswerOutcome.Invalid(it) }
        val deferred = waiting[id] ?: return com.past9.phoneaos.agent.AnswerOutcome.Conflict
        if (!rows.remove(itemId, id)) return com.past9.phoneaos.agent.AnswerOutcome.Conflict
        val model = com.past9.phoneaos.agent.AskAnswers.format(q, answer, otherLabel)
        val meta = JSONObject(row.meta)
        com.past9.phoneaos.agent.AskAnswers.write(meta, q, answer, otherLabel)
        val wrote = runCatching { db.chat().update(row.copy(meta = meta.toString())) }.isSuccess
        if (!wrote) {
            rows[itemId] = id
            return com.past9.phoneaos.agent.AnswerOutcome.WriteFailed("Could not save the answer.")
        }
        deferred.complete(model)
        return com.past9.phoneaos.agent.AnswerOutcome.Accepted(model)
    }

    suspend fun ask(context: Context, question: String, options: List<String>, timeoutMs: Long = 600_000, session: RemoteSession? = null, request: JSONObject? = null, multiple: Boolean = false, allowCustom: Boolean = false): String? {
        val id = next.incrementAndGet()
        val d = CompletableDeferred<String>()
        waiting[id] = d
        // Multi/custom cards inject the same exclusive last No the phone's own ask_user cards get.
        val opts = if (multiple || allowCustom) com.past9.phoneaos.agent.AskOptions.withNo(options)
            else options.ifEmpty { listOf("Yes", "No") }.take(3)
        // The same question as a card in the chat (the question and approval cards the app already draws).
        var row: Long? = null
        if (session != null) runCatching {
            val now = System.currentTimeMillis()
            val askMeta = JSONObject().put("options", JSONArray(opts)).put("whyBy", "Your agent").apply {
                if (multiple) put("multiple", true)
                if (allowCustom) put("allowCustom", true)
                if (request != null && request.optString("id").isNotBlank() && request.optLong("at") > 0 && request.optString("text").isNotBlank()) put("request", JSONObject(request.toString()))
            }
            val item = com.past9.phoneaos.data.ChatItem(session.ids.local("lent-ask-$id-$now", now), "question", question,
                askMeta.toString(), now)
            session.db.chat().insert(item); row = item.id; rows[item.id] = id
        }
        // request_approval asks "APPROVAL|<action>|<details>".
        val parts = question.split('|', limit = 3)
        val approval = parts.size == 3 && parts[0] == "APPROVAL"
        val title = if (approval) context.getString(com.past9.phoneaos.R.string.link_ask_approve, parts[1]) else context.getString(com.past9.phoneaos.R.string.link_ask_title)
        val text = if (approval) parts[2] else question
        val b = NotificationCompat.Builder(context, AndroidPhone.CH_MESSAGES).setSmallIcon(com.past9.phoneaos.system.Identity.statIcon(context, App.graph(context).settings.state.value.mascot))
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setAutoCancel(true)
        if (!multiple && !allowCustom) opts.forEachIndexed { i, o ->
            val pi = PendingIntent.getBroadcast(context, id * 10 + i, Intent(context, RemoteAnswerReceiver::class.java).putExtra("id", id).putExtra("option", o),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(0, o, pi)
        } else {
            // Phone-first: no inline options; tapping opens the native card in the chat on the phone.
            val open = Intent(context, com.past9.phoneaos.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("open", "chat")
                .apply { row?.let { putExtra("chat_item", it) } }
            val pi = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.setContentIntent(pi)
            b.addAction(0, context.getString(com.past9.phoneaos.R.string.share_open_app), pi)
        }
        runCatching { NotificationManagerCompat.from(context).notify(id, b.build()) }
        val answer = try { withTimeoutOrNull(timeoutMs) { d.await() } } finally { waiting.remove(id) }
        row?.let { r ->
            rows.remove(r)
            runCatching {
                session!!.db.chat().get(r)?.let { old ->
                    session.db.chat().update(old.copy(meta = JSONObject(old.meta).put("answer", answer ?: "No answer").toString()))
                }
            }
        }
        runCatching { NotificationManagerCompat.from(context).cancel(id) }
        return answer
    }

    fun answer(id: Int, option: String) { waiting.remove(id)?.complete(option) }
}

class RemoteAnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("id", -1)
        RemoteAsk.answer(id, intent.getStringExtra("option") ?: return)
        NotificationManagerCompat.from(context).cancel(id)
    }
}

/** Device commands (protocol s5.2): things the agent on a computer does on this phone. Each is acked. */
class DeviceCommands(private val context: Context, private val session: RemoteSession) {
    /** Every command id seen: a repeat after a drop never runs twice (11 Nov 2026). */
    internal val ledger = CommandLedger()

    suspend fun handle(c: JSONObject) {
        val id = c.optString("id")
        if (id.isBlank()) return
        when (ledger.begin(id)) {
            CommandLedger.Verdict.RUNNING -> return
            CommandLedger.Verdict.DONE -> { deliver(id); return }
            CommandLedger.Verdict.RUN -> {}
        }
        // While it runs the link is kept up and the Wi-Fi and wake locks are held.
        val lease = session.jobStarted()
        try {
            val kind = c.optString("kind")
            if (kind == "tool") {
                val (ok, value) = DeviceTools.run(context, c.optString("tool"), c.optJSONObject("args") ?: JSONObject(), c.optLong("deadlineMs", 120_000), session, c)
                ledger.finish(id, "tool", ok, value)
            } else {
                val (ok, note) = runCatching { act(c) }.getOrElse { false to (it.message ?: "failed") }
                ledger.finish(id, kind.ifBlank { "command" }, ok, note)
            }
            deliver(id)
        } finally { session.jobEnded(lease) }
    }

    /** Give the computer the answer; if the link is down it waits in the ledger and goes with the next link. */
    private suspend fun deliver(id: String) {
        val r = ledger.get(id)?.takeIf { it.done } ?: return
        val ok = runCatching { session.call(if (r.kind == "tool") "device.result" else "device.ack", listOf(id, r.ok, r.value)) }.isSuccess
        if (ok) ledger.delivered(id)
    }

    /** A link came back: send every answer the computer has not had. */
    suspend fun resendUndelivered() { for ((id, _) in ledger.undelivered()) deliver(id) }

    private suspend fun act(c: JSONObject): Pair<Boolean, String> = when (c.optString("kind")) {
        "open_url" -> {
            val url = c.optString("url")
            val app = com.past9.phoneaos.miniapps.MiniAppRules.idFromLink(url)
            if (app != null) {
                // The computer's miniapp_open: bring the app up with that mini-app open.
                com.past9.phoneaos.miniapps.MiniAppsHub.pendingOpen.value = app
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)); true to "opened"
            } else if (com.past9.phoneaos.media.MediaIntentGuard.refusalForLink(url, com.past9.phoneaos.media.AndroidMediaTargets(context)) != null) false to com.past9.phoneaos.media.MediaIntentGuard.REASON
            else if (url.startsWith("/v1/")) receive(c.put("path", url), open = true)
            else if (url.startsWith("https://") || url.startsWith("http://")) {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true to "opened"
            } else false to "Not a web address."
        }
        "send_file" -> receive(c, open = false)
        "show_image" -> receive(c, open = true)
        "notify" -> { App.graph(context).phone.notifyLegacy(c.optString("title").ifBlank { "Your agent" }, c.optString("body")); true to "shown" }
        else -> false to "This phone doesn't know ${c.optString("kind")}."
    }

    /** Download the file with this phone's pass into Downloads, then a notification that opens it. */
    private fun receive(c: JSONObject, open: Boolean): Pair<Boolean, String> {
        val (api, url) = session.downloader() ?: return false to "Not connected."
        val src = c.optString("url").takeIf { it.startsWith("/v1/") } ?: c.optString("path").ifBlank { c.optString("url") }
        if (src.isBlank()) return false to "No file named."
        val name = c.optString("name").ifBlank { Uri.decode(src.substringAfterLast('/').substringAfterLast("path=")).substringAfterLast('/').substringAfterLast('\\') }.ifBlank { "file" }
        var saved: Uri? = null
        var mime = "application/octet-stream"
        api.download(url, src, session.pass) { input, type ->
            mime = type?.substringBefore(';')?.takeIf { it.isNotBlank() } ?: mimeOf(name)
            saved = save(name, mime, input)
        }
        val uri = saved ?: return false to "Couldn't save it."
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (open) runCatching { context.startActivity(view) }
        val pi = PendingIntent.getActivity(context, name.hashCode(), view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, AndroidPhone.CH_MESSAGES).setSmallIcon(com.past9.phoneaos.system.Identity.statIcon(context, App.graph(context).settings.state.value.mascot))
            .setContentTitle(name).setContentText(context.getString(com.past9.phoneaos.R.string.link_saved_downloads)).setContentIntent(pi).setAutoCancel(true).build()
        runCatching { NotificationManagerCompat.from(context).notify(name.hashCode(), n) }
        return true to "saved to Downloads as $name"
    }

    private fun save(name: String, mime: String, input: java.io.InputStream): Uri {
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = context.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, mime); put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("Downloads is not available.")
            cr.openOutputStream(uri)!!.use { input.copyTo(it) }
            cr.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return uri
        }
        // Android 9: the app's own folder, opened through its file provider (no storage permission needed).
        val f = File(context.filesDir, "downloads/linked/$name").apply { parentFile?.mkdirs() }
        f.outputStream().use { input.copyTo(it) }
        return FileProvider.getUriForFile(context, "${context.packageName}.files", f)
    }

    private fun mimeOf(name: String): String =
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
}
