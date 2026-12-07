package com.motonav.app.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** m4：車機斷線只停止車機發起的行程，不誤停手機自行開啟的巡航。 */
class TripInitiatorTrackerTest {

    @Test
    fun carDisconnect_stopsOnlyCarInitiatedTrip() {
        val tracker = TripInitiatorTracker()
        assertFalse("無行程時不需停止", tracker.shouldStopOnCarDisconnect())

        tracker.onTripStarted(TripInitiator.CAR)
        assertTrue(tracker.shouldStopOnCarDisconnect())

        tracker.onTripStopped()
        assertNull(tracker.current)
        assertFalse(tracker.shouldStopOnCarDisconnect())
    }

    @Test
    fun phoneInitiatedCruise_isNotStoppedByCarDisconnect_evenIfCarStartedEarlier() {
        val tracker = TripInitiatorTracker()
        tracker.onTripStarted(TripInitiator.CAR)
        // 使用者之後在手機上自行開啟巡航／導航，接管行程所有權
        tracker.onTripStarted(TripInitiator.PHONE)
        assertEquals(TripInitiator.PHONE, tracker.current)
        assertFalse(tracker.shouldStopOnCarDisconnect())
    }
}
