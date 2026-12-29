package com.past9.phoneaos.server

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.past9.phoneaos.handoff.Handoffs

/**
 * Optional FCM receiver, included only with `-Pfcm=true`. Data-only `{type:"sync"}` hints merely wake the normal
 * sync/command pull; notification payloads are never displayed and no other message data is read, logged or forwarded.
 */
class FcmReceiverService : FirebaseMessagingService() {
    override fun onCreate() {
        super.onCreate()
        FirebasePushProvider.ensureApp(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (PushPayload.isSyncHint(message.data)) Handoffs.wakeSync(applicationContext)
    }

    override fun onNewToken(token: String) {
        PushSync.onTokenRefresh(applicationContext, token)
    }
}
