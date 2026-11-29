package com.past9.phoneaos

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.plan.NotFit
import com.past9.phoneaos.plan.Proposal
import com.past9.phoneaos.ui.cards.PlanProposalCard
import com.past9.phoneaos.ui.screens.HomeActions
import com.past9.phoneaos.ui.screens.HomeScreen
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Home with an applied plan and the proposal card itself, light and dark.
 * PNGs land in app/build/design/home-timeline-*.png and plan-card-*.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PlanShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()

    private val zone: ZoneId = ZoneId.systemDefault()
    private val day = LocalDate.of(2026, 11, 24)
    private fun at(hour: Int, minute: Int, addDays: Long = 0) =
        day.plusDays(addDays).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private val blocks = listOf(
        Block(71, "Book the van", at(9, 0), at(9, 40)),
        Block(72, "Pack the kitchen", at(9, 50), at(11, 20)),
        Block(73, "Move the boxes", at(13, 0), at(14, 30)),
    )
    private val proposal = Proposal(
        blocks = blocks.take(2),
        naoCabe = listOf(NotFit(TaskRow(title = "Move the boxes", estimateMin = 480), 480, 120)),
    )

    private fun start(content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent { AppTheme(dark = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() } } }
        rule.mainClock.advanceTimeBy(900)
    }

    private fun cap(name: String) {
        File("build/design").mkdirs()
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun homeTimeline() {
        val state = HomeState(agentName = "Your agent", userName = "Sam", now = at(8, 30), timeline = blocks)
        start { HomeScreen(state, HomeActions()) }
        cap("home-timeline")
    }

    @Test fun proposalCard() {
        start { Column(Modifier.padding(16.dp)) { PlanProposalCard("Tue 24 Nov", proposal, {}, {}) } }
        cap("plan-card")
    }

    /** D2: the sheet's non-ready states, side by side. */
    @Test fun planStates() {
        val empty = com.past9.phoneaos.plan.PlanPreview(
            date = "Tue 24 Nov", blocks = emptyList(), notFit = emptyList(),
            workStart = java.time.LocalTime.of(9, 0), workEnd = java.time.LocalTime.of(18, 0), bufferMin = 10,
        )
        start {
            Column(Modifier.padding(16.dp)) {
                com.past9.phoneaos.ui.cards.PlanSheet(com.past9.phoneaos.ui.cards.PlanSheetState.Failed("The planner did not answer."), {}, {}, {}, {})
                com.past9.phoneaos.ui.cards.PlanSheet(com.past9.phoneaos.ui.cards.PlanSheetState.Unavailable(linked = true), {}, {}, {}, {})
                com.past9.phoneaos.ui.cards.PlanSheet(com.past9.phoneaos.ui.cards.PlanSheetState.Ready(empty), {}, {}, {}, {})
            }
        }
        cap("plan-states")
    }
}
