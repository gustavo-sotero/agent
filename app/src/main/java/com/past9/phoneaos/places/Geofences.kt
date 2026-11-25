package com.past9.phoneaos.places

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

/** Geofenced reminders. Task 18 fills the availability gate; the registration follows in Task 19. */
object Geofences {
    fun availableFrom(connectionResult: Int): Boolean = connectionResult == ConnectionResult.SUCCESS

    /** The only Google Play services call in the module. */
    fun available(context: Context): Boolean =
        availableFrom(GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context))

    /** Geofences need Play services plus location, including "all the time" where the OS asks for it. */
    fun canEnable(context: Context): Boolean {
        if (!available(context)) return false
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED) return false
        if (Build.VERSION.SDK_INT >= 29) {
            val background = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            if (background != PackageManager.PERMISSION_GRANTED) return false
        }
        return true
    }

    suspend fun repost(context: Context, triggerId: Long) {
        Log.i("Geofences", "repost trigger=$triggerId")
    }

    fun sync(context: Context): Int {
        Log.i("Geofences", "sync")
        return 0
    }
}
