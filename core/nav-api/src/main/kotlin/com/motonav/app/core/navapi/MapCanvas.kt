package com.motonav.app.core.navapi

import android.content.Context
import android.view.View
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.lifecycle.Lifecycle
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.VehicleIconPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CameraMarker(
    val id: Long,
    val point: GeoPoint,
    val limitKmh: Int,
    val alerting: Boolean = false,
    val overspeed: Boolean = false,
    val cameraType: CameraType = CameraType.FIXED_SPEED,
    val isSectionSpeed: Boolean = cameraType == CameraType.SECTION_SPEED,
)

fun ActiveCameraAlert.toCameraMarker(): CameraMarker = CameraMarker(
    id = camera.id,
    point = camera.point,
    limitKmh = camera.speedLimitKmh,
    alerting = true,
    overspeed = isOverspeed,
    cameraType = camera.cameraType,
    isSectionSpeed = camera.isSectionSpeed,
)

/**
 * 只暴露測速與地圖顯示所需的抽象能力，不外露 GoogleMap 類別。
 */
interface MapCanvas {
    fun setCameraMarkers(markers: List<CameraMarker>)
    fun setDarkMode(dark: Boolean)
    fun setPadding(left: Int, top: Int, right: Int, bottom: Int)
    fun moveCamera(center: GeoPoint, zoom: Float = 16f)
    fun setFollowMyLocation(enabled: Boolean) = Unit

    // --- M2 新增預設方法（向後相容） ---
    /** 繪製路線折線與終點標記（fallback 導航與雙變體路線預覽使用；空 list 清除） */
    fun setRoutePolyline(points: List<GeoPoint>, destination: GeoPoint? = null) = Unit

    /** M3-T3：繪製路線折線、終點與編號中途停靠點標記 */
    fun setRoutePolyline(
        points: List<GeoPoint>,
        destination: GeoPoint?,
        waypoints: List<GeoPoint>,
    ) = setRoutePolyline(points, destination)

    /** 縮放鏡頭完整包覆指定點位（路線預覽全覽用） */
    fun fitBounds(points: List<GeoPoint>, paddingPx: Int = 96) = Unit

    /** 啟用／停用地圖藍點定位層（實作內須做權限檢查與 runCatching 保護） */
    fun setMyLocationEnabled(enabled: Boolean) = Unit

    /** 設定導航鏡頭俯角與行進方向旋轉（M3.1：預設 2D 正俯視 tilt = 0f） */
    fun moveNavigationCamera(
        center: GeoPoint,
        bearingDeg: Float?,
        zoom: Float = 17.5f,
        tiltDeg: Float = 0f,
    ) = moveCamera(center, zoom)

    /** 註冊使用者手動拖曳／縮放地圖回呼（供 fallback 暫停自動跟隨並顯示「回到目前位置」按鈕） */
    fun setOnUserMapGestureListener(listener: (() -> Unit)?) = Unit

    // --- M2.3 車機速度感應縮放（向後相容） ---
    /**
     * 以指定倍率啟用 3D 跟車（navsdk 對應 FollowMyLocationOptions.setZoomLevel）。
     * @return true 表示原生跟車已接受；false 表示底層尚未就緒（例如 Navigator 未初始化），
     * 呼叫端應降級以 moveNavigationCamera/moveCamera 定位。
     */
    fun followMyLocation(zoomLevel: Float?): Boolean {
        setFollowMyLocation(true)
        return true
    }

    /**
     * 啟用／關閉 3D 前瞻視野偏置（fallback 將自車移至可視區偏下方看更遠路線；navsdk 原生已處理故為 no-op）。
     */
    fun setCameraLookAheadBias(enabled: Boolean) = Unit

    // --- M3-T4 / M-3 自訂地圖自車圖示（向後相容） ---
    /** 套用自訂地圖自車圖示樣式與配色（DEFAULT 還原原生箭頭／藍點） */
    fun setVehicleIconPreferences(prefs: VehicleIconPreferences) = Unit

    /**
     * M-3：控制是否啟用自訂自車 Marker（具即時定位串流時為 true；車機 IDLE 非模擬時為 false，
     * 暫不掛載靜止的自訂 Marker 並保留系統原生藍點隨原生 GPS 移動）。
     */
    fun setCustomVehicleMarkerActive(active: Boolean) = Unit

    /** 更新自車位置與航向（供高 zIndex 平貼旋轉自車 Marker 250ms 平滑插值） */
    fun updateVehiclePose(point: GeoPoint, bearingDeg: Float?) = Unit

    // --- M3.1 2D 正俯視朝向（向後相容） ---
    /**
     * 設定 2D 正俯視地圖朝向（HEADING_UP / NORTH_UP）。
     * navsdk 於跟車中即時重套 CameraPerspective；fallback 記錄模式，NORTH_UP 時鏡頭 bearing 固定 0 且不套前瞻偏置。
     */
    fun setMapOrientationMode(mode: MapOrientationMode) = Unit
}

/**
 * M2 手機端地圖容器生命週期句柄：
 * 專供 Compose AndroidView + DisposableEffect 安全管理動態進出的 NavigationView / MapView，
 * 徹底避免 Activity 未銷毀時殘留 LifecycleObserver 與 OpenGL Surface 洩漏。
 */
interface PhoneMapController {
    val view: View
    val canvas: MapCanvas

    /** 標示此變體手機地圖是否已內建轉彎 Header（navsdk = true, fallback = false） */
    val hasBuiltInNavigationChrome: Boolean

    /** 切換手機地圖模式（PREVIEW 關閉 NavigationView 導航 Header；GUIDANCE 開啟導航 UI） */
    fun setNavigationUiEnabled(enabled: Boolean) = Unit

    fun onStart()
    fun onResume()
    fun onPause()
    fun onStop()
    fun release()
}

interface CarMapRenderer : SurfaceCallback {
    val canvas: StateFlow<MapCanvas?>

    /** M2.3：車機可視區域尺寸與密度（尚未收到時為 null） */
    val viewportMetrics: StateFlow<CarViewportMetrics?>
        get() = EMPTY_VIEWPORT

    /** M2.3：使用者已手動拖曳／縮放地圖，應暫停自動跟隨 */
    val userCameraOverride: StateFlow<Boolean>
        get() = FALSE_OVERRIDE

    fun clearUserCameraOverride() = Unit

    /**
     * M2.3：原生 SDK 非因使用者手勢而停止跟車的累計次數。每次遞增代表一次中斷，
     * 畫面應稍後恢復自動跟隨，不可視為手動控制。
     */
    val nativeFollowLostCount: StateFlow<Int>
        get() = NO_FOLLOW_LOST

    /** v1.4.3：最新車機 viewport 診斷快照（尚未建立 Surface 時為 null） */
    val viewportDiagnostics: StateFlow<CarViewportDiagnosticSnapshot?>
        get() = NO_DIAGNOSTICS

    /**
     * v1.4.4：更新車機底部整合狀態列（時間路程膠囊＋測速膠囊），由雙變體 Presentation Overlay 繪製。
     * 狀態列可見性改變時渲染器需重算地圖底部 padding，讓自車與 Google Logo 上移避讓。
     */
    fun setBottomStatusBarState(state: CarBottomStatusBarState) = Unit

    /** v1.4.4：註冊底部路程膠囊 X 取消鍵點擊回呼（null 解除註冊） */
    fun setOnCancelNavigationClickListener(listener: (() -> Unit)?) = Unit

    fun release()

    companion object {
        private val EMPTY_VIEWPORT: StateFlow<CarViewportMetrics?> =
            MutableStateFlow<CarViewportMetrics?>(null).asStateFlow()
        private val FALSE_OVERRIDE: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
        private val NO_FOLLOW_LOST: StateFlow<Int> = MutableStateFlow(0).asStateFlow()
        private val NO_DIAGNOSTICS: StateFlow<CarViewportDiagnosticSnapshot?> =
            MutableStateFlow<CarViewportDiagnosticSnapshot?>(null).asStateFlow()
    }
}

interface MapSurfaceFactory {
    @Deprecated("改用 createPhoneMapController 以支援 Compose 動態釋放")
    fun createPhoneMap(context: Context, lifecycle: Lifecycle): Pair<View, MapCanvas>

    fun createPhoneMapController(context: Context): PhoneMapController
    fun createCarRenderer(carContext: CarContext): CarMapRenderer
}
