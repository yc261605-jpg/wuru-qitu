package com.motonav.app.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** v1.9.2 審查項 E：連續查詢失敗（離線）後，150 m 距離觸發也要遵守 backoff。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class V192RoadLookupBackoffTest {
    @Volatile private var calls = 0

    @Test
    fun distanceTriggerObeysBackoffOnceOffline() = runBlocking {
        val graph = AppGraph(ApplicationProvider.getApplicationContext<Application>()) {
            calls++
            throw IOException("offline")
        }
        val lookup = AppGraph::class.java.getDeclaredMethod("currentRoad", GeoFix::class.java).apply { isAccessible = true }
        val jobField = AppGraph::class.java.getDeclaredField("roadLookupJob").apply { isAccessible = true }
        fun fixAt(index: Int) = GeoFix(GeoPoint(24.63 + index * 0.002, 120.86), 0f, 12f, 5f, index * 1000L)
        try {
            repeat(3) { index ->
                assertNull(lookup.invoke(graph, fixAt(index)))
                withTimeout(3000) { (jobField.get(graph) as Job).join() }
            }
            assertEquals(3, calls)

            // 再前進 220 m：已視為離線，backoff 未到不得重查
            assertNull(lookup.invoke(graph, fixAt(3)))
            assertNull(lookup.invoke(graph, fixAt(4)))
            withTimeout(3000) { (jobField.get(graph) as Job).join() }
            assertEquals("150 m trigger must obey the backoff", 3, calls)

            // backoff（10 s × 2^3 = 80 s）過後才重查
            ShadowSystemClock.advanceBy(Duration.ofSeconds(81))
            assertNull(lookup.invoke(graph, fixAt(5)))
            withTimeout(3000) { (jobField.get(graph) as Job).join() }
            assertEquals(4, calls)
        } finally {
            graph.appScope.cancel()
        }
    }
}
