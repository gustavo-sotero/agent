package com.past9.phoneaos.vaultgate

import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.AppSheet
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.delay

/**
 * Minimal non-exported sheet for a phone-local confirmation. The Intent carries only the request id; title/details
 * stay in the in-memory registry and are never logged. The primary action opens platform BiometricPrompt with a
 * [BiometricKey] CryptoObject signing a fixed constant proof; approval completes only after that signature succeeds.
 */
class BiometricConfirmActivity : ComponentActivity() {
    companion object {
        const val EXTRA_ID = BiometricGateRequests.EXTRA_ID
        private const val PROOF = "agent-server-biometric-confirm-v1"
    }

    private var pending: BiometricGateRequests.Pending? = null
    private var busy by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        pending = BiometricGateRequests.waiting[intent.getIntExtra(EXTRA_ID, -1)]
        val p = pending
        if (p == null) { finish(); return }
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val accent = prefs.getString("accent", "iris") ?: "iris"
        val mascot = prefs.getString("mascot", "scout") ?: "scout"
        setContent { AppTheme(accent = accent, mascot = mascot) { Sheet(p) } }
    }

    override fun onDestroy() {
        val p = pending
        if (p != null && !done) {
            // Leaving or destroying the sheet without a signed approval is cancelled.
            done = true
            BiometricGateRequests.close(p, BiometricOutcome.CANCELLED)
        }
        super.onDestroy()
    }

    private fun finishWith(outcome: BiometricOutcome) {
        val p = pending ?: return
        if (done) return
        done = true
        BiometricGateRequests.close(p, outcome)
        finish()
    }

    private fun scan(p: BiometricGateRequests.Pending) {
        if (done) return
        biometricAvailability(this)?.let { finishWith(it); return }
        val signature = try {
            biometricSigner()
        } catch (e: KeyPermanentlyInvalidatedException) {
            // A new enrolment invalidated the key; delete only our alias so the next attempt recreates it.
            runCatching { BiometricKey.delete() }
            finishWith(BiometricOutcome.UNAVAILABLE)
            return
        } catch (e: Exception) {
            deleteBiometricKeyIfInvalidated(e)
            finishWith(BiometricOutcome.UNAVAILABLE)
            return
        }
        busy = true
        val prompt = BiometricPrompt.Builder(this)
            .setTitle(p.request.title.ifBlank { getString(R.string.vg_bio_title) })
            .setSubtitle(getString(R.string.vg_bio_title))
            .apply {
                if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            }
            .setNegativeButton(getString(R.string.vg_bio_cancel), mainExecutor) { _, _ ->
                busy = false
                finishWith(BiometricOutcome.CANCELLED)
            }
            .build()
        prompt.authenticate(
            BiometricPrompt.CryptoObject(signature),
            CancellationSignal(),
            mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val s = result.cryptoObject?.signature
                    if (s == null) { finishWith(BiometricOutcome.DENIED); return }
                    val signed = try {
                        s.update(PROOF.toByteArray(Charsets.UTF_8))
                        Base64.encodeToString(s.sign(), Base64.NO_WRAP)
                    } catch (e: Exception) {
                        deleteBiometricKeyIfInvalidated(e)
                        null
                    }
                    if (signed.isNullOrEmpty()) finishWith(BiometricOutcome.DENIED) else finishWith(BiometricOutcome.APPROVED)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    busy = false
                    error = errString.toString()
                    finishWith(mapPromptError(errorCode))
                }

                override fun onAuthenticationFailed() {
                    // A non-matching biometric: the platform prompt stays open so the user can retry until cancellation/timeout.
                    error = getString(R.string.vg_no_biometric)
                }
            },
        )
    }

    private fun mapPromptError(errorCode: Int): BiometricOutcome = when (errorCode) {
        7, 9 -> BiometricOutcome.LOCKED_OUT // ERROR_LOCKOUT, ERROR_LOCKOUT_PERMANENT
        3, 5, 10, 13 -> BiometricOutcome.CANCELLED // ERROR_TIMEOUT, ERROR_CANCELED, ERROR_USER_CANCELED, ERROR_NEGATIVE_BUTTON
        1, 11, 12 -> BiometricOutcome.UNAVAILABLE // ERROR_HW_UNAVAILABLE, ERROR_NO_BIOMETRICS, ERROR_HW_NOT_PRESENT
        else -> BiometricOutcome.DENIED
    }

    @androidx.compose.runtime.Composable
    private fun Sheet(p: BiometricGateRequests.Pending) {
        LaunchedEffect(p.id) {
            delay(p.request.timeoutMs.coerceIn(1_000L, 300_000L))
            if (!done) finishWith(BiometricOutcome.CANCELLED)
        }
        AppSheet(
            icon = Icons.Rounded.Fingerprint,
            eyebrow = stringResource(R.string.vg_eyebrow),
            title = p.request.title.ifBlank { stringResource(R.string.vg_bio_title) },
            onDismiss = { finishWith(BiometricOutcome.CANCELLED) },
            primary = stringResource(R.string.vg_yes),
            primaryEnabled = !busy,
            onPrimary = { scan(p) },
            secondary = {
                TextButton(onClick = { finishWith(BiometricOutcome.CANCELLED) }) {
                    Text(stringResource(R.string.vg_no), style = MaterialTheme.typography.titleMedium)
                }
            },
        ) {
            p.request.details.forEach { line ->
                if (line.isNotBlank()) {
                    Text(line, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                }
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
