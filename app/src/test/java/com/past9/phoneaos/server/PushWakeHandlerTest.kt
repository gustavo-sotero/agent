package com.past9.phoneaos.server

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Pure wake path: only the literal data-only {type:"sync"} hint schedules one network wake. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PushWakeHandlerTest {
    private class FakeScheduler : WakeScheduler {
        var count = 0
        val scheduled = mutableListOf<Long>()
        override fun schedule() {
            count++
            scheduled += System.nanoTime()
        }
    }

    private lateinit var settings: SettingsStore
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        settings = SettingsStore(ctx); settings.resetAll()
        ServerWakeHub.resetForTest()
    }

    @After fun tearDown() {
        FirebaseConfig.testOverride = null
    }

    @Test fun syncHintSchedulesOnceWithoutReadingPayloadContent() {
        val scheduler = FakeScheduler()
        val secretCanary = "push-title-secret-never-shown"
        assertTrue(PushWakeHandler.handleData(mapOf("type" to "sync", "title" to secretCanary, "body" to secretCanary), scheduler, true))
        assertEquals(1, scheduler.count)
        // Nothing from the data payload is persisted or posted as a notification.
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).all
        assertFalse(prefs.values.any { it.toString().contains(secretCanary) })
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertEquals(0, shadowOf(nm).size())
        assertFalse(settings.extra("push_title").orEmpty().contains(secretCanary))
    }

    @Test fun otherDataAndUnsignedInIgnoreWake() {
        val scheduler = FakeScheduler()
        val ignored: List<Map<String, String>?> = listOf(
            null, emptyMap(), mapOf("type" to "notify"), mapOf("type" to "sync "),
            mapOf("type" to "SYNC"), mapOf("title" to "sync"), mapOf("type" to "ping"),
        )
        ignored.forEach { assertFalse("ignored $it", PushWakeHandler.handleData(it, scheduler, true)) }
        assertEquals(0, scheduler.count)

        HandoffStore(settings).save("https://example.test", "me@example.com", "tok")
        // Signed-in link object is configured; after sign-out it is not.
        val link = ServerLink(settings)
        assertTrue(link.configured)
        assertTrue(PushWakeHandler.handleData(mapOf("type" to "sync"), scheduler, link))
        assertEquals(1, scheduler.count)
        link.signOut()
        assertFalse(PushWakeHandler.handleData(mapOf("type" to "sync"), scheduler, link))
        assertEquals(1, scheduler.count)
    }

    @Test fun legacyHandlerStillWorksForDirectTestsAndWakeTickMonotonic() {
        var wakes = 0
        val handler = PushWakeHandler({ true }, { wakes++ })
        assertFalse(handler.onDataMessage(null))
        assertFalse(handler.onDataMessage(mapOf("type" to "other")))
        assertTrue(handler.onDataMessage(mapOf("type" to "sync")))
        assertEquals(1, wakes)
        assertTrue(handler.onDataMessage(mapOf("type" to "sync", "extra" to "x")))

        ServerWakeHub.tick(10_000L)
        ServerWakeHub.tick(5_000L)
        assertTrue(ServerWakeHub.wakeTick.value > 10_000L)
        assertEquals(2L, ServerWakeHub.wakeCount.value)
    }

    @Test fun productionHandoffStorePathUsesTypedSignedInCheck() {
        val scheduler = FakeScheduler()
        val store = HandoffStore(settings)
        assertFalse(PushWakeHandler.handleData(mapOf("type" to "sync"), scheduler, store))
        assertEquals(0, scheduler.count)
        store.save("https://example.test", "me@example.com", "tok")
        assertTrue(store.signedIn)
        assertTrue(PushWakeHandler.handleData(mapOf("type" to "sync"), scheduler, store))
        assertEquals(1, scheduler.count)
        store.signOut()
        assertFalse(PushWakeHandler.handleData(mapOf("type" to "sync"), scheduler, store))
        assertEquals(1, scheduler.count)
    }

    @Test fun fallbackCancelIsSafeSignedOut() {
        // Signed out: ensureFallback/cancelFallback are idempotent and never throw.
        PushWakeHandler.ensureFallback(ctx)
        PushWakeHandler.cancelFallback(ctx)
        assertNull(settings.extra("server_push_token"))
    }
}
