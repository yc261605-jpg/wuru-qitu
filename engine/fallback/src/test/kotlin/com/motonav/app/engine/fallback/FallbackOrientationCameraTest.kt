package com.motonav.app.engine.fallback

import com.motonav.app.core.model.MapOrientationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3.1-T3：fallback 2D 正俯視朝向 —— NORTH_UP 固定 bearing 0 且關閉前瞻偏置。
 */
class FallbackOrientationCameraTest {

    @Test
    fun northUp_alwaysBearingZero() {
        assertEquals(0f, FallbackOrientationCamera.resolveBearing(135f, MapOrientationMode.NORTH_UP))
        assertEquals(0f, FallbackOrientationCamera.resolveBearing(null, MapOrientationMode.NORTH_UP))
        assertEquals(0f, FallbackOrientationCamera.resolveBearing(Float.NaN, MapOrientationMode.NORTH_UP))
    }

    @Test
    fun headingUp_followsNormalizedBearing() {
        assertEquals(135f, FallbackOrientationCamera.resolveBearing(135f, MapOrientationMode.HEADING_UP))
        assertEquals(270f, FallbackOrientationCamera.resolveBearing(-90f, MapOrientationMode.HEADING_UP))
        assertEquals(10f, FallbackOrientationCamera.resolveBearing(370f, MapOrientationMode.HEADING_UP))
        assertNull(FallbackOrientationCamera.resolveBearing(null, MapOrientationMode.HEADING_UP))
        assertNull(FallbackOrientationCamera.resolveBearing(Float.NaN, MapOrientationMode.HEADING_UP))
    }

    @Test
    fun lookAheadBias_onlyInHeadingUp() {
        assertTrue(FallbackOrientationCamera.lookAheadBiasEnabled(true, MapOrientationMode.HEADING_UP))
        assertFalse(FallbackOrientationCamera.lookAheadBiasEnabled(true, MapOrientationMode.NORTH_UP))
        assertFalse(FallbackOrientationCamera.lookAheadBiasEnabled(false, MapOrientationMode.HEADING_UP))
    }
}
