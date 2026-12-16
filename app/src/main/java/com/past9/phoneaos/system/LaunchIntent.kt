package com.past9.phoneaos.system

import android.content.Intent
import com.past9.phoneaos.capture.CaptureIntent

/**
 * A launch intent is a command, not state: once the app has acted on it, nothing may replay it. Rotation recreates
 * the Activity with the same intent, so every launch extra, the action and the data are stripped and installed back
 * through `setIntent` (TODO #47).
 */
object LaunchIntent {
    /** Every extra `MainActivity.handle` reads as a launch command. */
    internal val KEYS = listOf(
        "person", "miniapp", "open", "url", "reminder_fsi", "settings_section", "chat_item",
        Intent.EXTRA_TEXT, Intent.EXTRA_SUBJECT,
    )

    /** The state after the app has acted on [intent]: no extra is left for a recreation to replay. */
    fun consumed(intent: Intent?): Intent {
        // Capture extras are stripped first, so its cleaned action is not reinstated by the generic pass.
        val base = CaptureIntent.cleaned(intent) ?: intent ?: Intent()
        val clean = Intent(base)
        for (key in KEYS) clean.removeExtra(key)
        clean.action = null
        clean.data = null
        return clean
    }
}
