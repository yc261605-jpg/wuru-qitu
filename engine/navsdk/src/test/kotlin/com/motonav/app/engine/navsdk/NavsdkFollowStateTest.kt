package com.motonav.app.engine.navsdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavsdkFollowStateTest {

    @Test
    fun 倍率夾在SDK允許範圍() {
        val state = NavsdkFollowState()
        state.requestZoom(30f)
        assertEquals(21f, state.zoomLevel)
        state.requestZoom(0.5f)
        assertEquals(2f, state.zoomLevel)
        state.requestZoom(15.6f)
        assertEquals(15.6f, state.zoomLevel)
        state.requestZoom(Float.NaN)
        assertNull(state.zoomLevel)
    }

    @Test
    fun 只有非預期停止跟車才視為手動控制() {
        val state = NavsdkFollowState()
        assertFalse(state.isUnexpectedStop(cameraStillFollowing = false))
        state.onFollowStarted()
        assertFalse("過期回呼", state.isUnexpectedStop(cameraStillFollowing = true))
        assertTrue(state.isUnexpectedStop(cameraStillFollowing = false))
        assertFalse("同一次中斷只通知一次", state.isUnexpectedStop(cameraStillFollowing = false))
        state.onFollowStarted()
        state.onProgrammaticStop()
        assertFalse(state.isUnexpectedStop(cameraStillFollowing = false))
    }

    @Test
    fun 關閉跟車清除待套用倍率() {
        val state = NavsdkFollowState()
        state.requestZoom(16f)
        state.onFollowStarted()
        state.reset()
        assertNull(state.zoomLevel)
        assertFalse(state.isUnexpectedStop(cameraStillFollowing = false))
    }
}
