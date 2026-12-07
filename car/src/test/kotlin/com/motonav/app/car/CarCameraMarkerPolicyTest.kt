package com.motonav.app.car

import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M2-T2 車機「平常隱藏速限圖示，接近才跳出並於通過後同步清除」標記策略單元測試。
 */
class CarCameraMarkerPolicyTest {

    private fun cam(id: Long = 10L, limit: Int = 50): SpeedCamera = SpeedCamera(
        id = id,
        lat = DemoLocations.STATION_LAT,
        lng = DemoLocations.STATION_LNG,
        gridLat = 2742,
        gridLng = 12334,
        directionMode = DirectionMode.SINGLE,
        primaryBearing = 0f,
        secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH,
        speedLimitKmh = limit,
        isHighway = false,
        isSectionSpeed = false,
        isRedLightCombo = false,
        city = DemoLocations.CITY,
        district = DemoLocations.DISTRICT,
        address = "中華路",
        deptName = DemoLocations.POLICE_DEPT,
        branchName = DemoLocations.POLICE_BRANCH,
        rawDirection = "南向北",
    )

    @Test
    fun defaultApproachOnlyMode_hiddenWhenIdle_showsSingleOnApproach_clearsAfterPassed_withoutDbQuery() = runBlocking {
        var dbQueryCount = 0
        val defaultPrefs = SpeedCamAlertPreferences() // showOnlyApproachingCameraOnCar = true
        val center = GeoPoint(24.6850, 120.8808)
        val camera = cam(id = 42L, limit = 60)

        // 1. 平常無接近測速 -> 回空清單且完全不查 Room DB
        val idle = CarCameraMarkerPolicy.resolveMarkers(
            prefs = defaultPrefs,
            activeAlert = null,
            center = center,
            excludeHighway = true,
            lastRenderKey = null,
            queryNearby = { _, _ -> dbQueryCount++; listOf(camera) },
        )
        assertNotNull(idle)
        assertTrue("平常應隱藏地圖測速圖示（0 支）", idle!!.markers.isEmpty())
        assertEquals("平常接近模式不應查詢 3km Room DB", 0, dbQueryCount)

        // 連續相同無警戒狀態 -> 回 null 避免重複重繪
        val idleRepeat = CarCameraMarkerPolicy.resolveMarkers(
            prefs = defaultPrefs,
            activeAlert = null,
            center = center,
            excludeHighway = true,
            lastRenderKey = idle.renderKey,
            queryNearby = { _, _ -> dbQueryCount++; listOf(camera) },
        )
        assertNull(idleRepeat)

        // 2. 進入 500m 接近 -> 地圖僅顯示該 1 支測速標記
        val approachingAlert = ActiveCameraAlert(
            camera = camera,
            distanceM = 480,
            distanceBucketM = 500,
            isOverspeed = false,
            currentSpeedKmh = 52,
            phase = CameraTrackPhase.WARNED_500,
            displayStepBucketM = 500,
        )
        val approachRes = CarCameraMarkerPolicy.resolveMarkers(
            prefs = defaultPrefs,
            activeAlert = approachingAlert,
            center = center,
            excludeHighway = true,
            lastRenderKey = idle.renderKey,
            queryNearby = { _, _ -> dbQueryCount++; listOf(camera) },
        )
        assertNotNull(approachRes)
        assertEquals(1, approachRes!!.markers.size)
        assertEquals(42L, approachRes.markers.first().id)
        assertTrue(approachRes.markers.first().alerting)
        assertFalse(approachRes.markers.first().overspeed)
        assertEquals(0, dbQueryCount)

        // 3. 進入超速 -> 更新為超速紅黃框標記
        val overspeedRes = CarCameraMarkerPolicy.resolveMarkers(
            prefs = defaultPrefs,
            activeAlert = approachingAlert.copy(isOverspeed = true, currentSpeedKmh = 75),
            center = center,
            excludeHighway = true,
            lastRenderKey = approachRes.renderKey,
            queryNearby = { _, _ -> dbQueryCount++; listOf(camera) },
        )
        assertNotNull(overspeedRes)
        assertEquals(1, overspeedRes!!.markers.size)
        assertTrue(overspeedRes.markers.first().overspeed)

        // 4. 安全通過 (PASSED，activeAlert = null) -> 同步清除地圖標記為空
        val clearedRes = CarCameraMarkerPolicy.resolveMarkers(
            prefs = defaultPrefs,
            activeAlert = null,
            center = center,
            excludeHighway = true,
            lastRenderKey = overspeedRes.renderKey,
            queryNearby = { _, _ -> dbQueryCount++; listOf(camera) },
        )
        assertNotNull(clearedRes)
        assertTrue("通過後地圖測速標記應同步歸零", clearedRes!!.markers.isEmpty())
        assertEquals(0, dbQueryCount)
    }

    @Test
    fun refreshedSameCameraLimit_replacesMarkerWithoutNewPosition() = runBlocking {
        val initial = ActiveCameraAlert(cam(limit = 50), 180, 200, false, 45, CameraTrackPhase.WARNED_200)
        val corrected = initial.copy(camera = initial.camera.copy(speedLimitKmh = 70))
        val prefs = SpeedCamAlertPreferences()
        val first = CarCameraMarkerPolicy.resolveMarkers(prefs, initial, null, true, null) { _, _ ->
            error("單一標記不應查詢周邊資料")
        }!!
        val next = CarCameraMarkerPolicy.resolveMarkers(prefs, corrected, null, true, first.renderKey) { _, _ ->
            error("無須等待新定位")
        }!!
        assertEquals(first.markers.single().id, next.markers.single().id)
        assertEquals(70, next.markers.single().limitKmh)
    }

    @Test
    fun overspeedOnlyMode_hidesMarkerWhenNotOverspeeding_andShowsWhenOverspeeding() = runBlocking {
        val prefs = SpeedCamAlertPreferences(
            triggerMode = AlertTriggerMode.OVERSPEED_ONLY,
            showOnlyApproachingCameraOnCar = true,
        )
        val camera = cam(id = 77L, limit = 50)
        val normalApproach = ActiveCameraAlert(
            camera = camera,
            distanceM = 350,
            distanceBucketM = 500,
            isOverspeed = false,
            currentSpeedKmh = 45,
            phase = CameraTrackPhase.WARNED_500,
        )

        val hidden = CarCameraMarkerPolicy.resolveMarkers(
            prefs = prefs,
            activeAlert = normalApproach,
            center = GeoPoint(24.68, 120.88),
            excludeHighway = true,
            lastRenderKey = null,
            queryNearby = { _, _ -> emptyList() },
        )
        assertNotNull(hidden)
        assertTrue("OVERSPEED_ONLY 未超速應回傳空清單", hidden!!.markers.isEmpty())

        val shown = CarCameraMarkerPolicy.resolveMarkers(
            prefs = prefs,
            activeAlert = normalApproach.copy(isOverspeed = true, currentSpeedKmh = 68),
            center = GeoPoint(24.68, 120.88),
            excludeHighway = true,
            lastRenderKey = hidden.renderKey,
            queryNearby = { _, _ -> emptyList() },
        )
        assertNotNull(shown)
        assertEquals(1, shown!!.markers.size)
        assertTrue(shown.markers.first().overspeed)
    }

    @Test
    fun ignoresLegacyMultiMarkerPrefWithoutQueryingDatabase() = runBlocking {
        var dbQueryCount = 0
        val prefs = SpeedCamAlertPreferences(showOnlyApproachingCameraOnCar = false)
        val c1 = cam(id = 1L, limit = 50)
        val c2 = cam(id = 2L, limit = 60)
        val active = ActiveCameraAlert(
            camera = c2,
            distanceM = 300,
            distanceBucketM = 500,
            isOverspeed = false,
            currentSpeedKmh = 55,
            phase = CameraTrackPhase.WARNED_500,
        )

        val res = CarCameraMarkerPolicy.resolveMarkers(
            prefs = prefs,
            activeAlert = active,
            center = DemoLocations.STATION_POINT,
            excludeHighway = true,
            lastRenderKey = null,
            queryNearby = { _, _ -> dbQueryCount++; listOf(c1, c2) },
        )
        assertNotNull(res)
        assertEquals(0, dbQueryCount)
        assertEquals(1, res!!.markers.size)
        assertTrue(res.markers.first { it.id == 2L }.alerting)
    }
}
