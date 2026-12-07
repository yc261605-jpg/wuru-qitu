package com.motonav.app.engine.navsdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavsdkCarCameraSignalsTest {

    @Test
    fun SDK自行停止跟車只累計中斷次數_不進入手動控制() {
        val signals = NavsdkCarCameraSignals()
        signals.onNativeFollowLost()
        signals.onNativeFollowLost()
        assertEquals(2, signals.nativeFollowLostCount.value)
        assertFalse(signals.userCameraOverride.value)
    }

    @Test
    fun 使用者手勢才進入手動控制_清除後解除() {
        val signals = NavsdkCarCameraSignals()
        signals.onUserGesture()
        assertTrue(signals.userCameraOverride.value)
        assertEquals(0, signals.nativeFollowLostCount.value)
        signals.clearUserCameraOverride()
        assertFalse(signals.userCameraOverride.value)
    }
}
