package com.past9.phoneaos

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Attach sheet offers a picture from the clipboard, and only when the clipboard holds one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposerPasteTest {
    @get:Rule val compose = createComposeRule()
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int): String = ctx.getString(id)
    private val plan: Uri = Uri.parse("content://media/external/images/media/9")

    private fun clipboard(): ClipboardManager = ctx.getSystemService(ClipboardManager::class.java)

    private fun start(actions: ChatActions) {
        val draft = mutableStateOf("")
        compose.setContent {
            val text = draft.value
            AppTheme(dark = false) {
                ChatScreen(listOf(com.past9.phoneaos.data.ChatItem(id = 1, kind = "agent", text = "Ready.", meta = "{}")), AgentStatus(), "Hina", "Ayanda", false, text, { draft.value = it }, actions)
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun aPictureOnTheClipboardCanBePasted() {
        clipboard().setPrimaryClip(ClipData(ClipDescription("image", arrayOf("image/png")), ClipData.Item(plan)))
        var pasted: Uri? = null
        start(ChatActions(onPasteImage = { pasted = it }))

        compose.onNodeWithContentDescription(s(R.string.chat_attach)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.composer_paste_image)).performClick()
        compose.waitForIdle()

        assertEquals(plan, pasted)
    }

    @Test
    fun textOnTheClipboardOffersNoPasteRow() {
        clipboard().setPrimaryClip(ClipData.newPlainText("note", "buy stamps"))
        start(ChatActions(onPasteImage = { }))

        compose.onNodeWithContentDescription(s(R.string.chat_attach)).performClick()
        compose.waitForIdle()

        compose.onAllNodesWithText(s(R.string.composer_paste_image)).assertCountEquals(0)
    }

    /** Review Focus 5: the same picture through two paths (picked, then pasted) is one attachment, not two. */
    @Test
    fun theSamePictureLandsOnce() {
        val box = com.past9.phoneaos.ui.ComposerBox(androidx.compose.runtime.mutableStateOf(""))
        box.addPhoto("/uploads/sha1-of-the-bytes.jpg")
        box.addPhoto("/uploads/sha1-of-the-bytes.jpg")
        assertEquals(1, box.attachments.size)
    }

    /**
     * ...and the two paths really do meet: both copy the bytes to a file of ours first and both hand the resulting
     * path to `addPhoto`. `importImage` names the file by its content, so the pick and the paste of one picture
     * resolve to the same path — the dedupe above is what then keeps a single chip.
     */
    @Test
    fun thePickerAndThePasteBothGoThroughTheSameCopyAndAdd() {
        val main = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java"))
            .first { it.isDirectory }
            .resolve("com/past9/phoneaos/MainActivity.kt")
            .readText()
        val picker = main.substringAfter("PickMultipleVisualMedia(4))")
            .substringBefore("var conn by")
        assertTrue("the picker must import each picture before adding it", picker.contains("importImage(u)?.let { box.addPhoto(it) }"))
        val paste = main.substringAfter("override fun pasteImage")
            .substringBefore("override fun instantTake")
        assertTrue("the paste must import the clipboard's bytes", paste.contains("importImage(uri)"))
        assertTrue("the paste must add the copied path", paste.contains("box.addPhoto(path)"))
    }
}
