package com.past9.phoneaos

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.inbox.InboxActions
import com.past9.phoneaos.system.ExactAlarms
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A snooze is an alarm plus a row, and Android forgets alarms across a reboot. After [InboxActions.rearm] a future
 * snooze is armed again; one whose time passed while the phone was off returns to the inbox straight away.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxRearmTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val am = ctx.getSystemService(AlarmManager::class.java)
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    @Before fun setUp() = runBlocking {
        db.inbox().prune(Long.MAX_VALUE)
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
    }

    @After fun tearDown() = runBlocking { db.inbox().prune(Long.MAX_VALUE) }

    private suspend fun item(state: String = "snoozed", until: Long?): Long = db.inbox().upsert(
        InboxItemRow(
            source = "notification",
            sourceRef = "rearm-${System.nanoTime()}",
            app = "Bank",
            title = "Pay the bill",
            body = "20 EUR",
            receivedAt = System.currentTimeMillis(),
            createdAt = System.currentTimeMillis(),
            state = state,
            snoozedUntil = until,
        )
    )

    @Test fun aFutureSnoozeIsArmedAgain() = runBlocking {
        val at = System.currentTimeMillis() + 3_600_000
        val id = item(until = at)
        InboxActions.rearm(ctx, db)
        val row = db.inbox().byId(id)!!
        assertEquals("snoozed", row.state)
        assertEquals(at, row.snoozedUntil)
        val alarm = shadowOf(am).scheduledAlarms.single { it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_INBOX, id, 0) }
        assertEquals(at, alarm.triggerAtMs)
    }

    @Test fun aSnoozeThatPassedWhileOffComesBackNow() = runBlocking {
        val id = item(until = System.currentTimeMillis() - 60_000)
        InboxActions.rearm(ctx, db)
        val row = db.inbox().byId(id)!!
        assertEquals("new", row.state)
        assertNull(row.snoozedUntil)
        assertTrue("the returned item is announced", shadowOf(nm).allNotifications.isNotEmpty())
        assertTrue(shadowOf(am).scheduledAlarms.none { it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_INBOX, id, 0) })
    }

    @Test fun anUnsnoozedRowIsLeftAlone() = runBlocking {
        val id = item(state = "new", until = null)
        InboxActions.rearm(ctx, db)
        val row = db.inbox().byId(id)!!
        assertEquals("new", row.state)
        assertNull(row.snoozedUntil)
    }
}
