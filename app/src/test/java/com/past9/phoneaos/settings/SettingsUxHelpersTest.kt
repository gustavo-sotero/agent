package com.past9.phoneaos.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.tools.SettingsStatusTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsUxHelpersTest {
    private lateinit var ctx: Context
    private lateinit var store: SettingsStore
    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 0L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        store = App.graph(ctx).settings
        store.resetAll()
    }

    @Test fun uxHelpersDefaultsOnTogglesAndIsReadOnlyInSettingsStatus() {
        assertTrue(store.uxHelpers())
        store.setUxHelpers(false)
        assertFalse(store.uxHelpers())
        store.setUxHelpers(true)
        assertTrue(store.uxHelpers())
        store.setResumeSeenUserId(7L)
        assertEquals(7L, store.resumeSeenUserId())
        store.setCleanupLastDate("2026-12-30")
        assertEquals("2026-12-30", store.cleanupLastDate())
        val status = runBlocking { JSONObject(SettingsStatusTool(ctx).run(JSONObject(), toolCtx)) }
        assertEquals(true, status.getBoolean("ux_helpers"))
        assertFalse(status.has("set_ux_helpers"))
    }
}
