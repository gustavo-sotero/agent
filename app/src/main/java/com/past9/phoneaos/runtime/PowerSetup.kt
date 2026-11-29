package com.past9.phoneaos.runtime

import com.past9.phoneaos.data.PowerMode

/**
 * Leaving setup without a credential must not leave a false power source behind. These are pure decisions over facts
 * the caller already read: no disk, no network.
 */
object PowerSetup {
    /** Keep a source only while it really works; an unfinished subscription or a missing key becomes NONE. */
    fun keepMode(mode: PowerMode, hasActiveApiKey: Boolean, subscriptionSignedIn: Boolean, linked: Boolean): PowerMode = when {
        mode == PowerMode.API_KEY && hasActiveApiKey -> PowerMode.API_KEY
        mode == PowerMode.SUBSCRIPTION && subscriptionSignedIn -> PowerMode.SUBSCRIPTION
        else -> PowerMode.NONE
    }

    /** Whether the app can answer a turn: any usable power source, or a live link that runs the work elsewhere. */
    fun ready(mode: PowerMode, hasActiveApiKey: Boolean, subscriptionSignedIn: Boolean, linked: Boolean): Boolean =
        linked || keepMode(mode, hasActiveApiKey, subscriptionSignedIn, linked) != PowerMode.NONE
}
