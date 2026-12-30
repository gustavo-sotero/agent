package com.past9.phoneaos.notify

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** B4: stale/missed reminders end an existing card discreetly without a new push or card. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderLifecycleTest {
    private lateinit var ctx: Context
    private val db get() = App.graph(ctx).db
    private val nm get() = ctx.getSystemService(NotificationManager::class.java)

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        App.graph(ctx).settings.setExtraNow("quiet_mode", null)
        runBlocking {
            db.chat().clear()
            ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test fun stalePendingRowEndsExistingCardAndCancelsTray() = runBlocking {
        val now = System.currentTimeMillis()
        val due = now - 60_000L
        val id = db.tasks().insertTask(TaskRow(title = "Report", owner = "user", dueAt = due, reminder = ReminderEscalation.NORMAL, createdAt = due, updatedAt = due))
        Reminders.fire(ctx, id, due)
        val card = db.chat().items().single { it.kind == CardMeta.KIND && JSONObject(it.meta).optString("type") == "task" }
        assertTrue(shadowOf(nm).allNotifications.any { it.extras.getLong(NotificationGate.EXTRA_CARD_ID) == card.id })
        val row = db.reminders().state(id)!!
        db.reminders().put(row.copy(nextAt = null))
        Reminders.syncAll(ctx, force = true)
        val meta = JSONObject(db.chat().get(card.id)!!.meta)
        assertEquals("ended", meta.getString("state"))
        assertTrue(meta.getString("stateLabel").isNotEmpty())
        assertFalse(shadowOf(nm).allNotifications.any { it.extras.getLong(NotificationGate.EXTRA_CARD_ID) == card.id })
    }
}
