package com.past9.phoneaos

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.ReminderStateRow
import com.past9.phoneaos.guardian.LocalGuardian
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.triggers.Reminders
import com.past9.phoneaos.ui.screens.GuardianHome
import com.past9.phoneaos.ui.screens.GuardianObligationView
import com.past9.phoneaos.ui.screens.GuardianParse
import com.past9.phoneaos.ui.screens.GuardianSubscriptionView
import com.past9.phoneaos.ui.screens.HomeActions
import com.past9.phoneaos.ui.screens.HomeScreen
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class GuardianRemindersTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var ctx: Context
    private val settings get() = App.graph(ctx).settings
    private val db get() = App.graph(ctx).db
    private val am get() = ctx.getSystemService(AlarmManager::class.java)

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings.resetAll()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        settings.setExtraNow("quiet_hours", "off")
        ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit().clear().commit()
        runBlocking {
            db.reminders().all().forEach { db.reminders().delete(it.taskId) }
            db.tasks().allTasks().filter { it.title == "__test_guardian_task__" }.forEach { db.tasks().deleteTask(it.id) }
        }
    }

    @After fun tearDown() {
        runBlocking { db.reminders().all().forEach { db.reminders().delete(it.taskId) } }
    }

    private fun addObligation(due: String, name: String = "Domain renewal", amount: String = "25.50"): LocalGuardian.Entry =
        LocalGuardian(settings).add("obligation", name, amount, "EUR", due, "renew before it expires").getOrThrow()

    @Test fun openObligationSchedulesPhoneReminderAndAckCancelsIt() = runBlocking {
        val now = System.currentTimeMillis()
        val due = now + 86_400_000L
        val entry = addObligation(Instant.ofEpochMilli(due).toString())
        // Receipts and subscriptions never create reminders.
        LocalGuardian(settings).add("subscription", "Stream", "9.99", "EUR", Instant.ofEpochMilli(due).toString()).getOrThrow()
        LocalGuardian(settings).add("receipt", "Shop", "12.00", "EUR", "not-a-date").getOrThrow()

        Reminders.syncAll(ctx)
        val key = Reminders.guardianKey(entry.id)
        assertEquals(entry, Reminders.guardianEntryOf(LocalGuardian(settings).list(), key))
        val row = db.reminders().state(key)
        assertNotNull("open obligation has a reminder row", row)
        assertEquals(due, row!!.dueAt)
        assertEquals(due, row.nextAt)
        assertTrue(shadowOf(am).scheduledAlarms.any { it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_REMINDER, key, 0) })
        val allKeys = db.reminders().all().map { it.taskId }
        assertTrue(allKeys.contains(key))
        assertEquals("only obligations get guardian reminders", 1, allKeys.count { it >= Reminders.GUARDIAN_KEY_BASE })

        Reminders.fire(ctx, key, row.nextAt!!)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val posted = shadowOf(nm).allNotifications.filter { it.extras.getString("card_key")?.startsWith("guardian:") == true }.maxByOrNull { it.extras.getString("card_key").orEmpty() }
        assertNotNull("due obligation posts a phone notification", posted)
        assertEquals("Domain renewal", posted!!.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertTrue(posted.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().contains("25.50 EUR"))
        val fired = db.reminders().state(key)!!
        assertNull("a fired obligation reminder is not re-armed", fired.nextAt)
        assertEquals("exhausted", fired.ack)

        // Acknowledging in Guardian removes the reminder row and cancels the alarm on the next sync.
        assertTrue(LocalGuardian(settings).acknowledge(entry.id))
        Reminders.syncAll(ctx)
        assertNull(db.reminders().state(key))
        assertFalse(shadowOf(am).scheduledAlarms.any { it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_REMINDER, key, 0) })
    }

    @Test fun snoozingOrRemovingObligationRearmsOrClearsReminder() = runBlocking {
        val now = System.currentTimeMillis()
        val due1 = now + 2 * 86_400_000L
        val entry = addObligation(Instant.ofEpochMilli(due1).toString())
        Reminders.syncAll(ctx)
        val key = Reminders.guardianKey(entry.id)
        assertEquals(due1, db.reminders().state(key)!!.dueAt)

        val until = LocalDate.now().plusDays(4).toString()
        assertTrue(LocalGuardian(settings).snooze(entry.id, until))
        Reminders.syncAll(ctx)
        val due2 = LocalGuardian.parseDueAt(until, ZoneId.systemDefault())!!
        val row = db.reminders().state(key)!!
        assertEquals(due2, row.dueAt)
        assertEquals(due2, row.nextAt)
        assertTrue(shadowOf(am).scheduledAlarms.any { it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_REMINDER, key, 0) })

        assertTrue(LocalGuardian(settings).remove(entry.id))
        Reminders.syncAll(ctx)
        assertNull(db.reminders().state(key))
        assertFalse(shadowOf(am).scheduledAlarms.any { it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_REMINDER, key, 0) })
    }

    @Test fun invalidOrMissingDueDateDoesNotScheduleAndAckSnoozeAreIdempotent() {
        val g = LocalGuardian(settings)
        val bad = g.add("obligation", "No due", "10", "EUR", "", "").getOrThrow()
        val garbage = g.add("obligation", "Bad due", "10", "EUR", "next week", "").getOrThrow()
        runBlocking { Reminders.syncAll(ctx) }
        assertTrue(runBlocking { db.reminders().all() }.none { it.taskId >= Reminders.GUARDIAN_KEY_BASE })

        val e = g.add("obligation", "Warranty", "30", "EUR", "2030-01-01", "keep").getOrThrow()
        assertTrue(g.acknowledge(e.id))
        assertTrue(g.acknowledge(e.id))
        assertEquals(1, g.list().count { it.id == e.id })
        assertEquals("acknowledged", g.list().first { it.id == e.id }.state)
        assertFalse(g.acknowledge("missing"))
        assertTrue(g.snooze(e.id, "2030-01-05"))
        assertTrue(g.snooze(e.id, "2030-01-05"))
        assertEquals(1, g.list().count { it.id == e.id })
        assertEquals("snoozed", g.list().first { it.id == e.id }.state)
        assertEquals("2030-01-05", g.list().first { it.id == e.id }.dueAt)
        assertFalse(g.snooze(e.id, " "))
        assertFalse(g.snooze("missing", "2030-01-05"))
        // Receipts/subscriptions are not obligations and never create reminder rows.
        runBlocking { Reminders.syncAll(ctx) }
        assertTrue(runBlocking { db.reminders().all() }.none { it.taskId == Reminders.guardianKey(bad.id) || it.taskId == Reminders.guardianKey(garbage.id) })
    }

    @Test fun guardianParseKeepsPriceHistoryAndSource() {
        val subs = GuardianParse.subscriptions(JSONObject().put("subscriptions", JSONArray().put(JSONObject()
            .put("id", "s1").put("name", "Stream").put("amountCents", 1299).put("currency", "EUR")
            .put("billingCycle", "monthly").put("renewalAt", "2026-12-30T10:00:00Z").put("status", "active")
            .put("priceHistory", JSONArray()
                .put(JSONObject().put("at", "2026-01-01T00:00:00Z").put("amountCents", 999).put("currency", "EUR"))
                .put(JSONObject().put("at", "2026-06-01T00:00:00Z").put("amountCents", 1299).put("currency", "EUR"))))))
        assertEquals(listOf("9.99 EUR", "12.99 EUR"), subs.single().priceHistory)
        assertEquals("2026-12-30T10:00:00Z", subs.single().renewalAt)
        val obs = GuardianParse.obligations(JSONObject().put("obligations", JSONArray().put(JSONObject()
            .put("id", "o1").put("title", "Warranty").put("kind", "warranty").put("dueAt", "2027-01-01T00:00:00Z").put("status", "open")
            .put("source", JSONObject().put("kind", "mail").put("id", "m1")))))
        assertEquals("mail:m1", obs.single().source)
    }

    @Test fun homeCardsShowMonthRenewalsAndNeedsYouObligationsWithSourceAndPriceHistory() {
        val zone = ZoneId.systemDefault()
        val month = YearMonth.of(2026, 12)
        val localSub = LocalGuardian.Entry("lg-sub", "subscription", "Phone backup", 199, "EUR", "2026-12-20", "", "open", 1)
        val ackedOb = LocalGuardian.Entry("lg-acked", "obligation", "Done one", 100, "EUR", "2026-12-21", "", "acknowledged", 1)
        val openOb = LocalGuardian.Entry("lg-ob", "obligation", "Domain renewal", 2550, "EUR", "2026-12-20", "renew", "open", 1)
        val nextMonthOb = LocalGuardian.Entry("lg-jan", "obligation", "January thing", 500, "EUR", "2027-01-10", "", "open", 1)
        val serverSub = GuardianSubscriptionView("s1", "Stream", "12.99 EUR", "monthly", "2026-12-30 10:00", "active",
            listOf("9.99 EUR", "12.99 EUR"), "2026-12-30T10:00:00Z")
        val serverOb = GuardianObligationView("o1", "Passport", "renewal", "2026-12-28 00:00", "open", "mail:m1")

        val renewals = GuardianHome.renewalsForMonth(listOf(localSub, openOb), listOf(serverSub), month, zone)
        assertEquals(setOf("s:s1", "l:lg-sub"), renewals.map { it.id }.toSet())
        val server = renewals.first { it.id == "s:s1" }
        assertEquals("server", server.source); assertEquals(listOf("9.99 EUR", "12.99 EUR"), server.history)
        val local = renewals.first { it.id == "l:lg-sub" }
        assertEquals("phone", local.source); assertEquals("1.99 EUR", local.amount)
        val obligations = GuardianHome.obligations(listOf(ackedOb, openOb), listOf(serverOb))
        assertEquals(setOf("l:lg-ob", "s:o1"), obligations.map { it.id }.toSet())
        assertEquals("phone", obligations.first { it.id == "l:lg-ob" }.source)
        assertEquals("mail:m1", obligations.first { it.id == "s:o1" }.source)

        val now = Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        var opened = 0
        rule.setContent {
            AppTheme(dark = false) {
                HomeScreen(
                    HomeState(
                        agentName = "Nova", now = now,
                        guardianLocal = listOf(openOb, localSub, ackedOb),
                        guardianSubscriptions = listOf(serverSub),
                        guardianObligations = listOf(serverOb),
                    ),
                    HomeActions(onGuardian = { opened++ }),
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("home-guardian-renewal-s:s1").assertExists()
        rule.onNodeWithTag("home-guardian-renewal-l:lg-sub").assertExists()
        rule.onNodeWithTag("home-guardian-renewal-history-s:s1", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Price history: 9.99 EUR -> 12.99 EUR", substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Stream", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Phone backup", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("home-guardian-obligation-l:lg-ob").assertExists()
        rule.onNodeWithTag("home-guardian-obligation-s:o1").assertExists()
        rule.onNodeWithText("Domain renewal", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Passport", useUnmergedTree = true).assertExists()
        rule.onAllNodesWithText("Source: phone", substring = true, useUnmergedTree = true).onFirst().assertExists()
        rule.onAllNodesWithText("Source: server", substring = true, useUnmergedTree = true).onFirst().assertExists()
        rule.onAllNodesWithText("Source: mail:m1", substring = true, useUnmergedTree = true).onFirst().assertExists()
        rule.onNodeWithTag("home-guardian-obligation-l:lg-ob").performClick()
        assertEquals(1, opened)
    }
}
