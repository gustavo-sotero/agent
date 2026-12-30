package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.assist.AssistRole
import com.past9.phoneaos.data.ModelRoute
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.screen.Screens
import com.past9.phoneaos.system.AppLocale
import com.past9.phoneaos.system.TimeText
import com.past9.phoneaos.triggers.Wakes
import com.past9.phoneaos.wakeword.WakePhrase
import com.past9.phoneaos.wakeword.WakeWord
import com.past9.phoneaos.wear.WatchPairing
import org.json.JSONArray
import org.json.JSONObject

/**
 * The app's live configuration as one JSON snapshot, so a state question is answered from the phone instead of a
 * guess. Read-only, and nothing secret is in it: no API key, no auth token, no automation token, no macro webhook id
 * or tokenised URL.
 */
class SettingsStatusTool(private val context: Context) : Tool {
    override val spec = ToolSpec("settings_status",
        "Read the app's live non-secret configuration. Use before answering whether a setting is on or what is selected; never guess. Read-only.",
        schema(emptyList()))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val g = App.graph(context)
        val store = g.settings
        val s = store.state.value
        val wake = WakeWord.store(context).state.value
        val quietState = Wakes.state(context)
        val (start, end) = store.workHours()
        val apiKeyMode = s.mode == PowerMode.API_KEY
        val subMode = s.mode == PowerMode.SUBSCRIPTION
        val routes: Any = if (apiKeyMode) JSONObject().apply {
            ModelRoute.entries.forEach { r ->
                put(r.name, s.routes[r]?.let { "${it.provider.name}/${it.model}" } ?: JSONObject.NULL)
            }
        } else JSONObject.NULL
        val screenOn = runCatching { Screens.on(context) }.onFailure { android.util.Log.w("SettingsStatus", "screen enabled unavailable", it) }.getOrDefault(false)
        val stopped = if (screenOn) runCatching { Screens.session(context).state.value?.stopped }.onFailure { android.util.Log.w("SettingsStatus", "screen session unavailable", it) }.getOrNull() else null
        val screenState = when {
            !screenOn -> "off"
            stopped == true -> "stopped"
            else -> "on"
        }
        val runtimeInfo = runCatching { g.subRuntime().info() }.onFailure { android.util.Log.w("SettingsStatus", "runtime info unavailable", it) }.getOrNull()
        val installedBytes = runtimeInfo?.installedBytes ?: 0L
        val installed = installedBytes > 0L
        val assistantDefault = runCatching { AssistRole.held(context) }.onFailure { android.util.Log.w("SettingsStatus", "assistant role unavailable", it) }.getOrDefault(false)
        val watchPaired = runCatching { WatchPairing.bound(g) != null }.onFailure { android.util.Log.w("SettingsStatus", "watch pairing unavailable", it) }.getOrDefault(false)
        val automationRunning = runCatching { g.automation.running }.onFailure { android.util.Log.w("SettingsStatus", "automation state unavailable", it) }.getOrDefault(false)
        val serverLink = runCatching { com.past9.phoneaos.server.ServerLink(store) }.getOrNull()
        val policyStore = runCatching { com.past9.phoneaos.policy.PolicyStore(store) }.getOrNull()
        val policyDoc = policyStore?.document()
        val pendingApprovals = runCatching { com.past9.phoneaos.policy.ApprovalStore(store).list("pending").size }.getOrDefault(0)
        return JSONObject()
            .put("power", JSONObject()
                .put("mode", s.mode.name)
                .put("provider", if (apiKeyMode) s.provider.name else JSONObject.NULL)
                .put("model", when {
                    subMode -> s.subModel
                    apiKeyMode -> s.model
                    else -> JSONObject.NULL
                })
                .put("helper_model", when {
                    subMode -> s.subHelperModel
                    apiKeyMode -> s.helperModel
                    else -> JSONObject.NULL
                })
                .put("has_key", s.hasKey)
                .put("subscription", if (subMode) s.subKind.label else JSONObject.NULL))
            .put("routes", routes)
            .put("identity", JSONObject()
                .put("user_name", s.userName)
                .put("agent_name", s.agentName)
                .put("accent", s.accent)
                .put("mascot", s.mascot)
                .put("language", AppLocale.current(context)))
            .put("work_hours", TimeText.range(start, end))
            .put("prep_minutes", store.prepMinutes())
            .put("travel_minutes", store.travelMinutes())
            .put("spoken_alerts", store.speakAlerts())
            .put("ux_helpers", store.uxHelpers())
            .put("morning_summary", store.morningSummary())
            .put("morning_summary_at", TimeText.clock(store.morningSummaryAt()))
            .put("next_only", store.focusNextOnly())
            .put("habit_week_start", store.habitWeekStart().value)
            .put("wake_word", JSONObject()
                .put("enabled", wake.enabled)
                .put("phrase", WakePhrase.current(wake.customPhrase, s.agentName))
                .put("paused", wake.userPaused))
            .put("background_screen", JSONObject().put("enabled", screenOn))
            .put("quiet_hours", quietState.hours.toString())
            .put("quiet_mode", quietState.mode.wire)
            .put("after_meeting", Wakes.afterMeeting(context))
            .put("voice", JSONObject()
                .put("tts_provider", s.ttsProvider)
                .put("tts_voice", s.ttsVoice)
                .put("live_enabled", s.liveEnabled)
                .put("auto_play_earphones", s.autoPlayEarphones)
                .put("speak_replies", s.speakReplies))
            .put("assistant", JSONObject().put("is_default", assistantDefault))
            .put("watch", JSONObject().put("paired", watchPaired))
            .put("runtime", JSONObject()
                .put("installed", installed)
                .put("installed_bytes", installedBytes)
                .put("kind", if (subMode || installed) s.subKind.label else JSONObject.NULL))
            .put("inbox_retention_days", store.inboxRetentionDays())
            .put("inbox_auto_task", store.inboxAutoTask())
            .put("inbox_muted", JSONArray(store.inboxMuted().sorted()))
            .put("inbox_allowed_apps", JSONArray(s.notifApps.sorted()))
            .put("chat_retention_days", store.chatRetentionDays())
            .put("automation", JSONObject()
                .put("allowed", store.automationAllowed())
                .put("allowed_macros", JSONArray(store.macroAllowlist()))
                .put("allowed_intents", JSONArray().apply {
                    store.intentSettings.intentAllowlist().forEach { p ->
                        put(JSONObject().put("action", p.action).put("pkg", p.pkg))
                    }
                })
                .put("running", automationRunning)
                .put("webhook_on", store.macroWebhookOn()))
            .put("media_apps", JSONObject()
                .put("video", store.mediaDefault(true) ?: JSONObject.NULL)
                .put("music", store.mediaDefault(false) ?: JSONObject.NULL))
            .put("browser_profiles", JSONArray(s.browserProfiles))
            .put("isolated_origins", JSONArray(store.isolatedOrigins()))
            .put("screen", JSONObject()
                .put("enabled", screenOn)
                .put("state", screenState))
            .put("server", JSONObject()
                .put("configured", serverLink?.configured == true)
                .put("address", serverLink?.url ?: JSONObject.NULL)
                .put("flags", JSONObject().apply {
                    listOf("remote_browser", "connections", "meetings", "rooms").forEach { name -> put(name, serverLink?.flag(name) == true) }
                }))
            .put("autonomy", JSONObject()
                .put("paused", policyStore?.paused("global") == true)
                .put("policy_version", policyDoc?.version ?: 0)
                .put("rules", policyDoc?.rules?.size ?: 0)
                .put("pending_approvals", pendingApprovals))
            .toString()
    }
}
