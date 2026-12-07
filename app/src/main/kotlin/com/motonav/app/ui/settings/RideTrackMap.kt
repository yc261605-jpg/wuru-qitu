package com.motonav.app.ui.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.MapView
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapColorScheme
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.PolylineOptions
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.navapi.VehicleIconRenderer
import com.motonav.app.ui.theme.RacingColors
import kotlin.math.roundToInt

internal class RideMapPreview(
    val progress: Float? = null,
    val playing: Boolean = false,
    val map: @Composable (List<List<GeoPoint>>, RideReplayPose?, Modifier) -> Unit,
)

internal val LocalRideMapPreview = staticCompositionLocalOf<RideMapPreview?> { null }

@Composable
internal fun RideTrackMap(tracks: List<List<GeoPoint>>, distanceM: Double) {
    val segments = remember(tracks) { tracks.filter { it.isNotEmpty() } }
    val points = remember(segments) { segments.flatten() }
    val replay = remember(segments) { RideTrackReplay(segments) }
    val progress = remember(replay) { Animatable(0f) }
    var playing by remember(replay) { mutableStateOf(false) }
    var restart by remember(replay) { mutableStateOf(0) }
    var started by remember(replay) { mutableStateOf(false) }
    val durationMs = rideReplayDurationMs(distanceM)
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) playing = false
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(replay, playing, restart, durationMs) {
        if (!playing) return@LaunchedEffect
        if (progress.value >= 1f || !started) progress.snapTo(0f)
        started = true
        val remaining = ((1f - progress.value) * durationMs).roundToInt()
        progress.animateTo(1f, tween(remaining, easing = LinearEasing))
        playing = false
    }

    val preview = LocalRideMapPreview.current
    val visibleProgress = preview?.progress ?: progress.value
    val showReplay = preview?.progress != null || started
    val showPause = preview?.playing ?: playing
    val mapModifier = Modifier.fillMaxWidth().aspectRatio(1.2f)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (points.isEmpty()) {
            Box(mapModifier.background(Color(0xFF0E141E)), contentAlignment = Alignment.Center) {
                Text("這筆紀錄沒有軌跡", color = RacingColors.TextSecondary)
            }
        } else {
            val pose = if (showReplay) replay.pose(visibleProgress) else null
            if (preview != null) preview.map(segments, pose, mapModifier)
            else RideGoogleMap(segments, points, pose, mapModifier)
            Text("綠點為起點，紅點為終點", color = RacingColors.TextSecondary,
                style = MaterialTheme.typography.bodySmall)
        }
        if (replay.canPlay) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { playing = !playing }) {
                    Icon(if (showPause) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                    Text(when {
                        showPause -> "暫停"
                        visibleProgress <= 0f || visibleProgress >= 1f -> "重播"
                        else -> "繼續"
                    })
                }
                if (showReplay && visibleProgress < 1f) {
                    OutlinedButton(onClick = {
                        started = false
                        restart++
                        playing = true
                    }) {
                        Icon(Icons.Default.Replay, null)
                        Text("從頭重播")
                    }
                }
            }
            if (showReplay) {
                LinearProgressIndicator(progress = { visibleProgress }, modifier = Modifier.fillMaxWidth(),
                    color = RacingColors.ElectricCyan)
            }
        }
    }
}

@Composable
private fun RideGoogleMap(
    tracks: List<List<GeoPoint>>,
    points: List<GeoPoint>,
    pose: RideReplayPose?,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = remember(context, lifecycle) { RideHistoryMapView(context) }
    var map by remember(view) { mutableStateOf<GoogleMap?>(null) }
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    var bike by remember(view, tracks) { mutableStateOf<Marker?>(null) }
    val padding = with(LocalDensity.current) { 36.dp.roundToPx() }

    AndroidView(factory = { view }, modifier = modifier.onSizeChanged { mapSize = it })
    DisposableEffect(view) {
        var disposed = false
        view.onCreate(null)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        view.getMapAsync { if (!disposed) map = it }
        onDispose {
            disposed = true
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            view.onDestroy()
        }
    }

    LaunchedEffect(map, tracks) {
        val googleMap = map ?: return@LaunchedEffect
        googleMap.clear()
        bike = null
        googleMap.mapColorScheme = MapColorScheme.DARK
        googleMap.uiSettings.apply {
            isMapToolbarEnabled = false
            isTiltGesturesEnabled = false
            isRotateGesturesEnabled = false
        }
        googleMap.setMaxZoomPreference(18f)
        tracks.forEach { track ->
            val line = track.map(GeoPoint::toLatLng)
            if (line.size > 1) {
                googleMap.addPolyline(PolylineOptions().addAll(line)
                    .color(RacingColors.ElectricCyan.toArgb()).width(6f * context.resources.displayMetrics.density))
            }
            val density = context.resources.displayMetrics.density
            googleMap.addMarker(endpoint(line.first(), RacingColors.SafeEmerald, 2f, 7f * density))
            if (line.size > 1) {
                val radius = if (line.last() == line.first()) 4f else 7f
                googleMap.addMarker(endpoint(line.last(), RacingColors.RacingRed, 3f, radius * density))
            }
        }
    }

    LaunchedEffect(map, points, mapSize, padding) {
        val googleMap = map ?: return@LaunchedEffect
        if (mapSize.width == 0 || mapSize.height == 0) return@LaunchedEffect
        val bounds = rideTrackBounds(points) ?: return@LaunchedEffect
        val inset = padding.coerceAtMost((minOf(mapSize.width, mapSize.height) - 1) / 3)
        googleMap.moveCamera(if (bounds.southwest == bounds.northeast) {
            CameraUpdateFactory.newLatLngZoom(bounds.center, 16f)
        } else {
            CameraUpdateFactory.newLatLngBounds(bounds, mapSize.width, mapSize.height, inset)
        })
    }

    LaunchedEffect(map, tracks, pose) {
        val googleMap = map ?: return@LaunchedEffect
        if (pose == null) {
            bike?.remove()
            bike = null
        } else {
            val location = pose.point.toLatLng()
            val marker = bike
            if (marker != null) {
                marker.position = location
                marker.rotation = pose.bearingDeg
            } else {
                val image = VehicleIconRenderer(context).render(VehicleIconPreferences(), darkMode = true)
                bike = googleMap.addMarker(MarkerOptions().position(location).anchor(0.5f, 0.5f)
                    .flat(true).rotation(pose.bearingDeg).zIndex(4f).icon(BitmapDescriptorFactory.fromBitmap(image)))
            }
        }
    }
}

private fun endpoint(center: LatLng, color: Color, zIndex: Float, radius: Float): MarkerOptions {
    val diameter = (2 * radius).roundToInt().coerceAtLeast(2)
    val bitmap = Bitmap.createBitmap(diameter, diameter, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val middle = diameter / 2f
    paint.color = Color.White.toArgb()
    canvas.drawCircle(middle, middle, middle, paint)
    paint.color = color.toArgb()
    canvas.drawCircle(middle, middle, middle * 0.74f, paint)
    return MarkerOptions().position(center).anchor(0.5f, 0.5f)
        .zIndex(zIndex).icon(BitmapDescriptorFactory.fromBitmap(bitmap))
}

private class RideHistoryMapView(context: Context) : MapView(context) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        val handled = super.dispatchTouchEvent(event)
        if (!handled || event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return handled
    }
}
