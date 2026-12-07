package com.motonav.app.feature.speedcam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.navapi.CarBottomStatusBarGeometry
import com.motonav.app.core.navapi.CarBottomStatusBarState
import com.motonav.app.core.navapi.CarSpeedCamStatus
import com.motonav.app.core.navapi.CarTripStatus
import com.motonav.app.core.navapi.SurfaceArea
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * v1.8.0：車機底部狀態列預覽截圖（只在 -Pmotonav.previewDir 指定資料夾時輸出 PNG，平常略過）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CarStatusBarPreviewCapture {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val outDir = System.getProperty("motonav.previewDir")?.let(::File)

    private val trip = CarTripStatus("33 分鐘", "12:26 · 15.1 公里")
    private fun cam(overspeed: Boolean) = CarSpeedCamStatus(
        speedLimitKmh = 60,
        cameraType = CameraType.FIXED_SPEED,
        primaryText = if (overspeed) "超速！剩 430 公尺" else "剩 430 公尺 · 固定測速",
        secondaryText = "目前 ${if (overspeed) 72 else 55} km/h · 環市路與公教路口處",
        isOverspeed = overspeed,
    )

    private fun capture(name: String, w: Int, h: Int, state: CarBottomStatusBarState) {
        val view = CarBottomStatusBarView(context)
        view.applyState(state)
        view.applyLayout(CarBottomStatusBarGeometry.compute(w, h, SurfaceArea(0, 0, w, h), null, state))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // 模擬地圖底色
        canvas.drawColor(if (state.darkMode) Color.rgb(36, 41, 48) else Color.rgb(232, 234, 230))
        view.draw(canvas)
        outDir!!.mkdirs()
        File(outDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun 輸出車機狀態列預覽() {
        assumeTrue(outDir != null)
        capture("car-statusbar-1860x1066-day.png", 1860, 1066, CarBottomStatusBarState(trip, cam(false), darkMode = false))
        capture("car-statusbar-1860x1066-overspeed-night.png", 1860, 1066, CarBottomStatusBarState(trip, cam(true), darkMode = true))
        capture("car-statusbar-800x480-day.png", 800, 480, CarBottomStatusBarState(trip, cam(false), darkMode = false))
    }
}
