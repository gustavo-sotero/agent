package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.inbox.InboxTriage
import com.past9.phoneaos.triggers.Reminders
import com.past9.phoneaos.triggers.Wakes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The close-scope notices ask one question, and the data they would have announced is still computed.
 * Routine and watcher reminders with a reminder set keep their own escalation path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuietNoticeTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store get() = App.graph(ctx).settings
    private val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    @Before fun setUp() {
        store.setExtraNow("quiet_hours", "23:00-07:00")
        store.setExtraNow("quiet_mode", "urgent")
    }

    @After fun tearDown() {
        store.setExtraNow("quiet_hours", null)
        store.setExtraNow("quiet_mode", null)
    }

    private fun quietWindowAroundNow() {
        val now = ZonedDateTime.now()
        val f = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
        store.setExtraNow("quiet_hours", "${now.minusHours(1).format(f)}-${now.plusHours(1).format(f)}")
    }

    private fun runtime(db: AppDb, phone: FakePhone, settings: SettingsStore = SettingsStore(ctx)): Pair<AgentRuntime, CoroutineScope> {
        settings.setMode(PowerMode.API_KEY)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return AgentRuntime(ctx, db, settings, scope, phone, providerFactory = { null }) to scope
    }

    @Test fun noticesAreSuppressedInsideTheWindowInBothModes() {
        val night = ZonedDateTime.now().withHour(3).withMinute(0).withSecond(0).withNano(0)
        assertFalse(Wakes.quietNotice(ctx, night))
        store.setExtraNow("quiet_mode", "all")
        assertFalse("Silence everything must not widen the notice window", Wakes.quietNotice(ctx, night))
        assertTrue(Wakes.quietNotice(ctx, night.withHour(12)))
    }

    @Test fun triageStillHasSomethingToSaySoTheDataSurvivesTheGuard() {
        val item = InboxItemRow(id = 7, source = "notification", sourceRef = "ref-7", app = "Gmail", title = "Invoice", body = "Due today", receivedAt = 1, createdAt = 1)
        val told = InboxTriage.notice(listOf(item), mapOf(7L to InboxTriage.Advice("high", "Needs a payment today", "")))
        assertNotNull("the notice content is computed before the quiet guard decides to post it", told)
        assertEquals("Invoice", told!!.first)
        assertEquals("Needs a payment today", told.second)
    }

    @Test fun routineResultWithoutReminderStillEntersChatButDoesNotNotifyInQuietWindow() = runBlocking {
        quietWindowAroundNow()
        val db = AppDb.inMemory(ctx)
        val phone = FakePhone()
        val (rt, scope) = runtime(db, phone)
        try {
            rt.runBackground("Morning check", "Check the thing")
            val rows = db.chat().all().first()
            assertTrue("the run's chat row is still written", rows.any { it.kind == "notice" && it.text.contains("Morning check") })
            assertTrue("no plain notification is posted inside quiet hours", phone.notes.isEmpty())
            val card = db.chat().items().firstOrNull {
                it.kind == com.past9.phoneaos.notify.CardMeta.KIND &&
                    JSONObject(it.meta).optString("type") == "routine"
            }
            assertNotNull("the routine card is still written silently in quiet hours", card)
        } finally { scope.cancel() }
    }

    @Test fun routineResultWithoutReminderNotifiesOutsideQuietWindow() = runBlocking {
        store.setExtraNow("quiet_hours", "off")
        val db = AppDb.inMemory(ctx)
        val phone = FakePhone()
        val (rt, scope) = runtime(db, phone)
        try {
            rt.runBackground("Morning check", "Check the thing")
            val cards = db.chat().items().filter {
                it.kind == com.past9.phoneaos.notify.CardMeta.KIND &&
                    JSONObject(it.meta).optString("type") == "routine"
            }
            assertEquals("outside quiet hours a routine card is written", 1, cards.size)
            assertTrue(phone.notes.isEmpty())
        } finally { scope.cancel() }
    }

    @Test fun routineWithReminderStillEscalatesThroughAlertRoutineInsideQuietWindow() = runBlocking {
        quietWindowAroundNow()
        val g = App.graph(ctx)
        val triggerId = g.db.triggers().upsert(TriggerRow(name = "Morning check", kind = "daily", spec = "07:00", prompt = "x", reminder = "gentle"))
        val key = Reminders.routineKey(triggerId)
        val db = AppDb.inMemory(ctx)
        val phone = FakePhone()
        val (rt, scope) = runtime(db, phone)
        try {
            rt.runBackground("Morning check", "Check the thing", routine = g.db.triggers().get(triggerId))
            val state = g.db.reminders().state(key)
            assertNotNull("a routine with a reminder arms its own escalation even inside quiet hours", state)
            assertTrue(state!!.body.contains("Morning check"))
            assertTrue("it does not fall back to the plain notification", phone.notes.isEmpty())
        } finally {
            scope.cancel()
            g.db.reminders().delete(key)
            g.db.triggers().delete(triggerId)
        }
    }

    @Test fun triageAndWatchersAskQuietNoticeBeforeEveryPlainNotice() {
        fun source(name: String) = File(root, "com/past9/phoneaos/$name").readText()
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""//.*"""), "")
        val triage = source("inbox/InboxTriage.kt")
        assertTrue("InboxTriage posts its notice through the central gate",
            Regex("""notice\(items, advice\)[\s\S]{0,300}NotificationGate\.publish""").containsMatchIn(triage))
        assertTrue("InboxTriage no longer posts raw phone notifications", !triage.contains("g.phone.notify"))
        val watchers = source("triggers/Watchers.kt")
        assertTrue("watcher notices go through the central gate", watchers.contains("NotificationGate.publish"))
        assertTrue("watcher no longer posts raw phone notifications", !watchers.contains("g.phone.notify"))
        assertTrue("watcher fire with a reminder keeps alertRoutine",
            Regex("""if \(t\.reminder != ReminderEscalation\.OFF\) Reminders\.alertRoutine\(context, t\.id, o\.message\)""").containsMatchIn(watchers))
    }
}
