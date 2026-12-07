package com.motonav.app.engine.navsdk

import com.motonav.app.engine.navsdk.NavsdkPaddingSyncState.Trigger.FOLLOW_CALLBACK
import com.motonav.app.engine.navsdk.NavsdkPaddingSyncState.Trigger.START_FOLLOW
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.4.3：Navigation SDK 冷啟動 setPadding 競態 1px cache-bust 補套（呼叫端／回呼端獨立旗標） */
class NavsdkPaddingSyncTest {

    private val calls = mutableListOf<List<Int>>()
    private val record: (Int, Int, Int, Int) -> Unit = { l, t, r, b -> calls.add(listOf(l, t, r, b)) }
    private val bust = listOf(listOf(37, 16, 672, 18), listOf(37, 16, 672, 17))

    @Test
    fun 首次跟車成功時以1px_cache_bust重套一次() {
        val state = NavsdkPaddingSyncState()
        state.onPaddingSet(37, 16, 672, 17)
        assertFalse(state.paddingSyncedAfterNavReady)

        assertTrue(state.reapplyAfterNavReady(START_FOLLOW, record))
        assertEquals(bust, calls)
        assertTrue(state.syncedOnStartFollow)
        assertFalse(state.syncedOnFollowCallback)
        assertTrue(state.paddingSyncedAfterNavReady)
    }

    @Test
    fun 呼叫端已補套後_SDK回呼端仍各自補套一次() {
        // Minor 1：followMyLocation 未拋例外但 SDK 內部尚未就緒，稍後真正收到 onCameraStartedFollowingLocation 仍須補套
        val state = NavsdkPaddingSyncState()
        state.onPaddingSet(37, 16, 672, 17)
        assertTrue(state.reapplyAfterNavReady(START_FOLLOW, record))
        assertTrue(state.reapplyAfterNavReady(FOLLOW_CALLBACK, record))
        assertEquals(bust + bust, calls)
        assertTrue(state.syncedOnStartFollow)
        assertTrue(state.syncedOnFollowCallback)
    }

    @Test
    fun 回呼端先觸發時呼叫端仍各自補套一次() {
        val state = NavsdkPaddingSyncState()
        state.onPaddingSet(37, 16, 672, 17)
        assertTrue(state.reapplyAfterNavReady(FOLLOW_CALLBACK, record))
        assertFalse(state.syncedOnStartFollow)
        assertTrue(state.reapplyAfterNavReady(START_FOLLOW, record))
        assertEquals(bust + bust, calls)
    }

    @Test
    fun 兩路徑皆補套後重複呼叫不再擾動padding() {
        val state = NavsdkPaddingSyncState()
        state.onPaddingSet(37, 16, 672, 17)
        state.reapplyAfterNavReady(START_FOLLOW, record)
        state.reapplyAfterNavReady(FOLLOW_CALLBACK, record)
        calls.clear()

        repeat(3) {
            assertFalse(state.reapplyAfterNavReady(START_FOLLOW, record))
            assertFalse(state.reapplyAfterNavReady(FOLLOW_CALLBACK, record))
        }
        // 同步後 padding 變動由一般 setPadding 直接下發，不觸發 cache-bust
        state.onPaddingSet(38, 16, 20, 17)
        assertFalse(state.reapplyAfterNavReady(START_FOLLOW, record))
        assertFalse(state.reapplyAfterNavReady(FOLLOW_CALLBACK, record))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun 補套中由setPadding重入同一路徑不遞迴() {
        val state = NavsdkPaddingSyncState()
        state.onPaddingSet(37, 16, 672, 17)
        var reentered: Boolean? = null
        state.reapplyAfterNavReady(FOLLOW_CALLBACK) { l, t, r, b ->
            calls.add(listOf(l, t, r, b))
            if (reentered == null) reentered = state.reapplyAfterNavReady(FOLLOW_CALLBACK, record)
        }
        assertEquals(false, reentered)
        assertEquals(bust, calls)
    }

    @Test
    fun detach重置後兩路徑皆可再次補套最新padding() {
        val state = NavsdkPaddingSyncState()
        state.onPaddingSet(37, 16, 672, 17)
        state.reapplyAfterNavReady(START_FOLLOW, record)
        state.reapplyAfterNavReady(FOLLOW_CALLBACK, record)
        state.reset()
        assertFalse(state.syncedOnStartFollow)
        assertFalse(state.syncedOnFollowCallback)
        assertFalse(state.paddingSyncedAfterNavReady)
        state.onPaddingSet(38, 16, 20, 17)
        calls.clear()

        assertTrue(state.reapplyAfterNavReady(START_FOLLOW, record))
        assertTrue(state.reapplyAfterNavReady(FOLLOW_CALLBACK, record))
        val bust2 = listOf(listOf(38, 16, 20, 18), listOf(38, 16, 20, 17))
        assertEquals(bust2 + bust2, calls)
    }

    @Test
    fun 尚無padding時不補套也不標記已同步() {
        val state = NavsdkPaddingSyncState()
        assertFalse(state.reapplyAfterNavReady(START_FOLLOW, record))
        assertFalse(state.reapplyAfterNavReady(FOLLOW_CALLBACK, record))
        assertFalse(state.paddingSyncedAfterNavReady)
        assertTrue(calls.isEmpty())
        // padding 稍後到達，下一次跟車／回呼仍會補套
        state.onPaddingSet(10, 10, 10, 10)
        assertTrue(state.reapplyAfterNavReady(START_FOLLOW, record))
        assertTrue(state.reapplyAfterNavReady(FOLLOW_CALLBACK, record))
        assertEquals(4, calls.size)
    }
}
