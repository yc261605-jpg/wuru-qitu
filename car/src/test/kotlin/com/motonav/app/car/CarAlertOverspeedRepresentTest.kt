package com.motonav.app.car

import androidx.car.app.model.Alert
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.SpeedCamera
import com.motonav.app.feature.speedcam.SpeedCamMarkerRenderer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** m6：持續超速期間，12 秒紅卡消失後，OverspeedPulse 於 ≥ 10 秒節流間隔重發紅卡。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarAlertOverspeedRepresentTest {

    private class Host : CarAlertHost {
        override val carAppApiLevel: Int = 7
        override val isDarkMode: Boolean = false
        val shown = mutableListOf<Alert>()
        override fun showAlert(alert: Alert) {
            shown.add(alert)
        }

        override fun dismissAlert(alertId: Int) = Unit
        override fun showFallbackToast(message: String) = Unit
    }

    private fun cam() = SpeedCamera(
        id = 77L, lat = DemoLocations.STATION_LAT, lng = DemoLocations.STATION_LNG, gridLat = 2742, gridLng = 12334,
        directionMode = DirectionMode.SINGLE, primaryBearing = 0f, secondaryBearing = null,
        dirConfidence = DirectionConfidence.HIGH, speedLimitKmh = 50, isHighway = false,
        isSectionSpeed = false, isRedLightCombo = false, city = DemoLocations.CITY, district = DemoLocations.DISTRICT,
        address = "中華路", deptName = DemoLocations.POLICE_DEPT, branchName = DemoLocations.POLICE_BRANCH, rawDirection = "南向北",
    )

    @Test
    fun overspeedPulse_representsRedCardOnlyAfter10sThrottleInterval() {
        val host = Host()
        var now = 100_000L
        val presenter = CarAlertPresenter(
            host = host,
            markerRenderer = SpeedCamMarkerRenderer(density = 2.0f),
            nowProvider = { now },
        )
        val c = cam()

        presenter.onAlertEvent(AlertEvent.Overspeed(c, 250, 65, 50))
        assertEquals(1, host.shown.size)

        // 1.8 秒節流脈衝：10 秒內不重發
        now += 1_800L
        presenter.onAlertEvent(AlertEvent.OverspeedPulse(c, 220, 66, 50))
        now += 6_000L
        presenter.onAlertEvent(AlertEvent.OverspeedPulse(c, 150, 66, 50))
        assertEquals("距上次顯示未滿 10 秒不應重發", 1, host.shown.size)

        // 滿 10 秒（卡片 12 秒內將消失）：重發紅卡
        now += 2_300L // 距首次 10.1 秒
        presenter.onAlertEvent(AlertEvent.OverspeedPulse(c, 90, 68, 50))
        assertEquals(2, host.shown.size)
        assertEquals("遞增 alertId", host.shown[0].id + 1, host.shown[1].id)

        // 重發後再次進入新的 10 秒節流
        now += 3_000L
        presenter.onAlertEvent(AlertEvent.OverspeedPulse(c, 60, 68, 50))
        assertEquals(2, host.shown.size)

        // 卡片消失（12 秒）後下一次達節流間隔的脈衝再度重發
        now += 8_000L
        presenter.onAlertEvent(AlertEvent.OverspeedPulse(c, 40, 68, 50))
        assertEquals(3, host.shown.size)
    }
}
