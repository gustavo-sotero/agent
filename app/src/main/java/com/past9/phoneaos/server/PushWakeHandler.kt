package com.past9.phoneaos.server

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.TimeUnit

/** Pure scheduling seam so wake tests never touch WorkManager. */
interface WakeScheduler {
    fun schedule()
}

/** Observes when a data-only FCM wake requested a command/handoff sync. */
object ServerWakeHub {
    private val _wakeTick = MutableStateFlow(0L)
    val wakeTick: StateFlow<Long> = _wakeTick
    private val _wakeCount = MutableStateFlow(0L)

    /** Code-only wake count for diagnostics; carries no token, grant, prompt or payload content. */
    val wakeCount: StateFlow<Long> = _wakeCount

    fun tick(now: Long = System.currentTimeMillis()) {
        _wakeTick.value = maxOf(now, _wakeTick.value + 1)
        _wakeCount.value = _wakeCount.value + 1
    }

    fun resetForTest() {
        _wakeTick.value = 0L
        _wakeCount.value = 0L
    }
}

class WorkManagerWakeScheduler(private val context: Context) : WakeScheduler {
    override fun schedule() {
        CommandWakeWork.schedule(context.applicationContext)
    }
}

/**
 * Handles data-only FCM sync hints. Message contents are never displayed, stored, or logged;
 * only the literal type=sync hint may trigger a command/handoff wake.
 */
class PushWakeHandler(
    private val configured: () -> Boolean,
    private val onSync: () -> Unit,
) {
    fun onDataMessage(data: Map<String, String>?): Boolean {
        if (!PushWake.isSyncHint(data) || !configured()) return false
        onSync()
        return true
    }

    companion object {
        @Volatile private var appContext: Context? = null

        /** Application context remembered from the last handler call, for context-free sign-out cleanup. */
        @JvmStatic
        fun lastAppContext(): Context? = appContext ?: CommandWakeWork.lastAppContext()

        private fun remember(context: Context): Context {
            val app = context.applicationContext
            appContext = app
            PushProviderHolder.recordContext(app)
            return app
        }

        /** Typed scheduling seam: the caller supplies a plain configured check (no reflection). */
        fun handleData(data: Map<String, String>?, scheduler: WakeScheduler, configured: () -> Boolean): Boolean {
            if (!PushWake.isSyncHint(data) || !configured()) return false
            scheduler.schedule()
            return true
        }

        fun handleData(data: Map<String, String>?, scheduler: WakeScheduler, link: ServerLink?): Boolean =
            handleData(data, scheduler) { link?.configured == true }

        fun handleData(data: Map<String, String>?, scheduler: WakeScheduler, store: HandoffStore): Boolean =
            handleData(data, scheduler) { store.signedIn }

        fun handleData(data: Map<String, String>?, scheduler: WakeScheduler, configured: Boolean): Boolean =
            handleData(data, scheduler) { configured }

        /** Called by the FCM service after accepting a data-only sync hint. */
        @JvmStatic
        fun onWake(context: Context) {
            val app = remember(context)
            val settings = SettingsStore(app)
            val signedIn = HandoffStore(settings).signedIn
            if (!signedIn) return
            runCatching { PushProviderHolder.provider.onSyncWake(app) }
            CommandWakeWork.schedule(app)
        }

        /** Schedules the 15-minute fallback only while signed in and FCM is not configured. */
        @JvmStatic
        fun ensureFallback(context: Context) {
            remember(context)
            CommandWakeWork.ensureFallback(context.applicationContext)
        }

        @JvmStatic
        fun cancelFallback(context: Context) {
            remember(context)
            CommandWakeWork.cancelFallback(context.applicationContext)
        }

        /** Context-free cancellation used by no-arg sign-out; safe when no context was ever seen. */
        @JvmStatic
        fun cancelFallback() {
            CommandWakeWork.cancelFallback()
        }
    }
}
