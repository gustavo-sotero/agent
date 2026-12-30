package com.past9.phoneaos.notify

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.system.Channels
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** B7/B-G8: every card is lock-screen private with only static generic public copy; catalog channels are private. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardPrivacyTest {
    private lateinit var ctx: Context
    private val nm get() = ctx.getSystemService(NotificationManager::class.java)

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        runBlocking { App.graph(ctx).db.chat().clear() }
    }

    @Test fun cardSpecHasNoPerCardPublicOverride() {
        val fields = CardSpec::class.java.declaredFields.map { it.name.lowercase() }
        assertFalse(fields.any { it.contains("publictitle") || it.contains("publictext") })
    }

    @Test fun publishedCardsArePrivateAndPublicVersionNeverLeaksBody() = runBlocking {
        for ((i, category) in CardCategory.entries.withIndex()) {
            val secret = "private-body-$i-${category.name}"
            val result = NotificationGate.publish(ctx, CardSpec(
                key = "privacy:$i", type = "notify", title = "Title $i", text = secret,
                category = category, channelId = "messages",
            ))!!
            assertTrue(result.pushed)
            val posted = shadowOf(nm).allNotifications.single { it.extras.getLong(NotificationGate.EXTRA_CARD_ID) == result.card.id }
            assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
            val pub = posted.publicVersion
            assertNotNull(pub)
            assertEquals(CardText.publicTitle(ctx), pub.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals(CardText.publicText(ctx), pub.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertFalse(pub.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains(secret))
            assertFalse(pub.toString().contains(secret))
        }
    }

    @Test fun catalogChannelsArePrivateAndWorkAndGroupsAreMin() {
        Channels.ensureAll(ctx)
        listOf("messages", "focus", "inbox", "places", "morning", "people").forEach {
            val ch = nm.getNotificationChannel(it)
            assertNotNull(it, ch)
            assertEquals(it, Notification.VISIBILITY_PRIVATE, ch!!.lockscreenVisibility)
        }
        assertEquals(NotificationManager.IMPORTANCE_MIN, nm.getNotificationChannel("work").importance)
        assertEquals(NotificationManager.IMPORTANCE_MIN, nm.getNotificationChannel("phoneaos_groups").importance)
        assertEquals(Notification.VISIBILITY_PRIVATE, nm.getNotificationChannel("phoneaos_groups").lockscreenVisibility)
    }
}
