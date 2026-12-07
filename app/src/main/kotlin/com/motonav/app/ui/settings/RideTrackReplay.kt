package com.motonav.app.ui.settings

import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.RideGeo
import kotlin.math.roundToInt

internal fun GeoPoint.toLatLng() = LatLng(lat, lng)

internal fun rideTrackBounds(points: List<GeoPoint>): LatLngBounds? =
    points.takeIf { it.isNotEmpty() }?.fold(LatLngBounds.builder()) { builder, point ->
        builder.include(point.toLatLng())
    }?.build()

internal class RideTrackReplay(tracks: List<List<GeoPoint>>) {
    private data class Leg(val from: GeoPoint, val to: GeoPoint, val endM: Double, val lengthM: Double)

    private val first = tracks.firstNotNullOfOrNull { it.firstOrNull() }
    private val last = tracks.lastOrNull { it.isNotEmpty() }?.last()
    private val legs = buildList {
        var total = 0.0
        tracks.forEach { track ->
            track.zipWithNext { from, to ->
                val length = RideGeo.distanceM(from, to)
                if (length > 0.0) {
                    total += length
                    add(Leg(from, to, total, length))
                }
            }
        }
    }

    val canPlay: Boolean get() = legs.isNotEmpty()

    fun position(progress: Float): GeoPoint? {
        if (!canPlay || progress <= 0f) return first
        if (progress >= 1f) return last
        val distance = legs.last().endM * progress
        val index = legs.binarySearchBy(distance) { it.endM }
        val leg = legs[if (index >= 0) index else -index - 1]
        val fraction = (distance - (leg.endM - leg.lengthM)) / leg.lengthM
        val lngDelta = ((leg.to.lng - leg.from.lng + 540) % 360) - 180
        return GeoPoint(
            leg.from.lat + (leg.to.lat - leg.from.lat) * fraction,
            ((leg.from.lng + lngDelta * fraction + 540) % 360) - 180,
        )
    }
}

internal fun rideReplayDurationMs(distanceM: Double): Int =
    (10_000 + distanceM.coerceIn(0.0, 50_000.0) / 5).roundToInt()
