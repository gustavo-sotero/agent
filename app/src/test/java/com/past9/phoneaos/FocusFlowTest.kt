package com.past9.phoneaos

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.FocusSessionRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.focus.FocusPlan
import com.past9.phoneaos.system.Rearm
import com.past9.phoneaos.triggers.ExtendOutcome
import com.past9.phoneaos.triggers.FocusActions
import com.past9.phoneaos.triggers.FocusAlarms
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.FocusActionsUi
import com.past9.phoneaos.ui.screens.FocusScreen
import com.past9.phoneaos.ui.screens.FocusUi
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** The focus alarm, its notification, the actions and the reboot path. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class FocusFlowTest {
    @get:Rule val composeRule = createComposeRule()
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

    @Test fun aStaleRunningRowIsExpiredInsteadOfBlockingANewBlock() = runBlocking {
        val old = db.focus().insert(FocusPlan.start("antigo", 25, System.currentTimeMillis() - 26 * 60_000L))
        val id = FocusAlarms.start(ctx, minutes = 25, label = "novo", taskId = null)
        assertTrue(id != old)
        assertEquals("done", db.focus().session(old)!!.state)
        assertEquals("novo", db.focus().session(id)!!.label)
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

    /** H3: the engine's whole range, with the end alarm landing on the end the screen shows. */
    @Test fun aCustomDurationIsHonouredAndArmsItsOwnEnd() = runBlocking {
        val id = FocusAlarms.start(ctx, minutes = 7, label = "estudo", taskId = null)
        val row = db.focus().session(id)!!
        assertEquals(7, row.plannedMin)
        val end = FocusPlan.endAt(row)
        assertEquals(row.startedAt + 7 * 60_000L, end)
        assertTrue(shadowOf(am).scheduledAlarms.any { it.triggerAtTime == end })
    }

    @Test fun extendAddsFiveAndMovesTheAlarm() = runBlocking {
        val id = FocusAlarms.start(ctx, minutes = 25, label = "estudo", taskId = null)
        val before = FocusPlan.endAt(db.focus().session(id)!!)
        assertEquals(ExtendOutcome.Extended, FocusActions(ctx).extend())
        val row = db.focus().session(id)!!
        assertEquals(30, row.plannedMin)
        assertTrue(FocusPlan.endAt(row) > before)
        assertTrue(shadowOf(am).scheduledAlarms.any { it.triggerAtTime == FocusPlan.endAt(row) })
    }

    @Test fun extendAt120SaysSoInsteadOfDoingNothing() = runBlocking {
        val id = FocusAlarms.start(ctx, minutes = 120, label = "estudo", taskId = null)
        assertEquals(120, db.focus().session(id)!!.plannedMin)
        assertEquals(ExtendOutcome.AtCeiling, FocusActions(ctx).extend())
        assertEquals(120, db.focus().session(id)!!.plannedMin)
        // With no session at all it is a different answer, not a silent ceiling.
        db.focus().update(db.focus().session(id)!!.copy(state = "abandoned", endedAt = System.currentTimeMillis()))
        assertEquals(ExtendOutcome.NoSession, FocusActions(ctx).extend())
    }

    /** D4: the notification's one stop is an abandon, and the outcome path is the other stop. */
    @Test fun theNotificationStopAbandonsAndEndKeepsTheOutcome() = runBlocking {
        val id = FocusAlarms.start(ctx, minutes = 25, label = "estudo", taskId = null)
        assertTrue(FocusActions(ctx).abandon())
        val row = db.focus().session(id)!!
        assertEquals("abandoned", row.state)
        assertNull(row.outcome)
    }

    /** D4: the screen offers two commands, and each one calls its own path. */
    @Test fun endAndAbandonAreDistinct() {
        val stopped = mutableListOf<Pair<String?, String>>()
        val row = FocusSessionRow(id = 3, label = "Write the proposal", plannedMin = 25, startedAt = System.currentTimeMillis(), state = "running")
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    FocusScreen(
                        FocusUi(row, emptyList()),
                        FocusActionsUi(onBack = {}, onStart = { _, _ -> }, onPause = {}, onResume = {}, onExtend = {}, onStop = { o, n -> stopped += o to n }),
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.onNodeWithText("End").assertExists()
        composeRule.onNodeWithText("Abandon").assertExists()
        composeRule.onNodeWithText("Stop").assertDoesNotExist()
        // Abandon asks first, then abandons with no outcome.
        composeRule.onNodeWithText("Abandon").performClick()
        composeRule.mainClock.advanceTimeBy(500)
        // The button, the sheet's title and its confirm: the confirmation is on screen.
        composeRule.onAllNodesWithText("Abandon").assertCountEquals(3)
        assertEquals("nothing is stopped before the confirmation", 0, stopped.size)
        composeRule.onAllNodesWithText("Abandon").onLast().performClick()
        composeRule.mainClock.advanceTimeBy(500)
        assertEquals(listOf<Pair<String?, String>>(null to ""), stopped)
        // End asks what came of it, and ends with the outcome.
        composeRule.onNodeWithText("End").performClick()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.onNodeWithText("How did it go?").assertExists()
        composeRule.onAllNodesWithText("End").onLast().performClick()
        composeRule.mainClock.advanceTimeBy(500)
        assertEquals("advanced", stopped.last().first)
    }
}

