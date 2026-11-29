package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.machines.Crypto
import com.past9.phoneaos.machines.KeyImportError
import com.past9.phoneaos.machines.KeyImportResult
import com.past9.phoneaos.machines.MachineKeyImport
import com.past9.phoneaos.machines.PrivateKeyValidation
import com.past9.phoneaos.machines.Ssh
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

/** SAF/pasted OpenSSH keys: bounded, shape-checked, validated offline with sshj, and never logged. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MachineKeyImportTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val passphrase = "test-passphrase"

    private fun fixture(): String =
        javaClass.classLoader!!.getResourceAsStream("fixtures/ssh/encrypted_ed25519")!!.bufferedReader().readText()

    @Before fun logs() { ShadowLog.clear(); Crypto.install() }

    @Test fun validOpenSshKeyLoadsWithPassphrase() {
        assertEquals(PrivateKeyValidation.Valid, Ssh.validatePrivateKey(fixture(), passphrase))
        assertTrue(MachineKeyImport.validate(fixture(), passphrase) is KeyImportResult.Validated)
    }

    @Test fun unencryptedGeneratedKeyLoadsWithNullPassphrase() {
        val (privateKey, _) = Crypto.newKey()
        assertEquals(PrivateKeyValidation.Valid, Ssh.validatePrivateKey(privateKey, null))
        assertTrue(MachineKeyImport.validate(privateKey, null) is KeyImportResult.Validated)
    }

    @Test fun wrongPassphraseRejected() {
        assertTrue(MachineKeyImport.validate(fixture(), "not-the-passphrase") is KeyImportResult.Invalid)
        assertEquals(KeyImportError.PASSPHRASE, (MachineKeyImport.validate(fixture(), "not-the-passphrase") as KeyImportResult.Invalid).reason)
    }

    @Test fun malformedKeyRejectedBeforeEncryptedSave() {
        assertEquals(KeyImportError.MALFORMED, (MachineKeyImport.validate("-----BEGIN OPENSSH PRIVATE KEY-----\nnot-a-key\n-----END OPENSSH PRIVATE KEY-----", null) as KeyImportResult.Invalid).reason)
        assertEquals(KeyImportError.UNSUPPORTED_ENVELOPE, (MachineKeyImport.validate("-----BEGIN RSA PRIVATE KEY-----\nAAAA\n-----END RSA PRIVATE KEY-----", null) as KeyImportResult.Invalid).reason)
        assertEquals(KeyImportError.EMPTY, (MachineKeyImport.validate("   ", null) as KeyImportResult.Invalid).reason)
    }

    @Test fun oversizedKeyRejectedBeforeEncryptedSave() {
        val huge = "-----BEGIN OPENSSH PRIVATE KEY-----\n" + "A".repeat(MachineKeyImport.MAX_BYTES) + "\n-----END OPENSSH PRIVATE KEY-----"
        assertEquals(KeyImportError.TOO_LARGE, (MachineKeyImport.validate(huge, null) as KeyImportResult.Invalid).reason)
        // The 65,536-byte boundary itself is shape-checked, not refused for size.
        val head = "-----BEGIN OPENSSH PRIVATE KEY-----\n"
        val tail = "\n-----END OPENSSH PRIVATE KEY-----"
        val atCap = head + "A".repeat(MachineKeyImport.MAX_BYTES - head.length - tail.length) + tail
        assertEquals(MachineKeyImport.MAX_BYTES, atCap.toByteArray().size)
        val atCapResult = MachineKeyImport.validate(atCap, null)
        assertFalse(atCapResult is KeyImportResult.Invalid && (atCapResult as KeyImportResult.Invalid).reason == KeyImportError.TOO_LARGE)
    }

    @Test fun importReadIsBoundedAndOffMain() = runTest {
        val big = MachineKeyImport.readStream({ java.io.ByteArrayInputStream(ByteArray(MachineKeyImport.MAX_BYTES + 1) { 'A'.code.toByte() }) }, null)
        assertEquals(KeyImportError.TOO_LARGE, (big as KeyImportResult.Invalid).reason)

        val good = MachineKeyImport.readStream({ java.io.ByteArrayInputStream(Crypto.newKey().first.toByteArray()) }, null)
        assertTrue(good is KeyImportResult.Validated)
    }

    @Test fun privateKeyNeverLogged() {
        MachineKeyImport.validate(fixture(), passphrase)
        val logged = ShadowLog.getLogs().joinToString("\n") { it.msg ?: "" }
        assertFalse(logged.contains("BEGIN OPENSSH PRIVATE KEY"))
        assertFalse(logged.contains(passphrase))
    }
}
