package com.motonav.app.core.model

data class GeoPoint(
    val lat: Double,
    val lng: Double,
)

data class GeoFix(
    val point: GeoPoint,
    val bearingDeg: Float?,
    val speedMps: Float?,
    val accuracyM: Float,
    val timeMs: Long,
    val roadSnapped: Boolean = false,
) {
    val speedKmh: Float?
        get() = speedMps?.let { it * 3.6f }
}

data class Destination(
    val name: String,
    val point: GeoPoint,
    val placeId: String? = null,
    val address: String? = null,
    val attributions: List<PlaceAttribution> = emptyList(),
)

data class PlaceAttribution(val provider: String, val uri: String?)

data class RouteStep(
    val maneuver: Maneuver,
    val instruction: String,
    val roadName: String?,
    val distanceM: Int,
    val startPoint: GeoPoint,
    val endPoint: GeoPoint,
    val encodedPolyline: String? = null,
    val legIndex: Int = 0,
)

data class RouteLegSummary(
    val legIndex: Int,
    val distanceM: Int,
    val durationSec: Int,
)

data class RouteOption(
    val id: String,
    val distanceM: Int,
    val durationSec: Int,
    val encodedPolyline: String,
    val label: String? = null,
    val warnings: List<String> = emptyList(),
    val engineToken: String? = null,
    val steps: List<RouteStep> = emptyList(),
    val travelMode: String = "TWO_WHEELER",
    val avoidHighwaysApplied: Boolean = true,
    val description: String? = null,
    val highwayHints: List<String> = emptyList(),
    val legSummaries: List<RouteLegSummary> = emptyList(),
) {
    companion object {
        const val MAX_INTERMEDIATE_WAYPOINTS: Int = 5
    }
}

enum class Maneuver {
    STRAIGHT,
    TURN_LEFT,
    TURN_RIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    SHARP_LEFT,
    SHARP_RIGHT,
    U_TURN_LEFT,
    U_TURN_RIGHT,
    ROUNDABOUT,
    MERGE,
    FORK_LEFT,
    FORK_RIGHT,
    DESTINATION,
    UNKNOWN,
}

data class GuidanceState(
    val maneuver: Maneuver,
    val roadName: String?,
    val instruction: String? = null,
    val distanceToStepM: Int,
    val remainingDistanceM: Int,
    val remainingTimeSec: Int,
    val etaEpochMs: Long,
    val phase: Phase,
    val stepIndex: Int = 0,
    val stepChangedAtMs: Long = 0L,
    val estimatedTimeToTurnSec: Int? = null,
    val roundaboutExitNumber: Int? = null,
    val hasStepInfo: Boolean = true,
    val rerouteNotice: String? = null,
    val waypointArrivedName: String? = null,
    val remainingWaypointCount: Int = 0,
) {
    enum class Phase {
        ENROUTE,
        REROUTING,
        ARRIVED,
    }
}
