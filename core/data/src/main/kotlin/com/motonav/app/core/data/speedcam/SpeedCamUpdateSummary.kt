package com.motonav.app.core.data.speedcam

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * v1.6.0（規格 §2.10）：上次測速資料更新的摘要，存在 [SpeedCamPreferencesRepository]
 * （key `speedcam_last_update_summary`），App 冷啟動後仍可顯示。
 */
@Serializable
data class SpeedCamUpdateSummary(
    /** SpeedCamUpdateUiState.Phase 名稱 */
    val phase: String,
    val checkedAtMs: Long,
    val message: String,
    val addedCount: Int? = null,
    val removedCount: Int? = null,
    val modifiedCount: Int? = null,
    val totalCount: Int? = null,
    val sampleAddedAddresses: List<String> = emptyList(),
    val sources: List<Source> = emptyList(),
) {
    @Serializable
    data class Source(
        val label: String,
        /** SourceStatus 名稱 */
        val status: String,
        val rowCount: Int? = null,
        val remoteModifiedDate: String? = null,
        val message: String = "",
    )

    fun encode(): String = JSON.encodeToString(serializer(), this)

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }

        /** 解析失敗（格式損毀或舊版）回 null，視同沒有摘要 */
        fun decodeOrNull(raw: String?): SpeedCamUpdateSummary? =
            raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSON.decodeFromString(serializer(), it) }.getOrNull() }
    }
}
