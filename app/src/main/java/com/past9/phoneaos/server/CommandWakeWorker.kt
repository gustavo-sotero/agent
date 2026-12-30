package com.past9.phoneaos.server

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.past9.phoneaos.handoff.Handoffs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit

/** Schedules a single network-constrained wake that runs one zero-wait poll of commands and handoffs. */
object CommandWakeWork {
    const val WAKE = "server-command-wake"
    const val FALLBACK = "server-command-poll"
    private const val FALLBACK_MINUTES = 15L

    @Volatile private var lastContext: Context? = null

    private fun remember(context: Context): Context {
        val app = context.applicationContext
        lastContext = app
        return app
    }

    /** Last application context observed by any worker entry point; used by context-free sign-out cleanup. */
    @JvmStatic
    fun lastAppContext(): Context? = lastContext

    private fun network(): Constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule(context: Context) {
        val app = remember(context)
        runCatching {
            val request = OneTimeWorkRequestBuilder<CommandWakeWorker>().setConstraints(network()).build()
            WorkManager.getInstance(app).enqueueUniqueWork(WAKE, ExistingWorkPolicy.REPLACE, request)
        }
    }

    /** A 15-minute periodic poll only while FCM is not configured (or init failed); sign-out cancels it. */
    fun ensureFallback(context: Context, forceOff: Boolean = false) {
        val app = remember(context)
        runCatching {
            val manager = WorkManager.getInstance(app)
            if (!shouldRunFallback(app, forceOff)) {
                manager.cancelUniqueWork(FALLBACK)
                return
            }
            val request = PeriodicWorkRequestBuilder<CommandWakeWorker>(FALLBACK_MINUTES, TimeUnit.MINUTES)
                .setConstraints(network())
                .build()
            manager.enqueueUniquePeriodicWork(FALLBACK, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }

    /** Pure decision used by [ensureFallback]: signed in and Firebase not usable. */
    fun shouldRunFallback(context: Context, forceOff: Boolean = false): Boolean {
        remember(context)
        return !forceOff && !FirebaseConfig.configured && HandoffStoreHolder.signedIn(context)
    }

    fun cancelFallback(context: Context) {
        val app = remember(context)
        runCatching {
            WorkManager.getInstance(app).cancelUniqueWork(FALLBACK)
        }
    }

    /** Context-free cancellation for no-arg sign-out; safe when no worker context was ever seen. */
    fun cancelFallback() {
        lastContext?.let { cancelFallback(it) }
    }

    /** WorkManager runs on a background executor; runBlocking only blocks this worker thread. */
    class CommandWakeWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {
        override fun doWork(): Result {
            return try {
                val ok = runBlocking { Handoffs.wakeOnce(applicationContext) }
                if (ok) Result.success() else {
                    val signedIn = HandoffStoreHolder.signedIn(applicationContext)
                    if (signedIn) Result.retry() else Result.success()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Result.retry()
            }
        }
    }

    private object HandoffStoreHolder {
        fun signedIn(context: Context): Boolean = runCatching {
            com.past9.phoneaos.data.SettingsStore(context.applicationContext).let {
                com.past9.phoneaos.handoff.HandoffStore(it).signedIn
            }
        }.getOrDefault(false)
    }
}
