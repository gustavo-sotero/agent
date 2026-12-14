package com.past9.phoneaos.ui

import android.content.Context
import android.view.MotionEvent
import android.webkit.WebView

/**
 * A WebView that keeps its own horizontal drags: on ACTION_DOWN it asks the scroll parents not to intercept, so a pan,
 * a carousel or a map inside the page never turns into the drawer sliding open (TODO #52). Only the touch hand-off
 * changes; no JS bridge and no WebView setting is touched.
 */
class DrawerSafeWebView(context: Context) : WebView(context) {
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        return super.onTouchEvent(event)
    }
}
