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
import com.past9.phoneaos.ui.screens.settingsSectionTitle
import org.json.JSONObject

/**
 * Opens the app's own Settings at one section. It never changes a setting: the model explains the section and, when
 * the user wants to change something only the UI can change, this takes them to the row.
 */
class OpenSettingsTool(private val context: Context) : Tool {
    override val spec = ToolSpec("open_settings",
        "Open this app's Settings and scroll to one section. This only opens a screen; it never changes a setting. Use when the user asks how to change something or where a setting lives. Sections: ${SettingsSectionId.entries.joinToString { it.wire }}.",
        schema(listOf("section"),
            "section" to enumOf("Settings section", *SettingsSectionId.entries.map { it.wire }.toTypedArray())))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = SettingsSectionId.fromWire(input.optString("section"))
            ?: return "Not opened: section must be one of ${SettingsSectionId.entries.joinToString { it.wire }}."
        val intent = Intent(context, MainActivity::class.java)
            .putExtra("open", "settings")
            .putExtra("settings_section", id.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return runCatching { context.startActivity(intent) }.fold(
            onSuccess = {
                val title = settingsSectionTitle(context, id, App.graph(context).settings.state.value.subKind)
                "Opened Settings at $title (${id.wire}).\n${SettingsGuide.details(id)}"
            },
            onFailure = { "Could not open Settings: ${it.message ?: "could not start the screen"}" },
        )
    }
}
