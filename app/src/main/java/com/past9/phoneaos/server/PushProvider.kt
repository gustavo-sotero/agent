package com.past9.phoneaos.server

import android.content.Context
import com.past9.phoneaos.BuildConfig

/**
 * Optional push transport. Main code only depends on this interface; the Firebase implementation lives in the
 * conditional `src/firebase` source set and is loaded reflectively only when [BuildConfig.FIREBASE_ENABLED] is true.
 */
interface PushProvider {
    /** Requests/refreshes the transport token; an arriving token is delivered through [PushWake.onToken]. */
    fun register(context: Context)

    /** Revokes/clears the transport token locally (best effort); server-side clearing happens separately. */
    fun clear(context: Context)

    /** Handles a data-only sync wake hint. */
    fun onSyncWake(context: Context)

    /** Initializes the transport; default true for test/fake providers. */
    fun initialize(context: Context): Boolean = true

    /** Fetches the current transport token when available (suspend, IO-safe). */
    suspend fun token(context: Context): String? = null
}

/** Used when the build has no complete -Pfirebase* configuration: no Firebase classes or dependency exist. */
object NoopPushProvider : PushProvider {
    override fun register(context: Context) {}
    override fun clear(context: Context) {}
    override fun onSyncWake(context: Context) {}
    override fun initialize(context: Context): Boolean = false
    override suspend fun token(context: Context): String? = null
}

object PushProviderHolder {
    private const val FIREBASE_PROVIDER_CLASS = "com.past9.phoneaos.server.FirebasePushProvider"

    @Volatile
    var provider: PushProvider = defaultProvider()

    @Volatile
    private var lastAppContext: Context? = null

    fun defaultProvider(): PushProvider {
        if (!BuildConfig.FIREBASE_ENABLED) return NoopPushProvider
        return runCatching {
            Class.forName(FIREBASE_PROVIDER_CLASS).getDeclaredConstructor().newInstance() as PushProvider
        }.getOrNull() ?: NoopPushProvider
    }

    fun recordContext(context: Context) {
        lastAppContext = context.applicationContext
    }

    fun applicationContext(): Context? = lastAppContext

    fun reset() {
        provider = defaultProvider()
        lastAppContext = null
    }
}
