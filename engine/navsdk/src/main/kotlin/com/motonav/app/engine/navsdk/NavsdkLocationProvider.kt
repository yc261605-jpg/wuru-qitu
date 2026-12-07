package com.motonav.app.engine.navsdk

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.pm.PackageManager
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.Granularity
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.libraries.navigation.NavigationApi
import com.google.android.libraries.navigation.RoadSnappedLocationProvider
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.navapi.LocationProvider
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 主案定位提供者（M15）：
 * - 單一有效來源：優先採用 RoadSnappedLocationProvider 的道路吸附位置；
 *   僅在超過 SNAPPED_FALLBACK_TIMEOUT_MS 無貼路更新時，才以 raw 或 Fused 作為備援，避免雙點交錯污染比對器。
 * - 不使用 replay=1 避免重啟行程時吃到過時舊點，並過濾過舊時間戳。
 */
class NavsdkLocationProvider(
    private val application: Application,
) : LocationProvider {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val fusedClient = LocationServices.getFusedLocationProviderClient(application)
    private val _fixes = MutableSharedFlow<GeoFix>(replay = 0, extraBufferCapacity = 16)
    override val fixes: Flow<GeoFix> = _fixes.asSharedFlow()

    private var roadSnappedProvider: RoadSnappedLocationProvider? = null
    private var started = false
    private var fusedFallbackActive = false
    private var lastEmittedLocationTimeMs: Long = 0L

    private val watchdog = RoadSnappedWatchdog(
        snappedFallbackTimeoutMs = SNAPPED_FALLBACK_TIMEOUT_MS,
        fusedFallbackTimeoutMs = FUSED_FALLBACK_TIMEOUT_MS,
    )

    private val fusedFallbackActivator = Runnable {
        if (!started || fusedFallbackActive) return@Runnable
        if (watchdog.shouldActivateFusedFallback(SystemClock.elapsedRealtime())) {
            startFusedFallback()
        }
    }

    private val roadSnappedListener = object : RoadSnappedLocationProvider.LocationListener {
        override fun onLocationChanged(location: Location) {
            watchdog.onSnappedLocation(SystemClock.elapsedRealtime())
            if (fusedFallbackActive) {
                stopFusedFallback()
            }
            // M2-T1：每次收到貼路點立即重排 4 秒看門狗，確保貼路源中途斷流時自動切回 Fused 高精度定位
            rescheduleFusedWatchdog()
            emitLocation(location, roadSnapped = true)
        }

        override fun onRawLocationUpdate(location: Location) {
            // M15：僅在貼路源超時未送出點位時，才以原始定位作為單一備援
            if (watchdog.shouldAcceptFallbackLocation(SystemClock.elapsedRealtime())) {
                emitLocation(location, roadSnapped = false)
            }
        }
    }

    private val fusedCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            if (watchdog.shouldAcceptFallbackLocation(SystemClock.elapsedRealtime())) {
                emitLocation(loc, roadSnapped = false)
            }
        }
    }

    private fun rescheduleFusedWatchdog() {
        mainHandler.removeCallbacks(fusedFallbackActivator)
        if (started) {
            mainHandler.postDelayed(fusedFallbackActivator, FUSED_FALLBACK_TIMEOUT_MS)
        }
    }

    @SuppressLint("MissingPermission")
    override fun start() {
        if (started) return
        started = true
        watchdog.reset()
        lastEmittedLocationTimeMs = 0L

        val snapped = runCatching {
            NavigationApi.getRoadSnappedLocationProvider(application)
        }.getOrNull()

        if (snapped != null) {
            roadSnappedProvider = snapped
            val attached = runCatching { snapped.addLocationListener(roadSnappedListener) }.isSuccess
            if (attached) {
                // 若逾時仍未收到貼路點（例如巡航無路線或 SDK 未就緒），自動切入 Fused 備援
                rescheduleFusedWatchdog()
            } else {
                startFusedFallback()
            }
        } else {
            startFusedFallback()
        }
    }

    override fun stop() {
        if (!started) return
        started = false
        mainHandler.removeCallbacks(fusedFallbackActivator)
        runCatching { roadSnappedProvider?.removeLocationListener(roadSnappedListener) }
        roadSnappedProvider = null
        stopFusedFallback()
        watchdog.reset()
        lastEmittedLocationTimeMs = 0L
    }

    @SuppressLint("MissingPermission")
    private fun startFusedFallback() {
        if (fusedFallbackActive) return
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
            .setMinUpdateIntervalMillis(500L)
            .setMaxUpdateDelayMillis(0L)
            .setWaitForAccurateLocation(false)
            .setGranularity(Granularity.GRANULARITY_FINE)
            .build()
        val ok = runCatching {
            fusedClient.requestLocationUpdates(req, fusedCallback, Looper.getMainLooper())
        }.isSuccess
        if (ok) {
            fusedFallbackActive = true
        }
    }

    private fun stopFusedFallback() {
        if (!fusedFallbackActive) return
        fusedFallbackActive = false
        runCatching { fusedClient.removeLocationUpdates(fusedCallback) }
    }

    private fun emitLocation(loc: Location, roadSnapped: Boolean) {
        val now = System.currentTimeMillis()
        val fixTime = if (loc.time > 0L) loc.time else now
        // 丟棄過舊（超過 15 秒）或倒退時間戳的定位
        if (now - fixTime > MAX_FIX_AGE_MS) return
        if (lastEmittedLocationTimeMs > 0L && fixTime < lastEmittedLocationTimeMs) return
        lastEmittedLocationTimeMs = fixTime

        _fixes.tryEmit(
            GeoFix(
                point = GeoPoint(loc.latitude, loc.longitude),
                bearingDeg = if (loc.hasBearing()) loc.bearing else null,
                speedMps = if (loc.hasSpeed()) loc.speed else null,
                accuracyM = loc.accuracy,
                timeMs = fixTime,
                roadSnapped = roadSnapped,
            ),
        )
    }

    /**
     * NB1：單次即時定位（Fused getCurrentLocation，附逾時）；無定位權限時立即回傳 null。
     * 不依賴 start()，行程開始前（例如車機路線預覽）即可取得真實起點。
     */
    @SuppressLint("MissingPermission")
    override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix? {
        val hasPermission = application.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            application.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<GeoFix?> { cont ->
                val cts = CancellationTokenSource()
                cont.invokeOnCancellation { cts.cancel() }
                val req = CurrentLocationRequest.Builder()
                    .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                    .setMaxUpdateAgeMillis(10_000L)
                    .setDurationMillis(timeoutMs)
                    .build()
                try {
                    fusedClient.getCurrentLocation(req, cts.token)
                        .addOnSuccessListener { loc ->
                            if (cont.isActive) {
                                cont.resume(
                                    loc?.let {
                                        GeoFix(
                                            point = GeoPoint(it.latitude, it.longitude),
                                            bearingDeg = if (it.hasBearing()) it.bearing else null,
                                            speedMps = if (it.hasSpeed()) it.speed else null,
                                            accuracyM = it.accuracy,
                                            timeMs = if (it.time > 0L) it.time else System.currentTimeMillis(),
                                            roadSnapped = false,
                                        )
                                    },
                                )
                            }
                        }
                        .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                } catch (e: SecurityException) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    companion object {
        const val SNAPPED_FALLBACK_TIMEOUT_MS: Long = 3_000L
        const val FUSED_FALLBACK_TIMEOUT_MS: Long = 4_000L
        private const val MAX_FIX_AGE_MS: Long = 15_000L
    }
}

/**
 * 純 Kotlin 貼路定位看門狗狀態判斷，便於 JVM 單元測試驗證 4 秒斷流自動切回 Fused 邏輯。
 */
internal class RoadSnappedWatchdog(
    private val snappedFallbackTimeoutMs: Long = NavsdkLocationProvider.SNAPPED_FALLBACK_TIMEOUT_MS,
    private val fusedFallbackTimeoutMs: Long = NavsdkLocationProvider.FUSED_FALLBACK_TIMEOUT_MS,
) {
    @Volatile
    private var lastSnappedElapsedMs: Long = 0L

    fun reset() {
        lastSnappedElapsedMs = 0L
    }

    fun onSnappedLocation(elapsedMs: Long) {
        lastSnappedElapsedMs = elapsedMs
    }

    fun shouldActivateFusedFallback(nowElapsedMs: Long): Boolean {
        val last = lastSnappedElapsedMs
        return last == 0L || (nowElapsedMs - last) >= fusedFallbackTimeoutMs
    }

    fun shouldAcceptFallbackLocation(nowElapsedMs: Long): Boolean {
        val last = lastSnappedElapsedMs
        return last == 0L || (nowElapsedMs - last) >= snappedFallbackTimeoutMs
    }
}
