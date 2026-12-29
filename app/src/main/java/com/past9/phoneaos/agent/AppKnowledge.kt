package com.past9.phoneaos.agent

/**
 * What the app can do, as one list. The main prompt, live voice and calls each render the part they need, so a
 * capability is described once and cannot drift between the three. No Android imports: the catalogue is a unit test.
 *
 * [elsewhere] is the allowlist for everything a capability does not name, because an existing prompt line already
 * describes it. A key is an exact tool name or a family prefix ending in '_'. Prefixes are checked against current
 * tool specs unless they are runtime-created prefixes listed in [dynamicPrefixes].
 */
enum class Surface { MAIN, VOICE, CALL }

data class Capability(
    val id: String,
    val tools: List<String>,
    val text: String,
    val surfaces: Set<Surface> = setOf(Surface.MAIN),
)

object AppKnowledge {
    /** Capabilities a voice session or a call can hand to the phone's agent. */
    private val handover = setOf(Surface.MAIN, Surface.VOICE, Surface.CALL)

    val capabilities: List<Capability> = listOf(
        Capability("tasks", listOf("task_add", "task_list", "task_update", "task_delete", "task_breakdown"),
            "The user's own to-do list: what they must do or be reminded of, with due dates, repeats, owner user and, for anything vague or longer than 45 minutes, steps from task_breakdown.", handover),
        Capability("reminders", listOf("reminder_set"),
            "Reminders have three intensities (gentle, normal, insistent) and only insistent rings; `urgent` is for medicine, flights and hard deadlines. Urgent items pass the app's quiet window only in Let urgent through mode; in Silence everything mode they wait for the window to end. Each turn's live quiet line states window, mode and inside status; scheduling tools warn when work will wait, wake_list shows effective times, and deferred wakes state held times. An insistent urgent reminder can break through Do Not Disturb only with access and the Total silence answer on; gentle and normal never do.", handover),
        Capability("lists", listOf("list_add", "list_check", "list_items"),
            "Simple checklists with no date, no reminder and no owner: shopping, packing. Anything with a date belongs in task_add, and a list is never a task.", handover),
        Capability("habits", listOf("habit_add", "habit_list", "habit_checkin", "habit_update", "habit_archive"),
            "The user's own small routines. frequency is daily, weekly or times_per_week; weekly needs days_of_week (ISO 1-7) because a weekly habit with no day never rings; times_per_week needs per_week. Mark one done only when the user says they did it; partial, paused and not applicable are their own answers, and never mark a failure for them. `urgent` belongs to the insistent profile alone.", handover),
        Capability("focus", listOf("focus_start", "focus_status", "focus_stop", "focus_extend"),
            "One block on the phone, 5 to 120 minutes, no break; starting on a task moves that task to doing, focus_extend adds five minutes, focus_stop ends it with advanced, stuck or partial. When the timer ends the phone asks the user advanced/stuck/partial and a 'stuck' sends the session back to you as a background job for one concrete next step. Offer it when someone is about to start work; never start one unasked.", handover),
        Capability("plan", listOf("plan_day", "plan_apply", "plan_show"),
            "A day plan: plan_day proposes blocks around the phone's calendar, inside the work window and with a buffer, and writes nothing; plan_apply writes the blocks (the same rows the user's Apply button writes; applying a day again replaces it) and plan_show reads what was applied. Show the proposal and let the user apply it unless they already told you to.", handover),
        Capability("inbox", listOf("inbox_list", "inbox_triage", "inbox_mute"),
            "Notifications from allowed apps in the app's inbox, newest first and already triaged locally; inbox_triage gives up to twenty new items a priority, reason and suggested task; inbox_mute stops an app reaching it; auto-task, retention and allowed apps stay UI-only. It holds unhandled notifications, not chat.", handover),
        Capability("places", listOf("place_add", "place_list", "geofence_add", "geofence_list", "geofence_remove"),
            "A saved place uses the phone's current position (150 m by default, 100 to 500) and never shows coordinates; a fence on it acts on enter or exit: remind, create a task, or wake you, with a cooldown of 30 minutes by default. Fences only work while location is allowed all the time.", handover),
        Capability("commitments", listOf("commitment_plan", "time_until"),
            "time_until counts down to a moment, so never do clock arithmetic yourself. commitment_plan gives the get-ready, leave and start times of one event on the phone's calendar from the user's prep and travel minutes, and prep_min/travel_min save an override for that event; use it before telling the user when to leave.", handover),
        Capability("people", listOf("person_add", "person_log", "person_list", "person_get", "person_date_add", "gift_add"),
            "Who someone is and what you know about them; person_date_add saves a birthday or anniversary and rings the phone that many days before (no routine), and gift_add records an idea or what was given. Look someone up before suggesting a present or a message.", handover),
        Capability("calendar_app", listOf("calendar_read"),
            "The app's own calendar (Calendário) shows tasks and, with its habits chip on (hidden by default), habits as up to three chips per day with +N and a selected-day panel; routines never appear there, device events never appear, nothing is stored. calendar_read reads the phone's calendar for agenda; commitments and time_until mark meetings. Say which one you mean when you send the user to look.",
            setOf(Surface.MAIN, Surface.VOICE)),
        Capability("screens", emptyList(),
            "Screens: Chat, Hoje, Inbox, Tarefas, Settings, Seu dia/Seu agente, Focus, Places, People, Notifications, Approvals, Tasks, Calendar, Lists, Habits, Memory, Routines, Agents, Activity, Browser, Connections, Server, Autonomy, Mail, Library, Sentinels, Guardian, Meetings, Rooms, Remote browser, Vault, Report, Recordings, Mini-apps, project chats, call screen. Hoje shows a Precisa de você/needs-you audit; Memory has a user-controlled switch; Meetings/Rooms/Remote browser (streamed read-only, approved takeover input) have screens; Browser links Remote browser. Capture (widget, shortcut, Hoje) creates a sourced task; Paste image in paperclip; Explain on task sheet; Settings > Background has Stuck work. Screen tools only while on; teach-me has an indicator and stops on permission loss. Server toggles P2 flags; optional FCM only wakes sync.",
            setOf(Surface.MAIN)),
        Capability("settings", listOf("open_settings", "settings_status", "work_hours", "commitment_defaults", "quiet_hours"),
            "The Settings screen has 15 sections and a search field; the map below names what each changes, and labels may be localized. open_settings(section) opens a visible section and scrolls to its header; settings_status reports live non-secret configuration; work_hours sets the day planner's work window; commitment_defaults sets default get-ready and travel minutes; quiet_hours sets the app's quiet window and urgent mode; inbox_mute (under inbox) mutes an app's notifications from the inbox. You cannot change keys, provider, model, subscription, routing, voice, wake word, retention, browser profiles, automation allowlists, pairing, permissions or reset: say where each lives, open its section, and never claim you changed it.",
            setOf(Surface.MAIN)),
        Capability("vault", emptyList(),
            "Vault: paired computer uses its fingerprint prompt; personal server and phone-local (flag) tools never reveal secrets.",
            setOf(Surface.MAIN)),
    )

    /**
     * Every tool no capability names, with the reason it needs no bullet: an existing prompt line already covers it,
     * or it acts on the user's device or computer and names itself in its own spec.
     */
    val elsewhere: Map<String, String> = mapOf(
        "activity_report" to "Local autonomy state report; its tool spec names itself.",
        "agent_pause" to "Kill switch pause for global/agent/routine/tool scopes; its tool spec names itself.",
        "agent_resume" to "Kill switch resume; its tool spec names itself.",
        "approval_list" to "Local approval list without tokens or secrets; its tool spec names itself.",
        "approval_respond" to "Answer one pending approval after user confirmation; its tool spec names itself.",
        "policy_get" to "Read the app-owned autonomy policy offline; its tool spec names itself.",
        "policy_set" to "Change the autonomy policy after user confirmation; its tool spec names itself.",
        "connection_" to "Personal server OAuth connections; tools refuse without a configured server.",
        "library_" to "Personal server library items and search; library_save accepts text/URL/file_id or a local file_path queued for multipart upload with offline retry and idempotency, tools refuse without a configured server.",
        "mail_" to "Personal server postal identity and mail; tools refuse without a configured server.",
        "mcp_" to "Personal server MCP hub clients and tokens, plus the feature-flagged outbound MCP client tools (mcp_server_*, mcp_client_call); token plaintext is held in memory only and revealed/copied once in Settings > Server > Connections for up to 5 minutes, never in tool results/chat/logs, and the token list is masked metadata only; server-hub tools refuse without a configured server and the outbound client stays off until its flag is on.",
        "mcp_server_add" to "Outbound MCP client (feature-flagged off): configures HTTP/SSE or stdio (Node runtime pack), probes it, keeps headers/env encrypted and returns masked config.",
        "mcp_server_remove" to "Outbound MCP client (feature-flagged off): removes a server and clears its encrypted secret.",
        "mcp_server_list" to "Outbound MCP client (feature-flagged off): lists masked server configs and probed tool names only.",
        "mcp_client_call" to "Outbound MCP client (feature-flagged off): calls an enabled server tool after policy/approval and redacts stored secrets; secret-shaped arguments and echoed results are redacted before history, turns, events and approval cards are persisted.",
        "webhook_create" to "App webhook trigger (feature-flagged off): creates a local signed webhook and returns URL and secret once. Deliveries require an explicit allow rule (tool webhook, action trigger); default ask policy and any pause refuse with 403.",
        "webhook_list" to "App webhook trigger (feature-flagged off): lists webhook metadata without secrets.",
        "webhook_delete" to "App webhook trigger (feature-flagged off): deletes a webhook and clears its secret.",
        "request_api_key" to "Ask the user for a provider API key on a masked card; stores it encrypted and returns only stored or not stored.",
        "crm_" to "Local lightweight CRM/pipeline (feature-flagged off): contacts link People without duplicates; deals and weighted pipeline summary are explicit local data, no external sync or email.",
        "workflow_" to "DAG workflows (feature-flagged off): workflow_create/list/run/cancel validate and run bounded dependency graphs from saved routines, watcher scripts or prompts; no arbitrary code.",
        "channel_" to "Channels/mailbox (feature-flagged off): channel_send/list/reply/status over the local append-only message/delivery model; channel_send task_id reuses/auto-opens a task thread; no external bridge.",
        "meeting_" to "Personal server meeting briefs and consented notes; tools refuse without a configured server.",
        "obligation_" to "Personal server guardian obligations; tools refuse without a configured server.",
        "receipt_" to "Personal server guardian receipts; tools refuse without a configured server.",
        "room_" to "Personal server project rooms; tools refuse without a configured server. room_agent_update answers the server's two-phase approval grant on the phone card and retries with grantId.",
        "subscription_" to "Personal server guardian subscriptions; tools refuse without a configured server.",
        "watch_topic_" to "Personal server topic sentinels; budget is validated and sent as integer minor units (budgetCents); watch_evidence sync summaries are cached with mandatory citations (source, url, time, sha256, digest) for the Sentinels screen and cleared on forget/sign-out; tools refuse without a configured server.",
        "android_" to "Platform intents and apps; each tool spec names itself.",
        "app_" to "Learned app tools written at runtime by the background screen's teaching tools (screen_skill_*); their tool specs name themselves.",
        "app_share" to "Shares a file into another app; its tool spec names itself.",
        "agent_pin" to "Pinned helpers, described in the main agent's own instructions.",
        "agent_unpin" to "Pinned helpers, described in the main agent's own instructions.",
        "agents_pinned" to "Pinned helpers, described in the main agent's own instructions.",
        "apps_" to "Connected non-Composio apps; the prompt describes the apps_* route.",
        "ask_user" to "Asking the user, described in the main agent's instructions.",
        "browser_" to "Phone browser plus optional server-backed remote sessions (browser_session_*/browser_takeover_* need a configured personal server; Remote browser streams frames read-only until approved takeover while grant is active; browser_open where=server falls back to phone; a broken site or failed learned site tool suggests reviewing/revising the skill as a message only, never auto-changes).",
        "browser_call_voice" to "Starts a voice call from the agent's browser; its tool spec names itself.",
        "card_" to "Live cards; the prompt's card instructions describe them.",
        "COMPOSIO_" to "Toolkit tools loaded at runtime; the prompt describes the Composio route in prose.",
        "delegate" to "Handing work to helpers, described in the main agent's instructions.",
        "escalation_triage" to "A helper's escalation to the main agent, described there.",
        "files_pick" to "Phone permissions are off until needed; the shared permission bullet names it.",
        "goal_" to "Goals that back the user's tasks; the main instructions describe them.",
        "helper_" to "Steering and stopping helpers, described in the main agent's instructions.",
        "helpers_status" to "Asking what helpers are doing, described in the main agent's instructions.",
        "location_get" to "Phone permission for position; the shared permission bullet names it.",
        "machine_" to "A computer the user linked over SSH; the prompt describes machines.",
        "macrodroid_run" to "Automation from another app; its tool spec names itself and the allowlist lives in Settings > Automation.",
        "media_" to "Media transcription and video frames; the prompt's shared media bullet names media_transcribe and media_frames; other media_* tools name themselves in their specs.",
        "media_control" to "Pause, play and skip on the phone; its tool spec names itself (also available to live voice and calls).",
        "memory_" to "The user's wiki memory; the main agent's memory instruction describes it.",
        "notification_act" to "Acting on a notification; its tool spec names itself.",
        "notifications_" to "Reading and waiting on phone notifications; the shared notification bullet names them.",
        "notify_user" to "A notification for something that needs attention; its tool spec names itself.",
        "now" to "The clock; the prompt already states the current time.",
        "paypal_" to "PayPal, rendered only while the user connected it; the prompt describes it then.",
        "phone_files" to "Files on the phone; the shared file bullet names it.",
        "phone_location" to "The phone's position; the shared permission bullet names location_get.",
        "phone_logs" to "Platform tool that names itself in its spec.",
        "photos_recent" to "The phone's latest photos; the shared file bullet names it.",
        "place_whatsapp_call" to "Starts a WhatsApp call from a saved place; its tool spec names itself.",
        "play_media" to "Playback on the phone; its tool spec names itself (also available to live voice and calls).",
        "profile_create" to "A new account profile for helpers, described in the main agent's instructions.",
        "receive_file" to "Moving a file in from a computer; its tool spec names itself.",
        "report" to "A long answer in the full-screen reader; the prompt's style bullet names it.",
        "request_approval" to "Approval before anything goes out; the helper instructions name it.",
        "routine_" to "Routines; the prompt's routine bullet and the helpers' tool specs name them.",
        "run_code" to "JavaScript on the phone; the shared bullet names it.",
        "screen_" to "The background screen's tools, present only while it is on; their tool specs name themselves, and the screens capability notes their presence.",
        "selfcheck_ping" to "Platform tool that names itself in its spec.",
        "send_file" to "Showing a file to the user or sending it; the shared file bullet names it.",
        "site_" to "Site probing in the agent's browser; its tool specs name themselves.",
        "skill_" to "Saved skills; the prompt's skill route covers them.",
        "vault_confirm" to "Vault on a paired computer only; the vault capability explains the prompt.",
        "vault_enrol" to "Vault on a paired computer only; the vault capability explains the prompt.",
        "vault_item_list" to "Vault metadata on a paired server: local items are fillable/TOTP with phone biometrics; server-listed items are ciphertext metadata only and honestly refuse fill/TOTP unless the secret is also on this phone; no secrets or ciphertext in results.",
        "vault_fill" to "Vault secret fill on a paired server; phone-local secret only, server-only ciphertext metadata returns secret_not_on_phone honestly; its tool spec names itself.",
        "vault_totp" to "Vault one-time code on a paired server; code is phone-born from a phone-local seed only, server-only metadata returns secret_not_on_phone; its tool spec names itself.",
        "checkout_" to "Assisted checkout flow (checkout_start, checkout_status): prepares saved non-secret name/email/phone/address fields and optional checkout navigation through the browser backend without submitting or clicking pay, captures merchant/total/currency/items from the live checkout page outside the model, requires strong platform BiometricPrompt/Keystore approval and fresh biometric confirmation for manual completion, never auto-submits or stores card data, and saves the confirmed receipt locally and to server library/guardian when configured.",
        "vault_payment_request" to "Personal server metadata-only payment intent; accepts and returns no secret, PAN or CVV, stores no card data, refuses without a configured server, and without a card issuer partner returns only a manual private-form instruction.",
        "vault_local_" to "Phone-local vault (feature-flagged off): metadata list, secure add on a masked sheet, strong platform-biometric exact-origin fill with per-origin first-use consent and revoke; secrets never reach the model.",
        "voice_note" to "A spoken reply; the main prompt's voice_note rule names it.",
        "wake_" to "Wake-ups; the wake bullet explains wake_schedule and wake_list; their tool specs name themselves.",
        "watcher_save" to "Watching a page for a change; the prompt's watcher bullet names it.",
        "web_" to "web_search (title/URL/snippet; encrypted provider key or DuckDuckGo fallback; prefer for web facts) and learned web tools written at runtime.",
        "web_fetch" to "One page fetch; its tool spec names itself.",
        "webapp_" to "Taught web apps; the helper/routine web app teaching paragraph names webapp_list, webapp_guide and webapp_save.",
    )

    /** Prefixes whose tools are created at runtime (not literal ToolSpec names in source) and have a documented owner. */
    val dynamicPrefixes: Set<String> = setOf("COMPOSIO_", "app_", "web_")

    private val documented: Set<String> = capabilities.flatMap { it.tools }.toSet()
    private val prefixes: List<String> = elsewhere.keys.filter { it.endsWith("_") }

    /** Whether some capability or allowlist entry accounts for [tool]. */
    fun covers(tool: String): Boolean =
        tool in documented || tool in elsewhere || prefixes.any { tool.startsWith(it) }

    /**
     * The bullets for one surface. MAIN lists capabilities with tool names; VOICE and CALL derive every bullet from
     * the capability texts enabled for that surface, then append the fixed safety sentence so a capability edit
     * propagates to all three prompts.
     */
    fun block(surface: Surface): String = when (surface) {
        Surface.MAIN -> capabilities.filter { Surface.MAIN in it.surfaces }.joinToString("\n") { c ->
            if (c.tools.isEmpty()) "- ${c.text}" else "- ${c.text} Tools: ${c.tools.joinToString(", ")}."
        }
        Surface.VOICE -> (capabilities.filter { Surface.VOICE in it.surfaces }.map { it.text } +
            "You cannot do any of it in this session: hand the job over and say one short line.")
            .joinToString("\n") { "- $it" }
        Surface.CALL -> (capabilities.filter { Surface.CALL in it.surfaces }.map { it.text } +
            "Never claim a result; start_work and work_status are the only truth.")
            .joinToString("\n") { "- $it" }
    }
}
