package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.SpeedCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * M4 測速資料清洗與 1 km 空間網格邊界測試。
 * 涵蓋：
 * 1. 真實 CSV 屏東 4 筆雙向異速限拆分驗證（全部 4 筆 → 8 筆，確認各自方向與各自速限）。
 * 2. 1 km 網格跨邊界（緯度、經度、對角）9 格查詢不漏報驗證。
 */
class SpeedCameraDataBoundaryTest {

    @Test
    fun realCsv_pingtungDualDifferentSpeedLimits_allFourRowsSplitWithDistinctLimitsAndBearings() {
        val csvFile = findSeedCsvFile()
        assertTrue("找不到測速種子 CSV：${csvFile.absolutePath}", csvFile.exists())

        val report = CameraCsvParser.parseBytes(csvFile.readBytes())
        assertEquals("原始資料列應為 1911 筆", 1911, report.rawDataRowCount)
        assertEquals("應有 4 筆屏東異速限各多拆出 1 筆", 4, report.splitRowsAdded)

        // 1. 南向60北向70（原始 2 筆 → 拆為 4 筆）
        val s60n70 = report.cameras.filter { it.rawDirection == "南向60北向70" }
        assertEquals("南向60北向70 應拆成 4 筆", 4, s60n70.size)
        assertEquals(2, s60n70.count { it.primaryBearing == 180f && it.speedLimitKmh == 60 })
        assertEquals(2, s60n70.count { it.primaryBearing == 0f && it.speedLimitKmh == 70 })
        assertEachSplitPairSharesCoordinates(s60n70, expectedSouthLimit = 60, expectedNorthLimit = 70)

        // 2. 南向50北向60（原始 1 筆 → 拆為 2 筆）
        val s50n60 = report.cameras.filter { it.rawDirection == "南向50北向60" }
        assertEquals("南向50北向60 應拆成 2 筆", 2, s50n60.size)
        assertEquals(1, s50n60.count { it.primaryBearing == 180f && it.speedLimitKmh == 50 })
        assertEquals(1, s50n60.count { it.primaryBearing == 0f && it.speedLimitKmh == 60 })
        assertEachSplitPairSharesCoordinates(s50n60, expectedSouthLimit = 50, expectedNorthLimit = 60)

        // 3. 南向70北向60（原始 1 筆 → 拆為 2 筆，不可兩筆都套用較低值 60）
        val s70n60 = report.cameras.filter { it.rawDirection == "南向70北向60" }
        assertEquals("南向70北向60 應拆成 2 筆", 2, s70n60.size)
        assertEquals(1, s70n60.count { it.primaryBearing == 180f && it.speedLimitKmh == 70 })
        assertEquals(1, s70n60.count { it.primaryBearing == 0f && it.speedLimitKmh == 60 })
        assertEachSplitPairSharesCoordinates(s70n60, expectedSouthLimit = 70, expectedNorthLimit = 60)

        // 4. 所有拆出之 8 筆皆應為 SINGLE 模式、HIGH 信心度且無 secondaryBearing
        val allSplit = s60n70 + s50n60 + s70n60
        assertEquals(8, allSplit.size)
        for (cam in allSplit) {
            assertEquals(DirectionMode.SINGLE, cam.directionMode)
            assertNull(cam.secondaryBearing)
            assertEquals(DirectionConfidence.HIGH, cam.dirConfidence)
            assertEquals("屏東縣", cam.city)
        }
    }

    @Test
    fun gridSpec_crossCellBoundary_nineCellQueryAlwaysHitsAdjacentCameras() {
        // 選取測試用的網格邊界
        val targetGridLat = 2743
        val targetGridLng = 12335
        val boundaryLat = targetGridLat * GridSpec.LAT_CELL_DEG   // 24.687
        val boundaryLng = targetGridLng * GridSpec.LNG_CELL_DEG   // 120.883

        // 情境 A：跨緯度邊界（車輛在南格邊緣，測速點在北格邊緣，相距約 111 m < 500 m）
        val vehicleLatA = boundaryLat - 0.0005
        val cameraLatA = boundaryLat + 0.0005
        val lngCenter = boundaryLng + GridSpec.LNG_CELL_DEG * 0.5
        val vCellA = GridSpec.cellOf(vehicleLatA, lngCenter)
        val cCellA = GridSpec.cellOf(cameraLatA, lngCenter)
        assertNotEquals("車輛與測速點應分屬不同 gridLat", vCellA.gridLat, cCellA.gridLat)
        assertEquals(1, abs(vCellA.gridLat - cCellA.gridLat))
        assertTrue("周圍 9 格查詢必須命中跨緯度邊界測速點", isInNineCells(vCellA, cCellA))

        // 情境 B：跨經度邊界（車輛在西格邊緣，測速點在東格邊緣，相距約 100 m < 500 m）
        val latCenter = boundaryLat + GridSpec.LAT_CELL_DEG * 0.5
        val vehicleLngB = boundaryLng - 0.0005
        val cameraLngB = boundaryLng + 0.0005
        val vCellB = GridSpec.cellOf(latCenter, vehicleLngB)
        val cCellB = GridSpec.cellOf(latCenter, cameraLngB)
        assertNotEquals("車輛與測速點應分屬不同 gridLng", vCellB.gridLng, cCellB.gridLng)
        assertEquals(1, abs(vCellB.gridLng - cCellB.gridLng))
        assertTrue("周圍 9 格查詢必須命中跨經度邊界測速點", isInNineCells(vCellB, cCellB))

        // 情境 C：同時跨緯度與經度斜對角邊界（距離約 150 m < 500 m）
        val vCellC = GridSpec.cellOf(boundaryLat - 0.0005, boundaryLng - 0.0005)
        val cCellC = GridSpec.cellOf(boundaryLat + 0.0005, boundaryLng + 0.0005)
        assertNotEquals(vCellC.gridLat, cCellC.gridLat)
        assertNotEquals(vCellC.gridLng, cCellC.gridLng)
        assertTrue("周圍 9 格查詢必須命中跨對角邊界測速點", isInNineCells(vCellC, cCellC))
    }

    private fun isInNineCells(center: GridSpec.GridCell, target: GridSpec.GridCell): Boolean {
        return target.gridLat in (center.gridLat - 1)..(center.gridLat + 1) &&
            target.gridLng in (center.gridLng - 1)..(center.gridLng + 1)
    }

    private fun assertEachSplitPairSharesCoordinates(
        cameras: List<SpeedCamera>,
        expectedSouthLimit: Int,
        expectedNorthLimit: Int,
    ) {
        val groupedByCoord = cameras.groupBy { it.lat to it.lng }
        for ((_, pair) in groupedByCoord) {
            assertEquals("同一座標應恰好拆出 2 筆", 2, pair.size)
            val south = pair.firstOrNull { it.primaryBearing == 180f }
            val north = pair.firstOrNull { it.primaryBearing == 0f }
            assertTrue("應含南向(180°)紀錄", south != null)
            assertTrue("應含北向(0°)紀錄", north != null)
            assertEquals("南向速限應正確", expectedSouthLimit, south!!.speedLimitKmh)
            assertEquals("北向速限應正確", expectedNorthLimit, north!!.speedLimitKmh)
        }
    }

    private fun findSeedCsvFile(): File {
        val candidates = listOf(
            File("src/main/assets/speed_cameras_npa_7320.csv"),
            File("core/data/src/main/assets/speed_cameras_npa_7320.csv"),
        )
        return candidates.firstOrNull { it.exists() } ?: candidates.first()
    }
}
