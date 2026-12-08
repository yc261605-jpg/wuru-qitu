package com.motonav.app.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.data.db.SpeedCameraEntity
import com.motonav.app.core.data.quota.InMemoryQuotaPersistence
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.data.speedcam.GridSpec
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.navapi.CameraRouteState
import com.motonav.app.core.navapi.LocationProvider
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.engine.fallback.FallbackNavigationEngine
import com.motonav.app.feature.speedcam.GeoMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToLong

/** v1.9.2 第三輪 QA：fallback 改道失敗後的區間恢復，以及偏航途中的提醒次數（走 AppGraph 實際流程）。 */
/** QA 第四輪：fallback 版改道一直失敗時，只是橫越原路線不應被當成回到原路線。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V192QaRound4FallbackCrossingTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun at(northM: Double, eastM: Double): GeoPoint =
        if (eastM >= 0) GeoMath.destinationPoint(north(northM), 90.0, eastM)
        else GeoMath.destinationPoint(north(northM), 270.0, -eastM)
    private var seconds = 0L

    private class Ride(val graph: AppGraph, val fixes: MutableSharedFlow<GeoFix>) {
        var reroutes = 0
    }

    private suspend fun Ride.fix(point: GeoPoint, heading: Float, speed: Float): com.motonav.app.feature.speedcam.CameraMatchEngine.EvaluationResult {
        val fix = GeoFix(point, heading, speed, 5f, ++seconds * 1000)
        fixes.emit(fix)
        delay(20)
        return graph.processLocationFix(fix, simulated = false)
    }

    private fun crossing(id: Long, cameras: List<SpeedCameraEntity>, speed: Float, check: (Int, Int, Long?, Int) -> Unit) =
        scenario(cameras, road = "中山路") { ride ->
            for (m in 300..360 step 12) ride.fix(north(m.toDouble()), 0f, 12f)
            for (m in 360..700 step 12) ride.fix(at(m.toDouble(), -300.0), 0f, 12f)
            var initial = 0
            var overspeed = 0
            var last: Long? = null
            for (e in -300..1000 step speed.toInt()) {
                val r = ride.fix(at(700.0, e.toDouble()), 90f, speed)
                initial += r.events.count { it is AlertEvent.Approach && it.camera.id == id && it.isInitialApproach }
                overspeed += r.events.count { it is AlertEvent.Overspeed && it.camera.id == id }
                last = r.activeAlert?.camera?.id
            }
            println("QA4F crossing camera=$id initial=$initial overspeed=$overspeed lastAlert=$last reroutes=${ride.reroutes}")
            check(initial, overspeed, last, ride.reroutes)
        }

    @Test
    fun originalRouteCameraIsNotAlertedWhenOnlyCrossing() =
        crossing(3, listOf(fixed(3, north(950.0))), 20f) { initial, overspeed, last, _ ->
            // 2026-12-08 PM 決定（寧可多提醒）：fallback 引擎自身在橫越時可能短暫判定回到原路線，
            // 原路線測速最多提醒 1 次、之後要消失，不再重複提醒。
            assertTrue("camera on a road only crossed: at most once ($initial)", initial <= 1)
            assertTrue("overspeed at most once ($overspeed)", overspeed <= 1)
            assertEquals("alert gone after crossing", null, last)
        }

    @Test
    fun currentRoadCameraStillAlertedAfterCrossing() =
        crossing(5, listOf(fixed(5, at(700.0, 950.0), "中山路").copy(primaryBearing = 90f)), 10f) { initial, _, _, _ ->
            assertEquals("camera on the road being ridden", 1, initial)
        }

    private fun fixed(id: Long, point: GeoPoint, address: String = "", isSection: Boolean = false): SpeedCameraEntity {
        val cell = GridSpec.cellOf(point.lat, point.lng)
        return SpeedCameraEntity(
            id = id, lat = point.lat, lng = point.lng, gridLat = cell.gridLat, gridLng = cell.gridLng,
            directionMode = "SINGLE", primaryBearing = 0f, secondaryBearing = null, dirConfidence = 2,
            speedLimitKmh = 50, isHighway = false, isSectionSpeed = isSection, isRedLightCombo = false,
            city = "", district = "", address = address, deptName = "", branchName = "", rawDirection = "",
        )
    }

    private fun section(m: Double) = fixed(1, north(m), "台13甲線8.3公里至9.5公里", isSection = true)

    private fun scenario(
        cameras: List<SpeedCameraEntity>,
        road: String? = null,
        body: suspend (Ride) -> Unit,
    ) = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Application>()) { road }
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val ride = Ride(graph, MutableSharedFlow(extraBufferCapacity = 32))
            val planner = object : RoutePlanner {
                override suspend fun preview(
                    origin: GeoPoint,
                    dest: Destination,
                    maxOptions: Int,
                    bypassCache: Boolean,
                    quotaCategory: QuotaCategory,
                ): Result<List<RouteOption>> {
                    ride.reroutes++
                    return Result.failure(IllegalStateException("offline"))
                }
            }
            val location = object : LocationProvider {
                override val fixes: Flow<GeoFix> = ride.fixes
                override fun start() = Unit
                override fun stop() = Unit
                override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix? = null
            }
            val engine = FallbackNavigationEngine(
                isApiKeyConfigured = true,
                routePlanner = planner,
                locationProvider = location,
                quotaGuard = QuotaGuard(InMemoryQuotaPersistence()),
                speechArbiter = graph.speechArbiter,
                scope = engineScope,
            )
            @Suppress("UNCHECKED_CAST")
            val observed = FallbackNavigationEngine::class.java.getDeclaredField("_cameraRouteState")
                .apply { isAccessible = true }.get(graph.navigationEngine) as MutableStateFlow<CameraRouteState>
            engineScope.launch { engine.cameraRouteState.collect { observed.value = it } }
            graph.database.speedCameraDao().replaceAll(cameras)
            val end = north(2000.0)
            val dest = Destination("目的地", end)
            val option = RouteOption(
                id = "r", distanceM = 2000, durationSec = 200,
                encodedPolyline = encode(listOf(origin, north(1000.0), end)), label = "路線",
            )
            check(engine.startGuidance(dest, option = option).isSuccess)
            @Suppress("UNCHECKED_CAST")
            (AppGraph::class.java.getDeclaredField("_activeDestination")
                .apply { isAccessible = true }.get(graph) as MutableStateFlow<Destination?>).value = dest
            body(ride)
        } finally {
            engineScope.cancel()
            graph.appScope.cancel()
        }
    }

    private fun encode(points: List<GeoPoint>): String {
        val out = StringBuilder()
        var lastLat = 0L
        var lastLng = 0L
        fun value(delta: Long) {
            var v = if (delta < 0) (delta shl 1).inv() else delta shl 1
            while (v >= 0x20) {
                out.append(((0x20L or (v and 0x1f)) + 63).toInt().toChar())
                v = v shr 5
            }
            out.append((v + 63).toInt().toChar())
        }
        for (p in points) {
            val lat = (p.lat * 1e5).roundToLong()
            val lng = (p.lng * 1e5).roundToLong()
            value(lat - lastLat)
            value(lng - lastLng)
            lastLat = lat
            lastLng = lng
        }
        return out.toString()
    }
}
