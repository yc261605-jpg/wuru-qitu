package com.motonav.app.core.model

/**
 * 示範／測試用地點（v1.6.0 T10）。
 *
 * 主程式的示範目的地、模擬演練搜尋中心，以及所有測試的假地點與假相機行政區，
 * 一律引用這裡，不得在其他檔案寫死座標或地名。
 * 公開版匯出（scripts/export-public-repo.ps1）只覆寫本檔即可換成其他示範地點。
 */
object DemoLocations {
    /** 示範目的地（M1 驗證點）名稱 */
    const val STATION_NAME = "台北車站"

    /** 示範地點的鄉鎮簡稱（搜尋關鍵字等測試用） */
    const val TOWN = "台北"

    const val STATION_LAT = 25.0478
    const val STATION_LNG = 121.5170

    /** 郵遞區號（Places 假回應的 formattedAddress 前綴） */
    const val POSTAL_CODE = "100"

    const val STATION_ADDRESS = "臺北市中正區北平西路3號"

    const val STATION_ADDRESS_WITH_COUNTRY = "台灣" + STATION_ADDRESS
    const val FORMATTED_STATION_ADDRESS = POSTAL_CODE + STATION_ADDRESS_WITH_COUNTRY

    val STATION_POINT: GeoPoint get() = GeoPoint(STATION_LAT, STATION_LNG)

    /** 測試假相機的行政區與承辦單位 */
    const val CITY = "臺北市"
    const val DISTRICT = "中正區"
    const val STATION_STREET = CITY + DISTRICT + "北平西路"
    const val POLICE_DEPT = "臺北市警察局"
    const val POLICE_BRANCH = "中正第一分局"

    /** 舊版 M1 假種子（升級時由 FavoriteRepository 清除；測試也引用） */
    const val LEGACY_SEED_LABEL = "國立中正紀念堂"
    const val LEGACY_SHORT_NAME = "中正紀念堂"
    const val LEGACY_SEED_DISTRICT = "臺北市中正區"
    const val LEGACY_SEED_ADDRESS = "臺北市中正區中山南路21號"
    const val LEGACY_SEED_LAT = 25.0346
    const val LEGACY_SEED_LNG = 121.5219
}
