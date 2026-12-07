package com.motonav.app.core.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.DatasetMeta
import com.motonav.app.core.model.DirectionConfidence
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.FavoritePlace
import com.motonav.app.core.model.FavoritePlaceType
import com.motonav.app.core.model.SpeedCamera
import kotlinx.coroutines.flow.Flow

/**
 * 測速照相點資料表。
 * 嚴格遵守 M0 實測建議：不以 (lat, lng) 為 Unique Key（原資料已有 6 組同座標不同方向點位），
 * 以自增 id 為主鍵並建立 (gridLat, gridLng) 複合索引加速周圍 9 格查詢。
 */
@Entity(
    tableName = "speed_camera",
    indices = [
        Index(value = ["gridLat", "gridLng"]),
        Index(value = ["isHighway"]),
        Index(value = ["source"]),
    ],
)
data class SpeedCameraEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val lat: Double,
    val lng: Double,
    val gridLat: Int,
    val gridLng: Int,
    val directionMode: String,
    val primaryBearing: Float?,
    val secondaryBearing: Float?,
    val dirConfidence: Int,
    val speedLimitKmh: Int,
    val isHighway: Boolean,
    val isSectionSpeed: Boolean,
    val isRedLightCombo: Boolean,
    val city: String,
    val district: String,
    val address: String,
    val deptName: String,
    val branchName: String,
    val rawDirection: String,
    /** v1.6.0：CameraSource.name；v1 → v2 Migration 既有列預設 'NPA_7320' */
    val source: String = CameraSource.NPA_7320.name,
) {
    fun toModel(): SpeedCamera = SpeedCamera(
        id = id,
        lat = lat,
        lng = lng,
        gridLat = gridLat,
        gridLng = gridLng,
        directionMode = runCatching { DirectionMode.valueOf(directionMode) }.getOrDefault(DirectionMode.ALL),
        primaryBearing = primaryBearing,
        secondaryBearing = secondaryBearing,
        dirConfidence = DirectionConfidence.fromLevel(dirConfidence),
        speedLimitKmh = speedLimitKmh,
        isHighway = isHighway,
        isSectionSpeed = isSectionSpeed,
        isRedLightCombo = isRedLightCombo,
        city = city,
        district = district,
        address = address,
        deptName = deptName,
        branchName = branchName,
        rawDirection = rawDirection,
        source = CameraSource.fromName(source),
    )

    companion object {
        /** v1.6.0：沿用模型上的穩定 ID（非 0 時 Room autoGenerate 主鍵會直接採用） */
        fun fromModel(model: SpeedCamera): SpeedCameraEntity = SpeedCameraEntity(
            id = model.id,
            lat = model.lat,
            lng = model.lng,
            gridLat = model.gridLat,
            gridLng = model.gridLng,
            directionMode = model.directionMode.name,
            primaryBearing = model.primaryBearing,
            secondaryBearing = model.secondaryBearing,
            dirConfidence = model.dirConfidence.level,
            speedLimitKmh = model.speedLimitKmh,
            isHighway = model.isHighway,
            isSectionSpeed = model.isSectionSpeed,
            isRedLightCombo = model.isRedLightCombo,
            city = model.city,
            district = model.district,
            address = model.address,
            deptName = model.deptName,
            branchName = model.branchName,
            rawDirection = model.rawDirection,
            source = model.source.name,
        )
    }
}

/** 來源原始點位（包含被跨來源去重隱藏的點），與該來源版本在同一交易更新。 */
@Entity(tableName = "speed_camera_snapshot", primaryKeys = ["id"], indices = [Index(value = ["source"])])
data class SpeedCameraSnapshotEntity(
    @Embedded val camera: SpeedCameraEntity,
    val isComplete: Boolean,
)

@Entity(tableName = "favorite_place")
data class FavoritePlaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String,
    val label: String,
    val address: String?,
    val lat: Double,
    val lng: Double,
    val placeId: String?,
    val sortOrder: Int,
    val lastUsedAt: Long,
    /** 名稱來源：USER＝使用者手動輸入；AUTO＝系統預設名稱（家、公司、已儲存地點）或非 Google 地點。 */
    val labelSource: String = LABEL_SOURCE_AUTO,
) {
    fun toModel(): FavoritePlace = FavoritePlace(
        id = id,
        type = runCatching { FavoritePlaceType.valueOf(type) }.getOrDefault(FavoritePlaceType.CUSTOM),
        label = label,
        address = address,
        lat = lat,
        lng = lng,
        placeId = placeId,
        sortOrder = sortOrder,
        lastUsedAt = lastUsedAt,
        labelFromUser = labelSource == LABEL_SOURCE_USER,
    )

    companion object {
        const val LABEL_SOURCE_AUTO = "AUTO"
        const val LABEL_SOURCE_USER = "USER"

        fun fromModel(model: FavoritePlace): FavoritePlaceEntity = FavoritePlaceEntity(
            id = model.id,
            type = model.type.name,
            label = model.label,
            address = model.address,
            lat = model.lat,
            lng = model.lng,
            placeId = model.placeId,
            sortOrder = model.sortOrder,
            lastUsedAt = model.lastUsedAt,
            labelSource = if (model.labelFromUser) LABEL_SOURCE_USER else LABEL_SOURCE_AUTO,
        )
    }
}

@Entity(tableName = "dataset_meta")
data class DatasetMetaEntity(
    @PrimaryKey val datasetKey: String,
    val sourceUrl: String,
    val remoteModifiedDate: String?,
    val contentSha256: String,
    val rowCount: Int,
    val parserVersion: Int,
    val importedAt: Long,
    val lastCheckedAt: Long,
) {
    fun toModel(): DatasetMeta = DatasetMeta(
        datasetKey = datasetKey,
        sourceUrl = sourceUrl,
        remoteModifiedDate = remoteModifiedDate,
        contentSha256 = contentSha256,
        rowCount = rowCount,
        parserVersion = parserVersion,
        importedAt = importedAt,
        lastCheckedAt = lastCheckedAt,
    )

    companion object {
        fun fromModel(model: DatasetMeta): DatasetMetaEntity = DatasetMetaEntity(
            datasetKey = model.datasetKey,
            sourceUrl = model.sourceUrl,
            remoteModifiedDate = model.remoteModifiedDate,
            contentSha256 = model.contentSha256,
            rowCount = model.rowCount,
            parserVersion = model.parserVersion,
            importedAt = model.importedAt,
            lastCheckedAt = model.lastCheckedAt,
        )
    }
}

data class CameraCountSummary(
    val total: Int,
    val highway: Int,
    val sectionSpeed: Int,
    val redLightCombo: Int,
    val singleDir: Int,
    val biAxisDir: Int,
    val allDir: Int,
)

@Dao
interface SpeedCameraDao {
    @Query(
        """
        SELECT * FROM speed_camera
        WHERE gridLat BETWEEN :gy - 1 AND :gy + 1
          AND gridLng BETWEEN :gx - 1 AND :gx + 1
        """
    )
    suspend fun around(gy: Int, gx: Int): List<SpeedCameraEntity>

    @Query(
        """
        SELECT * FROM speed_camera
        WHERE lat BETWEEN :south AND :north
          AND lng BETWEEN :west AND :east
          AND (:excludeHighway = 0 OR isHighway = 0)
        ORDER BY ((lat - :centerLat) * (lat - :centerLat) + (lng - :centerLng) * (lng - :centerLng)) ASC
        LIMIT :limit
        """
    )
    suspend fun inBox(
        south: Double,
        north: Double,
        west: Double,
        east: Double,
        centerLat: Double,
        centerLng: Double,
        excludeHighway: Boolean = true,
        limit: Int = 30,
    ): List<SpeedCameraEntity>

    @Query("SELECT COUNT(*) FROM speed_camera")
    suspend fun countAll(): Int

    @Query("SELECT * FROM speed_camera")
    suspend fun getAll(): List<SpeedCameraEntity>

    @Query("SELECT * FROM speed_camera WHERE id = :id")
    suspend fun getById(id: Long): SpeedCameraEntity?

    @Query("SELECT * FROM speed_camera WHERE source = :source")
    suspend fun getBySource(source: String): List<SpeedCameraEntity>

    @Query(
        """
        SELECT
            COUNT(*) AS total,
            COALESCE(SUM(CASE WHEN isHighway = 1 THEN 1 ELSE 0 END), 0) AS highway,
            COALESCE(SUM(CASE WHEN isSectionSpeed = 1 THEN 1 ELSE 0 END), 0) AS sectionSpeed,
            COALESCE(SUM(CASE WHEN isRedLightCombo = 1 THEN 1 ELSE 0 END), 0) AS redLightCombo,
            COALESCE(SUM(CASE WHEN directionMode = 'SINGLE' THEN 1 ELSE 0 END), 0) AS singleDir,
            COALESCE(SUM(CASE WHEN directionMode = 'BI_AXIS' THEN 1 ELSE 0 END), 0) AS biAxisDir,
            COALESCE(SUM(CASE WHEN directionMode = 'ALL' THEN 1 ELSE 0 END), 0) AS allDir
        FROM speed_camera
        """
    )
    suspend fun countSummary(): CameraCountSummary

    @Query("DELETE FROM speed_camera")
    suspend fun deleteAll()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<SpeedCameraEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMeta(meta: DatasetMetaEntity)

    @Transaction
    suspend fun replaceAll(rows: List<SpeedCameraEntity>) {
        deleteAll()
        insertAll(rows)
    }

    @Transaction
    suspend fun replaceAllWithMeta(rows: List<SpeedCameraEntity>, meta: DatasetMetaEntity) {
        deleteAll()
        insertAll(rows)
        upsertMeta(meta)
    }

    @Query("SELECT DISTINCT source FROM speed_camera_snapshot WHERE isComplete = 1")
    suspend fun snapshotSources(): List<String>

    @Query("SELECT * FROM speed_camera_snapshot WHERE source = :source")
    suspend fun getSnapshot(source: String): List<SpeedCameraSnapshotEntity>

    @Query("DELETE FROM speed_camera_snapshot WHERE source = :source")
    suspend fun deleteSnapshot(source: String)

    @Insert
    suspend fun insertSnapshot(rows: List<SpeedCameraSnapshotEntity>)

    /** 同一交易提交各來源快照、版本與供查詢的合併清單。 */
    @Transaction
    suspend fun replaceAllWithMetas(
        rows: List<SpeedCameraEntity>,
        metas: List<DatasetMetaEntity>,
        snapshots: Map<CameraSource, List<SpeedCameraSnapshotEntity>> = emptyMap(),
    ) {
        for ((source, snapshot) in snapshots) {
            deleteSnapshot(source.name)
            insertSnapshot(snapshot)
        }
        for (meta in metas) {
            upsertMeta(meta)
        }
        deleteAll()
        insertAll(rows)
    }
}

@Dao
interface FavoritePlaceDao {
    @Query("SELECT * FROM favorite_place ORDER BY sortOrder ASC, lastUsedAt DESC")
    fun observeAll(): Flow<List<FavoritePlaceEntity>>

    @Query("SELECT * FROM favorite_place ORDER BY sortOrder ASC, lastUsedAt DESC")
    suspend fun getAll(): List<FavoritePlaceEntity>

    @Query("SELECT COUNT(*) FROM favorite_place")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(place: FavoritePlaceEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(places: List<FavoritePlaceEntity>)

    @Query("UPDATE favorite_place SET lastUsedAt = :timestampMs WHERE id = :id")
    suspend fun markUsed(id: Long, timestampMs: Long)

    @Query("DELETE FROM favorite_place WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface DatasetMetaDao {
    @Query("SELECT * FROM dataset_meta WHERE datasetKey = :key LIMIT 1")
    suspend fun getByKey(key: String): DatasetMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(meta: DatasetMetaEntity)

    @Query("UPDATE dataset_meta SET lastCheckedAt = :checkedAt WHERE datasetKey = :key")
    suspend fun updateLastCheckedAt(key: String, checkedAt: Long)
}

@Database(
    entities = [
        SpeedCameraEntity::class,
        SpeedCameraSnapshotEntity::class,
        FavoritePlaceEntity::class,
        DatasetMetaEntity::class,
    ],
    version = 5,
    exportSchema = false,
)
abstract class MotoNavDatabase : RoomDatabase() {
    abstract fun speedCameraDao(): SpeedCameraDao
    abstract fun favoritePlaceDao(): FavoritePlaceDao
    abstract fun datasetMetaDao(): DatasetMetaDao

    companion object {
        const val DB_NAME = "motonav.db"

        /** v1.6.0：speed_camera 新增 source 欄（既有列一律為警政署 7320），不可用 destructive migration */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE speed_camera ADD COLUMN source TEXT NOT NULL DEFAULT 'NPA_7320'")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_speed_camera_source ON speed_camera(source)")
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE speed_camera_snapshot (
                        id INTEGER NOT NULL PRIMARY KEY,
                        lat REAL NOT NULL,
                        lng REAL NOT NULL,
                        gridLat INTEGER NOT NULL,
                        gridLng INTEGER NOT NULL,
                        directionMode TEXT NOT NULL,
                        primaryBearing REAL,
                        secondaryBearing REAL,
                        dirConfidence INTEGER NOT NULL,
                        speedLimitKmh INTEGER NOT NULL,
                        isHighway INTEGER NOT NULL,
                        isSectionSpeed INTEGER NOT NULL,
                        isRedLightCombo INTEGER NOT NULL,
                        city TEXT NOT NULL,
                        district TEXT NOT NULL,
                        address TEXT NOT NULL,
                        deptName TEXT NOT NULL,
                        branchName TEXT NOT NULL,
                        rawDirection TEXT NOT NULL,
                        source TEXT NOT NULL,
                        isComplete INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX index_speed_camera_snapshot_source ON speed_camera_snapshot(source)")
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.query("PRAGMA secure_delete = ON").use { it.moveToFirst() }
                // 舊版未區分使用者命名與 Google 回傳名稱，僅能確定兩個固定槽位與無 placeId 的手動地點。
                db.execSQL(
                    """
                    UPDATE favorite_place
                    SET label = CASE type
                        WHEN 'HOME' THEN '家'
                        WHEN 'WORK' THEN '公司'
                        ELSE '已儲存地點'
                    END, address = NULL, lat = 0, lng = 0
                    WHERE placeId IS NOT NULL AND TRIM(placeId) <> ''
                    """.trimIndent(),
                )
            }
        }

        /**
         * v1.7.3：favorite_place 新增 labelSource（名稱來源）。
         * v1.7.2 以前「家／公司」快捷欄會把 Google 地名組成「家 · 地名」寫入；Google 地點一律清掉
         * 自動產生的名稱、地址與座標，只保留 placeId、排序與使用者自訂名稱。
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.query("PRAGMA secure_delete = ON").use { it.moveToFirst() }
                val hasLabelSource = db.query("PRAGMA table_info(favorite_place)").use { c ->
                    val nameIndex = c.getColumnIndex("name")
                    generateSequence { if (c.moveToNext()) c.getString(nameIndex) else null }.any { it == "labelSource" }
                }
                if (!hasLabelSource) {
                    db.execSQL("ALTER TABLE favorite_place ADD COLUMN labelSource TEXT NOT NULL DEFAULT 'AUTO'")
                }
                db.execSQL(
                    """
                    UPDATE favorite_place
                    SET label = CASE type
                        WHEN 'HOME' THEN '家'
                        WHEN 'WORK' THEN '公司'
                        ELSE '已儲存地點'
                    END
                    WHERE placeId IS NOT NULL AND TRIM(placeId) <> ''
                      AND (TRIM(label) = '' OR label LIKE '家 · %' OR label LIKE '公司 · %')
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    UPDATE favorite_place SET address = NULL, lat = 0, lng = 0
                    WHERE placeId IS NOT NULL AND TRIM(placeId) <> ''
                    """.trimIndent(),
                )
                // v1.6.0 起其他名稱已統一成預設名稱，剩下的只可能來自使用者在編輯對話框輸入
                db.execSQL(
                    """
                    UPDATE favorite_place SET labelSource = 'USER'
                    WHERE placeId IS NOT NULL AND TRIM(placeId) <> ''
                      AND label NOT IN ('家', '公司', '已儲存地點')
                    """.trimIndent(),
                )
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)

        fun create(context: Context): MotoNavDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                MotoNavDatabase::class.java,
                DB_NAME,
            ).addMigrations(*ALL_MIGRATIONS).build()
    }
}
