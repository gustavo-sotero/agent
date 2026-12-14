package com.past9.phoneaos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.ui.ComposerActions
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.SubScreen
import com.past9.phoneaos.ui.screens.BrowserActions
import com.past9.phoneaos.ui.screens.BrowserScreen
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.screens.HomeActions
import com.past9.phoneaos.ui.screens.HomeScreen
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.screens.MessageComposer
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.compose.ui.test.onNodeWithTag

/**
 * The header rule and the message box, 25 Nov 2026: the chat is the only screen that opens the drawer, every other one
 * leads back; the model moved out of the chat's bar into the box, where it shows while the box is in use; the camera
 * moved into the attach sheet, and Send lives inside the box. PNGs land in app/build/audit/chat/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatHeaderAndComposerTest {
    @get:Rule val rule = createComposeRule()

    private fun start(content: @Composable () -> Unit) {
        rule.setContent { AppTheme(dark = false) { content() } }
        rule.waitForIdle()
    }

    @Test fun aMissingSetupStaysReachableFromTheChat() {
        var opened = 0
        start { ChatScreen(emptyList(), AgentStatus(), "Nova", "Sam", false, "", {}, ChatActions(), setupReady = false, onFinishSetup = { opened++ }) }
        rule.onNodeWithTag("main-finish-setup").assertExists()
        rule.onNodeWithTag("main-finish-setup-action").performClick()
        assertEquals(1, opened)
    }

    @Test fun theChatHeaderDoesNotCarryTheModel() {
        val model = "claude-opus-5-5-20260801-thinking-extended-1m"
        start { ChatScreen(emptyList(), AgentStatus(), "Hina the Extraordinarily Long Named Agent", "Ayanda", true, "", {}, ChatActions(), modelLabel = model) }
        rule.onNodeWithText("Hina the Extraordinarily Long Named Agent").assertExists()
        rule.onNodeWithText(model).assertDoesNotExist()
    }

    @Test fun theModelChipAppearsWhileTheBoxIsInUseAndOpensTheSheet() {
        var opened = 0
        start { MessageComposer("", {}, false, ComposerActions(onSend = {}), emptyList(), modelLabel = "claude-opus-5", onModel = { opened++ }) }
        // An idle, empty box is just the box: no model line.
        rule.onNodeWithText("claude-opus-5").assertDoesNotExist()
        rule.onNode(hasSetTextAction()).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("claude-opus-5").assertExists()
        File("build/audit/chat").mkdirs()
        rule.onRoot().captureRoboImage("build/audit/chat/composer-model-chip.png")
        rule.onNodeWithText("claude-opus-5").performClick()
        assertEquals("the chip opens the model sheet", 1, opened)
    }

    @Test fun noModelChipWithoutAModel() {
        start { MessageComposer("", {}, false, ComposerActions(onSend = {}), emptyList()) }
        rule.onNode(hasSetTextAction()).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Switch model").assertDoesNotExist()
    }

    @Test fun theCameraLivesInTheAttachSheet() {
        var at: Rect? = null
        start { CompositionLocalProvider(LocalSheetPreview provides true) {
            Surface(Modifier.fillMaxSize()) { MessageComposer("", {}, false, ComposerActions(onSend = {}, onCamera = { at = it }), emptyList()) }
        } }
        // Not an icon in the row any more.
        rule.onNodeWithContentDescription("Take a photo").assertDoesNotExist()
        rule.onNodeWithContentDescription("Attach a photo or document").performClick()
        rule.waitForIdle()
        // Step 32: the likely choice leads. Photo, camera, document, recordings, and the conditional paste last.
        fun top(t: String) = rule.onNodeWithText(t).fetchSemanticsNode().boundsInRoot.top
        assertTrue("photo does not lead the sheet", top("Photo") < top("Take a photo"))
        assertTrue("the camera is not second", top("Take a photo") < top("Document"))
        rule.onNodeWithText("Take a photo").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        rule.waitForIdle()
        val r = at
        assertNotNull("the camera was asked for", r)
        assertTrue("from the attach button's own place on screen, not the top left corner", r!!.width > 0f && r.height > 0f)
    }

    /**
     * The camera lost its button when the composer was cleaned up (audit D.0.1); it comes back as a gesture on the
     * clip, not as a pixel in the row (plan step 32, decision 13).
     */
    @Test fun aLongPressOnTheClipOpensTheCamera() {
        var at: Rect? = null
        start { CompositionLocalProvider(LocalSheetPreview provides true) {
            Surface(Modifier.fillMaxSize()) { MessageComposer("", {}, false, ComposerActions(onSend = {}, onCamera = { at = it }), emptyList()) }
        } }
        rule.onNodeWithContentDescription("Attach a photo or document")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        rule.waitForIdle()
        val r = at
        assertNotNull("a long press on the clip asked for the camera", r)
        assertTrue("from the clip's own place on screen", r!!.width > 0f)
        // The camera is the gesture; the sheet is not opened behind it.
        rule.onNodeWithText("Photo").assertDoesNotExist()
    }

    /** Step 32: recordings follows the document, and paste is the conditional last row — no picture, no row. */
    @Test fun theAttachSheetEndsWithRecordingsAndPasteOnlyWhenAPictureIsThere() {
        start { CompositionLocalProvider(LocalSheetPreview provides true) {
            Surface(Modifier.fillMaxSize()) { MessageComposer("", {}, false, ComposerActions(onSend = {}, onRecordings = {}, onPasteImage = {}), emptyList()) }
        } }
        rule.onNodeWithContentDescription("Attach a photo or document").performClick()
        rule.waitForIdle()
        fun top(t: String) = rule.onNodeWithText(t).fetchSemanticsNode().boundsInRoot.top
        assertTrue("recordings does not follow the document", top("Document") < top("Recordings"))
        rule.onNodeWithText("Paste image").assertDoesNotExist()
    }

    /** Step 32: with a picture on the clipboard, Paste is the last row of the sheet — after recordings. */
    @Test fun thePasteRowIsLastWhenTheClipboardHoldsAPicture() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val clip = ctx.getSystemService(android.content.ClipboardManager::class.java)
        val picture = android.net.Uri.parse("content://media/external/images/media/9")
        clip.setPrimaryClip(android.content.ClipData(android.content.ClipDescription("image", arrayOf("image/png")), android.content.ClipData.Item(picture)))
        start { CompositionLocalProvider(LocalSheetPreview provides true) {
            Surface(Modifier.fillMaxSize()) { MessageComposer("", {}, false, ComposerActions(onSend = {}, onRecordings = {}, onPasteImage = {}), emptyList()) }
        } }
        rule.onNodeWithContentDescription("Attach a photo or document").performClick()
        rule.waitForIdle()
        fun top(t: String) = rule.onNodeWithText(t).fetchSemanticsNode().boundsInRoot.top
        assertTrue("paste is not the last row: ${top("Recordings")} < ${top("Paste image")}", top("Recordings") < top("Paste image"))
    }

    @Test fun everyScreenButTheChatLeadsBack() {
        start {
            Box(Modifier.fillMaxSize()) {
                SubScreen("Settings", null, {}) { }
            }
        }
        rule.onNodeWithContentDescription("Back").assertExists()
        rule.onAllNodesWithContentDescription("Open menu").assertCountEquals(0)
        rule.waitForIdle()
    }

    @Test fun aTopLevelScreenOpensTheDrawer() {
        start {
            CompositionLocalProvider(
                com.past9.phoneaos.ui.LocalDrawer provides rememberDrawerState(DrawerValue.Closed),
            ) {
                Box(Modifier.fillMaxSize()) { SubScreen("Tasks", null, {}, topLevel = true) { } }
            }
        }
        // A row of the sidebar opens the sidebar; it has no page of its own to go back to.
        rule.onNodeWithContentDescription("Open menu").assertExists()
        rule.onAllNodesWithContentDescription("Back").assertCountEquals(0)
    }

    @Test fun homeNeedsNoArrowOfItsOwn() {
        start { Box(Modifier.fillMaxSize()) { HomeScreen(HomeState(), HomeActions()) } }
        // Home is the drawer's root now: the way out is the drawer, not an arrow.
        rule.onAllNodesWithContentDescription("Back").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Open menu").assertCountEquals(0)
    }

    @Test fun theBrowserHasOneWayOut() {
        start { Box(Modifier.fillMaxSize()) { BrowserScreen(emptyMap(), listOf("Personal"), BrowserActions()) } }
        rule.onAllNodesWithContentDescription("Back").assertCountEquals(1)
        rule.onAllNodesWithContentDescription("Close").assertCountEquals(0)
    }
}
