package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.AppKnowledge
import com.past9.phoneaos.agent.PromptRole
import com.past9.phoneaos.agent.SettingsGuide
import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.agent.Surface
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The app must know itself: the prompt the model receives names every capability and section, every tool in the
 * registry is accounted for, and the helper prompt does not inherit the models-only maps (plan step 6).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PromptCoverageTest {
    private val spec = Regex("ToolSpec\\(\"([a-z][a-z0-9_]*)\"")
    private fun scanned(): Set<String> =
        File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> spec.findAll(f.readText()).map { it.groupValues[1] } }.toSet()

    private fun runtime(): AgentRuntime {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDb.inMemory(ctx)
        val settings = SettingsStore(ctx)
        settings.setMode(PowerMode.API_KEY)
        settings.setProvider(Provider.ANTHROPIC)
        settings.setApiKey(Provider.ANTHROPIC, "sk-test")
        return AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { ScriptedProvider() })
    }

    @Test fun everyToolSpecIsAccountedFor() {
        val all = scanned()
        assertTrue("the scan found too few tools (${all.size})", all.size > 80)
        val orphan = all.filter { !AppKnowledge.covers(it) }
        assertTrue("Tools with no catalogue entry: $orphan. Add each to a capability in AppKnowledge or excuse it in AppKnowledge.elsewhere with a reason.", orphan.isEmpty())
        val stale = AppKnowledge.elsewhere.keys.filter { !it.endsWith("_") && it !in all }
        assertTrue("Elsewhere names tools that no longer exist: $stale. Remove each from AppKnowledge.elsewhere or restore/rename the tool.", stale.isEmpty())
        val staleDocumented = AppKnowledge.capabilities.flatMap { it.tools }.filter { it !in all }
        assertTrue("Catalogued tools that no longer exist: $staleDocumented. Remove each from its AppKnowledge capability or restore/rename the tool.", staleDocumented.isEmpty())
    }

    @Test fun theRegistryIsFullyCoveredAndTheFourNewToolsAreThere() = runBlocking {
        val rt = runtime()
        val names = rt.tools().map { it.spec.name }
        val orphan = names.filter { !AppKnowledge.covers(it) }
        assertTrue("Registry tools with no catalogue entry: $orphan. Add each to a capability in AppKnowledge or excuse it in AppKnowledge.elsewhere with a reason.", orphan.isEmpty())
        listOf("open_settings", "settings_status", "work_hours", "commitment_defaults", "quiet_hours", "inbox_mute").forEach {
            assertTrue("$it is not registered", it in names)
        }
    }

    @Test fun theMainPromptCarriesBothMapsAndEverySection() = runBlocking {
        val p = runtime().systemPrompt("x")
        assertTrue(p.contains(AppKnowledge.block(Surface.MAIN)))
        assertTrue(p.contains("WHAT THE APP CAN DO"))
        assertTrue(p.contains("SETTINGS: WHERE EVERYTHING LIVES"))
        assertTrue(p.contains(SettingsGuide.block()))
        SettingsGuide.sections.forEach { s ->
            assertTrue("${s.id.wire} missing", p.contains(s.id.wire))
            assertTrue("${s.title} missing", s.title in p)
            s.settings.forEach { note ->
                assertTrue("${note.label} missing from the prompt", note.label in p)
            }
        }
        assertTrue(p.contains("open_settings"))
        assertTrue(p.contains("work_hours"))
        AppKnowledge.capabilities.flatMap { it.tools }.forEach { tool ->
            assertTrue("$tool missing from the prompt", tool in p)
        }
        listOf(
            "focus_start", "plan_day", "plan_apply", "inbox_list", "place_add", "geofence_add",
            "list_add", "commitment_plan", "time_until", "person_date_add", "gift_add",
            "habit_update", "habit_archive", "routines never appear", "up to three", "hidden by default", "calendar_read",
            "Capture", "Explain", "Stuck work",
        ).forEach { assertTrue("main prompt lacks '$it'", it in p) }
    }

    @Test fun theHelperAndRoutinePromptsDoNotCarryTheMainMaps() = runBlocking {
        val helper = runtime().systemPrompt("x", role = PromptRole.HELPER)
        val routine = runtime().systemPrompt("x", background = true)
        listOf("helper" to helper, "routine" to routine).forEach { (who, p) ->
            assertFalse("$who prompt carries WHAT THE APP CAN DO", p.contains("WHAT THE APP CAN DO"))
            assertFalse("$who prompt carries SETTINGS: WHERE EVERYTHING LIVES", p.contains("SETTINGS: WHERE EVERYTHING LIVES"))
            assertFalse("$who prompt carries the capability block", p.contains(AppKnowledge.block(Surface.MAIN)))
            assertFalse("$who prompt carries the settings map", p.contains(SettingsGuide.block()))
            assertTrue("$who prompt lacks the Settings/screens handoff", p.contains("For Settings or app-screen questions: the main chat answers them"))
        }
    }

    @Test fun theNativeCalendarRuleIsInEveryPrompt() = runBlocking {
        val rt = runtime()
        val prompts = listOf(
            "main" to rt.systemPrompt("x"),
            "helper" to rt.systemPrompt("x", role = PromptRole.HELPER),
            "routine" to rt.systemPrompt("x", background = true),
        )
        listOf(
            "use calendar_read first",
            "permission_denied",
            "provider_failure",
            "An empty native window is an answer",
            "create, edit, delete, invite",
        ).forEach { phrase ->
            prompts.forEach { (who, p) -> assertTrue("$who prompt lacks '$phrase'", phrase in p) }
        }
    }

    @Test fun allowlistReasonsOnlyClaimPromptNamingThatExists() = runBlocking {
        val rt = runtime()
        val prompts = listOf(
            rt.systemPrompt("x"),
            rt.systemPrompt("x", role = PromptRole.HELPER),
            rt.systemPrompt("x", background = true),
        ).joinToString("\n")
        val namingClaim = Regex("(?i)\\b(prompt|bullets?|paragraph|instructions?)\\b[^.]*?\\bnames?\\b")
        AppKnowledge.elsewhere.forEach { (key, reason) ->
            if (namingClaim.containsMatchIn(reason)) {
                val named = Regex("\\b[a-z][a-z0-9]*_[a-z0-9_]+\\b").findAll(reason).map { it.value }.toList()
                if (named.isNotEmpty()) {
                    named.forEach { name ->
                        assertTrue("elsewhere[$key] claims '$name' is named by the prompt, but it is absent: $reason", name in prompts)
                        assertTrue("elsewhere[$key] names a tool the catalogue does not cover: $name", AppKnowledge.covers(name))
                    }
                } else {
                    val found = if (key.endsWith("_")) {
                        Regex("\\b${Regex.escape(key)}[a-z0-9_]+").containsMatchIn(prompts)
                    } else {
                        key in prompts
                    }
                    assertTrue("elsewhere[$key] claims the prompt names it, but no such tool name appears: $reason", found)
                }
            }
        }
    }

    @Test fun allowlistPrefixesAreCurrentOrDocumentedDynamic() {
        val all = scanned()
        val stale = AppKnowledge.elsewhere.keys.filter { it.endsWith("_") && it !in AppKnowledge.dynamicPrefixes && all.none { t -> t.startsWith(it) } }
        assertTrue("Elsewhere prefixes match no current tool: $stale", stale.isEmpty())
        AppKnowledge.dynamicPrefixes.forEach { p ->
            assertTrue("dynamic prefix $p is not in elsewhere", p in AppKnowledge.elsewhere)
        }
    }

    @Test fun screensCapabilityIsCompleteAndSettingsNamesQuietHours() {
        val main = AppKnowledge.block(Surface.MAIN)
        listOf("Chat", "Report", "Recordings", "Mini-apps", "project chats", "call screen").forEach {
            assertTrue("screens capability misses $it", it in main)
        }
        val settings = AppKnowledge.capabilities.first { it.id == "settings" }
        assertTrue("quiet_hours" in settings.tools)
        assertTrue("Settings search mentioned", settings.text.contains("search field"))
    }

    @Test fun theMeetingSentenceIsTheThreeMarksAndNotTheOldHeadsUp() = runBlocking {
        val p = runtime().systemPrompt("x")
        assertFalse("the old 30-minute heads-up wording is gone", p.contains("30 minutes before each meeting"))
        assertTrue(p.contains("get ready"))
        assertTrue(p.contains("leave"))
        assertTrue("20 by default" in p)
        assertTrue("25 by default" in p)
        assertTrue("late notice" in p)
        assertTrue("ten minutes later" in p)
    }

    @Test fun blockBudgetsHold() {
        assertTrue("AppKnowledge main block is ${AppKnowledge.block(Surface.MAIN).length} chars", AppKnowledge.block(Surface.MAIN).length < 6_000)
        assertTrue("SettingsGuide block is ${SettingsGuide.block().length} chars", SettingsGuide.block().length < 6_000)
        assertTrue(SettingsSectionId.entries.size == 15)
    }

    @Test fun experimentalFeaturesTogglesAreInTheMainPromptAndGuide() = runBlocking {
        val p = runtime().systemPrompt("x")
        assertTrue("main prompt names experimental toggles", p.contains("Experimental: 8 UI-only toggles."))
        assertTrue("main prompt says the toggles are off by default and UI-only", p.contains("off by default") && p.contains("UI-only"))
        assertTrue("knowledge lists eight experimental toggles", AppKnowledge.experimentalFlags.size == 8)
        AppKnowledge.experimentalFlags.forEach { (_, label) ->
            assertTrue("main prompt misses experimental toggle label $label", p.contains(label))
        }
    }

    @Test fun urgentToolParametersStateTheQuietModeAndDndLimit() {
        val lines = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> f.readLines().filter { it.contains("\"urgent\" to bool(") }.map { f.path to it } }
            .toList()
        assertTrue("expected the urgent parameter of each reminder/wake tool", lines.size >= 7)
        val bad = lines.filter { (path, line) ->
            !line.contains("Let urgent through") ||
                (!path.endsWith("WakeTools.kt") && !line.contains("Do Not Disturb")) ||
                line.contains("Ring through quiet hours") || line.contains("Pass quiet hours and")
        }
        assertTrue(
            "urgent tool descriptions must name the quiet mode and the insistent + DND limits:\n" +
                bad.joinToString("\n") { (path, line) -> "$path: ${line.trim()}" },
            bad.isEmpty(),
        )
    }
}
