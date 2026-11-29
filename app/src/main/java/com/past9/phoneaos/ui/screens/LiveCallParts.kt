package com.past9.phoneaos.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.data.ChatItem
import org.json.JSONObject

/**
 * A live assistant session is a call: it is drawn by the same collapsed call block as any voice call, and its hand-offs
 * (the jobs Live gave the agent) are listed inside it with the user's own words, never as messages the user typed.
 * The call record's fields (docs/live-voice.md): kind "live_assistant", handoffs [{at, request, spoken, include_screen}];
 * on this phone's own chat the same facts ride on call rows (meta live, handoff, spoken).
 */
object LiveCallParts {
    data class Hand(val request: String, val spoken: String, val includeScreen: Boolean)

    private fun meta(i: ChatItem): JSONObject = runCatching { JSONObject(i.meta) }.getOrDefault(JSONObject())

    /** The computer's own marking of a live row (`meta.live`, an object with origin/spoken/session) or this phone's (`meta.live` true). */
    private fun liveOf(m: JSONObject): JSONObject? = m.optJSONObject("live") ?: if (m.optBoolean("live")) m else null

    fun isLive(items: List<ChatItem>): Boolean = items.any { liveOf(meta(it)) != null }

    /**
     * A row that belongs inside a call block even though it is not one of this phone's own call lines: a hand-off the
     * computer replicated back, marked `meta.live` (and `meta.via` "call"). It is never drawn as a message the user typed.
     */
    fun isLiveRow(i: ChatItem): Boolean = i.kind == "user" && meta(i).optJSONObject("live") != null

    /** What the agent was asked, without the notes only the agent reads. */
    private fun cleanRequest(text: String): String = text.substringBefore(com.past9.phoneaos.assist.AssistMessage.MARK).substringBefore("\n[Live voice hand-off").trim()

    /**
     * The hand-off a call row stands for, or null for an ordinary line of the call: this phone's own (`meta.handoff`) or
     * one the computer replicated back (`meta.live` object with the user's `spoken` words).
     */
    fun handoffOf(i: ChatItem): Hand? {
        val m = meta(i)
        if (i.kind == "user") m.optJSONObject("live")?.let { l -> return Hand(cleanRequest(i.text), l.optString("spoken").trim(), l.optBoolean("include_screen")) }
        return m.takeIf { it.optBoolean("handoff") }?.let { Hand(cleanRequest(i.text), it.optString("spoken").trim(), it.optBoolean("include_screen")) }
    }

    fun handoffs(items: List<ChatItem>): List<Hand> = items.mapNotNull(::handoffOf)

    /** The hand-offs of a call the computer logged (its record's handoffs array). */
    fun fromMeta(meta: JSONObject): List<Hand> = meta.optJSONArray("handoffs")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Hand(it.optString("request").trim(), it.optString("spoken").trim(), it.optBoolean("include_screen")) }.filter { it.request.isNotBlank() }
    }.orEmpty()

    /**
     * "Live voice · 3 min · 12 messages · 2 hand-offs", built from resources: the kind of call, how long it
     * ran, how many messages went by and what it handed to the agent, in the reader's language.
     */
    fun titleText(context: android.content.Context, call: com.past9.phoneaos.voice.CallTitle, live: Boolean, hands: Int): String {
        val head = context.getString(if (live) R.string.chat_live_voice else R.string.chat_voice_call)
        val took = when {
            call.seconds < 5 -> ""
            call.seconds < 60 -> context.getString(R.string.chat_call_secs, call.seconds)
            else -> context.getString(R.string.chat_call_mins, ((call.seconds + 30) / 60).toInt())
        }
        val messages = if (call.messages <= 0) "" else context.getString(R.string.chat_call_messages, call.messages)
        val hand = if (hands > 0) context.getString(R.string.chat_live_handoffs, hands) else ""
        return listOf(head, took, messages, hand).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** The same line inside a screen. */
    @Composable
    fun title(call: com.past9.phoneaos.voice.CallTitle, live: Boolean, hands: Int): String =
        titleText(androidx.compose.ui.platform.LocalContext.current, call, live, hands)

    /** The one line shown while the call is folded: what it handed to the agent, else the last thing said. */
    fun summaryText(context: android.content.Context, last: String, hands: List<Hand>): String =
        if (hands.isEmpty()) last else context.getString(R.string.chat_handed_to_agent, hands.last().request)

    @Composable
    fun summary(last: String, hands: List<Hand>): String =
        summaryText(androidx.compose.ui.platform.LocalContext.current, last, hands)
}

/** One hand-off inside the opened call: what Live asked the agent to do, and what the user actually said, as a quote. */
@Composable
fun HandoffEntry(request: String, spoken: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Bolt, null, Modifier.size(14.dp), tint = cs.primary)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.chat_sent_to_agent), style = MaterialTheme.typography.labelMedium, color = cs.primary)
        }
        Text(request, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
        if (spoken.isNotBlank()) Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(cs.outlineVariant, androidx.compose.foundation.shape.CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.chat_you_said, spoken), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }
}
