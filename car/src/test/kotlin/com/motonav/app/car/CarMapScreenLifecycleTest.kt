package com.motonav.app.car

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.OnDoneCallback
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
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
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.navapi.CameraMarker
import com.motonav.app.core.navapi.CarBottomStatusBarState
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * M2.1-T1 車機單一常駐全螢幕地圖（CarMapScreen）生命週期、三態自動切換與保護測試：
 * 1. MotoCarSession 預設啟動畫面為 CarMapScreen；IDLE 態為純淨全螢幕 NavigationTemplate
 *    （navigationInfo == null、destinationTravelEstimate == null、ActionStrip = [語音開, 開始巡航]、不呼 navigationStarted()）
 * 2. 手機開導航（isTripActive=true + activeDestination!=null）→ 自動切入 NAVIGATING、呼 navigationStarted()、
 *    ActionStrip 變 [語音開, 結束導航]、收到 GuidanceState 後輸出 RoutingInfo，時間路程改推送底部狀態列
 *    CarTripStatus（v1.4.4 起不再設定原生 TravelEstimate），fallback 變體同步繪製路線折線
 * 3. 手機停導航（isTripActive: true → false）→ 自動呼 navigationEnded()、清空 RoutingInfo 與時間路程膠囊、
 *    停留於 CarMapScreen 不退出、不重複呼叫 deps.stopTrip()
 * 4. CarMapScreen 銷毀（車機斷線）絕不呼叫 deps.stopTrip()；主動點車機「結束導航／結束巡航」才呼叫一次 deps.stopTrip()
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarMapScreenLifecycleTest {

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class RecordingMapCanvas : MapCanvas {
        val markersHistory = mutableListOf<List<CameraMarker>>()
        val moveCameraPoints = mutableListOf<GeoPoint>()
        val routePolylines = mutableListOf<Pair<List<GeoPoint>, GeoPoint?>>()
        var followMyLocationCalls: Int = 0
            private set

        override fun setCameraMarkers(markers: List<CameraMarker>) {
            markersHistory.add(markers)
        }

        override fun setDarkMode(dark: Boolean) = Unit
        override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) = Unit

        override fun moveCamera(center: GeoPoint, zoom: Float) {
            moveCameraPoints.add(center)
        }

        override fun setFollowMyLocation(enabled: Boolean) {
            if (enabled) followMyLocationCalls++
        }

        override fun setRoutePolyline(points: List<GeoPoint>, destination: GeoPoint?) {
            routePolylines.add(points to destination)
        }
    }

    private class FakeCarMapRenderer(
        initialCanvas: MapCanvas? = null,
    ) : CarMapRenderer {
        val canvasFlow = MutableStateFlow(initialCanvas)
        override val canvas: StateFlow<MapCanvas?> = canvasFlow
        var releaseCalls: Int = 0
            private set
        val bottomStates = mutableListOf<CarBottomStatusBarState>()

        override fun setBottomStatusBarState(state: CarBottomStatusBarState) {
            bottomStates.add(state)
        }

        override fun release() {
            releaseCalls++
        }
    }

    private class FakeNavigationEngine : NavigationEngine {
        override val capabilities = EngineCapabilities(
            flavorName = "fallback",
            speaksGuidance = false,
            providesRoadSnappedLocation = false,
            hasBuiltInPhoneUi = false,
        )
        override val state: StateFlow<EngineState> = MutableStateFlow(EngineState.Ready)
        val guidanceFlow = MutableStateFlow<GuidanceState?>(null)
        override val guidance: StateFlow<GuidanceState?> = guidanceFlow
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

    private class FakeCarDeps(
        override val engineFlavor: String = "fallback",
        initialTripActive: Boolean = false,
        initialDestination: Destination? = null,
        initialCanvas: MapCanvas? = null,
    ) : CarAppDependencyProvider {
        val tripActiveFlow = MutableStateFlow(initialTripActive)
        val destinationFlow = MutableStateFlow(initialDestination)
        val routePointsFlow = MutableStateFlow<List<GeoPoint>>(emptyList())
        val simulatingFlow = MutableStateFlow(false)
        val latestFixFlow = MutableStateFlow<GeoFix?>(null)
        val realFixFlow = MutableStateFlow<GeoFix?>(null)
        val activeAlertFlow = MutableStateFlow<ActiveCameraAlert?>(null)
        val alertEventsFlow = MutableSharedFlow<AlertEvent>(extraBufferCapacity = 16)
        val excludeHighwayFlow = MutableStateFlow(true)
        val alertPreferencesFlow = MutableStateFlow(SpeedCamAlertPreferences())
        val fakeNavEngine = FakeNavigationEngine()
        val renderer = FakeCarMapRenderer(initialCanvas)

        var startCruiseCalls: Int = 0
            private set
        var stopTripCalls: Int = 0
            private set
        var stopCarInitiatedCalls: Int = 0
            private set

        override val isApiKeyConfigured: Boolean = true
        override val navigationEngine: NavigationEngine = fakeNavEngine
        override val mapSurfaceFactory: MapSurfaceFactory = object : MapSurfaceFactory {
            @Deprecated("unused")
            override fun createPhoneMap(context: Context, lifecycle: Lifecycle): Pair<View, MapCanvas> =
                error("not used in car test")

            override fun createPhoneMapController(context: Context): PhoneMapController =
                error("not used in car test")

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
        override val favoriteRepository: FavoriteRepository
            get() = error("not used in CarMapScreen test")
        override val cameraRepository: CameraRepository
            get() = error("not used in CarMapScreen test")
        override val speechArbiter: SpeechArbiter = SpeechArbiter(
            audioFocusGateway = object : AudioFocusGateway {
                override fun requestNavigationFocus(): Boolean = true
                override fun abandonNavigationFocus() = Unit
            },
            speechSink = object : SpeechSink {
                override suspend fun speakText(text: String, utteranceId: String): Boolean = true
                override fun stopImmediate() = Unit
                override fun release() = Unit
            },
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
        )

        override val latestFix: StateFlow<GeoFix?> = latestFixFlow
        override val realLatestFix: StateFlow<GeoFix?> = realFixFlow
        override val activeCameraAlert: StateFlow<ActiveCameraAlert?> = activeAlertFlow
        override val alertEvents: SharedFlow<AlertEvent> = alertEventsFlow
        override val excludeHighway: StateFlow<Boolean> = excludeHighwayFlow
        override val alertPreferences: StateFlow<SpeedCamAlertPreferences> = alertPreferencesFlow
        override val isTripActive: StateFlow<Boolean> = tripActiveFlow
        override val activeDestination: StateFlow<Destination?> = destinationFlow
        override val activeRoutePoints: StateFlow<List<GeoPoint>> = routePointsFlow
        override val isSimulating: StateFlow<Boolean> = simulatingFlow

        override fun hasLocationPermission(): Boolean = true
        override suspend fun awaitOriginFix(): GeoFix? = null
        override fun hasActiveNavigationSession(): Boolean =
            tripActiveFlow.value && destinationFlow.value != null

        override suspend fun startNavigationTrip(dest: Destination, option: RouteOption?): Result<Unit> =
            Result.success(Unit)

        override fun startCruiseTrip(): Result<Unit> {
            startCruiseCalls++
            destinationFlow.value = null
            tripActiveFlow.value = true
            return Result.success(Unit)
        }

        override fun stopTrip() {
            stopTripCalls++
            destinationFlow.value = null
            routePointsFlow.value = emptyList()
            tripActiveFlow.value = false
        }

        override fun stopCarInitiatedTrip() {
            stopCarInitiatedCalls++
        }
    }

    private class DepsApplicationContext(
        base: Context,
        private val deps: CarAppDependencyProvider,
    ) : ContextWrapper(base), CarAppDependencyProvider by deps {
        override fun getApplicationContext(): Context = this
    }

    private fun createCarContext(
        depsForAppContext: CarAppDependencyProvider? = null,
    ): Pair<CarContext, TestLifecycleOwner> {
        val owner = TestLifecycleOwner()
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        val carContext = CarContext.create(owner.lifecycle)
        val rawApp = ApplicationProvider.getApplicationContext<Context>()
        val attachMethod = CarContext::class.java.getDeclaredMethod(
            "attachBaseContext",
            Context::class.java,
            Configuration::class.java,
        )
        attachMethod.isAccessible = true
        attachMethod.invoke(carContext, rawApp, rawApp.resources.configuration)
        if (depsForAppContext != null) {
            val baseField = ContextWrapper::class.java.getDeclaredField("mBase")
            baseField.isAccessible = true
            val currentBase = baseField.get(carContext) as Context
            baseField.set(carContext, DepsApplicationContext(currentBase, depsForAppContext))
        }
        carContext.updateHandshakeInfo(HandshakeInfo("com.motonav.app.test.host", 7))
        // 註冊 NavigationManagerCallback，使 Car App Library 的 navigationStarted()/navigationEnded() 可正常運作
        carContext.getCarService(NavigationManager::class.java).setNavigationManagerCallback(
            object : NavigationManagerCallback {
                override fun onStopNavigation() = Unit
                override fun onAutoDriveEnabled() = Unit
            },
        )
        return carContext to owner
    }

    @Test
    fun motoCarSession_startsDirectlyWithCarMapScreenInCleanIdleMode() {
        val deps = FakeCarDeps(initialTripActive = false)
        val (carContext, _) = createCarContext(depsForAppContext = deps)

        val session = MotoCarSession()
        val carContextField = Session::class.java.declaredFields.first { it.type == CarContext::class.java }
        carContextField.isAccessible = true
        carContextField.set(session, carContext)

        val rootScreen = session.onCreateScreen(Intent())
        assertTrue("MotoCarSession 預設啟動畫面必須為 CarMapScreen", rootScreen is CarMapScreen)

        val mapScreen = rootScreen as CarMapScreen
        val screenManager = carContext.getCarService(ScreenManager::class.java)
        screenManager.push(mapScreen)
        shadowOf(Looper.getMainLooper()).idle()

        val template = mapScreen.onGetTemplate()
        assertTrue("CarMapScreen 必須回傳 NavigationTemplate", template is NavigationTemplate)
        val navTemplate = template as NavigationTemplate

        assertNull("IDLE 態下不應有任何左上角清單或卡片", navTemplate.navigationInfo)
        assertNull("IDLE 態下不應有目的地 ETA", navTemplate.destinationTravelEstimate)
        assertEquals(
            listOf("語音開", "車頭朝上", "開始巡航"),
            navTemplate.actionStrip!!.actions.map { it.title.toString() },
        )
        assertFalse("IDLE 態絕不可呼叫 navigationStarted()", mapScreen.navigationStartedSentForTest())
    }

    @Test
    fun phoneStartsNavigation_autoTransitionsToNavigating_rendersRoutingAndFallbackPolyline() {
        val canvas = RecordingMapCanvas()
        val deps = FakeCarDeps(
            engineFlavor = "fallback",
            initialTripActive = false,
            initialCanvas = canvas,
        )
        val (carContext, _) = createCarContext()
        val screenManager = carContext.getCarService(ScreenManager::class.java)
        val mapScreen = CarMapScreen(carContext, deps)
        screenManager.push(mapScreen)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(CarMapMode.IDLE, mapScreen.currentModeForTest())
        assertFalse(mapScreen.navigationStartedSentForTest())

        // 手機端啟動導航：設定路線點、目的地與 isTripActive=true
        val dest = Destination(DemoLocations.STATION_NAME, DemoLocations.STATION_POINT)
        val routePts = listOf(GeoPoint(24.6800, 120.8800), dest.point)
        deps.routePointsFlow.value = routePts
        deps.destinationFlow.value = dest
        deps.tripActiveFlow.value = true
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(CarMapMode.NAVIGATING, mapScreen.currentModeForTest())
        assertTrue("進入 NAVIGATING 應呼叫 navigationStarted()", mapScreen.navigationStartedSentForTest())

        val navTemplateBeforeGuidance = mapScreen.onGetTemplate() as NavigationTemplate
        assertEquals(
            listOf("語音開", "車頭朝上", "結束導航"),
            navTemplateBeforeGuidance.actionStrip!!.actions.map { it.title.toString() },
        )
        assertTrue(
            "fallback 車機進入導航時應繪製路線折線",
            canvas.routePolylines.any { it.first == routePts && it.second == dest.point },
        )

        // 推送真實轉彎 GuidanceState → 輸出 RoutingInfo，時間路程走底部狀態列
        deps.fakeNavEngine.guidanceFlow.value = GuidanceState(
            maneuver = Maneuver.TURN_RIGHT,
            roadName = "中華路",
            instruction = "右轉進入中華路",
            distanceToStepM = 250,
            remainingDistanceM = 1_500,
            remainingTimeSec = 180,
            etaEpochMs = 1_800_000_000_000L,
            phase = GuidanceState.Phase.ENROUTE,
            hasStepInfo = true,
        )
        shadowOf(Looper.getMainLooper()).idle()

        val navTemplateWithGuidance = mapScreen.onGetTemplate() as NavigationTemplate
        assertTrue("導航中應輸出 RoutingInfo", navTemplateWithGuidance.navigationInfo is RoutingInfo)
        assertNull("v1.4.4：導航中不再設定原生 TravelEstimate", navTemplateWithGuidance.destinationTravelEstimate)
        val tripStatus = deps.renderer.bottomStates.lastOrNull()?.trip
        assertNotNull("導航中應推送底部時間路程膠囊至渲染器", tripStatus)
        assertEquals("3 分鐘", tripStatus!!.primaryText)
        assertTrue(tripStatus.secondaryText.endsWith(" · 1.5 公里"))

        // 手機端停止導航（isTripActive: true -> false）→ 自動呼叫 navigationEnded()、清空卡片、停留 CarMapScreen 不退出、不重複呼 stopTrip
        deps.tripActiveFlow.value = false
        deps.destinationFlow.value = null
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(CarMapMode.IDLE, mapScreen.currentModeForTest())
        assertFalse("離開導航後應呼叫 navigationEnded()", mapScreen.navigationStartedSentForTest())
        assertSame("停導航後應停留於 CarMapScreen 根畫面不退出", mapScreen, screenManager.top)
        assertEquals("手機端停導航不得重複呼叫 deps.stopTrip()", 0, deps.stopTripCalls)

        val idleAfterStop = mapScreen.onGetTemplate() as NavigationTemplate
        assertNull("離開導航後應清空 RoutingInfo", idleAfterStop.navigationInfo)
        assertNull("離開導航後應清空 TravelEstimate", idleAfterStop.destinationTravelEstimate)
        assertNull("離開導航後應撤除底部時間路程膠囊", deps.renderer.bottomStates.lastOrNull()?.trip)
        assertEquals(
            "離開導航後 fallback 折線應清除",
            emptyList<GeoPoint>(),
            canvas.routePolylines.last().first,
        )
    }

    @Test
    fun destroyCarMapScreen_neverCallsStopTrip_whileExplicitStopButtonCallsOnce() {
        val deps = FakeCarDeps(
            initialTripActive = true,
            initialDestination = Destination("新竹火車站", GeoPoint(24.8016, 120.9715)),
        )
        val (carContext, owner) = createCarContext()
        val screenManager = carContext.getCarService(ScreenManager::class.java)
        val mapScreen = CarMapScreen(carContext, deps)
        screenManager.push(mapScreen)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(mapScreen.navigationStartedSentForTest())

        // 模擬車機斷線銷毀 Lifecycle -> CarMapScreen.onDestroy() 絕不可呼叫 deps.stopTrip()
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("CarMapScreen 銷毀（車機斷線）不得呼叫 deps.stopTrip()", 0, deps.stopTripCalls)
        assertFalse("銷毀時應收尾 navigationEnded()", mapScreen.navigationStartedSentForTest())
        assertEquals("銷毀時應釋放地圖渲染器", 1, deps.renderer.releaseCalls)

        // 另建實例驗證：使用者點車機「開始巡航」-> CRUISE（不呼 navigationStarted），點「結束巡航」-> 呼叫一次 stopTrip()
        val deps2 = FakeCarDeps(initialTripActive = false)
        val (carContext2, _) = createCarContext()
        val mapScreen2 = CarMapScreen(carContext2, deps2)
        carContext2.getCarService(ScreenManager::class.java).push(mapScreen2)
        shadowOf(Looper.getMainLooper()).idle()

        val idleTemplate = mapScreen2.onGetTemplate() as NavigationTemplate
        val startCruiseBtn = idleTemplate.actionStrip!!.actions.first { it.title.toString() == "開始巡航" }
        startCruiseBtn.onClickDelegate!!.sendClick(object : OnDoneCallback {})
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, deps2.startCruiseCalls)
        assertEquals(CarMapMode.CRUISE, mapScreen2.currentModeForTest())
        assertFalse("CRUISE 態絕不可呼叫 navigationStarted()", mapScreen2.navigationStartedSentForTest())

        val cruiseTemplate = mapScreen2.onGetTemplate() as NavigationTemplate
        val stopCruiseBtn = cruiseTemplate.actionStrip!!.actions.first { it.title.toString() == "結束巡航" }
        stopCruiseBtn.onClickDelegate!!.sendClick(object : OnDoneCallback {})
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("主動點擊「結束巡航」應呼叫一次 deps.stopTrip()", 1, deps2.stopTripCalls)
        assertEquals(CarMapMode.IDLE, mapScreen2.currentModeForTest())
    }

    @Test
    fun navsdkCameraFollow_doesNotFightAutoFollowDuringRealNav_butFollowsDuringSimulation() {
        val canvas = RecordingMapCanvas()
        val dest = Destination(DemoLocations.STATION_NAME, DemoLocations.STATION_POINT)
        val deps = FakeCarDeps(
            engineFlavor = "navsdk",
            initialTripActive = true,
            initialDestination = dest,
            initialCanvas = canvas,
        )
        val (carContext, _) = createCarContext()
        val mapScreen = CarMapScreen(carContext, deps)
        carContext.getCarService(ScreenManager::class.java).push(mapScreen)
        shadowOf(Looper.getMainLooper()).idle()

        // navsdk 真實導航非模擬：收到定位時應交給 setFollowMyLocation(true)，不呼 moveCamera 搶鏡頭
        val fix1 = GeoFix(GeoPoint(24.6810, 120.8801), 0f, 12f, 5f, 1000L)
        deps.latestFixFlow.value = fix1
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("navsdk 真實導航時不應呼 moveCamera 搶鏡頭", canvas.moveCameraPoints.isEmpty())

        // 停止導航切到模擬演練：收到模擬座標時必須呼 moveCamera 飛至測速點
        deps.tripActiveFlow.value = false
        deps.destinationFlow.value = null
        deps.simulatingFlow.value = true
        val simFix = GeoFix(GeoPoint(24.6850, 120.8805), 0f, 15f, 5f, 2000L)
        deps.latestFixFlow.value = simFix
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("模擬演練時應呼叫 moveCamera 跟隨模擬點位", simFix.point, canvas.moveCameraPoints.last())
    }

    @Test
    fun 模擬結束後顯示定位還原且車機鏡頭不會停在模擬座標() {
        listOf("fallback", "navsdk").forEach { flavor ->
            val canvas = RecordingMapCanvas()
            val deps = FakeCarDeps(engineFlavor = flavor, initialCanvas = canvas)
            val (carContext, _) = createCarContext()
            val mapScreen = CarMapScreen(carContext, deps)
            carContext.getCarService(ScreenManager::class.java).push(mapScreen)

            val real = GeoFix(GeoPoint(24.6800, 120.8800), 0f, 0f, 5f, 1000L)
            val sim = GeoFix(GeoPoint(25.0400, 121.5600), 0f, 15f, 5f, 2000L)
            deps.realFixFlow.value = real
            deps.latestFixFlow.value = real
            deps.simulatingFlow.value = true
            deps.latestFixFlow.value = sim
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(sim.point, canvas.moveCameraPoints.last())

            val movesBeforeEnd = canvas.moveCameraPoints.size
            val followBeforeEnd = canvas.followMyLocationCalls
            // 與手機端順序一致：先關模擬旗標（此刻 latestFix 仍是模擬座標），再還原定位
            deps.simulatingFlow.value = false
            shadowOf(Looper.getMainLooper()).idle()
            deps.latestFixFlow.value = real
            shadowOf(Looper.getMainLooper()).idle()

            val movesAfterEnd = canvas.moveCameraPoints.drop(movesBeforeEnd)
            assertFalse("$flavor：結束模擬後不得再移到模擬座標", sim.point in movesAfterEnd)
            assertTrue("$flavor：結束模擬後應恢復跟隨本車", canvas.followMyLocationCalls > followBeforeEnd)
            if (flavor == "fallback") {
                assertEquals(real.point, canvas.moveCameraPoints.last())
            }
        }
    }

    @Test
    fun arrival_endsNavigationAndFallsBackToIdleChannel_thenRestartsOnNewGuidance() {
        val deps = FakeCarDeps(
            initialTripActive = true,
            initialDestination = Destination(DemoLocations.STATION_NAME, DemoLocations.STATION_POINT),
        )
        val (carContext, _) = createCarContext()
        val mapScreen = CarMapScreen(carContext, deps)
        carContext.getCarService(ScreenManager::class.java).push(mapScreen)
        shadowOf(Looper.getMainLooper()).idle()

        val enroute = GuidanceState(
            maneuver = Maneuver.TURN_RIGHT,
            roadName = "中華路",
            instruction = "右轉進入中華路",
            distanceToStepM = 250,
            remainingDistanceM = 1_500,
            remainingTimeSec = 180,
            etaEpochMs = 1_800_000_000_000L,
            phase = GuidanceState.Phase.ENROUTE,
            hasStepInfo = true,
        )
        deps.fakeNavEngine.guidanceFlow.value = enroute
        shadowOf(Looper.getMainLooper()).idle()

        deps.fakeNavEngine.guidanceFlow.value = enroute.copy(phase = GuidanceState.Phase.ARRIVED)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(mapScreen.navigationStartedSentForTest())
        val arrived = mapScreen.onGetTemplate() as NavigationTemplate
        assertNull(arrived.navigationInfo)
        assertNull(arrived.destinationTravelEstimate)

        // 抵達後殘留的指引更新不得重新進入導航
        deps.fakeNavEngine.guidanceFlow.value = enroute.copy(remainingDistanceM = 5)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(mapScreen.navigationStartedSentForTest())

        // 行程未停、重開同目的地：引擎指引先歸零再出現新指引
        deps.fakeNavEngine.guidanceFlow.value = null
        shadowOf(Looper.getMainLooper()).idle()
        deps.fakeNavEngine.guidanceFlow.value = enroute
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(mapScreen.navigationStartedSentForTest())
        assertTrue((mapScreen.onGetTemplate() as NavigationTemplate).navigationInfo is RoutingInfo)
    }
}
