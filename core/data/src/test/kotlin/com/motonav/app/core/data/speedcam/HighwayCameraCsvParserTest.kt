package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.DirectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** v1.6.0 T3：13940 國道測速 ZIP 安全解壓與 CSV 解析（以官方實際下載的 ZIP 當測試資源）。 */
class HighwayCameraCsvParserTest {

    private val reader = SafeZipReader()

    private fun evidenceZip(): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream("speedcam/npa13940.zip")) {
            "找不到測試資源 speedcam/npa13940.zip"
        }.use { it.readBytes() }

    @Test
    fun evidenceZip_parses176HighwayCameras() {
        val csv = reader.extractCsv(evidenceZip())
        assertTrue("應選到國道 CSV，而非 manifest.csv", csv.name.endsWith(".csv") && !csv.name.startsWith("manifest"))
        assertEquals(19_423, csv.bytes.size)

        val report = HighwayCameraCsvParser.parseBytes(csv.bytes)
        assertEquals("CSV 共 177 列資料", 177, report.rawDataRowCount)
        assertEquals("第 154 列經度欄損毀（121.6219225.03584）須略過", 1, report.skippedInvalidRows)
        assertEquals(176, report.cameras.size)
        assertTrue(report.cameras.all { it.isHighway })
        assertTrue(report.cameras.all { it.source == CameraSource.NPA_HWY_13940 })
        assertTrue(report.cameras.all { it.deptName == HighwayCameraCsvParser.DEPT_NAME })
        assertTrue(report.cameras.all { it.speedLimitKmh in 40..110 })
        assertTrue("實測縣市／行政區為空，允許空值", report.cameras.all { it.city.isEmpty() && it.district.isEmpty() })
        assertEquals(CameraCsvParser.sha256Hex(csv.bytes), report.contentSha256)
    }

    @Test
    fun evidenceZip_firstRowMapsFieldsAndNormalizesNorthToSouth() {
        val report = HighwayCameraCsvParser.parseBytes(reader.extractCsv(evidenceZip()).bytes)
        val first = report.cameras.first()
        assertEquals(25.106857, first.lat, 1e-9)
        assertEquals(121.724738, first.lng, 1e-9)
        assertEquals("國道一號南向2公里", first.address)
        assertEquals("國道公路警一隊", first.branchName)
        assertEquals(100, first.speedLimitKmh)
        assertEquals("北往南", first.rawDirection)
        assertEquals(DirectionMode.SINGLE, first.directionMode)
        assertEquals(180f, first.primaryBearing)

        val southToNorth = report.cameras.first { it.rawDirection == "南往北" }
        assertEquals(0f, southToNorth.primaryBearing)
        val biAxis = report.cameras.single { it.rawDirection == "南北向" }
        assertEquals(DirectionMode.BI_AXIS, biAxis.directionMode)
        assertEquals(81, report.cameras.count { it.rawDirection == "北往南" && it.primaryBearing == 180f })
    }

    @Test
    fun sectionAndRedLightFlags_followTypeAndEnforcementColumns() {
        val csv = HEADER + "\n" +
            "1,區間,,,,國道五號北向,超速,24.9,121.7,南往北,90,國道公路警九隊,\n" +
            "2,雷達,,,,國道一號,超速兼闖紅燈,24.8,121.0,北往南,100,國道公路警二隊,\n"
        val cams = HighwayCameraCsvParser.parseBytes(csv.toByteArray()).cameras
        assertEquals(2, cams.size)
        assertTrue(cams[0].isSectionSpeed)
        assertTrue(!cams[0].isRedLightCombo)
        assertTrue(!cams[1].isSectionSpeed)
        assertTrue(cams[1].isRedLightCombo)
    }

    @Test
    fun wrongHeader_throws() {
        val csv = "CityName,RegionName,Address,DeptNm,BranchNm,Longitude,Latitude,direct,limit\n" +
            "${DemoLocations.CITY},${DemoLocations.DISTRICT},x,y,z,120.9,24.6,往北,50\n"
        try {
            HighwayCameraCsvParser.parseBytes(csv.toByteArray())
            fail("表頭不符必須拋錯")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("表頭不符"))
        }
        // 表頭不含「座標緯度」的 CSV 也不會被 SafeZipReader 選中
        assertThrowsIo { reader.extractCsv(zipOf("data.csv" to csv.toByteArray())) }
    }

    @Test
    fun zipWithoutMatchingCsv_throws() {
        assertThrowsIo { reader.extractCsv(zipOf("manifest.csv" to "name,schema,description\n".toByteArray())) }
        assertThrowsIo { reader.extractCsv(zipOf("readme.txt" to (HEADER + "\n").toByteArray())) }
        assertThrowsIo { reader.extractCsv("這不是 ZIP".toByteArray()) }
    }

    @Test
    fun zipOverLimits_throws() {
        // ZIP 本身超過 2 MB
        assertThrowsIo { reader.extractCsv(ByteArray(SafeZipReader.MAX_ZIP_BYTES + 1)) }
        // 單一 entry 解壓後超過上限（高壓縮率，模擬 ZIP bomb）
        val small = SafeZipReader(maxEntryBytes = 1024)
        val bomb = zipOf("a.csv" to (HEADER + "\n" + "x".repeat(4096)).toByteArray())
        assertTrue(bomb.size < 1024)
        assertThrowsIo { small.extractCsv(bomb) }
        // entry 數超過 10
        val many = zipOf(*(1..11).map { "f$it.txt" to "x".toByteArray() }.toTypedArray())
        assertThrowsIo { reader.extractCsv(many) }
        // 上限內的同一份正常內容可以讀到
        val ok = reader.extractCsv(zipOf("a.csv" to (HEADER + "\n").toByteArray()))
        assertEquals("a.csv", ok.name)
    }

    private fun assertThrowsIo(block: () -> Unit) {
        try {
            block()
            fail("預期拋出 IOException")
        } catch (_: IOException) {
        }
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private companion object {
        const val HEADER = "設備編號,型式,縣市,行政區,設置區域描述,設置地點,取締項目,座標緯度,座標經度,拍攝方向,速限,管轄單位,備註"
    }
}
