package com.past9.phoneaos.agent

import com.past9.phoneaos.data.SubKind

/**
 * The Settings screen as the agent knows it: one guide line per section and one note per row. The prompt carries
 * [SettingsGuide.block]; [SettingsGuide.details] is what open_settings returns. No Android imports, no resources:
 * English canonical labels, with the localized header resolved by the UI helper.
 */
enum class SettingsSectionId {
    YOU, POWER, ROUTING, RUNTIME, VOICE, BACKGROUND, INBOX, PLACES, AUTOMATION, SCREEN, BROWSER, LINKED, SERVER, AUTONOMY, DATA;

    /** The value the tool, the launch extra and the prompt use. */
    val wire: String get() = name.lowercase()

    companion object {
        fun fromWire(raw: String?): SettingsSectionId? =
            raw?.let { value -> entries.firstOrNull { it.wire == value.trim().lowercase() } }
    }
}

data class SettingNote(
    /** Stable key matching SettingsEntry.key in ui/screens/Settings.kt. */
    val key: String,
    /** English canonical label for the prompt. */
    val label: String,
    /** One English line: where it lives and what changes. */
    val effect: String,
)

data class SettingsSectionGuide(
    val id: SettingsSectionId,
    val title: String,
    val summary: String,
    val settings: List<SettingNote>,
)

object SettingsGuide {
    val sections: List<SettingsSectionGuide> = listOf(
        SettingsSectionGuide(SettingsSectionId.YOU, "You",
            "Your name, the agent's name, home-screen shortcut, style (accent and mascot), app language.",
            listOf(
                SettingNote("you-name", "Your name", "Tap Your name to change how the agent addresses you."),
                SettingNote("you-agent-name", "Your agent's name", "Tap to rename the agent everywhere."),
                SettingNote("you-pin-home", "Home screen shortcut", "Adds the agent to the home screen; UI-only."),
                SettingNote("you-style", "Colour and mascot", "Tap to pick the accent and the mascot; UI-only."),
                SettingNote("you-language", "Language", "Tap to change the app language independently of the phone; UI-only."),
            )),
        SettingsSectionGuide(SettingsSectionId.POWER, "Power",
            "What the agent thinks with: API key, subscription, provider, model, helper model, change key; UI-only.",
            listOf(
                SettingNote("power-api-key", "API key", "Switch the agent to an API key; UI-only."),
                SettingNote("power-subscription", "Subscription", "Switch the agent to a ${SubKind.entries.joinToString { it.label }} subscription; UI-only."),
                SettingNote("power-provider", "Provider", "Tap to pick the provider behind the key; UI-only."),
                SettingNote("power-model", "Model", "Tap the Model row to pick a different model; this is UI-only."),
                SettingNote("power-helpers", "Helpers", "Tap to pick the models helpers and routines run on; UI-only."),
                SettingNote("power-change-key", "Change key", "Tap to replace the saved API key; UI-only."),
            )),
        SettingsSectionGuide(SettingsSectionId.ROUTING, "Model routing",
            "Separate provider/model for Chat, Routine and Watcher turns; used when the agent runs on an API key; only shown with an API key; UI-only.",
            listOf(
                SettingNote("routing-chat", "Chat", "Tap to route the conversation to its own provider and model; UI-only."),
                SettingNote("routing-routine", "Routines", "Tap to route routine turns to their own provider and model; UI-only."),
                SettingNote("routing-watcher", "Watchers", "Tap to route watcher turns to their own provider and model; UI-only."),
            )),
        SettingsSectionGuide(SettingsSectionId.RUNTIME, "Runtime",
            "The subscription runtime: install/sign in, subscription model, helper model, delete runtime; shown with a subscription or an installed runtime; UI-only.",
            listOf(
                SettingNote("runtime-open", "Runtime", "Tap to install, sign in to or open the subscription runtime; UI-only."),
                SettingNote("runtime-model", "Model", "Tap to pick the subscription model; UI-only."),
                SettingNote("runtime-helpers", "Helpers", "Tap to pick the subscription models for helpers; UI-only."),
                SettingNote("runtime-delete", "Delete runtime data", "Removes the downloaded runtime after a confirmation; UI-only."),
            )),
        SettingsSectionGuide(SettingsSectionId.VOICE, "Voice",
            "TTS provider and voice, default assistant, watch pairing.",
            listOf(
                SettingNote("voice-open", "Voice", "Tap to choose the text-to-speech provider and voice; UI-only."),
                SettingNote("voice-assistant", "Default assistant", "Tap to make the agent the phone's default assistant; UI-only."),
                SettingNote("voice-watch", "Watch", "Tap to pair a Wear OS watch; UI-only."),
            )),
        SettingsSectionGuide(SettingsSectionId.BACKGROUND, "Background",
            "Reminders on time, stuck work, handoffs, wake-ups, next-step-only focus, wake word, habit week start, spoken alerts, morning summary, battery, quiet hours and after-meeting transcripts.",
            listOf(
                SettingNote("background-reliability", "Reminders on time", "Opens the checks that keep the phone from holding reminders back, the quiet-hours window and urgent mode, the Do Not Disturb answer and a test."),
                SettingNote("background-stuck", "Stuck work", "Opens the repair for a stuck focus, snooze, routine or helper."),
                SettingNote("background-handoffs", "Hand-offs", "Opens computer sign-in hand-offs; UI-only."),
                SettingNote("background-wakeups", "Wake-ups", "Lists the agent's scheduled wakes, permission checks and a test; a wake shows a full-screen notification until answered, and sound depends on the phone's mode (Total silence can mute it); UI-only."),
                SettingNote("background-next-only", "One step at a time", "Switch to show only the next step in lists."),
                SettingNote("background-wake-word", "Wake word", "Tap Wake word to open the wake-word sheet; this is UI-only."),
                SettingNote("background-week-start", "Week starts on", "Picks the first day of the week for habits; UI-only."),
                SettingNote("background-spoken", "Spoken alerts", "Switch to speak commitment marks and focus alerts aloud; both stay silent in quiet hours; UI-only."),
                SettingNote("background-morning", "Morning summary", "Switch the overnight brief on or off and tap its time to change when it posts (default 07:30); it only posts when a day plan exists; UI-only."),
                SettingNote("background-ux-helpers", "UX helpers", "UX helpers (on by default): resume strip, silent cleanup, idle compaction and draft/temp cleanup; turning it off does not affect notifications, reminders, Overnight, MorningSummary, InboxTriage or Replanner; UI-only, settings_status reads ux_helpers."),
                SettingNote("background-battery", "Battery: unrestricted", "Opens the battery setting; UI-only."),
            )),
        SettingsSectionGuide(SettingsSectionId.INBOX, "Inbox",
            "Notification inbox settings: auto-task, inbox retention days, muted apps, allowed apps; opens the Inbox section sheet. The inbox_mute and inbox_unmute tools mute and unmute an app's notifications; auto-task, retention and allowed apps are UI-only.",
            listOf(
                SettingNote("inbox-open", "Inbox", "Opens the inbox sheet: auto-task, retention, muted and allowed apps; UI-only except that inbox_mute and inbox_unmute can change muted apps."),
            )),
        SettingsSectionGuide(SettingsSectionId.PLACES, "Places",
            "Saved places and geofenced reminders; opens the Places screen.",
            listOf(
                SettingNote("places-open", "Places", "Opens the Places screen; the tools save places and fences."),
            )),
        SettingsSectionGuide(SettingsSectionId.AUTOMATION, "Automation",
            "Automation listener for other apps, allowed macros, media apps.",
            listOf(
                SettingNote("automation-open", "Automation from other apps", "Opens the listener and its token; UI-only."),
                SettingNote("macro-open", "Agent talks to your apps", "Opens the allowed macros and intents; UI-only."),
                SettingNote("media-open", "Media apps", "Picks the music and video apps playback uses; UI-only."),
            )),
        SettingsSectionGuide(SettingsSectionId.SCREEN, "Background screen",
            "Experimental background screen: off/on, setup/rules/blocked apps, recordings and learned apps.",
            listOf(
                SettingNote("screen-open", "Background screen", "Switch the background screen on or off and open its setup; UI-only."),
                SettingNote("screen-runs", "Recordings and learned apps", "Opens the recordings and learned apps of the background screen."),
            )),
        SettingsSectionGuide(SettingsSectionId.BROWSER, "Browser",
            "Isolated browser origins/sites the agent's browser uses and the optional encrypted checkout contact.",
            listOf(
                SettingNote("browser-open", "Sites that need advanced browser features", "Lists and edits the isolated origins; UI-only."),
                SettingNote("checkout-contact", "Checkout contact", "Opens the optional checkout name, address lines, city, state, postal code, country, email and phone form; stored encrypted on this phone through CheckoutContacts, never card fields, never logged, shown in prompts or passed as model arguments; used only for allowlisted non-secret checkout form fill; UI-only."),
            )),
        SettingsSectionGuide(SettingsSectionId.LINKED, "Linked devices",
            "Linked computers and servers; pairing and Agent Host.",
            listOf(
                SettingNote("linked-open", "Linked devices", "Opens pairing and the linked computers and servers; UI-only."),
            )),
        SettingsSectionGuide(SettingsSectionId.SERVER, "Server",
            "Optional personal server: connection, postal mail, library, sentinels, guardian, accounts/MCP, meetings, rooms, remote browser and vault. Server rows stay disabled until connected; local equivalents keep working; UI-only.",
            listOf(
                SettingNote("server-open", "Personal server", "Opens the server connection: sign in, create an account, devices, sign out and feature flags; optional FCM push wake stays off unless build properties configure it, with a 15-minute signed-in poll fallback cancelled on sign-out; UI-only."),
                SettingNote("server-mail", "Postal identity and mail", "Opens the agent's postal identity and mail threads on the personal server (assistant AI disclosure toggle, verified owners, daily limit); saving a mail attachment to the library requires an explicit confirmation sheet; disabled until a server is connected; UI-only."),
                SettingNote("server-library", "Personal library", "Opens library search, audio/PDF/photo/text save with a persisted offline outbox (atomic file, retry backoff, 401 pause, camera/picker, share origin), share and delete on the personal server; disabled until a server is connected; UI-only."),
                SettingNote("server-sentinels", "Topic sentinels", "Opens topic sentinels and cited evidence on the personal server, keeping the last synced topics/evidence in the local cache when offline; disabled until a server is connected; UI-only."),
                SettingNote("server-guardian", "Receipts and obligations", "Opens receipts, subscriptions with price history and obligations; manual entries stay encrypted on this phone; open local obligations schedule phone reminders, and open subscriptions/obligations show in Home renewals and needs-you cards; server lists need a connected server."),
                SettingNote("server-connections", "Accounts and MCP", "Opens OAuth connections and MCP clients and tokens on the personal server; disabled until a server is connected; UI-only."),
                SettingNote("server-meetings", "Meetings", "Opens meeting briefs, citations, minutes, consent-gated audio recording/picker upload and approval-only suggestions on the personal server; calendar events starting within 7 days mirror automatically via the hook; never joins or records calls; disabled until a server is connected; UI-only."),
                SettingNote("server-rooms", "Project rooms", "Opens project rooms with agents, roles, cost, pause/resume and cancel controls on the personal server; disabled until a server is connected; UI-only."),
                SettingNote("server-remote-browser", "Remote browser", "Opens persistent remote browser sessions with live JPEG stream, status/retry, approval-gated takeover/release, clamped gestures and keyboard input only with an active grant, disconnect on dispose and vault-flow note for secrets; per-site forget/revoke; disabled until a server is connected; UI-only."),
                SettingNote("server-vault", "Action vault", "Opens vault metadata and phone-only secure entries; secrets never appear in chat; local items work without a server. Vault fill, TOTP, payment requests, checkout start and manual purchase confirmation require platform BiometricPrompt + Keystore approval outside the model; checkout quotes come only from the captured active page, never model arguments; prompts and results stay secret-free."),
            )),
        SettingsSectionGuide(SettingsSectionId.AUTONOMY, "Autonomy and safety",
            "Policy rules, approvals and the kill switch stored on this phone and enforced offline; changes need the user. Experimental features: 8 toggles off by default and UI-only — Outbound MCP client, Loopback webhooks, Ask forms and key requests, Routine flows, Local CRM, Local vault autofill, Workflow DAG runner, Local mailbox channels.",
            listOf(
                SettingNote("autonomy-policy", "Autonomy policy", "Opens policy rules, caps, quiet hours, approval TTL and local approvals; stored on this phone; UI-only."),
                SettingNote("autonomy-approvals", "Local approvals", "Opens the local approvals list to approve or deny waiting actions; UI-only."),
                SettingNote("autonomy-pause", "Pause the agent", "Kill switch: stops new turns, routines and background work immediately; works offline; UI-only."),
            )),
        SettingsSectionGuide(SettingsSectionId.DATA, "Your data",
            "Recordings, clear chat, reset the app; destructive, UI-only.",
            listOf(
                SettingNote("data-recordings", "Recordings", "Opens the saved recordings; UI-only."),
                SettingNote("data-clear-chat", "Clear the conversation", "Clears the chat after a confirmation; UI-only."),
                SettingNote("data-reset", "Reset everything", "Reset erases local data after a confirmation; UI-only."),
            )),
    )

    fun section(id: SettingsSectionId): SettingsSectionGuide = sections.first { it.id == id }

    /** One compact bullet per section: wire name, title, summary and the row labels. */
    fun block(): String = sections.joinToString("\n") { s ->
        "- ${s.id.wire} (${s.title}): ${s.summary} Rows: ${s.settings.joinToString { it.label }}."
    } + "\nSettings has a search field to find a row; labels may be localized in the app."

    /** The opened section in full: its summary, one line per row and the search hint. */
    fun details(id: SettingsSectionId): String {
        val s = section(id)
        return buildString {
            append(s.summary)
            s.settings.forEach { append("\n- ${it.label} (${it.key}): ${it.effect}") }
            append("\nUse the search field in Settings to find a row; labels may be localized in the app.")
        }
    }
}
