package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.SpeedCamera

/**
 * 內建模擬行車劇本產生器，讓開發者在尚未填入 Google API Key 時
 * 即可於手機 UI 一鍵驗證 M4 資料庫查詢與 M5 比對／狀態機／超速紅卡／語音提醒。
 */
object SpeedCamSimulator {

    enum class Scenario(val title: String, val description: String) {
        APPROACH_WITH_OVERSPEED(
            title = "正向通過 + 超速紅卡",
            description = "距測速點 650m 出發，500m 首次提醒、200m 二次提醒，300m 內超速轉紅，通過後清除",
        ),
        RED_LIGHT_GPS_DRIFT(
            title = "紅燈停車飄移防誤報",
            description = "距測速點 350m 停紅燈（速度 < 5 km/h）並隨機飄移航向 15 秒，驗證鎖定航向不誤報",
        ),
        OPPOSITE_DIRECTION(
            title = "反方向通過不誤報",
            description = "以與拍攝方向相反 180° 行駛經過單向測速點，驗證 0 次提醒",
        ),
        SECTION_SPEED_TIMING(
            title = "區間測速計時＋均速超速演練",
            description = "500→100m 語音倒數後進入區間，前半超速 78 km/h、後半降到 42 km/h，3 倍速跑到終點",
        ),
    }

    /** 區間演練優先採用台13甲（1,200 m、限速 60）。 */
    fun pickSectionDemoCamera(cameras: List<SpeedCamera>): SpeedCamera? =
        cameras.firstOrNull { it.isSectionSpeed && it.address.contains("台13甲") && it.primaryBearing != null }
            ?: pickSampleCamera(cameras, CameraType.SECTION_SPEED)?.takeIf { it.isSectionSpeed }

    private const val SECTION_STEP_MS = 1_500L
    private const val SECTION_FALLBACK_LENGTH_M = 1_200
    private const val SECTION_APPROACH_START_M = 600.0
    private const val SECTION_OVERRUN_M = 200.0

    /**
     * 依指定測速類型挑選最適合的模擬樣本（優先單向明確航向點位，其次任一符合類型點位）。
     */
    fun pickSampleCamera(
        cameras: List<SpeedCamera>,
        preferredType: CameraType,
    ): SpeedCamera? {
        val ofType = cameras.filter { it.cameraType == preferredType }
        return ofType.firstOrNull { it.directionMode == DirectionMode.SINGLE && it.primaryBearing != null }
            ?: ofType.firstOrNull { it.primaryBearing != null }
            ?: ofType.firstOrNull()
    }

    /**
     * 依指定測速點產生一組 1 Hz 模擬 GeoFix 序列。
     */
    fun generateFixes(
        camera: SpeedCamera,
        scenario: Scenario,
        startTimeMs: Long = System.currentTimeMillis(),
    ): List<GeoFix> {
        val targetHeading = camera.primaryBearing?.toDouble() ?: 0.0
        val approachFromBearing = GeoMath.normalizeAngle(targetHeading + 180.0)
        val limitMps = camera.speedLimitKmh / 3.6

        return when (scenario) {
            Scenario.SECTION_SPEED_TIMING -> {
                val length = SectionSpeedLengthResolver.resolve(camera, targetHeading.toFloat()).lengthMeters
                    ?: SECTION_FALLBACK_LENGTH_M
                val steps = mutableListOf<GeoFix>()
                // travelled < 0 表示尚未到起點
                var travelled = -SECTION_APPROACH_START_M
                var tick = 0
                while (travelled <= length + SECTION_OVERRUN_M) {
                    val speedKmh = when {
                        travelled < 0.0 -> (camera.speedLimitKmh - 5.0).coerceAtLeast(30.0)
                        travelled < length / 2.0 -> camera.speedLimitKmh * 1.3
                        else -> camera.speedLimitKmh * 0.7
                    }
                    val point = if (travelled < 0.0) {
                        GeoMath.destinationPoint(camera.point, approachFromBearing, -travelled)
                    } else {
                        GeoMath.destinationPoint(camera.point, targetHeading, travelled)
                    }
                    steps.add(
                        GeoFix(
                            point = point,
                            bearingDeg = targetHeading.toFloat(),
                            speedMps = (speedKmh / 3.6).toFloat(),
                            accuracyM = 5f,
                            timeMs = startTimeMs + tick * SECTION_STEP_MS,
                            roadSnapped = true,
                        ),
                    )
                    travelled += speedKmh / 3.6 * (SECTION_STEP_MS / 1000.0)
                    tick++
                }
                steps
            }

            Scenario.APPROACH_WITH_OVERSPEED -> {
                // 從 650m 前往 -120m（通過後繼續走），每步約 25m（1 秒）
                val steps = mutableListOf<GeoFix>()
                var dist = 650.0
                var tick = 0
                while (dist >= -140.0) {
                    val point = if (dist >= 0.0) {
                        GeoMath.destinationPoint(camera.point, approachFromBearing, dist)
                    } else {
                        GeoMath.destinationPoint(camera.point, targetHeading, -dist)
                    }
                    // 在 280m..120m 模擬超速（速限 + 15 km/h），其餘維持速限 - 5 km/h
                    val speedKmh = when {
                        dist in 110.0..280.0 -> camera.speedLimitKmh + 15.0
                        else -> (camera.speedLimitKmh - 5.0).coerceAtLeast(35.0)
                    }
                    steps.add(
                        GeoFix(
                            point = point,
                            bearingDeg = targetHeading.toFloat(),
                            speedMps = (speedKmh / 3.6).toFloat(),
                            accuracyM = 5f,
                            timeMs = startTimeMs + tick * 1000L,
                            roadSnapped = true,
                        ),
                    )
                    dist -= 25.0
                    tick++
                }
                steps
            }

            Scenario.RED_LIGHT_GPS_DRIFT -> {
                val stopPoint = GeoMath.destinationPoint(camera.point, approachFromBearing, 350.0)
                val driftHeadings = listOf(0f, 45f, 120f, 210f, 300f, 10f, 180f, 95f, 260f, 15f)
                driftHeadings.mapIndexed { idx, heading ->
                    val jitterPoint = GeoMath.destinationPoint(stopPoint, heading.toDouble(), 2.0)
                    GeoFix(
                        point = jitterPoint,
                        bearingDeg = heading,
                        speedMps = 0.4f, // 1.44 km/h < 5 km/h
                        accuracyM = 8f,
                        timeMs = startTimeMs + idx * 1000L,
                        roadSnapped = false,
                    )
                }
            }

            Scenario.OPPOSITE_DIRECTION -> {
                val oppositeHeading = GeoMath.normalizeAngle(targetHeading + 180.0)
                val startFromBearing = targetHeading
                val steps = mutableListOf<GeoFix>()
                var dist = 600.0
                var tick = 0
                while (dist >= -80.0) {
                    val point = if (dist >= 0.0) {
                        GeoMath.destinationPoint(camera.point, startFromBearing, dist)
                    } else {
                        GeoMath.destinationPoint(camera.point, oppositeHeading, -dist)
                    }
                    steps.add(
                        GeoFix(
                            point = point,
                            bearingDeg = oppositeHeading.toFloat(),
                            speedMps = (limitMps * 0.9).toFloat(),
                            accuracyM = 5f,
                            timeMs = startTimeMs + tick * 1000L,
                            roadSnapped = true,
                        ),
                    )
                    dist -= 30.0
                    tick++
                }
                steps
            }
        }
    }
}
