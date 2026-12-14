package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The chat keys its first-open state on this counter. A cleared, started-over or restored conversation must move it;
 * nothing else may, or returning to a chat would re-land him on a marker he already passed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationEpochTest {
    private lateinit var db: AppDb
    private lateinit var runtime: AgentRuntime

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = AppDb.inMemory(app)
        runtime = AgentRuntime(app, db, SettingsStore(app), CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), { null })
    }

    @After fun tearDown() { db.close() }

    @Test fun startsAtZero() = runBlocking {
        assertEquals(0, runtime.conversationEpoch.value)
    }

    @Test fun aClearBumpsTheEpoch() = runBlocking {
        runtime.clearConversation()
        assertEquals(1, withTimeout(5_000) { runtime.conversationEpoch.first { it == 1 } })
    }

    @Test fun aNewConversationBumpsTheEpoch() = runBlocking {
        runtime.newConversation()
        assertEquals(1, runtime.conversationEpoch.value)
    }

    @Test fun aRestoreBumpsTheEpoch() = runBlocking {
        // A restore is fed a snapshot directly: whether this phone is linked must not decide if the test can run.
        runtime.restoreConversation(runtime.snapshotConversation())
        assertEquals(1, runtime.conversationEpoch.value)
    }
}
