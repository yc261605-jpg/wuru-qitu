package com.motonav.app.ui.settings

import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.RideGeo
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
        assertEquals(at(0.0), replay.pose(0f)?.point)
        assertEquals(2.0, replay.pose(0.25f)!!.point.lng, 1e-9)
        assertEquals(12.0, replay.pose(0.75f)!!.point.lng, 1e-9)
        assertEquals(at(14.0), replay.pose(1f)?.point)
    }

    @Test
    fun replayUsesShortArcAcrossAntimeridian() {
        val replay = RideTrackReplay(listOf(listOf(GeoPoint(0.0, 179.0), GeoPoint(0.0, -179.0))))
        assertEquals(-180.0, replay.pose(0.5f)!!.point.lng, 1e-9)
    }

    @Test
    fun emptyAndStationaryTracksCannotPlay() {
        val point = GeoPoint(24.0, 121.0)
        assertNull(rideTrackBounds(emptyList()))
        assertNull(RideTrackReplay(listOf(emptyList())).pose(0.5f))
        val bounds = requireNotNull(rideTrackBounds(listOf(point)))
        assertEquals(bounds.southwest, bounds.northeast)
        for (track in listOf(listOf(point), listOf(point, point))) {
            val replay = RideTrackReplay(listOf(track))
            assertFalse(replay.canPlay)
            assertEquals(RideReplayPose(point, 0f), replay.pose(0.5f))
        }
    }

    @Test
    fun bearingFollowsCardinalDirections() {
        val start = GeoPoint(0.0, 0.0)
        assertEquals(0f, rideBearing(start, GeoPoint(0.01, 0.0)), 0.001f)
        assertEquals(90f, rideBearing(start, GeoPoint(0.0, 0.01)), 0.001f)
        assertEquals(180f, rideBearing(start, GeoPoint(-0.01, 0.0)), 0.001f)
        assertEquals(270f, rideBearing(start, GeoPoint(0.0, -0.01)), 0.001f)
    }

    @Test
    fun replayTurnsAcrossNorthAlongTheShortestArc() {
        val start = GeoPoint(0.0, 0.0)
        val corner = GeoPoint(0.001, -0.000017455)
        val end = GeoPoint(0.002, 0.0)
        val replay = RideTrackReplay(listOf(listOf(start, corner, end)))
        val firstLength = RideGeo.distanceM(start, corner)
        val total = firstLength + RideGeo.distanceM(corner, end)
        assertEquals(359f, replay.pose(0f)!!.bearingDeg, 0.01f)
        val heading = replay.pose(((firstLength + 10.0) / total).toFloat())!!.bearingDeg
        assertTrue(heading < 0.01f || heading > 359.99f)
        assertEquals(1f, replay.pose(1f)!!.bearingDeg, 0.01f)
    }

    @Test
    fun jitterRetainsHeadingAndASeparateRideStartsWithItsOwnHeading() {
        val eastStart = GeoPoint(0.0, -0.001)
        val eastEnd = GeoPoint(0.0, 0.0)
        val jitter = GeoPoint(0.00001, 0.0)
        val southStart = GeoPoint(1.0, 1.0)
        val southEnd = GeoPoint(0.999, 1.0)
        val replay = RideTrackReplay(listOf(listOf(eastStart, eastEnd, jitter), listOf(southStart, southEnd)))
        val first = RideGeo.distanceM(eastStart, eastEnd)
        val short = RideGeo.distanceM(eastEnd, jitter)
        val total = first + short + RideGeo.distanceM(southStart, southEnd)
        assertEquals(90f, replay.pose(((first + short / 2) / total).toFloat())!!.bearingDeg, 0.01f)
        assertEquals(180f, replay.pose(((first + short + 0.1) / total).toFloat())!!.bearingDeg, 0.01f)
        assertEquals(90f, replay.pose(0f)!!.bearingDeg, 0.01f)
    }

    @Test
    fun replayStartsWithFirstValidBearingDespiteLeadingJitter() {
        val start = GeoPoint(0.0, 0.0)
        val jitter = GeoPoint(0.00001, 0.0)
        val end = GeoPoint(0.00001, 0.001)
        val replay = RideTrackReplay(listOf(listOf(start, jitter, end)))
        assertEquals(90f, replay.pose(0f)!!.bearingDeg, 0.01f)
        assertEquals(90f, replay.pose(0.001f)!!.bearingDeg, 0.01f)
    }

    @Test
    fun durationScalesWithDistanceWithinTenToTwentySeconds() {
        assertEquals(10_000, rideReplayDurationMs(0.0))
        assertEquals(15_000, rideReplayDurationMs(25_000.0))
        assertEquals(20_000, rideReplayDurationMs(250_000.0))
    }
}
