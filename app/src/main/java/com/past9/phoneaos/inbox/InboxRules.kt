package com.past9.phoneaos.inbox

import com.past9.phoneaos.data.NotificationRow

/** What the local rules (V17: mute and dedupe only) decide before any model sees a notification. */
sealed interface InboxVerdict {
    /** A muted app produces no row at all. */
    data object Drop : InboxVerdict

    /** Keep it; the wording is for the card, the priority is the only judgement made here. */
    data class Keep(val priority: String, val why: String) : InboxVerdict
}

object InboxRules {
    /**
     * A mute names the package when the reference still carries one, and the display label when an
     * old item lost it; matching both is what keeps a mute working across the week the raw
     * notification table prunes at.
     */
    fun decide(n: NotificationRow, muted: Set<String>): InboxVerdict =
        if (n.pkg in muted || n.app in muted) InboxVerdict.Drop else InboxVerdict.Keep(priority = "normal", why = "")

    /**
     * The inbox row keeps the notification id for dedupe and the package in front of it, because the
     * notification table prunes after a week while an inbox item lives for thirty days: muting an old
     * item still has to find the package it came from. Legacy refs (a bare id) have no package.
     */
    fun ref(n: NotificationRow): String = "${n.pkg}:${n.id}"

    fun packageOf(ref: String): String? {
        val at = ref.lastIndexOf(':')
        if (at <= 0 || ref.substring(at + 1).toLongOrNull() == null) return null
        return ref.substring(0, at).takeIf { it.isNotBlank() }
    }
}
