package com.motonav.app.engine.navsdk

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * M2.3：車機鏡頭控制訊號（純邏輯）。
 * 只有使用者手勢會進入手動控制；SDK 自行停止跟車僅累計中斷次數，交由畫面稍後恢復。
 */
internal class NavsdkCarCameraSignals {
    private val _userCameraOverride = MutableStateFlow(false)
    val userCameraOverride: StateFlow<Boolean> = _userCameraOverride.asStateFlow()

    private val _nativeFollowLostCount = MutableStateFlow(0)
    val nativeFollowLostCount: StateFlow<Int> = _nativeFollowLostCount.asStateFlow()

    fun onUserGesture() {
        _userCameraOverride.value = true
    }

    fun onNativeFollowLost() {
        _nativeFollowLostCount.update { it + 1 }
    }

    fun clearUserCameraOverride() {
        _userCameraOverride.value = false
    }
}
