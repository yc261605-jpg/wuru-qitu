package com.motonav.app.speedcam

import com.motonav.app.core.data.speedcam.CameraDataUpdater
import com.motonav.app.core.data.speedcam.SpeedCamPreferencesRepository
import com.motonav.app.core.data.speedcam.SpeedCamUpdateSummary
import com.motonav.app.core.model.CameraDatasetDiff
import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.DatasetMeta
import com.motonav.app.core.model.SourceUpdateOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 單一來源在 UI 上的狀態列 */
data class SourceStatusUi(
    val label: String,
    val status: SourceStatus,
    val rowCount: Int? = null,
    val remoteModifiedDate: String? = null,
    val message: String = "",
)

enum class SourceStatus(val label: String) {
    NORMAL("正常"),
    UNCHANGED("未變更"),
    FAILED("失敗"),
    UNSUPPORTED("不支援"),
}

/** v1.6.0（規格 §2.10）：測速資料更新的共用 UI 狀態，三處畫面共用同一份 */
data class SpeedCamUpdateUiState(
    val phase: Phase = Phase.Idle,
    /** 兩個來源 dataset_meta.lastCheckedAt 取最大值 */
    val lastCheckedAtMs: Long? = null,
    val sources: List<SourceStatusUi> = emptyList(),
    val diff: CameraDatasetDiff? = null,
    val message: String = "",
    /** 目前本機總筆數（未知時為 null） */
    val totalCount: Int? = null,
) {
    enum class Phase { Idle, Checking, Success, UpToDate, PartialSuccess, Failed }

    val isBusy: Boolean get() = phase == Phase.Checking
}

/**
 * v1.6.0 測速資料更新控制器：手動按鈕（三處 UI）與背景 Worker 的單一入口。
 *
 * - [requestUpdate]：UI 用，檢查中直接忽略（防重複點擊）
 * - [runUpdate]：Worker 用，單飛；第二個呼叫者等第一個的結果，不會再抓一次
 * - 寫入成功後呼叫 [onDataReplaced]（AppGraph：刷新統計、retainOnly、cameraDataVersion++）
 * - 每次結束把摘要存進偏好設定，冷啟動後仍可顯示
 */
class SpeedCamUpdateController(
    private val fetch: suspend (force: Boolean) -> CameraDataUpdater.UpdateResult,
    private val onDataReplaced: suspend (CameraDatasetDiff, Set<Long>) -> Unit,
    private val prefs: SpeedCamPreferencesRepository,
    private val scope: CoroutineScope,
    private val metasProvider: suspend () -> Map<CameraSource, DatasetMeta> = { emptyMap() },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        updater: CameraDataUpdater,
        onDataReplaced: suspend (CameraDatasetDiff, Set<Long>) -> Unit,
        prefs: SpeedCamPreferencesRepository,
        scope: CoroutineScope,
        metasProvider: suspend () -> Map<CameraSource, DatasetMeta> = { emptyMap() },
    ) : this(
        fetch = { force -> updater.checkAndUpdate(forceDownload = force) },
        onDataReplaced = onDataReplaced,
        prefs = prefs,
        scope = scope,
        metasProvider = metasProvider,
    )

    private val _uiState = MutableStateFlow(SpeedCamUpdateUiState(sources = defaultSources(emptyMap())))
    val uiState: StateFlow<SpeedCamUpdateUiState> = _uiState.asStateFlow()

    private val flightLock = Mutex()
    private var inFlight: Deferred<SpeedCamUpdateUiState>? = null

    /** 冷啟動：讀回上次摘要與各來源 meta（尚未開始檢查時才套用） */
    fun restore(): kotlinx.coroutines.Job = scope.launch {
        val metas = runCatching { metasProvider() }.getOrDefault(emptyMap())
        val summary = runCatching { prefs.lastUpdateSummary() }.getOrNull()
        val restored = summary?.toUiState(metas) ?: SpeedCamUpdateUiState(
            lastCheckedAtMs = metas.values.maxOfOrNull { it.lastCheckedAt },
            sources = defaultSources(metas),
            totalCount = metas.values.sumOf { it.rowCount }.takeIf { metas.isNotEmpty() },
        )
        while (true) {
            val current = _uiState.value
            if (current.phase != SpeedCamUpdateUiState.Phase.Idle) return@launch
            if (_uiState.compareAndSet(current, restored)) return@launch
        }
    }

    /** UI 用：檢查中直接忽略；立即切到 Checking，讓三處按鈕同時停用 */
    fun requestUpdate(force: Boolean = false) {
        while (true) {
            val current = _uiState.value
            if (current.isBusy) return
            if (_uiState.compareAndSet(current, checkingState(current))) break
        }
        scope.launch { runUpdate(force) }
    }

    /** Worker／UI 共用：單飛，進行中時等待同一次結果 */
    suspend fun runUpdate(force: Boolean): SpeedCamUpdateUiState {
        val job = flightLock.withLock {
            inFlight?.takeIf { it.isActive } ?: scope.async { execute(force) }.also { inFlight = it }
        }
        return job.await()
    }

    private suspend fun execute(force: Boolean): SpeedCamUpdateUiState {
        _uiState.value = checkingState(_uiState.value)
        val finalState = try {
            val result = fetch(force)
            val diff = result.diff
            val validIds = result.validIds
            if (diff != null && validIds != null) {
                try {
                    onDataReplaced(diff, validIds)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // 資料已寫入；刷新失敗不影響結果，下一筆定位與畫面重組會再讀到新資料
                }
            }
            buildState(result, runCatching { metasProvider() }.getOrDefault(emptyMap()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val metas = runCatching { metasProvider() }.getOrDefault(emptyMap())
            val total = metas.values.sumOf { it.rowCount }
            SpeedCamUpdateUiState(
                phase = SpeedCamUpdateUiState.Phase.Failed,
                lastCheckedAtMs = clock(),
                sources = defaultSources(metas),
                message = failedMessage(total, e.message ?: e::class.java.simpleName),
                totalCount = total,
            )
        }
        _uiState.value = finalState
        runCatching { prefs.setLastUpdateSummary(finalState.toSummary()) }
        return finalState
    }

    private fun checkingState(current: SpeedCamUpdateUiState) = current.copy(
        phase = SpeedCamUpdateUiState.Phase.Checking,
        message = MSG_CHECKING,
    )

    internal fun buildState(
        result: CameraDataUpdater.UpdateResult,
        metas: Map<CameraSource, DatasetMeta>,
    ): SpeedCamUpdateUiState {
        val total = result.totalCount
        val diff = result.diff
        val phase: SpeedCamUpdateUiState.Phase
        val message: String
        if (result.allFailed) {
            phase = SpeedCamUpdateUiState.Phase.Failed
            message = failedMessage(total, result.failures.joinToString("；") { "${shortName(it.source)}：${it.message}" })
        } else {
            val firstLine = if (diff != null && diff.hasChanges) successLine(diff) else upToDateLine(total)
            if (result.isPartial) {
                phase = SpeedCamUpdateUiState.Phase.PartialSuccess
                message = firstLine + "\n" + result.failures.joinToString("\n") { partialLine(it.source) }
            } else {
                phase = if (diff != null && diff.hasChanges) {
                    SpeedCamUpdateUiState.Phase.Success
                } else {
                    SpeedCamUpdateUiState.Phase.UpToDate
                }
                message = firstLine
            }
        }
        val outcomes = result.outcomes.associateBy { it.source }
        val sources = CameraSource.entries.sortedBy { it.priority }.map { source ->
            val meta = metas[source]
            when (val o = outcomes[source]) {
                is SourceUpdateOutcome.Fresh -> SourceStatusUi(source.label, SourceStatus.NORMAL, o.meta.rowCount, o.meta.remoteModifiedDate, "已更新")
                is SourceUpdateOutcome.Unchanged -> SourceStatusUi(source.label, SourceStatus.UNCHANGED, meta?.rowCount, meta?.remoteModifiedDate, "資料未變更")
                is SourceUpdateOutcome.Failed -> SourceStatusUi(source.label, SourceStatus.FAILED, meta?.rowCount, meta?.remoteModifiedDate, o.message)
                null -> idleSource(source, meta)
            }
        } + HIGHWAY_BUREAU_ROW
        return SpeedCamUpdateUiState(
            phase = phase,
            lastCheckedAtMs = metas.values.maxOfOrNull { it.lastCheckedAt } ?: clock(),
            sources = sources,
            diff = diff,
            message = message,
            totalCount = total,
        )
    }

    private fun defaultSources(metas: Map<CameraSource, DatasetMeta>): List<SourceStatusUi> =
        CameraSource.entries.sortedBy { it.priority }.map { idleSource(it, metas[it]) } + HIGHWAY_BUREAU_ROW

    private fun idleSource(source: CameraSource, meta: DatasetMeta?) = SourceStatusUi(
        label = source.label,
        status = if (meta != null) SourceStatus.NORMAL else SourceStatus.UNCHANGED,
        rowCount = meta?.rowCount,
        remoteModifiedDate = meta?.remoteModifiedDate,
        message = if (meta != null) "" else "尚未匯入",
    )

    private fun SpeedCamUpdateUiState.toSummary() = SpeedCamUpdateSummary(
        phase = phase.name,
        checkedAtMs = lastCheckedAtMs ?: clock(),
        message = message,
        addedCount = diff?.addedCount,
        removedCount = diff?.removedCount,
        modifiedCount = diff?.modifiedCount,
        totalCount = totalCount,
        sampleAddedAddresses = diff?.sampleAddedAddresses.orEmpty(),
        sources = sources.map { SpeedCamUpdateSummary.Source(it.label, it.status.name, it.rowCount, it.remoteModifiedDate, it.message) },
    )

    private fun SpeedCamUpdateSummary.toUiState(metas: Map<CameraSource, DatasetMeta>): SpeedCamUpdateUiState {
        val restoredPhase = runCatching { SpeedCamUpdateUiState.Phase.valueOf(phase) }.getOrNull()
            ?.takeIf { it != SpeedCamUpdateUiState.Phase.Checking }
            ?: SpeedCamUpdateUiState.Phase.Idle
        val added = addedCount
        val removed = removedCount
        val modified = modifiedCount
        val total = totalCount
        val restoredDiff = if (added != null && removed != null && modified != null && total != null) {
            CameraDatasetDiff(added, removed, modified, total, sampleAddedAddresses)
        } else {
            null
        }
        val restoredSources = sources.mapNotNull { s ->
            val status = runCatching { SourceStatus.valueOf(s.status) }.getOrNull() ?: return@mapNotNull null
            SourceStatusUi(s.label, status, s.rowCount, s.remoteModifiedDate, s.message)
        }.takeIf { it.isNotEmpty() } ?: defaultSources(metas)
        return SpeedCamUpdateUiState(
            phase = restoredPhase,
            lastCheckedAtMs = metas.values.maxOfOrNull { it.lastCheckedAt }?.let { maxOf(it, checkedAtMs) } ?: checkedAtMs,
            sources = restoredSources,
            diff = restoredDiff,
            message = message,
            totalCount = totalCount,
        )
    }

    companion object {
        const val MSG_CHECKING: String = "正在檢查警政署全國與國道測速資料…"

        /** 第三列固定顯示：公路局 169929 不接 */
        val HIGHWAY_BUREAU_ROW = SourceStatusUi(
            label = "公路局 省道",
            status = SourceStatus.UNSUPPORTED,
            message = "官方下載端點需人機驗證，暫不支援自動更新",
        )

        fun successLine(diff: CameraDatasetDiff): String =
            "已自動更新：新增 +${diff.addedCount}、移除 -${diff.removedCount}、異動 ${diff.modifiedCount}（共 ${diff.totalCount} 筆）"

        fun upToDateLine(total: Int): String = "已是最新（共 $total 筆）"

        fun partialLine(source: CameraSource): String = "${shortName(source)}來源暫時無法連線，已保留上次資料"

        fun failedMessage(total: Int, reason: String): String = "更新失敗，已保留本機資料（共 $total 筆）：$reason"

        fun shortName(source: CameraSource): String = when (source) {
            CameraSource.NPA_7320 -> "全國"
            CameraSource.NPA_HWY_13940 -> "國道"
        }
    }
}
