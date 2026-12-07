package com.motonav.app.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import com.motonav.app.di.AppGraph
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * M2-T1 鎖屏背景測速保活單元測試（Robolectric）：
 * - 啟動服務持有 PARTIAL_WAKE_LOCK，ACTION_STOP / onDestroy 後必釋放
 * - isRunning == false 時 updateNotification 安全略過不拋錯、不誤發幽靈通知
 * - 通知具備 VISIBILITY_PUBLIC 與鎖屏「停止監控」Action
 * - TripNotificationThrottler 狀態切換即時刷新、同狀態 1.5s 節流
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TripForegroundServiceWakeLockTest {

    @After
    fun tearDown() {
        TripForegroundService.resetRunningStateForTest()
    }

    @Test
    fun startWithLocationPermission_acquiresWakeLock_andReleasesOnActionStopAndDestroy() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val controller = Robolectric.buildService(TripForegroundService::class.java).create()
        val service = controller.get()

        val startIntent = Intent(app, TripForegroundService::class.java).apply {
            action = TripForegroundService.ACTION_START
        }
        service.onStartCommand(startIntent, 0, 1)

        assertTrue("前景服務啟動成功後 isRunning 應為 true", TripForegroundService.isRunning)
        assertTrue("前景服務啟動後應持有 PARTIAL_WAKE_LOCK", service.isWakeLockHeldForTest())

        // 執行中更新通知應成功且帶公開鎖屏可視性與「停止監控」按鈕
        val updated = TripForegroundService.updateNotification(
            context = app,
            title = "前方 400m 固定測速 · 限速 50",
            content = "目前 48 km/h · 中華路",
            isAlerting = true,
            speedKmh = 48,
        )
        assertTrue("服務執行中 updateNotification 應回傳 true", updated)

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val activeNotif = shadowOf(nm).getNotification(TripForegroundService.NOTIFICATION_ID)
        assertNotNull("通知應已張貼", activeNotif)
        assertEquals(Notification.VISIBILITY_PUBLIC, activeNotif.visibility)
        assertTrue(
            "鎖屏通知必須內建「停止監控」按鈕",
            activeNotif.actions?.any { it.title == "停止監控" } == true,
        )

        // ACTION_STOP 必須釋放 WakeLock 並標記停止
        val stopIntent = Intent(app, TripForegroundService::class.java).apply {
            action = TripForegroundService.ACTION_STOP
        }
        service.onStartCommand(stopIntent, 0, 2)
        assertFalse("ACTION_STOP 後 WakeLock 必須立即釋放", service.isWakeLockHeldForTest())
        assertFalse("ACTION_STOP 後 isRunning 應為 false", TripForegroundService.isRunning)

        // 重新啟動後以 onDestroy 銷毀，同樣必須釋放 WakeLock
        service.onStartCommand(startIntent, 0, 3)
        assertTrue(service.isWakeLockHeldForTest())
        controller.destroy()
        assertFalse("onDestroy 後 WakeLock 必須釋放", service.isWakeLockHeldForTest())
        assertFalse("onDestroy 後 isRunning 應為 false", TripForegroundService.isRunning)
    }

    @Test
    fun updateNotification_whenServiceNotRunning_returnsFalseWithoutPostingGhostNotification() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        TripForegroundService.resetRunningStateForTest()
        assertFalse(TripForegroundService.isRunning)

        val posted = TripForegroundService.updateNotification(
            context = app,
            title = "幽靈通知測試",
            content = "不應出現",
            isAlerting = true,
        )
        assertFalse("服務未啟動時 updateNotification 不得誤發通知", posted)

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNull(
            "服務未啟動時 NotificationManager 不應有通知",
            shadowOf(nm).getNotification(TripForegroundService.NOTIFICATION_ID),
        )
    }

    @Test
    fun notificationThrottler_updatesImmediatelyOnStateChange_andThrottlesSameStateBy1500ms() {
        val throttler = TripNotificationThrottler(throttleMs = 1_500L)
        val prefs = SpeedCamAlertPreferences()
        val cam = SpeedCamera(
            id = 1L,
            lat = DemoLocations.STATION_LAT,
            lng = DemoLocations.STATION_LNG,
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
            city = DemoLocations.CITY,
            district = DemoLocations.DISTRICT,
            address = "中華路一段",
            deptName = DemoLocations.POLICE_DEPT,
            branchName = DemoLocations.POLICE_BRANCH,
            rawDirection = "南向北",
        )

        // 1. 初始無警戒 -> 立即產出巡航文案
        val idle1 = throttler.evaluate(null, prefs, destinationName = null, nowMs = 1_000L)
        assertNotNull(idle1)
        assertEquals("誤入騎圖 巡航測速保護中", idle1!!.title)
        assertEquals("鎖屏背景監控中 · 前方無測速點", idle1.content)

        // 持續無警戒 -> 不重複刷通知
        assertNull(throttler.evaluate(null, prefs, destinationName = null, nowMs = 5_000L))

        // 2. 進入 500m 接近 -> 狀態切換立即更新
        val approaching = ActiveCameraAlert(
            camera = cam,
            distanceM = 480,
            distanceBucketM = 500,
            isOverspeed = false,
            currentSpeedKmh = 46,
            phase = CameraTrackPhase.WARNED_500,
            displayStepBucketM = 500,
        )
        val p1 = throttler.evaluate(approaching, prefs, destinationName = null, nowMs = 6_000L)
        assertNotNull(p1)
        assertTrue(p1!!.title.contains("前方 480m 固定測速"))
        assertTrue(p1.isAlerting)

        // 3. 同階梯 800ms 內微調距離 -> 節流略過
        assertNull(
            throttler.evaluate(approaching.copy(distanceM = 465), prefs, destinationName = null, nowMs = 6_800L),
        )

        // 4. 同階梯超過 1,500ms -> 放行更新
        val p2 = throttler.evaluate(approaching.copy(distanceM = 440), prefs, destinationName = null, nowMs = 7_600L)
        assertNotNull(p2)
        assertTrue(p2!!.title.contains("440m"))

        // 5. 僅過 300ms 進入超速 -> 狀態變化無視節流立即更新紅字超速文案
        val overspeed = approaching.copy(distanceM = 280, isOverspeed = true, currentSpeedKmh = 68, displayStepBucketM = 300)
        val p3 = throttler.evaluate(overspeed, prefs, destinationName = null, nowMs = 7_900L)
        assertNotNull(p3)
        assertTrue(p3!!.title.contains("超速！限速 50（目前 68 km/h）"))
        assertTrue(p3.content.contains("剩 280m"))

        // 6. OVERSPEED_ONLY 且未超速 -> 視同無警戒
        val overspeedOnlyPrefs = prefs.copy(triggerMode = AlertTriggerMode.OVERSPEED_ONLY)
        val p4 = throttler.evaluate(approaching, overspeedOnlyPrefs, destinationName = null, nowMs = 8_000L)
        assertNotNull(p4)
        assertFalse(p4!!.isAlerting)

        // 7. 同相機速限 50 -> 80，超速狀態與倒數級距皆相同且仍在 1,500ms 節流視窗內 -> 立即刷新
        val normal50 = approaching.copy(distanceM = 280, isOverspeed = false, currentSpeedKmh = 45, displayStepBucketM = 300)
        val p5 = throttler.evaluate(normal50, prefs, destinationName = null, nowMs = 10_000L)
        assertNotNull(p5)
        assertTrue(p5!!.title.contains("限速 50"))

        val normal80 = normal50.copy(camera = cam.copy(speedLimitKmh = 80))
        val p6 = throttler.evaluate(normal80, prefs, destinationName = null, nowMs = 10_300L)
        assertNotNull("同相機速限變更即使在 1.5s 節流窗內、超速狀態與倒數級距不變仍須立即刷新", p6)
        assertTrue(p6!!.title.contains("限速 80"))
        assertFalse(p6.title.contains("限速 50"))

        // 刷新後若同狀態無變更仍在 1.5s 內 -> 維持節流
        assertNull(throttler.evaluate(normal80.copy(distanceM = 275), prefs, destinationName = null, nowMs = 10_600L))

        // 8. 持續超速狀態下同相機速限 50 -> 80（超速狀態維持 true、倒數級距相同）-> 1.5s 內亦立即刷新
        val over50 = approaching.copy(distanceM = 260, isOverspeed = true, currentSpeedKmh = 95, displayStepBucketM = 300)
        val p7 = throttler.evaluate(over50, prefs, destinationName = null, nowMs = 12_500L)
        assertNotNull(p7)
        assertTrue(p7!!.title.contains("超速！限速 50"))

        val over80 = over50.copy(camera = cam.copy(speedLimitKmh = 80))
        val p8 = throttler.evaluate(over80, prefs, destinationName = null, nowMs = 12_800L)
        assertNotNull("持續超速下同相機速限變更亦須立即刷新通知", p8)
        assertTrue(p8!!.title.contains("超速！限速 80"))
    }

    @Test
    fun m1_renewWakeLockIfMoving_withoutNotificationUpdate_renewsAfter30Minutes() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val controller = Robolectric.buildService(TripForegroundService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(app, TripForegroundService::class.java).apply { action = TripForegroundService.ACTION_START },
            0,
            1,
        )
        val initialRenewMs = service.lastWakeLockRenewElapsedMsForTest()
        assertTrue(service.isWakeLockHeldForTest())

        // 1. 未滿 30 分鐘即使高速也不續期
        val tooEarly = TripForegroundService.renewWakeLockIfMoving(
            speedKmh = 60,
            nowElapsedMs = initialRenewMs + TripForegroundService.WAKE_LOCK_RENEW_INTERVAL_MS - 1_000L,
        )
        assertFalse("未滿 30 分鐘不應續期 WakeLock", tooEarly)
        assertEquals(initialRenewMs, service.lastWakeLockRenewElapsedMsForTest())

        // 2. 滿 30 分鐘但車速 < 5 km/h（靜止）不續期
        val tooSlow = TripForegroundService.renewWakeLockIfMoving(
            speedKmh = 4,
            nowElapsedMs = initialRenewMs + TripForegroundService.WAKE_LOCK_RENEW_INTERVAL_MS + 60_000L,
        )
        assertFalse("車速低於 5 km/h 不應續期 WakeLock", tooSlow)
        assertEquals(initialRenewMs, service.lastWakeLockRenewElapsedMsForTest())

        // 3. 完全未呼叫 updateNotification，滿 30 分鐘且移動中 -> 正常獨立續期
        val targetElapsed = initialRenewMs + TripForegroundService.WAKE_LOCK_RENEW_INTERVAL_MS
        val renewed = TripForegroundService.renewWakeLockIfMoving(
            speedKmh = 55,
            nowElapsedMs = targetElapsed,
        )
        assertTrue("無通知更新時滿 30 分鐘且行駛中應正常觸發續期", renewed)
        assertEquals(targetElapsed, service.lastWakeLockRenewElapsedMsForTest())
        assertTrue(service.isWakeLockHeldForTest())

        controller.destroy()
        assertFalse(TripForegroundService.renewWakeLockIfMoving(speedKmh = 55, nowElapsedMs = targetElapsed + 3_600_000L))
    }

    @Test
    fun m1_processLocationFix_whenNoSpeedCameraAndNoNotificationUpdate_stillRenewsWakeLock(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val graph = AppGraph(app)
        assertTrue(graph.startCruiseTrip().isSuccess)

        // 模擬系統收到 startForegroundService 後啟動 TripForegroundService
        val controller = Robolectric.buildService(TripForegroundService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(app, TripForegroundService::class.java).apply { action = TripForegroundService.ACTION_START },
            0,
            1,
        )
        val initialRenewMs = service.lastWakeLockRenewElapsedMsForTest()

        // 第一筆真實定位（無測速點）：觸發初次通知文案
        val fix1 = GeoFix(
            point = GeoPoint(23.5000, 120.5000),
            bearingDeg = 0f,
            speedMps = 15f, // 54 km/h
            accuracyM = 5f,
            timeMs = System.currentTimeMillis(),
        )
        graph.processLocationFix(fix1, simulated = false)
        assertEquals("未滿 30 分鐘不應續期", initialRenewMs, service.lastWakeLockRenewElapsedMsForTest())

        // 推進系統時鐘 31 分鐘後送出第二筆無測速點真實定位（此時 notificationThrottler 回傳 null，無通知更新）
        ShadowSystemClock.advanceBy(Duration.ofMinutes(31))
        val fix2 = fix1.copy(
            point = GeoPoint(23.5050, 120.5000),
            timeMs = System.currentTimeMillis() + 31 * 60 * 1000L,
        )
        graph.processLocationFix(fix2, simulated = false)

        assertTrue(
            "全程無測速點且通知未刷新時，AppGraph.processLocationFix 仍必須在 30 分鐘後獨立續期 WakeLock",
            service.lastWakeLockRenewElapsedMsForTest() >= initialRenewMs + TripForegroundService.WAKE_LOCK_RENEW_INTERVAL_MS,
        )
        assertTrue(service.isWakeLockHeldForTest())

        graph.stopTrip()
        controller.destroy()
    }
}
