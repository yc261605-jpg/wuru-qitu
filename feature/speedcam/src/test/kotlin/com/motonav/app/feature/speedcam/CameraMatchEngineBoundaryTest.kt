package com.motonav.app.feature.speedcam

import com.motonav.app.core.data.speedcam.GridSpec
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.SpeedCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M5 測速比對引擎邊界單元測試：
 * 1. 跨 0°/360° 角度環繞測試（前方角 ±30°、拍攝方向角 ±45°、反方向 180° 排除）。
 * 2. 1 km 網格跨邊界 9 格查詢整合比對測試。
 * 3. 多支連續測速點（相距 250 m）依序觸發 500 m / 200 m 與通過後遠離清除防重複測試。
 * 4. 停紅燈飄移（含 IDLE 與已進入 WARNED_200 接近測速點時停紅燈）與超速遲滯臨界值測試。
 */
class CameraMatchEngineBoundaryTest {

    private fun makeCamera(
        id: Long,
        point: GeoPoint,
        mode: DirectionMode = DirectionMode.SINGLE,
        primary: Float? = 0f,
        secondary: Float? = null,
        limitKmh: Int = 50,
    ): SpeedCamera {
        val cell = GridSpec.cellOf(point.lat, point.lng)
        return SpeedCamera(
            id = id,
            lat = point.lat,
            lng = point.lng,
            gridLat = cell.gridLat,
            gridLng = cell.gridLng,
            directionMode = mode,
            primaryBearing = primary,
            secondaryBearing = secondary,
            dirConfidence = DirectionConfidence.HIGH,
            speedLimitKmh = limitKmh,
            isHighway = false,
            isSectionSpeed = false,
            isRedLightCombo = false,
            city = DemoLocations.CITY,
            district = DemoLocations.DISTRICT,
            address = "測試路段 #$id",
            deptName = DemoLocations.POLICE_DEPT,
            branchName = DemoLocations.POLICE_BRANCH,
            rawDirection = "測試方向",
        )
    }

    // -------------------------------------------------------------------------
    // 1. 跨 0°/360° 角度環繞測試
    // -------------------------------------------------------------------------

    @Test
    fun angleWrapAround_heading355Facing5DegCamera_matchesWithin30DegAnd45Deg() {
        val vehiclePoint = GeoPoint(24.6800, 120.8800)
        // 測速點在車輛方位 5°、距離 350 m，拍攝方向 5°
        val camPoint = GeoMath.destinationPoint(vehiclePoint, bearingDeg = 5.0, distanceM = 350.0)
        val cam = makeCamera(id = 101L, point = camPoint, primary = 5f, limitKmh = 60)

        val engine = CameraMatchEngine()
        val res = engine.evaluate(
            fix = GeoFix(vehiclePoint, bearingDeg = 355f, speedMps = 13f, accuracyM = 5f, timeMs = 1_000L),
            nearbyCameras = listOf(cam),
        )

        assertEquals("車頭 355° 面對 5° 測速點（差 10° ≤ 30°）應命中 WARNED_500", CameraTrackPhase.WARNED_500, res.activeAlert?.phase)
        assertTrue(res.events.any { it is AlertEvent.Approach && it.camera.id == 101L && it.distanceBucketM == 400 })
    }

    @Test
    fun angleWrapAround_cameraBearing350VsVehicleHeading20_matchesWithin45Deg() {
        val vehiclePoint = GeoPoint(24.6800, 120.8800)
        // 測速點位於車輛正前方 20°、距離 350 m，拍攝方向 350°（與車頭 20° 差 30° ≤ 45°）
        val camPoint = GeoMath.destinationPoint(vehiclePoint, bearingDeg = 20.0, distanceM = 350.0)
        val cam = makeCamera(id = 102L, point = camPoint, primary = 350f, limitKmh = 50)

        val engine = CameraMatchEngine()
        val res = engine.evaluate(
            fix = GeoFix(vehiclePoint, bearingDeg = 20f, speedMps = 13f, accuracyM = 5f, timeMs = 1_000L),
            nearbyCameras = listOf(cam),
        )

        assertEquals("拍攝方向 350° vs 車頭 20°（差 30° ≤ 45°）應命中", CameraTrackPhase.WARNED_500, res.activeAlert?.phase)
        assertEquals(1, res.events.filterIsInstance<AlertEvent.Approach>().size)
    }

    @Test
    fun angleWrapAround_opposite180DegDifference_isExcluded() {
        val vehiclePoint = GeoPoint(24.6800, 120.8800)
        // 測速點在車輛前方 355°、距離 350 m，但拍攝方向為 175°（與車頭 355° 相差 180°）
        val camPoint = GeoMath.destinationPoint(vehiclePoint, bearingDeg = 355.0, distanceM = 350.0)
        val cam = makeCamera(id = 103L, point = camPoint, primary = 175f, limitKmh = 50)

        val engine = CameraMatchEngine()
        val res = engine.evaluate(
            fix = GeoFix(vehiclePoint, bearingDeg = 355f, speedMps = 13f, accuracyM = 5f, timeMs = 1_000L),
            nearbyCameras = listOf(cam),
        )

        assertNull("反方向 180° 差（355° vs 175°）應排除", res.activeAlert)
        assertTrue(res.events.isEmpty())
    }

    @Test
    fun angleWrapAround_exactThresholdBoundaries_forward30AndCamera45() {
        val vehiclePoint = GeoPoint(24.6800, 120.8800)
        val engine = CameraMatchEngine()

        // 拍攝方向差 45°（350° vs 35°）且測速點在正前方 35° → 應命中
        val cam45Point = GeoMath.destinationPoint(vehiclePoint, bearingDeg = 35.0, distanceM = 350.0)
        val cam45 = makeCamera(id = 104L, point = cam45Point, primary = 350f)
        val hit45 = engine.evaluate(
            GeoFix(vehiclePoint, bearingDeg = 35f, speedMps = 13f, accuracyM = 5f, timeMs = 1_000L),
            listOf(cam45),
        )
        assertNotNull("拍攝方向差剛好 45° 應命中", hit45.activeAlert)

        // 拍攝方向差 46°（350° vs 36°）→ 應排除
        engine.reset()
        val cam46Point = GeoMath.destinationPoint(vehiclePoint, bearingDeg = 36.0, distanceM = 350.0)
        val cam46 = makeCamera(id = 105L, point = cam46Point, primary = 350f)
        val miss46 = engine.evaluate(
            GeoFix(vehiclePoint, bearingDeg = 36f, speedMps = 13f, accuracyM = 5f, timeMs = 2_000L),
            listOf(cam46),
        )
        assertNull("拍攝方向差 46°（> 45°）應排除", miss46.activeAlert)

        // 前方夾角跨 0°：車頭 350°，測速點在 19°（差 29° ≤ 30°）→ 應命中
        engine.reset()
        val cam29Point = GeoMath.destinationPoint(vehiclePoint, bearingDeg = 19.0, distanceM = 350.0)
        val cam29 = makeCamera(id = 106L, point = cam29Point, primary = 0f)
        val hit29 = engine.evaluate(
            GeoFix(vehiclePoint, bearingDeg = 350f, speedMps = 13f, accuracyM = 5f, timeMs = 3_000L),
            listOf(cam29),
        )
        assertNotNull("跨 0° 前方夾角 29° 應命中", hit29.activeAlert)

        // 前方夾角跨 0°：車頭 350°，測速點在 21°（差 31° > 30°）→ 應排除
        engine.reset()
        val cam31Point = GeoMath.destinationPoint(vehiclePoint, bearingDeg = 21.0, distanceM = 350.0)
        val cam31 = makeCamera(id = 107L, point = cam31Point, primary = 0f)
        val miss31 = engine.evaluate(
            GeoFix(vehiclePoint, bearingDeg = 350f, speedMps = 13f, accuracyM = 5f, timeMs = 4_000L),
            listOf(cam31),
        )
        assertNull("跨 0° 前方夾角 31°（> 30°）應排除", miss31.activeAlert)
    }

    // -------------------------------------------------------------------------
    // 2. 1 km 網格跨邊界查詢 + 引擎整合測試
    // -------------------------------------------------------------------------

    @Test
    fun nineCellCrossBoundaryLookup_hitsCameraInAdjacentGridCell() {
        val boundaryLat = 2743 * GridSpec.LAT_CELL_DEG // 24.687
        val boundaryLng = 12335 * GridSpec.LNG_CELL_DEG // 120.883

        // 車輛在南側格子邊緣，測速點在北側格子邊緣（距離 ~330 m < 500 m，gridLat 不同）
        val vehiclePt = GeoPoint(boundaryLat - 0.0015, boundaryLng + 0.004)
        val cameraPt = GeoPoint(boundaryLat + 0.0015, boundaryLng + 0.004)
        val vehicleCell = GridSpec.cellOf(vehiclePt.lat, vehiclePt.lng)
        val cameraCell = GridSpec.cellOf(cameraPt.lat, cameraPt.lng)
        assertNotEquals("車輛與測速點應在不同 gridLat", vehicleCell.gridLat, cameraCell.gridLat)

        val dist = GeoMath.distanceMeters(vehiclePt, cameraPt)
        assertTrue("距離應 < 500m，實際 $dist", dist < 500.0)

        val cam = makeCamera(id = 201L, point = cameraPt, primary = 0f)
        val gridIndex = mapOf(cameraCell to listOf(cam))

        // 模擬周圍 9 格查詢
        val nineCellCameras = buildList {
            for (dLat in -1..1) {
                for (dLng in -1..1) {
                    gridIndex[GridSpec.GridCell(vehicleCell.gridLat + dLat, vehicleCell.gridLng + dLng)]?.let {
                        addAll(it)
                    }
                }
            }
        }

        val engine = CameraMatchEngine()
        val res = engine.evaluate(
            GeoFix(vehiclePt, bearingDeg = 0f, speedMps = 13f, accuracyM = 5f, timeMs = 1_000L),
            nineCellCameras,
        )

        assertEquals("跨網格邊界的測速點應成功命中 WARNED_500", CameraTrackPhase.WARNED_500, res.activeAlert?.phase)
        assertEquals(201L, res.activeAlert?.camera?.id)
    }

    // -------------------------------------------------------------------------
    // 3. 多支連續測速點（相距 250 m）與遠離防重複測試
    // -------------------------------------------------------------------------

    @Test
    fun consecutiveCameras250mApart_eachTriggers500And200Once_andClearsWithoutRepeat() {
        val camAPoint = GeoPoint(24.6800, 120.8800)
        val camBPoint = GeoMath.destinationPoint(camAPoint, bearingDeg = 0.0, distanceM = 250.0)
        val camA = makeCamera(id = 301L, point = camAPoint, primary = 0f, limitKmh = 50)
        val camB = makeCamera(id = 302L, point = camBPoint, primary = 0f, limitKmh = 60)

        val engine = CameraMatchEngine()
        val allEvents = mutableListOf<AlertEvent>()

        // 以 50 km/h (≈ 13.89 m/s) 從 A 南方 650 m 一路向北開到 B 北方 950 m（總長 1,850 m）
        var posFromA = -650.0 // 負值在 A 南方，正值在 A 北方（B 在 +250 m）
        var t = 1_000L
        val stepM = 14.0
        var lastStates: Map<Long, CameraTrackPhase> = emptyMap()

        while (posFromA <= 1_200.0) {
            val pt = if (posFromA < 0.0) {
                GeoMath.destinationPoint(camAPoint, 180.0, -posFromA)
            } else {
                GeoMath.destinationPoint(camAPoint, 0.0, posFromA)
            }
            val res = engine.evaluate(
                GeoFix(pt, bearingDeg = 0f, speedMps = 13.8f, accuracyM = 5f, timeMs = t),
                listOf(camA, camB),
            )
            allEvents.addAll(res.events)
            lastStates = res.trackedCameraStates
            posFromA += stepM
            t += 1_000L
        }

        val approachesA = allEvents.filterIsInstance<AlertEvent.Approach>().filter { it.camera.id == 301L }
        val approachesB = allEvents.filterIsInstance<AlertEvent.Approach>().filter { it.camera.id == 302L }

        assertEquals("測速點 A 應精確觸發 500m 與 200m 各一次", listOf(500, 200), approachesA.map { it.distanceBucketM })
        assertEquals("測速點 B 在 A 通過後才首次命中（直接切入 300m 階）與 200m 各一次", listOf(300, 200), approachesB.map { it.distanceBucketM })

        val clearedA = allEvents.filterIsInstance<AlertEvent.Cleared>().filter { it.cameraId == 301L && it.reason == AlertEvent.ClearReason.PASSED }
        val clearedB = allEvents.filterIsInstance<AlertEvent.Cleared>().filter { it.cameraId == 302L && it.reason == AlertEvent.ClearReason.PASSED }
        assertEquals("測速點 A 通過後應清除一次", 1, clearedA.size)
        assertEquals("測速點 B 通過後應清除一次", 1, clearedB.size)

        // 遠離 > 800 m 後，兩支點位皆應回到 IDLE
        assertEquals(CameraTrackPhase.IDLE, lastStates[301L])
        assertEquals(CameraTrackPhase.IDLE, lastStates[302L])
    }

    // -------------------------------------------------------------------------
    // 4. 停紅燈飄移與超速遲滯邊界測試
    // -------------------------------------------------------------------------

    @Test
    fun lowSpeedRedLightDrift_whileAlreadyWarnedNearCamera_shouldNotFalseClearAsPassed() {
        val camPoint = GeoPoint(24.6800, 120.8800)
        val cam = makeCamera(id = 401L, point = camPoint, primary = 0f, limitKmh = 50)
        val engine = CameraMatchEngine()

        // 1. 正常行駛進入 WARNED_200，停在距測速點前方 40 m 處等紅燈
        val pt150 = GeoMath.destinationPoint(camPoint, 180.0, 150.0)
        val r1 = engine.evaluate(
            GeoFix(pt150, bearingDeg = 0f, speedMps = 12f, accuracyM = 5f, timeMs = 1_000L),
            listOf(cam),
        )
        assertEquals(CameraTrackPhase.WARNED_200, r1.activeAlert?.phase)

        val pt40 = GeoMath.destinationPoint(camPoint, 180.0, 40.0)
        val r2 = engine.evaluate(
            GeoFix(pt40, bearingDeg = 0f, speedMps = 6f, accuracyM = 5f, timeMs = 2_000L),
            listOf(cam),
        )
        assertEquals(CameraTrackPhase.WARNED_200, r2.activeAlert?.phase)

        // 2. 停紅燈（速度 1.0 km/h < 5 km/h），GPS 位置往後飄移 3 m（40 m -> 43 m）且方位角亂跳
        val pt43Drift = GeoMath.destinationPoint(camPoint, 180.0, 43.0)
        val r3 = engine.evaluate(
            GeoFix(pt43Drift, bearingDeg = 180f, speedMps = 0.28f, accuracyM = 8f, timeMs = 3_000L),
            listOf(cam),
        )

        assertTrue("低速停紅燈應鎖定航向", r3.isLowSpeedLocked)
        assertFalse(
            "停紅燈 GPS 往後飄移 3m 不應誤判為已通過 (PASSED) 而清除提醒",
            r3.events.any { it is AlertEvent.Cleared && it.reason == AlertEvent.ClearReason.PASSED },
        )
        assertEquals(CameraTrackPhase.WARNED_200, r3.activeAlert?.phase)
    }

    @Test
    fun overspeedBoundary_exactSpeedLimitWithAndroidFloatMps_shouldNotTriggerOverspeed() {
        val camPoint = GeoPoint(24.6800, 120.8800)
        val cam = makeCamera(id = 402L, point = camPoint, primary = 0f, limitKmh = 50)
        val engine = CameraMatchEngine()

        // 1. 進入 WARNED_500
        val pt400 = GeoMath.destinationPoint(camPoint, 180.0, 400.0)
        engine.evaluate(
            GeoFix(pt400, bearingDeg = 0f, speedMps = (45.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 1_000L),
            listOf(cam),
        )

        // 2. 進入 300m 內，以剛好等於速限 50 km/h（Android Location.speed 為 Float m/s）連續行駛 3 筆
        val exactLimitFloatMps = (50.0 / 3.6).toFloat()
        val overspeedEvents = mutableListOf<AlertEvent.Overspeed>()
        for (i in 0 until 3) {
            val pt = GeoMath.destinationPoint(camPoint, 180.0, 250.0 - i * 14.0)
            val res = engine.evaluate(
                GeoFix(pt, bearingDeg = 0f, speedMps = exactLimitFloatMps, accuracyM = 5f, timeMs = 2_000L + i * 1_000L),
                listOf(cam),
            )
            overspeedEvents.addAll(res.events.filterIsInstance<AlertEvent.Overspeed>())
        }

        assertTrue(
            "車速剛好等於速限 50 km/h (speedMps=$exactLimitFloatMps) 不應誤觸發超速紅卡，實際觸發 ${overspeedEvents.size} 次",
            overspeedEvents.isEmpty(),
        )
    }

    @Test
    fun overspeedBoundary_plus1KmhTriggersAfter2Samples_andHysteresisBoundaryAtMinus2Kmh() {
        val camPoint = GeoPoint(24.6800, 120.8800)
        val cam = makeCamera(id = 403L, point = camPoint, primary = 0f, limitKmh = 50)
        val engine = CameraMatchEngine()

        // 1. 先於 400 m 觸發 WARNED_500（車速 45 km/h）
        engine.evaluate(
            GeoFix(GeoMath.destinationPoint(camPoint, 180.0, 400.0), bearingDeg = 0f, speedMps = (45.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 1_000L),
            listOf(cam),
        )

        // 2. 270 m 超過 1 km/h (51 km/h) 第 1 筆 → 尚未觸發
        val r1 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(camPoint, 180.0, 270.0), bearingDeg = 0f, speedMps = (51.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 2_000L),
            listOf(cam),
        )
        assertFalse("超速 1 km/h 第 1 筆尚不應觸發", r1.activeAlert!!.isOverspeed)

        // 3. 255 m 超過 1 km/h (51 km/h) 第 2 筆 → 應觸發超速紅卡
        val r2 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(camPoint, 180.0, 255.0), bearingDeg = 0f, speedMps = (51.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 3_000L),
            listOf(cam),
        )
        assertTrue("超速 1 km/h 連續第 2 筆應觸發超速紅卡", r2.activeAlert!!.isOverspeed)
        assertTrue(r2.events.any { it is AlertEvent.Overspeed })

        // 4. 240 m 降回剛好 48.0 km/h（speedMps = 48 / 3.6 = 13.333334f，等於 limit - 2）→ 遲滯保護，維持超速
        val r3 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(camPoint, 180.0, 240.0), bearingDeg = 0f, speedMps = (48.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 4_000L),
            listOf(cam),
        )
        assertTrue("48.0 km/h（未嚴格低於 48 km/h）應維持超速紅卡", r3.activeAlert!!.isOverspeed)

        // 5. 225 m 降至 47.5 km/h（< 48 km/h）→ 解除超速紅卡
        val r4 = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(camPoint, 180.0, 225.0), bearingDeg = 0f, speedMps = (47.5 / 3.6).toFloat(), accuracyM = 5f, timeMs = 5_000L),
            listOf(cam),
        )
        assertFalse("低於 48 km/h 應解除超速紅卡", r4.activeAlert!!.isOverspeed)
        assertTrue(r4.events.any { it is AlertEvent.OverspeedCleared })
    }
}
