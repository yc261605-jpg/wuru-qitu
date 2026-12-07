package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.SpeedCamera

/**
 * 警政署 Dataset 13940「國道公路固定式測速照相地點」CSV 解析器（v1.6.0 第二來源）。
 *
 * 表頭：`設備編號、型式、縣市、行政區、設置區域描述、設置地點、取締項目、座標緯度、座標經度、拍攝方向、速限、管轄單位、備註`
 * 欄位以「表頭名稱」定位，不依賴欄序；必要欄缺少即拋錯（保留既有資料）。
 *
 * 對照（規格 §1.3）：
 * - 座標緯度／座標經度 → lat／lng（合法範圍同 7320）
 * - 拍攝方向 → [DirectionNormalizer.normalize]
 * - 速限 → 15..140
 * - isSectionSpeed＝型式／取締項目（或方向、地點）含「區間」；isRedLightCombo＝取締項目含「闖紅燈」
 * - 縣市／行政區 → city／district（實測為空，允許空值）
 * - 設置地點 → address；管轄單位 → branchName；deptName 固定為 [DEPT_NAME]
 * - isHighway＝true；source＝[CameraSource.NPA_HWY_13940]
 *
 * id 先給 1..n 暫用；正式寫入前由合併器改為穩定 ID。
 */
object HighwayCameraCsvParser {

    const val DEPT_NAME: String = "內政部警政署國道公路警察局"

    private const val MIN_LAT = 21.5
    private const val MAX_LAT = 26.5
    private const val MIN_LNG = 118.0
    private const val MAX_LNG = 122.5
    private const val MIN_SPEED_KMH = 15
    private const val MAX_SPEED_KMH = 140

    private const val COL_TYPE = "型式"
    private const val COL_CITY = "縣市"
    private const val COL_DISTRICT = "行政區"
    private const val COL_ADDRESS = "設置地點"
    private const val COL_ENFORCEMENT = "取締項目"
    private const val COL_LAT = "座標緯度"
    private const val COL_LNG = "座標經度"
    private const val COL_DIRECTION = "拍攝方向"
    private const val COL_LIMIT = "速限"
    private const val COL_BRANCH = "管轄單位"

    private val REQUIRED_COLUMNS = listOf(COL_ADDRESS, COL_LAT, COL_LNG, COL_DIRECTION, COL_LIMIT)

    private data class DedupKey(
        val latBits: Long,
        val lngBits: Long,
        val modeName: String,
        val primaryBearing: Float?,
        val secondaryBearing: Float?,
        val speedLimitKmh: Int,
    )

    /** 解析 ZIP 內取出的 CSV 位元組；`contentSha256` 為 CSV 本身（非 ZIP）的雜湊 */
    fun parseBytes(bytes: ByteArray): CameraCsvParser.ParseReport {
        val sha256 = CameraCsvParser.sha256Hex(bytes)
        val decoded = CameraCsvParser.decodeStrictUtf8(bytes)
        val content = if (decoded.startsWith("﻿")) decoded.substring(1) else decoded

        val records = CameraCsvParser.parseCsvRecords(content)
        if (records.isEmpty()) throw IllegalArgumentException("國道測速 CSV 內容為空")

        val header = records.first().map { it.trim().removePrefix("﻿") }
        val index = header.withIndex().associate { (i, name) -> name to i }
        val missing = REQUIRED_COLUMNS.filter { it !in index }
        if (missing.isNotEmpty()) {
            throw IllegalArgumentException("國道測速 CSV 表頭不符（缺少欄位：${missing.joinToString("、")}）")
        }

        fun List<String>.col(name: String): String {
            val i = index[name] ?: return ""
            return if (i < size) this[i].trim() else ""
        }

        val result = mutableListOf<SpeedCamera>()
        val seen = HashSet<DedupKey>()
        var rawDataRowCount = 0
        var skippedInvalidRows = 0
        var deduplicatedRows = 0
        var splitRowsAdded = 0
        var syntheticId = 1L

        for (recordIdx in 1 until records.size) {
            val cols = records[recordIdx]
            if (cols.all { it.isBlank() }) continue
            rawDataRowCount++

            val lat = cols.col(COL_LAT).toDoubleOrNull()
            val lng = cols.col(COL_LNG).toDoubleOrNull()
            val baseLimit = cols.col(COL_LIMIT).toIntOrNull()
            if (lat == null || lng == null || baseLimit == null ||
                lat !in MIN_LAT..MAX_LAT || lng !in MIN_LNG..MAX_LNG ||
                baseLimit !in MIN_SPEED_KMH..MAX_SPEED_KMH
            ) {
                skippedInvalidRows++
                continue
            }

            val type = cols.col(COL_TYPE)
            val enforcement = cols.col(COL_ENFORCEMENT)
            val address = cols.col(COL_ADDRESS)
            val rawDirect = cols.col(COL_DIRECTION)
            val sectionFlag = type.contains("區間") || enforcement.contains("區間") || address.contains("區間")
            val redLightFlag = enforcement.contains("闖紅燈")
            val cell = GridSpec.cellOf(lat, lng)

            val entries = DirectionNormalizer.normalize(rawDirect)
            if (entries.size > 1) splitRowsAdded += entries.size - 1

            for (entry in entries) {
                val limit = (entry.speedLimitOverride ?: baseLimit).coerceIn(MIN_SPEED_KMH, MAX_SPEED_KMH)
                val key = DedupKey(
                    lat.toBits(), lng.toBits(), entry.mode.name,
                    entry.primaryBearing, entry.secondaryBearing, limit,
                )
                if (!seen.add(key)) {
                    deduplicatedRows++
                    continue
                }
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
                        speedLimitKmh = limit,
                        isHighway = true,
                        isSectionSpeed = entry.isSectionSpeed || sectionFlag,
                        isRedLightCombo = entry.isRedLightCombo || redLightFlag,
                        city = cols.col(COL_CITY),
                        district = cols.col(COL_DISTRICT),
                        address = address,
                        deptName = DEPT_NAME,
                        branchName = cols.col(COL_BRANCH),
                        rawDirection = rawDirect,
                        source = CameraSource.NPA_HWY_13940,
                    ),
                )
            }
        }

        return CameraCsvParser.ParseReport(
            cameras = result,
            rawDataRowCount = rawDataRowCount,
            skippedInvalidRows = skippedInvalidRows,
            deduplicatedRows = deduplicatedRows,
            splitRowsAdded = splitRowsAdded,
            contentSha256 = sha256,
        )
    }
}
