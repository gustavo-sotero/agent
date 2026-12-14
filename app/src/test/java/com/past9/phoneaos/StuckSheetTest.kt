package com.past9.phoneaos

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.system.StuckInputs
import com.past9.phoneaos.system.StuckItem
import com.past9.phoneaos.system.StuckKind
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.screens.StuckSheet
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The stuck sheet lists what is wrong, repairs one row or all of them, and keeps a failure visible. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class StuckSheetTest {
    @get:Rule val rule = createComposeRule()

    @Before fun unconfinedLoads() { Loads.io = Dispatchers.Unconfined }
    @After fun restoreLoads() { Loads.io = Dispatchers.IO }

    private val now = 1_800_000_000_000L
    private fun str(id: Int, vararg a: Any): String = RuntimeEnvironment.getApplication().getString(id, *a)

    private fun snoozed() = InboxItemRow(
        id = 2, source = "notification", sourceRef = "x", title = "Message", receivedAt = now - 86_400_000,
        state = "snoozed", snoozedUntil = now - 60 * 60_000L, createdAt = now - 86_400_000,
    )

    private fun inputs(inbox: List<InboxItemRow>) = StuckInputs(
        now = now, focus = null, inbox = inbox, routines = emptyList(), ledger = { null },
        lastDue = { _, _ -> null }, helpers = emptyList(), liveHelperIds = emptySet(), lastHelperMove = { 0L },
    )

    private fun show(load: suspend () -> StuckInputs, repair: suspend (StuckItem) -> Boolean = { true }) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    StuckSheet(onDismiss = {}, load = { load() }, repair = { _, s -> repair(s) })
                }
            }
        }
    }

    @Test fun whileTheScanRunsTheSheetSaysItIsLoading() {
        show(load = { awaitCancellation() })
        rule.onNodeWithText(str(R.string.stuck_loading)).assertExists()
        rule.onNodeWithText(str(R.string.stuck_all_clear)).assertDoesNotExist()
    }

    @Test fun aStuckRowShowsItsNameAndKindAndRepairsOnce() {
        var repairedAny = false
        val repaired = mutableListOf<StuckKind>()
        show(load = { if (repairedAny) inputs(emptyList()) else inputs(listOf(snoozed())) }, repair = { s ->
            repaired += s.kind
            repairedAny = true
            true
        })
        rule.waitUntil(3_000) {
            rule.onAllNodesWithText(str(R.string.stuck_count, 1)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText(str(R.string.stuck_count, 1)).assertExists()
        rule.onNodeWithText("Message").assertExists()
        rule.onNodeWithText(str(R.string.stuck_snooze)).assertExists()
        rule.onNodeWithText(str(R.string.rel_fix_it)).performClick()
        rule.waitUntil(3_000) { repaired.size == 1 }
        assertEquals(listOf(StuckKind.SNOOZE), repaired)
        rule.waitUntil(3_000) {
            rule.onAllNodesWithText(str(R.string.stuck_all_clear)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Message").assertDoesNotExist()
    }

    @Test fun fixAllRepairsEveryRow() {
        val repaired = mutableListOf<Long>()
        var repairedAny = false
        show(load = { if (repairedAny) inputs(emptyList()) else inputs(listOf(snoozed(), snoozed().copy(id = 9, title = "Other"))) },
            repair = { s -> repaired += s.id; repairedAny = true; true })
        rule.waitUntil(3_000) {
            rule.onAllNodesWithText(str(R.string.stuck_fix_all)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText(str(R.string.stuck_fix_all)).performClick()
        rule.waitUntil(3_000) { repaired.size == 2 }
        assertEquals(listOf(2L, 9L), repaired)
        rule.waitUntil(3_000) {
            rule.onAllNodesWithText(str(R.string.stuck_all_clear)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun aFailedRepairKeepsTheRowAndSaysWhy() {
        show(load = { inputs(listOf(snoozed())) }, repair = { false })
        rule.waitUntil(3_000) {
            rule.onAllNodesWithText(str(R.string.rel_fix_it)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText(str(R.string.rel_fix_it)).performClick()
        rule.waitUntil(3_000) {
            rule.onAllNodesWithText(str(R.string.stuck_fix_failed)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Message").assertExists()
    }
}
