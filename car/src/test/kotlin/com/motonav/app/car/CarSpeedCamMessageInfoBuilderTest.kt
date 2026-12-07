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
 * M2.1-T2 車機測速倒數雙通道單元測試：
 * 1. CarSpeedCamMessageInfoBuilder：10m 步進格式化（500→325→100→48m）、無 tint 64dp 圖示、
 *    一般態 backgroundColor == null、超速態 CarColor.RED、OVERSPEED_ONLY 與 PASSED 歸 null
 * 2. v1.4.4 CarMapScreen 測速通道改為底部整合狀態列：
 *    - IDLE / CRUISE（含模擬）／NAVIGATING 三態皆推送 CarSpeedCamStatus 至渲染器 Overlay，
 *      不再設定 MessageInfo／背景色，亦不呼 showAlert
 *    - NAVIGATING：NavigationTemplate 左上仍保留 RoutingInfo，時間路程改走底部 CarTripStatus
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarSpeedCamMessageInfoBuilderTest {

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

    @Test
    fun builder_formatsNormalApproachSteps_overspeedRed_andNullOnPassedOrOverspeedOnly() {
        val renderer = SpeedCamMarkerRenderer(density = 2.0f)
        val cam = makeCamera(id = 10L, limitKmh = 50, isRedLightCombo = true)
        val alwaysPrefs = SpeedCamAlertPreferences(triggerMode = AlertTriggerMode.ALWAYS_ON_APPROACH)

        // 1. 一般接近 500 -> 325 -> 100 -> 48m（10m 步進，<=50m 精確至 1m 並至少 10m）
        val cases = listOf(500 to 500, 325 to 330, 100 to 100, 48 to 48)
        for ((rawDist, expectedDist) in cases) {
            val banner = CarSpeedCamMessageInfoBuilder.build(
                activeAlert = makeActiveAlert(cam, rawDist, speedKmh = 45, isOverspeed = false),
                prefs = alwaysPrefs,
                isDarkMode = false,
                markerRenderer = renderer,
            )
            assertNotNull(banner)
            assertEquals("限速 50 · 剩 $expectedDist 公尺", banner!!.messageInfo.title.toString())
            assertTrue(banner.messageInfo.text.toString().contains("闖紅燈測速"))
            assertTrue(banner.messageInfo.text.toString().contains("目前 45 km/h"))
            assertNotNull(banner.messageInfo.image)
            assertNull("64dp 神盾圓標不可設 tint", banner.messageInfo.image!!.tint)
            assertNull("一般接近態不應覆蓋卡片底色", banner.backgroundColor)
        }

        // 2. 超速態：主標「超速！限速 XX · 剩 XXX 公尺」、backgroundColor == CarColor.RED
        val overspeedBanner = CarSpeedCamMessageInfoBuilder.build(
            activeAlert = makeActiveAlert(cam, 240, speedKmh = 68, isOverspeed = true),
            prefs = alwaysPrefs,
            isDarkMode = true,
            markerRenderer = renderer,
        )
        assertNotNull(overspeedBanner)
        assertEquals("超速！限速 50 · 剩 240 公尺", overspeedBanner!!.messageInfo.title.toString())
        assertEquals("目前 68 km/h · 闖紅燈測速", overspeedBanner.messageInfo.text.toString())
        assertEquals(CarColor.RED, overspeedBanner.backgroundColor)
        assertNull("超速態圖示不可設 tint", overspeedBanner.messageInfo.image!!.tint)

        // 3. OVERSPEED_ONLY 未超速回 null；超速時回紅卡
        val overspeedOnlyPrefs = SpeedCamAlertPreferences(triggerMode = AlertTriggerMode.OVERSPEED_ONLY)
        assertNull(
            "OVERSPEED_ONLY 未超速應回傳 null",
            CarSpeedCamMessageInfoBuilder.build(
                activeAlert = makeActiveAlert(cam, 300, speedKmh = 45, isOverspeed = false),
                prefs = overspeedOnlyPrefs,
                isDarkMode = false,
                markerRenderer = renderer,
            ),
        )
        assertNotNull(
            CarSpeedCamMessageInfoBuilder.build(
                activeAlert = makeActiveAlert(cam, 200, speedKmh = 70, isOverspeed = true),
                prefs = overspeedOnlyPrefs,
                isDarkMode = false,
                markerRenderer = renderer,
            ),
        )

        // 4. 通過清空（activeAlert == null）回 null
        assertNull(
            CarSpeedCamMessageInfoBuilder.build(
                activeAlert = null,
                prefs = alwaysPrefs,
                isDarkMode = false,
                markerRenderer = renderer,
            ),
        )
    }

    @Test
    fun carMapScreen_bottomStatusBarChannel_allModes_noMessageInfoNoShowAlert() {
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
        carContext.updateHandshakeInfo(HandshakeInfo("com.motonav.app.test.host", 7))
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
            override val isTripActive: StateFlow<Boolean> = tripActiveFlow
            override val activeDestination: StateFlow<Destination?> = destFlow
            override val activeRoutePoints: StateFlow<List<GeoPoint>> = MutableStateFlow(emptyList())
            override val isSimulating: StateFlow<Boolean> = MutableStateFlow(false)
            override fun hasLocationPermission(): Boolean = true
            override suspend fun awaitOriginFix(): GeoFix? = null
            override fun hasActiveNavigationSession(): Boolean = tripActiveFlow.value && destFlow.value != null
            override suspend fun startNavigationTrip(dest: Destination, option: RouteOption?) = Result.success(Unit)
            override fun startCruiseTrip() = Result.success(Unit)
            override fun stopTrip() = Unit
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

        val cam = makeCamera(id = 202L, limitKmh = 60)

        // 1. IDLE（含測速模擬）：送出 activeCameraAlert + AlertEvent.Approach -> 走底部測速膠囊，不設 MessageInfo、不呼 showAlert
        activeAlertFlow.value = makeActiveAlert(cam, 450, speedKmh = 52, isOverspeed = false)
        alertEventsFlow.tryEmit(AlertEvent.Approach(cam, 450, 500))
        shadowOf(Looper.getMainLooper()).idle()

        val idleWithCam = mapScreen.onGetTemplate() as NavigationTemplate
        assertNull("v1.4.4：非導航態不再使用左上 MessageInfo 黑卡", idleWithCam.navigationInfo)
        assertNull(idleWithCam.backgroundColor)
        val idleState = bottomStates.last()
        assertNull("非導航態不得出現時間路程膠囊", idleState.trip)
        assertEquals(60, idleState.speedCam!!.speedLimitKmh)
        assertEquals("剩 450 公尺 · 固定測速", idleState.speedCam!!.primaryText)
        assertEquals("目前 52 km/h · 中華路與永貞路口", idleState.speedCam!!.secondaryText)
        assertTrue("非導航態不得呼叫 AppManager.showAlert", alertHost.shownAlerts.isEmpty())

        // 模擬進入超速 -> 測速膠囊立即轉超速（不再設定 CarColor.RED 底色）
        now += 100L
        activeAlertFlow.value = makeActiveAlert(cam, 380, speedKmh = 78, isOverspeed = true)
        shadowOf(Looper.getMainLooper()).idle()

        val idleOverspeed = mapScreen.onGetTemplate() as NavigationTemplate
        assertNull(idleOverspeed.backgroundColor)
        assertNull(idleOverspeed.navigationInfo)
        assertTrue(bottomStates.last().speedCam!!.isOverspeed)
        assertEquals("超速！剩 380 公尺", bottomStates.last().speedCam!!.primaryText)
        assertTrue(alertHost.shownAlerts.isEmpty())

        // 通過後清空 -> 底部狀態列整條隱藏
        now += 100L
        activeAlertFlow.value = null
        shadowOf(Looper.getMainLooper()).idle()
        assertNull((mapScreen.onGetTemplate() as NavigationTemplate).navigationInfo)
        assertFalse("通過清空後底部狀態列應隱藏", bottomStates.last().isVisible)

        // 2. 切換至 NAVIGATING：左上角保留給 RoutingInfo，測速與時間路程皆走底部狀態列
        destFlow.value = Destination(DemoLocations.STATION_NAME, DemoLocations.STATION_POINT)
        tripActiveFlow.value = true
        guidanceFlow.value = GuidanceState(
            maneuver = Maneuver.TURN_LEFT,
            roadName = "光復路",
            instruction = "左轉光復路",
            distanceToStepM = 300,
            remainingDistanceM = 2_000,
            remainingTimeSec = 240,
            etaEpochMs = 1_800_000_000_000L,
            phase = GuidanceState.Phase.ENROUTE,
            hasStepInfo = true,
        )
        now += 1_000L
        activeAlertFlow.value = makeActiveAlert(cam, 490, speedKmh = 55, isOverspeed = false)
        alertEventsFlow.tryEmit(AlertEvent.Approach(cam, 490, 500))
        shadowOf(Looper.getMainLooper()).idle()

        val navTemplate = mapScreen.onGetTemplate() as NavigationTemplate
        assertTrue("導航中左上角必須保留給 RoutingInfo", navTemplate.navigationInfo is RoutingInfo)
        assertNull("v1.4.4：導航中不再設定原生 TravelEstimate", navTemplate.destinationTravelEstimate)
        assertTrue("v1.4.4：導航中測速不再呼叫 AppManager.showAlert()", alertHost.shownAlerts.isEmpty())
        val navState = bottomStates.last()
        assertEquals("4 分鐘", navState.trip!!.primaryText)
        assertTrue(navState.trip!!.secondaryText.endsWith(" · 2.0 公里"))
        assertEquals("剩 490 公尺 · 固定測速", navState.speedCam!!.primaryText)

        // 離開導航回 IDLE：時間路程與測速膠囊皆撤除
        tripActiveFlow.value = false
        destFlow.value = null
        activeAlertFlow.value = null
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("離開導航後底部狀態列應隱藏", bottomStates.last().isVisible)
        assertTrue(alertHost.shownAlerts.isEmpty())
    }
}
