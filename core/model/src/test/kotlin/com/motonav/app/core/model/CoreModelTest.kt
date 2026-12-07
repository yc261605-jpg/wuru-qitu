package com.motonav.app.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class CoreModelTest {

    @Test
    fun geoFix_convertsSpeedMpsToKmh() {
        val fix = GeoFix(
            point = DemoLocations.STATION_POINT,
            bearingDeg = 180f,
            speedMps = 15f,
            accuracyM = 5f,
            timeMs = 1000L,
        )
        assertEquals(54.0f, fix.speedKmh!!, 0.01f)
    }

    @Test
    fun favoritePlace_convertsToDestinationAndCameraDisplaysLocation() {
        val fav = FavoritePlace(
            id = 1,
            type = FavoritePlaceType.HOME,
            label = DemoLocations.STATION_NAME,
            address = DemoLocations.STATION_ADDRESS,
            lat = DemoLocations.STATION_LAT,
            lng = DemoLocations.STATION_LNG,
        )
        val dest = fav.toDestination()
        assertEquals(DemoLocations.STATION_NAME, dest.name)
        assertEquals(DemoLocations.STATION_LAT, dest.point.lat, 1e-6)
        assertEquals(DirectionConfidence.HIGH, DirectionConfidence.fromLevel(2))
        assertEquals(DirectionConfidence.LOW, DirectionConfidence.fromLevel(99))
    }

    @Test
    fun cameraTypePriority_andDefaultAlertPreferences_matchSpec() {
        val base = SpeedCamera(
            id = 1L,
            lat = 24.68,
            lng = 120.88,
            gridLat = 2742,
            gridLng = 12334,
            directionMode = DirectionMode.SINGLE,
            primaryBearing = 0f,
            secondaryBearing = null,
            dirConfidence = DirectionConfidence.HIGH,
            speedLimitKmh = 50,
            isHighway = false,
            isSectionSpeed = false,
            isRedLightCombo = false,
            city = "雲林縣",
            district = "斗六市",
            address = "雲林科技大學前",
            deptName = "雲林縣警察局",
            branchName = "斗六分局",
            rawDirection = "南向北",
        )
        assertEquals(CameraType.FIXED_SPEED, base.cameraType)
        assertEquals(CameraType.RED_LIGHT, base.copy(isRedLightCombo = true).cameraType)
        assertEquals(CameraType.SECTION_SPEED, base.copy(isSectionSpeed = true).cameraType)
        // 優先序：SECTION_SPEED > RED_LIGHT > FIXED_SPEED
        assertEquals(
            CameraType.SECTION_SPEED,
            base.copy(isSectionSpeed = true, isRedLightCombo = true).cameraType,
        )

        val defaultPrefs = SpeedCamAlertPreferences()
        assertEquals(AlertTriggerMode.ALWAYS_ON_APPROACH, defaultPrefs.triggerMode)
        assertEquals(true, defaultPrefs.overspeedToneEnabled)
        assertEquals(true, defaultPrefs.passedChimeEnabled)
    }
}
