package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.CameraSource
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * v1.6.0 各測速資料來源的抓取規格：data.gov.tw datasetId、metadata 網址、備援下載網址、
 * 下載白名單（每來源各自一份）與匯入防呆門檻。
 *
 * 白名單一律要求 HTTPS；[allowedExactHosts] 比對完整主機名，[allowedHostSuffixes] 僅為 7320 維持舊版相容
 * （`moi.gov.tw`、`npa.gov.tw` 子網域）。重新導向後的最終網址也必須通過同一份白名單。
 *
 * 公路局 169929「省道測速取締圖資」刻意不列入：下載端點需 JS／hCaptcha 人機驗證，且內容是警 52 標誌牌
 * （不是相機位置、沒有速限）。需同時符合「端點可直接 GET 取得 CSV」與「公路局提供含速限的相機資料集」才重新評估。
 */
data class CameraSourceSpec(
    val source: CameraSource,
    val datasetId: Int,
    val metadataUrl: String,
    /** 7320 的固定資源網址；13940 檔名帶日期、每次更新都會變，因此為 null（metadata 失敗即視為該來源失敗） */
    val fallbackDownloadUrl: String?,
    val allowedExactHosts: Set<String>,
    val allowedHostSuffixes: Set<String> = emptySet(),
    val minValidCount: Int,
    val minRetentionRatio: Double = 0.70,
    val maxSkippedRatio: Double = 0.15,
    /** 下載內容是 ZIP（內含 CSV），需經 [SafeZipReader] 解壓 */
    val zipped: Boolean = false,
) {
    fun isAllowedUrl(rawUrl: String): Boolean {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
        return isAllowedUrl(parsed)
    }

    fun isAllowedUrl(url: HttpUrl): Boolean {
        if (!url.isHttps) return false
        val host = url.host.lowercase()
        if (host in allowedExactHosts) return true
        return allowedHostSuffixes.any { suffix ->
            host == suffix || host.endsWith(".$suffix")
        }
    }

    companion object {
        const val DATA_GOV_TW_HOST: String = "data.gov.tw"

        val NPA_7320: CameraSourceSpec = CameraSourceSpec(
            source = CameraSource.NPA_7320,
            datasetId = 7320,
            metadataUrl = "https://data.gov.tw/api/v2/rest/dataset/7320",
            fallbackDownloadUrl = CameraRepository.DEFAULT_CSV_URL,
            allowedExactHosts = setOf(DATA_GOV_TW_HOST, "opdadm.moi.gov.tw"),
            allowedHostSuffixes = setOf("moi.gov.tw", "npa.gov.tw"),
            minValidCount = 1_000,
        )

        val NPA_HWY_13940: CameraSourceSpec = CameraSourceSpec(
            source = CameraSource.NPA_HWY_13940,
            datasetId = 13940,
            metadataUrl = "https://data.gov.tw/api/v2/rest/dataset/13940",
            fallbackDownloadUrl = null,
            allowedExactHosts = setOf(DATA_GOV_TW_HOST, "www.tgos.tw"),
            minValidCount = 100,
            zipped = true,
        )

        /** 依優先序排列（主來源在前） */
        val ALL: List<CameraSourceSpec> = listOf(NPA_7320, NPA_HWY_13940).sortedBy { it.source.priority }

        fun of(source: CameraSource): CameraSourceSpec = ALL.first { it.source == source }
    }
}
