package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The calendar habits toggle is a screen extra, off by default and persisted across stores. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CalendarHabitsPrefTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before fun clean() {
        SettingsStore(ctx).setCalendarShowHabits(false)
    }

    @Test fun habitsAreHiddenByDefault() {
        val store = SettingsStore(ctx)
        assertFalse(store.calendarShowHabits())
        assertNull(store.extra("calendar_show_habits"))
    }

    @Test fun enablingHabitsPersistsTrueAcrossStores() {
        val store = SettingsStore(ctx)
        store.setCalendarShowHabits(true)
        assertTrue(store.calendarShowHabits())
        assertEquals("true", store.extra("calendar_show_habits"))
        assertTrue("a fresh store reads the saved value", SettingsStore(ctx).calendarShowHabits())
    }

    @Test fun disablingHabitsClearsTheExtra() {
        val store = SettingsStore(ctx)
        store.setCalendarShowHabits(true)
        store.setCalendarShowHabits(false)
        assertFalse(store.calendarShowHabits())
        assertNull(store.extra("calendar_show_habits"))
        assertFalse(SettingsStore(ctx).calendarShowHabits())
    }

    @Test fun resetAllRestoresTheDefault() {
        val store = SettingsStore(ctx)
        store.setCalendarShowHabits(true)
        store.resetAll()
        assertFalse(store.calendarShowHabits())
    }
}
