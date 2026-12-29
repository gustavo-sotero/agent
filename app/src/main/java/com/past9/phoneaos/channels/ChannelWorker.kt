package com.past9.phoneaos.channels

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.past9.phoneaos.App
import com.past9.phoneaos.data.SettingsStore
import java.util.concurrent.TimeUnit

/** Periodic production driver for channel delivery retries and task-request reconciliation. */
class ChannelWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val settings = SettingsStore(app)
        if (!settings.channelsEnabled()) return Result.success()
        return try {
            val graph = App.graph(app)
            val service = ChannelService(
                graph.db,
                taskDone = { id -> graph.db.tasks().task(id)?.status == "done" },
            )
            ChannelReconciler(service).reconcile()
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_NAME = "agent-channel-reconcile"
        const val INTERVAL_MINUTES = 15L

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ChannelWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }
    }
}
