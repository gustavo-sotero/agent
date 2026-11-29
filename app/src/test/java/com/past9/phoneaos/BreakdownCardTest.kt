package com.past9.phoneaos

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.tools.breakdown.ProposedStep
import com.past9.phoneaos.ui.cards.StepProposalCard
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The proposal card's three answers, each one a chat instruction - the card itself never writes a task. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BreakdownCardTest {
    @get:Rule val rule = createComposeRule()

    private val steps = listOf(
        ProposedStep("Book the van", 10, "easy", ""),
        ProposedStep("Pack the kitchen", 45, "medium", "Book the van"),
        ProposedStep("Move the boxes", 30, "hard", "Pack the kitchen"),
    )

    @Test fun theCardOffersAllThreeAnswers() {
        rule.setContent { AppTheme { StepProposalCard("Move house", steps, {}) } }
        listOf("Add all", "Edit", "Only the first").forEach { rule.onNodeWithText(it).assertExists() }
        rule.onNodeWithText("Book the van").assertExists()
    }

    @Test fun addAllSendsEveryStepThroughTheAgent() {
        var sent: String? = null
        rule.setContent { AppTheme { StepProposalCard("Move house", steps, { sent = it }) } }
        rule.onNodeWithText("Add all").performClick()
        val message = sent!!
        assertTrue(message.contains("task_add"))
        steps.forEach { assertTrue(message.contains(it.title)) }
    }

    @Test fun firstOnlyLeavesTheOtherStepsOut() {
        var sent: String? = null
        rule.setContent { AppTheme { StepProposalCard("Move house", steps, { sent = it }) } }
        rule.onNodeWithText("Only the first").performClick()
        val message = sent!!
        assertTrue(message.contains("Book the van"))
        assertFalse(message.contains("Pack the kitchen"))
        assertFalse(message.contains("Move the boxes"))
    }

    @Test fun editAsksBeforeAdding() {
        var sent: String? = null
        rule.setContent { AppTheme { StepProposalCard("Move house", steps, { sent = it }) } }
        rule.onNodeWithText("Edit").performClick()
        val message = sent!!
        assertTrue(message.contains("Ask me what to change"))
        assertTrue(message.contains("Move the boxes"))
    }
}
