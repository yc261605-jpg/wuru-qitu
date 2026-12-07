package com.motonav.app.core.navapi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.model.VehicleIconColor
import com.motonav.app.core.model.VehicleIconStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v1.5.1：無圓框高解析自車圖示（66×143 px 直式、PNG 透明素材、向量降級、不畫圓盤底座）與 WaypointMarkerRenderer 驗證。
 * 使用 Robolectric 原生繪圖模式，才能實際讀回 PNG 與 Canvas 繪製後的像素 alpha。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VehicleIconRendererTest {

    private val bikeStyles = listOf(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconStyle.RED_TITANIUM_MOTO)

    @Test
    fun carDensity275_yields66x143PortraitBike() {
        assertEquals(143, VehicleIconRenderer.computeBikeHeightPx(2.75f))
        assertEquals(66, VehicleIconRenderer.computeBikeWidthPx(143))
        val renderer = VehicleIconRenderer(density = 2.75f)
        for (style in VehicleIconStyle.entries) {
            val bmp = renderer.render(style, VehicleIconColor.PURPLE, darkMode = true)
            assertEquals(66, bmp.width)
            assertEquals(143, bmp.height)
        }
    }

    @Test
    fun heightClampsBetween112And168Px_widthKeepsAspect046() {
        assertEquals(112, VehicleIconRenderer.computeBikeHeightPx(1.0f))
        assertEquals(168, VehicleIconRenderer.computeBikeHeightPx(5.0f))
        assertEquals(130, VehicleIconRenderer.computeBikeHeightPx(2.5f))
        assertEquals(52, VehicleIconRenderer.computeBikeWidthPx(112))
        assertEquals(77, VehicleIconRenderer.computeBikeWidthPx(168))
        assertEquals("寬度下限 28 px", 28, VehicleIconRenderer.computeBikeWidthPx(20))
    }

    @Test
    fun rendersAllStylesColorsAndThemes_withinPortraitBounds_withCacheHit() {
        val renderer = VehicleIconRenderer(density = 2.5f)
        val h = VehicleIconRenderer.computeBikeHeightPx(2.5f)
        val w = VehicleIconRenderer.computeBikeWidthPx(h)
        for (style in VehicleIconStyle.entries) {
            for (color in VehicleIconColor.entries) {
                for (darkMode in listOf(false, true)) {
                    val bmp = renderer.render(style = style, color = color, darkMode = darkMode)
                    assertNotNull(bmp)
                    assertFalse(bmp.isRecycled)
                    assertEquals(w, bmp.width)
                    assertEquals(h, bmp.height)
                }
            }
        }
        // 配色不再影響繪製：不同顏色同樣式同日夜 → 同一快取實例
        val first = renderer.render(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconColor.PURPLE, darkMode = false)
        val second = renderer.render(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconColor.BLUE, darkMode = false)
        assertSame("同樣式同日夜應直接命中快取", first, second)
        assertNotSame(first, renderer.render(VehicleIconStyle.PURPLE_CARBON_MOTO, VehicleIconColor.PURPLE, darkMode = true))
        assertTrue(renderer.cacheHitCountForTest() >= 1)
    }

    @Test
    fun bundledPngAssets_areTransparentAtCorners_andOpaqueAtCenter() {
        val renderer = VehicleIconRenderer(ApplicationProvider.getApplicationContext<Context>())
        for (style in bikeStyles) {
            val asset = renderer.loadBikeAsset(style)
            assertNotNull("$style 素材應可解碼", asset)
            asset!!
            assertEquals("$style 寬（inScaled = false）", 236, asset.width)
            assertEquals("$style 高（inScaled = false）", 512, asset.height)
            assertCornersTransparent(style.name, asset)
            assertEquals("$style 中心應不透明", 255, Color.alpha(asset.getPixel(asset.width / 2, asset.height / 2)))
        }
        assertEquals(null, renderer.loadBikeAsset(VehicleIconStyle.DEFAULT))
    }

    @Test
    @Config(qualifiers = "440dpi")
    fun contextRenderer_drawsPngBikeAt66x143_withTransparentCornersAndOpaqueCenter() {
        val renderer = VehicleIconRenderer(ApplicationProvider.getApplicationContext<Context>())
        for (style in bikeStyles) {
            for (darkMode in listOf(false, true)) {
                val bmp = renderer.render(style, VehicleIconColor.PURPLE, darkMode)
                val label = "$style dark=$darkMode"
                assertEquals(label, 66, bmp.width)
                assertEquals(label, 143, bmp.height)
                assertCornersTransparent(label, bmp)
                assertEquals("$label 中心應不透明", 255, Color.alpha(bmp.getPixel(bmp.width / 2, bmp.height / 2)))
                assertNoDiscBase(label, bmp)
            }
        }
    }

    @Test
    fun fallbackVectorBike_withoutContext_isBorderlessAndOpaqueAtCenter() {
        val renderer = VehicleIconRenderer(density = 2.75f)
        for (style in bikeStyles) {
            for (darkMode in listOf(false, true)) {
                val bmp = renderer.render(style, VehicleIconColor.PURPLE, darkMode)
                val label = "fallback $style dark=$darkMode"
                assertCornersTransparent(label, bmp)
                assertEquals("$label 中心應不透明", 255, Color.alpha(bmp.getPixel(bmp.width / 2, bmp.height / 2)))
                assertNoDiscBase(label, bmp)
            }
        }
        // DEFAULT（Picker 預覽箭頭）亦無圓框
        val arrow = renderer.render(VehicleIconStyle.DEFAULT, VehicleIconColor.PURPLE, darkMode = false)
        assertCornersTransparent("DEFAULT", arrow)
        assertNoDiscBase("DEFAULT", arrow)
    }

    @Test
    fun renderAtHeight_supportsLargePickerPreview() {
        val renderer = VehicleIconRenderer(ApplicationProvider.getApplicationContext<Context>())
        val bmp = renderer.renderAtHeight(VehicleIconStyle.RED_TITANIUM_MOTO, darkMode = true, heightPx = 264)
        assertEquals(264, bmp.height)
        assertEquals(121, bmp.width)
        assertCornersTransparent("preview", bmp)
    }

    @Test
    fun waypointMarkerRenderer_rendersNumberedStops1Through5_andCaches() {
        val renderer = WaypointMarkerRenderer(density = 2.5f)
        for (stop in 1..5) {
            val bmp = renderer.render(stop)
            assertFalse(bmp.isRecycled)
            assertTrue(bmp.width in 56..120)
            assertEquals(bmp.width, bmp.height)
            assertSame(bmp, renderer.render(stop))
        }
    }

    private fun assertCornersTransparent(label: String, bmp: Bitmap) {
        val corners = listOf(0 to 0, bmp.width - 1 to 0, 0 to bmp.height - 1, bmp.width - 1 to bmp.height - 1)
        for ((x, y) in corners) {
            assertEquals("$label 角落 ($x,$y) alpha 應為 0", 0, Color.alpha(bmp.getPixel(x, y)))
        }
    }

    /** 舊版 48dp 圓盤會在左右緣中段畫滿不透明底座；新版此處最多只有極淡陰影／光暈。 */
    private fun assertNoDiscBase(label: String, bmp: Bitmap) {
        val midY = bmp.height / 2
        for (x in listOf(0, bmp.width - 1)) {
            val a = Color.alpha(bmp.getPixel(x, midY))
            assertTrue("$label 左右緣中段 ($x,$midY) 不應有圓盤底座，alpha=$a", a <= 0x30)
        }
    }
}
