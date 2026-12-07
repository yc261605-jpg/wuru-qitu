package com.motonav.app.core.model

enum class DirectionMode {
    /** 明確單向，比對 primaryBearing (±45°) */
    SINGLE,

    /** 軸向雙向（南北或東西），比對 primaryBearing 或 secondaryBearing (±45°) */
    BI_AXIS,

    /** 不分方向（泛用雙向、多向或地標描述），跳過方向角篩選 */
    ALL,
}

enum class DirectionConfidence(val level: Int) {
    LOW(0),
    MEDIUM(1),
    HIGH(2);

    companion object {
        fun fromLevel(level: Int): DirectionConfidence =
            entries.firstOrNull { it.level == level } ?: LOW
    }
}

enum class CameraType(
    val shortLabel: String,
    val speechLabel: String,
) {
    FIXED_SPEED(shortLabel = "固定測速", speechLabel = "固定式測速照相"),
    RED_LIGHT(shortLabel = "闖紅燈測速", speechLabel = "闖紅燈照相"),
    SECTION_SPEED(shortLabel = "區間測速", speechLabel = "區間測速"),
}

enum class AlertTriggerMode {
    /** 預設：只要接近有效測速點（無論當下有無超速），即觸發視覺＋語音／接近提示 */
    ALWAYS_ON_APPROACH,

    /** 選配：僅在車速超過速限時警示 */
    OVERSPEED_ONLY,
}

data class SpeedCamAlertPreferences(
    val triggerMode: AlertTriggerMode = AlertTriggerMode.ALWAYS_ON_APPROACH,
    val overspeedToneEnabled: Boolean = true,
    val passedChimeEnabled: Boolean = true,
    /** 預設 true：車機平常隱藏測速圖示，進入 500m 接近才跳出並開始倒數 */
    val showOnlyApproachingCameraOnCar: Boolean = true,
    /** 預設 false：巡航時允許手機依系統時間自動休眠或按電源鍵關螢幕，靠前景服務＋WakeLock 背景偵測 */
    val keepScreenOnDuringCruise: Boolean = false,
    /** M3-T1 預設 true：400→100 m 每 100 公尺精簡語音倒數 */
    val countdownVoiceEnabled: Boolean = true,
    /** M3-T1 預設 true：安全通過後語音提示「已通過」 */
    val passedVoiceEnabled: Boolean = true,
)

data class SpeedCamera(
    val id: Long,
    val lat: Double,
    val lng: Double,
    val gridLat: Int,
    val gridLng: Int,
    val directionMode: DirectionMode,
    val primaryBearing: Float?,
    val secondaryBearing: Float?,
    val dirConfidence: DirectionConfidence,
    val speedLimitKmh: Int,
    val isHighway: Boolean,
    val isSectionSpeed: Boolean,
    val isRedLightCombo: Boolean,
    val city: String,
    val district: String,
    val address: String,
    val deptName: String,
    val branchName: String,
    val rawDirection: String,
    /** v1.6.0：資料來源（預設主來源 7320，舊資料升級後亦為 7320） */
    val source: CameraSource = CameraSource.NPA_7320,
) {
    val point: GeoPoint
        get() = GeoPoint(lat, lng)

    /** 優先序：SECTION_SPEED > RED_LIGHT > FIXED_SPEED（絕不使用「科技」關鍵字避免誤判學校／公司地名） */
    val cameraType: CameraType
        get() = when {
            isSectionSpeed -> CameraType.SECTION_SPEED
            isRedLightCombo -> CameraType.RED_LIGHT
            else -> CameraType.FIXED_SPEED
        }

    val displayLocation: String
        get() = buildString {
            append(city)
            if (district.isNotBlank()) {
                append(district)
            }
            if (address.isNotBlank()) {
                if (isNotEmpty()) append(' ')
                append(address)
            }
        }
}

data class CameraMatchConfig(
    val searchRadiusM: Double = 600.0,
    val forwardAngleMaxDeg: Double = 30.0,
    val cameraHeadingMaxDiffDeg: Double = 45.0,
    val firstWarningDistanceM: Double = 500.0,
    val secondWarningDistanceM: Double = 200.0,
    val lowSpeedThresholdKmh: Double = 5.0,
    val minBearingFallbackDistanceM: Double = 10.0,
    val overspeedRangeM: Double = 300.0,
    val overspeedToleranceKmh: Double = 0.0,
    val overspeedHysteresisKmh: Double = 2.0,
    val overspeedRequiredSamples: Int = 2,
    val passedCloseDistanceM: Double = 50.0,
    val passedRearAngleDeg: Double = 90.0,
    val passedIncreasingSamples: Int = 3,
    val resetDistanceM: Double = 800.0,
    val lostTimeoutMs: Long = 60_000L,
    val excludeHighwayByDefault: Boolean = true,
    val overspeedBeepIntervalMs: Long = 1_800L,
    val alertStepBucketsM: List<Int> = listOf(500, 400, 300, 200, 100, 50),
)

enum class CameraTrackPhase {
    IDLE,
    WARNED_500,
    WARNED_200,
    PASSED,
}

data class ActiveCameraAlert(
    val camera: SpeedCamera,
    val distanceM: Int,
    val distanceBucketM: Int,
    val isOverspeed: Boolean,
    val currentSpeedKmh: Int,
    val phase: CameraTrackPhase,
    val progressFraction: Float = 0f,
    val displayStepBucketM: Int = distanceBucketM,
)

sealed interface AlertEvent {
    data class Approach(
        val camera: SpeedCamera,
        val distanceM: Int,
        val distanceBucketM: Int,
        /** true = 首次進場（播完整語音）；false = 已提醒過的 200 m 階梯 */
        val isInitialApproach: Boolean = true,
    ) : AlertEvent

    data class ApproachingProgress(
        val camera: SpeedCamera,
        val distanceM: Int,
        val stepBucketM: Int,
        val currentSpeedKmh: Int,
        val isOverspeed: Boolean,
    ) : AlertEvent

    data class Overspeed(
        val camera: SpeedCamera,
        val distanceM: Int,
        val currentSpeedKmh: Int,
        val speedLimitKmh: Int,
        val playAudio: Boolean = true,
    ) : AlertEvent

    data class OverspeedPulse(
        val camera: SpeedCamera,
        val distanceM: Int,
        val currentSpeedKmh: Int,
        val speedLimitKmh: Int,
    ) : AlertEvent

    data class OverspeedCleared(
        val cameraId: Long,
    ) : AlertEvent

    data class PassedChime(
        val camera: SpeedCamera,
    ) : AlertEvent

    data class Cleared(
        val cameraId: Long,
        val reason: ClearReason,
    ) : AlertEvent

    enum class ClearReason {
        PASSED,
        LOST_DIRECTION,
        SUPERSEDED,
        STOPPED,
    }
}

/** 區間長度來源（M3-T2 三層解析）。 */
enum class SectionLengthSource {
    /** 內建公開校正目錄（CSV 無里程之隧道／路口地標） */
    CATALOG_EXACT,

    /** 由地址里程文字即時解析 */
    ADDRESS_PARSED,

    /** 無法得知長度 → 純均速監控 (OPEN_ENDED) */
    UNKNOWN,
}

data class ResolvedSectionSpec(
    val lengthMeters: Int?,
    val source: SectionLengthSource,
    /** 同列含多段里程且無法分辨方向時，長度僅供參考 */
    val isEstimatedMultiSegment: Boolean = false,
)

data class ActiveSectionSpeedState(
    val camera: SpeedCamera,
    val speedLimitKmh: Int,
    /** null = OPEN_ENDED 降級模式 */
    val sectionLengthM: Int?,
    val lengthSource: SectionLengthSource,
    val enteredAtMs: Long,
    val elapsedSec: Int,
    val traveledDistanceM: Int,
    val remainingDistanceM: Int?,
    /** 法定最低耗時 = ceil(L / (限速 / 3.6)) */
    val minLegalDurationSec: Int?,
    /** 神盾寬限秒數 = max(0, 法定最低耗時 - 已耗秒數) */
    val graceRemainingSec: Int?,
    val averageSpeedKmh: Int,
    val recommendedMaxSpeedKmh: Int?,
    /** 進入前 5 秒或行駛 < 50 m 的防抖期 */
    val isStabilizing: Boolean,
    val isAverageOverspeed: Boolean,
    /** GPS 中斷時以末速推估距離（隧道保底） */
    val isTunnelEstimated: Boolean,
    val progressFraction: Float,
)

sealed interface SectionSpeedEvent {
    data class Entered(val state: ActiveSectionSpeedState) : SectionSpeedEvent
    data class AverageOverspeed(val state: ActiveSectionSpeedState, val playAudio: Boolean = true) : SectionSpeedEvent
    data class AverageOverspeedCleared(val cameraId: Long) : SectionSpeedEvent
    data class Completed(
        val camera: SpeedCamera,
        val finalAverageSpeedKmh: Int,
        val elapsedSec: Int,
        /** 以成對終點提早結算時的終點測速點 ID */
        val endCameraId: Long? = null,
    ) : SectionSpeedEvent
    data class Cancelled(val cameraId: Long, val reason: CancelReason) : SectionSpeedEvent

    enum class CancelReason { TIMEOUT, IDLE_STOPPED, OFF_CORRIDOR, USER_DISMISSED, TRIP_STOPPED }
}
