package com.past9.phoneaos

import com.past9.phoneaos.ui.ChatRoute
import com.past9.phoneaos.ui.TopLevelRoutes
import com.past9.phoneaos.ui.topLevelOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The drawer contract: the activity feed is a first-class row, and every row highlights itself. */
class AppRoutesTest {
    @Test
    fun theActivityFeedHasItsOwnDrawerRow() {
        assertTrue("activity" in TopLevelRoutes)
        assertEquals("activity", topLevelOf("activity"))
    }

    @Test
    fun everyDrawerRowHighlightsItself() {
        // The number is part of the contract: a row that disappears from the drawer also stops being reachable.
        assertEquals(19, TopLevelRoutes.size)
        TopLevelRoutes.forEach { route -> assertEquals(route, topLevelOf(route)) }
    }

    @Test
    fun aNestedPageCollapsesToItsOwningRow() {
        assertEquals(ChatRoute, topLevelOf(ChatRoute))
        assertEquals(ChatRoute, topLevelOf("pchat/12/settings"))
        assertEquals("settings", topLevelOf("key"))
        listOf("server", "autonomy", "mail", "library", "sentinels", "guardian", "server-connections", "vault").forEach {
            assertEquals("the $it screen belongs to Settings", "settings", topLevelOf(it))
        }
        assertEquals("habits", topLevelOf(com.past9.phoneaos.ui.Routes.HabitsPattern))
        assertEquals("habits", topLevelOf("habits?habitId=4"))
    }

    /** Step 22: a person's page and notifications keep their own row's highlight, not the chat's. */
    @Test
    fun aPersonAndNotificationsHighlightTheirOwnRows() {
        assertEquals("people", topLevelOf("person/3"))
        assertEquals("notifications", topLevelOf("notifications"))
    }

    /**
     * Plan step 22: "no route falls through to a row that does not exist". A mapping to a string that is not drawn is
     * worse than no mapping, because the drawer then shows nothing selected at all.
     */
    @Test
    fun everyMappingLandsOnADrawnRow() {
        listOf("pchat/12", "page/9", "person/3", "miniapp/todo", "miniapps", "list/4", "profile", "key", "sub",
            "style", "linked", "finish-setup", "call", "report?path=/tmp/a", "recordings", "approvals/7", "unknown/page")
            .forEach { route ->
                val row = topLevelOf(route)
                assertTrue("$route maps to $row, which no row draws", row in TopLevelRoutes)
            }
    }
}
