package com.motonav.app.core.data.ridelog

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.RideKind
import com.motonav.app.core.model.RideLogMode
import com.motonav.app.core.model.RideLogRetention
import com.motonav.app.core.model.RideRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZoneId

private val Context.rideLogPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "motonav_ride_log_prefs",
)

/**
 * v1.8.0：每日騎乘紀錄倉儲。
 * - 開關存在 DataStore，預設關閉。
 * - 紀錄存在 App 私有目錄的 JSON 檔（只在手機本機，不上傳；App 已設 allowBackup=false）。
 * - 每次讀取與寫入都套用 [RideLogRetention]，只保留最近 30 天。
 */
class RideLogRepository(
    private val dataStore: DataStore<Preferences>,
    private val file: File,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
) {
    constructor(context: Context) : this(
        dataStore = context.applicationContext.rideLogPrefsDataStore,
        file = File(context.applicationContext.filesDir, "ride_log/records.json"),
    )

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val _records = MutableStateFlow<List<RideRecord>>(emptyList())

    /** 依開始時間新到舊排序 */
    val records: StateFlow<List<RideRecord>> = _records.asStateFlow()

    val enabled: Flow<Boolean> = dataStore.data.map { it[KEY_ENABLED] ?: false }

    val mode: Flow<RideLogMode> = dataStore.data.map { prefs ->
        RideLogMode.entries.firstOrNull { it.name == prefs[KEY_MODE] } ?: RideLogMode.TRIP
    }

    suspend fun setMode(mode: RideLogMode) {
        dataStore.edit { it[KEY_MODE] = mode.name }
    }

    suspend fun setEnabled(value: Boolean) {
        dataStore.edit { it[KEY_ENABLED] = value }
    }

    /** 讀檔並清除超過 30 天的紀錄 */
    suspend fun load(): List<RideRecord> = mutex.withLock {
        val pruned = prune(readFile())
        writeAndPublish(pruned)
    }

    suspend fun add(record: RideRecord): List<RideRecord> = mutex.withLock {
        val updated = prune(readFile().filterNot { it.id == record.id } + record)
        writeAndPublish(updated)
    }

    suspend fun delete(id: String): List<RideRecord> = mutex.withLock {
        val updated = prune(readFile().filterNot { it.id == id })
        writeAndPublish(updated)
    }

    suspend fun deleteAll(): List<RideRecord> = mutex.withLock {
        writeAndPublish(emptyList())
    }

    private fun prune(list: List<RideRecord>): List<RideRecord> =
        RideLogRetention.prune(list, nowProvider(), zoneProvider()).sortedByDescending { it.startMs }

    private suspend fun readFile(): List<RideRecord> = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext emptyList()
        val contents = file.readText(Charsets.UTF_8)
        runCatching {
            json.decodeFromString<StoredRideLog>(contents).records.map { it.toModel() }
        }.getOrDefault(emptyList())
    }

    private suspend fun writeAndPublish(list: List<RideRecord>): List<RideRecord> = withContext(Dispatchers.IO) {
        val target = file.toPath()
        val tmp = target.resolveSibling(file.name + ".tmp")
        Files.deleteIfExists(tmp)
        ensureActive()
        if (list.isEmpty()) {
            Files.deleteIfExists(target)
        } else {
            target.parent?.let { Files.createDirectories(it) }
            val data = json.encodeToString(StoredRideLog.serializer(), StoredRideLog(records = list.map { StoredRide.from(it) }))
            try {
                Files.write(tmp, data.toByteArray(Charsets.UTF_8))
                ensureActive()
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }
        _records.value = list
        list
    }

    @Serializable
    private data class StoredRideLog(val version: Int = 1, val records: List<StoredRide>)

    @Serializable
    private data class StoredRide(
        val id: String,
        val kind: String,
        val startMs: Long,
        val endMs: Long,
        val distanceM: Double,
        val maxSpeedKmh: Float,
        /** 交錯儲存 [lat0, lng0, lat1, lng1, ...]，縮小檔案 */
        val track: List<Double>,
    ) {
        fun toModel(): RideRecord = RideRecord(
            id = id,
            kind = RideKind.entries.firstOrNull { it.name == kind } ?: RideKind.CRUISE,
            startMs = startMs,
            endMs = endMs,
            distanceM = distanceM,
            maxSpeedKmh = maxSpeedKmh,
            track = track.chunked(2).filter { it.size == 2 }.map { GeoPoint(it[0], it[1]) },
        )

        companion object {
            fun from(r: RideRecord) = StoredRide(
                id = r.id,
                kind = r.kind.name,
                startMs = r.startMs,
                endMs = r.endMs,
                distanceM = r.distanceM,
                maxSpeedKmh = r.maxSpeedKmh,
                track = r.track.flatMap { listOf(it.lat, it.lng) },
            )
        }
    }

    companion object {
        private val KEY_MODE = stringPreferencesKey("ride_log_mode")
        private val KEY_ENABLED = booleanPreferencesKey("ride_log_enabled")
    }
}
