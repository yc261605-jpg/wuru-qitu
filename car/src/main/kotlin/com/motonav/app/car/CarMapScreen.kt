package com.motonav.app.car

import android.os.SystemClock
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.Trip
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.navapi.CarBottomStatusBarState
import com.motonav.app.core.navapi.CarMapRenderer
import com.motonav.app.core.navapi.AutoZoomInput
import com.motonav.app.core.navapi.CameraFollowMode
import com.motonav.app.core.navapi.CarSpeedAutoZoomPolicy
import com.motonav.app.core.navapi.CarViewportMetrics
import com.motonav.app.core.navapi.MapCanvas
import com.motonav.app.feature.speedcam.SpeedCamMarkerRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * M2.1-T1：車機單一常駐全螢幕地圖畫面三態。
 */
internal enum class CarMapMode {
    IDLE,
    CRUISE,
    NAVIGATING,
}

internal object CarMapModeResolver {
    fun resolve(isTripActive: Boolean, activeDestination: Destination?): CarMapMode = when {
        isTripActive && activeDestination != null -> CarMapMode.NAVIGATING
        isTripActive -> CarMapMode.CRUISE
        else -> CarMapMode.IDLE
    }
}

/**
 * M2.1-T1 / M2.1-T2：Android Auto 單一常駐全螢幕地圖根畫面（NavigationTemplate）。
 * - 一啟動即進入純淨全螢幕地圖：0 左上角清單卡片、0 測速標記、固定 3 鍵極簡 ActionStrip
 *   （語音／地圖朝向〔M3.1：車頭朝上 ↔ 正北朝上，2D 俯視〕／巡航或結束導航）
 * - 三態自動無縫切換（IDLE ↔ CRUISE ↔ NAVIGATING）：手機開導航自動呼 navigationStarted()，
 *   手機停導航自動呼 navigationEnded() 回純淨地圖；IDLE/CRUISE 絕不呼 navigationStarted()
 * - v1.4.4 底部整合狀態列（Presentation Overlay，雙變體共用）：
 *   - 測速提醒（IDLE / CRUISE / NAVIGATING 三態）一律顯示於底部測速膠囊（大號限速圓牌，與 X 鍵同直徑），
 *     不再使用左上 MessageInfo 黑卡或導航中 AppManager.showAlert()
 *   - 導航中時間路程改由底部膠囊顯示（含 X 取消鍵），不再設定原生 TravelEstimate；
 *     左上角保留真實轉彎 RoutingInfo、ActionStrip「結束導航」與 NavigationManager.updateTrip()
 * - 銷毀保護：onDestroy() 絕不呼叫 deps.stopTrip()（由 MotoCarSession.onDestroy -> stopCarInitiatedTrip 統一負責）
 */
class CarMapScreen internal constructor(
    carContext: CarContext,
    private val deps: CarAppDependencyProvider,
    private val alertPresenter: CarAlertPresenter,
    @Suppress("unused") private val markerRenderer: SpeedCamMarkerRenderer,
    private val nowProvider: () -> Long,
    private val zoomPolicy: CarSpeedAutoZoomPolicy = CarSpeedAutoZoomPolicy(),
) : Screen(carContext) {

    constructor(
        carContext: CarContext,
        deps: CarAppDependencyProvider,
    ) : this(
        carContext = carContext,
        deps = deps,
        alertPresenter = CarAlertPresenter(
            carContext = carContext,
            preferencesProvider = { deps.alertPreferences.value },
        ),
        markerRenderer = SpeedCamMarkerRenderer(carContext),
        // 節流與速度濾波使用單調時鐘，系統校時往回跳也不會卡住
        nowProvider = { SystemClock.elapsedRealtime() },
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mapRenderer: CarMapRenderer = deps.mapSurfaceFactory.createCarRenderer(carContext)

    private var currentMode: CarMapMode = CarMapModeResolver.resolve(
        isTripActive = deps.isTripActive.value,
        activeDestination = deps.activeDestination.value,
    )
    private var currentGuidance: GuidanceState? = null
    private var lastBottomState: CarBottomStatusBarState? = null

    private var voiceEnabled: Boolean = deps.speechArbiter.isVoiceEnabled()
    private var lastAttachedCanvas: MapCanvas? = null
    private var lastMarkerRenderKey: String? = null
    private var lastCameraDataVersion: Long? = null
    private var lastRouteRenderKey: String? = null
    private var lastCustomVehicleMarkerActive: Boolean? = null
    private var initialLocationJob: Job? = null
    private var hasAttemptedInitialLocationOnCurrentCanvas: Boolean = false
    private var lastLocationPermissionGranted: Boolean = false
    private var navigationStartedSent: Boolean = false
    private var arrivalHandled: Boolean = false
    private var awaitingNewGuidance: Boolean = false
    private var lastToastedDestKey: String? = null
    private var lastToastedNotice: String? = null
    private var lastToastedWaypointArrived: String? = null
    private var wasStillIdle: Boolean = false

    // M2.3：鏡頭狀態機
    private val panModeFlow = MutableStateFlow(false)
    private var lastCameraCanvas: MapCanvas? = null
    private var lastCameraMode: CameraFollowMode? = null
    private var wasManualControl: Boolean = false
    private var wasSimulating: Boolean = false
    private var hadViewport: Boolean = false
    private var lastOrientationMode: MapOrientationMode? = null
    private var hasCenteredIdleLocation: Boolean = false
    private var navsdkFollowActive: Boolean = false
    private var followLostAtMs: Long? = null
    private var followRetryJob: Job? = null
    private val followRetryFlow = MutableStateFlow(0)

    private val isManualControl: Boolean
        get() = panModeFlow.value || mapRenderer.userCameraOverride.value

    /** m1：抵達目的地後即使行程未停，也退回非導航通道（RoutingInfo 與時間路程膠囊移除） */
    private val isNavigationChannelActive: Boolean
        get() = currentMode == CarMapMode.NAVIGATING && !arrivalHandled

    init {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(mapRenderer)
        // v1.4.4：底部時間路程膠囊 X 鍵 → 結束導航（僅導航通道有效，巡航／待命不受影響）
        mapRenderer.setOnCancelNavigationClickListener {
            if (isNavigationChannelActive) deps.stopTrip()
        }

        observePipelines()

        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onResume(owner: LifecycleOwner) {
                    // m-7：使用者剛於手機授予定位權限後回到車機，立即啟用定位層並重試初始定位
                    syncLocationPermissionAndRetryIfNeeded(lastAttachedCanvas)
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    // M2.1-T1 / N1 / m4：絕不於 CarMapScreen.onDestroy() 呼叫 deps.stopTrip()，
                    // 車機發起行程之清理統一由 MotoCarSession.onDestroy -> deps.stopCarInitiatedTrip() 負責
                    alertPresenter.dismissCurrent()
                    runCatching {
                        carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
                    }
                    endCarNavigationSession()
                    mapRenderer.setOnCancelNavigationClickListener(null)
                    mapRenderer.setBottomStatusBarState(CarBottomStatusBarState())
                    lastBottomState = null
                    mapRenderer.release()
                    scope.cancel()
                }
            },
        )
    }

    internal fun currentModeForTest(): CarMapMode = currentMode
    internal fun carContextForTest(): CarContext = carContext
    internal fun navigationStartedSentForTest(): Boolean = navigationStartedSent
    internal fun bottomStatusBarStateForTest(): CarBottomStatusBarState? = lastBottomState

    private fun startCarNavigationSession() {
        arrivalHandled = false
        awaitingNewGuidance = false
        if (!navigationStartedSent) {
            runCatching {
                carContext.getCarService(NavigationManager::class.java).navigationStarted()
                navigationStartedSent = true
            }
        }
    }

    private fun handleArrival() {
        arrivalHandled = true
        awaitingNewGuidance = false
        runCatching {
            CarToast.makeText(carContext, "已抵達目的地", CarToast.LENGTH_LONG).show()
        }
        endCarNavigationSession()
        currentGuidance = null
        alertPresenter.dismissCurrent()
        // 抵達：移除時間路程膠囊（測速膠囊保留），左上 RoutingInfo 同步撤除
        refreshBottomStatusBar()
        invalidate()
    }

    private fun toastNoticeIfNew(notice: String?) {
        val text = notice?.takeIf { it.isNotBlank() }
        if (text != null && text != lastToastedNotice) {
            runCatching {
                CarToast.makeText(carContext, text, CarToast.LENGTH_SHORT).show()
            }
        }
        lastToastedNotice = text
    }

    private fun endCarNavigationSession() {
        if (navigationStartedSent) {
            runCatching {
                carContext.getCarService(NavigationManager::class.java).navigationEnded()
            }
            navigationStartedSent = false
        }
    }

    private fun launchInitialLocationIfNeeded() {
        if (deps.realLatestFix.value != null) return
        if (!deps.hasLocationPermission()) return
        if (initialLocationJob?.isActive == true) return
        initialLocationJob = scope.launch {
            runCatching { deps.ensureInitialLocationForCar() }
        }
    }

    private fun syncLocationPermissionAndRetryIfNeeded(canvas: MapCanvas?) {
        val hasPerm = deps.hasLocationPermission()
        if (!hasPerm) {
            lastLocationPermissionGranted = false
            return
        }
        val permissionJustGranted = !lastLocationPermissionGranted
        lastLocationPermissionGranted = true
        if (permissionJustGranted) {
            canvas?.setMyLocationEnabled(true)
            hasAttemptedInitialLocationOnCurrentCanvas = true
            launchInitialLocationIfNeeded()
        }
    }

    private fun observePipelines() {
        // 0. 車機啟動且尚無真實定位時，主動執行一次輕量單次定位（絕不啟動前景服務），避免停留於 (0,0) 世界地圖
        // m-7：若首次逾時未取得定位，在畫布重新掛載或使用者剛授予定位權限時允許再觸發一次，不鎖死只試一次
        lastLocationPermissionGranted = deps.hasLocationPermission()
        if (lastLocationPermissionGranted) {
            hasAttemptedInitialLocationOnCurrentCanvas = true
            launchInitialLocationIfNeeded()
        }

        // 1. 三態自動切換與 NavigationManager 生命週期同步
        scope.launch {
            var initialized = false
            combine(deps.isTripActive, deps.activeDestination) { active, dest ->
                active to dest
            }.collect { (active, dest) ->
                val newMode = CarMapModeResolver.resolve(active, dest)
                val modeChanged = !initialized || newMode != currentMode
                // M2.3：開始導航時解除先前的拖曳暫停，讓畫面立即聚焦路口（Pan 模式中則維持）
                val startsNavigation = initialized && modeChanged && newMode == CarMapMode.NAVIGATING
                initialized = true
                currentMode = newMode
                if (startsNavigation) mapRenderer.clearUserCameraOverride()

                if (newMode == CarMapMode.NAVIGATING) {
                    startCarNavigationSession()

                    // M2.1-T3：首次進入此目的地時發一次短 CarToast 確認機車路線模式
                    val destKey = dest?.let { "${it.name}|${it.point.lat}|${it.point.lng}" }
                    if (destKey != null && destKey != lastToastedDestKey) {
                        lastToastedDestKey = destKey
                        val modeText = if (deps.excludeHighway.value) "已避開國道" else "TWO_WHEELER"
                        runCatching {
                            CarToast.makeText(
                                carContext,
                                "已啟動機車導航（$modeText）",
                                CarToast.LENGTH_SHORT,
                            ).show()
                        }
                    }

                    // 同步已存在的最新指引（例如手機已開導航再插車機）
                    val latestGuidance = deps.navigationEngine.guidance.value
                    if (latestGuidance != null) {
                        currentGuidance = latestGuidance
                        updateCarNavigationManager(latestGuidance)
                        toastNoticeIfNew(latestGuidance.rerouteNotice)
                    }
                    refreshBottomStatusBar()
                    invalidate()
                } else {
                    lastToastedDestKey = null
                    arrivalHandled = false
                    awaitingNewGuidance = false
                    lastToastedNotice = null
                    lastToastedWaypointArrived = null
                    currentGuidance = null
                    endCarNavigationSession()
                    alertPresenter.dismissCurrent()

                    // 離開導航切回 IDLE/CRUISE：撤除時間路程膠囊，保留進行中的測速提醒
                    refreshBottomStatusBar()
                    if (modeChanged) invalidate()
                }
            }
        }

        // 2. 導航中轉彎指引與 ETA 更新（僅 NAVIGATING 態生效）
        scope.launch {
            deps.navigationEngine.guidance.collect { state ->
                if (currentMode != CarMapMode.NAVIGATING) return@collect
                if (arrivalHandled) {
                    // m1：抵達後引擎指引歸零、再出現新的行駛指引，才視為重新開始導航
                    if (state == null) {
                        awaitingNewGuidance = true
                        return@collect
                    }
                    if (!awaitingNewGuidance || state.phase == GuidanceState.Phase.ARRIVED) return@collect
                    startCarNavigationSession()
                }
                if (state?.phase == GuidanceState.Phase.ARRIVED) {
                    handleArrival()
                    return@collect
                }
                currentGuidance = state
                updateCarNavigationManager(state)
                toastNoticeIfNew(state?.rerouteNotice)
                val stopArrived = state?.waypointArrivedName?.takeIf { it.isNotBlank() }
                if (stopArrived != null && stopArrived != lastToastedWaypointArrived) {
                    lastToastedWaypointArrived = stopArrived
                    runCatching {
                        CarToast.makeText(
                            carContext,
                            "已抵達停靠點：$stopArrived，繼續前往下一站",
                            CarToast.LENGTH_SHORT,
                        ).show()
                    }
                } else if (stopArrived == null) {
                    lastToastedWaypointArrived = null
                }
                refreshBottomStatusBar()
                invalidate()
            }
        }

        // 3. v1.4.4：測速提醒三態一律走底部狀態列測速膠囊（區間進行中同步更新均速／寬限）
        scope.launch {
            deps.activeSectionSpeed.collect { refreshBottomStatusBar() }
        }
        scope.launch {
            combine(deps.activeCameraAlert, deps.alertPreferences) { alert, prefs ->
                alert to prefs
            }.collect { refreshBottomStatusBar() }
        }

        // 5. 雙變體地圖渲染、fallback 折線繪製、鏡頭跟隨與單一測速標記
        // v1.6.0：測速資料版本併入定位流，資料更新後即使未移動也會重新查詢標記
        val fixesFlow = combine(deps.latestFix, deps.realLatestFix, deps.cameraDataVersion) { displayFix, realFix, version ->
            Triple(displayFix, realFix, version)
        }
        val baseMapFlow = combine(
            mapRenderer.canvas,
            fixesFlow,
            deps.activeCameraAlert,
            deps.excludeHighway,
            deps.alertPreferences,
        ) { canvas, fixes, activeAlert, excludeHighway, prefs ->
            BaseMapSnapshot(canvas, fixes.first, fixes.second, activeAlert, excludeHighway, prefs, fixes.third)
        }
        val routeStateFlow = combine(
            deps.activeRoutePoints,
            deps.activeDestination,
            deps.activeWaypoints,
            deps.isTripActive,
            deps.isSimulating,
        ) { routePoints, destination, waypoints, tripActive, simulating ->
            RouteRenderSnapshot(routePoints, destination, waypoints, tripActive, simulating)
        }

        val turnHintFlow = deps.navigationEngine.guidance
            .map { it?.let { g -> TurnHint(g.phase, g.maneuver, g.distanceToStepM) } }
            .distinctUntilChanged()
        val cameraControlFlow = combine(
            combine(
                mapRenderer.viewportMetrics,
                mapRenderer.userCameraOverride,
                panModeFlow,
                turnHintFlow,
                followRetryFlow,
            ) { viewport, userOverride, panMode, turn, followRetry ->
                CameraControlSnapshot(viewport, userOverride, panMode, turn, followRetry)
            },
            deps.mapOrientationMode,
        ) { control, orientation -> control.copy(orientation = orientation) }

        // M3-T4：同步自訂地圖自車圖示偏好至車機 MapCanvas（手機一改樣式／顏色立即生效）
        scope.launch {
            combine(mapRenderer.canvas, deps.vehicleIconPreferences) { canvas, iconPrefs ->
                canvas to iconPrefs
            }.collect { (canvas, iconPrefs) ->
                canvas?.setVehicleIconPreferences(iconPrefs)
            }
        }

        // SDK 非因手勢停止跟車：不進入手動控制，節流間隔後自動恢復（停車無新定位時亦同）
        scope.launch {
            mapRenderer.nativeFollowLostCount.drop(1).collect { onNativeFollowLost() }
        }

        // v1.4.3：車機 viewport 診斷快照轉交手機診斷頁（保留最近一次，Surface 釋放後不清除）
        scope.launch {
            mapRenderer.viewportDiagnostics.filterNotNull().collect { deps.publishCarViewportDiagnostics(it) }
        }

        // 置中鍵隨手動控制狀態出現／消失
        scope.launch {
            mapRenderer.userCameraOverride.drop(1).collect { invalidate() }
        }

        // M3.1-T4：手機端切換朝向時同步更新車機 ActionStrip 按鍵文字／圖示
        scope.launch {
            deps.mapOrientationMode.drop(1).distinctUntilChanged().collect { invalidate() }
        }

        scope.launch {
            combine(baseMapFlow, routeStateFlow, cameraControlFlow) { base, route, control ->
                Triple(base, route, control)
            }.collect { (base, route, control) ->
                val canvas = base.canvas ?: return@collect
                val mode = CarMapModeResolver.resolve(route.isTripActive, route.destination)

                val isNavsdk = deps.engineFlavor == "navsdk"
                if (canvas !== lastAttachedCanvas) {
                    val isReattach = lastAttachedCanvas != null
                    lastAttachedCanvas = canvas
                    lastMarkerRenderKey = null
                    lastRouteRenderKey = null
                    lastCustomVehicleMarkerActive = null
                    hasCenteredIdleLocation = false
                    if (isReattach) {
                        hasAttemptedInitialLocationOnCurrentCanvas = false
                    }
                    val hasPerm = deps.hasLocationPermission()
                    if (hasPerm) {
                        canvas.setMyLocationEnabled(true)
                        val permissionJustGranted = !lastLocationPermissionGranted
                        lastLocationPermissionGranted = true
                        if (permissionJustGranted || !hasAttemptedInitialLocationOnCurrentCanvas) {
                            hasAttemptedInitialLocationOnCurrentCanvas = true
                            launchInitialLocationIfNeeded()
                        }
                    } else {
                        lastLocationPermissionGranted = false
                    }
                    if (!isNavsdk) canvas.setFollowMyLocation(true)
                    wasStillIdle = false
                } else {
                    syncLocationPermissionAndRetryIfNeeded(canvas)
                }

                canvas.setDarkMode(carContext.isDarkMode)
                refreshBottomStatusBar()

                // 補齊 fallback 車機路線折線與編號停靠點繪製與離開導航清除
                if (!isNavsdk) {
                    val wpKey = route.waypoints.joinToString(";") { "${it.point.lat},${it.point.lng}" }
                    val routeKey = if (mode == CarMapMode.NAVIGATING) {
                        val pts = route.routePoints
                        val first = pts.firstOrNull()
                        val last = pts.lastOrNull()
                        "nav:${pts.size}:${first?.lat},${first?.lng}:${last?.lat},${last?.lng}:${route.destination?.point?.lat},${route.destination?.point?.lng}|wp=$wpKey"
                    } else {
                        "none"
                    }
                    if (routeKey != lastRouteRenderKey) {
                        lastRouteRenderKey = routeKey
                        if (mode == CarMapMode.NAVIGATING) {
                            canvas.setRoutePolyline(
                                route.routePoints,
                                route.destination?.point,
                                route.waypoints.map { it.point },
                            )
                        } else {
                            canvas.setRoutePolyline(emptyList(), null, emptyList())
                        }
                    }
                }

                // M1 / M-3：待命且非模擬時無即時定位管線，暫不掛載靜止的自訂自車 Marker（保留原生藍點隨 GPS 移動）；
                // 一旦進入 CRUISE / NAVIGATING / 模擬演練，立即啟用自訂紫色機車 Marker 並同步即時座標與航向
                val stillIdle = mode == CarMapMode.IDLE && !route.isSimulating
                val customMarkerActive = !stillIdle
                if (lastCustomVehicleMarkerActive != customMarkerActive) {
                    lastCustomVehicleMarkerActive = customMarkerActive
                    canvas.setCustomVehicleMarkerActive(customMarkerActive)
                }
                val fix = if (stillIdle) base.realFix else base.fix
                if (customMarkerActive && fix != null) {
                    canvas.updateVehiclePose(fix.point, fix.bearingDeg)
                }
                updateCamera(canvas, mode, route.isSimulating, stillIdle, fix, control)

                // 測速標記：預設平常 0 標記、進入 500m 畫該 1 支、通過歸零
                if (base.cameraDataVersion != lastCameraDataVersion) {
                    // 測速資料整批更新：清掉標記快取鍵，強制以新資料重查
                    lastCameraDataVersion = base.cameraDataVersion
                    lastMarkerRenderKey = null
                }
                val resolution = CarCameraMarkerPolicy.resolveMarkers(
                    prefs = base.prefs,
                    activeAlert = base.activeAlert,
                    lastRenderKey = lastMarkerRenderKey,
                )
                if (resolution != null) {
                    lastMarkerRenderKey = resolution.renderKey
                    canvas.setCameraMarkers(resolution.markers)
                }
            }
        }
    }

    /**
     * M2.3：速度感應鏡頭。手動控制中完全不動鏡頭；navsdk 實車僅在核准倍率改變（或尚未跟隨）時
     * 呼叫原生跟車，fallback 與模擬演練則自行移動鏡頭。
     */
    private fun updateCamera(
        canvas: MapCanvas,
        mode: CarMapMode,
        simulating: Boolean,
        stillIdle: Boolean,
        fix: GeoFix?,
        control: CameraControlSnapshot,
    ) {
        // M3.1-T4：朝向偏好一律先下發至 MapCanvas（手動控制中也記住，恢復跟車即套用）
        val orientation = control.orientation
        val orientationChanged = orientation != lastOrientationMode
        if (orientationChanged || canvas !== lastCameraCanvas) canvas.setMapOrientationMode(orientation)
        lastOrientationMode = orientation
        if (isManualControl) {
            wasManualControl = true
            navsdkFollowActive = false
            return
        }
        val isNavsdk = deps.engineFlavor == "navsdk"
        if (stillIdle && !wasStillIdle && !isNavsdk) canvas.setFollowMyLocation(true)
        wasStillIdle = stillIdle

        val cameraMode = when (mode) {
            CarMapMode.IDLE -> CameraFollowMode.IDLE
            CarMapMode.CRUISE -> CameraFollowMode.CRUISE
            CarMapMode.NAVIGATING -> CameraFollowMode.NAVIGATING
        }
        // 模擬與實車的速度樣本不可混用
        val simulationChanged = simulating != wasSimulating
        if (simulationChanged) zoomPolicy.resetAll()
        val viewportJustReady = control.viewport != null && !hadViewport
        val force = canvas !== lastCameraCanvas ||
            cameraMode != lastCameraMode ||
            wasManualControl ||
            simulationChanged ||
            viewportJustReady ||
            orientationChanged
        if (force) {
            zoomPolicy.resetThrottle()
            navsdkFollowActive = false
            followLostAtMs = null
        }
        lastCameraCanvas = canvas
        lastCameraMode = cameraMode
        wasManualControl = false
        wasSimulating = simulating
        hadViewport = control.viewport != null

        val decision = zoomPolicy.evaluate(
            AutoZoomInput(
                mode = cameraMode,
                rawSpeedMps = fix?.speedMps,
                accuracyM = fix?.accuracyM ?: 0f,
                bearingDeg = fix?.bearingDeg,
                nowMs = nowProvider(),
                viewport = control.viewport,
                guidancePhase = control.turn?.phase,
                maneuver = control.turn?.maneuver,
                distanceToStepM = control.turn?.distanceToStepM,
                forceImmediate = force,
                sampleTimeMs = fix?.timeMs,
            ),
        )

        if (isNavsdk && !simulating) {
            // IDLE 首次取得真實座標時先直接飛到目前所在地，避免 Navigation SDK 尚未鎖定前地圖停在 (0,0) 世界地圖
            val idlePoint = fix?.point
            if (cameraMode == CameraFollowMode.IDLE && idlePoint != null && !hasCenteredIdleLocation) {
                hasCenteredIdleLocation = true
                canvas.moveCamera(idlePoint, decision.targetZoom)
                navsdkFollowActive = false
            }
            val lostAt = followLostAtMs
            if (lostAt != null) {
                if (nowProvider() - lostAt < FOLLOW_RESUME_DELAY_MS) return
                followLostAtMs = null
                navsdkFollowActive = false
            }
            if (decision.shouldApplyZoom || !navsdkFollowActive) {
                navsdkFollowActive = canvas.followMyLocation(decision.targetZoom)
            }
            if (navsdkFollowActive) return
        } else {
            navsdkFollowActive = false
        }

        // 自行移動鏡頭（fallback、模擬演練，或原生跟車尚未就緒的降級路徑）
        val center = fix?.point ?: return
        if (cameraMode == CameraFollowMode.IDLE) {
            canvas.setCameraLookAheadBias(false)
            canvas.moveCamera(center, decision.targetZoom)
        } else {
            // M3.1-T4：正北朝上時鏡頭固定 bearing 0 且不做行進方向前瞻偏置
            val northUp = orientation == MapOrientationMode.NORTH_UP
            canvas.setCameraLookAheadBias(!northUp)
            canvas.moveNavigationCamera(
                center,
                if (northUp) 0f else decision.resolvedBearingDeg,
                decision.targetZoom,
                decision.tiltDeg,
            )
        }
    }

    private fun onNativeFollowLost() {
        navsdkFollowActive = false
        followLostAtMs = nowProvider()
        followRetryJob?.cancel()
        followRetryJob = scope.launch {
            delay(FOLLOW_RESUME_DELAY_MS + FOLLOW_RETRY_MARGIN_MS)
            followRetryFlow.update { it + 1 }
        }
    }

    private fun onPanModeChanged(inPanMode: Boolean) {
        if (!inPanMode) mapRenderer.clearUserCameraOverride()
        panModeFlow.value = inPanMode
        invalidate()
    }

    private fun recenter() {
        mapRenderer.clearUserCameraOverride()
        invalidate()
    }

    /** v1.4.4：重新組裝底部整合狀態列並推送至渲染器 Overlay（結構相等時略過） */
    private fun refreshBottomStatusBar() {
        val next = CarBottomStatusBarBuilder.build(
            mode = currentMode,
            guidance = currentGuidance,
            arrived = arrivalHandled,
            activeAlert = deps.activeCameraAlert.value,
            section = deps.activeSectionSpeed.value,
            prefs = deps.alertPreferences.value,
            darkMode = carContext.isDarkMode,
            // v1.5.0：Car API < 5 無 onClick(x, y) Surface 回呼，X 鍵點了也無效 → 不顯示
            showCancelButton = carContext.carAppApiLevel >= MIN_CAR_API_FOR_SURFACE_CLICK,
        )
        if (next == lastBottomState) return
        lastBottomState = next
        mapRenderer.setBottomStatusBarState(next)
    }

    private data class BaseMapSnapshot(
        val canvas: MapCanvas?,
        val fix: GeoFix?,
        val realFix: GeoFix?,
        val activeAlert: ActiveCameraAlert?,
        val excludeHighway: Boolean,
        val prefs: SpeedCamAlertPreferences,
        val cameraDataVersion: Long,
    )

    private data class RouteRenderSnapshot(
        val routePoints: List<GeoPoint>,
        val destination: Destination?,
        val waypoints: List<Destination>,
        val isTripActive: Boolean,
        val isSimulating: Boolean,
    )

    private data class TurnHint(
        val phase: GuidanceState.Phase,
        val maneuver: Maneuver,
        val distanceToStepM: Int,
    )

    private data class CameraControlSnapshot(
        val viewport: CarViewportMetrics?,
        val userOverride: Boolean,
        val panMode: Boolean,
        val turn: TurnHint?,
        val followRetry: Int,
        val orientation: MapOrientationMode = MapOrientationMode.DEFAULT,
    )

    private fun updateCarNavigationManager(state: GuidanceState?) {
        if (state == null || !navigationStartedSent) return
        val navManager = runCatching {
            carContext.getCarService(NavigationManager::class.java)
        }.getOrNull() ?: return

        val tripBuilder = Trip.Builder()
        if (state.phase == GuidanceState.Phase.REROUTING) {
            tripBuilder.setLoading(true)
        } else if (state.hasStepInfo) {
            val routing = CarManeuverMapper.toRoutingInfo(state)
            val estimate = CarManeuverMapper.toTravelEstimate(state)
            routing.currentStep?.let { step ->
                tripBuilder.addStep(step, estimate)
            }
            state.roadName?.takeIf { it.isNotBlank() }?.let { tripBuilder.setCurrentRoad(it) }
        } else {
            return
        }
        runCatching { navManager.updateTrip(tripBuilder.build()) }
    }

    internal companion object {
        private const val FOLLOW_RESUME_DELAY_MS = 1_500L
        private const val FOLLOW_RETRY_MARGIN_MS = 50L

        /** SurfaceCallback.onClick(x, y) 自 Car API 5 起才提供；低於此等級不顯示底部 X 取消鍵。 */
        const val MIN_CAR_API_FOR_SURFACE_CLICK: Int = 5
    }

    /** M3.1-T4：ActionStrip 中間的地圖朝向切換鍵（車頭朝上 ↔ 正北朝上），與手機端雙向同步 */
    private fun buildOrientationAction(): Action {
        val mode = deps.mapOrientationMode.value
        val iconRes = when (mode) {
            MapOrientationMode.HEADING_UP -> R.drawable.ic_car_heading_up
            MapOrientationMode.NORTH_UP -> R.drawable.ic_car_north_up
        }
        return Action.Builder()
            .setTitle(mode.shortLabel)
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, iconRes)).build())
            .setOnClickListener {
                val next = deps.toggleMapOrientationMode()
                runCatching {
                    CarToast.makeText(carContext, "已切換：${next.displayName}", CarToast.LENGTH_SHORT).show()
                }
                invalidate()
            }
            .build()
    }

    override fun onGetTemplate(): Template {
        val secondaryTitle = when (currentMode) {
            CarMapMode.IDLE -> "開始巡航"
            CarMapMode.CRUISE -> "結束巡航"
            CarMapMode.NAVIGATING -> "結束導航"
        }

        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(if (voiceEnabled) "語音開" else "靜音")
                    .setOnClickListener {
                        voiceEnabled = !voiceEnabled
                        deps.navigationEngine.setVoiceEnabled(voiceEnabled)
                        deps.speechArbiter.setVoiceEnabled(voiceEnabled)
                        invalidate()
                    }
                    .build(),
            )
            .addAction(buildOrientationAction())
            .addAction(
                Action.Builder()
                    .setTitle(secondaryTitle)
                    .setOnClickListener {
                        when (currentMode) {
                            CarMapMode.IDLE -> {
                                val res = deps.startCruiseTrip()
                                if (res.isFailure) {
                                    val msg = res.exceptionOrNull()?.message
                                        ?: "請先於手機授予定位權限後再開始巡航"
                                    runCatching {
                                        CarToast.makeText(carContext, msg, CarToast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            CarMapMode.CRUISE, CarMapMode.NAVIGATING -> {
                                deps.stopTrip()
                            }
                        }
                    }
                    .build(),
            )
            .build()

        val builder = NavigationTemplate.Builder()
            .setActionStrip(actionStrip)

        if (carContext.carAppApiLevel >= 2) {
            val mapStrip = ActionStrip.Builder().addAction(Action.PAN)
            // 未經 Pan 鍵直接拖曳／縮放時提供置中鍵（地圖按鍵列僅允許圖示）
            if (mapRenderer.userCameraOverride.value && !panModeFlow.value) {
                mapStrip.addAction(
                    Action.Builder()
                        .setIcon(
                            CarIcon.Builder(
                                IconCompat.createWithResource(carContext, R.drawable.ic_car_recenter),
                            ).build(),
                        )
                        .setOnClickListener { recenter() }
                        .build(),
                )
            }
            builder.setMapActionStrip(mapStrip.build())
            builder.setPanModeListener { inPanMode -> onPanModeChanged(inPanMode) }
        }

        // v1.4.4：時間路程與測速提醒改由底部整合狀態列顯示，不再設定原生 TravelEstimate／MessageInfo
        if (isNavigationChannelActive) {
            val g = currentGuidance
            if (g != null && (g.phase == GuidanceState.Phase.REROUTING || g.hasStepInfo)) {
                builder.setNavigationInfo(CarManeuverMapper.toRoutingInfo(g))
            }
        }

        return builder.build()
    }
}
