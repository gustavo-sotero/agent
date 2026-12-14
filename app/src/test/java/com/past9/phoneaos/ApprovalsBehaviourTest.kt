package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ApprovalRisk
import com.past9.phoneaos.ui.screens.Approvals
import com.past9.phoneaos.ui.screens.ApprovalsActions
import com.past9.phoneaos.ui.screens.ApprovalsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The queue after process death: a local row whose waiter is gone can only be cleared, while a linked row is still
 * decidable and the badge never counts the expired ones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ApprovalsBehaviourTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

    private fun ask(id: Long, details: String = "Send the report to Ana", meta: String = "{}") =
        ChatItem(id = id, kind = "approval", text = "APPROVAL|Send the report|$details", meta = meta)

    private fun show(views: List<com.past9.phoneaos.ui.screens.ApprovalView>, actions: ApprovalsActions) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        ApprovalsScreen(views, actions)
                    }
                }
            }
        }
    }

    @Test
    fun aLiveLocalRowIsDecidable() {
        val view = Approvals.views(listOf(ask(1)), setOf(1)).single()
        assertTrue(view.live)
        assertFalse(view.expired)

        var decided: Pair<Long, String>? = null
        show(listOf(view), ApprovalsActions(onAnswer = { id, option -> decided = id to option }))
        rule.onNodeWithTag("approval-approve").performClick()
        assertEquals(1L to "Approve", decided)
    }

    @Test
    fun aStaleLocalRowIsExpiredAndCanOnlyBeCleared() {
        val view = Approvals.views(listOf(ask(2)), emptySet()).single()
        assertTrue(view.expired)
        assertEquals(0, Approvals.views(listOf(view.item), emptySet()).count { !it.expired })

        var cleared: Long? = null
        show(listOf(view), ApprovalsActions(onClear = { id -> cleared = id }))
        rule.onNodeWithText(str(R.string.approvals_expired)).assertIsDisplayed()
        rule.onNodeWithTag("approval-approve").assertDoesNotExist()
        rule.onNodeWithText(str(R.string.approvals_clear)).performClick()
        assertEquals(2L, cleared)
    }

    @Test
    fun aLinkedRowStaysDecidableWithoutALocalWaiter() {
        val view = Approvals.views(listOf(ask(3, meta = """{"rid":"task-9"}""")), emptySet()).single()
        assertTrue(view.live)
        assertFalse(view.expired)
    }

    @Test
    fun theRisksComeFromTheMetaOrTheDetails() {
        val explicit = Approvals.views(listOf(ask(4, meta = """{"risk":"deletes,sends"}""")), setOf(4)).single()
        assertEquals(listOf(ApprovalRisk.Deletes, ApprovalRisk.Sends), explicit.risks)
        val derived = Approvals.views(listOf(ask(5, details = "Delete the old backups")), setOf(5)).single()
        assertEquals(listOf(ApprovalRisk.Deletes), derived.risks)
        val command = Approvals.views(listOf(ask(6, details = "$ rm -rf /tmp/old")), setOf(6)).single()
        assertEquals(listOf(ApprovalRisk.Command), command.risks)
    }

    @Test
    fun aClearedRowLeavesTheQueue() {
        val cleared = ask(7, meta = """{"cleared":true}""")
        assertTrue(Approvals.views(listOf(cleared), setOf(7)).isEmpty())
    }

    @Test
    fun anAnsweredRowLeavesTheQueue() {
        val answered = ask(8, meta = """{"answer":"Approve"}""")
        assertTrue(Approvals.views(listOf(answered), setOf(8)).isEmpty())
    }

    @Test
    fun theHeaderCountsOnlyTheLiveOnes() {
        val views = Approvals.views(listOf(ask(9), ask(10)), setOf(9))
        show(views, ApprovalsActions())
        rule.onNodeWithText(str(R.string.approvals_waiting, 1)).assertIsDisplayed()
        rule.onAllNodesWithText(str(R.string.approvals_empty)).assertCountEquals(0)
    }
}
