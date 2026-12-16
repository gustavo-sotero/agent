package com.past9.phoneaos

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.SettingsGuide
import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.system.LaunchIntent
import com.past9.phoneaos.tools.OpenSettingsTool
import com.past9.phoneaos.ui.screens.settingsSectionTitle
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** open_settings opens the one screen and never pretends it changed a setting. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenSettingsToolTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private fun apiKeyMode() {
        val store = App.graph(ctx).settings
        store.setMode(com.past9.phoneaos.data.PowerMode.API_KEY)
        store.setApiKey(com.past9.phoneaos.data.Provider.ANTHROPIC, "sk-open-test")
    }

    @Test fun opensMainActivityAtTheSectionAndReportsItsLocalizedRows() = runBlocking {
        apiKeyMode()
        val out = OpenSettingsTool(ctx).run(JSONObject().put("section", "data"), toolCtx)
        assertTrue(out.startsWith("Opened Settings at "))
        assertTrue(out.contains("(data)"))
        assertTrue("the result must mention Settings search", out.contains("search field"))
        val guide = SettingsGuide.section(SettingsSectionId.DATA)
        assertTrue(out.contains(guide.summary))
        val localized = com.past9.phoneaos.ui.screens.SettingsCatalog.rowTitle(ctx, "data-reset", App.graph(ctx).settings.state.value)!!
        assertTrue("missing localized row label $localized", out.contains(localized))
        assertTrue(out.contains("(data-reset)"))
        val started: Intent = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity
        assertEquals(Intent.ACTION_MAIN, started.action ?: Intent.ACTION_MAIN)
        assertEquals("settings", started.getStringExtra("open"))
        assertEquals("DATA", started.getStringExtra("settings_section"))
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    @Config(sdk = [34], qualifiers = "pt-rBR")
    fun brazilianPortugueseRowsUseLocalizedCatalogTitles() = runBlocking {
        apiKeyMode()
        val out = OpenSettingsTool(ctx).run(JSONObject().put("section", "data"), toolCtx)
        assertTrue(out.startsWith("Opened Settings at "))
        val localized = com.past9.phoneaos.ui.screens.SettingsCatalog.rowTitle(ctx, "data-reset", App.graph(ctx).settings.state.value)!!
        assertTrue("missing localized row label $localized in $out", out.contains(localized))
        assertTrue(out.contains("(data-reset)"))
    }

    @Test fun anUnknownSectionOpensNothing() = runBlocking {
        val out = OpenSettingsTool(ctx).run(JSONObject().put("section", "bank"), toolCtx)
        assertTrue(out.startsWith("Not opened: section must be one of "))
        assertNull(shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity)
    }

    @Test fun everyWireValueIsAcceptedWhenVisible() = runBlocking {
        val store = App.graph(ctx).settings
        store.setMode(com.past9.phoneaos.data.PowerMode.API_KEY)
        val fromMode = SettingsSectionId.entries.filter { it != SettingsSectionId.RUNTIME }
        fromMode.forEach {
            val out = OpenSettingsTool(ctx).run(JSONObject().put("section", it.wire), toolCtx)
            assertTrue("${it.wire} refused: $out", out.startsWith("Opened Settings at "))
        }
        store.setMode(com.past9.phoneaos.data.PowerMode.SUBSCRIPTION)
        val out = OpenSettingsTool(ctx).run(JSONObject().put("section", SettingsSectionId.RUNTIME.wire), toolCtx)
        assertTrue("runtime refused: $out", out.startsWith("Opened Settings at "))
    }

    @Test fun aHiddenSectionIsNotOpenedOrClaimed() = runBlocking {
        val store = App.graph(ctx).settings
        store.setMode(com.past9.phoneaos.data.PowerMode.NONE)
        // Drain any previous started intents.
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        while (shadowOf(app).nextStartedActivity != null) { /* drain */ }
        val routing = OpenSettingsTool(ctx).run(JSONObject().put("section", "routing"), toolCtx)
        assertTrue(routing.startsWith("Not opened: "))
        assertTrue(routing.contains("Routing is shown only with an API key"))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun aHiddenRuntimeSectionIsNotOpenedOrClaimed() = runBlocking {
        val store = App.graph(ctx).settings
        store.setMode(com.past9.phoneaos.data.PowerMode.NONE)
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        while (shadowOf(app).nextStartedActivity != null) { /* drain */ }
        val out = OpenSettingsTool(ctx).run(JSONObject().put("section", "runtime"), toolCtx)
        assertTrue(out.startsWith("Not opened: "))
        assertTrue(out.contains("Runtime is shown with a subscription or an installed runtime"))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun powerResultNamesItsLocalizedTitleAndRows() = runBlocking {
        apiKeyMode()
        val out = OpenSettingsTool(ctx).run(JSONObject().put("section", "power"), toolCtx)
        val title = settingsSectionTitle(ctx, SettingsSectionId.POWER, App.graph(ctx).settings.state.value.subKind)
        assertTrue(out.startsWith("Opened Settings at $title (power)"))
        assertTrue(out.contains(SettingsGuide.section(SettingsSectionId.POWER).summary))
    }

    @Test fun everySectionTitleIsResolvableAndRuntimeNamesRuntime() {
        val sub = App.graph(ctx).settings.state.value.subKind
        SettingsSectionId.entries.forEach {
            assertTrue("empty title for ${it.wire}", settingsSectionTitle(ctx, it, sub).isNotBlank())
        }
        assertTrue("runtime title names runtime", settingsSectionTitle(ctx, SettingsSectionId.RUNTIME, sub).contains("runtime", ignoreCase = true))
    }

    @Test fun consumedLaunchIntentStripsBothSettingsExtras() {
        val intent = Intent(ctx, MainActivity::class.java)
            .putExtra("open", "settings")
            .putExtra("settings_section", "POWER")
            .putExtra("person", "7")
        val cleaned = LaunchIntent.consumed(intent)
        assertNull(cleaned.getStringExtra("open"))
        assertNull(cleaned.getStringExtra("settings_section"))
        assertNull(cleaned.getStringExtra("person"))
        assertNull(cleaned.action)
    }

    @Test fun aStartFailureReturnsAPlainErrorWithoutCrashing() = runBlocking {
        apiKeyMode()
        val failing = object : ContextWrapper(ctx) {
            override fun startActivity(intent: Intent?) = throw ActivityNotFoundException("no Settings screen")
        }
        val out = OpenSettingsTool(failing).run(JSONObject().put("section", "power"), toolCtx)
        assertTrue(out.startsWith("Could not open Settings: "))
        assertFalse(out.startsWith("Opened Settings"))
    }
}
