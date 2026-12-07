package com.motonav.app.core.navapi

import android.app.Activity
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.RouteStep
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface EngineState {
    data object Uninitialized : EngineState
    data object Initializing : EngineState
    data object Ready : EngineState
    data object Guiding : EngineState
    data class Failed(
        val reason: EngineError,
        val detail: String = "",
    ) : EngineState
}

enum class EngineError {
    API_KEY_MISSING,
    NOT_AUTHORIZED,
    TERMS_NOT_ACCEPTED,
    NETWORK,
    QUOTA_LOCAL,
    NO_ROUTE,
    UNKNOWN,
}

data class EngineCapabilities(
    val flavorName: String,
    val speaksGuidance: Boolean,
    val providesRoadSnappedLocation: Boolean,
    val hasBuiltInPhoneUi: Boolean,
)

enum class DiagnosticStatus {
    PENDING,
    RUNNING,
    PASS,
    WARN,
    FAIL,
}

data class DiagnosticStepResult(
    val title: String,
    val status: DiagnosticStatus,
    val detail: String,
)

data class M1DiagnosticReport(
    val engineFlavor: String,
    val apiKeyCheck: DiagnosticStepResult,
    val navigatorInitCheck: DiagnosticStepResult,
    val twoWheelerRouteCheck: DiagnosticStepResult,
) {
    val allPassed: Boolean
        get() = apiKeyCheck.status == DiagnosticStatus.PASS &&
            navigatorInitCheck.status == DiagnosticStatus.PASS &&
            twoWheelerRouteCheck.status == DiagnosticStatus.PASS
}

data class CameraRoadInstruction(val distanceAheadM: Int, val roadName: String)

/**
 * @property pending 改道中：舊路線的測速提醒暫停
 * @property rerouteFailed 改道失敗（例如離線）：[points] 仍為原路線，等騎回原路線後由引擎重新發布；
 *   期間改用巡航的方向＋路名比對
 */
data class CameraRouteState(
    val revision: Long = 0,
    val pending: Boolean = false,
    val points: List<GeoPoint> = emptyList(),
    val steps: List<RouteStep> = emptyList(),
    val rerouteFailed: Boolean = false,
)

interface NavigationEngine {
    val capabilities: EngineCapabilities
    val state: StateFlow<EngineState>
    val guidance: StateFlow<GuidanceState?>

    /** M2-T4：目前導航路線解碼點集（fallback 開導航與偏航重算即時更新，供手機端地圖折線渲染） */
    val activeRoutePolyline: StateFlow<List<GeoPoint>>
        get() = EMPTY_POLYLINE

    val cameraRouteState: StateFlow<CameraRouteState>
        get() = INITIAL_CAMERA_ROUTE

    val cameraRoadInstructions: StateFlow<List<CameraRoadInstruction>>
        get() = EMPTY_ROAD_INSTRUCTIONS

    /** M3-T3：目前尚未抵達的中途停靠點清單（抵達中途點或即時更新停靠點時同步） */
    val remainingWaypoints: StateFlow<List<Destination>>
        get() = EMPTY_WAYPOINTS

    fun areTermsAccepted(): Boolean

    /**
     * 開啟 App 時呼叫：引擎若需使用者同意第三方服務條款（Google Navigation SDK），在此顯示條款對話框。
     * 回傳是否已同意；拒絕時不初始化導航，手機與車機都不能開始導航。
     */
    suspend fun requestTermsIfNeeded(activity: Activity): Boolean = true
    suspend fun initialize(activity: Activity): EngineState
    suspend fun ensureInitializedForCar(): EngineState = state.value
    suspend fun probeTwoWheelerRoute(dest: Destination): DiagnosticStepResult
    suspend fun startGuidance(dest: Destination, option: RouteOption? = null): Result<Unit>

    /** M3-T3：多停靠點啟動導航（預設委託舊簽章維持向後相容） */
    suspend fun startGuidance(
        dest: Destination,
        waypoints: List<Destination>,
        option: RouteOption? = null,
    ): Result<Unit> = startGuidance(dest = dest, option = option)

    /** M3-T3：導航進行中即時更新中途停靠點（保留現行導航會話並重算） */
    suspend fun updateWaypoints(
        dest: Destination,
        waypoints: List<Destination>,
    ): Result<Unit> = Result.failure(UnsupportedOperationException("目前導航引擎不支援導航中修改停靠點"))

    /** M3-T3：抵達中途停靠點後立即續行下一站（亦可由 3 秒倒數自動觸發） */
    fun continueToNextWaypoint() = Unit

    fun stopGuidance()
    fun setVoiceEnabled(enabled: Boolean)
    fun setSimulation(enabled: Boolean)

    companion object {
        private val INITIAL_CAMERA_ROUTE: StateFlow<CameraRouteState> = MutableStateFlow(CameraRouteState())
        private val EMPTY_ROAD_INSTRUCTIONS: StateFlow<List<CameraRoadInstruction>> =
            MutableStateFlow(emptyList())
        private val EMPTY_POLYLINE: StateFlow<List<GeoPoint>> =
            MutableStateFlow<List<GeoPoint>>(emptyList()).asStateFlow()
        private val EMPTY_WAYPOINTS: StateFlow<List<Destination>> =
            MutableStateFlow<List<Destination>>(emptyList()).asStateFlow()
    }
}

interface LocationProvider {
    val fixes: Flow<GeoFix>
    fun start()
    fun stop()

    /**
     * NB1：單次即時定位。已取得定位權限時以一次性定位（含逾時）取得真實座標；
     * 無權限、逾時或失敗時回傳 null。不依賴 [start]，行程開始前即可呼叫。
     */
    suspend fun awaitCurrentFix(timeoutMs: Long = 10_000L): GeoFix?
}

interface RoutePlanner {
    suspend fun preview(
        origin: GeoPoint,
        dest: Destination,
        maxOptions: Int = 3,
        bypassCache: Boolean = false,
        quotaCategory: QuotaCategory = QuotaCategory.ROUTES_PREVIEW,
    ): Result<List<RouteOption>>

    /** M3-T3：帶中途停靠點之多站路線預覽（預設委託舊簽章維持向後相容） */
    suspend fun preview(
        origin: GeoPoint,
        dest: Destination,
        waypoints: List<Destination>,
        maxOptions: Int = 3,
        bypassCache: Boolean = false,
        quotaCategory: QuotaCategory = QuotaCategory.ROUTES_PREVIEW,
    ): Result<List<RouteOption>> = preview(
        origin = origin,
        dest = dest,
        maxOptions = maxOptions,
        bypassCache = bypassCache,
        quotaCategory = quotaCategory,
    )
}
