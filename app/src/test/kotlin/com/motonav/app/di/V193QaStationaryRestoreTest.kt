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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V193QaStationaryRestoreTest {
    private val origin = GeoPoint(24.63, 120.86)
    private val crossingMeters = 760.0

    @Test
    fun ridingAtTwoPointTwoMetersPerSecondRestoresOriginalRoute() = scenario { ride ->
        ride.approachCrossing()

        val restoredByFix = (0..6).map { fixIndex ->
            ride.fix(onRoute(crossingMeters + fixIndex * 2.2), bearing = 0f, speed = 2.2f)
            ride.isRestored()
        }

        assertEquals(
            "The first two 2.2 m advances can count as only one qualifying advance",
            listOf(false, false, false),
            restoredByFix.take(3),
        )
        assertTrue("Accumulated 2.2 m fixes must eventually restore: $restoredByFix", restoredByFix.last())
    }

    @Test
    fun backingUpThreeMetersRequiresThreeFreshForwardSteps() = scenario { ride ->
        ride.approachCrossing()

        // Start the northbound approach 3 m before the first qualifying fix.
        ride.fix(offsetFromRoute(crossingMeters - 3.0, 30.0), bearing = 0f, speed = 3f)
        // Keep the reported bearing aligned to exercise the distance-based rollback.
        val distances = listOf(0.0, 3.0, 0.0, 3.0, 6.0, 9.0)
        val restoredByFix = distances.map { offset ->
            ride.fix(onRoute(crossingMeters + offset), bearing = 0f, speed = 3f)
            ride.isRestored()
        }

        assertEquals(
            "Restoration by fix for route offsets $distances m (two forward fixes, rollback, three forward fixes)",
            listOf(false, false, false, false, false, true),
            restoredByFix,
        )
    }

    @Test
    fun sixtySecondsOfLowSpeedDriftWithHeadingDoesNotRestore() = scenario { ride ->
        ride.approachCrossing()
        assertEquals("Seconds of the stop that restored the route", emptyList<Int>(), ride.stopAtCrossing())
        assertTrue("The navigation engine is still waiting for a new route", ride.route.value.pending)
    }

    @Test
    fun leavingPerpendicularlyAfterStoppingKeepsDetourCameraAlerts() = scenario { ride ->
        ride.approachCrossing()
        val restoredDuringStop = ride.stopAtCrossing()
        val restoredAfterLeaving = mutableListOf<Int>()
        var detourApproaches = 0
        for (westMeters in 12..744 step 12) {
            val result = ride.fix(offsetFromRoute(crossingMeters, -westMeters.toDouble()), bearing = 270f)
            if (ride.isRestored()) restoredAfterLeaving += westMeters
            detourApproaches += result.events.count {
                it is AlertEvent.Approach && it.isInitialApproach && it.camera.id == 1L
            }
        }

        assertEquals("Initial warning for the camera west of the crossing", 1, detourApproaches)
        assertTrue("The navigation engine is still waiting for a new route", ride.route.value.pending)
        assertEquals(
            "Restored during stop at seconds $restoredDuringStop and after leaving at west offsets $restoredAfterLeaving m",
            emptyList<Int>(),
            restoredDuringStop + restoredAfterLeaving,
        )
    }

    @Test
    fun accurateOffRouteFixWithoutBearingRequiresThreeFreshOnRouteFixes() = scenario { ride ->
        ride.approachCrossing()
        ride.fix(onRoute(crossingMeters), bearing = 0f, speed = 3f)
        ride.fix(onRoute(crossingMeters + 3.0), bearing = 0f, speed = 3f)
        assertEquals("The first two qualifying fixes leave recovery pending", false, ride.isRestored())

        // Accuracy is 5 m, lateral offset is 30 m, and the rider still reports a speed of 3 m/s.
        ride.fix(offsetFromRoute(crossingMeters + 12.0, 30.0), bearing = null, speed = 3f)
        assertEquals("The fix without a bearing was off-route", false, ride.isRestored())

        // Count the re-entry fix as the first of three fresh, northbound fixes.
        val restoredByFix = listOf(20.0, 23.0, 26.0).map { offset ->
            ride.fix(onRoute(crossingMeters + offset), bearing = 0f, speed = 3f)
            ride.isRestored()
        }
        assertEquals(
            "The old two-fix count must be discarded before rejoining farther ahead",
            listOf(false, false, true),
            restoredByFix,
        )
    }

    private fun onRoute(meters: Double) = GeoMath.destinationPoint(origin, 0.0, meters)

    private fun offsetFromRoute(meters: Double, eastMeters: Double): GeoPoint =
        GeoMath.destinationPoint(onRoute(meters), if (eastMeters >= 0) 90.0 else 270.0, kotlin.math.abs(eastMeters))

    private suspend fun Ride.approachCrossing() {
        for (meters in 0..300 step 12) fix(onRoute(meters.toDouble()), bearing = 0f)
        val originalRoute = route.value
        route.value = originalRoute.copy(revision = originalRoute.revision + 1, pending = true)
        delay(50)
        for (meters in 300..756 step 12) fix(offsetFromRoute(meters.toDouble(), 300.0), bearing = 0f)
        for (eastMeters in 300 downTo 12 step 12) {
            fix(offsetFromRoute(crossingMeters, eastMeters.toDouble()), bearing = 270f)
        }
    }

    private suspend fun Ride.stopAtCrossing(): List<Int> {
        val northDrift = listOf(-5.0, -2.0, 1.0, 4.0, 5.0, 2.0, -1.0, -4.0, -2.0, 0.0)
        val eastDrift = listOf(0.0, 2.0, -3.0, 1.0, 0.0, -4.0, 4.0, 2.0, -3.0, 5.0)
        val speeds = listOf(0f, 0.4f, 1.2f, 1.9f)
        val restoredAtSeconds = mutableListOf<Int>()
        repeat(60) { tick ->
            val point = offsetFromRoute(
                crossingMeters + northDrift[tick % northDrift.size],
                eastDrift[tick % eastDrift.size],
            )
            fix(point, bearing = 0f, speed = speeds[tick % speeds.size])
            if (isRestored()) restoredAtSeconds += tick + 1
        }
        return restoredAtSeconds
    }

    private fun detourCamera(): SpeedCameraEntity {
        // Place the camera beyond the initial warning range until the rider leaves the crossing.
        val point = offsetFromRoute(crossingMeters, -650.0)
        val cell = GridSpec.cellOf(point.lat, point.lng)
        return SpeedCameraEntity(
            id = 1L, lat = point.lat, lng = point.lng, gridLat = cell.gridLat, gridLng = cell.gridLng,
            directionMode = "SINGLE", primaryBearing = 270f, secondaryBearing = null, dirConfidence = 2,
            speedLimitKmh = 50, isHighway = false, isSectionSpeed = false, isRedLightCombo = false,
            city = "", district = "", address = "中山路", deptName = "", branchName = "", rawDirection = "",
        )
    }

    private class Ride(private val graph: AppGraph, val route: MutableStateFlow<CameraRouteState>) {
        private var elapsedSeconds = 0L
        private val restoredRoute = AppGraph::class.java.getDeclaredField("restoredRoute").apply {
            isAccessible = true
        }

        fun isRestored() = restoredRoute.get(graph) != null

        suspend fun fix(point: GeoPoint, bearing: Float?, speed: Float = 12f) =
            graph.processLocationFix(GeoFix(point, bearing, speed, 5f, ++elapsedSeconds * 1000), simulated = false)
                .also { delay(20) }
    }

    private fun scenario(body: suspend (Ride) -> Unit) = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Application>()) { "中山路" }
        try {
            graph.database.speedCameraDao().replaceAll(listOf(detourCamera()))
            val engine = graph.navigationEngine
            @Suppress("UNCHECKED_CAST")
            val route = engine.javaClass.getDeclaredField("_cameraRouteState")
                .apply { isAccessible = true }.get(engine) as MutableStateFlow<CameraRouteState>
            @Suppress("UNCHECKED_CAST")
            val activeDestination = AppGraph::class.java.getDeclaredField("_activeDestination")
                .apply { isAccessible = true }.get(graph) as MutableStateFlow<Destination?>
            activeDestination.value = Destination("目的地", onRoute(2000.0))
            route.value = CameraRouteState(revision = 1, points = listOf(origin, onRoute(1000.0), onRoute(2000.0)))
            delay(50)
            body(Ride(graph, route))
        } finally {
            graph.appScope.cancel()
        }
    }
}
