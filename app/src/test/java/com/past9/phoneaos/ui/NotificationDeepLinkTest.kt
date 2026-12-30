package com.past9.phoneaos.ui

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.MainActivity
import com.past9.phoneaos.notify.CardMeta
import com.past9.phoneaos.notify.CardSpec
import com.past9.phoneaos.notify.CardStore
import com.past9.phoneaos.ui.screens.ChatFocus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B3a/B-G10: card deep links accept both Long and legacy String extras and resolve to one focus id. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationDeepLinkTest {
    @Test fun chatItemFocusReadsLongAndStringAndIgnoresInvalid() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals(42L, MainActivity.chatItemFocus(Intent().putExtra("chat_item", 42L)))
        assertEquals(43L, MainActivity.chatItemFocus(Intent().putExtra("chat_item", "43")))
        assertNull(MainActivity.chatItemFocus(Intent()))
        assertNull(MainActivity.chatItemFocus(Intent().putExtra("chat_item", 0L)))
        assertNull(MainActivity.chatItemFocus(Intent().putExtra("chat_item", "nope")))
        ChatFocus.id.value = 42L
        assertEquals(42L, ChatFocus.id.value)
        ChatFocus.id.value = null
    }
}
