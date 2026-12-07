package com.motonav.app.core.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.motonav.app.core.data.places.FavoriteRepository
import com.motonav.app.core.data.speedcam.CameraMerger
import com.motonav.app.core.data.speedcam.CameraRepository
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.FavoritePlaceType
import com.motonav.app.core.model.GeoPoint
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v1.6.0 T1：Room v1 → v2 Migration（speed_camera 新增 source 欄）。
 * 以手寫 SQLite 建立與 v1.5.1 完全相同的 v1 Schema（取自 Room 產生碼），再用正式 Migration 開啟，
 * 讓 Room 自行做 Schema 驗證：欄位或索引不符會直接拋例外。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MotoNavDatabaseMigrationTest {

    private lateinit var context: Context
    private val dbName = "migration-test.db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun migrateV1Offline_keepsDownloadedPointsAndAssignsStableIds() = runBlocking {
        createV1Database(rows = 3)

        val db = Room.databaseBuilder(context, MotoNavDatabase::class.java, dbName)
            .addMigrations(*MotoNavDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.speedCameraDao()
            assertEquals("Migration 後筆數不變", 3, dao.countAll())
            val all = dao.getAll()
            assertTrue(all.all { it.source == "NPA_7320" })
            assertTrue(all.all { it.toModel().source == CameraSource.NPA_7320 })
            assertEquals(3, dao.getBySource("NPA_7320").size)
            assertEquals(0, dao.getBySource("NPA_HWY_13940").size)
            assertEquals(listOf(1L, 2L, 3L), all.map { it.id }.sorted())

            val meta = db.datasetMetaDao().getByKey("speed_camera_npa_7320")
            assertEquals(3, meta?.rowCount)

            val repo = CameraRepository(context, dao, db.datasetMetaDao())
            assertTrue(repo.ensureSeeded().reimported)
            val migrated = dao.getAll().map { it.toModel() }.associateBy { it.address }
            assertEquals(all.map { it.address }.toSet(), migrated.keys)
            for (legacy in all.map { it.toModel() }) {
                val stableId = CameraMerger.stableId(legacy)
                assertEquals(legacy.copy(id = stableId), migrated[legacy.address])
            }
            assertEquals(meta?.contentSha256, repo.getMeta()?.contentSha256)
            assertEquals(meta?.remoteModifiedDate, repo.getMeta()?.remoteModifiedDate)
            assertTrue(repo.getCompleteSources().isEmpty())
            assertTrue(!repo.ensureSeeded().reimported)

            // source 索引存在
            db.openHelper.readableDatabase.query(
                "SELECT name FROM sqlite_master WHERE type='index' AND name='index_speed_camera_source'",
            ).use { cursor -> assertEquals(1, cursor.count) }
        } finally {
            db.close()
        }
    }

    @Test
    fun migrateFavoriteContent_retainsGoogleIdAndIndependentManualData() = runBlocking {
        createV1Database(rows = 1)
        SQLiteDatabase.openDatabase(context.getDatabasePath(dbName).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.execSQL("INSERT INTO favorite_place VALUES (1, 'RECENT', 'Google 原名稱', 'Google 原地址', 25.5, 121.5, 'example-id', 100, 70)")
            raw.execSQL("INSERT INTO favorite_place VALUES (2, 'CUSTOM', '手填名稱', '手填地址', 24.5, 121.0, NULL, 2, 31)")
        }
        val db = Room.databaseBuilder(context, MotoNavDatabase::class.java, dbName)
            .addMigrations(*MotoNavDatabase.ALL_MIGRATIONS)
            .build()
        try {
            val rows = db.favoritePlaceDao().getAll().associateBy { it.id }
            val recent = rows.getValue(1L)
            assertEquals("example-id", recent.placeId)
            assertEquals("已儲存地點", recent.label)
            assertEquals(null, recent.address)
            assertEquals(0.0, recent.lat, 0.0)
            assertEquals(0.0, recent.lng, 0.0)
            val manual = rows.getValue(2L)
            assertEquals("手填名稱", manual.label)
            assertEquals("手填地址", manual.address)
            assertEquals(24.5, manual.lat, 0.0)
        } finally { db.close() }
    }

    @Test
    fun migrate4To5_clearsGoogleNamesKeepsPlaceIdOrderAndUserLabels() = runBlocking {
        createV4Database()
        SQLiteDatabase.openDatabase(context.getDatabasePath(dbName).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.execSQL("INSERT INTO favorite_place VALUES (1, 'HOME', '家 · 台北101', '台北市信義區信義路五段7號', 25.03, 121.56, 'p-home', 0, 10)")
            raw.execSQL("INSERT INTO favorite_place VALUES (2, 'WORK', '公司 · 竹科管理局', '新竹市東區', 24.78, 121.0, 'p-work', 1, 11)")
            raw.execSQL("INSERT INTO favorite_place VALUES (3, 'CUSTOM', '阿嬤家', '某地址', 24.1, 120.6, 'p-custom', 5, 12)")
            raw.execSQL("INSERT INTO favorite_place VALUES (4, 'RECENT', '已儲存地點', NULL, 0, 0, 'p-recent', 100, 13)")
            raw.execSQL("INSERT INTO favorite_place VALUES (5, 'CUSTOM', '手填名稱', '手填地址', 24.5, 121.0, NULL, 2, 14)")
        }
        val db = Room.databaseBuilder(context, MotoNavDatabase::class.java, dbName)
            .addMigrations(*MotoNavDatabase.ALL_MIGRATIONS)
            .build()
        try {
            val rows = db.favoritePlaceDao().getAll().associateBy { it.id }
            val home = rows.getValue(1L)
            assertEquals("家", home.label)
            assertEquals("p-home", home.placeId)
            assertEquals(0, home.sortOrder)
            assertEquals(null, home.address)
            assertEquals(0.0, home.lat, 0.0)
            assertEquals(FavoritePlaceEntity.LABEL_SOURCE_AUTO, home.labelSource)
            assertEquals("公司", rows.getValue(2L).label)
            assertEquals(1, rows.getValue(2L).sortOrder)
            val custom = rows.getValue(3L)
            assertEquals("阿嬤家", custom.label)
            assertEquals(FavoritePlaceEntity.LABEL_SOURCE_USER, custom.labelSource)
            assertEquals(5, custom.sortOrder)
            assertEquals(null, custom.address)
            assertEquals("已儲存地點", rows.getValue(4L).label)
            val manual = rows.getValue(5L)
            assertEquals("手填名稱", manual.label)
            assertEquals("手填地址", manual.address)
            assertEquals(24.5, manual.lat, 0.0)
        } finally { db.close() }
        assertNoGoogleTextInDatabaseFiles(listOf("台北101", "竹科管理局", "信義路五段"))
    }

    @Test
    fun coldStartOffline_googleNamesNeverReachDatabase() = runBlocking {
        val google = Destination("台北101", GeoPoint(25.0339, 121.5645), placeId = "p-101", address = "台北市信義區信義路五段7號")
        val first = Room.databaseBuilder(context, MotoNavDatabase::class.java, dbName)
            .addMigrations(*MotoNavDatabase.ALL_MIGRATIONS)
            .build()
        try {
            val repo = FavoriteRepository(first.favoritePlaceDao())
            repo.saveQuickSlot(FavoritePlaceType.HOME, "家", google)
            repo.saveQuickSlot(FavoritePlaceType.WORK, "公司 · 台北101", google.copy(placeId = "p-101-work"))
            repo.saveQuickSlot(FavoritePlaceType.CUSTOM, google.name, google.copy(placeId = "p-101-custom"))
            repo.recordRecent(google)
        } finally { first.close() }

        // 冷啟動：重新開啟資料庫，不連網、不經過記憶體地名快取
        val second = Room.databaseBuilder(context, MotoNavDatabase::class.java, dbName)
            .addMigrations(*MotoNavDatabase.ALL_MIGRATIONS)
            .build()
        try {
            val rows = FavoriteRepository(second.favoritePlaceDao()).getAll()
            assertEquals(4, rows.size)
            assertEquals(listOf("家", "公司", "已儲存地點", "已儲存地點"), rows.map { it.label })
            rows.forEach { row ->
                assertTrue(row.placeId!!.startsWith("p-101"))
                assertEquals(null, row.address)
                assertEquals(0.0, row.lat, 0.0)
                assertEquals(0.0, row.lng, 0.0)
                assertTrue(!row.toString().contains("台北101") && !row.toString().contains("信義路"))
            }
        } finally { second.close() }
        assertNoGoogleTextInDatabaseFiles(listOf("台北101", "信義路五段"))
    }

    private fun assertNoGoogleTextInDatabaseFiles(needles: List<String>) {
        val base = context.getDatabasePath(dbName)
        listOf(base, java.io.File(base.path + "-wal"), java.io.File(base.path + "-journal"))
            .filter { it.exists() }
            .forEach { file ->
                val bytes = file.readBytes()
                needles.forEach { needle ->
                    val pattern = needle.toByteArray(Charsets.UTF_8)
                    val found = (0..bytes.size - pattern.size).any { i -> pattern.indices.all { bytes[i + it] == pattern[it] } }
                    assertTrue("${file.name} 不應含有 Google 地名「$needle」", !found)
                }
            }
    }

    /** 以 v1 為基礎套用正式 Migration 1→4，建立與 v1.7.2（Room version 4）相同的資料庫。 */
    private fun createV4Database() {
        createV1Database(rows = 1)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        try {
            val db = helper.writableDatabase
            MotoNavDatabase.MIGRATION_1_2.migrate(db)
            MotoNavDatabase.MIGRATION_2_3.migrate(db)
            MotoNavDatabase.MIGRATION_3_4.migrate(db)
            db.execSQL("PRAGMA user_version = 4")
        } finally {
            helper.close()
        }
    }

    @Test
    fun replaceAllWithMetas_writesRowsAndBothMetasInOneTransaction() = runBlocking {
        val db = Room.databaseBuilder(context, MotoNavDatabase::class.java, dbName)
            .addMigrations(*MotoNavDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.speedCameraDao()
            val rows = listOf(
                entity(id = 101L, source = CameraSource.NPA_7320),
                entity(id = 202L, source = CameraSource.NPA_HWY_13940),
            )
            dao.replaceAllWithMetas(
                rows,
                listOf(meta(CameraSource.NPA_7320.key, 1), meta(CameraSource.NPA_HWY_13940.key, 1)),
            )
            assertEquals(listOf(101L, 202L), dao.getAll().map { it.id }.sorted())
            assertEquals(1, dao.getBySource(CameraSource.NPA_HWY_13940.name).size)
            assertEquals(1, db.datasetMetaDao().getByKey(CameraSource.NPA_HWY_13940.key)?.rowCount)
        } finally {
            db.close()
        }
    }

    @Test
    fun transactionFailureRollsBackSnapshotVersionAndVisibleRows() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, MotoNavDatabase::class.java).build()
        try {
            val dao = db.speedCameraDao()
            val source = CameraSource.NPA_7320
            val oldRow = entity(101L, source)
            val oldMeta = meta(source.key, 1)
            val oldSnapshot = SpeedCameraSnapshotEntity(oldRow, isComplete = true)
            dao.replaceAllWithMetas(listOf(oldRow), listOf(oldMeta), mapOf(source to listOf(oldSnapshot)))
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_camera BEFORE INSERT ON speed_camera " +
                    "WHEN new.id = 202 BEGIN SELECT RAISE(ABORT, 'forced rollback'); END",
            )
            val newRow = entity(202L, source)
            val error = runCatching {
                dao.replaceAllWithMetas(
                    listOf(newRow),
                    listOf(oldMeta.copy(contentSha256 = "updated")),
                    mapOf(source to listOf(SpeedCameraSnapshotEntity(newRow, isComplete = true))),
                )
            }.exceptionOrNull()
            assertTrue(error is android.database.sqlite.SQLiteConstraintException)
            assertEquals(listOf(oldRow), dao.getAll())
            assertEquals(listOf(oldSnapshot), dao.getSnapshot(source.name))
            assertEquals(oldMeta, db.datasetMetaDao().getByKey(source.key))
        } finally {
            db.close()
        }
    }

    private fun createV1Database(rows: Int) {
        val file = context.getDatabasePath(dbName)
        file.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            V1_SCHEMA.forEach { raw.execSQL(it) }
            for (i in 1..rows) {
                raw.execSQL(
                    "INSERT INTO speed_camera (lat, lng, gridLat, gridLng, directionMode, primaryBearing, " +
                        "secondaryBearing, dirConfidence, speedLimitKmh, isHighway, isSectionSpeed, isRedLightCombo, " +
                        "city, district, address, deptName, branchName, rawDirection) VALUES " +
                        "(${24.0 + i * 0.01}, 120.9, 2666, 12336, 'SINGLE', 0.0, NULL, 2, 50, 0, 0, 0, " +
                        "'${DemoLocations.CITY}', '${DemoLocations.DISTRICT}', '路段$i', '${DemoLocations.POLICE_DEPT}', '${DemoLocations.POLICE_BRANCH}', '往北')",
                )
            }
            raw.execSQL(
                "INSERT INTO dataset_meta VALUES ('speed_camera_npa_7320', 'https://x', '2026-12-03', 'downloaded-csv-sha', $rows, 2, 0, 0)",
            )
            raw.version = 1
        } finally {
            raw.close()
        }
    }

    private fun entity(id: Long, source: CameraSource) = SpeedCameraEntity(
        id = id,
        lat = 25.0,
        lng = 121.5,
        gridLat = 2777,
        gridLng = 12397,
        directionMode = "ALL",
        primaryBearing = null,
        secondaryBearing = null,
        dirConfidence = 0,
        speedLimitKmh = 100,
        isHighway = true,
        isSectionSpeed = false,
        isRedLightCombo = false,
        city = "",
        district = "",
        address = "國道一號",
        deptName = "",
        branchName = "",
        rawDirection = "北往南",
        source = source.name,
    )

    private fun meta(key: String, rowCount: Int) = DatasetMetaEntity(
        datasetKey = key,
        sourceUrl = "https://x",
        remoteModifiedDate = null,
        contentSha256 = "sha",
        rowCount = rowCount,
        parserVersion = 3,
        importedAt = 0,
        lastCheckedAt = 0,
    )

    private companion object {
        /** v1.5.1（Room version 1）的完整建表語句，取自 KSP 產生的 MotoNavDatabase_Impl */
        val V1_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `speed_camera` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `lat` REAL NOT NULL, `lng` REAL NOT NULL, `gridLat` INTEGER NOT NULL, `gridLng` INTEGER NOT NULL, `directionMode` TEXT NOT NULL, `primaryBearing` REAL, `secondaryBearing` REAL, `dirConfidence` INTEGER NOT NULL, `speedLimitKmh` INTEGER NOT NULL, `isHighway` INTEGER NOT NULL, `isSectionSpeed` INTEGER NOT NULL, `isRedLightCombo` INTEGER NOT NULL, `city` TEXT NOT NULL, `district` TEXT NOT NULL, `address` TEXT NOT NULL, `deptName` TEXT NOT NULL, `branchName` TEXT NOT NULL, `rawDirection` TEXT NOT NULL)",
            "CREATE INDEX IF NOT EXISTS `index_speed_camera_gridLat_gridLng` ON `speed_camera` (`gridLat`, `gridLng`)",
            "CREATE INDEX IF NOT EXISTS `index_speed_camera_isHighway` ON `speed_camera` (`isHighway`)",
            "CREATE TABLE IF NOT EXISTS `favorite_place` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `type` TEXT NOT NULL, `label` TEXT NOT NULL, `address` TEXT, `lat` REAL NOT NULL, `lng` REAL NOT NULL, `placeId` TEXT, `sortOrder` INTEGER NOT NULL, `lastUsedAt` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `dataset_meta` (`datasetKey` TEXT NOT NULL, `sourceUrl` TEXT NOT NULL, `remoteModifiedDate` TEXT, `contentSha256` TEXT NOT NULL, `rowCount` INTEGER NOT NULL, `parserVersion` INTEGER NOT NULL, `importedAt` INTEGER NOT NULL, `lastCheckedAt` INTEGER NOT NULL, PRIMARY KEY(`datasetKey`))",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'dfb5b1159426da08143fe478a20d87bd')",
        )
    }
}
