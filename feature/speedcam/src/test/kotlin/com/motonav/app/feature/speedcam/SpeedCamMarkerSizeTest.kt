package com.motonav.app.feature.speedcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3.1-T2：車機渲染 DPI 抬升後，地圖測速標記尺寸需夾在 [72, 144] px。
 */
class SpeedCamMarkerSizeTest {

    @Test
    fun markerSize_scalesWithDensity_withinBounds() {
        // 320 dpi（density 2.0）：40/44/48 dp → 80/88/96 px
        assertEquals(80, SpeedCamMarkerRenderer.markerSizePx(40f, 2.0f))
        assertEquals(96, SpeedCamMarkerRenderer.markerSizePx(48f, 2.0f))
        // 440 dpi（density 2.75）：48 dp → 132 px，仍在上限內
        assertEquals(132, SpeedCamMarkerRenderer.markerSizePx(48f, 2.75f))
    }

    @Test
    fun markerSize_clampedToMinAndMax() {
        assertEquals(SpeedCamMarkerRenderer.MIN_MARKER_PX, SpeedCamMarkerRenderer.markerSizePx(40f, 1.0f))
        // 480 dpi（density 3.0）：48 dp → 144 px（恰為上限）
        assertEquals(144, SpeedCamMarkerRenderer.markerSizePx(48f, 3.0f))
        // 極高密度不得超過上限
        assertEquals(SpeedCamMarkerRenderer.MAX_MARKER_PX, SpeedCamMarkerRenderer.markerSizePx(48f, 4.0f))
        assertEquals(144, SpeedCamMarkerRenderer.MAX_MARKER_PX)
        for (density in listOf(0.5f, 1f, 1.5f, 2f, 2.75f, 3f, 3.5f, 4f, 10f)) {
            for (dp in listOf(40f, 44f, 48f)) {
                val px = SpeedCamMarkerRenderer.markerSizePx(dp, density)
                assertTrue("dp=$dp density=$density px=$px", px in 72..144)
            }
        }
    }
}
