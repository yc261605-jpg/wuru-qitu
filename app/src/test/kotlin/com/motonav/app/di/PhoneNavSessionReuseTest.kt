package com.motonav.app.di

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.model.PolylineDecoder
import com.motonav.app.service.TripForegroundService
import com.motonav.app.ui.nav.shouldAutoExitNavigation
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

/**
 * M2-T4：驗證手機端與車機共用單一 TripSession（AppGraph 狀態單一來源、PolylineDecoder 雙變體共用、不誤停手機自啟行程）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneNavSessionReuseTest {

    @After
    fun tearDown() {
        TripForegroundService.resetRunningStateForTest()
    }

    @Test
    fun singleTripSession_initialIdleState_andStopClearsAllDestinationAndRouteFlows() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val graph = AppGraph(app)

        assertFalse(graph.isTripActive.value)
        assertFalse(graph.hasActiveNavigationSession())
        assertNull(graph.activeDestination.value)
        assertNull(graph.activeRouteOption.value)
        assertTrue(graph.activeRoutePoints.value.isEmpty())

        // 即使無進行中行程，呼叫 stopTrip 必須安全冪等並重置所有公開狀態
        graph.stopTrip()
        assertFalse(graph.hasActiveNavigationSession())
        assertNull(graph.activeDestination.value)
        assertTrue(graph.activeRoutePoints.value.isEmpty())
    }

    @Test
    fun tripInitiatorTracker_preservesPhoneSessionWhenCarDisconnects_andAllowsReuse() {
        val tracker = TripInitiatorTracker()

        // 手機發起導航 -> 車機斷線不應誤停手機導航
        tracker.onTripStarted(TripInitiator.PHONE)
        assertFalse(tracker.shouldStopOnCarDisconnect())

        // 車機發起導航 -> 車機斷線應停止車機發起行程
        tracker.onTripStarted(TripInitiator.CAR)
        assertTrue(tracker.shouldStopOnCarDisconnect())

        tracker.onTripStopped()
        assertFalse(tracker.shouldStopOnCarDisconnect())
    }

    @Test
    fun polylineDecoder_sharedAcrossBothFlavors_decodesStandardGooglePolyline() {
        val decoded = PolylineDecoder.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(3, decoded.size)
        assertEquals(38.5, decoded[0].lat, 1e-4)
        assertEquals(-120.2, decoded[0].lng, 1e-4)
        assertEquals(40.7, decoded[1].lat, 1e-4)
        assertEquals(-120.95, decoded[1].lng, 1e-4)
        assertEquals(43.252, decoded[2].lat, 1e-4)
        assertEquals(-126.453, decoded[2].lng, 1e-4)

        assertTrue(PolylineDecoder.decode("").isEmpty())
    }

    @Test
    fun m2_phoneNavigationAutoExit_triggersOnlyAfterTripWasActiveAndExternallyStopped() {
        // 尚未曾進入 active 時不可誤退
        assertFalse(shouldAutoExitNavigation(hadActiveTrip = false, isTripActive = false))
        assertFalse(shouldAutoExitNavigation(hadActiveTrip = false, isTripActive = true))
        // 行程進行中保持在畫面
        assertFalse(shouldAutoExitNavigation(hadActiveTrip = true, isTripActive = true))
        // 曾進入 active 且外部將 isTripActive 變為 false -> 自動退出避免卡在空白導航
        assertTrue(shouldAutoExitNavigation(hadActiveTrip = true, isTripActive = false))
    }

    @Test
    fun m2_cruiseSessionDoesNotCountAsNavigation_andExternalStopFlipsTripActiveFalse() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val graph = AppGraph(app)

        assertTrue(graph.startCruiseTrip(TripInitiator.PHONE).isSuccess)
        assertTrue(graph.isTripActive.value)
        assertFalse("純巡航無目的地，hasActiveNavigationSession 應為 false", graph.hasActiveNavigationSession())

        // 模擬外部停止行程（如鎖屏通知停止監控）
        graph.stopTrip()
        assertFalse(graph.isTripActive.value)
        assertFalse(graph.hasActiveNavigationSession())
    }
}
