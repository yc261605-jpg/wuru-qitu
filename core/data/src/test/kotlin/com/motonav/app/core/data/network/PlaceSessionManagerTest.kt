package com.motonav.app.core.data.network

import com.motonav.app.core.model.DemoLocations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M2-T3：PlaceSessionManager 生命週期單元測試：
 * - 連續輸入共用同一 sessionToken
 * - consumeTokenForDetails 後立即作廢並於下一輪輪替新 Token
 * - 清空輸入或閒置超過 3 分鐘 (180,000 ms) 自動作廢
 */
class PlaceSessionManagerTest {

    @Test
    fun sessionManager_reusesWithinRound_rotatesAfterDetails_andExpiresAfter3Minutes() {
        var now = 1_000_000L
        var seq = 0
        val manager = PlaceSessionManager(
            nowProvider = { now },
            tokenGenerator = { "uuid-${++seq}" },
            idleTtlMs = 180_000L,
        )

        // 連續輸入（400ms Debounce 多輪搜尋）共用同一 Token
        val t1 = manager.currentOrCreateToken()
        now += 500L
        val t2 = manager.currentOrCreateToken()
        now += 1_200L
        val t3 = manager.currentOrCreateToken()
        assertEquals("uuid-1", t1)
        assertEquals(t1, t2)
        assertEquals(t1, t3)

        // 選取候選呼叫 fetchDetails：帶走同一個 Token 並立即作廢輪替
        val detailsToken = manager.consumeTokenForDetails()
        assertEquals("uuid-1", detailsToken)
        assertNull("consumeTokenForDetails 後必須立即清空 activeToken", manager.peekActiveTokenForTest())

        // 下一輪搜尋必須取得全新 Token
        val nextRoundToken = manager.currentOrCreateToken()
        assertEquals("uuid-2", nextRoundToken)
        assertNotEquals(t1, nextRoundToken)

        // 清空輸入框 invalidate() -> 下次搜尋取得新 Token
        manager.invalidate()
        assertNull(manager.peekActiveTokenForTest())
        val afterClear = manager.currentOrCreateToken()
        assertEquals("uuid-3", afterClear)

        // 閒置超過 3 分鐘 (180,000 ms) -> 自動作廢並生成新 Token
        now += 180_000L
        val afterTimeout = manager.currentOrCreateToken()
        assertEquals("uuid-4", afterTimeout)
    }

    @Test
    fun shouldTriggerAutocomplete_respectsAsciiAndCjkThresholds() {
        assertFalse(PlaceSessionManager.shouldTriggerAutocomplete(""))
        assertFalse(PlaceSessionManager.shouldTriggerAutocomplete("   "))
        assertFalse("單一英數字不觸發", PlaceSessionManager.shouldTriggerAutocomplete("a"))
        assertTrue("兩個英數字觸發", PlaceSessionManager.shouldTriggerAutocomplete("ab"))
        assertTrue("單一中文字即可觸發", PlaceSessionManager.shouldTriggerAutocomplete("竹"))
        assertTrue(PlaceSessionManager.shouldTriggerAutocomplete(DemoLocations.STATION_NAME))
    }
}
