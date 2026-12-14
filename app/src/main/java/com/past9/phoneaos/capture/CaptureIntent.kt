package com.past9.phoneaos.capture

import android.content.Intent

/**
 * Reading and cleaning a capture intent, kept apart from the activity so the replay rules are testable:
 * a capture is taken once, its extras are stripped and its action reset, so a rotation or a recreated
 * activity cannot open a second sheet (TODO #47).
 */
object CaptureIntent {
    fun isCapture(intent: Intent?): Boolean = intent?.action == ACTION_CAPTURE

    fun text(intent: Intent?): String =
        intent?.getStringExtra(EXTRA_CAPTURE_TEXT).orEmpty().trim().take(CaptureNav.MAX_TEXT)

    /** The due instant, or null when it is absent or not a positive number. A bad extra never crashes. */
    fun due(intent: Intent?): Long? {
        if (intent == null || !intent.hasExtra(EXTRA_CAPTURE_DUE)) return null
        return runCatching { intent.getLongExtra(EXTRA_CAPTURE_DUE, Long.MIN_VALUE) }
            .onFailure { android.util.Log.w("Capture", "bad due extra") }
            .getOrNull()?.takeIf { it > 0 }
    }

    /** The same intent, stripped of everything that makes it a capture. */
    fun cleaned(intent: Intent?): Intent? {
        if (intent == null) return null
        val clean = Intent(intent)
        clean.action = Intent.ACTION_MAIN
        clean.removeExtra(EXTRA_CAPTURE_TEXT)
        clean.removeExtra(EXTRA_CAPTURE_DUE)
        return clean
    }
}
