package com.past9.phoneaos

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.SettingsGuide
import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.SubKind
import com.past9.phoneaos.ui.screens.SettingsCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/** Settings metadata truth: visibility, localized labels, guide coverage, SubKind and the four mutating tools. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsTruthTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val allKeys: List<String> = SettingsGuide.sections.flatMap { s -> s.settings.map { it.key } }

    @Test fun everyGuideKeyHasALocalizedTitleInEnglishAndPortuguese() {
        val s = AgentSettings(mode = PowerMode.API_KEY, agentName = "Nova", subKind = SubKind.OPENCODE)
        val pt = ctx.createConfigurationContext(Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag("pt-BR")) })
        val guideLabels = SettingsGuide.sections.flatMap { s -> s.settings.map { it.key to it.label } }.toMap()
        allKeys.forEach { key ->
            val res = SettingsCatalog.rowTitleRes(key)
            assertNotNull("no title resource for $key", res)
            assertEquals("canonical label for $key", guideLabels[key], SettingsCatalog.canonicalLabel(key))
            val enTitle = SettingsCatalog.rowTitle(ctx, key, s)
            assertTrue("blank English title for $key", !enTitle.isNullOrBlank())
            val ptTitle = SettingsCatalog.rowTitle(pt, key, s)
            assertTrue("blank pt-BR title for $key", !ptTitle.isNullOrBlank())
            val expectedPt = when (key) {
                "you-pin-home" -> pt.getString(res!!, s.agentName)
                "runtime-open" -> pt.getString(res!!, s.subKind.label)
                else -> pt.getString(res!!)
            }
            assertEquals("pt-BR title for $key", expectedPt, ptTitle)
        }
        listOf("power-api-key", "background-spoken", "data-reset").forEach { key ->
            assertTrue("expected a localized Portuguese title for $key", SettingsCatalog.rowTitle(ctx, key, s) != SettingsCatalog.rowTitle(pt, key, s))
        }
    }

    @Test fun visibilityMatchesModeAndInstalledRuntime() {
        val api = AgentSettings(mode = PowerMode.API_KEY)
        val sub = AgentSettings(mode = PowerMode.SUBSCRIPTION)
        val none = AgentSettings(mode = PowerMode.NONE)
        assertTrue(SettingsCatalog.sectionVisible(SettingsSectionId.ROUTING, api, 0))
        assertFalse(SettingsCatalog.sectionVisible(SettingsSectionId.ROUTING, sub, 100))
        assertFalse(SettingsCatalog.sectionVisible(SettingsSectionId.ROUTING, none, 0))
        assertFalse(SettingsCatalog.sectionVisible(SettingsSectionId.RUNTIME, none, 0))
        assertTrue(SettingsCatalog.sectionVisible(SettingsSectionId.RUNTIME, none, 100))
        assertTrue(SettingsCatalog.sectionVisible(SettingsSectionId.RUNTIME, sub, 0))
        assertTrue(SettingsCatalog.rowVisible("power-model", api, 0, false))
        assertFalse(SettingsCatalog.rowVisible("power-model", sub, 0, false))
        assertFalse(SettingsCatalog.rowVisible("routing-chat", sub, 0, false))
        assertTrue(SettingsCatalog.rowVisible("runtime-model", sub, 0, false))
        assertFalse(SettingsCatalog.rowVisible("runtime-model", api, 0, false))
        assertTrue(SettingsCatalog.rowVisible("runtime-open", none, 100, false))
        assertFalse(SettingsCatalog.rowVisible("runtime-delete", sub, 0, false))
        assertTrue(SettingsCatalog.rowVisible("runtime-delete", sub, 100, false))
        assertFalse(SettingsCatalog.rowVisible("screen-runs", api, 0, false))
        assertTrue(SettingsCatalog.rowVisible("screen-runs", api, 0, true))
        assertTrue(SettingsCatalog.rowVisible("data-reset", none, 0, false))
    }

    @Test fun everyGuideRowIsVisibleInSomeSupportedSetupAndAllSectionsCovered() {
        val api = AgentSettings(mode = PowerMode.API_KEY)
        val sub = AgentSettings(mode = PowerMode.SUBSCRIPTION)
        assertEquals(15, SettingsSectionId.entries.size)
        assertEquals(56, allKeys.size)
        val unreachable = allKeys.filter { key ->
            !SettingsCatalog.rowVisible(key, api, 100, true) && !SettingsCatalog.rowVisible(key, sub, 100, true)
        }
        assertTrue("rows hidden in every supported setup: $unreachable", unreachable.isEmpty())
        // Mode-specific rows really are complementary: API-key model rows vs subscription runtime model rows.
        assertTrue(SettingsCatalog.rowVisible("power-model", api, 100, true))
        assertFalse(SettingsCatalog.rowVisible("power-model", sub, 100, true))
        assertTrue(SettingsCatalog.rowVisible("runtime-model", sub, 100, true))
        assertFalse(SettingsCatalog.rowVisible("runtime-model", api, 100, true))
    }

    @Test fun powerGuideDerivesEverySubKindLabel() {
        val effect = SettingsGuide.sections.first { it.id == SettingsSectionId.POWER }.settings.first { it.key == "power-subscription" }.effect
        SubKind.entries.forEach { assertTrue("missing ${it.label}", it.label in effect) }
    }

    @Test fun inboxGuideAndCapabilityNameInboxMute() {
        val inbox = SettingsGuide.sections.first { it.id == SettingsSectionId.INBOX }
        assertTrue(inbox.summary.contains("inbox_mute"))
        assertTrue(inbox.settings.first { it.key == "inbox-open" }.effect.contains("inbox_mute"))
        val caps = com.past9.phoneaos.agent.AppKnowledge.capabilities
        assertTrue(caps.flatMap { it.tools }.contains("inbox_mute"))
        assertTrue("quiet_hours must be an owned settings tool", caps.first { it.id == "settings" }.tools.contains("quiet_hours"))
    }

    @Test fun fourMutatorsAreTheOnlySettingsToolsAndAppearEverywhere() {
        val text = File("src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt").readText()
        listOf("work_hours", "commitment_defaults", "quiet_hours", "inbox_mute").forEach {
            assertTrue("$it missing from the prompt mutability sentence", it in text.substringAfter("Your tools can change only").substringBefore("; never say"))
        }
        val docs = listOf(File("../docs/features.md"), File("docs/features.md")).first { it.exists() }.readText()
        val mainBlock = com.past9.phoneaos.agent.AppKnowledge.block(com.past9.phoneaos.agent.Surface.MAIN)
        val guide = SettingsGuide.block() + "\n" + SettingsSectionId.entries.joinToString("\n") { SettingsGuide.details(it) }
        listOf("work_hours", "commitment_defaults", "quiet_hours", "inbox_mute").forEach {
            assertTrue("$it missing from docs/features.md", it in docs)
            assertTrue("$it missing from AppKnowledge main capabilities", it in mainBlock)
        }
        assertTrue("inbox_mute missing from SettingsGuide", "inbox_mute" in guide)
        // Only the four documented mutators are named by the mutability sentence; no stale three-tool wording remains.
        val runtimeText = File("src/main/java/com/past9/phoneaos/agent/AgentRuntime.kt").readText()
        assertFalse("stale three-tool mutability sentence remains", runtimeText.contains("work_hours, commitment_defaults and quiet_hours"))
        val appKnowledgeText = File("src/main/java/com/past9/phoneaos/agent/AppKnowledge.kt").readText()
        assertTrue("AppKnowledge must say inbox_mute is a tool", appKnowledgeText.contains("inbox_mute (under inbox)"))
        // Static scan: every settings mutation call in tools/ must be one of the four tools or a documented internal flow.
        val toolsDir = File("src/main/java/com/past9/phoneaos/tools")
        val call = Regex("""(?:settings|store|s)\.(set[A-Z]\w*)\(""")
        val allowed = mapOf(
            "InboxTools.kt" to setOf("setInboxMuted"),
            "WorkHoursTool.kt" to setOf("setWorkHours"),
            "CommitmentDefaultsTool.kt" to setOf("setPrepMinutes", "setTravelMinutes"),
            "WakeTools.kt" to setOf("setExtra"),
            // Documented exceptions: per-event override (commitment_plan), notification allowlist permission flow, internal keep marker.
            "TimeTools.kt" to setOf("setEventMinutes"),
            "PhoneTools.kt" to setOf("setNotifApp"),
            "PhoneLocation.kt" to setOf("setExtra"),
        )
        val found = toolsDir.listFiles { f -> f.extension == "kt" }.orEmpty().flatMap { f ->
            call.findAll(f.readText()).map { f.name to it.groupValues[1] }.toList()
        }.toSet()
        val unexpected = found.filter { (file, fn) -> fn !in allowed[file].orEmpty() }
        assertTrue("unexpected settings mutations in tools: $unexpected", unexpected.isEmpty())
        listOf("InboxTools.kt" to "setInboxMuted", "WorkHoursTool.kt" to "setWorkHours", "CommitmentDefaultsTool.kt" to "setPrepMinutes", "WakeTools.kt" to "setExtra").forEach { (file, fn) ->
            assertTrue("$file must call $fn", found.contains(file to fn))
        }
    }
}
