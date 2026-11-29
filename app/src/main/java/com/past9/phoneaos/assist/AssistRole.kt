package com.past9.phoneaos.assist

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

import com.past9.phoneaos.R

/**
 * Whether this app is the phone's digital assistant, and how the person makes it so. Android gives no dialog for it:
 * the assistant is picked in the phone's own Settings, so the app can only say where and open that page.
 */
object AssistRole {
    /** True when the phone's assistant is this app. */
    fun held(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = runCatching { context.getSystemService(RoleManager::class.java) }.getOrNull()
            if (runCatching { rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && rm.isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)) return true
        }
        val cr = context.contentResolver
        return heldBy(context.packageName,
            runCatching { Settings.Secure.getString(cr, "assistant") }.getOrNull(),
            runCatching { Settings.Secure.getString(cr, "voice_interaction_service") }.getOrNull())
    }

    /** The same answer from the two settings the phone keeps (a flattened component each), apart from Android. */
    fun heldBy(pkg: String, assistant: String?, interactor: String?): Boolean =
        listOf(assistant, interactor).any { v -> v?.substringBefore('/')?.trim() == pkg }

    /** The Settings pages where the assistant is picked, best first. The first one this phone has is opened. */
    fun settingsIntents(context: Context): List<Intent> = listOf(
        Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
    ).map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    fun openSettings(context: Context): Boolean = settingsIntents(context).any { i -> runCatching { context.startActivity(i); true }.getOrDefault(false) }

    /** What the Settings row says: the words are resources, so every language reads its own. */
    @androidx.annotation.StringRes
    fun line(held: Boolean): Int = if (held) R.string.assist_role_on else R.string.assist_role_off

    /** The same line for a screen, in the reader's language. */
    fun line(held: Boolean, context: Context): String = context.getString(line(held))

    /** The Settings pages where the role is released; the same best-first order as [settingsIntents]. */
    fun releaseSettingsIntents(context: Context): List<Intent> = settingsIntents(context)

    /** Opens the phone's own page where the assistant role is changed. False when nothing could be opened. */
    fun openReleaseSettings(context: Context): Boolean = releaseSettingsIntents(context).any { i -> runCatching { context.startActivity(i); true }.getOrDefault(false) }

    /**
     * The two taps, and how the assistant is then called on THIS phone. Only what is true for the maker is said.
     * Each step is a string resource; [steps] and [triggers] name the ones for this phone, and the screen formats
     * them (the second step takes the app's own label).
     */
    data class Guide(val appName: String, val steps: List<Int>, val triggers: List<Int>)

    fun guide(appName: String, manufacturer: String = Build.MANUFACTURER.orEmpty(), sdk: Int = Build.VERSION.SDK_INT): Guide {
        val maker = manufacturer.trim().lowercase()
        val steps = listOf(R.string.assist_guide_open, R.string.assist_guide_choose)
        val triggers = when {
            maker == "samsung" -> listOf(R.string.assist_guide_samsung)
            maker == "google" -> listOf(R.string.assist_guide_google_power, R.string.assist_guide_google_gesture)
            else -> listOf(R.string.assist_guide_other)
        }
        return Guide(appName, steps, triggers)
    }

    /** This app's own assistant service, as the phone's settings name it. */
    fun component(context: Context) = ComponentName(context, AssistService::class.java)
}
