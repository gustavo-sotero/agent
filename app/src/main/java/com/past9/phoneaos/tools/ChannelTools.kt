package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.channels.ChannelResult
import com.past9.phoneaos.channels.ChannelService
import com.past9.phoneaos.channels.SendResult
import com.past9.phoneaos.data.ChannelDeliveryRow
import com.past9.phoneaos.data.ChannelMessageRow
import com.past9.phoneaos.data.ChannelThreadRow
import org.json.JSONArray
import org.json.JSONObject

private const val CHANNELS_OFF = "not_enabled: channels are off; the user can turn them on in Settings."

private fun messageJson(m: ChannelMessageRow): JSONObject = JSONObject()
    .put("id", m.id).put("threadId", m.threadId).put("channel", m.channel).put("sender", m.sender)
    .put("body", m.body).put("replyToMessageId", m.replyToMessageId ?: JSONObject.NULL)
    .put("expectsReply", m.expectsReply).put("requestId", m.requestId ?: JSONObject.NULL)
    .put("createdAt", m.createdAt)

private fun deliveryJson(d: ChannelDeliveryRow): JSONObject = JSONObject()
    .put("id", d.id).put("messageId", d.messageId).put("channel", d.channel).put("status", d.status)
    .put("attempts", d.attempts).put("lastError", d.lastError)
    .put("nextAttemptAt", d.nextAttemptAt ?: JSONObject.NULL).put("createdAt", d.createdAt).put("updatedAt", d.updatedAt)

private fun threadJson(t: ChannelThreadRow): JSONObject = JSONObject()
    .put("id", t.id).put("taskId", t.taskId ?: JSONObject.NULL).put("channel", t.channel)
    .put("title", t.title).put("owner", t.owner).put("status", t.status)
    .put("instructions", t.instructions).put("members", t.membersJson).put("dependencies", t.dependenciesJson)
    .put("resources", t.resourcesJson).put("powers", t.powersJson)
    .put("createdAt", t.createdAt).put("updatedAt", t.updatedAt)

private fun resultJson(result: ChannelResult<SendResult>): String = when (result) {
    is ChannelResult.Refused -> JSONObject().put("refused", true).put("code", result.code).put("message", result.message).toString()
    is ChannelResult.Ok -> JSONObject()
        .put("messageId", result.value.message.id)
        .put("threadId", result.value.message.threadId)
        .put("created", result.value.created)
        .put("idempotencyKey", result.value.idempotencyKey)
        .put("expectsReply", result.value.message.expectsReply)
        .put("replyToMessageId", result.value.message.replyToMessageId ?: JSONObject.NULL)
        .put("deliveries", JSONArray(result.value.deliveries.map { deliveryJson(it) }))
        .toString()
}

class ChannelSendTool(private val service: ChannelService, private val enabled: () -> Boolean) : Tool {
    override val spec = ToolSpec("channel_send",
        "Append an immutable message to a channel task thread through the local mailbox model and create one delivery per target channel (feature-flagged off; local adapter only, no WhatsApp/SMS bridge). Optional idempotency_key makes retries return the same message id; optional expects_reply marks it awaiting a linked reply.",
        schema(listOf("body"),
            "thread_id" to int("Task thread id"),
            "task_id" to int("Task id whose local thread should be reused or opened when thread_id is absent"),
            "title" to str("Optional title when auto-opening a task thread"),
            "body" to str("Message body (up to 8000 characters)"),
            "channel" to str("Target channel (default: the thread's channel, local)"),
            "expects_reply" to bool("Mark this message as awaiting a reply"),
            "reply_to_message_id" to int("Optional earlier message in the same thread to link"),
            "idempotency_key" to str("Optional deterministic idempotency key"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!enabled()) return CHANNELS_OFF
        val channelArg = input.optString("channel").trim().takeIf { it.isNotEmpty() }
        val threadId = optLong(input.opt("thread_id")) ?: run {
            val taskId = optLong(input.opt("task_id")) ?: return "invalid_input: thread_id is required"
            val opened = service.openTaskThread(
                taskId = taskId,
                title = input.optString("title").trim().takeIf { it.isNotEmpty() } ?: "Task #$taskId",
                owner = "user",
                actor = "user",
                channel = channelArg ?: "local",
            )
            when (opened) {
                is ChannelResult.Ok -> opened.value.id
                is ChannelResult.Refused -> return JSONObject()
                    .put("refused", true).put("code", opened.code).put("message", opened.message).toString()
            }
        }
        val result = service.send(
            threadId = threadId,
            sender = "agent",
            body = input.optString("body"),
            channel = channelArg,
            replyToMessageId = optLong(input.opt("reply_to_message_id")),
            expectsReply = input.optBoolean("expects_reply", false),
            idempotencyKey = input.optString("idempotency_key").trim().takeIf { it.isNotEmpty() },
        )
        return resultJson(result)
    }
}

class ChannelReplyTool(private val service: ChannelService, private val enabled: () -> Boolean) : Tool {
    override val spec = ToolSpec("channel_reply",
        "Reply to a message in a channel task thread, linking replyToMessageId to the earlier message (feature-flagged off; local adapter only). Idempotency keys deterministically map retries to one message.",
        schema(listOf("thread_id", "reply_to_message_id", "body"),
            "thread_id" to int("Task thread id"),
            "reply_to_message_id" to int("Message id being replied to (must be in the same thread)"),
            "body" to str("Reply body"),
            "channel" to str("Target channel (default local)"),
            "expects_reply" to bool("Mark the reply as awaiting another reply"),
            "idempotency_key" to str("Optional deterministic idempotency key"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!enabled()) return CHANNELS_OFF
        val threadId = optLong(input.opt("thread_id")) ?: return "invalid_input: thread_id is required"
        val replyTo = optLong(input.opt("reply_to_message_id")) ?: return "invalid_input: reply_to_message_id is required"
        val result = service.reply(
            threadId = threadId,
            replyToMessageId = replyTo,
            sender = "agent",
            body = input.optString("body"),
            channel = input.optString("channel").trim().takeIf { it.isNotEmpty() },
            expectsReply = input.optBoolean("expects_reply", false),
            idempotencyKey = input.optString("idempotency_key").trim().takeIf { it.isNotEmpty() },
        )
        return resultJson(result)
    }
}

class ChannelListTool(private val service: ChannelService, private val enabled: () -> Boolean) : Tool {
    override val spec = ToolSpec("channel_list",
        "List append-only messages in a channel task thread (or by channel after a cursor) newest stored order with ids, reply links and request ids. Feature-flagged off.",
        schema(emptyList(),
            "thread_id" to int("Task thread id (omit to list by channel)"),
            "channel" to str("Channel name when no thread_id is given (default local)"),
            "after_id" to int("Only messages with id greater than this cursor"),
            "limit" to int("Maximum messages (default 100, max 500)"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!enabled()) return CHANNELS_OFF
        val limit = (optLong(input.opt("limit")) ?: 100L).toInt().coerceIn(1, 500)
        val threadId = optLong(input.opt("thread_id"))
        val rows = if (threadId != null) service.messages(threadId, limit)
        else service.channelMessages(input.optString("channel").trim().ifEmpty { "local" }, optLong(input.opt("after_id")) ?: 0L, limit)
        val arr = JSONArray(rows.map { messageJson(it) })
        return JSONObject().put("messages", arr).put("count", arr.length()).toString()
    }
}

class ChannelStatusTool(private val service: ChannelService, private val enabled: () -> Boolean) : Tool {
    override val spec = ToolSpec("channel_status",
        "Read channel status for a task thread (owner, status, message count, pending replies, delivery states) or list threads when no thread_id is given. Feature-flagged off.",
        schema(emptyList(),
            "thread_id" to int("Task thread id"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!enabled()) return CHANNELS_OFF
        val threadId = optLong(input.opt("thread_id"))
        if (threadId == null) {
            val arr = JSONArray(service.threads().map { threadJson(it) })
            return JSONObject().put("threads", arr).toString()
        }
        return when (val res = service.status(threadId)) {
            is ChannelResult.Refused -> JSONObject().put("refused", true).put("code", res.code).put("message", res.message).toString()
            is ChannelResult.Ok -> JSONObject()
                .put("thread", threadJson(res.value.thread))
                .put("messageCount", res.value.messages.size)
                .put("pendingReplies", JSONArray(res.value.pendingReplies.map { messageJson(it) }))
                .put("deliveries", JSONArray(res.value.deliveries.map { deliveryJson(it) }))
                .toString()
        }
    }
}

private fun optLong(raw: Any?): Long? = when (raw) {
    is Number -> raw.toLong()
    is String -> raw.trim().toLongOrNull()
    else -> null
}

object ChannelTools {
    /** The P2.8 channel tool set, registered by AgentRuntime only while SettingsStore.channelsEnabled() is on. */
    fun all(service: ChannelService, enabled: () -> Boolean): List<Tool> = listOf(
        ChannelSendTool(service, enabled),
        ChannelListTool(service, enabled),
        ChannelReplyTool(service, enabled),
        ChannelStatusTool(service, enabled),
    )
}
