package com.past9.phoneaos

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.Rearm
import com.past9.phoneaos.triggers.FocusActions
import com.past9.phoneaos.triggers.FocusAlarms
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** The focus alarm, its notification, the actions and the reboot path. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FocusFlowTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val am = ctx.getSystemService(AlarmManager::class.java)
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        // One running session would make start() return it instead of making a new one.
        runBlocking {
            db.focus().running()?.let { db.focus().update(it.copy(state = "abandoned", endedAt = System.currentTimeMillis(), pausedAt = null)) }
        }
    }

    @Test fun endAlarmMarksSessionDoneAndPostsCheckIn() = runBlocking {
        val id = FocusAlarms.start(ctx, minutes = 25, label = "estudo", taskId = null)
        FocusAlarms.fire(ctx, id)
        assertEquals("done", db.focus().session(id)!!.state)
        assertTrue(shadowOf(nm).allNotifications.any { it.channelId == "focus" })
        val checkIn = db.chat().all().first().last { it.kind == "question" && it.text == ctx.getString(R.string.focus_outcome) }
        val options = JSONObject(checkIn.meta).getJSONArray("options")
        assertEquals(3, options.length())
        assertEquals(ctx.getString(R.string.focus_advanced), options.getString(0))
    }

    @Test fun rebootAbandonsRunningSession() = runBlocking {
        val id = FocusAlarms.start(ctx, minutes = 25, label = "estudo", taskId = null)
        Rearm.all(ctx)
        val row = db.focus().session(id)!!
        assertEquals("abandoned", row.state)
        assertEquals("reinicio", row.note)
        assertNotNull(row.endedAt)
    }

    @Test fun startingOnATaskMarksItDoingAndArmsTheAlarm() = runBlocking {
        val taskId = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", createdAt = 1, updatedAt = 1))
        FocusAlarms.start(ctx, minutes = 25, label = "Write", taskId = taskId)
        assertEquals("doing", db.tasks().task(taskId)!!.status)
        assertTrue(shadowOf(am).scheduledAlarms.isNotEmpty())
    }

    @Test fun pauseCancelsAndResumeArmsAgain() = runBlocking {
        val id = FocusAlarms.start(ctx, minutes = 25, label = "estudo", taskId = null)
        FocusActions(ctx).pause()
        assertEquals("paused", db.focus().session(id)!!.state)
        FocusActions(ctx).resume()
        assertEquals("running", db.focus().session(id)!!.state)
        assertTrue(shadowOf(am).scheduledAlarms.isNotEmpty())
    }

    @Test fun stopWithAnOutcomeCompletesTheSession() = runBlocking {
        val id = FocusAlarms.start(ctx, minutes = 25, label = "estudo", taskId = null)
        FocusActions(ctx).stop("advanced", "one chapter")
        val row = db.focus().session(id)!!
        assertEquals("done", row.state)
        assertEquals("advanced", row.outcome)
        assertEquals("one chapter", row.note)
    }

    @Test fun startingTwiceReturnsTheRunningSession() = runBlocking {
        val id = FocusAlarms.start(ctx, minutes = 25, label = "estudo", taskId = null)
        assertEquals(id, FocusAlarms.start(ctx, minutes = 50, label = "outra", taskId = null))
        assertEquals(25, db.focus().session(id)!!.plannedMin)
    }
}
