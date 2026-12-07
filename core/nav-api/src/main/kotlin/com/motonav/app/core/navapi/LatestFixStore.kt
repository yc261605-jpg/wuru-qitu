package com.motonav.app.core.navapi

import com.motonav.app.core.model.GeoFix
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * NB1：分離「顯示用最新定位」與「導航算路用真實定位」。
 * - [displayFix]：HUD 顯示用，真實與模擬演練定位都會寫入；
 * - [realFix]：僅真實定位會寫入，模擬演練座標絕不進入此欄位，導航算路起點只能由此（經 [FreshOrigin] 新鮮度檢查）取得。
 */
class LatestFixStore {
    private val _displayFix = MutableStateFlow<GeoFix?>(null)
    val displayFix: StateFlow<GeoFix?> = _displayFix.asStateFlow()

    private val _realFix = MutableStateFlow<GeoFix?>(null)
    val realFix: StateFlow<GeoFix?> = _realFix.asStateFlow()

    fun onFix(fix: GeoFix, simulated: Boolean) {
        _displayFix.value = fix
        if (!simulated) {
            _realFix.value = fix
        }
    }

    /** M1：模擬演練結束時，顯示定位還原為最後一筆真實定位（沒有就清空），絕不殘留模擬座標。 */
    fun restoreRealFix() {
        _displayFix.value = _realFix.value
    }
}
