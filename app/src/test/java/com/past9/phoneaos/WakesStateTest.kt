package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.QuietMode
import com.past9.phoneaos.triggers.Wakes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** One Android reader: both extras are parsed here, with urgent as the safe default. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WakesStateTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store get() = App.graph(ctx).settings
    private val zone = ZoneId.of("Africa/Johannesburg")

    @Before fun setUp() {
        store.setExtraNow("quiet_hours", "23:00-07:00")
        store.setExtraNow("quiet_mode", null)
    }

    @After fun tearDown() {
        store.setExtraNow("quiet_hours", null)
        store.setExtraNow("quiet_mode", null)
    }

    @Test fun absentModeReadsAsUrgent() {
        val state = Wakes.state(ctx)
        assertEquals(QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0)), state.hours)
        assertEquals(QuietMode.URGENT, state.mode)
        assertEquals(state.hours, Wakes.quiet(ctx))
        assertEquals(state.mode, Wakes.mode(ctx))
    }

    @Test fun allAndInvalidModesAreParsed() {
        store.setExtraNow("quiet_mode", "all")
        assertEquals(QuietMode.ALL, Wakes.state(ctx).mode)
        store.setExtraNow("quiet_mode", "ALL")
        assertEquals(QuietMode.ALL, Wakes.state(ctx).mode)
        store.setExtraNow("quiet_mode", "later")
        assertEquals(QuietMode.URGENT, Wakes.state(ctx).mode)
    }

    @Test fun quietNoticeFollowsTheWindowOnly() {
        val night = ZonedDateTime.of(2026, 12, 15, 3, 0, 0, 0, zone)
        val day = ZonedDateTime.of(2026, 12, 15, 12, 0, 0, 0, zone)
        assertFalse(Wakes.quietNotice(ctx, night))
        assertTrue(Wakes.quietNotice(ctx, day))
        store.setExtraNow("quiet_mode", "all")
        assertFalse("the mode does not widen the notice window", Wakes.quietNotice(ctx, night))
        store.setExtraNow("quiet_hours", "off")
        assertTrue(Wakes.quietNotice(ctx, night))
    }
}
