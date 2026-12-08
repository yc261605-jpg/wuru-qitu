package com.motonav.app.engine.navsdk

import com.google.android.libraries.mapsplatform.turnbyturn.model.NavState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.9.2 第四輪：改道後沒有新路線、狀態回到正常行進時要解除改道暫停。 */
class RerouteResumeTrackerTest {
    @Test
    fun enrouteAfterReroutingResumesPendingRoute() {
        val tracker = RerouteResumeTracker()
        tracker.onRerouteStarted()
        assertFalse(tracker.onNavState(NavState.REROUTING, routePending = true))
        assertFalse(tracker.onNavState(NavState.REROUTING, routePending = true))
        assertTrue(tracker.onNavState(NavState.ENROUTE, routePending = true))
        assertFalse("only once", tracker.onNavState(NavState.ENROUTE, routePending = true))
    }

    @Test
    fun staleEnrouteRightAfterRerouteStartsDoesNotResume() {
        val tracker = RerouteResumeTracker()
        tracker.onRerouteStarted()
        assertFalse(tracker.onNavState(NavState.ENROUTE, routePending = true))
    }

    @Test
    fun nothingToResumeWhenRouteIsNotPending() {
        val tracker = RerouteResumeTracker()
        assertFalse(tracker.onNavState(NavState.REROUTING, routePending = false))
        assertFalse(tracker.onNavState(NavState.ENROUTE, routePending = false))
        assertFalse(tracker.onNavState(NavState.ENROUTE, routePending = true))
    }

    @Test
    fun newRerouteForgetsEarlierReroutingState() {
        val tracker = RerouteResumeTracker()
        assertFalse(tracker.onNavState(NavState.REROUTING, routePending = true))
        tracker.onRerouteStarted()
        assertFalse(tracker.onNavState(NavState.ENROUTE, routePending = true))
    }
}
