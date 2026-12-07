package com.motonav.app.core.navapi

import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarSpeedAutoZoomPolicyTest {

    private fun input(
        kmh: Float?,
        nowMs: Long,
        mode: CameraFollowMode = CameraFollowMode.NAVIGATING,
        accuracyM: Float = 5f,
        bearing: Float? = null,
        viewport: CarViewportMetrics? = null,
        maneuver: Maneuver? = null,
        distanceM: Int? = null,
        phase: GuidanceState.Phase? = GuidanceState.Phase.ENROUTE,
        force: Boolean = false,
        sampleTimeMs: Long? = null,
    ) = AutoZoomInput(
        mode = mode,
        rawSpeedMps = kmh?.let { it / 3.6f },
        accuracyM = accuracyM,
        bearingDeg = bearing,
        nowMs = nowMs,
        viewport = viewport,
        guidancePhase = phase,
        maneuver = maneuver,
        distanceToStepM = distanceM,
        forceImmediate = force,
        sampleTimeMs = sampleTimeMs,
    )

    private fun firstZoom(kmh: Float, mode: CameraFollowMode): Float =
        CarSpeedAutoZoomPolicy().evaluate(input(kmh, 0L, mode)).targetZoom

    private fun assertZoom(expected: Float, actual: Float) = assertEquals(expected, actual, 0.001f)

    @Test
    fun u1_停車與80公里以下在導航態全程維持17點4() {
        assertZoom(17.40f, firstZoom(0f, CameraFollowMode.NAVIGATING))
        assertZoom(17.40f, firstZoom(40f, CameraFollowMode.NAVIGATING))
        assertZoom(17.40f, firstZoom(80f, CameraFollowMode.NAVIGATING))
    }

    @Test
    fun u2_曲線節點與端點夾緊() {
        // v1.4.3：0~80 鎖定 17.40、100+ 維持 16.40，導航與巡航共用曲線避免 100 km/h 倒掛
        val nav = mapOf(0f to 17.40f, 80f to 17.40f, 100f to 16.40f, 110f to 16.40f, 120f to 16.40f, 180f to 16.40f)
        nav.forEach { (kmh, zoom) -> assertZoom(zoom, firstZoom(kmh, CameraFollowMode.NAVIGATING)) }
        val idle = nav
        idle.forEach { (kmh, zoom) ->
            assertZoom(zoom, firstZoom(kmh, CameraFollowMode.IDLE))
            assertZoom(zoom, firstZoom(kmh, CameraFollowMode.CRUISE))
        }
    }

    @Test
    fun u3_節點間線性插值且速度越快倍率越低() {
        assertZoom(16.90f, firstZoom(90f, CameraFollowMode.NAVIGATING))
        assertZoom(17.10f, firstZoom(86f, CameraFollowMode.NAVIGATING))
        assertZoom(16.90f, firstZoom(90f, CameraFollowMode.CRUISE))
        assertZoom(17.10f, firstZoom(86f, CameraFollowMode.CRUISE))
        val series = (0..140 step 5).map { firstZoom(it.toFloat(), CameraFollowMode.NAVIGATING) }
        assertTrue(series.zipWithNext().all { (a, b) -> b <= a })
    }

    @Test
    fun u4_開始導航立即放大並更新俯角() {
        val policy = CarSpeedAutoZoomPolicy()
        val idle = policy.evaluate(input(0f, 0L, CameraFollowMode.IDLE))
        assertZoom(17.40f, idle.targetZoom)
        assertEquals(0f, idle.tiltDeg)
        val nav = policy.evaluate(input(0f, 10L, CameraFollowMode.NAVIGATING))
        assertTrue(nav.shouldApplyZoom)
        assertZoom(17.40f, nav.targetZoom)
        // M3.1-T2：全模式 2D 正俯視
        assertEquals(0f, nav.tiltDeg)
        assertEquals(0f, policy.evaluate(input(0f, 20L, CameraFollowMode.CRUISE)).tiltDeg)
    }

    @Test
    fun m31_所有模式與車速下俯角恆為0() {
        val policy = CarSpeedAutoZoomPolicy()
        var t = 0L
        for (mode in CameraFollowMode.entries) {
            for (kmh in listOf(0f, 30f, 80f, 100f, 130f)) {
                t += 2_000L
                val d = policy.evaluate(input(kmh, t, mode, bearing = 90f))
                assertEquals("mode=$mode kmh=$kmh", 0f, d.tiltDeg)
            }
        }
        assertEquals(0f, CarSpeedAutoZoomPolicy.TOP_DOWN_TILT_DEG)
    }

    @Test
    fun u5_超過80持續加速後逐步拉遠() {
        val policy = CarSpeedAutoZoomPolicy()
        policy.evaluate(input(60f, 0L))
        val zooms = (1..30).map { policy.evaluate(input(120f, it * 1_000L)).targetZoom }
        assertTrue(zooms.zipWithNext().all { (a, b) -> b <= a })
        assertTrue("持續 120 km/h 應拉遠至 16.40f + 遲滯容忍 0.30f 以內，實際 ${zooms.last()}", zooms.last() <= 16.70f)
    }

    @Test
    fun u6_速度小幅來回不重設倍率() {
        val policy = CarSpeedAutoZoomPolicy()
        policy.evaluate(input(90f, 0L))
        for (i in 1..40) {
            val decision = policy.evaluate(input(if (i % 2 == 0) 92f else 88f, i * 1_000L))
            assertFalse("第 $i 秒不應重設倍率", decision.shouldApplyZoom)
            assertZoom(16.90f, decision.targetZoom)
        }
    }

    @Test
    fun u7_一般變化需間隔滿1500毫秒() {
        val policy = CarSpeedAutoZoomPolicy()
        policy.evaluate(input(80f, 0L)) // 17.40
        // 連續加速樣本：變化量約 0.55 級，未滿 1500ms 不得套用
        var t = 0L
        var applied = false
        while (t < 1_400L) {
            t += 200L
            applied = applied || policy.evaluate(input(92f, t)).shouldApplyZoom
        }
        assertFalse("1500ms 內一般變化不得套用", applied)
        assertTrue(policy.evaluate(input(92f, 1_600L)).shouldApplyZoom)
    }

    @Test
    fun u8_大幅變化600毫秒即可套用() {
        val policy = CarSpeedAutoZoomPolicy(CarSpeedAutoZoomPolicy.Config(enableTurnApproachBoost = false))
        assertZoom(16.40f, policy.evaluate(input(120f, 0L)).targetZoom)
        // 以 5 秒以上中斷讓速度直接跳到 40km/h，差距 1.00 級
        val urgent = policy.evaluate(input(40f, 6_000L))
        assertTrue(urgent.shouldApplyZoom)
        assertZoom(17.40f, urgent.targetZoom)

        val fast = CarSpeedAutoZoomPolicy()
        fast.evaluate(input(120f, 0L))
        var firstApplyAt = -1L
        var t = 0L
        while (t < 8_000L && firstApplyAt < 0) {
            t += 100L
            if (fast.evaluate(input(40f, t)).shouldApplyZoom) firstApplyAt = t
        }
        assertTrue("急減速需在 600ms 之後才套用，實際 $firstApplyAt", firstApplyAt >= 600L)
        assertTrue("急減速應在 1.5 秒左右反應，實際 $firstApplyAt", firstApplyAt <= 1_600L)
    }

    @Test
    fun u9_預設0到80區間停用路口微放大_穩定鎖定17點4() {
        val defaultPolicy = CarSpeedAutoZoomPolicy()
        assertZoom(
            17.40f,
            defaultPolicy.evaluate(input(30f, 0L, maneuver = Maneuver.TURN_RIGHT, distanceM = 80)).targetZoom,
        )
        assertZoom(
            17.40f,
            defaultPolicy.evaluate(input(15f, 2_000L, maneuver = Maneuver.TURN_RIGHT, distanceM = 20)).targetZoom,
        )
        assertZoom(
            17.40f,
            defaultPolicy.evaluate(input(60f, 4_000L, maneuver = Maneuver.TURN_LEFT, distanceM = 10)).targetZoom,
        )

        // 顯式開啟 enableTurnApproachBoost 時仍保留原有可選微放大上限
        val enabled = CarSpeedAutoZoomPolicy.Config(enableTurnApproachBoost = true)
        assertZoom(
            17.60f,
            CarSpeedAutoZoomPolicy(enabled)
                .evaluate(input(30f, 0L, maneuver = Maneuver.TURN_RIGHT, distanceM = 80)).targetZoom,
        )
        assertZoom(
            17.70f,
            CarSpeedAutoZoomPolicy(enabled)
                .evaluate(input(15f, 0L, maneuver = Maneuver.TURN_RIGHT, distanceM = 20)).targetZoom,
        )
        fun zoom(kmh: Float, maneuver: Maneuver, distance: Int, phase: GuidanceState.Phase = GuidanceState.Phase.ENROUTE) =
            CarSpeedAutoZoomPolicy(enabled)
                .evaluate(input(kmh, 0L, maneuver = maneuver, distanceM = distance, phase = phase)).targetZoom
        assertZoom(17.40f, zoom(30f, Maneuver.STRAIGHT, 80))
        assertZoom(17.40f, zoom(30f, Maneuver.UNKNOWN, 80))
        assertZoom(17.40f, zoom(30f, Maneuver.TURN_RIGHT, 200))
        assertZoom(17.40f, zoom(30f, Maneuver.TURN_RIGHT, 80, GuidanceState.Phase.REROUTING))
        assertZoom(firstZoom(65f, CameraFollowMode.NAVIGATING), zoom(65f, Maneuver.TURN_RIGHT, 80))
    }

    @Test
    fun u9b_顯式開啟路口微放大時接近並通過路口會微放大且事後恢復() {
        val policy = CarSpeedAutoZoomPolicy(CarSpeedAutoZoomPolicy.Config(enableTurnApproachBoost = true))
        fun at(nowMs: Long, distance: Int, maneuver: Maneuver = Maneuver.TURN_RIGHT) =
            policy.evaluate(input(30f, nowMs, maneuver = maneuver, distanceM = distance))

        assertZoom(17.40f, at(0L, 200).targetZoom)
        val tooSoon = at(1_000L, 80)
        assertFalse("仍受 1500ms 節流保護", tooSoon.shouldApplyZoom)
        val near = at(2_000L, 80)
        assertTrue(near.shouldApplyZoom)
        assertZoom(17.60f, near.targetZoom)
        assertFalse("微放大期間小幅變化不重設", at(4_000L, 20).shouldApplyZoom)
        val passed = at(6_000L, 400, Maneuver.STRAIGHT)
        assertTrue(passed.shouldApplyZoom)
        assertZoom(17.40f, passed.targetZoom)
        assertFalse(at(8_000L, 380, Maneuver.STRAIGHT).shouldApplyZoom)
    }

    @Test
    fun u14_M1_導航超80降為17點10後減速回到80以下必回復17點40() {
        val policy = CarSpeedAutoZoomPolicy()
        var nowMs = 0L
        fun step(kmh: Float, count: Int): AutoZoomDecision {
            lateinit var last: AutoZoomDecision
            repeat(count) {
                nowMs += 1_000L
                last = policy.evaluate(input(kmh, nowMs, CameraFollowMode.NAVIGATING))
            }
            return last
        }

        // 1) 60 km/h 維持平台 17.40
        assertZoom(17.40f, step(60f, 3).targetZoom)
        // 2) 加速至 86 km/h，觸發 -0.30 拉遠至 17.10
        val high = step(86f, 20)
        assertZoom(17.10f, high.targetZoom)
        // 3) 降速回 60 km/h，不受 0.35 拉近遲滯門檻卡死，應回復 17.40
        val slowed = step(60f, 15)
        assertTrue("平滑車速應回到 <= 80 km/h，實際 ${slowed.smoothedSpeedKmh}", slowed.smoothedSpeedKmh <= 80f)
        assertZoom(17.40f, slowed.targetZoom)
        // 4) 再降速至 0 km/h 持續維持 17.40，不重複觸發
        val stopped = step(0f, 10)
        assertZoom(17.40f, stopped.targetZoom)
        assertFalse(stopped.shouldApplyZoom)
    }

    @Test
    fun u15_M1_待命與巡航超80拉遠後減速回到80以下必回復17點40() {
        listOf(CameraFollowMode.CRUISE, CameraFollowMode.IDLE).forEach { mode ->
            val policy = CarSpeedAutoZoomPolicy()
            var nowMs = 0L
            fun step(kmh: Float, count: Int): AutoZoomDecision {
                lateinit var last: AutoZoomDecision
                repeat(count) {
                    nowMs += 1_000L
                    last = policy.evaluate(input(kmh, nowMs, mode))
                }
                return last
            }

            assertZoom(17.40f, step(60f, 3).targetZoom)
            // 巡航/待命 80->100 為 17.40->16.40，88 km/h 先觸發 -0.30 拉遠至 17.10
            val high = step(88f, 20)
            assertZoom(17.10f, high.targetZoom)
            // 降速回 60 -> 0 km/h 必回復 17.40
            val slowed = step(60f, 15)
            assertZoom(17.40f, slowed.targetZoom)
            val stopped = step(0f, 10)
            assertZoom(17.40f, stopped.targetZoom)
        }
    }

    @Test
    fun u16_M1_由60逐步加速至100以上並定速_必收斂至16點40() {
        // v1.4.3 M-1：每秒 1 筆定位，+1/+2/+3/+5/+8 km/h 逐步加速，不得卡在 16.45～16.65
        val steps = listOf(1f, 2f, 3f, 5f, 8f)
        val targets = listOf(100f, 105f, 110f, 120f)
        val modes = listOf(CameraFollowMode.NAVIGATING, CameraFollowMode.CRUISE)
        for (mode in modes) for (step in steps) for (target in targets) {
            val policy = CarSpeedAutoZoomPolicy()
            var nowMs = 0L
            var kmh = 60f
            var decision = policy.evaluate(input(kmh, nowMs, mode, sampleTimeMs = nowMs))
            while (kmh < target) {
                kmh = minOf(kmh + step, target)
                nowMs += 1_000L
                decision = policy.evaluate(input(kmh, nowMs, mode, sampleTimeMs = nowMs))
            }
            repeat(60) {
                nowMs += 1_000L
                decision = policy.evaluate(input(kmh, nowMs, mode, sampleTimeMs = nowMs))
            }
            assertEquals("mode=$mode step=$step target=$target", 16.40f, decision.targetZoom, 0.001f)
        }
    }

    @Test
    fun u17_由100減速並精準定速80公里_EMA漸近必收斂回17點40() {
        // v1.5.0 Minor B：EMA 由上方漸近 80 km/h 永遠略大於 80（如 80.02），舊條件 <= 80 不成立而卡在 17.25～17.35
        val steps = listOf(1f, 2f, 3f, 5f, 8f, 20f)
        val modes = listOf(CameraFollowMode.NAVIGATING, CameraFollowMode.CRUISE)
        for (mode in modes) for (step in steps) {
            val policy = CarSpeedAutoZoomPolicy()
            var nowMs = 0L
            var kmh = 100f
            var decision = policy.evaluate(input(kmh, nowMs, mode, sampleTimeMs = nowMs))
            repeat(10) {
                nowMs += 1_000L
                decision = policy.evaluate(input(kmh, nowMs, mode, sampleTimeMs = nowMs))
            }
            assertEquals("mode=$mode 起點 100 km/h", 16.40f, decision.targetZoom, 0.001f)
            while (kmh > 80f) {
                kmh = maxOf(kmh - step, 80f)
                nowMs += 1_000L
                decision = policy.evaluate(input(kmh, nowMs, mode, sampleTimeMs = nowMs))
            }
            repeat(60) {
                nowMs += 1_000L
                decision = policy.evaluate(input(80f, nowMs, mode, sampleTimeMs = nowMs))
            }
            assertTrue("mode=$mode step=$step 平滑車速應由上方漸近 80", decision.smoothedSpeedKmh >= 80f)
            assertEquals("mode=$mode step=$step", 17.40f, decision.targetZoom, 0.001f)
        }
    }

    @Test
    fun u10_緊湊車機不扣分對齊手機倍率() {
        val compact = CarViewportMetrics(800, 480, 800, 360, 1.0f)
        val large = CarViewportMetrics(1280, 720, 1280, 480, 1.0f)
        assertZoom(0f, CarSpeedAutoZoomPolicy.compactScreenOffset(compact))
        assertZoom(0f, CarSpeedAutoZoomPolicy.compactScreenOffset(large))
        assertZoom(0f, CarSpeedAutoZoomPolicy.compactScreenOffset(null))
        assertZoom(17.40f, CarSpeedAutoZoomPolicy().evaluate(input(0f, 0L, viewport = compact)).targetZoom)
    }

    @Test
    fun u10b_可視區首次就緒時立即套用() {
        val policy = CarSpeedAutoZoomPolicy()
        policy.evaluate(input(0f, 0L))
        val decision = policy.evaluate(input(0f, 10L, viewport = CarViewportMetrics(800, 480, 800, 360, 1f)))
        assertTrue(decision.shouldApplyZoom)
        assertZoom(17.40f, decision.targetZoom)
    }

    @Test
    fun u11_無效速度樣本沿用前值而長時間中斷後重新取值() {
        val policy = CarSpeedAutoZoomPolicy()
        policy.evaluate(input(60f, 0L))
        listOf(
            input(null, 1_000L),
            input(Float.NaN, 2_000L),
            input(-18f, 3_000L),
            input(0f, 4_000L, accuracyM = 80f),
        ).forEach { assertEquals(60f, policy.evaluate(it).smoothedSpeedKmh, 0.01f) }
        assertEquals(10f, policy.evaluate(input(10f, 9_000L)).smoothedSpeedKmh, 0.01f)
        assertEquals(0f, CarSpeedAutoZoomPolicy().evaluate(input(null, 0L)).smoothedSpeedKmh, 0f)
    }

    @Test
    fun u11b_加減速非對稱濾波且同一定位樣本不重複計入() {
        val up = CarSpeedAutoZoomPolicy()
        up.evaluate(input(40f, 0L, sampleTimeMs = 1L))
        assertEquals(50f, up.evaluate(input(80f, 1_000L, sampleTimeMs = 2L)).smoothedSpeedKmh, 0.01f)
        assertEquals(50f, up.evaluate(input(80f, 1_100L, sampleTimeMs = 2L)).smoothedSpeedKmh, 0.01f)
        val down = CarSpeedAutoZoomPolicy()
        down.evaluate(input(80f, 0L))
        assertEquals(72.8f, down.evaluate(input(40f, 1_000L)).smoothedSpeedKmh, 0.01f)
    }

    @Test
    fun u12_低速鎖定航向避免原地亂轉() {
        val policy = CarSpeedAutoZoomPolicy()
        assertEquals(90f, policy.evaluate(input(30f, 0L, bearing = 90f)).resolvedBearingDeg!!, 0.01f)
        assertEquals(90f, policy.evaluate(input(0f, 6_000L, bearing = 250f)).resolvedBearingDeg!!, 0.01f)
        assertEquals(350f, policy.evaluate(input(30f, 12_000L, bearing = -10f)).resolvedBearingDeg!!, 0.01f)

        val parked = CarSpeedAutoZoomPolicy()
        assertEquals(120f, parked.evaluate(input(0f, 0L, bearing = 120f)).resolvedBearingDeg!!, 0.01f)
        assertNull(parked.evaluate(input(0f, 1L)).resolvedBearingDeg)
    }

    @Test
    fun u13_任意輸入輸出皆在安全範圍() {
        listOf(-10f, 10f).forEach { offset ->
            listOf(0f, 55f, 500f).forEach { kmh ->
                val zoom = CarSpeedAutoZoomPolicy(CarSpeedAutoZoomPolicy.Config(zoomOffset = offset))
                    .evaluate(input(kmh, 0L, maneuver = Maneuver.TURN_LEFT, distanceM = 10)).targetZoom
                assertTrue(zoom in CarSpeedAutoZoomPolicy.MIN_ZOOM..CarSpeedAutoZoomPolicy.MAX_ZOOM)
            }
        }
    }

    @Test
    fun 重置節流後立即套用且保留濾波_完整重置則歸零() {
        val policy = CarSpeedAutoZoomPolicy()
        policy.evaluate(input(60f, 0L))
        policy.resetThrottle()
        val after = policy.evaluate(input(null, 100L))
        assertTrue(after.shouldApplyZoom)
        assertEquals(60f, after.smoothedSpeedKmh, 0.01f)
        assertTrue(policy.evaluate(input(null, 110L, force = true)).shouldApplyZoom)
        policy.resetAll()
        assertEquals(0f, policy.evaluate(input(null, 200L)).smoothedSpeedKmh, 0f)
    }
}
