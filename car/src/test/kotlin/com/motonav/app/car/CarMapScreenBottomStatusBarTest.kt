package com.motonav.app.car

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.ScreenManager
import androidx.car.app.model.Alert
import androidx.car.app.model.CarColor
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.MessageInfo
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
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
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
import com.motonav.app.feature.speedcam.SpeedCamMarkerRenderer
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * v1.4.4 車機底部整合狀態列整合測試（CarMapScreen → CarMapRenderer Overlay 通道）：
 * - 導航中推送時間路程膠囊（含 X 取消鍵）與測速膠囊，NavigationTemplate 不再帶 TravelEstimate，左上 RoutingInfo 保留
 * - 底部 X 取消鍵僅在導航通道有效（待命／巡航／抵達後點擊不結束行程）
 * - 抵達後撤除時間路程膠囊、保留測速膠囊；超速不再呼叫 AppManager.showAlert()
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarMapScreenBottomStatusBarTest {

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class RecordingCarAlertHost : CarAlertHost {
        override val carAppApiLevel: Int = 7
        override val isDarkMode: Boolean = false
        val shownAlerts = mutableListOf<Alert>()
        val dismissedIds = mutableListOf<Int>()

        override fun showAlert(alert: Alert) {
            shownAlerts.add(alert)
        }

        override fun dismissAlert(alertId: Int) {
            dismissedIds.add(alertId)
        }

        override fun showFallbackToast(message: String) = Unit
    }

    private fun makeCamera(
        id: Long = 101L,
        limitKmh: Int = 50,
        isRedLightCombo: Boolean = false,
    ): SpeedCamera = SpeedCamera(
        id = id,
        lat = DemoLocations.STATION_LAT,
        lng = DemoLocations.STATION_LNG,
        gridLat = 2742,
        gridLng = 12334,
        directionMode = DirectionMode.SINGLE,
        primaryBearing = 0f,
        secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH,
        speedLimitKmh = limitKmh,
        isHighway = false,
        isSectionSpeed = false,
        isRedLightCombo = isRedLightCombo,
        city = DemoLocations.CITY,
        district = DemoLocations.DISTRICT,
        address = "中華路與永貞路口",
        deptName = DemoLocations.POLICE_DEPT,
        branchName = DemoLocations.POLICE_BRANCH,
        rawDirection = "南向北",
    )

    private fun makeActiveAlert(
        cam: SpeedCamera,
        distanceM: Int,
        speedKmh: Int,
        isOverspeed: Boolean,
    ): ActiveCameraAlert = ActiveCameraAlert(
        camera = cam,
        distanceM = distanceM,
        distanceBucketM = if (distanceM > 200) 500 else 200,
        isOverspeed = isOverspeed,
        currentSpeedKmh = speedKmh,
        phase = if (distanceM > 200) CameraTrackPhase.WARNED_500 else CameraTrackPhase.WARNED_200,
        progressFraction = (1f - distanceM / 500f).coerceIn(0f, 1f),
        displayStepBucketM = distanceM,
    )

    private class Harness(
        val mapScreen: CarMapScreen,
        val alertHost: RecordingCarAlertHost,
        val guidanceFlow: MutableStateFlow<GuidanceState?>,
        val tripActiveFlow: MutableStateFlow<Boolean>,
        val destFlow: MutableStateFlow<Destination?>,
        val activeAlertFlow: MutableStateFlow<ActiveCameraAlert?>,
        val bottomStates: List<CarBottomStatusBarState>,
        val cancelListenerProvider: () -> (() -> Unit)?,
        val stopTripCountProvider: () -> Int,
    ) {
        val cancelListener: (() -> Unit)? get() = cancelListenerProvider()
        val stopTripCount: Int get() = stopTripCountProvider()
    }

    private fun createHarness(carApiLevel: Int = 7): Harness {
        val owner = TestLifecycleOwner()
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        val carContext = CarContext.create(owner.lifecycle)
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val attachMethod = CarContext::class.java.getDeclaredMethod(
            "attachBaseContext",
            Context::class.java,
            Configuration::class.java,
        )
        attachMethod.isAccessible = true
        attachMethod.invoke(carContext, appContext, appContext.resources.configuration)
        carContext.updateHandshakeInfo(HandshakeInfo("com.motonav.app.test.host", carApiLevel))
        carContext.getCarService(NavigationManager::class.java).setNavigationManagerCallback(
            object : NavigationManagerCallback {
                override fun onStopNavigation() = Unit
                override fun onAutoDriveEnabled() = Unit
            },
        )

        val guidanceFlow = MutableStateFlow<GuidanceState?>(null)
        val tripActiveFlow = MutableStateFlow(false)
        val destFlow = MutableStateFlow<Destination?>(null)
        val activeAlertFlow = MutableStateFlow<ActiveCameraAlert?>(null)
        val alertEventsFlow = MutableSharedFlow<AlertEvent>(extraBufferCapacity = 16)
        val prefsFlow = MutableStateFlow(SpeedCamAlertPreferences())
        val bottomStates = mutableListOf<CarBottomStatusBarState>()
        var cancelListener: (() -> Unit)? = null
        var stopTripCount = 0
        val sectionFlow = MutableStateFlow<ActiveSectionSpeedState?>(null)

        val deps = object : CarAppDependencyProvider {
            override val engineFlavor: String = "fallback"
            override val isApiKeyConfigured: Boolean = true
            override val navigationEngine: NavigationEngine = object : NavigationEngine {
                override val capabilities = EngineCapabilities("fallback", false, false, false)
                override val state: StateFlow<EngineState> = MutableStateFlow(EngineState.Ready)
                override val guidance: StateFlow<GuidanceState?> = guidanceFlow
                override fun areTermsAccepted(): Boolean = true
                override suspend fun initialize(activity: Activity): EngineState = EngineState.Ready
                override suspend fun probeTwoWheelerRoute(dest: Destination) =
                    DiagnosticStepResult("probe", DiagnosticStatus.PASS, "ok")

                override suspend fun startGuidance(dest: Destination, option: RouteOption?) = Result.success(Unit)
                override fun stopGuidance() = Unit
                override fun setVoiceEnabled(enabled: Boolean) = Unit
                override fun setSimulation(enabled: Boolean) = Unit
            }
            override val mapSurfaceFactory: MapSurfaceFactory = object : MapSurfaceFactory {
                @Deprecated("unused")
                override fun createPhoneMap(context: Context, lifecycle: Lifecycle): Pair<View, MapCanvas> = error("unused")
                override fun createPhoneMapController(context: Context): PhoneMapController = error("unused")
                override fun createCarRenderer(carContext: CarContext): CarMapRenderer = object : CarMapRenderer {
                    override val canvas: StateFlow<MapCanvas?> = MutableStateFlow(null)
                    override fun setBottomStatusBarState(state: CarBottomStatusBarState) {
                        bottomStates.add(state)
                    }
                    override fun setOnCancelNavigationClickListener(listener: (() -> Unit)?) {
                        cancelListener = listener
                    }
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
            override val favoriteRepository: FavoriteRepository get() = error("unused")
            override val cameraRepository: CameraRepository get() = error("unused")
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
            override val latestFix: StateFlow<GeoFix?> = MutableStateFlow(null)
            override val realLatestFix: StateFlow<GeoFix?> = MutableStateFlow(null)
            override val activeCameraAlert: StateFlow<ActiveCameraAlert?> = activeAlertFlow
            override val alertEvents: SharedFlow<AlertEvent> = alertEventsFlow
            override val excludeHighway: StateFlow<Boolean> = MutableStateFlow(true)
            override val alertPreferences: StateFlow<SpeedCamAlertPreferences> = prefsFlow
            override val activeSectionSpeed: StateFlow<ActiveSectionSpeedState?> = sectionFlow
            override val isTripActive: StateFlow<Boolean> = tripActiveFlow
            override val activeDestination: StateFlow<Destination?> = destFlow
            override val activeRoutePoints: StateFlow<List<GeoPoint>> = MutableStateFlow(emptyList())
            override val isSimulating: StateFlow<Boolean> = MutableStateFlow(false)
            override fun hasLocationPermission(): Boolean = true
            override suspend fun awaitOriginFix(): GeoFix? = null
            override fun hasActiveNavigationSession(): Boolean = tripActiveFlow.value && destFlow.value != null
            override suspend fun startNavigationTrip(dest: Destination, option: RouteOption?) = Result.success(Unit)
            override fun startCruiseTrip() = Result.success(Unit)
            override fun stopTrip() {
                stopTripCount++
            }
            override fun stopCarInitiatedTrip() = Unit
        }

        val alertHost = RecordingCarAlertHost()
        val renderer = SpeedCamMarkerRenderer(density = 2.0f)
        var now = 10_000L
        val alertPresenter = CarAlertPresenter(
            host = alertHost,
            markerRenderer = renderer,
            preferencesProvider = { prefsFlow.value },
            nowProvider = { now },
        )
        val mapScreen = CarMapScreen(
            carContext = carContext,
            deps = deps,
            alertPresenter = alertPresenter,
            markerRenderer = renderer,
            nowProvider = { now },
        )
        carContext.getCarService(ScreenManager::class.java).push(mapScreen)
        shadowOf(Looper.getMainLooper()).idle()

        return Harness(
            mapScreen = mapScreen,
            alertHost = alertHost,
            guidanceFlow = guidanceFlow,
            tripActiveFlow = tripActiveFlow,
            destFlow = destFlow,
            activeAlertFlow = activeAlertFlow,
            bottomStates = bottomStates,
            cancelListenerProvider = { cancelListener },
            stopTripCountProvider = { stopTripCount },
        )
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun enrouteGuidance(remainingTimeSec: Int = 1_980, remainingDistanceM: Int = 15_100) = GuidanceState(
        maneuver = Maneuver.TURN_LEFT,
        roadName = "光復路",
        instruction = "左轉光復路",
        distanceToStepM = 300,
        remainingDistanceM = remainingDistanceM,
        remainingTimeSec = remainingTimeSec,
        etaEpochMs = 1_800_000_000_000L,
        phase = GuidanceState.Phase.ENROUTE,
        hasStepInfo = true,
    )

    private fun Harness.startNavigating() {
        destFlow.value = Destination(DemoLocations.STATION_NAME, DemoLocations.STATION_POINT)
        tripActiveFlow.value = true
        guidanceFlow.value = enrouteGuidance()
        idle()
    }

    @Test
    fun navigating_tripPillWithCancel_noTravelEstimate_routingInfoKept() {
        val h = createHarness()
        h.startNavigating()
        h.activeAlertFlow.value = makeActiveAlert(makeCamera(id = 301L, limitKmh = 60), 430, speedKmh = 55, isOverspeed = false)
        idle()

        assertEquals(CarMapMode.NAVIGATING, h.mapScreen.currentModeForTest())
        val template = h.mapScreen.onGetTemplate() as NavigationTemplate
        assertTrue("左上 RoutingInfo 須保留", template.navigationInfo is RoutingInfo)
        assertNull("v1.4.4：時間路程改由底部膠囊顯示，不再設定原生 TravelEstimate", template.destinationTravelEstimate)
        assertNull(template.backgroundColor)
        assertTrue(h.alertHost.shownAlerts.isEmpty())

        val state = h.bottomStates.last()
        assertEquals(state, h.mapScreen.bottomStatusBarStateForTest())
        val trip = assertNotNullAndGet(state.trip)
        assertEquals("33 分鐘", trip.primaryText)
        assertEquals("${CarBottomStatusBarBuilder.formatClock(1_800_000_000_000L)} · 15.1 公里", trip.secondaryText)
        assertTrue(trip.showCancelButton)
        val cam = assertNotNullAndGet(state.speedCam)
        assertEquals(60, cam.speedLimitKmh)
        assertEquals("剩 430 公尺 · 固定測速", cam.primaryText)
        assertEquals("目前 55 km/h · 中華路與永貞路口", cam.secondaryText)
    }

    @Test
    fun carApi4_noSurfaceClick_hidesCancelButton_tripPillStillShown() {
        assertEquals(5, CarMapScreen.MIN_CAR_API_FOR_SURFACE_CLICK)
        val h = createHarness(carApiLevel = 4)
        h.startNavigating()

        assertEquals(CarMapMode.NAVIGATING, h.mapScreen.currentModeForTest())
        val trip = assertNotNullAndGet(h.bottomStates.last().trip)
        assertEquals("33 分鐘", trip.primaryText)
        assertFalse("Car API 4 無 Surface 點擊回呼，X 取消鍵須隱藏", trip.showCancelButton)
    }

    @Test
    fun carApi5_surfaceClickSupported_showsCancelButton() {
        val h = createHarness(carApiLevel = 5)
        h.startNavigating()
        assertTrue(assertNotNullAndGet(h.bottomStates.last().trip).showCancelButton)
    }

    @Test
    fun cancelButton_stopsTripOnlyInNavigationChannel() {
        val h = createHarness()
        val listener = assertNotNullAndGet(h.cancelListener)

        // IDLE：點擊無效
        listener()
        assertEquals(0, h.stopTripCount)

        // CRUISE：點擊無效（巡航由 ActionStrip「結束巡航」處理）
        h.tripActiveFlow.value = true
        idle()
        assertEquals(CarMapMode.CRUISE, h.mapScreen.currentModeForTest())
        listener()
        assertEquals(0, h.stopTripCount)
        assertNull("巡航不顯示時間路程膠囊", h.mapScreen.bottomStatusBarStateForTest()?.trip)

        // NAVIGATING：點擊 X 結束導航
        h.startNavigating()
        assertEquals(CarMapMode.NAVIGATING, h.mapScreen.currentModeForTest())
        listener()
        assertEquals(1, h.stopTripCount)

        // 抵達後：導航通道關閉，X 不再觸發
        h.guidanceFlow.value = enrouteGuidance().copy(phase = GuidanceState.Phase.ARRIVED, remainingDistanceM = 0, remainingTimeSec = 0)
        idle()
        listener()
        assertEquals(1, h.stopTripCount)
    }

    @Test
    fun arrival_clearsTripPill_keepsSpeedCamPill() {
        val h = createHarness()
        h.startNavigating()
        h.activeAlertFlow.value = makeActiveAlert(makeCamera(id = 302L, limitKmh = 50), 200, speedKmh = 48, isOverspeed = false)
        idle()
        assertTrue(h.bottomStates.last().trip != null)
        assertTrue(h.bottomStates.last().speedCam != null)

        h.guidanceFlow.value = enrouteGuidance().copy(phase = GuidanceState.Phase.ARRIVED, remainingDistanceM = 0, remainingTimeSec = 0)
        idle()

        val state = h.bottomStates.last()
        assertNull("抵達後時間路程膠囊須移除", state.trip)
        assertEquals(50, assertNotNullAndGet(state.speedCam).speedLimitKmh)
        assertTrue(state.isVisible)
        val template = h.mapScreen.onGetTemplate() as NavigationTemplate
        assertNull("抵達後左上 RoutingInfo 撤除", template.navigationInfo)
        assertNull(template.destinationTravelEstimate)

        // 測速通過後整條隱藏
        h.activeAlertFlow.value = null
        idle()
        assertFalse(h.bottomStates.last().isVisible)
    }

    @Test
    fun overspeed_inNavigation_turnsPillOverspeed_withoutShowAlert() {
        val h = createHarness()
        h.startNavigating()
        h.activeAlertFlow.value = makeActiveAlert(makeCamera(id = 303L, limitKmh = 60), 380, speedKmh = 78, isOverspeed = true)
        idle()

        val cam = assertNotNullAndGet(h.bottomStates.last().speedCam)
        assertTrue(cam.isOverspeed)
        assertEquals("超速！剩 380 公尺", cam.primaryText)
        assertEquals("目前 78 km/h · 固定測速", cam.secondaryText)
        assertTrue("v1.4.4：超速亦不再呼叫 showAlert", h.alertHost.shownAlerts.isEmpty())
    }

    private fun <T : Any> assertNotNullAndGet(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}
