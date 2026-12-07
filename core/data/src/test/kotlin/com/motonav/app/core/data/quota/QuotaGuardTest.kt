package com.motonav.app.core.data.quota

import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.QuotaCheckResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class QuotaGuardTest {

    private class MutableClock(
        private var currentInstant: Instant,
        private val zoneId: ZoneId = QuotaGuard.TAIPEI_ZONE,
    ) : Clock() {
        override fun getZone(): ZoneId = zoneId
        override fun withZone(zone: ZoneId): Clock = MutableClock(currentInstant, zone)
        override fun instant(): Instant = currentInstant
        fun advanceSeconds(sec: Long) {
            currentInstant = currentInstant.plusSeconds(sec)
        }

        fun setInstant(instant: Instant) {
            currentInstant = instant
        }
    }

    @Test
    fun dailyLimit_enforcedAndResetsAcrossTaipeiMidnight() = runTest {
        // 2026-12-03 23:59:50 Asia/Taipei = 2026-12-03T15:59:50Z
        val clock = MutableClock(Instant.parse("2026-12-03T15:59:50Z"))
        val guard = QuotaGuard(
            persistence = InMemoryQuotaPersistence(),
            clock = clock,
        )

        repeat(QuotaCategory.NAV_SET_DESTINATION.dailyLimit) {
            assertEquals(QuotaCheckResult.Allowed, guard.tryConsume(QuotaCategory.NAV_SET_DESTINATION))
        }
        val denied = guard.tryConsume(QuotaCategory.NAV_SET_DESTINATION)
        assertTrue(denied is QuotaCheckResult.Denied)

        // 跨越台灣午夜 2026-12-04 00:00:10 Asia/Taipei
        clock.advanceSeconds(20)
        assertEquals(QuotaCheckResult.Allowed, guard.tryConsume(QuotaCategory.NAV_SET_DESTINATION))
        assertEquals("2026-12-04", guard.snapshot().taipeiDate)
    }

    @Test
    fun fallbackReroute_enforcesCooldownTripLimitAndFailureCircuitBreaker() = runTest {
        val clock = MutableClock(Instant.parse("2026-12-03T04:00:00Z"))
        val guard = QuotaGuard(
            persistence = InMemoryQuotaPersistence(),
            clock = clock,
            rerouteCooldownMs = 20_000L,
            maxTripReroutes = 15,
            maxConsecutiveRerouteFailures = 3,
        )

        // 第 1 次允許
        assertEquals(QuotaCheckResult.Allowed, guard.tryConsume(QuotaCategory.FALLBACK_REROUTE))
        // 5 秒後仍在 20 秒冷卻內 → 拒絕
        clock.advanceSeconds(5)
        assertTrue(guard.tryConsume(QuotaCategory.FALLBACK_REROUTE) is QuotaCheckResult.Denied)

        // 超過 20 秒 → 允許
        clock.advanceSeconds(16)
        assertEquals(QuotaCheckResult.Allowed, guard.tryConsume(QuotaCategory.FALLBACK_REROUTE))

        // 連續 3 次失敗後自動停用重算
        guard.recordRerouteOutcome(false)
        guard.recordRerouteOutcome(false)
        guard.recordRerouteOutcome(false)
        clock.advanceSeconds(30)
        assertTrue(guard.tryConsume(QuotaCategory.FALLBACK_REROUTE) is QuotaCheckResult.Denied)

        // 重設行程狀態後可再次重算
        guard.resetTripState()
        assertEquals(QuotaCheckResult.Allowed, guard.tryConsume(QuotaCategory.FALLBACK_REROUTE))
    }
}
