package com.past9.phoneaos.places

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.past9.phoneaos.tools.PhoneLocation
import com.past9.phoneaos.tools.PhoneLocationTool
import kotlinx.coroutines.withTimeoutOrNull

/** What the editor knows about this phone's ability to place it. Read off-main by the route, never in composition. */
data class PlaceEnvironment(
    val loading: Boolean = false,
    val playServices: Boolean = false,
    val fineLocation: Boolean = false,
    val backgroundLocation: Boolean = false,
    val locationEnabled: Boolean = false,
) {
    val canUsePlay get() = playServices
    val canUseLocation get() = fineLocation && locationEnabled
}

/** The one location answer the Place editor can show. A null fix is never "saved". */
sealed interface PlaceLocationResult {
    data class Located(val lat: Double, val lng: Double, val address: String? = null) : PlaceLocationResult
    data object PermissionDenied : PlaceLocationResult
    data object LocationOff : PlaceLocationResult
    data object Timeout : PlaceLocationResult
    data object Failed : PlaceLocationResult
}

/** The phone-side reads behind the Place editor: environment and one current fix, both off the main thread. */
object PlaceLocation {
    fun environment(context: Context): PlaceEnvironment {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val lm = context.getSystemService(LocationManager::class.java)
        val on = runCatching { lm?.isLocationEnabled == true }.getOrDefault(false)
        return PlaceEnvironment(
            loading = false,
            playServices = Geofences.available(context),
            fineLocation = fine,
            backgroundLocation = PhoneLocation.hasBackground(context),
            locationEnabled = on,
        )
    }

    /** One attempt, bounded: denied, off, slow and failed are four answers with four different next steps. */
    suspend fun current(context: Context, timeoutMs: Long = 15_000): PlaceLocationResult {
        val env = environment(context)
        if (!env.fineLocation) return PlaceLocationResult.PermissionDenied
        if (!env.locationEnabled) return PlaceLocationResult.LocationOff
        val fix = runCatching { withTimeoutOrNull(timeoutMs) { PhoneLocationTool(context).current() } }
            .getOrElse { return PlaceLocationResult.Failed }
        return when {
            fix == null -> PlaceLocationResult.Timeout
            else -> PlaceLocationResult.Located(fix.lat, fix.lng)
        }
    }

    fun openLocationSettings(context: Context) {
        runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
