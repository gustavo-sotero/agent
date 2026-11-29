package com.past9.phoneaos.places

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * "Open map" is an explicit handoff to an installed map app, not an embedded map: a `geo:` URI with the point and an
 * encoded label. A phone with no map app gets false, and the screen says so instead of pretending it opened.
 */
object PlaceMap {
    fun uri(lat: Double, lng: Double, label: String = ""): Uri {
        val point = "$lat,$lng"
        val q = if (label.isBlank()) point else "$point(${Uri.encode(label)})"
        return Uri.parse("geo:$point?q=$q")
    }

    fun intent(lat: Double, lng: Double, label: String = ""): Intent = Intent(Intent.ACTION_VIEW, uri(lat, lng, label))

    fun open(context: Context, lat: Double, lng: Double, label: String = ""): Boolean = runCatching {
        context.startActivity(intent(lat, lng, label).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}
