package com.motonav.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.car.app.notification.CarAppExtender
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.motonav.app.MainActivity
import com.motonav.app.MotoNavApplication

/**
 * 導航／巡航前景服務（foregroundServiceType="location"）：
 * - 啟動前強制檢查定位權限並以 try/catch 保護 startForeground，Android 14+ 無權限時安全停止並回報狀態（B5）
 * - 使用 START_NOT_STICKY 且 null intent 直接停止，避免重啟殘留假「監控中」通知（M18）
 * - M2-T1：持有 PARTIAL_WAKE_LOCK（4 小時安全租期＋移動 ≥ 5 km/h 每 30 分鐘續期，停止／銷毀必釋放）
 * - M2-T1：鎖屏即時更新通知（僅存活時以 NotificationManager.notify 更新，附鎖屏「停止監控」一鍵按鈕）
 */
class TripForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var lastWakeLockRenewElapsedMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_FROM_NOTIFICATION) {
            releaseWakeLock()
            markStopped()
            runCatching {
                (application as? MotoNavApplication)?.appGraph?.stopTrip()
            }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }

        // M18：系統重啟傳入 null intent 時無對應定位管線在跑，直接停止不掛假通知
        if (intent == null || intent.action == ACTION_STOP) {
            releaseWakeLock()
            markStopped()
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }

        // B5：Android 14+ 啟動 location 型前景服務前必須具備定位權限
        if (!hasLocationPermission(this)) {
            releaseWakeLock()
            markStopped()
            notifyStartFailed("尚未授予定位權限，已安全停止前景定位服務")
            stopSelf()
            return START_NOT_STICKY
        }

        val title = intent.getStringExtra(EXTRA_TITLE) ?: "誤入騎圖 導航與測速監控中"
        val content = intent.getStringExtra(EXTRA_CONTENT) ?: "正在前景持續追蹤位置與測速照相提醒"
        val notification = buildTripNotification(this, title, content, isAlerting = false)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: SecurityException) {
            releaseWakeLock()
            markStopped()
            notifyStartFailed("系統拒絕啟動定位前景服務（缺少定位權限）")
            stopSelf()
            return START_NOT_STICKY
        } catch (e: Exception) {
            releaseWakeLock()
            markStopped()
            notifyStartFailed("前景服務啟動失敗：${e.message ?: e::class.java.simpleName}")
            stopSelf()
            return START_NOT_STICKY
        }

        isServiceRunning = true
        activeInstance = this
        acquireOrRenewWakeLock(force = true)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        markStopped()
        super.onDestroy()
    }

    private fun markStopped() {
        isServiceRunning = false
        if (activeInstance === this) {
            activeInstance = null
        }
    }

    @SuppressLint("WakelockTimeout")
    internal fun acquireOrRenewWakeLock(
        force: Boolean,
        speedKmh: Int = 0,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): Boolean {
        if (!force) {
            val shouldRenew = speedKmh >= WAKE_LOCK_RENEW_MIN_SPEED_KMH &&
                (nowElapsedMs - lastWakeLockRenewElapsedMs) >= WAKE_LOCK_RENEW_INTERVAL_MS
            if (!shouldRenew) return false
        }
        return runCatching {
            val wl = wakeLock ?: run {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                    setReferenceCounted(false)
                }.also { wakeLock = it }
            }
            wl.acquire(WAKE_LOCK_LEASE_MS)
            lastWakeLockRenewElapsedMs = nowElapsedMs
            true
        }.getOrDefault(false)
    }

    internal fun isWakeLockHeldForTest(): Boolean = wakeLock?.isHeld == true

    internal fun lastWakeLockRenewElapsedMsForTest(): Long = lastWakeLockRenewElapsedMs

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { wl -> if (wl.isHeld) wl.release() }
        }
        wakeLock = null
        lastWakeLockRenewElapsedMs = 0L
    }

    private fun notifyStartFailed(reason: String) {
        runCatching {
            (application as? MotoNavApplication)?.appGraph?.onForegroundServiceStartFailed(reason)
        }
    }

    companion object {
        const val CHANNEL_ID = "motonav_trip_channel"
        const val NOTIFICATION_ID = 73200
        const val ACTION_START = "com.motonav.app.action.START_TRIP_SERVICE"
        const val ACTION_STOP = "com.motonav.app.action.STOP_TRIP_SERVICE"
        const val ACTION_STOP_FROM_NOTIFICATION = "com.motonav.app.action.STOP_TRIP_FROM_NOTIFICATION"
        const val WAKE_LOCK_TAG = "MotoNav:TripSpeedCamLock"
        const val WAKE_LOCK_LEASE_MS: Long = 4 * 60 * 60 * 1000L
        const val WAKE_LOCK_RENEW_INTERVAL_MS: Long = 30 * 60 * 1000L
        private const val WAKE_LOCK_RENEW_MIN_SPEED_KMH: Int = 5
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_CONTENT = "extra_content"
        private const val REQ_CODE_OPEN_APP = 0
        private const val REQ_CODE_STOP_MONITOR = 1

        @Volatile
        private var isServiceRunning: Boolean = false

        @Volatile
        private var activeInstance: TripForegroundService? = null

        val isRunning: Boolean
            get() = isServiceRunning

        internal fun resetRunningStateForTest() {
            activeInstance?.releaseWakeLock()
            activeInstance = null
            isServiceRunning = false
        }

        fun hasLocationPermission(context: Context): Boolean {
            val fine = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            return fine || coarse
        }

        fun start(context: Context, title: String, content: String): Boolean {
            if (!hasLocationPermission(context)) {
                return false
            }
            val intent = Intent(context, TripForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_CONTENT, content)
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrDefault(false)
        }

        /**
         * M1：獨立於通知更新節流之外的 WakeLock 續期入口（車速 ≥ 5 km/h 且距上次續期 ≥ 30 分鐘），
         * 確保全程無測速點連續行駛超過 4 小時仍能穩定續期 PARTIAL_WAKE_LOCK。
         */
        fun renewWakeLockIfMoving(
            speedKmh: Int,
            nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        ): Boolean {
            if (!isServiceRunning) return false
            return activeInstance?.acquireOrRenewWakeLock(
                force = false,
                speedKmh = speedKmh,
                nowElapsedMs = nowElapsedMs,
            ) == true
        }

        /**
         * M2-T1：鎖屏即時更新前景通知（僅於前景服務存活時以 NotificationManager.notify 更新，
         * 絕不於背景重複呼叫 startForegroundService，避免 Android 12+ ForegroundServiceStartNotAllowedException）。
         */
        fun updateNotification(
            context: Context,
            title: String,
            content: String,
            isAlerting: Boolean = false,
            speedKmh: Int = 0,
        ): Boolean {
            if (!isServiceRunning) return false
            return runCatching {
                val appCtx = context.applicationContext
                ensureChannel(appCtx)
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(
                    NOTIFICATION_ID,
                    buildTripNotification(appCtx, title, content, isAlerting),
                )
                renewWakeLockIfMoving(speedKmh = speedKmh)
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            // m19：改用 stopService，避免 Android 12+ 在背景呼叫 startService 拋 IllegalStateException
            activeInstance?.releaseWakeLock()
            activeInstance = null
            isServiceRunning = false
            runCatching {
                context.stopService(Intent(context, TripForegroundService::class.java))
            }
        }

        internal fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "機車導航與測速提醒",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "於導航與巡航期間維持前景定位與鎖屏測速監控"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                nm.createNotificationChannel(channel)
            }
        }

        internal fun buildTripNotification(
            context: Context,
            title: String,
            content: String,
            isAlerting: Boolean = false,
        ): Notification {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openPendingIntent = PendingIntent.getActivity(
                context,
                REQ_CODE_OPEN_APP,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val stopIntent = Intent(context, TripForegroundService::class.java).apply {
                action = ACTION_STOP_FROM_NOTIFICATION
            }
            val stopPendingIntent = PendingIntent.getService(
                context,
                REQ_CODE_STOP_MONITOR,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle(title)
                .setContentText(content)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setPriority(if (isAlerting) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setContentIntent(openPendingIntent)
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "停止監控",
                    stopPendingIntent,
                )
                .extend(
                    CarAppExtender.Builder()
                        .setContentTitle(title)
                        .setContentText(content)
                        .build(),
                )
                .build()
        }
    }
}
