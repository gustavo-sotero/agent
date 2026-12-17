package com.past9.phoneaos.browser

/** Pure validation shared by the browser_select / browser_check / browser_hover / browser_drag tools. */
object BrowserInteract {
    fun targetError(ref: String?, selector: String?): String? =
        if (ref.isNullOrBlank() && selector.isNullOrBlank()) "invalid_input: give a ref from the outline or a CSS selector" else null

    fun dragError(fromRef: String?, toRef: String?, fromSelector: String?, toSelector: String?): String? {
        targetError(fromRef, fromSelector)?.let { return "from: $it" }
        targetError(toRef, toSelector)?.let { return "to: $it" }
        return null
    }

    fun selectError(value: String?, label: String?): String? =
        if (value.isNullOrBlank() && label.isNullOrBlank()) "invalid_input: give value or label of the option to select" else null
}
