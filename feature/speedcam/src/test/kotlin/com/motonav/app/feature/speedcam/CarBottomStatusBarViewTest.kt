package com.motonav.app.feature.speedcam

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.navapi.CarBottomBarLayout
import com.motonav.app.core.navapi.CarBottomStatusBarGeometry
import com.motonav.app.core.navapi.CarBottomStatusBarState
import com.motonav.app.core.navapi.CarSpeedCamStatus
import com.motonav.app.core.navapi.CarTripStatus
import com.motonav.app.core.navapi.SurfaceArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** v1.4.4：車機底部整合狀態列 View（雙變體 Presentation Overlay 共用） */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarBottomStatusBarViewTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val w = 1860
    private val h = 1066

    private val trip = CarTripStatus("33 分鐘", "12:26 · 15.1 公里")
    private fun cam(overspeed: Boolean = false) = CarSpeedCamStatus(
        speedLimitKmh = 60,
        cameraType = CameraType.FIXED_SPEED,
        primaryText = if (overspeed) "超速！剩 430 公尺" else "剩 430 公尺 · 固定測速",
        secondaryText = "目前 55 km/h · 環市路與公教路口處",
        isOverspeed = overspeed,
    )

    private fun layoutFor(state: CarBottomStatusBarState): CarBottomBarLayout =
        CarBottomStatusBarGeometry.compute(w, h, SurfaceArea(620, 16, 1188, 1049), null, state)

    private fun render(view: CarBottomStatusBarView, state: CarBottomStatusBarState) {
        view.applyState(state)
        view.applyLayout(layoutFor(state))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, w, h)
    }

    private fun fillOf(v: View): Int = (v.background as GradientDrawable).color!!.defaultColor

    @Test
    fun 限速圓牌為精確像素尺寸_白紅兩態分開快取() {
        val renderer = SpeedCamMarkerRenderer(context)
        val normal = renderer.renderStatusBarSign(70, 60, CameraType.FIXED_SPEED, darkMode = false, overspeed = false)
        assertEquals(70, normal.width)
        assertEquals(70, normal.height)
        assertSame(normal, renderer.renderStatusBarSign(70, 60, CameraType.FIXED_SPEED, false, false))
        val red = renderer.renderStatusBarSign(70, 60, CameraType.FIXED_SPEED, darkMode = false, overspeed = true)
        assertNotSame(normal, red)
        assertEquals(70, red.width)
        val hd = renderer.renderStatusBarSign(50, 60, CameraType.FIXED_SPEED, false, false)
        assertEquals(50, hd.width)
        assertEquals(50, hd.height)

        val day = SpeedCamMarkerRenderer.statusBarSignColors(darkMode = false, overspeed = false)
        assertEquals(ShieldVisualTokens.STATUS_BAR_DAY_SIGN_FILL, day.fill)
        assertEquals(ShieldVisualTokens.STATUS_BAR_DAY_SIGN_RING, day.ring)
        assertEquals(ShieldVisualTokens.STATUS_BAR_SIGN_TEXT, day.text)
        val night = SpeedCamMarkerRenderer.statusBarSignColors(darkMode = true, overspeed = false)
        assertEquals(ShieldVisualTokens.STATUS_BAR_NIGHT_SIGN_FILL, night.fill)
        assertEquals(ShieldVisualTokens.STATUS_BAR_NIGHT_SIGN_RING, night.ring)
        val over = SpeedCamMarkerRenderer.statusBarSignColors(darkMode = false, overspeed = true)
        assertEquals(ShieldVisualTokens.OVERSPEED_FILL, over.fill)
        assertEquals(ShieldVisualTokens.OVERSPEED_RING, over.ring)
        assertEquals(ShieldVisualTokens.OVERSPEED_TEXT, over.text)
    }

    @Test
    fun 四種可見狀態() {
        val view = CarBottomStatusBarView(context)
        assertEquals(View.GONE, view.visibility)

        render(view, CarBottomStatusBarState())
        assertEquals(View.GONE, view.visibility)

        render(view, CarBottomStatusBarState(trip = trip))
        assertEquals(View.VISIBLE, view.visibility)
        assertEquals(View.VISIBLE, view.tripPill.visibility)
        assertEquals(View.GONE, view.speedCamPill.visibility)
        assertEquals("33 分鐘", view.tripPrimary.text.toString())
        assertEquals("12:26 · 15.1 公里", view.tripSecondary.text.toString())

        render(view, CarBottomStatusBarState(speedCam = cam()))
        assertEquals(View.VISIBLE, view.visibility)
        assertEquals(View.GONE, view.tripPill.visibility)
        assertEquals(View.VISIBLE, view.speedCamPill.visibility)
        assertEquals("剩 430 公尺 · 固定測速", view.speedPrimary.text.toString())

        render(view, CarBottomStatusBarState(trip = trip, speedCam = cam()))
        assertEquals(View.VISIBLE, view.tripPill.visibility)
        assertEquals(View.VISIBLE, view.speedCamPill.visibility)
        // 兩膠囊間距 pillGapPx
        assertEquals(16, view.speedCamPill.left - view.tripPill.right)

        render(view, CarBottomStatusBarState())
        assertEquals(View.GONE, view.visibility)
    }

    @Test
    fun 超速時測速膠囊轉紅_次行轉黃_路程膠囊維持深藍黑() {
        val view = CarBottomStatusBarView(context)
        render(view, CarBottomStatusBarState(trip = trip, speedCam = cam(), darkMode = false))
        assertEquals(CarBottomStatusBarView.DAY_PILL_FILL, fillOf(view.speedCamPill))
        assertEquals(CarBottomStatusBarView.SECONDARY_TEXT, view.speedSecondary.currentTextColor)

        render(view, CarBottomStatusBarState(trip = trip, speedCam = cam(overspeed = true), darkMode = false))
        assertEquals(CarBottomStatusBarView.DAY_OVERSPEED_PILL_FILL, fillOf(view.speedCamPill))
        assertEquals(CarBottomStatusBarView.OVERSPEED_SECONDARY_TEXT, view.speedSecondary.currentTextColor)
        assertEquals(CarBottomStatusBarView.PRIMARY_TEXT, view.speedPrimary.currentTextColor)
        assertEquals(CarBottomStatusBarView.DAY_PILL_FILL, fillOf(view.tripPill))

        render(view, CarBottomStatusBarState(trip = trip, speedCam = cam(overspeed = true), darkMode = true))
        assertEquals(CarBottomStatusBarView.NIGHT_OVERSPEED_PILL_FILL, fillOf(view.speedCamPill))
        assertEquals(CarBottomStatusBarView.NIGHT_PILL_FILL, fillOf(view.tripPill))

        val overColors = CarBottomStatusBarView.pillColors(darkMode = true, overspeed = true)
        assertEquals(CarBottomStatusBarView.OVERSPEED_PILL_STROKE, overColors.stroke)
        assertEquals(0xFFFFEB3B.toInt(), overColors.stroke)
        assertEquals(2.5f, overColors.strokeWidthPx, 0f)
        val night = CarBottomStatusBarView.pillColors(darkMode = true, overspeed = false)
        assertEquals(CarBottomStatusBarView.NIGHT_PILL_STROKE, night.stroke)
        assertEquals(2f, night.strokeWidthPx, 0f)
    }

    @Test
    fun v150_深藍黑膠囊_青色霓虹描邊與次行青色字() {
        // 填色
        assertEquals(0xF210141C.toInt(), CarBottomStatusBarView.DAY_PILL_FILL)
        assertEquals(0xEE10141C.toInt(), CarBottomStatusBarView.NIGHT_PILL_FILL)
        // 日／夜皆有 2 px 青色描邊
        val day = CarBottomStatusBarView.pillColors(darkMode = false, overspeed = false)
        assertEquals(0xCC00E5FF.toInt(), day.stroke)
        assertEquals(2f, day.strokeWidthPx, 0f)
        val night = CarBottomStatusBarView.pillColors(darkMode = true, overspeed = false)
        assertEquals(0xB300E5FF.toInt(), night.stroke)
        assertEquals(2f, night.strokeWidthPx, 0f)
        // 次行文字青色；超速維持黃色
        assertEquals(0xFF5CEBFF.toInt(), CarBottomStatusBarView.SECONDARY_TEXT)
        assertEquals(0xFFFFF176.toInt(), CarBottomStatusBarView.OVERSPEED_SECONDARY_TEXT)
        // X 取消鍵：深藍黑底＋半透明青描邊＋純白叉
        assertEquals(0xFF1A2230.toInt(), CarBottomStatusBarView.CANCEL_CIRCLE)
        assertEquals(0x8000E5FF.toInt(), CarBottomStatusBarView.CANCEL_CIRCLE_STROKE)
        assertEquals(1.5f, CarBottomStatusBarView.CANCEL_CIRCLE_STROKE_WIDTH_PX, 0f)
        assertEquals(0xFFFFFFFF.toInt(), CarBottomStatusBarView.CANCEL_CROSS)

        // 實際套用到 View：路程膠囊次行為青色
        val view = CarBottomStatusBarView(context)
        render(view, CarBottomStatusBarState(trip = trip, speedCam = cam(), darkMode = true))
        assertEquals(CarBottomStatusBarView.SECONDARY_TEXT, view.tripSecondary.currentTextColor)
        assertEquals(CarBottomStatusBarView.SECONDARY_TEXT, view.speedSecondary.currentTextColor)
    }

    @Test
    fun 限速圓牌為X鍵兩倍_底緣貼齊膠囊不撐高_字級為精確像素() {
        val view = CarBottomStatusBarView(context)
        val state = CarBottomStatusBarState(trip = trip, speedCam = cam())
        render(view, state)
        val d = layoutFor(state).circleIconDiameterPx
        assertEquals(70, d)
        assertEquals(d, view.cancelIcon.width)
        assertEquals(d, view.cancelIcon.height)
        // v1.8.0：限速圓牌 2 倍（140 px），不被壓縮
        assertEquals(2 * d, view.speedSignIcon.width)
        assertEquals(2 * d, view.speedSignIcon.height)
        assertEquals(140, view.speedSignIcon.drawable.intrinsicWidth)
        // 膠囊高度不變；圓牌底緣貼齊膠囊底緣、向上超出
        assertEquals(90, view.tripPill.height)
        assertEquals(90, view.speedCamPill.height)
        assertEquals(view.speedCamPill.height, view.speedSignIcon.bottom)
        assertTrue(view.speedSignIcon.top < 0)
        // 圓牌不蓋到左側時間／行程膠囊、也不蓋到右側剩餘距離文字
        assertTrue(view.speedCamPill.left + view.speedSignIcon.left >= view.tripPill.right)
        assertTrue(view.speedPrimary.parent.let { (it as View).left } >= view.speedSignIcon.right)
        // 字級為像素（不乘以抬升後 density）
        assertEquals(26.55f, view.tripPrimary.textSize, 0.01f)
        assertEquals(21.6f, view.tripSecondary.textSize, 0.01f)
        assertEquals(26.55f, view.speedPrimary.textSize, 0.01f)
        // 底部對齊：膠囊底緣 = H - barBottomMargin
        assertEquals(h - 21, view.row.bottom)
        assertEquals(24, view.row.left)
    }

    @Test
    fun 未顯示取消鍵時X圓圈隱藏() {
        val view = CarBottomStatusBarView(context)
        render(view, CarBottomStatusBarState(trip = trip.copy(showCancelButton = false)))
        assertEquals(View.GONE, view.cancelIcon.visibility)
        render(view, CarBottomStatusBarState(trip = trip))
        assertEquals(View.VISIBLE, view.cancelIcon.visibility)
    }
}
