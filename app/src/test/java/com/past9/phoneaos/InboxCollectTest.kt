package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.data.NotificationRow
import com.past9.phoneaos.inbox.InboxCollect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The local rules run before anything else: allowlist, mute, dedupe and retention. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxCollectTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val settings get() = App.graph(ctx).settings

    @Before fun setUp() = runBlocking {
        db.inbox().prune(Long.MAX_VALUE)
        db.notifications().prune(Long.MAX_VALUE)
        settings.setInboxMuted(emptySet())
        settings.setInboxRetentionDays(30)
    }

    @After fun tearDown() = runBlocking { settings.setInboxMuted(emptySet()) }

    private suspend fun notification(pkg: String, ref: String = "1"): NotificationRow {
        val row = NotificationRow(pkg = pkg, app = "Bank", title = "Payment $ref", text = "You paid 20", postedAt = System.currentTimeMillis())
        return row.copy(id = db.notifications().insert(row))
    }

    @Test fun disallowedAppNeverEnters() = runBlocking {
        settings.setNotifApp("com.other.test", false)
        val row = notification("com.other.test")
        assertEquals(0, InboxCollect.ingest(ctx, listOf(row)))
        assertEquals(0, db.inbox().count("new"))
    }

    @Test fun dedupeBySourceRef() = runBlocking {
        settings.setNotifApp("com.bank.test", true)
        val row = notification("com.bank.test")
        assertEquals(1, InboxCollect.ingest(ctx, listOf(row)))
        assertEquals(0, InboxCollect.ingest(ctx, listOf(row)))
        assertEquals(1, db.inbox().count("new"))
    }

    @Test fun mutedAppProducesNoRow() = runBlocking {
        settings.setNotifApp("com.bank.muted", true)
        settings.setInboxMuted(setOf("com.bank.muted"))
        val row = notification("com.bank.muted")
        assertEquals(0, InboxCollect.ingest(ctx, listOf(row)))
        assertEquals(0, db.inbox().count("new"))
    }

    @Test fun newCountFlowCountsOnlyNewItems() = runBlocking {
        val now = System.currentTimeMillis()
        val fresh = InboxItemRow(source = "notification", sourceRef = "fresh-1", title = "Fresh", receivedAt = now, createdAt = now)
        val done = InboxItemRow(source = "notification", sourceRef = "done-1", title = "Done", state = "done", receivedAt = now, createdAt = now)
        db.inbox().upsert(fresh)
        db.inbox().upsert(done)
        assertEquals(1, db.inbox().newCountFlow().first())
    }

    @Test fun anOldItemIsPruned() = runBlocking {
        db.inbox().upsert(InboxItemRow(source = "notification", sourceRef = "old", title = "Old", receivedAt = System.currentTimeMillis() - 40 * 86_400_000L, createdAt = System.currentTimeMillis() - 40 * 86_400_000L))
        settings.setNotifApp("com.bank.fresh", true)
        InboxCollect.ingest(ctx, listOf(notification("com.bank.fresh")))
        assertNull(db.inbox().byRef("notification", "old"))
    }
}
