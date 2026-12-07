package com.motonav.app.car

import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.SectionLengthSource
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** v1.4.4：車機底部整合狀態列文案建構器（純 JVM） */
class CarBottomStatusBarBuilderTest {

    private val taipei: TimeZone = TimeZone.getTimeZone("Asia/Taipei")
    private val alwaysOn = SpeedCamAlertPreferences(triggerMode = AlertTriggerMode.ALWAYS_ON_APPROACH)
    private val overspeedOnly = SpeedCamAlertPreferences(triggerMode = AlertTriggerMode.OVERSPEED_ONLY)

    private fun eta(hour: Int, minute: Int, tz: TimeZone = taipei): Long = Calendar.getInstance(tz).apply {
        clear()
        set(2026, Calendar.DECEMBER, 4, hour, minute, 0)
    }.timeInMillis

    private fun guidance(
        sec: Int = 33 * 60,
        distM: Int = 15_100,
        phase: GuidanceState.Phase = GuidanceState.Phase.ENROUTE,
        etaMs: Long = eta(12, 26),
    ) = GuidanceState(
        maneuver = Maneuver.TURN_RIGHT,
        roadName = "中華路",
        distanceToStepM = 250,
        remainingDistanceM = distM,
        remainingTimeSec = sec,
        etaEpochMs = etaMs,
        phase = phase,
    )

    private fun camera(
        id: Long = 1L,
        limit: Int = 60,
        section: Boolean = false,
        redLight: Boolean = false,
        address: String = "環市路與公教路口處（清寧",
    ) = SpeedCamera(
        id = id,
        lat = 24.0,
        lng = 120.0,
        gridLat = 0,
        gridLng = 0,
        directionMode = DirectionMode.SINGLE,
        primaryBearing = 0f,
        secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH,
        speedLimitKmh = limit,
        isHighway = false,
        isSectionSpeed = section,
        isRedLightCombo = redLight,
        city = "",
        district = "",
        address = address,
        deptName = "",
        branchName = "",
        rawDirection = "",
    )

    private fun alert(
        cam: SpeedCamera = camera(),
        distM: Int = 433,
        speed: Int = 55,
        over: Boolean = false,
    ) = ActiveCameraAlert(
        camera = cam,
        distanceM = distM,
        distanceBucketM = 500,
        isOverspeed = over,
        currentSpeedKmh = speed,
        phase = CameraTrackPhase.WARNED_500,
        progressFraction = 0.2f,
        displayStepBucketM = 500,
    )

    private fun section(
        average: Int = 55,
        over: Boolean = false,
        length: Int? = 1_200,
        remaining: Int? = 900,
        grace: Int? = 50,
        recommended: Int? = null,
        traveled: Int = 300,
        elapsed: Int = 22,
    ) = ActiveSectionSpeedState(
        camera = camera(id = 77L, section = true),
        speedLimitKmh = 60,
        sectionLengthM = length,
        lengthSource = if (length == null) SectionLengthSource.UNKNOWN else SectionLengthSource.ADDRESS_PARSED,
        enteredAtMs = 1_000L,
        elapsedSec = elapsed,
        traveledDistanceM = traveled,
        remainingDistanceM = remaining,
        minLegalDurationSec = length?.let { 72 },
        graceRemainingSec = grace,
        averageSpeedKmh = average,
        recommendedMaxSpeedKmh = recommended,
        isStabilizing = false,
        isAverageOverspeed = over,
        isTunnelEstimated = false,
        progressFraction = 0.25f,
    )

    // ---------- 時間路程膠囊 ----------

    @Test
    fun 路程膠囊_分鐘與抵達時刻距離() {
        val t = CarBottomStatusBarBuilder.buildTrip(guidance(), taipei)!!
        assertEquals("33 分鐘", t.primaryText)
        assertEquals("12:26 · 15.1 公里", t.secondaryText)
        assertTrue(t.showCancelButton)
        val near = CarBottomStatusBarBuilder.buildTrip(guidance(sec = 300, distM = 450, etaMs = eta(9, 5)), taipei)!!
        assertEquals("5 分鐘", near.primaryText)
        assertEquals("09:05 · 450 公尺", near.secondaryText)
    }

    @Test
    fun 車機API4_不支援Surface點擊_路程膠囊隱藏X取消鍵() {
        val noCancel = CarBottomStatusBarBuilder.buildTrip(guidance(), taipei, showCancelButton = false)!!
        assertFalse(noCancel.showCancelButton)
        assertEquals("33 分鐘", noCancel.primaryText)
        val rerouting = CarBottomStatusBarBuilder.buildTrip(
            guidance().copy(phase = GuidanceState.Phase.REROUTING),
            taipei,
            showCancelButton = false,
        )!!
        assertFalse(rerouting.showCancelButton)

        val state = CarBottomStatusBarBuilder.build(
            mode = CarMapMode.NAVIGATING,
            guidance = guidance(),
            arrived = false,
            activeAlert = null,
            section = null,
            prefs = alwaysOn,
            darkMode = true,
            timeZone = taipei,
            showCancelButton = false,
        )
        assertFalse(state.trip!!.showCancelButton)
        // 預設（Car API ≥ 5）仍顯示
        val defaultState = CarBottomStatusBarBuilder.build(
            mode = CarMapMode.NAVIGATING,
            guidance = guidance(),
            arrived = false,
            activeAlert = null,
            section = null,
            prefs = alwaysOn,
            darkMode = true,
            timeZone = taipei,
        )
        assertTrue(defaultState.trip!!.showCancelButton)
    }

    @Test
    fun 路程膠囊_剩餘時間各級格式() {
        fun fmt(sec: Int, dist: Int = 5_000) = CarBottomStatusBarBuilder.formatRemainingTime(sec, dist)
        assertEquals("即將抵達", fmt(30, 40))
        assertEquals("1 分鐘", fmt(30, 50))
        assertEquals("1 分鐘", fmt(59))
        assertEquals("1 分鐘", fmt(60))
        assertEquals("1 分鐘", fmt(119))
        assertEquals("59 分鐘", fmt(3_599))
        assertEquals("1 小時", fmt(3_600))
        assertEquals("1 小時 5 分鐘", fmt(3_900))
        assertEquals("2 小時", fmt(7_259))
        assertEquals("2 小時 1 分鐘", fmt(7_260))
    }

    @Test
    fun 路程膠囊_距離與時區() {
        assertEquals("15.1 公里", CarBottomStatusBarBuilder.formatDistance(15_100))
        assertEquals("1.0 公里", CarBottomStatusBarBuilder.formatDistance(1_000))
        assertEquals("999 公尺", CarBottomStatusBarBuilder.formatDistance(999))
        assertEquals("0 公尺", CarBottomStatusBarBuilder.formatDistance(-3))
        // 可注入時區：同一時刻於 UTC 顯示 04:26
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals("04:26", CarBottomStatusBarBuilder.formatClock(eta(12, 26), utc))
        assertEquals("12:26", CarBottomStatusBarBuilder.formatClock(eta(12, 26)))
    }

    @Test
    fun 路程膠囊_重新規劃與抵達() {
        val re = CarBottomStatusBarBuilder.buildTrip(guidance(phase = GuidanceState.Phase.REROUTING), taipei)!!
        assertEquals("重新規劃路線...", re.primaryText)
        assertEquals("", re.secondaryText)
        assertNull(CarBottomStatusBarBuilder.buildTrip(guidance(phase = GuidanceState.Phase.ARRIVED), taipei))
    }

    @Test
    fun 路程膠囊僅於導航中且未抵達時出現() {
        fun build(mode: CarMapMode, g: GuidanceState?, arrived: Boolean) = CarBottomStatusBarBuilder.build(
            mode = mode,
            guidance = g,
            arrived = arrived,
            activeAlert = null,
            section = null,
            prefs = alwaysOn,
            darkMode = true,
            timeZone = taipei,
        )
        val nav = build(CarMapMode.NAVIGATING, guidance(), false)
        assertEquals("33 分鐘", nav.trip?.primaryText)
        assertTrue(nav.darkMode)
        assertNull(build(CarMapMode.NAVIGATING, guidance(), true).trip)
        assertNull(build(CarMapMode.NAVIGATING, null, false).trip)
        assertNull(build(CarMapMode.CRUISE, guidance(), false).trip)
        assertNull(build(CarMapMode.IDLE, guidance(), false).trip)
        assertFalse(build(CarMapMode.IDLE, null, false).isVisible)
    }

    // ---------- 測速膠囊 ----------

    @Test
    fun 固定測速_未超速() {
        val s = CarBottomStatusBarBuilder.buildSpeedCam(alert(), null, alwaysOn)!!
        assertEquals(60, s.speedLimitKmh)
        assertEquals(CameraType.FIXED_SPEED, s.cameraType)
        assertEquals("剩 430 公尺 · 固定測速", s.primaryText)
        assertEquals("目前 55 km/h · 環市路與公教路口處（清寧", s.secondaryText)
        assertFalse(s.isOverspeed)

        val noAddr = CarBottomStatusBarBuilder.buildSpeedCam(alert(cam = camera(address = "")), null, alwaysOn)!!
        assertEquals("目前 55 km/h", noAddr.secondaryText)
        val longAddr = camera(address = "一二三四五六七八九十甲乙丙丁")
        assertEquals(
            "目前 55 km/h · 一二三四五六七八九十甲乙",
            CarBottomStatusBarBuilder.buildSpeedCam(alert(cam = longAddr), null, alwaysOn)!!.secondaryText,
        )
        // 50 m 內不再四捨五入、最低 10 m
        assertEquals(
            "剩 10 公尺 · 固定測速",
            CarBottomStatusBarBuilder.buildSpeedCam(alert(distM = 4), null, alwaysOn)!!.primaryText,
        )
    }

    @Test
    fun 固定與闖紅燈_超速() {
        val s = CarBottomStatusBarBuilder.buildSpeedCam(alert(speed = 72, over = true), null, alwaysOn)!!
        assertEquals("超速！剩 430 公尺", s.primaryText)
        assertEquals("目前 72 km/h · 固定測速", s.secondaryText)
        assertTrue(s.isOverspeed)

        val red = camera(redLight = true)
        val r = CarBottomStatusBarBuilder.buildSpeedCam(alert(cam = red, speed = 72, over = true), null, alwaysOn)!!
        assertEquals(CameraType.RED_LIGHT, r.cameraType)
        assertEquals("目前 72 km/h · 闖紅燈", r.secondaryText)
        val rn = CarBottomStatusBarBuilder.buildSpeedCam(alert(cam = red, distM = 205), null, alwaysOn)!!
        assertEquals("剩 210 公尺 · 闖紅燈", rn.primaryText)
    }

    @Test
    fun 區間測速_未超速三種次行() {
        val s = CarBottomStatusBarBuilder.buildSpeedCam(null, section(), alwaysOn)!!
        assertEquals(CameraType.SECTION_SPEED, s.cameraType)
        assertEquals(60, s.speedLimitKmh)
        assertEquals("區間均速 55", s.primaryText)
        assertEquals("寬限 50 秒 · 剩 900 公尺", s.secondaryText)
        assertFalse(s.isOverspeed)

        assertEquals(
            "寬限 50 秒 · 剩 2.3 公里",
            CarBottomStatusBarBuilder.buildSpeedCam(null, section(remaining = 2_300), alwaysOn)!!.secondaryText,
        )
        assertEquals(
            "已達安全時間 · 剩 900 公尺",
            CarBottomStatusBarBuilder.buildSpeedCam(null, section(grace = 0), alwaysOn)!!.secondaryText,
        )
        val open = section(length = null, remaining = null, grace = null, traveled = 1_250, elapsed = 80)
        assertEquals("已行駛 1.3 公里 · 80 秒", CarBottomStatusBarBuilder.buildSpeedCam(null, open, alwaysOn)!!.secondaryText)
    }

    @Test
    fun 區間測速_超速() {
        val s = CarBottomStatusBarBuilder.buildSpeedCam(
            null,
            section(average = 66, over = true, recommended = 52),
            alwaysOn,
        )!!
        assertEquals("區間超速！均速 66", s.primaryText)
        assertEquals("建議 52 以下 · 剩 900 公尺", s.secondaryText)
        assertTrue(s.isOverspeed)
        val noRec = CarBottomStatusBarBuilder.buildSpeedCam(null, section(average = 66, over = true, grace = 12), alwaysOn)!!
        assertEquals("請減速 · 寬限 12 秒", noRec.secondaryText)
    }

    @Test
    fun overspeedOnly_未超速不顯示_超速才顯示() {
        assertNull(CarBottomStatusBarBuilder.buildSpeedCam(alert(), null, overspeedOnly))
        assertNull(CarBottomStatusBarBuilder.buildSpeedCam(null, section(), overspeedOnly))
        assertNull(CarBottomStatusBarBuilder.buildSpeedCam(alert(), section(), overspeedOnly))
        assertEquals(
            "超速！剩 430 公尺",
            CarBottomStatusBarBuilder.buildSpeedCam(alert(over = true), null, overspeedOnly)!!.primaryText,
        )
        assertEquals(
            "區間超速！均速 66",
            CarBottomStatusBarBuilder.buildSpeedCam(null, section(average = 66, over = true), overspeedOnly)!!.primaryText,
        )
        assertNull(CarBottomStatusBarBuilder.buildSpeedCam(null, null, alwaysOn))
    }

    @Test
    fun 區間進行中前方固定測速點優先() {
        val s = CarBottomStatusBarBuilder.buildSpeedCam(alert(cam = camera(id = 9L)), section(), alwaysOn)!!
        assertEquals(CameraType.FIXED_SPEED, s.cameraType)
        assertEquals("剩 430 公尺 · 固定測速", s.primaryText)
        // 接近警示本身為區間測速點時仍顯示區間資訊
        val sectionApproach = alert(cam = camera(id = 77L, section = true))
        assertEquals(
            "區間均速 55",
            CarBottomStatusBarBuilder.buildSpeedCam(sectionApproach, section(), alwaysOn)!!.primaryText,
        )
    }

    @Test
    fun 三態皆輸出測速膠囊() {
        for (mode in CarMapMode.values()) {
            val state = CarBottomStatusBarBuilder.build(
                mode = mode,
                guidance = guidance(),
                arrived = false,
                activeAlert = alert(),
                section = null,
                prefs = alwaysOn,
                darkMode = false,
                timeZone = taipei,
            )
            assertEquals("mode=$mode", "剩 430 公尺 · 固定測速", state.speedCam?.primaryText)
            assertTrue(state.isVisible)
        }
    }
}
