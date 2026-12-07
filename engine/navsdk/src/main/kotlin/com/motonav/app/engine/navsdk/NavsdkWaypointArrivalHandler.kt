package com.motonav.app.engine.navsdk

import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import java.util.concurrent.atomic.AtomicLong

/**
 * M3-T3：Navigation SDK 多停靠點抵達協調器（純 Kotlin，便於 JVM 單元測試）：
 * - `isFinalDestination == false`：不結束行程、移除該站、更新 `waypointArrivedName`，並排程 3 秒自動續行
 * - 3 秒內可透過 [continueNow] 提前續行，取消倒數且保證同一站只呼叫一次 [onContinueToNextDestination]
 * - `isFinalDestination == true`：取消殘留倒數、清空剩餘站點，回傳最終 `ARRIVED` 狀態
 */
internal class NavsdkWaypointArrivalHandler(
    private val scheduleDelayed: (delayMs: Long, action: () -> Unit) -> CancellableHandle,
    private val onContinueToNextDestination: () -> Unit,
    private val onStateChanged: (remainingStops: List<Destination>, arrivedStopName: String?) -> Unit,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val autoContinueDelayMs: Long = AUTO_CONTINUE_DELAY_MS,
) {
    fun interface CancellableHandle {
        fun cancel()
    }

    sealed interface ArrivalOutcome {
        data class IntermediateStop(
            val stopName: String,
            val remainingStops: List<Destination>,
        ) : ArrivalOutcome

        data class FinalDestination(
            val guidance: GuidanceState,
        ) : ArrivalOutcome
    }

    private val lock = Any()
    private val generation = AtomicLong(0L)
    private var remainingStops: MutableList<Destination> = mutableListOf()
    private var pendingContinueHandle: CancellableHandle? = null
    private var pendingContinueGen: Long? = null
    /** m-5：記錄最近一次已處理抵達的中途站名稱，避免同一站重複觸發抵達時誤刪下一站 */
    private var lastArrivedStopTitle: String? = null

    @Volatile
    var activeArrivedStopName: String? = null
        private set

    fun setStops(stops: List<Destination>) {
        val snapshot: List<Destination>
        synchronized(lock) {
            cancelPendingLocked()
            remainingStops = stops.toMutableList()
            activeArrivedStopName = null
            lastArrivedStopTitle = null
            snapshot = remainingStops.toList()
        }
        onStateChanged(snapshot, null)
    }

    fun getRemainingStops(): List<Destination> = synchronized(lock) { remainingStops.toList() }

    fun onArrival(
        isFinalDestination: Boolean,
        waypointTitle: String?,
        finalDestName: String?,
    ): ArrivalOutcome {
        if (isFinalDestination) {
            synchronized(lock) {
                cancelPendingLocked()
                remainingStops.clear()
                activeArrivedStopName = null
                lastArrivedStopTitle = null
            }
            onStateChanged(emptyList(), null)
            val now = nowProvider()
            return ArrivalOutcome.FinalDestination(
                guidance = GuidanceState(
                    maneuver = Maneuver.DESTINATION,
                    roadName = finalDestName ?: "目的地",
                    instruction = "已抵達目的地",
                    distanceToStepM = 0,
                    remainingDistanceM = 0,
                    remainingTimeSec = 0,
                    etaEpochMs = now,
                    phase = GuidanceState.Phase.ARRIVED,
                    hasStepInfo = true,
                    waypointArrivedName = null,
                    remainingWaypointCount = 0,
                ),
            )
        }

        val resolvedName: String
        val snapshot: List<Destination>
        var duplicated = false
        synchronized(lock) {
            val trimmedTitle = waypointTitle?.trim()?.takeIf { it.isNotEmpty() }
            // m-5：(1) 3 秒自動續行尚未完成前不可再次 pop 下一站或重排倒數
            if (pendingContinueGen != null) {
                duplicated = true
                resolvedName = activeArrivedStopName ?: trimmedTitle ?: lastArrivedStopTitle ?: "停靠點"
                snapshot = remainingStops.toList()
            } else if (
                trimmedTitle != null &&
                trimmedTitle == lastArrivedStopTitle &&
                remainingStops.none { it.name == trimmedTitle }
            ) {
                // m-5：(2) 同一站重複觸發抵達事件（該站已移除）時不可 fallback 誤刪下一站
                duplicated = true
                resolvedName = trimmedTitle
                snapshot = remainingStops.toList()
            } else {
                cancelPendingLocked()
                val popped = popMatchedStopLocked(trimmedTitle)
                resolvedName = trimmedTitle
                    ?: popped?.name
                    ?: "停靠點"
                lastArrivedStopTitle = popped?.name ?: trimmedTitle
                activeArrivedStopName = resolvedName
                snapshot = remainingStops.toList()
                val myGen = generation.incrementAndGet()
                pendingContinueGen = myGen
                pendingContinueHandle = scheduleDelayed(autoContinueDelayMs) {
                    executeContinueIfCurrent(myGen)
                }
            }
        }
        if (!duplicated) {
            onStateChanged(snapshot, resolvedName)
        }
        return ArrivalOutcome.IntermediateStop(
            stopName = resolvedName,
            remainingStops = snapshot,
        )
    }

    /** 使用者點擊「立即前往」提前續行下一站；若無待續行站點則為 no-op。 */
    fun continueNow(): Boolean {
        val targetGen = synchronized(lock) { pendingContinueGen } ?: return false
        return executeContinueIfCurrent(targetGen)
    }

    fun reset() {
        synchronized(lock) {
            cancelPendingLocked()
            remainingStops.clear()
            activeArrivedStopName = null
            lastArrivedStopTitle = null
        }
        onStateChanged(emptyList(), null)
    }

    private fun executeContinueIfCurrent(expectedGen: Long): Boolean {
        val snapshot: List<Destination>
        synchronized(lock) {
            if (pendingContinueGen != expectedGen) return false
            cancelPendingLocked()
            activeArrivedStopName = null
            snapshot = remainingStops.toList()
        }
        onStateChanged(snapshot, null)
        onContinueToNextDestination()
        return true
    }

    private fun popMatchedStopLocked(waypointTitle: String?): Destination? {
        if (remainingStops.isEmpty()) return null
        val trimmed = waypointTitle?.trim()
        if (!trimmed.isNullOrEmpty()) {
            val matchedIdx = remainingStops.indexOfFirst { it.name == trimmed }
            if (matchedIdx >= 0) {
                return remainingStops.removeAt(matchedIdx)
            }
        }
        return remainingStops.removeAt(0)
    }

    private fun cancelPendingLocked() {
        pendingContinueHandle?.cancel()
        pendingContinueHandle = null
        pendingContinueGen = null
    }

    companion object {
        const val AUTO_CONTINUE_DELAY_MS: Long = 3_000L
    }
}
