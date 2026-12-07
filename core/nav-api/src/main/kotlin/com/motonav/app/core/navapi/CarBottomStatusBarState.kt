package com.motonav.app.core.navapi

import com.motonav.app.core.model.CameraType

/**
 * v1.4.4：車機底部整合狀態列內容（純資料，雙變體 Presentation Overlay 共用）。
 * - [trip]：導航中「時間路程」膠囊（左側圓形 X 取消鍵＋剩餘時間／抵達時刻·剩餘距離）
 * - [speedCam]：測速提醒膠囊（左側大號限速圓牌＋倒數／區間均速文案）
 * 兩者皆為 null 時整條隱藏，地圖不保留底部空間。
 */
data class CarBottomStatusBarState(
    val trip: CarTripStatus? = null,
    val speedCam: CarSpeedCamStatus? = null,
    val darkMode: Boolean = false,
) {
    val isVisible: Boolean get() = trip != null || speedCam != null
}

data class CarTripStatus(
    val primaryText: String,
    val secondaryText: String,
    val showCancelButton: Boolean = true,
)

data class CarSpeedCamStatus(
    val speedLimitKmh: Int,
    val cameraType: CameraType,
    val primaryText: String,
    val secondaryText: String,
    val isOverspeed: Boolean,
)
