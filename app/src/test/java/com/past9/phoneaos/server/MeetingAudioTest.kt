package com.past9.phoneaos.server

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.meetings.MeetingNotesUpload
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class MeetingAudioTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun uploadRejectsMissingConsentWithoutNetwork() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val file = File.createTempFile("meeting-audio", ".m4a")
            file.writeBytes(byteArrayOf(1, 2, 3))
            val error = assertThrows(ServerException::class.java) {
                runBlocking {
                    MeetingNotesUpload.upload(
                        ServerClient(), server.url("/").toString(), "tok", "mt1", file,
                        name = "audio.m4a", mime = "audio/mp4", consent = false, temporary = false
                    )
                }
            }
            assertEquals("consent_required", error.code)
            assertEquals(0, server.requestCount)
            assertTrue(file.exists())
            file.delete()
            Unit
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun uploadStreamsMultipartWithConsentAndDeletesTemporaryFile() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"meeting":{"id":"mt1"},"media":{"id":"md1"}}"""))
        server.start()
        try {
            val file = File.createTempFile("meeting-audio", ".m4a")
            file.writeBytes(ByteArray(1024) { it.toByte() })
            val response = MeetingNotesUpload.upload(
                ServerClient(), server.url("/").toString(), "tok", "mt1", file,
                name = "voice.m4a", mime = "audio/mp4", consent = true,
                consentAtMs = 1_700_000_000_000L, idempotencyKey = "idem-1", temporary = true
            )
            assertEquals("mt1", response.getJSONObject("meeting").getString("id"))
            val request = server.takeRequest()
            assertEquals("/v1/meetings/mt1/notes", request.path)
            assertEquals("Bearer tok", request.getHeader("Authorization"))
            assertTrue(request.getHeader("Idempotency-Key")?.isNotBlank() == true)
            val body = request.body.readUtf8()
            assertTrue(body.contains("name=\"consent\""))
            assertTrue(body.contains("true"))
            assertTrue(body.contains("consent_at"))
            assertTrue(body.contains("voice.m4a"))
            assertFalse(file.exists())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun uploadDeletesTemporaryFileOnFailureAndMapsAuth() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":"unauthorized","message":"no"}}"""))
        server.start()
        try {
            val file = File.createTempFile("meeting-audio", ".m4a")
            file.writeBytes(byteArrayOf(9, 8, 7))
            val error = assertThrows(ServerException::class.java) {
                runBlocking {
                    MeetingNotesUpload.upload(
                        ServerClient(), server.url("/").toString(), "tok", "mt1", file,
                        name = "fail.m4a", mime = "audio/mp4", consent = true, temporary = true
                    )
                }
            }
            assertEquals("unauthorized", error.code)
            assertFalse(file.exists())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun pickerIntentAndRecordingPathStayInCache() {
        val intent = MeetingNotesUpload.pickAudioIntent()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertEquals("audio/*", intent.type)
        val target = MeetingNotesUpload.recordingFile(ctx, "../mt 1")
        assertTrue(target.absolutePath.startsWith(ctx.cacheDir.absolutePath))
        assertTrue(target.name.endsWith(".m4a"))
        assertFalse(target.name.contains(".."))
        assertTrue(target.parentFile?.exists() == true)
        MeetingNotesUpload.deleteQuietly(target)
    }
}
