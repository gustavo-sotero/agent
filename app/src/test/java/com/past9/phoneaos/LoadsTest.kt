package com.past9.phoneaos

import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.rememberLoaded
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The one loading primitive: one load per key set, off the main thread, and a dispatcher seam that tests can reset. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class LoadsTest {
    @get:Rule val rule = createComposeRule()

    @After fun resetIo() {
        Loads.io = Dispatchers.IO
    }

    @Test fun defaultDispatcherIsIo() {
        assertSame(Dispatchers.IO, Loads.io)
    }

    @Test fun loadRunsOncePerKeySet() {
        Loads.io = Dispatchers.Unconfined
        var loads = 0
        var atComposition = -1
        rule.setContent {
            val v = rememberLoaded("stable") { loads++; "loaded" }
            if (atComposition < 0) atComposition = loads
            Text(v ?: "loading")
        }
        // The composition body saw null work done: the load had not run while composing.
        assertEquals(0, atComposition)
        rule.waitForIdle()
        assertEquals(1, loads)
    }

    @Test fun unstableRecompositionDoesNotRetrigger() {
        Loads.io = Dispatchers.Unconfined
        var loads = 0
        var unrelated by mutableIntStateOf(0)
        rule.setContent {
            rememberLoaded("stable") { loads++; "loaded" }
            Text("$unrelated")
        }
        rule.waitForIdle()
        assertEquals(1, loads)
        unrelated++
        rule.waitForIdle()
        unrelated++
        rule.waitForIdle()
        assertEquals(1, loads)
    }

    @Test fun keyChangeRunsLoadAgain() {
        Loads.io = Dispatchers.Unconfined
        var loads = 0
        var key by mutableIntStateOf(1)
        rule.setContent {
            rememberLoaded(key) { loads++; "loaded" }
            Text("$key")
        }
        rule.waitForIdle()
        assertEquals(1, loads)
        key = 2
        rule.waitForIdle()
        assertEquals(2, loads)
    }

    @Test fun loadDoesNotObserveTheMainLooper() {
        Loads.io = Dispatchers.IO
        var loads = 0
        var looper: Looper? = Looper.getMainLooper()
        rule.setContent {
            rememberLoaded("io") { looper = Looper.myLooper(); loads++; "loaded" }
            Text("body")
        }
        rule.waitUntil(timeoutMillis = 5_000) { loads == 1 }
        assertNull(looper)
    }
}
