package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.channels.ChannelAdapter
import com.past9.phoneaos.channels.ChannelProtocol
import com.past9.phoneaos.channels.ChannelReconciler
import com.past9.phoneaos.channels.ChannelResult
import com.past9.phoneaos.channels.ChannelService
import com.past9.phoneaos.channels.DeliveryOutcome
import com.past9.phoneaos.channels.DeliveryPayload
import com.past9.phoneaos.data.AppDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChannelReconcilerTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDb
    private var now = 1_000L

    @Before fun setUp() { db = AppDb.inMemory(ctx); now = 1_000L }
    @After fun tearDown() { db.close() }

    private fun service(adapter: ChannelAdapter? = null) = ChannelService(
        db, clock = { now }, taskDone = { true },
        adapters = if (adapter == null) mapOf("local" to com.past9.phoneaos.channels.LocalChannelAdapter()) else mapOf("local" to adapter),
    )

    @Test fun requestIdIsDeterministicAndReconcilesToOneMessagePerTaskRevisionState() = runBlocking {
        assertEquals("request:42:3:await_user", ChannelProtocol.requestId(42, 3, "await_user"))
        assertTrue(runCatching { ChannelProtocol.requestId(0, 1, "x") }.isFailure)
        assertTrue(runCatching { ChannelProtocol.requestId(1, 1, "has space") }.isFailure)

        val svc = service()
        val reconciler = ChannelReconciler(svc, clock = { now })
        val thread = (svc.openTaskThread(42, "Task forty-two") as ChannelResult.Ok).value
        val first = (reconciler.reconcileTaskRequest(thread.id, 42, 3, "await_user") as ChannelResult.Ok).value
        assertEquals("request:42:3:await_user", first.requestId)
        assertTrue(first.created)
        val second = (reconciler.reconcileTaskRequest(thread.id, 42, 3, "await_user") as ChannelResult.Ok).value
        assertFalse(second.created)
        assertEquals(first.messageId, second.messageId)
        assertEquals(1, svc.messages(thread.id).size)
        val stored = svc.messages(thread.id).single()
        assertEquals("request:42:3:await_user", stored.requestId)
        assertEquals(first.deliveryIds, svc.deliveriesForMessage(stored.id).map { it.id })

        val newRevision = (reconciler.reconcileTaskRequest(thread.id, 42, 4, "await_user") as ChannelResult.Ok).value
        assertTrue(newRevision.created)
        val newState = (reconciler.reconcileTaskRequest(thread.id, 42, 4, "done", expectsReply = true) as ChannelResult.Ok).value
        assertTrue(newState.created)
        assertTrue(newRevision.messageId != first.messageId && newState.messageId != newRevision.messageId)
        assertEquals(3, svc.messages(thread.id).size)
        assertEquals(1, svc.pendingReplies(thread.id).size)

        val wrongTask = reconciler.reconcileTaskRequest(thread.id, 99, 1, "done")
        assertEquals("task_mismatch", (wrongTask as ChannelResult.Refused).code)
    }

    @Test fun reconcilerRetriesDueDeliveriesWithBackoffAndSettlesStatuses() = runBlocking {
        var calls = 0
        val flaky = object : ChannelAdapter {
            override val channel = "local"
            override suspend fun deliver(payload: DeliveryPayload): DeliveryOutcome {
                calls++
                return if (calls == 1) DeliveryOutcome.Retryable("temporary") else DeliveryOutcome.Delivered
            }
        }
        val svc = service(flaky)
        val reconciler = ChannelReconciler(svc, clock = { now })
        val thread = (svc.openTaskThread(7, "Delivery task") as ChannelResult.Ok).value
        val sent = (svc.send(thread.id, "agent", "deliver me") as ChannelResult.Ok).value
        assertEquals("pending", sent.deliveries.single().status)

        val firstPass = reconciler.reconcile(now = 1_000L)
        assertEquals(1, firstPass.retried)
        assertEquals(1, firstPass.retrying)
        assertEquals(0, firstPass.delivered)
        val afterRetry = svc.deliveriesForMessage(sent.message.id).single()
        assertEquals("retrying", afterRetry.status)
        assertEquals(1, afterRetry.attempts)
        assertEquals(now + ChannelService.backoffMs(1), afterRetry.nextAttemptAt)

        // before nextAttemptAt nothing is due
        assertTrue(reconciler.reconcileDeliveries(now = 1_500L).isEmpty())
        assertEquals("retrying", svc.deliveriesForMessage(sent.message.id).single().status)

        // once due, the same reconciler delivers it exactly once
        now = 2_000L
        val secondPass = reconciler.reconcile(now = 2_000L)
        assertEquals(1, secondPass.retried)
        assertEquals(1, secondPass.delivered)
        val delivered = svc.deliveriesForMessage(sent.message.id).single()
        assertEquals("delivered", delivered.status)
        assertEquals(2, delivered.attempts)
        assertTrue(reconciler.reconcileDeliveries(now = 9_000L).isEmpty())
        assertEquals(1, svc.messages(thread.id).size)
    }
}
