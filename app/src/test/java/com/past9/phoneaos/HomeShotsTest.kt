package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.screens.CommitmentCard
import com.past9.phoneaos.ui.screens.HomeActions
import com.past9.phoneaos.ui.screens.HomeScreen
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The four-block Home at 390 wide, light and dark: a busy day and a day with nothing on it yet.
 * PNGs land in app/build/design/home-*.png and home-empty-*.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class HomeShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()

    private val now = System.currentTimeMillis()
    private val busy = HomeState(
        agentName = "Your agent",
        userName = "Sam",
        status = AgentStatus(),
        items = listOf(
            ChatItem(1, "question", "APPROVAL|Send the quote to the client|To: client@example.com", JSONObject().put("remoteKind", "approval").toString(), now),
            ChatItem(2, "question", "Which colour for the cover?", JSONObject().put("options", JSONArray(listOf("Blue", "Green"))).put("whyBy", "Design the cover").put("why", "a helper is waiting on this").toString(), now),
            ChatItem(3, "agent", "The quote is ready. I checked the numbers and the delivery date works.", "{}", now + 1),
        ),
        tasks = listOf(
            TaskRow(id = 10, title = "Book the venue", owner = "agent", status = "blocked", blocker = "The booking site wants your ID number", createdAt = now),
            TaskRow(id = 11, title = "Renew the car licence", dueAt = now + 3_600_000L, createdAt = now),
            TaskRow(id = 12, title = "Call the plumber about the geyser", createdAt = now + 1),
            TaskRow(id = 13, title = "Send the signed contract", createdAt = now + 2),
        ),
        nextCommitment = CommitmentCard("Design review with Ana", now + 5_400_000L, "Leave in 20 min", 90),
        now = now,
    )

    private fun state(empty: Boolean) = if (empty) HomeState(userName = "Sam", now = now) else busy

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

    @Test fun busyDay() { start { HomeScreen(busy, HomeActions(onBack = {})) }; cap("home") }

    @Test fun commitmentCard() {
        RuntimeEnvironment.setQualifiers("w390dp-h1400dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent { AppTheme(dark = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { HomeScreen(busy, HomeActions(onBack = {})) } } }
        rule.mainClock.advanceTimeBy(900)
        cap("home-commitment")
    }

    @Test fun emptyDay() { start { HomeScreen(state(empty = true), HomeActions(onBack = {})) }; cap("home-empty") }
}
