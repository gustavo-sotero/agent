package com.past9.phoneaos

import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitSchedule
import com.past9.phoneaos.system.TimeText
import com.past9.phoneaos.triggers.Routines
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalTime
import java.util.Locale

/**
 * A stored clock is ASCII "HH:mm" whatever the phone's language is. Under Arabic or Persian the default-locale
 * `%02d` writes native digits, which the app's own parsers then refuse: the habit or routine silently loses its time.
 */
class TimeTextTest {
    private fun inLocale(locale: Locale, body: () -> Unit) {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(locale)
            body()
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun clockUsesAsciiDigitsUnderArabicAndPersian() {
        for (locale in listOf(Locale("ar", "EG"), Locale("fa", "IR"))) {
            inLocale(locale) {
                assertEquals("08:05", TimeText.clock(8, 5))
                assertEquals("23:59", TimeText.clock(LocalTime.of(23, 59)))
                assertEquals("09:00-18:00", TimeText.range(LocalTime.of(9, 0), LocalTime.of(18, 0)))
            }
        }
    }

    @Test
    fun aHabitRoundTripsItsStoredTimeUnderArabic() {
        inLocale(Locale("ar", "EG")) {
            val row = HabitRow(title = "Walk", frequency = "daily", preferredTime = "08:05", createdAt = 0)
            assertEquals("08:05", HabitSchedule.normalise(row).preferredTime)
            // The old formatter wrote "٠٨:٠٥": saving and re-reading fell back to 08:00 instead of keeping 08:05.
            assertEquals("08:05", HabitSchedule.normalise(HabitSchedule.normalise(row)).preferredTime)
        }
    }

    @Test
    fun aRoutineRoundTripsItsStoredTimeUnderPersian() {
        inLocale(Locale("fa", "IR")) {
            val spec = Routines.clockSpec(7, 30)
            assertEquals("07:30", spec)
            assertEquals(7 to 30, Routines.parseClock(spec))
        }
    }
}
