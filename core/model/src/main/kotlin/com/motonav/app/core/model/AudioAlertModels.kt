package com.motonav.app.core.model

import kotlin.math.ceil

/**
 * v1.8.0：提示音量設定（只影響 App 自己的語音與提示音）。
 * - [promptVolumePercent]：App 語音／提示音本身的大小（0–100%），不動系統音量。
 * - [boostEnabled]＋[boostTargetPercent]：播報測速／超速／導航提示時，暫時把導航提示音訊串流
 *   調高到目標音量，播完恢復原音量；原音量已高於目標時不調整。
 */
data class AudioAlertPreferences(
    val promptVolumePercent: Int = DEFAULT_PROMPT_VOLUME_PERCENT,
    val boostEnabled: Boolean = false,
    val boostTargetPercent: Int = DEFAULT_BOOST_TARGET_PERCENT,
) {
    /** 給 TextToSpeech（KEY_PARAM_VOLUME）與 AudioTrack.setVolume 使用的 0.0–1.0 增益 */
    val promptGain: Float
        get() = promptVolumePercent.coerceIn(0, 100) / 100f

    companion object {
        const val DEFAULT_PROMPT_VOLUME_PERCENT: Int = 100
        const val DEFAULT_BOOST_TARGET_PERCENT: Int = 80

        /** 目標百分比換算成系統串流音量刻度（無條件進位，至少 min、至多 max） */
        fun targetStreamIndex(targetPercent: Int, minIndex: Int, maxIndex: Int): Int {
            if (maxIndex <= minIndex) return maxIndex
            val pct = targetPercent.coerceIn(0, 100)
            val raw = ceil(maxIndex * pct / 100.0).toInt()
            return raw.coerceIn(minIndex, maxIndex)
        }
    }
}
