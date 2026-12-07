package com.motonav.app.car

import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver as CarManeuver
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import java.util.TimeZone

object CarManeuverMapper {

    fun toCarManeuver(
        maneuver: Maneuver,
        roundaboutExitNumber: Int? = null,
    ): CarManeuver {
        // B3：Car App Library 要求 TYPE_ROUNDABOUT_ENTER_AND_EXIT_* 必設 exitNumber >= 1；
        // 無出口編號時改用 TYPE_ROUNDABOUT_ENTER_CCW，確保遇圓環不閃退。
        if (maneuver == Maneuver.ROUNDABOUT) {
            return if (roundaboutExitNumber != null && roundaboutExitNumber >= 1) {
                CarManeuver.Builder(CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW)
                    .setRoundaboutExitNumber(roundaboutExitNumber)
                    .build()
            } else {
                CarManeuver.Builder(CarManeuver.TYPE_ROUNDABOUT_ENTER_CCW).build()
            }
        }

        val type = when (maneuver) {
            Maneuver.STRAIGHT -> CarManeuver.TYPE_STRAIGHT
            Maneuver.TURN_LEFT -> CarManeuver.TYPE_TURN_NORMAL_LEFT
            Maneuver.TURN_RIGHT -> CarManeuver.TYPE_TURN_NORMAL_RIGHT
            Maneuver.SLIGHT_LEFT -> CarManeuver.TYPE_TURN_SLIGHT_LEFT
            Maneuver.SLIGHT_RIGHT -> CarManeuver.TYPE_TURN_SLIGHT_RIGHT
            Maneuver.SHARP_LEFT -> CarManeuver.TYPE_TURN_SHARP_LEFT
            Maneuver.SHARP_RIGHT -> CarManeuver.TYPE_TURN_SHARP_RIGHT
            Maneuver.U_TURN_LEFT -> CarManeuver.TYPE_U_TURN_LEFT
            Maneuver.U_TURN_RIGHT -> CarManeuver.TYPE_U_TURN_RIGHT
            Maneuver.ROUNDABOUT -> CarManeuver.TYPE_ROUNDABOUT_ENTER_CCW
            Maneuver.MERGE -> CarManeuver.TYPE_MERGE_SIDE_UNSPECIFIED
            Maneuver.FORK_LEFT -> CarManeuver.TYPE_FORK_LEFT
            Maneuver.FORK_RIGHT -> CarManeuver.TYPE_FORK_RIGHT
            Maneuver.DESTINATION -> CarManeuver.TYPE_DESTINATION
            Maneuver.UNKNOWN -> CarManeuver.TYPE_UNKNOWN
        }
        return CarManeuver.Builder(type).build()
    }

    fun toCarDistance(distanceMeters: Int): Distance {
        val clamped = distanceMeters.coerceAtLeast(0)
        return if (clamped >= 1000) {
            Distance.create(clamped / 1000.0, Distance.UNIT_KILOMETERS_P1)
        } else {
            Distance.create(clamped.toDouble(), Distance.UNIT_METERS)
        }
    }

    fun toRoutingInfo(guidance: GuidanceState): RoutingInfo {
        if (guidance.phase == GuidanceState.Phase.REROUTING) {
            return RoutingInfo.Builder()
                .setLoading(true)
                .build()
        }
        val cue = guidance.instruction?.takeIf { it.isNotBlank() }
            ?: guidance.roadName?.takeIf { it.isNotBlank() }
            ?: "依機車路線行駛"
        val step = Step.Builder(cue)
            .setManeuver(toCarManeuver(guidance.maneuver, guidance.roundaboutExitNumber))
            .apply {
                guidance.roadName?.takeIf { it.isNotBlank() }?.let { setRoad(it) }
            }
            .build()
        return RoutingInfo.Builder()
            .setCurrentStep(step, toCarDistance(guidance.distanceToStepM))
            .build()
    }

    fun toTravelEstimate(guidance: GuidanceState): TravelEstimate {
        val arrival = DateTimeWithZone.create(
            guidance.etaEpochMs,
            TimeZone.getTimeZone("Asia/Taipei"),
        )
        return TravelEstimate.Builder(
            toCarDistance(guidance.remainingDistanceM),
            arrival,
        )
            .setRemainingTimeSeconds(guidance.remainingTimeSec.toLong().coerceAtLeast(0L))
            .build()
    }
}
