package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.browser.BrowserEngine
import com.past9.phoneaos.browser.BrowserHandoffNav
import com.past9.phoneaos.browser.BrowserHandoffTarget
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A2.3 runtime gate: navigation and popups (new WebViews) consult the live handoff state before consent injection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserConsentRuntimeTest {
    private val target = BrowserHandoffTarget("main/Personal", "main", "Personal",
        "https://example.com/login", "example.com", "Sign in")

    @Test fun pendingHandoffDisablesConsentForNavigationAndNewPopups() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val engine = BrowserEngine(ctx, "Personal", "main")
        BrowserHandoffNav.shared.claim(target)
        try {
            assertTrue("the handoff target belongs to this engine", engine.isHandoffActiveForTest())
            assertFalse("navigation and popups must not inject the consent shim during handoff", engine.consentAllowedForTest())
        } finally {
            BrowserHandoffNav.shared.clear(target)
        }
        assertFalse(engine.isHandoffActiveForTest())
        assertTrue(engine.consentAllowedForTest())

        // An explicit runtime handoff marker (used while the user drives the tab) also disables it.
        engine.setHandoffTab(true)
        assertTrue(engine.isHandoffActiveForTest())
        assertFalse(engine.consentAllowedForTest())
        engine.setHandoffTab(false)
        assertFalse(engine.isHandoffActiveForTest())
        assertTrue(engine.consentAllowedForTest())
    }
}
