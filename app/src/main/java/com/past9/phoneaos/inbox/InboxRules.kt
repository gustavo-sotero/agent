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
    fun decide(n: NotificationRow, muted: Set<String>): InboxVerdict =
        if (n.pkg in muted) InboxVerdict.Drop else InboxVerdict.Keep(priority = "normal", why = "")
}
