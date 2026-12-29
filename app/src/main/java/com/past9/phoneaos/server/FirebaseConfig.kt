package com.past9.phoneaos.server

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.past9.phoneaos.BuildConfig

/**
 * Optional Firebase delivery: compiled in, enabled only when all four -Pfirebase* properties are set and
 * initialization succeeds. A failed initialization is remembered as disabled so the periodic fallback stays on.
 */
object FirebaseConfig {
    private enum class InitState { UNKNOWN, READY, FAILED }

    val applicationId: String get() = BuildConfig.FIREBASE_APPLICATION_ID
    val projectId: String get() = BuildConfig.FIREBASE_PROJECT_ID
    val gcmSenderId: String get() = BuildConfig.FIREBASE_GCM_SENDER_ID
    val apiKey: String get() = BuildConfig.FIREBASE_API_KEY

    @Volatile private var initState = InitState.UNKNOWN

    /** Test seam: force the Firebase configured decision; changing it resets the remembered init state. */
    @Volatile var testOverride: Boolean? = null
        set(value) {
            field = value
            initState = InitState.UNKNOWN
        }

    /** Test seam: force initialize() to succeed/fail (or throw) instead of touching real Firebase. */
    @Volatile var testInitialize: (() -> Boolean)? = null

    private val buildConfigured: Boolean
        get() = applicationId.isNotBlank() && projectId.isNotBlank() && gcmSenderId.isNotBlank() && apiKey.isNotBlank()

    /** Configured only while initialization has not failed; a failed init leaves the fallback polling in charge. */
    val configured: Boolean
        get() = when {
            testOverride == false -> false
            initState == InitState.FAILED -> false
            testOverride == true -> true
            else -> buildConfigured
        }

    /** True after a successful initialize(); false before any attempt or after a failed one. */
    val initialized: Boolean
        get() = initState == InitState.READY

    fun initialize(context: Context): Boolean {
        if (testOverride == false) return false
        if (testOverride != true && !buildConfigured) return false
        if (initState == InitState.READY) return true
        if (initState == InitState.FAILED) return false
        val seam = testInitialize
        if (testOverride == true && seam == null) {
            initState = InitState.READY
            return true
        }
        val ok = runCatching {
            if (seam != null) seam()
            else {
                val app = context.applicationContext
                if (FirebaseApp.getApps(app).isEmpty()) {
                    FirebaseApp.initializeApp(
                        app,
                        FirebaseOptions.Builder()
                            .setApplicationId(applicationId)
                            .setProjectId(projectId)
                            .setGcmSenderId(gcmSenderId)
                            .setApiKey(apiKey)
                            .build(),
                    ) != null
                } else true
            }
        }.getOrDefault(false)
        initState = if (ok) InitState.READY else InitState.FAILED
        return ok
    }
}
