package com.motonav.app.car

import com.motonav.app.core.data.places.FavoriteRepository
import com.motonav.app.core.data.speedcam.CameraRepository
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.SectionSpeedEvent
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.navapi.CarViewportDiagnosticSnapshot
import com.motonav.app.core.navapi.MapSurfaceFactory
import com.motonav.app.core.navapi.NavigationEngine
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.feature.speedcam.SpeechArbiter
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

private val NO_SECTION_SPEED: StateFlow<ActiveSectionSpeedState?> = MutableStateFlow(null)
private val NO_SECTION_EVENTS: SharedFlow<SectionSpeedEvent> = MutableSharedFlow()
private val EMPTY_WAYPOINTS: StateFlow<List<Destination>> = MutableStateFlow(emptyList())
private val DEFAULT_VEHICLE_ICON: StateFlow<VehicleIconPreferences> = MutableStateFlow(VehicleIconPreferences())
private val DEFAULT_ORIENTATION_MODE: StateFlow<MapOrientationMode> = MutableStateFlow(MapOrientationMode.DEFAULT)
private val NO_CAMERA_DATA_VERSION: StateFlow<Long> = MutableStateFlow(0L)

/**
 * 由 Application 實作的車機依賴介面，使 :car 模組完全不依賴 :app 或任何 :engine:*。
 */
interface CarAppDependencyProvider {
    val requiresPhoneSetup: Boolean get() = false
    val engineFlavor: String
    val isApiKeyConfigured: Boolean
    val navigationEngine: NavigationEngine
    val mapSurfaceFactory: MapSurfaceFactory
    val routePlanner: RoutePlanner
    val favoriteRepository: FavoriteRepository
    val cameraRepository: CameraRepository
    val speechArbiter: SpeechArbiter

    val latestFix: StateFlow<GeoFix?>

    /** 僅真實定位（不含模擬座標）；待命態地圖鏡頭以此為準 */
    val realLatestFix: StateFlow<GeoFix?>
    val activeCameraAlert: StateFlow<ActiveCameraAlert?>
    val alertEvents: SharedFlow<AlertEvent>

    /** v1.6.0：測速資料整批更新版本號；改變時車機測速標記重新查詢（預設固定不變） */
    val cameraDataVersion: StateFlow<Long>
        get() = NO_CAMERA_DATA_VERSION

    /** M3-T2：進行中的區間測速（預設無，供未支援區間的實作沿用） */
    val activeSectionSpeed: StateFlow<ActiveSectionSpeedState?>
        get() = NO_SECTION_SPEED
    val sectionSpeedEvents: SharedFlow<SectionSpeedEvent>
        get() = NO_SECTION_EVENTS

    val excludeHighway: StateFlow<Boolean>
    val alertPreferences: StateFlow<SpeedCamAlertPreferences>

    /** N2 / M2.1-T1：全域行程運作狀態與目的地，驅動車機單一全螢幕地圖三態自動切換 */
    val isTripActive: StateFlow<Boolean>
    val activeDestination: StateFlow<Destination?>
    val activeRoutePoints: StateFlow<List<GeoPoint>>
    val isSimulating: StateFlow<Boolean>

    /** M3-T3：目前尚未抵達之中途停靠點（供車機地圖即時同步繪製編號標記） */
    val activeWaypoints: StateFlow<List<Destination>>
        get() = EMPTY_WAYPOINTS

    /** M3-T4：地圖自車圖示樣式與配色偏好（手機一改，車機即時套用） */
    val vehicleIconPreferences: StateFlow<VehicleIconPreferences>
        get() = DEFAULT_VEHICLE_ICON

    /** M3.1-T1：2D 正俯視朝向模式（車機 ActionStrip 切換，手機即時同步） */
    val mapOrientationMode: StateFlow<MapOrientationMode>
        get() = DEFAULT_ORIENTATION_MODE

    /** M3.1-T1：切換朝向並回傳切換後的模式（預設實作不持久化，僅回傳目前值的反向） */
    fun toggleMapOrientationMode(): MapOrientationMode = mapOrientationMode.value.toggled()

    /** v1.4.3：回報最新車機 viewport 診斷快照，供手機診斷頁顯示（預設不保存） */
    fun publishCarViewportDiagnostics(snapshot: CarViewportDiagnosticSnapshot) = Unit

    fun hasLocationPermission(): Boolean

    /**
     * NB1：取得導航算路用的真實起點（≤ 30 秒的真實定位，否則單次即時定位，10 秒逾時）；
     * 無權限或逾時回 null。不含模擬演練座標。
     */
    suspend fun awaitOriginFix(): GeoFix?

    /**
     * 車機開啟畫面且尚無真實定位時，觸發一次輕量單次定位並寫入狀態（絕不啟動前景服務）。
     */
    suspend fun ensureInitialLocationForCar(): GeoFix? = null

    /** M2：是否已有進行中的導航行程（非純巡航），供車機防呆避免巡航入口誤砍手機導航 */
    fun hasActiveNavigationSession(): Boolean

    suspend fun startNavigationTrip(dest: Destination, option: RouteOption? = null): Result<Unit>
    fun startCruiseTrip(): Result<Unit>
    fun stopTrip()

    /** m4：車機斷線時呼叫，只停止由車機發起的行程，不影響手機自行開啟的巡航 */
    fun stopCarInitiatedTrip()
}
