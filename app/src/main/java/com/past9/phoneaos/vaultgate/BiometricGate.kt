package com.past9.phoneaos.vaultgate

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.past9.phoneaos.R
import com.past9.phoneaos.system.AndroidPhone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Outcome of a phone-local platform-biometric confirmation. */
enum class BiometricOutcome { APPROVED, DENIED, CANCELLED, UNAVAILABLE, LOCKED_OUT }

/**
 * What the phone shows on its own biometric sheet for a high-risk action. [details] are human-readable context
 * (what, where, which site/quote); callers must never put a secret, TOTP code or card value here. The text stays in
 * memory only and is never placed in an Intent or log.
 */
data class BiometricConfirmRequest(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val details: List<String>,
    val timeoutMs: Long = 120_000L,
)

/**
 * Gate for high-risk actions started by the phone itself (vault fill/TOTP/payment, checkout approval and manual
 * purchase confirmation). Production uses platform BiometricPrompt + the dedicated Keystore key through
 * [BiometricConfirmActivity]; tests inject [FakeBiometricGate]. Fail closed: no gate means no confirmation.
 */
interface BiometricGate {
    suspend fun confirm(request: BiometricConfirmRequest): BiometricOutcome

    companion object {
        val Unavailable: BiometricGate = object : BiometricGate {
            override suspend fun confirm(request: BiometricConfirmRequest): BiometricOutcome = BiometricOutcome.UNAVAILABLE
        }
    }
}

/** Deterministic gate for tests: records every request and returns [outcome] without touching Keystore or UI. */
class FakeBiometricGate(
    var outcome: BiometricOutcome = BiometricOutcome.APPROVED,
    val requests: MutableList<BiometricConfirmRequest> = mutableListOf(),
) : BiometricGate {
    override suspend fun confirm(request: BiometricConfirmRequest): BiometricOutcome {
        requests += request
        return outcome
    }
}

/**
 * In-memory registry shared by [AndroidBiometricGate] and [BiometricConfirmActivity]. The Intent carries only the
 * numeric id; title/details live here until completion, timeout or destroy.
 */
object BiometricGateRequests {
    const val EXTRA_ID = "biometric_gate_id"

    data class Pending(
        val id: Int,
        val request: BiometricConfirmRequest,
        val answer: CompletableDeferred<BiometricOutcome> = CompletableDeferred(),
    ) {
        internal var notificationContext: Context? = null
    }

    private val nextId = AtomicInteger(1)
    val waiting: ConcurrentHashMap<Int, Pending> = ConcurrentHashMap()

    fun open(request: BiometricConfirmRequest): Pending {
        val p = Pending(nextId.getAndIncrement(), request)
        waiting[p.id] = p
        return p
    }

    fun show(context: Context, p: Pending) {
        val intent = Intent(context, BiometricConfirmActivity::class.java)
            .putExtra(EXTRA_ID, p.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        val pi = runCatching {
            PendingIntent.getActivity(context, p.id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }.getOrNull()
        p.notificationContext = context.applicationContext
        if (pi != null) {
            // The notification is visible on the lock screen; never place request-specific (merchant/origin/site)
            // text in it. Generic wording only; details live in memory and on the in-app biometric sheet.
            val title = runCatching { context.getString(R.string.vg_bio_title) }.getOrDefault("")
            val b = NotificationCompat.Builder(context, AndroidPhone.CH_MESSAGES)
                .setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle(title)
                .setCategory(NotificationCompat.CATEGORY_CALL).setPriority(NotificationCompat.PRIORITY_MAX).setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setFullScreenIntent(pi, true).setContentIntent(pi)
            runCatching { NotificationManagerCompat.from(context).notify(p.id, b.build()) }
        }
        // Background activity launch may be blocked; the full-screen notification above is the fallback.
        runCatching { context.startActivity(intent) }
    }

    private fun cancelNotification(p: Pending) {
        val ctx = p.notificationContext ?: return
        runCatching { NotificationManagerCompat.from(ctx).cancel(p.id) }
    }

    /** Removes the pending entry and completes it as cancelled if still unanswered. */
    fun close(p: Pending, outcome: BiometricOutcome = BiometricOutcome.CANCELLED) {
        waiting.remove(p.id)
        cancelNotification(p)
        if (!p.answer.isCompleted) p.answer.complete(outcome)
    }

    fun close(id: Int, outcome: BiometricOutcome = BiometricOutcome.CANCELLED) {
        waiting.remove(id)?.let { p ->
            cancelNotification(p)
            if (!p.answer.isCompleted) p.answer.complete(outcome)
        }
    }

    fun clear() {
        waiting.keys.toList().forEach { close(it) }
    }
}

/**
 * Returns null when a strong biometric prompt can be attempted, otherwise the fail-closed outcome. API 30+ asks
 * BiometricManager for BIOMETRIC_STRONG; API 29 uses the framework's default check; API 28 checks fingerprint
 * hardware/enrolment through the legacy manager.
 */
@Suppress("DEPRECATION")
internal fun biometricAvailability(context: Context): BiometricOutcome? {
    return when {
        Build.VERSION.SDK_INT >= 30 -> {
            val mgr = context.getSystemService(BiometricManager::class.java) ?: return BiometricOutcome.UNAVAILABLE
            if (mgr.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS) null
            else BiometricOutcome.UNAVAILABLE
        }
        Build.VERSION.SDK_INT >= 29 -> {
            val mgr = context.getSystemService(BiometricManager::class.java) ?: return BiometricOutcome.UNAVAILABLE
            if (mgr.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS) null else BiometricOutcome.UNAVAILABLE
        }
        else -> {
            val hasFingerprint = context.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
            val secure = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
            if (hasFingerprint && secure) null else BiometricOutcome.UNAVAILABLE
        }
    }
}

/**
 * Production gate: shows the minimal [BiometricConfirmActivity] sheet over the app and runs platform BiometricPrompt
 * with the dedicated [BiometricKey] CryptoObject. Every signature requires a fresh strong biometric; only an
 * approved signed decision counts. Cancel, back, expiry and callback errors are mapped explicitly.
 */
class AndroidBiometricGate(
    private val context: Context,
    @Suppress("unused") private val now: () -> Long = System::currentTimeMillis,
    private val availability: (Context) -> BiometricOutcome? = ::biometricAvailability,
) : BiometricGate {
    override suspend fun confirm(request: BiometricConfirmRequest): BiometricOutcome {
        availability(context)?.let { return it }
        var pending: BiometricGateRequests.Pending? = null
        return try {
            if (!BiometricKey.exists()) BiometricKey.create() else BiometricKey.signer()
            val p = BiometricGateRequests.open(request)
            pending = p
            val waitMs = request.timeoutMs.coerceIn(1_000L, 300_000L)
            val answer = withTimeoutOrNull(waitMs) {
                BiometricGateRequests.show(context.applicationContext, p)
                p.answer.await()
            }
            answer ?: BiometricOutcome.CANCELLED
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A new biometric enrolment invalidates the gate key; delete only our alias so the next attempt recreates it.
            deleteBiometricKeyIfInvalidated(e)
            BiometricOutcome.UNAVAILABLE
        } finally {
            pending?.let { BiometricGateRequests.close(it) }
        }
    }
}
