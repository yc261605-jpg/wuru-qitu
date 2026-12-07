package com.motonav.app.preview

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.motonav.app.BuildConfig
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.AudioAlertPreferences
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.RideDay
import com.motonav.app.core.model.RideKind
import com.motonav.app.core.model.RideLogMode
import com.motonav.app.core.model.RideRecord
import com.motonav.app.core.model.SpeedCamera
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.navapi.VehicleIconRenderer
import com.motonav.app.security.GoogleKeyValidation
import com.motonav.app.ui.hud.ShieldCameraAlertCard
import com.motonav.app.ui.nav.CompactShieldCountdownBanner
import com.motonav.app.ui.settings.FeedbackDialog
import com.motonav.app.ui.settings.GoogleKeyContent
import com.motonav.app.ui.settings.LocalRideMapPreview
import com.motonav.app.ui.settings.NavigationSdkKeyFailure
import com.motonav.app.ui.settings.RideDayDetailContent
import com.motonav.app.ui.settings.RideLogDetailContent
import com.motonav.app.ui.settings.RideLogListContent
import com.motonav.app.ui.settings.RideMapPreview
import com.motonav.app.ui.settings.RideReplayPose
import com.motonav.app.ui.settings.SettingsContent
import com.motonav.app.ui.settings.SettingsScaffold
import com.motonav.app.ui.theme.MotoNavRacingTheme
import com.motonav.app.ui.theme.RacingColors
import java.io.File
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * v1.8.0：預覽截圖（只在 -Pmotonav.previewDir 指定資料夾時輸出 PNG，平常略過）。
 * 範例資料（地點、時間、速度）皆為虛構。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w392dp-h850dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V180PreviewCapture {

    private val outDir = System.getProperty("motonav.previewDir")?.let(::File)
    private val zone = ZoneId.of("Asia/Taipei")

    private fun capture(
        name: String,
        progress: Float? = null,
        playing: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        assumeTrue(outDir != null)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent {
            val mapPreview = RideMapPreview(progress, playing, ::SimulatedRideMap)
            CompositionLocalProvider(LocalRideMapPreview provides mapPreview) {
                MotoNavRacingTheme(content)
            }
        }
        repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        val root: View = activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        root.draw(canvas)
        ShadowDialog.getLatestDialog()?.window?.decorView?.let { dialog ->
            canvas.drawColor(0x52000000)
            canvas.save()
            canvas.translate((root.width - dialog.width) / 2f, (root.height - dialog.height) / 2f)
            dialog.draw(canvas)
            canvas.restore()
        }
        outDir!!.mkdirs()
        File(outDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        controller.pause().stop().destroy()
    }

    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun track(seed: Double, n: Int = 60): List<GeoPoint> = (0 until n).map { i ->
        GeoPoint(24.10 + i * 0.0006, 120.65 + sin(i / 7.0 + seed) * 0.004 + i * 0.0003)
    }

    private val rides = listOf(
        RideRecord("a", RideKind.NAVIGATION, ms(2026, 12, 6, 18, 5), ms(2026, 12, 6, 18, 41), 15_100.0, 72f, track(0.0)),
        RideRecord("b", RideKind.CRUISE, ms(2026, 12, 6, 8, 12), ms(2026, 12, 6, 8, 35), 9_400.0, 61f, track(1.0)),
        RideRecord("c", RideKind.NAVIGATION, ms(2026, 12, 5, 19, 30), ms(2026, 12, 5, 20, 52), 48_700.0, 88f, track(2.0)),
        RideRecord("d", RideKind.CRUISE, ms(2026, 12, 3, 7, 50), ms(2026, 12, 3, 8, 10), 7_800.0, 55f, track(3.0)),
    )

    private fun camera(limit: Int, section: Boolean = false) = SpeedCamera(
        id = 1L, lat = 24.1, lng = 120.6, gridLat = 0, gridLng = 0,
        directionMode = DirectionMode.SINGLE, primaryBearing = 0f, secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH, speedLimitKmh = limit, isHighway = false,
        isSectionSpeed = section, isRedLightCombo = false,
        city = "範例市", district = "示範區", address = "環市路與公教路口處",
        deptName = "", branchName = "", rawDirection = "",
    )

    private fun alert(overspeed: Boolean) = ActiveCameraAlert(
        camera = camera(60), distanceM = 430, distanceBucketM = 500, isOverspeed = overspeed,
        currentSpeedKmh = if (overspeed) 72 else 55, phase = CameraTrackPhase.WARNED_500, progressFraction = 0.3f,
    )

    @Test
    fun 設定頁_音量區() = capture("phone-settings-volume.png") {
        SettingsScaffold(title = "設定", onBack = {}) {
            SettingsContent(
                audio = AudioAlertPreferences(promptVolumePercent = 85, boostEnabled = true, boostTargetPercent = 80),
                onAudioChange = {}, rideLogEnabled = true, onRideLogEnabledChange = {},
                rideCount = rides.size, onOpenRideLog = {},
            )
        }
    }

    @Test
    fun rideModeSettings() = capture("phone-settings-ride-mode.png") {
        SettingsScaffold(title = "設定", onBack = {}) {
            SettingsContent(
                audio = AudioAlertPreferences(),
                onAudioChange = {}, rideLogEnabled = true, onRideLogEnabledChange = {},
                rideCount = 3, onOpenRideLog = {}, rideMode = RideLogMode.DAY,
            )
        }
    }

    @Test
    fun rideDayDetail() = capture("phone-ridelog-day-detail.png") {
        SettingsScaffold(title = "單日騎乘明細", onBack = {}) {
            RideDayDetailContent(RideDay.group(rides, zone).first())
        }
    }

    @Test
    fun rideDayReplay() = capture("phone-ridelog-day-replay.png", progress = 0.35f, playing = true) {
        SettingsScaffold(title = "單日騎乘明細", onBack = {}) {
            RideDayDetailContent(RideDay.group(rides, zone).first())
        }
    }

    @Test
    fun rideTripPaused() = capture("phone-ridelog-trip-paused.png", progress = 0.46f) {
        SettingsScaffold(title = "單程騎乘明細", onBack = {}) {
            RideLogDetailContent(rides.first(), zone, onDelete = {})
        }
    }

    private val headingRide = rides.first().copy(track = listOf(
        GeoPoint(24.1010, 120.6500),
        GeoPoint(24.1010, 120.6510),
        GeoPoint(24.1020, 120.6518),
        GeoPoint(24.1028, 120.6523),
    ))

    @Test
    fun replayHeadingEast() = capture("phone-replay-heading-east.png", progress = 0.16f, playing = true) {
        SettingsScaffold(title = "單程騎乘明細", onBack = {}) {
            RideLogDetailContent(headingRide, zone, onDelete = {})
        }
    }

    @Test
    fun replayHeadingTurn() = capture("phone-replay-heading-turn.png", progress = 0.34f, playing = true) {
        SettingsScaffold(title = "單程騎乘明細", onBack = {}) {
            RideLogDetailContent(headingRide, zone, onDelete = {})
        }
    }

    @Test
    fun googleKeySetup() = captureGoogleKey("phone-google-key-setup.png", validation = null)

    @Test
    fun googleKeyError() = captureGoogleKey(
        "phone-google-key-results.png",
        validation = GoogleKeyValidation(placesError = null, routesError = "請確認已啟用 Routes API。"),
    )

    @Test
    fun navigationSdkFailure() {
        assumeTrue(BuildConfig.IS_PUBLIC_EDITION)
        capture("phone-navigation-sdk-key-failure.png") {
            SettingsScaffold(title = "誤入騎圖", onBack = {}) {
                NavigationSdkKeyFailure(onOpenKeySettings = {})
            }
        }
    }

    private fun captureGoogleKey(name: String, validation: GoogleKeyValidation?) {
        assumeTrue(BuildConfig.IS_PUBLIC_EDITION)
        capture(name) {
            SettingsScaffold(title = "設定 Google API 金鑰", onBack = {}) {
                GoogleKeyContent(
                    packageName = BuildConfig.APPLICATION_ID,
                    sha1 = "12:34:56:78:90:AB:CD:EF:00:00:00:00:00:00:00:00:00:00:00:00",
                    navsdk = true, lastFour = null, value = "", onValueChange = {},
                    error = null, busy = false, onCopy = {}, onSave = {}, validation = validation,
                )
            }
        }
    }

    @Test
    fun feedbackSection() = captureFeedback("phone-settings-feedback.png", showDialog = false)

    @Test
    fun feedbackDialog() = captureFeedback("phone-settings-feedback-dialog.png", showDialog = true)

    private fun captureFeedback(name: String, showDialog: Boolean) {
        assumeTrue(BuildConfig.IS_FEEDBACK_ENABLED)
        capture(name) {
            SettingsScaffold(title = "設定", onBack = {}) {
                SettingsContent(
                    audio = AudioAlertPreferences(promptVolumePercent = 85, boostEnabled = false),
                    onAudioChange = {}, rideLogEnabled = true, onRideLogEnabledChange = {},
                    rideCount = rides.size, onOpenRideLog = {},
                )
            }
            if (showDialog) FeedbackDialog(onDismiss = {}, onOpen = {})
        }
    }

    @Test
    fun 騎乘紀錄列表() = capture("phone-ridelog-list.png") {
        SettingsScaffold(title = "騎乘紀錄", onBack = {}) {
            RideLogListContent(records = rides, zone = zone, onOpen = {}, onDeleteAll = {})
        }
    }

    @Test
    fun 騎乘紀錄明細() = capture("phone-ridelog-detail.png") {
        SettingsScaffold(title = "騎乘明細", onBack = {}) {
            RideLogDetailContent(record = rides.first(), zone = zone, onDelete = {})
        }
    }

    @Test
    fun 手機限速牌放大() = capture("phone-speed-signs.png") {
        Column(
            modifier = Modifier.fillMaxSize().background(RacingColors.CarbonVoid).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("導航畫面橫幅（一般／超速）", color = RacingColors.TextSecondary)
            CompactShieldCountdownBanner(alert(false))
            CompactShieldCountdownBanner(alert(true))
            Text("騎乘儀表提示卡（一般／超速）", color = RacingColors.TextSecondary)
            ShieldCameraAlertCard(alert(false), darkMode = true, modifier = Modifier.fillMaxWidth())
            ShieldCameraAlertCard(alert(true), darkMode = true, modifier = Modifier.fillMaxWidth())
        }
    }

    @Test
    fun 手機限速牌_窄螢幕() = capture("phone-speed-signs-narrow-320dp.png") {
        Column(
            modifier = Modifier.fillMaxSize().background(RacingColors.CarbonVoid).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("窄螢幕 320dp：圓牌依比例縮小、剩餘距離不被擠掉", color = RacingColors.TextSecondary)
            Column(modifier = Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CompactShieldCountdownBanner(alert(false))
                CompactShieldCountdownBanner(alert(true))
                ShieldCameraAlertCard(alert(false), darkMode = true, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun SimulatedRideMap(tracks: List<List<GeoPoint>>, bike: RideReplayPose?, modifier: Modifier) {
    val points = tracks.flatten()
    val context = LocalContext.current
    val icon = remember(context) {
        VehicleIconRenderer(context).render(VehicleIconPreferences(), darkMode = true).asImageBitmap()
    }
    Box(modifier.clipToBounds().background(Color(0xFF17252E))) {
        ComposeCanvas(Modifier.matchParentSize()) {
            val minLat = points.minOf { it.lat }
            val maxLat = points.maxOf { it.lat }
            val minLng = points.minOf { it.lng }
            val maxLng = points.maxOf { it.lng }
            val margin = 32.dp.toPx()
            val centerLat = (minLat + maxLat) / 2
            val centerLng = (minLng + maxLng) / 2
            val longitudeScale = cos(Math.toRadians(centerLat))
            val spanX = ((maxLng - minLng) * longitudeScale).coerceAtLeast(1e-9)
            val spanY = (maxLat - minLat).coerceAtLeast(1e-9)
            val scale = minOf((size.width - 2 * margin) / spanX, (size.height - 2 * margin) / spanY)
            fun project(point: GeoPoint) = Offset(
                size.width / 2 + ((point.lng - centerLng) * longitudeScale * scale).toFloat(),
                size.height / 2 - ((point.lat - centerLat) * scale).toFloat(),
            )

            drawOval(Color(0xFF1D332F), Offset(0f, size.height * 0.30f),
                androidx.compose.ui.geometry.Size(size.width * 0.43f, size.height * 0.53f))
            for (i in 0..12) {
                val x = i * size.width / 12
                drawLine(Color(0xFF283B47), Offset(x - size.width * 0.16f, 0f),
                    Offset(x + size.width * 0.12f, size.height), 1.7.dp.toPx())
            }
            for (i in 0..9) {
                val y = i * size.height / 9
                drawLine(Color(0xFF2B3E4A), Offset(0f, y + size.height * 0.08f),
                    Offset(size.width, y - size.height * 0.10f), 2.dp.toPx())
            }
            drawLine(Color(0xFF465868), Offset(0f, size.height * 0.77f),
                Offset(size.width, size.height * 0.59f), 5.dp.toPx())
            val label = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.rgb(158, 178, 192)
                textSize = 11.dp.toPx()
            }
            drawContext.canvas.nativeCanvas.drawText("環河路", size.width * 0.72f, size.height * 0.61f, label)
            drawContext.canvas.nativeCanvas.drawText("中央公園", size.width * 0.05f, size.height * 0.44f, label)
            tracks.forEach { track ->
                val mapped = track.map(::project)
                mapped.zipWithNext { from, to ->
                    drawLine(RacingColors.ElectricCyan, from, to, 4.dp.toPx())
                }
                drawCircle(Color.White, 7.dp.toPx(), mapped.first())
                drawCircle(RacingColors.SafeEmerald, 5.dp.toPx(), mapped.first())
                drawCircle(Color.White, 7.dp.toPx(), mapped.last())
                drawCircle(RacingColors.RacingRed, 5.dp.toPx(), mapped.last())
            }
            bike?.let {
                val p = project(it.point)
                rotate(it.bearingDeg, pivot = p) {
                    drawImage(icon, topLeft = Offset(p.x - icon.width / 2f, p.y - icon.height / 2f))
                }
            }
        }
        Text("模擬底圖", Modifier.align(Alignment.BottomEnd).padding(6.dp), color = RacingColors.TextPrimary,
            style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
    }
}
