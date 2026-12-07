package com.motonav.app.engine.navsdk

/**
 * v1.4.3：Navigation SDK 8.1.0 冷啟動 setPadding 競態補套（純邏輯，可純 JVM 測試）。
 *
 * NavigationView 非同步註冊 padding 監聽器，且內部以「與上次相同即略過」的相等快取吞掉
 * Navigator 就緒前送出的首次 setPadding，導致跟車相機仍以 0 padding 置中。
 * 以 1px cache-bust 重套一次：先送 bottom + 1、再送原值，打破相等快取，讓跟車相機與實際 padding 同步。
 *
 * 兩條觸發路徑各有獨立一次性旗標（[Trigger.START_FOLLOW] 呼叫端、[Trigger.FOLLOW_CALLBACK] SDK 回呼端）：
 * 首次 followMyLocation 未拋例外但 SDK 內部尚未就緒時，稍後真正收到 onCameraStartedFollowingLocation
 * 仍能再補套一次。各路徑補套後不再擾動；旗標於呼叫 setPadding 前設定，不會遞迴；attach / detach 時重置。
 */
internal class NavsdkPaddingSyncState {

    enum class Trigger { START_FOLLOW, FOLLOW_CALLBACK }

    /** 呼叫端：startFollow 成功後是否已補套 */
    var syncedOnStartFollow: Boolean = false
        private set

    /** 回呼端：收到 SDK onCameraStartedFollowingLocation 後是否已補套 */
    var syncedOnFollowCallback: Boolean = false
        private set

    /** 診斷用：任一路徑已完成補套 */
    val paddingSyncedAfterNavReady: Boolean
        get() = syncedOnStartFollow || syncedOnFollowCallback

    private var padding: IntArray? = null

    /** 記錄最近一次 setPadding 的值（尚未記錄時不補套） */
    fun onPaddingSet(left: Int, top: Int, right: Int, bottom: Int) {
        padding = intArrayOf(left, top, right, bottom)
    }

    /** 地圖重新掛載或卸載：兩條路徑都需重新補套 */
    fun reset() {
        syncedOnStartFollow = false
        syncedOnFollowCallback = false
    }

    /**
     * 由 [trigger] 路徑呼叫。該路徑尚未補套且已有 padding 時，
     * 依序以 bottom + 1 與原值呼叫 [setPadding] 並回傳 true；否則不呼叫並回傳 false。
     */
    fun reapplyAfterNavReady(
        trigger: Trigger,
        setPadding: (left: Int, top: Int, right: Int, bottom: Int) -> Unit,
    ): Boolean {
        val alreadySynced = when (trigger) {
            Trigger.START_FOLLOW -> syncedOnStartFollow
            Trigger.FOLLOW_CALLBACK -> syncedOnFollowCallback
        }
        if (alreadySynced) return false
        val p = padding ?: return false
        when (trigger) {
            Trigger.START_FOLLOW -> syncedOnStartFollow = true
            Trigger.FOLLOW_CALLBACK -> syncedOnFollowCallback = true
        }
        setPadding(p[0], p[1], p[2], p[3] + 1)
        setPadding(p[0], p[1], p[2], p[3])
        return true
    }
}
