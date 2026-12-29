package com.past9.phoneaos.channels

import com.past9.phoneaos.data.ChannelDeliveryRow
import com.past9.phoneaos.data.SettingsStore

data class ReconcileOutcome(
    val requestId: String,
    val messageId: Long,
    val created: Boolean,
    val deliveryIds: List<Long>,
)

data class ReconcileSummary(
    val retried: Int,
    val delivered: Int,
    val retrying: Int,
    val failed: Int,
)

/**
 * P2.8 reconciler: deterministic request ids `request:<taskId>:<revision>:<state>` map to at most one message per
 * task thread (retries return the existing message), and due pending/retrying deliveries are retried through the
 * configured local adapter.
 */
class ChannelReconciler(
    private val service: ChannelService,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun reconcileTaskRequest(
        threadId: Long,
        taskId: Long,
        revision: Int,
        state: String,
        sender: String = "agent",
        body: String? = null,
        channel: String? = null,
        expectsReply: Boolean = false,
        idempotencyKey: String? = null,
    ): ChannelResult<ReconcileOutcome> {
        val thread = service.thread(threadId) ?: return ChannelResult.Refused("thread_not_found", "No thread $threadId")
        if (thread.taskId != taskId) return ChannelResult.Refused("task_mismatch", "Thread $threadId belongs to task ${thread.taskId}, not $taskId")
        if (thread.status != "active") return ChannelResult.Refused("thread_closed", "Thread $threadId is ${thread.status}")
        val requestId = ChannelProtocol.requestId(taskId, revision, state)
        val existing = service.messageByRequestId(threadId, requestId)
        if (existing != null) {
            return ChannelResult.Ok(ReconcileOutcome(requestId, existing.id, false, service.deliveriesForMessage(existing.id).map { it.id }))
        }
        val text = body?.trim()?.takeIf { it.isNotEmpty() } ?: "Task $taskId revision $revision $state"
        return when (val sent = service.send(
            threadId = threadId, sender = sender, body = text, channel = channel,
            expectsReply = expectsReply, requestId = requestId, idempotencyKey = idempotencyKey ?: requestId,
        )) {
            is ChannelResult.Refused -> sent
            is ChannelResult.Ok -> ChannelResult.Ok(ReconcileOutcome(requestId, sent.value.message.id, sent.value.created, sent.value.deliveries.map { it.id }))
        }
    }

    suspend fun reconcileDeliveries(now: Long = clock(), limit: Int = 50): List<ChannelDeliveryRow> {
        val due = service.dueDeliveries(now, limit)
        val updated = ArrayList<ChannelDeliveryRow>(due.size)
        for (d in due) {
            when (val res = service.deliver(d.id)) {
                is ChannelResult.Ok -> updated += res.value
                is ChannelResult.Refused -> Unit
            }
        }
        return updated
    }

    suspend fun reconcile(now: Long = clock(), limit: Int = 50): ReconcileSummary {
        val rows = reconcileDeliveries(now, limit)
        return ReconcileSummary(
            retried = rows.size,
            delivered = rows.count { it.status == "delivered" },
            retrying = rows.count { it.status == "retrying" },
            failed = rows.count { it.status == "failed" },
        )
    }
}

/**
 * Production entry point for the local channel reconciler: the app's background maintenance loop calls
 * [tick], which does nothing while the feature flag is off and retries due local deliveries when it is on.
 */
object ChannelMaintenance {
    suspend fun tick(
        settings: SettingsStore,
        service: ChannelService,
        now: Long = System.currentTimeMillis(),
        limit: Int = 50,
    ): ReconcileSummary? {
        if (!settings.channelsEnabled()) return null
        return ChannelReconciler(service, { now }).reconcile(now, limit)
    }
}
