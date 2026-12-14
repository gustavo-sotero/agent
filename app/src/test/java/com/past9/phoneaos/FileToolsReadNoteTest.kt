package com.past9.phoneaos

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.tools.FilesPickTool
import com.past9.phoneaos.tools.TEXT_MAX_BYTES
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A picked document bigger than the text cap is read up to the cap and says so, instead of failing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileToolsReadNoteTest {
    @Test
    fun aTextFileOverTheCapEndsWithTheTruncationNote() {
        val provider = Robolectric.buildContentProvider(BigTextFileProvider::class.java).create(AUTHORITY).get()
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val (text, images) = runBlocking { FilesPickTool(context).readDocument(Uri.parse("content://$AUTHORITY/big")) }

        assertTrue(images.isEmpty())
        assertTrue("the whole file was not read", text.length < FILE_BYTES)
        assertTrue(
            "the model must be told the rest was cut: ${text.takeLast(120)}",
            text.trimEnd().endsWith("(The file is larger than 64 KB; only the first part was read.)")
        )
    }

    private companion object {
        const val AUTHORITY = "com.past9.phoneaos.test.bigfiles"
        const val FILE_BYTES = TEXT_MAX_BYTES + 10
    }

    /** Answers like the system picker does: a display name, a size and a readable stream. */
    class BigTextFileProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            cursor.addRow(arrayOf<Any>("big.md", FILE_BYTES.toLong()))
            return cursor
        }

        override fun getType(uri: Uri): String = "text/markdown"

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val f = File(context!!.cacheDir, "big.md")
            f.writeBytes(ByteArray(FILE_BYTES) { 'a'.code.toByte() })
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
