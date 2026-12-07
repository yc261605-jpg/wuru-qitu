package com.motonav.app.core.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class RideDayTest {
    private val zone = ZoneId.of("Asia/Taipei")

    @Test
    fun aRideAcrossMidnightBelongsToItsStartDate() {
        val overnight = ride("night", "2026-12-06T23:45", 30, 28_000.0, 80f)
        val morning = ride("morning", "2026-12-07T07:00", 15, 6_000.0, 45f)
        val days = RideDay.group(listOf(overnight, morning), zone)
        assertEquals(listOf(LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 6)), days.map { it.date })
        assertEquals(listOf(overnight), days.last().rides)
        assertEquals(1_800_000L, days.last().durationMs)
    }

    @Test
    fun summarizesRidesByTime() {
        val first = ride("first", "2026-12-06T08:00", 15, 10_000.0, 65f)
        val second = ride("second", "2026-12-06T16:00", 45, 20_000.0, 55f)
        val day = RideDay.group(listOf(second, first), zone).single()
        assertEquals(listOf(first, second), day.rides)
        assertEquals(30_000.0, day.distanceM, 0.0)
        assertEquals(3_600_000L, day.durationMs)
        assertEquals(65f, day.maxSpeedKmh, 0f)
        assertEquals(30f, day.avgSpeedKmh, 0f)
    }

    private fun ride(id: String, start: String, minutes: Long, distance: Double, top: Float): RideRecord {
        val startMs = LocalDateTime.parse(start).atZone(zone).toInstant().toEpochMilli()
        return RideRecord(id, RideKind.CRUISE, startMs, startMs + minutes * 60_000, distance, top, emptyList())
    }
}
