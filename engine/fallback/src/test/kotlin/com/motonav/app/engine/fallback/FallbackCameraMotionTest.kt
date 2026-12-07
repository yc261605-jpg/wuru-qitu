package com.motonav.app.engine.fallback

import com.motonav.app.core.model.GeoPoint
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackCameraMotionTest {

    private val origin = GeoPoint(24.6800, 120.8800)

    @Test
    fun 首次定位直接移動() {
        assertFalse(FallbackCameraMotion.shouldAnimate(null, origin))
    }

    @Test
    fun 連續跟車用動畫_瞬移超過150公尺直接移動() {
        assertTrue(FallbackCameraMotion.shouldAnimate(origin, GeoPoint(24.6809, 120.8800))) // 約 100m
        assertFalse(FallbackCameraMotion.shouldAnimate(origin, GeoPoint(24.6820, 120.8800))) // 約 220m
    }
}
