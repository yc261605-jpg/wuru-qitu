package com.motonav.app.service

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * B5（無定位權限不啟動 location 前景服務且不閃退）與 M18（START_NOT_STICKY 與 null intent 安全停止）驗證。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TripForegroundServicePermissionTest {

    @Test
    fun b5_withoutLocationPermission_startReturnsFalseAndServiceStopsSafely() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertFalse("預設測試環境無定位權限", TripForegroundService.hasLocationPermission(ctx))

        val started = TripForegroundService.start(ctx, "測試", "測試內容")
        assertFalse("無定位權限時不可啟動前景定位服務", started)

        val controller = Robolectric.buildService(TripForegroundService::class.java).create()
        val service = controller.get()
        val intent = Intent(ctx, TripForegroundService::class.java).apply {
            action = "com.motonav.app.action.START_TRIP_SERVICE"
        }
        val mode = service.onStartCommand(intent, 0, 1)
        assertEquals("無權限啟動時應回傳 START_NOT_STICKY 並安全停止而不拋 SecurityException", Service.START_NOT_STICKY, mode)
    }

    @Test
    fun m18_nullIntentOnSystemRestart_returnsStartNotStickyWithoutGhostNotification() {
        val controller = Robolectric.buildService(TripForegroundService::class.java).create()
        val service = controller.get()
        val mode = service.onStartCommand(null, 0, 1)
        assertEquals("null intent 重啟時應直接停止並回傳 START_NOT_STICKY", Service.START_NOT_STICKY, mode)
    }
}
