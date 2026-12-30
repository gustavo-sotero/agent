package com.past9.phoneaos.server

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.tasks.await

/**
 * Firebase Messaging implementation of [PushProvider]. This file lives in the conditional `src/firebase`
 * source set; main code only sees [PushProvider] and loads this class reflectively when FIREBASE_ENABLED is true.
 */
class FirebasePushProvider : PushProvider {
    override fun initialize(context: Context): Boolean {
        val app = context.applicationContext
        if (FirebaseApp.getApps(app).isNotEmpty()) return true
        return runCatching {
            FirebaseApp.initializeApp(
                app,
                FirebaseOptions.Builder()
                    .setApplicationId(FirebaseConfig.applicationId)
                    .setProjectId(FirebaseConfig.projectId)
                    .setGcmSenderId(FirebaseConfig.gcmSenderId)
                    .setApiKey(FirebaseConfig.apiKey)
                    .build(),
            ) != null
        }.getOrDefault(false)
    }

    override fun register(context: Context) {
        val app = context.applicationContext
        if (!initialize(app)) return
        runCatching {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                val clean = token?.trim()
                if (!clean.isNullOrEmpty()) PushWake.onToken(app, clean)
            }
        }
    }

    override fun clear(context: Context) {
        val app = context.applicationContext
        runCatching {
            if (initialize(app)) FirebaseMessaging.getInstance().deleteToken()
        }
    }

    override fun onSyncWake(context: Context) {
        // PushWakeHandler.onWake schedules the shared wake worker in main after calling this hook.
    }

    override suspend fun token(context: Context): String? {
        val app = context.applicationContext
        if (!initialize(app)) return null
        return runCatching {
            FirebaseMessaging.getInstance().token.await()?.trim()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
