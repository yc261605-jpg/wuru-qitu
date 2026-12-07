package com.motonav.app.core.data.speedcam

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.data.db.MotoNavDatabase
import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.SourceUpdateOutcome
import com.motonav.app.core.model.SpeedCamera
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v1.6.0 T5：多來源 Updater 的降級規則（規格 §2.6 全部組合）與每來源匯入防呆。
 * 以真實 Room（Robolectric 記憶體 DB）＋離線假 HTTP（FakeHttp）測試；7320／13940 皆用官方實檔。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MultiSourceUpdaterTest {

    private lateinit var context: Context
    private lateinit var db: MotoNavDatabase
    private lateinit var repo: CameraRepository
    private var nowMs = 1_000_000L

    private val metaA = CameraSourceSpec.NPA_7320.metadataUrl
    private val metaB = CameraSourceSpec.NPA_HWY_13940.metadataUrl
    private val csvA = "https://opdadm.moi.gov.tw/api/v1/no-auth/resource/api/dataset/TEST/resource/A/download"
    private val zipB = "https://www.tgos.tw/tgos/VirtualDir/Product/test/1150720-國道公路固定式測速照相地點.zip"

    private val seedA: ByteArray by lazy { seedCsvFile().readBytes() }
    private val zipBytesB: ByteArray by lazy {
        javaClass.classLoader!!.getResourceAsStream("speedcam/npa13940.zip")!!.use { it.readBytes() }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MotoNavDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = CameraRepository(context, db.speedCameraDao(), db.datasetMetaDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun updater(http: FakeHttp) = CameraDataUpdater(repo, http.client, clock = { nowMs })

    private fun metaJson(modified: String, url: String) = """
        {"result":{"modifiedDate":"$modified","distribution":[{"resourceFormat":"CSV","resourceDownloadUrl":"$url"}]}}
    """.trimIndent()

    /** 兩來源都正常、內容為官方實檔 */
    private fun baselineHttp() = FakeHttp()
        .onJson(metaA, metaJson("2026-12-04 15:06:17", csvA))
        .onBytes(csvA, seedA)
        .onJson(metaB, metaJson("2026-07-22 15:10:28", zipB))
        .onBytes(zipB, zipBytesB)

    private fun failAll(http: FakeHttp, vararg urls: String) = urls.forEach { http.onFail(it) }

    private suspend fun runBaseline(): CameraDataUpdater.UpdateResult = updater(baselineHttp()).checkAndUpdate()

    @Test
    fun freshFresh_writesBothSources_thenSameContentIsUpToDate() = runBlocking {
        val result = runBaseline()
        assertTrue(result.outcomes.all { it is SourceUpdateOutcome.Fresh })
        assertTrue(result.wroteData)
        assertFalse(result.isPartial)
        assertEquals(1930, result.totalCount)
        assertEquals("從空 DB 寫入：全部算新增", 1930, result.diff!!.addedCount)
        assertEquals(1930, result.validIds!!.size)
        assertEquals(1911, repo.getBySource(CameraSource.NPA_7320).size)
        assertEquals("13940 只收 50 m 內找不到 7320 對應點的 19 筆", 19, repo.getBySource(CameraSource.NPA_HWY_13940).size)
        assertEquals(176, repo.getMeta(CameraSource.NPA_HWY_13940)!!.rowCount)
        assertEquals(1911, repo.getMeta(CameraSource.NPA_7320)!!.rowCount)

        // 遠端日期變了但內容相同 → SHA-256 一致，兩來源 Unchanged，不寫入
        val http = FakeHttp()
            .onJson(metaA, metaJson("2026-12-05 00:00:00", csvA)).onBytes(csvA, seedA)
            .onJson(metaB, metaJson("2026-07-23 00:00:00", zipB)).onBytes(zipB, zipBytesB)
        val again = updater(http).checkAndUpdate()
        assertTrue(again.outcomes.all { it is SourceUpdateOutcome.Unchanged })
        assertFalse(again.wroteData)
        assertEquals(1930, again.totalCount)
    }

    @Test
    fun aFresh_bFailed_keepsOldHighwayData() = runBlocking {
        runBaseline()
        val oldHighwayIds = repo.getBySource(CameraSource.NPA_HWY_13940).map { it.id }.toSet()
        val oldMetaB = repo.getMeta(CameraSource.NPA_HWY_13940)!!
        val oldSnapshot = db.speedCameraDao().getSnapshot(CameraSource.NPA_HWY_13940.name)

        nowMs += 10_000
        val http = FakeHttp()
            .onJson(metaA, metaJson("2026-12-10 08:00:00", csvA))
            .onBytes(csvA, variant7320(dropLast = 5, changeFirstLimitTo = 15))
        failAll(http, metaB)
        val result = updater(http).checkAndUpdate()

        assertTrue(result.outcomes[0] is SourceUpdateOutcome.Fresh)
        assertTrue(result.outcomes[1] is SourceUpdateOutcome.Failed)
        assertTrue(result.isPartial)
        assertTrue(result.wroteData)
        val visibleHighwayIds = repo.getBySource(CameraSource.NPA_HWY_13940).map { it.id }.toSet()
        assertTrue(visibleHighwayIds.containsAll(oldHighwayIds))
        assertEquals(4, (visibleHighwayIds - oldHighwayIds).size)
        assertEquals(oldSnapshot, db.speedCameraDao().getSnapshot(CameraSource.NPA_HWY_13940.name))
        assertEquals("B 的 meta 不動", oldMetaB, repo.getMeta(CameraSource.NPA_HWY_13940))
        val diff = result.diff!!
        assertEquals(1906, repo.getBySource(CameraSource.NPA_7320).size)
        assertEquals(5, diff.removedCount)
        assertEquals(4, diff.addedCount)
        assertEquals(1, diff.modifiedCount)
        assertEquals(1929, diff.totalCount)
        assertEquals("2026-12-10 08:00:00", repo.getMeta(CameraSource.NPA_7320)!!.remoteModifiedDate)
    }

    @Test
    fun aFailed_bFresh_keepsOldNationalData() = runBlocking {
        runBaseline()
        val oldNationalIds = repo.getBySource(CameraSource.NPA_7320).map { it.id }.toSet()
        val oldMetaA = repo.getMeta(CameraSource.NPA_7320)!!

        nowMs += 10_000
        val http = FakeHttp()
            .onJson(metaB, metaJson("2026-12-10 08:00:00", zipB))
            .onBytes(zipB, variantZip13940(extraRow = true))
        // 7320 metadata 與固定備援網址都失敗
        failAll(http, metaA, CameraRepository.DEFAULT_CSV_URL)
        val result = updater(http).checkAndUpdate()

        assertTrue(result.outcomes[0] is SourceUpdateOutcome.Failed)
        assertTrue(result.outcomes[1] is SourceUpdateOutcome.Fresh)
        assertTrue(result.isPartial)
        assertEquals("A 舊資料原樣保留", oldNationalIds, repo.getBySource(CameraSource.NPA_7320).map { it.id }.toSet())
        assertEquals(oldMetaA, repo.getMeta(CameraSource.NPA_7320))
        assertEquals("多一筆國道新點", 1, result.diff!!.addedCount)
        assertEquals(1931, result.totalCount)
        assertEquals(listOf("國道九號測試新增點"), result.diff!!.sampleAddedAddresses)
        assertTrue("附近無既有點的國道新點應收錄", repo.getBySource(CameraSource.NPA_HWY_13940).any { it.address == "國道九號測試新增點" })
    }

    /** v1.6.0 T6：寫入後周邊查詢快取已清除，同一網格立刻查得到新點（不需重開 App） */
    @Test
    fun querySurrounding_seesNewPointsRightAfterUpdate() = runBlocking {
        runBaseline()
        // 先在新點所在網格查一次，讓快取停在舊資料
        val before = repo.querySurrounding(24.3, 121.75, excludeHighway = false)
        assertTrue(before.none { it.address == "國道九號測試新增點" })

        nowMs += 10_000
        val http = FakeHttp()
            .onJson(metaA, metaJson("2026-12-04 15:06:17", csvA))
            .onBytes(csvA, seedA)
            .onJson(metaB, metaJson("2026-12-10 08:00:00", zipB))
            .onBytes(zipB, variantZip13940(extraRow = true))
        val result = updater(http).checkAndUpdate()
        assertTrue(result.wroteData)

        val after = repo.querySurrounding(24.3, 121.75, excludeHighway = false)
        val added = after.single { it.address == "國道九號測試新增點" }
        assertTrue("validIds 涵蓋新點，供 retainOnly 使用", added.id in result.validIds!!)
        assertEquals(result.totalCount, result.validIds!!.size)
    }

    @Test
    fun unchangedUnchanged_doesNotWrite_onlyUpdatesLastCheckedAt() = runBlocking {
        runBaseline()
        val before = db.speedCameraDao().getAll().map { it.id }.toSet()
        val importedA = repo.getMeta(CameraSource.NPA_7320)!!.importedAt
        val importedB = repo.getMeta(CameraSource.NPA_HWY_13940)!!.importedAt

        nowMs = 9_000_000L
        val http = baselineHttp()
        val result = updater(http).checkAndUpdate()

        assertTrue(result.outcomes.all { it is SourceUpdateOutcome.Unchanged })
        assertFalse(result.wroteData)
        assertNull(result.diff)
        assertEquals(1930, result.totalCount)
        assertEquals("modifiedDate 相同時不下載檔案", 0, http.countRequests { it.startsWith("https://opdadm") || it.contains("tgos") })
        assertEquals(before, db.speedCameraDao().getAll().map { it.id }.toSet())
        assertEquals(importedA, repo.getMeta(CameraSource.NPA_7320)!!.importedAt)
        assertEquals(importedB, repo.getMeta(CameraSource.NPA_HWY_13940)!!.importedAt)
        assertEquals(9_000_000L, repo.getMeta(CameraSource.NPA_7320)!!.lastCheckedAt)
        assertEquals(9_000_000L, repo.getMeta(CameraSource.NPA_HWY_13940)!!.lastCheckedAt)
    }

    @Test
    fun failedFailed_doesNotWriteAnything() = runBlocking {
        runBaseline()
        val before = db.speedCameraDao().getAll().map { it.id }.toSet()
        val metasBefore = repo.getMetas()

        nowMs = 9_000_000L
        val http = FakeHttp()
        failAll(http, metaA, metaB, CameraRepository.DEFAULT_CSV_URL)
        val result = updater(http).checkAndUpdate()

        assertTrue(result.allFailed)
        assertFalse(result.isPartial)
        assertFalse(result.wroteData)
        assertEquals(1930, result.totalCount)
        assertEquals(before, db.speedCameraDao().getAll().map { it.id }.toSet())
        assertEquals("失敗不更新 lastCheckedAt，下次仍會重試", metasBefore, repo.getMetas())
        assertTrue((result.outcomes[1] as SourceUpdateOutcome.Failed).message.contains("13940"))
    }

    @Test
    fun guardThresholdsPerSource_failingSourceIsTreatedAsFailed() = runBlocking {
        runBaseline()
        val before = db.speedCameraDao().getAll().map { it.id }.toSet()

        // 7320 只剩 50 筆（< 1,000）；13940 剩 120 筆（≥ 100 但 < 上次 176 筆的 70%）
        val http = FakeHttp()
            .onJson(metaA, metaJson("2026-12-11 00:00:00", csvA))
            .onBytes(csvA, truncated7320(keepRows = 50))
            .onJson(metaB, metaJson("2026-12-11 00:00:00", zipB))
            .onBytes(zipB, variantZip13940(keepRows = 120))
        val result = updater(http).checkAndUpdate()

        val a = result.outcomes[0] as SourceUpdateOutcome.Failed
        val b = result.outcomes[1] as SourceUpdateOutcome.Failed
        assertTrue(a.message, a.message.contains("過少"))
        assertTrue(b.message, b.message.contains("70%"))
        assertFalse(result.wroteData)
        assertEquals(before, db.speedCameraDao().getAll().map { it.id }.toSet())

        // 13940 首次匯入（無 meta）時只看最低 100 筆
        val freshDb = Room.inMemoryDatabaseBuilder(context, MotoNavDatabase::class.java).allowMainThreadQueries().build()
        try {
            val r2 = CameraRepository(context, freshDb.speedCameraDao(), freshDb.datasetMetaDao())
            val tooFew = FakeHttp()
                .onJson(metaB, metaJson("x", zipB))
                .onBytes(zipB, variantZip13940(keepRows = 99))
            failAll(tooFew, metaA, CameraRepository.DEFAULT_CSV_URL)
            val res = CameraDataUpdater(r2, tooFew.client).checkAndUpdate()
            assertTrue((res.outcomes[1] as SourceUpdateOutcome.Failed).message.contains("過少"))
        } finally {
            freshDb.close()
        }
    }

    @Test
    fun overlapReturnsAfterRestart_whenHighwayUnchanged() = runBlocking {
        verifyHiddenHighwayReturns(highwayFails = false)
    }

    @Test
    fun overlapReturnsAfterRestart_whenHighwayFails() = runBlocking {
        verifyHiddenHighwayReturns(highwayFails = true)
    }

    private suspend fun verifyHiddenHighwayReturns(highwayFails: Boolean) {
        val name = "snapshot-restart.db"
        openFileDatabase(name)
        runBaseline()
        val oldMeta = repo.getMeta(CameraSource.NPA_HWY_13940)
        val (replacementCsv, hidden) = removeOneOverlap()
        assertTrue(repo.getCamera(hidden.id) == null)

        openFileDatabase(name)
        val http = baselineHttp().onJson(metaA, metaJson("2026-12-10", csvA)).onBytes(csvA, replacementCsv)
        if (highwayFails) http.onFail(metaB)
        val result = updater(http).checkAndUpdate()
        assertTrue(result.wroteData)
        assertTrue(if (highwayFails) result.outcomes[1] is SourceUpdateOutcome.Failed
            else result.outcomes[1] is SourceUpdateOutcome.Unchanged)
        assertEquals(0, http.countRequests { "tgos.tw" in it })
        assertEquals(hidden, repo.getCamera(hidden.id))
        assertEquals(oldMeta?.contentSha256, repo.getMeta(CameraSource.NPA_HWY_13940)?.contentSha256)

        openFileDatabase(name)
        assertEquals(hidden, repo.getCamera(hidden.id))
        assertEquals(176, db.speedCameraDao().getSnapshot(CameraSource.NPA_HWY_13940.name).size)
    }

    @Test
    fun migratedV2WithoutSnapshot_fetchesDespiteEqualDateAndHashAndRestoresHiddenPoints() = runBlocking {
        val name = "snapshot-v2.db"
        openFileDatabase(name)
        runBaseline()
        val (replacementCsv, hidden) = removeOneOverlap()
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("DROP TABLE speed_camera_snapshot")
        sqlite.version = 2

        openFileDatabase(name)
        assertEquals(1930, repo.countAll())
        assertTrue(repo.getCompleteSourceMetas().isEmpty())
        val http = baselineHttp()
        // 舊版只存下 13940 的合併結果，即使伺服器回傳相同的日期與內容仍需補抓。
        val restored = updater(http).checkAndUpdate()
        assertTrue(restored.outcomes.all { it is SourceUpdateOutcome.Fresh })
        assertEquals(1, http.countRequests { "tgos.tw" in it })
        assertEquals(176, db.speedCameraDao().getSnapshot(CameraSource.NPA_HWY_13940.name).size)

        val failed = baselineHttp().onJson(metaA, metaJson("2026-12-10", csvA))
            .onBytes(csvA, replacementCsv).onFail(metaB)
        assertTrue(updater(failed).checkAndUpdate().isPartial)
        assertEquals(hidden, repo.getCamera(hidden.id))
    }

    private fun openFileDatabase(name: String) {
        db.close()
        db = Room.databaseBuilder(context, MotoNavDatabase::class.java, name)
            .addMigrations(*MotoNavDatabase.ALL_MIGRATIONS)
            .build()
        repo = CameraRepository(context, db.speedCameraDao(), db.datasetMetaDao())
    }

    private suspend fun removeOneOverlap(): Pair<ByteArray, SpeedCamera> {
        val national = repo.getBySource(CameraSource.NPA_7320)
        val visibleHighway = repo.getBySource(CameraSource.NPA_HWY_13940).map { it.id }.toSet()
        val highways = db.speedCameraDao().getSnapshot(CameraSource.NPA_HWY_13940.name)
        val hidden = highways.first { it.camera.id !in visibleHighway }.camera.toModel()
        val overlapping = national.filter { row ->
            row.speedLimitKmh == hidden.speedLimitKmh && CameraMerger.isDirectionCompatible(row, hidden) &&
                CameraMerger.distanceMeters(row.lat, row.lng, hidden.lat, hidden.lng) <= CameraMerger.DUPLICATE_RADIUS_M
        }
        assertTrue(overlapping.isNotEmpty())
        val coordinates = overlapping.map { it.lat to it.lng }.toSet()
        val remaining = seedLines().filterNot { line ->
            val cols = line.split(',')
            val lat = cols.getOrNull(6)?.trim()?.toDoubleOrNull()
            val lng = cols.getOrNull(5)?.trim()?.toDoubleOrNull()
            lat != null && lng != null && (lat to lng) in coordinates
        }
        assertTrue(remaining.size < seedLines().size)
        return (remaining.joinToString("\n") + "\n").toByteArray() to hidden
    }

    @Test
    fun workerDueCheck_coversMissingSourceAndOldestCheck() = runBlocking {
        val day = 24L * 3600 * 1000
        assertTrue("從未匯入", CameraDataUpdateWorker.isDue(emptyMap(), 0))
        runBaseline()
        val metas = repo.getMetas()
        assertFalse(CameraDataUpdateWorker.isDue(metas, nowMs + 29 * day))
        assertTrue(CameraDataUpdateWorker.isDue(metas, nowMs + 30 * day))
        assertTrue("只有 7320、缺 13940 也要檢查", CameraDataUpdateWorker.isDue(metas - CameraSource.NPA_HWY_13940, nowMs))
    }

    // ---- 測試資料 ----

    private fun seedCsvFile(): File = listOf(
        File("src/main/assets/speed_cameras_npa_7320.csv"),
        File("core/data/src/main/assets/speed_cameras_npa_7320.csv"),
    ).first { it.exists() }

    private fun seedLines(): List<String> = seedA.toString(Charsets.UTF_8).trimEnd('\n', '\r').lines()

    /** 刪掉最後 N 列；並把第一筆資料列的速限改掉（算一筆異動） */
    private fun variant7320(dropLast: Int, changeFirstLimitTo: Int): ByteArray {
        val lines = seedLines().toMutableList()
        repeat(dropLast) { lines.removeAt(lines.lastIndex) }
        val firstData = lines.indexOfFirst { it.split(',').getOrNull(5)?.trim()?.toDoubleOrNull() != null }
        val cols = lines[firstData].split(',').toMutableList()
        cols[8] = changeFirstLimitTo.toString()
        lines[firstData] = cols.joinToString(",")
        return (lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8)
    }

    private fun truncated7320(keepRows: Int): ByteArray =
        (seedLines().take(2 + keepRows).joinToString("\n") + "\n").toByteArray(Charsets.UTF_8)

    private fun csv13940Lines(): List<String> {
        val csv = SafeZipReader().extractCsv(zipBytesB).bytes.toString(Charsets.UTF_8)
        return csv.trimEnd('\n', '\r').lines()
    }

    private fun variantZip13940(extraRow: Boolean = false, keepRows: Int? = null): ByteArray {
        var lines = csv13940Lines()
        if (keepRows != null) lines = lines.take(1 + keepRows)
        if (extraRow) {
            lines = lines + "999,雷達,,,,國道九號測試新增點,超速,24.3,121.75,北往南,70,國道公路警九隊,"
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("115-12-10.csv"))
            zip.write((lines.joinToString("\r\n") + "\r\n").toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return out.toByteArray()
    }
}
