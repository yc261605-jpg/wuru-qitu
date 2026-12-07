package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DirectionNormalizerAndCsvParserTest {

    @Test
    fun parseRealDataset7320Csv_coversAll1911RowsAndAll154DirectionVariants() {
        val csvFile = findSeedCsvFile()
        assertTrue("找不到測速種子 CSV：${csvFile.absolutePath}", csvFile.exists())

        val bytes = csvFile.readBytes()
        // 驗證檔案確實為 UTF-8 with BOM
        assertEquals(0xEF.toByte(), bytes[0])
        assertEquals(0xBB.toByte(), bytes[1])
        assertEquals(0xBF.toByte(), bytes[2])

        val report = CameraCsvParser.parseBytes(bytes)

        // 1,911 筆原始資料全數合法解析、零異常跳過
        assertEquals(1911, report.rawDataRowCount)
        assertEquals(0, report.skippedInvalidRows)

        // 屏東 4 筆雙向異速限各拆成 2 筆 → 多出 4 筆
        assertEquals(4, report.splitRowsAdded)
        assertTrue("去重後筆數應接近 1911 + 4 - 重複", report.cameras.size in 1905..1915)

        // 驗證國道公路警察局 169 筆
        val highwayCount = report.cameras.count { it.isHighway }
        assertEquals(169, highwayCount)

        // 驗證區間測速至少 47 筆
        val sectionCount = report.cameras.count { it.isSectionSpeed }
        assertTrue("區間測速筆數應 >= 47，實際 $sectionCount", sectionCount >= 47)

        // 驗證錯字「台2已線」已修正為「台2己線」
        assertTrue(report.cameras.none { it.city == "台2已線" })
        assertTrue(report.cameras.any { it.city == "台2己線" && it.isHighway })

        // 驗證 RegionName 重複縣市前綴全數清除（原本 54 筆）
        val duplicatePrefixes = report.cameras.filter {
            it.district.isNotBlank() && it.district.startsWith(it.city)
        }
        assertEquals("不應殘留重複縣市前綴", 0, duplicatePrefixes.size)

        // 驗證所有角度皆落於合法 8 方位
        val validBearings = setOf(0f, 45f, 90f, 135f, 180f, 225f, 270f, 315f)
        for (cam in report.cameras) {
            when (cam.directionMode) {
                DirectionMode.SINGLE -> {
                    assertNotNull("SINGLE 必須有 primaryBearing: ${cam.rawDirection}", cam.primaryBearing)
                    assertTrue(cam.primaryBearing in validBearings)
                    assertNull(cam.secondaryBearing)
                }
                DirectionMode.BI_AXIS -> {
                    assertNotNull(cam.primaryBearing)
                    assertNotNull(cam.secondaryBearing)
                    assertTrue(cam.primaryBearing in validBearings)
                    assertTrue(cam.secondaryBearing in validBearings)
                }
                DirectionMode.ALL -> {
                    assertNull(cam.primaryBearing)
                    assertNull(cam.secondaryBearing)
                }
            }
        }

        // 驗證屏東雙向異速限拆分結果（南向60北向70 → 180°限速60 與 0°限速70）
        val pingtungSplit = report.cameras.filter { it.rawDirection == "南向60北向70" }
        assertEquals(4, pingtungSplit.size) // 原本 2 筆各拆 2 筆 = 4 筆
        assertEquals(2, pingtungSplit.count { it.primaryBearing == 180f && it.speedLimitKmh == 60 })
        assertEquals(2, pingtungSplit.count { it.primaryBearing == 0f && it.speedLimitKmh == 70 })

        // 驗證同座標不同方向不被誤去重（例如新竹市園區一路 往東 & 往西）
        val hsinchuSamePole = report.cameras.filter {
            it.address.contains("園區一路") && it.address.contains("竹村一路")
        }
        assertEquals(2, hsinchuSamePole.size)
        assertEquals(setOf(90f, 270f), hsinchuSamePole.map { it.primaryBearing }.toSet())
    }

    @Test
    fun directionNormalizer_handlesEdgeCasesAccurately() {
        // 前導空白
        val leadingSpaceNorth = DirectionNormalizer.normalize(" 往北")
        assertEquals(1, leadingSpaceNorth.size)
        assertEquals(DirectionMode.SINGLE, leadingSpaceNorth[0].mode)
        assertEquals(0f, leadingSpaceNorth[0].primaryBearing)

        // 澎湖斜向 4 方位
        assertEquals(45f, DirectionNormalizer.normalize("西南向東北")[0].primaryBearing)
        assertEquals(135f, DirectionNormalizer.normalize("西北向東南")[0].primaryBearing)
        assertEquals(225f, DirectionNormalizer.normalize("東北向西南")[0].primaryBearing)
        assertEquals(315f, DirectionNormalizer.normalize("東南向西北")[0].primaryBearing)

        // 地名開頭含方位字不可誤判為單向（如「往南桃園交流道方向」「往南崁方向」「往西勢湖路方向」）
        val landmarkSouth = DirectionNormalizer.normalize("往南桃園交流道方向")
        assertEquals(DirectionMode.ALL, landmarkSouth[0].mode)
        assertEquals(DirectionConfidence.LOW, landmarkSouth[0].confidence)

        val landmarkWest = DirectionNormalizer.normalize("往西勢湖路方向")
        assertEquals(DirectionMode.ALL, landmarkWest[0].mode)

        // 道路名 + 明確方向
        val roadNorth = DirectionNormalizer.normalize("介壽路往北")
        assertEquals(DirectionMode.SINGLE, roadNorth[0].mode)
        assertEquals(0f, roadNorth[0].primaryBearing)

        // 括號雙向
        val eastWestDual = DirectionNormalizer.normalize("東往西(雙向)")
        assertEquals(DirectionMode.BI_AXIS, eastWestDual[0].mode)
        assertEquals(90f, eastWestDual[0].primaryBearing)
        assertEquals(270f, eastWestDual[0].secondaryBearing)

        // 區間測速 + 兼闖紅燈旗標
        val sectionDual = DirectionNormalizer.normalize("南北雙向（區間測速）")
        assertEquals(DirectionMode.BI_AXIS, sectionDual[0].mode)
        assertTrue(sectionDual[0].isSectionSpeed)
        assertFalse(sectionDual[0].isRedLightCombo)

        val redLight = DirectionNormalizer.normalize("南北雙向兼南下闖紅燈")
        assertEquals(DirectionMode.BI_AXIS, redLight[0].mode)
        assertTrue(redLight[0].isRedLightCombo)

        // 單字向標 MEDIUM confidence
        val singleChar = DirectionNormalizer.normalize("南向")
        assertEquals(DirectionMode.SINGLE, singleChar[0].mode)
        assertEquals(180f, singleChar[0].primaryBearing)
        assertEquals(DirectionConfidence.MEDIUM, singleChar[0].confidence)
    }

    private fun findSeedCsvFile(): File {
        val candidates = listOf(
            File("src/main/assets/speed_cameras_npa_7320.csv"),
            File("core/data/src/main/assets/speed_cameras_npa_7320.csv"),
        )
        return candidates.firstOrNull { it.exists() } ?: candidates.first()
    }
}
