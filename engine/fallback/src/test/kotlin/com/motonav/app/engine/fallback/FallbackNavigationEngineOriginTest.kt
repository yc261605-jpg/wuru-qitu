package com.motonav.app.engine.fallback

import com.motonav.app.core.data.quota.InMemoryQuotaPersistence
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.RouteStep
import com.motonav.app.core.navapi.DiagnosticStatus
import com.motonav.app.core.navapi.EngineState
import com.motonav.app.core.navapi.FreshOrigin
import com.motonav.app.core.navapi.LatestFixStore
import com.motonav.app.core.navapi.LocationProvider
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.feature.speedcam.AudioFocusGateway
import com.motonav.app.feature.speedcam.SpeechArbiter
import com.motonav.app.feature.speedcam.SpeechSink
import com.motonav.app.feature.speedcam.GeoMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NB1：行程開始前取得真實即時定位、模擬／過期定位不得作為算路起點；
 * m3：抵達目的地後立即停止追蹤，騎離 40 m 不再重算扣額度。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FallbackNavigationEngineOriginTest {

    private val dest = Destination(DemoLocations.STATION_NAME, DemoLocations.STATION_POINT)
    private val fixPoint = GeoPoint(24.6700, 120.8700)

    private class FakeLocationProvider(var onAwait: () -> GeoFix? = { null }) : LocationProvider {
        val mutableFixes = MutableSharedFlow<GeoFix>(extraBufferCapacity = 16)
        var awaitCalls = 0
        override val fixes: Flow<GeoFix> = mutableFixes
        override fun start() = Unit
        override fun stop() = Unit
        override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix? {
            awaitCalls++
            return onAwait()
        }
    }

    private class RecordingPlanner(private val route: RouteOption) : RoutePlanner {
        val origins = mutableListOf<GeoPoint>()
        override suspend fun preview(
            origin: GeoPoint,
            dest: Destination,
            maxOptions: Int,
            bypassCache: Boolean,
            quotaCategory: QuotaCategory,
        ): Result<List<RouteOption>> {
            origins.add(origin)
            return Result.success(listOf(route))
        }
    }

    private fun fix(point: GeoPoint, timeMs: Long) =
        GeoFix(point = point, bearingDeg = 0f, speedMps = 5f, accuracyM = 5f, timeMs = timeMs)

    private fun route(): RouteOption {
        val end = GeoMath.destinationPoint(fixPoint, 0.0, 800.0)
        return RouteOption(
            id = "r",
            distanceM = 800,
            durationSec = 120,
            encodedPolyline = "",
            steps = listOf(
                RouteStep(
                    maneuver = Maneuver.STRAIGHT,
                    instruction = "直行",
                    roadName = "中正路",
                    distanceM = 800,
                    startPoint = fixPoint,
                    endPoint = end,
                ),
            ),
        )
    }

    private fun silentArbiter(scope: CoroutineScope) = SpeechArbiter(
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
        scope = scope,
    )

    private fun TestScope.newEngine(
        provider: LocationProvider,
        planner: RoutePlanner,
        now: () -> Long,
    ) = FallbackNavigationEngine(
        isApiKeyConfigured = true,
        routePlanner = planner,
        locationProvider = provider,
        quotaGuard = QuotaGuard(InMemoryQuotaPersistence()),
        speechArbiter = silentArbiter(backgroundScope),
        nowProvider = now,
        scope = backgroundScope,
    )

    @Test
    fun nb1_freshLaunchWithoutAnyTrip_startGuidanceUsesAwaitedRealFixAsOrigin() = runTest {
        val now = 1_000_000L
        val provider = FakeLocationProvider { fix(fixPoint, timeMs = now - 2_000L) }
        val planner = RecordingPlanner(route())
        val engine = newEngine(provider, planner) { now }

        val res = engine.startGuidance(dest, option = null)

        assertTrue("全新啟動、無任何行程時備案導航應能取得即時定位並算路", res.isSuccess)
        assertEquals(1, provider.awaitCalls)
        assertEquals(listOf(fixPoint), planner.origins)
        assertTrue(engine.state.value is EngineState.Guiding)
    }

    @Test
    fun nb1_awaitTimeoutOrNoPermission_failsWithClearMessage_andNeverCallsPaidPlanner() = runTest {
        val provider = FakeLocationProvider { null }
        val planner = RecordingPlanner(route())
        val engine = newEngine(provider, planner) { 1_000_000L }

        val res = engine.startGuidance(dest, option = null)

        assertTrue(res.isFailure)
        assertEquals(FreshOrigin.ERROR_NO_FIX, res.exceptionOrNull()!!.message)
        assertTrue("取不到定位時不得送出付費算路", planner.origins.isEmpty())
    }

    @Test
    fun nb1_diagnosticGate3_usesAwaitedFix_andWarnsWhenUnavailable() = runTest {
        val now = 1_000_000L
        val okProvider = FakeLocationProvider { fix(fixPoint, now) }
        val okPlanner = RecordingPlanner(route())
        val okResult = newEngine(okProvider, okPlanner) { now }.probeTwoWheelerRoute(dest)
        assertEquals(DiagnosticStatus.PASS, okResult.status)
        assertEquals(listOf(fixPoint), okPlanner.origins)

        val noFixPlanner = RecordingPlanner(route())
        val warn = newEngine(FakeLocationProvider { null }, noFixPlanner) { now }.probeTwoWheelerRoute(dest)
        assertEquals(DiagnosticStatus.WARN, warn.status)
        assertTrue(noFixPlanner.origins.isEmpty())
    }

    @Test
    fun nb1_cachedRealFixWithin30s_isReused_butOlderThan30sIsNeverUsedAsOrigin() = runTest {
        var now = 1_000_000L
        val provider = FakeLocationProvider { fix(GeoPoint(24.7000, 120.9000), timeMs = now) }
        val planner = RecordingPlanner(route())
        val engine = newEngine(provider, planner) { now }

        // 先以預算好的路線開始一段行程，followJob 收到一筆真實定位後停止行程
        engine.startGuidance(dest, option = route())
        runCurrent()
        provider.mutableFixes.emit(fix(fixPoint, timeMs = now))
        runCurrent()
        engine.stopGuidance()

        // 29 秒後：快取真實定位仍新鮮，直接重用，不呼叫即時定位
        now += 29_000L
        engine.startGuidance(dest, option = null)
        assertEquals(0, provider.awaitCalls)
        assertEquals(fixPoint, planner.origins.last())
        engine.stopGuidance()

        // 再過 31 秒：已超過 30 秒視為過期，必須改呼叫即時定位並使用新座標
        now += 31_000L
        engine.startGuidance(dest, option = null)
        assertEquals(1, provider.awaitCalls)
        assertEquals(GeoPoint(24.7000, 120.9000), planner.origins.last())
    }

    @Test
    fun nb1_simulatedFixNeverBecomesNavigationOrigin_andStaleRealFixTriggersFreshRequest() = runTest {
        val store = LatestFixStore()
        val now = 5_000_000L
        val simulated = fix(GeoPoint(23.5, 121.0), timeMs = now)
        store.onFix(simulated, simulated = true)

        // HUD 顯示可見，但導航起點用的真實欄位必須為空
        assertEquals(simulated, store.displayFix.value)
        assertNull(store.realFix.value)

        val fresh = fix(fixPoint, timeMs = now)
        val provider = FakeLocationProvider { fresh }
        val resolved = FreshOrigin.resolve(store.realFix.value, { now }, provider)
        assertEquals("模擬座標不可作為算路起點，應改取即時定位", fresh, resolved)
        assertEquals(1, provider.awaitCalls)

        // 真實定位超過 30 秒視為過期，不可使用
        val staleReal = fix(GeoPoint(22.0, 120.0), timeMs = now - 30_001L)
        store.onFix(staleReal, simulated = false)
        val provider2 = FakeLocationProvider { fresh }
        assertEquals(fresh, FreshOrigin.resolve(store.realFix.value, { now }, provider2))
        assertEquals(1, provider2.awaitCalls)

        // 真實定位 ≤ 30 秒則直接使用；之後即使模擬定位覆蓋顯示欄位，真實欄位也不變
        val freshReal = fix(fixPoint, timeMs = now - 30_000L)
        store.onFix(freshReal, simulated = false)
        store.onFix(simulated, simulated = true)
        val provider3 = FakeLocationProvider { null }
        assertEquals(freshReal, FreshOrigin.resolve(store.realFix.value, { now }, provider3))
        assertEquals(0, provider3.awaitCalls)
    }

    @Test
    fun m3_afterArrival_followerCleared_andRidingAway40mDoesNotTriggerPaidReroute() = runTest {
        val now = 1_000_000L
        val provider = FakeLocationProvider { fix(fixPoint, now) }
        val planner = RecordingPlanner(route())
        val engine = newEngine(provider, planner) { now }
        val r = route()

        engine.startGuidance(dest, option = r)
        runCurrent()

        val destPoint = r.steps.last().endPoint
        provider.mutableFixes.emit(fix(destPoint, timeMs = now + 1_000L))
        runCurrent()
        assertEquals(com.motonav.app.core.model.GuidanceState.Phase.ARRIVED, engine.guidance.value?.phase)

        // 抵達後騎離 60 m（> 40 m 偏航門檻）連續多筆，不應觸發任何重算
        val away = GeoMath.destinationPoint(destPoint, 90.0, 60.0)
        repeat(5) { i ->
            provider.mutableFixes.emit(fix(away, timeMs = now + 2_000L + i * 1_000L))
            runCurrent()
        }
        assertTrue("抵達後不應再送出重算請求", planner.origins.isEmpty())
        assertEquals(EngineState.Ready, engine.state.value)
    }
}
