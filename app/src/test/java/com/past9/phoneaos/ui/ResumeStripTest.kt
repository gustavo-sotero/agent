package com.past9.phoneaos.ui

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.R
import com.past9.phoneaos.plan.ResumeChip
import com.past9.phoneaos.plan.ResumeLine
import com.past9.phoneaos.plan.ResumeStrip
import com.past9.phoneaos.ui.screens.ResumeStripView
import com.past9.phoneaos.ui.screens.resumeChipPhrase
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ResumeStripTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun stripShowsLineAndChipsAndEachChipSendsTheExactPhrase() {
        val clicked = mutableListOf<ResumeChip>()
        val strip = ResumeStrip(1, ResumeLine(9, 1, 1), listOf(
            ResumeChip.Task(7, "Pay rent"), ResumeChip.Habit(8, "Water"), ResumeChip.Idea("Plan the week"),
            ResumeChip.Plan("2026-12-29"),
        ))
        rule.setContent {
            AppTheme(dark = false) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                ResumeStripView(strip) { clicked += it }
            } }
        }
        rule.onNodeWithTag("resume-strip").assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.resume_resume_item, "Pay rent")).performClick()
        rule.onNodeWithText(ctx.getString(R.string.resume_resume_item, "Water")).performClick()
        rule.onNodeWithText("Plan the week").performClick()
        rule.onNodeWithText(ctx.getString(R.string.resume_phrase_plan)).performClick()
        assertEquals(strip.chips, clicked)
        assertEquals("Help me resume the task \"Pay rent\".", resumeChipPhrase(ctx, strip.chips[0]))
        assertEquals("I want to check in the habit \"Water\".", resumeChipPhrase(ctx, strip.chips[1]))
        assertEquals("Plan the week", resumeChipPhrase(ctx, strip.chips[2]))
        assertEquals("Show me my plan for today.", resumeChipPhrase(ctx, strip.chips[3]))
        assertEquals("Show me my lists.", resumeChipPhrase(ctx, ResumeChip.Lists))
    }
}
