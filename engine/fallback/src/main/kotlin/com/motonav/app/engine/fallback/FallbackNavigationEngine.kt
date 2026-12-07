package com.motonav.app.engine.fallback

import android.app.Activity
import com.motonav.app.core.data.network.QuotaDeniedException
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.navapi.DiagnosticStatus
import com.motonav.app.core.navapi.DiagnosticStepResult
import com.motonav.app.core.navapi.EngineCapabilities
import com.motonav.app.core.navapi.EngineError
import com.motonav.app.core.navapi.EngineState
import com.motonav.app.core.navapi.FreshOrigin
import com.motonav.app.core.navapi.LocationProvider
import com.motonav.app.core.navapi.CameraRouteState
import com.motonav.app.core.navapi.NavigationEngine
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.feature.speedcam.SpeechArbiter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 備案導航引擎（Routes API TWO_WHEELER + Maps SDK + 自建 RouteFollower + QuotaGuard 冷卻重算）。
 */
class FallbackNavigationEngine(
    private val isApiKeyConfigured: Boolean,
    private val routePlanner: RoutePlanner,
    private val locationProvider: LocationProvider,
    private val quotaGuard: QuotaGuard,
    private val speechArbiter: SpeechArbiter,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : NavigationEngine {

    override val capabilities: EngineCapabilities = EngineCapabilities(
        flavorName = "fallback",
        speaksGuidance = false,
        providesRoadSnappedLocation = false,
        hasBuiltInPhoneUi = false,
    )

    private val scope: CoroutineScope = scope
    private val follower = FallbackRouteFollower()

    private val _state = MutableStateFlow<EngineState>(EngineState.Uninitialized)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private val _guidance = MutableStateFlow<GuidanceState?>(null)
    override val guidance: StateFlow<GuidanceState?> = _guidance.asStateFlow()

    private val _cameraRouteState = MutableStateFlow(CameraRouteState())
    override val cameraRouteState = _cameraRouteState.asStateFlow()
    private val _activeRoutePolyline = MutableStateFlow<List<GeoPoint>>(emptyList())
    override val activeRoutePolyline: StateFlow<List<GeoPoint>> = _activeRoutePolyline.asStateFlow()

    private val _remainingWaypoints = MutableStateFlow<List<Destination>>(emptyList())
    override val remainingWaypoints: StateFlow<List<Destination>> = _remainingWaypoints.asStateFlow()

    private var followJob: Job? = null
    private var rerouteJob: Job? = null
    private var waypointBannerJob: Job? = null
    private val rerouteInFlight = AtomicBoolean(false)
    /** m-2：遞增行程代號，避免停止或切換行程後，非同步算路／偏航重算回呼讓舊行程復活 */
    private val tripGeneration = AtomicLong(0L)

    private var activeDest: Destination? = null

    @Volatile
    private var activeWaypointArrivedName: String? = null

    /** NB1：僅記錄來自 locationProvider 的真實定位（絕不含模擬座標），算路起點須再經 30 秒新鮮度檢查 */
    @Volatile
    private var lastRealFix: GeoFix? = null
    private var backOnRouteSamples = 0

    @Volatile
    private var voiceEnabled: Boolean = true
    private var simulationEnabled: Boolean = false

    // M5 / m13：300m / 100m / 30m 分段語音播報狀態
    private var lastSpokenStepIndex: Int = -1
    private val announcedDistanceBuckets = HashSet<Int>()
    private var arrivedAnnounced: Boolean = false
    private var lastRerouteDeniedNoticeAtMs: Long = 0L

    override fun areTermsAccepted(): Boolean = true

    override suspend fun initialize(activity: Activity): EngineState = ensureInitializedForCar()

    override suspend fun ensureInitializedForCar(): EngineState {
        if (!isApiKeyConfigured) {
            val failed = EngineState.Failed(
                reason = EngineError.API_KEY_MISSING,
                detail = "尚未於 local.properties 設定 MAPS_API_KEY（備案引擎需要 Routes API 與 Maps SDK Key）",
            )
            _state.value = failed
            return failed
        }
        if (_state.value !is EngineState.Guiding) {
            _state.value = EngineState.Ready
        }
        return _state.value
    }

    /** NB1：優先取未過期（≤ 30 秒）的真實定位，否則呼叫單次即時定位（10 秒逾時）；取不到回 null */
    private suspend fun resolveOriginFix(): GeoFix? =
        FreshOrigin.resolve(
            cachedRealFix = lastRealFix,
            nowMs = nowProvider,
            provider = locationProvider,
        )?.also { lastRealFix = it }

    override suspend fun probeTwoWheelerRoute(dest: Destination): DiagnosticStepResult {
        if (!isApiKeyConfigured) {
            return DiagnosticStepResult(
                title = "TWO_WHEELER 路線算路（Routes API）",
                status = DiagnosticStatus.FAIL,
                detail = "尚未設定 MAPS_API_KEY，略過遠端算路",
            )
        }
        val origin = resolveOriginFix()?.point
            ?: return DiagnosticStepResult(
                title = "TWO_WHEELER 路線算路（Routes API）",
                status = DiagnosticStatus.WARN,
                detail = FreshOrigin.ERROR_NO_FIX,
            )
        val res = routePlanner.preview(origin, dest, maxOptions = 1)
        return res.fold(
            onSuccess = { list ->
                val first = list.first()
                DiagnosticStepResult(
                    title = "TWO_WHEELER 路線算路（Routes API）",
                    status = DiagnosticStatus.PASS,
                    detail = "OK：${first.distanceM} m / ${first.durationSec / 60} 分（共 ${list.size} 條）",
                )
            },
            onFailure = { err ->
                DiagnosticStepResult(
                    title = "TWO_WHEELER 路線算路（Routes API）",
                    status = DiagnosticStatus.FAIL,
                    detail = err.message ?: "算路失敗",
                )
            },
        )
    }

    override suspend fun startGuidance(dest: Destination, option: RouteOption?): Result<Unit> =
        startGuidance(dest = dest, waypoints = emptyList(), option = option)

    override suspend fun startGuidance(
        dest: Destination,
        waypoints: List<Destination>,
        option: RouteOption?,
    ): Result<Unit> {
        if (!isApiKeyConfigured && option == null) {
            return Result.failure(IllegalStateException("尚未設定 MAPS_API_KEY，無法呼叫 Routes API 規劃路線"))
        }
        val myGen = tripGeneration.incrementAndGet()
        quotaGuard.resetTripState()
        val stops = waypoints.take(RouteOption.MAX_INTERMEDIATE_WAYPOINTS)
        val chosen = option ?: run {
            val origin = resolveOriginFix()?.point
                ?: return Result.failure(IllegalStateException(FreshOrigin.ERROR_NO_FIX))
            routePlanner.preview(origin, dest, waypoints = stops, maxOptions = 1)
                .getOrElse { return Result.failure(it) }
                .first()
        }

        if (tripGeneration.get() != myGen) {
            return Result.failure(IllegalStateException("導航行程已結束或已切換"))
        }

        rerouteJob?.cancel()
        rerouteInFlight.set(false)
        clearWaypointArrivedBanner()
        activeDest = dest
        resetSpeechTracking()
        follower.setRoute(chosen, nowMs = nowProvider(), waypoints = stops)
        _remainingWaypoints.value = stops
        publishCameraRoute(chosen)
        _state.value = EngineState.Guiding
        locationProvider.start()

        startFollowLoop(myGen)
        return Result.success(Unit)
    }

    override suspend fun updateWaypoints(
        dest: Destination,
        waypoints: List<Destination>,
    ): Result<Unit> {
        if (!isApiKeyConfigured) {
            return Result.failure(IllegalStateException("尚未設定 MAPS_API_KEY，無法重算停靠點路線"))
        }
        if (_state.value !is EngineState.Guiding) {
            return Result.failure(IllegalStateException("目前沒有進行中的導航行程"))
        }
        val myGen = tripGeneration.get()
        // m-3：嚴格遵守 30 秒定位新鮮度保護，不回退使用過期快取座標
        val origin = resolveOriginFix()?.point
            ?: return Result.failure(IllegalStateException(FreshOrigin.ERROR_NO_FIX))
        val stops = waypoints.take(RouteOption.MAX_INTERMEDIATE_WAYPOINTS)
        val newRoute = routePlanner.preview(
            origin = origin,
            dest = dest,
            waypoints = stops,
            maxOptions = 1,
            bypassCache = true,
            quotaCategory = QuotaCategory.ROUTES_PREVIEW,
        ).getOrElse { return Result.failure(it) }.first()

        // m-2：算路回來後若行程代號不符（已停止或已切新行程）立即放棄，絕不讓導航復活
        if (tripGeneration.get() != myGen || _state.value !is EngineState.Guiding) {
            return Result.failure(IllegalStateException("導航行程已結束或已切換，略過停靠點更新"))
        }

        rerouteJob?.cancel()
        rerouteInFlight.set(false)
        clearWaypointArrivedBanner()
        activeDest = dest
        resetSpeechTracking()
        follower.setRoute(newRoute, nowMs = nowProvider(), waypoints = stops)
        _remainingWaypoints.value = stops
        publishCameraRoute(newRoute)
        _guidance.value = _guidance.value?.copy(
            waypointArrivedName = null,
            remainingWaypointCount = stops.size,
        )
        _state.value = EngineState.Guiding
        if (followJob?.isActive != true) {
            locationProvider.start()
            startFollowLoop(myGen)
        }
        return Result.success(Unit)
    }

    override fun continueToNextWaypoint() {
        clearWaypointArrivedBanner()
        _guidance.value = _guidance.value?.copy(waypointArrivedName = null)
    }

    private fun startFollowLoop(myGen: Long) {
        followJob?.cancel()
        followJob = scope.launch {
            locationProvider.fixes.collect { fix ->
                lastRealFix = fix
                if (tripGeneration.get() != myGen) return@collect
                val update = follower.onLocation(
                    point = fix.point,
                    speedMps = fix.speedMps,
                    accuracyM = fix.accuracyM,
                    nowMs = fix.timeMs,
                ) ?: return@collect

                _remainingWaypoints.value = update.remainingWaypoints
                if (update.arrivedWaypoint != null) {
                    onIntermediateWaypointArrived(update.arrivedWaypoint)
                }

                val mergedGuidance = update.guidance.copy(
                    waypointArrivedName = activeWaypointArrivedName ?: update.guidance.waypointArrivedName,
                )
                _guidance.value = mergedGuidance
                handleGuidanceSpeech(mergedGuidance)

                if (update.guidance.phase == GuidanceState.Phase.ARRIVED) {
                    // m13 / m3 / m-2：抵達後推進行程代號、停止重算並結束導航階段，避免騎離 40 m 後再觸發重算或讓舊算路復活
                    tripGeneration.incrementAndGet()
                    rerouteJob?.cancel()
                    rerouteInFlight.set(false)
                    clearWaypointArrivedBanner()
                    follower.clear()
                    _remainingWaypoints.value = emptyList()
                    clearCameraRoute()
                    if (_state.value is EngineState.Guiding) {
                        _state.value = EngineState.Ready
                    }
                    followJob?.cancel()
                    return@collect
                }

                // M3：重算改由獨立協程非同步執行＋in-flight 旗標，絕不阻塞共用定位串流
                if (update.shouldReroute) {
                    launchRerouteAsync(fix.point, myGen)
                } else {
                    restoreRouteIfBack(update, fix)
                }
            }
        }
    }

    private fun onIntermediateWaypointArrived(stop: Destination) {
        if (voiceEnabled) {
            speechArbiter.enqueueGuidanceText("抵達停靠點")
        }
        activeWaypointArrivedName = stop.name
        waypointBannerJob?.cancel()
        waypointBannerJob = scope.launch {
            delay(WAYPOINT_BANNER_MS)
            activeWaypointArrivedName = null
            _guidance.value = _guidance.value?.copy(waypointArrivedName = null)
        }
    }

    private fun clearWaypointArrivedBanner() {
        waypointBannerJob?.cancel()
        waypointBannerJob = null
        activeWaypointArrivedName = null
    }

    internal fun handleGuidanceSpeech(guidance: GuidanceState) {
        if (!voiceEnabled) return
        if (guidance.phase == GuidanceState.Phase.ARRIVED) {
            if (!arrivedAnnounced) {
                arrivedAnnounced = true
                speechArbiter.enqueueGuidanceText("抵達目的地")
            }
            return
        }
        val instruction = guidance.instruction?.takeIf { it.isNotBlank() } ?: return
        if (guidance.stepIndex != lastSpokenStepIndex) {
            lastSpokenStepIndex = guidance.stepIndex
            announcedDistanceBuckets.clear()
        }

        // M5：300 m / 100 m / 30 m 分段語音播報（v1.8.0 精簡：「300公尺 右轉」、30 m 只唸動作）
        val distM = guidance.distanceToStepM
        val bucket = when {
            distM <= 30 -> 30
            distM <= 100 -> 100
            distM <= 300 -> 300
            else -> null
        }
        if (bucket != null && announcedDistanceBuckets.add(bucket)) {
            val spoken = if (bucket == 30) {
                instruction
            } else {
                "${bucket}公尺 $instruction"
            }
            speechArbiter.enqueueGuidanceText(spoken)
        }
    }

    private fun launchRerouteAsync(origin: GeoPoint, myGen: Long) {
        if (!rerouteInFlight.compareAndSet(false, true)) return
        val dest = activeDest ?: run {
            rerouteInFlight.set(false)
            return
        }
        backOnRouteSamples = 0
        val pending = _cameraRouteState.value.let {
            it.copy(revision = it.revision + 1, pending = true, rerouteFailed = false)
        }
        _cameraRouteState.value = pending
        rerouteJob = scope.launch {
            try {
                // M1 / M2 / M3-T3：偏航重算只帶剩餘未達停靠點，略過快取並扣一次 FALLBACK_REROUTE 額度
                val remainingStops = follower.getRemainingWaypoints()
                val result = routePlanner.preview(
                    origin = origin,
                    dest = dest,
                    waypoints = remainingStops,
                    maxOptions = 1,
                    bypassCache = true,
                    quotaCategory = QuotaCategory.FALLBACK_REROUTE,
                )
                result.fold(
                    onSuccess = { options ->
                        quotaGuard.recordRerouteOutcome(true)
                        // m-2：行程已停止或切換時直接放棄重算結果
                        if (tripGeneration.get() != myGen || _state.value !is EngineState.Guiding) {
                            return@fold
                        }
                        // m-4：套用前重新比對最新剩餘停靠點，避免重算期間剛抵達的中途站被舊重算結果加回
                        val latestRemainingStops = follower.getRemainingWaypoints()
                        if (latestRemainingStops != remainingStops) {
                            return@fold
                        }
                        options.firstOrNull()?.let { newRoute ->
                            if (_cameraRouteState.value !== pending || !publishCameraRoute(newRoute, pending)) return@fold
                            follower.setRoute(newRoute, nowMs = nowProvider(), waypoints = latestRemainingStops)
                            _remainingWaypoints.value = latestRemainingStops
                            // m13：重算後重設語音步驟索引與距離門檻，確保第一個指示正常播報
                            resetSpeechTracking()
                        }
                    },
                    onFailure = { err ->
                        if (err is QuotaDeniedException) {
                            notifyRerouteDenied(err.message)
                        } else {
                            quotaGuard.recordRerouteOutcome(false)
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } finally {
                rerouteInFlight.set(false)
                // 改道沒有套用新路線（離線、配額、結果作廢）：保留原路線，等騎回原路線再恢復測速提醒
                if (tripGeneration.get() == myGen && _state.value is EngineState.Guiding) {
                    _cameraRouteState.compareAndSet(
                        pending,
                        pending.copy(revision = pending.revision + 1, rerouteFailed = true),
                    )
                }
            }
        }
    }

    /** 改道失敗後，連續 [BACK_ON_ROUTE_SAMPLES] 筆定位回到原路線上，就重新發布原路線。 */
    private fun restoreRouteIfBack(update: FallbackRouteFollower.FollowUpdate, fix: GeoFix) {
        val failed = _cameraRouteState.value
        if (!failed.rerouteFailed || rerouteInFlight.get()) {
            backOnRouteSamples = 0
            return
        }
        val onRoute = fix.accuracyM <= BACK_ON_ROUTE_MAX_ACCURACY_M && update.lateralDeviationM <= BACK_ON_ROUTE_M
        backOnRouteSamples = if (onRoute) backOnRouteSamples + 1 else 0
        if (backOnRouteSamples < BACK_ON_ROUTE_SAMPLES || failed.points.size < 2) return
        backOnRouteSamples = 0
        _cameraRouteState.compareAndSet(
            failed,
            CameraRouteState(failed.revision + 1, points = failed.points, steps = failed.steps),
        )
    }

    private fun notifyRerouteDenied(reason: String) {
        val now = nowProvider()
        val current = _guidance.value
        if (current != null) {
            _guidance.value = current.copy(
                phase = GuidanceState.Phase.ENROUTE,
                rerouteNotice = reason,
            )
        }
        // M5：配額／熔斷拒絕重算時發出語音與 UI 提示（30 秒冷卻防連唸）
        if (voiceEnabled && (now - lastRerouteDeniedNoticeAtMs) >= REROUTE_DENIED_NOTICE_COOLDOWN_MS) {
            lastRerouteDeniedNoticeAtMs = now
            speechArbiter.enqueueGuidanceText("重算失敗")
        }
    }

    private fun resetSpeechTracking() {
        lastSpokenStepIndex = -1
        announcedDistanceBuckets.clear()
        arrivedAnnounced = false
    }

    override fun stopGuidance() {
        tripGeneration.incrementAndGet()
        followJob?.cancel()
        followJob = null
        rerouteJob?.cancel()
        rerouteJob = null
        rerouteInFlight.set(false)
        clearWaypointArrivedBanner()
        follower.clear()
        activeDest = null
        resetSpeechTracking()
        _guidance.value = null
        _remainingWaypoints.value = emptyList()
        clearCameraRoute()
        if (_state.value is EngineState.Guiding) {
            _state.value = EngineState.Ready
        }
    }

    private fun publishCameraRoute(option: RouteOption, expected: CameraRouteState = _cameraRouteState.value): Boolean {
        val points = extractRoutePolyline(option)
        if (points.size < 2 || points.zipWithNext().none { (a, b) -> a != b }) return false
        val replacement = CameraRouteState(expected.revision + 1, points = points, steps = option.steps)
        if (!_cameraRouteState.compareAndSet(expected, replacement)) return false
        _activeRoutePolyline.value = points
        return true
    }

    private fun clearCameraRoute() {
        _cameraRouteState.value = CameraRouteState(revision = _cameraRouteState.value.revision + 1)
        _activeRoutePolyline.value = emptyList()
    }

    private fun extractRoutePolyline(option: RouteOption): List<GeoPoint> {
        val detailed = option.steps.map { it.encodedPolyline?.let(FallbackRouteFollower::decodePolyline).orEmpty() }
        if (detailed.isNotEmpty() && detailed.all { it.size >= 2 }) return detailed.flatten()
        val decoded = FallbackRouteFollower.decodePolyline(option.encodedPolyline)
        if (decoded.isNotEmpty()) return decoded
        if (option.steps.isEmpty()) return emptyList()
        return buildList {
            option.steps.forEachIndexed { idx, step ->
                if (idx == 0) add(step.startPoint)
                add(step.endPoint)
            }
        }
    }

    override fun setVoiceEnabled(enabled: Boolean) {
        voiceEnabled = enabled
        speechArbiter.setVoiceEnabled(enabled)
    }

    override fun setSimulation(enabled: Boolean) {
        simulationEnabled = enabled
    }

    companion object {
        private const val REROUTE_DENIED_NOTICE_COOLDOWN_MS: Long = 30_000L
        private const val WAYPOINT_BANNER_MS: Long = 3_000L
        private const val BACK_ON_ROUTE_SAMPLES = 3
        private const val BACK_ON_ROUTE_M = 25.0
        private const val BACK_ON_ROUTE_MAX_ACCURACY_M = 25f
    }
}
