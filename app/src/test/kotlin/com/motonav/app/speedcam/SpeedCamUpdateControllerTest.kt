package com.motonav.app.speedcam

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.motonav.app.core.data.speedcam.CameraDataUpdater
import com.motonav.app.core.data.speedcam.SpeedCamPreferencesRepository
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.CameraDatasetDiff
import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.DatasetMeta
import com.motonav.app.core.model.SourceUpdateOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** v1.6.0 T7：SpeedCamUpdateController 單飛、逐字訊息、摘要冷啟動保存。 */
class SpeedCamUpdateControllerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val storeJobs = mutableListOf<Job>()
    private val fetchCount = AtomicInteger()
    private val replaced = mutableListOf<Set<Long>>()

    @After
    fun tearDown() {
        scope.cancel()
        runBlocking { storeJobs.forEach { it.cancelAndJoin() } }
    }

    private fun prefs(file: File): Pair<SpeedCamPreferencesRepository, Job> {
        val job = SupervisorJob()
        storeJobs += job
        val store = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { file },
        )
        return SpeedCamPreferencesRepository(store) to job
    }

    private fun meta(source: CameraSource, rows: Int, checkedAt: Long = 5_000L) = DatasetMeta(
        datasetKey = source.key,
        sourceUrl = "https://example.invalid/${source.key}",
        remoteModifiedDate = "2026-12-04 15:06:17",
        contentSha256 = "0".repeat(64),
        rowCount = rows,
        parserVersion = 3,
        importedAt = checkedAt,
        lastCheckedAt = checkedAt,
    )

    private val metas = mapOf(
        CameraSource.NPA_7320 to meta(CameraSource.NPA_7320, 1911),
        CameraSource.NPA_HWY_13940 to meta(CameraSource.NPA_HWY_13940, 19, checkedAt = 7_000L),
    )

    private val changedDiff = CameraDatasetDiff(3, 1, 2, 1932, listOf("${DemoLocations.CITY}${DemoLocations.DISTRICT}測試路", "國道一號北向 100K"))

    private fun resultChanged() = CameraDataUpdater.UpdateResult(
        outcomes = listOf(
            SourceUpdateOutcome.Fresh(CameraSource.NPA_7320, emptyList(), metas.getValue(CameraSource.NPA_7320)),
            SourceUpdateOutcome.Unchanged(CameraSource.NPA_HWY_13940, "相同"),
        ),
        diff = changedDiff,
        totalCount = 1932,
        validIds = setOf(11L, 22L),
    )

    private fun controller(
        prefs: SpeedCamPreferencesRepository,
        fetch: suspend (Boolean) -> CameraDataUpdater.UpdateResult = { fetchCount.incrementAndGet(); resultChanged() },
    ) = SpeedCamUpdateController(
        fetch = fetch,
        onDataReplaced = { _, ids -> synchronized(replaced) { replaced += ids } },
        prefs = prefs,
        scope = scope,
        metasProvider = { metas },
        clock = { 9_000L },
    )

    private suspend fun SpeedCamUpdateController.awaitDone(): SpeedCamUpdateUiState = withTimeout(10_000) {
        uiState.first { !it.isBusy && it.phase != SpeedCamUpdateUiState.Phase.Idle }
    }

    @Test
    fun rapidClicks_fetchOnlyOnce_andButtonsDisableImmediately() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val c = controller(prefs(temp.newFile("a.preferences_pb").also { it.delete() }).first) {
            fetchCount.incrementAndGet()
            gate.await()
            resultChanged()
        }
        repeat(5) { c.requestUpdate() }
        assertTrue("第一下就進入檢查中，三處按鈕同步停用", c.uiState.value.isBusy)
        assertEquals("正在檢查警政署全國與國道測速資料…", c.uiState.value.message)
        gate.complete(Unit)
        val done = c.awaitDone()
        assertEquals(1, fetchCount.get())
        assertEquals(SpeedCamUpdateUiState.Phase.Success, done.phase)
        assertEquals("寫入後觸發立即生效流程一次", listOf(setOf(11L, 22L)), replaced)
    }

    @Test
    fun workerAndManualTogether_runOnce_andShareResult() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val c = controller(prefs(temp.newFile("b.preferences_pb").also { it.delete() }).first) {
            fetchCount.incrementAndGet()
            gate.await()
            resultChanged()
        }
        c.requestUpdate()
        val worker = async(Dispatchers.Default) { c.runUpdate(force = true) }
        val worker2 = async(Dispatchers.Default) { c.runUpdate(force = false) }
        // 確認抓取已開始、兩個 Worker 呼叫都已排入同一次執行後才放行
        withTimeout(5_000) { while (fetchCount.get() < 1) kotlinx.coroutines.delay(10) }
        kotlinx.coroutines.delay(300)
        gate.complete(Unit)
        val r1 = worker.await()
        val r2 = worker2.await()
        assertEquals(1, fetchCount.get())
        assertEquals(r1, r2)
        assertEquals(r1, c.uiState.value)
    }

    @Test
    fun messages_matchSpecVerbatim() = runBlocking {
        val c = controller(prefs(temp.newFile("c.preferences_pb").also { it.delete() }).first)
        val fresh7320 = SourceUpdateOutcome.Fresh(CameraSource.NPA_7320, emptyList(), metas.getValue(CameraSource.NPA_7320))
        val unchanged7320 = SourceUpdateOutcome.Unchanged(CameraSource.NPA_7320, "相同")
        val unchanged13940 = SourceUpdateOutcome.Unchanged(CameraSource.NPA_HWY_13940, "相同")
        val failed7320 = SourceUpdateOutcome.Failed(CameraSource.NPA_7320, "HTTP 500")
        val failed13940 = SourceUpdateOutcome.Failed(CameraSource.NPA_HWY_13940, "逾時")

        val success = c.buildState(resultChanged(), metas)
        assertEquals(SpeedCamUpdateUiState.Phase.Success, success.phase)
        assertEquals("已自動更新：新增 +3、移除 -1、異動 2（共 1932 筆）", success.message)

        val upToDate = c.buildState(CameraDataUpdater.UpdateResult(listOf(unchanged7320, unchanged13940), null, 1930, null), metas)
        assertEquals(SpeedCamUpdateUiState.Phase.UpToDate, upToDate.phase)
        assertEquals("已是最新（共 1930 筆）", upToDate.message)

        val partialHwy = c.buildState(CameraDataUpdater.UpdateResult(listOf(unchanged7320, failed13940), null, 1930, null), metas)
        assertEquals(SpeedCamUpdateUiState.Phase.PartialSuccess, partialHwy.phase)
        assertEquals("已是最新（共 1930 筆）\n國道來源暫時無法連線，已保留上次資料", partialHwy.message)

        val partialNational = c.buildState(
            CameraDataUpdater.UpdateResult(
                listOf(failed7320, SourceUpdateOutcome.Fresh(CameraSource.NPA_HWY_13940, emptyList(), metas.getValue(CameraSource.NPA_HWY_13940))),
                changedDiff,
                1932,
                setOf(1L),
            ),
            metas,
        )
        assertEquals(SpeedCamUpdateUiState.Phase.PartialSuccess, partialNational.phase)
        assertEquals(
            "已自動更新：新增 +3、移除 -1、異動 2（共 1932 筆）\n全國來源暫時無法連線，已保留上次資料",
            partialNational.message,
        )

        val failed = c.buildState(CameraDataUpdater.UpdateResult(listOf(failed7320, failed13940), null, 1930, null), metas)
        assertEquals(SpeedCamUpdateUiState.Phase.Failed, failed.phase)
        assertEquals("更新失敗，已保留本機資料（共 1930 筆）：全國：HTTP 500；國道：逾時", failed.message)

        // 寫入了但內容實質相同（例如只有檔案 SHA 變動）→ 已是最新
        val writtenNoChange = c.buildState(
            CameraDataUpdater.UpdateResult(listOf(fresh7320, unchanged13940), CameraDatasetDiff(0, 0, 0, 1930, emptyList()), 1930, setOf(1L)),
            metas,
        )
        assertEquals(SpeedCamUpdateUiState.Phase.UpToDate, writtenNoChange.phase)

        // 來源狀態固定三列，第三列公路局「暫不支援」
        assertEquals(3, success.sources.size)
        assertEquals(SourceStatus.NORMAL, success.sources[0].status)
        assertEquals(SourceStatus.UNCHANGED, success.sources[1].status)
        assertEquals("公路局 省道：官方下載端點需人機驗證，暫不支援自動更新", success.sources[2].let { "${it.label}：${it.message}" })
        assertEquals(SourceStatus.UNSUPPORTED, success.sources[2].status)
        assertEquals(SourceStatus.FAILED, partialHwy.sources[1].status)
        assertEquals("兩來源 lastCheckedAt 取最大值", 7_000L, success.lastCheckedAtMs)
    }

    @Test
    fun summarySurvivesColdStart() = runBlocking {
        val file = File(temp.root, "speedcam.preferences_pb")
        val (prefs1, job1) = prefs(file)
        val first = controller(prefs1)
        first.requestUpdate()
        val done = first.awaitDone()
        assertEquals(SpeedCamUpdateUiState.Phase.Success, done.phase)
        // 等摘要寫入磁碟後關閉第一個 DataStore（模擬行程結束）
        withTimeout(5_000) { while (prefs1.lastUpdateSummary() == null) kotlinx.coroutines.delay(20) }
        job1.cancelAndJoin()

        val (prefs2, _) = prefs(file)
        val second = controller(prefs2) { error("冷啟動不應自動抓取") }
        assertEquals(SpeedCamUpdateUiState.Phase.Idle, second.uiState.value.phase)
        second.restore().join()
        val restored = second.uiState.value
        assertEquals(SpeedCamUpdateUiState.Phase.Success, restored.phase)
        assertEquals("已自動更新：新增 +3、移除 -1、異動 2（共 1932 筆）", restored.message)
        assertEquals(changedDiff, restored.diff)
        assertEquals(1932, restored.totalCount)
        assertEquals(3, restored.sources.size)
        assertFalse(restored.isBusy)
    }

    @Test
    fun allFailed_doesNotTriggerDataReplaced_andUpdaterExceptionBecomesFailed() = runBlocking {
        val c = controller(prefs(temp.newFile("e.preferences_pb").also { it.delete() }).first) {
            fetchCount.incrementAndGet()
            throw IllegalStateException("模擬例外")
        }
        val state = c.runUpdate(force = false)
        assertEquals(SpeedCamUpdateUiState.Phase.Failed, state.phase)
        assertEquals("更新失敗，已保留本機資料（共 1930 筆）：模擬例外", state.message)
        assertTrue(replaced.isEmpty())
        // 失敗後可再次檢查（不會卡在檢查中）
        c.requestUpdate()
        c.uiState.first { !it.isBusy }
        withTimeout(5_000) { while (fetchCount.get() < 2) kotlinx.coroutines.delay(10) }
        assertEquals(2, fetchCount.get())
    }
}
