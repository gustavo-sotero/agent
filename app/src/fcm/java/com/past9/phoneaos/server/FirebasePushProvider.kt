package com.past9.phoneaos.server

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.past9.phoneaos.BuildConfig
import kotlinx.coroutines.tasks.await

/**
 * Optional Firebase Messaging bridge, compiled only with `-Pfcm=true`. Firebase is initialized from build properties
 * (`-PfcmAppId`, `-PfcmApiKey`, `-PfcmProjectId`, `-PfcmSenderId`); no google-services.json is bundled or required.
 */
class FirebasePushProvider : PushProvider {
    override suspend fun token(): String? =
        FirebaseMessaging.getInstance().token.await()?.trim()?.takeIf { it.isNotBlank() }

    override fun deleteToken() {
        runCatching { FirebaseMessaging.getInstance().deleteToken() }
    }

    companion object {
        fun configured(): Boolean = BuildConfig.FCM_ENABLED &&
            BuildConfig.FCM_APP_ID.isNotBlank() && BuildConfig.FCM_API_KEY.isNotBlank() &&
            BuildConfig.FCM_PROJECT_ID.isNotBlank() && BuildConfig.FCM_SENDER_ID.isNotBlank()

        fun ensureApp(context: Context): Boolean {
            if (!configured()) return false
            if (FirebaseApp.getApps(context).isNotEmpty()) return true
            val options = FirebaseOptions.Builder()
                .setApplicationId(BuildConfig.FCM_APP_ID)
                .setApiKey(BuildConfig.FCM_API_KEY)
                .setProjectId(BuildConfig.FCM_PROJECT_ID)
                .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
                .build()
            runCatching { FirebaseApp.initializeApp(context, options) }
            return FirebaseApp.getApps(context).isNotEmpty()
        }

        /** Reflection entry point used by PushSync so main sources never link against Firebase when FCM is off. */
        fun create(context: Context): PushProvider? =
            if (ensureApp(context.applicationContext)) FirebasePushProvider() else null
    }
}
