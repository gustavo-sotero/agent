package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.machines.Machine
import com.past9.phoneaos.machines.MachineCommitResult
import com.past9.phoneaos.machines.MachineDraft
import com.past9.phoneaos.machines.MachineFailure
import com.past9.phoneaos.machines.MachineStatus
import com.past9.phoneaos.machines.MachineTestAttempt
import com.past9.phoneaos.machines.MachineTestResult
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.MachineActions
import com.past9.phoneaos.ui.screens.MachineSheet
import com.past9.phoneaos.ui.screens.MachinesSheet
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Machine status, Retest, and a test that must succeed before anything is saved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MachineSheetTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private val lab = Machine("a1", "Uni lab", "login.cs.example.edu", 22, "sdlamini001", about = "Linux 5.15 · 64 cores")
    private val vps = Machine("b2", "Build server", "203.0.113.20", 2222, "deploy", com.past9.phoneaos.machines.MachineAuth.NEW_KEY, about = "Linux 6.8 · 8 cores")

    @Before fun unconfined() { Loads.io = Dispatchers.Unconfined }
    @After fun reset() { Loads.io = Dispatchers.IO }

    private fun showList(status: Map<String, MachineStatus>, actions: MachineActions = MachineActions()) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize()) { MachinesSheet(listOf(lab, vps), actions, {}, {}, checkOnOpen = false, initialStatus = status) }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun showSheet(existing: Machine, actions: MachineActions, result: MachineTestResult? = null) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize()) { MachineSheet(existing, listOf(lab, vps), actions, {}, {}, initialResult = result) }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun statusShowsLocalizedReasonAndCheckedTime() {
        val at = System.currentTimeMillis()
        showList(mapOf("a1" to MachineStatus(MachineTestResult.Failure(MachineFailure.TIMEOUT, at, 40_000), at)))
        rule.onNodeWithText(s(R.string.machines_reason_timeout)).assertExists()
        rule.onNodeWithText(s(R.string.machines_checked_at, com.past9.phoneaos.ui.relativeTimeText(ctx, at)), substring = true).assertExists()
    }

    @Test fun retestRunsAndUpdatesStatus() {
        var retests = 0
        val at = System.currentTimeMillis()
        showList(
            mapOf("a1" to MachineStatus(MachineTestResult.Success("Linux 5.15", "SHA256:x", at, 10), at)),
            MachineActions(onRetest = { retests++; MachineTestResult.Failure(MachineFailure.AUTH, at, 20) }),
        )
        rule.onAllNodesWithTag("machine-retest")[0].performClick()
        rule.waitForIdle()
        assertEquals(1, retests)
        rule.onNodeWithText(s(R.string.machines_reason_auth)).assertExists()
    }

    @Test fun statusDoesNotRenderRawExceptionText() {
        val at = System.currentTimeMillis()
        showList(mapOf("a1" to MachineStatus(MachineTestResult.Failure(MachineFailure.UNREACHABLE, at, 50), at)))
        rule.onNodeWithText("Couldn't reach Home PC", substring = true).assertDoesNotExist()
        rule.onNodeWithText("java.net", substring = true).assertDoesNotExist()
    }

    @Test fun trustedRiskCopyStillExplainsBothStates() {
        showSheet(lab, MachineActions(onSavedSecretAvailable = { _, _ -> true }))
        rule.onNodeWithText(s(R.string.machines_trusted_off), useUnmergedTree = true).assertExists()
        rule.onNode(androidx.compose.ui.test.isToggleable()).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.machines_trusted_on), useUnmergedTree = true).assertExists()
    }

    @Test fun machineAboutUsesLocalizedPlural() {
        val at = System.currentTimeMillis()
        showList(mapOf("a1" to MachineStatus(MachineTestResult.Success("Linux 6.8 · 16 cores", "SHA256:x", at, 10), at)))
        rule.onNodeWithText(s(R.string.machines_cores, 16), substring = true, useUnmergedTree = true).assertExists()
    }

    @Test fun historyLimitsAreDisclosed() {
        val at = System.currentTimeMillis()
        val actions = MachineActions(
            onSavedSecretAvailable = { _, _ -> true },
            onHistory = { listOf(com.past9.phoneaos.machines.MachineCommand(at, "ls -la", 0, false, 12)) },
        )
        showSheet(lab, actions)
        rule.onNodeWithText(s(R.string.machines_history_limits)).performScrollTo().assertExists()
        rule.onNodeWithText("ls -la").performScrollTo().assertExists()
    }

    @Test fun keyImportIsOfferedForAKeyMachine() {
        val keyMachine = lab.copy(auth = com.past9.phoneaos.machines.MachineAuth.KEY)
        showSheet(keyMachine, MachineActions(onSavedSecretAvailable = { _, _ -> true }, onPublicKey = { "ssh-ed25519 AAAA" }))
        rule.onNodeWithText(s(R.string.machines_import_key)).performScrollTo().assertExists()
    }

    @Test fun failedTestOffersNoSaveAndCommitsNothing() {
        var commits = 0
        var tests = 0
        val actions = MachineActions(
            onTest = { draft: MachineDraft -> tests++; MachineTestAttempt(draft, MachineTestResult.Failure(MachineFailure.AUTH, 1L, 10L)) },
            onCommit = { commits++; MachineCommitResult.Failed(MachineFailure.STORAGE) },
            onSavedSecretAvailable = { _, _ -> true },
        )
        showSheet(lab, actions)
        rule.onNodeWithText(s(R.string.machines_test)).performClick()
        rule.waitForIdle()
        assertEquals(1, tests)
        assertEquals(0, commits)
        rule.onNodeWithText(s(R.string.machines_reason_auth)).assertExists()
        rule.onNodeWithText(s(R.string.machines_test)).assertExists()
        rule.onNodeWithText(s(R.string.machines_save)).assertDoesNotExist()
    }
}
