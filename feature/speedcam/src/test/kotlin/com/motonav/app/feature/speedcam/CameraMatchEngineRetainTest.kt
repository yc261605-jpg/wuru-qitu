package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.SpeedCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.6.0 T6：資料整批更新後 retainOnly 的行為（規格 §2.9）。 */
class CameraMatchEngineRetainTest {

    private val camA = camera(id = 1L, lat = 24.5)
    private val camB = camera(id = 2L, lat = 24.6)

    private var t = 1_000L

    /** 從相機南方 [fromM] 往北以 [speedMps] 開到 [toM]（每步 30 m），回傳期間所有事件與最後一次評估 */
    private fun drive(
        engine: CameraMatchEngine,
        cam: SpeedCamera,
        nearby: () -> List<SpeedCamera>,
        fromM: Double,
        toM: Double,
        speedMps: Float = 12f,
    ): Pair<List<AlertEvent>, CameraMatchEngine.EvaluationResult> {
        val events = mutableListOf<AlertEvent>()
        var d = fromM
        var last: CameraMatchEngine.EvaluationResult? = null
        while (d >= toM) {
            val pt = GeoMath.destinationPoint(cam.point, 180.0, d)
            val res = engine.evaluate(GeoFix(pt, bearingDeg = 0f, speedMps = speedMps, accuracyM = 5f, timeMs = t), nearby())
            events.addAll(res.events)
            last = res
            d -= 30.0
            t += 1_000L
        }
        return events to last!!
    }

    @Test
    fun retainOnly_trackedCameraStillExists_keepsStateAndDoesNotReplay() {
        val engine = CameraMatchEngine()
        val (before, beforeRes) = drive(engine, camA, { listOf(camA, camB) }, fromM = 650.0, toM = 400.0)
        assertEquals(1, before.filterIsInstance<AlertEvent.Approach>().size)
        assertEquals(CameraTrackPhase.WARNED_500, beforeRes.trackedCameraStates[1L])

        // 更新後 A 仍存在（同一穩定 ID），B 被移除
        val events = engine.retainOnly(setOf(1L, 99L))
        assertTrue("A 未在提醒中以外的狀態，不需補發事件", events.isEmpty())
        assertEquals(setOf(1L), engine.trackedCameraIds())

        // 更新後的新物件（地址改了但 ID 相同）繼續行駛：不可重播 500 m 首次提醒
        val updatedA = camA.copy(address = "更新後地址")
        val (after, afterRes) = drive(engine, updatedA, { listOf(updatedA) }, fromM = 370.0, toM = 220.0)
        assertTrue("不可重播提醒", after.none { it is AlertEvent.Approach })
        assertEquals(CameraTrackPhase.WARNED_500, afterRes.trackedCameraStates[1L])
        assertNotNull(afterRes.activeAlert)
        assertEquals("提醒卡已改用新資料", "更新後地址", afterRes.activeAlert!!.camera.address)
    }

    @Test
    fun retainOnly_trackedCameraRemoved_clearsStateAndAlert() {
        val engine = CameraMatchEngine()
        // 90 km/h 超過速限 50，進入 300 m 內觸發超速紅卡
        val (before, beforeRes) = drive(engine, camA, { listOf(camA) }, fromM = 650.0, toM = 220.0, speedMps = 25f)
        assertTrue(before.any { it is AlertEvent.Overspeed })
        assertTrue(beforeRes.activeAlert!!.isOverspeed)

        val events = engine.retainOnly(setOf(2L))
        assertEquals(
            listOf(AlertEvent.OverspeedCleared(1L), AlertEvent.Cleared(1L, AlertEvent.ClearReason.STOPPED)),
            events,
        )
        assertTrue(engine.trackedCameraIds().isEmpty())

        // 之後周邊查詢已沒有 A：不再有任何提醒，也不會補發 PASSED 清除
        val (after, afterRes) = drive(engine, camA, { listOf(camB) }, fromM = 190.0, toM = -300.0, speedMps = 25f)
        assertTrue(after.isEmpty())
        assertNull(afterRes.activeAlert)
    }

    @Test
    fun retainOnly_idleOrPassedCameraRemoved_emitsNothing() {
        val engine = CameraMatchEngine()
        // 已通過 A（PASSED）
        drive(engine, camA, { listOf(camA) }, fromM = 650.0, toM = -200.0)
        assertEquals(setOf(1L), engine.trackedCameraIds())
        assertTrue(engine.retainOnly(emptySet()).isEmpty())
        assertTrue(engine.trackedCameraIds().isEmpty())
    }

    private fun camera(id: Long, lat: Double): SpeedCamera {
        val cell = GridSpecForTest.cellOf(lat)
        return SpeedCamera(
            id = id,
            lat = lat,
            lng = 120.9,
            gridLat = cell,
            gridLng = 13433,
            directionMode = DirectionMode.SINGLE,
            primaryBearing = 0f,
            secondaryBearing = null,
            dirConfidence = DirectionConfidence.HIGH,
            speedLimitKmh = 50,
            isHighway = false,
            isSectionSpeed = false,
            isRedLightCombo = false,
            city = "測試市",
            district = "測試區",
            address = "測試路段",
            deptName = "",
            branchName = "",
            rawDirection = "南向北",
        )
    }

    /** 引擎不使用網格欄位，給定合理值即可 */
    private object GridSpecForTest {
        fun cellOf(lat: Double): Int = (lat / 0.009).toInt()
    }
}
