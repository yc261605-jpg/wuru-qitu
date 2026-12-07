package com.motonav.app.engine.navsdk

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.google.android.libraries.mapsplatform.turnbyturn.TurnByTurnManager
import com.google.android.libraries.mapsplatform.turnbyturn.model.Maneuver as NavSdkManeuver
import com.google.android.libraries.mapsplatform.turnbyturn.model.NavInfo
import com.google.android.libraries.mapsplatform.turnbyturn.model.NavState
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 將 Navigation SDK TurnByTurnManager 送來的真實 NavInfo / StepInfo 轉為領域層 GuidanceState（B9）。
 * 純 Kotlin 映射邏輯可供 JVM 單元測試直接驗證。
 */
object NavsdkManeuverMapper {

    fun mapManeuver(sdkManeuver: Int): Maneuver = when (sdkManeuver) {
        NavSdkManeuver.STRAIGHT,
        NavSdkManeuver.DEPART,
        NavSdkManeuver.NAME_CHANGE,
        -> Maneuver.STRAIGHT

        NavSdkManeuver.TURN_LEFT,
        NavSdkManeuver.ON_RAMP_LEFT,
        NavSdkManeuver.OFF_RAMP_LEFT,
        -> Maneuver.TURN_LEFT

        NavSdkManeuver.TURN_RIGHT,
        NavSdkManeuver.ON_RAMP_RIGHT,
        NavSdkManeuver.OFF_RAMP_RIGHT,
        -> Maneuver.TURN_RIGHT

        NavSdkManeuver.TURN_SLIGHT_LEFT,
        NavSdkManeuver.TURN_KEEP_LEFT,
        NavSdkManeuver.ON_RAMP_SLIGHT_LEFT,
        NavSdkManeuver.ON_RAMP_KEEP_LEFT,
        NavSdkManeuver.OFF_RAMP_SLIGHT_LEFT,
        NavSdkManeuver.OFF_RAMP_KEEP_LEFT,
        -> Maneuver.SLIGHT_LEFT

        NavSdkManeuver.TURN_SLIGHT_RIGHT,
        NavSdkManeuver.TURN_KEEP_RIGHT,
        NavSdkManeuver.ON_RAMP_SLIGHT_RIGHT,
        NavSdkManeuver.ON_RAMP_KEEP_RIGHT,
        NavSdkManeuver.OFF_RAMP_SLIGHT_RIGHT,
        NavSdkManeuver.OFF_RAMP_KEEP_RIGHT,
        -> Maneuver.SLIGHT_RIGHT

        NavSdkManeuver.TURN_SHARP_LEFT,
        NavSdkManeuver.ON_RAMP_SHARP_LEFT,
        NavSdkManeuver.OFF_RAMP_SHARP_LEFT,
        -> Maneuver.SHARP_LEFT

        NavSdkManeuver.TURN_SHARP_RIGHT,
        NavSdkManeuver.ON_RAMP_SHARP_RIGHT,
        NavSdkManeuver.OFF_RAMP_SHARP_RIGHT,
        -> Maneuver.SHARP_RIGHT

        NavSdkManeuver.TURN_U_TURN_COUNTERCLOCKWISE,
        NavSdkManeuver.ON_RAMP_U_TURN_COUNTERCLOCKWISE,
        NavSdkManeuver.OFF_RAMP_U_TURN_COUNTERCLOCKWISE,
        -> Maneuver.U_TURN_LEFT

        NavSdkManeuver.TURN_U_TURN_CLOCKWISE,
        NavSdkManeuver.ON_RAMP_U_TURN_CLOCKWISE,
        NavSdkManeuver.OFF_RAMP_U_TURN_CLOCKWISE,
        -> Maneuver.U_TURN_RIGHT

        NavSdkManeuver.MERGE_UNSPECIFIED,
        NavSdkManeuver.MERGE_LEFT,
        NavSdkManeuver.MERGE_RIGHT,
        NavSdkManeuver.ON_RAMP_UNSPECIFIED,
        NavSdkManeuver.OFF_RAMP_UNSPECIFIED,
        -> Maneuver.MERGE

        NavSdkManeuver.FORK_LEFT -> Maneuver.FORK_LEFT
        NavSdkManeuver.FORK_RIGHT -> Maneuver.FORK_RIGHT

        NavSdkManeuver.ROUNDABOUT_CLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_COUNTERCLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_STRAIGHT_CLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_STRAIGHT_COUNTERCLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_LEFT_CLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_LEFT_COUNTERCLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_RIGHT_CLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_RIGHT_COUNTERCLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_SLIGHT_LEFT_CLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_SLIGHT_LEFT_COUNTERCLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_SLIGHT_RIGHT_CLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_SLIGHT_RIGHT_COUNTERCLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_SHARP_LEFT_CLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_SHARP_LEFT_COUNTERCLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_SHARP_RIGHT_CLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_SHARP_RIGHT_COUNTERCLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_U_TURN_CLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_U_TURN_COUNTERCLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_EXIT_CLOCKWISE,
        NavSdkManeuver.ROUNDABOUT_EXIT_COUNTERCLOCKWISE,
        -> Maneuver.ROUNDABOUT

        NavSdkManeuver.DESTINATION,
        NavSdkManeuver.DESTINATION_LEFT,
        NavSdkManeuver.DESTINATION_RIGHT,
        -> Maneuver.DESTINATION

        else -> Maneuver.UNKNOWN
    }

    fun toGuidanceState(
        navInfo: NavInfo,
        previousStepNumber: Int?,
        previousStepChangedAtMs: Long,
        fallbackDestName: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): GuidanceState? {
        val navState = navInfo.navState
        if (navState == NavState.STOPPED) return null

        val phase = when (navState) {
            NavState.REROUTING -> GuidanceState.Phase.REROUTING
            NavState.ENROUTE -> GuidanceState.Phase.ENROUTE
            else -> GuidanceState.Phase.ENROUTE
        }

        val step = navInfo.currentStep
        val remainDistM = (navInfo.distanceToFinalDestinationMeters ?: navInfo.distanceToDestinationMeters ?: 0)
            .coerceAtLeast(0)
        val remainTimeSec = (navInfo.timeToFinalDestinationSeconds ?: navInfo.timeToDestinationSeconds ?: 0)
            .coerceAtLeast(0)

        if (step == null) {
            return GuidanceState(
                maneuver = Maneuver.UNKNOWN,
                roadName = fallbackDestName,
                instruction = null,
                distanceToStepM = 0,
                remainingDistanceM = remainDistM,
                remainingTimeSec = remainTimeSec,
                etaEpochMs = nowMs + remainTimeSec * 1000L,
                phase = phase,
                stepIndex = previousStepNumber ?: 0,
                stepChangedAtMs = previousStepChangedAtMs,
                estimatedTimeToTurnSec = null,
                hasStepInfo = false,
            )
        }

        val stepNum = step.stepNumber ?: (previousStepNumber ?: 0)
        val stepChangedAt = if (previousStepNumber == null || previousStepNumber != stepNum) {
            nowMs
        } else {
            previousStepChangedAtMs
        }

        val distToStepM = (navInfo.distanceToCurrentStepMeters ?: remainDistM).coerceAtLeast(0)
        val timeToStepSec = navInfo.timeToCurrentStepSeconds?.coerceAtLeast(0)
        val roadName = step.simpleRoadName?.takeIf { it.isNotBlank() }
            ?: step.fullRoadName?.takeIf { it.isNotBlank() }
            ?: fallbackDestName
        val instruction = step.fullInstructionText?.takeIf { it.isNotBlank() } ?: roadName
        val exitNumber = step.roundaboutTurnNumber?.takeIf { it >= 1 }

        return GuidanceState(
            maneuver = mapManeuver(step.maneuver),
            roadName = roadName,
            instruction = instruction,
            distanceToStepM = distToStepM,
            remainingDistanceM = remainDistM,
            remainingTimeSec = remainTimeSec,
            etaEpochMs = nowMs + remainTimeSec * 1000L,
            phase = phase,
            stepIndex = stepNum,
            stepChangedAtMs = stepChangedAt,
            estimatedTimeToTurnSec = timeToStepSec,
            roundaboutExitNumber = exitNumber,
            hasStepInfo = true,
        )
    }
}

internal object NavsdkNavInfoBus {
    private val listeners = CopyOnWriteArraySet<(NavInfo) -> Unit>()

    fun register(listener: (NavInfo) -> Unit) {
        listeners.add(listener)
    }

    fun unregister(listener: (NavInfo) -> Unit) {
        listeners.remove(listener)
    }

    fun dispatch(navInfo: NavInfo) {
        listeners.forEach { listener ->
            runCatching { listener(navInfo) }
        }
    }
}

/**
 * 接收 Google Navigation SDK 推送之 Turn-by-Turn NavInfo 的本地 Service（B9）。
 */
class NavsdkTurnByTurnService : Service() {

    private lateinit var incomingMessenger: Messenger
    private val turnByTurnManager: TurnByTurnManager by lazy { TurnByTurnManager.createInstance() }

    private inner class IncomingNavInfoHandler : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what == TurnByTurnManager.MSG_NAV_INFO) {
                val navInfo = runCatching {
                    turnByTurnManager.readNavInfoFromBundle(msg.data)
                }.getOrNull()
                if (navInfo != null) {
                    NavsdkNavInfoBus.dispatch(navInfo)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        incomingMessenger = Messenger(IncomingNavInfoHandler())
    }

    override fun onBind(intent: Intent?): IBinder = incomingMessenger.binder
}
