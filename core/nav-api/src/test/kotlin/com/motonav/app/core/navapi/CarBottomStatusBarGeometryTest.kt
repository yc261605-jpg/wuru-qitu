package com.motonav.app.core.navapi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.4.4：車機底部整合狀態列精確像素版面（不可依 dp × 抬升後 density 計算） */
class CarBottomStatusBarGeometryTest {

    private fun full(w: Int, h: Int) = SurfaceArea(0, 0, w, h)

    private fun assertNoOverflow(l: CarBottomBarLayout) {
        val used = l.tripMaxWidthPx + (if (l.hasTrip && l.hasSpeedCam) l.pillGapPx else 0) + l.speedCamMaxWidthPx
        assertTrue("膠囊總寬 $used 超出可用寬 ${l.availableWidthPx}", used <= l.availableWidthPx)
        assertTrue(l.barLeftPx + used <= l.barRightPx)
        assertTrue(l.barRightPx <= l.totalWidthPx)
        assertTrue(l.reservedMapBottomPaddingPx <= (l.totalHeightPx * 0.25f).toInt())
    }

    @Test
    fun coolwalk_1860x1066_膠囊90_圓形70_圓牌140_保留174且不壓到右側副卡片() {
        val l = CarBottomStatusBarGeometry.compute(
            totalW = 1860,
            totalH = 1066,
            visibleArea = SurfaceArea(620, 16, 1188, 1049),
            stableArea = null,
            hasTrip = true,
            hasSpeedCam = true,
            showCancelButton = true,
        )
        assertEquals(90, l.pillHeightPx)
        assertEquals(70, l.circleIconDiameterPx)
        assertEquals(140, l.speedSignDiameterPx)
        assertEquals(45f, l.pillCornerRadiusPx, 0.001f)
        assertEquals(13, l.padStartPx)
        assertEquals(22, l.padEndPx)
        assertEquals(14, l.iconTextGapPx)
        assertEquals(16, l.pillGapPx)
        assertEquals(21, l.barBottomMarginPx)
        assertEquals(13, l.logoClearancePx)
        assertEquals(174, l.reservedMapBottomPaddingPx)
        assertEquals(26.55f, l.primaryTextPx, 0.01f)
        assertEquals(21.6f, l.secondaryTextPx, 0.01f)
        assertEquals(24, l.barLeftPx)
        // 地圖卡右緣 1188，再退 rightSafeMargin 94（90 × 1.05f 浮點取整）
        assertEquals(1094, l.barRightPx)
        assertEquals(1070, l.availableWidthPx)
        assertEquals(396, l.tripMaxWidthPx)
        assertEquals(585, l.speedCamMaxWidthPx)
        assertTrue(l.barRightPx < 1188)
        assertNoOverflow(l)
    }

    @Test
    fun hd_1280x720_與_800x480_下限夾住() {
        val hd = CarBottomStatusBarGeometry.compute(1280, 720, full(1280, 720), null, true, true, true)
        assertEquals(64, hd.pillHeightPx)
        assertEquals(50, hd.circleIconDiameterPx)
        assertEquals(100, hd.speedSignDiameterPx)
        assertEquals(14, hd.barBottomMarginPx)
        assertEquals(123, hd.reservedMapBottomPaddingPx)
        assertEquals(17, hd.barLeftPx)
        assertEquals(282, hd.tripMaxWidthPx)
        assertEquals(416, hd.speedCamMaxWidthPx)
        assertNoOverflow(hd)

        val small = CarBottomStatusBarGeometry.compute(800, 480, full(800, 480), null, true, true, true)
        assertEquals(64, small.pillHeightPx)
        assertEquals(50, small.circleIconDiameterPx)
        // 800×480：保留空間上限 25%（120 px），圓牌 99 px（≈2 倍）
        assertEquals(99, small.speedSignDiameterPx)
        assertEquals(12, small.barBottomMarginPx)
        assertEquals(120, small.reservedMapBottomPaddingPx)
        assertEquals(14, small.barLeftPx)
        assertEquals(733, small.barRightPx)
        assertEquals(719, small.availableWidthPx)
        assertEquals(282, small.tripMaxWidthPx)
        assertEquals(12, small.pillGapPx)
        assertEquals(416, small.speedCamMaxWidthPx)
        assertNoOverflow(small)

        val tripOnly = CarBottomStatusBarGeometry.compute(800, 480, full(800, 480), null, true, false, true)
        assertEquals(307, tripOnly.tripMaxWidthPx)
        assertEquals(0, tripOnly.speedCamMaxWidthPx)
        val camOnly = CarBottomStatusBarGeometry.compute(800, 480, full(800, 480), null, false, true, false)
        assertEquals(0, camOnly.tripMaxWidthPx)
        assertEquals(435, camOnly.speedCamMaxWidthPx)
        assertNoOverflow(tripOnly)
        assertNoOverflow(camOnly)
    }

    @Test
    fun fhd_1920x1080() {
        val l = CarBottomStatusBarGeometry.compute(1920, 1080, full(1920, 1080), null, true, true, true)
        assertEquals(91, l.pillHeightPx)
        assertEquals(71, l.circleIconDiameterPx)
        assertEquals(142, l.speedSignDiameterPx)
        assertEquals(22, l.barBottomMarginPx)
        assertEquals(177, l.reservedMapBottomPaddingPx)
        assertEquals(25, l.barLeftPx)
        assertEquals(400, l.tripMaxWidthPx)
        assertEquals(592, l.speedCamMaxWidthPx)
        assertNoOverflow(l)
    }

    @Test
    fun 隱藏時不保留底部空間且X鍵不可點() {
        val hidden = CarBottomStatusBarGeometry.compute(1860, 1066, full(1860, 1066), null, false, false, false)
        assertEquals(0, hidden.reservedMapBottomPaddingPx)
        assertFalse(hidden.hitTestCancelButton(72f, 1000f))

        val viaState = CarBottomStatusBarGeometry.compute(1860, 1066, full(1860, 1066), null, CarBottomStatusBarState())
        assertEquals(0, viaState.reservedMapBottomPaddingPx)
        assertFalse(viaState.hitTestCancelButton(72f, 1000f))
    }

    @Test
    fun X鍵中心與14px熱區命中_文字區與測速膠囊不命中() {
        val l = CarBottomStatusBarGeometry.compute(
            1860,
            1066,
            SurfaceArea(620, 16, 1188, 1049),
            null,
            CarBottomStatusBarState(
                trip = CarTripStatus("33 分鐘", "12:26 · 15.1 公里"),
                speedCam = CarSpeedCamStatus(60, com.motonav.app.core.model.CameraType.FIXED_SPEED, "a", "b", false),
            ),
        )
        // 圓心 = (barLeft 24 + padStart 13 + r 35, H 1066 - margin 21 - 45)
        val cx = 72f
        val cy = 1000f
        assertTrue(l.hitTestCancelButton(cx, cy))
        assertTrue(l.hitTestCancelButton(cx + 35f + 14f, cy))
        assertTrue(l.hitTestCancelButton(cx - 35f - 14f, cy - 35f - 14f))
        assertFalse(l.hitTestCancelButton(cx + 35f + 15f, cy))
        assertFalse(l.hitTestCancelButton(cx, cy - 35f - 15f))
        // 文字區
        assertFalse(l.hitTestCancelButton(200f, cy))
        // 測速膠囊限速圓牌中心
        val signCx = (l.barLeftPx + l.tripMaxWidthPx + l.pillGapPx + l.padStartPx + 35).toFloat()
        assertFalse(l.hitTestCancelButton(signCx, cy))
        // 未顯示 X 鍵時不命中
        val noCancel = CarBottomStatusBarGeometry.compute(1860, 1066, full(1860, 1066), null, true, true, false)
        assertFalse(noCancel.hitTestCancelButton(cx, cy))
    }
}
