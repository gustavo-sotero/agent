package com.past9.phoneaos

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Business rule 6: every deletion either has a 10-second Undo or a confirmation that names the object, never neither
 * (plan step 9). The existing tests prove the DAO can put a row back and the screens offer the affordance; this one
 * proves the app's own callbacks still wire the two together — a deletion whose notice lost its Undo is silent data
 * loss and no screen-level test would see it.
 *
 * Proof boundary: a source-grep guard over `MainActivity.kt`, not an executed interaction; end-to-end wiring is
 * device-only (reliability batch 3 manual checks).
 */
class DestructiveUndoWiringTest {
    private val main by lazy {
        listOf(File("src/main/java"), File("app/src/main/java"))
            .first { it.isDirectory }
            .resolve("com/past9/phoneaos/MainActivity.kt")
            .readText()
    }

    /** One key per restorable deletion: the action and the string its undo notice is posted with. */
    private val undos = listOf(
        "profile_deleted",
        "chat_turn_deleted",
        "inbox_archived",
        "place_removed",
        "places_trigger_removed",
        "tasks_deleted",
        "lists_deleted",
        "lists_item_deleted",
        "habits_marked_done",
        "habit_undone",
        "habits_archived",
        "memory_forgotten",
        "routine_deleted",
    )

    @Test
    fun everyRestorableDeletionStillPostsAnUndo() {
        val missing = undos.filter { key ->
            !Regex("""say\(getString\(R\.string\.$key\), getString\(R\.string\.ui_undo\)""").containsMatchIn(main)
        }
        assertTrue("these deletions lost their Undo notice: $missing", missing.isEmpty())
    }

    @Test
    fun removedDatesAndGiftIdeasWireTheirRestoreIntoTheUndo() {
        // Business rule 6: the person page's close buttons are deletions too; each must offer the shared Undo that
        // calls the repository restore with the exact removed row, not drop it silently.
        val dates = main.substringAfter("onRemoveDate =").substringBefore("onRemoveGift =")
        val gifts = main.substringAfter("onRemoveGift =").substringBefore("onDelete =")
        assertTrue("date removal lost its Undo: $dates", dates.contains("R.string.undo_removed") && dates.contains("R.string.ui_undo") && dates.contains("restoreDate"))
        assertTrue("gift removal lost its Undo: $gifts", gifts.contains("R.string.undo_removed") && gifts.contains("R.string.ui_undo") && gifts.contains("restoreGift"))
    }

    @Test
    fun aBulkMemoryForgetAlsoOffersTheUndo() {
        // The one deletion that takes a quantity rather than a name: the plural is the notice's text and the undo
        // still follows it.
        assertTrue(
            "the bulk memory forget lost its Undo",
            Regex("""getQuantityString\(R\.plurals\.memory_deleted[\s\S]{0,120}getString\(R\.string\.ui_undo\)""")
                .containsMatchIn(main),
        )
    }
}
