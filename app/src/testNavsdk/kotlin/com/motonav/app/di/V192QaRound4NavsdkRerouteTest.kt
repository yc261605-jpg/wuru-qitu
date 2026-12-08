package com.motonav.app.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.android.libraries.navigation.Navigator
import com.motonav.app.core.data.db.SpeedCameraEntity
import com.motonav.app.core.data.speedcam.GridSpec
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.navapi.CameraRouteState
import com.motonav.app.engine.navsdk.NavsdkNavigationEngine
import com.motonav.app.feature.speedcam.CameraMatchEngine
import com.motonav.app.feature.speedcam.GeoMath
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * QA 第四輪：NavSDK 版「改道後一直沒有新路線」。用 NavsdkNavigationEngine 真正的 ReroutingListener
 * 進入改道狀態，之後引擎不再發布任何路線。原路線是正北 2 km。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V192QaRound4NavsdkRerouteTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun at(northM: Double, eastM: Double): GeoPoint =
        if (eastM >= 0) GeoMath.destinationPoint(north(northM), 90.0, eastM)
        else GeoMath.destinationPoint(north(northM), 270.0, -eastM)

    private var seconds = 0L

    private class Ride(
        val graph: AppGraph,
        val engine: NavsdkNavigationEngine,
        val route: MutableStateFlow<CameraRouteState>,
    ) {
        fun sdkStartsRerouting() {
            val listener = NavsdkNavigationEngine::class.java.getDeclaredField("reroutingListener")
                .apply { isAccessible = true }.get(engine) as Navigator.ReroutingListener
            listener.onReroutingRequestedByOffRoute()
        }
    }

    /** 累計每支測速的首次提醒、超速（首聲）次數 */
    private class Tally {
        val initial = mutableMapOf<Long, Int>()
        val overspeed = mutableMapOf<Long, Int>()
        val pulses = mutableMapOf<Long, Int>()
        var lastAlert: Long? = null
        fun add(r: CameraMatchEngine.EvaluationResult) {
            for (e in r.events) {
                if (e is AlertEvent.Approach && e.isInitialApproach) initial.merge(e.camera.id, 1, Int::plus)
                if (e is AlertEvent.Overspeed) overspeed.merge(e.camera.id, 1, Int::plus)
                if (e is AlertEvent.OverspeedPulse) pulses.merge(e.camera.id, 1, Int::plus)
            }
            lastAlert = r.activeAlert?.camera?.id
        }
        fun initial(id: Long) = initial[id] ?: 0
        override fun toString() = "initial=$initial overspeed=$overspeed pulses=$pulses lastAlert=$lastAlert"
    }

    private suspend fun Ride.fix(
        point: GeoPoint,
        heading: Float = 0f,
        speed: Float = 12f,
        accuracy: Float = 5f,
    ): CameraMatchEngine.EvaluationResult {
        delay(20)
        return graph.processLocationFix(GeoFix(point, heading, speed, accuracy, ++seconds * 1000), simulated = false)
    }

    /** 上路 → SDK 觸發改道 → 在東側 300 m 繞行超過 15 秒（進入巡航比對） */
    private suspend fun Ride.deviateAndDegrade() {
        for (m in 0..300 step 12) fix(north(m.toDouble()))
        sdkStartsRerouting()
        assertTrue("real listener marks the route pending", route.value.pending)
        delay(50)
        for (m in 300..540 step 12) fix(at(m.toDouble(), 300.0))
    }

    // ---- 指定情境 ----

    @Test
    fun staysSilentFor15SecondsThenAlertsDetourCameraOnce() = scenario(
        listOf(camera(2, at(900.0, 300.0), 0f, "中山路")),
    ) { ride ->
        for (m in 0..300 step 12) ride.fix(north(m.toDouble()))
        ride.sdkStartsRerouting()
        delay(50)
        val start = seconds + 1
        var firstAlertAfterMs = -1L
        val tally = Tally()
        for (m in 300..1000 step 12) {
            val r = ride.fix(at(m.toDouble(), 300.0))
            if (firstAlertAfterMs < 0 && r.events.any { it is AlertEvent.Approach }) {
                firstAlertAfterMs = (seconds - start) * 1000
            }
            tally.add(r)
        }
        println("QA4 15s: firstAlertAfterMs=$firstAlertAfterMs $tally engineStillPending=${ride.route.value.pending}")
        assertTrue("not before 15 s: $firstAlertAfterMs", firstAlertAfterMs >= 15_000)
        assertEquals(1, tally.initial(2))
    }

    @Test
    fun threeFixesBackOnRouteRestoreRouteCameraAndBeepOnce() = scenario(
        listOf(camera(3, north(1100.0), 0f, "")),
    ) { ride ->
        ride.deviateAndDegrade()
        val tally = Tally()
        var restoredAtFix = -1
        var i = 0
        for (m in 700..1180 step 20) {
            i++
            val r = ride.fix(north(m.toDouble()), speed = 20f)
            if (restoredAtFix < 0 && r.events.any { it is AlertEvent.Approach }) restoredAtFix = i
            tally.add(r)
        }
        println("QA4 back-on-route: firstRouteAlertAtOnRouteFix=$restoredAtFix $tally")
        assertEquals("restored on the 3rd on-route fix", 3, restoredAtFix)
        assertEquals(1, tally.initial(3))
        assertEquals("overspeed first beep once", 1, tally.overspeed[3L] ?: 0)
    }

    @Test
    fun twoOnRouteFixesAreNotEnough() = scenario(listOf(camera(3, north(900.0), 0f, ""))) { ride ->
        ride.deviateAndDegrade()
        val tally = Tally()
        repeat(4) { n ->
            val base = 600.0 + n * 40
            tally.add(ride.fix(north(base)))
            tally.add(ride.fix(north(base + 12)))
            tally.add(ride.fix(at(base + 24, 100.0)))
        }
        println("QA4 2-of-3: $tally")
        assertEquals(0, tally.initial(3))
    }

    @Test
    fun poorAccuracyOr30mOffsetDoesNotRestore() = scenario(listOf(camera(3, north(1100.0), 0f, ""))) { ride ->
        ride.deviateAndDegrade()
        val tally = Tally()
        for (m in 700..820 step 12) tally.add(ride.fix(north(m.toDouble()), accuracy = 40f))
        for (m in 832..960 step 12) tally.add(ride.fix(at(m.toDouble(), 30.0)))
        println("QA4 accuracy40/offset30: $tally")
        assertEquals(0, tally.initial(3))
    }

    @Test
    fun secondRerouteAfterRestoreAlertsTheSecondDetourCamera() = scenario(
        listOf(camera(3, north(1100.0), 0f, ""), camera(4, at(1500.0, -400.0), 0f, "中山路")),
    ) { ride ->
        ride.deviateAndDegrade()
        for (m in 600..750 step 12) ride.fix(north(m.toDouble()))
        ride.sdkStartsRerouting()
        delay(50)
        val tally = Tally()
        for (m in 760..1550 step 12) tally.add(ride.fix(at(m.toDouble(), -400.0)))
        println("QA4 second deviation: $tally")
        assertEquals(1, tally.initial(4))
    }

    // ---- 反向情境 ----

    /** 繞行途中只是「橫越」原路線，之後沿橫向道路往東；SDK 沒有再送任何事件。 */
    @Test
    fun crossingTheOriginalRouteKeepsAlertingCamerasOnTheCurrentRoad() = scenario(
        listOf(camera(5, at(700.0, 950.0), 90f, "中山路")),
    ) { ride ->
        for (m in 0..300 step 12) ride.fix(north(m.toDouble()))
        ride.sdkStartsRerouting()
        delay(50)
        // 在西側繞行超過 15 秒
        for (m in 300..540 step 12) ride.fix(at(m.toDouble(), -300.0))
        // 沿 700 m 處的橫向道路往東，橫越原路線後繼續往東，36 km/h
        val tally = Tally()
        for (e in -300..1000 step 10) tally.add(ride.fix(at(700.0, e.toDouble()), heading = 90f, speed = 10f))
        println("QA4 crossing, current-road camera: $tally")
        assertEquals("camera on the road being ridden", 1, tally.initial(5))
    }

    /** 對照組：同樣的橫向道路與測速，但起點已在原路線東側（沒有橫越）。 */
    @Test
    fun withoutCrossingTheSameCameraIsAlerted() = scenario(
        listOf(camera(5, at(700.0, 950.0), 90f, "中山路")),
    ) { ride ->
        ride.deviateAndDegrade()
        val tally = Tally()
        for (e in 300..1000 step 10) tally.add(ride.fix(at(700.0, e.toDouble()), heading = 90f, speed = 10f))
        println("QA4 control, no crossing: $tally")
        assertEquals(1, tally.initial(5))
    }

    @Test
    fun crossingTheOriginalRouteDoesNotAlertItsCameras() = scenario(
        listOf(camera(3, north(950.0), 0f, "")),
    ) { ride ->
        for (m in 0..300 step 12) ride.fix(north(m.toDouble()))
        ride.sdkStartsRerouting()
        delay(50)
        for (m in 300..540 step 12) ride.fix(at(m.toDouble(), -300.0))
        val tally = Tally()
        for (e in -300..520 step 20) tally.add(ride.fix(at(700.0, e.toDouble()), heading = 90f, speed = 20f))
        println("QA4 crossing, original-route camera: $tally")
        assertEquals("camera on a road only crossed", 0, tally.initial(3))
        assertEquals("no overspeed for it", 0, tally.overspeed[3L] ?: 0)
        assertEquals("alert not left on screen 500 m away", null, tally.lastAlert)
    }

    /** 回到原路線後又偏離（SDK 再次改道）：原路線上那支測速不該繼續掛著。 */
    @Test
    fun secondDeviationClearsTheOriginalRouteAlert() = scenario(
        listOf(camera(3, north(1100.0), 0f, "")),
    ) { ride ->
        ride.deviateAndDegrade()
        for (m in 700..900 step 20) ride.fix(north(m.toDouble()), speed = 20f)
        ride.sdkStartsRerouting()
        delay(50)
        val tally = Tally()
        for (e in 40..500 step 20) tally.add(ride.fix(at(900.0, e.toDouble()), heading = 90f, speed = 20f))
        println("QA4 second deviation stale alert: $tally uiAlert=${ride.graph.activeCameraAlert.value?.camera?.id}")
        assertEquals("alert cleared after leaving the route again", null, ride.graph.activeCameraAlert.value?.camera?.id)
    }

    private fun camera(id: Long, point: GeoPoint, bearing: Float, address: String): SpeedCameraEntity {
        val cell = GridSpec.cellOf(point.lat, point.lng)
        return SpeedCameraEntity(
            id = id, lat = point.lat, lng = point.lng, gridLat = cell.gridLat, gridLng = cell.gridLng,
            directionMode = "SINGLE", primaryBearing = bearing, secondaryBearing = null, dirConfidence = 2,
            speedLimitKmh = 50, isHighway = false, isSectionSpeed = false, isRedLightCombo = false,
            city = "", district = "", address = address, deptName = "", branchName = "", rawDirection = "",
        )
    }

    private fun scenario(cameras: List<SpeedCameraEntity>, body: suspend (Ride) -> Unit) = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Application>()) { "中山路" }
        try {
            val engine = graph.navigationEngine as NavsdkNavigationEngine
            @Suppress("UNCHECKED_CAST")
            val route = NavsdkNavigationEngine::class.java.getDeclaredField("_cameraRouteState")
                .apply { isAccessible = true }.get(engine) as MutableStateFlow<CameraRouteState>
            graph.database.speedCameraDao().replaceAll(cameras)
            @Suppress("UNCHECKED_CAST")
            (AppGraph::class.java.getDeclaredField("_activeDestination")
                .apply { isAccessible = true }.get(graph) as MutableStateFlow<Destination?>).value =
                Destination("目的地", north(2000.0))
            route.value = CameraRouteState(revision = 1, points = listOf(origin, north(1000.0), north(2000.0)))
            delay(50)
            body(Ride(graph, engine, route))
        } finally {
            graph.appScope.cancel()
        }
    }
}
