package com.motonav.app.core.data.speedcam

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * 有大小上限的 ZIP 解壓（v1.6.0，13940 國道測速 ZIP 用）。
 *
 * - ZIP 本身 ≤ [maxZipBytes]，單一 entry 解壓後 ≤ [maxEntryBytes]，entry 數 ≤ [maxEntries]
 * - 全程在記憶體處理、不寫磁碟，因此沒有 zip-slip 風險
 * - entry 名稱以 ISO-8859-1 讀取：官方 ZIP 的中文檔名是 Big5 且未標 UTF-8 旗標，
 *   用預設 UTF-8 會直接拋例外；檔名只用來判斷副檔名，不需要正確解碼
 * - 解壓大小一律以實際讀出的位元組計算，不信任 ZIP 標頭宣告的 size（防 ZIP bomb）
 */
class SafeZipReader(
    private val maxZipBytes: Int = MAX_ZIP_BYTES,
    private val maxEntryBytes: Int = MAX_ENTRY_BYTES,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    data class CsvEntry(val name: String, val bytes: ByteArray)

    /**
     * 取第一個表頭含 [headerMarker] 的 `.csv` entry。
     * @throws java.io.IOException ZIP 超過上限、格式損壞，或找不到符合的 CSV
     */
    fun extractCsv(zipBytes: ByteArray, headerMarker: String = HIGHWAY_HEADER_MARKER): CsvEntry {
        if (zipBytes.size > maxZipBytes) {
            throw ZipException("ZIP 檔超過大小上限（${zipBytes.size} > $maxZipBytes bytes）")
        }
        var entryCount = 0
        ZipInputStream(ByteArrayInputStream(zipBytes), StandardCharsets.ISO_8859_1).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                if (entryCount > maxEntries) {
                    throw ZipException("ZIP entry 數超過上限（> $maxEntries）")
                }
                if (entry.isDirectory) continue
                val bytes = readBounded(zip)
                if (entry.name.lowercase().endsWith(".csv") && headerContains(bytes, headerMarker)) {
                    return CsvEntry(entry.name, bytes)
                }
            }
        }
        if (entryCount == 0) throw ZipException("不是有效的 ZIP 檔或內容為空")
        throw ZipException("ZIP 內找不到表頭含「$headerMarker」的 CSV")
    }

    private fun readBounded(zip: ZipInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxEntryBytes) {
                throw ZipException("ZIP entry 解壓後超過大小上限（> $maxEntryBytes bytes）")
            }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun headerContains(bytes: ByteArray, marker: String): Boolean {
        // 只看第一列；寬鬆解碼（亂碼以替代字元表示），真正的嚴格 UTF-8 檢查交給 CSV 解析器
        val head = String(bytes, 0, minOf(bytes.size, HEADER_PEEK_BYTES), StandardCharsets.UTF_8)
        val firstLine = head.lineSequence().firstOrNull().orEmpty()
        return firstLine.contains(marker)
    }

    companion object {
        const val MAX_ZIP_BYTES: Int = 2 * 1024 * 1024
        const val MAX_ENTRY_BYTES: Int = 5 * 1024 * 1024
        const val MAX_ENTRIES: Int = 10
        const val HIGHWAY_HEADER_MARKER: String = "座標緯度"
        private const val HEADER_PEEK_BYTES = 4 * 1024
    }
}
