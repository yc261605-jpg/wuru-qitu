package com.motonav.app.feature.speedcam

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 神盾風格三種程式合成短音（零外部版權音檔）：
 * - APPROACH_CHIME：接近叮咚音（A5 880Hz 90ms → D6 1175Hz 130ms，總長 ~240ms）
 * - OVERSPEED_BEEP：超速急促雙嗶（A6 1760Hz 70ms + 靜音 50ms + A6 1760Hz 70ms，總長 ~190ms）
 * - PASSED_CHIME：安全通過輕快解除音（C6 1046.5Hz 80ms → G6 1568Hz 140ms，總長 ~240ms）
 */
enum class ToneKind(val durationMs: Long) {
    APPROACH_CHIME(240L),
    OVERSPEED_BEEP(190L),
    PASSED_CHIME(240L),
}

interface TonePlayer {
    suspend fun play(kind: ToneKind, onAudible: () -> Unit = {}): Boolean
    fun stop()
    fun release()
}

/**
 * 純 Kotlin 44.1kHz 16-bit MONO PCM 正弦波合成器（含頭尾 10ms 線性 fade-in / fade-out 防止直流爆音）。
 * 抽離為獨立物件讓 JVM 單元測試可直接驗證波形長度與淡入淡出包絡。
 */
object ShieldToneSynthesizer {
    const val SAMPLE_RATE_HZ: Int = 44_100
    const val FADE_MS: Int = 10
    private const val AMPLITUDE: Double = 0.65 * Short.MAX_VALUE

    data class ToneSegment(
        val frequencyHz: Double, // 0.0 表示靜音
        val durationMs: Int,
    )

    fun synthesize(kind: ToneKind): ShortArray {
        val segments = when (kind) {
            ToneKind.APPROACH_CHIME -> listOf(
                ToneSegment(frequencyHz = 880.0, durationMs = 90),     // A5
                ToneSegment(frequencyHz = 0.0, durationMs = 20),       // 短間隔
                ToneSegment(frequencyHz = 1174.66, durationMs = 130),  // D6
            )
            ToneKind.OVERSPEED_BEEP -> listOf(
                ToneSegment(frequencyHz = 1760.0, durationMs = 70),    // A6
                ToneSegment(frequencyHz = 0.0, durationMs = 50),       // 靜音 50ms
                ToneSegment(frequencyHz = 1760.0, durationMs = 70),    // A6
            )
            ToneKind.PASSED_CHIME -> listOf(
                ToneSegment(frequencyHz = 1046.50, durationMs = 80),   // C6
                ToneSegment(frequencyHz = 0.0, durationMs = 20),       // 短間隔
                ToneSegment(frequencyHz = 1567.98, durationMs = 140),  // G6
            )
        }
        return synthesizeSegments(segments)
    }

    internal fun synthesizeSegments(segments: List<ToneSegment>): ShortArray {
        val totalSamples = segments.sumOf { samplesForMs(it.durationMs) }
        val output = ShortArray(totalSamples)
        val fadeSamples = samplesForMs(FADE_MS)
        var offset = 0

        for (seg in segments) {
            val count = samplesForMs(seg.durationMs)
            if (seg.frequencyHz > 0.0 && count > 0) {
                val effectiveFade = min(fadeSamples, count / 2)
                val angularFreq = 2.0 * PI * seg.frequencyHz / SAMPLE_RATE_HZ.toDouble()
                for (i in 0 until count) {
                    val envelope = when {
                        effectiveFade > 0 && i < effectiveFade ->
                            i.toDouble() / effectiveFade.toDouble()
                        effectiveFade > 0 && i >= count - effectiveFade ->
                            (count - 1 - i).toDouble() / effectiveFade.toDouble()
                        else -> 1.0
                    }
                    val sample = (sin(angularFreq * i) * AMPLITUDE * envelope)
                        .roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    output[offset + i] = sample.toShort()
                }
            }
            offset += count
        }
        return output
    }

    private fun samplesForMs(ms: Int): Int = (SAMPLE_RATE_HZ * ms) / 1_000
}

/**
 * 基於 AudioTrack (MODE_STATIC + USAGE_ASSISTANCE_NAVIGATION_GUIDANCE) 的低延遲短音播放器：
 * - 初始化時預先合成 3 段 PCM 緩衝（總記憶體 < 45 KB）
 * - 走導航音訊軌，藍牙安全帽耳機與 Android Auto 不被手機靜音模式吃掉
 * - 支援協程取消與 stop() 時立即停止並釋放 AudioTrack
 */
class AudioTrackTonePlayer(
    /** v1.8.0：提示音量（0.0–1.0），每次播放時讀取 */
    private val gainProvider: () -> Float = { 1f },
) : TonePlayer {
    private val precomputedPcm: Map<ToneKind, ShortArray> = ToneKind.entries.associateWith {
        ShieldToneSynthesizer.synthesize(it)
    }

    private val trackLock = Any()
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var released: Boolean = false

    override suspend fun play(kind: ToneKind, onAudible: () -> Unit): Boolean {
        if (released) return false
        val pcm = precomputedPcm[kind] ?: return false
        val bufferSizeBytes = pcm.size * Short.SIZE_BYTES
        if (bufferSizeBytes <= 0) return false

        val track = runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(ShieldToneSynthesizer.SAMPLE_RATE_HZ)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSizeBytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        }.getOrNull() ?: return false

        synchronized(trackLock) {
            if (released) {
                runCatching { track.release() }
                return false
            }
            stopLocked()
            activeTrack = track
        }

        return try {
            // m1：write/play 可能與 stop()（release）併發而丟 IllegalStateException；僅包住 AudioTrack 呼叫，協程取消照常傳遞
            val started = try {
                val written = track.write(pcm, 0, pcm.size)
                if (written <= 0) {
                    false
                } else {
                    track.setVolume(gainProvider().coerceIn(0f, 1f))
                    track.play()
                    onAudible()
                    true
                }
            } catch (e: IllegalStateException) {
                false
            } catch (e: IllegalArgumentException) {
                false
            } catch (e: UnsupportedOperationException) {
                false
            }
            if (started) {
                delay(kind.durationMs + RELEASE_TAIL_MS)
            }
            started
        } finally {
            releaseIfActive(track)
        }
    }

    override fun stop() {
        synchronized(trackLock) {
            stopLocked()
        }
    }

    override fun release() {
        released = true
        stop()
    }

    private fun stopLocked() {
        val t = activeTrack
        activeTrack = null
        if (t != null) {
            runCatching {
                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    t.stop()
                }
            }
            runCatching { t.release() }
        }
    }

    private fun releaseIfActive(track: AudioTrack) {
        synchronized(trackLock) {
            if (activeTrack === track) {
                activeTrack = null
            }
        }
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.stop()
            }
        }
        runCatching { track.release() }
    }

    companion object {
        private const val RELEASE_TAIL_MS: Long = 30L
    }
}
