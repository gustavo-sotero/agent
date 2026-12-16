package com.past9.phoneaos

import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.plan.NotFit
import com.past9.phoneaos.plan.PlanPreview
import com.past9.phoneaos.plan.PlanPreviewCodec
import com.past9.phoneaos.ui.cards.PlanSheetState
import com.past9.phoneaos.ui.cards.restorePlanSheetState
import com.past9.phoneaos.ui.cards.savePlanSheetState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlanPreviewCodecTest {
    @get:Rule val rule = createComposeRule()
    private val task = TaskRow(
        id = 7, goalId = 3, title = "Draft report", notes = "two pages", status = "doing",
        dueAt = 1_765_000_000_000L, owner = "agent", blocker = "waiting on data",
        createdAt = 1_764_000_000_000L, updatedAt = 1_764_100_000_000L, urgent = true,
        reminder = "insistent", reminderSound = "alarm", reminderRepeatMin = 4, reminderMaxTries = 6,
        reminderRingMs = 9_000, estimateMin = 45, difficulty = "hard", prereq = "collect numbers",
        order = 2, priority = "high", scheduledAt = 1_765_200_000_000L,
        repeatRule = "every:2", seriesId = "series-1", source = "inbox", sourceRef = "inbox:9",
    )

    private val preview = PlanPreview(
        date = "2026-12-15",
        blocks = listOf(
            Block(taskId = 7, title = "Draft report", start = 1_765_111_000_000L, end = 1_765_113_700_000L),
            Block(taskId = null, title = "Break", start = 1_765_114_000_000L, end = 1_765_115_800_000L),
        ),
        notFit = listOf(NotFit(task, neededMin = 90, windowMin = 30)),
        workStart = LocalTime.of(9, 0),
        workEnd = LocalTime.of(17, 30),
        bufferMin = 10,
        excluded = listOf("Done step", "Blocked step"),
        staleClears = listOf("Old plan" to 1_765_000_000_000L, "Another" to 1_765_000_000_001L),
        calendarRead = false,
    )

    @Test fun previewRoundTripsEveryFieldIncludingTaskRow() {
        val back = PlanPreviewCodec.decode(PlanPreviewCodec.encode(preview))
        assertEquals(preview, back)
    }

    @Test fun nullTaskFieldsRoundTrip() {
        val bare = TaskRow(id = 1, title = "Bare", createdAt = 5, updatedAt = 6)
        val p = preview.copy(notFit = listOf(NotFit(bare, 1, 2)), staleClears = emptyList(), excluded = emptyList())
        assertEquals(p, PlanPreviewCodec.decode(PlanPreviewCodec.encode(p)))
    }

    @Test fun corruptOrIncompletePayloadReturnsNull() {
        assertNull(PlanPreviewCodec.decode(null))
        assertNull(PlanPreviewCodec.decode(""))
        assertNull(PlanPreviewCodec.decode("{"))
        assertNull(PlanPreviewCodec.decode("""{"v":99,"date":"x"}"""))
        assertNull(PlanPreviewCodec.decode("""{"v":1,"date":"2026-12-15"}"""))
        assertNull(PlanPreviewCodec.decode("""{"v":1,"date":"x","blocks":[],"notFit":[],"workStart":"bad","workEnd":"17:00","bufferMin":1,"excluded":[]}"""))
    }

    @Test fun sheetStateSavesAndRestoresEveryVariant() {
        assertNull(savePlanSheetState(PlanSheetState.Closed))
        assertNull(restorePlanSheetState(null))
        assertEquals(PlanSheetState.Loading, restorePlanSheetState(savePlanSheetState(PlanSheetState.Loading)))
        assertEquals(PlanSheetState.Failed("nope"), restorePlanSheetState(savePlanSheetState(PlanSheetState.Failed("nope"))))
        assertEquals(PlanSheetState.Unavailable(linked = true), restorePlanSheetState(savePlanSheetState(PlanSheetState.Unavailable(true))))
        assertEquals(PlanSheetState.Unavailable(linked = false), restorePlanSheetState(savePlanSheetState(PlanSheetState.Unavailable(false))))
        assertEquals(PlanSheetState.Ready(preview), restorePlanSheetState(savePlanSheetState(PlanSheetState.Ready(preview))))
    }

    @Test fun corruptSheetStateRestoresNull() {
        assertNull(restorePlanSheetState("{"))
        assertNull(restorePlanSheetState("""{"state":"other"}"""))
        assertNull(restorePlanSheetState("""{"state":"ready","preview":{"bad":true}}"""))
    }

    @Test fun restoredLoadingStartsTheLoadOnceAndDoesNotRestartOnStateChange() {
        var state by androidx.compose.runtime.mutableStateOf<PlanSheetState>(
            restorePlanSheetState(savePlanSheetState(PlanSheetState.Loading))!!
        )
        var restarts = 0
        rule.setContent {
            com.past9.phoneaos.ui.cards.RestartRestoredPlanLoad(state) { restarts++ }
        }
        rule.waitForIdle()
        assertEquals(1, restarts)
        rule.runOnIdle { state = PlanSheetState.Failed("x") }
        rule.waitForIdle()
        assertEquals(1, restarts)
    }

    @Test fun nonLoadingRestoredSheetDoesNotStartALoad() {
        var restarts = 0
        rule.setContent {
            com.past9.phoneaos.ui.cards.RestartRestoredPlanLoad(PlanSheetState.Failed("x")) { restarts++ }
        }
        rule.waitForIdle()
        assertEquals(0, restarts)
    }
}
