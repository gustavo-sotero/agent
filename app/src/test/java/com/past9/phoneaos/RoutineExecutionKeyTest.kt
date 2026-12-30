package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.triggers.Routines
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Step 6.2: linked phones never double-run auto routines; duplicate execution keys are rejected. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutineExecutionKeyTest {
    private lateinit var ctx: Context

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("routine_exec_keys", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun duplicateExecutionKeyIsRejectedAndEmptyKeyIsAlwaysAllowed() {
        val now = 1_800_000_000_000L
        assertTrue(Routines.claimExecutionKey(ctx, "slot-1", now))
        assertFalse(Routines.claimExecutionKey(ctx, "slot-1", now + 1000))
        assertFalse("still rejected while retained", Routines.claimExecutionKey(ctx, "slot-1", now + 2 * 24 * 60 * 60 * 1000L))
        assertTrue("expired key can be reclaimed", Routines.claimExecutionKey(ctx, "slot-1", now + 8 * 24 * 60 * 60 * 1000L))
        assertTrue("no key means no idempotency gate", Routines.claimExecutionKey(ctx, null, now))
        assertTrue(Routines.claimExecutionKey(ctx, "", now))
    }

    @Test fun runBackgroundRejectsDuplicateExecutionKeyBeforeTouchingRuntime() = runBlocking {
        assertTrue(Routines.claimExecutionKey(ctx, "dup-1"))
        val out = Routines.runBackground(ctx, "Morning", "Do work", executionKey = "dup-1")
        assertTrue(out, out.contains("duplicate_execution"))
        assertTrue(out, out.contains("\"denied\":true"))
    }

    @Test fun autoRoutineIsServerOwnedOnlyWhenLinkedAndNotManual() {
        val auto = TriggerRow(id = 7, name = "Auto", kind = "daily", spec = "07:00", prompt = "Run", location = "auto")
        assertTrue("linked auto is owned by the server", Routines.runsOnServerOnly(auto, serverLinked = true, manual = false))
        assertFalse("unlinked auto falls back to the phone", Routines.runsOnServerOnly(auto, serverLinked = false, manual = false))
        assertFalse("manual runs always run on the phone", Routines.runsOnServerOnly(auto, serverLinked = true, manual = true))
        assertTrue(Routines.runsOnServerOnly(auto.copy(location = "server"), serverLinked = true, manual = false))
        assertFalse(Routines.runsOnServerOnly(auto.copy(location = "phone"), serverLinked = true, manual = false))
        assertFalse(Routines.runsOnServerOnly(auto.copy(location = "phone"), serverLinked = false, manual = false))
    }
}
