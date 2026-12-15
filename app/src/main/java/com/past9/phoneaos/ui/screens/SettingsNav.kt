package com.past9.phoneaos.ui.screens

import com.past9.phoneaos.agent.SettingsSectionId
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * A section to open, from open_settings or a launch intent, held until the Settings screen has scrolled to it. One
 * shot: the screen clears it, so a rotation never scrolls again or reopens a section the user has left.
 */
object SettingsNav {
    val pending = MutableStateFlow<SettingsSectionId?>(null)
}
