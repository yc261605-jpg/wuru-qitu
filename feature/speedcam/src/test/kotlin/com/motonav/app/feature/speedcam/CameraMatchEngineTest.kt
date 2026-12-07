package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.CameraMatchConfig
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.SpeedCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraMatchEngineTest {

    private fun testCamera(
        id: Long = 1L,
        mode: DirectionMode = DirectionMode.SINGLE,
        primary: Float? = 0f,
        secondary: Float? = null,
        limitKmh: Int = 50,
        isHighway: Boolean = false,
    ): SpeedCamera = SpeedCamera(
        id = id,
        lat = DemoLocations.STATION_LAT,
        lng = DemoLocations.STATION_LNG,
        gridLat = 2742,
        gridLng = 12334,
        directionMode = mode,
        primaryBearing = primary,
        secondaryBearing = secondary,
        dirConfidence = DirectionConfidence.HIGH,
        speedLimitKmh = limitKmh,
        isHighway = isHighway,
        isSectionSpeed = false,
        isRedLightCombo = false,
        city = DemoLocations.CITY,
        district = DemoLocations.DISTRICT,
        address = "中華路測試段",
        deptName = DemoLocations.POLICE_DEPT,
        branchName = DemoLocations.POLICE_BRANCH,
        rawDirection = "南向北",
    )

    @Test
    fun forwardPass_triggers500And200OnceEach_thenClearsAndResets() {
        val cam = testCamera(primary = 0f, limitKmh = 50)
        val engine = CameraMatchEngine()
        val allEvents = mutableListOf<AlertEvent>()

        // 向北行駛（heading=0°），從測速點南方 650m 一路開到北方 900m
        var distFromCamSouth = 650.0
        var t = 1_000L
        while (distFromCamSouth >= -900.0) {
            val pt = if (distFromCamSouth >= 0.0) {
                GeoMath.destinationPoint(cam.point, 180.0, distFromCamSouth)
            } else {
                GeoMath.destinationPoint(cam.point, 0.0, -distFromCamSouth)
            }
            val res = engine.evaluate(
                GeoFix(pt, bearingDeg = 0f, speedMps = 12f, accuracyM = 5f, timeMs = t),
                listOf(cam),
            )
            allEvents.addAll(res.events)
            distFromCamSouth -= 30.0
            t += 1_000L
        }

        val approaches = allEvents.filterIsInstance<AlertEvent.Approach>()
        assertEquals("應精確觸發 500m 與 200m 各一次", 2, approaches.size)
        assertEquals(500, approaches[0].distanceBucketM)
        assertEquals(200, approaches[1].distanceBucketM)

        val cleared = allEvents.filterIsInstance<AlertEvent.Cleared>()
        assertTrue("通過後必須清除提醒", cleared.any { it.reason == AlertEvent.ClearReason.PASSED })
    }

    @Test
    fun oppositeDirection_triggersZeroAlerts() {
        val cam = testCamera(mode = DirectionMode.SINGLE, primary = 0f)
        val engine = CameraMatchEngine()
        val events = mutableListOf<AlertEvent>()

        // 車輛往南（180°）接近拍北向（0°）的測速照相
        var distNorth = 600.0
        var t = 1_000L
        while (distNorth >= -100.0) {
            val pt = if (distNorth >= 0.0) {
                GeoMath.destinationPoint(cam.point, 0.0, distNorth)
            } else {
                GeoMath.destinationPoint(cam.point, 180.0, -distNorth)
            }
            val res = engine.evaluate(
                GeoFix(pt, bearingDeg = 180f, speedMps = 14f, accuracyM = 5f, timeMs = t),
                listOf(cam),
            )
            events.addAll(res.events)
            distNorth -= 30.0
            t += 1_000L
        }

        assertTrue("反方向經過不應觸發任何提醒", events.isEmpty())
    }

    @Test
    fun parallelSideRoad_outsideForward30Deg_triggersZeroAlerts() {
        val cam = testCamera(mode = DirectionMode.SINGLE, primary = 0f)
        val engine = CameraMatchEngine()

        // 在測速點正東側 260m 處往北行駛（方位角差遠大於 30°）
        val sideOrigin = GeoMath.destinationPoint(cam.point, 90.0, 260.0)
        val events = mutableListOf<AlertEvent>()
        for (i in 0..10) {
            val pt = GeoMath.destinationPoint(sideOrigin, 180.0, 300.0 - i * 40.0)
            val res = engine.evaluate(
                GeoFix(pt, bearingDeg = 0f, speedMps = 12f, accuracyM = 5f, timeMs = i * 1000L),
                listOf(cam),
            )
            events.addAll(res.events)
        }
        assertTrue("平行側路（方位角差 > 30°）不應誤報", events.isEmpty())
    }

    @Test
    fun redLightLowSpeedDrift_locksHeadingAndDoesNotFalseTrigger() {
        val cam = testCamera(mode = DirectionMode.SINGLE, primary = 0f)
        val engine = CameraMatchEngine()

        // 距測速點南方 350m 停紅燈（速度 1.0 km/h < 5 km/h），GPS 航向亂飄 120 秒
        val stopPoint = GeoMath.destinationPoint(cam.point, 180.0, 350.0)
        val driftAngles = listOf(0f, 5f, 355f, 90f, 180f, 270f, 0f)
        val events = mutableListOf<AlertEvent>()

        for (sec in 0 until 120) {
            val driftBearing = driftAngles[sec % driftAngles.size]
            val res = engine.evaluate(
                GeoFix(stopPoint, bearingDeg = driftBearing, speedMps = 0.25f, accuracyM = 8f, timeMs = sec * 1000L),
                listOf(cam),
            )
            assertTrue(res.isLowSpeedLocked)
            events.addAll(res.events)
        }
        assertTrue("停紅燈低速飄移不應觸發任何新提醒", events.isEmpty())
    }

    @Test
    fun overspeedWithin300m_triggersAfter2ConsecutiveSamples_andClearsWithHysteresis() {
        val cam = testCamera(mode = DirectionMode.SINGLE, primary = 0f, limitKmh = 50)
        val engine = CameraMatchEngine()

        // 1. 先在 420m 觸發 500m 提醒（車速 48 km/h）
        val pt420 = GeoMath.destinationPoint(cam.point, 180.0, 420.0)
        val r1 = engine.evaluate(
            GeoFix(pt420, bearingDeg = 0f, speedMps = (48.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 1000L),
            listOf(cam),
        )
        assertTrue(r1.events.any { it is AlertEvent.Approach })

        // 2. 進入 260m，第 1 筆超速 (58 km/h) → 尚未觸發（需連續 2 筆）
        val pt260 = GeoMath.destinationPoint(cam.point, 180.0, 260.0)
        val r2 = engine.evaluate(
            GeoFix(pt260, bearingDeg = 0f, speedMps = (58.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 2000L),
            listOf(cam),
        )
        assertFalse(r2.activeAlert!!.isOverspeed)

        // 3. 240m，第 2 筆超速 (60 km/h) → 觸發超速紅卡！
        val pt240 = GeoMath.destinationPoint(cam.point, 180.0, 240.0)
        val r3 = engine.evaluate(
            GeoFix(pt240, bearingDeg = 0f, speedMps = (60.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 3000L),
            listOf(cam),
        )
        assertTrue(r3.activeAlert!!.isOverspeed)
        assertTrue(r3.events.any { it is AlertEvent.Overspeed })

        // 4. 降速至 49 km/h（未低於 50 - 2 = 48 km/h 遲滯門檻）→ 仍維持超速狀態
        val pt210 = GeoMath.destinationPoint(cam.point, 180.0, 210.0)
        val r4 = engine.evaluate(
            GeoFix(pt210, bearingDeg = 0f, speedMps = (49.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 4000L),
            listOf(cam),
        )
        assertTrue(r4.activeAlert!!.isOverspeed)

        // 5. 降速至 45 km/h（< 48 km/h）→ 解除超速紅卡
        val pt190 = GeoMath.destinationPoint(cam.point, 180.0, 190.0)
        val r5 = engine.evaluate(
            GeoFix(pt190, bearingDeg = 0f, speedMps = (45.0 / 3.6).toFloat(), accuracyM = 5f, timeMs = 5000L),
            listOf(cam),
        )
        assertFalse(r5.activeAlert!!.isOverspeed)
        assertTrue(r5.events.any { it is AlertEvent.OverspeedCleared })
    }

    @Test
    fun biAxisAndAllDirectionModes_andHighwayFilter() {
        val biCam = testCamera(id = 2L, mode = DirectionMode.BI_AXIS, primary = 0f, secondary = 180f)
        val allCam = testCamera(id = 3L, mode = DirectionMode.ALL, primary = null, secondary = null)
        val hwCam = testCamera(id = 4L, mode = DirectionMode.SINGLE, primary = 0f, isHighway = true)

        val engine = CameraMatchEngine(CameraMatchConfig(excludeHighwayByDefault = true))

        // BI_AXIS 南北軸：向南行駛 (180°) 應命中
        val ptNorth350 = GeoMath.destinationPoint(biCam.point, 0.0, 350.0)
        val rBi = engine.evaluate(
            GeoFix(ptNorth350, bearingDeg = 180f, speedMps = 14f, accuracyM = 5f, timeMs = 1000L),
            listOf(biCam),
        )
        assertEquals(CameraTrackPhase.WARNED_500, rBi.activeAlert?.phase)

        // ALL 全向：向東行駛 (90°) 亦命中
        engine.reset()
        val ptWest350 = GeoMath.destinationPoint(allCam.point, 270.0, 350.0)
        val rAll = engine.evaluate(
            GeoFix(ptWest350, bearingDeg = 90f, speedMps = 14f, accuracyM = 5f, timeMs = 2000L),
            listOf(allCam),
        )
        assertEquals(CameraTrackPhase.WARNED_500, rAll.activeAlert?.phase)

        // 國道點位在白牌機車預設下應被排除
        engine.reset()
        val ptSouth350 = GeoMath.destinationPoint(hwCam.point, 180.0, 350.0)
        val rHw = engine.evaluate(
            GeoFix(ptSouth350, bearingDeg = 0f, speedMps = 14f, accuracyM = 5f, timeMs = 3000L),
            listOf(hwCam),
        )
        assertNull(rHw.activeAlert)
    }

    @Test
    fun qaP2_4_staleCameraCleanupWhileOverspeedActive_emitsOverspeedClearedBeforeCleared() {
        val cam = testCamera(id = 77L, limitKmh = 50)
        val engine = CameraMatchEngine()

        // 1. 進入 WARNED_500，並於 300m 內連續 2 筆超速觸發超速紅卡
        engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 400.0), bearingDeg = 0f, speedMps = 13f, accuracyM = 5f, timeMs = 1_000L),
            listOf(cam),
        )
        engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 260.0), bearingDeg = 0f, speedMps = 17f, accuracyM = 5f, timeMs = 2_000L),
            listOf(cam),
        )
        val overspeedEval = engine.evaluate(
            GeoFix(GeoMath.destinationPoint(cam.point, 180.0, 240.0), bearingDeg = 0f, speedMps = 17f, accuracyM = 5f, timeMs = 3_000L),
            listOf(cam),
        )
        assertTrue("應已進入超速紅卡狀態", overspeedEval.activeAlert!!.isOverspeed)

        // 2. GPS 跳點遠離 > 1,000 m 且測速點不在周圍查詢結果中 → 進入 staleIds 清理分支
        val farPoint = GeoMath.destinationPoint(cam.point, 0.0, 1_200.0)
        val staleEval = engine.evaluate(
            GeoFix(farPoint, bearingDeg = 0f, speedMps = 14f, accuracyM = 5f, timeMs = 4_000L),
            nearbyCameras = emptyList(),
        )

        val overspeedClearedIdx = staleEval.events.indexOfFirst { it is AlertEvent.OverspeedCleared && it.cameraId == 77L }
        val clearedIdx = staleEval.events.indexOfFirst { it is AlertEvent.Cleared && it.cameraId == 77L }
        assertTrue("staleIds 清理前必補發 OverspeedCleared(77)", overspeedClearedIdx >= 0)
        assertTrue("staleIds 清理必發 Cleared(77)", clearedIdx > overspeedClearedIdx)
    }

    @Test
    fun m8_concurrentEvaluateResetUpdateConfig_isThreadSafe() {
        val cam = testCamera(id = 88L, limitKmh = 50)
        val engine = CameraMatchEngine()
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()

        val threads = (1..4).map { idx ->
            Thread {
                try {
                    repeat(200) { step ->
                        val pt = GeoMath.destinationPoint(cam.point, 180.0, (400 - (step % 300)).toDouble())
                        engine.evaluate(
                            GeoFix(pt, bearingDeg = 0f, speedMps = 15f, accuracyM = 5f, timeMs = (step * 1000L) + idx),
                            listOf(cam),
                        )
                        if (step % 50 == 0) {
                            engine.updateConfig(engine.getConfig().copy(excludeHighwayByDefault = step % 100 == 0))
                        }
                        if (step % 75 == 0) {
                            engine.reset()
                        }
                    }
                } catch (t: Throwable) {
                    errors.add(t)
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        assertTrue("多執行緒操作 CameraMatchEngine 不應拋出例外：$errors", errors.isEmpty())
    }
}
