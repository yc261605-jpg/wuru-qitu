package com.motonav.app.di

import android.content.Context
import android.location.Geocoder
import android.os.Build
import android.os.SystemClock
import com.motonav.app.BuildConfig
import com.motonav.app.core.data.db.MotoNavDatabase
import com.motonav.app.core.data.network.GoogleApiHttpClient
import com.motonav.app.core.data.network.PlacesApiClient
import com.motonav.app.core.data.network.RoutesApiClient
import com.motonav.app.core.data.places.FavoriteRepository
import com.motonav.app.core.data.preferences.AudioPreferencesRepository
import com.motonav.app.core.data.preferences.MapDisplayPreferencesRepository
import com.motonav.app.core.data.preferences.VehicleIconPreferencesRepository
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.data.ridelog.RideLogRepository
import com.motonav.app.core.data.speedcam.CameraDataUpdateWorker
import com.motonav.app.core.data.speedcam.CameraDataUpdater
import com.motonav.app.core.data.speedcam.CameraRepository
import com.motonav.app.core.data.speedcam.SpeedCamPreferencesRepository
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.ActiveSectionSpeedState
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.AudioAlertPreferences
import com.motonav.app.core.model.CameraDatabaseStats
import com.motonav.app.core.model.CameraMatchConfig
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.FavoritePlace
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.PolylineDecoder
import com.motonav.app.core.model.RideKind
import com.motonav.app.core.model.RideLogMode
import com.motonav.app.core.model.RideRecord
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.SectionSpeedEvent
import com.motonav.app.core.model.SpeedCamAlertPreferences
import com.motonav.app.core.model.SpeedCamera
import com.motonav.app.core.model.MapOrientationMode
import com.motonav.app.core.model.VehicleIconColor
import com.motonav.app.core.model.VehicleIconPreferences
import com.motonav.app.core.model.VehicleIconStyle
import com.motonav.app.core.navapi.CarViewportDiagnosticSnapshot
import com.motonav.app.core.navapi.FreshOrigin
import com.motonav.app.core.navapi.LatestFixStore
import com.motonav.app.core.navapi.LocationProvider
import com.motonav.app.core.navapi.MapSurfaceFactory
import com.motonav.app.core.navapi.CameraRouteState
import com.motonav.app.core.navapi.NavigationEngine
import com.motonav.app.core.navapi.PlaceSearchClient
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.feature.speedcam.GeoMath
import com.motonav.app.feature.speedcam.CameraRoadMatcher
import com.motonav.app.feature.speedcam.CameraMatchEngine
import com.motonav.app.feature.speedcam.SectionMileageParser
import com.motonav.app.feature.speedcam.SectionSpeedTracker
import com.motonav.app.feature.speedcam.SpeechArbiter
import com.motonav.app.feature.speedcam.SpeedCamSimulator
import com.motonav.app.service.TripForegroundService
import com.motonav.app.speedcam.SpeedCamUpdateController
import com.motonav.app.service.TripNotificationThrottler
import com.motonav.app.accel.AccelHistoryStore
import com.motonav.app.places.PlaceNameMemoryCache
import com.motonav.app.accel.AccelTimerController
import com.motonav.app.ridelog.RideLogController
import com.motonav.app.security.GoogleKeyStore
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 手動依賴注入容器（零 Hilt，避免 AGP 9 相容風險）＋ TripSession 管線中樞。
 */
class AppGraph(
    context: Context,
    private val roadGeocoder: (suspend (GeoPoint) -> String?)? = null,
) {
    private val appContext = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val engineFlavor: String = BuildConfig.ENGINE_FLAVOR
    val mapsApiKey: String = BuildConfig.MAPS_API_KEY
    private val googleKeyStore by lazy { GoogleKeyStore(appContext) }
    val isApiKeyConfigured: Boolean = if (BuildConfig.IS_PUBLIC_EDITION) {
        googleKeyStore.read() != null
    } else {
        BuildConfig.IS_MAPS_API_KEY_CONFIGURED
    }

    private fun requestApiKey(): String =
        if (BuildConfig.IS_PUBLIC_EDITION) googleKeyStore.read().orEmpty() else mapsApiKey

    val database: MotoNavDatabase = MotoNavDatabase.create(appContext)
    val cameraRepository: CameraRepository = CameraRepository(
        context = appContext,
        speedCameraDao = database.speedCameraDao(),
        datasetMetaDao = database.datasetMetaDao(),
    )
    val favoriteRepository: FavoriteRepository = FavoriteRepository(database.favoritePlaceDao())
    val quotaGuard: QuotaGuard = QuotaGuard(appContext)
    val speedCamPreferencesRepository: SpeedCamPreferencesRepository =
        SpeedCamPreferencesRepository(appContext)
    val vehicleIconPreferencesRepository: VehicleIconPreferencesRepository =
        VehicleIconPreferencesRepository(appContext)
    val mapDisplayPreferencesRepository: MapDisplayPreferencesRepository =
        MapDisplayPreferencesRepository(appContext)
    val audioPreferencesRepository: AudioPreferencesRepository = AudioPreferencesRepository(appContext)
    val rideLogRepository: RideLogRepository = RideLogRepository(appContext)

    /** v1.8.0：提示音量設定（SpeechArbiter 每次播報時讀取） */
    private val _audioPreferences = MutableStateFlow(AudioAlertPreferences())
    val audioPreferences: StateFlow<AudioAlertPreferences> = _audioPreferences.asStateFlow()

    /** v1.8.0：「記錄騎乘」開關（預設關閉） */
    private val rideLogSettingsLock = Any()
    private val requestedRideLogEnabled = MutableStateFlow<Boolean?>(null)
    private val _rideLogEnabled = MutableStateFlow(false)
    val rideLogEnabled: StateFlow<Boolean> = _rideLogEnabled.asStateFlow()

    /** v1.8.0：最近 30 天騎乘紀錄（新到舊） */
    val rideLogMode = rideLogRepository.mode

    fun setRideLogMode(mode: RideLogMode) {
        appScope.launch { rideLogRepository.setMode(mode) }
    }

    val rideRecords: StateFlow<List<RideRecord>> = rideLogRepository.records

    private val _alertPreferences = MutableStateFlow(SpeedCamAlertPreferences())
    val alertPreferences: StateFlow<SpeedCamAlertPreferences> = _alertPreferences.asStateFlow()

    private val _vehicleIconPreferences = MutableStateFlow(VehicleIconPreferences())
    val vehicleIconPreferences: StateFlow<VehicleIconPreferences> = _vehicleIconPreferences.asStateFlow()

    /** M3.1-T1：2D 正俯視朝向（手機導航頁／設定頁／車機 ActionStrip 共用單一真相來源） */
    private val _mapOrientationMode = MutableStateFlow(MapOrientationMode.DEFAULT)
    val mapOrientationMode: StateFlow<MapOrientationMode> = _mapOrientationMode.asStateFlow()

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()

    val cameraDataUpdater: CameraDataUpdater = CameraDataUpdater(
        repository = cameraRepository,
        httpClient = httpClient,
    )

    /** v1.6.0：測速資料更新控制器（診斷頁、騎乘儀表、測速與模擬三處畫面與背景 Worker 共用單一狀態） */
    val speedCamUpdateController: SpeedCamUpdateController by lazy {
        SpeedCamUpdateController(
            updater = cameraDataUpdater,
            onDataReplaced = { _, validIds -> onCameraDataReplaced(validIds) },
            prefs = speedCamPreferencesRepository,
            scope = appScope,
            metasProvider = { cameraRepository.getMetas() },
        ).also { it.restore() }
    }

    private val _excludeHighway = MutableStateFlow(true)
    val excludeHighway: StateFlow<Boolean> = _excludeHighway.asStateFlow()

    private val googleApiHttpClient = GoogleApiHttpClient.create(httpClient.newBuilder())

    val routePlanner: RoutePlanner = RoutesApiClient(
        context = appContext,
        apiKey = mapsApiKey,
        isApiKeyConfigured = isApiKeyConfigured,
        includeSteps = EngineBindings.includeRouteSteps,
        quotaGuard = quotaGuard,
        httpClient = googleApiHttpClient,
        avoidHighwaysProvider = { _excludeHighway.value },
        apiKeyProvider = ::requestApiKey,
    )

    val placeSearchClient: PlaceSearchClient = PlacesApiClient(
        context = appContext,
        apiKey = mapsApiKey,
        isApiKeyConfigured = isApiKeyConfigured,
        quotaGuard = quotaGuard,
        httpClient = googleApiHttpClient,
        apiKeyProvider = ::requestApiKey,
    )

    val cameraMatchEngine: CameraMatchEngine = CameraMatchEngine(CameraMatchConfig())

    lateinit var navigationEngine: NavigationEngine
        private set
    lateinit var locationProvider: LocationProvider
        private set
    lateinit var mapSurfaceFactory: MapSurfaceFactory
        private set

    val speechArbiter: SpeechArbiter = SpeechArbiter.createAndroid(
        context = appContext,
        navSdkSpeaksGuidance = EngineBindings.navSdkSpeaksGuidance,
        guidanceProvider = { if (::navigationEngine.isInitialized) navigationEngine.guidance.value else null },
        scope = appScope,
        preferencesProvider = { _alertPreferences.value },
        audioPreferencesProvider = { _audioPreferences.value },
        cameraRouteGuard = { cameraAudioRouteGuard() },
    )

    private val _dbStats = MutableStateFlow<CameraDatabaseStats?>(null)
    val dbStats: StateFlow<CameraDatabaseStats?> = _dbStats.asStateFlow()

    private val fixStore = LatestFixStore()

    /** HUD 顯示用最新定位（可能含模擬演練座標）；絕不可作為導航算路起點 */
    val latestFix: StateFlow<GeoFix?> = fixStore.displayFix

    /** NB1：僅由真實定位管線寫入；導航算路起點只能來自這裡（且須 ≤ 30 秒）或單次即時定位 */
    val realLatestFix: StateFlow<GeoFix?> = fixStore.realFix

    private val tripInitiatorTracker = TripInitiatorTracker()

    private val _activeCameraAlert = MutableStateFlow<ActiveCameraAlert?>(null)
    val activeCameraAlert: StateFlow<ActiveCameraAlert?> = _activeCameraAlert.asStateFlow()

    /**
     * v1.6.0：周邊查詢＋比對＋事件發布（[processLocationFix]）與資料更新後的 retainOnly 共用此鎖，
     * 避免以更新前的查詢結果把已移除的相機加回追蹤狀態。
     */
    private val engineMutex = Mutex()
    private var appliedCameraRoute: CameraRouteState? = null
    private var cameraRoute: CameraRoadMatcher? = null

    private data class RoadRequest(val fix: GeoFix, val requestedAt: Long)
    private data class RoadLookup(val request: RoadRequest, val name: String, val expiresAt: Long)
    private var currentRoadLookup: RoadLookup? = null
    private var lastRoadRequest: RoadRequest? = null
    private var roadRetryAfter = 0L
    private var consecutiveRoadFailures = 0
    private var roadLookupJob: Job? = null
    private var roadLookupVersion = 0L

    /**
     * 一段偏航：同一條原路線（[points] 為同一個物件）上的改道等待期間，不論改道重試幾次都算同一段。
     * 同一段只清一次測速追蹤，提醒過的測速點不重播。
     */
    private class RoutePause(val points: List<GeoPoint>) {
        var startedAtFixMs: Long? = null
        var degraded = false
        var backOnRoute = 0
        /** 判定騎回原路線時，上一筆符合條件定位的沿路線距離（須往前增加）。 */
        var lastOnRouteAlongM: Double? = null
        /** 本機已恢復原路線、引擎仍在改道時，連續離開原路線的筆數。 */
        var offRestored = 0
        val announcedIds = mutableSetOf<Long>()
        val matcher by lazy { CameraRoadMatcher(points) }
    }

    @Volatile private var routePause: RoutePause? = null

    /** 本機判定已騎回原路線：引擎仍停在 first（改道中）時，以 second（原路線）當作目前路線。 */
    @Volatile private var restoredRoute: Pair<CameraRouteState, CameraRouteState>? = null

    private fun cameraRouteNow(): CameraRouteState? {
        if (_activeDestination.value == null) return null
        val engine = navigationEngine.cameraRouteState.value
        val restored = restoredRoute
        return if (restored != null && restored.first === engine) restored.second else engine
    }

    private fun cameraAudioRouteGuard(): () -> Boolean {
        val pause = routePause
        if (pause != null && pause.degraded && cameraRouteNow()?.pending == true) {
            // 偏航期間的巡航提醒：同一段偏航內改道重試、本機判定騎回原路線都不作廢（m1）
            return { routePause === pause && cameraRouteNow() != null }
        }
        val route = cameraRouteNow()
        // 改道進行中（尚未改用巡航比對）的提醒全部作廢
        return { (route?.pending != true || route.rerouteFailed) && route === cameraRouteNow() }
    }

    private fun routePauseFor(route: CameraRouteState): RoutePause =
        routePause?.takeIf { it.points === route.points } ?: RoutePause(route.points).also { routePause = it }

    /**
     * 改道失敗或改道等待超過 [REROUTE_PAUSE_TIMEOUT_MS]：取消舊路線的測速追蹤與提醒（同一段偏航只做一次），
     * 之後改用巡航比對直到原路線恢復。
     */
    // Called with engineMutex held.
    private suspend fun enterFailedReroutePause(pause: RoutePause) {
        if (pause.degraded) return
        pause.degraded = true
        clearRouteCameraTracking(pause)
    }

    // Called with engineMutex held.
    private suspend fun clearRouteCameraTracking(pause: RoutePause) {
        for (event in cameraMatchEngine.retainOnly(emptySet())) {
            if (event is AlertEvent.Cleared) {
                pause.announcedIds += event.cameraId
                speechArbiter.cancelCameraAudio(event.cameraId)
            }
            _alertEvents.tryEmit(event)
        }
        _activeCameraAlert.value = null
    }

    private fun cameraRoutePending(): Boolean = cameraRouteNow()?.pending == true

    @Synchronized
    private fun currentRoad(fix: GeoFix): String? {
        val now = SystemClock.elapsedRealtime()
        val previous = lastRoadRequest
        val distance = previous?.let { GeoMath.distanceMeters(it.fix.point, fix.point) } ?: Double.POSITIVE_INFINITY
        val oldHeading = previous?.fix?.bearingDeg
        val newHeading = fix.bearingDeg
        val turned = oldHeading != null && newHeading != null &&
            GeoMath.angleDifferenceDegrees(oldHeading.toDouble(), newHeading.toDouble()) > 45
        if (turned) {
            roadLookupVersion++
            currentRoadLookup = null
            roadLookupJob?.cancel()
            roadLookupJob = null
        }

        val farEnough = distance >= ROAD_LOOKUP_DISTANCE_M
        val timeReady = previous == null || now - previous.requestedAt >= ROAD_LOOKUP_INTERVAL_MS
        // 失敗後的 backoff：時間觸發一律遵守；150 m 觸發在連續失敗達上限（視為離線）後也要遵守。
        // 前幾次失敗可能只是該地點查不到路名，換地點仍立即重查。
        val backoffDone = now >= roadRetryAfter
        val distanceRetryAllowed = backoffDone || consecutiveRoadFailures < ROAD_LOOKUP_OFFLINE_FAILURES
        if ((farEnough && distanceRetryAllowed || timeReady && backoffDone) && roadLookupJob?.isActive != true) {
            val request = RoadRequest(fix, now)
            lastRoadRequest = request
            val version = roadLookupVersion
            roadLookupJob = appScope.launch {
                val road = withTimeoutOrNull(ROAD_LOOKUP_TIMEOUT_MS) {
                    try {
                        val geocode = roadGeocoder ?: ::lookupRoad
                        geocode(fix.point)
                    } catch (_: java.io.IOException) {
                        null
                    }
                }
                synchronized(this@AppGraph) {
                    if (lastRoadRequest !== request || version != roadLookupVersion) return@synchronized
                    if (road.isNullOrBlank()) {
                        consecutiveRoadFailures = (consecutiveRoadFailures + 1).coerceAtMost(ROAD_LOOKUP_OFFLINE_FAILURES)
                        roadRetryAfter = SystemClock.elapsedRealtime() + (ROAD_LOOKUP_INTERVAL_MS shl consecutiveRoadFailures)
                    } else {
                        consecutiveRoadFailures = 0
                        roadRetryAfter = 0L
                        currentRoadLookup = RoadLookup(request, road, SystemClock.elapsedRealtime() + ROAD_LOOKUP_TTL_MS)
                    }
                }
            }
        }

        return currentRoadLookup?.takeIf {
            now < it.expiresAt && GeoMath.distanceMeters(it.request.fix.point, fix.point) < ROAD_LOOKUP_DISTANCE_M
        }?.name
    }

    private suspend fun lookupRoad(point: GeoPoint): String? = suspendCancellableCoroutine { result ->
        if (!Geocoder.isPresent()) {
            result.resume(null)
            return@suspendCancellableCoroutine
        }
        val geocoder = Geocoder(appContext, java.util.Locale.TAIWAN)
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                geocoder.getFromLocation(point.lat, point.lng, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<android.location.Address>) {
                        result.resume(addresses.firstOrNull()?.thoroughfare)
                    }

                    override fun onError(errorMessage: String?) {
                        result.resume(null)
                    }
                })
            } catch (_: RuntimeException) {
                result.resume(null)
            }
        } else {
            // The blocking legacy service must not hold the timed lookup job open.
            val worker = appScope.launch(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                val road = runCatching {
                    geocoder.getFromLocation(point.lat, point.lng, 1)?.firstOrNull()?.thoroughfare
                }.getOrNull()
                result.resume(road)
            }
            result.invokeOnCancellation { worker.cancel() }
        }
    }

    private fun cameraRoadSpans(route: CameraRoadMatcher, fix: GeoFix, currentRoadName: String?): List<CameraRoadMatcher.RoadSpan> {
        val instructions = navigationEngine.cameraRoadInstructions.value
        val along = route.project(fix.point)?.distanceAlongM ?: return emptyList()
        val sdkRoads = buildList {
            instructions.forEachIndexed { index, instruction ->
                if (instruction.roadName.isBlank()) return@forEachIndexed
                val end = instructions.getOrNull(index + 1)?.distanceAheadM?.toDouble()
                    ?: navigationEngine.guidance.value?.remainingDistanceM?.toDouble()
                    ?: return@forEachIndexed
                add(CameraRoadMatcher.RoadSpan(along + instruction.distanceAheadM, along + end, instruction.roadName))
            }
            for (step in cameraRouteNow()?.steps.orEmpty()) {
                val name = step.roadName ?: step.instruction.substringAfterLast("進入")
                    .substringAfterLast("轉入").substringAfterLast("沿著").takeIf { it != step.instruction }
                    ?: continue
                val start = route.project(step.startPoint) ?: continue
                val end = route.project(step.endPoint) ?: continue
                if (start.offsetM <= 30 && end.offsetM <= 30 && start.distanceAlongM < end.distanceAlongM) {
                    add(CameraRoadMatcher.RoadSpan(start.distanceAlongM, end.distanceAlongM, name))
                }
            }
        }
        // SDK 路名優先；反查路名只當作目前位置前後 80 m 的佐證
        return CameraRoadMatcher.withLookupRoad(sdkRoads, along, currentRoadName)
    }

    // Called with engineMutex held by both the route and location collectors.
    private suspend fun updateCameraRoute(route: CameraRouteState?, fix: GeoFix?) {
        if (appliedCameraRoute === route || route !== cameraRouteNow() || route?.pending == true) return
        val previous = cameraRoute
        appliedCameraRoute = route
        val replacement = route?.points?.let(::CameraRoadMatcher)
        cameraRoute = replacement
        if (replacement == null) return
        val roads = fix?.let { cameraRoadSpans(replacement, it, currentRoad(it)) }.orEmpty()
        val events = cameraMatchEngine.retainRouteCameras(replacement, fix?.point, roads)
        val tracked = cameraMatchEngine.trackedCameraIds()
        _activeCameraAlert.value = _activeCameraAlert.value?.takeIf { it.camera.id in tracked }
        for (event in events) {
            if (event is AlertEvent.Cleared) speechArbiter.cancelCameraAudio(event.cameraId)
            if (route !== cameraRouteNow()) return
            _alertEvents.tryEmit(event)
            speechArbiter.enqueueAlertEvent(event)
        }

        val section = sectionSpeedTracker.state ?: return
        val endDistance = section.sectionLengthM
        val startOnPrevious = previous?.project(section.camera.point)
        val estimatedEnd = if (endDistance != null && startOnPrevious != null) {
            previous.pointAt(startOnPrevious.distanceAlongM + endDistance)
        } else null
        val explicitEnd = estimatedEnd?.let { point ->
            cameraRepository.queryInBoundingBox(point.lat, point.lng, radiusKm = 0.3, excludeHighway = false, limit = 100)
                .filter { it.id != section.camera.id && it.isSectionSpeed &&
                    SectionMileageParser.rangesOverlap(it.address, section.camera.address) }
                .minByOrNull { GeoMath.distanceMeters(point, it.point) }
        }
        if (route !== cameraRouteNow()) return
        val stillOnSection = previous != null && fix != null && sectionSpeedTracker.routeStillCoversSection(
            previous, replacement, fix.point, explicitEnd?.point ?: estimatedEnd, roads,
        )
        if (!stillOnSection) {
            speechArbiter.cancelCameraAudio(section.camera.id)
            publishSectionSpeed(sectionSpeedTracker.cancel(SectionSpeedEvent.CancelReason.OFF_CORRIDOR))
        } else {
            _activeSectionSpeed.value = section
        }
    }

    /** v1.6.0：測速資料每次整批寫入後遞增；手機與車機地圖標記圖層收到後重新查詢 */
    private val _cameraDataVersion = MutableStateFlow(0L)
    val cameraDataVersion: StateFlow<Long> = _cameraDataVersion.asStateFlow()

    private val _alertEvents = MutableSharedFlow<AlertEvent>(extraBufferCapacity = 32)
    val alertEvents: SharedFlow<AlertEvent> = _alertEvents.asSharedFlow()

    private val sectionSpeedTracker = SectionSpeedTracker()
    private val _activeSectionSpeed = MutableStateFlow<ActiveSectionSpeedState?>(null)
    val activeSectionSpeed: StateFlow<ActiveSectionSpeedState?> = _activeSectionSpeed.asStateFlow()
    private val _sectionSpeedEvents = MutableSharedFlow<SectionSpeedEvent>(extraBufferCapacity = 16)
    val sectionSpeedEvents: SharedFlow<SectionSpeedEvent> = _sectionSpeedEvents.asSharedFlow()
    private var sectionClockJob: Job? = null

    /** 最後一筆定位的時間戳與收到當下的開機時間，供 1 Hz 時鐘換算同一時間基準（不受系統校時影響） */
    @Volatile
    private var lastFixClock: Pair<Long, Long>? = null

    private val _isSimulating = MutableStateFlow(false)
    val isSimulating: StateFlow<Boolean> = _isSimulating.asStateFlow()

    private val _isTripActive = MutableStateFlow(false)
    val isTripActive: StateFlow<Boolean> = _isTripActive.asStateFlow()

    /** 手機端 0–60／0–100 km/h 加速計時（只用真實定位，不吃模擬演練座標） */
    /** v1.8.0：每日騎乘紀錄（只用真實定位；資料只存手機本機） */
    private val rideLogController: RideLogController by lazy {
        RideLogController(
            fixes = realLatestFix,
            scope = appScope,
            isEnabled = { _rideLogEnabled.value },
            save = { rideLogRepository.add(it) },
        )
    }

    val accelTimer: AccelTimerController by lazy {
        val store = AccelHistoryStore(appContext)
        AccelTimerController(
            fixes = realLatestFix,
            scope = appScope,
            loadHistory = store::load,
            saveHistory = store::save,
            announce = speechArbiter::enqueueGuidanceText,
        )
    }

    private val _activeDestination = MutableStateFlow<Destination?>(null)
    val activeDestination: StateFlow<Destination?> = _activeDestination.asStateFlow()

    private val _activeWaypoints = MutableStateFlow<List<Destination>>(emptyList())
    val activeWaypoints: StateFlow<List<Destination>> = _activeWaypoints.asStateFlow()

    private val _activeRouteOption = MutableStateFlow<RouteOption?>(null)
    val activeRouteOption: StateFlow<RouteOption?> = _activeRouteOption.asStateFlow()

    private val _activeRoutePoints = MutableStateFlow<List<GeoPoint>>(emptyList())
    val activeRoutePoints: StateFlow<List<GeoPoint>> = _activeRoutePoints.asStateFlow()

    private val _lastErrorMessage = MutableStateFlow<String?>(null)
    val lastErrorMessage: StateFlow<String?> = _lastErrorMessage.asStateFlow()

    /** v1.4.3：最近一次車機 viewport 診斷快照（尚未連線車機時為 null），供手機診斷頁唯讀顯示 */
    private val _carViewportDiagnostics = MutableStateFlow<CarViewportDiagnosticSnapshot?>(null)
    val carViewportDiagnostics: StateFlow<CarViewportDiagnosticSnapshot?> = _carViewportDiagnostics.asStateFlow()

    fun updateCarViewportDiagnostics(snapshot: CarViewportDiagnosticSnapshot) {
        _carViewportDiagnostics.value = snapshot
    }

    private val notificationThrottler = TripNotificationThrottler()
    private var locationCollectJob: Job? = null
    /** m-2：遞增行程代號，避免停止或切換行程後，非同步算路／停靠點更新回呼讓舊導航復活 */
    private val tripGeneration = AtomicLong(0L)

    init {
        val bundle = EngineBindings.createBundle(
            context = appContext,
            isApiKeyConfigured = isApiKeyConfigured,
            routePlanner = routePlanner,
            quotaGuard = quotaGuard,
            speechArbiter = speechArbiter,
            avoidHighwaysProvider = { _excludeHighway.value },
        )
        navigationEngine = bundle.navigationEngine
        locationProvider = bundle.locationProvider
        mapSurfaceFactory = bundle.mapSurfaceFactory

        // 持續同步 DataStore 測速提醒偏好至記憶體 StateFlow，供 SpeechArbiter / CarAlertPresenter / HUD 即時讀取
        appScope.launch {
            speedCamPreferencesRepository.preferences.collect { prefs ->
                _alertPreferences.value = prefs
            }
        }

        // M3-T4：同步自車圖示樣式與顏色偏好至記憶體 StateFlow，手機與車機地圖即時套用
        appScope.launch {
            vehicleIconPreferencesRepository.preferences.collect { prefs ->
                _vehicleIconPreferences.value = prefs
            }
        }

        // M3.1-T1：同步地圖朝向模式至記憶體 StateFlow，手機與車機雙向即時同步
        appScope.launch {
            mapDisplayPreferencesRepository.orientationMode.collect { mode ->
                _mapOrientationMode.value = mode
            }
        }

        // v1.8.0：同步提示音量與「記錄騎乘」開關；啟動時載入騎乘紀錄並清除超過 30 天的紀錄
        appScope.launch {
            audioPreferencesRepository.preferences.collect { _audioPreferences.value = it }
        }
        appScope.launch {
            runCatching { rideLogRepository.enabled.first() }.onSuccess { stored ->
                synchronized(rideLogSettingsLock) {
                    if (requestedRideLogEnabled.value == null) _rideLogEnabled.value = stored
                }
            }
            requestedRideLogEnabled.filterNotNull().collect { requested ->
                runCatching { rideLogRepository.setEnabled(requested) }
            }
        }
        refreshRideRecords()

        // M2-T4：同步引擎即時路線折線（包含 fallback 偏航重算後的新折線）
        appScope.launch {
            navigationEngine.cameraRouteState.collect { route ->
                engineMutex.withLock {
                    if (_activeDestination.value == null || route !== cameraRouteNow()) return@withLock
                    speechArbiter.cancelStaleRouteCameraAudio()
                    if (route !== cameraRouteNow()) return@withLock
                    if (route.pending) {
                        val pause = if (route.points.size >= 2) routePauseFor(route) else null
                        if (pause != null && route.rerouteFailed) enterFailedReroutePause(pause)
                        // 同一段偏航已改用巡航比對：改道重試不清除巡航提醒
                        if (pause?.degraded != true) _activeCameraAlert.value?.let {
                            _alertEvents.tryEmit(AlertEvent.Cleared(it.camera.id, AlertEvent.ClearReason.STOPPED))
                        }
                        if (pause?.degraded != true) _activeCameraAlert.value = null
                        _activeSectionSpeed.value?.let {
                            _sectionSpeedEvents.tryEmit(SectionSpeedEvent.Cancelled(it.camera.id, SectionSpeedEvent.CancelReason.OFF_CORRIDOR))
                        }
                        _activeSectionSpeed.value = null
                        updateTripNotification(null, speedKmh = null)
                    } else if (route.points.size >= 2) {
                        // 引擎已發布路線（新路線或原路線恢復）：這段偏航結束
                        routePause = null
                        restoredRoute = null
                        _activeRoutePoints.value = route.points
                        updateCameraRoute(route, realLatestFix.value)
                        if (route === cameraRouteNow()) _activeSectionSpeed.value = sectionSpeedTracker.state
                    }
                }
            }
        }

        // M3-T3：同步引擎剩餘中途停靠點（抵達中途點或導航中即時更新時同步至手機與車機）
        appScope.launch {
            navigationEngine.remainingWaypoints.collect { stops ->
                if (_isTripActive.value && _activeDestination.value != null) {
                    _activeWaypoints.value = stops
                }
            }
        }
    }

    fun hasActiveNavigationSession(): Boolean =
        _isTripActive.value && _activeDestination.value != null

    fun setTriggerMode(mode: AlertTriggerMode) {
        _alertPreferences.value = _alertPreferences.value.copy(triggerMode = mode)
        appScope.launch {
            runCatching { speedCamPreferencesRepository.setTriggerMode(mode) }
        }
    }

    fun setOverspeedToneEnabled(enabled: Boolean) {
        _alertPreferences.value = _alertPreferences.value.copy(overspeedToneEnabled = enabled)
        appScope.launch {
            runCatching { speedCamPreferencesRepository.setOverspeedToneEnabled(enabled) }
        }
    }

    fun setPassedChimeEnabled(enabled: Boolean) {
        _alertPreferences.value = _alertPreferences.value.copy(passedChimeEnabled = enabled)
        appScope.launch {
            runCatching { speedCamPreferencesRepository.setPassedChimeEnabled(enabled) }
        }
    }

    fun setCountdownVoiceEnabled(enabled: Boolean) {
        _alertPreferences.value = _alertPreferences.value.copy(countdownVoiceEnabled = enabled)
        appScope.launch {
            runCatching { speedCamPreferencesRepository.setCountdownVoiceEnabled(enabled) }
        }
    }

    fun setPassedVoiceEnabled(enabled: Boolean) {
        _alertPreferences.value = _alertPreferences.value.copy(passedVoiceEnabled = enabled)
        appScope.launch {
            runCatching { speedCamPreferencesRepository.setPassedVoiceEnabled(enabled) }
        }
    }


    fun setKeepScreenOnDuringCruise(enabled: Boolean) {
        _alertPreferences.value = _alertPreferences.value.copy(keepScreenOnDuringCruise = enabled)
        appScope.launch {
            runCatching { speedCamPreferencesRepository.setKeepScreenOnDuringCruise(enabled) }
        }
    }

    fun setVehicleIconStyle(style: VehicleIconStyle) {
        val updated = _vehicleIconPreferences.value.copy(style = style)
        _vehicleIconPreferences.value = updated
        appScope.launch {
            runCatching { vehicleIconPreferencesRepository.setStyle(style) }
        }
    }

    fun setVehicleIconColor(color: VehicleIconColor) {
        val updated = _vehicleIconPreferences.value.copy(color = color)
        _vehicleIconPreferences.value = updated
        appScope.launch {
            runCatching { vehicleIconPreferencesRepository.setColor(color) }
        }
    }

    fun setVehicleIconPreferences(prefs: VehicleIconPreferences) {
        _vehicleIconPreferences.value = prefs
        appScope.launch {
            runCatching { vehicleIconPreferencesRepository.update(prefs) }
        }
    }

    fun setAudioPreferences(prefs: AudioAlertPreferences) {
        _audioPreferences.value = prefs
        appScope.launch {
            runCatching { audioPreferencesRepository.update(prefs) }
        }
    }

    fun setRideLogEnabled(enabled: Boolean) {
        synchronized(rideLogSettingsLock) {
            _rideLogEnabled.value = enabled
            if (!enabled) rideLogController.onRecordingDisabled()
            requestedRideLogEnabled.value = enabled
        }
    }

    fun refreshRideRecords() {
        appScope.launch { runCatching { rideLogRepository.load() } }
    }

    fun deleteRideRecord(id: String, onDeleted: () -> Unit) {
        appScope.launch {
            runCatching { rideLogRepository.delete(id) }.onSuccess {
                withContext(Dispatchers.Main) { onDeleted() }
            }
        }
    }

    fun deleteAllRideRecords() {
        appScope.launch { runCatching { rideLogRepository.deleteAll() } }
    }

    fun setMapOrientationMode(mode: MapOrientationMode) {
        _mapOrientationMode.value = mode
        appScope.launch {
            runCatching { mapDisplayPreferencesRepository.setOrientationMode(mode) }
        }
    }

    fun toggleMapOrientationMode(): MapOrientationMode {
        val next = _mapOrientationMode.value.toggled()
        setMapOrientationMode(next)
        return next
    }

    fun setSimulating(active: Boolean) {
        // m2：真實行程進行中絕不進入模擬態
        _isSimulating.value = active && !_isTripActive.value
    }

    fun clearSimulationState() {
        // m2：真實行程進行中不可清除，避免洗掉真實行程的測速狀態機與提醒
        if (_isTripActive.value) return
        resetSimulationResidue()
    }

    /** 使用者手動結束區間監控（例如提早下匝道）。 */
    fun dismissActiveSectionSpeed() {
        publishSectionSpeed(sectionSpeedTracker.cancel(SectionSpeedEvent.CancelReason.USER_DISMISSED))
    }

    private fun endSectionSpeed() {
        sectionClockJob?.cancel()
        sectionClockJob = null
        publishSectionSpeed(sectionSpeedTracker.cancel(SectionSpeedEvent.CancelReason.TRIP_STOPPED))
        sectionSpeedTracker.reset()
        lastFixClock = null
    }

    private fun publishSectionSpeed(events: List<SectionSpeedEvent>) {
        _activeSectionSpeed.value = sectionSpeedTracker.state
        for (event in events) {
            _sectionSpeedEvents.tryEmit(event)
            speechArbiter.enqueueSectionSpeedEvent(event)
        }
    }

    /** 隧道內沒有定位時仍讓寬限秒數每秒倒數；模擬演練只由模擬座標的時間戳推進。 */
    private fun ensureSectionClock() {
        if (sectionClockJob?.isActive == true) return
        sectionClockJob = appScope.launch {
            while (_isTripActive.value && sectionSpeedTracker.state != null) {
                delay(SECTION_CLOCK_MS)
                val (fixTimeMs, receivedAtMs) = lastFixClock ?: continue
                engineMutex.withLock {
                    if (cameraRoutePending() || cameraRouteNow() !== appliedCameraRoute) return@withLock
                    val events = sectionSpeedTracker.onClockTick(
                        fixTimeMs + (SystemClock.elapsedRealtime() - receivedAtMs),
                    )
                    publishSectionSpeed(events)
                }
                updateTripNotification(_activeCameraAlert.value, speedKmh = null)
            }
        }
    }

    private fun updateTripNotification(activeAlert: ActiveCameraAlert?, speedKmh: Int?) {
        if (!_isTripActive.value) return
        val payload = notificationThrottler.evaluate(
            activeAlert = activeAlert,
            prefs = _alertPreferences.value,
            destinationName = _activeDestination.value?.name,
            nowMs = System.currentTimeMillis(),
            section = _activeSectionSpeed.value,
        ) ?: return
        TripForegroundService.updateNotification(
            context = appContext,
            title = payload.title,
            content = payload.content,
            isAlerting = payload.isAlerting,
            speedKmh = speedKmh
                ?: latestFix.value?.speedMps?.let { (it * 3.6f).roundToInt().coerceAtLeast(0) }
                ?: 0,
        )
    }

    private fun resetSimulationResidue() {
        endSectionSpeed()
        cameraMatchEngine.reset()
        _activeCameraAlert.value = null
        fixStore.restoreRealFix()
    }

    /**
     * m2：逐步餵入模擬座標。每一步前後檢查是否已有真實行程啟動（例如車機按下「開始巡航」），
     * 有則立即安全中止。
     *
     * @return true 表示完整跑完；false 表示因真實行程啟動而中止
     */
    suspend fun runSimulationSteps(
        fixes: List<GeoFix>,
        stepDelayMs: Long = SIMULATION_STEP_MS,
        onStep: (index: Int, fix: GeoFix, result: CameraMatchEngine.EvaluationResult) -> Unit = { _, _, _ -> },
    ): Boolean {
        for ((index, fix) in fixes.withIndex()) {
            if (_isTripActive.value) return false
            val result = processLocationFix(fix, simulated = true)
            if (_isTripActive.value) return false
            onStep(index, fix, result)
            delay(stepDelayMs)
        }
        return true
    }

    /**
     * 從本機真實 Room 資料庫挑出指定類型的模擬樣本點（免 API Key 演練固定／闖紅燈／區間測速）。
     */
    suspend fun findSampleCameraByType(preferredType: CameraType): SpeedCamera? {
        // 先找示範地點周邊，再擴大至全台平面點位，確保三類型皆可命中真實點位
        val nearby = cameraRepository.queryInBoundingBox(
            lat = DemoLocations.STATION_LAT,
            lng = DemoLocations.STATION_LNG,
            radiusKm = 30.0,
            excludeHighway = true,
            limit = 120,
        )
        SpeedCamSimulator.pickSampleCamera(nearby, preferredType)?.let { return it }

        val islandWide = cameraRepository.queryInBoundingBox(
            lat = 23.75,
            lng = 120.95,
            radiusKm = 280.0,
            excludeHighway = true,
            limit = 2000,
        )
        return SpeedCamSimulator.pickSampleCamera(islandWide, preferredType)
            ?: islandWide.firstOrNull()
    }

    /** 區間演練用的真實區間點位。 */
    suspend fun findSectionDemoCamera(): SpeedCamera? {
        val nearby = cameraRepository.queryInBoundingBox(
            lat = DemoLocations.STATION_LAT,
            lng = DemoLocations.STATION_LNG,
            radiusKm = 30.0,
            excludeHighway = true,
            limit = 500,
        )
        return SpeedCamSimulator.pickSectionDemoCamera(nearby)
            ?: findSampleCameraByType(CameraType.SECTION_SPEED)?.takeIf { it.isSectionSpeed }
    }

    /**
     * NB1：取得導航算路用的真實起點。優先採用未過期（≤ 30 秒）的真實定位，
     * 否則呼叫單次即時定位（10 秒逾時）；無權限、逾時或失敗時回 null（模擬座標絕不會被採用）。
     */
    suspend fun awaitOriginFix(): GeoFix? {
        if (!hasLocationPermission()) return null
        return FreshOrigin.resolve(
            cachedRealFix = fixStore.realFix.value,
            nowMs = { System.currentTimeMillis() },
            provider = locationProvider,
        )
    }

    /**
     * 車機啟動（IDLE）且尚無真實定位時，輕量取得一次真實定位並寫入狀態，
     * 讓車機地圖立即飛到使用者目前所在地（絕不啟動前景服務）。
     */
    suspend fun ensureInitialLocationForCar(): GeoFix? {
        fixStore.realFix.value?.let { return it }
        if (!hasLocationPermission()) return null
        val fix = awaitOriginFix() ?: return null
        fixStore.onFix(fix, simulated = false)
        return fix
    }

    fun hasLocationPermission(): Boolean = TripForegroundService.hasLocationPermission(appContext)

    fun clearErrorMessage() {
        _lastErrorMessage.value = null
    }

    suspend fun initializeLocalData() {
        // M9：本地資料庫與種子匯入加例外保護，絕不因檔案或 DB 錯誤導致整個 App 崩潰
        try {
            favoriteRepository.purgeLegacyM1Seeds()
            val seed = cameraRepository.ensureSeeded()
            _dbStats.value = seed.stats
            if (seed.reimported) {
                // 種子匯入或既有點位遷移後，排程補抓兩來源完整資料。
                runCatching { CameraDataUpdateWorker.enqueueIfDue(appContext, force = true) }
            }
            // 種子就緒後讀回上次更新摘要與各來源筆數（尚未開始檢查時才套用）
            speedCamUpdateController.restore()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _lastErrorMessage.value = "初始化本機測速資料失敗：${e.message ?: e::class.java.simpleName}"
        }
    }

    /** 最近搜尋的地名只存在記憶體（資料庫依 Google 條款只保存 placeId）。 */
    val placeNames: PlaceNameMemoryCache by lazy {
        PlaceNameMemoryCache { id -> placeSearchClient.fetchDetails(id, sessionToken = "", preferredName = null) }
    }

    suspend fun resolveSavedPlace(place: FavoritePlace): Result<Destination> {
        val result = place.placeId?.let { placeSearchClient.fetchDetails(it, sessionToken = "", preferredName = null) }
            ?: Result.success(place.toDestination())
        if (result.isSuccess) favoriteRepository.markUsed(place.id)
        result.onSuccess(placeNames::remember)
        return result
    }

    suspend fun refreshStats(): CameraDatabaseStats {
        val stats = cameraRepository.getStats()
        _dbStats.value = stats
        return stats
    }

    /**
     * v1.6.0（規格 §2.9）：測速資料整批寫入後立即生效，不需重開 App。
     * Repository 已清除查詢快取。這裡刷新統計、清除已移除的追蹤並同步保留點的提醒內容，
     * 再遞增 [cameraDataVersion] 讓地圖標記重新查詢。區間測速進行中沿用原相機物件跑完，不處理。
     */
    suspend fun onCameraDataReplaced(validIds: Set<Long>) {
        try {
            refreshStats()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _lastErrorMessage.value = "重新整理測速資料統計失敗：${e.message ?: e::class.java.simpleName}"
        }
        engineMutex.withLock {
            val clearEvents = cameraMatchEngine.retainOnly(validIds).toMutableList()
            val current = _activeCameraAlert.value
            if (current != null) {
                val latest = cameraRepository.getCamera(current.camera.id)
                val refreshed = latest?.let { cameraMatchEngine.refreshActiveAlert(current, it) }
                _activeCameraAlert.value = refreshed
                if (current.isOverspeed && refreshed?.isOverspeed == false) {
                    clearEvents.add(AlertEvent.OverspeedCleared(current.camera.id))
                }
                updateTripNotification(refreshed, speedKmh = current.currentSpeedKmh)
            }
            for (event in clearEvents) {
                _alertEvents.tryEmit(event)
                speechArbiter.enqueueAlertEvent(event)
            }
        }
        _cameraDataVersion.update { it + 1 }
    }

    fun setExcludeHighway(exclude: Boolean) {
        _excludeHighway.value = exclude
        // m17：保留既有其他比對參數，僅更新 excludeHighwayByDefault
        val current = cameraMatchEngine.getConfig()
        cameraMatchEngine.updateConfig(
            current.copy(excludeHighwayByDefault = exclude),
        )
    }

    suspend fun startNavigationTrip(
        dest: Destination,
        option: RouteOption? = null,
        initiator: TripInitiator = TripInitiator.PHONE,
        waypoints: List<Destination> = emptyList(),
    ): Result<Unit> {
        // B5：啟動導航與前景服務前強制檢查定位權限
        if (!hasLocationPermission()) {
            val err = SecurityException("尚未授予定位權限，請先於手機開啟定位權限後再啟動導航")
            _lastErrorMessage.value = err.message
            return Result.failure(err)
        }

        // m1：已抵達但行程未停時重開導航，先收掉舊行程，讓車機能重新呼叫 navigationStarted()
        if (hasActiveNavigationSession() &&
            navigationEngine.guidance.value?.phase == GuidanceState.Phase.ARRIVED
        ) {
            stopTrip()
        }

        val myGen = tripGeneration.incrementAndGet()
        val stops = waypoints.take(RouteOption.MAX_INTERMEDIATE_WAYPOINTS)
        speechArbiter.resetTripState()
        speechArbiter.setSuppressed(false)
        cameraMatchEngine.reset()
        notificationThrottler.reset()
        val result = if (stops.isEmpty()) {
            navigationEngine.startGuidance(dest, option)
        } else {
            navigationEngine.startGuidance(dest, stops, option)
        }
        if (result.isSuccess) {
            // m-2：若算路期間已停止行程或啟動新行程，立即放棄並關閉導航引擎
            if (tripGeneration.get() != myGen) {
                navigationEngine.stopGuidance()
                return Result.failure(IllegalStateException("導航行程已結束或已切換"))
            }
            val serviceStarted = TripForegroundService.start(
                context = appContext,
                title = "誤入騎圖 導航保護中 · ${dest.name}",
                content = "鎖屏背景監控中 · 前方無測速點",
            )
            if (!serviceStarted) {
                navigationEngine.stopGuidance()
                val err = SecurityException("無法啟動前景定位服務，請確認已授予定位與通知權限")
                _lastErrorMessage.value = err.message
                return Result.failure(err)
            }
            // m2：算路期間模擬可能仍在跑，正式啟動前清掉模擬殘留
            _isSimulating.value = false
            resetSimulationResidue()
            _activeDestination.value = dest
            _activeWaypoints.value = stops
            _activeRouteOption.value = option
            val initialPoints = navigationEngine.activeRoutePolyline.value.ifEmpty {
                option?.encodedPolyline?.let { PolylineDecoder.decode(it) }.orEmpty()
            }
            _activeRoutePoints.value = initialPoints
            _isTripActive.value = true
            tripInitiatorTracker.onTripStarted(initiator)
            startLocationPipeline()
            rideLogController.onTripStarted(RideKind.NAVIGATION)
        }
        return result
    }

    /** M3-T3 / m-2：導航進行中即時新增／刪改中途停靠點，算路回來若行程代號不符立即放棄 */
    suspend fun updateActiveWaypoints(waypoints: List<Destination>): Result<Unit> {
        val dest = _activeDestination.value
            ?: return Result.failure(IllegalStateException("目前沒有進行中的導航行程"))
        if (!_isTripActive.value) {
            return Result.failure(IllegalStateException("目前沒有進行中的導航行程"))
        }
        val myGen = tripGeneration.get()
        val stops = waypoints.take(RouteOption.MAX_INTERMEDIATE_WAYPOINTS)
        val result = navigationEngine.updateWaypoints(dest, stops)
        if (result.isSuccess) {
            if (tripGeneration.get() != myGen || !_isTripActive.value || _activeDestination.value != dest) {
                return Result.failure(IllegalStateException("導航行程已結束或已切換，略過停靠點更新"))
            }
            _activeWaypoints.value = stops
            val latestPoly = navigationEngine.activeRoutePolyline.value
            if (latestPoly.isNotEmpty()) {
                _activeRoutePoints.value = latestPoly
            }
        }
        return result
    }

    /** M3-T3：抵達中途停靠點後立即續行下一站 */
    fun continueToNextWaypoint() {
        navigationEngine.continueToNextWaypoint()
    }

    fun startCruiseTrip(initiator: TripInitiator = TripInitiator.PHONE): Result<Unit> {
        // B5：啟動巡航前強制檢查定位權限
        if (!hasLocationPermission()) {
            val err = SecurityException("尚未授予定位權限，請先於手機開啟定位權限後再啟動巡航")
            _lastErrorMessage.value = err.message
            return Result.failure(err)
        }

        // m17：進入巡航前先停止既有導航，避免舊導航殘留
        stopTrip()

        val serviceStarted = TripForegroundService.start(
            context = appContext,
            title = "誤入騎圖 巡航測速保護中",
            content = "鎖屏背景監控中 · 前方無測速點",
        )
        if (!serviceStarted) {
            val err = SecurityException("無法啟動前景定位服務，請確認已授予定位權限")
            _lastErrorMessage.value = err.message
            return Result.failure(err)
        }

        speechArbiter.resetTripState()
        speechArbiter.setSuppressed(false)
        _isSimulating.value = false
        resetSimulationResidue()
        notificationThrottler.reset()
        _activeDestination.value = null
        _activeWaypoints.value = emptyList()
        _activeRouteOption.value = null
        _activeRoutePoints.value = emptyList()
        _isTripActive.value = true
        tripInitiatorTracker.onTripStarted(initiator)
        startLocationPipeline()
        rideLogController.onTripStarted(RideKind.CRUISE)
        return Result.success(Unit)
    }

    fun onForegroundServiceStartFailed(reason: String) {
        tripGeneration.incrementAndGet()
        _lastErrorMessage.value = reason
        locationCollectJob?.cancel()
        locationCollectJob = null
        locationProvider.stop()
        navigationEngine.stopGuidance()
        endSectionSpeed()
        speechArbiter.resetTripState()
        notificationThrottler.reset()
        _activeCameraAlert.value = null
        _activeDestination.value = null
        _activeWaypoints.value = emptyList()
        _activeRouteOption.value = null
        _activeRoutePoints.value = emptyList()
        _isTripActive.value = false
        rideLogController.onTripStopped()
    }

    fun stopTrip() {
        tripGeneration.incrementAndGet()
        locationCollectJob?.cancel()
        locationCollectJob = null
        locationProvider.stop()
        navigationEngine.stopGuidance()
        cameraMatchEngine.reset()
        endSectionSpeed()
        speechArbiter.resetTripState()
        notificationThrottler.reset()
        _activeCameraAlert.value = null
        _activeDestination.value = null
        _activeWaypoints.value = emptyList()
        _activeRouteOption.value = null
        _activeRoutePoints.value = emptyList()
        _isTripActive.value = false
        tripInitiatorTracker.onTripStopped()
        rideLogController.onTripStopped()
        TripForegroundService.stop(appContext)
    }

    /** m4：車機斷線時呼叫，僅停止由車機發起的行程；手機自行開啟的巡航／導航維持運作 */
    fun stopTripIfCarInitiated() {
        if (tripInitiatorTracker.shouldStopOnCarDisconnect()) {
            stopTrip()
        }
    }

    private fun startLocationPipeline() {
        locationProvider.start()
        locationCollectJob?.cancel()
        locationCollectJob = appScope.launch {
            locationProvider.fixes.collect { fix ->
                // M9：單筆定位處理包 try/catch（放行 CancellationException），避免單次查詢異常中斷整條定位管線
                try {
                    processLocationFix(fix, simulated = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _lastErrorMessage.value = "測速比對發生異常：${e.message ?: e::class.java.simpleName}"
                }
            }
        }
    }

    /**
     * @param simulated true 表示為模擬演練座標：僅供 HUD 與比對引擎使用，絕不寫入 [realLatestFix]（導航算路起點來源）
     */
    suspend fun processLocationFix(fix: GeoFix, simulated: Boolean): CameraMatchEngine.EvaluationResult {
        // m2：真實行程進行中一律丟棄模擬座標（查詢期間行程才啟動也一樣）
        if (simulated && _isTripActive.value) return ignoredEvaluation()
        fixStore.onFix(fix, simulated)
        // v1.6.0：查詢→比對→發布在 engineMutex 內完成，與 onCameraDataReplaced 的 retainOnly 互斥
        val evaluation = engineMutex.withLock {
            val nearby = cameraRepository.querySurrounding(
                lat = fix.point.lat,
                lng = fix.point.lng,
                excludeHighway = _excludeHighway.value,
            )
            if (simulated && _isTripActive.value) return ignoredEvaluation()
            var routeState = cameraRouteNow()
            if (leftRestoredRoute(fix)) routeState = cameraRouteNow()
            if (routeState != null && routeState.pending && routeState.points.size >= 2) {
                evaluateDuringReroute(routeState, fix, nearby, simulated)?.let { return it }
                // 已連續回到原路線：改用原路線照常比對
                routeState = cameraRouteNow()
            }
            if (routeState != null && (routeState.pending || routeState.points.size < 2)) return ignoredEvaluation()
            updateCameraRoute(routeState, fix)
            if (routeState !== cameraRouteNow()) return ignoredEvaluation()
            val road = if (simulated) null else currentRoad(fix)
            val roads = cameraRoute?.let { cameraRoadSpans(it, fix, road) }.orEmpty()
            val result = cameraMatchEngine.evaluate(fix, nearby, cameraRoute, !simulated, road, roads)
            if (routeState !== cameraRouteNow()) return ignoredEvaluation()
            _activeCameraAlert.value = result.activeAlert
            lastFixClock = fix.timeMs to SystemClock.elapsedRealtime()
            // 區間狀態需先於一般事件處理：進入區間時要抑制起點的「已通過」
            publishSectionSpeed(sectionSpeedTracker.onFix(fix))
            for (event in result.events) {
                if (routeState !== cameraRouteNow()) return ignoredEvaluation()
                if (event is AlertEvent.PassedChime) {
                    publishSectionSpeed(sectionSpeedTracker.onCameraPassed(event.camera, fix))
                }
                _alertEvents.tryEmit(event)
                speechArbiter.enqueueAlertEvent(event)
            }
            result
        }
        if (!simulated && sectionSpeedTracker.state != null) ensureSectionClock()
        // M2-T1 / M1：真實行程進行中獨立續期 WakeLock（即使無測速點、通知未刷新仍每 30 分鐘續期），再節流更新鎖屏通知
        if (!simulated && _isTripActive.value) {
            val speedKmh = fix.speedMps?.let { (it * 3.6f).roundToInt().coerceAtLeast(0) } ?: 0
            TripForegroundService.renewWakeLockIfMoving(speedKmh = speedKmh)
            updateTripNotification(evaluation.activeAlert, speedKmh)
        }
        return evaluation
    }

    /**
     * 改道中：前 [REROUTE_PAUSE_TIMEOUT_MS] 先暫停提醒；改道失敗或等太久（例如導航 SDK 一直沒給新路線）
     * 就不再完全靜音，改用巡航的方向＋路名比對（路名須確定相同）。區間測速暫停。
     * 連續 [BACK_ON_ROUTE_SAMPLES] 筆精度 ≤ 25 m、離原路線 ≤ 25 m、車速 ≥ 2 m/s 且行進方向與路線方向差 ≤ 45°、
     * 且沿路線距離比上一筆計入的定位往前至少 [BACK_ON_ROUTE_MIN_PROGRESS_M] 的定位，才視為回到原路線
     * （垂直穿過路口、旁邊的平行道路都不算）；沿路線倒退 ≥ [BACK_ON_ROUTE_MIN_PROGRESS_M] 時計數歸零並從倒退點重新起算。
     * 停等（車速 < 2 m/s）或沒有方向的定位不計也不歸零，但精度 ≤ 25 m 且離原路線超過 [BACK_ON_ROUTE_M] 時歸零。回傳 null
     * 讓呼叫端改用原路線比對，區間由 [updateCameraRoute] 依原路線恢復。
     */
    // Called with engineMutex held.
    private suspend fun evaluateDuringReroute(
        routeState: CameraRouteState,
        fix: GeoFix,
        nearby: List<SpeedCamera>,
        simulated: Boolean,
    ): CameraMatchEngine.EvaluationResult? {
        val pause = routePauseFor(routeState)
        val startedAt = pause.startedAtFixMs ?: fix.timeMs.also { pause.startedAtFixMs = it }
        if (routeState.rerouteFailed || fix.timeMs - startedAt >= REROUTE_PAUSE_TIMEOUT_MS) {
            enterFailedReroutePause(pause)
        }
        if (!pause.degraded) return ignoredEvaluation()
        val projection = pause.matcher.project(fix.point)
        val speed = fix.speedMps
        val bearing = fix.bearingDeg
        // 停等（車速 < 2 m/s）或沒有行進方向：看不出是否沿路線前進，恢復計數與起算點都維持原值（不加也不歸零），
        // 避免停在路口時定位飄移被當成往前
        if (speed != null && bearing != null && speed >= BACK_ON_ROUTE_HEADING_MIN_SPEED_MPS) {
            val onRoute = projection != null && fix.accuracyM <= BACK_ON_ROUTE_MAX_ACCURACY_M &&
                projection.offsetM <= BACK_ON_ROUTE_M && headingAlongRoute(bearing, projection.heading)
            if (onRoute && projection != null) {
                val along = projection.distanceAlongM
                val previousAlong = pause.lastOnRouteAlongM
                when {
                    previousAlong == null -> {
                        pause.backOnRoute = 1
                        pause.lastOnRouteAlongM = along
                    }
                    along - previousAlong >= BACK_ON_ROUTE_MIN_PROGRESS_M -> {
                        pause.backOnRoute += 1
                        pause.lastOnRouteAlongM = along
                    }
                    // 沿路線倒退：計數歸零、起算點改為倒退後這一筆（這筆本身不算往前），之後須再連續往前 3 筆
                    previousAlong - along >= BACK_ON_ROUTE_MIN_PROGRESS_M -> {
                        pause.backOnRoute = 0
                        pause.lastOnRouteAlongM = along
                    }
                    // 往前不到 2.5 m：先不計，起算點不變，累積到 2.5 m 再算一筆
                    else -> Unit
                }
            } else {
                pause.backOnRoute = 0
                pause.lastOnRouteAlongM = null
            }
        } else if (projection != null && fix.accuracyM <= BACK_ON_ROUTE_MAX_ACCURACY_M &&
            projection.offsetM > BACK_ON_ROUTE_M
        ) {
            // 停等中但定位可信且已明顯離開原路線：計數歸零
            pause.backOnRoute = 0
            pause.lastOnRouteAlongM = null
        }
        if (pause.backOnRoute >= BACK_ON_ROUTE_SAMPLES) {
            pause.backOnRoute = 0
            pause.lastOnRouteAlongM = null
            pause.offRestored = 0
            restoredRoute = routeState to routeState.copy(pending = false, rerouteFailed = false)
            return null
        }
        val road = if (simulated) null else currentRoad(fix)
        val result = cameraMatchEngine.evaluate(
            fix, nearby, route = null, matchCruiseRoad = true, currentRoadName = road, requireRoadName = true,
        )
        if (routeState !== cameraRouteNow()) return ignoredEvaluation()
        // 同一段偏航內已提醒過（含偏航前在原路線上提醒過）的測速點不重播第一次提醒
        val events = result.events.filterNot {
            it is AlertEvent.Approach && it.isInitialApproach && !pause.announcedIds.add(it.camera.id)
        }
        _activeCameraAlert.value = result.activeAlert
        for (event in events) {
            _alertEvents.tryEmit(event)
            speechArbiter.enqueueAlertEvent(event)
        }
        return result.copy(events = events)
    }

    /** 行進方向須與路線方向差 ≤ [BACK_ON_ROUTE_MAX_HEADING_DIFF_DEG]（只在車速 ≥ 2 m/s 且有方向時呼叫）。 */
    private fun headingAlongRoute(bearing: Float, routeHeading: Double): Boolean =
        GeoMath.angleDifferenceDegrees(bearing.toDouble(), routeHeading) <= BACK_ON_ROUTE_MAX_HEADING_DIFF_DEG

    /**
     * M1：本機已判定騎回原路線、但引擎仍在改道時持續檢查；連續 [LEFT_RESTORED_SAMPLES] 筆離原路線
     * 超過 [LEFT_RESTORED_M]，就丟掉恢復的原路線，直接回巡航比對（這段偏航已降級過，不再等 15 秒）。
     * @return true 表示已丟掉恢復的原路線
     */
    // Called with engineMutex held.
    private suspend fun leftRestoredRoute(fix: GeoFix): Boolean {
        val restored = restoredRoute ?: return false
        val engine = navigationEngine.cameraRouteState.value
        val pause = routePause
        if (restored.first !== engine || pause == null || pause.points !== engine.points) return false
        val offset = pause.matcher.project(fix.point)?.offsetM
        pause.offRestored = if (offset == null || offset > LEFT_RESTORED_M) pause.offRestored + 1 else 0
        if (pause.offRestored < LEFT_RESTORED_SAMPLES) return false
        pause.offRestored = 0
        pause.backOnRoute = 0
        pause.lastOnRouteAlongM = null
        restoredRoute = null
        // 取消原路線上的測速追蹤與區間（同改道開始時的處理）
        clearRouteCameraTracking(pause)
        _activeSectionSpeed.value?.let {
            _sectionSpeedEvents.tryEmit(SectionSpeedEvent.Cancelled(it.camera.id, SectionSpeedEvent.CancelReason.OFF_CORRIDOR))
        }
        _activeSectionSpeed.value = null
        return true
    }

    private fun ignoredEvaluation() = CameraMatchEngine.EvaluationResult(
        events = emptyList(),
        activeAlert = null,
        effectiveHeadingDeg = null,
        isLowSpeedLocked = false,
        trackedCameraStates = emptyMap(),
    )

    private companion object {
        const val ROAD_LOOKUP_TIMEOUT_MS = 3_000L
        const val ROAD_LOOKUP_INTERVAL_MS = 10_000L
        const val ROAD_LOOKUP_TTL_MS = 30_000L
        const val ROAD_LOOKUP_DISTANCE_M = 150.0
        const val ROAD_LOOKUP_OFFLINE_FAILURES = 3
        const val REROUTE_PAUSE_TIMEOUT_MS = 15_000L
        const val BACK_ON_ROUTE_SAMPLES = 3
        const val BACK_ON_ROUTE_M = 25.0
        const val BACK_ON_ROUTE_MAX_ACCURACY_M = 25f
        const val BACK_ON_ROUTE_HEADING_MIN_SPEED_MPS = 2f
        const val BACK_ON_ROUTE_MAX_HEADING_DIFF_DEG = 45.0
        /** 騎回原路線：沿路線距離至少往前這麼多才算一筆往前的定位（停在路口的定位飄移不算）。 */
        const val BACK_ON_ROUTE_MIN_PROGRESS_M = 2.5
        const val LEFT_RESTORED_SAMPLES = 3
        const val LEFT_RESTORED_M = 40.0
        const val SIMULATION_STEP_MS: Long = 500L
        const val SECTION_CLOCK_MS: Long = 1_000L
    }
}
