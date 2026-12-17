package com.past9.phoneaos.channels

import androidx.room.withTransaction
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChannelCursorRow
import com.past9.phoneaos.data.ChannelDeliveryRow
import com.past9.phoneaos.data.ChannelIdempotencyRow
import com.past9.phoneaos.data.ChannelMessageRow
import com.past9.phoneaos.data.ChannelThreadRow
import com.past9.phoneaos.data.ChannelTombstoneRow
import org.json.JSONArray
import java.security.MessageDigest

/** P2.8 result wrapper: mutations that only the person may perform refuse routine/agent actors. */
sealed interface ChannelResult<out T> {
    data class Ok<T>(val value: T) : ChannelResult<T>
    data class Refused(val code: String, val message: String) : ChannelResult<Nothing>
}

object ChannelGuards {
    const val PERSON = "user"
    fun normalizeActor(raw: String): String = raw.trim().lowercase().ifEmpty { "user" }
    fun isPerson(actor: String): Boolean {
        val a = normalizeActor(actor)
        return a == "user" || a == "person" || a.startsWith("user:") || a.startsWith("person:")
    }
    /** Non-null refusal reason when an agent/routine actor tries a person-only action. */
    fun onlyPerson(actor: String, action: String): String? =
        if (isPerson(actor)) null else "Only the person may $action; ${normalizeActor(actor)} cannot."
}

object ChannelProtocol {
    const val MAX_BODY_CHARS = 8_000
    const val MAX_INSTRUCTIONS_CHARS = 8_000
    const val REQUEST_PREFIX = "request:"

    /** Deterministic request id `request:<taskId>:<revision>:<state>`. */
    fun requestId(taskId: Long, revision: Int, state: String): String {
        require(taskId > 0) { "taskId must be positive" }
        require(revision >= 0) { "revision must be non-negative" }
        val s = state.trim()
        require(s.isNotEmpty() && s.none { it.isWhitespace() }) { "state must be a non-empty token" }
        return "$REQUEST_PREFIX$taskId:$revision:$s"
    }

    /** Deterministic fallback idempotency key when the caller did not supply one. */
    fun deterministicIdempotencyKey(threadId: Long, sender: String, body: String, replyTo: Long?, requestId: String?): String {
        val material = listOf(threadId.toString(), sender.trim().lowercase(), body, replyTo?.toString() ?: "", requestId ?: "").joinToString("\u001f")
        val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
        return "auto:" + digest.joinToString("") { "%02x".format(it) }
    }
}

/** Local-only adapter contract. This task ships no WhatsApp/SMS/third-party bridge. */
data class DeliveryPayload(
    val deliveryId: Long,
    val messageId: Long,
    val threadId: Long,
    val channel: String,
    val body: String,
    val attempt: Int,
)

sealed interface DeliveryOutcome {
    data object Delivered : DeliveryOutcome
    data class Retryable(val error: String) : DeliveryOutcome
    data class Permanent(val error: String) : DeliveryOutcome
}

interface ChannelAdapter {
    val channel: String
    suspend fun deliver(payload: DeliveryPayload): DeliveryOutcome
}

/** The only adapter wired in production: records local delivery, nothing leaves the phone. */
class LocalChannelAdapter(override val channel: String = "local") : ChannelAdapter {
    override suspend fun deliver(payload: DeliveryPayload): DeliveryOutcome = DeliveryOutcome.Delivered
}

data class SendResult(
    val message: ChannelMessageRow,
    val deliveries: List<ChannelDeliveryRow>,
    val created: Boolean,
    val idempotencyKey: String,
)

data class ThreadStatus(
    val thread: ChannelThreadRow,
    val messages: List<ChannelMessageRow>,
    val pendingReplies: List<ChannelMessageRow>,
    val deliveries: List<ChannelDeliveryRow>,
)

/**
 * P2.8 mailbox/message service over Room. Messages are append-only and immutable; deliveries are separate rows
 * with retry statuses; idempotency keys deterministically map to message ids; cursors move forward only; task
 * threads have one solo owner and serialize overlapping dependencies/resources; only-person guards protect
 * membership, instructions, run cancellation and powers.
 */
class ChannelService(
    private val db: AppDb,
    private val clock: () -> Long = System::currentTimeMillis,
    private val adapters: Map<String, ChannelAdapter> = mapOf("local" to LocalChannelAdapter()),
    private val taskDone: suspend (Long) -> Boolean = { false },
) {
    private val dao = db.channels()

    suspend fun openTaskThread(
        taskId: Long,
        title: String,
        owner: String = ChannelGuards.PERSON,
        actor: String = ChannelGuards.PERSON,
        channel: String = "local",
        instructions: String = "",
        dependencies: List<Long> = emptyList(),
        resources: List<String> = emptyList(),
    ): ChannelResult<ChannelThreadRow> {
        ChannelGuards.onlyPerson(actor, "open or own a task thread")?.let { return ChannelResult.Refused("only_person", it) }
        if (taskId <= 0) return ChannelResult.Refused("invalid_input", "taskId must be positive")
        if (!ChannelGuards.isPerson(owner)) return ChannelResult.Refused("invalid_owner", "A task thread has one solo person owner.")
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty() || cleanTitle.length > 200) return ChannelResult.Refused("invalid_input", "title is required (up to 200 characters)")
        if (instructions.length > ChannelProtocol.MAX_INSTRUCTIONS_CHARS) return ChannelResult.Refused("invalid_input", "instructions are too long")
        if (dependencies.any { it <= 0 }) return ChannelResult.Refused("invalid_input", "dependencies must be positive task ids")
        val now = clock()
        return db.withTransaction {
            if (dao.activeThreadForTask(taskId) != null) {
                return@withTransaction ChannelResult.Refused("thread_exists", "This task already has an active solo thread.")
            }
            val pendingDep = dependencies.distinct().firstOrNull { !taskDone(it) }
            if (pendingDep != null) {
                return@withTransaction ChannelResult.Refused("dependency_pending", "Task $pendingDep must finish before this thread can start.")
            }
            val wanted = normalizeResources(resources)
            val active = dao.activeThreads()
            val busy = active.firstOrNull { t -> normalizeResources(parseStrings(t.resourcesJson)).any { it in wanted } }
            if (busy != null && wanted.isNotEmpty()) {
                return@withTransaction ChannelResult.Refused("resource_busy", "Thread #${busy.id} already holds a shared resource.")
            }
            val row = ChannelThreadRow(
                taskId = taskId, channel = channel.trim().ifEmpty { "local" }, title = cleanTitle, owner = ChannelGuards.PERSON,
                instructions = instructions.trim(), dependenciesJson = encodeLongs(dependencies.distinct()),
                resourcesJson = encodeStrings(wanted), createdAt = now, updatedAt = now,
            )
            val id = dao.insertThread(row)
            ChannelResult.Ok(row.copy(id = id))
        }
    }

    suspend fun send(
        threadId: Long,
        sender: String,
        body: String,
        channel: String? = null,
        replyToMessageId: Long? = null,
        expectsReply: Boolean = false,
        requestId: String? = null,
        idempotencyKey: String? = null,
        deliveriesTo: List<String>? = null,
    ): ChannelResult<SendResult> {
        val thread = dao.thread(threadId) ?: return ChannelResult.Refused("thread_not_found", "No thread $threadId")
        if (thread.status != "active") return ChannelResult.Refused("thread_closed", "Thread $threadId is ${thread.status}")
        val text = body.trim()
        if (text.isEmpty() || text.length > ChannelProtocol.MAX_BODY_CHARS) {
            return ChannelResult.Refused("invalid_input", "body is required (up to ${ChannelProtocol.MAX_BODY_CHARS} characters)")
        }
        val req = requestId?.trim()?.takeIf { it.isNotEmpty() }
        if (req != null && req.length > 200) return ChannelResult.Refused("invalid_input", "requestId is too long")
        if (replyToMessageId != null) {
            val target = dao.message(replyToMessageId)
            if (target == null || target.threadId != threadId) {
                return ChannelResult.Refused("reply_target_missing", "Message $replyToMessageId is not in thread $threadId")
            }
        }
        if (req != null) {
            dao.messageByRequestId(threadId, req)?.let { existing ->
                val key = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() } ?: req
                return ChannelResult.Ok(SendResult(existing, dao.deliveriesForMessage(existing.id), false, key))
            }
        }
        val key = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
            ?: req
            ?: ChannelProtocol.deterministicIdempotencyKey(threadId, sender, text, replyToMessageId, null)
        if (key.length > 300) return ChannelResult.Refused("invalid_input", "idempotency key is too long")
        dao.idempotency(key)?.let { mapping ->
            val existing = dao.message(mapping.messageId)
            if (existing != null) {
                return ChannelResult.Ok(SendResult(existing, dao.deliveriesForMessage(existing.id), false, key))
            }
        }
        val cleanSender = ChannelGuards.normalizeActor(sender)
        val targetChannel = channel?.trim()?.takeIf { it.isNotEmpty() } ?: thread.channel
        val channels = (deliveriesTo?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }?.distinct()?.takeIf { it.isNotEmpty() } ?: listOf(targetChannel))
        val now = clock()
        return db.withTransaction {
            val messageId = dao.insertMessage(ChannelMessageRow(
                threadId = threadId, channel = targetChannel, sender = cleanSender, body = text,
                replyToMessageId = replyToMessageId, expectsReply = expectsReply, requestId = req, createdAt = now,
            ))
            dao.insertIdempotency(ChannelIdempotencyRow(key = key, messageId = messageId, createdAt = now))
            val deliveries = channels.map { c ->
                val d = ChannelDeliveryRow(messageId = messageId, channel = c, status = "pending", attempts = 0, createdAt = now, updatedAt = now)
                val id = dao.insertDelivery(d)
                d.copy(id = id)
            }
            ChannelResult.Ok(SendResult(dao.message(messageId)!!, deliveries, true, key))
        }
    }

    suspend fun reply(
        threadId: Long,
        replyToMessageId: Long,
        sender: String,
        body: String,
        channel: String? = null,
        expectsReply: Boolean = false,
        idempotencyKey: String? = null,
    ): ChannelResult<SendResult> {
        val target = dao.message(replyToMessageId)
        if (target == null || target.threadId != threadId) {
            return ChannelResult.Refused("reply_target_missing", "Message $replyToMessageId is not in thread $threadId")
        }
        return send(threadId, sender, body, channel = channel, replyToMessageId = replyToMessageId,
            expectsReply = expectsReply, idempotencyKey = idempotencyKey)
    }

    suspend fun deliver(deliveryId: Long): ChannelResult<ChannelDeliveryRow> {
        val delivery = dao.delivery(deliveryId) ?: return ChannelResult.Refused("delivery_not_found", "No delivery $deliveryId")
        if (delivery.status == "delivered") return ChannelResult.Ok(delivery)
        val message = dao.message(delivery.messageId) ?: return ChannelResult.Refused("message_not_found", "No message ${delivery.messageId}")
        val now = clock()
        val attempt = delivery.attempts + 1
        val adapter = adapters[delivery.channel]
        val outcome: DeliveryOutcome = if (adapter == null) {
            DeliveryOutcome.Permanent("adapter_not_configured: ${delivery.channel}")
        } else {
            try {
                adapter.deliver(DeliveryPayload(delivery.id, message.id, message.threadId, delivery.channel, message.body, attempt))
            } catch (t: Throwable) {
                DeliveryOutcome.Retryable(t.message ?: t::class.java.simpleName)
            }
        }
        val updated = when (outcome) {
            is DeliveryOutcome.Delivered -> delivery.copy(status = "delivered", attempts = attempt, lastError = "", nextAttemptAt = null, updatedAt = now)
            is DeliveryOutcome.Permanent -> delivery.copy(status = "failed", attempts = attempt, lastError = outcome.error.take(500), nextAttemptAt = null, updatedAt = now)
            is DeliveryOutcome.Retryable -> if (attempt >= MAX_DELIVERY_ATTEMPTS) {
                delivery.copy(status = "failed", attempts = attempt, lastError = outcome.error.take(500), nextAttemptAt = null, updatedAt = now)
            } else {
                delivery.copy(status = "retrying", attempts = attempt, lastError = outcome.error.take(500), nextAttemptAt = now + backoffMs(attempt), updatedAt = now)
            }
        }
        dao.updateDelivery(updated)
        return ChannelResult.Ok(updated)
    }

    suspend fun advanceCursor(channel: String, reader: String, messageId: Long): ChannelResult<ChannelCursorRow> {
        val cleanChannel = channel.trim().ifEmpty { "local" }
        val cleanReader = reader.trim()
        if (cleanReader.isEmpty()) return ChannelResult.Refused("invalid_input", "reader is required")
        val message = dao.message(messageId)
        if (message == null || message.channel != cleanChannel) return ChannelResult.Refused("message_not_found", "No message $messageId in channel $cleanChannel")
        val existing = dao.cursor(cleanChannel, cleanReader)
        if (existing != null && messageId <= existing.lastMessageId) return ChannelResult.Ok(existing)
        val row = ChannelCursorRow(cleanChannel, cleanReader, messageId, clock())
        dao.putCursor(row)
        return ChannelResult.Ok(row)
    }

    suspend fun tombstone(
        entityType: String,
        entityId: Long,
        actor: String = ChannelGuards.PERSON,
        reason: String = "",
        channel: String = "local",
    ): ChannelResult<ChannelTombstoneRow> {
        ChannelGuards.onlyPerson(actor, "delete or tombstone channel rows")?.let { return ChannelResult.Refused("only_person", it) }
        val type = entityType.trim().lowercase()
        if (type !in setOf("message", "thread", "delivery")) return ChannelResult.Refused("invalid_input", "entityType must be message, thread or delivery")
        val exists = when (type) {
            "message" -> dao.message(entityId) != null
            "thread" -> dao.thread(entityId) != null
            else -> dao.delivery(entityId) != null
        }
        if (!exists) return ChannelResult.Refused("not_found", "No $type $entityId")
        dao.tombstoneFor(type, entityId)?.let { return ChannelResult.Ok(it) }
        val row = ChannelTombstoneRow(entityType = type, entityId = entityId, channel = channel.trim().ifEmpty { "local" }, reason = reason.trim().take(500), deletedAt = clock())
        val id = dao.insertTombstone(row)
        return ChannelResult.Ok(dao.tombstoneFor(type, entityId) ?: row.copy(id = id))
    }

    suspend fun addMember(threadId: Long, actor: String, member: String): ChannelResult<ChannelThreadRow> =
        mutateThread(threadId, actor, "add members") { row ->
            val m = member.trim()
            if (m.isEmpty() || m.length > 120) return@mutateThread ChannelResult.Refused("invalid_input", "member is required")
            val list = parseStrings(row.membersJson).toMutableList()
            if (m !in list) list += m
            ChannelResult.Ok(row.copy(membersJson = encodeStrings(list), updatedAt = clock()))
        }

    suspend fun changeInstructions(threadId: Long, actor: String, instructions: String): ChannelResult<ChannelThreadRow> =
        mutateThread(threadId, actor, "change thread instructions") { row ->
            val text = instructions.trim()
            if (text.length > ChannelProtocol.MAX_INSTRUCTIONS_CHARS) return@mutateThread ChannelResult.Refused("invalid_input", "instructions are too long")
            ChannelResult.Ok(row.copy(instructions = text, updatedAt = clock()))
        }

    suspend fun cancelRun(threadId: Long, actor: String, reason: String = ""): ChannelResult<ChannelThreadRow> =
        mutateThread(threadId, actor, "cancel a run") { row ->
            ChannelResult.Ok(row.copy(status = "cancelled", updatedAt = clock()))
        }

    suspend fun expandPowers(threadId: Long, actor: String, powers: List<String>): ChannelResult<ChannelThreadRow> =
        mutateThread(threadId, actor, "expand powers") { row ->
            val current = parseStrings(row.powersJson).toMutableList()
            powers.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.forEach { if (it !in current) current += it }
            ChannelResult.Ok(row.copy(powersJson = encodeStrings(current), updatedAt = clock()))
        }

    suspend fun archiveThread(threadId: Long, actor: String): ChannelResult<ChannelThreadRow> =
        mutateThread(threadId, actor, "archive a thread") { row ->
            ChannelResult.Ok(row.copy(status = "archived", updatedAt = clock()))
        }

    private suspend fun mutateThread(
        threadId: Long,
        actor: String,
        action: String,
        change: (ChannelThreadRow) -> ChannelResult<ChannelThreadRow>,
    ): ChannelResult<ChannelThreadRow> {
        ChannelGuards.onlyPerson(actor, action)?.let { return ChannelResult.Refused("only_person", it) }
        val row = dao.thread(threadId) ?: return ChannelResult.Refused("thread_not_found", "No thread $threadId")
        val result = change(row)
        if (result is ChannelResult.Ok) dao.updateThread(result.value)
        return result
    }

    suspend fun messages(threadId: Long, limit: Int = 200): List<ChannelMessageRow> = dao.messages(threadId, limit.coerceIn(1, 500))
    suspend fun channelMessages(channel: String, afterId: Long = 0, limit: Int = 200): List<ChannelMessageRow> =
        dao.messagesAfter(channel.trim().ifEmpty { "local" }, afterId.coerceAtLeast(0), limit.coerceIn(1, 500))
    suspend fun pendingReplies(threadId: Long): List<ChannelMessageRow> = dao.pendingReplies(threadId)
    suspend fun deliveriesForMessage(messageId: Long): List<ChannelDeliveryRow> = dao.deliveriesForMessage(messageId)
    suspend fun dueDeliveries(now: Long, limit: Int = 50): List<ChannelDeliveryRow> = dao.dueDeliveries(now, limit.coerceIn(1, 200))
    suspend fun messageByRequestId(threadId: Long, requestId: String): ChannelMessageRow? = dao.messageByRequestId(threadId, requestId)
    suspend fun thread(threadId: Long): ChannelThreadRow? = dao.thread(threadId)
    suspend fun threads(): List<ChannelThreadRow> = dao.threads()

    suspend fun status(threadId: Long): ChannelResult<ThreadStatus> {
        val thread = dao.thread(threadId) ?: return ChannelResult.Refused("thread_not_found", "No thread $threadId")
        val messages = dao.messages(threadId, 500)
        val deliveries = messages.flatMap { dao.deliveriesForMessage(it.id) }
        return ChannelResult.Ok(ThreadStatus(thread, messages, dao.pendingReplies(threadId), deliveries))
    }

    companion object {
        const val MAX_DELIVERY_ATTEMPTS = 3
        fun backoffMs(attempt: Int): Long = 1_000L * attempt.coerceAtLeast(1)
    }
}

internal fun normalizeResources(raw: List<String>): List<String> =
    raw.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().sorted()

internal fun parseStrings(json: String?): List<String> {
    if (json.isNullOrBlank()) return emptyList()
    val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i -> arr.opt(i)?.takeUnless { it == org.json.JSONObject.NULL }?.toString() }
}

internal fun encodeStrings(list: List<String>): String = JSONArray().apply { list.forEach { put(it) } }.toString()

internal fun encodeLongs(list: List<Long>): String = JSONArray().apply { list.forEach { put(it) } }.toString()
