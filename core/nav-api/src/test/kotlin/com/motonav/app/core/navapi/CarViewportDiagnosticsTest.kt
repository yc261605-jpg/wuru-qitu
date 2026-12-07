package com.motonav.app.core.navapi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.4.3：車機 viewport 診斷快照格式與低噪音 Log 閘門 */
class CarViewportDiagnosticsTest {

    private fun snapshot(
        updatedAtMs: Long = 0L,
        padding: MapPadding = MapPadding(37, 16, 672, 17),
        follow: Boolean = true,
        vehX: Int? = 612,
    ) = CarViewportDiagnosticSnapshot(
        updatedAtMs = updatedAtMs,
        surfaceWidthPx = 1860,
        surfaceHeightPx = 1066,
        reportedDpi = 160,
        effectiveDpi = 440,
        density = 2.75f,
        viewWidthPx = 1860,
        viewHeightPx = 1066,
        rawVisibleArea = SurfaceArea(620, 16, 1188, 1049),
        rawStableArea = null,
        appliedPadding = padding,
        expectedCenterXPx = CarViewportDiagnostics.expectedCenterX(padding, 1860),
        cameraFollowActive = follow,
        paddingSyncedAfterNavReady = true,
        targetZoom = 17.4f,
        vehicleScreenX = vehX,
        vehicleScreenY = 800,
    )

    @Test
    fun 預期中心依padding推算() {
        assertEquals(612, CarViewportDiagnostics.expectedCenterX(MapPadding(37, 16, 672, 17), 1860))
        assertEquals(969, CarViewportDiagnostics.expectedCenterX(MapPadding(38, 16, 20, 17), 1920))
    }

    @Test
    fun 單行Log包含關鍵欄位() {
        assertEquals(
            "surface=1860x1066 dpi=160->440(2.75) view=1860x1066 rawVis=[620,16,1188,1049] rawStb=null " +
                "pad=[37,16,672,17] expCX=612 follow=true synced=true zoom=17.40 vehXY=(612,800)",
            CarViewportDiagnostics.formatLogLine(snapshot()),
        )
        assertTrue(CarViewportDiagnostics.formatLogLine(snapshot(vehX = null)).endsWith("vehXY=(-,800)"))
    }

    @Test
    fun Log閘門只在關鍵欄位變動時輸出且非幾何變動節流3秒() {
        val gate = CarViewportLogGate()
        assertTrue(gate.shouldLog(snapshot(updatedAtMs = 1L), 0L))
        // 只有時間戳不同：不輸出
        assertFalse(gate.shouldLog(snapshot(updatedAtMs = 2L), 5_000L))
        // 跟車狀態變動但未滿 3 秒：不輸出；滿 3 秒：輸出
        assertFalse(gate.shouldLog(snapshot(follow = false), 2_000L))
        assertTrue(gate.shouldLog(snapshot(follow = false), 3_000L))
        // padding 等幾何變動：立即輸出
        assertTrue(gate.shouldLog(snapshot(follow = false, padding = MapPadding(38, 16, 20, 17)), 3_100L))
        gate.reset()
        assertTrue(gate.shouldLog(snapshot(), 3_200L))
    }
}
