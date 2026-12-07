package com.motonav.app.core.data.speedcam

import kotlin.math.floor

/**
 * 台灣地區（北緯 22°–25°）約 1 km × 1 km 空間網格規格。
 * 匯入與查詢共用同一函式，確保邊界一致。
 */
object GridSpec {
    const val LAT_CELL_DEG: Double = 0.009   // ≈ 1.00 km
    const val LNG_CELL_DEG: Double = 0.0098  // 北緯 22°–25° ≈ 0.99–1.01 km

    data class GridCell(val gridLat: Int, val gridLng: Int)

    fun cellOf(lat: Double, lng: Double): GridCell = GridCell(
        gridLat = floor(lat / LAT_CELL_DEG).toInt(),
        gridLng = floor(lng / LNG_CELL_DEG).toInt(),
    )
}
