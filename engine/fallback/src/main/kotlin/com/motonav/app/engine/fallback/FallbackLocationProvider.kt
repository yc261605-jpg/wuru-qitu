package com.motonav.app.engine.fallback

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.Granularity
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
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

class FallbackLocationProvider(
    context: Context,
) : LocationProvider {
    private val appContext = context.applicationContext
    private val fusedClient = LocationServices.getFusedLocationProviderClient(appContext)
    private val _fixes = MutableSharedFlow<GeoFix>(replay = 1, extraBufferCapacity = 16)
    override val fixes: Flow<GeoFix> = _fixes.asSharedFlow()

    private var started = false

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            _fixes.tryEmit(
                GeoFix(
                    point = GeoPoint(loc.latitude, loc.longitude),
                    bearingDeg = if (loc.hasBearing()) loc.bearing else null,
                    speedMps = if (loc.hasSpeed()) loc.speed else null,
                    accuracyM = loc.accuracy,
                    timeMs = loc.time,
                    roadSnapped = false,
                ),
            )
        }
    }

    @SuppressLint("MissingPermission")
    override fun start() {
        if (started) return
        started = true
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
            .setMinUpdateIntervalMillis(500L)
            .setMaxUpdateDelayMillis(0L)
            .setWaitForAccurateLocation(false)
            .setGranularity(Granularity.GRANULARITY_FINE)
            .build()
        runCatching {
            fusedClient.requestLocationUpdates(req, callback, Looper.getMainLooper())
        }.onFailure {
            started = false
        }
    }

    override fun stop() {
        if (!started) return
        started = false
        runCatching { fusedClient.removeLocationUpdates(callback) }
    }

    /**
     * NB1：單次即時定位（Fused getCurrentLocation，附逾時）；無定位權限時立即回傳 null。
     */
    @SuppressLint("MissingPermission")
    override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix? {
        val hasPermission = appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            appContext.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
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
}
