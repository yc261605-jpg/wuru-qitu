package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.ActiveCameraAlert
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.CameraMatchConfig
import com.motonav.app.core.model.CameraTrackPhase
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.SpeedCamera
import kotlin.math.roundToInt

/**
 * M5 測速比對引擎與狀態機（純 Kotlin、無 Android 相依，可完整單元測試）。
 *
 * 規則依據架構設計書 §4.3 與企劃書：
 * - 篩選條件：距離 ≤ 600 m、前方方位角差 ≤ 30°、拍攝方向符合（SINGLE / BI_AXIS ±45°；ALL 跳過方向角篩選）
 * - 低速航向鎖定：速度 < 5 km/h 沿用上一次有效航向且不觸發新提醒，防止停紅燈 GPS 飄移
 * - 狀態機：IDLE → WARNED_500 (200<d≤500) → WARNED_200 (d≤200) → PASSED → IDLE (d>800m)
 * - 通過判定：曾 ≤ 50m 後距離開始變大，或方位角差 > 90° 且距離連續 3 筆增加
 * - 失聯清除：WARNED_* 狀態下超過 60 秒不符合拍攝方向（轉進別條路）直接回 IDLE
 * - 超速紅卡 (P1)：WARNED_* 且 d ≤ 300 m 時車速 > 速限連續 2 筆觸發；低於速限 - 2 km/h 解除
 */
class CameraMatchEngine(
    private var config: CameraMatchConfig = CameraMatchConfig(),
) {
    data class EvaluationResult(
        val events: List<AlertEvent>,
        val activeAlert: ActiveCameraAlert?,
        val effectiveHeadingDeg: Double?,
        val isLowSpeedLocked: Boolean,
        val trackedCameraStates: Map<Long, CameraTrackPhase>,
    )

    private data class TrackState(
        var phase: CameraTrackPhase = CameraTrackPhase.IDLE,
        var minDistanceM: Double = Double.POSITIVE_INFINITY,
        var lastDistanceM: Double = Double.POSITIVE_INFINITY,
        var rearIncreasingCount: Int = 0,
        var lastDirectionMatchedAtMs: Long = 0L,
        var overspeedStreak: Int = 0,
        var isOverspeedActive: Boolean = false,
        var lastStepBucketM: Int = Int.MAX_VALUE,
        var lastOverspeedBeepAtMs: Long = Long.MIN_VALUE,
        var cameraSnapshot: SpeedCamera? = null,
    )

    private val states = LinkedHashMap<Long, TrackState>()
    private var lockedHeadingDeg: Double? = null
    private var lastAnchorPointForHeading: GeoPoint? = null
    private var currentHighlightedCameraId: Long? = null

    @Synchronized
    fun getConfig(): CameraMatchConfig = config

    @Synchronized
    fun updateConfig(newConfig: CameraMatchConfig) {
        config = newConfig
    }

    @Synchronized
    fun reset() {
        states.clear()
        lockedHeadingDeg = null
        lastAnchorPointForHeading = null
        currentHighlightedCameraId = null
    }

    /**
     * v1.6.0（規格 §2.9）：測速資料整批更新後，只保留仍存在的相機追蹤狀態。
     * 因 ID 穩定，仍存在的相機狀態原樣保留（不重播提醒）；被移除且正在提醒中的相機補發
     * [AlertEvent.OverspeedCleared]／[AlertEvent.Cleared]（[AlertEvent.ClearReason.STOPPED]），並清除目前焦點。
     *
     * 呼叫端須與 [evaluate] 前的周邊查詢共用同一把鎖，避免以更新前的查詢結果把已移除的相機加回來。
     * @return 需轉發給 UI 與語音仲裁的清除事件
     */
    @Synchronized
    fun retainOnly(validIds: Set<Long>): List<AlertEvent> {
        val events = mutableListOf<AlertEvent>()
        val removedIds = states.keys.filter { it !in validIds }
        for (id in removedIds) {
            val st = states.remove(id) ?: continue
            if (st.isOverspeedActive) {
                events.add(AlertEvent.OverspeedCleared(id))
            }
            if (st.phase == CameraTrackPhase.WARNED_500 || st.phase == CameraTrackPhase.WARNED_200) {
                events.add(AlertEvent.Cleared(id, AlertEvent.ClearReason.STOPPED))
            }
        }
        if (currentHighlightedCameraId?.let { it !in validIds } == true) {
            currentHighlightedCameraId = null
        }
        return events
    }

    @Synchronized
    fun retainRouteCameras(
        route: CameraRoadMatcher,
        point: GeoPoint?,
        roadSpans: List<CameraRoadMatcher.RoadSpan> = emptyList(),
    ): List<AlertEvent> {
        val vehicle = point?.let(route::project)
        val validIds = states.values.mapNotNull { track ->
            val camera = track.cameraSnapshot ?: return@mapNotNull null
            val projection = route.project(camera.point) ?: return@mapNotNull null
            camera.id.takeIf {
                matchesRouteCamera(camera, projection, roadSpans) &&
                    (vehicle == null || projection.distanceAlongM >= vehicle.distanceAlongM -
                        CameraRoadMatcher.PASS_ALLOWANCE_M)
            }
        }.toSet()
        return retainOnly(validIds)
    }

    /**
     * 以新版本相機刷新當前提醒，沿用警戒階段和倒數進度。
     * 速限變動時清除舊速限累積的超速樣本，等待真實定位才判定新一輪超速。
     */
    @Synchronized
    fun refreshActiveAlert(
        alert: ActiveCameraAlert,
        camera: SpeedCamera,
    ): ActiveCameraAlert {
        require(camera.id == alert.camera.id)
        val track = states[camera.id] ?: return alert.copy(camera = camera)
        track.cameraSnapshot = camera
        if (camera.speedLimitKmh != alert.camera.speedLimitKmh) {
            track.overspeedStreak = 0
            val belowReleaseSpeed = alert.currentSpeedKmh < camera.speedLimitKmh - config.overspeedHysteresisKmh
            if (belowReleaseSpeed || alert.distanceM > config.overspeedRangeM) {
                track.isOverspeedActive = false
                track.lastOverspeedBeepAtMs = Long.MIN_VALUE
            }
        }
        return alert.copy(camera = camera, isOverspeed = track.isOverspeedActive)
    }

    /** 目前正在追蹤的相機 ID（測試與診斷用） */
    @Synchronized
    fun trackedCameraIds(): Set<Long> = states.keys.toSet()

    @Synchronized
    fun evaluate(
        fix: GeoFix,
        nearbyCameras: List<SpeedCamera>,
        route: CameraRoadMatcher? = null,
        matchCruiseRoad: Boolean = false,
        currentRoadName: String? = null,
        roadSpans: List<CameraRoadMatcher.RoadSpan> = emptyList(),
        routeUpdating: Boolean = false,
        requireRoadName: Boolean = false,
    ): EvaluationResult {
        val speedKmh = (fix.speedMps?.toDouble() ?: 0.0) * 3.6
        val isLowSpeed = speedKmh < config.lowSpeedThresholdKmh

        val effectiveHeading = updateEffectiveHeading(fix, isLowSpeed)
        val events = mutableListOf<AlertEvent>()

        val vehicleProjection = route?.project(fix.point)
        if (routeUpdating) {
            return EvaluationResult(emptyList(), null, effectiveHeading, isLowSpeed, states.mapValues { it.value.phase })
        }
        val cameraById = nearbyCameras.associateBy { it.id }

        // 先處理已追蹤中但已不在周圍查詢結果的測速點（代表已遠離 > 1km）
        val staleIds = states.keys.filter { it !in cameraById }
        for (staleId in staleIds) {
            val st = states[staleId] ?: continue
            val cam = st.cameraSnapshot
            val dist = if (cam != null) GeoMath.distanceMeters(fix.point, cam.point) else Double.POSITIVE_INFINITY
            if (dist > config.resetDistanceM) {
                // QA-P2-4：移除前若超速紅卡仍處於啟動狀態，先補發 OverspeedCleared
                if (st.isOverspeedActive) {
                    st.isOverspeedActive = false
                    events.add(AlertEvent.OverspeedCleared(staleId))
                }
                if (st.phase == CameraTrackPhase.WARNED_500 || st.phase == CameraTrackPhase.WARNED_200) {
                    events.add(AlertEvent.Cleared(staleId, AlertEvent.ClearReason.PASSED))
                }
                states.remove(staleId)
                if (currentHighlightedCameraId == staleId) {
                    currentHighlightedCameraId = null
                }
            }
        }

        // 候選清單：用於選出距離最近的一個進行提醒（多個點同時符合時只提醒最近）
        data class CandidateEval(
            val camera: SpeedCamera,
            val state: TrackState,
            val distanceM: Double,
            val bearingToCamera: Double,
            val forwardDiff: Double,
            val headingMatches: Boolean,
        )

        val activeCandidates = mutableListOf<CandidateEval>()

        for (camera in nearbyCameras) {
            if (config.excludeHighwayByDefault && camera.isHighway) continue

            val directDistanceM = GeoMath.distanceMeters(fix.point, camera.point)
            val bearingToCam = GeoMath.bearingDegrees(fix.point, camera.point)
            val forwardDiff = if (effectiveHeading != null) {
                GeoMath.angleDifferenceDegrees(effectiveHeading, bearingToCam)
            } else {
                Double.POSITIVE_INFINITY
            }
            val cameraProjection = route?.project(camera.point)
            val alongRoute = if (vehicleProjection != null && cameraProjection != null) {
                cameraProjection.distanceAlongM - vehicleProjection.distanceAlongM - vehicleProjection.beyondEndM
            } else null
            val headingMatches = if (route != null) {
                cameraProjection != null && matchesRouteCamera(camera, cameraProjection, roadSpans)
            } else {
                effectiveHeading != null && matchesCameraDirection(camera, effectiveHeading) &&
                    (!matchCruiseRoad || matchesCruiseCamera(camera, currentRoadName, directDistanceM, forwardDiff, requireRoadName))
            }
            if (route != null && (alongRoute == null || !headingMatches)) continue
            val distM = alongRoute?.coerceAtLeast(0.0) ?: directDistanceM

            val st = states.getOrPut(camera.id) {
                TrackState(lastDirectionMatchedAtMs = fix.timeMs, cameraSnapshot = camera)
            }
            st.cameraSnapshot = camera

            // 1. 檢查 PASSED -> IDLE 重置
            if (st.phase == CameraTrackPhase.PASSED) {
                if (directDistanceM > config.resetDistanceM) {
                    st.phase = CameraTrackPhase.IDLE
                    st.minDistanceM = Double.POSITIVE_INFINITY
                    st.lastDistanceM = Double.POSITIVE_INFINITY
                    st.rearIncreasingCount = 0
                    st.overspeedStreak = 0
                    st.isOverspeedActive = false
                    st.lastStepBucketM = Int.MAX_VALUE
                    st.lastOverspeedBeepAtMs = Long.MIN_VALUE
                }
                continue
            }

            // 2. 已處於 WARNED_* 狀態的點：檢查是否已通過或失聯（不再要求前方 30° 限制）
            if (st.phase == CameraTrackPhase.WARNED_500 || st.phase == CameraTrackPhase.WARNED_200) {
                if (headingMatches) {
                    st.lastDirectionMatchedAtMs = fix.timeMs
                }

                // QA-P1-1：停紅燈低速期間凍結通過判定與距離基準更新，防止 GPS 往後飄移誤判為 PASSED
                val passedByCloseApproach: Boolean
                val passedByRearDrift: Boolean
                if (isLowSpeed) {
                    passedByCloseApproach = false
                    passedByRearDrift = false
                } else if (alongRoute != null) {
                    passedByCloseApproach = alongRoute <= -CameraRoadMatcher.PASSED_PROGRESS_M ||
                        vehicleProjection?.atRouteEnd == true && alongRoute <= -CameraRoadMatcher.PASSED_AT_ROUTE_END_M
                    passedByRearDrift = false
                } else {
                    val isDistanceIncreasing = distM > st.lastDistanceM + 1.0
                    passedByCloseApproach = st.minDistanceM <= config.passedCloseDistanceM && isDistanceIncreasing
                    if (forwardDiff > config.passedRearAngleDeg && isDistanceIncreasing) {
                        st.rearIncreasingCount++
                    } else {
                        st.rearIncreasingCount = 0
                    }
                    passedByRearDrift = st.rearIncreasingCount >= config.passedIncreasingSamples
                    st.minDistanceM = minOf(st.minDistanceM, distM)
                    st.lastDistanceM = distM
                }
                val lostDirection = !isLowSpeed &&
                    !headingMatches &&
                    (fix.timeMs - st.lastDirectionMatchedAtMs) >= config.lostTimeoutMs

                when {
                    passedByCloseApproach || passedByRearDrift -> {
                        st.phase = CameraTrackPhase.PASSED
                        st.overspeedStreak = 0
                        st.lastStepBucketM = Int.MAX_VALUE
                        st.lastOverspeedBeepAtMs = Long.MIN_VALUE
                        if (st.isOverspeedActive) {
                            st.isOverspeedActive = false
                            events.add(AlertEvent.OverspeedCleared(camera.id))
                        }
                        // 神盾第 ④ 段：僅安全通過 (PASSED) 發出輕快通過叮咚音
                        events.add(AlertEvent.PassedChime(camera))
                        events.add(AlertEvent.Cleared(camera.id, AlertEvent.ClearReason.PASSED))
                        if (currentHighlightedCameraId == camera.id) {
                            currentHighlightedCameraId = null
                        }
                    }
                    lostDirection -> {
                        st.phase = CameraTrackPhase.IDLE
                        st.minDistanceM = Double.POSITIVE_INFINITY
                        st.lastDistanceM = Double.POSITIVE_INFINITY
                        st.rearIncreasingCount = 0
                        st.overspeedStreak = 0
                        st.lastStepBucketM = Int.MAX_VALUE
                        st.lastOverspeedBeepAtMs = Long.MIN_VALUE
                        if (st.isOverspeedActive) {
                            st.isOverspeedActive = false
                            events.add(AlertEvent.OverspeedCleared(camera.id))
                        }
                        events.add(AlertEvent.Cleared(camera.id, AlertEvent.ClearReason.LOST_DIRECTION))
                        if (currentHighlightedCameraId == camera.id) {
                            currentHighlightedCameraId = null
                        }
                    }
                    else -> {
                        activeCandidates.add(
                            CandidateEval(
                                camera = camera,
                                state = st,
                                distanceM = distM,
                                bearingToCamera = bearingToCam,
                                forwardDiff = forwardDiff,
                                headingMatches = headingMatches,
                            ),
                        )
                    }
                }
                continue
            }

            // 3. IDLE 狀態：需滿足距離 ≤ 600 m、前方 ≤ 30°、方向符合、且非低速停等
            if (!isLowSpeed &&
                (alongRoute != null || effectiveHeading != null) &&
                distM <= config.searchRadiusM &&
                (alongRoute?.let { it > 0 } ?: (forwardDiff <= config.forwardAngleMaxDeg)) &&
                headingMatches
            ) {
                st.lastDirectionMatchedAtMs = fix.timeMs
                st.minDistanceM = minOf(st.minDistanceM, distM)
                st.lastDistanceM = distM
                activeCandidates.add(
                    CandidateEval(
                        camera = camera,
                        state = st,
                        distanceM = distM,
                        bearingToCamera = bearingToCam,
                        forwardDiff = forwardDiff,
                        headingMatches = headingMatches,
                    ),
                )
            }
        }

        // 只挑選距離最近的一支測速照相作為當前焦點
        val nearest = activeCandidates.minByOrNull { it.distanceM }
        var activeAlert: ActiveCameraAlert? = null

        if (nearest != null) {
            val cam = nearest.camera
            val st = nearest.state
            val distM = nearest.distanceM

            // 若有其他較遠的點先前正在顯示提醒，僅在新目標實際會進入警示態時才發出被取代通知（m10）
            val willDisplayTarget = st.phase == CameraTrackPhase.WARNED_500 ||
                st.phase == CameraTrackPhase.WARNED_200 ||
                (!isLowSpeed && distM <= config.firstWarningDistanceM)
            val prevId = currentHighlightedCameraId
            if (willDisplayTarget && prevId != null && prevId != cam.id) {
                states[prevId]?.let { prevState ->
                    if (prevState.isOverspeedActive) {
                        prevState.isOverspeedActive = false
                        prevState.overspeedStreak = 0
                        prevState.lastOverspeedBeepAtMs = Long.MIN_VALUE
                        events.add(AlertEvent.OverspeedCleared(prevId))
                    }
                }
                events.add(AlertEvent.Cleared(prevId, AlertEvent.ClearReason.SUPERSEDED))
            }

            val currentStepBucket = resolveStepBucket(
                distM = distM,
                fallbackBucketM = config.firstWarningDistanceM.roundToInt(),
            )
            var emittedApproachThisTick = false

            // 觸發狀態機轉換：500 m 第一次、200 m 第二次（低速時不觸發新提醒）
            when (st.phase) {
                CameraTrackPhase.IDLE -> {
                    if (!isLowSpeed) {
                        when {
                            distM <= config.secondWarningDistanceM -> {
                                st.phase = CameraTrackPhase.WARNED_200
                                st.lastStepBucketM = currentStepBucket
                                currentHighlightedCameraId = cam.id
                                emittedApproachThisTick = true
                                events.add(
                                    AlertEvent.Approach(
                                        camera = cam,
                                        distanceM = distM.roundToInt(),
                                        distanceBucketM = initialBucket(currentStepBucket),
                                    ),
                                )
                            }
                            distM <= config.firstWarningDistanceM -> {
                                st.phase = CameraTrackPhase.WARNED_500
                                st.lastStepBucketM = currentStepBucket
                                currentHighlightedCameraId = cam.id
                                emittedApproachThisTick = true
                                events.add(
                                    AlertEvent.Approach(
                                        camera = cam,
                                        distanceM = distM.roundToInt(),
                                        distanceBucketM = initialBucket(currentStepBucket),
                                    ),
                                )
                            }
                        }
                    }
                }
                CameraTrackPhase.WARNED_500 -> {
                    currentHighlightedCameraId = cam.id
                    if (!isLowSpeed && distM <= config.secondWarningDistanceM) {
                        st.phase = CameraTrackPhase.WARNED_200
                        st.lastStepBucketM = currentStepBucket
                        emittedApproachThisTick = true
                        events.add(
                            AlertEvent.Approach(
                                camera = cam,
                                distanceM = distM.roundToInt(),
                                distanceBucketM = config.secondWarningDistanceM.roundToInt(),
                                isInitialApproach = false,
                            ),
                        )
                    }
                }
                CameraTrackPhase.WARNED_200 -> {
                    currentHighlightedCameraId = cam.id
                }
                CameraTrackPhase.PASSED -> Unit
            }

            // 超速紅色警戒判斷（P1）：WARNED_* 且 d ≤ 300 m（QA-P1-2 引入 SPEED_EPSILON_KMH 消除 Float→Double 誤差）
            if (st.phase == CameraTrackPhase.WARNED_500 || st.phase == CameraTrackPhase.WARNED_200) {
                val triggerSpeed = cam.speedLimitKmh + config.overspeedToleranceKmh
                val releaseSpeed = cam.speedLimitKmh - config.overspeedHysteresisKmh

                if (distM <= config.overspeedRangeM && speedKmh > triggerSpeed + SPEED_EPSILON_KMH) {
                    st.overspeedStreak++
                    if (!st.isOverspeedActive && st.overspeedStreak >= config.overspeedRequiredSamples) {
                        st.isOverspeedActive = true
                        st.lastOverspeedBeepAtMs = fix.timeMs
                        events.add(
                            AlertEvent.Overspeed(
                                camera = cam,
                                distanceM = distM.roundToInt(),
                                currentSpeedKmh = speedKmh.roundToInt(),
                                speedLimitKmh = cam.speedLimitKmh,
                                playAudio = !cam.isSectionSpeed,
                            ),
                        )
                    } else if (st.isOverspeedActive &&
                        (fix.timeMs - st.lastOverspeedBeepAtMs) >= config.overspeedBeepIntervalMs
                    ) {
                        st.lastOverspeedBeepAtMs = fix.timeMs
                        events.add(
                            AlertEvent.OverspeedPulse(
                                camera = cam,
                                distanceM = distM.roundToInt(),
                                currentSpeedKmh = speedKmh.roundToInt(),
                                speedLimitKmh = cam.speedLimitKmh,
                            ),
                        )
                    }
                } else {
                    st.overspeedStreak = 0
                    if (st.isOverspeedActive &&
                        (speedKmh < releaseSpeed - SPEED_EPSILON_KMH || distM > config.overspeedRangeM)
                    ) {
                        st.isOverspeedActive = false
                        st.lastOverspeedBeepAtMs = Long.MIN_VALUE
                        events.add(AlertEvent.OverspeedCleared(cam.id))
                    }
                }

                // 神盾階梯倒數進度事件（500→300→200→100→50 m，供車機節流刷新，不重複發語音；低速凍結）
                if (!isLowSpeed && !emittedApproachThisTick && currentStepBucket < st.lastStepBucketM) {
                    st.lastStepBucketM = currentStepBucket
                    events.add(
                        AlertEvent.ApproachingProgress(
                            camera = cam,
                            distanceM = distM.roundToInt(),
                            stepBucketM = currentStepBucket,
                            currentSpeedKmh = speedKmh.roundToInt(),
                            isOverspeed = st.isOverspeedActive,
                        ),
                    )
                }

                val progressFraction = if (config.firstWarningDistanceM > 0.0) {
                    ((config.firstWarningDistanceM - distM) / config.firstWarningDistanceM)
                        .coerceIn(0.0, 1.0)
                        .toFloat()
                } else {
                    0f
                }
                val displayStepBucket = if (st.lastStepBucketM != Int.MAX_VALUE) {
                    st.lastStepBucketM
                } else {
                    currentStepBucket
                }

                activeAlert = ActiveCameraAlert(
                    camera = cam,
                    distanceM = distM.roundToInt(),
                    distanceBucketM = if (st.phase == CameraTrackPhase.WARNED_200) {
                        config.secondWarningDistanceM.roundToInt()
                    } else {
                        config.firstWarningDistanceM.roundToInt()
                    },
                    isOverspeed = st.isOverspeedActive,
                    currentSpeedKmh = speedKmh.roundToInt(),
                    phase = st.phase,
                    progressFraction = progressFraction,
                    displayStepBucketM = displayStepBucket,
                )
            }
        }

        return EvaluationResult(
            events = events,
            activeAlert = activeAlert,
            effectiveHeadingDeg = effectiveHeading,
            isLowSpeedLocked = isLowSpeed,
            trackedCameraStates = states.mapValues { it.value.phase },
        )
    }

    /** 首次進場語音的距離階：對齊當下階梯，50 m 階併入 100 m（50 m 僅視覺）。 */
    private fun initialBucket(stepBucketM: Int): Int = stepBucketM.coerceAtLeast(MIN_SPOKEN_BUCKET_M)

    private fun resolveStepBucket(distM: Double, fallbackBucketM: Int): Int {
        val sortedAsc = config.alertStepBucketsM.sorted()
        for (bucket in sortedAsc) {
            if (distM <= bucket.toDouble()) {
                return bucket
            }
        }
        return sortedAsc.lastOrNull() ?: fallbackBucketM
    }

    private fun matchesRouteCamera(
        camera: SpeedCamera,
        projection: CameraRoadMatcher.Projection,
        roads: List<CameraRoadMatcher.RoadSpan>,
    ): Boolean {
        val match = CameraRoadMatcher.roadMatch(camera.address, CameraRoadMatcher.roadAt(roads, projection.distanceAlongM))
        if (hasBearing(camera)) {
            // 編號道路對一般路名（台1線 vs 中山路）無法判斷時，旁邊同向的平行道路也會符合，只接受 15 m 內
            val maxOffset = when (match) {
                CameraRoadMatcher.RoadMatch.DIFFERENT -> return false
                CameraRoadMatcher.RoadMatch.ROUTE_VS_STREET -> CameraRoadMatcher.ROUTE_VS_STREET_OFFSET_M
                else -> CameraRoadMatcher.DIRECTED_OFFSET_M
            }
            return projection.offsetM <= maxOffset && matchesCameraDirection(camera, projection.heading)
        }
        // 無方向的測速點：只有地址主路名確定相同才放寬到 30 m；只靠路口地址的其他路名比對到時維持 12 m
        return when (match) {
            CameraRoadMatcher.RoadMatch.SAME -> projection.offsetM <= CameraRoadMatcher.DIRECTED_OFFSET_M
            CameraRoadMatcher.RoadMatch.JUNCTION,
            CameraRoadMatcher.RoadMatch.ROUTE_VS_STREET,
            CameraRoadMatcher.RoadMatch.UNCERTAIN -> projection.offsetM <= CameraRoadMatcher.ROAD_OFFSET_M
            CameraRoadMatcher.RoadMatch.DIFFERENT -> false
        }
    }

    private fun hasBearing(camera: SpeedCamera): Boolean =
        camera.directionMode != DirectionMode.ALL &&
            (camera.primaryBearing != null || camera.secondaryBearing != null)

    /**
     * 巡航比對：方向＋路名。[requireRoadName] 為 true（導航改道失敗、等待回到原路線期間）時，
     * 路名必須確定相同才提醒，不以幾何距離補判。
     */
    private fun matchesCruiseCamera(
        camera: SpeedCamera,
        road: String?,
        distanceM: Double,
        angle: Double,
        requireRoadName: Boolean,
    ): Boolean =
        when (CameraRoadMatcher.sameRoad(camera.address, road)) {
            true -> true
            false -> false
            null -> !requireRoadName && run {
                val maxOffset = if (hasBearing(camera)) CameraRoadMatcher.ROUTE_VS_STREET_OFFSET_M else CameraRoadMatcher.ROAD_OFFSET_M
                distanceM * kotlin.math.sin(Math.toRadians(angle.coerceAtMost(90.0))) <= maxOffset
            }
        }

    @Synchronized
    fun matchesCameraDirection(camera: SpeedCamera, vehicleHeadingDeg: Double): Boolean {
        return when (camera.directionMode) {
            DirectionMode.ALL -> true
            DirectionMode.SINGLE -> {
                val target = camera.primaryBearing?.toDouble() ?: return true
                GeoMath.angleDifferenceDegrees(vehicleHeadingDeg, target) <= config.cameraHeadingMaxDiffDeg
            }
            DirectionMode.BI_AXIS -> {
                val p1 = camera.primaryBearing?.toDouble()
                val p2 = camera.secondaryBearing?.toDouble()
                if (p1 == null && p2 == null) return true
                val match1 = p1 != null &&
                    GeoMath.angleDifferenceDegrees(vehicleHeadingDeg, p1) <= config.cameraHeadingMaxDiffDeg
                val match2 = p2 != null &&
                    GeoMath.angleDifferenceDegrees(vehicleHeadingDeg, p2) <= config.cameraHeadingMaxDiffDeg
                match1 || match2
            }
        }
    }

    private fun updateEffectiveHeading(fix: GeoFix, isLowSpeed: Boolean): Double? {
        if (isLowSpeed) {
            // 停紅燈低速鎖定上次有效航向，避免 GPS 飄移亂跳
            return lockedHeadingDeg
        }

        val bearingFromFix = fix.bearingDeg?.toDouble()?.takeIf { !it.isNaN() }
        if (bearingFromFix != null) {
            val normalized = GeoMath.normalizeAngle(bearingFromFix)
            lockedHeadingDeg = normalized
            lastAnchorPointForHeading = fix.point
            return normalized
        }

        val anchor = lastAnchorPointForHeading
        if (anchor == null) {
            lastAnchorPointForHeading = fix.point
            return lockedHeadingDeg
        }

        if (GeoMath.distanceMeters(anchor, fix.point) >= config.minBearingFallbackDistanceM) {
            val computed = GeoMath.bearingDegrees(anchor, fix.point)
            lockedHeadingDeg = computed
            lastAnchorPointForHeading = fix.point
        }
        return lockedHeadingDeg
    }

    companion object {
        /** 避免 Android Float (speedMps) 轉 Double (km/h) 精度誤差誤觸超速或提早解除遲滯 */
        const val SPEED_EPSILON_KMH: Double = 1e-3

        private const val MIN_SPOKEN_BUCKET_M: Int = 100
    }
}
