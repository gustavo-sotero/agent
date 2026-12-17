package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.browser.BrowserInteract
import com.past9.phoneaos.tools.BrowserCheckTool
import com.past9.phoneaos.tools.BrowserDragTool
import com.past9.phoneaos.tools.BrowserHoverTool
import com.past9.phoneaos.tools.BrowserSelectTool
import org.junit.Assert.assertEquals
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
}
