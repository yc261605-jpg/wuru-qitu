package com.motonav.app.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.data.db.SpeedCameraEntity
import com.motonav.app.core.data.speedcam.GridSpec
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.navapi.CameraRouteState
import com.motonav.app.engine.fallback.FallbackNavigationEngine
import com.motonav.app.feature.speedcam.CameraMatchEngine
import com.motonav.app.feature.speedcam.GeoMath
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v1.9.2 第五輪（M1、m1）：改道中、引擎一直沒給新路線時，
 * - 垂直穿過原路線、騎在旁邊的平行道路都不能判定為「騎回原路線」；
 * - 本機恢復原路線後又離開（連續 3 筆離原路線 > 40 m），要直接回巡航比對，偏航路上的測速照樣提醒；
 * - 同一段偏航的巡航語音在本機恢復原路線後仍有效。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V192Round5ReroutePauseTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun east(m: Double, eastM: Double) = GeoMath.destinationPoint(north(m), 90.0, eastM)
    private fun west(m: Double, westM: Double) = GeoMath.destinationPoint(north(m), 270.0, westM)
    private fun diagonal(d: Double) = GeoMath.destinationPoint(north(1600.0), 315.0, d)
    private var seconds = 0L

    private class Ride(val graph: AppGraph, val route: MutableStateFlow<CameraRouteState>)

    private suspend fun Ride.at(point: GeoPoint, bearing: Float = 0f): CameraMatchEngine.EvaluationResult {
        val fix = GeoFix(point, bearing, 12f, 5f, ++seconds * 1000)
        delay(20)
        return graph.processLocationFix(fix, simulated = false)
    }

    private fun CameraMatchEngine.EvaluationResult.initial(id: Long) =
        events.count { it is AlertEvent.Approach && it.camera.id == id && it.isInitialApproach }

    private fun Ride.restored(): Any? =
        AppGraph::class.java.getDeclaredField("restoredRoute").apply { isAccessible = true }.get(graph)

    @Suppress("UNCHECKED_CAST")
    private fun Ride.audioGuard(): () -> Boolean =
        AppGraph::class.java.getDeclaredMethod("cameraAudioRouteGuard").apply { isAccessible = true }
            .invoke(graph) as () -> Boolean

    /** 原路線上騎到 300 m，引擎進入改道（只有 pending），在東邊 300 m 的偏航路騎超過 15 秒、改用巡航比對。 */
    private suspend fun Ride.detourPastTimeout(): CameraRouteState {
        for (m in 0..300 step 12) at(north(m.toDouble()))
        val original = route.value
        route.value = original.copy(revision = original.revision + 1, pending = true)
        delay(50)
        for (m in 300..760 step 12) at(east(m.toDouble(), 300.0))
        return original
    }

    @Test
    fun crossingTheOriginalRouteAtRightAnglesDoesNotRestoreIt() = scenario { ride ->
        ride.detourPastTimeout()
        // 往西垂直穿過原路線（路口），經過離原路線 0–25 m 的多筆定位
        for (x in 300 downTo -300 step 12) {
            val p = if (x >= 0) east(760.0, x.toDouble()) else west(760.0, -x.toDouble())
            ride.at(p, bearing = 270f)
        }
        assertNull("crossing must not restore the original route", ride.restored())
        // 穿越後在西邊的偏航路往北騎：偏航路上的測速點要提醒
        var westInitial = 0
        for (m in 760..1150 step 12) westInitial += ride.at(west(m.toDouble(), 300.0)).initial(5)
        assertTrue("engine still pending", ride.route.value.pending)
        assertEquals("camera on the detour after crossing is announced", 1, westInitial)
    }

    @Test
    fun parallelSideRoadDoesNotRestoreTheOriginalRoute() = scenario { ride ->
        ride.detourPastTimeout()
        // 旁邊 20 m 的平行道路反向騎（行進方向與路線差 180°、沿路線距離倒退）
        for (m in 760 downTo 500 step 12) ride.at(east(m.toDouble(), 20.0), bearing = 180f)
        assertNull("opposite-direction parallel road must not restore", ride.restored())
        // 30 m 外的平行側道同向騎，定位飄移時而進入 25 m 內，但不會連續 3 筆
        var i = 0
        for (m in 500..900 step 12) ride.at(east(m.toDouble(), if (i++ % 2 == 0) 22.0 else 34.0))
        assertNull("parallel side road must not restore", ride.restored())
    }

    @Test
    fun leavingTheRestoredRouteFallsBackToCruiseAndAnnouncesDetourCameras() = scenario { ride ->
        ride.detourPastTimeout()
        // 騎回原路線（同向、往前），連續 3 筆後恢復原路線比對，在原路線上騎到 1600 m
        for (m in 760..1600 step 12) ride.at(north(m.toDouble()))
        assertNotNull("restored after riding back along the route", ride.restored())
        assertTrue("engine still pending", ride.route.value.pending)

        // 在 1600 m 又往西北 45° 離開原路線（離騎回原路線處很遠，之前的巡航比對看不到這個測速點）：連續 3 筆離原路線 > 40 m 就丟掉恢復的原路線，直接回巡航比對
        var droppedAt: Long? = null
        var detourInitial = 0
        var announcedAt: Long? = null
        for (d in 0..420 step 12) {
            val result = ride.at(diagonal(d.toDouble()), bearing = 315f)
            if (droppedAt == null && ride.restored() == null) {
                droppedAt = seconds
                assertNotNull("cruise matching right away (no extra 15 s pause)", result.effectiveHeadingDeg)
            }
            val n = result.initial(4)
            if (n > 0 && announcedAt == null) announcedAt = seconds
            detourInitial += n
        }
        assertNotNull("restored route dropped after leaving it", droppedAt)
        // 偏航路上的測速點照樣提醒，且不必再等 15 秒（再等 15 秒就已騎過）
        assertEquals("detour camera announced after leaving the restored route", 1, detourInitial)
        assertTrue("announced within 15 s of leaving", (announcedAt!! - droppedAt!!) * 1000 < 15_000)
    }

    @Test
    fun cruiseAudioOfTheSameDetourSurvivesLocalRestore() = scenario { ride ->
        val original = ride.detourPastTimeout()
        val guard = ride.audioGuard()
        assertTrue("cruise audio valid during the detour", guard())

        for (m in 760..1000 step 12) ride.at(north(m.toDouble()))
        assertNotNull("restored locally", ride.restored())
        assertTrue("cruise audio of the same detour stays valid after local restore", guard())

        // 引擎重新發布路線：這段偏航結束，偏航時的巡航語音作廢
        ride.route.value = CameraRouteState(revision = ride.route.value.revision + 1, points = original.points)
        delay(50)
        assertFalse("cruise audio dropped once the engine publishes a route", guard())
    }

    private fun fixed(id: Long, point: GeoPoint, bearing: Float = 0f): SpeedCameraEntity {
        val cell = GridSpec.cellOf(point.lat, point.lng)
        return SpeedCameraEntity(
            id = id, lat = point.lat, lng = point.lng, gridLat = cell.gridLat, gridLng = cell.gridLng,
            directionMode = "SINGLE", primaryBearing = bearing, secondaryBearing = null, dirConfidence = 2,
            speedLimitKmh = 50, isHighway = false, isSectionSpeed = false, isRedLightCombo = false,
            city = "", district = "", address = "中山路", deptName = "", branchName = "", rawDirection = "",
        )
    }

    private fun scenario(body: suspend (Ride) -> Unit) = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Application>()) { "中山路" }
        try {
            graph.database.speedCameraDao().replaceAll(
                listOf(fixed(4, diagonal(220.0), bearing = 315f), fixed(5, west(1000.0, 300.0))),
            )
            @Suppress("UNCHECKED_CAST")
            val route = FallbackNavigationEngine::class.java.getDeclaredField("_cameraRouteState")
                .apply { isAccessible = true }.get(graph.navigationEngine) as MutableStateFlow<CameraRouteState>
            @Suppress("UNCHECKED_CAST")
            (AppGraph::class.java.getDeclaredField("_activeDestination")
                .apply { isAccessible = true }.get(graph) as MutableStateFlow<Destination?>).value =
                Destination("目的地", north(2000.0))
            route.value = CameraRouteState(revision = 1, points = listOf(origin, north(1000.0), north(2000.0)))
            delay(50)
            body(Ride(graph, route))
        } finally {
            graph.appScope.cancel()
        }
    }
}
