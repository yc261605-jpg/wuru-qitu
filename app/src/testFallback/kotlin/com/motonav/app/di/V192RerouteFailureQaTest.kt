package com.motonav.app.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.data.db.SpeedCameraEntity
import com.motonav.app.core.data.quota.InMemoryQuotaPersistence
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.data.speedcam.GridSpec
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToLong

/** v1.9.2 第二輪 QA：fallback 偏航重算失敗時與之後的測速警示（走 AppGraph 實際定位流程）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V192RerouteFailureQaTest {
    private val origin = GeoPoint(24.63, 120.86)
    private fun north(m: Double) = GeoMath.destinationPoint(origin, 0.0, m)

    @Test
    fun failedRerouteEmitsNoOldCameraAlert() = scenario { graph, _, goOffRoute ->
        goOffRoute()
        val result = graph.processLocationFix(fix(north(370.0), 20), simulated = false)
        assertEquals(0, result.events.size)
        assertNull(result.activeAlert)
        assertNull(graph.activeCameraAlert.value)
    }

    @Test
    fun alertsResumeAfterRiderReturnsToTheOriginalRoute() = scenario { graph, emit, goOffRoute ->
        goOffRoute()
        var last = graph.processLocationFix(fix(north(370.0), 20), simulated = false)
        // 回到原路線，連續 10 筆定位；測速點仍在前方
        for (i in 0 until 10) {
            val onRoute = fix(north(380.0 + i * 10), 30L + i)
            emit(onRoute)
            last = graph.processLocationFix(onRoute, simulated = false)
        }
        println("after returning to route: activeAlert=${last.activeAlert?.camera?.id}")
        assertNotNull("camera 130 m ahead on the original route", last.activeAlert)
    }

    private fun fix(point: GeoPoint, seconds: Long) = GeoFix(point, 0f, 12f, 5f, seconds * 1000)

    private fun scenario(
        body: suspend (AppGraph, suspend (GeoFix) -> Unit, suspend () -> Unit) -> Unit,
    ) = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Application>()) { null }
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val fixes = MutableSharedFlow<GeoFix>(extraBufferCapacity = 32)
            var reroutes = 0
            val planner = object : RoutePlanner {
                override suspend fun preview(
                    origin: GeoPoint,
                    dest: Destination,
                    maxOptions: Int,
                    bypassCache: Boolean,
                    quotaCategory: QuotaCategory,
                ): Result<List<RouteOption>> {
                    reroutes++
                    return Result.failure(IllegalStateException("offline"))
                }
            }
            val location = object : LocationProvider {
                override val fixes: Flow<GeoFix> = fixes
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
            // AppGraph 在建構時就監聽原本引擎的 cameraRouteState；把假規劃器引擎的狀態原樣轉進該 flow，
            // 讓 App 實際的清除警示監聽照常執行。
            @Suppress("UNCHECKED_CAST")
            val observed = FallbackNavigationEngine::class.java.getDeclaredField("_cameraRouteState")
                .apply { isAccessible = true }.get(graph.navigationEngine) as MutableStateFlow<CameraRouteState>
            engineScope.launch { engine.cameraRouteState.collect { observed.value = it } }

            val point = north(600.0)
            val cell = GridSpec.cellOf(point.lat, point.lng)
            graph.database.speedCameraDao().replaceAll(
                listOf(
                    SpeedCameraEntity(
                        id = 1, lat = point.lat, lng = point.lng, gridLat = cell.gridLat, gridLng = cell.gridLng,
                        directionMode = "SINGLE", primaryBearing = 0f, secondaryBearing = null, dirConfidence = 2,
                        speedLimitKmh = 50, isHighway = false, isSectionSpeed = false, isRedLightCombo = false,
                        city = "", district = "", address = "", deptName = "", branchName = "", rawDirection = "",
                    ),
                ),
            )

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

            val emit: suspend (GeoFix) -> Unit = { fixes.emit(it); delay(20) }
            // 對照：偏航前，250 m 前方的測速點會提醒
            emit(fix(north(350.0), 1))
            assertNotNull(graph.processLocationFix(fix(north(350.0), 1), simulated = false).activeAlert)

            body(graph, emit) {
                val off = GeoMath.destinationPoint(north(360.0), 90.0, 300.0)
                for (i in 0 until 3) emit(fix(off, 10L + i))
                assertEquals(1, reroutes)
                withTimeoutOrNull(2000) { graph.activeCameraAlert.first { it == null } }
            }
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
