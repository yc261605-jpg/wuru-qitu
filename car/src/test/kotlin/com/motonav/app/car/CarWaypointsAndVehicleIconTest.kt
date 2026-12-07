package com.motonav.app.car

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.ScreenManager
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.data.places.FavoriteRepository
import com.motonav.app.core.data.speedcam.CameraRepository
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.VehicleIconColor
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.model.VehicleIconStyle
import com.motonav.app.core.navapi.CameraMarker
import com.motonav.app.core.navapi.CarMapRenderer
import com.motonav.app.core.navapi.DiagnosticStatus
import com.motonav.app.core.navapi.DiagnosticStepResult
import com.motonav.app.core.navapi.EngineCapabilities
import com.motonav.app.core.navapi.EngineState
import com.motonav.app.core.navapi.MapCanvas
import com.motonav.app.core.navapi.MapSurfaceFactory
import com.motonav.app.core.navapi.NavigationEngine
import com.motonav.app.core.navapi.PhoneMapController
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.feature.speedcam.AudioFocusGateway
import com.motonav.app.feature.speedcam.SpeechArbiter
import com.motonav.app.feature.speedcam.SpeechSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * M3-T3 / M3-T4：驗證 CarMapScreen 即時同步車機「紫色機車自車圖示」與「多停靠點路線標記」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarWaypointsAndVehicleIconTest {

    private class CapturingCanvas : MapCanvas {
        val vehicleIconUpdates = mutableListOf<VehicleIconPreferences>()
        val customVehicleMarkerActiveUpdates = mutableListOf<Boolean>()
        val vehiclePoseUpdates = mutableListOf<Pair<GeoPoint, Float?>>()
        val waypointPolylineUpdates = mutableListOf<List<GeoPoint>>()
        val myLocationEnabledUpdates = mutableListOf<Boolean>()
        val cameraMoves = mutableListOf<Pair<GeoPoint, Float>>()

        override fun setCameraMarkers(markers: List<CameraMarker>) = Unit
        override fun setDarkMode(dark: Boolean) = Unit
        override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) = Unit
        override fun moveCamera(center: GeoPoint, zoom: Float) {
            cameraMoves.add(center to zoom)
        }

        override fun setMyLocationEnabled(enabled: Boolean) {
            myLocationEnabledUpdates.add(enabled)
        }

        override fun setRoutePolyline(
            points: List<GeoPoint>,
            destination: GeoPoint?,
            waypoints: List<GeoPoint>,
        ) {
            waypointPolylineUpdates.add(waypoints)
        }

        override fun setVehicleIconPreferences(prefs: VehicleIconPreferences) {
            vehicleIconUpdates.add(prefs)
        }

        override fun setCustomVehicleMarkerActive(active: Boolean) {
            customVehicleMarkerActiveUpdates.add(active)
        }

        override fun updateVehiclePose(point: GeoPoint, bearingDeg: Float?) {
            vehiclePoseUpdates.add(point to bearingDeg)
        }
    }

    private class FakeCarDeps(
        override val engineFlavor: String,
        initialCanvas: MapCanvas,
    ) : CarAppDependencyProvider {
        val canvasFlow = MutableStateFlow<MapCanvas?>(initialCanvas)
        var locationPermissionGranted: Boolean = true
        var initialLocationFix: GeoFix? = null
        var ensureInitialLocationCalls: Int = 0

        override val isApiKeyConfigured: Boolean = true
        override val navigationEngine: NavigationEngine = object : NavigationEngine {
            override val capabilities = EngineCapabilities(engineFlavor, false, false, false)
            override val state = MutableStateFlow<EngineState>(EngineState.Ready)
            override val guidance = MutableStateFlow<GuidanceState?>(null)
            override fun areTermsAccepted() = true
            override suspend fun initialize(activity: Activity) = EngineState.Ready
            override suspend fun probeTwoWheelerRoute(dest: Destination) =
                DiagnosticStepResult("probe", DiagnosticStatus.PASS, "ok")
            override suspend fun startGuidance(dest: Destination, option: RouteOption?) = Result.success(Unit)
            override fun stopGuidance() = Unit
            override fun setVoiceEnabled(enabled: Boolean) = Unit
            override fun setSimulation(enabled: Boolean) = Unit
        }
        override val mapSurfaceFactory: MapSurfaceFactory = object : MapSurfaceFactory {
            @Deprecated("unused")
            override fun createPhoneMap(context: android.content.Context, lifecycle: Lifecycle): Pair<View, MapCanvas> =
                error("unused")
            override fun createPhoneMapController(context: android.content.Context): PhoneMapController = error("unused")
            override fun createCarRenderer(carContext: CarContext): CarMapRenderer = object : CarMapRenderer {
                override val canvas: StateFlow<MapCanvas?> = canvasFlow
                override fun release() = Unit
            }
        }
        override val routePlanner: RoutePlanner = object : RoutePlanner {
            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> = Result.success(emptyList())
        }
        override val favoriteRepository: FavoriteRepository
            get() = error("unused")
        override val cameraRepository: CameraRepository
            get() = error("unused")
        override val speechArbiter: SpeechArbiter = SpeechArbiter(
            audioFocusGateway = object : AudioFocusGateway {
                override fun requestNavigationFocus() = true
                override fun abandonNavigationFocus() = Unit
            },
            speechSink = object : SpeechSink {
                override suspend fun speakText(text: String, utteranceId: String) = true
                override suspend fun playOverspeedTone() = true
                override fun stopImmediate() = Unit
                override fun release() = Unit
            },
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        override val latestFix = MutableStateFlow<GeoFix?>(null)
        override val realLatestFix = MutableStateFlow<GeoFix?>(null)
        override val activeCameraAlert = MutableStateFlow<ActiveCameraAlert?>(null)
        override val alertEvents = MutableSharedFlow<AlertEvent>()
        override val excludeHighway = MutableStateFlow(true)
        override val alertPreferences = MutableStateFlow(SpeedCamAlertPreferences())
        override val isTripActive = MutableStateFlow(false)
        override val activeDestination = MutableStateFlow<Destination?>(null)
        override val activeRoutePoints = MutableStateFlow<List<GeoPoint>>(emptyList())
        override val isSimulating = MutableStateFlow(false)
        override val activeWaypoints = MutableStateFlow<List<Destination>>(emptyList())
        override val vehicleIconPreferences = MutableStateFlow(VehicleIconPreferences())

        override fun hasLocationPermission() = locationPermissionGranted
        override suspend fun awaitOriginFix(): GeoFix? = initialLocationFix
        override suspend fun ensureInitialLocationForCar(): GeoFix? {
            ensureInitialLocationCalls++
            val fix = initialLocationFix ?: return null
            realLatestFix.value = fix
            latestFix.value = fix
            return fix
        }
        override fun hasActiveNavigationSession() = isTripActive.value && activeDestination.value != null
        override suspend fun startNavigationTrip(dest: Destination, option: RouteOption?) = Result.success(Unit)
        override fun startCruiseTrip() = Result.success(Unit)
        override fun stopTrip() = Unit
        override fun stopCarInitiatedTrip() = Unit
    }

    @Test
    fun carMapScreen_syncsPurpleMotorcycleIconAndMultiWaypointsInRealTime() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        val carContext = CarContext.create(owner.lifecycle)
        val app = ApplicationProvider.getApplicationContext<Context>()
        CarContext::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java, Configuration::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, app, app.resources.configuration)
        carContext.updateHandshakeInfo(HandshakeInfo("com.motonav.app.test.host", 7))
        carContext.getCarService(NavigationManager::class.java).setNavigationManagerCallback(
            object : NavigationManagerCallback {
                override fun onStopNavigation() = Unit
                override fun onAutoDriveEnabled() = Unit
            },
        )
        val canvas = CapturingCanvas()
        val deps = FakeCarDeps(engineFlavor = "fallback", initialCanvas = canvas)
        val screen = CarMapScreen(carContext, deps)
        carContext.getCarService(ScreenManager::class.java).push(screen)
        shadowOf(Looper.getMainLooper()).idle()

        // 1. 預設即為紫電碳纖重機；手機切換為「賽道紅銀重機」→ 車機 MapCanvas 即時套用
        assertEquals(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconPreferences().style)
        val redTitanium = VehicleIconPreferences(VehicleIconStyle.RED_TITANIUM_MOTO, VehicleIconColor.RED)
        deps.vehicleIconPreferences.value = redTitanium
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(redTitanium, canvas.vehicleIconUpdates.last())

        // 2. 開始導航並送入停靠點與定位 → 車機同步繪製停靠點並更新自車姿態
        val origin = GeoPoint(24.6800, 120.8800)
        val stop1 = Destination("加油站", GeoPoint(24.6900, 120.8850))
        val dest = Destination("新竹車站", GeoPoint(24.7100, 120.9000))
        deps.isTripActive.value = true
        deps.activeDestination.value = dest
        deps.activeWaypoints.value = listOf(stop1)
        deps.activeRoutePoints.value = listOf(origin, stop1.point, dest.point)
        deps.latestFix.value = GeoFix(origin, bearingDeg = 45f, speedMps = 12f, accuracyM = 5f, timeMs = 10_000L)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(stop1.point), canvas.waypointPolylineUpdates.last())
        assertTrue(canvas.vehiclePoseUpdates.isNotEmpty())
        assertEquals(origin, canvas.vehiclePoseUpdates.last().first)
        assertEquals(45f, canvas.vehiclePoseUpdates.last().second)

        // 3. 導航中新增第 2 個停靠點 → 車機自動重繪 2 個停靠點
        val stop2 = Destination("超商", GeoPoint(24.7000, 120.8920))
        deps.activeWaypoints.value = listOf(stop1, stop2)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(stop1.point, stop2.point), canvas.waypointPolylineUpdates.last())

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private data class TestCarHost(
        val owner: LifecycleOwner,
        val registry: LifecycleRegistry,
        val carContext: CarContext,
    )

    private fun createCarContext(): TestCarHost {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        val carContext = CarContext.create(owner.lifecycle)
        val app = ApplicationProvider.getApplicationContext<Context>()
        CarContext::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java, Configuration::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, app, app.resources.configuration)
        carContext.updateHandshakeInfo(HandshakeInfo("com.motonav.app.test.host", 7))
        carContext.getCarService(NavigationManager::class.java).setNavigationManagerCallback(
            object : NavigationManagerCallback {
                override fun onStopNavigation() = Unit
                override fun onAutoDriveEnabled() = Unit
            },
        )
        return TestCarHost(owner, owner.registry, carContext)
    }

    @Test
    fun m3_idleNonSimulating_disablesStaticCustomMarkerAndKeepsNativeLocation_thenEnablesInCruiseNavAndSim() {
        listOf("fallback", "navsdk").forEach { flavor ->
            val host = createCarContext()
            val canvas = CapturingCanvas()
            val deps = FakeCarDeps(engineFlavor = flavor, initialCanvas = canvas)
            val screen = CarMapScreen(host.carContext, deps)
            host.carContext.getCarService(ScreenManager::class.java).push(screen)
            shadowOf(Looper.getMainLooper()).idle()

            // 1. IDLE 且非模擬：即使已有靜態 realLatestFix，不得掛載靜止的自訂 Marker，維持原生藍點
            val idleFix = GeoFix(GeoPoint(24.6800, 120.8800), bearingDeg = 0f, speedMps = 0f, accuracyM = 5f, timeMs = 1_000L)
            deps.realLatestFix.value = idleFix
            deps.latestFix.value = idleFix
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue("$flavor 應開啟原生位置圖層", canvas.myLocationEnabledUpdates.contains(true))
            assertFalse("$flavor IDLE 非模擬時不可啟用靜止自訂 Marker", canvas.customVehicleMarkerActiveUpdates.last())
            assertTrue("$flavor IDLE 非模擬時不可呼叫 updateVehiclePose", canvas.vehiclePoseUpdates.isEmpty())

            // 2. 進入巡航（CRUISE）→ 立即啟用自訂紫色機車 Marker 並同步姿態
            val cruiseFix = GeoFix(GeoPoint(24.6810, 120.8805), bearingDeg = 30f, speedMps = 10f, accuracyM = 5f, timeMs = 2_000L)
            deps.isTripActive.value = true
            deps.latestFix.value = cruiseFix
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("$flavor 進入 CRUISE 應啟用自訂 Marker", canvas.customVehicleMarkerActiveUpdates.last())
            assertEquals(cruiseFix.point, canvas.vehiclePoseUpdates.last().first)

            // 3. 退回 IDLE 非模擬 → 立即停用自訂 Marker 切回原生藍點
            deps.isTripActive.value = false
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("$flavor 退回 IDLE 非模擬時應停用自訂 Marker", canvas.customVehicleMarkerActiveUpdates.last())
            val poseCountAtIdle = canvas.vehiclePoseUpdates.size

            // 4. 進入模擬演練 → 立即啟用自訂 Marker
            val simFix = GeoFix(GeoPoint(24.6820, 120.8810), bearingDeg = 90f, speedMps = 12f, accuracyM = 5f, timeMs = 3_000L)
            deps.isSimulating.value = true
            deps.latestFix.value = simFix
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("$flavor 模擬演練應啟用自訂 Marker", canvas.customVehicleMarkerActiveUpdates.last())
            assertTrue(canvas.vehiclePoseUpdates.size > poseCountAtIdle)
            assertEquals(simFix.point, canvas.vehiclePoseUpdates.last().first)

            // 5. 離開模擬並進入導航（NAVIGATING）→ 維持啟用自訂 Marker
            val navFix = GeoFix(GeoPoint(24.6830, 120.8815), bearingDeg = 120f, speedMps = 14f, accuracyM = 5f, timeMs = 4_000L)
            deps.isSimulating.value = false
            deps.isTripActive.value = true
            deps.activeDestination.value = Destination(DemoLocations.STATION_NAME, GeoPoint(24.69, 120.88))
            deps.latestFix.value = navFix
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("$flavor 導航態應啟用自訂 Marker", canvas.customVehicleMarkerActiveUpdates.last())
            assertEquals(navFix.point, canvas.vehiclePoseUpdates.last().first)

            host.registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun m7_initialLocationRetriesOnCanvasReattachAndWhenPermissionNewlyGranted() {
        // 情境 A：啟動時首次定位逾時回 null → 畫布重新掛載時允許再試一次並成功置中
        run {
            val host = createCarContext()
            val canvas1 = CapturingCanvas()
            val deps = FakeCarDeps(engineFlavor = "fallback", initialCanvas = canvas1).apply {
                initialLocationFix = null // 模擬首次逾時
            }
            val screen = CarMapScreen(host.carContext, deps)
            host.carContext.getCarService(ScreenManager::class.java).push(screen)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("啟動時應先嘗試 1 次", 1, deps.ensureInitialLocationCalls)

            // 稍後畫布重新掛載（Surface 重建），此時 GPS 就緒
            val taipei = GeoPoint(25.0478, 121.5170)
            deps.initialLocationFix = GeoFix(taipei, bearingDeg = 0f, speedMps = 0f, accuracyM = 8f, timeMs = 5_000L)
            val canvas2 = CapturingCanvas()
            deps.canvasFlow.value = canvas2
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("畫布重新掛載時應允許重新觸發初始定位", 2, deps.ensureInitialLocationCalls)
            assertTrue("重試成功後應置中至所在地", canvas2.cameraMoves.any { it.first == taipei })

            host.registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            shadowOf(Looper.getMainLooper()).idle()
        }

        // 情境 B：啟動時尚未授權 → 使用者剛授予定位權限後回到畫面，自動啟用定位圖層並觸發初始定位
        run {
            val host = createCarContext()
            val canvas = CapturingCanvas()
            val taipei = GeoPoint(25.0478, 121.5170)
            val deps = FakeCarDeps(engineFlavor = "navsdk", initialCanvas = canvas).apply {
                locationPermissionGranted = false
                initialLocationFix = GeoFix(taipei, bearingDeg = 0f, speedMps = 0f, accuracyM = 8f, timeMs = 6_000L)
            }
            val screen = CarMapScreen(host.carContext, deps)
            host.carContext.getCarService(ScreenManager::class.java).push(screen)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("無權限時不可呼叫初始定位", 0, deps.ensureInitialLocationCalls)
            assertTrue("無權限時不應開啟原生藍點", canvas.myLocationEnabledUpdates.isEmpty())

            // 使用者剛在手機授予定位權限，接著車機恢復前景（ON_PAUSE -> ON_RESUME）
            deps.locationPermissionGranted = true
            host.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            host.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("剛授權後應觸發 1 次初始定位", 1, deps.ensureInitialLocationCalls)
            assertTrue("剛授權後應開啟原生位置圖層", canvas.myLocationEnabledUpdates.contains(true))
            assertTrue("取得定位後應立即置中至所在地", canvas.cameraMoves.any { it.first == taipei })

            host.registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
