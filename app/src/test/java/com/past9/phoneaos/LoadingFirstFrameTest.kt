package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.ui.screens.FocusActionsUi
import com.past9.phoneaos.ui.screens.FocusScreen
import com.past9.phoneaos.ui.screens.FocusUi
import com.past9.phoneaos.ui.screens.HabitActions
import com.past9.phoneaos.ui.screens.HabitsScreen
import com.past9.phoneaos.ui.screens.HomeActions
import com.past9.phoneaos.ui.screens.HomeScreen
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.screens.InboxActions
import com.past9.phoneaos.ui.screens.InboxScreen
import com.past9.phoneaos.places.PlaceEnvironment
import com.past9.phoneaos.ui.screens.PlaceActions
import com.past9.phoneaos.ui.screens.PlacesScreen
import com.past9.phoneaos.ui.screens.RoutineActions
import com.past9.phoneaos.ui.screens.RoutinesScreen
import com.past9.phoneaos.ui.screens.WikiPageScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.DayOfWeek

/**
 * The first frame of a list screen says it is reading, not that there is nothing (audit C.11). Before this, Focus
 * offered "start a block", Places said the phone cannot do places, and Habits claimed nothing was due — all while the
 * query was still running.
 *
 * Proof boundary: a direct-composable UI proof with injected loading state; it does not mount the real route or
 * loaders. End-to-end wiring is device-only (reliability batch 3 manual checks).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class LoadingFirstFrameTest {
    @get:Rule val rule = createComposeRule()

    private fun show(content: @Composable () -> Unit) {
        rule.setContent { AppTheme(dark = false) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() } } }
        rule.waitForIdle()
    }

    private fun assertReading() = rule.onNodeWithTag("state-loading").assertIsDisplayed()

    @Test fun focusSaysItIsReadingBeforeTheDayLands() {
        show {
            FocusScreen(
                s = FocusUi(null, emptyList()),
                actions = FocusActionsUi(onBack = {}, onStart = { _, _ -> }, onPause = {}, onResume = {}, onExtend = {}, onStop = { _, _ -> }),
                loading = true,
            )
        }
        assertReading()
        val app = RuntimeEnvironment.getApplication()
        rule.onAllNodesWithText(app.getString(R.string.focus_empty)).assertCountEquals(0)
    }

    @Test fun inboxSaysItIsReadingBeforeTheFirstPage() {
        show { InboxScreen(items = emptyList(), actions = InboxActions(), loading = true) }
        assertReading()
        // A count over a page that has not returned is a guess (same rule as the Habits header).
        val app = RuntimeEnvironment.getApplication()
        rule.onAllNodesWithText(app.getString(R.string.inbox_count, 0)).assertCountEquals(0)
    }

    @Test fun habitsSaysItIsReadingBeforeTheList() {
        show { HabitsScreen(habits = emptyList(), marks = emptyMap(), weekStart = DayOfWeek.MONDAY, actions = HabitActions(), loading = true) }
        assertReading()
        val app = RuntimeEnvironment.getApplication()
        // A list still being read has no count and no empty state; it used to say "0/0" over the spinner.
        rule.onAllNodesWithText(app.getString(R.string.habits_empty)).assertCountEquals(0)
        rule.onAllNodesWithText("0/0").assertCountEquals(0)
    }

    @Test fun routinesSaysItIsReadingBeforeTheList() {
        show { RoutinesScreen(routines = emptyList(), actions = RoutineActions(), loading = true) }
        assertReading()
        // "No routines" over a read that has not returned would be the same lie C.11 describes.
        val app = RuntimeEnvironment.getApplication()
        rule.onAllNodesWithText(app.getString(R.string.routines_empty)).assertCountEquals(0)
    }

    /** The Home commitment strip drew "Nothing on your calendar yet" before the calendar had answered (step 13). */
    @Test fun theCommitmentStripReadsBeforeItSaysNothing() {
        show { HomeScreen(HomeState(commitmentLoading = true), HomeActions()) }
        assertReading()
        rule.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.home_commitment_none)).assertDoesNotExist()
    }

    /** A read that failed is not a reason to plan: the strip offers the calendar again (step 13, third pass). */
    @Test fun aFailedCommitmentReadOffersTheReadAgain() {
        var retried = 0
        show { HomeScreen(HomeState(commitmentFailed = true), HomeActions(onReloadCommitment = { retried++ })) }
        val app = RuntimeEnvironment.getApplication()
        rule.onNodeWithText(app.getString(R.string.home_commitment_failed)).assertIsDisplayed()
        rule.onNodeWithText(app.getString(R.string.ui_retry)).performClick()
        org.junit.Assert.assertEquals(1, retried)
    }

    /** Places had a loading flag the screen never read: it said the phone cannot do places before asking (C.11). */
    @Test fun placesSaysItIsReadingBeforeItAsksWhereYouAre() {
        show {
            PlacesScreen(
                places = emptyList(), triggers = emptyList(),
                environment = PlaceEnvironment(loading = true),
                actions = PlaceActions(),
            )
        }
        assertReading()
        // ...and it is not "no places yet" either: that is a fact about a read that has not returned.
        val app = RuntimeEnvironment.getApplication()
        rule.onAllNodesWithText(app.getString(R.string.places_empty)).assertCountEquals(0)
    }

    /** And the places read has its own flag: the capability list may land first while the stored places are still coming. */
    @Test fun placesReadsBeforeTheStoredPlacesLandToo() {
        show {
            PlacesScreen(
                places = emptyList(), triggers = emptyList(),
                environment = PlaceEnvironment(playServices = false, fineLocation = false, backgroundLocation = false),
                placesLoading = true,
                actions = PlaceActions(),
            )
        }
        assertReading()
        // The capability warning is true, but saying it over a read that has not returned reads as the reason the list is empty.
        val app = RuntimeEnvironment.getApplication()
        rule.onAllNodesWithText(app.getString(R.string.places_no_play)).assertCountEquals(0)
    }

    @Test fun aWikiPageSaysItIsReadingInsteadOfGone() {
        show {
            WikiPageScreen(
                page = null, backlinks = emptyList(), knownTitles = emptySet(), onBack = {}, onOpenTitle = {},
                onSave = { _, _, _ -> }, onDelete = { _, _ -> }, onAsk = {}, loading = true,
            )
        }
        assertReading()
        // The loading frame must not also claim the page is gone (it used to draw the header "Not found").
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        rule.onAllNodesWithText(ctx.getString(R.string.memory_not_found)).assertCountEquals(0)
    }
}
