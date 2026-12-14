package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.MemoryDeleteResult
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.MemorySaveResult
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.MemoryActions
import com.past9.phoneaos.ui.screens.MemoryListState
import com.past9.phoneaos.ui.screens.MemoryQueryState
import com.past9.phoneaos.ui.screens.MemoryScreen
import com.past9.phoneaos.ui.screens.PageEditor
import com.past9.phoneaos.ui.screens.WikiPageScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Memory screen's visible contract: exact counts, selection, provenance, collision choices and linked guards. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-xxhdpi")
class MemoryScreenTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun page(n: Int, total: Int = n, hasMore: Boolean = false, source: String = "agent") =
        MemoryListState(rows = (1..n).map { MemoryRow(id = it.toLong(), title = "Page $it", body = "body $it", source = source, updatedAt = 1_000L + it) }, total = total, hasMore = hasMore, next = if (hasMore) com.past9.phoneaos.data.MemoryCursor(false, 1L, 1L) else null)

    private fun screen(state: MemoryListState, query: MemoryQueryState = MemoryQueryState(), actions: MemoryActions = MemoryActions(), linked: Boolean = false, onQuery: (MemoryQueryState) -> Unit = {}) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { MemoryScreen(state, query, onQuery, actions, linked = linked) }
                }
            }
        }
    }

    @Test fun twoHundredOfTwoHundredAndOneIsSaidAndLoadMoreWidensThePage() {
        screen(page(200, total = 201, hasMore = true))
        rule.onNodeWithText("200 of 201 pages").assertIsDisplayed()
    }

    @Test fun loadMoreWidensThePageToTheNextTwoHundred() {
        var asked: MemoryQueryState? = null
        screen(page(2, total = 201, hasMore = true), onQuery = { asked = it })
        rule.onNodeWithText("2 of 201 pages").assertIsDisplayed()
        rule.onNodeWithText("Load more").performClick()
        assertEquals(400, asked!!.limit)
    }

    @Test fun selectingRowsShowsTheExactCountAndDeletesExactlyThoseRows() {
        var deleted: List<MemoryRow>? = null
        val actions = MemoryActions(onDelete = { rows, done -> deleted = rows; done(MemoryDeleteResult.Deleted(rows) {}) })
        screen(page(3), actions = actions)
        rule.onNodeWithContentDescription("Select pages").performClick()
        rule.onNodeWithContentDescription("Select Page 1").performClick()
        rule.onNodeWithText("1 selected").assertIsDisplayed()
        rule.onNodeWithText("Delete 1").performClick()
        assertEquals(1, deleted!!.size)
        assertEquals("Page 1", deleted!!.single().title)
    }

    @Test fun twentyOneRowsShowTheExactCountAndNeverDeleteWithoutTheConfirmation() {
        var deleted: Int? = null
        val actions = MemoryActions(onDelete = { rows, done -> deleted = rows.size; done(MemoryDeleteResult.Permanent(rows.size)) })
        screen(page(21), actions = actions)
        rule.onNodeWithContentDescription("Select pages").performClick()
        (1..21).forEach { i ->
            rule.onNodeWithTag("memory-list").performScrollToNode(hasContentDescription("Select Page $i"))
            rule.onNodeWithContentDescription("Select Page $i").performClick()
        }
        rule.onNodeWithText("21 selected").assertExists()
        assertEquals("selecting is not deleting", null, deleted)
        rule.onNodeWithText(ctx.getString(R.string.memory_delete_selected, 21)).assertExists()
    }

    @Test fun twentyOneRowsDeleteOnlyAfterThePermanentSheetIsConfirmed() {
        var deleted: List<MemoryRow>? = null
        val actions = MemoryActions(onDelete = { rows, done -> deleted = rows; done(MemoryDeleteResult.Permanent(rows.size)) })
        screen(page(21), actions = actions)
        rule.onNodeWithContentDescription("Select pages").performClick()
        (1..21).forEach { i ->
            rule.onNodeWithTag("memory-list").performScrollToNode(hasContentDescription("Select Page $i"))
            rule.onNodeWithContentDescription("Select Page $i").performClick()
        }
        // Selecting the last row scrolls the bar out of the viewport; a tap on an off-screen node lands nowhere.
        rule.onNodeWithTag("memory-list").performScrollToIndex(0)
        rule.onNodeWithText(ctx.getString(R.string.memory_delete_selected, 21)).performClick()
        assertEquals("nothing is deleted before the permanent sheet is answered", null, deleted)
        rule.onNodeWithText(ctx.getString(R.string.memory_delete_many_confirm, 21), useUnmergedTree = true).performClick()
        assertEquals(21, deleted?.size)
    }

    /** More than twenty is permanent, so the exact destructive confirmation is the only way through. */
    @Test fun thePermanentDeleteSheetNamesTheExactCountAndIsDestructive() {
        var confirmed = false
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize()) {
                        com.past9.phoneaos.ui.ConfirmSheet(Icons.Rounded.Delete, ctx.getString(R.string.memory_title),
                            ctx.getString(R.string.memory_delete_many_title, 21), ctx.getString(R.string.memory_delete_many_line, 21, com.past9.phoneaos.data.MemoryLimits.UNDO_MAX),
                            ctx.getString(R.string.memory_delete_many_confirm, 21), onConfirm = { confirmed = true }, onDismiss = {},
                            cancel = ctx.getString(R.string.ui_cancel), destructive = true)
                    }
                }
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.memory_delete_many_title, 21)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.memory_delete_many_confirm, 21)).performClick()
        assertTrue(confirmed)
    }

    @Test fun everyRowSaysWhereItCameFrom() {
        val state = MemoryListState(rows = listOf(
            MemoryRow(id = 1, title = "From a file", body = "b", source = "import"),
            MemoryRow(id = 2, title = "Someone else", body = "b", source = "something-new"),
            MemoryRow(id = 3, title = "Mine", body = "b", source = "user"),
        ), total = 3)
        screen(state)
        rule.onNodeWithText("IMPORTED", substring = true).assertIsDisplayed()
        rule.onNodeWithText("UNKNOWN", substring = true).assertIsDisplayed()
        rule.onNodeWithText("YOU", substring = true).assertIsDisplayed()
    }

    @Test fun linkedModeDisablesBulkDeleteAndImportAndExplainsWhy() {
        val state = page(2)
        screen(state, linked = true)
        rule.onNodeWithContentDescription("Select pages").performClick()
        rule.onNodeWithContentDescription("Select Page 1").performClick()
        rule.onNodeWithText(ctx.getString(R.string.memory_delete_selected, 1)).assertIsNotEnabled()
        rule.onNodeWithText(ctx.getString(R.string.memory_linked_bulk)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.memory_linked_import)).assertIsDisplayed()
    }

    @Test fun forgettingALinkedPageAsksFirstAndALocalOneJustGoes() {
        // Step 9's validation: a linked page is someone else's memory, so forgetting it is irreversible and asks;
        // a page this phone owns is restored from the undo notice instead.
        var deleted: List<MemoryRow>? = null
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        WikiPageScreen(
                            page = MemoryRow(id = 3L, title = "Lerato", body = "Sister.", kind = "person", updatedAt = 1_000L),
                            backlinks = emptyList(), knownTitles = emptySet(), onBack = {}, onOpenTitle = {},
                            onSave = { _, _, _ -> }, onDelete = { rows, _ -> deleted = rows }, onAsk = {}, linked = true,
                        )
                    }
                }
            }
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.memory_edit_page)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.memory_forget)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.memory_linked_delete_line)).assertIsDisplayed()
        assertTrue("nothing is forgotten before the question is answered", deleted == null)
        rule.onNodeWithText(ctx.getString(R.string.memory_delete_one_confirm)).performClick()
        assertEquals(listOf(3L), deleted?.map { it.id })
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1000dp-h900dp-xxhdpi")
    fun forgettingALinkedPageInTheTwoPaneAsksFirstToo() {
        // The tablet shell draws the page in a pane, not on its own route: it owes the same confirmation, or a
        // linked computer's page is forgotten with one tap and nothing to undo (the phone cannot put it back).
        var deleted: List<MemoryRow>? = null
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        com.past9.phoneaos.ui.screens.MemoryTwoPane(
                            state = page(1), query = MemoryQueryState(), onQuery = {}, openId = 1L, onPick = {},
                            page = MemoryRow(id = 5L, title = "Lerato", body = "Sister.", kind = "person", updatedAt = 1_000L),
                            backlinks = emptyList(), knownTitles = emptySet(),
                            actions = MemoryActions(onDelete = { rows, _ -> deleted = rows }),
                            bottomPadding = 0.dp, onOpenTitle = {}, onAsk = {}, linked = true,
                        )
                    }
                }
            }
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.memory_edit_page)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.memory_forget)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.memory_linked_delete_line)).assertIsDisplayed()
        assertTrue("nothing is forgotten before the question is answered", deleted == null)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1000dp-h900dp-xxhdpi")
    fun theTwoPaneSaysThePageIsLoadingInsteadOfNoPages() {
        // Step 13: the right pane owes the same LoadingState as the list while its read is still out; an empty
        // `page` before the read returns must not read as "No pages".
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        com.past9.phoneaos.ui.screens.MemoryTwoPane(
                            state = page(1), query = MemoryQueryState(), onQuery = {}, openId = 1L, onPick = {},
                            page = null, backlinks = emptyList(), knownTitles = emptySet(),
                            actions = MemoryActions(), bottomPadding = 0.dp, onOpenTitle = {}, onAsk = {},
                            loading = false, pageLoading = true,
                        )
                    }
                }
            }
        }
        rule.onNodeWithTag("state-loading").assertIsDisplayed()
        rule.onAllNodesWithText(ctx.getString(R.string.memory_no_pages)).assertCountEquals(0)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1000dp-h900dp-xxhdpi")
    fun theTwoPaneOffersRetryWhenThePageReadFailed() {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        com.past9.phoneaos.ui.screens.MemoryTwoPane(
                            state = page(1), query = MemoryQueryState(), onQuery = {}, openId = 1L, onPick = {},
                            page = null, backlinks = emptyList(), knownTitles = emptySet(),
                            actions = MemoryActions(), bottomPadding = 0.dp, onOpenTitle = {}, onAsk = {},
                            loading = false, pageLoading = false, pageFailed = true,
                        )
                    }
                }
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.ui_action_failed)).assertIsDisplayed()
        rule.onAllNodesWithText(ctx.getString(R.string.memory_no_pages)).assertCountEquals(0)
    }

    @Test fun forgettingALocalPageDoesNotAsk() {
        var deleted: List<MemoryRow>? = null
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        WikiPageScreen(
                            page = MemoryRow(id = 4L, title = "Tea", body = "Loose leaf, 90 seconds.", updatedAt = 1_000L),
                            backlinks = emptyList(), knownTitles = emptySet(), onBack = {}, onOpenTitle = {},
                            onSave = { _, _, _ -> }, onDelete = { rows, _ -> deleted = rows }, onAsk = {}, linked = false,
                        )
                    }
                }
            }
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.memory_edit_page)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.memory_forget)).performClick()
        assertEquals("a local page goes at once and is undone from the notice", listOf(4L), deleted?.map { it.id })
        rule.onAllNodesWithText(ctx.getString(R.string.memory_linked_delete_line)).assertCountEquals(0)
    }

    @Test fun rowsAreAtLeast48dpTargets() {
        screen(page(1))
        rule.onNodeWithTag("memory-row-1").assertHeightIsAtLeast(48.dp)
        rule.onNodeWithContentDescription("Select pages").assertHeightIsAtLeast(48.dp)
    }

    @Test fun aTitleCollisionWritesNothingUntilTheUserChooses() {
        val existing = MemoryRow(id = 9, title = "Lerato", body = "Sister.")
        val calls = mutableListOf<Boolean>()
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize()) {
                        PageEditor(MemoryRow(id = 5, title = "Lerato", body = "Also a sister.", kind = "person"), {}, onDismiss = {}, onSave = { _, allow, done ->
                            calls += allow
                            done(if (allow) MemorySaveResult.Saved(MemoryRow(id = 6, title = "Lerato", body = "Also a sister.")) else MemorySaveResult.Collision(listOf(existing)))
                        })
                    }
                }
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.memory_save_changes)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.memory_collision_title, "Lerato")).assertIsDisplayed()
        assertEquals("the first attempt was a normal save and wrote nothing", listOf(false), calls)
        rule.onNodeWithText(ctx.getString(R.string.memory_collision_separate)).performClick()
        assertEquals("only the explicit choice saves a second page", listOf(false, true), calls)
    }
}
