package com.past9.phoneaos

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.dismissedError
import com.past9.phoneaos.ui.screens.hidesDismissedErrors
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A failed turn put away stays away: the row keeps its meta and comes back hidden after a rebuild. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DismissedErrorTest {
    private val ctx: Application = ApplicationProvider.getApplicationContext()
    private val db: AppDb = AppDb.inMemory(ctx)

    @After
    fun close() = db.close()

    private fun failed(id: Long, dismissed: Boolean = false) = ChatItem(
        id = id,
        kind = "notice",
        text = "The turn stopped before it finished.",
        meta = JSONObject().put("error", true).put("dismissed", dismissed).toString(),
        createdAt = id,
    )

    @Test
    fun dismissingWritesTheFlagAndKeepsTheRow() = runBlocking {
        val id = db.chat().insert(failed(0))
        val row = db.chat().get(id)!!
        val meta = JSONObject(row.meta).put("dismissed", true)
        db.chat().update(row.copy(meta = meta.toString()))

        val stored = db.chat().get(id)!!
        assertTrue(dismissedError(stored))
        assertEquals("The turn stopped before it finished.", stored.text)
    }

    @Test
    fun aDismissedRowIsNotDrawnOnAColdOpen() {
        val rows = hidesDismissedErrors(
            listOf(failed(7, dismissed = true), ChatItem(id = 8, kind = "agent", text = "Done.", meta = "{}", createdAt = 8))
        )
        assertEquals(listOf(8L), rows.map { it.id })
    }

    @Test
    fun anOrdinaryNoticeIsUntouched() {
        val plain = ChatItem(id = 8, kind = "notice", text = "Saved to your notes.", meta = "{}", createdAt = 8)
        assertFalse(dismissedError(plain))
        assertEquals(1, hidesDismissedErrors(listOf(plain)).size)
    }

    @Test
    fun malformedMetaIsNeverDismissed() {
        assertFalse(dismissedError(ChatItem(id = 9, kind = "notice", text = "x", meta = "{not json", createdAt = 9)))
    }
}
