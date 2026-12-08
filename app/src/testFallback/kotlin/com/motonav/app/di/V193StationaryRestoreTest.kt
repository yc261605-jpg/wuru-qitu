package com.motonav.app.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.navapi.CameraRouteState
import com.motonav.app.engine.fallback.FallbackNavigationEngine
import com.motonav.app.feature.speedcam.GeoMath
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v1.9.3（m-1）：改道中停在原路線的交叉路口，定位沒有方向（或車速 < 2 m/s）且在 ±5 m 內飄動時，
 * 沿路線距離忽前忽後不能被當成「往前騎回原路線」；停等的定位不計也不歸零，之後真的沿原路線騎走才恢復。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V193StationaryRestoreTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun east(m: Double, eastM: Double) = GeoMath.destinationPoint(north(m), 90.0, eastM)
    private var seconds = 0L

    /** ±5 m 內的飄動（沿路線方向與左右各自飄），刻意含連續 3 筆以上沿路線距離遞增的段落。 */
    private val driftAlong = listOf(0.0, 2.0, 4.0, 5.0, -3.0, -1.0, 1.0, 3.0, 5.0, -5.0, -2.0, 0.5, 2.5, 4.5, -4.0, 0.0)
    private val driftSide = listOf(1.0, -2.0, 3.0, -1.0, 4.0, -4.0, 2.0, 0.0, -3.0, 5.0, -5.0, 1.5, -0.5, 2.5, -2.5, 0.0)
    private val intersectionM = 760.0

    private class Ride(val graph: AppGraph, val route: MutableStateFlow<CameraRouteState>)

    private suspend fun Ride.at(point: GeoPoint, bearing: Float? = 0f, speed: Float? = 12f) {
        delay(20)
        graph.processLocationFix(GeoFix(point, bearing, speed, 5f, ++seconds * 1000), simulated = false)
    }

    private fun Ride.restored(): Any? =
        AppGraph::class.java.getDeclaredField("restoredRoute").apply { isAccessible = true }.get(graph)

    /** 原路線騎到 300 m，引擎進入改道（只有 pending），在東邊 300 m 的偏航路騎超過 15 秒，再往西騎到原路線的路口停下。 */
    private suspend fun Ride.detourThenStopAtIntersection() {
        for (m in 0..300 step 12) at(north(m.toDouble()))
        val original = route.value
        route.value = original.copy(revision = original.revision + 1, pending = true)
        delay(50)
        for (m in 300..760 step 12) at(east(m.toDouble(), 300.0))
        for (x in 300 downTo 12 step 12) at(east(intersectionM, x.toDouble()), bearing = 270f)
    }

    private suspend fun Ride.idleAtIntersection(bearing: Float?, speed: Float?) {
        for (round in 0 until 3) {
            for (i in driftAlong.indices) {
                val p = GeoMath.destinationPoint(north(intersectionM + driftAlong[i]), 90.0, driftSide[i])
                at(p, bearing = bearing, speed = speed)
            }
        }
    }

    @Test
    fun stoppedAtIntersectionWithoutHeadingDoesNotRestore() = scenario { ride ->
        ride.detourThenStopAtIntersection()
        ride.idleAtIntersection(bearing = null, speed = 0f)
        assertNull("no heading + ±5 m drift at the intersection must not restore", ride.restored())
        ride.idleAtIntersection(bearing = null, speed = null)
        assertNull("no heading and no speed must not restore", ride.restored())
        assertTrue("engine still pending", ride.route.value.pending)
    }

    @Test
    fun slowCreepWithHeadingAtIntersectionDoesNotRestore() = scenario { ride ->
        ride.detourThenStopAtIntersection()
        ride.idleAtIntersection(bearing = 0f, speed = 1.5f)
        assertNull("speed < 2 m/s + ±5 m drift must not restore", ride.restored())
    }

    @Test
    fun ridingAwayAlongTheRouteAfterStoppingRestores() = scenario { ride ->
        ride.detourThenStopAtIntersection()
        ride.idleAtIntersection(bearing = null, speed = 0f)
        assertNull(ride.restored())
        // 綠燈後沿原路線往北騎走：連續 3 筆往前 ≥ 2.5 m 才恢復
        for (m in 772..820 step 12) ride.at(north(m.toDouble()))
        assertNotNull("riding off along the route restores it", ride.restored())
    }

    private fun scenario(body: suspend (Ride) -> Unit) = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Application>()) { "中山路" }
        try {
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
