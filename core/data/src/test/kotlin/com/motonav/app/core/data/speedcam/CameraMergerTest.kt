package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.SpeedCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v1.6.0 T4：穩定 ID、合併去重、差異統計。 */
class CameraMergerTest {

    // 緯度 1° ≈ 111,195 m（R = 6,371 km），以此換算偏移距離
    private val metersPerDegLat = 111_194.93

    @Test
    fun stableId_isDeterministicAndIgnoresSpeedAndParseOrder() {
        val a = cam(24.1234567, 120.7654321, limit = 50)
        val id1 = CameraMerger.stableId(a)
        val id2 = CameraMerger.stableId(a.copy(id = 999, speedLimitKmh = 70, address = "改了地址"))
        assertEquals("同一筆資料算兩次 ID 相同；速限、地址不影響身分", id1, id2)
        assertTrue(id1 > 0)
        assertNotEquals("不同來源 ID 不同", id1, CameraMerger.stableId(a.copy(source = CameraSource.NPA_HWY_13940)))
        assertNotEquals("方向不同 ID 不同", id1, CameraMerger.stableId(a.copy(primaryBearing = 180f)))
        // 小數第 5 位以下的差異（< 1 m）視為同一點
        assertEquals(id1, CameraMerger.stableId(a.copy(lat = 24.1234568)))

        val first = CameraMerger.assignStableIds(CameraSource.NPA_7320, listOf(a, cam(24.2, 120.8)))
        val second = CameraMerger.assignStableIds(CameraSource.NPA_7320, listOf(cam(24.2, 120.8), a))
        assertEquals(first.cameras.map { it.id }.toSet(), second.cameras.map { it.id }.toSet())
    }

    @Test
    fun assignStableIds_sameIdentityKeepsLowerSpeedLimit() {
        val result = CameraMerger.assignStableIds(
            CameraSource.NPA_7320,
            listOf(cam(24.5, 120.9, limit = 60), cam(24.5, 120.9, limit = 50), cam(24.5, 120.9, limit = 70)),
        )
        assertEquals(1, result.cameras.size)
        assertEquals(2, result.deduplicatedRows)
        assertEquals(50, result.cameras.single().speedLimitKmh)
    }

    @Test
    fun merge_dedupWithin50mOnlyWhenSpeedAndDirectionMatch() {
        val base = cam(24.5, 120.9, limit = 100, bearing = 180f)
        fun hwy(offsetM: Double, limit: Int = 100, bearing: Float? = 180f, mode: DirectionMode = DirectionMode.SINGLE) =
            cam(24.5 + offsetM / metersPerDegLat, 120.9, limit, bearing, mode, CameraSource.NPA_HWY_13940)

        fun mergedCount(other: SpeedCamera) = CameraMerger.merge(
            mapOf(CameraSource.NPA_HWY_13940 to listOf(other), CameraSource.NPA_7320 to listOf(base)),
        ).cameras.size

        assertEquals("49 m 去重", 1, mergedCount(hwy(49.0)))
        assertEquals("51 m 不去重", 2, mergedCount(hwy(51.0)))
        assertEquals("速限不同不去重", 2, mergedCount(hwy(10.0, limit = 90)))
        assertEquals("方向差 40° 仍相容", 1, mergedCount(hwy(10.0, bearing = 220f)))
        assertEquals("方向相反不去重", 2, mergedCount(hwy(10.0, bearing = 0f)))
        assertEquals("任一方為 ALL 即相容", 1, mergedCount(hwy(10.0, bearing = null, mode = DirectionMode.ALL)))

        val result = CameraMerger.merge(
            mapOf(CameraSource.NPA_7320 to listOf(base), CameraSource.NPA_HWY_13940 to listOf(hwy(49.0), hwy(51.0))),
        )
        assertEquals("以 7320 為準，保留主來源那筆", CameraSource.NPA_7320, result.cameras.first().source)
        assertEquals(CameraSource.NPA_HWY_13940, result.cameras[1].source)
        assertEquals(1, result.droppedAsDuplicate[CameraSource.NPA_HWY_13940])
        assertEquals(0, result.droppedAsDuplicate[CameraSource.NPA_7320])
    }

    @Test
    fun merge_dedupWorksAcrossGridCellBoundary() {
        // 兩點分屬相鄰網格（緯度格界 = 0.009 的整數倍），距離 20 m
        val edge = GridSpec.LAT_CELL_DEG * 2729
        val a = cam(edge - 10 / metersPerDegLat, 120.9)
        val b = cam(edge + 10 / metersPerDegLat, 120.9, source = CameraSource.NPA_HWY_13940)
        assertNotEquals(GridSpec.cellOf(a.lat, a.lng), GridSpec.cellOf(b.lat, b.lng))
        val merged = CameraMerger.merge(mapOf(CameraSource.NPA_7320 to listOf(a), CameraSource.NPA_HWY_13940 to listOf(b)))
        assertEquals(1, merged.cameras.size)
    }

    @Test
    fun diff_countsAddedRemovedModifiedAndStableSamples() {
        val keep = withId(cam(24.10, 120.1, address = "保留"))
        val gone = withId(cam(24.20, 120.2, address = "移除"))
        val changed = withId(cam(24.30, 120.3, limit = 50, address = "異動"))
        val old = listOf(keep, gone, changed)

        val newOnes = (1..7).map { i ->
            withId(cam(24.40 + i * 0.01, 120.4, address = "新增${'H' - i}", source = if (i <= 2) CameraSource.NPA_HWY_13940 else CameraSource.NPA_7320))
        }
        val new = listOf(keep, changed.copy(speedLimitKmh = 40)) + newOnes

        val diff = CameraMerger.diff(old, new)
        assertEquals(7, diff.addedCount)
        assertEquals(1, diff.removedCount)
        assertEquals(1, diff.modifiedCount)
        assertEquals(9, diff.totalCount)
        assertTrue(diff.hasChanges)
        assertEquals(5, diff.sampleAddedAddresses.size)
        // 先依來源優先序（7320 在前）、再依地址排序
        assertEquals(listOf("新增A", "新增B", "新增C", "新增D", "新增E"), diff.sampleAddedAddresses.map { it.trim() })
        assertEquals("輸入順序打亂結果不變", diff, CameraMerger.diff(old.reversed(), new.reversed()))

        val same = CameraMerger.diff(old, old)
        assertEquals(0, same.addedCount + same.removedCount + same.modifiedCount)
        assertEquals(3, same.totalCount)

        // 只改相機以外欄位（例如分局名稱）不算異動
        assertEquals(0, CameraMerger.diff(listOf(keep), listOf(keep.copy(branchName = "改名"))).modifiedCount)
    }

    @Test
    fun realFiles_mergedTotalEquals7320PlusNonOverlapping13940() {
        val npaReport = CameraCsvParser.parseBytes(seedCsv().readBytes())
        assertEquals(1911, npaReport.rawDataRowCount)
        val npa = CameraMerger.assignStableIds(CameraSource.NPA_7320, npaReport.cameras).cameras

        val hwyCsv = SafeZipReader().extractCsv(
            javaClass.classLoader!!.getResourceAsStream("speedcam/npa13940.zip")!!.use { it.readBytes() },
        )
        val hwy = CameraMerger.assignStableIds(
            CameraSource.NPA_HWY_13940,
            HighwayCameraCsvParser.parseBytes(hwyCsv.bytes).cameras,
        ).cameras
        assertEquals(176, hwy.size)

        val nonOverlapping = hwy.count { h ->
            npa.none { n ->
                n.speedLimitKmh == h.speedLimitKmh &&
                    CameraMerger.isDirectionCompatible(n, h) &&
                    CameraMerger.distanceMeters(n.lat, n.lng, h.lat, h.lng) <= CameraMerger.DUPLICATE_RADIUS_M
            }
        }
        val merged = CameraMerger.merge(mapOf(CameraSource.NPA_7320 to npa, CameraSource.NPA_HWY_13940 to hwy))

        assertEquals(npa.size + nonOverlapping, merged.cameras.size)
        assertEquals(176 - nonOverlapping, merged.droppedAsDuplicate[CameraSource.NPA_HWY_13940])
        // 規格實測：僅以 50 m 判斷時 18 筆新增；加上速限與方向條件後新增只會更多
        assertTrue("新增 $nonOverlapping 筆應 ≥ 18", nonOverlapping >= 18)
        assertEquals("穩定 ID 不可重複", merged.cameras.size, merged.cameras.map { it.id }.toSet().size)
        println("T4 實檔合併：7320=${npa.size}（原始列 1911）、13940=176、新增=$nonOverlapping、合計=${merged.cameras.size}")
    }

    private fun seedCsv(): File = listOf(
        File("src/main/assets/speed_cameras_npa_7320.csv"),
        File("core/data/src/main/assets/speed_cameras_npa_7320.csv"),
    ).first { it.exists() }

    private fun withId(c: SpeedCamera) = c.copy(id = CameraMerger.stableId(c))

    private fun cam(
        lat: Double,
        lng: Double,
        limit: Int = 50,
        bearing: Float? = 0f,
        mode: DirectionMode = DirectionMode.SINGLE,
        source: CameraSource = CameraSource.NPA_7320,
        address: String = "測試路段",
    ): SpeedCamera {
        val cell = GridSpec.cellOf(lat, lng)
        return SpeedCamera(
            id = 0,
            lat = lat,
            lng = lng,
            gridLat = cell.gridLat,
            gridLng = cell.gridLng,
            directionMode = mode,
            primaryBearing = if (mode == DirectionMode.ALL) null else bearing,
            secondaryBearing = null,
            dirConfidence = DirectionConfidence.HIGH,
            speedLimitKmh = limit,
            isHighway = source == CameraSource.NPA_HWY_13940,
            isSectionSpeed = false,
            isRedLightCombo = false,
            city = "",
            district = "",
            address = address,
            deptName = "",
            branchName = "",
            rawDirection = "",
            source = source,
        )
    }
}
