package com.motonav.app.core.data.speedcam

import android.content.Context
import com.motonav.app.core.data.db.DatasetMetaDao
import com.motonav.app.core.data.db.DatasetMetaEntity
import com.motonav.app.core.data.db.SpeedCameraDao
import com.motonav.app.core.data.db.SpeedCameraEntity
import com.motonav.app.core.data.db.SpeedCameraSnapshotEntity
import com.motonav.app.core.model.CameraDatabaseStats
import com.motonav.app.core.model.CameraDatasetDiff
import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.DatasetMeta
import com.motonav.app.core.model.SourceUpdateOutcome
import com.motonav.app.core.model.SpeedCamera
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 測速資料倉儲：
 * - 首啟自動從 APK assets 匯入離線種子資料（7320，1,911 筆）
 * - v1.6.0：多來源（7320＋13940）合併寫入，ID 為穩定 ID（來源＋身分鍵）
 * - 執行中僅在跨 1 km 網格時查詢 Room，周圍 9 格結果保留於記憶體快取
 */
class CameraRepository(
    private val context: Context,
    private val speedCameraDao: SpeedCameraDao,
    private val datasetMetaDao: DatasetMetaDao,
) {
    private val cacheMutex = Mutex()
    private val importMutex = Mutex()

    private var cachedCell: GridSpec.GridCell? = null
    private var cachedCameras: List<SpeedCamera> = emptyList()

    /** 種子匯入結果；[reimported] 為 true 時呼叫端應排一次強制遠端更新（補抓 13940、刷新 7320） */
    data class SeedResult(val stats: CameraDatabaseStats, val reimported: Boolean)

    /** v1.6.0 寫入結果：差異統計與寫入後全部相機的穩定 ID（給 MatchEngine.retainOnly） */
    data class ApplyResult(val diff: CameraDatasetDiff, val validIds: Set<Long>)

    suspend fun ensureSeededFromAssets(): CameraDatabaseStats = ensureSeeded().stats

    /** 空庫匯入種子。既有資料庫在離線時直接以已下載的點位產生穩定 ID。 */
    suspend fun ensureSeeded(): SeedResult = importMutex.withLock {
        withContext(Dispatchers.IO) {
            val existingMeta = datasetMetaDao.getByKey(DATASET_KEY)
            val reimported = when {
                speedCameraDao.countAll() == 0 -> {
                    val bytes = context.assets.open(SEED_ASSET_NAME).use { it.readBytes() }
                    val report = parseSourceCsv(CameraSource.NPA_7320, bytes)
                    validateImportReport(report, existingCount = 0)
                    val rows = report.cameras.map(SpeedCameraEntity::fromModel)
                    val now = System.currentTimeMillis()
                    val meta = DatasetMetaEntity(
                        datasetKey = DATASET_KEY,
                        sourceUrl = DEFAULT_CSV_URL,
                        remoteModifiedDate = SEED_MODIFIED_DATE,
                        contentSha256 = report.contentSha256,
                        rowCount = rows.size,
                        parserVersion = CameraCsvParser.PARSER_VERSION,
                        importedAt = now,
                        lastCheckedAt = now,
                    )
                    speedCameraDao.replaceAllWithMetas(
                        rows, listOf(meta), mapOf(CameraSource.NPA_7320 to rows.map { SpeedCameraSnapshotEntity(it, isComplete = true) }),
                    )
                    true
                }
                existingMeta != null && existingMeta.parserVersion < CameraCsvParser.PARSER_VERSION -> {
                    val rows = speedCameraDao.getAll().map { it.toModel() }.groupBy { it.source }
                    val stable = rows.flatMap { (source, cameras) ->
                        CameraMerger.assignStableIds(source, cameras).cameras
                    }
                    speedCameraDao.replaceAllWithMetas(
                        stable.map(SpeedCameraEntity::fromModel),
                        listOf(existingMeta.copy(parserVersion = CameraCsvParser.PARSER_VERSION)),
                    )
                    true
                }
                else -> false
            }
            if (reimported) invalidateCache()
            SeedResult(getStats(), reimported)
        }
    }

    /**
     * Fresh 來源保存完整快照，其餘沿用上次完整快照。舊版尚未補抓完整來源時，
     * 暫以舊版保留的可見點位參與合併，並在下次下載成功時補齊。
     * [unchangedSources] 只更新 lastCheckedAt；失敗來源的 meta 不動。
     */
    suspend fun replaceAllSources(
        fresh: List<SourceUpdateOutcome.Fresh>,
        unchangedSources: Set<CameraSource>,
        checkedAt: Long,
    ): ApplyResult = importMutex.withLock {
        withContext(Dispatchers.IO) {
            val freshBySource = fresh.associateBy { it.source }
            val old = speedCameraDao.getAll().map { it.toModel() }
            val storedBySource = old.groupBy { it.source }
            val snapshots = mutableMapOf<CameraSource, List<SpeedCameraSnapshotEntity>>()
            val bySource = CameraSource.entries.associateWith { source ->
                val downloaded = freshBySource[source]
                val saved = if (downloaded == null) speedCameraDao.getSnapshot(source.name) else emptyList()
                when {
                    downloaded != null -> {
                        snapshots[source] = downloaded.cameras.map {
                            SpeedCameraSnapshotEntity(SpeedCameraEntity.fromModel(it), isComplete = true)
                        }
                        downloaded.cameras
                    }
                    saved.isNotEmpty() -> saved.map { it.camera.toModel() }
                    else -> {
                        val legacy = CameraMerger.assignStableIds(source, storedBySource[source].orEmpty()).cameras
                        if (legacy.isNotEmpty()) {
                            snapshots[source] = legacy.map {
                                SpeedCameraSnapshotEntity(SpeedCameraEntity.fromModel(it), isComplete = false)
                            }
                        }
                        legacy
                    }
                }
            }
            val merged = CameraMerger.merge(bySource).cameras
            val diff = CameraMerger.diff(old, merged)

            val metas = ArrayList<DatasetMetaEntity>()
            fresh.forEach { metas.add(DatasetMetaEntity.fromModel(it.meta)) }
            unchangedSources.filter { it !in freshBySource }.forEach { source ->
                datasetMetaDao.getByKey(source.key)?.let { metas.add(it.copy(lastCheckedAt = checkedAt)) }
            }
            speedCameraDao.replaceAllWithMetas(merged.map(SpeedCameraEntity::fromModel), metas, snapshots)
            invalidateCache()
            ApplyResult(diff, merged.mapTo(HashSet(merged.size)) { it.id })
        }
    }

    suspend fun getBySource(source: CameraSource): List<SpeedCamera> = withContext(Dispatchers.IO) {
        speedCameraDao.getBySource(source.name).map { it.toModel() }
    }

    suspend fun getCamera(id: Long): SpeedCamera? = withContext(Dispatchers.IO) {
        speedCameraDao.getById(id)?.toModel()
    }

    suspend fun countAll(): Int = withContext(Dispatchers.IO) { speedCameraDao.countAll() }

    suspend fun querySurrounding(
        lat: Double,
        lng: Double,
        excludeHighway: Boolean = true,
    ): List<SpeedCamera> {
        val cell = GridSpec.cellOf(lat, lng)
        val raw = cacheMutex.withLock {
            if (cachedCell == cell) {
                cachedCameras
            } else {
                val loaded = withContext(Dispatchers.IO) {
                    speedCameraDao.around(cell.gridLat, cell.gridLng).map { it.toModel() }
                }
                cachedCell = cell
                cachedCameras = loaded
                loaded
            }
        }
        return if (excludeHighway) raw.filterNot { it.isHighway } else raw
    }

    suspend fun queryInBoundingBox(
        lat: Double,
        lng: Double,
        radiusKm: Double = 3.0,
        excludeHighway: Boolean = true,
        limit: Int = 30,
    ): List<SpeedCamera> = withContext(Dispatchers.IO) {
        val latDelta = radiusKm * GridSpec.LAT_CELL_DEG
        val lngDelta = radiusKm * GridSpec.LNG_CELL_DEG
        speedCameraDao.inBox(
            south = lat - latDelta,
            north = lat + latDelta,
            west = lng - lngDelta,
            east = lng + lngDelta,
            centerLat = lat,
            centerLng = lng,
            excludeHighway = excludeHighway,
            limit = limit,
        ).map { it.toModel() }
    }

    suspend fun getMeta(source: CameraSource = CameraSource.NPA_7320): DatasetMeta? = withContext(Dispatchers.IO) {
        datasetMetaDao.getByKey(source.key)?.toModel()
    }

    /** 各來源的 dataset_meta（尚未匯入過的來源不在 Map 內） */
    suspend fun getMetas(): Map<CameraSource, DatasetMeta> = withContext(Dispatchers.IO) {
        CameraSource.entries.mapNotNull { source ->
            datasetMetaDao.getByKey(source.key)?.toModel()?.let { source to it }
        }.toMap()
    }

    /** 日期與內容雜湊只可用於已備齊快照的來源，舊版資料需完整重抓一次。 */
    internal suspend fun getCompleteSources(): Set<CameraSource> = withContext(Dispatchers.IO) {
        speedCameraDao.snapshotSources().mapTo(HashSet(), CameraSource::fromName)
    }

    internal suspend fun getCompleteSourceMetas(): Map<CameraSource, DatasetMeta> {
        val complete = getCompleteSources()
        return getMetas().filterKeys { it in complete }
    }

    suspend fun markChecked(sources: Set<CameraSource>, checkedAt: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            sources.forEach { datasetMetaDao.updateLastCheckedAt(it.key, checkedAt) }
        }

    suspend fun getStats(): CameraDatabaseStats = withContext(Dispatchers.IO) {
        val summary = speedCameraDao.countSummary()
        val meta = datasetMetaDao.getByKey(DATASET_KEY)?.toModel()
        CameraDatabaseStats(
            totalStoredRows = summary.total,
            highwayRows = summary.highway,
            sectionSpeedRows = summary.sectionSpeed,
            redLightComboRows = summary.redLightCombo,
            singleDirectionRows = summary.singleDir,
            biAxisRows = summary.biAxisDir,
            allDirectionRows = summary.allDir,
            meta = meta,
        )
    }

    suspend fun invalidateCache() {
        cacheMutex.withLock {
            cachedCell = null
            cachedCameras = emptyList()
        }
    }

    companion object {
        const val DATASET_KEY = "speed_camera_npa_7320"
        const val SEED_ASSET_NAME = "speed_cameras_npa_7320.csv"
        const val SEED_MODIFIED_DATE = "2026-12-02 15:05:19"
        const val METADATA_API_URL = "https://data.gov.tw/api/v2/rest/dataset/7320"
        /** v1.6.0：7320 CSV 資源 ID 已換成 5E4A9368-…（舊 ID 287EB137-… 仍可下載且內容相同，但改用新 ID） */
        const val DEFAULT_CSV_URL =
            "https://opdadm.moi.gov.tw/api/v1/no-auth/resource/api/dataset/EA5E6FCD-B82D-43B7-A5CF-E9893253187E/resource/5E4A9368-6939-419D-B377-CF208D22D29D/download"

        /** B6 匯入防呆門檻：避免截斷檔或異常壞檔清空本機 1,911 筆測速資料 */
        const val MIN_VALID_CAMERA_COUNT: Int = 1_000
        const val MIN_RETENTION_RATIO: Double = 0.70
        const val MAX_SKIPPED_RATIO: Double = 0.15

        /**
         * 匯入防呆（每來源各自套用 [spec] 的門檻）：最低筆數、相對上次的保留率、略過率。
         * [existingCount] 為該來源上次匯入的解析筆數（dataset_meta.rowCount），0 表示首次匯入。
         */
        fun validateImportReport(
            report: CameraCsvParser.ParseReport,
            existingCount: Int,
            spec: CameraSourceSpec = CameraSourceSpec.NPA_7320,
        ) {
            val count = report.cameras.size
            val minCount = spec.minValidCount
            require(count >= minCount) {
                "遠端測速資料有效筆數過少（$count 筆 < 最低門檻 $minCount 筆），中止覆寫以保留既有資料"
            }
            if (existingCount > 0) {
                val minAllowed = (existingCount * spec.minRetentionRatio).toInt()
                val percent = (spec.minRetentionRatio * 100).toInt()
                require(count >= minAllowed) {
                    "遠端測速資料筆數異常銳減（$count 筆 < 既有 $existingCount 筆之 $percent% = $minAllowed 筆），中止覆寫以保留既有資料"
                }
            }
            if (report.rawDataRowCount > 0) {
                val skipRatio = report.skippedInvalidRows.toDouble() / report.rawDataRowCount.toDouble()
                require(skipRatio <= spec.maxSkippedRatio) {
                    "遠端測速資料異常略過率過高（${report.skippedInvalidRows}/${report.rawDataRowCount}），中止覆寫以保留既有資料"
                }
            }
        }

        /** 依來源選用解析器，並換成穩定 ID（同身分鍵保留較低速限，併入 deduplicatedRows） */
        fun parseSourceCsv(source: CameraSource, csvBytes: ByteArray): CameraCsvParser.ParseReport {
            val report = when (source) {
                CameraSource.NPA_7320 -> CameraCsvParser.parseBytes(csvBytes)
                CameraSource.NPA_HWY_13940 -> HighwayCameraCsvParser.parseBytes(csvBytes)
            }
            val stable = CameraMerger.assignStableIds(source, report.cameras)
            return report.copy(
                cameras = stable.cameras,
                deduplicatedRows = report.deduplicatedRows + stable.deduplicatedRows,
            )
        }
    }
}
