package com.past9.phoneaos.system

import android.content.Context
import android.content.Intent
import com.past9.phoneaos.ui.screens.PhoneApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The phone's launchable apps, scanned once per process.
 *
 * The scan is a PackageManager walk plus a label and an icon per package, so it never runs on the main thread.
 * [launcherApps] is the uncached one-shot; [apps] is the cached Flow a screen can collect; [invalidate] drops the
 * cache when the user installs or removes an app.
 */
object AppIndex {
    @Volatile private var cache: List<PhoneApp>? = null
    private val loaded = MutableStateFlow<List<PhoneApp>?>(null)
    private val guard = Mutex()

    /** Uncached when the process cache is cold, then shared. Returns on [Dispatchers.IO] on a cold cache. */
    suspend fun launcherApps(context: Context): List<PhoneApp> {
        cache?.let { return it }
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            guard.withLock {
                cache ?: load(appContext).also { cache = it; loaded.value = it }
            }
        }
    }

    /**
     * Emits the cached list once when the process has it; on a cold cache it emits an empty list first (the screen
     * draws its spinner) and starts one scan. Never blocks the collector's thread.
     */
    fun apps(context: Context): Flow<List<PhoneApp>> = flow {
        val appContext = context.applicationContext
        val cached = loaded.value
        if (cached != null) {
            emit(cached)
        } else {
            emit(emptyList())
            emit(launcherApps(appContext))
        }
    }

    /** The user installed or removed an app: the next read scans again. */
    fun invalidate() {
        cache = null
        loaded.value = null
    }

    private fun load(context: Context): List<PhoneApp> {
        val pm = context.packageManager
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // A PackageManager failure is "no apps", never a screen stuck on its spinner.
        return runCatching {
            pm.queryIntentActivities(launch, 0)
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { it != context.packageName }
                .mapNotNull { pkg ->
                    runCatching {
                        val info = pm.getApplicationInfo(pkg, 0)
                        PhoneApp(pkg, pm.getApplicationLabel(info).toString(), runCatching { pm.getApplicationIcon(info) }.getOrNull())
                    }.getOrNull()
                }
        }.getOrDefault(emptyList())
    }
}
