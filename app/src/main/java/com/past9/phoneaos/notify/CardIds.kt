package com.past9.phoneaos.notify

import java.security.MessageDigest

/** Key-derived notification ids, far above every legacy range (voice/reply 1.5B, keys 50M, reminders 200k). */
object CardIds {
    const val NOTIFICATION_BASE = 1_600_000_000
    const val NOTIFICATION_SPAN = 100_000_000
    const val GROUP_SUMMARY_BASE = 1_590_000_000

    private fun hash(key: String): Int {
        val d = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return ((d[0].toInt() and 0xff) shl 24) or ((d[1].toInt() and 0xff) shl 16) or
            ((d[2].toInt() and 0xff) shl 8) or (d[3].toInt() and 0xff)
    }

    fun notificationId(key: String): Int = NOTIFICATION_BASE + Math.floorMod(hash(key), NOTIFICATION_SPAN)

    fun requestCode(key: String, actionIndex: Int): Int = notificationId(key) + actionIndex * 100_000_000

    fun groupSummaryId(category: CardCategory): Int = GROUP_SUMMARY_BASE + category.ordinal
}
