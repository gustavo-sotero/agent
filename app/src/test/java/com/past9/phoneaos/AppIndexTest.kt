package com.past9.phoneaos

import android.content.Context
import com.past9.phoneaos.system.AppIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The app-index cache: scanned once, shared by every caller, and dropped only by an explicit invalidate. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppIndexTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    @Before fun reset() { AppIndex.invalidate() }

    @Test fun oneScanPerProcess() = runBlocking {
        val first = AppIndex.launcherApps(ctx)
        val second = AppIndex.launcherApps(ctx)
        // Same instance: the second read came from the cache, not from a new PackageManager walk.
        assertSame(first, second)
    }

    @Test fun invalidateForcesAnotherScan() = runBlocking {
        val first = AppIndex.launcherApps(ctx)
        AppIndex.invalidate()
        val second = AppIndex.launcherApps(ctx)
        assertNotSame(first, second)
    }

    @Test fun concurrentCallersShareOneScan() = runBlocking {
        val results = coroutineScope {
            (1..8).map { async(Dispatchers.Default) { AppIndex.launcherApps(ctx) } }.awaitAll()
        }
        results.forEach { assertSame(results.first(), it) }
    }

    @Test fun appsEmitsLoadingThenTheListAndThenOnlyTheCache() = runBlocking {
        val cold = AppIndex.apps(ctx).toList()
        assertEquals(2, cold.size)
        val warm = AppIndex.apps(ctx).take(1).toList()
        assertEquals(1, warm.size)
        assertEquals(cold.last(), warm.single())
    }
}
