package com.motonav.app.engine.navsdk

import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.Maneuver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteDowngradeNoticeTest {

    private val state = GuidanceState(
        maneuver = Maneuver.UNKNOWN,
        roadName = null,
        instruction = null,
        distanceToStepM = 0,
        remainingDistanceM = 100,
        remainingTimeSec = 10,
        etaEpochMs = 0L,
        phase = GuidanceState.Phase.ENROUTE,
    )

    @Test
    fun noticeIsAttachedOnlyToFirstGuidanceAfterDowngrade() {
        val notice = RouteDowngradeNotice()
        assertNull(notice.applyOnce(state).rerouteNotice)

        notice.arm()
        assertEquals("路線已重新計算，請確認行經路段", notice.applyOnce(state).rerouteNotice)
        assertNull(notice.applyOnce(state).rerouteNotice)

        notice.arm()
        notice.clear()
        assertNull(notice.applyOnce(state).rerouteNotice)
    }
}
