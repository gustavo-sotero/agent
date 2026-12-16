package com.past9.phoneaos.tools

import android.content.Context
import android.content.Intent
import com.past9.phoneaos.App
import com.past9.phoneaos.MainActivity
import com.past9.phoneaos.agent.SettingsGuide
import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.ui.screens.SettingsCatalog
import com.past9.phoneaos.ui.screens.settingsSectionTitle
import org.json.JSONObject

/**
 * Opens the app's own Settings at one section. It never changes a setting: the model explains the section and, when
 * the user wants to change something only the UI can change, this takes them to the section header. A section that
 * is hidden in the current mode is never reported as opened.
 */
class OpenSettingsTool(private val context: Context) : Tool {
    override val spec = ToolSpec("open_settings",
        "Open this app's Settings and scroll to one section's header. This only opens a screen; it never changes a setting. Use when the user asks how to change something or where a setting lives. Sections: ${SettingsSectionId.entries.joinToString { it.wire }}.",
        schema(listOf("section"),
            "section" to enumOf("Settings section", *SettingsSectionId.entries.map { it.wire }.toTypedArray())))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = SettingsSectionId.fromWire(input.optString("section"))
            ?: return "Not opened: section must be one of ${SettingsSectionId.entries.joinToString { it.wire }}."
        val g = App.graph(context)
        val s = g.settings.state.value
        val installedBytes = runCatching { g.subRuntime().info().installedBytes }.getOrDefault(0L)
        val title = settingsSectionTitle(context, id, s.subKind)
        if (!SettingsCatalog.sectionVisible(id, s, installedBytes)) {
            val reason = when (id) {
                SettingsSectionId.ROUTING -> "Routing is shown only with an API key"
                SettingsSectionId.RUNTIME -> "Runtime is shown with a subscription or an installed runtime"
                else -> "This section is hidden in the current setup"
            }
            return "Not opened: $title is not shown in the current setup ($reason). Change the mode in Settings (UI-only)."
        }
        val intent = Intent(context, MainActivity::class.java)
            .putExtra("open", "settings")
            .putExtra("settings_section", id.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return runCatching { context.startActivity(intent) }.fold(
            onSuccess = {
                val guide = SettingsGuide.section(id)
                val screensOn = runCatching { com.past9.phoneaos.screen.Screens.on(context) }.getOrDefault(false)
                val rows = guide.settings
                    .filter { note -> SettingsCatalog.rowVisible(note.key, s, installedBytes, screensOn) }
                    .joinToString("\n") { note ->
                        val label = SettingsCatalog.rowTitle(context, note.key, s) ?: note.label
                        "- $label (${note.key}): ${note.effect}"
                    }
                "Opened Settings at $title (${id.wire}), scrolled to the section header. Use the search field to find a row; the agent cannot change this setting.\n${guide.summary}\n$rows\nLabels may differ by language; the key in parentheses is stable."
            },
            onFailure = { "Could not open Settings: ${it.message ?: "could not start the screen"}" },
        )
    }
}
