package com.past9.phoneaos.places

import android.content.Context
import android.location.Geocoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** A readable line for a saved place. Looked up once, off the main thread; blank when the phone cannot tell. */
object PlaceAddress {
    suspend fun of(context: Context, lat: Double, lng: Double): String = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext ""
        runCatching {
            Geocoder(context, Locale.getDefault()).getFromLocation(lat, lng, 1)
                ?.firstOrNull()?.getAddressLine(0).orEmpty()
        }.getOrDefault("")
    }
}
