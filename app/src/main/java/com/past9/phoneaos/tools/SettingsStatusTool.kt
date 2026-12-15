package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.data.ModelRoute
import com.past9.phoneaos.screen.Screens
import com.past9.phoneaos.system.AppLocale
import com.past9.phoneaos.system.TimeText
import com.past9.phoneaos.triggers.Wakes
import com.past9.phoneaos.wakeword.WakePhrase
import com.past9.phoneaos.wakeword.WakeWord
import org.json.JSONObject

/**
 * The app's live configuration as one JSON snapshot, so a state question is answered from the phone instead of a
 * guess. Read-only, and nothing secret is in it: no API key, no auth token, no automation token.
 */
class SettingsStatusTool(private val context: Context) : Tool {
    override val spec = ToolSpec("settings_status",
        "Read the app's live non-secret configuration. Use before answering whether a setting is on or what is selected; never guess. Read-only.",
        schema(emptyList()))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val store = App.graph(context).settings
        val s = store.state.value
        val wake = WakeWord.store(context).state.value
        val quietState = Wakes.state(context)
        val (start, end) = store.workHours()
        return JSONObject()
            .put("power", JSONObject()
                .put("mode", s.mode.name)
                .put("provider", s.provider.name)
                .put("model", s.model)
                .put("helper_model", s.helperModel)
                .put("has_key", s.hasKey)
                .put("subscription", if (s.mode == com.past9.phoneaos.data.PowerMode.SUBSCRIPTION) s.subKind.name else JSONObject.NULL))
            .put("routes", JSONObject().apply {
                ModelRoute.entries.forEach { r -> put(r.name, store.state.value.routes[r]?.let { "${it.provider.name}/${it.model}" } ?: JSONObject.NULL) }
            })
            .put("identity", JSONObject()
                .put("user_name", s.userName)
                .put("agent_name", s.agentName)
                .put("accent", s.accent)
                .put("mascot", s.mascot)
                .put("language", AppLocale.current(context)))
            .put("work_hours", TimeText.range(start, end))
            .put("prep_minutes", store.prepMinutes())
            .put("travel_minutes", store.travelMinutes())
            .put("wake_word", JSONObject()
                .put("enabled", wake.enabled)
                .put("phrase", WakePhrase.current(wake.customPhrase, s.agentName))
                .put("paused", wake.userPaused))
            .put("background_screen", JSONObject().put("enabled", Screens.on(context)))
            .put("quiet_hours", quietState.hours.toString())
            .put("quiet_mode", quietState.mode.wire)
            .put("after_meeting", Wakes.afterMeeting(context))
            .put("inbox_retention_days", store.inboxRetentionDays())
            .put("chat_retention_days", store.chatRetentionDays())
            .put("browser_profiles", org.json.JSONArray(s.browserProfiles))
            .put("isolated_origins", org.json.JSONArray(store.isolatedOrigins()))
            .put("automation", JSONObject()
                .put("allowed", store.automationAllowed())
                .put("allowed_macros", org.json.JSONArray(store.macroAllowlist()))
                .put("allowed_intents", org.json.JSONArray().apply {
                    store.intentSettings.intentAllowlist().forEach { p ->
                        put(JSONObject().put("action", p.action).put("pkg", p.pkg))
                    }
                }))
            .toString()
    }
}
