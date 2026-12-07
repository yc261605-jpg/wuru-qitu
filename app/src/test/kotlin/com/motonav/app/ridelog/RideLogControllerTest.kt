package com.motonav.app.ridelog

import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.RideKind
import com.motonav.app.core.model.RideRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RideLogControllerTest {

    private val base = 1_700_000_000_000L
    private val fixes = MutableStateFlow<GeoFix?>(null)
    // Unconfined：定位一送出就同步處理
    private val queued = mutableListOf<Runnable>()
    private var deferDispatch = false
    private val dispatcher = object : CoroutineDispatcher() {
        override fun isDispatchNeeded(context: CoroutineContext) = deferDispatch
        override fun dispatch(context: CoroutineContext, block: Runnable) { queued += block }
    }
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val saved = mutableListOf<RideRecord>()
    private var now = base
    private var enabled = true
    private var nextId = 0

    private val controller = RideLogController(
        fixes = fixes,
        scope = scope,
        isEnabled = { enabled },
        save = { saved += it },
        clock = { now },
        idFactory = { "ride-${nextId++}" },
    )

    @After
    fun tearDown() = scope.cancel()

    /** 每秒往北移動約 11 公尺（≈ 40 km/h） */
    private fun ride(seconds: Int, startSec: Int = 0, kmh: Float = 40f) {
        for (i in startSec until startSec + seconds) {
            now = base + i * 1_000L
            fixes.value = GeoFix(GeoPoint(24.0 + i * 0.0001, 120.0), null, kmh / 3.6f, 5f, now)
        }
    }

    @Test
    fun 開關開啟_一趟巡航結束後存成一筆() {
        controller.onTripStarted(RideKind.CRUISE)
        assertTrue(controller.isRecording)
        ride(seconds = 61)
        controller.onTripStopped()

        assertFalse(controller.isRecording)
        val record = saved.single()
        assertEquals("ride-0", record.id)
        assertEquals(RideKind.CRUISE, record.kind)
        assertEquals(base, record.startMs)
        assertEquals(base + 60_000L, record.endMs)
        assertEquals(667.0, record.distanceM, 5.0)
        assertEquals(40f, record.maxSpeedKmh, 0.5f)
        // 直線軌跡簡化後只剩頭尾
        assertEquals(2, record.track.size)
    }

    @Test
    fun 開關關閉時不記錄() {
        enabled = false
        controller.onTripStarted(RideKind.NAVIGATION)
        assertFalse(controller.isRecording)
        ride(seconds = 120)
        controller.onTripStopped()
        assertTrue(saved.isEmpty())
    }

    @Test
    fun 太短的行程不存() {
        controller.onTripStarted(RideKind.NAVIGATION)
        ride(seconds = 3) // 約 22 公尺、2 秒
        controller.onTripStopped()
        assertTrue(saved.isEmpty())
    }

    @Test
    fun 開始前的舊定位不算() {
        now = base
        fixes.value = GeoFix(GeoPoint(23.0, 121.0), null, 0f, 5f, base - 60_000L)
        controller.onTripStarted(RideKind.CRUISE)
        ride(seconds = 61)
        controller.onTripStopped()
        // 若舊定位被算進來，會多出一百多公里
        assertEquals(667.0, saved.single().distanceM, 5.0)
    }

    @Test
    fun 再次開始行程時先結束上一趟() {
        controller.onTripStarted(RideKind.CRUISE)
        ride(seconds = 61)
        controller.onTripStarted(RideKind.NAVIGATION)
        ride(seconds = 61, startSec = 61)
        controller.onTripStopped()

        assertEquals(listOf(RideKind.CRUISE, RideKind.NAVIGATION), saved.map { it.kind })
        assertEquals(listOf("ride-0", "ride-1"), saved.map { it.id })
    }

    @Test
    fun 未開始就結束不會出錯也不存() {
        controller.onTripStopped()
        assertTrue(saved.isEmpty())
    }

    @Test
    fun discardsShortDistanceWhenDurationReachesOneMinute() {
        controller.onTripStarted(RideKind.CRUISE)
        ride(seconds = 5) // About 44 metres.
        now = base + 60_000L
        controller.onTripStopped()

        assertTrue(saved.isEmpty())
    }

    @Test
    fun discardsShortDurationWhenDistanceExceedsFiftyMetres() {
        controller.onTripStarted(RideKind.CRUISE)
        ride(seconds = 6) // About 56 metres in five seconds.
        controller.onTripStopped()

        assertTrue(saved.isEmpty())
    }
    @Test
    fun disablingDuringRideDiscardsItEvenAfterReenabling() {
        controller.onTripStarted(RideKind.CRUISE)
        ride(seconds = 61)
        enabled = false
        controller.onRecordingDisabled()
        assertFalse(controller.isRecording)

        enabled = true
        ride(seconds = 10, startSec = 61)
        controller.onTripStopped()
        assertTrue(saved.isEmpty())
    }

    @Test
    fun disablingCancelsQueuedSaveEvenAfterReenabling() {
        controller.onTripStarted(RideKind.CRUISE)
        ride(seconds = 61)
        deferDispatch = true
        controller.onTripStopped()
        assertTrue(queued.isNotEmpty())

        enabled = false
        controller.onRecordingDisabled()
        enabled = true
        deferDispatch = false
        queued.toList().forEach(Runnable::run)
        assertTrue(saved.isEmpty())
    }
}
