package com.past9.phoneaos.vaultgate

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.InvalidKeyException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.PrivateKey
import java.security.Signature
import java.security.UnrecoverableKeyException
import java.security.spec.ECGenParameterSpec

/**
 * Dedicated signing key for the phone's own server/action confirmations. Separate from the computer Vault lock key
 * ([VaultGateKey], alias `agent_vault_gate_v1`), which is never created, deleted or altered by this gate.
 *
 * EC P-256 in Android Keystore, usable only after a strong biometric for each single signature (no time window),
 * and dropped by Android when a new biometric is enrolled.
 */
object BiometricKey {
    const val ALIAS = "agent_server_gate_v1"
    private const val STORE = "AndroidKeyStore"

    /** Thin seam over the Android Keystore so tests can simulate an invalidated key without real hardware. */
    internal interface Ops {
        fun exists(): Boolean
        fun create(): ByteArray
        fun publicKey(): ByteArray?
        fun signer(): Signature
        fun delete()
    }

    private val realOps = object : Ops {
        override fun exists(): Boolean = runCatching { keyStore().containsAlias(ALIAS) }.getOrDefault(false)

        override fun create(): ByteArray {
            keyStore().takeIf { it.containsAlias(ALIAS) }?.deleteEntry(ALIAS)
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
                .apply {
                    if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                    else @Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(-1)
                }
                .build()
            val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE)
            gen.initialize(spec)
            return gen.generateKeyPair().public.encoded
        }

        override fun publicKey(): ByteArray? = runCatching { keyStore().getCertificate(ALIAS)?.publicKey?.encoded }.getOrNull()

        override fun signer(): Signature {
            val key = keyStore().getKey(ALIAS, null) as? PrivateKey
                ?: throw IllegalStateException("No confirmation key on this phone.")
            return Signature.getInstance("SHA256withECDSA").apply { initSign(key) }
        }

        override fun delete() { runCatching { keyStore().deleteEntry(ALIAS) } }
    }

    internal var ops: Ops = realOps

    fun exists(): Boolean = ops.exists()

    /** Creates a fresh key (replacing only [ALIAS]). Returns its public key, SubjectPublicKeyInfo DER. */
    fun create(): ByteArray = ops.create()

    fun publicKey(): ByteArray? = ops.publicKey()

    /** A Signature ready for BiometricPrompt's CryptoObject. Throws KeyPermanentlyInvalidatedException after new enrolment. */
    fun signer(): Signature = ops.signer()

    fun delete() { ops.delete() }

    private fun keyStore(): KeyStore = KeyStore.getInstance(STORE).apply { load(null) }
}

/** True when the error (or a wrapped cause) means Android permanently invalidated the gate key after biometric enrolment. */
internal fun isBiometricKeyInvalidated(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.any { t ->
        t is KeyPermanentlyInvalidatedException ||
            t.javaClass.simpleName == "KeyPermanentlyInvalidatedException" ||
            ((t is UnrecoverableKeyException || t is KeyStoreException || t is InvalidKeyException) &&
                t.message.orEmpty().contains("invalidated", ignoreCase = true))
    }

/** Deletes only [BiometricKey.ALIAS] when the key was permanently invalidated so the next attempt creates a fresh key. */
internal fun deleteBiometricKeyIfInvalidated(error: Throwable): Boolean {
    if (!isBiometricKeyInvalidated(error)) return false
    runCatching { BiometricKey.delete() }
    return true
}

/** Ensures the dedicated key exists and is usable; an invalidated key is deleted before rethrowing. */
internal fun biometricSigner(): Signature {
    if (!BiometricKey.exists()) BiometricKey.create()
    return try {
        BiometricKey.signer()
    } catch (e: Exception) {
        deleteBiometricKeyIfInvalidated(e)
        throw e
    }
}
