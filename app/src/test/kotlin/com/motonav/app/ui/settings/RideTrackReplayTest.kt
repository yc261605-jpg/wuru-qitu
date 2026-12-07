package com.motonav.app.ui.settings

import com.motonav.app.core.model.GeoPoint
import org.junit.Assert.*
import org.junit.Test

class RideTrackReplayTest {
    @Test
    fun boundsIncludeEveryPointAndWrapAtAntimeridian() {
        val points = listOf(GeoPoint(2.0, 179.0), GeoPoint(3.0, -179.0), GeoPoint(1.0, 178.0))
        val bounds = requireNotNull(rideTrackBounds(points))
        assertTrue(points.all { bounds.contains(it.toLatLng()) })
        assertEquals(GeoPoint(1.0, 178.0).toLatLng(), bounds.southwest)
        assertEquals(GeoPoint(3.0, -179.0).toLatLng(), bounds.northeast)
    }

    @Test
    fun replayInterpolatesByDistanceAndSkipsGapsBetweenRides() {
        fun at(lng: Double) = GeoPoint(0.0, lng)
        val replay = RideTrackReplay(listOf(listOf(at(0.0), at(1.0), at(4.0)), listOf(at(10.0), at(14.0))))
        assertEquals(at(0.0), replay.position(0f))
        assertEquals(2.0, replay.position(0.25f)!!.lng, 1e-9)
        assertEquals(12.0, replay.position(0.75f)!!.lng, 1e-9)
        assertEquals(at(14.0), replay.position(1f))
    }

    @Test
    fun replayUsesShortArcAcrossAntimeridian() {
        val replay = RideTrackReplay(listOf(listOf(GeoPoint(0.0, 179.0), GeoPoint(0.0, -179.0))))
        assertEquals(-180.0, replay.position(0.5f)!!.lng, 1e-9)
    }

    @Test
    fun emptyAndStationaryTracksCannotPlay() {
        val point = GeoPoint(24.0, 121.0)
        assertNull(rideTrackBounds(emptyList()))
        assertNull(RideTrackReplay(listOf(emptyList())).position(0.5f))
        val bounds = requireNotNull(rideTrackBounds(listOf(point)))
        assertEquals(bounds.southwest, bounds.northeast)
        for (track in listOf(listOf(point), listOf(point, point))) {
            val replay = RideTrackReplay(listOf(track))
            assertFalse(replay.canPlay)
            assertEquals(point, replay.position(0.5f))
        }
    }

    @Test
    fun durationScalesWithDistanceWithinTenToTwentySeconds() {
        assertEquals(10_000, rideReplayDurationMs(0.0))
        assertEquals(15_000, rideReplayDurationMs(25_000.0))
        assertEquals(20_000, rideReplayDurationMs(250_000.0))
    }
}
