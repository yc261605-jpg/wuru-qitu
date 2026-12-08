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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v1.9.2 第四輪（Major）：導航 SDK 改道後一直沒有新路線、也沒有回報失敗時，
 * 改道暫停超過 15 秒要改用巡航比對；騎回原路線 3 筆後恢復原路線提醒；SDK 回到正常後解除暫停。
 * 這裡直接驅動 App 看到的路線狀態，模擬「只有 pending、沒有 rerouteFailed」的引擎。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V192Round4ReroutePauseTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun detour(m: Double) = GeoMath.destinationPoint(north(m), 90.0, 300.0)
    private var seconds = 0L

    private class Ride(val graph: AppGraph, val route: MutableStateFlow<CameraRouteState>)

    private suspend fun Ride.at(point: GeoPoint): CameraMatchEngine.EvaluationResult {
        val fix = GeoFix(point, 0f, 12f, 5f, ++seconds * 1000)
        delay(20)
        return graph.processLocationFix(fix, simulated = false)
    }

    private fun CameraMatchEngine.EvaluationResult.initial(id: Long) =
        events.count { it is AlertEvent.Approach && it.camera.id == id && it.isInitialApproach }

    @Test
    fun pendingRerouteWithoutNewRouteFallsBackToCruiseThenRestores() = scenario { ride ->
        for (m in 0..300 step 12) ride.at(north(m.toDouble()))
        val original = ride.route.value
        ride.route.value = original.copy(revision = original.revision + 1, pending = true)
        delay(50)

        // 改道中、沒有新路線：前 15 秒暫停，之後改用巡航比對，偏航路上的測速點只提醒一次
        val pausedAt = seconds + 1
        var detourInitial = 0
        var silentWhilePaused = true
        for (m in 300..760 step 12) {
            val result = ride.at(detour(m.toDouble()))
            val n = result.initial(2)
            if (n > 0 && (seconds - pausedAt) * 1000 < 15_000) silentWhilePaused = false
            detourInitial += n
        }
        assertTrue("paused during the first 15 s", silentWhilePaused)
        assertEquals("detour camera announced once after the timeout", 1, detourInitial)

        // 騎回原路線：連續 3 筆在原路線上即恢復原路線比對（引擎仍是改道中）
        var routeInitial = 0
        for (m in 760..1150 step 12) routeInitial += ride.at(north(m.toDouble())).initial(3)
        assertTrue("engine still pending", ride.route.value.pending)
        assertEquals("camera on the original route announced after returning", 1, routeInitial)

        // SDK 回到正常行進、重新發布路線：解除暫停，已提醒的點不重播
        ride.route.value = CameraRouteState(revision = ride.route.value.revision + 1, points = original.points)
        delay(50)
        var replay = 0
        for (m in 1150..1450 step 12) replay += ride.at(north(m.toDouble())).initial(3)
        assertEquals("no replay after the route is republished", 0, replay)
    }

    @Test
    fun shortRerouteThatGetsANewRouteStaysSilent() = scenario { ride ->
        for (m in 0..300 step 12) ride.at(north(m.toDouble()))
        val original = ride.route.value
        ride.route.value = original.copy(revision = original.revision + 1, pending = true)
        delay(50)
        var initial = 0
        for (m in 300..400 step 12) initial += ride.at(detour(m.toDouble())).initial(2)
        assertEquals("paused while the reroute is in progress (< 15 s)", 0, initial)
    }

    private fun fixed(id: Long, point: GeoPoint, address: String): SpeedCameraEntity {
        val cell = GridSpec.cellOf(point.lat, point.lng)
        return SpeedCameraEntity(
            id = id, lat = point.lat, lng = point.lng, gridLat = cell.gridLat, gridLng = cell.gridLng,
            directionMode = "SINGLE", primaryBearing = 0f, secondaryBearing = null, dirConfidence = 2,
            speedLimitKmh = 50, isHighway = false, isSectionSpeed = false, isRedLightCombo = false,
            city = "", district = "", address = address, deptName = "", branchName = "", rawDirection = "",
        )
    }

    private fun scenario(body: suspend (Ride) -> Unit) = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Application>()) { "中山路" }
        try {
            graph.database.speedCameraDao().replaceAll(
                listOf(fixed(2, detour(600.0), "中山路"), fixed(3, north(1500.0), "中山路")),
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
