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
            "The user's to-do list: what to do or be reminded of, due dates, repeats, owner user; task_list filters open/done/all, query and limit (done/all newest first); task_update reopens; for vague or over-45-minute work, steps from task_breakdown.", handover),
        Capability("reminders", listOf("reminder_set"),
            "Reminders: gentle, normal or insistent; only insistent rings; `urgent` is for medicine, flights, hard deadlines. Quiet hours: urgent passes only in Let urgent through; Silence waits for window end; tools state held times. Insistent urgent breaks DND only with access + Total silence; gentle/normal never.", handover),
        Capability("lists", listOf("list_lists", "list_create", "list_rename", "list_delete", "list_add", "list_check", "list_items", "list_item_update", "list_item_delete", "list_item_move"),
            "Simple checklists with no date, reminder or owner: shopping, packing. Anything dated belongs in task_add; a list is never a task. list_add skips items already there; edits, moves and renames work; deletion asks first.", handover),
        Capability("habits", listOf("habit_add", "habit_list", "habit_checkin", "habit_update", "habit_archive"),
            "The user's small routines: daily, weekly or times_per_week; weekly needs days_of_week (ISO 1-7) or never rings; times_per_week needs per_week. Mark done only when the user says they did it; partial, paused and not applicable are their own answers; never mark a failure for them. `urgent` belongs to the insistent profile alone.", handover),
        Capability("focus", listOf("focus_start", "focus_status", "focus_stop", "focus_extend"),
            "One phone block, 5-120 minutes, no break; starting on a task moves it to doing; focus_extend adds five minutes; focus_stop ends advanced, stuck or partial. At the end the phone asks advanced/stuck/partial; 'stuck' returns the session as a background job for one concrete next step. Offer it before work; never start unasked.", handover),
        Capability("plan", listOf("plan_day", "plan_apply", "plan_show"),
            "Day plan: plan_day proposes blocks around the calendar, inside the work window with a buffer, writing nothing; plan_apply writes them (same rows as the Apply button; re-applying replaces the day); plan_show reads what was applied. Show it and let the user apply unless they said to.", handover),
        Capability("inbox", listOf("inbox_list", "inbox_triage", "inbox_mute", "inbox_unmute", "inbox_to_task", "inbox_snooze", "inbox_archive", "inbox_restore"),
            "Notifications from allowed apps in the inbox, newest first and already triaged locally; inbox_triage gives up to twenty new items a priority, reason and suggested task; inbox_mute stops an app reaching it; inbox_unmute lets it back; to_task/snooze/archive/restore act directly; auto-task, retention and allowed apps stay UI-only. Not chat.", handover),
        Capability("places", listOf("place_add", "place_list", "place_update", "place_remove", "geofence_add", "geofence_list", "geofence_update", "geofence_remove"),
            "A saved place uses current position (150 m default, 100-500), never shows coordinates; place_update moves only with use_current_location; place removal asks first. A fence acts on enter/exit: remind, task or wake, 30-min default cooldown; content edits clear history. Fences work only while location is allowed all the time.", handover),
        Capability("commitments", listOf("commitment_plan", "time_until"),
            "time_until counts down to a moment; never do clock arithmetic. commitment_plan gives get-ready, leave and start times of a phone-calendar event from prep/travel minutes; prep_min/travel_min override one event; use it before telling the user when to leave.", handover),
        Capability("people", listOf("person_add", "person_log", "person_list", "person_get", "person_update", "person_favorite", "person_delete", "person_date_add", "person_date_update", "person_date_remove", "gift_add", "gift_update", "gift_remove", "person_log_delete"),
            "Who someone is and what you know; person_get shows date/gift keys and log ids; person_date_add rings days before a birthday or anniversary (no routine). Date/gift removal is direct; person/log delete asks first. Look someone up before suggesting a present.", handover),
        Capability("calendar_app", listOf("calendar_read"),
            "The app's calendar (Calendário) shows tasks and, with its habits chip on (hidden by default), habits as up to three chips per day; routines never appear there, device events never appear, nothing is stored. calendar_read reads agenda; commitments and time_until mark meetings. Say which one you mean when sending the user to look.",
            setOf(Surface.MAIN, Surface.VOICE)),
        Capability("screens", emptyList(),
            "Screens: Chat, Hoje, Inbox, Focus, Places, People, Notifications, Approvals, Tasks, Calendar, Lists, Habits, Memory, Routines, Agents, Activity, Browser, Connections, Settings, Server, Autonomy, Mail, Library, Sentinels, Guardian, Meetings, Rooms, Remote browser, Vault, Report, Recordings, Mini-apps, project chats, call screen. Home: three needs-you cards/day; overnight cards approve skills/memories, never auto-save; consented screen watch. Agents: named team, user-only edits. Capture (widget/shortcut/Hoje) makes a task; Paste image in paperclip; Explain on task sheet; Stuck work in Settings > Background; screen tools only while on. Meetings are server-flag-only (transcript delete UI-only); workflow/CRM update/delete and Mail drafts panel UI-only this round.",
            setOf(Surface.MAIN)),
        Capability("settings", listOf("open_settings", "settings_status", "work_hours", "commitment_defaults", "quiet_hours"),
            "Settings: 15 sections, a search field. open_settings opens and scrolls to a section; settings_status reports live non-secret config; work_hours sets the planner's work window; commitment_defaults sets get-ready/travel minutes; quiet_hours sets quiet window and urgent mode; inbox_mute (under inbox) mutes app notifications; inbox_unmute lets it back; ux_helpers is read-only. Keys, provider, model, subscription, routing, voice, wake word, retention, browser profiles, allowlists, pairing, permissions and reset are UI-only: say where each lives, open its section, never claim you changed it. Experimental: 8 UI-only toggles.",
            setOf(Surface.MAIN)),
        Capability("vault", emptyList(),
            "Vault: secret fill, TOTP, payment, checkout, local fill need BiometricPrompt + Keystore outside the model; denial/cancel/timeout/unavailable/lockout fails closed, never text approval; paired computer uses its prompt; secrets never reach the model.",
            setOf(Surface.MAIN)),
        Capability("server_wake", emptyList(),
            "Server wake: FCM data-only sync hints poll once; else signed-in 15-min poll stops on sign-out; UI-only.",
            setOf(Surface.MAIN)),
    )

    /** The eight P2 experimental toggles drawn on Autonomy > Experimental features (off by default, UI-only). */
    val experimentalFlags: List<Pair<String, String>> = listOf(
        "mcp" to "Outbound MCP client",
        "webhooks" to "Loopback webhooks",
        "ask_forms" to "Ask forms and key requests",
        "routine_flows" to "Routine flows",
        "crm" to "Local CRM",
        "local_vault" to "Local vault autofill",
        "workflows" to "Workflow DAG runner",
        "channels" to "Local mailbox channels",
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
        "library_" to "Personal server library items/search; library_save queues text/URL/file_id or local file_path in the atomic offline outbox and uploads when linked; library_share_list/revoke list and revoke share links without tokens; tools need a server.",
        "mail_" to "Personal server postal identity and mail; mail_draft_list lists drafts with body previews and mail_draft_cancel cancels one; tools refuse without a configured server; Mail drafts UI panel is UI-only.",
        "mcp_" to "Personal server MCP hub clients and tokens plus feature-flagged outbound MCP client tools (mcp_server_*, mcp_client_call, HTTP/SSE/stdio via Node runtime pack); hub tools refuse without server and outbound stays off until its flag is on.",
        "mcp_server_add" to "Outbound MCP client (feature-flagged off): configures an HTTP/SSE server or stdio Node script (needs installed Node runtime pack; else stdio_runtime_unavailable) after probing; headers/env encrypted, masked config only.",
        "mcp_server_remove" to "Outbound MCP client (feature-flagged off): removes a server and clears its encrypted secret.",
        "mcp_server_list" to "Outbound MCP client (feature-flagged off): lists masked server configs and probed tool names only.",
        "mcp_client_call" to "Outbound MCP client (feature-flagged off): calls an enabled HTTP/SSE/stdio server tool after policy/approval and redacts stored secrets.",
        "webhook_create" to "App webhook trigger (feature-flagged off): creates a local signed webhook and returns URL and secret once.",
        "webhook_list" to "App webhook trigger (feature-flagged off): lists webhook metadata without secrets.",
        "webhook_delete" to "App webhook trigger (feature-flagged off): deletes a webhook and clears its secret.",
        "request_api_key" to "Ask the user for a provider API key on a masked card; stores it encrypted and returns only stored or not stored.",
        "crm_" to "Local lightweight CRM/pipeline (feature-flagged off): contacts link People without duplicates; deals and weighted pipeline summary are explicit local data, no external sync or email.",
        "workflow_" to "DAG workflows (feature-flagged off): workflow_create/list/run/cancel validate and run bounded dependency graphs from saved routines, watcher scripts or prompts; no arbitrary code.",
        "channel_" to "Channels/mailbox (feature-flagged off): channel_send/list/reply/status over the local append-only message and delivery model; no external bridge.",
        "meeting_" to "Personal server meeting briefs and consented notes; text/multipart audio uploads with in-screen AAC m4a recording/picker, short local transcription fallback, searchable minutes, calendar prep and share drafts; tools refuse without a configured server.",
        "obligation_" to "Personal server guardian obligations; tools refuse without a configured server.",
        "receipt_" to "Personal server guardian receipts; tools refuse without a configured server.",
        "room_" to "Personal server project rooms with a hard cap of 4 agents enforced client/server; tools refuse without a configured server.",
        "subscription_" to "Personal server guardian subscriptions; tools refuse without a configured server.",
        "watch_topic_" to "Personal server topic sentinels; tools refuse without a configured server.",
        "android_" to "Platform intents and apps; each tool spec names itself.",
        "app_" to "Learned app tools written at runtime by the background screen's teaching tools (screen_skill_*); their tool specs name themselves.",
        "app_share" to "Shares a file into another app; its tool spec names itself.",
        "agent_pin" to "Pinned helpers, described in the main agent's own instructions.",
        "agent_unpin" to "Pinned helpers, described in the main agent's own instructions; unpinning is user-initiated only and requires explicit user confirmation.",
        "agents_pinned" to "Pinned helpers, described in the main agent's own instructions.",
        "apps_" to "Connected non-Composio apps; the prompt describes the apps_* route.",
        "ask_user" to "Asking the user, described in the main agent's instructions.",
        "browser_" to "Phone browser plus optional server remote sessions; Remote browser streams JPEG over Bearer-only WSS (Idle/Connecting/Live/Closed, status/retry, read-only/human badges, coordinate-clamped click/pointer/scroll/type/key only with an active unexpired grant, disconnect on release/expiry/dispose, vault note for secrets); input_ack only after host success; profile saved/wiped; browser_open where=server falls back to phone.",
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
        "vault_item_list" to "Vault metadata on a paired server; its tool spec names itself.",
        "vault_fill" to "Vault secret fill on a paired server; platform BiometricPrompt + Keystore first; its tool spec names itself.",
        "vault_totp" to "Vault one-time code on a paired server; platform BiometricPrompt + Keystore first; its tool spec names itself.",
        "checkout_" to "Assisted checkout (checkout_start, checkout_status): fills non-secret contact fields from encrypted Settings > Browser > Checkout contact (name, address lines, city, state, postal, country, email, phone; no card fields, never logged or passed as model arguments), captures quote outside model, CAPTURED -> APPROVED -> FILLED -> NAVIGATION -> AWAITING_MANUAL_PURCHASE -> RECEIPT stages, navigation only same-origin/captured URL or user-confirmed URL, approval card and tracking card in chat with biometric actions, encrypted session restore that still requires fresh biometric approval, receipt via local guardian and server library metadata when configured; kill switch, never auto-submits or stores card data.",
        "vault_payment_request" to "Personal server metadata-only payment intent after platform BiometricPrompt + Keystore approval; no secret, PAN or CVV; no card data; refuses unconfigured; without issuer partner returns a manual private-form instruction.",
        "vault_local_" to "Phone-local vault (feature-flagged off): metadata list, secure add on a masked sheet, strong platform-biometric exact-origin fill with per-origin first-use consent and revoke; secrets never reach the model.",
        "voice_note" to "A spoken reply; the main prompt's voice_note rule names it.",
        "wake_" to "Wake-ups; the wake bullet explains wake_schedule and wake_list; their tool specs name themselves.",
        "watcher_save" to "Watching a page for a change; the prompt's watcher bullet names it.",
        "web_" to "Learned tools written at runtime; the prompt's web app teaching paragraph covers the route.",
        "web_fetch" to "One page fetch; its tool spec names itself.",
        "web_search" to "Web search with cited results (DuckDuckGo fallback when no provider key is set); use it before browser_open for quick facts and links.",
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
