package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.wakeup.WakePermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Permission help is user copy: it comes from resources and tells the truth about Total silence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WakePermissionsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun everyCheckKeepsItsKeyAndUsesLocalizedCopy() {
        val checks = WakePermissions.checks(ctx)
        assertEquals(
            listOf("notifications", "channel", "fullscreen", "overlay", "dnd", "battery", "exact"),
            checks.map { it.key },
        )
        assertTrue(checks.all { it.label.isNotBlank() && it.help.isNotBlank() })
        val dnd = checks.single { it.key == "dnd" }
        assertEquals(ctx.getString(R.string.wake_perm_dnd_label), dnd.label)
        assertEquals(ctx.getString(R.string.wake_perm_dnd_help), dnd.help)
        assertTrue("the DND help names the notification bypass", dnd.help.contains("bypass", ignoreCase = true))
        assertTrue("the DND help does not promise sound in Total silence", dnd.help.contains("Total silence", ignoreCase = true))
    }

    @Test @Config(sdk = [34], qualifiers = "pt-rBR")
    fun thePortugueseHelpIsNotTheEnglishDefault() {
        val dnd = WakePermissions.checks(ctx).single { it.key == "dnd" }
        assertTrue("pt-BR must translate the DND help", dnd.help != "Tap and allow Agent, so wake-up notifications bypass Do Not Disturb. Total silence can still mute alarm sound.")
    }
}
