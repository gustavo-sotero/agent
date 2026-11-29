package com.past9.phoneaos

import com.past9.phoneaos.ui.screens.isRecent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** "New" follows parsed dates, inclusively: future and malformed dates are never new. */
class ModelPickerDateTest {
    private val today = LocalDate.of(2026, 11, 25)

    @Test fun newBadgeUsesParsedInclusiveDates() {
        assertTrue(isRecent("2026-11-25", today))
        assertTrue(isRecent("2026-06-28", today))
        assertFalse(isRecent("2026-06-27", today))
        assertFalse(isRecent("not-a-date", today))
        assertFalse(isRecent("2026-11-26", today))
        assertFalse(isRecent("", today))
    }
}
