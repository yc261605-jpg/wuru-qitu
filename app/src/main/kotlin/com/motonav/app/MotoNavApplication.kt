package com.motonav.app

import android.app.Application
import com.motonav.app.car.CarAppDependencyProvider
import com.motonav.app.core.data.places.FavoriteRepository
import com.motonav.app.core.data.speedcam.CameraDataUpdateWorker
import com.motonav.app.core.data.speedcam.CameraRepository
import com.motonav.app.core.data.speedcam.CameraUpdateDependencyProvider
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.SectionSpeedEvent
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.navapi.CarViewportDiagnosticSnapshot
import com.motonav.app.core.navapi.MapSurfaceFactory
import com.motonav.app.core.navapi.NavigationEngine
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.di.AppGraph
import com.motonav.app.di.EngineBindings
import com.motonav.app.security.GoogleKeyStore
import com.motonav.app.di.TripInitiator
import com.motonav.app.feature.speedcam.SpeechArbiter
import com.motonav.app.speedcam.SpeedCamUpdateUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class MotoNavApplication : Application(), CarAppDependencyProvider, CameraUpdateDependencyProvider {

    lateinit var appGraph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.IS_PUBLIC_EDITION) {
            GoogleKeyStore(this).read()?.let(EngineBindings::configureRuntimeKey)
        }
        appGraph = AppGraph(this)
        appGraph.appScope.launch {
            try {
                appGraph.initializeLocalData()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 錯誤已記錄於 appGraph.lastErrorMessage
            }
        }
        runCatching {
            CameraDataUpdateWorker.enqueueIfDue(this, force = false)
        }
    }

    override val sharedCameraRepository: CameraRepository
        get() = appGraph.cameraRepository

    /** v1.6.0：背景 Worker 經共用控制器更新（與手動更新單飛，並刷新比對引擎與三處 UI） */
    override suspend fun runSpeedCamUpdate(force: Boolean): Boolean =
        appGraph.speedCamUpdateController.runUpdate(force).phase != SpeedCamUpdateUiState.Phase.Failed

    override val engineFlavor: String
        get() = appGraph.engineFlavor
    override val requiresPhoneSetup: Boolean
        get() = BuildConfig.IS_PUBLIC_EDITION && !appGraph.isApiKeyConfigured
    override val isApiKeyConfigured: Boolean
        get() = appGraph.isApiKeyConfigured
    override val navigationEngine: NavigationEngine
        get() = appGraph.navigationEngine
    override val mapSurfaceFactory: MapSurfaceFactory
        get() = appGraph.mapSurfaceFactory
    override val routePlanner: RoutePlanner
        get() = appGraph.routePlanner
    override val favoriteRepository: FavoriteRepository
        get() = appGraph.favoriteRepository
    override val cameraRepository: CameraRepository
        get() = appGraph.cameraRepository
    override val speechArbiter: SpeechArbiter
        get() = appGraph.speechArbiter
    override val latestFix: StateFlow<GeoFix?>
        get() = appGraph.latestFix
    override val realLatestFix: StateFlow<GeoFix?>
        get() = appGraph.realLatestFix
    override val activeCameraAlert: StateFlow<ActiveCameraAlert?>
        get() = appGraph.activeCameraAlert
    override val alertEvents: SharedFlow<AlertEvent>
        get() = appGraph.alertEvents
    override val cameraDataVersion: StateFlow<Long>
        get() = appGraph.cameraDataVersion
    override val activeSectionSpeed: StateFlow<ActiveSectionSpeedState?>
        get() = appGraph.activeSectionSpeed
    override val sectionSpeedEvents: SharedFlow<SectionSpeedEvent>
        get() = appGraph.sectionSpeedEvents
    override val excludeHighway: StateFlow<Boolean>
        get() = appGraph.excludeHighway
    override val alertPreferences: StateFlow<SpeedCamAlertPreferences>
        get() = appGraph.alertPreferences
    override val isTripActive: StateFlow<Boolean>
        get() = appGraph.isTripActive
    override val activeDestination: StateFlow<Destination?>
        get() = appGraph.activeDestination
    override val activeWaypoints: StateFlow<List<Destination>>
        get() = appGraph.activeWaypoints
    override val activeRoutePoints: StateFlow<List<GeoPoint>>
        get() = appGraph.activeRoutePoints
    override val isSimulating: StateFlow<Boolean>
        get() = appGraph.isSimulating
    override val vehicleIconPreferences: StateFlow<VehicleIconPreferences>
        get() = appGraph.vehicleIconPreferences
    override val mapOrientationMode: StateFlow<MapOrientationMode>
        get() = appGraph.mapOrientationMode

    override fun toggleMapOrientationMode(): MapOrientationMode = appGraph.toggleMapOrientationMode()

    override fun publishCarViewportDiagnostics(snapshot: CarViewportDiagnosticSnapshot) =
        appGraph.updateCarViewportDiagnostics(snapshot)

    override fun hasLocationPermission(): Boolean = appGraph.hasLocationPermission()

    override fun hasActiveNavigationSession(): Boolean = appGraph.hasActiveNavigationSession()

    override suspend fun awaitOriginFix(): GeoFix? = appGraph.awaitOriginFix()

    override suspend fun ensureInitialLocationForCar(): GeoFix? = appGraph.ensureInitialLocationForCar()

    // 經由 CarAppDependencyProvider 的行程一律視為車機發起（手機 UI 直接呼叫 appGraph，不經此處）
    override suspend fun startNavigationTrip(dest: Destination, option: RouteOption?): Result<Unit> =
        appGraph.startNavigationTrip(dest, option, TripInitiator.CAR)

    override fun startCruiseTrip(): Result<Unit> = appGraph.startCruiseTrip(TripInitiator.CAR)

    override fun stopTrip() = appGraph.stopTrip()

    override fun stopCarInitiatedTrip() = appGraph.stopTripIfCarInitiated()
}
