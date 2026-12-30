package com.past9.phoneaos.server

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Optional data-only wake receiver. It never posts a notification and ignores any payload whose
 * data type is not exactly "sync"; the app still wakes the command poller in the background.
 * Compiled only when all four -Pfirebase* build properties are set.
 */
class PushWakeService : FirebaseMessagingService() {
    override fun onCreate() {
        super.onCreate()
        FirebaseConfig.initialize(applicationContext)
    }

    override fun onNewToken(token: String) {
        PushWake.onToken(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        PushWake.onDataMessage(applicationContext, message.data)
    }
}
