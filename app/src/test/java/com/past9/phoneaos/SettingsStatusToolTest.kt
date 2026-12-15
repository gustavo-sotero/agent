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
}
