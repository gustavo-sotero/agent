package com.past9.phoneaos.ui

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.notify.CardAction
import com.past9.phoneaos.notify.CardMeta
import com.past9.phoneaos.ui.screens.NotificationCardView
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationCardViewTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun rendersAgentAvatarNameBodyUndoAndLocalizedRouteLabel() {
        val clicked = mutableListOf<String>()
        val route = mutableListOf<String>()
        val meta = JSONObject()
            .put("v", 1).put("key", "ui:1").put("type", "habit").put("state", "open")
            .put("title", "Internal title").put("text", "Time for Water.")
            .put("category", "habits").put("channel", "messages").put("urgency", "NORMAL")
            .put("actions", JSONArray().put(CardAction("done", "Done", "done", primary = true).toJson()))
            .put("ideas", JSONArray())
            .put("ref", JSONObject())
            .put("route", "habits?habitId=12")
            .put("undo", JSONObject().put("kind", "habit").put("snapshot", JSONObject()))
            .put("events", JSONArray())
        val item = ChatItem(id = 5, kind = CardMeta.KIND, text = "Time for Water.", meta = meta.toString())
        rule.setContent {
            AppTheme(dark = false) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                NotificationCardView(item, meta, agentName = "Agent", onOpenRoute = { route += it }, onAction = { clicked += it })
            } }
        }
        rule.onNodeWithTag("notification-card-5").assertIsDisplayed()
        rule.onNodeWithText("Time for Water.").assertIsDisplayed()
        rule.onNodeWithText("Done").performClick()
        rule.onNodeWithText(ctx.getString(com.past9.phoneaos.R.string.notification_undo)).performClick()
        rule.onNodeWithText(ctx.getString(com.past9.phoneaos.R.string.habits_title)).performClick()
        assertEquals(listOf("done", "undo"), clicked)
        assertEquals(listOf("habits?habitId=12"), route)
        // The internal title is never used as a state label for an open card.
        assertTrue(runCatching { rule.onNodeWithText("Internal title").assertIsDisplayed() }.isFailure)
    }
}
