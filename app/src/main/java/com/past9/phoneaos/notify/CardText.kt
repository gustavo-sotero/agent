package com.past9.phoneaos.notify

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import com.past9.phoneaos.R
import com.past9.phoneaos.system.Identity

/** Pluggable seam for a future text provider; the default is deterministic localized templates (no model call). */
interface CardTextProvider {
    fun render(context: Context, type: String, variant: Int, args: Array<out Any>): String?
}

object CardText {
    private const val PREFS = "notify_text_variants"
    private const val VARIANTS = 3

    @Volatile var provider: CardTextProvider? = null

    fun nextVariant(context: Context, type: String): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prev = prefs.getInt(type, -1)
        val next = if (prev < 0) 0 else (prev + 1) % VARIANTS
        prefs.edit().putInt(type, next).apply()
        return next
    }

    fun template(context: Context, type: String, key: String, vararg args: Any): String {
        val variant = nextVariant(context, type)
        provider?.render(context, type, variant, args)?.let { return it }
        val res = context.resources
        val variantId = res.getIdentifier("card_${type}_${variant + 1}", "string", context.packageName)
        val id = variantId.takeIf { it != 0 } ?: res.getIdentifier("card_other_${variant + 1}", "string", context.packageName)
        val raw = if (id != 0) res.getString(id) else args.firstOrNull()?.toString().orEmpty()
        return if (args.isEmpty()) raw else runCatching { String.format(raw, *args) }.getOrDefault(raw)
    }

    fun body(context: Context, type: String, key: String, vararg args: Any): String = template(context, type, key, *args)

    fun publicTitle(context: Context): String = context.getString(R.string.notification_public_title)
    fun publicText(context: Context): String = context.getString(R.string.notification_public_text)

    /** The lock-screen version: only static generic localized strings, never card content (B-G8). */
    fun publicNotification(context: Context, channelId: String = "messages"): Notification {
        val st = com.past9.phoneaos.App.graph(context).settings.state.value
        return NotificationCompat.Builder(context, channelId)
            .setSmallIcon(Identity.statIcon(context, st.mascot))
            .setContentTitle(publicTitle(context))
            .setContentText(publicText(context))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
    }
}
