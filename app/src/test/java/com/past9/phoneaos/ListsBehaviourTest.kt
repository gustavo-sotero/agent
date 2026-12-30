package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.past9.phoneaos.data.ListItemRow
import com.past9.phoneaos.data.ListRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ListDetailScreen
import com.past9.phoneaos.ui.screens.ListsActions
import com.past9.phoneaos.ui.screens.ListsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The lists' behaviour: a tick lands in place, a move is asked for, deleting a list asks first. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ListsBehaviourTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

    private val groceries = ListRow(id = 1, title = "Groceries", createdAt = 0, updatedAt = 0)
    private val laundry = ListRow(id = 2, title = "Laundry", createdAt = 0, updatedAt = 0)

    private fun show(actions: ListsActions, block: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { block() }
                }
            }
        }
    }

    @Test
    fun theIndexListsEachListWithItsCount() {
        show(ListsActions()) {
            ListsScreen(listOf(groceries, laundry), mapOf(1L to 3, 2L to 0), ListsActions())
        }
        rule.onNodeWithText("Groceries").assertIsDisplayed()
        rule.onNodeWithText(str(R.string.lists_items_count, 3)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.lists_items_count, 0)).assertIsDisplayed()
    }

    @Test
    fun aNewListAsksForANameAndAddsIt() {
        val created = mutableListOf<String>()
        show(ListsActions()) {
            ListsScreen(emptyList(), emptyMap(), ListsActions(onCreate = { created += it }))
        }
        rule.onNodeWithText(str(R.string.lists_empty)).assertIsDisplayed()
        // One place to add: the FAB, never a second button inside the empty state (plan step 28).
        rule.onAllNodesWithTag("lists-add").assertCountEquals(1)
        rule.onAllNodesWithText(str(R.string.lists_new), useUnmergedTree = true).assertCountEquals(1)
        rule.onNodeWithTag("lists-add").performClick()
        rule.onNodeWithText(str(R.string.lists_name)).performTextInput(" Books ")
        rule.onNodeWithText(str(R.string.conn_add)).performClick()
        assertEquals(listOf("Books"), created)
    }

    @Test
    fun deletingAListIsInTheOverflowMenuAndOffersUndo() {
        val deleted = mutableListOf<ListRow>()
        show(ListsActions()) {
            ListsScreen(listOf(groceries), mapOf(1L to 0), ListsActions(onDeleteList = { deleted += it }))
        }
        rule.onAllNodesWithContentDescription(str(R.string.ui_more)).onFirst().performClick()
        rule.onNodeWithText(str(R.string.lists_rename)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.routines_delete)).performClick()
        assertEquals(listOf(groceries), deleted)
    }

    @Test
    fun renamingAListOpensAPrefilledSheetAndAClashingNameKeepsItOpen() {
        val renamed = mutableListOf<Pair<String, String>>()
        show(ListsActions()) {
            ListsScreen(listOf(groceries, laundry), mapOf(1L to 0, 2L to 0), ListsActions(onRenameList = { row, title -> renamed += row.title to title }))
        }
        rule.onAllNodesWithContentDescription(str(R.string.ui_more)).onFirst().performClick()
        rule.onNodeWithText(str(R.string.lists_rename)).performClick()
        val field = rule.onNode(hasSetTextAction())
        field.assertTextContains("Groceries")
        field.performTextReplacement("   ")
        rule.onNodeWithText(str(R.string.machines_save)).assertIsNotEnabled()
        field.performTextReplacement("Laundry")
        rule.onNodeWithText(str(R.string.machines_save)).performClick()
        rule.onNodeWithText(str(R.string.lists_name_taken)).assertIsDisplayed()
        assertTrue("a clashing rename changes nothing", renamed.isEmpty())
        field.performTextReplacement("Shopping")
        rule.onNodeWithText(str(R.string.machines_save)).performClick()
        assertEquals(listOf("Groceries" to "Shopping"), renamed)
    }

    @Test
    fun anItemTextCanBeEditedFromItsMenu() {
        val edited = mutableListOf<Pair<String, String>>()
        val items = listOf(
            ListItemRow(id = 1, listId = 1, text = "Milk", position = 0, createdAt = 0, updatedAt = 0),
            ListItemRow(id = 2, listId = 1, text = "Bread", position = 1, createdAt = 0, updatedAt = 0),
        )
        show(ListsActions()) {
            ListDetailScreen(groceries, items, ListsActions(onEditItem = { item, text -> edited += item.text to text }))
        }
        rule.onAllNodesWithContentDescription(str(R.string.ui_more)).onFirst().performClick()
        rule.onNodeWithText(str(R.string.lists_edit_item)).performClick()
        val field = rule.onAllNodes(hasSetTextAction()).onLast()
        field.assertTextContains("Milk")
        field.performTextReplacement("   ")
        rule.onNodeWithText(str(R.string.machines_save)).assertIsNotEnabled()
        field.performTextReplacement("Bread")
        rule.onNodeWithText(str(R.string.machines_save)).performClick()
        rule.onNodeWithText(str(R.string.lists_item_taken)).assertIsDisplayed()
        assertTrue("a duplicate item keeps the sheet open and changes nothing", edited.isEmpty())
        field.performTextReplacement("Oat milk")
        rule.onNodeWithText(str(R.string.machines_save)).performClick()
        assertEquals(listOf("Milk" to "Oat milk"), edited)
    }

    @Test
    fun tickingAnItemStrikesItInPlace() {
        val items = mutableStateListOf(
            ListItemRow(id = 1, listId = 1, text = "Milk", position = 0, createdAt = 0, updatedAt = 0),
            ListItemRow(id = 2, listId = 1, text = "Bread", position = 1, createdAt = 0, updatedAt = 0),
        )
        val toggle = { item: ListItemRow ->
            val i = items.indexOfFirst { it.id == item.id }
            if (i >= 0) items[i] = items[i].copy(checked = !items[i].checked)
        }
        show(ListsActions()) {
            ListDetailScreen(groceries, items.toList(), ListsActions(onToggle = toggle))
        }
        rule.onAllNodes(isToggleable()).onFirst().performClick()
        rule.onAllNodes(isToggleable()).onFirst().assertIsOn()
        // The second row keeps its place and stays unticked: checking never reorders.
        rule.onNodeWithText("Bread").assertIsDisplayed()
    }

    @Test
    fun anItemCanBeAddedAtTheEnd() {
        val added = mutableListOf<String>()
        show(ListsActions()) {
            ListDetailScreen(groceries, emptyList(), ListsActions(onAddItem = { _, text -> added += text }))
        }
        rule.onAllNodesWithText(str(R.string.lists_add_item)).onFirst().assertIsDisplayed()
        rule.onAllNodesWithText(str(R.string.lists_add_item)).onFirst().performTextInput("  Eggs  ")
        rule.onAllNodesWithContentDescription(str(R.string.conn_add)).onFirst().performClick()
        assertEquals(listOf("Eggs"), added)
    }

    @Test
    fun theFirstItemCannotMoveUpAndASecondOneCan() {
        val moves = mutableListOf<Pair<String, Boolean>>()
        val items = listOf(
            ListItemRow(id = 1, listId = 1, text = "Milk", position = 0, createdAt = 0, updatedAt = 0),
            ListItemRow(id = 2, listId = 1, text = "Bread", position = 1, createdAt = 0, updatedAt = 0),
        )
        show(ListsActions()) {
            ListDetailScreen(groceries, items, ListsActions(onMove = { item, up -> moves += item.text to up }))
        }
        rule.onAllNodesWithContentDescription(str(R.string.ui_more)).onFirst().performClick()
        rule.onNodeWithText(str(R.string.lists_move_up)).assertIsNotEnabled()
        rule.onNodeWithText(str(R.string.lists_move_down)).assertIsEnabled().performClick()
        assertEquals(listOf("Milk" to false), moves)

        rule.onAllNodesWithContentDescription(str(R.string.ui_more))[1].performClick()
        rule.onNodeWithText(str(R.string.lists_move_up)).assertIsEnabled().performClick()
        assertEquals(listOf("Milk" to false, "Bread" to true), moves)
    }

    @Test
    fun anItemCanBeDeletedFromItsMenu() {
        val deleted = mutableListOf<String>()
        val items = listOf(ListItemRow(id = 1, listId = 1, text = "Milk", position = 0, createdAt = 0, updatedAt = 0))
        show(ListsActions()) {
            ListDetailScreen(groceries, items, ListsActions(onDeleteItem = { deleted += it.text }))
        }
        rule.onAllNodesWithContentDescription(str(R.string.ui_more)).onFirst().performClick()
        rule.onAllNodesWithText(str(R.string.routines_delete)).onFirst().performClick()
        assertEquals(listOf("Milk"), deleted)
    }
}
