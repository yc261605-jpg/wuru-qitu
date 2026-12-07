package com.motonav.app.engine.fallback

import com.motonav.app.core.data.quota.InMemoryQuotaPersistence
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.RouteStep
import com.motonav.app.core.navapi.EngineState
import com.motonav.app.core.navapi.FreshOrigin
import com.motonav.app.core.navapi.LocationProvider
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.feature.speedcam.AudioFocusGateway
import com.motonav.app.feature.speedcam.GeoMath
import com.motonav.app.feature.speedcam.SpeechArbiter
import com.motonav.app.feature.speedcam.SpeechSink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3-T3：Fallback 多停靠點逐 leg 推進、不提早結束行程、偏航重算僅帶剩餘站點、以及最終點 ARRIVED 驗證測試。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FallbackMultiWaypointFollowerTest {

    private fun buildThreeLegRoute(
        p0: GeoPoint,
        stop1: Destination,
        stop2: Destination,
        dest: Destination,
    ): RouteOption = RouteOption(
        id = "multi_3leg",
        distanceM = 1500,
        durationSec = 180,
        encodedPolyline = "",
        steps = listOf(
            RouteStep(
                maneuver = Maneuver.STRAIGHT,
                instruction = "沿中華路前往第一站",
                roadName = "中華路",
                distanceM = 500,
                startPoint = p0,
                endPoint = stop1.point,
                legIndex = 0,
            ),
            RouteStep(
                maneuver = Maneuver.TURN_RIGHT,
                instruction = "右轉前往第二站",
                roadName = "光復路",
                distanceM = 500,
                startPoint = stop1.point,
                endPoint = stop2.point,
                legIndex = 1,
            ),
            RouteStep(
                maneuver = Maneuver.TURN_LEFT,
                instruction = "左轉前往最終目的地",
                roadName = "中正路",
                distanceM = 500,
                startPoint = stop2.point,
                endPoint = dest.point,
                legIndex = 2,
            ),
        ),
    )

    @Test
    fun twoIntermediateStops_advanceSequentiallyWithoutEarlyArrived_andFinishAtFinalDestination() {
        val p0 = GeoPoint(24.6800, 120.8800)
        val p1 = GeoMath.destinationPoint(p0, bearingDeg = 0.0, distanceM = 500.0)
        val p2 = GeoMath.destinationPoint(p1, bearingDeg = 90.0, distanceM = 500.0)
        val pDest = GeoMath.destinationPoint(p2, bearingDeg = 0.0, distanceM = 500.0)

        val stop1 = Destination("加油站 A", p1)
        val stop2 = Destination("超商 B", p2)
        val dest = Destination("終點車站", pDest)

        val follower = FallbackRouteFollower()
        follower.setRoute(
            option = buildThreeLegRoute(p0, stop1, stop2, dest),
            nowMs = 1_000L,
            waypoints = listOf(stop1, stop2),
        )
        assertEquals(2, follower.getRemainingWaypoints().size)

        // 1. 尚有中途點時，就算座標暫時靠近終點也不提早 ARRIVED
        val nearDestEarly = follower.onLocation(pDest, speedMps = 10f, accuracyM = 5f, nowMs = 1_500L)!!
        assertNotEquals("仍有未達停靠點時不可提早 ARRIVED", GuidanceState.Phase.ARRIVED, nearDestEarly.guidance.phase)
        assertEquals(2, nearDestEarly.remainingWaypoints.size)

        // 2. 抵達第一停靠點（距 stop1 15m <= 35m）→ 移除 stop1、不結束行程、推進至 leg 1
        val nearStop1 = GeoMath.destinationPoint(p1, bearingDeg = 180.0, distanceM = 15.0)
        val u1 = follower.onLocation(nearStop1, speedMps = 8f, accuracyM = 5f, nowMs = 2_000L)!!
        assertEquals(GuidanceState.Phase.ENROUTE, u1.guidance.phase)
        assertEquals(stop1, u1.arrivedWaypoint)
        assertEquals("加油站 A", u1.guidance.waypointArrivedName)
        assertEquals(listOf(stop2), u1.remainingWaypoints)
        assertEquals(1, u1.guidance.remainingWaypointCount)
        assertEquals("應推進至 leg 1 的第一步（index = 1）", 1, u1.guidance.stepIndex)

        // 3. 抵達第二停靠點（距 stop2 20m <= 35m）→ 移除 stop2、仍為 ENROUTE、推進至 leg 2
        val nearStop2 = GeoMath.destinationPoint(p2, bearingDeg = 270.0, distanceM = 20.0)
        val u2 = follower.onLocation(nearStop2, speedMps = 8f, accuracyM = 5f, nowMs = 3_000L)!!
        assertEquals(GuidanceState.Phase.ENROUTE, u2.guidance.phase)
        assertEquals(stop2, u2.arrivedWaypoint)
        assertEquals("超商 B", u2.guidance.waypointArrivedName)
        assertTrue(u2.remainingWaypoints.isEmpty())
        assertEquals(0, u2.guidance.remainingWaypointCount)
        assertEquals("應推進至 leg 2 的第一步（index = 2）", 2, u2.guidance.stepIndex)

        // 4. 所有停靠點都已抵達後，進入最終目的地 20m 內才發 ARRIVED
        val nearFinal = GeoMath.destinationPoint(pDest, bearingDeg = 180.0, distanceM = 20.0)
        val uFinal = follower.onLocation(nearFinal, speedMps = 5f, accuracyM = 5f, nowMs = 4_000L)!!
        assertEquals(GuidanceState.Phase.ARRIVED, uFinal.guidance.phase)
        assertNull(uFinal.arrivedWaypoint)
    }

    @Test
    fun rerouteAfterFirstStop_onlyPassesRemainingWaypointsToRoutePlanner() = runTest {
        val p0 = GeoPoint(24.6800, 120.8800)
        val p1 = GeoMath.destinationPoint(p0, bearingDeg = 0.0, distanceM = 400.0)
        val p2 = GeoMath.destinationPoint(p1, bearingDeg = 0.0, distanceM = 400.0)
        val pDest = GeoMath.destinationPoint(p2, bearingDeg = 0.0, distanceM = 400.0)

        val stop1 = Destination("停靠點 1", p1)
        val stop2 = Destination("停靠點 2", p2)
        val dest = Destination("最終站", pDest)

        val rerouteWaypointsCaptured = mutableListOf<List<Destination>>()
        val encodedStraight = encodePolyline(listOf(p0, p1, p2, pDest))
        val initialRoute = buildThreeLegRoute(p0, stop1, stop2, dest).copy(encodedPolyline = encodedStraight)

        val fakePlanner = object : RoutePlanner {
            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> = preview(origin, dest, emptyList(), maxOptions, bypassCache, quotaCategory)

            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                waypoints: List<Destination>,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> {
                rerouteWaypointsCaptured.add(waypoints)
                return Result.success(listOf(initialRoute))
            }
        }

        val fixesFlow = MutableSharedFlow<GeoFix>(extraBufferCapacity = 16)
        val fakeLocation = object : LocationProvider {
            override val fixes: Flow<GeoFix> = fixesFlow
            override fun start() = Unit
            override fun stop() = Unit
            override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix = GeoFix(p0, 0f, 10f, 5f, 1_000L)
        }
        val spokenTexts = mutableListOf<String>()
        val arbiter = SpeechArbiter(
            audioFocusGateway = object : AudioFocusGateway {
                override fun requestNavigationFocus(): Boolean = true
                override fun abandonNavigationFocus() = Unit
            },
            speechSink = object : SpeechSink {
                override suspend fun speakText(text: String, utteranceId: String): Boolean {
                    spokenTexts.add(text)
                    return true
                }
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
            nowProvider = { 10_000L },
            scope = this,
        )

        assertTrue(engine.startGuidance(dest, waypoints = listOf(stop1, stop2), option = initialRoute).isSuccess)
        runCurrent()
        assertEquals(4, engine.activeRoutePolyline.value.size)
        assertEquals(listOf(stop1, stop2), engine.remainingWaypoints.value)

        // 先抵達 stop1
        fixesFlow.emit(GeoFix(p1, 0f, 10f, 5f, 11_000L))
        runCurrent()
        assertEquals("已抵達 stop1，只剩 stop2", listOf(stop2), engine.remainingWaypoints.value)

        // 接著在往 stop2 途中連續偏航 3 次（往東偏移 200m）
        val offPoint = GeoMath.destinationPoint(p1, bearingDeg = 90.0, distanceM = 200.0)
        repeat(3) { i ->
            fixesFlow.emit(GeoFix(offPoint, 90f, 10f, 5f, 12_000L + i * 1_000L))
            runCurrent()
        }
        advanceUntilIdle()

        assertEquals("應觸發 1 次偏航重算", 1, rerouteWaypointsCaptured.size)
        assertEquals("偏航重算只可帶剩餘的 stop2，不得重複帶已抵達的 stop1", listOf(stop2), rerouteWaypointsCaptured[0])
        assertTrue(spokenTexts.any { it == "抵達停靠點" })

        // 導航中即時新增停靠點（updateWaypoints）：重算並同步剩餘停靠點
        val stop3 = Destination("咖啡廳 3", GeoMath.destinationPoint(p2, bearingDeg = 45.0, distanceM = 150.0))
        assertTrue(engine.updateWaypoints(dest, listOf(stop2, stop3)).isSuccess)
        assertEquals(listOf(stop2, stop3), engine.remainingWaypoints.value)
        assertEquals(listOf(stop2, stop3), rerouteWaypointsCaptured.last())

        engine.stopGuidance()
    }

    @Test
    fun m2_poi60mOffRoad_passingCurrentLegRoadEndAdvancesToNextLeg() {
        val p0 = GeoPoint(24.6800, 120.8800)
        val roadEndLeg0 = GeoMath.destinationPoint(p0, bearingDeg = 0.0, distanceM = 500.0)
        // 大型賣場 POI 座標離道路 60 m（> 35 m）
        val mallPoi = GeoMath.destinationPoint(roadEndLeg0, bearingDeg = 90.0, distanceM = 60.0)
        val pDest = GeoMath.destinationPoint(roadEndLeg0, bearingDeg = 0.0, distanceM = 500.0)

        val mallStop = Destination("大型賣場", mallPoi)
        val dest = Destination("終點車站", pDest)
        val route = RouteOption(
            id = "mall_route",
            distanceM = 1000,
            durationSec = 120,
            encodedPolyline = encodePolyline(listOf(p0, roadEndLeg0, pDest)),
            steps = listOf(
                RouteStep(
                    maneuver = Maneuver.STRAIGHT,
                    instruction = "沿台一線前往大型賣場",
                    roadName = "台一線",
                    distanceM = 500,
                    startPoint = p0,
                    endPoint = roadEndLeg0,
                    legIndex = 0,
                ),
                RouteStep(
                    maneuver = Maneuver.STRAIGHT,
                    instruction = "繼續前往終點車站",
                    roadName = "台一線",
                    distanceM = 500,
                    startPoint = roadEndLeg0,
                    endPoint = pDest,
                    legIndex = 1,
                ),
            ),
        )

        val follower = FallbackRouteFollower()
        follower.setRoute(route, nowMs = 1_000L, waypoints = listOf(mallStop))

        // 車輛沿道路經過 leg 0 道路終點（距 roadEndLeg0 10m <= 35m，但距賣場 POI 約 61m > 35m）
        val passingRoad = GeoMath.destinationPoint(roadEndLeg0, bearingDeg = 180.0, distanceM = 10.0)
        assertTrue(GeoMath.distanceMeters(passingRoad, mallPoi) > 55.0)
        val update = follower.onLocation(passingRoad, speedMps = 10f, accuracyM = 5f, nowMs = 2_000L)!!
        assertEquals(GuidanceState.Phase.ENROUTE, update.guidance.phase)
        assertEquals(mallStop, update.arrivedWaypoint)
        assertTrue("應順利推進並清空已抵達的中途站", update.remainingWaypoints.isEmpty())
        assertEquals("應推進至 leg 1 的第一步", 1, update.guidance.stepIndex)
    }

    @Test
    fun m2_poiOffRoadAndSkippedEndPoint_enteringNextLegPolylineAdvancesToNextLeg() {
        val p0 = GeoPoint(24.6800, 120.8800)
        val corner = GeoMath.destinationPoint(p0, bearingDeg = 0.0, distanceM = 500.0)
        val mallPoi = GeoMath.destinationPoint(corner, bearingDeg = 270.0, distanceM = 60.0)
        val pDest = GeoMath.destinationPoint(corner, bearingDeg = 90.0, distanceM = 500.0)

        val mallStop = Destination("大賣場", mallPoi)
        val route = RouteOption(
            id = "mall_turn_route",
            distanceM = 1000,
            durationSec = 120,
            encodedPolyline = encodePolyline(listOf(p0, corner, pDest)),
            steps = listOf(
                RouteStep(
                    maneuver = Maneuver.STRAIGHT,
                    instruction = "直行",
                    roadName = "中華路",
                    distanceM = 500,
                    startPoint = p0,
                    endPoint = corner,
                    legIndex = 0,
                ),
                RouteStep(
                    maneuver = Maneuver.TURN_RIGHT,
                    instruction = "右轉前往終點",
                    roadName = "中山路",
                    distanceM = 500,
                    startPoint = corner,
                    endPoint = pDest,
                    legIndex = 1,
                ),
            ),
        )

        val follower = FallbackRouteFollower()
        follower.setRoute(route, nowMs = 1_000L, waypoints = listOf(mallStop))

        // GPS 跳點直接落在下一 leg 折線上（距 corner 80m > 35m、距賣場 > 100m、距 leg 0 折線 80m > 45m、距 leg 1 折線 5m < 25m）
        val onNextLeg = GeoMath.destinationPoint(
            GeoMath.destinationPoint(corner, bearingDeg = 90.0, distanceM = 80.0),
            bearingDeg = 0.0,
            distanceM = 5.0,
        )
        val update = follower.onLocation(onNextLeg, speedMps = 12f, accuracyM = 5f, nowMs = 2_000L)!!
        assertEquals(mallStop, update.arrivedWaypoint)
        assertTrue(update.remainingWaypoints.isEmpty())
        assertEquals(1, update.guidance.stepIndex)
    }

    @Test
    fun m2Minor_updateWaypointsAbortsWhenTripStoppedMidFlight() = runTest {
        val p0 = GeoPoint(24.6800, 120.8800)
        val p1 = GeoMath.destinationPoint(p0, bearingDeg = 0.0, distanceM = 400.0)
        val pDest = GeoMath.destinationPoint(p1, bearingDeg = 0.0, distanceM = 400.0)
        val stop1 = Destination("站點 1", p1)
        val dest = Destination("終點", pDest)
        val initialRoute = buildThreeLegRoute(p0, stop1, stop1, dest).copy(
            encodedPolyline = encodePolyline(listOf(p0, p1, pDest)),
        )

        val gate = CompletableDeferred<Result<List<RouteOption>>>()
        val fakePlanner = object : RoutePlanner {
            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> = gate.await()

            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                waypoints: List<Destination>,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> = gate.await()
        }

        val fixesFlow = MutableSharedFlow<GeoFix>(extraBufferCapacity = 8)
        val fakeLocation = object : LocationProvider {
            override val fixes: Flow<GeoFix> = fixesFlow
            override fun start() = Unit
            override fun stop() = Unit
            override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix = GeoFix(p0, 0f, 10f, 5f, 10_000L)
        }
        val arbiter = SpeechArbiter(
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
            scope = this,
        )
        val engine = FallbackNavigationEngine(
            isApiKeyConfigured = true,
            routePlanner = fakePlanner,
            locationProvider = fakeLocation,
            quotaGuard = QuotaGuard(InMemoryQuotaPersistence()),
            speechArbiter = arbiter,
            nowProvider = { 10_000L },
            scope = this,
        )

        assertTrue(engine.startGuidance(dest, waypoints = listOf(stop1), option = initialRoute).isSuccess)
        runCurrent()

        val updateDeferred = async { engine.updateWaypoints(dest, listOf(stop1)) }
        runCurrent()

        // 算路途中停止導航
        engine.stopGuidance()
        assertEquals(EngineState.Ready, engine.state.value)

        // 算路回來後必須放棄，絕不可讓導航復活
        gate.complete(Result.success(listOf(initialRoute)))
        val updateResult = updateDeferred.await()
        assertFalse("行程停止後 updateWaypoints 應放棄", updateResult.isSuccess)
        assertEquals(EngineState.Ready, engine.state.value)
        assertTrue(engine.remainingWaypoints.value.isEmpty())
    }

    @Test
    fun m3Minor_updateWaypointsRejectsStaleFixOlderThan30Seconds() = runTest {
        val p0 = GeoPoint(24.6800, 120.8800)
        val p1 = GeoMath.destinationPoint(p0, bearingDeg = 0.0, distanceM = 400.0)
        val pDest = GeoMath.destinationPoint(p1, bearingDeg = 0.0, distanceM = 400.0)
        val stop1 = Destination("站點 1", p1)
        val dest = Destination("終點", pDest)
        val initialRoute = buildThreeLegRoute(p0, stop1, stop1, dest).copy(
            encodedPolyline = encodePolyline(listOf(p0, p1, pDest)),
        )

        var nowMs = 10_000L
        var plannerCalled = false
        val fakePlanner = object : RoutePlanner {
            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> {
                plannerCalled = true
                return Result.success(listOf(initialRoute))
            }

            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                waypoints: List<Destination>,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> {
                plannerCalled = true
                return Result.success(listOf(initialRoute))
            }
        }
        val fixesFlow = MutableSharedFlow<GeoFix>(extraBufferCapacity = 8)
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
            nowProvider = { nowMs },
            scope = this,
        )

        assertTrue(engine.startGuidance(dest, waypoints = listOf(stop1), option = initialRoute).isSuccess)
        runCurrent()
        // 寫入一筆 t=10_000L 的真實定位
        fixesFlow.emit(GeoFix(p0, 0f, 10f, 5f, 10_000L))
        runCurrent()

        // 推進時間超過 30 秒，且即時定位取不到 → 應回 ERROR_NO_FIX，不可繞過新鮮度保護使用過期 lastRealFix
        nowMs = 60_000L
        val res = engine.updateWaypoints(dest, listOf(stop1))
        assertTrue(res.isFailure)
        assertEquals(FreshOrigin.ERROR_NO_FIX, res.exceptionOrNull()?.message)
        assertFalse("過期座標不得送去算路", plannerCalled)

        engine.stopGuidance()
    }

    @Test
    fun m4Minor_rerouteResultDoesNotReAddWaypointArrivedDuringReroute() = runTest {
        val p0 = GeoPoint(24.6800, 120.8800)
        val p1 = GeoMath.destinationPoint(p0, bearingDeg = 0.0, distanceM = 400.0)
        val p2 = GeoMath.destinationPoint(p1, bearingDeg = 0.0, distanceM = 400.0)
        val pDest = GeoMath.destinationPoint(p2, bearingDeg = 0.0, distanceM = 400.0)
        val stop1 = Destination("停靠點 1", p1)
        val stop2 = Destination("停靠點 2", p2)
        val dest = Destination("最終站", pDest)
        val initialRoute = buildThreeLegRoute(p0, stop1, stop2, dest).copy(
            encodedPolyline = encodePolyline(listOf(p0, p1, p2, pDest)),
        )

        val rerouteGate = CompletableDeferred<Result<List<RouteOption>>>()
        val fakePlanner = object : RoutePlanner {
            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> = rerouteGate.await()

            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                waypoints: List<Destination>,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> = rerouteGate.await()
        }
        val fixesFlow = MutableSharedFlow<GeoFix>(extraBufferCapacity = 16)
        val fakeLocation = object : LocationProvider {
            override val fixes: Flow<GeoFix> = fixesFlow
            override fun start() = Unit
            override fun stop() = Unit
            override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix = GeoFix(p0, 0f, 10f, 5f, 10_000L)
        }
        val arbiter = SpeechArbiter(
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
            scope = this,
        )
        val engine = FallbackNavigationEngine(
            isApiKeyConfigured = true,
            routePlanner = fakePlanner,
            locationProvider = fakeLocation,
            quotaGuard = QuotaGuard(InMemoryQuotaPersistence()),
            speechArbiter = arbiter,
            nowProvider = { 10_000L },
            scope = this,
        )

        assertTrue(engine.startGuidance(dest, waypoints = listOf(stop1, stop2), option = initialRoute).isSuccess)
        runCurrent()

        // 1. 尚有 [stop1, stop2] 時連續偏航 3 次，觸發重算並停在 rerouteGate
        val offPoint = GeoMath.destinationPoint(p0, bearingDeg = 90.0, distanceM = 200.0)
        repeat(3) { i ->
            fixesFlow.emit(GeoFix(offPoint, 90f, 10f, 5f, 11_000L + i * 1_000L))
            runCurrent()
        }

        // 2. 重算尚未回來前，車輛剛好抵達 stop1 → 剩餘站點變為 [stop2]
        fixesFlow.emit(GeoFix(p1, 0f, 10f, 5f, 15_000L))
        runCurrent()
        assertEquals(listOf(stop2), engine.remainingWaypoints.value)

        // 3. 舊偏航重算結果回來 → 不可將已抵達的 stop1 加回
        rerouteGate.complete(Result.success(listOf(initialRoute)))
        advanceUntilIdle()
        assertEquals("舊重算結果不得把已抵達的 stop1 加回", listOf(stop2), engine.remainingWaypoints.value)

        engine.stopGuidance()
    }

    private fun encodePolyline(points: List<GeoPoint>): String {
        val sb = StringBuilder()
        var lastLat = 0
        var lastLng = 0
        for (p in points) {
            val lat = Math.round(p.lat * 1e5).toInt()
            val lng = Math.round(p.lng * 1e5).toInt()
            encodeSigned(lat - lastLat, sb)
            encodeSigned(lng - lastLng, sb)
            lastLat = lat
            lastLng = lng
        }
        return sb.toString()
    }

    private fun encodeSigned(value: Int, sb: StringBuilder) {
        var v = if (value < 0) (value shl 1).inv() else (value shl 1)
        while (v >= 0x20) {
            sb.append(((0x20 or (v and 0x1f)) + 63).toChar())
            v = v ushr 5
        }
        sb.append((v + 63).toChar())
    }
}
