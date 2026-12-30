package com.past9.phoneaos.ui.screens

import android.content.Context
import androidx.annotation.StringRes
import com.past9.phoneaos.R
import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.SubKind
import com.past9.phoneaos.system.AppLocale

/**
 * One metadata contract for Settings visibility and localized row labels, shared by SettingsScreen,
 * SettingsGuide tests and OpenSettingsTool. Keys and section wire values stay stable; only the
 * visibility rules and label resource ids live here.
 */
object SettingsCatalog {
    fun sectionVisible(id: SettingsSectionId, s: AgentSettings, installedBytes: Long): Boolean = when (id) {
        SettingsSectionId.ROUTING -> s.mode == PowerMode.API_KEY
        SettingsSectionId.RUNTIME -> s.mode == PowerMode.SUBSCRIPTION || installedBytes > 0
        else -> true
    }

    fun rowVisible(key: String, s: AgentSettings, installedBytes: Long, screensOn: Boolean): Boolean = when {
        key.startsWith("routing-") -> s.mode == PowerMode.API_KEY
        key in setOf("power-provider", "power-model", "power-helpers", "power-change-key") -> s.mode == PowerMode.API_KEY
        key == "runtime-open" -> s.mode == PowerMode.SUBSCRIPTION || installedBytes > 0
        key in setOf("runtime-model", "runtime-helpers") -> s.mode == PowerMode.SUBSCRIPTION
        key == "runtime-delete" -> installedBytes > 0
        key == "screen-runs" -> screensOn
        else -> true
    }

    /** Localized title resource for each of the 43 Settings rows (some are formatted with the settings values). */
    @StringRes
    fun rowTitleRes(key: String): Int? = when (key) {
        "you-name" -> R.string.settings_your_name
        "you-agent-name" -> R.string.settings_agent_name
        "you-pin-home" -> R.string.settings_pin_home
        "you-style" -> R.string.settings_style
        "you-language" -> R.string.settings_language
        "power-api-key" -> R.string.settings_api_key
        "power-subscription" -> R.string.settings_subscription
        "power-provider" -> R.string.settings_provider
        "power-model" -> R.string.settings_model
        "power-helpers" -> R.string.settings_helpers
        "power-change-key" -> R.string.settings_change_key
        "routing-chat" -> R.string.ui_nav_chat
        "routing-routine" -> R.string.ui_nav_routines
        "routing-watcher" -> R.string.routing_watchers
        "runtime-open" -> R.string.settings_runtime
        "runtime-model" -> R.string.settings_model
        "runtime-helpers" -> R.string.settings_helpers
        "runtime-delete" -> R.string.settings_delete_runtime
        "voice-open" -> R.string.settings_voice
        "voice-assistant" -> R.string.settings_default_assistant
        "voice-watch" -> R.string.watch_pair_title
        "background-reliability" -> R.string.settings_reminders_on_time
        "background-stuck" -> R.string.stuck_title
        "background-handoffs" -> R.string.settings_handoffs
        "background-wakeups" -> R.string.settings_wakeups
        "background-next-only" -> R.string.settings_focus_next_only
        "background-wake-word" -> R.string.settings_wake_word
        "background-week-start" -> R.string.settings_habit_week_start
        "background-spoken" -> R.string.settings_spoken_alerts
        "background-morning" -> R.string.settings_morning_summary
        "background-ux-helpers" -> R.string.settings_ux_helpers
        "background-battery" -> R.string.settings_battery
        "inbox-open" -> R.string.inbox_title
        "places-open" -> R.string.places_title
        "automation-open" -> R.string.settings_automation_title
        "macro-open" -> R.string.settings_macro_title
        "media-open" -> R.string.settings_media_apps
        "screen-open" -> R.string.settings_bg_screen
        "screen-runs" -> R.string.settings_bg_screen_runs
        "browser-open" -> R.string.settings_browser_sites
        "checkout-contact" -> R.string.settings_checkout_contact_title
        "linked-open" -> R.string.settings_linked
        "server-open" -> R.string.settings_server_open_title
        "server-mail" -> R.string.settings_server_mail_title
        "server-library" -> R.string.settings_server_library_title
        "server-sentinels" -> R.string.settings_server_sentinels_title
        "server-guardian" -> R.string.settings_server_guardian_title
        "server-connections" -> R.string.settings_server_connections_title
        "server-meetings" -> R.string.settings_server_meetings_title
        "server-rooms" -> R.string.settings_server_rooms_title
        "server-remote-browser" -> R.string.settings_server_remote_browser_title
        "server-vault" -> R.string.settings_server_vault_title
        "autonomy-policy" -> R.string.settings_autonomy_policy_title
        "autonomy-approvals" -> R.string.settings_autonomy_approvals_title
        "autonomy-pause" -> R.string.settings_autonomy_pause_title
        "data-recordings" -> R.string.settings_recordings
        "data-clear-chat" -> R.string.settings_clear_chat
        "data-reset" -> R.string.settings_reset
        else -> null
    }

    /** The canonical English label for [key] (from SettingsGuide, the single prompt source). */
    fun canonicalLabel(key: String): String? =
        com.past9.phoneaos.agent.SettingsGuide.sections.asSequence()
            .flatMap { it.settings.asSequence() }
            .firstOrNull { it.key == key }?.label

    /** The localized row title the user reads in Settings, or null for an unknown key. */
    fun rowTitle(context: Context, key: String, s: AgentSettings, subKind: SubKind = s.subKind): String? {
        val c = AppLocale.wrap(context)
        val res = rowTitleRes(key) ?: return null
        return when (key) {
            "you-pin-home" -> c.getString(res, s.agentName)
            "runtime-open" -> c.getString(res, subKind.label)
            else -> c.getString(res)
        }
    }
}
