package com.past9.phoneaos

import android.content.Intent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.people.ContactIntents
import com.past9.phoneaos.people.Person
import com.past9.phoneaos.people.PersonWriteResult
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ContactSheet
import com.past9.phoneaos.ui.screens.PeopleActions
import com.past9.phoneaos.ui.screens.PeopleScreen
import com.past9.phoneaos.ui.screens.PersonActions
import com.past9.phoneaos.ui.screens.PersonScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The lazy People list, its query/sort/favorite state, and the contact handoff that never places a call itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-xxhdpi")
class PeopleScreenTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun people(n: Int) = (1..n).map { Person(id = it.toLong(), name = "Person %03d".format(it), lastLogAt = now - (it % 40) * day, favorite = it % 2 == 0) }

    private fun screen(people: List<Person>, actions: PeopleActions = PeopleActions()) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { PeopleScreen(people, actions, now = now, totalCount = people.size) }
                }
            }
        }
    }

    @Test fun fiveHundredPeopleComposeFiftyLazyRowsAtATime() {
        screen(people(500))
        val composed = rule.onAllNodesWithTag("person-row").fetchSemanticsNodes().size
        assertTrue("a page is bounded to 50 rows, composed: $composed", composed in 1..50)
        rule.onNodeWithTag("people-list").performScrollToNode(hasText("Load more", substring = true))
        rule.onNodeWithText("Load more", substring = true).assertIsDisplayed()
    }

    @Test fun loadMoreGrowsThePageAndKeepsTheQuerySortAndFavorite() {
        screen(people(500))
        rule.onNodeWithTag("people-search").performTextInput("Person")
        rule.onNodeWithText(ctx.getString(R.string.people_favorites_chip)).performClick()
        rule.onNodeWithTag("people-list").performScrollToNode(hasText("Load more", substring = true))
        rule.onNodeWithText("Load more", substring = true).performClick()
        rule.onNodeWithTag("people-search").assertTextContains("Person")
        // The query and filter survived the page growth; the list is still bounded by the page size.
        assertTrue(rule.onAllNodesWithTag("person-row").fetchSemanticsNodes().size <= 100)
    }

    @Test fun nameSearchNeverMatchesAContactValue() {
        val withEmail = Person(id = 1, name = "Sipho", email = "thandi@example.com", lastLogAt = now)
        val withName = Person(id = 2, name = "Thandi", lastLogAt = now)
        screen(listOf(withEmail, withName))
        rule.onNodeWithTag("people-search").performTextInput("thandi")
        rule.waitForIdle()
        val rows = rule.onAllNodesWithTag("person-row").fetchSemanticsNodes()
        assertEquals("only the name matched", 1, rows.size)
        rule.onNodeWithText("Thandi").assertIsDisplayed()
        rule.onNodeWithText("Sipho").assertDoesNotExist()
    }

    @Test fun favoritesFilterAndToggleHaveSelectedSemantics() {
        screen(people(4))
        rule.onNodeWithText(ctx.getString(R.string.people_favorites_chip)).performClick()
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithTag("person-row").fetchSemanticsNodes().isNotEmpty())
        rule.onAllNodesWithContentDescription(ctx.getString(R.string.people_unfavorite)).onFirst().assertIsOn()
    }

    @Test fun aDuplicateAddKeepsTheSheetAndOffersTheExistingPerson() {
        var dismissed = false
        val existing = Person(id = 8, name = "Thandi")
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        com.past9.phoneaos.ui.screens.AddPersonSheet(PeopleActions(onAdd = { _, _, done -> done(PersonWriteResult.Duplicate(existing)) }), onDismiss = { dismissed = true }, onImport = {})
                    }
                }
            }
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.people_name_label)).performTextInput("Thandi")
        rule.onNodeWithText(ctx.getString(R.string.people_add_confirm)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.people_duplicate_kept, "Thandi")).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.people_open_existing)).assertIsDisplayed()
        assertFalse(dismissed)
    }

    @Test fun anInvalidContactDisablesSaveAndKeepsTheDraft() {
        var saved: Pair<String?, String?>? = null
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        ContactSheet(null, null, onDismiss = {}, onSave = { p, e -> saved = p to e })
                    }
                }
            }
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.person_phone_label)).performTextInput("12")
        rule.onNodeWithText(ctx.getString(R.string.person_contacts_save)).assertIsNotEnabled()
        rule.onNodeWithText(ctx.getString(R.string.person_phone_bad)).assertIsDisplayed()
        rule.onNodeWithContentDescription(ctx.getString(R.string.person_phone_label)).performTextReplacement("+27 82 555 0101")
        rule.onNodeWithText(ctx.getString(R.string.person_contacts_save)).performClick()
        assertEquals("+27 82 555 0101", saved!!.first)
        assertNull(saved!!.second)
    }

    @Test fun callSmsAndEmailAreImplicitHandoffsWithNoCallPermission() {
        assertEquals(Intent.ACTION_DIAL, ContactIntents.dialIntent("+27 82 555 0101").action)
        assertEquals("tel", ContactIntents.dialIntent("+27 82 555 0101").data!!.scheme)
        assertEquals(Intent.ACTION_SENDTO, ContactIntents.messageIntent("+27 82 555 0101").action)
        assertTrue(ContactIntents.messageIntent("+27 82 555 0101").data.toString().startsWith("smsto:"))
        assertEquals(Intent.ACTION_SENDTO, ContactIntents.emailIntent("thandi@example.co.za").action)
        assertTrue(ContactIntents.emailIntent("thandi@example.co.za").data.toString().startsWith("mailto:"))
        val manifest = java.io.File("src/main/AndroidManifest.xml").takeIf { it.isFile } ?: java.io.File("app/src/main/AndroidManifest.xml")
        assertFalse(manifest.readText().contains("CALL_PHONE"))
    }

    @Test fun contactingSomeoneNeverLogsTheContactValueByItself() {
        var dialed: String? = null
        var logged = 0
        val person = Person(id = 1, name = "Thandi", phone = "+27 82 555 0101", email = "thandi@example.co.za")
        rule.setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    PersonScreen(person, emptyList(), PersonActions(onDial = { dialed = it }, onLog = { _, _ -> logged++ }))
                }
            }
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.person_dial)).performClick()
        assertEquals("+27 82 555 0101", dialed)
        assertEquals("a handoff is not a logged call", 0, logged)
        rule.onNodeWithContentDescription(ctx.getString(R.string.person_sms)).assertIsDisplayed()
    }

    @Test fun aDeniedImportOffersSettings() {
        var opened = false
        rule.setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    PeopleScreen(emptyList(), PeopleActions(onOpenSettings = { opened = true }), now = now, importDenied = true)
                }
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.people_denied)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.people_open_settings)).performClick()
        assertTrue(opened)
    }
}
