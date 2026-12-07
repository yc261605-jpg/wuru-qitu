package com.motonav.app.core.model

/**
 * v1.6.0 測速資料來源。
 *
 * - [key] 即 `dataset_meta.datasetKey`，7320 沿用既有 DATASET_KEY，舊安裝升級後不必搬資料。
 * - [priority] 越小越優先：合併去重時以優先序高者為準（7320 為主來源）。
 *
 * 公路局 169929「省道測速取締圖資」不接：官方下載端點需人機驗證，且內容為警 52 標誌牌（非相機、無速限）。
 * 重新評估條件（須同時成立）：① thb.gov.tw 下載端點免 JS／人機驗證即可直接 GET 取得 CSV；
 * ② 公路局提供正式「相機」資料集且含速限欄。
 */
enum class CameraSource(
    val key: String,
    val label: String,
    val priority: Int,
) {
    NPA_7320("speed_camera_npa_7320", "警政署 全國測速", 0),
    NPA_HWY_13940("speed_camera_npa_13940", "警政署 國道測速", 1),
    ;

    companion object {
        /** DB 字串 → 列舉；未知值（含舊資料）一律視為主來源 7320 */
        fun fromName(raw: String?): CameraSource =
            entries.firstOrNull { it.name == raw } ?: NPA_7320
    }
}

/** 一次更新前後的差異統計（以穩定 ID = 來源＋身分鍵比對）。 */
data class CameraDatasetDiff(
    val addedCount: Int,
    val removedCount: Int,
    val modifiedCount: Int,
    val totalCount: Int,
    /** 前 5 筆新增地點，先依來源優先序、再依地址排序，確保順序穩定 */
    val sampleAddedAddresses: List<String>,
) {
    val hasChanges: Boolean
        get() = addedCount + removedCount + modifiedCount > 0
}

/** 單一來源本次抓取的結果。 */
sealed interface SourceUpdateOutcome {
    val source: CameraSource

    data class Fresh(
        override val source: CameraSource,
        val cameras: List<SpeedCamera>,
        val meta: DatasetMeta,
    ) : SourceUpdateOutcome

    data class Unchanged(
        override val source: CameraSource,
        val reason: String,
    ) : SourceUpdateOutcome

    /** 失敗時保留該來源的舊資料 */
    data class Failed(
        override val source: CameraSource,
        val message: String,
    ) : SourceUpdateOutcome
}
