package com.motonav.app.core.navapi

import java.util.Locale

/** v1.4.3：車機 viewport 診斷快照的純邏輯（預期中心、單行 Log 格式、低噪音節流），可純 JVM 測試 */
object CarViewportDiagnostics {
    const val LOG_TAG = "MotoNavCarViewport"

    /** 快照與 Log 的最短節流間隔 */
    const val MIN_INTERVAL_MS = 3_000L

    /** 依套用的 padding 推得自車預期水平中心（px） */
    fun expectedCenterX(padding: MapPadding, widthPx: Int): Int = (padding.left + widthPx - padding.right) / 2

    fun formatLogLine(s: CarViewportDiagnosticSnapshot): String = buildString {
        append("surface=").append(s.surfaceWidthPx).append('x').append(s.surfaceHeightPx)
        append(" dpi=").append(s.reportedDpi).append("->").append(s.effectiveDpi)
        append('(').append(String.format(Locale.US, "%.2f", s.density)).append(')')
        append(" view=").append(s.viewWidthPx).append('x').append(s.viewHeightPx)
        append(" rawVis=").append(s.rawVisibleArea.format())
        append(" rawStb=").append(s.rawStableArea.format())
        val p = s.appliedPadding
        append(" pad=[").append(p.left).append(',').append(p.top).append(',')
            .append(p.right).append(',').append(p.bottom).append(']')
        append(" expCX=").append(s.expectedCenterXPx)
        append(" follow=").append(s.cameraFollowActive)
        append(" synced=").append(s.paddingSyncedAfterNavReady)
        append(" zoom=").append(s.targetZoom?.let { String.format(Locale.US, "%.2f", it) } ?: "-")
        append(" vehXY=(").append(s.vehicleScreenX ?: "-").append(',').append(s.vehicleScreenY ?: "-").append(')')
    }

    private fun SurfaceArea?.format(): String =
        if (this == null) "null" else "[$left,$top,$right,$bottom]"
}

/**
 * v1.4.3：車機 viewport Log 低噪音閘門（非執行緒安全，由主執行緒使用）。
 * 只在關鍵欄位（忽略時間戳）變動時輸出；版面幾何（Surface／View／區域／padding）變動立即輸出，
 * 其餘欄位（跟車、同步、倍率、自車座標）變動至少間隔 [CarViewportDiagnostics.MIN_INTERVAL_MS]。
 */
class CarViewportLogGate(private val minIntervalMs: Long = CarViewportDiagnostics.MIN_INTERVAL_MS) {
    private var lastLogged: CarViewportDiagnosticSnapshot? = null
    private var lastLoggedAtMs: Long = 0L

    fun shouldLog(snapshot: CarViewportDiagnosticSnapshot, nowMs: Long): Boolean {
        val last = lastLogged
        val pass = when {
            last == null -> true
            snapshot.copy(updatedAtMs = 0L) == last.copy(updatedAtMs = 0L) -> false
            geometryKey(snapshot) != geometryKey(last) -> true
            else -> nowMs - lastLoggedAtMs >= minIntervalMs
        }
        if (pass) {
            lastLogged = snapshot
            lastLoggedAtMs = nowMs
        }
        return pass
    }

    fun reset() {
        lastLogged = null
        lastLoggedAtMs = 0L
    }

    private fun geometryKey(s: CarViewportDiagnosticSnapshot) = listOf(
        s.surfaceWidthPx, s.surfaceHeightPx, s.viewWidthPx, s.viewHeightPx,
        s.rawVisibleArea, s.rawStableArea, s.appliedPadding,
    )
}

/** v1.4.3：地圖畫布提供給 viewport 診斷快照的即時狀態（由渲染器於主執行緒取樣） */
data class CarCanvasDiagnosticSample(
    val cameraFollowActive: Boolean,
    val paddingSyncedAfterNavReady: Boolean,
    val targetZoom: Float?,
    val vehicleScreenX: Int?,
    val vehicleScreenY: Int?,
)
