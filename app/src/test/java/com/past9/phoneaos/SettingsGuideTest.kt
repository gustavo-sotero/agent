package com.past9.phoneaos

import com.past9.phoneaos.agent.SettingsGuide
import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.data.ModelRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The guide and the Settings screen must not drift: every section and every row the screen draws has one guide line,
 * and the guide never keeps a key the screen no longer has. The scan reads Settings.kt itself, including the row
 * built in a loop, so a new row fails here instead of going undocumented.
 */
class SettingsGuideTest {
    private val entry = Regex("""SettingsEntry\(\s*"([^"]+)"\s*,\s*SettingsSectionId\.([A-Z_]+)""")

    private fun scanned(): Map<String, SettingsSectionId> {
        val text = File("src/main/java/com/past9/phoneaos/ui/screens/Settings.kt").readText()
        val found = entry.findAll(text).associate { it.groupValues[1] to SettingsSectionId.valueOf(it.groupValues[2]) }.toMutableMap()
        val template = found.keys.firstOrNull { "routing-" in it && '$' in it }
        if (template != null) {
            found.remove(template)
            ModelRoute.entries.forEach { found["routing-${it.name.lowercase()}"] = SettingsSectionId.ROUTING }
        }
        return found
    }

    private fun guided(): Map<String, SettingsSectionId> =
        SettingsGuide.sections.flatMap { s -> s.settings.map { it.key to s.id } }.toMap()

    @Test fun sectionsAreEveryEnumValueInOrder() {
        assertEquals(SettingsSectionId.entries.toList(), SettingsGuide.sections.map { it.id })
        assertTrue(SettingsGuide.sections.all { it.title.isNotBlank() && it.summary.isNotBlank() })
    }

    @Test fun guideMatchesEverySettingsRow() {
        val scanned = scanned()
        val guided = guided()
        assertEquals("Settings.kt no longer has the 56 expected SettingsEntry rows; update the scan or the guide.", 56, scanned.size)
        val missing = scanned.keys - guided.keys
        assertTrue("Settings rows with no guide entry: $missing. Add a SettingNote in SettingsGuide or remove the row in Settings.kt.", missing.isEmpty())
        val stale = guided.keys - scanned.keys
        assertTrue("Guide keys for rows Settings.kt no longer has: $stale. Remove the SettingNote or restore/rename the SettingsEntry row.", stale.isEmpty())
        val moved = scanned.filter { (key, section) -> guided[key] != null && guided[key] != section }
        assertTrue("Guide sections that disagree with Settings.kt: $moved. Move the SettingNote to the section in SettingsGuide or fix the row's section.", moved.isEmpty())
    }

    @Test fun noDuplicateRowKey() {
        val keys = SettingsGuide.sections.flatMap { s -> s.settings.map { it.key } }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test fun blockNamesEverySectionAndRowLabel() {
        val block = SettingsGuide.block()
        SettingsGuide.sections.forEach { s ->
            assertTrue("${s.id.wire} missing", s.id.wire in block)
            assertTrue("${s.title} missing", s.title in block)
            s.settings.forEach { assertTrue("${it.label} missing", it.label in block) }
        }
        assertTrue(block.length < 6_000)
        assertTrue("the guide tells the model about Settings search", "search" in block.lowercase())
        assertTrue("section details mention Settings search", "search field" in SettingsGuide.details(SettingsSectionId.POWER).lowercase())
    }

    @Test fun detailsListEveryRow() {
        SettingsGuide.sections.forEach { s ->
            val details = SettingsGuide.details(s.id)
            assertTrue(s.summary in details)
            s.settings.forEach {
                assertTrue("${it.key} missing", "(${it.key})" in details)
                assertTrue("${it.label} missing", it.label in details)
                assertTrue("${it.effect} missing", it.effect in details)
            }
        }
    }

    @Test fun wireRoundTripsAndRejectsUnknown() {
        SettingsSectionId.entries.forEach {
            assertEquals(it.name.lowercase(), it.wire)
            assertEquals(it, SettingsSectionId.fromWire(" ${it.wire.uppercase()} "))
        }
        assertNull(SettingsSectionId.fromWire("nope"))
        assertNull(SettingsSectionId.fromWire(null))
    }
}
