package com.past9.phoneaos.capture

import kotlinx.coroutines.flow.MutableStateFlow

/** What a widget, a shortcut, Home or the voice button sends: the capture sheet, opened once. */
const val ACTION_CAPTURE = "com.past9.phoneaos.action.CAPTURE"
const val EXTRA_CAPTURE_TEXT = "capture_text"
const val EXTRA_CAPTURE_DUE = "capture_due"

/**
 * One capture request, held until the sheet takes it. A widget, a launcher shortcut, Home and
 * dictation all land here, so none of them can grow a second task sheet of its own.
 */
object CaptureNav {
    data class Ask(val text: String = "", val dueAt: Long? = null)

    val asks = MutableStateFlow<Ask?>(null)

    fun ask(text: String = "", dueAt: Long? = null) {
        asks.value = Ask(text.take(MAX_TEXT), dueAt)
    }

    /** The request waiting, cleared as it is handed over: a sheet opens once per ask. */
    fun take(): Ask? = asks.value.also { asks.value = null }

    const val MAX_TEXT = 2_000
}
