package com.past9.phoneaos

import android.app.AlarmManager
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitMark
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.tools.HabitArchiveTool
import com.past9.phoneaos.tools.HabitListTool
import com.past9.phoneaos.triggers.HabitReminders
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.screens.HabitActions
import com.past9.phoneaos.ui.screens.HabitMarks
import com.past9.phoneaos.ui.screens.HabitsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HabitsBehaviourTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val today = LocalDate.of(2026, 11, 24)

    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun clean() = runBlocking {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        com.past9.phoneaos.App.graph(ctx).settings.setHabitWeekStart(DayOfWeek.MONDAY)
        db.habits().all().forEach { db.habits().archive(it.id, System.currentTimeMillis()) }
        db.habits().checkinsSince("0000-01-01").forEach { db.habits().deleteCheckin(it.habitId, it.date) }
        HabitReminders.syncAll(ctx, force = true)
        AppNotice.current.value = null
    }

    @After fun clear() = runBlocking {
        AppNotice.current.value = null
        db.habits().all().forEach { db.habits().archive(it.id, System.currentTimeMillis()) }
        HabitReminders.syncAll(ctx, force = true)
    }

    private suspend fun habit(title: String = "Ler 10 páginas", intensity: String = "normal"): HabitRow {
        val id = db.habits().insert(HabitRow(title = title, frequency = "daily", preferredTime = "08:00",
            reminderIntensity = intensity, createdAt = System.currentTimeMillis()))
        return db.habits().habit(id)!!
    }

    @Test fun tapMarksDoneAndShowsUndo() = runBlocking {
        val habit = habit()
        rule.setContent {
            AppTheme {
                HabitsScreen(
                    habits = listOf(habit),
                    marks = emptyMap(),
                    weekStart = DayOfWeek.MONDAY,
                    today = today,
                    actions = HabitActions(
                        onCheck = { h, date, state ->
                            runBlocking {
                                db.habits().upsertCheckin(HabitCheckinRow(habitId = h.id, date = date.toString(), state = state, at = System.currentTimeMillis()))
                            }
                            AppNotice.say("Marked done", "Undo", 10_000) {
                                runBlocking { db.habits().deleteCheckin(h.id, date.toString()) }
                            }
                        },
                    ),
                )
            }
        }
        rule.onNodeWithText(habit.title).performClick()
        val marked = db.habits().checkins(habit.id, today.toString()).single()
        assertEquals("done", marked.state)
        val notice = AppNotice.current.value
        assertNotNull(notice)
        assertEquals("Undo", notice!!.action)
        notice.onAction!!.invoke()
        assertTrue(db.habits().checkins(habit.id, today.toString()).isEmpty())
    }

    @Test fun habitListIsCappedAndHasNoCoordinates() = runBlocking {
        repeat(60) { i ->
            db.habits().insert(HabitRow(title = "Habit $i", frequency = "daily", createdAt = System.currentTimeMillis()))
        }
        val json = HabitListTool(ctx).run(JSONObject(), toolCtx)
        val items = JSONObject(json).getJSONArray("items")
        assertEquals(50, items.length())
        assertFalse(json.contains("lat", ignoreCase = true))
        assertFalse(json.contains("lng", ignoreCase = true))
        assertFalse(json.contains("latitude", ignoreCase = true))
    }

    @Test fun archiveKeepsHistoryAndStopsTheAlarm() = runBlocking {
        val habit = habit(intensity = "normal")
        db.habits().upsertCheckin(HabitCheckinRow(habitId = habit.id, date = today.toString(), state = "done", at = System.currentTimeMillis()))
        HabitReminders.syncAll(ctx, force = true)
        val before = alarms(habit.id)
        assertEquals(1, before)

        HabitArchiveTool(ctx).run(JSONObject().put("habit_id", habit.id), toolCtx)

        assertEquals(1, db.habits().checkins(habit.id, "0000-01-01").size)
        assertEquals(0, alarms(habit.id))
    }

    private suspend fun marksOf(id: Long): HabitMarks =
        mapOf(
            id to db.habits().checkinsSince("0000-01-01").filter { it.habitId == id }
                .associate { LocalDate.parse(it.date) to HabitMark(it.state, it.count) },
        )

    /** B3: a target habit is a counter — the repeated tap is +1, and at the target the same tap opens the card. */
    @Test fun aTargetCardCountsUpToTheTargetThenOpensItsCard(): Unit = runBlocking {
        val id = db.habits().insert(
            HabitRow(title = "Água", frequency = "daily", preferredTime = "08:00", windowEnd = "22:00",
                everyMin = 120, dailyTarget = 3, unit = "copos", createdAt = 1),
        )
        val habit = db.habits().habit(id)!!
        val marks = mutableStateOf<HabitMarks>(emptyMap())
        rule.setContent {
            AppTheme {
                HabitsScreen(
                    habits = listOf(habit),
                    marks = marks.value,
                    weekStart = DayOfWeek.MONDAY,
                    today = today,
                    actions = HabitActions(
                        onStep = { h, d, delta ->
                            runBlocking {
                                HabitReminders.record(ctx, h, d, delta)
                                marks.value = marksOf(h.id)
                            }
                        },
                        onCheck = { h, d, state ->
                            runBlocking {
                                HabitReminders.ack(ctx, h.id, state, d.toString())
                                marks.value = marksOf(h.id)
                            }
                        },
                        onUndo = { h, d ->
                            runBlocking {
                                db.habits().deleteCheckin(h.id, d.toString())
                                marks.value = marksOf(h.id)
                            }
                        },
                    ),
                )
            }
        }
        rule.onNodeWithText("Água").performClick()
        assertEquals(1, db.habits().checkins(id, today.toString()).single().count)
        assertEquals("partial", db.habits().checkins(id, today.toString()).single().state)
        rule.onNodeWithText("Água").performClick()
        rule.onNodeWithText("Água").performClick()
        assertEquals(3, db.habits().checkins(id, today.toString()).single().count)
        assertEquals("done", db.habits().checkins(id, today.toString()).single().state)
        // At the target the tap is not a hidden undo: it opens the card, where −1 and Concluir live.
        rule.onNodeWithText("Água").performClick()
        assertEquals(3, db.habits().checkins(id, today.toString()).single().count)
        rule.onNodeWithText(ctx.getString(R.string.tasks_done)).assertExists()
    }

    /** B3: the card's own sheet carries "Concluir" and "−1"; the last step removes the day rather than going to 0. */
    @Test fun theCardCarriesConcluirAndMinusOne() = runBlocking {
        val id = db.habits().insert(
            HabitRow(title = "Água", frequency = "daily", preferredTime = "08:00", windowEnd = "22:00",
                everyMin = 120, dailyTarget = 3, unit = "copos", createdAt = 1),
        )
        val habit = db.habits().habit(id)!!
        val marks = mutableStateOf<HabitMarks>(emptyMap())
        rule.setContent {
            AppTheme {
                HabitsScreen(
                    habits = listOf(habit),
                    marks = marks.value,
                    weekStart = DayOfWeek.MONDAY,
                    today = today,
                    actions = HabitActions(
                        onStep = { h, d, delta ->
                            runBlocking {
                                HabitReminders.record(ctx, h, d, delta)
                                marks.value = marksOf(h.id)
                            }
                        },
                        onCheck = { h, d, state ->
                            runBlocking {
                                HabitReminders.ack(ctx, h.id, state, d.toString())
                                marks.value = marksOf(h.id)
                            }
                        },
                    ),
                )
            }
        }
        rule.onNodeWithText("Água").performTouchInput { longClick() }
        rule.onNodeWithText(ctx.getString(R.string.tasks_done)).performClick()
        assertEquals(3, db.habits().checkins(id, today.toString()).single().count)
        rule.onNodeWithText("−1").performClick()
        assertEquals(2, db.habits().checkins(id, today.toString()).single().count)
        rule.onNodeWithText("−1").performClick()
        rule.onNodeWithText("−1").performClick()
        assertTrue(db.habits().checkins(id, today.toString()).isEmpty())
    }

    private fun alarms(habitId: Long): Int {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val intent = ExactAlarms.intent(ctx, ExactAlarms.ACTION_HABIT, habitId, 0)
        return shadowOf(am).scheduledAlarms.count { it.operation == intent }
    }
}
