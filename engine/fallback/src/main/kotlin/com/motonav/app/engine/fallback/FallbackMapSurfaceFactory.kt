package com.motonav.app.engine.fallback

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
import com.google.android.gms.maps.MapView
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.JointType
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.MapColorScheme
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.Polyline
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.gms.maps.model.RoundCap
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
import com.motonav.app.core.navapi.MapCanvas
import com.motonav.app.core.navapi.MapPadding
import com.motonav.app.core.navapi.MapSurfaceFactory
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

internal class FallbackMapCanvas(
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
    private var lastCameraCenter: GeoPoint? = null
    private var lastCameraZoom: Float = 16f
    private var userGestureListener: (() -> Unit)? = null
    private var lookAheadBiasEnabled = false
    private var mapHeightPx = 0
    private var navigationPoseActive = false
    private var hasPlacedNavigationCamera = false
    private var orientationMode: MapOrientationMode = MapOrientationMode.DEFAULT

    /** 車機 Surface 高度（px），供前瞻偏置計算 */
    fun setMapHeight(heightPx: Int) {
        runOnUi {
            mapHeightPx = heightPx
            applyPaddingLocked()
        }
    }

    /** 手動拖曳後的下一次歸位視為重新定位 */
    fun onUserGestureStarted() {
        hasPlacedNavigationCamera = false
    }

    override fun setCameraLookAheadBias(enabled: Boolean) {
        runOnUi {
            if (lookAheadBiasEnabled == enabled) return@runOnUi
            lookAheadBiasEnabled = enabled
            applyPaddingLocked()
        }
    }

    override fun setMapOrientationMode(mode: MapOrientationMode) {
        runOnUi {
            if (orientationMode == mode) return@runOnUi
            orientationMode = mode
            // NORTH_UP 不套前瞻偏置（往南騎時前方在畫面下方，偏置會把視野擠到底部）
            applyPaddingLocked()
            val map = googleMap ?: return@runOnUi
            if (navigationPoseActive && mode == MapOrientationMode.NORTH_UP) {
                runCatching {
                    val current = map.cameraPosition
                    map.animateCamera(
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder(current).bearing(0f).tilt(0f).build(),
                        ),
                        FallbackCameraMotion.ANIMATION_MS,
                        null,
                    )
                }
            }
        }
    }

    private fun applyPaddingLocked() {
        val effective = CarSurfaceGeometry.lookAheadPadding(
            base = MapPadding(padding[0], padding[1], padding[2], padding[3]),
            mapHeightPx = mapHeightPx,
            enabled = FallbackOrientationCamera.lookAheadBiasEnabled(lookAheadBiasEnabled, orientationMode),
        )
        runCatching { googleMap?.setPadding(effective.left, effective.top, effective.right, effective.bottom) }
    }

    fun attach(map: GoogleMap) {
        runOnUi {
            googleMap = map
            map.mapColorScheme = if (darkMode) MapColorScheme.DARK else MapColorScheme.LIGHT
            applyPaddingLocked()
            map.uiSettings.isMapToolbarEnabled = false
            map.uiSettings.isMyLocationButtonEnabled = false
            applyMyLocationLocked(map, myLocationEnabled)
            applyGestureListenerLocked(map)
            renderMarkersLocked(pendingMarkers)
            renderRoutePolylineLocked(pendingRoutePoints, pendingDestination, pendingWaypoints)
            refreshVehicleMarkerLocked(animate = false)
            val bounds = pendingFitBounds
            if (bounds != null) {
                applyFitBoundsLocked(map, bounds.first, bounds.second)
            } else {
                lastCameraCenter?.let { center ->
                    if (followMyLocation) {
                        runCatching {
                            map.moveCamera(
                                CameraUpdateFactory.newLatLngZoom(LatLng(center.lat, center.lng), lastCameraZoom),
                            )
                        }
                    }
                }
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
            googleMap = null
            lastVehicleProjectionAtMs = 0L
            lastVehicleScreenX = null
            lastVehicleScreenY = null
        }
    }

    private var lastVehicleProjectionAtMs = 0L
    private var lastVehicleScreenX: Int? = null
    private var lastVehicleScreenY: Int? = null

    /**
     * v1.4.3：車機 viewport 診斷取樣（主執行緒）。fallback 無 Navigation SDK padding 競態，恆視為已同步；
     * 自車螢幕座標以地圖投影換算並節流至少 [CarViewportDiagnostics.MIN_INTERVAL_MS]。
     */
    fun diagnosticSample(cameraFollowActive: Boolean): CarCanvasDiagnosticSample {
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
            cameraFollowActive = cameraFollowActive && googleMap != null,
            paddingSyncedAfterNavReady = googleMap != null,
            targetZoom = lastCameraZoom,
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
            applyPaddingLocked()
        }
    }

    override fun moveCamera(center: GeoPoint, zoom: Float) {
        runOnUi {
            lastCameraCenter = center
            lastCameraZoom = zoom
            pendingFitBounds = null
            hasPlacedNavigationCamera = false
            // 車機離開 3D 跟車回到 2D 待命時，一併歸零俯角與旋轉
            val flatten = navigationPoseActive && !lookAheadBiasEnabled && mapHeightPx > 0
            val map = googleMap ?: return@runOnUi
            runCatching {
                val target = LatLng(center.lat, center.lng)
                map.moveCamera(
                    if (flatten) {
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder().target(target).zoom(zoom).tilt(0f).bearing(0f).build(),
                        )
                    } else {
                        CameraUpdateFactory.newLatLngZoom(target, zoom)
                    },
                )
                if (flatten) navigationPoseActive = false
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
            val previous = lastCameraCenter.takeIf { hasPlacedNavigationCamera }
            lastCameraCenter = center
            lastCameraZoom = zoom
            pendingFitBounds = null
            val map = googleMap ?: return@runOnUi
            navigationPoseActive = true
            hasPlacedNavigationCamera = true
            val builder = CameraPosition.Builder()
                .target(LatLng(center.lat, center.lng))
                .zoom(zoom)
                .tilt(tiltDeg.coerceIn(0f, 67.5f))
            val resolvedBearing = FallbackOrientationCamera.resolveBearing(bearingDeg, orientationMode)
            if (resolvedBearing != null) {
                builder.bearing(resolvedBearing)
            }
            runCatching {
                val update = CameraUpdateFactory.newCameraPosition(builder.build())
                if (FallbackCameraMotion.shouldAnimate(previous, center)) {
                    map.animateCamera(update, FallbackCameraMotion.ANIMATION_MS, null)
                } else {
                    map.moveCamera(update)
                }
            }
        }
    }

    override fun setFollowMyLocation(enabled: Boolean) {
        runOnUi {
            followMyLocation = enabled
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
            // M3-T4 / M-3：fallback 僅在實際顯示自訂 Marker 時關閉原生藍點（零重疊），否則保留原生藍點
            googleMap?.let { applyMyLocationLocked(it, myLocationEnabled) }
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
            googleMap?.let { applyMyLocationLocked(it, myLocationEnabled) }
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
            refreshVehicleMarkerLocked(animate = true)
        }
    }

    override fun fitBounds(points: List<GeoPoint>, paddingPx: Int) {
        runOnUi {
            if (points.isEmpty()) return@runOnUi
            pendingFitBounds = points to paddingPx
            val map = googleMap ?: return@runOnUi
            applyFitBoundsLocked(map, points, paddingPx)
        }
    }

    override fun setMyLocationEnabled(enabled: Boolean) {
        runOnUi {
            myLocationEnabled = enabled
            googleMap?.let { applyMyLocationLocked(it, enabled) }
        }
    }

    override fun setOnUserMapGestureListener(listener: (() -> Unit)?) {
        runOnUi {
            userGestureListener = listener
            googleMap?.let { applyGestureListenerLocked(it) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun applyMyLocationLocked(map: GoogleMap, enabled: Boolean) {
        val hasPerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        val shouldShowNativeBlueDot = VehicleMarkerPolicy.shouldShowNativeBlueDot(
            myLocationEnabled = enabled,
            hasLocationPermission = hasPerm,
            customMarkerActive = customVehicleMarkerActive,
            prefs = vehicleIconPrefs,
        )
        runCatching {
            map.isMyLocationEnabled = shouldShowNativeBlueDot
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
            // View 尚未完成 layout 時降級以中心點縮放，避免拋 IllegalStateException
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

internal class FallbackPhoneMapController(
    context: Context,
) : PhoneMapController {
    private val mapView = MapView(context)
    private val mapCanvas = FallbackMapCanvas(context, SpeedCamMarkerRenderer(context))
    private var released = false

    override val view: View
        get() = mapView
    override val canvas: MapCanvas
        get() = mapCanvas
    override val hasBuiltInNavigationChrome: Boolean = false

    init {
        runCatching { mapView.onCreate(Bundle()) }
        runCatching {
            mapView.getMapAsync { googleMap ->
                if (!released) {
                    mapCanvas.attach(googleMap)
                }
            }
        }
    }

    override fun setNavigationUiEnabled(enabled: Boolean) {
        if (released) return
        mapCanvas.setMyLocationEnabled(enabled)
        mapCanvas.setFollowMyLocation(enabled)
    }

    override fun onStart() {
        if (released) return
        runCatching { mapView.onStart() }
    }

    override fun onResume() {
        if (released) return
        runCatching { mapView.onResume() }
    }

    override fun onPause() {
        if (released) return
        runCatching { mapView.onPause() }
    }

    override fun onStop() {
        if (released) return
        runCatching { mapView.onStop() }
    }

    override fun release() {
        if (released) return
        released = true
        mapCanvas.detach()
        runCatching { mapView.onPause() }
        runCatching { mapView.onStop() }
        runCatching { mapView.onDestroy() }
    }
}

class FallbackMapSurfaceFactory : MapSurfaceFactory {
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
        FallbackPhoneMapController(context)

    override fun createCarRenderer(carContext: CarContext): CarMapRenderer =
        FallbackCarMapRenderer(carContext)
}

class FallbackCarMapRenderer(
    private val carContext: CarContext,
) : CarMapRenderer {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _canvas = MutableStateFlow<MapCanvas?>(null)
    override val canvas: StateFlow<MapCanvas?> = _canvas.asStateFlow()

    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var mapView: MapView? = null
    private var googleMap: GoogleMap? = null
    private var fallbackCanvas: FallbackMapCanvas? = null
    private var surfaceGeneration: Long = 0L

    private val _viewportMetrics = MutableStateFlow<CarViewportMetrics?>(null)
    override val viewportMetrics: StateFlow<CarViewportMetrics?> = _viewportMetrics.asStateFlow()
    private val _userCameraOverride = MutableStateFlow(false)
    override val userCameraOverride: StateFlow<Boolean> = _userCameraOverride.asStateFlow()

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
            mainHandler.post { if (mapView === v) applyViewportLocked() }
        }
    }
    private val diagnosticsTicker = object : Runnable {
        override fun run() {
            if (mapView == null) return
            refreshDiagnosticsLocked()
            mainHandler.postDelayed(this, CarViewportDiagnostics.MIN_INTERVAL_MS)
        }
    }

    override fun clearUserCameraOverride() {
        _userCameraOverride.value = false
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
                    "MotoNavFallbackAutoDisplay",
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
                val mv = MapView(displayContext)
                mv.onCreate(Bundle())
                mv.onStart()
                mv.onResume()
                // v1.4.4：Presentation 根節點改為 FrameLayout：地圖在下、底部狀態列 Overlay 在上
                val root = FrameLayout(displayContext)
                root.addView(
                    mv,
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
                mapView = mv
                statusBarView = barView
                barView.applyState(latestBottomStatusState)
                refreshBarLayoutLocked()
                mv.addOnLayoutChangeListener(layoutChangeListener)

                val canvasImpl = FallbackMapCanvas(displayContext, SpeedCamMarkerRenderer(displayContext)).apply {
                    setCustomVehicleMarkerActive(false)
                    setDarkMode(carContext.isDarkMode)
                    setMapHeight(surfaceHeight)
                    setOnUserMapGestureListener { _userCameraOverride.value = true }
                }
                fallbackCanvas = canvasImpl
                mv.getMapAsync { map ->
                    // M11：世代序號不一致時丟棄舊回呼，避免掛載到已銷毀的 Surface
                    if (gen != surfaceGeneration) return@getMapAsync
                    googleMap = map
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
        val view = mapView ?: return null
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
        val view = mapView ?: return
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
        fallbackCanvas?.setMapHeight(layout.metrics.heightPx)
        fallbackCanvas?.setPadding(padding.left, padding.top, padding.right, padding.bottom)
        _viewportMetrics.value = layout.metrics
        appliedPadding = padding
        refreshDiagnosticsLocked()
    }

    /** v1.4.3：更新車機 viewport 診斷快照，並以低噪音單行 Log 輸出（關鍵欄位變動且節流） */
    private fun refreshDiagnosticsLocked() {
        val view = mapView ?: return
        val padding = appliedPadding ?: MapPadding(0, 0, 0, 0)
        val totalW = if (view.width > 0) view.width else surfaceWidth
        val sample = fallbackCanvas?.diagnosticSample(cameraFollowActive = !_userCameraOverride.value)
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
            _userCameraOverride.value = true
            fallbackCanvas?.onUserGestureStarted()
            runCatching { googleMap?.moveCamera(CameraUpdateFactory.scrollBy(distanceX, distanceY)) }
        }
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        runOnMainSyncOrPost {
            _userCameraOverride.value = true
            fallbackCanvas?.onUserGestureStarted()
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
            _userCameraOverride.value = true
            fallbackCanvas?.onUserGestureStarted()
            runCatching {
                googleMap?.moveCamera(CameraUpdateFactory.zoomBy(CarSurfaceGeometry.zoomDeltaForScale(scaleFactor)))
            }
        }
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        // M11：主執行緒回呼內同步釋放，確保回呼返回前已停止對失效 Surface 渲染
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
        _userCameraOverride.value = false
        visibleArea = null
        stableArea = null
        fallbackCanvas?.detach()
        fallbackCanvas = null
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

        val mv = mapView
        mapView = null
        runCatching { mv?.removeOnLayoutChangeListener(layoutChangeListener) }
        // M11：每個生命週期清理步驟獨立保護，不因前一步失敗跳過後續資源釋放
        runCatching { mv?.onPause() }
        runCatching { mv?.onStop() }
        runCatching { mv?.onDestroy() }

        val pres = presentation
        presentation = null
        runCatching { pres?.dismiss() }

        val vd = virtualDisplay
        virtualDisplay = null
        runCatching { vd?.release() }
    }
}

/** M3.1-T3：fallback 2D 正俯視朝向規則（純邏輯，供 JVM 單元測試） */
internal object FallbackOrientationCamera {
    /** NORTH_UP 永遠 bearing = 0；HEADING_UP 沿用行進方向（正規化至 0..360），無效值回 null（維持目前 bearing） */
    fun resolveBearing(bearingDeg: Float?, mode: MapOrientationMode): Float? = when (mode) {
        MapOrientationMode.NORTH_UP -> 0f
        MapOrientationMode.HEADING_UP ->
            bearingDeg?.takeIf { !it.isNaN() && !it.isInfinite() }?.let { ((it % 360f) + 360f) % 360f }
    }

    /** 前瞻偏置僅在 HEADING_UP 生效 */
    fun lookAheadBiasEnabled(requested: Boolean, mode: MapOrientationMode): Boolean =
        requested && mode == MapOrientationMode.HEADING_UP
}
