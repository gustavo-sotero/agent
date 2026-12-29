package com.past9.phoneaos.ui

import androidx.compose.material3.DrawerValue

/**
 * The `open=` values an external entry point (a notification, a shortcut, another app, adb) may ask for. Anything else
 * is named in a notice instead of navigating: a deep link is input from outside the app and must say no when it makes
 * no sense (#68).
 */
val KnownOpenRoutes: Set<String> = setOf(
    "chat", "home", "tasks", "calendar", "lists", "habits", "memory", "routines", "activity", "settings", "approvals",
    "places", "people", "notifications", "connections", "miniapps", "inbox", "focus", "browser", "call", "meetings",
)

/**
 * `open=` values that only bring the app up and name no screen: the wake-word nudge, whose tap makes onStart start
 * the listener. They are accepted silently; any other value the app does not know gets the notice (#68).
 */
val BringUpOnlyOpenValues: Set<String> = setOf("wakeword")

/** The route named by an `open=` extra, or null when it is not one the app has. */
fun parseOpen(value: String?): String? = value?.trim()?.takeIf { it in KnownOpenRoutes }

/** The morning summary only takes over from a top-level screen the user is actually looking at (#54). */
fun shouldAutoOpenChat(route: String?, resumed: Boolean): Boolean = resumed && !isModalRoute(route)

/** Back must close the drawer while it is still animating open, not only once it is fully open (#70). */
fun drawerBackEnabled(current: DrawerValue, target: DrawerValue): Boolean =
    current != DrawerValue.Closed || target != DrawerValue.Closed
