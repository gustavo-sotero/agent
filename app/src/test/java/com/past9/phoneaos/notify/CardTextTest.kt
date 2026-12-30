package com.past9.phoneaos.notify

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B3a/B-D4: three deterministic localized variants per type, rotation without immediate repeat, generic public copy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardTextTest {
    private lateinit var ctx: Context

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("notify_text_variants", Context.MODE_PRIVATE).edit().clear().commit()
        CardText.provider = null
    }

    @After fun tearDown() { CardText.provider = null }

    @Test fun variantsDifferAndCycleWithoutConsecutiveRepeat() {
        for (type in listOf("task", "routine", "guardian", "place", "person", "inbox", "notify", "wake",
            "watcher", "morning", "other", "habit_due", "habit_progress", "checkin")) {
            ctx.getSharedPreferences("notify_text_variants", Context.MODE_PRIVATE).edit().clear().commit()
            val out = (0..3).map {
                if (type == "habit_progress") CardText.template(ctx, type, "k", 1, 2, "cups", "Water")
                else CardText.template(ctx, type, "k", "Sam")
            }
            val expected = if (type == "habit_progress") "Water" else "Sam"
            assertTrue("$type: ${out[0]}", out[0].contains(expected))
            assertNotEquals("$type variant 1/2", out[0], out[1])
            assertNotEquals("$type variant 2/3", out[1], out[2])
            assertEquals("$type wraps after 3", out[0], out[3])
            assertTrue("$type has no emoji: ${out[0]}", out.all { s -> s.codePoints().noneMatch { Character.getType(it) == Character.OTHER_SYMBOL.toInt() } })
        }
    }

    @Test fun publicNotificationIsAlwaysGenericAndProviderSeamWins() {
        val pub = CardText.publicNotification(ctx, "messages")
        assertEquals(CardText.publicTitle(ctx), pub.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(CardText.publicText(ctx), pub.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertFalse(pub.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("secret"))
        CardText.provider = object : CardTextProvider {
            override fun render(context: Context, type: String, variant: Int, args: Array<out Any>): String? = "p-$type-$variant"
        }
        assertTrue(CardText.template(ctx, "notify", "k", "body").startsWith("p-notify-"))
    }
}
