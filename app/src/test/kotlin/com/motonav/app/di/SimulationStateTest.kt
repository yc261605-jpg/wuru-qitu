package com.motonav.app.di

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.service.TripForegroundService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** M1 / m2：模擬演練結束與真實行程之間的狀態隔離。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SimulationStateTest {

    @After
    fun tearDown() {
        TripForegroundService.resetRunningStateForTest()
    }

    private fun graph(): AppGraph {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        return AppGraph(app)
    }

    private fun fix(lat: Double) = GeoFix(GeoPoint(lat, 120.88), 0f, 15f, 5f, System.currentTimeMillis())

    @Test
    fun 模擬結束後顯示定位還原為最後真實定位() = runBlocking {
        val graph = graph()

        graph.setSimulating(true)
        graph.processLocationFix(fix(25.04), simulated = true)
        graph.setSimulating(false)
        graph.clearSimulationState()
        assertNull("沒有真實定位時應清空，不可殘留模擬座標", graph.latestFix.value)

        val real = fix(24.68)
        graph.processLocationFix(real, simulated = false)
        graph.setSimulating(true)
        graph.processLocationFix(fix(25.04), simulated = true)
        graph.setSimulating(false)
        graph.clearSimulationState()
        assertEquals(real.point, graph.latestFix.value?.point)
    }

    @Test
    fun simulationAbortsWhenRealTripStartsAndNeverTouchesTripState() = runBlocking {
        val graph = graph()
        var steps = 0

        val completed = graph.runSimulationSteps(
            fixes = listOf(fix(25.01), fix(25.02), fix(25.03)),
            stepDelayMs = 0L,
        ) { _, _, _ ->
            steps++
            assertTrue(graph.startCruiseTrip().isSuccess)
        }

        assertFalse(completed)
        assertEquals(1, steps)
        assertTrue(graph.isTripActive.value)

        graph.setSimulating(true)
        assertFalse("行程中不得進入模擬態", graph.isSimulating.value)
        graph.processLocationFix(fix(25.09), simulated = true)
        assertNull("行程中的模擬座標必須丟棄", graph.latestFix.value)
        graph.stopTrip()
    }
}
