package com.past9.phoneaos

import android.app.AlarmManager
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitMark
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.tools.HabitArchiveTool
import com.past9.phoneaos.tools.HabitListTool
import com.past9.phoneaos.triggers.HabitReminders
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.screens.HabitActions
import com.past9.phoneaos.ui.screens.HabitDetailSheet
import com.past9.phoneaos.ui.screens.HabitMarks
import com.past9.phoneaos.ui.screens.HabitWeekGrid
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
        AppNotice.clear()
    }

    @After fun clear() = runBlocking {
        AppNotice.clear()
        db.habits().all().forEach { db.habits().archive(it.id, System.currentTimeMillis()) }
        HabitReminders.syncAll(ctx, force = true)
    }

    private suspend fun habit(title: String = "Ler 10 páginas", intensity: String = "normal"): HabitRow {
        val id = db.habits().insert(HabitRow(title = title, frequency = "daily", preferredTime = "08:00",
            reminderIntensity = intensity, createdAt = System.currentTimeMillis()))
        return db.habits().habit(id)!!
    }

    @Test fun lastMinusTakesTheUndoPath() {
        val habit = runBlocking { habit().copy(dailyTarget = 2) }
        var undo = 0
        var step = 0
        rule.setContent {
            AppTheme {
                HabitDetailSheet(
                    habit = habit,
                    marks = mapOf(today to HabitMark("partial", 1)),
                    weekStart = DayOfWeek.MONDAY,
                    today = today,
                    onEdit = {},
                    onArchive = {},
                    onStep = { step++ },
                    onUndo = { undo++ },
                    onDismiss = {},
                )
            }
        }
        rule.onNodeWithText("−1").performClick()
        assertEquals("the last minus removes the day through Undo", 1, undo)
        assertEquals(0, step)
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
        assertEquals(
            "the Today card names its click for TalkBack",
            ctx.getString(R.string.tasks_mark_done),
            rule.onNodeWithText(habit.title).fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
        rule.onNodeWithText(habit.title).performClick()
        val marked = db.habits().checkins(habit.id, today.toString()).single()
        assertEquals("done", marked.state)
        val notice = AppNotice.top
        assertNotNull(notice)
        assertEquals("Undo", notice!!.action)
        notice.onAction!!.invoke()
        assertTrue(db.habits().checkins(habit.id, today.toString()).isEmpty())
    }

    /** Step 28: the week card's tap completes and its long press opens the card, like the Today card. */
    @Test fun aWeekCardTapCompletesAndLongPressOpensTheCard(): Unit = runBlocking {
        val habit = habit()
        rule.setContent {
            AppTheme {
                HabitsScreen(
                    habits = listOf(habit),
                    marks = emptyMap(),
                    weekStart = DayOfWeek.MONDAY,
                    today = today,
                    // Without this the test drew the Today card and could never fail for the week card.
                    startTab = 1,
                    actions = HabitActions(
                        onCheck = { h, date, state ->
                            runBlocking {
                                db.habits().upsertCheckin(HabitCheckinRow(habitId = h.id, date = date.toString(), state = state, at = System.currentTimeMillis()))
                            }
                        },
                    ),
                )
            }
        }
        // Only the week card prints the weekly count, so this pins which card is under test.
        val target = HabitPlan.weeklyProgress(habit, emptyMap(), today, DayOfWeek.MONDAY).second
        rule.onNodeWithText(ctx.getString(R.string.habits_marked, 0, target)).assertExists()
        assertEquals(
            "the week card names its click for TalkBack",
            ctx.getString(R.string.tasks_mark_done),
            rule.onNodeWithText(habit.title).fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
        rule.onNodeWithText(habit.title).performClick()
        assertEquals("done", db.habits().checkins(habit.id, today.toString()).single().state)
        rule.onNodeWithText(habit.title).performTouchInput { longClick() }
        rule.onNodeWithText(ctx.getString(R.string.tasks_done)).assertExists()
    }

    /** C.14: colour alone says nothing — every day of the grid names the habit and its answer. */
    @Test fun everyWeekDaySaysTheHabitAndItsAnswer(): Unit = runBlocking {
        val habit = habit()
        rule.setContent {
            AppTheme {
                HabitWeekGrid(habit, mapOf(today to HabitMark("done", 1)), DayOfWeek.MONDAY, today)
            }
        }
        rule.onAllNodesWithContentDescription(habit.title, substring = true).assertCountEquals(7)
        rule.onAllNodesWithContentDescription(ctx.getString(R.string.habits_done_today), substring = true).assertCountEquals(1)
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
        rule.onNodeWithText("Água").performTouchInput { longClick() }
        rule.onNodeWithText(ctx.getString(R.string.tasks_done)).performClick()
        assertEquals(3, db.habits().checkins(id, today.toString()).single().count)
        rule.onNodeWithText("−1").performClick()
        assertEquals(2, db.habits().checkins(id, today.toString()).single().count)
        rule.onNodeWithText("−1").performClick()
        rule.onNodeWithText("−1").performClick()
        assertTrue(db.habits().checkins(id, today.toString()).isEmpty())
    }

    /**
     * C.10 / decision 17: a habit outside today's schedule stays on the Today tab, dimmed under
     * "Not today", and can be answered there instead of forcing a switch to the Week tab.
     */
    @Test fun aHabitNotDueTodayStaysOnTodayAndCanBeMarked(): Unit = runBlocking {
        val id = db.habits().insert(
            HabitRow(title = "Podar a samambaia", frequency = "weekly", daysOfWeek = "1",
                preferredTime = "09:00", createdAt = 1),
        )
        val habit = db.habits().habit(id)!!
        assertFalse("fixture: Tuesday is not the habit's Monday", HabitPlan.applies(habit, today))
        var checked: LocalDate? = null
        rule.setContent {
            AppTheme {
                HabitsScreen(
                    habits = listOf(habit),
                    marks = emptyMap(),
                    weekStart = DayOfWeek.MONDAY,
                    today = today,
                    actions = HabitActions(onCheck = { _, date, _ -> checked = date }),
                )
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.habits_not_today)).assertExists()
        rule.onNodeWithText(habit.title).performClick()
        assertEquals("the off-day habit is markable from Today", today, checked)
    }

    private fun alarms(habitId: Long): Int {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val intent = ExactAlarms.intent(ctx, ExactAlarms.ACTION_HABIT, habitId, 0)
        return shadowOf(am).scheduledAlarms.count { it.operation == intent }
    }
}
