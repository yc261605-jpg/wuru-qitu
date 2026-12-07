package com.motonav.app.engine.fallback

import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.PolylineDecoder
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.RouteStep
import com.motonav.app.feature.speedcam.GeoMath
import kotlin.math.roundToInt

/**
 * 備案導航路線追蹤器（純 Kotlin，可單元測試）：
 * - 解碼 Google Encoded Polyline
 * - 計算車輛距離路線的橫向偏離距離（> 40m 且連續 ≥ 3 筆、accuracy < 25m 觸發重算）
 * - 推算剩餘距離、剩餘時間與下一個轉彎步驟
 * - M3-T3：支援多停靠點逐 leg 推進（35m 抵達中途點不結束行程，偏航重算僅帶剩餘站點）
 */
class FallbackRouteFollower(
    private val offRouteThresholdM: Double = 40.0,
    private val offRouteRequiredSamples: Int = 3,
    private val maxAccuracyForOffRouteM: Float = 25f,
    private val waypointArrivalThresholdM: Double = 35.0,
) {
    data class FollowUpdate(
        val guidance: GuidanceState,
        val shouldReroute: Boolean,
        val lateralDeviationM: Double,
        val arrivedWaypoint: Destination? = null,
        val remainingWaypoints: List<Destination> = emptyList(),
    )

    private var activeOption: RouteOption? = null
    private var polylinePoints: List<GeoPoint> = emptyList()
    private var legPolylines: Map<Int, List<GeoPoint>> = emptyMap()
    private var legEndPoints: Map<Int, GeoPoint> = emptyMap()
    private var remainingStops: MutableList<Destination> = mutableListOf()
    private var currentLegIndex: Int = 0
    private var currentStepIndex: Int = 0
    private var stepChangedAtMs: Long = 0L
    private var offRouteCount: Int = 0
    private var smoothedSpeedMps: Double? = null

    @Synchronized
    fun setRoute(
        option: RouteOption,
        nowMs: Long = System.currentTimeMillis(),
        waypoints: List<Destination> = emptyList(),
    ) {
        activeOption = option
        polylinePoints = decodePolyline(option.encodedPolyline)
        val stepsByLeg = option.steps.groupBy { it.legIndex }
        legPolylines = stepsByLeg.mapValues { (_, steps) -> buildLegPolyline(steps) }
        legEndPoints = stepsByLeg.mapNotNull { (legIdx, steps) ->
            steps.lastOrNull()?.endPoint?.let { legIdx to it }
        }.toMap()
        remainingStops = waypoints.take(RouteOption.MAX_INTERMEDIATE_WAYPOINTS).toMutableList()
        currentLegIndex = 0
        currentStepIndex = 0
        stepChangedAtMs = nowMs
        offRouteCount = 0
        smoothedSpeedMps = null
    }

    @Synchronized
    fun getRemainingWaypoints(): List<Destination> = remainingStops.toList()

    @Synchronized
    fun clear() {
        activeOption = null
        polylinePoints = emptyList()
        legPolylines = emptyMap()
        legEndPoints = emptyMap()
        remainingStops.clear()
        currentLegIndex = 0
        currentStepIndex = 0
        offRouteCount = 0
        smoothedSpeedMps = null
    }

    @Synchronized
    fun onLocation(
        point: GeoPoint,
        speedMps: Float?,
        accuracyM: Float,
        nowMs: Long = System.currentTimeMillis(),
    ): FollowUpdate? {
        val option = activeOption ?: return null
        val destPoint = polylinePoints.lastOrNull() ?: option.steps.lastOrNull()?.endPoint ?: return null
        val distToDestM = GeoMath.distanceMeters(point, destPoint)

        // M3-T3 / M-2：中途停靠點抵達三者擇一滿足即推進下一 leg：
        // (1) 距停靠點原始座標 ≤ 35 m；
        // (2) 距當前 leg 最後一個 step 的道路 endPoint ≤ 35 m（解決大型賣場等 POI 離道路 > 35 m）；
        // (3) 已明顯駛入下一 leg 的折線（距下一 leg < 25 m 且距當前 leg > 45 m）。
        var arrivedWaypoint: Destination? = null
        if (remainingStops.isNotEmpty()) {
            val nextStop = remainingStops.first()
            val nearOriginalStop = GeoMath.distanceMeters(point, nextStop.point) <= waypointArrivalThresholdM
            val currentLegEnd = legEndPoints[currentLegIndex]
            val nearCurrentLegRoadEnd = currentLegEnd != null &&
                GeoMath.distanceMeters(point, currentLegEnd) <= waypointArrivalThresholdM
            val currentLegPoly = legPolylines[currentLegIndex].orEmpty()
            val nextLegPoly = legPolylines[currentLegIndex + 1].orEmpty()
            val enteredNextLeg = currentLegPoly.isNotEmpty() &&
                nextLegPoly.isNotEmpty() &&
                minDistanceToPolylineMeters(point, nextLegPoly) < NEXT_LEG_ENTER_DISTANCE_M &&
                minDistanceToPolylineMeters(point, currentLegPoly) > CURRENT_LEG_LEAVE_DISTANCE_M

            if (nearOriginalStop || nearCurrentLegRoadEnd || enteredNextLeg) {
                arrivedWaypoint = remainingStops.removeAt(0)
                currentLegIndex++
                offRouteCount = 0
                val nextLegStepIdx = option.steps.indexOfFirst { it.legIndex >= currentLegIndex }
                if (nextLegStepIdx > currentStepIndex) {
                    currentStepIndex = nextLegStepIdx
                    stepChangedAtMs = nowMs
                }
            }
        }

        // 僅當全部中途停靠點皆已抵達，且距最終目的地 ≤ 30 m 才進入 ARRIVED
        if (remainingStops.isEmpty() && distToDestM <= 30.0) {
            return FollowUpdate(
                guidance = GuidanceState(
                    maneuver = Maneuver.DESTINATION,
                    roadName = "已抵達目的地",
                    instruction = "已抵達目的地",
                    distanceToStepM = 0,
                    remainingDistanceM = 0,
                    remainingTimeSec = 0,
                    etaEpochMs = nowMs,
                    phase = GuidanceState.Phase.ARRIVED,
                    stepIndex = option.steps.lastIndex.coerceAtLeast(0),
                    stepChangedAtMs = stepChangedAtMs,
                    estimatedTimeToTurnSec = 0,
                    waypointArrivedName = null,
                    remainingWaypointCount = 0,
                ),
                shouldReroute = false,
                lateralDeviationM = 0.0,
                arrivedWaypoint = arrivedWaypoint,
                remainingWaypoints = emptyList(),
            )
        }

        // B8：計算點到折線「線段」的垂直最短距離，避免長直線頂點間距大時誤判偏航
        val minDeviationM = minDistanceToPolylineMeters(point, polylinePoints)

        if (accuracyM <= maxAccuracyForOffRouteM && minDeviationM > offRouteThresholdM) {
            offRouteCount++
        } else {
            offRouteCount = 0
        }
        val shouldReroute = offRouteCount >= offRouteRequiredSamples
        if (shouldReroute) {
            offRouteCount = 0
        }

        // 推進 step（m12：除 25 m 內抵達終點外，也支援沿線投影進度防錯過換段而卡住；有未達中途點時不跨進下一 leg）
        val steps = option.steps
        if (steps.isNotEmpty()) {
            while (currentStepIndex < steps.lastIndex) {
                val cur = steps[currentStepIndex]
                val next = steps[currentStepIndex + 1]
                if (remainingStops.isNotEmpty() && next.legIndex > currentLegIndex) {
                    break
                }
                val distToCurEnd = GeoMath.distanceMeters(point, cur.endPoint)
                if (distToCurEnd <= 25.0) {
                    currentStepIndex++
                    stepChangedAtMs = nowMs
                    continue
                }
                val (curSegDist, curProjT) = GeoMath.pointToSegmentProjection(point, cur.startPoint, cur.endPoint)
                val (nextSegDist, _) = GeoMath.pointToSegmentProjection(point, next.startPoint, next.endPoint)
                if (curProjT >= 0.85 && nextSegDist + 5.0 < curSegDist) {
                    currentStepIndex++
                    stepChangedAtMs = nowMs
                } else {
                    break
                }
            }
        }

        val currentStep = steps.getOrNull(currentStepIndex)
        val nextStep = steps.getOrNull(currentStepIndex + 1)
        val distToStepM = if (currentStep != null) {
            GeoMath.distanceMeters(point, currentStep.endPoint).roundToInt()
        } else if (remainingStops.isNotEmpty()) {
            GeoMath.distanceMeters(point, remainingStops.first().point).roundToInt()
        } else {
            distToDestM.roundToInt()
        }

        // B7 / M3-T3：若當前為該 leg 最後一段且仍有待達中途停靠點，顯示前往該停靠點；否則正常配對下一轉彎或最終目的地
        val upcomingManeuver: Maneuver
        val upcomingInstruction: String
        val upcomingRoadName: String?
        val atEndOfIntermediateLeg = remainingStops.isNotEmpty() &&
            (nextStep == null || nextStep.legIndex > currentLegIndex)

        if (steps.isEmpty()) {
            upcomingManeuver = Maneuver.STRAIGHT
            upcomingInstruction = if (remainingStops.isNotEmpty()) {
                "前往停靠點 ${remainingStops.first().name}"
            } else {
                "沿機車路線前進"
            }
            upcomingRoadName = option.label
        } else if (atEndOfIntermediateLeg) {
            val stop = remainingStops.first()
            upcomingManeuver = Maneuver.DESTINATION
            upcomingInstruction = "前方抵達停靠點 ${stop.name}"
            upcomingRoadName = stop.name
        } else if (nextStep != null) {
            upcomingManeuver = nextStep.maneuver
            upcomingInstruction = nextStep.instruction
            upcomingRoadName = nextStep.roadName ?: currentStep?.roadName ?: option.label
        } else {
            upcomingManeuver = Maneuver.DESTINATION
            upcomingInstruction = "前方抵達目的地"
            upcomingRoadName = currentStep?.roadName ?: option.label
        }

        val remainingDistM = if (steps.isNotEmpty()) {
            val tailDist = steps.drop(currentStepIndex + 1).sumOf { it.distanceM }
            (distToStepM + tailDist).coerceAtLeast(distToDestM.roundToInt())
        } else {
            distToDestM.roundToInt()
        }

        // m12：使用指數移動平均（EMA）平滑速度估算 ETA，避免單筆瞬時速度跳動
        val rawSpeed = speedMps?.toDouble()?.takeIf { !it.isNaN() && it > 0.5 }
        if (rawSpeed != null) {
            val prev = smoothedSpeedMps
            smoothedSpeedMps = if (prev == null) rawSpeed else prev * 0.7 + rawSpeed * 0.3
        }
        val effectiveSpeedMps = (smoothedSpeedMps ?: rawSpeed ?: 0.0).coerceAtLeast(8.3) // 至少 30 km/h 估算 ETA
        val remainingSec = (remainingDistM / effectiveSpeedMps).roundToInt()
        val timeToTurnSec = (distToStepM / effectiveSpeedMps).roundToInt()

        return FollowUpdate(
            guidance = GuidanceState(
                maneuver = upcomingManeuver,
                roadName = upcomingRoadName,
                instruction = upcomingInstruction,
                distanceToStepM = distToStepM,
                remainingDistanceM = remainingDistM,
                remainingTimeSec = remainingSec,
                etaEpochMs = nowMs + remainingSec * 1000L,
                phase = if (shouldReroute) GuidanceState.Phase.REROUTING else GuidanceState.Phase.ENROUTE,
                stepIndex = currentStepIndex,
                stepChangedAtMs = stepChangedAtMs,
                estimatedTimeToTurnSec = timeToTurnSec,
                waypointArrivedName = arrivedWaypoint?.name,
                remainingWaypointCount = remainingStops.size,
            ),
            shouldReroute = shouldReroute,
            lateralDeviationM = minDeviationM,
            arrivedWaypoint = arrivedWaypoint,
            remainingWaypoints = remainingStops.toList(),
        )
    }

    internal fun minDistanceToPolylineMeters(point: GeoPoint, polyline: List<GeoPoint>): Double {
        if (polyline.isEmpty()) return 0.0
        if (polyline.size == 1) return GeoMath.distanceMeters(point, polyline[0])
        var best = Double.POSITIVE_INFINITY
        for (i in 0 until polyline.lastIndex) {
            val d = GeoMath.distancePointToSegmentMeters(point, polyline[i], polyline[i + 1])
            if (d < best) best = d
        }
        return best
    }

    private fun buildLegPolyline(steps: List<RouteStep>): List<GeoPoint> {
        if (steps.isEmpty()) return emptyList()
        return buildList(steps.size + 1) {
            steps.forEachIndexed { idx, step ->
                if (idx == 0) add(step.startPoint)
                add(step.endPoint)
            }
        }
    }

    companion object {
        private const val NEXT_LEG_ENTER_DISTANCE_M: Double = 25.0
        private const val CURRENT_LEG_LEAVE_DISTANCE_M: Double = 45.0

        fun decodePolyline(encoded: String): List<GeoPoint> = PolylineDecoder.decode(encoded)
    }
}
