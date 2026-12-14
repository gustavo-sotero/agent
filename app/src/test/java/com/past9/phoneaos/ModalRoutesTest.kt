package com.past9.phoneaos

import com.past9.phoneaos.ui.endsCallOnLeave
import com.past9.phoneaos.ui.isModalRoute
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which routes own their drags, and when a call stops: both are pure predicates the shell drives. */
class ModalRoutesTest {
    @Test
    fun modalRoutesKeepTheirGestures() {
        assertTrue(isModalRoute("call"))
        assertTrue(isModalRoute("miniapps"))
        assertTrue(isModalRoute("miniapp/3"))
        assertTrue(isModalRoute("report?path=/x"))
        assertTrue(isModalRoute("recordings?box=main"))
    }

    @Test
    fun normalRoutesKeepTheDrawerGesture() {
        assertFalse(isModalRoute("browser"))
        assertFalse(isModalRoute("pchat/1"))
        assertFalse(isModalRoute("chat"))
        assertFalse(isModalRoute("home"))
        assertFalse(isModalRoute(null))
    }

    @Test
    fun aCallEndsWhenItsScreenIsLeftExceptForTheBrowser() {
        assertTrue(endsCallOnLeave("call", "home"))
        assertTrue(endsCallOnLeave("call", "chat"))
        assertFalse(endsCallOnLeave("call", "browser"))
        assertFalse(endsCallOnLeave("call", "call"))
        assertFalse(endsCallOnLeave("home", "call"))
        assertFalse(endsCallOnLeave(null, "call"))
    }
}
