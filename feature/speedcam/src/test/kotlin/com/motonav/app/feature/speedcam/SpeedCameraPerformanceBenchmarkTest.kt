package com.motonav.app.feature.speedcam

import com.motonav.app.core.data.speedcam.CameraCsvParser
import com.motonav.app.core.data.speedcam.GridSpec
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.SpeedCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * M4 全量 1,911 筆測速資料效能基準測試（JVM）：
 * 1. 量測真實 speed_cameras_npa_7320.csv 全量解析 + 建立 1 km 網格索引耗時（驗收標準 < 3,000 ms）。
 * 2. 量測 1,000 次隨機台灣座標執行 9 格過濾 + CameraMatchEngine 比對的單次平均與 p95 耗時（驗收標準 < 50 ms）。
 */
class SpeedCameraPerformanceBenchmarkTest {

    @Test
    fun benchmark_full1911CsvParseAndGridIndex_and1000RandomTaiwanQueries() {
        val csvFile = findSeedCsvFile()
        assertTrue("找不到真實測速 CSV：${csvFile.absolutePath}", csvFile.exists())
        val csvBytes = csvFile.readBytes()

        // 1. 冷啟動量測：全量 CSV 解析 + 建立 1 km 網格索引
        val coldStartNs = System.nanoTime()
        val report = CameraCsvParser.parseBytes(csvBytes)
        val gridIndex: Map<GridSpec.GridCell, List<SpeedCamera>> = report.cameras.groupBy {
            GridSpec.GridCell(it.gridLat, it.gridLng)
        }
        val coldLoadMs = (System.nanoTime() - coldStartNs) / 1_000_000.0

        assertEquals("原始資料列應為 1911 筆", 1911, report.rawDataRowCount)
        assertTrue("索引格數應 > 0", gridIndex.isNotEmpty())

        // 額外跑 5 次熱啟動取平均，供對照參考
        val warmLoadTimesMs = DoubleArray(5) {
            val t0 = System.nanoTime()
            val r = CameraCsvParser.parseBytes(csvBytes)
            r.cameras.groupBy { GridSpec.GridCell(it.gridLat, it.gridLng) }
            (System.nanoTime() - t0) / 1_000_000.0
        }
        val warmAvgLoadMs = warmLoadTimesMs.average()

        // 2. 產生 1,000 筆固定種子台灣座標（500 筆全台灣均勻隨機 + 500 筆真實測速點 500m 內高密度情境）
        val rng = Random(20261203L)
        val cameras = report.cameras
        val sampleFixes = ArrayList<GeoFix>(1000)
        for (i in 0 until 1000) {
            val point = if (i < 500) {
                val lat = 21.95 + rng.nextDouble() * (25.29 - 21.95)
                val lng = 119.30 + rng.nextDouble() * (122.00 - 119.30)
                GeoPoint(lat, lng)
            } else {
                val baseCam = cameras[rng.nextInt(cameras.size)]
                val offsetBearing = rng.nextDouble() * 360.0
                val offsetDist = rng.nextDouble() * 500.0
                GeoMath.destinationPoint(baseCam.point, offsetBearing, offsetDist)
            }
            val heading = (rng.nextDouble() * 360.0).toFloat()
            val speedMps = (8.0 + rng.nextDouble() * 14.0).toFloat() // 28.8 ~ 79.2 km/h
            sampleFixes.add(
                GeoFix(
                    point = point,
                    bearingDeg = heading,
                    speedMps = speedMps,
                    accuracyM = 5f,
                    timeMs = 100_000L + i * 1_000L,
                ),
            )
        }

        // Warmup 50 次避免 JIT 編譯干擾極端值
        val warmupEngine = CameraMatchEngine()
        for (i in 0 until 50) {
            val fix = sampleFixes[i]
            val nearby = queryNineCells(gridIndex, fix.point.lat, fix.point.lng)
            warmupEngine.evaluate(fix, nearby)
        }

        // 正式量測 1,000 次（9 格過濾 + 比對）
        val engine = CameraMatchEngine()
        val queryLatenciesMs = DoubleArray(1000)
        var totalCandidatesScanned = 0L
        var totalHits = 0

        for (i in 0 until 1000) {
            val fix = sampleFixes[i]
            val t0 = System.nanoTime()
            val nearby = queryNineCells(gridIndex, fix.point.lat, fix.point.lng)
            val eval = engine.evaluate(fix, nearby)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

            queryLatenciesMs[i] = elapsedMs
            totalCandidatesScanned += nearby.size
            if (eval.activeAlert != null) totalHits++
        }

        val sorted = queryLatenciesMs.sortedArray()
        val avgMs = sorted.average()
        val p50Ms = sorted[(sorted.size * 0.50).toInt().coerceIn(0, sorted.lastIndex)]
        val p95Ms = sorted[(sorted.size * 0.95).toInt().coerceIn(0, sorted.lastIndex)]
        val p99Ms = sorted[(sorted.size * 0.99).toInt().coerceIn(0, sorted.lastIndex)]
        val maxMs = sorted.last()

        println(
            buildString {
                appendLine("=== M4 SpeedCamera Performance Benchmark ===")
                appendLine("CSV rows parsed: ${report.rawDataRowCount} -> stored: ${report.cameras.size}, grid cells: ${gridIndex.size}")
                appendLine("Cold load (CSV parse + 1km grid index): ${"%.2f".format(coldLoadMs)} ms (threshold < 3000 ms)")
                appendLine("Warm avg load (5 runs): ${"%.2f".format(warmAvgLoadMs)} ms")
                appendLine("1,000 Taiwan queries (9-cell filter + CameraMatchEngine.evaluate):")
                appendLine("  avg=${"%.4f".format(avgMs)} ms, p50=${"%.4f".format(p50Ms)} ms, p95=${"%.4f".format(p95Ms)} ms, p99=${"%.4f".format(p99Ms)} ms, max=${"%.4f".format(maxMs)} ms (threshold < 50 ms)")
                appendLine("  avg nearby candidates=${"%.2f".format(totalCandidatesScanned / 1000.0)}, active alerts=$totalHits")
                appendLine("============================================")
            },
        )

        assertTrue("全量解析+建索引冷啟動耗時應 < 3,000 ms，實際 ${"%.2f".format(coldLoadMs)} ms", coldLoadMs < 3_000.0)
        assertTrue("單次查詢平均耗時應 < 50 ms，實際 ${"%.4f".format(avgMs)} ms", avgMs < 50.0)
        assertTrue("單次查詢 p95 耗時應 < 50 ms，實際 ${"%.4f".format(p95Ms)} ms", p95Ms < 50.0)
    }

    private fun queryNineCells(
        gridIndex: Map<GridSpec.GridCell, List<SpeedCamera>>,
        lat: Double,
        lng: Double,
    ): List<SpeedCamera> {
        val center = GridSpec.cellOf(lat, lng)
        val result = ArrayList<SpeedCamera>(16)
        for (dLat in -1..1) {
            for (dLng in -1..1) {
                gridIndex[GridSpec.GridCell(center.gridLat + dLat, center.gridLng + dLng)]?.let {
                    result.addAll(it)
                }
            }
        }
        return result
    }

    private fun findSeedCsvFile(): File {
        val candidates = listOf(
            File("../../core/data/src/main/assets/speed_cameras_npa_7320.csv"),
            File("core/data/src/main/assets/speed_cameras_npa_7320.csv"),
            File("../core/data/src/main/assets/speed_cameras_npa_7320.csv"),
        )
        return candidates.firstOrNull { it.exists() } ?: candidates.first()
    }
}
