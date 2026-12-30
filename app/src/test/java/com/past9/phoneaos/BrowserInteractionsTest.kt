package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.browser.BrowserInteract
import com.past9.phoneaos.browser.BrowserPageBridge
import com.past9.phoneaos.tools.BrowserCheckTool
import com.past9.phoneaos.tools.BrowserDragTool
import com.past9.phoneaos.tools.BrowserFillTool
import com.past9.phoneaos.tools.BrowserHoverTool
import com.past9.phoneaos.tools.BrowserScriptTool
import com.past9.phoneaos.tools.BrowserSelectTool
import com.past9.phoneaos.tools.BrowserTool
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserInteractionsTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun targetsMustBeSupplied() {
        assertNotNull(BrowserInteract.targetError(null, null))
        assertNotNull(BrowserInteract.targetError("", "  "))
        assertNull(BrowserInteract.targetError("1", null))
        assertNull(BrowserInteract.targetError(null, "#q"))
        assertNotNull(BrowserInteract.selectError(null, null))
        assertNotNull(BrowserInteract.selectError("", ""))
        assertNull(BrowserInteract.selectError("za", null))
        assertNull(BrowserInteract.selectError(null, "South Africa"))
    }

    @Test fun dragNeedsBothEndpoints() {
        assertTrue(BrowserInteract.dragError("1", null, null, null)!!.startsWith("to:"))
        assertTrue(BrowserInteract.dragError(null, "2", null, null)!!.startsWith("from:"))
        assertNull(BrowserInteract.dragError("1", "2", null, null))
        assertNull(BrowserInteract.dragError(null, null, "#a", "#b"))
    }

    @Test fun toolsExposeTheFourPrimitives() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals("browser_select", BrowserSelectTool(ctx).spec.name)
        assertEquals("browser_check", BrowserCheckTool(ctx).spec.name)
        assertEquals("browser_hover", BrowserHoverTool(ctx).spec.name)
        assertEquals("browser_drag", BrowserDragTool(ctx).spec.name)
        assertTrue(BrowserSelectTool(ctx).spec.schema.getJSONObject("properties").has("label"))
        assertTrue(BrowserCheckTool(ctx).spec.schema.getJSONArray("required").toString().contains("checked"))
        assertTrue(BrowserDragTool(ctx).spec.schema.getJSONObject("properties").has("fromSelector"))
    }

    @Test fun injectedBridgeExecutesPrimitivesThroughTools() = runBlocking {
        val port = FakeBrowserDomPort()
        val refs = listOf(
            BrowserTestFixtures.Ref("1", "textbox", "Name", "input", "Name"),
            BrowserTestFixtures.Ref("2", "button", "Save", "button", "Save"),
        )
        port.handler = BrowserTestFixtures.handler(port, { refs })
        val bridge = BrowserPageBridge(port, tabKey = { "tab" }, sleep = {})
        bridge.snapshotResult("full")
        val toolCtx = TestToolContext()
        BrowserTool.useBridgeForTest(bridge)
        try {
            val fill = JSONObject(BrowserFillTool(ctx).run(JSONObject().put("fields", JSONArray().put(
                JSONObject().put("ref", "1").put("value", "Ada")
            )), toolCtx))
            assertEquals("1", fill.getJSONArray("filled").getString(0))
            assertTrue(fill.has("snapshot"))

            val select = JSONObject(BrowserSelectTool(ctx).run(JSONObject().put("selector", "#country").put("value", "za"), toolCtx))
            assertTrue(select.getBoolean("ok"))
            assertEquals("za", select.getJSONObject("selected").getString("value"))
            assertTrue(select.has("snapshot"))

            val check = JSONObject(BrowserCheckTool(ctx).run(JSONObject().put("selector", "#terms").put("checked", true), toolCtx))
            assertTrue(check.getBoolean("ok"))
            assertTrue(check.getBoolean("checked"))
            assertTrue(check.has("snapshot"))

            val hover = JSONObject(BrowserHoverTool(ctx).run(JSONObject().put("selector", "#menu"), toolCtx))
            assertTrue(hover.getBoolean("ok"))
            assertTrue(hover.has("snapshot"))

            val drag = JSONObject(BrowserDragTool(ctx).run(JSONObject().put("fromSelector", "#a").put("toSelector", "#b"), toolCtx))
            assertTrue(drag.getBoolean("ok"))
            assertTrue(drag.has("snapshot"))

            val script = JSONObject(BrowserScriptTool(ctx).run(JSONObject().put("steps", JSONArray()
                .put(JSONObject().put("op", "click").put("selector", "#save"))
                .put(JSONObject().put("op", "evaluate").put("expr", "document.title"))), toolCtx))
            assertTrue(script.getBoolean("ok"))
            assertEquals(2, script.getInt("completedSteps"))
            assertTrue(script.has("snapshot"))
            assertTrue(toolCtx.activityText.any { it.contains("2-step") })
            assertTrue("test bridge is active only through the explicit test seam", BrowserTool.bridgeOverride != null)
        } finally {
            BrowserTool.useBridgeForTest(null)
        }
        assertNull(BrowserTool.bridgeOverride)
    }

    @Test fun scriptToolReturnsStructuredValidationErrorWithoutRunning() = runBlocking {
        val toolCtx = TestToolContext()
        val out = JSONObject(BrowserScriptTool(ctx).run(JSONObject().put("steps", JSONArray().put(
            JSONObject().put("op", "type").put("selector", "#password").put("text", "hunter2")
        )), toolCtx))
        assertFalse(out.getBoolean("ok"))
        assertEquals("forbidden_field", out.getJSONObject("error").getString("code"))
    }
}
