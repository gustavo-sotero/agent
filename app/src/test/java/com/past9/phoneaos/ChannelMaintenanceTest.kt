package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.channels.ChannelAdapter
import com.past9.phoneaos.channels.ChannelMaintenance
import com.past9.phoneaos.channels.ChannelResult
import com.past9.phoneaos.channels.ChannelService
import com.past9.phoneaos.channels.DeliveryOutcome
import com.past9.phoneaos.channels.DeliveryPayload
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.ArrayDeque

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChannelMaintenanceTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private var now = 1_000L

    private class ScriptedAdapter(val script: List<DeliveryOutcome>) : ChannelAdapter {
        override val channel = "local"
        private val queue = ArrayDeque(script)
        override suspend fun deliver(payload: DeliveryPayload): DeliveryOutcome =
            if (queue.isEmpty()) DeliveryOutcome.Delivered else queue.removeFirst()
    }

    @Before fun setUp() {
        db = AppDb.inMemory(ctx)
        settings = SettingsStore(ctx).also { it.resetAll() }
        now = 1_000L
    }

    @After fun tearDown() = db.close()

    @Test fun productionMaintenanceLoopIsGatedByTheFeatureFlagAndRetriesDueDeliveries() = runBlocking {
        val adapter = ScriptedAdapter(listOf(DeliveryOutcome.Retryable("offline"), DeliveryOutcome.Delivered))
        val svc = ChannelService(db, clock = { now }, adapters = mapOf("local" to adapter))
        val thread = (svc.openTaskThread(50, "Maintenance task") as ChannelResult.Ok).value
        val sent = (svc.send(thread.id, "agent", "queued") as ChannelResult.Ok).value
        val retried = (svc.deliver(sent.deliveries.single().id) as ChannelResult.Ok).value
        assertEquals("retrying", retried.status)
        val dueAt = retried.nextAttemptAt!!

        // Flag off: no work, delivery stays retrying.
        assertNull(ChannelMaintenance.tick(settings, svc, now = dueAt + 1))
        assertEquals("retrying", db.channels().delivery(sent.deliveries.single().id)!!.status)

        // Flag on: due delivery is retried and delivered by the local adapter.
        settings.setChannelsEnabled(true)
        val summary = ChannelMaintenance.tick(settings, svc, now = dueAt + 1)!!
        assertEquals(1, summary.retried)
        assertEquals(1, summary.delivered)
        assertEquals("delivered", db.channels().delivery(sent.deliveries.single().id)!!.status)
    }
}
