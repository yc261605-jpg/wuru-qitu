package com.motonav.app.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.data.db.SpeedCameraEntity
import com.motonav.app.core.data.speedcam.GridSpec
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.SpeedCamera
import com.motonav.app.core.navapi.toCameraMarker
import com.motonav.app.feature.speedcam.GeoMath
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.di.AppGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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

/**
 * M2-T1 / M2-T3 QA 邊界驗收測試（Robolectric）：
 * - 鎖屏通知「停止監控」（ACTION_STOP_FROM_NOTIFICATION）立即釋放 WakeLock 並停止服務
 * - WakeLock 非強制續期遵守「速度 ≥ 5 km/h 且距上次續期 ≥ 30 分鐘」門檻
 * - 模擬演練座標不污染 AppGraph.realLatestFix（確保 Places locationBias 絕不送出模擬座標）
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TripForegroundServiceQaBoundaryTest {

    @After
    fun tearDown() {
        TripForegroundService.resetRunningStateForTest()
    }

    @Test
    fun actionStopFromNotification_releasesWakeLockAndStopsService() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val controller = Robolectric.buildService(TripForegroundService::class.java).create()
        val service = controller.get()

        service.onStartCommand(
            Intent(app, TripForegroundService::class.java).apply { action = TripForegroundService.ACTION_START },
            0,
            1,
        )
        assertTrue(TripForegroundService.isRunning)
        assertTrue(service.isWakeLockHeldForTest())

        // 點擊鎖屏通知「停止監控」按鈕
        service.onStartCommand(
            Intent(app, TripForegroundService::class.java).apply {
                action = TripForegroundService.ACTION_STOP_FROM_NOTIFICATION
            },
            0,
            2,
        )
        assertFalse("ACTION_STOP_FROM_NOTIFICATION 後 WakeLock 必須釋放", service.isWakeLockHeldForTest())
        assertFalse("ACTION_STOP_FROM_NOTIFICATION 後 isRunning 必須為 false", TripForegroundService.isRunning)
        controller.destroy()
    }

    @Test
    fun acquireOrRenewWakeLock_respectsSpeedAnd30MinIntervalThreshold() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val controller = Robolectric.buildService(TripForegroundService::class.java).create()
        val service = controller.get()

        // 首次強制取得（t = 1,000 ms）
        service.acquireOrRenewWakeLock(force = true, speedKmh = 0, nowElapsedMs = 1_000L)
        assertTrue(service.isWakeLockHeldForTest())

        // 靜止（4 km/h < 5）即使過 40 分鐘也不續期；移動中（≥ 5 km/h）滿 30 分鐘才續期（仍保持持有且不拋錯）
        service.acquireOrRenewWakeLock(
            force = false,
            speedKmh = 4,
            nowElapsedMs = 1_000L + TripForegroundService.WAKE_LOCK_RENEW_INTERVAL_MS + 600_000L,
        )
        assertTrue(service.isWakeLockHeldForTest())

        service.acquireOrRenewWakeLock(
            force = false,
            speedKmh = 5,
            nowElapsedMs = 1_000L + TripForegroundService.WAKE_LOCK_RENEW_INTERVAL_MS,
        )
        assertTrue(service.isWakeLockHeldForTest())
        controller.destroy()
        assertFalse(service.isWakeLockHeldForTest())
    }

    @Test
    fun simulatedFix_neverPollutesRealLatestFixUsedByPlacesLocationBias() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val graph = AppGraph(app)
        assertNull(graph.realLatestFix.value)

        // 送入模擬演練座標 -> latestFix 會更新供 HUD 顯示，但 realLatestFix 必須維持 null
        val simFix = GeoFix(
            point = DemoLocations.STATION_POINT,
            bearingDeg = 0f,
            speedMps = 15f,
            accuracyM = 5f,
            timeMs = System.currentTimeMillis(),
        )
        graph.processLocationFix(simFix, simulated = true)
        assertNotNull("模擬座標應更新 HUD latestFix", graph.latestFix.value)
        assertNull("模擬座標絕不可寫入 realLatestFix（避免污染 Places locationBias）", graph.realLatestFix.value)

        // 送入真實座標 -> realLatestFix 才更新
        val realPoint = GeoPoint(25.0330, 121.5654)
        val realFix = GeoFix(
            point = realPoint,
            bearingDeg = 90f,
            speedMps = 10f,
            accuracyM = 6f,
            timeMs = System.currentTimeMillis() + 1_000L,
        )
        graph.processLocationFix(realFix, simulated = false)
        assertEquals(realPoint, graph.realLatestFix.value?.point)
    }

    @Test
    fun correctedCameraLimitPublishesNewAlertAndMarkerWithoutAnotherFix() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val graph = AppGraph(app)
        val point = DemoLocations.STATION_POINT
        val cell = GridSpec.cellOf(point.lat, point.lng)
        val camera = SpeedCamera(
            id = 42L, lat = point.lat, lng = point.lng, gridLat = cell.gridLat, gridLng = cell.gridLng,
            directionMode = DirectionMode.ALL, primaryBearing = null, secondaryBearing = null,
            dirConfidence = DirectionConfidence.HIGH, speedLimitKmh = 50, isHighway = false,
            isSectionSpeed = false, isRedLightCombo = false, city = "", district = "", address = "測試路段",
            deptName = "", branchName = "", rawDirection = "",
        )
        val dao = graph.database.speedCameraDao()
        try {
            dao.replaceAll(listOf(SpeedCameraEntity.fromModel(camera)))
            val fix = GeoFix(
                point = GeoMath.destinationPoint(point, 180.0, 250.0),
                bearingDeg = 0f, speedMps = 18f, accuracyM = 5f, timeMs = 1_000L,
            )
            graph.processLocationFix(fix, simulated = true)
            val lastFix = fix.copy(timeMs = 2_000L)
            val before = requireNotNull(graph.processLocationFix(lastFix, simulated = true).activeAlert)
            assertTrue(before.isOverspeed)
            val version = graph.cameraDataVersion.value

            val corrected = camera.copy(speedLimitKmh = 80)
            dao.replaceAll(listOf(SpeedCameraEntity.fromModel(corrected)))
            graph.cameraRepository.invalidateCache()
            graph.onCameraDataReplaced(setOf(camera.id))
            val after = requireNotNull(graph.activeCameraAlert.value)
            assertEquals(lastFix, graph.latestFix.value)
            assertEquals(version + 1, graph.cameraDataVersion.value)
            assertEquals(before.copy(camera = corrected, isOverspeed = false), after)
            assertEquals(80, after.toCameraMarker().limitKmh)

            val next = graph.processLocationFix(lastFix.copy(timeMs = 3_000L), simulated = true)
            assertTrue(next.events.none { it is AlertEvent.Approach })
            assertEquals(after.phase, next.activeAlert?.phase)
        } finally {
            graph.database.close()
        }
    }

    @Test
    fun correctedCameraLimitRefreshesLockscreenNotificationWithinThrottleWithoutReplayOrAnotherFix() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val graph = AppGraph(app)
        val controller = Robolectric.buildService(TripForegroundService::class.java).create()
        val service = controller.get()
        val point = DemoLocations.STATION_POINT
        val cell = GridSpec.cellOf(point.lat, point.lng)
        val camera = SpeedCamera(
            id = 42L, lat = point.lat, lng = point.lng, gridLat = cell.gridLat, gridLng = cell.gridLng,
            directionMode = DirectionMode.ALL, primaryBearing = null, secondaryBearing = null,
            dirConfidence = DirectionConfidence.HIGH, speedLimitKmh = 50, isHighway = false,
            isSectionSpeed = false, isRedLightCombo = false, city = "", district = "", address = "測試路段",
            deptName = "", branchName = "", rawDirection = "",
        )
        val dao = graph.database.speedCameraDao()
        val emittedEvents = mutableListOf<AlertEvent>()
        val collectJob = launch(Dispatchers.Unconfined) {
            graph.alertEvents.collect { emittedEvents.add(it) }
        }
        try {
            dao.replaceAll(listOf(SpeedCameraEntity.fromModel(camera)))
            assertTrue(graph.startCruiseTrip().isSuccess)
            service.onStartCommand(
                Intent(app, TripForegroundService::class.java).apply { action = TripForegroundService.ACTION_START },
                0,
                1,
            )

            // 40 km/h 接近限速 50 相機：改為 80 後超速狀態皆為 false、倒數級距皆相同
            val fix = GeoFix(
                point = GeoMath.destinationPoint(point, 180.0, 250.0),
                bearingDeg = 0f, speedMps = 40f / 3.6f, accuracyM = 5f, timeMs = 1_000L,
            )
            val before = requireNotNull(graph.processLocationFix(fix, simulated = false).activeAlert)
            assertFalse(before.isOverspeed)
            val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val titleBefore = shadowOf(nm).getNotification(TripForegroundService.NOTIFICATION_ID)
                ?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            assertNotNull(titleBefore)
            assertTrue("更新前通知應顯示限速 50，實際：$titleBefore", titleBefore!!.contains("限速 50"))

            val eventsBeforeReplace = emittedEvents.size

            // 1.5s 節流視窗內直接更新同相機速限 50 -> 80，且不再送入任何後續定位
            val corrected = camera.copy(speedLimitKmh = 80)
            dao.replaceAll(listOf(SpeedCameraEntity.fromModel(corrected)))
            graph.cameraRepository.invalidateCache()
            graph.onCameraDataReplaced(setOf(camera.id))

            val after = requireNotNull(graph.activeCameraAlert.value)
            assertEquals(80, after.camera.speedLimitKmh)
            assertEquals(before.isOverspeed, after.isOverspeed)
            assertEquals(before.displayStepBucketM, after.displayStepBucketM)
            assertEquals(fix, graph.latestFix.value)

            val titleAfter = shadowOf(nm).getNotification(TripForegroundService.NOTIFICATION_ID)
                ?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            assertNotNull(titleAfter)
            assertTrue("未送後續定位且在 1.5s 節流內也應立即刷新為限速 80，實際：$titleAfter", titleAfter!!.contains("限速 80"))
            assertFalse("刷新後通知不應殘留舊限速 50，實際：$titleAfter", titleAfter.contains("限速 50"))
            assertEquals(
                "同相機速限更正且超速狀態未變時，不應重播或補發任何 AlertEvent",
                eventsBeforeReplace,
                emittedEvents.size,
            )
        } finally {
            collectJob.cancel()
            graph.stopTrip()
            controller.destroy()
            graph.database.close()
        }
    }

}
