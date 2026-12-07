package com.motonav.app.core.model

/**
 * v1.5.0：精簡為 3 款。兩款寫實無圓框重機（PNG 素材）＋系統原生箭頭。
 * 舊版 SCOOTER / SPORT_MOTO / CRUISER 由 VehicleIconPreferencesRepository.resolveMigratedStyle 遷移。
 */
enum class VehicleIconStyle(val displayName: String) {
    PURPLE_CARBON_MOTO("紫電碳纖重機"),
    RED_TITANIUM_MOTO("賽道紅銀重機"),
    DEFAULT("系統原生箭頭"),
}

/**
 * v1.5.0 起寫實重機素材自帶配色，此枚舉不再影響繪製；保留以相容既有簽名與舊 DataStore 遷移判斷。
 */
enum class VehicleIconColor(
    val displayName: String,
    val fillArgb: Int,
    val strokeArgb: Int,
    val detailArgb: Int,
) {
    PURPLE("紫色", 0xFF9C27B0.toInt(), 0xFFFFFFFF.toInt(), 0xFFE1BEE7.toInt()),
    RED("紅色", 0xFFE53935.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFCDD2.toInt()),
    BLUE("藍色", 0xFF1E88E5.toInt(), 0xFFFFFFFF.toInt(), 0xFFBBDEFB.toInt()),
    GREEN("綠色", 0xFF43A047.toInt(), 0xFFFFFFFF.toInt(), 0xFFC8E6C9.toInt()),
    YELLOW("黃色", 0xFFFBC02D.toInt(), 0xFF212121.toInt(), 0xFFFFF9C4.toInt()),
    ORANGE("橘色", 0xFFFB8C00.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFE0B2.toInt()),
    WHITE("白色", 0xFFFAFAFA.toInt(), 0xFF37474F.toInt(), 0xFFCFD8DC.toInt()),
    BLACK("黑色", 0xFF212121.toInt(), 0xFFFFFFFF.toInt(), 0xFF90A4AE.toInt()),
}

data class VehicleIconPreferences(
    val style: VehicleIconStyle = VehicleIconStyle.PURPLE_CARBON_MOTO,
    val color: VehicleIconColor = VehicleIconColor.PURPLE,
) {
    val isCustomIcon: Boolean
        get() = style != VehicleIconStyle.DEFAULT

    fun summaryLabel(): String = style.displayName
}
