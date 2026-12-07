package com.motonav.app.car

import androidx.car.app.model.Alert
import androidx.car.app.model.CarColor
import androidx.car.app.model.ForegroundCarColorSpan
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import com.motonav.app.feature.speedcam.SpeedCamMarkerRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * T3 車機端神盾標記與 Alert 階梯倒數單元測試（透過 Robolectric 驗證真實 Bitmap 與 Car App 1.7.0 Alert）：
 * - SpeedCamMarkerRenderer：40/44/48 dp 地圖標記、三類徽章、LruCache、64 dp 車機圖示與 192 px 上限
 * - CarAlertPresenter：遞增 alertId、2.5s 防閃爍節流、超速無視節流立即覆蓋、無 tint 彩色圖示、
 *   ForegroundCarColorSpan(CarColor.RED)、AlertCallback 狀態同步、OVERSPEED_ONLY 模式與 PASSED 立即關閉
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarAlertPresenterAndMarkerTest {

    private class FakeCarAlertHost(
        override var carAppApiLevel: Int = 7,
        override var isDarkMode: Boolean = false,
    ) : CarAlertHost {
        val shownAlerts = mutableListOf<Alert>()
        val dismissedIds = mutableListOf<Int>()
        val fallbackToasts = mutableListOf<String>()

        override fun showAlert(alert: Alert) {
            shownAlerts.add(alert)
        }

        override fun dismissAlert(alertId: Int) {
            dismissedIds.add(alertId)
        }

        override fun showFallbackToast(message: String) {
            fallbackToasts.add(message)
        }
    }

    private fun makeCamera(
        id: Long = 50L,
        limitKmh: Int = 50,
        isSectionSpeed: Boolean = false,
        isRedLightCombo: Boolean = false,
    ): SpeedCamera = SpeedCamera(
        id = id,
        lat = DemoLocations.STATION_LAT,
        lng = DemoLocations.STATION_LNG,
        gridLat = 2742,
        gridLng = 12334,
        directionMode = DirectionMode.SINGLE,
        primaryBearing = 0f,
        secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH,
        speedLimitKmh = limitKmh,
        isHighway = false,
        isSectionSpeed = isSectionSpeed,
        isRedLightCombo = isRedLightCombo,
        city = DemoLocations.CITY,
        district = DemoLocations.DISTRICT,
        address = "中華路與永貞路口一段超長測試路名範例",
        deptName = DemoLocations.POLICE_DEPT,
        branchName = DemoLocations.POLICE_BRANCH,
        rawDirection = "南向北",
    )

    @Test
    fun markerRenderer_rendersAllThreeTypesSizesAndCapped64dpCarAlertIcon() {
        val renderer2x = SpeedCamMarkerRenderer(density = 2.0f)

        val normalFixed = renderer2x.render(50, darkMode = false, alerting = false, overspeed = false, cameraType = CameraType.FIXED_SPEED)
        val alertRedLight = renderer2x.render(50, darkMode = true, alerting = true, overspeed = false, cameraType = CameraType.RED_LIGHT)
        val overspeedSection = renderer2x.render(70, darkMode = false, alerting = true, overspeed = true, cameraType = CameraType.SECTION_SPEED)

        assertEquals(80, normalFixed.width) // 40dp * 2
        assertEquals(88, alertRedLight.width) // 44dp * 2
        assertEquals(96, overspeedSection.width) // 48dp * 2

        // LruCache 命中應回傳同一個 Bitmap 實例
        val cached = renderer2x.render(50, darkMode = false, alerting = false, overspeed = false, cameraType = CameraType.FIXED_SPEED)
        assertSame(normalFixed, cached)

        // 64dp 車機 Alert 圖示：2x -> 128px；4x -> 上限鎖死 192px 避免 IPC 過大
        val carIcon2x = renderer2x.renderCarAlertIcon(60, CameraType.RED_LIGHT, darkMode = false, overspeed = false)
        assertEquals(128, carIcon2x.width)
        assertEquals(128, carIcon2x.height)

        val renderer4x = SpeedCamMarkerRenderer(density = 4.0f)
        val carIcon4x = renderer4x.renderCarAlertIcon(60, CameraType.SECTION_SPEED, darkMode = true, overspeed = true)
        assertEquals("高密度裝置 64dp 車機圖示上限必須為 192px", 192, carIcon4x.width)
        assertEquals(192, carIcon4x.height)
    }

    @Test
    fun carAlertPresenter_incrementalAlertIds_2500msThrottle_overspeedImmediateOverrideAndDismiss() {
        val host = FakeCarAlertHost(carAppApiLevel = 7, isDarkMode = false)
        val renderer = SpeedCamMarkerRenderer(density = 2.0f)
        var now = 10_000L
        val presenter = CarAlertPresenter(
            host = host,
            markerRenderer = renderer,
            preferencesProvider = { SpeedCamAlertPreferences() },
            nowProvider = { now },
        )

        val cam = makeCamera(id = 55L, limitKmh = 50, isRedLightCombo = true)
        val activeNormal = ActiveCameraAlert(
            camera = cam,
            distanceM = 480,
            distanceBucketM = 500,
            isOverspeed = false,
            currentSpeedKmh = 46,
            phase = CameraTrackPhase.WARNED_500,
            progressFraction = 0.04f,
            displayStepBucketM = 500,
        )

        // 1. 500m Approach -> 立即顯示，alertId = 73201，主標含速限與剩餘公尺，圖示無 tint
        presenter.onAlertEvent(AlertEvent.Approach(cam, 480, 500), activeAlert = activeNormal)
        assertEquals(1, host.shownAlerts.size)
        val firstAlert = host.shownAlerts[0]
        assertEquals(73201, firstAlert.id)
        assertEquals(CarAlertPresenter.ALERT_DURATION_MS, firstAlert.durationMillis)
        assertEquals("限速 50 · 剩 500 公尺", firstAlert.title.toString())
        assertTrue(firstAlert.subtitle.toString().startsWith("闖紅燈測速"))
        assertTrue(firstAlert.subtitle.toString().contains("目前 46 km/h"))
        assertNotNull(firstAlert.icon)
        assertNull("彩色神盾 Bitmap CarIcon 不可套 tint", firstAlert.icon!!.tint)

        // 2. 1,000ms 後（< 1,800ms）收到 400m ApproachingProgress -> 節流略過
        now += 1_000L
        presenter.onAlertEvent(
            AlertEvent.ApproachingProgress(cam, 390, stepBucketM = 400, currentSpeedKmh = 48, isOverspeed = false),
        )
        assertEquals("未滿 1.8s 的階梯更新應被節流略過", 1, host.shownAlerts.size)

        // 3. 再過 900ms（總計 1,900ms ≥ 1,800ms）收到 100m ApproachingProgress -> 遞增新 alertId = 73202，且不應先 dismiss 舊卡
        now += 900L
        presenter.onAlertEvent(
            AlertEvent.ApproachingProgress(cam, 95, stepBucketM = 100, currentSpeedKmh = 49, isOverspeed = false),
        )
        assertEquals(2, host.shownAlerts.size)
        assertEquals(73202, host.shownAlerts[1].id)
        assertEquals("限速 50 · 剩 100 公尺", host.shownAlerts[1].title.toString())
        assertTrue("M2.1-T2：換新 alertId 覆蓋前不得先呼 dismissAlert(prevId)", host.dismissedIds.isEmpty())

        // 4. 僅過 400ms（< 1,800ms）進入超速 -> 無視節流立即覆蓋，alertId = 73203 + ForegroundCarColorSpan(RED)
        now += 400L
        presenter.onAlertEvent(AlertEvent.Overspeed(cam, 85, currentSpeedKmh = 68, speedLimitKmh = 50))
        assertEquals("超速事件必須無視 1.8s 節流立即覆蓋", 3, host.shownAlerts.size)
        val overspeedAlert = host.shownAlerts[2]
        assertEquals(73203, overspeedAlert.id)
        assertEquals("超速！限速 50 · 剩 85m", overspeedAlert.title.toString())
        assertTrue("覆蓋顯示超速紅卡時不得先呼 dismissAlert", host.dismissedIds.isEmpty())
        assertTrue(
            "超速標題應含紅色 ForegroundCarColorSpan",
            overspeedAlert.title.spans.any { (it.carSpan as? ForegroundCarColorSpan)?.color == CarColor.RED },
        )
        assertTrue(
            "超速副標目前車速應含紅色 ForegroundCarColorSpan",
            overspeedAlert.subtitle!!.spans.any { (it.carSpan as? ForegroundCarColorSpan)?.color == CarColor.RED },
        )
        assertNull("超速態彩色 Bitmap CarIcon 不可套 tint", overspeedAlert.icon!!.tint)

        // 5. 降速解除超速但仍在接近中 -> 切回一般接近態卡片（alertId = 73204），不先呼 dismissAlert
        now += 500L
        presenter.onAlertEvent(
            AlertEvent.OverspeedCleared(cam.id),
            activeAlert = activeNormal.copy(distanceM = 60, displayStepBucketM = 50, currentSpeedKmh = 44),
        )
        assertEquals(4, host.shownAlerts.size)
        assertEquals(73204, host.shownAlerts[3].id)
        assertEquals("限速 50 · 剩 50 公尺", host.shownAlerts[3].title.toString())
        assertTrue("切換回一般卡片覆蓋前不得先呼 dismissAlert", host.dismissedIds.isEmpty())

        // 6. 安全通過 Cleared(PASSED) -> 真正清除時才呼叫 dismissAlert(73204)
        presenter.onAlertEvent(AlertEvent.Cleared(cam.id, AlertEvent.ClearReason.PASSED))
        assertEquals(listOf(73204), host.dismissedIds)
        assertNull(presenter.activeAlertIdForTest())
    }

    @Test
    fun carAlertPresenter_80kmhSixStepCountdown_doesNotDrop50mBucketUnder1800msThrottle() {
        val host = FakeCarAlertHost(carAppApiLevel = 7)
        val renderer = SpeedCamMarkerRenderer(density = 2.0f)
        var now = 20_000L
        val presenter = CarAlertPresenter(
            host = host,
            markerRenderer = renderer,
            nowProvider = { now },
        )
        val cam = makeCamera(id = 88L, limitKmh = 70)

        // 模擬時速 80 km/h (22.2 m/s)：每 100m 耗時 4,500 ms，最後 100m→50m 耗時 2,250 ms (> 1,800 ms)
        presenter.onAlertEvent(AlertEvent.Approach(cam, 495, 500))
        now += 4_500L
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 395, 400, 80, false))
        now += 4_500L
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 295, 300, 80, false))
        now += 4_500L
        presenter.onAlertEvent(AlertEvent.Approach(cam, 195, 200))
        now += 4_500L
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 95, 100, 80, false))
        now += 2_250L
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 48, 50, 80, false))

        assertEquals("80 km/h 下 6 階倒數（500→400→300→200→100→50m）應全部呈現不掉階", 6, host.shownAlerts.size)
        assertEquals("限速 70 · 剩 50 公尺", host.shownAlerts.last().title.toString())
        assertTrue("覆蓋過程不應呼叫 dismissAlert", host.dismissedIds.isEmpty())
    }

    @Test
    fun m4_highSpeed110kmh_100To50mStepDoesNotDrop_whileSub600msStillDebounced() {
        val host = FakeCarAlertHost(carAppApiLevel = 7)
        val renderer = SpeedCamMarkerRenderer(density = 2.0f)
        var now = 30_000L
        val presenter = CarAlertPresenter(
            host = host,
            markerRenderer = renderer,
            nowProvider = { now },
        )
        val cam = makeCamera(id = 110L, limitKmh = 90)

        // 時速 110 km/h (30.56 m/s)：100m 顯示後經過 1,636ms (< 1,800ms 但 ≥ 600ms) 進入 50m 最後一階
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 98, 100, 110, isOverspeed = false))
        assertEquals(1, host.shownAlerts.size)
        assertEquals("限速 90 · 剩 100 公尺", host.shownAlerts.last().title.toString())

        // 若僅過 400ms (< 600ms 防閃爍門檻)，仍應防抖攔截
        now += 400L
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 50, 50, 110, isOverspeed = false))
        assertEquals("未滿 600ms 防閃爍保護不應觸發 50m 更新", 1, host.shownAlerts.size)

        // 總間隔達 1,636ms（110 km/h 行駛 50m 的真實時間，仍小於 1,800ms 一般節流）-> 50m 關鍵階必須放行
        now += 1_236L
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 48, 50, 110, isOverspeed = false))
        assertEquals("高速 110 km/h 下 100→50m 不可因 1.8s 節流掉階", 2, host.shownAlerts.size)
        assertEquals("限速 90 · 剩 50 公尺", host.shownAlerts.last().title.toString())
    }

    @Test
    fun carAlertPresenter_overspeedOnlyMode_andAlertCallbackSync() {
        val host = FakeCarAlertHost(carAppApiLevel = 7)
        val renderer = SpeedCamMarkerRenderer(density = 2.0f)
        val presenter = CarAlertPresenter(
            host = host,
            markerRenderer = renderer,
            preferencesProvider = { SpeedCamAlertPreferences(triggerMode = AlertTriggerMode.OVERSPEED_ONLY) },
            nowProvider = { 50_000L },
        )

        val cam = makeCamera(id = 66L, limitKmh = 60, isSectionSpeed = true)

        // OVERSPEED_ONLY 抑制一般接近卡片
        presenter.onAlertEvent(AlertEvent.Approach(cam, 450, 500))
        presenter.onAlertEvent(AlertEvent.ApproachingProgress(cam, 280, 300, 55, isOverspeed = false))
        assertTrue("OVERSPEED_ONLY 不應顯示一般接近卡片", host.shownAlerts.isEmpty())

        // 超速時立即顯示超速紅卡
        presenter.onAlertEvent(AlertEvent.Overspeed(cam, 240, 74, 60))
        assertEquals(1, host.shownAlerts.size)
        val shown = host.shownAlerts.first()
        assertEquals(73201, presenter.activeAlertIdForTest())

        // 驗證 AlertCallback 同步（模擬車機自動關閉卡片）
        assertNotNull(shown.callbackDelegate)
        shown.callbackDelegate!!.sendDismiss(
            object : androidx.car.app.OnDoneCallback {
                override fun onSuccess(response: androidx.car.app.serialization.Bundleable?) = Unit
                override fun onFailure(response: androidx.car.app.serialization.Bundleable) = Unit
            },
        )
        assertNull("AlertCallback.onDismiss 後 currentAlertId 應同步清空", presenter.activeAlertIdForTest())
    }
}
