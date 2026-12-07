package com.motonav.app.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V192RoadLookupBoundaryTest {
    @Test
    fun geocoderErrorsAndEmptyResultLeaveRoadUnavailable() = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Application>()) { ControlledRoadGeocoder.lookup() }
        try {
            val lookup = AppGraph::class.java.getDeclaredMethod("currentRoad", GeoFix::class.java)
            val jobField = AppGraph::class.java.getDeclaredField("roadLookupJob")
            lookup.isAccessible = true
            jobField.isAccessible = true
            ControlledRoadGeocoder.calls = 0
            ControlledRoadGeocoder.roadName = null
            ControlledRoadGeocoder.holdResponse = false
            for ((index, failure) in listOf(IOException("offline"), SocketTimeoutException("timeout"), null).withIndex()) {
                ControlledRoadGeocoder.failure = failure
                val fix = GeoFix(GeoPoint(24.63 + index * 0.002, 120.86), 0f, 12f, 5f, index * 1000L)
                assertNull(lookup.invoke(graph, fix))
                val job = jobField.get(graph) as Job
                withTimeout(3000) { job.join() }
                assertEquals(index + 1, ControlledRoadGeocoder.calls)
                assertNull(lookup.invoke(graph, fix))
            }
            println("geocoder offline/timeout/empty: 3 lookups, 3 unavailable names")
        } finally {
            graph.appScope.cancel()
        }
    }
    @Test
    fun expiredRequestReleasesItsSlotAndTurnImmediatelyInvalidatesCachedRoad() = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Application>()) { ControlledRoadGeocoder.lookup() }
        val lookup = AppGraph::class.java.getDeclaredMethod("currentRoad", GeoFix::class.java).apply { isAccessible = true }
        val jobField = AppGraph::class.java.getDeclaredField("roadLookupJob").apply { isAccessible = true }
        ControlledRoadGeocoder.calls = 0
        ControlledRoadGeocoder.failure = null
        ControlledRoadGeocoder.roadName = "中山路"
        ControlledRoadGeocoder.holdResponse = true
        try {
            val origin = GeoFix(GeoPoint(24.63, 120.86), 0f, 12f, 5f, 0)
            assertNull(lookup.invoke(graph, origin))
            withTimeout(4500) { (jobField.get(graph) as Job).join() }
            assertEquals(1, ControlledRoadGeocoder.calls)
            assertNull(lookup.invoke(graph, origin))
            assertEquals(1, ControlledRoadGeocoder.calls)

            ControlledRoadGeocoder.holdResponse = false
            val otherRoad = origin.copy(point = GeoPoint(24.632, 120.86))
            assertNull(lookup.invoke(graph, otherRoad))
            withTimeout(3000) { (jobField.get(graph) as Job).join() }
            assertEquals("中山路", lookup.invoke(graph, otherRoad))
            assertNull(lookup.invoke(graph, otherRoad.copy(bearingDeg = 90f)))
            assertEquals(2, ControlledRoadGeocoder.calls)
        } finally {
            graph.appScope.cancel()
            ControlledRoadGeocoder.holdResponse = false
            ControlledRoadGeocoder.roadName = null
        }
    }

}

private object ControlledRoadGeocoder {
    @Volatile var failure: IOException? = null
    @Volatile var calls = 0
    @Volatile var holdResponse = false
    @Volatile var roadName: String? = null

    suspend fun lookup(): String? {
        calls++
        failure?.let { throw it }
        if (holdResponse) awaitCancellation()
        return roadName
    }
}
