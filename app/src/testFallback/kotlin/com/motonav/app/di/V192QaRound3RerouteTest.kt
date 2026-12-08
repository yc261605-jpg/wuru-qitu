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
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToLong

/** v1.9.2 第三輪 QA：fallback 改道失敗後的區間恢復，以及偏航途中的提醒次數（走 AppGraph 實際流程）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V192QaRound3RerouteTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)
    private fun detour(m: Double) = GeoMath.destinationPoint(north(m), 90.0, 300.0)
    private var seconds = 0L

    private class Ride(val graph: AppGraph, val fixes: MutableSharedFlow<GeoFix>) {
        var reroutes = 0
    }

    /** 一筆定位同時送進導航引擎與 App 的測速流程。 */
    private suspend fun Ride.at(point: GeoPoint): com.motonav.app.feature.speedcam.CameraMatchEngine.EvaluationResult {
        val fix = GeoFix(point, 0f, 12f, 5f, ++seconds * 1000)
        fixes.emit(fix)
        delay(20)
        return graph.processLocationFix(fix, simulated = false)
    }

    private suspend fun Ride.along(from: Int, to: Int, point: (Double) -> GeoPoint = ::north) {
        for (m in from..to step 12) at(point(m.toDouble()))
    }

    @Test
    fun sectionStartingAfterReturnIsTracked() = scenario(listOf(section(600.0))) { ride ->
        ride.along(300, 360)
        repeat(3) { ride.at(detour(360.0)) }
        assertEquals(1, ride.reroutes)
        ride.along(380, 700)
        assertNotNull("section starting 600 m, passed after returning", ride.graph.activeSectionSpeed.value)
    }

    @Test
    fun sectionActiveBeforeDeviationResumesAfterReturn() = scenario(listOf(section(200.0))) { ride ->
        ride.along(60, 300)
        assertNotNull("section active before deviation", ride.graph.activeSectionSpeed.value)
        repeat(3) { ride.at(detour(310.0)) }
        assertEquals(1, ride.reroutes)
        ride.along(330, 430)
        assertNotNull("section resumes on the original route", ride.graph.activeSectionSpeed.value)
    }

    @Test
    fun fixedCameraOnDetourRoadIsAnnouncedOnceWhileReroutesKeepFailing() =
        scenario(listOf(fixed(2, detour(900.0), "中山路")), road = "中山路") { ride ->
            ride.along(300, 360)
            var initial = 0
            var shown = 0
            for (m in 360..860 step 12) {
                val result = ride.at(detour(m.toDouble()))
                initial += result.events.count { it is AlertEvent.Approach && it.camera.id == 2L && it.isInitialApproach }
                if (result.activeAlert?.camera?.id == 2L) shown++
            }
            println("off route: reroutes=${ride.reroutes} initialAnnouncements=$initial fixesWithAlert=$shown")
            assertEquals("one camera, one initial announcement (reroutes=${ride.reroutes})", 1, initial)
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
