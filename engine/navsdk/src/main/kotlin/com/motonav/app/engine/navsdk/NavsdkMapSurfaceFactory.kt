package com.motonav.app.engine.navsdk

import android.Manifest
import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.car.app.CarContext
import androidx.car.app.SurfaceContainer
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.FollowMyLocationOptions
import com.google.android.gms.maps.model.JointType
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.MapColorScheme
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.Polyline
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.gms.maps.model.RoundCap
import com.google.android.libraries.navigation.NavigationView
import com.google.android.libraries.navigation.NavigationViewForAuto
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.navapi.CameraMarker
import com.motonav.app.core.navapi.CarCanvasDiagnosticSample
import com.motonav.app.core.navapi.CarBottomBarLayout
import com.motonav.app.core.navapi.CarBottomStatusBarGeometry
import com.motonav.app.core.navapi.CarBottomStatusBarState
import com.motonav.app.core.navapi.CarMapRenderer
import com.motonav.app.core.navapi.CarSurfaceGeometry
import com.motonav.app.core.navapi.CarViewportDiagnosticSnapshot
import com.motonav.app.core.navapi.CarViewportDiagnostics
import com.motonav.app.core.navapi.CarViewportLogGate
import com.motonav.app.core.navapi.CarViewportMetrics
import com.motonav.app.core.navapi.MapPadding
import com.motonav.app.core.navapi.MapCanvas
import com.motonav.app.core.navapi.MapSurfaceFactory
import com.motonav.app.core.navapi.NavsdkMyLocationSyncAction
import com.motonav.app.core.navapi.PhoneMapController
import com.motonav.app.core.navapi.SurfaceArea
import com.motonav.app.core.navapi.VehicleIconRenderer
import com.motonav.app.core.navapi.VehicleMarkerAnimator
import com.motonav.app.core.navapi.VehicleMarkerIconKey
import com.motonav.app.core.navapi.VehicleMarkerPolicy
import com.motonav.app.core.navapi.WaypointMarkerRenderer
import com.motonav.app.feature.speedcam.CarBottomStatusBarView
import com.motonav.app.feature.speedcam.SpeedCamMarkerRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class NavsdkMapCanvas(
    private val context: Context,
    private val markerRenderer: SpeedCamMarkerRenderer,
) : MapCanvas {
    private val appContext = context.applicationContext
    private val density = context.resources.displayMetrics.density
    private val mainHandler = Handler(Looper.getMainLooper())
    private val waypointRenderer = WaypointMarkerRenderer(context)
    private val vehicleIconRenderer = VehicleIconRenderer(context)
    private val vehicleAnimator = VehicleMarkerAnimator()
    private var googleMap: GoogleMap? = null
    private val markers = HashMap<Long, Marker>()
    private var routePolyline: Polyline? = null
    private var destinationMarker: Marker? = null
    private val waypointMarkers = mutableListOf<Marker>()
    private var vehicleMarker: Marker? = null

    private var pendingMarkers: List<CameraMarker> = emptyList()
    private var pendingRoutePoints: List<GeoPoint> = emptyList()
    private var pendingDestination: GeoPoint? = null
    private var pendingWaypoints: List<GeoPoint> = emptyList()
    private var pendingFitBounds: Pair<List<GeoPoint>, Int>? = null
    private var vehicleIconPrefs: VehicleIconPreferences = VehicleIconPreferences()
    private var customVehicleMarkerActive: Boolean = true
    private var renderedVehicleIconKey: VehicleMarkerIconKey? = null
    private var lastVehiclePoint: GeoPoint? = null
    private var lastVehicleBearingDeg: Float? = null
    private var darkMode: Boolean = false
    private var padding = intArrayOf(0, 0, 0, 0)
    private var followMyLocation: Boolean = true
    private var myLocationEnabled: Boolean = false
    private var userGestureListener: (() -> Unit)? = null
    private val followState = NavsdkFollowState()
    private var followLostListener: (() -> Unit)? = null
    private var orientationMode: MapOrientationMode = MapOrientationMode.DEFAULT
    private var startingFollow = false
    private var lastNativeDotPulseAtMs = 0L
    private val paddingSync = NavsdkPaddingSyncState()
    private var lastVehicleProjectionAtMs = 0L
    private var lastVehicleScreenX: Int? = null
    private var lastVehicleScreenY: Int? = null

    fun setOnFollowLostListener(listener: (() -> Unit)?) {
        followLostListener = listener
    }

    /** 車機手勢即將移動鏡頭：由渲染器自行標記手動控制，不再依賴 SDK 停止跟車回呼 */
    fun onUserGestureStarted() {
        followState.onProgrammaticStop()
    }

    fun attach(map: GoogleMap) {
        runOnUi {
            googleMap = map
            paddingSync.reset()
            map.mapColorScheme = if (darkMode) MapColorScheme.DARK else MapColorScheme.LIGHT
            map.setPadding(padding[0], padding[1], padding[2], padding[3])
            enforceMyLocationVisibilityLocked(map, pulseIfNeeded = false)
            applyGestureListenerLocked(map)
            applyFollowCallbackLocked(map)
            renderMarkersLocked(pendingMarkers)
            renderRoutePolylineLocked(pendingRoutePoints, pendingDestination, pendingWaypoints)
            refreshVehicleMarkerLocked(animate = false)
            val bounds = pendingFitBounds
            if (bounds != null) {
                applyFitBoundsLocked(map, bounds.first, bounds.second)
            } else if (followMyLocation) {
                startFollowLocked(map, followState.zoomLevel)
            }
        }
    }

    fun detach() {
        runOnUi {
            markers.values.forEach { runCatching { it.remove() } }
            markers.clear()
            runCatching { routePolyline?.remove() }
            routePolyline = null
            runCatching { destinationMarker?.remove() }
            destinationMarker = null
            waypointMarkers.forEach { runCatching { it.remove() } }
            waypointMarkers.clear()
            vehicleAnimator.reset()
            runCatching { vehicleMarker?.remove() }
            vehicleMarker = null
            renderedVehicleIconKey = null
            runCatching { googleMap?.setOnCameraMoveStartedListener(null) }
            followState.onProgrammaticStop()
            followLostListener = null
            runCatching { googleMap?.setOnFollowMyLocationCallback(null) }
            googleMap = null
            paddingSync.reset()
            lastVehicleProjectionAtMs = 0L
            lastVehicleScreenX = null
            lastVehicleScreenY = null
        }
    }

    /**
     * v1.4.3：車機 viewport 診斷取樣（主執行緒）。自車螢幕座標以地圖投影換算，
     * 節流至少 [CarViewportDiagnostics.MIN_INTERVAL_MS] 才重算一次，不影響幀率。
     */
    fun diagnosticSample(): CarCanvasDiagnosticSample {
        val now = SystemClock.elapsedRealtime()
        val point = lastVehiclePoint
        if (point == null) {
            // 尚無自車定位點：不可退回投影鏡頭中心（會誤顯示為已置中），回報 null；下一個定位點立即投影
            lastVehicleProjectionAtMs = 0L
            lastVehicleScreenX = null
            lastVehicleScreenY = null
        } else if (lastVehicleProjectionAtMs == 0L || now - lastVehicleProjectionAtMs >= CarViewportDiagnostics.MIN_INTERVAL_MS) {
            lastVehicleProjectionAtMs = now
            val map = googleMap
            val screen = runCatching {
                map?.projection?.toScreenLocation(LatLng(point.lat, point.lng))
            }.getOrNull()
            lastVehicleScreenX = screen?.x
            lastVehicleScreenY = screen?.y
        }
        return CarCanvasDiagnosticSample(
            cameraFollowActive = followState.isFollowExpected,
            paddingSyncedAfterNavReady = paddingSync.paddingSyncedAfterNavReady,
            targetZoom = followState.zoomLevel,
            vehicleScreenX = lastVehicleScreenX,
            vehicleScreenY = lastVehicleScreenY,
        )
    }

    override fun setCameraMarkers(markers: List<CameraMarker>) {
        runOnUi {
            pendingMarkers = markers
            renderMarkersLocked(markers)
        }
    }

    override fun setDarkMode(dark: Boolean) {
        runOnUi {
            if (darkMode == dark) return@runOnUi
            darkMode = dark
            googleMap?.mapColorScheme = if (dark) MapColorScheme.DARK else MapColorScheme.LIGHT
            renderMarkersLocked(pendingMarkers)
            refreshVehicleMarkerLocked(animate = false)
        }
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        runOnUi {
            padding = intArrayOf(left, top, right, bottom)
            paddingSync.onPaddingSet(left, top, right, bottom)
            googleMap?.setPadding(left, top, right, bottom)
        }
    }

    override fun moveCamera(center: GeoPoint, zoom: Float) {
        runOnUi {
            followState.onProgrammaticStop()
            pendingFitBounds = null
            runCatching {
                googleMap?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(center.lat, center.lng), zoom))
            }
        }
    }

    override fun moveNavigationCamera(
        center: GeoPoint,
        bearingDeg: Float?,
        zoom: Float,
        tiltDeg: Float,
    ) {
        runOnUi {
            followState.onProgrammaticStop()
            pendingFitBounds = null
            val map = googleMap ?: return@runOnUi
            val builder = CameraPosition.Builder()
                .target(LatLng(center.lat, center.lng))
                .zoom(zoom)
                .tilt(tiltDeg.coerceIn(0f, 67.5f))
            if (bearingDeg != null && !bearingDeg.isNaN()) {
                builder.bearing(((bearingDeg % 360f) + 360f) % 360f)
            }
            runCatching {
                map.animateCamera(CameraUpdateFactory.newCameraPosition(builder.build()), 350, null)
            }
        }
    }

    override fun setFollowMyLocation(enabled: Boolean) {
        runOnUi {
            followMyLocation = enabled
            if (enabled) {
                googleMap?.let { startFollowLocked(it, followState.zoomLevel) }
            } else {
                followState.reset()
            }
        }
    }

    override fun followMyLocation(zoomLevel: Float?): Boolean {
        // 車機畫面於主執行緒呼叫，可同步回報結果；其他執行緒僅排入佇列
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { followLocked(zoomLevel) }
            return true
        }
        return followLocked(zoomLevel)
    }

    private fun followLocked(zoomLevel: Float?): Boolean {
        pendingFitBounds = null
        followMyLocation = true
        followState.requestZoom(zoomLevel)
        val map = googleMap ?: return true // attach() 時補套
        return startFollowLocked(map, followState.zoomLevel)
    }

    /**
     * Navigator 尚未初始化時 SDK 會拋 ApiIllegalStateException，回傳 false 交由呼叫端降級。
     * M3.1：一律 2D 正俯視（TOP_DOWN_HEADING_UP / TOP_DOWN_NORTH_UP，tilt = 0），
     * 成功後以 true → false 脈衝壓掉 SDK 首次跟車暗中重開的原生導航箭頭。
     */
    private fun startFollowLocked(map: GoogleMap, zoomLevel: Float?): Boolean {
        val perspective = NavsdkCameraPerspectives.forMode(orientationMode)
        startingFollow = true
        val ok = try {
            runCatching {
                if (zoomLevel != null) {
                    map.followMyLocation(
                        perspective,
                        FollowMyLocationOptions.builder().setZoomLevel(zoomLevel).build(),
                    )
                } else {
                    map.followMyLocation(perspective)
                }
            }.isSuccess
        } finally {
            startingFollow = false
        }
        if (ok) followState.onFollowStarted() else followState.onProgrammaticStop()
        if (ok) enforceMyLocationVisibilityLocked(map, pulseIfNeeded = true)
        if (ok) reapplyPaddingAfterNavReadyLocked(map, NavsdkPaddingSyncState.Trigger.START_FOLLOW)
        return ok
    }

    /**
     * v1.4.3：Navigation SDK 8.1.0 冷啟動競態補套 —— NavigationView 非同步註冊 padding 監聽器，
     * 且相等快取會吞掉 Navigator 就緒前的首次 setPadding。startFollow 成功與 SDK 回報開始跟車
     * 兩條路徑各以 1px cache-bust（bottom + 1 → 原值）重套一次，讓跟車相機與實際 padding 同步；
     * 各路徑補套後不再擾動。
     */
    private fun reapplyPaddingAfterNavReadyLocked(map: GoogleMap, trigger: NavsdkPaddingSyncState.Trigger) {
        paddingSync.reapplyAfterNavReady(trigger) { left, top, right, bottom ->
            runCatching { map.setPadding(left, top, right, bottom) }
        }
    }

    override fun setMapOrientationMode(mode: MapOrientationMode) {
        runOnUi {
            if (orientationMode == mode) return@runOnUi
            orientationMode = mode
            // 跟車中即時重套 CameraPerspective（不中斷導引與語音）；使用者手動拖曳中則等下次恢復跟車再套用
            val map = googleMap ?: return@runOnUi
            if (followMyLocation && followState.isFollowExpected && pendingFitBounds == null) {
                startFollowLocked(map, followState.zoomLevel)
            }
        }
    }

    /** M3.1：手機導航 UI 開啟等高風險時機，主動重新壓掉原生藍點／導航箭頭 */
    fun reassertNativeLocationVisibility() {
        runOnUi {
            googleMap?.let { enforceMyLocationVisibilityLocked(it, pulseIfNeeded = true) }
        }
    }

    private fun applyFollowCallbackLocked(map: GoogleMap) {
        runCatching {
            map.setOnFollowMyLocationCallback(
                object : GoogleMap.OnCameraFollowLocationCallback {
                    override fun onCameraStartedFollowingLocation() {
                        // Navigator 非同步初始化完成才觸發的首次跟車，也可能暗中重開原生箭頭
                        enforceMyLocationVisibilityLocked(map, pulseIfNeeded = true)
                        // v1.4.3：Navigator 就緒後補套一次 padding（冷啟動首次 setPadding 可能被 SDK 吞掉）
                        if (googleMap === map) {
                            reapplyPaddingAfterNavReadyLocked(map, NavsdkPaddingSyncState.Trigger.FOLLOW_CALLBACK)
                        }
                        // SDK 自行恢復跟車（例如手機原生「重新置中」鈕）可能沿用 3D 斜視：改投遞一次 2D 重套
                        if (!startingFollow && followMyLocation && !followState.isFollowExpected) {
                            mainHandler.post {
                                if (googleMap === map && followMyLocation && !followState.isFollowExpected) {
                                    startFollowLocked(map, followState.zoomLevel)
                                }
                            }
                        }
                    }

                    override fun onCameraStoppedFollowingLocation() {
                        val following = runCatching { map.isCameraFollowingMyLocation }.getOrDefault(false)
                        if (followState.isUnexpectedStop(following)) followLostListener?.invoke()
                    }
                },
            )
        }
    }

    override fun setRoutePolyline(points: List<GeoPoint>, destination: GeoPoint?) =
        setRoutePolyline(points, destination, emptyList())

    override fun setRoutePolyline(
        points: List<GeoPoint>,
        destination: GeoPoint?,
        waypoints: List<GeoPoint>,
    ) {
        runOnUi {
            pendingRoutePoints = points
            pendingDestination = destination
            pendingWaypoints = waypoints
            renderRoutePolylineLocked(points, destination, waypoints)
        }
    }

    override fun setVehicleIconPreferences(prefs: VehicleIconPreferences) {
        runOnUi {
            if (vehicleIconPrefs == prefs) return@runOnUi
            vehicleIconPrefs = prefs
            // M3.1：原生定位層永遠畫在 Marker 之上，zIndex 無法覆蓋；改為顯示自訂圖示時關閉原生藍點／箭頭
            googleMap?.let { enforceMyLocationVisibilityLocked(it, pulseIfNeeded = true) }
            refreshVehicleMarkerLocked(animate = false)
        }
    }

    override fun setCustomVehicleMarkerActive(active: Boolean) {
        runOnUi {
            if (customVehicleMarkerActive == active) return@runOnUi
            customVehicleMarkerActive = active
            if (!active) {
                lastVehiclePoint = null
                lastVehicleBearingDeg = null
            }
            googleMap?.let { enforceMyLocationVisibilityLocked(it, pulseIfNeeded = true) }
            refreshVehicleMarkerLocked(animate = false)
        }
    }

    override fun updateVehiclePose(point: GeoPoint, bearingDeg: Float?) {
        runOnUi {
            lastVehiclePoint = point
            if (bearingDeg != null && !bearingDeg.isNaN()) {
                lastVehicleBearingDeg = bearingDeg
            }
            if (!VehicleMarkerPolicy.shouldShowCustomMarker(customVehicleMarkerActive, vehicleIconPrefs)) {
                return@runOnUi
            }
            // 轉彎、重算路線後 SDK 可能再次暗中開啟原生箭頭：節流定期重壓（同一幀脈衝，零閃爍）
            val now = SystemClock.elapsedRealtime()
            if (VehicleMarkerPolicy.shouldReassertNativeDotHidden(now, lastNativeDotPulseAtMs)) {
                googleMap?.let { enforceMyLocationVisibilityLocked(it, pulseIfNeeded = true) }
            }
            refreshVehicleMarkerLocked(animate = true)
        }
    }

    override fun fitBounds(points: List<GeoPoint>, paddingPx: Int) {
        runOnUi {
            followState.onProgrammaticStop()
            if (points.isEmpty()) return@runOnUi
            pendingFitBounds = points to paddingPx
            val map = googleMap ?: return@runOnUi
            applyFitBoundsLocked(map, points, paddingPx)
        }
    }

    override fun setMyLocationEnabled(enabled: Boolean) {
        runOnUi {
            myLocationEnabled = enabled
            googleMap?.let { enforceMyLocationVisibilityLocked(it, pulseIfNeeded = true) }
        }
    }

    override fun setOnUserMapGestureListener(listener: (() -> Unit)?) {
        runOnUi {
            userGestureListener = listener
            googleMap?.let { applyGestureListenerLocked(it) }
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED

    /**
     * M3.1-T3：依 [VehicleMarkerPolicy.shouldShowNativeBlueDot] 同步原生藍點／導航箭頭。
     * SDK 首次跟車會暗中重開原生箭頭但 isMyLocationEnabled 仍回報 false（再設 false 會被吞掉），
     * 因此於高風險時機以同一幀 true → false 脈衝強制關閉；setMyLocationEnabled(false) 不會中斷 followMyLocation。
     */
    @SuppressLint("MissingPermission")
    private fun enforceMyLocationVisibilityLocked(map: GoogleMap, pulseIfNeeded: Boolean) {
        val hasPerm = hasLocationPermission()
        val shouldShow = VehicleMarkerPolicy.shouldShowNativeBlueDot(
            myLocationEnabled = myLocationEnabled,
            hasLocationPermission = hasPerm,
            customMarkerActive = customVehicleMarkerActive,
            prefs = vehicleIconPrefs,
        )
        val reported = runCatching { map.isMyLocationEnabled }.getOrDefault(false)
        when (VehicleMarkerPolicy.navsdkMyLocationSyncAction(shouldShow, reported, hasPerm, pulseIfNeeded)) {
            NavsdkMyLocationSyncAction.KEEP, NavsdkMyLocationSyncAction.KEEP_OFF -> Unit
            NavsdkMyLocationSyncAction.TURN_ON -> runCatching { map.isMyLocationEnabled = true }
            NavsdkMyLocationSyncAction.TURN_OFF -> runCatching { map.isMyLocationEnabled = false }
            NavsdkMyLocationSyncAction.PULSE_OFF -> {
                lastNativeDotPulseAtMs = SystemClock.elapsedRealtime()
                runCatching {
                    map.isMyLocationEnabled = true
                    map.isMyLocationEnabled = false
                }.onFailure { runCatching { map.isMyLocationEnabled = false } }
            }
        }
    }

    private fun applyGestureListenerLocked(map: GoogleMap) {
        val listener = userGestureListener
        if (listener == null) {
            runCatching { map.setOnCameraMoveStartedListener(null) }
        } else {
            runCatching {
                map.setOnCameraMoveStartedListener { reason ->
                    if (reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE) {
                        listener.invoke()
                    }
                }
            }
        }
    }

    private fun renderRoutePolylineLocked(
        points: List<GeoPoint>,
        destination: GeoPoint?,
        waypoints: List<GeoPoint>,
    ) {
        val map = googleMap ?: return
        runCatching { routePolyline?.remove() }
        routePolyline = null
        runCatching { destinationMarker?.remove() }
        destinationMarker = null
        waypointMarkers.forEach { runCatching { it.remove() } }
        waypointMarkers.clear()

        if (points.size >= 2) {
            val latLngs = points.map { LatLng(it.lat, it.lng) }
            routePolyline = runCatching {
                map.addPolyline(
                    PolylineOptions()
                        .addAll(latLngs)
                        .color(ROUTE_POLYLINE_COLOR)
                        .width(6f * density)
                        .geodesic(true)
                        .jointType(JointType.ROUND)
                        .startCap(RoundCap())
                        .endCap(RoundCap()),
                )
            }.getOrNull()
        }

        waypoints.forEachIndexed { idx, wp ->
            val iconBmp = waypointRenderer.render(idx + 1)
            val created = runCatching {
                map.addMarker(
                    MarkerOptions()
                        .position(LatLng(wp.lat, wp.lng))
                        .anchor(0.5f, 0.5f)
                        .zIndex(WAYPOINT_Z_INDEX)
                        .title("停靠點 ${idx + 1}")
                        .icon(BitmapDescriptorFactory.fromBitmap(iconBmp)),
                )
            }.getOrNull()
            if (created != null) {
                waypointMarkers.add(created)
            }
        }

        val destPt = destination ?: points.lastOrNull()
        if (destPt != null && points.isNotEmpty()) {
            destinationMarker = runCatching {
                map.addMarker(
                    MarkerOptions()
                        .position(LatLng(destPt.lat, destPt.lng))
                        .title("目的地")
                        .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED)),
                )
            }.getOrNull()
        }
    }

    private fun refreshVehicleMarkerLocked(animate: Boolean) {
        val map = googleMap
        if (!VehicleMarkerPolicy.shouldShowCustomMarker(customVehicleMarkerActive, vehicleIconPrefs)) {
            vehicleAnimator.reset()
            runCatching { vehicleMarker?.remove() }
            vehicleMarker = null
            renderedVehicleIconKey = null
            return
        }
        val pt = lastVehiclePoint ?: return
        if (map == null) return

        val desiredIconKey = VehicleMarkerIconKey(vehicleIconPrefs, darkMode)
        val existing = vehicleMarker
        if (existing == null) {
            val iconBmp = vehicleIconRenderer.render(vehicleIconPrefs, darkMode)
            val initialBearing = lastVehicleBearingDeg ?: 0f
            vehicleMarker = runCatching {
                map.addMarker(
                    MarkerOptions()
                        .position(LatLng(pt.lat, pt.lng))
                        .anchor(0.5f, 0.5f)
                        .flat(true)
                        .rotation(initialBearing)
                        .zIndex(VEHICLE_MARKER_Z_INDEX)
                        .icon(BitmapDescriptorFactory.fromBitmap(iconBmp)),
                )
            }.getOrNull()
            if (vehicleMarker != null) {
                renderedVehicleIconKey = desiredIconKey
            }
            vehicleAnimator.animateTo(pt, initialBearing) { animPt, animBrg ->
                vehicleMarker?.let { m ->
                    runCatching {
                        m.position = LatLng(animPt.lat, animPt.lng)
                        m.rotation = animBrg
                    }
                }
            }
            return
        }

        // m-6：只在樣式、顏色或日夜模式真的改變時才重繪並呼叫 setIcon(...)，一般位置更新只動位置與旋轉角度
        if (VehicleMarkerPolicy.shouldUpdateMarkerIcon(renderedVehicleIconKey, desiredIconKey)) {
            val iconBmp = vehicleIconRenderer.render(vehicleIconPrefs, darkMode)
            val updated = runCatching {
                existing.setIcon(BitmapDescriptorFactory.fromBitmap(iconBmp))
                true
            }.getOrDefault(false)
            if (updated) {
                renderedVehicleIconKey = desiredIconKey
            }
        }
        if (animate) {
            vehicleAnimator.animateTo(pt, lastVehicleBearingDeg) { animPt, animBrg ->
                vehicleMarker?.let { m ->
                    runCatching {
                        m.position = LatLng(animPt.lat, animPt.lng)
                        m.rotation = animBrg
                    }
                }
            }
        } else {
            runCatching {
                existing.position = LatLng(pt.lat, pt.lng)
                lastVehicleBearingDeg?.let { existing.rotation = it }
            }
        }
    }

    private fun applyFitBoundsLocked(map: GoogleMap, points: List<GeoPoint>, paddingPx: Int) {
        if (points.size == 1) {
            val pt = points.first()
            runCatching {
                map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(pt.lat, pt.lng), 16f))
            }
            return
        }
        val boundsBuilder = LatLngBounds.Builder()
        points.forEach { boundsBuilder.include(LatLng(it.lat, it.lng)) }
        val bounds = runCatching { boundsBuilder.build() }.getOrNull() ?: return
        val moved = runCatching {
            map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, paddingPx))
            true
        }.getOrDefault(false)
        if (!moved) {
            runCatching {
                map.moveCamera(CameraUpdateFactory.newLatLngZoom(bounds.center, 13.5f))
            }
        }
    }

    private fun renderMarkersLocked(list: List<CameraMarker>) {
        val map = googleMap ?: return
        val incomingIds = list.map { it.id }.toHashSet()
        val iter = markers.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (entry.key !in incomingIds) {
                entry.value.remove()
                iter.remove()
            }
        }
        for (item in list.take(30)) {
            val bmp = markerRenderer.render(
                speedLimitKmh = item.limitKmh,
                darkMode = darkMode,
                alerting = item.alerting,
                overspeed = item.overspeed,
                isSectionSpeed = item.isSectionSpeed,
                cameraType = item.cameraType,
            )
            val markerTitle = "${item.cameraType.shortLabel} 限速 ${item.limitKmh}"
            val existing = markers[item.id]
            if (existing != null) {
                existing.position = LatLng(item.point.lat, item.point.lng)
                existing.setIcon(BitmapDescriptorFactory.fromBitmap(bmp))
                existing.title = markerTitle
            } else {
                val created = map.addMarker(
                    MarkerOptions()
                        .position(LatLng(item.point.lat, item.point.lng))
                        .anchor(0.5f, 0.5f)
                        .flat(false)
                        .icon(BitmapDescriptorFactory.fromBitmap(bmp))
                        .title(markerTitle),
                )
                if (created != null) {
                    markers[item.id] = created
                }
            }
        }
    }

    private fun runOnUi(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        private val ROUTE_POLYLINE_COLOR = Color.parseColor("#1976D2")
        private const val WAYPOINT_Z_INDEX: Float = 50f
        private const val VEHICLE_MARKER_Z_INDEX: Float = 100f
    }
}

internal class NavsdkPhoneMapController(
    context: Context,
) : PhoneMapController {
    private val navView = NavigationView(context)
    private val mapCanvas = NavsdkMapCanvas(context, SpeedCamMarkerRenderer(context))
    private var released = false
    private var navUiEnabled = false

    override val view: View
        get() = navView
    override val canvas: MapCanvas
        get() = mapCanvas
    override val hasBuiltInNavigationChrome: Boolean = true

    init {
        runCatching { navView.onCreate(Bundle()) }
        runCatching {
            navView.getMapAsync { googleMap ->
                if (!released) {
                    mapCanvas.attach(googleMap)
                    applyNavigationUiConfig(navUiEnabled)
                }
            }
        }
        // M3.1-T3：導航 UI 開啟時 SDK 會重新接管跟車與原生箭頭 —— 重套 2D 正俯視並壓掉原生藍點
        runCatching {
            navView.addOnNavigationUiChangedListener { enabled ->
                if (!released && enabled) {
                    mapCanvas.setFollowMyLocation(true)
                    mapCanvas.reassertNativeLocationVisibility()
                }
            }
        }
    }

    override fun setNavigationUiEnabled(enabled: Boolean) {
        if (released) return
        navUiEnabled = enabled
        applyNavigationUiConfig(enabled)
    }

    private fun applyNavigationUiConfig(enabled: Boolean) {
        runCatching { navView.setNavigationUiEnabled(enabled) }
        if (enabled) {
            runCatching { navView.setHeaderEnabled(true) }
            runCatching { navView.setRecenterButtonEnabled(true) }
            runCatching { navView.setTripProgressBarEnabled(false) }
            // M2-T4 §3.3C：關閉原生底部 ETA 卡，讓 navsdk 與 fallback 共用同一套 MotoNav 底部列避免重疊
            runCatching { navView.setEtaCardEnabled(false) }
            mapCanvas.setFollowMyLocation(true)
            mapCanvas.reassertNativeLocationVisibility()
        } else {
            mapCanvas.setFollowMyLocation(false)
        }
    }

    override fun onStart() {
        if (released) return
        runCatching { navView.onStart() }
    }

    override fun onResume() {
        if (released) return
        runCatching { navView.onResume() }
    }

    override fun onPause() {
        if (released) return
        runCatching { navView.onPause() }
    }

    override fun onStop() {
        if (released) return
        runCatching { navView.onStop() }
    }

    override fun release() {
        if (released) return
        released = true
        mapCanvas.detach()
        runCatching { navView.onPause() }
        runCatching { navView.onStop() }
        runCatching { navView.onDestroy() }
    }
}

class NavsdkMapSurfaceFactory : MapSurfaceFactory {
    @Deprecated("改用 createPhoneMapController 以支援 Compose 動態釋放")
    override fun createPhoneMap(context: Context, lifecycle: Lifecycle): Pair<View, MapCanvas> {
        val controller = createPhoneMapController(context)
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = controller.onStart()
                override fun onResume(owner: LifecycleOwner) = controller.onResume()
                override fun onPause(owner: LifecycleOwner) = controller.onPause()
                override fun onStop(owner: LifecycleOwner) = controller.onStop()
                override fun onDestroy(owner: LifecycleOwner) = controller.release()
            },
        )
        return controller.view to controller.canvas
    }

    override fun createPhoneMapController(context: Context): PhoneMapController =
        NavsdkPhoneMapController(context)

    override fun createCarRenderer(carContext: CarContext): CarMapRenderer =
        NavsdkCarMapRenderer(carContext)
}

/**
 * Android Auto 車機地圖渲染器：
 * 整合 NavigationViewForAuto + VirtualDisplay + Presentation，
 * 並於 getMapAsync() 後掛載自訂 36dp+ 日／夜配色測速標記。
 */
class NavsdkCarMapRenderer(
    private val carContext: CarContext,
) : CarMapRenderer {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val _canvas = MutableStateFlow<MapCanvas?>(null)
    override val canvas: StateFlow<MapCanvas?> = _canvas.asStateFlow()

    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var navViewForAuto: NavigationViewForAuto? = null
    private var googleMap: GoogleMap? = null
    private var mapCanvas: NavsdkMapCanvas? = null
    private var surfaceGeneration: Long = 0L

    private val _viewportMetrics = MutableStateFlow<CarViewportMetrics?>(null)
    override val viewportMetrics: StateFlow<CarViewportMetrics?> = _viewportMetrics.asStateFlow()
    private val cameraSignals = NavsdkCarCameraSignals()
    override val userCameraOverride: StateFlow<Boolean> = cameraSignals.userCameraOverride
    override val nativeFollowLostCount: StateFlow<Int> = cameraSignals.nativeFollowLostCount

    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var surfaceDensity = 1f
    private var reportedDpi = 0
    private var effectiveDpi = 0
    private var visibleArea: SurfaceArea? = null
    private var stableArea: SurfaceArea? = null

    // v1.4.4：底部整合狀態列 Overlay（時間路程＋測速膠囊），狀態與點擊監聽跨 Surface 重建保留
    private var statusBarView: CarBottomStatusBarView? = null
    private var lastBarLayout: CarBottomBarLayout? = null
    private var latestBottomStatusState: CarBottomStatusBarState = CarBottomStatusBarState()
    private var cancelNavigationListener: (() -> Unit)? = null

    // v1.4.3：車機 viewport 診斷快照與 View layout 監聽
    private val _viewportDiagnostics = MutableStateFlow<CarViewportDiagnosticSnapshot?>(null)
    override val viewportDiagnostics: StateFlow<CarViewportDiagnosticSnapshot?> = _viewportDiagnostics.asStateFlow()
    private val viewportLogGate = CarViewportLogGate()
    private var appliedPadding: MapPadding? = null
    private var lastLayoutWidth = 0
    private var lastLayoutHeight = 0
    private val layoutChangeListener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        val w = v.width
        val h = v.height
        if (w > 0 && h > 0 && (w != lastLayoutWidth || h != lastLayoutHeight)) {
            lastLayoutWidth = w
            lastLayoutHeight = h
            // 排到 layout pass 之後再重算，避免於 layout 期間觸發地圖重新 layout
            mainHandler.post { if (navViewForAuto === v) applyViewportLocked() }
        }
    }
    private val diagnosticsTicker = object : Runnable {
        override fun run() {
            if (navViewForAuto == null) return
            refreshDiagnosticsLocked()
            mainHandler.postDelayed(this, CarViewportDiagnostics.MIN_INTERVAL_MS)
        }
    }

    override fun clearUserCameraOverride() {
        cameraSignals.clearUserCameraOverride()
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        val surface = surfaceContainer.surface ?: return
        runOnMainSyncOrPost {
            // Surface 尚未就緒前就收到的區域回呼需保留，建立完成後補套
            val earlyVisible = visibleArea.takeIf { presentation == null }
            val earlyStable = stableArea.takeIf { presentation == null }
            releaseLocked()
            visibleArea = earlyVisible
            stableArea = earlyStable
            surfaceWidth = surfaceContainer.width.coerceAtLeast(1)
            surfaceHeight = surfaceContainer.height.coerceAtLeast(1)
            reportedDpi = surfaceContainer.dpi
            // M3.1-T2：抬升渲染 DPI，車機地圖倍率與字體對齊手機
            effectiveDpi = CarSurfaceGeometry.effectiveRenderDpi(
                surfaceContainer.width,
                surfaceContainer.height,
                surfaceContainer.dpi,
            )
            val gen = ++surfaceGeneration
            val vd = runCatching {
                val dm = carContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                dm.createVirtualDisplay(
                    "MotoNavAutoDisplay",
                    surfaceContainer.width.coerceAtLeast(1),
                    surfaceContainer.height.coerceAtLeast(1),
                    effectiveDpi,
                    surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                )
            }.getOrNull() ?: return@runOnMainSyncOrPost
            virtualDisplay = vd

            val createdOk = runCatching {
                val pres = Presentation(carContext, vd.display)
                // 地圖 View 必須使用 VirtualDisplay 的 Context，密度才會與車機一致
                val displayContext = pres.context
                surfaceDensity = displayContext.resources.displayMetrics.density
                val autoView = NavigationViewForAuto(displayContext)
                autoView.onCreate(Bundle())
                autoView.onStart()
                autoView.onResume()
                // v1.4.4：Presentation 根節點改為 FrameLayout：地圖在下、底部狀態列 Overlay 在上
                val root = FrameLayout(displayContext)
                root.addView(
                    autoView,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
                val barView = CarBottomStatusBarView(displayContext)
                root.addView(
                    barView,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
                barView.bringToFront()
                pres.setContentView(root)
                pres.show()

                presentation = pres
                navViewForAuto = autoView
                statusBarView = barView
                barView.applyState(latestBottomStatusState)
                refreshBarLayoutLocked()
                autoView.addOnLayoutChangeListener(layoutChangeListener)

                val canvasImpl = NavsdkMapCanvas(displayContext, SpeedCamMarkerRenderer(displayContext)).apply {
                    setCustomVehicleMarkerActive(false)
                    setDarkMode(carContext.isDarkMode)
                }
                mapCanvas = canvasImpl
                autoView.getMapAsync { map ->
                    // M11：世代序號不一致時丟棄舊回呼，避免掛載到已銷毀的 Surface
                    if (gen != surfaceGeneration) return@getMapAsync
                    googleMap = map
                    canvasImpl.setOnFollowLostListener { cameraSignals.onNativeFollowLost() }
                    canvasImpl.attach(map)
                    applyViewportLocked()
                    _canvas.value = canvasImpl
                    mainHandler.removeCallbacks(diagnosticsTicker)
                    mainHandler.postDelayed(diagnosticsTicker, CarViewportDiagnostics.MIN_INTERVAL_MS)
                }
            }.isSuccess

            if (!createdOk) {
                releaseLocked()
            }
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        val area = visibleArea.toSurfaceArea()
        runOnMainSyncOrPost {
            if (area.isEmpty) return@runOnMainSyncOrPost
            this.visibleArea = area
            applyViewportLocked()
        }
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        val area = stableArea.toSurfaceArea()
        runOnMainSyncOrPost {
            if (area.isEmpty) return@runOnMainSyncOrPost
            this.stableArea = area
            applyViewportLocked()
        }
    }

    override fun setBottomStatusBarState(state: CarBottomStatusBarState) {
        runOnMainSyncOrPost {
            val wasVisible = latestBottomStatusState.isVisible
            latestBottomStatusState = state
            statusBarView?.applyState(state)
            // 顯示／隱藏切換才需重算地圖底部 padding；內容變動只重算膠囊版面
            if (wasVisible != state.isVisible) applyViewportLocked() else refreshBarLayoutLocked()
        }
    }

    override fun setOnCancelNavigationClickListener(listener: (() -> Unit)?) {
        runOnMainSyncOrPost { cancelNavigationListener = listener }
    }

    override fun onClick(x: Float, y: Float) {
        runOnMainSyncOrPost {
            val hit = latestBottomStatusState.trip?.showCancelButton == true &&
                lastBarLayout?.hitTestCancelButton(x, y) == true
            if (hit) cancelNavigationListener?.invoke()
        }
    }

    /** v1.4.4：依目前狀態與 Surface 尺寸重算底部狀態列精確像素版面並套用 */
    private fun refreshBarLayoutLocked(): CarBottomBarLayout? {
        val view = navViewForAuto ?: return null
        val totalW = if (view.width > 0) view.width else surfaceWidth
        val totalH = if (view.height > 0) view.height else surfaceHeight
        val bar = CarBottomStatusBarGeometry.compute(
            totalW = totalW,
            totalH = totalH,
            visibleArea = visibleArea,
            stableArea = stableArea,
            state = latestBottomStatusState,
        )
        lastBarLayout = bar
        statusBarView?.applyLayout(bar)
        return bar
    }

    private fun applyViewportLocked() {
        val view = navViewForAuto ?: return
        val bar = refreshBarLayoutLocked()
        val layout = CarSurfaceGeometry.layout(
            visibleArea = visibleArea,
            stableArea = stableArea,
            viewWidth = view.width,
            viewHeight = view.height,
            surfaceWidth = surfaceWidth,
            surfaceHeight = surfaceHeight,
            density = surfaceDensity,
            // v1.4.4：狀態列可見時保留底部空間（含 Google Logo 上移避讓）
            minBottomPaddingPx = bar?.reservedMapBottomPaddingPx ?: 0,
        ) ?: return
        val padding = layout.padding
        mapCanvas?.setPadding(padding.left, padding.top, padding.right, padding.bottom)
        _viewportMetrics.value = layout.metrics
        appliedPadding = padding
        refreshDiagnosticsLocked()
    }

    /** v1.4.3：更新車機 viewport 診斷快照，並以低噪音單行 Log 輸出（關鍵欄位變動且節流） */
    private fun refreshDiagnosticsLocked() {
        val view = navViewForAuto ?: return
        val padding = appliedPadding ?: MapPadding(0, 0, 0, 0)
        val totalW = if (view.width > 0) view.width else surfaceWidth
        val sample = mapCanvas?.diagnosticSample()
        val snapshot = CarViewportDiagnosticSnapshot(
            updatedAtMs = System.currentTimeMillis(),
            surfaceWidthPx = surfaceWidth,
            surfaceHeightPx = surfaceHeight,
            reportedDpi = reportedDpi,
            effectiveDpi = effectiveDpi,
            density = surfaceDensity,
            viewWidthPx = view.width,
            viewHeightPx = view.height,
            rawVisibleArea = visibleArea,
            rawStableArea = stableArea,
            appliedPadding = padding,
            expectedCenterXPx = CarViewportDiagnostics.expectedCenterX(padding, totalW),
            cameraFollowActive = sample?.cameraFollowActive ?: false,
            paddingSyncedAfterNavReady = sample?.paddingSyncedAfterNavReady ?: false,
            targetZoom = sample?.targetZoom,
            vehicleScreenX = sample?.vehicleScreenX,
            vehicleScreenY = sample?.vehicleScreenY,
        )
        _viewportDiagnostics.value = snapshot
        if (viewportLogGate.shouldLog(snapshot, SystemClock.elapsedRealtime())) {
            runCatching { Log.i(CarViewportDiagnostics.LOG_TAG, CarViewportDiagnostics.formatLogLine(snapshot)) }
        }
    }

    private fun Rect.toSurfaceArea() = SurfaceArea(left, top, right, bottom)

    override fun onScroll(distanceX: Float, distanceY: Float) {
        runOnMainSyncOrPost {
            cameraSignals.onUserGesture()
            mapCanvas?.onUserGestureStarted()
            runCatching { googleMap?.moveCamera(CameraUpdateFactory.scrollBy(distanceX, distanceY)) }
        }
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        runOnMainSyncOrPost {
            cameraSignals.onUserGesture()
            mapCanvas?.onUserGestureStarted()
            runCatching {
                googleMap?.animateCamera(
                    CameraUpdateFactory.scrollBy(
                        CarSurfaceGeometry.flingScrollDistance(velocityX),
                        CarSurfaceGeometry.flingScrollDistance(velocityY),
                    ),
                )
            }
        }
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        runOnMainSyncOrPost {
            cameraSignals.onUserGesture()
            mapCanvas?.onUserGestureStarted()
            runCatching {
                googleMap?.moveCamera(CameraUpdateFactory.zoomBy(CarSurfaceGeometry.zoomDeltaForScale(scaleFactor)))
            }
        }
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        // M11：主執行緒回呼內同步釋放，確保回呼返回前已停止渲染
        release()
    }

    override fun release() {
        runOnMainSyncOrPost { releaseLocked() }
    }

    private fun runOnMainSyncOrPost(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun releaseLocked() {
        surfaceGeneration++
        _canvas.value = null
        _viewportMetrics.value = null
        cameraSignals.clearUserCameraOverride()
        visibleArea = null
        stableArea = null
        mapCanvas?.detach()
        mapCanvas = null
        googleMap = null
        mainHandler.removeCallbacks(diagnosticsTicker)
        _viewportDiagnostics.value = null
        viewportLogGate.reset()
        appliedPadding = null
        lastLayoutWidth = 0
        lastLayoutHeight = 0
        // v1.4.4：僅釋放 Overlay View 與版面，latestBottomStatusState 與點擊監聽保留給下一個 Surface
        statusBarView = null
        lastBarLayout = null

        val view = navViewForAuto
        navViewForAuto = null
        runCatching { view?.removeOnLayoutChangeListener(layoutChangeListener) }
        // M11：每個清理步驟獨立保護，避免單一步驟失敗跳過後續釋放
        runCatching { view?.onPause() }
        runCatching { view?.onStop() }
        runCatching { view?.onDestroy() }

        val pres = presentation
        presentation = null
        runCatching { pres?.dismiss() }

        val vd = virtualDisplay
        virtualDisplay = null
        runCatching { vd?.release() }
    }
}

/** M3.1-T3：MapOrientationMode → Navigation SDK 2D 正俯視 CameraPerspective（不再使用 3D 斜視） */
internal object NavsdkCameraPerspectives {
    fun forMode(mode: MapOrientationMode): Int = when (mode) {
        MapOrientationMode.HEADING_UP -> GoogleMap.CameraPerspective.TOP_DOWN_HEADING_UP
        MapOrientationMode.NORTH_UP -> GoogleMap.CameraPerspective.TOP_DOWN_NORTH_UP
    }
}
