package com.motonav.app.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class RideLogModelsTest {

    private val zone = ZoneId.of("Asia/Taipei")
    private val base = GeoPoint(25.0330, 121.5654)

    private fun ms(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0): Long =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun record(id: String, startMs: Long) = RideRecord(
        id = id,
        kind = RideKind.CRUISE,
        startMs = startMs,
        endMs = startMs + 60_000L,
        distanceM = 1000.0,
        maxSpeedKmh = 50f,
        track = emptyList(),
    )

    /** 向北移動 [meters] 公尺後的點 */
    private fun north(meters: Double): GeoPoint = GeoPoint(base.lat + meters / 111_195.0, base.lng)

    private fun fix(point: GeoPoint, kmh: Float?, timeMs: Long, accuracy: Float = 5f) = GeoFix(
        point = point,
        bearingDeg = 0f,
        speedMps = kmh?.div(3.6f),
        accuracyM = accuracy,
        timeMs = timeMs,
    )

    @Test
    fun retention_keepsLast30CalendarDays_includingToday() {
        val now = ms(2026, 12, 6, 8)
        val records = listOf(
            record("today", ms(2026, 12, 6, 7)),
            record("day30", ms(2026, 11, 7, 0, 0)), // 今天往前第 29 天 00:00 → 保留
            record("day31", ms(2026, 11, 6, 23, 59)), // 第 30 天 → 刪除
            record("old", ms(2026, 10, 1)),
        )
        val kept = RideLogRetention.prune(records, now, zone).map { it.id }
        assertEquals(listOf("today", "day30"), kept)
    }

    @Test
    fun avgSpeed_isDistanceOverDuration() {
        val r = record("a", 0L).copy(endMs = 30 * 60_000L, distanceM = 20_000.0)
        assertEquals(40f, r.avgSpeedKmh, 0.01f)
        assertEquals(0f, r.copy(endMs = 0L).avgSpeedKmh, 0f)
    }

    @Test
    fun accumulator_maxSpeedIgnoresSingleSpike() {
        val acc = RideTrackAccumulator()
        val speeds = listOf(30f, 40f, 180f, 45f, 50f, 48f)
        speeds.forEachIndexed { i, kmh -> acc.onFix(fix(north(i * 15.0), kmh, i * 1_000L)) }
        assertEquals(50f, acc.maxSpeedKmh, 0.01f)
    }

    @Test
    fun accumulator_sumsDistance_andSkipsJumpsAndPoorAccuracy() {
        val acc = RideTrackAccumulator()
        acc.onFix(fix(north(0.0), 36f, 0L))
        acc.onFix(fix(north(10.0), 36f, 1_000L))
        acc.onFix(fix(north(5_000.0), 36f, 2_000L)) // 1 秒跳 5 km → 跳點
        acc.onFix(fix(north(20.0), 36f, 3_000L, accuracy = 80f)) // 精度差
        acc.onFix(fix(north(20.0), 36f, 4_000L))
        assertEquals(20.0, acc.distanceM, 0.5)
        assertEquals(3, acc.pointCount)
    }

    @Test
    fun accumulator_ignoresStationaryJitter() {
        val acc = RideTrackAccumulator()
        acc.onFix(fix(north(0.0), 0f, 0L))
        repeat(10) { i -> acc.onFix(fix(north(if (i % 2 == 0) 3.0 else 0.0), 0.5f, (i + 1) * 1_000L)) }
        assertEquals(0.0, acc.distanceM, 0.001)
        assertEquals(1, acc.pointCount)
    }

    @Test
    fun simplifier_dropsCollinearPoints_andRespectsMaxPoints() {
        val straight = (0..100).map { north(it * 10.0) }
        val simplified = RideTrackSimplifier.simplify(straight)
        assertEquals(listOf(straight.first(), straight.last()), simplified)

        val zigzag = (0..999).map { i ->
            GeoPoint(base.lat + i * 0.0001, base.lng + if (i % 2 == 0) 0.0 else 0.001)
        }
        val capped = RideTrackSimplifier.simplify(zigzag, maxPoints = 100)
        assertTrue(capped.size <= 100)
        assertEquals(zigzag.first(), capped.first())
        assertEquals(zigzag.last(), capped.last())
    }
}
