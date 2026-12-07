package com.motonav.app.engine.fallback

import com.motonav.app.core.data.quota.InMemoryQuotaPersistence
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.navapi.LocationProvider
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.feature.speedcam.AudioFocusGateway
import com.motonav.app.feature.speedcam.SpeechArbiter
import com.motonav.app.feature.speedcam.SpeechSink
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M4（無有效定位時不以寫死座標規劃路線）與 M5（300/100/30 m 分段語音播報）驗證測試。
 */
class FallbackNavigationEngineTest {

    @Test
    fun m4_startGuidanceWithoutOriginOrPrecomputedOption_failsGracefully() = runTest {
        val fakePlanner = object : RoutePlanner {
            var called = false
            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> {
                called = true
                return Result.success(emptyList())
            }
        }
        val fakeLocation = object : LocationProvider {
            override val fixes: Flow<GeoFix> = MutableSharedFlow()
            override fun start() = Unit
            override fun stop() = Unit
            override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix? = null
        }
        val arbiter = SpeechArbiter(
            audioFocusGateway = object : AudioFocusGateway {
                override fun requestNavigationFocus(): Boolean = true
                override fun abandonNavigationFocus() = Unit
            },
            speechSink = object : SpeechSink {
                override suspend fun speakText(text: String, utteranceId: String): Boolean = true
                override suspend fun playOverspeedTone(): Boolean = true
                override fun stopImmediate() = Unit
                override fun release() = Unit
            },
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            scope = this,
        )

        val engine = FallbackNavigationEngine(
            isApiKeyConfigured = true,
            routePlanner = fakePlanner,
            locationProvider = fakeLocation,
            quotaGuard = QuotaGuard(InMemoryQuotaPersistence()),
            speechArbiter = arbiter,
        )

        val res = engine.startGuidance(Destination(DemoLocations.STATION_NAME, DemoLocations.STATION_POINT), option = null)
        assertTrue("無有效 GPS 定位時應回傳失敗而非用寫死座標算路", res.isFailure)
        assertTrue(res.exceptionOrNull()!!.message!!.contains("定位"))
        assertTrue("不應送出路線規劃請求", !fakePlanner.called)
    }

    @Test
    fun m5_segmentedGuidanceSpeech_announcesAt300m100m30mOnceEach() = runTest {
        val spoken = mutableListOf<String>()
        val arbiter = SpeechArbiter(
            audioFocusGateway = object : AudioFocusGateway {
                override fun requestNavigationFocus(): Boolean = true
                override fun abandonNavigationFocus() = Unit
            },
            speechSink = object : SpeechSink {
                override suspend fun speakText(text: String, utteranceId: String): Boolean {
                    spoken.add(text)
                    return true
                }

                override suspend fun playOverspeedTone(): Boolean = true
                override fun stopImmediate() = Unit
                override fun release() = Unit
            },
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            nowProvider = { 10_000L },
            scope = this,
        )
        val engine = FallbackNavigationEngine(
            isApiKeyConfigured = true,
            routePlanner = object : RoutePlanner {
                override suspend fun preview(
                    origin: GeoPoint,
                    dest: Destination,
                    maxOptions: Int,
                    bypassCache: Boolean,
                    quotaCategory: QuotaCategory,
                ): Result<List<RouteOption>> = Result.success(emptyList())
            },
            locationProvider = object : LocationProvider {
                override val fixes: Flow<GeoFix> = MutableSharedFlow()
                override fun start() = Unit
                override fun stop() = Unit
                override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix? = null
            },
            quotaGuard = QuotaGuard(InMemoryQuotaPersistence()),
            speechArbiter = arbiter,
        )

        fun guidanceAt(distM: Int) = GuidanceState(
            maneuver = Maneuver.TURN_LEFT,
            roadName = "中正路",
            instruction = "左轉中正路",
            distanceToStepM = distM,
            remainingDistanceM = distM + 500,
            remainingTimeSec = 60,
            etaEpochMs = 70_000L,
            phase = GuidanceState.Phase.ENROUTE,
            stepIndex = 0,
        )

        engine.handleGuidanceSpeech(guidanceAt(450)) // > 300 m 不播
        engine.handleGuidanceSpeech(guidanceAt(280)) // 300 m 播一次
        engine.handleGuidanceSpeech(guidanceAt(250)) // 同區間不重複播
        engine.handleGuidanceSpeech(guidanceAt(95))  // 100 m 播一次
        engine.handleGuidanceSpeech(guidanceAt(25))  // 30 m 播一次
        testScheduler.advanceUntilIdle()

        assertEquals(
            listOf("300公尺 左轉中正路", "100公尺 左轉中正路", "左轉中正路"),
            spoken,
        )
    }

    @Test
    fun m2t4_activeRoutePolyline_updatesOnStartAndReroute_andClearsOnStop() = runTest {
        verifyReroute()
    }

    @Test
    fun failedAndEmptyReroutesKeepOldCameraGeometryPaused() = runTest {
        verifyReroute { Result.failure(IllegalStateException("route unavailable")) }
        verifyReroute { Result.success(emptyList()) }
    }

    private suspend fun TestScope.verifyReroute(
        failedResult: (() -> Result<List<RouteOption>>)? = null,
    ) {
        val fixesFlow = MutableSharedFlow<GeoFix>(extraBufferCapacity = 16)
        val initialEncoded = "_p~iF~ps|U_ulLnnqC_mqNvxq`@" // 3 points around (38.5, -120.2)
        val reroutedEncoded = "}_ilF~ps|U_seK_seK"          // different route after reroute

        val initialOption = RouteOption(
            id = "r_init",
            distanceM = 1_500,
            durationSec = 180,
            encodedPolyline = initialEncoded,
            label = "建議機車路線",
        )
        val reroutedOption = RouteOption(
            id = "r_reroute",
            distanceM = 1_200,
            durationSec = 150,
            encodedPolyline = reroutedEncoded,
            label = "重算路線",
        )

        var rerouteCalls = 0
        val fakePlanner = object : RoutePlanner {
            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> {
                rerouteCalls++
                return failedResult?.invoke() ?: Result.success(listOf(reroutedOption))
            }
        }
        val fakeLocation = object : LocationProvider {
            override val fixes: Flow<GeoFix> = fixesFlow
            override fun start() = Unit
            override fun stop() = Unit
            override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix? = null
        }
        val arbiter = SpeechArbiter(
            audioFocusGateway = object : AudioFocusGateway {
                override fun requestNavigationFocus(): Boolean = true
                override fun abandonNavigationFocus() = Unit
            },
            speechSink = object : SpeechSink {
                override suspend fun speakText(text: String, utteranceId: String): Boolean = true
                override suspend fun playOverspeedTone(): Boolean = true
                override fun stopImmediate() = Unit
                override fun release() = Unit
            },
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            scope = this,
        )

        val engine = FallbackNavigationEngine(
            isApiKeyConfigured = true,
            routePlanner = fakePlanner,
            locationProvider = fakeLocation,
            quotaGuard = QuotaGuard(InMemoryQuotaPersistence()),
            speechArbiter = arbiter,
            scope = this,
        )

        // 1. 啟動導航後 activeRoutePolyline 應填入初始路線解碼點集
        val dest = Destination("目的地", FallbackRouteFollower.decodePolyline(initialEncoded).last())
        assertTrue(engine.startGuidance(dest, option = initialOption).isSuccess)
        testScheduler.runCurrent() // 讓 followJob 完成訂閱 fixesFlow
        val initialPts = FallbackRouteFollower.decodePolyline(initialEncoded)
        assertEquals(initialPts, engine.activeRoutePolyline.value)
        assertTrue(engine.activeRoutePolyline.value.size >= 2)

        // 2. 連續送出 3 筆明顯偏離 (> 40m, accuracy < 25m) 觸發偏航重算 -> activeRoutePolyline 同步換成重算新折線
        val farOffPoint = DemoLocations.STATION_POINT
        repeat(3) { i ->
            fixesFlow.emit(
                GeoFix(
                    point = farOffPoint,
                    bearingDeg = 0f,
                    speedMps = 12f,
                    accuracyM = 5f,
                    timeMs = 10_000L + i * 1_000L,
                ),
            )
            testScheduler.runCurrent()
        }
        testScheduler.advanceUntilIdle()
        assertEquals("偏航 3 筆應觸發 1 次重算", 1, rerouteCalls)
        val cameraRoute = engine.cameraRouteState.value
        if (failedResult != null) {
            assertTrue(cameraRoute.pending)
            assertEquals(initialPts, cameraRoute.points)
        } else {
            assertEquals(FallbackRouteFollower.decodePolyline(reroutedEncoded), engine.activeRoutePolyline.value)
            assertEquals(engine.activeRoutePolyline.value, cameraRoute.points)
            assertEquals(false, cameraRoute.pending)
        }

        // 3. 停止導航後 activeRoutePolyline 清空
        engine.stopGuidance()
        assertTrue("停止導航後 activeRoutePolyline 必須清空", engine.activeRoutePolyline.value.isEmpty())
    }
}
