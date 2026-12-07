package com.motonav.app.car

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.OnDoneCallback
import androidx.car.app.ScreenManager
import androidx.car.app.model.Action
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.NavigationTemplate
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
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.SpeedCamAlertPreferences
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
import com.motonav.app.feature.speedcam.SpeedCamMarkerRenderer
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** M2.3：車機速度感應縮放、原生跟車降級、PAN 防搶鏡頭與置中鍵 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarMapScreenAutoZoomTest {

    private data class NavMove(val center: GeoPoint, val bearing: Float?, val zoom: Float, val tilt: Float)

    private class ZoomCanvas(var followAccepted: Boolean = true) : MapCanvas {
        val follows = mutableListOf<Float>()
        val moves = mutableListOf<Pair<GeoPoint, Float>>()
        val navMoves = mutableListOf<NavMove>()
        val biases = mutableListOf<Boolean>()
        val myLocationEnabledCalls = mutableListOf<Boolean>()
        val orientationCalls = mutableListOf<MapOrientationMode>()
        val cameraCalls: Int get() = follows.size + moves.size + navMoves.size

        override fun setCameraMarkers(markers: List<CameraMarker>) = Unit
        override fun setDarkMode(dark: Boolean) = Unit
        override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) = Unit
        override fun setMyLocationEnabled(enabled: Boolean) {
            myLocationEnabledCalls.add(enabled)
        }
        override fun moveCamera(center: GeoPoint, zoom: Float) {
            moves.add(center to zoom)
        }

        override fun moveNavigationCamera(center: GeoPoint, bearingDeg: Float?, zoom: Float, tiltDeg: Float) {
            navMoves.add(NavMove(center, bearingDeg, zoom, tiltDeg))
        }

        override fun followMyLocation(zoomLevel: Float?): Boolean {
            follows.add(zoomLevel!!)
            return followAccepted
        }

        override fun setCameraLookAheadBias(enabled: Boolean) {
            biases.add(enabled)
        }

        override fun setMapOrientationMode(mode: MapOrientationMode) {
            orientationCalls.add(mode)
        }
    }

    private class FakeRenderer(initial: MapCanvas) : CarMapRenderer {
        override val canvas: StateFlow<MapCanvas?> = MutableStateFlow<MapCanvas?>(initial)
        val overrideFlow = MutableStateFlow(false)
        override val userCameraOverride: StateFlow<Boolean> = overrideFlow
        override fun clearUserCameraOverride() {
            overrideFlow.value = false
        }

        val followLostFlow = MutableStateFlow(0)
        override val nativeFollowLostCount: StateFlow<Int> = followLostFlow

        override fun release() = Unit
    }

    private class FakeEngine : NavigationEngine {
        override val capabilities = EngineCapabilities(
            flavorName = "fallback",
            speaksGuidance = false,
            providesRoadSnappedLocation = false,
            hasBuiltInPhoneUi = false,
        )
        override val state: StateFlow<EngineState> = MutableStateFlow(EngineState.Ready)
        override val guidance: StateFlow<GuidanceState?> = MutableStateFlow(null)
        override fun areTermsAccepted(): Boolean = true
        override suspend fun initialize(activity: Activity): EngineState = EngineState.Ready
        override suspend fun probeTwoWheelerRoute(dest: Destination) =
            DiagnosticStepResult("probe", DiagnosticStatus.PASS, "ok")

        override suspend fun startGuidance(dest: Destination, option: RouteOption?): Result<Unit> =
            Result.success(Unit)

        override fun stopGuidance() = Unit
        override fun setVoiceEnabled(enabled: Boolean) = Unit
        override fun setSimulation(enabled: Boolean) = Unit
    }

    private class Deps(override val engineFlavor: String, canvas: MapCanvas) : CarAppDependencyProvider {
        val renderer = FakeRenderer(canvas)
        val tripFlow = MutableStateFlow(false)
        val destinationFlow = MutableStateFlow<Destination?>(null)
        val fixFlow = MutableStateFlow<GeoFix?>(null)
        val orientationFlow = MutableStateFlow(MapOrientationMode.DEFAULT)
        override val mapOrientationMode: StateFlow<MapOrientationMode> = orientationFlow
        override fun toggleMapOrientationMode(): MapOrientationMode =
            orientationFlow.value.toggled().also { orientationFlow.value = it }

        override val isApiKeyConfigured = true
        override val navigationEngine: NavigationEngine = FakeEngine()
        override val mapSurfaceFactory: MapSurfaceFactory = object : MapSurfaceFactory {
            @Deprecated("unused")
            override fun createPhoneMap(context: Context, lifecycle: Lifecycle): Pair<View, MapCanvas> =
                error("unused")

            override fun createPhoneMapController(context: Context): PhoneMapController = error("unused")
            override fun createCarRenderer(carContext: CarContext): CarMapRenderer = renderer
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
        override val favoriteRepository: FavoriteRepository get() = error("unused")
        override val cameraRepository: CameraRepository get() = error("unused")
        override val speechArbiter = SpeechArbiter(
            audioFocusGateway = object : AudioFocusGateway {
                override fun requestNavigationFocus() = true
                override fun abandonNavigationFocus() = Unit
            },
            speechSink = object : SpeechSink {
                override suspend fun speakText(text: String, utteranceId: String) = true
                override fun stopImmediate() = Unit
                override fun release() = Unit
            },
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
        )
        override val latestFix: StateFlow<GeoFix?> = fixFlow
        override val realLatestFix: StateFlow<GeoFix?> = fixFlow
        override val activeCameraAlert: StateFlow<ActiveCameraAlert?> = MutableStateFlow(null)
        override val alertEvents: SharedFlow<AlertEvent> = MutableSharedFlow()
        override val excludeHighway: StateFlow<Boolean> = MutableStateFlow(true)
        override val alertPreferences: StateFlow<SpeedCamAlertPreferences> =
            MutableStateFlow(SpeedCamAlertPreferences())
        override val isTripActive: StateFlow<Boolean> = tripFlow
        override val activeDestination: StateFlow<Destination?> = destinationFlow
        override val activeRoutePoints: StateFlow<List<GeoPoint>> = MutableStateFlow(emptyList())
        override val isSimulating: StateFlow<Boolean> = MutableStateFlow(false)

        var initialLocationFix: GeoFix? = null
        var ensureInitialLocationCalls: Int = 0

        override fun hasLocationPermission() = true
        override suspend fun awaitOriginFix(): GeoFix? = initialLocationFix
        override suspend fun ensureInitialLocationForCar(): GeoFix? {
            ensureInitialLocationCalls++
            val fix = initialLocationFix ?: return null
            fixFlow.value = fix
            return fix
        }
        override fun hasActiveNavigationSession() = tripFlow.value && destinationFlow.value != null
        override suspend fun startNavigationTrip(dest: Destination, option: RouteOption?): Result<Unit> =
            Result.success(Unit)

        override fun startCruiseTrip(): Result<Unit> = Result.success(Unit)
        override fun stopTrip() = Unit
        override fun stopCarInitiatedTrip() = Unit
    }

    private class Harness(
        flavor: String,
        followAccepted: Boolean = true,
        initialLocationFix: GeoFix? = null,
    ) {
        val canvas = ZoomCanvas(followAccepted)
        val deps = Deps(flavor, canvas).apply { this.initialLocationFix = initialLocationFix }
        var nowMs = 100_000L
        private var seq = 0
        val screen: CarMapScreen

        init {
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
            screen = CarMapScreen(
                carContext = carContext,
                deps = deps,
                alertPresenter = CarAlertPresenter(
                    carContext = carContext,
                    preferencesProvider = { deps.alertPreferences.value },
                ),
                markerRenderer = SpeedCamMarkerRenderer(carContext),
                nowProvider = { nowMs },
            )
            carContext.getCarService(ScreenManager::class.java).push(screen)
            idle()
        }

        fun idle() = shadowOf(Looper.getMainLooper()).idle()

        fun fix(kmh: Float, advanceMs: Long = 1_000L) {
            nowMs += advanceMs
            seq++
            deps.fixFlow.value =
                GeoFix(GeoPoint(24.68 + seq * 0.0001, 120.88), 45f, kmh / 3.6f, 5f, nowMs)
            idle()
        }

        fun loseNativeFollow() {
            deps.renderer.followLostFlow.value++
            idle()
        }

        fun advance(ms: Long) {
            nowMs += ms
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        }

        fun startNavigation() {
            deps.destinationFlow.value = Destination(DemoLocations.STATION_NAME, DemoLocations.STATION_POINT)
            deps.tripFlow.value = true
            idle()
        }

        fun template() = screen.onGetTemplate() as NavigationTemplate

        fun panMode(enabled: Boolean) {
            template().panModeDelegate!!.sendPanModeChanged(enabled, object : OnDoneCallback {})
            idle()
        }

        fun recenterActions(): List<Action> =
            template().mapActionStrip!!.actions.filter { it.type != Action.TYPE_PAN }
    }

    @Test
    fun c1_navsdk穩定車速只下發一次原生跟車且不搶鏡頭() {
        val h = Harness("navsdk")
        h.startNavigation()
        h.fix(40f, advanceMs = 2_000L) // 超過 1500ms 節流窗
        val after = h.canvas.follows.size
        assertEquals(17.40f, h.canvas.follows.last(), 0.001f)
        repeat(9) { h.fix(40f) }
        assertEquals(after, h.canvas.follows.size)
        assertTrue(h.canvas.moves.isEmpty())
        assertTrue(h.canvas.navMoves.isEmpty())
    }

    @Test
    fun c2_開始導航_0到80維持17點4_超過80拉遠() {
        val h = Harness("navsdk")
        h.fix(0f)
        assertEquals(17.40f, h.canvas.follows.last(), 0.001f)
        h.startNavigation()
        assertEquals(17.40f, h.canvas.follows.last(), 0.001f)
        repeat(10) { h.fix(80f) }
        assertEquals("0~80 km/h 全程應維持 17.40f", 17.40f, h.canvas.follows.last(), 0.001f)
        repeat(30) { h.fix(120f) }
        assertEquals(16.40f, h.canvas.follows.last(), 0.35f)
        assertTrue(h.canvas.follows.last() < 16.8f)
        assertTrue("不得每筆定位都重設倍率", h.canvas.follows.size < 15)
    }

    @Test
    fun v143_導航100與120公里皆輸出16點4() {
        listOf(100f, 120f).forEach { kmh ->
            listOf("navsdk", "fallback").forEach { flavor ->
                val h = Harness(flavor)
                h.fix(0f)
                h.startNavigation()
                // 超過 5 秒訊號間隔，平滑車速直接取新值；1.00 級急變立即套用
                h.fix(kmh, advanceMs = 6_000L)
                val zoom = if (flavor == "navsdk") h.canvas.follows.last() else h.canvas.navMoves.last().zoom
                assertEquals("$flavor $kmh km/h", 16.40f, zoom, 0.001f)
            }
        }
    }

    @Test
    fun c3_原生跟車未就緒時降級自行移動鏡頭() {
        val h = Harness("navsdk", followAccepted = false)
        h.fix(0f)
        assertEquals(17.40f, h.canvas.moves.last().second, 0.001f)
        h.startNavigation()
        assertEquals(17.40f, h.canvas.navMoves.last().zoom, 0.001f)
        assertEquals(0f, h.canvas.navMoves.last().tilt)
        val follows = h.canvas.follows.size
        h.fix(0f)
        assertTrue("未就緒時下一筆定位需重試", h.canvas.follows.size > follows)
        h.canvas.followAccepted = true
        h.fix(0f)
        val navMoves = h.canvas.navMoves.size
        h.fix(0f)
        assertEquals("就緒後交還原生跟車", navMoves, h.canvas.navMoves.size)
    }

    @Test
    fun c4_fallback待命2D_導航3D前瞻跟車() {
        val h = Harness("fallback")
        h.fix(0f)
        assertEquals(false, h.canvas.biases.last())
        assertEquals(17.40f, h.canvas.moves.last().second, 0.001f)
        assertTrue(h.canvas.navMoves.isEmpty())
        h.startNavigation()
        h.fix(30f, advanceMs = 6_000L)
        assertEquals(true, h.canvas.biases.last())
        val move = h.canvas.navMoves.last()
        assertEquals(17.40f, move.zoom, 0.001f)
        assertEquals(0f, move.tilt)
        assertEquals(45f, move.bearing!!, 0.001f)
        assertTrue(h.canvas.follows.isEmpty())
    }

    @Test
    fun c5_Pan模式期間零鏡頭呼叫_離開後立即恢復() {
        listOf("navsdk", "fallback").forEach { flavor ->
            val h = Harness(flavor)
            h.startNavigation()
            h.fix(30f)
            h.panMode(true)
            val frozen = h.canvas.cameraCalls
            h.deps.renderer.overrideFlow.value = true
            repeat(5) { h.fix(80f) }
            assertEquals("$flavor", frozen, h.canvas.cameraCalls)
            assertTrue("Pan 模式中不另外顯示置中鍵", h.recenterActions().isEmpty())
            h.panMode(false)
            assertTrue("$flavor", h.canvas.cameraCalls > frozen)
            assertEquals(false, h.deps.renderer.overrideFlow.value)
        }
    }

    @Test
    fun c6_手勢拖曳顯示置中鍵_點擊後解除並恢復跟隨() {
        listOf("navsdk", "fallback").forEach { flavor ->
            val h = Harness(flavor)
            h.startNavigation()
            h.fix(30f)
            assertTrue(h.recenterActions().isEmpty())
            h.deps.renderer.overrideFlow.value = true
            h.idle()
            val frozen = h.canvas.cameraCalls
            h.fix(30f)
            assertEquals("$flavor", frozen, h.canvas.cameraCalls)
            val button = h.recenterActions().single()
            button.onClickDelegate!!.sendClick(object : OnDoneCallback {})
            h.idle()
            assertEquals(false, h.deps.renderer.overrideFlow.value)
            assertTrue("$flavor", h.canvas.cameraCalls > frozen)
            assertTrue(h.recenterActions().isEmpty())
        }
    }

    @Test
    fun c7_SDK自行停止跟車不視為拖曳_節流間隔後自動恢復() {
        val h = Harness("navsdk")
        h.startNavigation()
        h.fix(30f, advanceMs = 6_000L)
        val follows = h.canvas.follows.size
        h.loseNativeFollow()
        assertEquals(false, h.deps.renderer.overrideFlow.value)
        assertTrue("不得出現置中鍵", h.recenterActions().isEmpty())
        h.fix(30f, advanceMs = 500L)
        h.fix(30f, advanceMs = 500L)
        assertEquals("間隔內不搶回鏡頭", follows, h.canvas.follows.size)
        assertTrue(h.canvas.moves.isEmpty())
        assertTrue(h.canvas.navMoves.isEmpty())
        h.fix(30f, advanceMs = 600L)
        assertEquals(follows + 1, h.canvas.follows.size)
        h.fix(30f)
        assertEquals("恢復後不重複下發", follows + 1, h.canvas.follows.size)
    }

    @Test
    fun c8_停車無新定位時仍會自動恢復跟車() {
        val h = Harness("navsdk")
        h.startNavigation()
        h.fix(0f)
        val follows = h.canvas.follows.size
        h.loseNativeFollow()
        h.advance(1_000L)
        assertEquals(follows, h.canvas.follows.size)
        h.advance(600L)
        assertEquals(follows + 1, h.canvas.follows.size)
    }

    @Test
    fun 預設時鐘為單調時鐘_不受系統校時影響() {
        val h = Harness("navsdk")
        val screen = CarMapScreen(h.screen.carContextForTest(), h.deps)
        val clock = CarMapScreen::class.java.getDeclaredField("nowProvider").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val now = (clock.get(screen) as () -> Long).invoke()
        assertEquals(SystemClock.elapsedRealtime(), now)
    }

    @Test
    fun 開始導航時解除先前拖曳並立即放大() {
        val h = Harness("navsdk")
        h.fix(0f)
        h.deps.renderer.overrideFlow.value = true
        h.idle()
        h.startNavigation()
        assertEquals(false, h.deps.renderer.overrideFlow.value)
        assertEquals(17.40f, h.canvas.follows.last(), 0.001f)
    }

    @Test
    fun c9_IDLE啟動無快取定位時主動定位並移至所在地不留零點() {
        val taipei = GeoPoint(25.0478, 121.5170)
        val initialFix = GeoFix(taipei, bearingDeg = 0f, speedMps = 0f, accuracyM = 8f, timeMs = 1_000L)
        listOf("navsdk", "fallback").forEach { flavor ->
            val h = Harness(flavor, initialLocationFix = initialFix)
            assertEquals("$flavor 應觸發一次初始定位", 1, h.deps.ensureInitialLocationCalls)
            assertTrue("$flavor 掛載畫布時應啟用定位圖層", h.canvas.myLocationEnabledCalls.contains(true))
            assertTrue("$flavor 取得初始座標後鏡頭應立即飛至所在地", h.canvas.moves.isNotEmpty())
            val (center, zoom) = h.canvas.moves.last()
            assertEquals(taipei.lat, center.lat, 1e-5)
            assertEquals(taipei.lng, center.lng, 1e-5)
            assertEquals(17.40f, zoom, 0.001f)
        }
    }

    // ---- M3.1-T4：車機 ActionStrip 朝向切換與鏡頭管線 ----

    private fun Harness.actionTitles(): List<String> =
        template().actionStrip!!.actions.map { it.title.toString() }

    private fun Harness.clickOrientation() {
        template().actionStrip!!.actions[1].onClickDelegate!!.sendClick(object : OnDoneCallback {})
        idle()
    }

    @Test
    fun m31_t4_ActionStrip三鍵_點朝向鍵切換並下發MapCanvas() {
        val h = Harness("fallback")
        h.fix(0f)
        assertEquals(listOf("語音開", "車頭朝上", "開始巡航"), h.actionTitles())
        assertNotNull(h.template().actionStrip!!.actions[1].icon)
        assertEquals(MapOrientationMode.HEADING_UP, h.canvas.orientationCalls.last())

        h.clickOrientation()
        assertEquals(MapOrientationMode.NORTH_UP, h.deps.orientationFlow.value)
        assertEquals(MapOrientationMode.NORTH_UP, h.canvas.orientationCalls.last())
        assertEquals(listOf("語音開", "正北朝上", "開始巡航"), h.actionTitles())

        h.clickOrientation()
        assertEquals(MapOrientationMode.HEADING_UP, h.deps.orientationFlow.value)
        assertEquals(MapOrientationMode.HEADING_UP, h.canvas.orientationCalls.last())
    }

    @Test
    fun m31_t4_fallback正北朝上_導航鏡頭bearing為0且關閉前瞻偏置_切回恢復行進方向() {
        val h = Harness("fallback")
        h.startNavigation()
        h.fix(30f, advanceMs = 6_000L)
        assertEquals(45f, h.canvas.navMoves.last().bearing!!, 0.001f)
        assertEquals(true, h.canvas.biases.last())

        h.deps.orientationFlow.value = MapOrientationMode.NORTH_UP // 模擬手機端切換
        h.idle()
        val north = h.canvas.navMoves.last()
        assertEquals(0f, north.bearing!!, 0.001f)
        assertEquals(0f, north.tilt)
        assertEquals(false, h.canvas.biases.last())
        h.fix(30f)
        assertEquals(0f, h.canvas.navMoves.last().bearing!!, 0.001f)

        h.deps.orientationFlow.value = MapOrientationMode.HEADING_UP
        h.idle()
        assertEquals(45f, h.canvas.navMoves.last().bearing!!, 0.001f)
        assertEquals(true, h.canvas.biases.last())
    }

    @Test
    fun m31_t4_navsdk切換朝向立即重新下發原生跟車_倍率不變() {
        val h = Harness("navsdk")
        h.startNavigation()
        h.fix(40f, advanceMs = 2_000L)
        val before = h.canvas.follows.size
        h.deps.orientationFlow.value = MapOrientationMode.NORTH_UP
        h.idle()
        assertEquals(MapOrientationMode.NORTH_UP, h.canvas.orientationCalls.last())
        assertEquals(before + 1, h.canvas.follows.size)
        assertEquals(17.40f, h.canvas.follows.last(), 0.001f)
        assertTrue(h.canvas.navMoves.isEmpty())
    }
}
