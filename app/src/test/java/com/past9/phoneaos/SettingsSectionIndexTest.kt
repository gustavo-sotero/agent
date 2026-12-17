package com.past9.phoneaos

import com.past9.phoneaos.agent.SettingsSectionId
import com.past9.phoneaos.ui.screens.settingsSectionIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The scroll index counts the search row plus a header and a card for every section the screen shows. */
class SettingsSectionIndexTest {
    @Test fun firstAndLastShownSection() {
        val all = SettingsSectionId.entries.toList()
        assertEquals(1, settingsSectionIndex(all, SettingsSectionId.YOU))
        assertEquals(29, settingsSectionIndex(all, SettingsSectionId.DATA))
    }

    @Test fun aFilteredListOnlyCountsTheSectionsItShows() {
        val shown = listOf(SettingsSectionId.YOU, SettingsSectionId.DATA)
        assertEquals(1, settingsSectionIndex(shown, SettingsSectionId.YOU))
        assertEquals(3, settingsSectionIndex(shown, SettingsSectionId.DATA))
        assertNull(settingsSectionIndex(shown, SettingsSectionId.POWER))
    }

    @Test fun enumOrderWinsOverInputOrder() {
        assertEquals(1, settingsSectionIndex(listOf(SettingsSectionId.DATA, SettingsSectionId.YOU), SettingsSectionId.YOU))
        assertEquals(3, settingsSectionIndex(listOf(SettingsSectionId.DATA, SettingsSectionId.YOU), SettingsSectionId.DATA))
    }

    @Test fun nothingShownIsNull() {
        assertNull(settingsSectionIndex(emptyList(), SettingsSectionId.YOU))
    }
}
