package com.motonav.app.engine.navsdk

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import com.google.android.libraries.mapsplatform.turnbyturn.model.NavInfo
import com.google.android.libraries.navigation.NavigationApi
import com.google.android.libraries.navigation.Navigator
import com.google.android.libraries.navigation.RouteDescriptionLoadCallback
import com.google.android.libraries.navigation.RoutingOptions
import com.google.android.libraries.navigation.SimulationOptions
import com.google.android.libraries.navigation.Waypoint
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.QuotaCheckResult
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.navapi.DiagnosticStatus
import com.motonav.app.core.navapi.DiagnosticStepResult
import com.motonav.app.core.navapi.EngineCapabilities
import com.motonav.app.core.navapi.EngineError
import com.motonav.app.core.navapi.EngineState
import com.motonav.app.core.navapi.CameraRouteState
import com.motonav.app.core.navapi.CameraRoadInstruction
import com.motonav.app.core.navapi.NavigationEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

fun configureNavSdkApiKey(key: String) = NavigationApi.setApiKey(key)

/**
 * 主案導航引擎（Google Navigation SDK for Android 8.1.0，TWO_WHEELER 機車模式）。
 */
class NavsdkNavigationEngine(
    private val application: Application,
    private val isApiKeyConfigured: Boolean,
    private val quotaGuard: QuotaGuard,
    private val avoidHighwaysProvider: () -> Boolean = { true },
) : NavigationEngine {

    override val capabilities: EngineCapabilities = EngineCapabilities(
        flavorName = "navsdk",
        speaksGuidance = true,
        providesRoadSnappedLocation = true,
        hasBuiltInPhoneUi = true,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow<EngineState>(EngineState.Uninitialized)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private val _guidance = MutableStateFlow<GuidanceState?>(null)
    override val guidance: StateFlow<GuidanceState?> = _guidance.asStateFlow()

    private val _cameraRoadInstructions = MutableStateFlow<List<CameraRoadInstruction>>(emptyList())
    override val cameraRoadInstructions = _cameraRoadInstructions.asStateFlow()
    private val _cameraRouteState = MutableStateFlow(CameraRouteState())
    override val cameraRouteState = _cameraRouteState.asStateFlow()
    private val _activeRoutePolyline = MutableStateFlow<List<GeoPoint>>(emptyList())
    override val activeRoutePolyline: StateFlow<List<GeoPoint>> = _activeRoutePolyline.asStateFlow()

    private val routeChangedListener = Navigator.RouteChangedListener {
        navigator?.let(::updateActiveRoute)
    }

    private fun updateActiveRoute(nav: Navigator) {
        val points = nav.routeSegments.orEmpty().flatMap { it.latLngs.orEmpty() }
            .ifEmpty { nav.currentRouteSegment?.latLngs.orEmpty() }
        val geometry = points.map { GeoPoint(it.latitude, it.longitude) }
        val state = _cameraRouteState.value
        if (geometry.size >= 2 && geometry.zipWithNext().any { (a, b) -> a != b } &&
            (state.pending || state.points != geometry)
        ) {
            val replacement = CameraRouteState(revision = state.revision + 1, points = geometry)
            if (_cameraRouteState.compareAndSet(state, replacement)) _activeRoutePolyline.value = geometry
        }
    }

    private val _remainingWaypoints = MutableStateFlow<List<Destination>>(emptyList())
    override val remainingWaypoints: StateFlow<List<Destination>> = _remainingWaypoints.asStateFlow()

    @Volatile
    private var navigator: Navigator? = null
    private var voiceEnabled: Boolean = true
    private var simulationEnabled: Boolean = false
    private var activeDestName: String? = null
    private var lastStepNumber: Int? = null
    private var lastStepChangedAtMs: Long = 0L
    private val downgradeNotice = RouteDowngradeNotice()
    private val rerouteResume = RerouteResumeTracker()
    /** m-2：遞增行程代號，避免停止或切換行程後，非同步 updateWaypoints / 續行回呼讓舊導航復活 */
    private val tripGeneration = AtomicLong(0L)

    private val waypointArrivalHandler = NavsdkWaypointArrivalHandler(
        scheduleDelayed = { delayMs, action ->
            val runnable = Runnable { action() }
            mainHandler.postDelayed(runnable, delayMs)
            NavsdkWaypointArrivalHandler.CancellableHandle {
                mainHandler.removeCallbacks(runnable)
            }
        },
        onContinueToNextDestination = {
            val nav = navigator ?: return@NavsdkWaypointArrivalHandler
            val expectedGen = tripGeneration.get()
            mainHandler.post {
                if (tripGeneration.get() != expectedGen || _state.value !is EngineState.Guiding) {
                    return@post
                }
                val continued = runCatching { nav.continueToNextDestination() }
                if (continued.isSuccess) {
                    // 續行保險：確保進入下一段導航一定維持語音與轉彎指引
                    runCatching { nav.startGuidance() }
                }
            }
        },
        onStateChanged = { remaining, arrivedStopName ->
            _remainingWaypoints.value = remaining
            val existing = _guidance.value
            if (existing != null && existing.phase != GuidanceState.Phase.ARRIVED) {
                _guidance.value = existing.copy(
                    waypointArrivedName = arrivedStopName,
                    remainingWaypointCount = remaining.size,
                )
            }
        },
    )

    private val navInfoListener: (NavInfo) -> Unit = { navInfo ->
        if (_state.value is EngineState.Guiding) {
            // 改道後沒有新路線、但已回到正常行進：重新發布目前路線，解除改道暫停
            if (rerouteResume.onNavState(navInfo.navState, cameraRouteState.value.pending)) {
                mainHandler.post { navigator?.let(::updateActiveRoute) }
            }
            val currentStep = navInfo.currentStep
            val distanceToStep = navInfo.distanceToCurrentStepMeters
            if (!cameraRouteState.value.pending && currentStep != null && distanceToStep != null) {
                _cameraRoadInstructions.value = buildList {
                    var distance = distanceToStep
                    val steps = listOf(currentStep) + navInfo.remainingSteps.orEmpty()
                        .filter { it.stepNumber != currentStep.stepNumber }
                    for ((index, step) in steps.withIndex()) {
                        if (index > 0) distance += step.distanceFromPrevStepMeters ?: break
                        val name = step.simpleRoadName?.takeIf(String::isNotBlank) ?: step.fullRoadName.orEmpty()
                        add(CameraRoadInstruction(distance, name))
                    }
                }
            }
            val mapped = NavsdkManeuverMapper.toGuidanceState(
                navInfo = navInfo,
                previousStepNumber = lastStepNumber,
                previousStepChangedAtMs = lastStepChangedAtMs,
                fallbackDestName = activeDestName,
            )
            if (mapped != null) {
                if (mapped.hasStepInfo) {
                    lastStepNumber = mapped.stepIndex
                    lastStepChangedAtMs = mapped.stepChangedAtMs
                }
                val enriched = mapped.copy(
                    waypointArrivedName = waypointArrivalHandler.activeArrivedStopName,
                    remainingWaypointCount = _remainingWaypoints.value.size,
                )
                _guidance.value = downgradeNotice.applyOnce(enriched)
            }
        }
    }

    init {
        NavsdkNavInfoBus.register(navInfoListener)
    }

    private val arrivalListener = Navigator.ArrivalListener { event ->
        val outcome = waypointArrivalHandler.onArrival(
            isFinalDestination = event.isFinalDestination,
            waypointTitle = event.waypoint?.title,
            finalDestName = activeDestName,
        )
        when (outcome) {
            is NavsdkWaypointArrivalHandler.ArrivalOutcome.FinalDestination -> {
                _guidance.value = outcome.guidance
            }
            is NavsdkWaypointArrivalHandler.ArrivalOutcome.IntermediateStop -> {
                val existing = _guidance.value
                val now = System.currentTimeMillis()
                _guidance.value = (existing ?: GuidanceState(
                    maneuver = Maneuver.STRAIGHT,
                    roadName = activeDestName,
                    instruction = "已抵達停靠點 ${outcome.stopName}",
                    distanceToStepM = 0,
                    remainingDistanceM = 0,
                    remainingTimeSec = 0,
                    etaEpochMs = now,
                    phase = GuidanceState.Phase.ENROUTE,
                    hasStepInfo = false,
                )).copy(
                    phase = GuidanceState.Phase.ENROUTE,
                    waypointArrivedName = outcome.stopName,
                    remainingWaypointCount = outcome.remainingStops.size,
                )
            }
        }
    }

    private val reroutingListener = Navigator.ReroutingListener {
        rerouteResume.onRerouteStarted()
        _cameraRoadInstructions.value = emptyList()
        val previous = _cameraRouteState.value
        _cameraRouteState.value = previous.copy(revision = previous.revision + 1, pending = true)
        val current = _guidance.value
        val now = System.currentTimeMillis()
        _guidance.value = (current ?: GuidanceState(
            maneuver = Maneuver.UNKNOWN,
            roadName = activeDestName,
            instruction = "重新規劃機車路線中...",
            distanceToStepM = 0,
            remainingDistanceM = 0,
            remainingTimeSec = 0,
            etaEpochMs = now,
            phase = GuidanceState.Phase.REROUTING,
            hasStepInfo = false,
        )).copy(phase = GuidanceState.Phase.REROUTING)
    }

    private val remainingListener = Navigator.RemainingTimeOrDistanceChangedListener {
        val nav = navigator ?: return@RemainingTimeOrDistanceChangedListener
        val td = runCatching { nav.currentTimeAndDistance }.getOrNull() ?: return@RemainingTimeOrDistanceChangedListener
        val now = System.currentTimeMillis()
        val remainM = td.meters.coerceAtLeast(0)
        val remainSec = td.seconds.coerceAtLeast(0)
        val existing = _guidance.value
        // B9：若已有 TurnByTurnManager 真實 step，只刷新總剩餘距離與 ETA；尚未收到真實 step 時絕不顯示假的直行轉向卡
        if (existing != null && existing.hasStepInfo) {
            _guidance.value = existing.copy(
                remainingDistanceM = remainM,
                remainingTimeSec = remainSec,
                etaEpochMs = now + remainSec * 1000L,
                waypointArrivedName = waypointArrivalHandler.activeArrivedStopName,
                remainingWaypointCount = _remainingWaypoints.value.size,
            )
        } else {
            val initial = GuidanceState(
                maneuver = Maneuver.UNKNOWN,
                roadName = activeDestName,
                instruction = null,
                distanceToStepM = 0,
                remainingDistanceM = remainM,
                remainingTimeSec = remainSec,
                etaEpochMs = now + remainSec * 1000L,
                phase = GuidanceState.Phase.ENROUTE,
                estimatedTimeToTurnSec = null,
                hasStepInfo = false,
                waypointArrivedName = waypointArrivalHandler.activeArrivedStopName,
                remainingWaypointCount = _remainingWaypoints.value.size,
            )
            // 引擎尚未進入 Guiding 前的回呼不消耗提示
            _guidance.value = if (_state.value is EngineState.Guiding) downgradeNotice.applyOnce(initial) else initial
        }
    }

    override fun areTermsAccepted(): Boolean =
        runCatching { NavigationApi.areTermsAccepted(application) }.getOrDefault(false)

    override suspend fun ensureInitializedForCar(): EngineState {
        if (!isApiKeyConfigured) {
            val failed = EngineState.Failed(
                reason = EngineError.API_KEY_MISSING,
                detail = "尚未於 local.properties 設定 MAPS_API_KEY，無法初始化 Navigation SDK",
            )
            _state.value = failed
            return failed
        }

        if (navigator != null) {
            if (_state.value !is EngineState.Guiding) {
                _state.value = EngineState.Ready
            }
            return _state.value
        }

        if (!areTermsAccepted()) {
            val failed = EngineState.Failed(
                reason = EngineError.TERMS_NOT_ACCEPTED,
                detail = TERMS_DECLINED_DETAIL,
            )
            _state.value = failed
            return failed
        }

        _state.value = EngineState.Initializing
        val result = fetchNavigatorWithApplication()
        _state.value = result
        return result
    }

    override suspend fun initialize(activity: Activity): EngineState {
        if (!isApiKeyConfigured) {
            val failed = EngineState.Failed(
                reason = EngineError.API_KEY_MISSING,
                detail = "尚未於 local.properties 設定 MAPS_API_KEY，無法初始化 Navigation SDK",
            )
            _state.value = failed
            return failed
        }

        if (navigator != null) {
            if (_state.value !is EngineState.Guiding) {
                _state.value = EngineState.Ready
            }
            return _state.value
        }

        // v1.7.3：條款只在開啟 App 時詢問（requestTermsIfNeeded），導航開始時不再跳出；未同意就不初始化
        if (!areTermsAccepted()) {
            val failed = EngineState.Failed(
                reason = EngineError.TERMS_NOT_ACCEPTED,
                detail = TERMS_DECLINED_DETAIL,
            )
            _state.value = failed
            return failed
        }

        _state.value = EngineState.Initializing

        val result = fetchNavigator(activity)
        _state.value = result
        return result
    }

    override suspend fun requestTermsIfNeeded(activity: Activity): Boolean =
        areTermsAccepted() || requestTermsAcceptance(activity)

    private suspend fun requestTermsAcceptance(activity: Activity): Boolean =
        suspendCancellableCoroutine { cont ->
            mainHandler.post {
                runCatching {
                    NavigationApi.showTermsAndConditionsDialog(
                        activity,
                        "誤入騎圖",
                        "LibraRay",
                    ) { isAccepted ->
                        if (cont.isActive) cont.resume(isAccepted)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(false)
                }
            }
        }

    private fun attachNavigator(nav: Navigator) {
        navigator = nav
        nav.addArrivalListener(arrivalListener)
        nav.addReroutingListener(reroutingListener)
        nav.addRouteChangedListener(routeChangedListener)
        nav.addRemainingTimeOrDistanceChangedListener(10, 50, remainingListener)
        runCatching {
            nav.registerServiceForNavUpdates(
                application.packageName,
                NavsdkTurnByTurnService::class.java.name,
                12,
            )
        }
        nav.setAudioGuidance(
            if (voiceEnabled) {
                Navigator.AudioGuidance.VOICE_ALERTS_AND_GUIDANCE
            } else {
                Navigator.AudioGuidance.SILENT
            },
        )
    }

    private fun mapNavigatorError(errorCode: Int): EngineState.Failed {
        val mapped = when (errorCode) {
            NavigationApi.ErrorCode.NOT_AUTHORIZED ->
                EngineError.NOT_AUTHORIZED to "NOT_AUTHORIZED（請檢查 Key 的套件名、SHA-1 與 Navigation SDK 啟用狀態）"
            NavigationApi.ErrorCode.TERMS_NOT_ACCEPTED ->
                EngineError.TERMS_NOT_ACCEPTED to "TERMS_NOT_ACCEPTED（請先在手機開啟「誤入騎圖」 同意導航條款）"
            NavigationApi.ErrorCode.NETWORK_ERROR ->
                EngineError.NETWORK to "NETWORK_ERROR"
            NavigationApi.ErrorCode.LOCATION_PERMISSION_MISSING ->
                EngineError.UNKNOWN to "LOCATION_PERMISSION_MISSING（請授予定位權限）"
            else ->
                EngineError.UNKNOWN to "ErrorCode=$errorCode"
        }
        return EngineState.Failed(mapped.first, mapped.second)
    }

    private suspend fun fetchNavigatorWithApplication(): EngineState =
        withTimeoutOrNull(INIT_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                mainHandler.post {
                    runCatching {
                        NavigationApi.getNavigator(
                            application,
                            object : NavigationApi.NavigatorListener {
                                override fun onNavigatorReady(nav: Navigator) {
                                    attachNavigator(nav)
                                    if (cont.isActive) cont.resume(EngineState.Ready)
                                }

                                override fun onError(errorCode: Int) {
                                    if (cont.isActive) cont.resume(mapNavigatorError(errorCode))
                                }
                            },
                        )
                    }.onFailure { err ->
                        if (cont.isActive) {
                            cont.resume(
                                EngineState.Failed(
                                    EngineError.UNKNOWN,
                                    err.message ?: err::class.java.simpleName,
                                ),
                            )
                        }
                    }
                }
            }
        } ?: EngineState.Failed(EngineError.NETWORK, "初始化 Navigation SDK 逾時，請稍後再試")

    private suspend fun fetchNavigator(activity: Activity): EngineState =
        withTimeoutOrNull(INIT_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                mainHandler.post {
                    runCatching {
                        NavigationApi.getNavigator(
                            activity,
                            object : NavigationApi.NavigatorListener {
                                override fun onNavigatorReady(nav: Navigator) {
                                    attachNavigator(nav)
                                    if (cont.isActive) cont.resume(EngineState.Ready)
                                }

                                override fun onError(errorCode: Int) {
                                    if (cont.isActive) cont.resume(mapNavigatorError(errorCode))
                                }
                            },
                        )
                    }.onFailure { err ->
                        if (cont.isActive) {
                            cont.resume(
                                EngineState.Failed(
                                    EngineError.UNKNOWN,
                                    err.message ?: err::class.java.simpleName,
                                ),
                            )
                        }
                    }
                }
            }
        } ?: EngineState.Failed(EngineError.NETWORK, "初始化 Navigation SDK 逾時，請稍後再試")

    override suspend fun probeTwoWheelerRoute(dest: Destination): DiagnosticStepResult {
        // M16：導航進行中禁止以診斷預覽覆蓋目前路線
        if (_state.value is EngineState.Guiding) {
            return DiagnosticStepResult(
                title = "③ TWO_WHEELER 固定目的地算路（${DemoLocations.STATION_NAME}）",
                status = DiagnosticStatus.WARN,
                detail = "導航進行中，為避免覆蓋目前路線略過預覽算路",
            )
        }

        val nav = navigator
            ?: return DiagnosticStepResult(
                title = "③ TWO_WHEELER 固定目的地算路（${DemoLocations.STATION_NAME}）",
                status = DiagnosticStatus.FAIL,
                detail = "Navigator 尚未初始化完成",
            )

        when (val quota = quotaGuard.tryConsume(QuotaCategory.NAV_SET_DESTINATION)) {
            is QuotaCheckResult.Denied -> {
                return DiagnosticStepResult(
                    title = "③ TWO_WHEELER 固定目的地算路（${DemoLocations.STATION_NAME}）",
                    status = DiagnosticStatus.WARN,
                    detail = quota.reason,
                )
            }
            QuotaCheckResult.Allowed -> Unit
        }

        val waypoint = Waypoint.builder()
            .setLatLng(dest.point.lat, dest.point.lng)
            .setTitle(dest.name)
            .build()
        val options = RoutingOptions()
            .travelMode(RoutingOptions.TravelMode.TWO_WHEELER)
            .avoidHighways(avoidHighwaysProvider())

        val status = awaitRouteStatus {
            nav.setDestination(waypoint, options)
        }

        return if (status == Navigator.RouteStatus.OK) {
            val td = runCatching { nav.currentTimeAndDistance }.getOrNull()
            val summary = if (td != null) "（約 ${td.meters} m / ${td.seconds / 60} 分）" else ""
            DiagnosticStepResult(
                title = "③ TWO_WHEELER 固定目的地算路（${DemoLocations.STATION_NAME}）",
                status = DiagnosticStatus.PASS,
                detail = "RouteStatus.OK$summary · NavSDK v${runCatching { NavigationApi.getNavSDKVersion() }.getOrDefault("8.1.0")}",
            )
        } else {
            DiagnosticStepResult(
                title = "③ TWO_WHEELER 固定目的地算路（${DemoLocations.STATION_NAME}）",
                status = DiagnosticStatus.FAIL,
                detail = "RouteStatus=${status?.name ?: "TIMEOUT_OR_EXCEPTION"}",
            )
        }
    }

    override suspend fun startGuidance(dest: Destination, option: RouteOption?): Result<Unit> =
        startGuidance(dest = dest, waypoints = emptyList(), option = option)

    override suspend fun startGuidance(
        dest: Destination,
        waypoints: List<Destination>,
        option: RouteOption?,
    ): Result<Unit> {
        // M17：車機端若尚未透過手機初始化，自動嘗試以 Application 初始化（需曾同意條款）
        if (navigator == null) {
            val initResult = ensureInitializedForCar()
            if (initResult is EngineState.Failed) {
                return Result.failure(IllegalStateException(initResult.detail))
            }
        }
        val nav = navigator
            ?: return Result.failure(IllegalStateException("Navigator 尚未初始化，請先在手機開啟「誤入騎圖」 同意導航條款"))

        when (val quota = quotaGuard.tryConsume(QuotaCategory.NAV_SET_DESTINATION)) {
            is QuotaCheckResult.Denied -> return Result.failure(IllegalStateException(quota.reason))
            QuotaCheckResult.Allowed -> Unit
        }

        val myGen = tripGeneration.incrementAndGet()
        val stops = waypoints.take(RouteOption.MAX_INTERMEDIATE_WAYPOINTS)
        val orderedWaypoints = buildOrderedWaypoints(stops, dest)
        val routingOpts = RoutingOptions()
            .travelMode(RoutingOptions.TravelMode.TWO_WHEELER)
            .avoidHighways(avoidHighwaysProvider())

        val routeToken = option?.engineToken?.takeIf { it.isNotBlank() }
        var status = if (routeToken != null) {
            // M3-T3：Navigation SDK 8.1 優先使用 setDestinationsWithToken 精準還原多站／單站預覽路線
            awaitRouteStatusWithToken(nav, routeToken)
        } else {
            awaitRouteStatus { nav.setDestinations(orderedWaypoints, routingOpts) }
        }

        // M16 / M3-T3：若 routeToken 失效或無法套用，自動降級為一般 TWO_WHEELER 多站算路重試一次
        downgradeNotice.clear()
        val downgraded = routeToken != null && status != Navigator.RouteStatus.OK
        if (downgraded) {
            status = awaitRouteStatus { nav.setDestinations(orderedWaypoints, routingOpts) }
        }

        if (tripGeneration.get() != myGen) {
            mainHandler.post { runCatching { nav.clearDestinations() } }
            return Result.failure(IllegalStateException("導航行程已結束或已切換"))
        }

        if (status != Navigator.RouteStatus.OK) {
            return Result.failure(IllegalStateException("Navigation SDK 算路失敗：${status?.name ?: "TIMEOUT"}"))
        }

        activeDestName = dest.name
        lastStepNumber = null
        lastStepChangedAtMs = 0L
        waypointArrivalHandler.setStops(stops)

        // m5：實際路線可能與預覽不同，讓首筆指引帶上提示
        if (downgraded) downgradeNotice.arm()

        // M16：startGuidance 包例外保護並確認成功後才切換為 Guiding
        val startResult = startGuidanceOnMain(nav)
        if (tripGeneration.get() != myGen) {
            mainHandler.post {
                runCatching {
                    nav.stopGuidance()
                    nav.clearDestinations()
                }
            }
            return Result.failure(IllegalStateException("導航行程已結束或已切換"))
        }
        if (startResult.isFailure) {
            return Result.failure(
                startResult.exceptionOrNull() ?: IllegalStateException("啟動 Navigation SDK 導航失敗"),
            )
        }
        _state.value = EngineState.Guiding
        return Result.success(Unit)
    }

    override suspend fun updateWaypoints(
        dest: Destination,
        waypoints: List<Destination>,
    ): Result<Unit> {
        val nav = navigator
            ?: return Result.failure(IllegalStateException("Navigator 尚未初始化，無法更新停靠點"))
        if (_state.value !is EngineState.Guiding) {
            return Result.failure(IllegalStateException("目前沒有進行中的導航行程"))
        }
        val myGen = tripGeneration.get()

        when (val quota = quotaGuard.tryConsume(QuotaCategory.NAV_SET_DESTINATION)) {
            is QuotaCheckResult.Denied -> return Result.failure(IllegalStateException(quota.reason))
            QuotaCheckResult.Allowed -> Unit
        }

        val stops = waypoints.take(RouteOption.MAX_INTERMEDIATE_WAYPOINTS)
        val orderedWaypoints = buildOrderedWaypoints(stops, dest)
        val routingOpts = RoutingOptions()
            .travelMode(RoutingOptions.TravelMode.TWO_WHEELER)
            .avoidHighways(avoidHighwaysProvider())

        val status = awaitRouteStatus { nav.setDestinations(orderedWaypoints, routingOpts) }
        // m-2：算路回來後若行程代號不符（已停止或已切新行程）立即放棄，絕不讓導航復活
        if (tripGeneration.get() != myGen || _state.value !is EngineState.Guiding) {
            mainHandler.post { runCatching { nav.clearDestinations() } }
            return Result.failure(IllegalStateException("導航行程已結束或已切換，略過停靠點更新"))
        }
        if (status != Navigator.RouteStatus.OK) {
            return Result.failure(IllegalStateException("更新停靠點算路失敗：${status?.name ?: "TIMEOUT"}"))
        }

        activeDestName = dest.name
        waypointArrivalHandler.setStops(stops)

        val running = runCatching { nav.isGuidanceRunning }.getOrDefault(false)
        if (!running) {
            val startResult = startGuidanceOnMain(nav)
            if (tripGeneration.get() != myGen || _state.value !is EngineState.Guiding) {
                mainHandler.post {
                    runCatching {
                        nav.stopGuidance()
                        nav.clearDestinations()
                    }
                }
                return Result.failure(IllegalStateException("導航行程已結束或已切換，略過停靠點更新"))
            }
            if (startResult.isFailure) {
                return Result.failure(
                    startResult.exceptionOrNull() ?: IllegalStateException("更新停靠點後恢復導航失敗"),
                )
            }
        }
        _state.value = EngineState.Guiding
        return Result.success(Unit)
    }

    override fun continueToNextWaypoint() {
        waypointArrivalHandler.continueNow()
    }

    private fun buildOrderedWaypoints(
        stops: List<Destination>,
        dest: Destination,
    ): List<Waypoint> = (stops + dest).map { stop ->
        Waypoint.builder()
            .setLatLng(stop.point.lat, stop.point.lng)
            .setTitle(stop.name)
            .setVehicleStopover(true)
            .build()
    }

    private suspend fun awaitRouteStatusWithToken(
        nav: Navigator,
        routeToken: String,
    ): Navigator.RouteStatus? = withTimeoutOrNull(ROUTE_STATUS_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            mainHandler.post {
                runCatching {
                    nav.setDestinationsWithToken(
                        routeToken,
                        RouteDescriptionLoadCallback { routeDesc ->
                            if (cont.isActive) cont.resume(routeDesc?.routeStatus)
                        },
                    )
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private suspend fun startGuidanceOnMain(nav: Navigator): Result<Unit> =
        withTimeoutOrNull(START_GUIDANCE_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                mainHandler.post {
                    val res = runCatching {
                        nav.startGuidance()
                        updateActiveRoute(nav)
                        if (simulationEnabled) {
                            runCatching {
                                nav.simulator.simulateLocationsAlongExistingRoute(
                                    SimulationOptions().speedMultiplier(2f),
                                )
                            }
                        }
                    }
                    if (cont.isActive) cont.resume(res)
                }
            }
        } ?: Result.failure(IllegalStateException("啟動導航逾時，請重試"))

    override fun stopGuidance() {
        tripGeneration.incrementAndGet()
        val nav = navigator
        if (nav != null) {
            mainHandler.post {
                runCatching {
                    nav.stopGuidance()
                    nav.clearDestinations()
                }
            }
        }
        _cameraRoadInstructions.value = emptyList()
        _activeRoutePolyline.value = emptyList()
        _cameraRouteState.value = CameraRouteState(revision = _cameraRouteState.value.revision + 1)
        activeDestName = null
        lastStepNumber = null
        lastStepChangedAtMs = 0L
        downgradeNotice.clear()
        waypointArrivalHandler.reset()
        _guidance.value = null
        if (_state.value is EngineState.Guiding) {
            _state.value = EngineState.Ready
        }
    }

    override fun setVoiceEnabled(enabled: Boolean) {
        voiceEnabled = enabled
        val nav = navigator ?: return
        mainHandler.post {
            runCatching {
                nav.setAudioGuidance(
                    if (enabled) {
                        Navigator.AudioGuidance.VOICE_ALERTS_AND_GUIDANCE
                    } else {
                        Navigator.AudioGuidance.SILENT
                    },
                )
            }
        }
    }

    override fun setSimulation(enabled: Boolean) {
        simulationEnabled = enabled
        val nav = navigator ?: return
        if (enabled && _state.value is EngineState.Guiding) {
            mainHandler.post {
                runCatching {
                    nav.simulator.simulateLocationsAlongExistingRoute(
                        SimulationOptions().speedMultiplier(2f),
                    )
                }
            }
        }
    }

    // M16：等待路線狀態加上逾時保護，避免 SDK 未回呼導致協程永不返回
    private suspend fun awaitRouteStatus(
        call: () -> com.google.android.libraries.navigation.ListenableResultFuture<Navigator.RouteStatus>,
    ): Navigator.RouteStatus? = withTimeoutOrNull(ROUTE_STATUS_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            mainHandler.post {
                runCatching {
                    val future = call()
                    future.setOnResultListener { status ->
                        if (cont.isActive) cont.resume(status)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    companion object {
        private const val INIT_TIMEOUT_MS: Long = 20_000L
        private const val ROUTE_STATUS_TIMEOUT_MS: Long = 20_000L
        private const val START_GUIDANCE_TIMEOUT_MS: Long = 10_000L
        private const val TERMS_DECLINED_DETAIL =
            "尚未同意 Google 導航服務條款，無法開始導航。請關閉並重新開啟「誤入騎圖」，在條款視窗按同意"
    }
}
