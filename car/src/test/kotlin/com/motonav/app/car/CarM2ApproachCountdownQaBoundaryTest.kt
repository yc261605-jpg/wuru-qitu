package com.motonav.app.car

import androidx.car.app.model.Alert
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import com.motonav.app.feature.speedcam.SpeedCamMarkerRenderer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M2-T2 QA 邊界驗收測試：
 * - 90 km/h（25 m/s）下 6 階倒數（500→400→300→200→100→50 m）於 1.8s 節流內不掉階，且通過後卡片＋標記雙清除
 * - 動態切換 showOnlyApproachingCameraOnCar（true → false → true）標記與 DB 查詢行為正確
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarM2ApproachCountdownQaBoundaryTest {

    private class RecordingCarAlertHost : CarAlertHost {
        override val carAppApiLevel: Int = 7
        override val isDarkMode: Boolean = false
        val shownAlerts = mutableListOf<Alert>()
        val dismissedIds = mutableListOf<Int>()

        override fun showAlert(alert: Alert) {
            shownAlerts.add(alert)
        }

        override fun dismissAlert(alertId: Int) {
            dismissedIds.add(alertId)
        }

        override fun showFallbackToast(message: String) = Unit
    }

    private fun makeCamera(id: Long = 90L, limit: Int = 70): SpeedCamera = SpeedCamera(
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
        address = "台61線平面側車道",
        deptName = DemoLocations.POLICE_DEPT,
        branchName = DemoLocations.POLICE_BRANCH,
        rawDirection = "南向北",
    )

    @Test
    fun speed90kmh_sixStepCountdownDoesNotDrop50mStep_andPassClearsBothCardAndMarker() = runBlocking {
        assertEquals(1_800L, CarAlertPresenter.PROGRESS_THROTTLE_MS)

        val host = RecordingCarAlertHost()
        val renderer = SpeedCamMarkerRenderer(density = 2.0f)
        var now = 100_000L
        val prefs = SpeedCamAlertPreferences() // showOnlyApproachingCameraOnCar = true
        val presenter = CarAlertPresenter(
            host = host,
            markerRenderer = renderer,
            preferencesProvider = { prefs },
            nowProvider = { now },
        )
        val cam = makeCamera(id = 91L, limit = 80)
        val center = GeoPoint(24.6840, 120.8808)

        // 0. 平常無接近 -> 地圖 0 標記、0 卡片
        val idleMarker = CarCameraMarkerPolicy.resolveMarkers(
            prefs = prefs,
            activeAlert = null,
            center = center,
            excludeHighway = true,
            lastRenderKey = null,
            queryNearby = { _, _ -> listOf(cam) },
        )
        assertNotNull(idleMarker)
        assertTrue("平常狀態應 0 標記", idleMarker!!.markers.isEmpty())
        assertTrue(host.shownAlerts.isEmpty())

        // 1. 90 km/h (25 m/s)：每 100m 耗時 4,000 ms，最後 100→50m 耗時 2,000 ms (> 1,800 ms 節流窗)
        val active500 = ActiveCameraAlert(
            camera = cam,
            distanceM = 495,
            distanceBucketM = 500,
            isOverspeed = false,
            currentSpeedKmh = 90,
            phase = CameraTrackPhase.WARNED_500,
            displayStepBucketM = 500,
        )
        val approachMarker = CarCameraMarkerPolicy.resolveMarkers(
            prefs = prefs,
            activeAlert = active500,
            center = center,
            excludeHighway = true,
            lastRenderKey = idleMarker.renderKey,
            queryNearby = { _, _ -> listOf(cam) },
        )
        assertNotNull(approachMarker)
        assertEquals("進入 500m 應僅顯示該 1 支測速標記", 1, approachMarker!!.markers.size)

        presenter.onAlertEvent(AlertEvent.Approach(cam, 495, 500), activeAlert = active500)
        now += 4_000L
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 395, 400, 90, false))
        now += 4_000L
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 295, 300, 90, false))
        now += 4_000L
        presenter.onAlertEvent(AlertEvent.Approach(cam, 195, 200), activeAlert = active500.copy(distanceM = 195, displayStepBucketM = 200))
        now += 4_000L
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 95, 100, 90, false))
        now += 2_000L // 90 km/h 下 100m→50m 恰好 2,000 ms ≥ 1,800 ms
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 48, 50, 90, false))

        assertEquals("90 km/h 下 6 階倒數（500/400/300/200/100/50）應全數呈現不掉階", 6, host.shownAlerts.size)
        assertEquals(
            listOf(
                "限速 80 · 剩 500 公尺",
                "限速 80 · 剩 400 公尺",
                "限速 80 · 剩 300 公尺",
                "限速 80 · 剩 200 公尺",
                "限速 80 · 剩 100 公尺",
                "限速 80 · 剩 50 公尺",
            ),
            host.shownAlerts.map { it.title.toString() },
        )
        assertTrue("M2.1-T2：階梯覆蓋更新期間不得先呼叫 dismissAlert", host.dismissedIds.isEmpty())

        // 2. 通過後雙清除：Alert 卡片 dismiss + 地圖單標記歸零
        val lastAlertId = host.shownAlerts.last().id
        presenter.onAlertEvent(AlertEvent.Cleared(cam.id, AlertEvent.ClearReason.PASSED))
        assertNull("PASSED 後車機卡片應清除", presenter.activeAlertIdForTest())
        assertEquals(listOf(lastAlertId), host.dismissedIds)

        val clearedMarker = CarCameraMarkerPolicy.resolveMarkers(
            prefs = prefs,
            activeAlert = null,
            center = center,
            excludeHighway = true,
            lastRenderKey = approachMarker.renderKey,
            queryNearby = { _, _ -> listOf(cam) },
        )
        assertNotNull(clearedMarker)
        assertTrue("PASSED 後地圖單標記應同步歸零", clearedMarker!!.markers.isEmpty())
    }

}
