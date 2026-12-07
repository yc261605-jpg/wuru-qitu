package com.motonav.app.car

import androidx.car.app.model.Alert
import androidx.car.app.model.CarColor
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.SectionLengthSource
import com.motonav.app.core.model.SectionSpeedEvent
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import com.motonav.app.feature.speedcam.SpeedCamMarkerRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** M3-T2：車機區間測速的 MessageInfo（非導航）與 Alert（導航）雙通道。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarSectionSpeedDisplayTest {

    private class Host : CarAlertHost {
        override val carAppApiLevel: Int = 7
        override val isDarkMode: Boolean = false
        val shown = mutableListOf<Alert>()
        val dismissed = mutableListOf<Int>()

        override fun showAlert(alert: Alert) {
            shown.add(alert)
        }

        override fun dismissAlert(alertId: Int) {
            dismissed.add(alertId)
        }

        override fun showFallbackToast(message: String) = Unit
    }

    private val renderer = SpeedCamMarkerRenderer(density = 2.0f)

    private fun camera(id: Long = 1L, section: Boolean = true) = SpeedCamera(
        id = id,
        lat = 24.632866,
        lng = 120.85721,
        gridLat = 0,
        gridLng = 0,
        directionMode = DirectionMode.SINGLE,
        primaryBearing = 0f,
        secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH,
        speedLimitKmh = 60,
        isHighway = false,
        isSectionSpeed = section,
        isRedLightCombo = false,
        city = DemoLocations.CITY,
        district = "造橋鄉",
        address = "台13甲線8.3公里至9.5公里",
        deptName = "",
        branchName = "",
        rawDirection = "南向北",
    )

    private fun state(
        average: Int = 55,
        over: Boolean = false,
        length: Int? = 1_200,
        remaining: Int? = 900,
        grace: Int? = 50,
    ) = ActiveSectionSpeedState(
        camera = camera(),
        enteredAtMs = 1_000L,
        speedLimitKmh = 60,
        sectionLengthM = length,
        lengthSource = if (length == null) SectionLengthSource.UNKNOWN else SectionLengthSource.ADDRESS_PARSED,
        elapsedSec = 22,
        traveledDistanceM = 300,
        remainingDistanceM = remaining,
        averageSpeedKmh = average,
        minLegalDurationSec = length?.let { 72 },
        graceRemainingSec = grace,
        recommendedMaxSpeedKmh = if (over) 52 else null,
        isAverageOverspeed = over,
        isStabilizing = false,
        isTunnelEstimated = false,
        progressFraction = 0.25f,
    )

    private fun fixedAlert() = ActiveCameraAlert(
        camera = camera(id = 9L, section = false),
        distanceM = 200,
        distanceBucketM = 200,
        isOverspeed = false,
        currentSpeedKmh = 50,
        phase = CameraTrackPhase.WARNED_200,
        progressFraction = 0.6f,
        displayStepBucketM = 200,
    )

    private fun banner(alert: ActiveCameraAlert?, section: ActiveSectionSpeedState?) =
        CarSpeedCamMessageInfoBuilder.buildForState(alert, section, SpeedCamAlertPreferences(), false, renderer)

    @Test
    fun messageInfo_showsAverageAndGrace_overspeedTurnsRed() {
        val normal = banner(null, state())!!
        assertEquals("區間均速 55 / 限速 60", normal.messageInfo.title.toString())
        assertEquals("寬限 50 秒 · 剩 0.9 公里", normal.messageInfo.text.toString())
        assertNull(normal.backgroundColor)

        val over = banner(null, state(average = 74, over = true, grace = 0))!!
        assertEquals("區間超速！均速 74 / 限速 60", over.messageInfo.title.toString())
        assertEquals("請減速 · 已達安全時間 · 剩 0.9 公里", over.messageInfo.text.toString())
        assertEquals(CarColor.RED, over.backgroundColor)

        val open = banner(null, state(length = null, remaining = null, grace = null))!!
        assertEquals("已行駛 300 公尺 · 已耗 22 秒", open.messageInfo.text.toString())
    }

    @Test
    fun messageInfo_otherFixedCameraTakesPriority() {
        assertEquals(9L, banner(fixedAlert(), state())!!.cameraId)
        assertNull(banner(null, null))
    }

    @Test
    fun navigationAlerts_enterOverspeedReminderAndDismiss() {
        val host = Host()
        val presenter = CarAlertPresenter(host = host, markerRenderer = renderer, nowProvider = { 10_000L })

        presenter.onSectionSpeedEvent(SectionSpeedEvent.Entered(state()))
        assertEquals("進入區間測速 · 限速 60", host.shown.last().title.toString())
        assertEquals("全長 1.2 公里 · 寬限 50 秒", host.shown.last().subtitle.toString())

        // 起點測速點的 Cleared 不得收掉區間卡片
        presenter.onAlertEvent(AlertEvent.Cleared(1L, AlertEvent.ClearReason.PASSED))
        assertTrue(host.dismissed.isEmpty())

        presenter.onSectionSpeedEvent(SectionSpeedEvent.AverageOverspeed(state(average = 74, over = true)))
        assertEquals("區間超速！均速 74 / 限速 60", host.shown.last().title.toString())
        assertEquals("建議時速 52 以下", host.shown.last().subtitle.toString())

        presenter.onSectionSpeedProgress(state(remaining = 480))
        presenter.onSectionSpeedProgress(state(remaining = 400))
        assertEquals(3, host.shown.size)
        assertEquals("區間剩 500m · 均速 55", host.shown.last().title.toString())

        presenter.onSectionSpeedEvent(
            SectionSpeedEvent.Cancelled(1L, SectionSpeedEvent.CancelReason.USER_DISMISSED),
        )
        assertEquals(listOf(host.shown.last().id), host.dismissed)
    }

    @Test
    fun navigationAlerts_overspeedOnlyModeStaysSilentOnEnter() {
        val host = Host()
        val presenter = CarAlertPresenter(
            host = host,
            markerRenderer = renderer,
            preferencesProvider = { SpeedCamAlertPreferences(triggerMode = AlertTriggerMode.OVERSPEED_ONLY) },
            nowProvider = { 10_000L },
        )
        presenter.onSectionSpeedEvent(SectionSpeedEvent.Entered(state()))
        presenter.onSectionSpeedProgress(state(remaining = 480))
        assertTrue(host.shown.isEmpty())
    }
}
