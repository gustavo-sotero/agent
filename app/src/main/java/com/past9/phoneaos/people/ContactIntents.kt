package com.past9.phoneaos.people

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * The only way People hands a contact to another app: a dialer, an SMS app or a mail app, opened by an explicit tap.
 * There is no CALL_PHONE permission anywhere in this app, and the value is URI-encoded so punctuation in a local
 * number cannot change the intent's data.
 */
object ContactIntents {
    fun dialIntent(phone: String): Intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(phone)))

    fun messageIntent(phone: String): Intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(phone)))

    fun emailIntent(email: String): Intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(email)))

    fun dial(context: Context, phone: String): Boolean = launch(context, dialIntent(phone))

    fun message(context: Context, phone: String): Boolean = launch(context, messageIntent(phone))

    fun email(context: Context, email: String): Boolean = launch(context, emailIntent(email))

    /** False when no app can take it: the caller says so and keeps the person on screen. */
    fun launch(context: Context, intent: Intent): Boolean = runCatching {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}
