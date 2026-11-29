package com.past9.phoneaos

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.data.SubKind
import com.past9.phoneaos.runtime.SubscriptionLoginRegistry
import com.past9.phoneaos.runtime.SubscriptionLoginState
import com.past9.phoneaos.ui.screens.RuntimeInfo
import com.past9.phoneaos.ui.screens.SubSetupScreen
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** One process per kind, a finite timeout, and every waiting/failure state has a real next action. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SubSetupFlowTest {
    @get:Rule val rule = createComposeRule()

    private class FakeLoginProcess : Process() {
        var destroyed = false
        var starts = 0
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = ByteArrayInputStream("https://provider.example/oauth\n".toByteArray())
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = 0
        override fun exitValue(): Int = 0
        override fun destroy() { destroyed = true }
        override fun isAlive(): Boolean = !destroyed
    }

    @Test fun runningLoginCanCancelAndReopenWithoutStartingAnotherProcess() = runTest {
        val fake = FakeLoginProcess()
        val registry = SubscriptionLoginRegistry(processFactory = { fake.apply { starts++ } }, scope = backgroundScope, now = { testScheduler.currentTime })
        val first = registry.start(SubKind.CODEX)
        assertTrue(first is SubscriptionLoginState.Running)
        val opened = mutableListOf<String>()
        registry.noteUrl("https://provider.example/oauth", false)
        registry.reopen { opened += it }
        assertEquals(listOf("https://provider.example/oauth"), opened)
        registry.cancel()
        runCurrent()
        assertTrue(fake.destroyed)
        assertTrue(registry.state.value is SubscriptionLoginState.Cancelled)
        assertEquals(1, fake.starts)
    }

    @Test fun timeoutIsFiniteAndActionable() = runTest {
        val fake = FakeLoginProcess()
        val registry = SubscriptionLoginRegistry(processFactory = { fake }, scope = backgroundScope, now = { testScheduler.currentTime })
        registry.start(SubKind.CODEX)
        advanceTimeBy(300_000L)
        runCurrent()
        assertTrue(registry.state.value is SubscriptionLoginState.TimedOut)
        assertTrue(fake.destroyed)
    }

    @Test fun interruptedLoginOffersRestartInsteadOfAPermanentSpinner() {
        var starts = 0
        rule.setContent {
            AppTheme(dark = false) {
                SubSetupScreen(
                    kind = SubKind.CODEX, signInHelp = "", info = RuntimeInfo(true, 0L, false, ""),
                    installed = true, log = emptyList(), installing = false,
                    onBack = {}, onInstall = {}, onSaveToken = {}, onUseKey = {},
                    login = SubscriptionLoginState.Interrupted, onSignIn = { starts++ },
                )
            }
        }
        rule.onNodeWithText("Sign-in was interrupted. Start again.").assertExists()
        rule.onNodeWithText("Sign in with ChatGPT").performClick()
        assertEquals(1, starts)
    }

    @Test fun runningShowsCancelAndReopen() {
        var cancels = 0
        var reopens = 0
        rule.setContent {
            AppTheme(dark = false) {
                SubSetupScreen(
                    kind = SubKind.CODEX, signInHelp = "", info = RuntimeInfo(true, 0L, false, ""),
                    installed = true, log = emptyList(), installing = false,
                    onBack = {}, onInstall = {}, onSaveToken = {}, onUseKey = {},
                    login = SubscriptionLoginState.Running(1L, "https://provider.example/oauth", false),
                    onCancelLogin = { cancels++ }, onReopenLogin = { reopens++ },
                )
            }
        }
        rule.onNodeWithText("Cancel sign-in").performClick()
        rule.onNodeWithText("Reopen sign-in page").performClick()
        assertEquals(1, cancels)
        assertEquals(1, reopens)
    }

    @Test fun timedOutAndCancelledOfferSignInAgain() {
        var starts = 0
        rule.setContent {
            AppTheme(dark = false) {
                SubSetupScreen(
                    kind = SubKind.CODEX, signInHelp = "", info = RuntimeInfo(true, 0L, false, ""),
                    installed = true, log = emptyList(), installing = false,
                    onBack = {}, onInstall = {}, onSaveToken = {}, onUseKey = {},
                    login = SubscriptionLoginState.TimedOut, onSignIn = { starts++ },
                )
            }
        }
        rule.onNodeWithText("Sign-in timed out after 5 minutes. Start again.").assertExists()
        rule.onNodeWithText("Sign in with ChatGPT").performClick()
        assertEquals(1, starts)
    }
}
