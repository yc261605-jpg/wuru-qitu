package com.motonav.app.ui.settings

import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.RideGeo
import com.motonav.app.core.navapi.VehicleMarkerInterpolator
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun GeoPoint.toLatLng() = LatLng(lat, lng)

internal fun rideTrackBounds(points: List<GeoPoint>): LatLngBounds? =
    points.takeIf { it.isNotEmpty() }?.fold(LatLngBounds.builder()) { builder, point ->
        builder.include(point.toLatLng())
    }?.build()

internal data class RideReplayPose(val point: GeoPoint, val bearingDeg: Float)

internal class RideTrackReplay(tracks: List<List<GeoPoint>>) {
    private data class Leg(
        val from: GeoPoint,
        val to: GeoPoint,
        val endM: Double,
        val lengthM: Double,
        val entryBearing: Float,
        val bearing: Float,
    )

    private val rides = tracks.filter { it.isNotEmpty() }
    private val legs = buildList {
        var total = 0.0
        rides.forEach { track ->
            val distances = track.zipWithNext(RideGeo::distanceM)
            val firstValid = distances.indexOfFirst { it >= MIN_HEADING_DISTANCE_M }
            var heading = if (firstValid >= 0) rideBearing(track[firstValid], track[firstValid + 1]) else 0f
            distances.forEachIndexed { index, length ->
                if (length > 0.0) {
                    val from = track[index]
                    val to = track[index + 1]
                    val entry = heading
                    if (length >= MIN_HEADING_DISTANCE_M) heading = rideBearing(from, to)
                    total += length
                    add(Leg(from, to, total, length, entry, heading))
                }
            }
        }
    }

    val canPlay: Boolean get() = legs.isNotEmpty()

    fun pose(progress: Float): RideReplayPose? {
        val first = rides.firstOrNull()?.first() ?: return null
        if (!canPlay) return RideReplayPose(first, 0f)
        if (progress <= 0f) return RideReplayPose(first, legs.first().entryBearing)
        if (progress >= 1f) return RideReplayPose(rides.last().last(), legs.last().bearing)
        val distance = legs.last().endM * progress
        val index = legs.binarySearchBy(distance) { it.endM }
        val leg = legs[if (index >= 0) index else -index - 1]
        val offset = distance - (leg.endM - leg.lengthM)
        val fraction = offset / leg.lengthM
        val lngDelta = ((leg.to.lng - leg.from.lng + 540) % 360) - 180
        val point = GeoPoint(
            leg.from.lat + (leg.to.lat - leg.from.lat) * fraction,
            ((leg.from.lng + lngDelta * fraction + 540) % 360) - 180,
        )
        val turnDistance = minOf(leg.lengthM * 0.2, 20.0)
        val turnProgress = (offset / turnDistance).toFloat().coerceIn(0f, 1f)
        return RideReplayPose(point, VehicleMarkerInterpolator.interpolateBearing(
            leg.entryBearing, leg.bearing, turnProgress,
        ))
    }

    private companion object {
        const val MIN_HEADING_DISTANCE_M = 3.0
    }
}

internal fun rideBearing(from: GeoPoint, to: GeoPoint): Float {
    val startLat = Math.toRadians(from.lat)
    val endLat = Math.toRadians(to.lat)
    val longitudeDelta = Math.toRadians(to.lng - from.lng)
    val east = sin(longitudeDelta) * cos(endLat)
    val north = cos(startLat) * sin(endLat) - sin(startLat) * cos(endLat) * cos(longitudeDelta)
    return ((Math.toDegrees(atan2(east, north)) + 360) % 360).toFloat()
}

internal fun rideReplayDurationMs(distanceM: Double): Int =
    (10_000 + distanceM.coerceIn(0.0, 50_000.0) / 5).roundToInt()
