package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.AgentEventRow
import com.past9.phoneaos.ui.screens.ActivityScreen
import com.past9.phoneaos.ui.screens.AutonomyActions
import com.past9.phoneaos.ui.screens.AutonomyScreen
import com.past9.phoneaos.ui.screens.AutonomyState
import com.past9.phoneaos.ui.screens.CheckoutApprovalCard
import com.past9.phoneaos.ui.screens.CheckoutApprovalState
import com.past9.phoneaos.ui.screens.CheckoutTrackingCard
import com.past9.phoneaos.ui.screens.CheckoutTrackingState
import com.past9.phoneaos.ui.screens.GuardianActions
import com.past9.phoneaos.ui.screens.GuardianScreen
import com.past9.phoneaos.ui.screens.GuardianState
import com.past9.phoneaos.ui.screens.LibraryActions
import com.past9.phoneaos.ui.screens.LibraryScreen
import com.past9.phoneaos.ui.screens.LibraryState
import com.past9.phoneaos.ui.screens.MailActions
import com.past9.phoneaos.ui.screens.MailScreen
import com.past9.phoneaos.ui.screens.MailState
import com.past9.phoneaos.ui.screens.MeetingActions
import com.past9.phoneaos.ui.screens.MeetingScreen
import com.past9.phoneaos.ui.screens.MeetingState
import com.past9.phoneaos.ui.screens.RemoteBrowserActions
import com.past9.phoneaos.ui.screens.RemoteBrowserScreen
import com.past9.phoneaos.ui.screens.RemoteBrowserState
import com.past9.phoneaos.ui.screens.RoomsActions
import com.past9.phoneaos.ui.screens.RoomsScreen
import com.past9.phoneaos.ui.screens.RoomsState
import com.past9.phoneaos.ui.screens.SentinelActions
import com.past9.phoneaos.ui.screens.SentinelScreen
import com.past9.phoneaos.ui.screens.SentinelState
import com.past9.phoneaos.ui.screens.ServerSettingsActions
import com.past9.phoneaos.ui.screens.ServerSettingsScreen
import com.past9.phoneaos.ui.screens.ServerSettingsState
import com.past9.phoneaos.ui.screens.VaultActions
import com.past9.phoneaos.ui.screens.VaultMetaView
import com.past9.phoneaos.ui.screens.VaultScreen
import com.past9.phoneaos.ui.screens.VaultState
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Task 15.2: light/dark screenshots for the completion-plan A6/A7 screens (deterministic state, no network). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CompletionScreensShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params(): List<Array<Any>> = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    @get:Rule val rule = createComposeRule()

    private fun start(content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
            }
        }
        rule.mainClock.advanceTimeBy(900)
    }

    private fun cap(name: String) {
        val dir = File(System.getProperty("user.dir"), "../docs/design/completion").canonicalFile
        dir.mkdirs()
        rule.onRoot().captureRoboImage(File(dir, "$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun serverSettings() {
        start {
            ServerSettingsScreen(
                ServerSettingsState(loading = false, configured = true, url = "https://agent.example", email = "me@example.com"),
                ServerSettingsActions(),
            )
        }
        cap("completion-server-settings")
    }

    @Test fun autonomy() {
        start { AutonomyScreen(AutonomyState(), AutonomyActions()) }
        cap("completion-autonomy")
    }

    @Test fun activity() {
        val now = 1_800_000_000_000L
        start {
            ActivityScreen(
                events = listOf(AgentEventRow(1, now - 60_000, "routine", 1, "Morning brief", "done", "ok")),
                now = now,
                onBack = {},
                onOpen = {},
                policyVersion = 1,
                policyRules = 2,
            )
        }
        cap("completion-activity")
    }

    @Test fun mail() {
        start { MailScreen(MailState(loading = false, configured = true), MailActions()) }
        cap("completion-mail")
    }

    @Test fun library() {
        start { LibraryScreen(LibraryState(loading = false, configured = true), LibraryActions()) }
        cap("completion-library")
    }

    @Test fun sentinel() {
        start { SentinelScreen(SentinelState(loading = false, configured = true), SentinelActions()) }
        cap("completion-sentinel")
    }

    @Test fun guardian() {
        start { GuardianScreen(GuardianState(loading = false, serverConfigured = true), GuardianActions()) }
        cap("completion-guardian")
    }

    @Test fun meeting() {
        start { MeetingScreen(MeetingState(loading = false, configured = true), MeetingActions()) }
        cap("completion-meeting")
    }

    @Test fun rooms() {
        start { RoomsScreen(RoomsState(loading = false, configured = true), RoomsActions()) }
        cap("completion-rooms")
    }

    @Test fun remoteBrowser() {
        start { RemoteBrowserScreen(RemoteBrowserState(loading = false, configured = true), RemoteBrowserActions()) }
        cap("completion-remote-browser")
    }

    @Test fun vault() {
        start {
            VaultScreen(
                VaultState(
                    loading = false,
                    serverConfigured = true,
                    local = listOf(VaultMetaView("v1", "GitHub", "https://github.com", "password", true)),
                ),
                VaultActions(),
            )
        }
        cap("completion-vault")
    }

    @Test fun checkoutApproval() {
        start {
            CheckoutApprovalCard(
                CheckoutApprovalState(
                    id = "co-1",
                    merchant = "Shop Example",
                    totalCents = 12990,
                    currency = "BRL",
                    items = listOf("Coffee", "Bread"),
                    origin = "https://shop.example",
                    capturedAt = 1_800_000_000_000L,
                    biometricConfirmed = true,
                ),
                onApprove = {},
                onDeny = {},
            )
        }
        cap("completion-checkout-approval")
    }

    @Test fun checkout() {
        start {
            CheckoutTrackingCard(
                CheckoutTrackingState(
                    source = "email",
                    merchant = "Shop Example",
                    totalMinor = 12990,
                    currency = "BRL",
                    capturedOrigin = "https://shop.example",
                    receiptId = "rcpt-1",
                    guardianId = "g1",
                    libraryItemId = "lib-1",
                ),
            )
        }
        cap("completion-checkout")
    }
}
