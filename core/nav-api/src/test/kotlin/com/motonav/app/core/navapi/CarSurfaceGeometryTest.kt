package com.motonav.app.core.navapi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarSurfaceGeometryTest {

    @Test
    fun 低密度車機沿用原始DPI不抬高() {
        assertEquals(120, CarSurfaceGeometry.displayDpi(120))
        assertEquals(240, CarSurfaceGeometry.displayDpi(240))
        assertEquals(160, CarSurfaceGeometry.displayDpi(0))
        assertEquals(160, CarSurfaceGeometry.displayDpi(-1))
    }

    @Test
    fun m31_渲染DPI依短邊360dp抬升並夾在240到440() {
        assertEquals(240, CarSurfaceGeometry.effectiveRenderDpi(800, 480, 120))
        assertEquals(267, CarSurfaceGeometry.effectiveRenderDpi(1024, 600, 160))
        assertEquals(320, CarSurfaceGeometry.effectiveRenderDpi(1280, 720, 120))
        assertEquals(320, CarSurfaceGeometry.effectiveRenderDpi(1280, 720, 160))
        assertEquals(440, CarSurfaceGeometry.effectiveRenderDpi(1920, 1080, 240))
        assertEquals(320, CarSurfaceGeometry.effectiveRenderDpi(1920, 720, 240))
        // 直式 Surface 以短邊計算
        assertEquals(320, CarSurfaceGeometry.effectiveRenderDpi(720, 1280, 160))
        // 超大畫面夾在 440
        assertEquals(440, CarSurfaceGeometry.effectiveRenderDpi(3840, 2160, 160))
    }

    @Test
    fun m31_車機回報DPI較高時沿用且受480硬上限() {
        assertEquals(400, CarSurfaceGeometry.effectiveRenderDpi(1280, 720, 400))
        assertEquals(480, CarSurfaceGeometry.effectiveRenderDpi(1280, 720, 480))
        assertEquals(480, CarSurfaceGeometry.effectiveRenderDpi(1280, 720, 640))
    }

    @Test
    fun m31_非法尺寸或DPI安全降級() {
        // 回報 DPI 非法 → 視為 160，仍依短邊抬升
        assertEquals(320, CarSurfaceGeometry.effectiveRenderDpi(1280, 720, 0))
        assertEquals(320, CarSurfaceGeometry.effectiveRenderDpi(1280, 720, -5))
        // 尺寸非法 → 回報值夾在 240..440
        assertEquals(240, CarSurfaceGeometry.effectiveRenderDpi(0, 720, 160))
        assertEquals(240, CarSurfaceGeometry.effectiveRenderDpi(1280, -1, 0))
        assertEquals(440, CarSurfaceGeometry.effectiveRenderDpi(0, 0, 600))
        assertEquals(300, CarSurfaceGeometry.effectiveRenderDpi(0, 0, 300))
    }

    @Test
    fun View尚未layout時以Surface尺寸計算padding() {
        val layout = CarSurfaceGeometry.layout(SurfaceArea(100, 20, 780, 460), null, 0, 0, 800, 480, 1f)!!
        // v1.4.3：左側剝離至 2% W（16），右側保留真實邊界（20）
        assertEquals(MapPadding(16, 20, 20, 20), layout.padding)
        assertEquals(CarViewportMetrics(800, 480, 764, 440, 1f), layout.metrics)
    }

    @Test
    fun 可視區優先_穩定區僅在缺少可視區時補位() {
        val visible = SurfaceArea(10, 10, 790, 470)
        val stable = SurfaceArea(40, 60, 760, 440)
        assertEquals(
            MapPadding(10, 10, 10, 10),
            CarSurfaceGeometry.layout(visible, stable, 800, 480, 800, 480, 1f)!!.padding,
        )
        assertEquals(
            MapPadding(16, 60, 40, 40),
            CarSurfaceGeometry.layout(SurfaceArea(0, 0, 0, 0), stable, 800, 480, 800, 480, 1f)!!.padding,
        )
        assertNull(CarSurfaceGeometry.layout(null, null, 800, 480, 800, 480, 1f))
    }

    @Test
    fun v143_Coolwalk分割畫面保留右側副卡片邊界_自車置中於左側地圖卡() {
        val w = 1860
        val h = 1066
        val layout = CarSurfaceGeometry.layout(SurfaceArea(620, 16, 1188, 1049), null, w, h, w, h, 1f)!!
        val p = layout.padding
        assertEquals(MapPadding(37, 16, 672, 17), p)
        assertEquals(672, p.right)
        val centerX = (p.left + w - p.right) / 2
        assertEquals(612, centerX)
        // 地圖卡片寬 0..1203，自車落在卡片 50.9%
        assertEquals(0.509, centerX / 1203.0, 0.001)
        assertEquals(CarViewportMetrics(w, h, 1151, 1033, 1f), layout.metrics)
    }

    @Test
    fun v143_全螢幕左側大遮擋剝離左側擠壓_右側保留系統邊距() {
        val w = 1920
        val h = 1066
        val p = CarSurfaceGeometry.layout(SurfaceArea(620, 16, 1900, 1049), null, w, h, w, h, 1f)!!.padding
        assertEquals(38, p.left)
        assertEquals(20, p.right)
        val centerX = (p.left + w - p.right) / 2
        assertEquals(969, centerX)
        assertEquals(0.505, centerX / w.toDouble(), 0.001)
    }

    @Test
    fun v143_右側極端遮擋受50百分比上限保護且保留至少30百分比可用寬度() {
        val layout = CarSurfaceGeometry.layout(SurfaceArea(100, 0, 300, 600), null, 1000, 600, 1000, 600, 1f)!!
        assertEquals(500, layout.padding.right)
        assertEquals(20, layout.padding.left)
        assertEquals(480, layout.metrics.visibleWidthPx)
        assertTrue(layout.metrics.visibleWidthPx >= 300)
    }

    @Test
    fun 窄螢幕雙邊小邊距原樣保留() {
        assertEquals(
            MapPadding(10, 10, 10, 10),
            CarSurfaceGeometry.layout(SurfaceArea(10, 10, 790, 470), null, 800, 480, 800, 480, 1f)!!.padding,
        )
    }

    @Test
    fun 導航態左側大遮擋時左側僅保留2百分比安全邊距() {
        val w = 1239
        val h = 1066
        val layout = CarSurfaceGeometry.layout(SurfaceArea(640, 16, 1219, 1026), null, w, h, w, h, 1f)!!
        assertEquals(MapPadding(25, 16, 20, 40), layout.padding)
        assertEquals(CarViewportMetrics(w, h, 1194, 1010, 1f), layout.metrics)
    }

    @Test
    fun 左駕右側無邊距時歸零_右駕右側卡片邊界保留() {
        val lhd = CarSurfaceGeometry.layout(SurfaceArea(500, 0, 1000, 600), null, 1000, 600, 1000, 600, 1f)!!
        assertEquals(20, lhd.padding.left)
        assertEquals(0, lhd.padding.right)
        assertEquals(980, lhd.metrics.visibleWidthPx)
        val rhd = CarSurfaceGeometry.layout(SurfaceArea(0, 0, 500, 600), null, 1000, 600, 1000, 600, 1f)!!
        assertEquals(0, rhd.padding.left)
        assertEquals(500, rhd.padding.right)
        assertEquals(500, rhd.metrics.visibleWidthPx)
    }

    @Test
    fun 雙邊系統安全邊框保留_左側受2百分比上限保護() {
        assertEquals(
            MapPadding(24, 16, 24, 16),
            CarSurfaceGeometry.layout(SurfaceArea(24, 16, 1256, 704), null, 1280, 720, 1280, 720, 1f)!!.padding,
        )
        val capped = CarSurfaceGeometry.layout(SurfaceArea(300, 0, 700, 600), null, 1000, 600, 1000, 600, 1f)!!
        assertEquals(20, capped.padding.left)
        assertEquals(300, capped.padding.right)
        assertEquals(680, capped.metrics.visibleWidthPx)
    }

    @Test
    fun 垂直padding保留上下安全邊距但受25百分比單邊上限保護() {
        val normal = CarSurfaceGeometry.layout(SurfaceArea(0, 20, 1280, 600), null, 1280, 720, 1280, 720, 1f)!!
        assertEquals(20, normal.padding.top)
        assertEquals(120, normal.padding.bottom)
        val extreme = CarSurfaceGeometry.layout(SurfaceArea(0, 320, 1280, 400), null, 1280, 720, 1280, 720, 1f)!!
        assertEquals(180, extreme.padding.top)
        assertEquals(180, extreme.padding.bottom)
        assertEquals(360, extreme.metrics.visibleHeightPx)
    }

    @Test
    fun 前瞻偏置不改變水平padding_Coolwalk仍置中於地圖卡() {
        val w = 1860
        val h = 1066
        val base = CarSurfaceGeometry.layout(SurfaceArea(620, 16, 1188, 1049), null, w, h, w, h, 1f)!!.padding
        val biased = CarSurfaceGeometry.lookAheadPadding(base, h, enabled = true)
        assertEquals(base.left, biased.left)
        assertEquals(base.right, biased.right)
        assertEquals(base.bottom, biased.bottom)
        assertTrue(biased.top > base.top)
        assertEquals(612, (biased.left + w - biased.right) / 2)
    }

    @Test
    fun 前瞻偏置僅加大上方padding() {
        val base = MapPadding(10, 40, 10, 40)
        // 可視高度 400：上方多 40%（160），自車落在可視區下方 30%
        assertEquals(MapPadding(10, 200, 10, 40), CarSurfaceGeometry.lookAheadPadding(base, 480, true))
        assertEquals(base, CarSurfaceGeometry.lookAheadPadding(base, 480, false))
        assertEquals(base, CarSurfaceGeometry.lookAheadPadding(base, 0, true))
    }

    @Test
    fun 緊湊畫面的前瞻偏置受上限保護() {
        val none = MapPadding(0, 0, 0, 0)
        fun extraTop(height: Int) = CarSurfaceGeometry.lookAheadPadding(none, height, true).top
        assertEquals(288, extraTop(720)) // 40%
        assertEquals(120, extraTop(360)) // 收斂至 1/3
        assertEquals(100, extraTop(300)) // 最低 1/3
        assertEquals(140, extraTop(380)) // 保留 240px
    }

    @Test
    fun 雙指縮放為連續值且限制單次幅度() {
        assertEquals(0f, CarSurfaceGeometry.zoomDeltaForScale(1f), 0.001f)
        assertEquals(1f, CarSurfaceGeometry.zoomDeltaForScale(5f), 0.001f)
        assertEquals(-1f, CarSurfaceGeometry.zoomDeltaForScale(0.1f), 0.001f)
        assertEquals(0f, CarSurfaceGeometry.zoomDeltaForScale(Float.NaN), 0f)
        assertEquals(-250f, CarSurfaceGeometry.flingScrollDistance(1_000f), 0.001f)
    }

    @Test
    fun v144_狀態列可見時minBottomPadding抬高底部padding_並受25百分比上限() {
        val w = 1860
        val h = 1066
        val area = SurfaceArea(620, 16, 1188, 1049)
        val base = CarSurfaceGeometry.layout(area, null, w, h, w, h, 1f)!!
        assertEquals(17, base.padding.bottom)
        val raised = CarSurfaceGeometry.layout(area, null, w, h, w, h, 1f, minBottomPaddingPx = 124)!!
        assertEquals(MapPadding(37, 16, 672, 124), raised.padding)
        assertEquals(h - 16 - 124, raised.metrics.visibleHeightPx)
        // 原始底部邊距已大於保留值時沿用原始值
        val bigger = CarSurfaceGeometry.layout(SurfaceArea(0, 20, 1280, 500), null, 1280, 720, 1280, 720, 1f, 87)!!
        assertEquals(180, bigger.padding.bottom)
        val normal = CarSurfaceGeometry.layout(SurfaceArea(0, 20, 1280, 700), null, 1280, 720, 1280, 720, 1f, 87)!!
        assertEquals(87, normal.padding.bottom)
        // 超過 25% H 時夾住
        val clamped = CarSurfaceGeometry.layout(SurfaceArea(0, 0, 1280, 720), null, 1280, 720, 1280, 720, 1f, 500)!!
        assertEquals(180, clamped.padding.bottom)
        // 負值視為 0
        val negative = CarSurfaceGeometry.layout(SurfaceArea(0, 0, 1280, 720), null, 1280, 720, 1280, 720, 1f, -5)!!
        assertEquals(0, negative.padding.bottom)
    }
}
