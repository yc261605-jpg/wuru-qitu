package com.motonav.app.feature.speedcam

import com.motonav.app.core.data.speedcam.CameraCsvParser
import com.motonav.app.core.model.SectionLengthSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SectionSpeedLengthResolverTest {

    private val sections by lazy {
        val csv = File("../../core/data/src/main/assets/speed_cameras_npa_7320.csv")
        CameraCsvParser.parseBytes(csv.readBytes()).cameras.filter { it.isSectionSpeed }
    }

    private fun length(address: String, bearing: Float? = null) =
        SectionSpeedLengthResolver.resolve(address, bearing).lengthMeters

    @Test
    fun bundledCsv_everySectionPointResolvesALength() {
        val addresses = sections.map { it.address }.distinct()
        val resolved = addresses.associateWith { SectionSpeedLengthResolver.resolve(it) }
        val unresolved = resolved.filterValues { it.lengthMeters == null }.keys
        val bySource = resolved.values.groupingBy { it.source }.eachCount()
        println("section rows=${sections.size} distinct=${addresses.size} unresolved=$unresolved sources=$bySource")
        assertEquals("CSV 52 筆區間測速匯入後不可遺漏", 52, sections.size)
        assertTrue("無法解析：$unresolved", unresolved.isEmpty())
        assertTrue((bySource[SectionLengthSource.ADDRESS_PARSED] ?: 0) >= 41)
        assertTrue(resolved.values.all { it.lengthMeters!! in 300..25_000 })
    }

    @Test
    fun mileageFormats_areParsed() {
        assertEquals(12_000, length("台9線68k+600m至56k+600m"))
        assertEquals(2_800, length("台7乙線5.3K至8.1K（雙向）"))
        assertEquals(2_100, length("台3線82.2公里至84.3公里"))
        assertEquals(1_800, length("台64線快速公路東向21.4K主線至23.2K"))
        assertEquals(2_736, length("南澳鄉台9線110k+960m至蘇澳鎮台9線108k+224m(東澳隧道)"))
        assertEquals(3_500, length("台1線戰備道429.5-433K"))
        assertEquals(8_900, length("鹿港鎮台61線177至168.1公里(快速道路)(20公噸以上大貨車速限80公里/小時)"))
    }

    @Test
    fun multiSegment_picksByEntryBearing() {
        val address = "台61線快速道路157.8K至151.6K(南向北)/148.1K至156.4K(北向南)"
        assertEquals(6_200, length(address, 5f))
        assertEquals(8_300, length(address, 185f))
        assertTrue(SectionSpeedLengthResolver.resolve(address).isEstimatedMultiSegment)
    }

    @Test
    fun catalog_coversLandmarkSections() {
        assertEquals(900, length("自強隧道區間測速"))
        assertEquals(550, length("辛亥隧道區間測速"))
        assertEquals(1_550, length("青山路二段(青山路一段200號-青山路二段文青路)", 230f))
        assertEquals(SectionLengthSource.CATALOG_EXACT, SectionSpeedLengthResolver.resolve("台15線鳳鼻隧道").source)
    }

    @Test
    fun unknownAddress_degradesToOpenEnded() {
        val spec = SectionSpeedLengthResolver.resolve("某某路區間測速")
        assertNull(spec.lengthMeters)
        assertEquals(SectionLengthSource.UNKNOWN, spec.source)
    }
}
