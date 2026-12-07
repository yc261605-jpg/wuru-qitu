package com.motonav.app.engine.navsdk

import com.motonav.app.core.model.GuidanceState

/**
 * m5：routeToken 失效、改用一般 TWO_WHEELER 重新算路成功時的一次性提示。
 * 只附加在下一筆指引的 [GuidanceState.rerouteNotice]。
 */
internal class RouteDowngradeNotice {
    @Volatile
    private var pending = false

    fun arm() {
        pending = true
    }

    fun clear() {
        pending = false
    }

    fun applyOnce(state: GuidanceState): GuidanceState {
        if (!pending) return state
        pending = false
        return state.copy(rerouteNotice = MESSAGE)
    }

    companion object {
        const val MESSAGE = "路線已重新計算，請確認行經路段"
    }
}
