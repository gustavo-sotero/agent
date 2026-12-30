package com.past9.phoneaos.notify

import com.past9.phoneaos.data.ChatItem
import org.json.JSONArray
import org.json.JSONObject

/** Exactly four tray buckets (B-G1). */
enum class CardCategory(val groupKey: String) {
    HABITS("phoneaos.habits"),
    REMINDERS("phoneaos.reminders"),
    CHAT("phoneaos.chat"),
    INBOX("phoneaos.inbox"),
}

enum class Urgency { NORMAL, REPLY, WAKE, URGENT_RING, FOCUS_URGENT, URGENT_HABIT }

data class CardAction(
    val id: String,
    val label: String,
    val kind: String,
    val primary: Boolean = false,
    val secondary: Boolean = false,
    val payload: JSONObject = JSONObject(),
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("label", label).put("kind", kind)
        .put("primary", primary).put("secondary", secondary).put("payload", payload)

    companion object {
        fun fromJson(o: JSONObject): CardAction = CardAction(
            id = o.optString("id"), label = o.optString("label"), kind = o.optString("kind"),
            primary = o.optBoolean("primary", false), secondary = o.optBoolean("secondary", false),
            payload = o.optJSONObject("payload") ?: JSONObject(),
        )
    }
}

/**
 * One agent card/notification occurrence. The public lock-screen version is always static localization
 * (B-G8), so there are deliberately no per-card public title/text fields.
 */
data class CardSpec(
    val key: String,
    val type: String,
    val title: String,
    val text: String,
    val category: CardCategory,
    val channelId: String,
    val urgency: Urgency = Urgency.NORMAL,
    val actions: List<CardAction> = emptyList(),
    val ideas: List<String> = emptyList(),
    val ref: JSONObject = JSONObject(),
    val route: String? = null,
    /** True when this publish updates an existing notification in place (no re-alert). */
    val inPlace: Boolean = false,
)

data class CardItemResult(val card: ChatItem, val pushed: Boolean)

object CardMeta {
    const val KIND = "notification"
    fun categoryWire(c: CardCategory): String = when (c) {
        CardCategory.HABITS -> "habits"
        CardCategory.REMINDERS -> "reminders"
        CardCategory.INBOX -> "inbox"
        CardCategory.CHAT -> "chat"
    }
    fun categoryOf(wire: String): CardCategory = when (wire) {
        "habits" -> CardCategory.HABITS
        "reminders" -> CardCategory.REMINDERS
        "inbox" -> CardCategory.INBOX
        else -> CardCategory.CHAT
    }
    fun actions(meta: JSONObject): List<CardAction> {
        val arr: JSONArray = meta.optJSONArray("actions") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(CardAction::fromJson) }
    }
    fun closed(state: String): Boolean = state !in setOf("open", "seen")
}
