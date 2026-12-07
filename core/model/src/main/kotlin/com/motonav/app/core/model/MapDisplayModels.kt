package com.motonav.app.core.model

/**
 * M3.1-T1：2D 正俯視地圖朝向模式（手機與車機共用、DataStore 持久化）。
 */
enum class MapOrientationMode(
    /** 車機 ActionStrip / 手機快捷鈕顯示 */
    val shortLabel: String,
    /** 設定頁與 Toast 完整說明 */
    val displayName: String,
) {
    /** 預設：2D 正俯視，依行進方向自動旋轉（車頭永遠朝上） */
    HEADING_UP("車頭朝上", "行進方向朝上（2D 俯視）"),

    /** 2D 正俯視，正北永遠固定在上方 */
    NORTH_UP("正北朝上", "正北永遠朝上（2D 俯視）"),
    ;

    fun toggled(): MapOrientationMode =
        if (this == HEADING_UP) NORTH_UP else HEADING_UP

    companion object {
        val DEFAULT: MapOrientationMode = HEADING_UP

        /** 毀損或未知字串安全降級回預設 */
        fun fromStorage(raw: String?): MapOrientationMode =
            raw?.let { value -> entries.firstOrNull { it.name == value } } ?: DEFAULT
    }
}
