package com.motonav.app.engine.navsdk

import com.google.android.libraries.mapsplatform.turnbyturn.model.NavState

/**
 * 導航 SDK 改道後若一直沒有發出新路線（RouteChangedListener 沒觸發），但導航狀態已從
 * 「改道中」回到「正常行進」，就該重新發布目前路線，解除測速的改道暫停。
 */
internal class RerouteResumeTracker {
    private var sawRerouting = false

    @Synchronized
    fun onRerouteStarted() {
        sawRerouting = false
    }

    /** @return true 表示改道中的路線狀態已回到正常行進，應重新發布目前路線。 */
    @Synchronized
    fun onNavState(@NavState navState: Int, routePending: Boolean): Boolean {
        if (!routePending) {
            sawRerouting = false
            return false
        }
        when (navState) {
            NavState.REROUTING -> sawRerouting = true
            NavState.ENROUTE -> if (sawRerouting) {
                sawRerouting = false
                return true
            }
            else -> Unit
        }
        return false
    }
}
