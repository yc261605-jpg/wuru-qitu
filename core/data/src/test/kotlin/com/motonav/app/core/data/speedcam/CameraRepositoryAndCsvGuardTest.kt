package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.data.db.CameraCountSummary
import com.motonav.app.core.data.db.DatasetMetaDao
import com.motonav.app.core.data.db.DatasetMetaEntity
import com.motonav.app.core.data.db.SpeedCameraDao
import com.motonav.app.core.data.db.SpeedCameraEntity
import com.motonav.app.core.data.db.SpeedCameraSnapshotEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.charset.StandardCharsets

/**
 * B6 匯入防呆（最低筆數／保留率／略過率／表頭驗證／嚴格 UTF-8／引號換行）
 * 與 QA-P2-3 空網格快取、M7 依距離排序測試。
 */
class CameraRepositoryAndCsvGuardTest {

    private val validHeader = "CityName,RegionName,Address,DeptNm,BranchNm,Longitude,Latitude,direct,limit\n" +
        "設置縣市,設置市區鄉鎮,設置地址,管轄警局,管轄分局,經度,緯度,拍攝方向,速限\n"

    @Test
    fun b6_truncatedOneRowCsv_isRejectedByValidationGuard() {
        val oneRowCsv = validHeader +
            "${DemoLocations.CITY},${DemoLocations.DISTRICT},中華路100號,${DemoLocations.POLICE_DEPT},${DemoLocations.POLICE_BRANCH},${DemoLocations.STATION_LNG},${DemoLocations.STATION_LAT},往北,50\n"
        val report = CameraCsvParser.parseBytes(oneRowCsv.toByteArray(StandardCharsets.UTF_8))
        assertEquals(1, report.cameras.size)

        try {
            CameraRepository.validateImportReport(report, existingCount = 1911)
            fail("僅剩 1 筆的壞檔必須被拒絕覆蓋 1,911 筆本機資料")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("過少"))
        }
    }

    @Test
    fun b6_sharpDropBelow70PercentOfExisting_isRejected() {
        val sb = StringBuilder(validHeader)
        for (i in 0 until 1100) {
            val lat = 22.0 + (i * 0.002)
            val lng = 120.5 + (i % 10) * 0.001
            sb.append("${DemoLocations.CITY},${DemoLocations.DISTRICT},路段$i,${DemoLocations.POLICE_DEPT},${DemoLocations.POLICE_BRANCH},$lng,$lat,往北,50\n")
        }
        val report = CameraCsvParser.parseBytes(sb.toString().toByteArray(StandardCharsets.UTF_8))
        assertEquals(1100, report.cameras.size)

        try {
            CameraRepository.validateImportReport(report, existingCount = 1911)
            fail("筆數驟降至既有 70% 以下必須拒絕覆蓋")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("70%"))
        }
    }

    @Test
    fun b6_invalidHeaderOrMalformedUtf8_throwsIllegalArgumentException() {
        val badHeader = "<html><body>502 Bad Gateway</body></html>"
        try {
            CameraCsvParser.parseBytes(badHeader.toByteArray(StandardCharsets.UTF_8))
            fail("非預期表頭必須拋出例外")
        } catch (expected: IllegalArgumentException) {
            // expected
        }

        // 模擬 Big5 亂碼（非合法 UTF-8 位元組序列）
        val invalidUtf8Bytes = byteArrayOf(0xA4.toByte(), 0x40, 0xFF.toByte(), 0xFE.toByte())
        try {
            CameraCsvParser.parseBytes(invalidUtf8Bytes)
            fail("非法 UTF-8 位元組必須拒絕解析")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("UTF-8"))
        }
    }

    @Test
    fun m9_quotedMultilineAddress_isParsedAsSingleRecord() {
        val csv = validHeader +
            "${DemoLocations.CITY},${DemoLocations.DISTRICT},\"中華路\n100號\",${DemoLocations.POLICE_DEPT},${DemoLocations.POLICE_BRANCH},${DemoLocations.STATION_LNG},${DemoLocations.STATION_LAT},往北,50\n"
        val report = CameraCsvParser.parseBytes(csv.toByteArray(StandardCharsets.UTF_8))
        assertEquals(1, report.cameras.size)
        assertEquals(0, report.skippedInvalidRows)
        assertTrue(report.cameras.first().address.contains("中華路"))
    }

    @Test
    fun qaP2_3_querySurrounding_cachesEmptyRuralGridCellWithoutRequeryingDb() = runTest {
        var aroundCalls = 0
        val fakeSpeedDao = object : SpeedCameraDao {
            override suspend fun around(gy: Int, gx: Int): List<SpeedCameraEntity> {
                aroundCalls++
                return emptyList()
            }

            override suspend fun inBox(
                south: Double,
                north: Double,
                west: Double,
                east: Double,
                centerLat: Double,
                centerLng: Double,
                excludeHighway: Boolean,
                limit: Int,
            ): List<SpeedCameraEntity> = emptyList()

            override suspend fun countAll(): Int = 0
            override suspend fun getAll(): List<SpeedCameraEntity> = emptyList()
            override suspend fun getBySource(source: String): List<SpeedCameraEntity> = emptyList()
            override suspend fun getById(id: Long): SpeedCameraEntity? = null
            override suspend fun snapshotSources(): List<String> = emptyList()
            override suspend fun getSnapshot(source: String): List<SpeedCameraSnapshotEntity> = emptyList()
            override suspend fun deleteSnapshot(source: String) = Unit
            override suspend fun insertSnapshot(rows: List<SpeedCameraSnapshotEntity>) = Unit
            override suspend fun countSummary(): CameraCountSummary = CameraCountSummary(0, 0, 0, 0, 0, 0, 0)
            override suspend fun deleteAll() = Unit
            override suspend fun insertAll(rows: List<SpeedCameraEntity>) = Unit
            override suspend fun upsertMeta(meta: DatasetMetaEntity) = Unit
        }
        val fakeMetaDao = object : DatasetMetaDao {
            override suspend fun getByKey(key: String): DatasetMetaEntity? = null
            override suspend fun upsert(meta: DatasetMetaEntity) = Unit
            override suspend fun updateLastCheckedAt(key: String, checkedAt: Long) = Unit
        }

        val repo = CameraRepository(
            context = object : android.content.ContextWrapper(null) {},
            speedCameraDao = fakeSpeedDao,
            datasetMetaDao = fakeMetaDao,
        )

        // 郊區空網格連續 1 Hz 查詢 5 次，DB around() 僅應呼叫 1 次
        repeat(5) {
            val res = repo.querySurrounding(lat = 24.1234, lng = 121.2345, excludeHighway = true)
            assertTrue(res.isEmpty())
        }
        assertEquals("空網格也應命中快取，避免每秒重查 DB", 1, aroundCalls)

        // 移至另一網格才應再查一次
        repo.querySurrounding(lat = 24.5000, lng = 121.5000, excludeHighway = true)
        assertEquals(2, aroundCalls)
    }
}
