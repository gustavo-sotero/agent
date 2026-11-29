package com.past9.phoneaos.machines

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Reads an OpenSSH private key the user picked with the system file picker (SAF) and validates it offline.
 *
 * The read is bounded (one byte over the cap is enough to refuse), the bytes never become a temporary file, and
 * nothing is saved here: a key only reaches encrypted storage after a successful machine test and commit.
 */
object MachineKeyImport {
    const val MAX_BYTES = 64 * 1024
    private const val BEGIN = "-----BEGIN OPENSSH PRIVATE KEY-----"
    private const val END = "-----END OPENSSH PRIVATE KEY-----"

    suspend fun read(context: Context, uri: Uri, passphrase: String?): KeyImportResult = withContext(Dispatchers.IO) {
        readStream({ context.contentResolver.openInputStream(uri) }, passphrase)
    }

    /** The bounded read itself, testable without a ContentResolver. Every stream is closed after at most one byte over. */
    suspend fun readStream(open: () -> java.io.InputStream?, passphrase: String?): KeyImportResult = withContext(Dispatchers.IO) {
        val stream = try {
            open()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext KeyImportResult.Invalid(KeyImportError.READ_FAILED)
        } ?: return@withContext KeyImportResult.Invalid(KeyImportError.READ_FAILED)
        val out = ByteArrayOutputStream()
        try {
            stream.use { input ->
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    // One byte over the cap is enough: the bytes are dropped, never buffered further.
                    if (total > MAX_BYTES) return@withContext KeyImportResult.Invalid(KeyImportError.TOO_LARGE)
                    out.write(buffer, 0, n)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext KeyImportResult.Invalid(KeyImportError.READ_FAILED)
        }
        validate(out.toByteArray().toString(Charsets.UTF_8), passphrase)
    }

    /** Shape first (bounded, no NUL, exact OpenSSH envelope), then sshj's own parser. */
    fun validate(text: String, passphrase: String?): KeyImportResult {
        val key = text.trim()
        if (key.isEmpty()) return KeyImportResult.Invalid(KeyImportError.EMPTY)
        if (key.any { it == '\u0000' }) return KeyImportResult.Invalid(KeyImportError.NUL)
        if (key.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return KeyImportResult.Invalid(KeyImportError.TOO_LARGE)
        if (!key.startsWith(BEGIN) || !key.endsWith(END)) return KeyImportResult.Invalid(KeyImportError.UNSUPPORTED_ENVELOPE)
        return when (val v = Ssh.validatePrivateKey(key, passphrase)) {
            PrivateKeyValidation.Valid -> KeyImportResult.Validated(key, passphrase?.takeIf { it.isNotEmpty() })
            is PrivateKeyValidation.Invalid -> KeyImportResult.Invalid(v.reason)
        }
    }
}
