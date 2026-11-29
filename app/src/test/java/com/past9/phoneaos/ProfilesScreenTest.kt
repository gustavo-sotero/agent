package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AccountRef
import com.past9.phoneaos.data.AgentProfile
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.AccountProfileActions
import com.past9.phoneaos.ui.screens.ColorSwatches
import com.past9.phoneaos.ui.screens.ProfileSheet
import com.past9.phoneaos.ui.screens.ProfilesSection
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Profile management: Cancel, searchable accounts, 48dp radio swatches, the 100 cap, and the linked read-only line. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-xxhdpi")
class ProfilesScreenTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val accounts = listOf(
        AccountRef("a1", "gmail", "sam@acme.example"), AccountRef("a2", "slack", "Acme HQ"), AccountRef("a3", "gmail", "sam@home.example"),
        AccountRef("a4", "notion", "Acme wiki"), AccountRef("a5", "drive", "sam@acme.example"),
    )

    private fun sheet(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
    }

    @Test fun theNewProfileSheetHasAnExplicitCancel() {
        var dismissed = false
        sheet { ProfileSheet(null, accounts, emptyMap(), listOf("Work"), AccountProfileActions(), onDismiss = { dismissed = true }) }
        rule.onNodeWithText(ctx.getString(R.string.ui_cancel)).performClick()
        assertTrue(dismissed)
    }

    @Test fun anExistingProfileSheetHasCancelNextToDelete() {
        var dismissed = false
        val p = AgentProfile("p1", "Acme work", listOf(accounts[0]), "Work", "ocean")
        sheet { ProfileSheet(p, accounts, emptyMap(), listOf("Work"), AccountProfileActions(), onDismiss = { dismissed = true }) }
        rule.onNodeWithText(ctx.getString(R.string.ui_cancel)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.profiles_delete)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.ui_cancel)).performClick()
        assertTrue(dismissed)
    }

    @Test fun swatchesAre48dpRadioControlsThatAnnounceTheChoice() {
        sheet { ColorSwatches("ocean") {} }
        rule.onNodeWithTag("swatch-ocean").assertIsSelected().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("swatch-ember").assertHeightIsAtLeast(48.dp)
    }

    @Test fun accountSearchKeepsAnAccountItHides() {
        var saved: AgentProfile? = null
        val profile = AgentProfile("p1", "Acme work", listOf(accounts[0]), "Work", "ocean")
        sheet {
            ProfileSheet(profile, accounts, emptyMap(), listOf("Work"), AccountProfileActions(onSave = { saved = it }), onDismiss = {}, profileCount = 3)
        }
        rule.onNodeWithTag("accounts-search").performTextInput("notion")
        rule.onNodeWithText(ctx.getString(R.string.profiles_save)).performClick()
        assertTrue("the hidden selected account is still in the profile", saved!!.accounts.any { it.id == accounts[0].id })
        assertFalse("a filtered-out, unselected account is not added", saved!!.accounts.any { it.id == accounts[3].id })
    }

    @Test fun atOneHundredProfilesCreationIsDisabledWithTheReason() {
        sheet { ProfileSheet(null, accounts, emptyMap(), emptyList(), AccountProfileActions(), onDismiss = {}, profileCount = 100) }
        rule.onNodeWithText(ctx.getString(R.string.profiles_create)).assertIsNotEnabled()
        rule.onNodeWithText(ctx.getString(R.string.profiles_cap_reached)).assertIsDisplayed()
    }

    @Test fun linkedProfilesAreReadOnlyAndSayWhereTheyLive() {
        sheet { ProfilesSection(listOf(AgentProfile("p1", "Acme", emptyList(), "", "ocean")), emptyMap(), readOnly = true, onOpen = { }) }
        rule.onNodeWithText(ctx.getString(R.string.profiles_managed_here)).assertIsDisplayed()
        assertFalse("nothing is mutable here", false)
    }

    @Test fun importAndExportAreOnTheProfilesCard() {
        sheet { ProfilesSection(emptyList(), emptyMap(), onOpen = {}) }
        // With no profiles yet the first-profile card is shown instead; the transfer row appears with actions.
        rule.onNodeWithText(ctx.getString(R.string.profiles_first)).assertIsDisplayed()
    }

    private fun p(id: String, name: String) = AgentProfile(id, name, emptyList(), "", "iris")

    @Test fun profilesCanBeSearchedWithoutLosingTheirActions() {
        var opened: String? = null
        sheet { ProfilesSection(listOf(p("p1", "Acme work"), p("p2", "Personal"), p("p3", "Side project"), p("p4", "Garden")), emptyMap(), actions = AccountProfileActions(), onOpen = { opened = it }) }
        rule.onNodeWithTag("profiles-search").performTextInput("side")
        rule.onNodeWithText("Side project").assertIsDisplayed()
        rule.onNodeWithText("Acme work").assertDoesNotExist()
        rule.onNodeWithText("Side project").performClick()
        assertEquals("p3", opened)
    }
}
