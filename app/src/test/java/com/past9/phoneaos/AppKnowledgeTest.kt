package com.past9.phoneaos

import com.past9.phoneaos.agent.AppKnowledge
import com.past9.phoneaos.agent.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The capability catalogue is one list three prompts render from; its shape and coverage are pinned here. */
class AppKnowledgeTest {
    @Test fun idsAreUniqueAndNonBlank() {
        val ids = AppKnowledge.capabilities.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.all { it.isNotBlank() })
    }

    @Test fun everyCapabilityIsOnAtLeastOneSurface() {
        assertTrue(AppKnowledge.capabilities.all { it.surfaces.isNotEmpty() })
        assertTrue(AppKnowledge.capabilities.all { it.text.isNotBlank() })
    }

    @Test fun everyToolNameIsARealNameShape() {
        val name = Regex("^[a-z][a-z0-9_]*$")
        val bad = AppKnowledge.capabilities.flatMap { it.tools }.filter { !name.matches(it) }
        assertTrue("bad tool names: $bad", bad.isEmpty())
    }

    @Test fun mainBlockNamesEveryDocumentedToolAndIsBulleted() {
        val block = AppKnowledge.block(Surface.MAIN)
        val missing = AppKnowledge.capabilities.flatMap { it.tools }.filter { it !in block }
        assertTrue("documented tools missing from the main block: $missing", missing.isEmpty())
        assertTrue(block.lines().all { it.startsWith("- ") })
    }

    @Test fun voiceAndCallBlocksAreShortHandoverLists() {
        listOf(Surface.VOICE, Surface.CALL).forEach { surface ->
            val block = AppKnowledge.block(surface)
            assertTrue("$surface is empty", block.isNotBlank())
            assertTrue("$surface is not bulleted", block.lines().all { it.startsWith("- ") })
        }
        val voice = AppKnowledge.block(Surface.VOICE).lowercase()
        listOf("focus", "day plan", "inbox", "checklists").forEach { assertTrue("voice block lacks $it", it in voice) }
        val call = AppKnowledge.block(Surface.CALL)
        assertTrue("call block lacks start_work", "start_work" in call)
    }

    @Test fun vaultIsExplainedAndHasNoTool() {
        assertTrue("vault_confirm" in AppKnowledge.elsewhere)
        assertFalse("vault_confirm" in AppKnowledge.capabilities.flatMap { it.tools })
        assertTrue("paired computer" in AppKnowledge.block(Surface.MAIN))
    }

    @Test fun noElsewhereKeyIsAlsoDocumented() {
        val documented = AppKnowledge.capabilities.flatMap { it.tools }.toSet()
        val overlap = documented.filter { it in AppKnowledge.elsewhere }
        assertTrue("both documented and excused: $overlap", overlap.isEmpty())
    }

    @Test fun coversRealAndExcusedNames() {
        assertTrue(AppKnowledge.covers("focus_start"))
        assertTrue(AppKnowledge.covers("screen_look"))
        assertTrue(AppKnowledge.covers("COMPOSIO_SEARCH_TOOLS"))
        assertFalse(AppKnowledge.covers("not_a_tool_at_all"))
    }

    @Test fun mainBlockCarriesTheAcceptanceFacts() {
        val block = AppKnowledge.block(Surface.MAIN)
        listOf(
            "focus_start", "plan_day", "plan_apply", "inbox_list", "place_add", "geofence_add",
            "list_add", "commitment_plan", "time_until", "person_date_add", "gift_add",
            "habit_update", "habit_archive", "open_settings", "settings_status", "work_hours", "commitment_defaults",
            "routines never appear", "up to three", "hidden by default", "calendar_read", "device events never appear", "Say which one you mean",
            "never mark a failure", "focus_extend adds five minutes", "one concrete next step",
            "already triaged locally", "up to twenty", "use it before telling the user when to leave",
            "no routine", "Capture", "Explain", "Stuck work", "paperclip", "location is allowed all the time",
            "never claim you changed it",
        ).forEach { assertTrue("main block lacks '$it'", it in block) }
    }

    @Test fun mainBlockStaysWithinBudget() {
        // The plan's final copy is 4,503 chars before tool names; the bound is set above that measured floor.
        assertTrue(AppKnowledge.block(Surface.MAIN).length < 6_000)
    }
}
