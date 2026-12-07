package com.motonav.app.engine.navsdk

/**
 * M2.3：車機原生跟車狀態（純邏輯）。
 * 保存待套用倍率，並分辨「程式主動中斷跟車」與「非預期中斷」。
 */
internal class NavsdkFollowState {
    /** 夾在 FollowMyLocationOptions 允許範圍內；null 表示使用 SDK 預設 */
    var zoomLevel: Float? = null
        private set
    private var expectsFollow = false

    /** M3.1：目前是否由 MotoNav 主動維持跟車（用於朝向切換即時重套、辨識 SDK 自行恢復跟車） */
    val isFollowExpected: Boolean
        get() = expectsFollow

    fun requestZoom(zoom: Float?) {
        zoomLevel = zoom?.takeUnless { it.isNaN() }?.coerceIn(MIN_ZOOM, MAX_ZOOM)
    }

    fun onFollowStarted() {
        expectsFollow = true
    }

    fun onProgrammaticStop() {
        expectsFollow = false
    }

    fun reset() {
        expectsFollow = false
        zoomLevel = null
    }

    /** SDK 回報停止跟車時呼叫；回呼過期（目前仍在跟車）或程式主動中斷時回傳 false */
    fun isUnexpectedStop(cameraStillFollowing: Boolean): Boolean {
        if (!expectsFollow || cameraStillFollowing) return false
        expectsFollow = false
        return true
    }

    private companion object {
        const val MIN_ZOOM = 2.0f
        const val MAX_ZOOM = 21.0f
    }
}
