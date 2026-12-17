package com.past9.phoneaos.ui.screens

import android.content.Context
import com.past9.phoneaos.R
import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.data.SubKind
import com.past9.phoneaos.system.AppLocale

/**
 * The section title the user will actually read, in the app's own language. The prompt stays English; this is what
 * open_settings reports once it has opened the section.
 */
fun settingsSectionTitle(context: Context, id: SettingsSectionId, subKind: SubKind): String {
    val c = AppLocale.wrap(context)
    return c.getString(when (id) {
        SettingsSectionId.YOU -> R.string.settings_you
        SettingsSectionId.POWER -> R.string.settings_power
        SettingsSectionId.ROUTING -> R.string.routing_title
        SettingsSectionId.RUNTIME -> R.string.settings_runtime
        SettingsSectionId.VOICE -> R.string.settings_voice
        SettingsSectionId.BACKGROUND -> R.string.settings_background
        SettingsSectionId.INBOX -> R.string.inbox_title
        SettingsSectionId.PLACES -> R.string.places_title
        SettingsSectionId.AUTOMATION -> R.string.settings_automation
        SettingsSectionId.SCREEN -> R.string.settings_bg_screen
        SettingsSectionId.BROWSER -> R.string.settings_browser
        SettingsSectionId.LINKED -> R.string.settings_linked
        SettingsSectionId.SERVER -> R.string.settings_server
        SettingsSectionId.AUTONOMY -> R.string.settings_autonomy
        SettingsSectionId.DATA -> R.string.settings_data
    }, subKind.label)
}
