package com.motonav.app.feature.speedcam

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import com.motonav.app.core.model.AudioAlertPreferences

/** v1.8.0：系統串流音量存取（可替換為測試用假物件） */
interface StreamVolumeGateway {
    fun currentIndex(): Int?
    fun minIndex(): Int
    fun maxIndex(): Int
    fun setIndex(index: Int): Boolean
}

/**
 * v1.8.0：「提示時自動調高音量」。
 * - [raise]：開關開啟且目前音量低於目標時，暫時調高到目標，並記住原音量。
 * - [restore]：播完恢復原音量；若播報期間使用者自己改了音量（目前值≠調高值），尊重使用者、不覆寫。
 * - 開關關閉或原音量已高於目標時不做任何事；重複 raise 不會覆蓋已記住的原音量。
 */
class PromptVolumeBooster(
    private val gateway: StreamVolumeGateway,
    private val preferencesProvider: () -> AudioAlertPreferences,
) {
    private val lock = Any()
    private var originalIndex: Int? = null
    private var boostedIndex: Int? = null

    val isBoosted: Boolean
        get() = synchronized(lock) { boostedIndex != null }

    fun raise() {
        synchronized(lock) {
            if (boostedIndex != null) return
            val prefs = preferencesProvider()
            if (!prefs.boostEnabled) return
            val current = gateway.currentIndex() ?: return
            val target = AudioAlertPreferences.targetStreamIndex(
                prefs.boostTargetPercent,
                gateway.minIndex(),
                gateway.maxIndex(),
            )
            if (current >= target) return
            if (gateway.setIndex(target)) {
                originalIndex = current
                boostedIndex = target
            }
        }
    }

    fun restore() {
        synchronized(lock) {
            val original = originalIndex
            val boosted = boostedIndex
            originalIndex = null
            boostedIndex = null
            if (original == null || boosted == null) return
            if (gateway.currentIndex() == boosted) {
                gateway.setIndex(original)
            }
        }
    }
}

/** v1.8.0：取得音訊焦點後調高音量，釋放焦點前先恢復音量（沿用原本的 MAY_DUCK，其他音訊照常被壓低） */
class BoostingAudioFocusGateway(
    private val delegate: AudioFocusGateway,
    private val booster: PromptVolumeBooster,
) : AudioFocusGateway {
    override fun requestNavigationFocus(): Boolean {
        val granted = delegate.requestNavigationFocus()
        if (granted) runCatching { booster.raise() }
        return granted
    }

    override fun abandonNavigationFocus() {
        runCatching { booster.restore() }
        delegate.abandonNavigationFocus()
    }
}

/** 調整「導航提示」用途對應的系統串流（通常是媒體或通話音量，依裝置路由而定） */
class AndroidStreamVolumeGateway(context: Context) : StreamVolumeGateway {
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val stream: Int = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
        .volumeControlStream

    override fun currentIndex(): Int? = runCatching { audioManager.getStreamVolume(stream) }.getOrNull()

    override fun minIndex(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        runCatching { audioManager.getStreamMinVolume(stream) }.getOrDefault(0)
    } else {
        0
    }

    override fun maxIndex(): Int = runCatching { audioManager.getStreamMaxVolume(stream) }.getOrDefault(0)

    /** 勿擾模式或固定音量裝置可能丟 SecurityException，失敗就當作沒調整 */
    override fun setIndex(index: Int): Boolean = runCatching {
        if (audioManager.isVolumeFixed) return false
        audioManager.setStreamVolume(stream, index, 0)
        true
    }.getOrDefault(false)
}
