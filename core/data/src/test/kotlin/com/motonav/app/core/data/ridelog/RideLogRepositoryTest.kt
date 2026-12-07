package com.motonav.app.core.data.ridelog

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.RideKind
import com.motonav.app.core.model.RideLogMode
import com.motonav.app.core.model.RideRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** v1.8.0：騎乘紀錄倉儲：開關預設關閉、存讀、單筆／全部刪除、30 天自動清除 */
class RideLogRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val updated = transform(state.value)
                state.value = updated
                updated
            }
    }

    private val day = 24 * 3_600_000L
    private var now = 1_800_000_000_000L
    private val zone = ZoneId.of("Asia/Taipei")

    private fun repo(store: DataStore<Preferences> = InMemoryPreferencesDataStore(), file: File = File(tmp.root, "ride_log/records.json")) =
        RideLogRepository(store, file, nowProvider = { now }, zoneProvider = { zone })

    private fun ride(id: String, startMs: Long) = RideRecord(
        id = id,
        kind = RideKind.NAVIGATION,
        startMs = startMs,
        endMs = startMs + 600_000L,
        distanceM = 5_000.0,
        maxSpeedKmh = 62.5f,
        track = listOf(GeoPoint(25.0, 121.5), GeoPoint(25.01, 121.51)),
    )

    @Test
    fun enabled_defaultsOff_andPersists() = runTest {
        val store = InMemoryPreferencesDataStore()
        assertFalse(repo(store).enabled.first())
        repo(store).setEnabled(true)
        assertTrue(repo(store).enabled.first())
    }

    @Test
    fun add_roundTripsThroughFile_newestFirst() = runTest {
        val r = repo()
        r.add(ride("a", now - 2 * day))
        r.add(ride("b", now - 1_000L))
        val reloaded = repo().load()
        assertEquals(listOf("b", "a"), reloaded.map { it.id })
        assertEquals(ride("b", now - 1_000L), reloaded.first())
    }

    @Test
    fun load_prunesRecordsOlderThan30Days() = runTest {
        val r = repo()
        r.add(ride("recent", now - 5 * day))
        r.add(ride("old", now - 5 * day))
        now += 40 * day
        r.add(ride("new", now))
        assertEquals(listOf("new"), repo().load().map { it.id })
    }

    @Test
    fun load_prunesExpiredRecordAtTaipeiMidnight() = runTest {
        val file = File(tmp.root, "ride_log/records.json")
        now = Instant.parse("2026-12-06T15:59:59Z").toEpochMilli()
        val r = repo(file = file)
        r.add(ride("expires-at-midnight", now - 29 * day))
        r.add(ride("retained", now - 28 * day))
        assertEquals(listOf("retained", "expires-at-midnight"), r.records.value.map { it.id })

        now += 1_000L
        assertEquals(listOf("retained"), repo(file = file).load().map { it.id })
        assertFalse(file.readText().contains("expires-at-midnight"))
    }

    @Test
    fun switchingBetweenTripAndDayPersistsModeAndPreservesTrips() = runTest {
        val store = InMemoryPreferencesDataStore()
        val r = repo(store)
        val trip = ride("trip", now)
        r.add(trip)
        assertEquals(RideLogMode.TRIP, r.mode.first())

        r.setMode(RideLogMode.DAY)
        val reopened = repo(store)
        assertEquals(RideLogMode.DAY, reopened.mode.first())
        assertEquals(listOf(trip), reopened.load())

        reopened.setMode(RideLogMode.TRIP)
        assertEquals(RideLogMode.TRIP, repo(store).mode.first())
        assertEquals(listOf(trip), repo(store).load())
    }

    @Test
    fun delete_and_deleteAll() = runTest {
        val file = File(tmp.root, "ride_log/records.json")
        val r = repo(file = file)
        r.add(ride("a", now - 1_000L))
        r.add(ride("b", now - 2_000L))
        assertEquals(listOf("b"), r.delete("a").map { it.id })
        assertEquals(listOf("b"), r.records.value.map { it.id })
        r.deleteAll()
        assertTrue(r.records.value.isEmpty())
        assertFalse(file.exists())
    }

    @Test
    fun corruptFile_isTreatedAsEmpty() = runTest {
        val file = File(tmp.root, "ride_log/records.json").apply {
            parentFile?.mkdirs()
            writeText("{not json")
        }
        assertTrue(repo(file = file).load().isEmpty())
    }

    @Test
    fun loadRemovesLegacyTemporaryFile() = runTest {
        val file = File(tmp.root, "ride_log/records.json")
        val repository = repo(file = file)
        val wanted = ride("saved", now)
        repository.add(wanted)
        val stale = File(file.parentFile, "records.json.tmp").apply { writeText("incomplete") }

        assertEquals(listOf(wanted), repository.load())
        assertFalse(stale.exists())
    }

    @Test
    fun failedDeleteKeepsPublishedRecords() = runTest {
        val file = File(tmp.root, "ride_log/records.json")
        val repository = repo(file = file)
        val wanted = ride("saved", now)
        repository.add(wanted)
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        File(file, "block-delete").writeText("blocking removal")

        assertTrue(runCatching { repository.deleteAll() }.isFailure)
        assertEquals(listOf(wanted), repository.records.value)
    }
}
