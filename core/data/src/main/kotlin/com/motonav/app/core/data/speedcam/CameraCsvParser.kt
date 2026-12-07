package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.SpeedCamera
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * 警政署 Dataset 7320「測速執法設置點」CSV 解析器。
 *
 * 完整實作 M0 實測資料清洗規則：
 * 1. 剝離 UTF-8 BOM (\uFEFF)
 * 2. 驗證第 1 列英文標頭，自動偵測並略過第 2 列中文標頭
 * 3. RFC 4180 欄位解析（支援雙引號）與全欄位 trim
 * 4. 座標合法區間檢查（lat 21.5..26.5, lng 118.0..122.5）與速限檢查
 * 5. 屏東雙向異速限拆成 2 筆單向紀錄（各帶正確速限）
 * 6. 標記 isHighway（國道公路警察局 169 筆）、isSectionSpeed（區間測速）、isRedLightCombo（兼闖紅燈）
 * 7. 修正錯字「台2已線」→「台2己線」，去除 RegionName 重複縣市前綴（54 筆）
 * 8. 匯入前對完全相同 (lat, lng, directionMode, primaryBearing, secondaryBearing, speedLimitKmh) 去重，保留同座標不同方向紀錄
 */
object CameraCsvParser {

    /** v1.6.0 升為 3：改用穩定 ID（來源＋身分鍵），觸發既有安裝重灌種子 */
    const val PARSER_VERSION: Int = 3

    private const val MIN_LAT = 21.5
    private const val MAX_LAT = 26.5
    private const val MIN_LNG = 118.0
    private const val MAX_LNG = 122.5
    private const val MIN_SPEED_KMH = 15
    private const val MAX_SPEED_KMH = 140

    data class ParseReport(
        val cameras: List<SpeedCamera>,
        val rawDataRowCount: Int,
        val skippedInvalidRows: Int,
        val deduplicatedRows: Int,
        val splitRowsAdded: Int,
        val contentSha256: String,
    )

    private data class DedupKey(
        val latBits: Long,
        val lngBits: Long,
        val modeName: String,
        val primaryBearing: Float?,
        val secondaryBearing: Float?,
        val speedLimitKmh: Int,
    )

    private val EXPECTED_HEADER_COLUMNS = listOf(
        "CityName",
        "RegionName",
        "Address",
        "DeptNm",
        "BranchNm",
        "Longitude",
        "Latitude",
        "direct",
        "limit",
    )

    fun parseBytes(bytes: ByteArray): ParseReport {
        val sha256 = sha256Hex(bytes)
        return parseStream(ByteArrayInputStream(bytes), sha256)
    }

    fun parseStream(inputStream: InputStream, precomputedSha256: String? = null): ParseReport {
        val bytes = inputStream.readBytes()
        val sha256 = precomputedSha256 ?: sha256Hex(bytes)

        // 嚴格 UTF-8 解碼：遇到非 UTF-8（如 Big5 或截斷亂碼）立刻失敗，避免匯入亂碼覆蓋既有資料
        val decodedText = decodeStrictUtf8(bytes)
        val content = if (decodedText.startsWith("\uFEFF")) decodedText.substring(1) else decodedText

        val records = parseCsvRecords(content)
        if (records.isEmpty()) {
            throw IllegalArgumentException("CSV 內容為空")
        }

        // 第 1 列必須為符合預期欄序的英文表頭
        val headerCols = records.first().map { it.trim() }
        validateHeader(headerCols)

        val result = mutableListOf<SpeedCamera>()
        /** 去重鍵 → [result] 索引 */
        val seenKeys = HashMap<DedupKey, Int>(2400)
        var rawDataRowCount = 0
        var skippedInvalidRows = 0
        var deduplicatedRows = 0
        var splitRowsAdded = 0
        var syntheticId = 1L

        for (recordIdx in 1 until records.size) {
            val cols = records[recordIdx]
            if (cols.all { it.isBlank() }) continue

            if (cols.size < 9) {
                skippedInvalidRows++
                continue
            }

            val c0 = cols[0].trim()
            val c5 = cols[5].trim()

            // 第 2 列中文標頭（設置縣市 或 經度欄非數字）
            if (recordIdx == 1 && (c0 == "設置縣市" || c5.toDoubleOrNull() == null)) {
                continue
            }

            rawDataRowCount++

            val rawCity = c0
            val rawRegion = cols[1].trim()
            val address = cols[2].trim()
            val deptName = cols[3].trim()
            val branchName = cols[4].trim()
            val lng = c5.toDoubleOrNull()
            val lat = cols[6].trim().toDoubleOrNull()
            val rawDirect = cols[7].trim()
            val baseLimit = cols[8].trim().toIntOrNull()

            if (lat == null || lng == null || baseLimit == null ||
                lat !in MIN_LAT..MAX_LAT || lng !in MIN_LNG..MAX_LNG ||
                baseLimit !in MIN_SPEED_KMH..MAX_SPEED_KMH
            ) {
                skippedInvalidRows++
                continue
            }

            val isHighway = deptName == "國道公路警察局" ||
                rawCity.startsWith("國道") ||
                rawCity == "台2已線" ||
                rawCity == "台2己線"

            val city = if (rawCity == "台2已線") "台2己線" else rawCity
            val district = cleanDistrict(city, rawRegion)
            val cell = GridSpec.cellOf(lat, lng)

            val normalizedEntries = DirectionNormalizer.normalize(rawDirect)
            if (normalizedEntries.size > 1) {
                splitRowsAdded += (normalizedEntries.size - 1)
            }

            val addressSectionFlag = address.contains("區間")
            val addressRedLightFlag = address.contains("闖紅燈")

            for (entry in normalizedEntries) {
                val effectiveLimit = (entry.speedLimitOverride ?: baseLimit)
                    .coerceIn(MIN_SPEED_KMH, MAX_SPEED_KMH)

                val key = DedupKey(
                    latBits = lat.toBits(),
                    lngBits = lng.toBits(),
                    modeName = entry.mode.name,
                    primaryBearing = entry.primaryBearing,
                    secondaryBearing = entry.secondaryBearing,
                    speedLimitKmh = effectiveLimit,
                )
                val duplicateIndex = seenKeys[key]
                if (duplicateIndex != null) {
                    // 同座標重複列中只有後者標示區間測速時，保留區間資訊（地址含里程）
                    val kept = result[duplicateIndex]
                    if (!kept.isSectionSpeed && (entry.isSectionSpeed || addressSectionFlag)) {
                        result[duplicateIndex] = kept.copy(
                            isSectionSpeed = true,
                            address = address,
                            rawDirection = rawDirect,
                        )
                    }
                    deduplicatedRows++
                    continue
                }

                seenKeys[key] = result.size
                result.add(
                    SpeedCamera(
                        id = syntheticId++,
                        lat = lat,
                        lng = lng,
                        gridLat = cell.gridLat,
                        gridLng = cell.gridLng,
                        directionMode = entry.mode,
                        primaryBearing = entry.primaryBearing,
                        secondaryBearing = entry.secondaryBearing,
                        dirConfidence = entry.confidence,
                        speedLimitKmh = effectiveLimit,
                        isHighway = isHighway,
                        isSectionSpeed = entry.isSectionSpeed || addressSectionFlag,
                        isRedLightCombo = entry.isRedLightCombo || addressRedLightFlag,
                        city = city,
                        district = district,
                        address = address,
                        deptName = deptName,
                        branchName = branchName,
                        rawDirection = rawDirect,
                    ),
                )
            }
        }

        return ParseReport(
            cameras = result,
            rawDataRowCount = rawDataRowCount,
            skippedInvalidRows = skippedInvalidRows,
            deduplicatedRows = deduplicatedRows,
            splitRowsAdded = splitRowsAdded,
            contentSha256 = sha256,
        )
    }

    internal fun decodeStrictUtf8(bytes: ByteArray): String {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("CSV 檔案非合法 UTF-8 編碼，拒絕匯入以保留既有資料", e)
        }
    }

    internal fun validateHeader(headerCols: List<String>) {
        if (headerCols.size < EXPECTED_HEADER_COLUMNS.size) {
            throw IllegalArgumentException(
                "CSV 表頭欄位數不足（預期至少 ${EXPECTED_HEADER_COLUMNS.size} 欄，實際 ${headerCols.size} 欄）",
            )
        }
        for (i in EXPECTED_HEADER_COLUMNS.indices) {
            val expected = EXPECTED_HEADER_COLUMNS[i]
            val actual = headerCols[i]
            if (!actual.equals(expected, ignoreCase = true)) {
                throw IllegalArgumentException(
                    "CSV 表頭第 ${i + 1} 欄格式不符（預期 $expected，實際 $actual）",
                )
            }
        }
    }

    /**
     * RFC 4180 狀態機解析，完整支援雙引號欄位與引號內換行。
     */
    internal fun parseCsvRecords(content: String): List<List<String>> {
        val records = ArrayList<List<String>>(2048)
        var fields = ArrayList<String>(10)
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = content.length

        while (i < len) {
            val ch = content[i]
            when {
                inQuotes -> {
                    if (ch == '"') {
                        if (i + 1 < len && content[i + 1] == '"') {
                            current.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        current.append(ch)
                    }
                }
                ch == '"' -> inQuotes = true
                ch == ',' -> {
                    fields.add(current.toString())
                    current.setLength(0)
                }
                ch == '\r' -> {
                    if (i + 1 < len && content[i + 1] == '\n') {
                        i++
                    }
                    fields.add(current.toString())
                    current.setLength(0)
                    if (fields.size > 1 || fields[0].isNotBlank()) {
                        records.add(fields)
                    }
                    fields = ArrayList(10)
                }
                ch == '\n' -> {
                    fields.add(current.toString())
                    current.setLength(0)
                    if (fields.size > 1 || fields[0].isNotBlank()) {
                        records.add(fields)
                    }
                    fields = ArrayList(10)
                }
                else -> current.append(ch)
            }
            i++
        }

        if (fields.isNotEmpty() || current.isNotEmpty()) {
            fields.add(current.toString())
            if (fields.size > 1 || fields[0].isNotBlank()) {
                records.add(fields)
            }
        }
        return records
    }

    internal fun cleanDistrict(city: String, rawRegion: String): String {
        val region = rawRegion.trim()
        if (region.isEmpty()) return ""
        return if (city.isNotEmpty() && region.startsWith(city)) {
            region.removePrefix(city).trim()
        } else {
            region
        }
    }

    internal fun parseCsvLine(line: String): List<String> {
        val fields = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                inQuotes -> {
                    if (ch == '"') {
                        if (i + 1 < line.length && line[i + 1] == '"') {
                            current.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        current.append(ch)
                    }
                }
                ch == '"' -> inQuotes = true
                ch == ',' -> {
                    fields.add(current.toString())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
            i++
        }
        fields.add(current.toString())
        return fields
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            hex.append(((b.toInt() ushr 4) and 0xF).toString(16))
            hex.append((b.toInt() and 0xF).toString(16))
        }
        return hex.toString()
    }
}
