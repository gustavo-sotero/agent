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

    @Test fun opensMainActivityAtTheSectionAndReportsItsRows() = runBlocking {
        val out = OpenSettingsTool(ctx).run(JSONObject().put("section", "data"), toolCtx)
        assertTrue(out.startsWith("Opened Settings at "))
        assertTrue(out.contains("(data)"))
        assertTrue(out.contains(SettingsGuide.details(SettingsSectionId.DATA)))
        val started: Intent = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity
        assertEquals(Intent.ACTION_MAIN, started.action ?: Intent.ACTION_MAIN)
        assertEquals("settings", started.getStringExtra("open"))
        assertEquals("DATA", started.getStringExtra("settings_section"))
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test fun anUnknownSectionOpensNothing() = runBlocking {
        val out = OpenSettingsTool(ctx).run(JSONObject().put("section", "bank"), toolCtx)
        assertTrue(out.startsWith("Not opened: section must be one of "))
        assertNull(shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity)
    }

    @Test fun everyWireValueIsAccepted() = runBlocking {
        SettingsSectionId.entries.forEach {
            val out = OpenSettingsTool(ctx).run(JSONObject().put("section", it.wire), toolCtx)
            assertTrue("${it.wire} refused: $out", out.startsWith("Opened Settings at "))
        }
    }

    @Test fun powerResultNamesItsLocalizedTitleAndGuideDetails() = runBlocking {
        val out = OpenSettingsTool(ctx).run(JSONObject().put("section", "power"), toolCtx)
        val title = settingsSectionTitle(ctx, SettingsSectionId.POWER, App.graph(ctx).settings.state.value.subKind)
        assertTrue(out.startsWith("Opened Settings at $title (power)."))
        assertTrue(out.contains(SettingsGuide.details(SettingsSectionId.POWER)))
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
        val failing = object : ContextWrapper(ctx) {
            override fun startActivity(intent: Intent?) = throw ActivityNotFoundException("no Settings screen")
        }
        val out = OpenSettingsTool(failing).run(JSONObject().put("section", "power"), toolCtx)
        assertTrue(out.startsWith("Could not open Settings: "))
        assertFalse(out.startsWith("Opened Settings"))
    }
}
