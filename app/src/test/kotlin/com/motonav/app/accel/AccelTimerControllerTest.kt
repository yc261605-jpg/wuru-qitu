package com.motonav.app.accel

import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccelTimerControllerTest {

    private val base = 1_700_000_000_000L
    private val fixes = MutableStateFlow<GeoFix?>(null)
    // Unconfined：定位一送出就同步處理，測試不需額外的協程測試套件
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val saved = mutableListOf<AccelHistory>()
    private val spoken = mutableListOf<String>()
    private var now = base

    private val controller = AccelTimerController(
        fixes = fixes,
        scope = scope,
        loadHistory = { AccelHistory() },
        saveHistory = { saved += it },
        announce = { spoken += it },
        clock = { now },
        tickMs = 3_600_000L,
    )

    @After
    fun tearDown() = scope.cancel()

    private fun send(ms: Long, kmh: Float) {
        now = base + ms
        fixes.value = GeoFix(GeoPoint(24.0, 120.0), null, kmh / 3.6f, 5f, base + ms)
    }

    @Test
    fun 完成一次後存入紀錄並語音播報() {
        controller.arm()
        send(0, 0f)
        (1L..10L).forEach { send(it * 1000, it * 10f) }

        assertTrue(controller.state.value is AccelTimerState.Completed)
        assertEquals(1, controller.history.value.records.size)
        assertEquals(9_700L, controller.history.value.records.single().run.zeroToHundredMs)
        assertEquals(1, saved.size)
        assertEquals(listOf("六十 5.7 秒，一百 9.7 秒"), spoken)

        // 完成後不再處理新定位
        send(11_000, 0f)
        assertEquals(1, spoken.size)
    }

    @Test
    fun 取消後不再收錄也不播報() {
        controller.arm()
        send(0, 0f)
        send(1_000, 10f)
        controller.cancel()
        (2L..10L).forEach { send(it * 1000, it * 10f) }

        assertEquals(AccelTimerState.Idle, controller.state.value)
        assertTrue(saved.isEmpty())
        assertTrue(spoken.isEmpty())
    }

    @Test
    fun 按下前的過時定位不會讓計時直接就緒() {
        now = base
        fixes.value = GeoFix(GeoPoint(24.0, 120.0), null, 0f, 5f, base - 10_000)
        now = base + 10_000
        controller.arm()

        assertEquals(AccelTimerState.WaitingForStop, controller.state.value)
    }

    @Test
    fun 刪除紀錄會寫回儲存() {
        controller.arm()
        send(0, 0f)
        (1L..10L).forEach { send(it * 1000, it * 10f) }
        val id = controller.history.value.records.single().id

        controller.delete(id)

        assertTrue(controller.history.value.records.isEmpty())
        assertTrue(saved.last().records.isEmpty())
    }

    @Test
    fun 紀錄編碼後可完整還原() {
        val history = AccelHistory()
            .add(AccelRun(base, 5_700L, 9_700L))
            .add(AccelRun(base + 60_000, 4_800L, null))

        val restored = AccelHistory.decode(history.encode())

        assertEquals(history, restored)
        assertEquals(AccelHistory(), AccelHistory.decode(null))
        assertEquals(AccelHistory(), AccelHistory.decode("壞資料\n1,2"))
    }
}
