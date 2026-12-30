package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.ChatRetention
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.screen.Screens
import com.past9.phoneaos.tools.SettingsStatusTool
import com.past9.phoneaos.wakeword.WakeWord
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalTime

/** settings_status tells the model what is actually set, and never leaks a secret into the transcript. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsStatusToolTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store get() = App.graph(ctx).settings
    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        store.setMode(PowerMode.API_KEY)
        store.setProvider(Provider.ANTHROPIC)
        store.setApiKey(Provider.ANTHROPIC, "sk-status-secret")
        store.setUserName("Sam")
        store.setExtra("prep_minutes", null)
        store.setExtra("travel_minutes", null)
    }

    @After fun tearDown() {
        store.setExtra("work_hours", null)
        store.setPrepMinutes(20)
        store.setTravelMinutes(25)
        store.setInboxRetentionDays(30)
        store.setChatRetentionDays(ChatRetention.DEFAULT_DAYS)
        store.removeBrowserProfile("Work")
        store.removeIsolatedOrigin("https://example.com")
        store.setMacroAllowlistText("")
        store.setIntentAllowlistText("")
        store.setAutomationAllowed(false)
        store.setExtra(Screens.ON, "0")
        store.setExtra("quiet_hours", null)
        store.setExtra("quiet_mode", null)
        store.setExtra("morning_summary", null)
        store.setExtra("morning_summary_at", null)
        store.setExtra("focus_next_only", null)
        store.setExtra("speak_countdown", null)
        store.setExtra("speak_focus", null)
        store.setExtra("habit_week_start", null)
        store.setExtra("inbox_auto_task", null)
        store.setExtra("inbox_muted", null)
        store.setExtra("macro_webhook_on", null)
        store.setExtra("media_default_video", null)
        store.setExtra("media_default_music", null)
        store.setExtra("macro_webhook_id", null)
        store.setInboxMuted(emptySet())
        store.setMode(PowerMode.API_KEY)
        store.setSubModel("")
        store.setSubHelperModel("")
        store.setTts("system", "")
        store.setLive(false)
        store.setAutoPlayEarphones(true)
        store.setSpeakReplies(false)
        store.setNotifApp("com.chat", false)
        val wake = WakeWord.store(ctx)
        wake.setEnabled(false)
        wake.setPhrase("")
        wake.setUserPaused(false)
    }

    private fun json() = runBlocking { JSONObject(SettingsStatusTool(ctx).run(JSONObject(), toolCtx)) }

    private fun org.json.JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    @Test fun reportsTheQuietModeAndHours() {
        store.setExtra("quiet_hours", "23:00-07:00")
        store.setExtra("quiet_mode", "all")
        val j = json()
        assertEquals("23:00-07:00", j.getString("quiet_hours"))
        assertEquals("all", j.getString("quiet_mode"))
    }

    @Test fun reportsThePowerShapeWithoutTheKey() {
        val out = runBlocking { SettingsStatusTool(ctx).run(JSONObject(), toolCtx) }
        assertFalse("the API key must never reach the transcript", "sk-status-secret" in out)
        val token = store.automationToken()
        assertFalse("the automation token must never reach the transcript", token in out)
        assertFalse("no token field or value may appear", out.lowercase().contains("token"))
        val j = JSONObject(out).getJSONObject("power")
        assertEquals("API_KEY", j.getString("mode"))
        assertTrue(j.getBoolean("has_key"))
        assertFalse(j.getString("model").isBlank())
        assertEquals(JSONObject.NULL, j.get("subscription"))
    }

    @Test fun reportsRoutesAsNullOrProviderModelPairs() {
        store.setRoute(com.past9.phoneaos.data.ModelRoute.CHAT, Provider.OPENAI, "gpt-5")
        val routes = json().getJSONObject("routes")
        assertEquals("OPENAI/gpt-5", routes.getString("CHAT"))
        assertEquals(JSONObject.NULL, routes.get("ROUTINE"))
        assertTrue(routes.has("WATCHER"))
    }

    @Test fun apiKeyPowerReportsExactProviderModelsAndIdentityShape() {
        store.setModel("api-main-model")
        store.setHelperModel("api-helper-model")
        val j = json()
        val power = j.getJSONObject("power")
        assertEquals("ANTHROPIC", power.getString("provider"))
        assertEquals("api-main-model", power.getString("model"))
        assertEquals("api-helper-model", power.getString("helper_model"))
        assertEquals(JSONObject.NULL, power.get("subscription"))
        val id = j.getJSONObject("identity")
        listOf("user_name", "agent_name", "accent", "mascot", "language").forEach { assertTrue("identity.$it missing", id.has(it)) }
        assertEquals(store.state.value.agentName, id.getString("agent_name"))
        assertEquals(store.state.value.accent, id.getString("accent"))
        assertEquals(store.state.value.mascot, id.getString("mascot"))
        assertEquals(com.past9.phoneaos.system.AppLocale.current(ctx), id.getString("language"))
        val runtime = j.getJSONObject("runtime")
        assertTrue(runtime.getLong("installed_bytes") >= 0L)
        assertEquals(runtime.getLong("installed_bytes") > 0L, runtime.getBoolean("installed"))
        assertTrue(j.getJSONObject("assistant").getBoolean("is_default") == com.past9.phoneaos.assist.AssistRole.held(ctx))
        assertTrue(j.getJSONObject("watch").getBoolean("paired") == (com.past9.phoneaos.wear.WatchPairing.bound(App.graph(ctx)) != null))
        assertEquals(App.graph(ctx).automation.running, j.getJSONObject("automation").getBoolean("running"))
        assertFalse(j.getJSONObject("background_screen").getBoolean("enabled"))
        assertEquals("off", j.getJSONObject("screen").getString("state"))
    }

    @Test fun reportsEveryFixedGroup() {
        val j = json()
        listOf("power", "routes", "identity", "work_hours", "prep_minutes", "travel_minutes", "wake_word",
            "background_screen", "quiet_hours", "after_meeting", "inbox_retention_days", "chat_retention_days",
            "browser_profiles", "isolated_origins", "automation").forEach {
            assertTrue("missing $it", j.has(it))
        }
        assertEquals("Sam", j.getJSONObject("identity").getString("user_name"))
        assertEquals(20, j.getInt("prep_minutes"))
        assertEquals(25, j.getInt("travel_minutes"))
        assertTrue(j.getJSONObject("automation").has("allowed_intents"))
    }

    @Test fun reportsSeededLiveStateAndReflectsChanges() {
        store.setWorkHours(LocalTime.of(8, 15), LocalTime.of(16, 45))
        store.setPrepMinutes(15)
        store.setTravelMinutes(35)
        store.setInboxRetentionDays(7)
        store.setChatRetentionDays(14)
        store.addBrowserProfile("Work")
        store.addIsolatedOriginTyped("https://example.com")
        store.setMacroAllowlistText("Flashlight")
        store.setIntentAllowlistText("android.intent.action.VIEW | com.example")
        store.setAutomationAllowed(true)
        store.setExtra(Screens.ON, "1")
        val wake = WakeWord.store(ctx)
        wake.setEnabled(true)
        wake.setPhrase("hey nova")
        wake.setUserPaused(true)
        store.setUserName("Riley")

        val j = json()
        assertTrue("Work" in j.getJSONArray("browser_profiles").strings())
        assertTrue("https://example.com" in j.getJSONArray("isolated_origins").strings())
        assertEquals("08:15-16:45", j.getString("work_hours"))
        assertEquals(15, j.getInt("prep_minutes"))
        assertEquals(35, j.getInt("travel_minutes"))
        assertEquals(7, j.getInt("inbox_retention_days"))
        assertEquals(14, j.getInt("chat_retention_days"))
        val word = j.getJSONObject("wake_word")
        assertTrue(word.getBoolean("enabled"))
        assertEquals("hey nova", word.getString("phrase"))
        assertTrue(word.getBoolean("paused"))
        assertTrue(j.getJSONObject("background_screen").getBoolean("enabled"))
        assertTrue(j.getString("quiet_hours").isNotBlank())
        assertTrue(j.has("after_meeting"))
        assertEquals("Riley", j.getJSONObject("identity").getString("user_name"))
        assertTrue(j.getJSONObject("automation").getBoolean("allowed"))
        assertTrue("Flashlight" in j.getJSONObject("automation").getJSONArray("allowed_macros").strings())
        val intents = j.getJSONObject("automation").getJSONArray("allowed_intents")
        assertEquals(1, intents.length())
        assertEquals("android.intent.action.VIEW", intents.getJSONObject(0).getString("action"))
        assertEquals("com.example", intents.getJSONObject(0).getString("pkg"))

        store.setWorkHours(LocalTime.of(9, 0), LocalTime.of(17, 0))
        store.setUserName("Morgan")
        val next = json()
        assertEquals("09:00-17:00", next.getString("work_hours"))
        assertEquals("Morgan", next.getJSONObject("identity").getString("user_name"))
    }

    @Test fun subscriptionUsesSubModelsAndDoesNotReportRoutes() {
        store.setModel("api-main-model")
        store.setHelperModel("api-helper-model")
        store.setSubKind(com.past9.phoneaos.data.SubKind.CLAUDE)
        store.setSubModel("sub-main-model")
        store.setSubHelperModel("sub-helper-model")
        store.setMode(PowerMode.SUBSCRIPTION)
        val j = json()
        assertEquals("SUBSCRIPTION", j.getJSONObject("power").getString("mode"))
        assertEquals("sub-main-model", j.getJSONObject("power").getString("model"))
        assertEquals("sub-helper-model", j.getJSONObject("power").getString("helper_model"))
        assertEquals("Claude", j.getJSONObject("power").getString("subscription"))
        assertEquals("Claude", j.getJSONObject("runtime").getString("kind"))
        assertEquals(JSONObject.NULL, j.get("routes"))
        store.setMode(PowerMode.NONE)
        val none = json()
        assertEquals(JSONObject.NULL, none.get("routes"))
        val nonePower = none.getJSONObject("power")
        assertEquals("NONE", nonePower.getString("mode"))
        assertEquals(JSONObject.NULL, nonePower.get("provider"))
        assertEquals(JSONObject.NULL, nonePower.get("model"))
        assertEquals(JSONObject.NULL, nonePower.get("helper_model"))
        assertEquals(JSONObject.NULL, nonePower.get("subscription"))
    }

    @Test fun reportsNewLiveFieldsAndNeverLeaksSecretSentinels() {
        store.setSpeakAlerts(true)
        store.setMorningSummary(true)
        store.setMorningSummaryAt(LocalTime.of(6, 45))
        store.setFocusNextOnly(true)
        store.setHabitWeekStart(java.time.DayOfWeek.FRIDAY)
        store.setTts("gemini", "Puck")
        store.setLive(true)
        store.setAutoPlayEarphones(false)
        store.setSpeakReplies(true)
        store.setInboxAutoTask(true)
        store.setInboxMuted(setOf("com.bank"))
        store.setNotifApp("com.chat", true)
        store.setMacroWebhookOn(true)
        store.setMacroWebhookId("webhook-secret-id")
        store.setMediaDefault(true, "com.video")
        store.setMediaDefault(false, "com.music")
        val out = runBlocking { SettingsStatusTool(ctx).run(JSONObject(), toolCtx) }
        val j = JSONObject(out)
        assertTrue(j.getBoolean("spoken_alerts"))
        assertTrue(j.getBoolean("morning_summary"))
        assertEquals("06:45", j.getString("morning_summary_at"))
        assertTrue(j.getBoolean("next_only"))
        assertEquals(5, j.getInt("habit_week_start"))
        val voice = j.getJSONObject("voice")
        assertEquals("gemini", voice.getString("tts_provider"))
        assertEquals("Puck", voice.getString("tts_voice"))
        assertTrue(voice.getBoolean("live_enabled"))
        assertFalse(voice.getBoolean("auto_play_earphones"))
        assertTrue(voice.getBoolean("speak_replies"))
        assertTrue(j.has("assistant"))
        assertTrue(j.has("watch"))
        assertTrue(j.getJSONObject("runtime").has("installed"))
        assertTrue(j.getJSONObject("runtime").has("installed_bytes"))
        assertTrue(j.has("runtime"))
        assertTrue(j.getBoolean("inbox_auto_task"))
        assertTrue("com.bank" in j.getJSONArray("inbox_muted").strings())
        assertTrue("com.chat" in j.getJSONArray("inbox_allowed_apps").strings())
        assertTrue(j.getJSONObject("automation").getBoolean("webhook_on"))
        assertTrue(j.getJSONObject("automation").has("running"))
        assertEquals("com.video", j.getJSONObject("media_apps").getString("video"))
        assertEquals("com.music", j.getJSONObject("media_apps").getString("music"))
        assertTrue(j.getJSONObject("screen").has("state"))
        listOf("sk-status-secret", store.automationToken(), "webhook-secret-id").forEach { secret ->
            assertFalse("secret leaked: $secret", secret.isNotEmpty() && secret in out)
        }
        assertFalse("token field or value leaked", out.lowercase().contains("token"))
        assertFalse("webhook id field leaked", out.contains("webhook_id"))
    }

    @Test fun everySettingsRowIsMappedToStatusOrDocumentedAsActionOnly() {
        val actionOnly = setOf(
            "you-pin-home", "you-style", "power-api-key", "power-subscription", "power-provider", "power-model",
            "power-helpers", "power-change-key", "routing-chat", "routing-routine", "routing-watcher",
            "runtime-open", "runtime-model", "runtime-helpers", "runtime-delete", "voice-open", "voice-assistant",
            "voice-watch", "background-reliability", "background-stuck", "background-handoffs", "background-wakeups",
            "background-battery", "inbox-open", "places-open", "automation-open", "macro-open", "media-open",
            "screen-open", "browser-open", "linked-open", "data-recordings", "data-clear-chat", "data-reset",
            "server-mail", "server-library", "server-sentinels", "server-guardian", "server-connections", "server-vault",
            "server-meetings", "server-rooms", "server-remote-browser",
            "autonomy-policy", "autonomy-approvals", "checkout-contact",
        )
        // Every row is either represented by a status field or is genuinely an action-only/navigation row.
        val statused = mapOf(
            "you-name" to "identity.user_name", "you-agent-name" to "identity.agent_name", "you-language" to "identity.language",
            "background-next-only" to "next_only", "background-wake-word" to "wake_word", "background-week-start" to "habit_week_start",
            "background-spoken" to "spoken_alerts", "background-morning" to "morning_summary", "background-ux-helpers" to "ux_helpers", "screen-runs" to "screen",
            "server-open" to "server", "autonomy-pause" to "autonomy",
        )
        val j = json()
        statused.forEach { (key, path) ->
            val root = path.substringBefore('.')
            assertTrue("status field for $key missing", j.has(root))
            if (path.contains('.')) assertTrue("nested status field for $key missing", j.getJSONObject(root).has(path.substringAfter('.')))
        }
        val guideKeys = com.past9.phoneaos.agent.SettingsGuide.sections.flatMap { s -> s.settings.map { it.key } }
        val unmapped = guideKeys.filter { it !in statused && it !in actionOnly }
        assertTrue("Settings rows neither in status nor listed action-only: $unmapped", unmapped.isEmpty())
    }
}
