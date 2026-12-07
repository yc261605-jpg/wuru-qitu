package com.motonav.app.engine.fallback

import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.navapi.CarSurfaceGeometry
import kotlin.math.cos
import kotlin.math.sqrt

/** M2.3：fallback 3D 跟車鏡頭移動方式（純邏輯） */
internal object FallbackCameraMotion {
    const val ANIMATION_MS = 650
    private const val METERS_PER_DEGREE = 111_320.0

    /** 連續跟車用動畫滑行；首次定位或瞬移超過門檻則直接移動，避免長距離飛越 */
    fun shouldAnimate(previous: GeoPoint?, next: GeoPoint): Boolean {
        if (previous == null) return false
        val dy = (next.lat - previous.lat) * METERS_PER_DEGREE
        val dx = (next.lng - previous.lng) * METERS_PER_DEGREE * cos(Math.toRadians(next.lat))
        return sqrt(dx * dx + dy * dy) <= CarSurfaceGeometry.CAMERA_JUMP_THRESHOLD_M
    }
}
