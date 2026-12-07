package com.motonav.app.core.data.quota

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.QuotaCheckResult
import com.motonav.app.core.model.QuotaSnapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val Context.quotaDataStore: DataStore<Preferences> by preferencesDataStore(name = "motonav_quota")

/**
 * 持久化介面抽象，方便在 JVM 單元測試以記憶體實作驗證跨日歸零與冷卻規則。
 */
interface QuotaPersistence {
    suspend fun readDate(): String?
    suspend fun readCount(category: QuotaCategory): Int
    suspend fun resetForDate(newDate: String)
    suspend fun writeCount(date: String, category: QuotaCategory, count: Int)
}

class InMemoryQuotaPersistence : QuotaPersistence {
    private var date: String? = null
    private val counts = mutableMapOf<QuotaCategory, Int>()

    override suspend fun readDate(): String? = date
    override suspend fun readCount(category: QuotaCategory): Int = counts[category] ?: 0
    override suspend fun resetForDate(newDate: String) {
        date = newDate
        counts.clear()
    }

    override suspend fun writeCount(date: String, category: QuotaCategory, count: Int) {
        this.date = date
        counts[category] = count
    }
}

class DataStoreQuotaPersistence(
    private val context: Context,
) : QuotaPersistence {
    private val dateKey = stringPreferencesKey("taipei_date")
    private fun countKey(category: QuotaCategory) = intPreferencesKey("count_${category.name}")

    override suspend fun readDate(): String? = context.quotaDataStore.data.first()[dateKey]

    override suspend fun readCount(category: QuotaCategory): Int =
        context.quotaDataStore.data.first()[countKey(category)] ?: 0

    override suspend fun resetForDate(newDate: String) {
        context.quotaDataStore.edit { prefs ->
            prefs.clear()
            prefs[dateKey] = newDate
        }
    }

    override suspend fun writeCount(date: String, category: QuotaCategory, count: Int) {
        context.quotaDataStore.edit { prefs ->
            prefs[dateKey] = date
            prefs[countKey(category)] = count
        }
    }
}

/**
 * 客戶端防爆配額保護（架構設計書 §4.5）：
 * - 依台灣時區 (Asia/Taipei) 每日自動歸零
 * - Routes 預覽 ≤ 60/日、Nav SDK 算路 ≤ 30/日、Places 搜尋 ≤ 50/日
 * - 備案偏離重算：兩次間隔 ≥ 20 秒、單趟 ≤ 15 次、連續 3 次失敗自動停用重算並提示
 */
class QuotaGuard(
    private val persistence: QuotaPersistence,
    private val clock: Clock = Clock.system(TAIPEI_ZONE),
    private val rerouteCooldownMs: Long = DEFAULT_REROUTE_COOLDOWN_MS,
    private val maxTripReroutes: Int = DEFAULT_MAX_TRIP_REROUTES,
    private val maxConsecutiveRerouteFailures: Int = DEFAULT_MAX_CONSECUTIVE_FAILURES,
) {
    private val mutex = Mutex()
    private var tripRerouteCount: Int = 0
    private var consecutiveRerouteFailures: Int = 0
    private var lastRerouteAtMs: Long = 0L

    constructor(context: Context) : this(DataStoreQuotaPersistence(context.applicationContext))

    suspend fun tryConsume(category: QuotaCategory): QuotaCheckResult = mutex.withLock {
        val today = currentTaipeiDate()
        ensureDateRolledOver(today)

        if (category == QuotaCategory.FALLBACK_REROUTE) {
            return@withLock checkAndConsumeRerouteLocked(today)
        }

        val current = persistence.readCount(category)
        if (current >= category.dailyLimit) {
            return@withLock QuotaCheckResult.Denied(
                category = category,
                reason = "今日 ${category.displayName} 額度已用完（$current/${category.dailyLimit}）",
                currentCount = current,
                limit = category.dailyLimit,
            )
        }
        persistence.writeCount(today, category, current + 1)
        QuotaCheckResult.Allowed
    }

    private suspend fun checkAndConsumeRerouteLocked(today: String): QuotaCheckResult {
        val now = clock.millis()
        if (consecutiveRerouteFailures >= maxConsecutiveRerouteFailures) {
            return QuotaCheckResult.Denied(
                category = QuotaCategory.FALLBACK_REROUTE,
                reason = "連續重算失敗已達 $maxConsecutiveRerouteFailures 次，已暫停自動重算以避免超額",
                currentCount = tripRerouteCount,
                limit = maxTripReroutes,
            )
        }
        if (tripRerouteCount >= maxTripReroutes) {
            return QuotaCheckResult.Denied(
                category = QuotaCategory.FALLBACK_REROUTE,
                reason = "單趟重算次數已達上限（$tripRerouteCount/$maxTripReroutes）",
                currentCount = tripRerouteCount,
                limit = maxTripReroutes,
            )
        }
        if (lastRerouteAtMs > 0L && (now - lastRerouteAtMs) < rerouteCooldownMs) {
            val remainSec = ((rerouteCooldownMs - (now - lastRerouteAtMs) + 999L) / 1000L).toInt()
            return QuotaCheckResult.Denied(
                category = QuotaCategory.FALLBACK_REROUTE,
                reason = "路線重算冷卻中，請於 ${remainSec} 秒後再試",
                currentCount = tripRerouteCount,
                limit = maxTripReroutes,
            )
        }
        val routesUsed = persistence.readCount(QuotaCategory.ROUTES_PREVIEW)
        if (routesUsed >= QuotaCategory.ROUTES_PREVIEW.dailyLimit) {
            return QuotaCheckResult.Denied(
                category = QuotaCategory.ROUTES_PREVIEW,
                reason = "今日 Routes 額度已用完（$routesUsed/${QuotaCategory.ROUTES_PREVIEW.dailyLimit}）",
                currentCount = routesUsed,
                limit = QuotaCategory.ROUTES_PREVIEW.dailyLimit,
            )
        }

        persistence.writeCount(today, QuotaCategory.ROUTES_PREVIEW, routesUsed + 1)
        tripRerouteCount++
        lastRerouteAtMs = now
        return QuotaCheckResult.Allowed
    }

    suspend fun recordRerouteOutcome(success: Boolean) = mutex.withLock {
        if (success) {
            consecutiveRerouteFailures = 0
        } else {
            consecutiveRerouteFailures++
        }
    }

    suspend fun resetTripState() = mutex.withLock {
        tripRerouteCount = 0
        consecutiveRerouteFailures = 0
        lastRerouteAtMs = 0L
    }

    suspend fun snapshot(): QuotaSnapshot = mutex.withLock {
        val today = currentTaipeiDate()
        ensureDateRolledOver(today)
        val counts = QuotaCategory.entries.associateWith { persistence.readCount(it) }
        QuotaSnapshot(
            taipeiDate = today,
            counts = counts,
            tripRerouteCount = tripRerouteCount,
            consecutiveRerouteFailures = consecutiveRerouteFailures,
            lastRerouteAtMs = lastRerouteAtMs,
        )
    }

    private suspend fun ensureDateRolledOver(today: String) {
        val storedDate = persistence.readDate()
        if (storedDate != today) {
            persistence.resetForDate(today)
        }
    }

    private fun currentTaipeiDate(): String =
        clock.instant().atZone(TAIPEI_ZONE).toLocalDate().format(DATE_FORMATTER)

    companion object {
        val TAIPEI_ZONE: ZoneId = ZoneId.of("Asia/Taipei")
        private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
        const val DEFAULT_REROUTE_COOLDOWN_MS: Long = 20_000L
        const val DEFAULT_MAX_TRIP_REROUTES: Int = 15
        const val DEFAULT_MAX_CONSECUTIVE_FAILURES: Int = 3
    }
}
