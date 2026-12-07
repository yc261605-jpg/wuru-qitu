package com.motonav.app.feature.speedcam

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.motonav.app.core.model.AlertEvent
import com.motonav.app.core.model.AudioAlertPreferences
import com.motonav.app.core.model.AlertTriggerMode
import com.motonav.app.core.model.CameraType
import com.motonav.app.core.model.GuidanceState
import com.motonav.app.core.model.SectionSpeedEvent
import com.motonav.app.core.model.SpeedCamAlertPreferences
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.PriorityQueue
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * 語音播報優先序（數字越小優先權越高）。
 */
enum class SpeechPriority(val rank: Int) {
    OVERSPEED_BEEP(0),
    GUIDANCE(1),
    CAMERA_ALERT(2),
    PASSED_CHIME(3);

    companion object {
        /** 向後相容舊測試別名 */
        val OVERSPEED_TONE: SpeechPriority
            get() = OVERSPEED_BEEP
    }
}

data class SpeechItem(
    val id: String = UUID.randomUUID().toString(),
    val priority: SpeechPriority,
    val text: String,
    val isToneOnly: Boolean = false,
    val cueTone: ToneKind? = null,
    val enqueuedAtMs: Long,
    val maxDelayMs: Long = SpeechArbiter.MAX_CAMERA_DELAY_MS,
    val sequence: Long = NEXT_SEQUENCE.incrementAndGet(),
    /** 同組只保留最新一筆（例如 "countdown:{cameraId}"） */
    val replaceGroupKey: String? = null,
    /** 供通過／清除時精準移除尚未播出的倒數 */
    val cameraId: Long? = null,
    internal val overspeedKey: String? = null,
    internal val routeIsCurrent: (() -> Boolean)? = null,
    internal val queueGeneration: Long = 0L,
    internal val cameraAudioGeneration: Long = 0L,
) : Comparable<SpeechItem> {
    override fun compareTo(other: SpeechItem): Int {
        val p = priority.rank.compareTo(other.priority.rank)
        if (p != 0) return p
        val t = enqueuedAtMs.compareTo(other.enqueuedAtMs)
        return if (t != 0) t else sequence.compareTo(other.sequence)
    }

    companion object {
        private val NEXT_SEQUENCE = AtomicLong(0L)
    }
}

interface AudioFocusGateway {
    fun requestNavigationFocus(): Boolean
    fun abandonNavigationFocus()
}

interface SpeechSink {
    suspend fun speakText(text: String, utteranceId: String): Boolean
    suspend fun playOverspeedTone(): Boolean = true
    suspend fun playTone(kind: ToneKind): Boolean = playOverspeedTone()
    suspend fun playTone(kind: ToneKind, onAudible: () -> Unit): Boolean =
        playTone(kind).also { if (it) onAudible() }
    fun stopImmediate()
    fun release()
}

/**
 * M5 神盾風四段音效＋語音避讓仲裁器（規格 v1.1 §2.3）：
 * - 4 級優先佇列：OVERSPEED_BEEP(0) > GUIDANCE(1) > CAMERA_ALERT(2) > PASSED_CHIME(3)
 * - 同一次 AudioFocus（AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK）內無縫連播「叮咚 cueTone → 語音 TTS」
 * - 主案避讓：CAMERA_ALERT 與 PASSED_CHIME 於距下個轉彎 ≤ 8 秒或剛換 step < 3 秒時自動讓步；
 *   OVERSPEED_BEEP 於轉彎口 ≤ 3 秒關鍵語音窗口同樣讓步，絕不蓋掉導航轉彎語音
 * - 完整保留 B4 防永久靜音（withTimeoutOrNull + onStop + finally 必釋放 AudioFocus）與 m11 clearGeneration 保護
 */
class SpeechArbiter(
    private val audioFocusGateway: AudioFocusGateway,
    private val speechSink: SpeechSink,
    private val navSdkSpeaksGuidance: Boolean,
    private val guidanceProvider: () -> GuidanceState?,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val speakTimeoutMs: Long = DEFAULT_SPEAK_TIMEOUT_MS,
    private val preferencesProvider: () -> SpeedCamAlertPreferences = { SpeedCamAlertPreferences() },
    private val cameraRouteGuard: () -> (() -> Boolean) = { { true } },
) {
    private val queueMutex = Mutex()
    private val queue = PriorityQueue<SpeechItem>()
    private var processorJob: Job? = null
    private val clearGeneration = AtomicLong(0L)
    private val cameraAudioGenerations = ConcurrentHashMap<Long, Long>()
    @Volatile
    private var playingItem: SpeechItem? = null
    private var playback: Job? = null
    private enum class ToneProgress { NOT_STARTED, AUDIBLE, COMPLETED }

    private val deliveredTones: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val activeTones: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val sectionKeys = ConcurrentHashMap<Long, String>()
    private val fixedKeys = ConcurrentHashMap<Long, String>()
    private val fixedSequence = AtomicLong(0L)

    private fun audioGeneration(cameraId: Long?): Long =
        cameraId?.let(cameraAudioGenerations::get) ?: 0L

    private fun cameraAudioIsCurrent(item: SpeechItem): Boolean =
        audioGeneration(item.cameraId) == item.cameraAudioGeneration &&
            item.queueGeneration == clearGeneration.get() &&
            item.routeIsCurrent?.invoke() != false &&
            (item.overspeedKey == null || item.overspeedKey in activeTones && item.overspeedKey !in deliveredTones)

    suspend fun cancelStaleRouteCameraAudio() {
        queueMutex.withLock {
            queue.removeAll { it.routeIsCurrent?.invoke() == false }
            if (playingItem?.routeIsCurrent?.invoke() == false) {
                playback?.cancel()
                speechSink.stopImmediate()
            }
        }
    }

    suspend fun cancelCameraAudio(cameraId: Long) {
        queueMutex.withLock {
            cameraAudioGenerations.merge(cameraId, 1L, Long::plus)
            endFixedTone(cameraId)
            queue.removeAll { it.cameraId == cameraId }
            if (playingItem?.cameraId == cameraId) {
                playback?.cancel()
                speechSink.stopImmediate()
            }
        }
    }

    /** QA P2-1：曾實際觸發過超速警示的測速點 ID（OVERSPEED_ONLY 模式下僅這些點通過時播叮咚） */
    private val overspeedTriggeredCameraIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** 區間起點已改播「進入區間測速」，抑制其下一次一般通過提示 */
    private val suppressedPassedCameraIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var voiceEnabled: Boolean = true

    @Volatile
    private var suppressed: Boolean = false

    private val _recentSpeechLog = MutableStateFlow<List<String>>(emptyList())
    val recentSpeechLog: StateFlow<List<String>> = _recentSpeechLog.asStateFlow()

    fun isVoiceEnabled(): Boolean = voiceEnabled

    fun setVoiceEnabled(enabled: Boolean) {
        voiceEnabled = enabled
        if (!enabled) {
            clearQueueAndStop()
        }
    }

    fun setSuppressed(isSuppressed: Boolean) {
        suppressed = isSuppressed
        if (isSuppressed) {
            clearQueueAndStop()
        }
    }

    fun enqueueAlertEvent(event: AlertEvent) {
        if (!voiceEnabled || suppressed) return
        val prefs = preferencesProvider()
        val now = nowProvider()

        when (event) {
            is AlertEvent.Approach -> {
                // 使用者設定 OVERSPEED_ONLY 時抑制一般接近提醒；預設 ALWAYS_ON_APPROACH 必播
                if (prefs.triggerMode == AlertTriggerMode.OVERSPEED_ONLY) return
                if (!event.isInitialApproach && prefs.countdownVoiceEnabled) {
                    enqueueCountdown(event.camera.id, event.distanceBucketM, now)
                    return
                }
                enqueue(
                    SpeechItem(
                        priority = SpeechPriority.CAMERA_ALERT,
                        text = buildApproachSpeechText(event),
                        cueTone = ToneKind.APPROACH_CHIME,
                        enqueuedAtMs = now,
                        maxDelayMs = MAX_CAMERA_DELAY_MS,
                        cameraId = event.camera.id,
                    ),
                )
            }
            is AlertEvent.Overspeed -> {
                overspeedTriggeredCameraIds.add(event.camera.id)
                if (event.playAudio && prefs.overspeedToneEnabled) {
                    val id = event.camera.id
                    val key = fixedKeys.getOrPut(id) { "fixed:$id:${fixedSequence.incrementAndGet()}" }
                    enqueueOverspeed(key, id, SpeechTexts.OVERSPEED, now)
                }
            }
            is AlertEvent.OverspeedPulse -> {
                val key = fixedKeys[event.camera.id] ?: return
                if (prefs.overspeedToneEnabled && key in activeTones) {
                    enqueueOverspeed(key, event.camera.id, SpeechTexts.OVERSPEED, now)
                }
            }
            is AlertEvent.PassedChime -> {
                // ④ 安全通過：單次 AudioFocus 內連播「通過叮咚 → 已通過」，兩開關可各自關閉
                // QA P2-1：OVERSPEED_ONLY 下僅對「曾觸發超速警示」的測速點播放；其餘靜默解除
                endFixedTone(event.camera.id)
                removeQueuedCountdowns(event.camera.id)
                val wasOverspeed = overspeedTriggeredCameraIds.remove(event.camera.id)
                if (suppressedPassedCameraIds.remove(event.camera.id)) return
                if (prefs.triggerMode == AlertTriggerMode.OVERSPEED_ONLY && !wasOverspeed) return
                enqueuePassed(SpeechTexts.PASSED, prefs, now, event.camera.id, MAX_PASSED_CHIME_DELAY_MS)
            }
            is AlertEvent.Cleared -> {
                removeQueuedCountdowns(event.cameraId)
                fixedKeys[event.cameraId]?.let(activeTones::remove)
                overspeedTriggeredCameraIds.remove(event.cameraId)
            }
            is AlertEvent.ApproachingProgress -> {
                // 200 m 由 Approach 負責、50 m 僅視覺
                if (prefs.triggerMode == AlertTriggerMode.OVERSPEED_ONLY || !prefs.countdownVoiceEnabled) return
                if (event.stepBucketM !in COUNTDOWN_PROGRESS_BUCKETS_M) return
                enqueueCountdown(event.camera.id, event.stepBucketM, now)
            }
            is AlertEvent.OverspeedCleared -> { fixedKeys[event.cameraId]?.let(activeTones::remove) }
        }
    }

    /** M3-T2：區間測速語音。 */
    fun enqueueSectionSpeedEvent(event: SectionSpeedEvent) {
        if (!voiceEnabled || suppressed) return
        val prefs = preferencesProvider()
        val now = nowProvider()

        when (event) {
            is SectionSpeedEvent.Entered -> {
                sectionKeys[event.state.camera.id] = sectionKey(event.state.camera.id, event.state.enteredAtMs)
                if (prefs.triggerMode == AlertTriggerMode.OVERSPEED_ONLY) return
                suppressNextPassedVoiceForCamera(event.state.camera.id)
                enqueue(
                    SpeechItem(
                        priority = SpeechPriority.CAMERA_ALERT,
                        text = SpeechTexts.SECTION_ENTERED,
                        cueTone = ToneKind.APPROACH_CHIME,
                        enqueuedAtMs = now,
                        cameraId = event.state.camera.id,
                    ),
                )
            }
            is SectionSpeedEvent.AverageOverspeed -> {
                if (!event.playAudio || !prefs.overspeedToneEnabled) return
                val id = event.state.camera.id
                val key = sectionKeys.getOrPut(id) { sectionKey(id, event.state.enteredAtMs) }
                enqueueOverspeed(key, id, SpeechTexts.SECTION_AVERAGE_OVERSPEED, now)
            }
            is SectionSpeedEvent.Completed -> {
                endSectionTone(event.camera.id)
                event.endCameraId?.let { suppressNextPassedVoiceForCamera(it) }
                enqueuePassed(SpeechTexts.SECTION_COMPLETED, prefs, now, cameraId = event.camera.id, MAX_CAMERA_DELAY_MS)
            }
            is SectionSpeedEvent.AverageOverspeedCleared -> { sectionKeys[event.cameraId]?.let(activeTones::remove) }
            is SectionSpeedEvent.Cancelled -> endSectionTone(event.cameraId)
        }
    }

    private fun sectionKey(cameraId: Long, enteredAtMs: Long) = "section:$cameraId:$enteredAtMs"

    private fun endFixedTone(cameraId: Long) {
        val key = fixedKeys.remove(cameraId) ?: return
        activeTones.remove(key)
        deliveredTones.remove(key)
    }

    private fun endSectionTone(cameraId: Long) {
        val key = sectionKeys.remove(cameraId) ?: return
        activeTones.remove(key)
        deliveredTones.remove(key)
    }

    private fun enqueueOverspeed(key: String, cameraId: Long, spokenAlert: String, now: Long) {
        if (key in deliveredTones) return
        activeTones.add(key)
        enqueue(SpeechItem(
            priority = SpeechPriority.OVERSPEED_BEEP,
            text = spokenAlert,
            isToneOnly = true,
            cueTone = ToneKind.OVERSPEED_BEEP,
            enqueuedAtMs = now,
            maxDelayMs = MAX_OVERSPEED_BEEP_DELAY_MS,
            replaceGroupKey = key,
            cameraId = cameraId,
            overspeedKey = key,
        ))
    }

    fun suppressNextPassedVoiceForCamera(cameraId: Long) {
        suppressedPassedCameraIds.add(cameraId)
    }

    private fun enqueueCountdown(cameraId: Long, bucketM: Int, nowMs: Long) {
        enqueue(
            SpeechItem(
                priority = SpeechPriority.CAMERA_ALERT,
                text = SpeechTexts.countdown(bucketM),
                enqueuedAtMs = nowMs,
                maxDelayMs = MAX_COUNTDOWN_DELAY_MS,
                replaceGroupKey = "countdown:$cameraId",
                cameraId = cameraId,
            ),
        )
    }

    private fun enqueuePassed(
        text: String,
        prefs: SpeedCamAlertPreferences,
        nowMs: Long,
        cameraId: Long?,
        maxDelayMs: Long,
    ) {
        val playTone = prefs.passedChimeEnabled
        val speak = prefs.passedVoiceEnabled
        if (!playTone && !speak) return
        enqueue(
            SpeechItem(
                priority = SpeechPriority.PASSED_CHIME,
                text = if (speak) text else "",
                isToneOnly = !speak,
                cueTone = if (playTone) ToneKind.PASSED_CHIME else null,
                enqueuedAtMs = nowMs,
                maxDelayMs = maxDelayMs,
                cameraId = cameraId,
            ),
        )
    }

    /** 僅移除尚未播出的舊倒數（帶 replaceGroupKey），不影響正在播報或通過提示。 */
    private fun removeQueuedCountdowns(cameraId: Long) {
        scope.launch {
            queueMutex.withLock {
                queue.removeAll { it.cameraId == cameraId && it.replaceGroupKey != null }
            }
        }
    }

    fun enqueueGuidanceText(text: String) {
        if (!voiceEnabled || suppressed || text.isBlank()) return
        enqueue(
            SpeechItem(
                priority = SpeechPriority.GUIDANCE,
                text = text,
                enqueuedAtMs = nowProvider(),
                maxDelayMs = MAX_GUIDANCE_DELAY_MS,
            ),
        )
    }

    fun enqueue(item: SpeechItem) {
        if (!voiceEnabled || suppressed) return
        val enqueueGen = clearGeneration.get()
        val taggedItem = item.copy(
            cameraAudioGeneration = audioGeneration(item.cameraId),
            queueGeneration = enqueueGen,
            routeIsCurrent = if (item.cameraId != null) cameraRouteGuard() else null,
        )
        scope.launch {
            queueMutex.withLock {
                if (clearGeneration.get() != enqueueGen || !voiceEnabled || suppressed) {
                    return@withLock
                }
                if (item.replaceGroupKey != null) {
                    queue.removeAll { it.replaceGroupKey == item.replaceGroupKey }
                }
                if (cameraAudioIsCurrent(taggedItem)) queue.offer(taggedItem)
                if (processorJob?.isActive != true) {
                    processorJob = scope.launch { drainQueue() }
                }
            }
        }
    }

    internal fun shouldDeferForTurnGuidance(nowMs: Long): Boolean {
        if (!navSdkSpeaksGuidance) return false
        val g = guidanceProvider() ?: return false
        if (g.phase != GuidanceState.Phase.ENROUTE) return false

        val timeToTurnSec = g.estimatedTimeToTurnSec
        val turnImminent = timeToTurnSec != null && timeToTurnSec <= TURN_GUARD_WINDOW_SEC
        val recentlyChangedStep = g.stepChangedAtMs > 0L &&
            (nowMs - g.stepChangedAtMs) in 0L until RECENT_STEP_CHANGE_GUARD_MS
        return turnImminent || recentlyChangedStep
    }

    internal fun shouldDeferOverspeedBeepForImminentTurn(): Boolean {
        if (!navSdkSpeaksGuidance) return false
        val g = guidanceProvider() ?: return false
        if (g.phase != GuidanceState.Phase.ENROUTE) return false
        val timeToTurnSec = g.estimatedTimeToTurnSec
        return timeToTurnSec != null && timeToTurnSec <= OVERSPEED_IMMINENT_TURN_GUARD_SEC
    }

    suspend fun drainQueueNowForTest() {
        drainQueue()
    }

    /**
     * N1：避讓不再「取出後原地等待」佔用整個佇列迴圈；
     * 每輪在鎖內挑出「優先序最高且當下未受轉彎避讓阻擋」的項目，被避讓者留在佇列，
     * 因此避讓期間排入的 OVERSPEED_BEEP 可立即插隊播報；逾期項目於挑選時統一丟棄。
     */
    private fun isDeferredNow(item: SpeechItem, standardDefer: Boolean, overspeedDefer: Boolean): Boolean =
        when (item.priority) {
            SpeechPriority.CAMERA_ALERT, SpeechPriority.PASSED_CHIME -> standardDefer
            SpeechPriority.OVERSPEED_BEEP -> overspeedDefer
            SpeechPriority.GUIDANCE -> false
        }

    private fun pickNextPlayableLocked(now: Long): SpeechItem? {
        val standardDefer = shouldDeferForTurnGuidance(now)
        val overspeedDefer = shouldDeferOverspeedBeepForImminentTurn()

        val iterator = queue.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            val deferred = isDeferredNow(item, standardDefer, overspeedDefer)
            val age = now - item.enqueuedAtMs
            val expired = if (deferred) age >= item.maxDelayMs else age > item.maxDelayMs
            if (expired) {
                iterator.remove()
                val reason = when {
                    deferred && item.priority == SpeechPriority.OVERSPEED_BEEP -> "略過（轉彎口關鍵語音避讓）"
                    deferred -> "略過（避讓轉彎語音逾時）"
                    else -> "略過（已過期）"
                }
                appendLog("$reason：${describeItem(item)}")
            }
        }

        val chosen = queue.sorted().firstOrNull { !isDeferredNow(it, standardDefer, overspeedDefer) }
        if (chosen != null) queue.remove(chosen)
        return chosen
    }

    private suspend fun drainQueue() {
        while (true) {
            var queueEmpty = false
            val next = queueMutex.withLock {
                val picked = pickNextPlayableLocked(nowProvider())
                if (picked == null && queue.isEmpty()) {
                    processorJob = null
                    queueEmpty = true
                }
                picked
            }
            if (next == null) {
                if (queueEmpty) break
                // 佇列仍有項目但全部正在避讓：不持鎖短暫等待後重新挑選
                delay(DEFER_POLL_MS)
                continue
            }

            if (!voiceEnabled || suppressed) {
                clearQueueAndStop()
                break
            }

            if (!cameraAudioIsCurrent(next)) continue
            val focusGranted = audioFocusGateway.requestNavigationFocus()
            if (!focusGranted) {
                appendLog("靜音（未取得音訊焦點）：${describeItem(next)}")
                continue
            }

            val effectiveTone = next.cueTone ?: if (next.isToneOnly) ToneKind.OVERSPEED_BEEP else null
            val shouldSpeakText = !next.isToneOnly && next.text.isNotBlank()

            try {
                val result = coroutineScope {
                    val work = queueMutex.withLock {
                        if (!cameraAudioIsCurrent(next)) return@withLock null
                        playingItem = next
                        async(start = CoroutineStart.UNDISPATCHED) {
                            withTimeoutOrNull(speakTimeoutMs) {
                                var ok = true
                                if (effectiveTone != null) {
                                    val key = next.overspeedKey
                                    val id = next.cameraId
                                    var progress = ToneProgress.NOT_STARTED
                                    ok = speechSink.playTone(effectiveTone) {
                                        if (progress != ToneProgress.NOT_STARTED) return@playTone
                                        progress = ToneProgress.AUDIBLE
                                        if (key != null && id != null && (fixedKeys[id] == key || sectionKeys[id] == key)) {
                                            deliveredTones.add(key)
                                        }
                                    }
                                    if (ok && progress == ToneProgress.AUDIBLE) progress = ToneProgress.COMPLETED
                                    if (progress == ToneProgress.COMPLETED && key != null && key in activeTones && next.routeIsCurrent?.invoke() != false) {
                                        enqueue(SpeechItem(
                                            priority = SpeechPriority.CAMERA_ALERT,
                                            text = next.text,
                                            enqueuedAtMs = nowProvider(),
                                            cameraId = next.cameraId,
                                        ))
                                    }
                                }
                                if (shouldSpeakText && voiceEnabled && !suppressed && cameraAudioIsCurrent(next)) {
                                    val spoke = speechSink.speakText(next.text, next.id)
                                    ok = if (effectiveTone != null) (ok || spoke) else spoke
                                }
                                ok
                            }
                        }.also { playback = it }
                    }
                    try {
                        work?.await()
                    } catch (_: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        false
                    }
                }
                when (result) {
                    true -> {
                        val prefix = when {
                            effectiveTone != null && shouldSpeakText -> "叮咚＋語音"
                            effectiveTone == ToneKind.OVERSPEED_BEEP -> "超速雙嗶"
                            effectiveTone == ToneKind.PASSED_CHIME -> "通過叮咚"
                            effectiveTone != null -> "警示音"
                            else -> "語音"
                        }
                        appendLog("$prefix：${describeItem(next)}")
                    }
                    null -> {
                        speechSink.stopImmediate()
                        appendLog("略過（播報逾時）：${describeItem(next)}")
                    }
                    false -> {
                        appendLog("略過（語音中斷或未就緒）：${describeItem(next)}")
                    }
                }
            } finally {
                queueMutex.withLock {
                    playingItem = null
                    playback = null
                }
                audioFocusGateway.abandonNavigationFocus()
            }
        }
    }

    fun resetTripState() {
        overspeedTriggeredCameraIds.clear()
        suppressedPassedCameraIds.clear()
        deliveredTones.clear()
        activeTones.clear()
        sectionKeys.clear()
        fixedKeys.clear()
        clearQueueAndStop()
    }

    fun clearQueueAndStop() {
        val targetGen = clearGeneration.incrementAndGet()
        speechSink.stopImmediate()
        scope.launch {
            queueMutex.withLock {
                // 僅清理此次 clearGeneration 當下的佇列，避免誤刪之後才 enqueue 的新語音（m11）
                if (clearGeneration.get() == targetGen) {
                    queue.clear()
                }
            }
        }
    }

    fun release() {
        clearQueueAndStop()
        speechSink.release()
    }

    private fun describeItem(item: SpeechItem): String {
        if (item.text.isNotBlank()) return item.text
        return when (item.cueTone) {
            ToneKind.APPROACH_CHIME -> "接近叮咚音"
            ToneKind.OVERSPEED_BEEP -> "超速雙嗶音"
            ToneKind.PASSED_CHIME -> "安全通過叮咚音"
            null -> item.priority.name
        }
    }

    private fun appendLog(entry: String) {
        val current = _recentSpeechLog.value
        _recentSpeechLog.value = (listOf(entry) + current).take(20)
    }

    companion object {
        const val TURN_GUARD_WINDOW_SEC: Int = 8
        const val OVERSPEED_IMMINENT_TURN_GUARD_SEC: Int = 3
        const val RECENT_STEP_CHANGE_GUARD_MS: Long = 3_000L
        const val MAX_OVERSPEED_BEEP_DELAY_MS: Long = 1_500L
        const val MAX_GUIDANCE_DELAY_MS: Long = 8_000L
        const val MAX_CAMERA_DELAY_MS: Long = 6_000L
        const val MAX_PASSED_CHIME_DELAY_MS: Long = 2_500L
        const val MAX_COUNTDOWN_DELAY_MS: Long = 2_200L
        const val SECTION_OVERSPEED_COOLDOWN_MS: Long = 15_000L
        private val COUNTDOWN_PROGRESS_BUCKETS_M = setOf(400, 300, 100)
        const val DEFAULT_SPEAK_TIMEOUT_MS: Long = 12_000L
        private const val DEFER_POLL_MS: Long = 300L

        /** v1.8.0：接近測速點的精簡語音（距離改看畫面，只唸種類與限速） */
        internal fun buildApproachSpeechText(event: AlertEvent.Approach): String =
            SpeechTexts.approach(event.camera.cameraType, event.camera.speedLimitKmh)

        fun createAndroid(
            context: Context,
            navSdkSpeaksGuidance: Boolean,
            guidanceProvider: () -> GuidanceState?,
            scope: CoroutineScope,
            preferencesProvider: () -> SpeedCamAlertPreferences = { SpeedCamAlertPreferences() },
            audioPreferencesProvider: () -> AudioAlertPreferences = { AudioAlertPreferences() },
            cameraRouteGuard: () -> (() -> Boolean) = { { true } },
        ): SpeechArbiter {
            val appCtx = context.applicationContext
            return SpeechArbiter(
                audioFocusGateway = BoostingAudioFocusGateway(
                    delegate = AndroidAudioFocusGateway(appCtx),
                    booster = PromptVolumeBooster(AndroidStreamVolumeGateway(appCtx), audioPreferencesProvider),
                ),
                speechSink = AndroidSpeechSink(appCtx, gainProvider = { audioPreferencesProvider().promptGain }),
                navSdkSpeaksGuidance = navSdkSpeaksGuidance,
                guidanceProvider = guidanceProvider,
                scope = scope,
                preferencesProvider = preferencesProvider,
                cameraRouteGuard = cameraRouteGuard,
            )
        }
    }
}

class AndroidAudioFocusGateway(
    context: Context,
) : AudioFocusGateway {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var currentRequest: AudioFocusRequest? = null

    override fun requestNavigationFocus(): Boolean {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener { }
            .build()
        currentRequest = request
        return audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    override fun abandonNavigationFocus() {
        currentRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        currentRequest = null
    }
}

class AndroidSpeechSink(
    context: Context,
    /** v1.8.0：提示音量（0.0–1.0），TTS 以 KEY_PARAM_VOLUME 套用、提示音以 AudioTrack.setVolume 套用 */
    private val gainProvider: () -> Float = { 1f },
    private val tonePlayer: TonePlayer = AudioTrackTonePlayer(gainProvider),
) : SpeechSink {
    @Volatile
    private var isReady: Boolean = false

    private val activeContinuation = AtomicReference<CancellableContinuation<Boolean>?>(null)

    private val tts: TextToSpeech

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                // M10 + 規格 §2.3：設定與 AudioFocus 一致的導航語音音訊屬性，避免車機／藍牙路由錯誤
                val navAudioAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                runCatching { tts.setAudioAttributes(navAudioAttrs) }
                val res = tts.setLanguage(Locale.TRADITIONAL_CHINESE)
                isReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
    }

    override suspend fun speakText(text: String, utteranceId: String): Boolean {
        if (!isReady) return false
        return suspendCancellableCoroutine { cont ->
            activeContinuation.set(cont)

            // m2：以原子操作決定唯一 resume 者（onDone / onStop / onError / stopImmediate 競爭時只會有一方成功取得）
            fun finish(ok: Boolean) {
                if (activeContinuation.compareAndSet(cont, null) && cont.isActive) {
                    cont.resume(ok)
                }
            }

            cont.invokeOnCancellation {
                activeContinuation.compareAndSet(cont, null)
                runCatching { tts.stop() }
            }

            tts.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit

                    override fun onDone(id: String?) {
                        if (id == utteranceId) finish(true)
                    }

                    // B4：覆寫 onStop，確保 tts.stop() / QUEUE_FLUSH 中斷時協程立即恢復並釋放 AudioFocus
                    override fun onStop(id: String?, interrupted: Boolean) {
                        if (id == utteranceId || interrupted) finish(false)
                    }

                    override fun onError(id: String?, errorCode: Int) {
                        if (id == utteranceId) finish(false)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        if (id == utteranceId) finish(false)
                    }
                },
            )
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, gainProvider().coerceIn(0f, 1f))
            }
            val result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (result != TextToSpeech.SUCCESS) {
                finish(false)
            }
        }
    }

    override suspend fun playTone(kind: ToneKind): Boolean = tonePlayer.play(kind)
    override suspend fun playTone(kind: ToneKind, onAudible: () -> Unit): Boolean =
        tonePlayer.play(kind, onAudible)

    override suspend fun playOverspeedTone(): Boolean = tonePlayer.play(ToneKind.OVERSPEED_BEEP)

    override fun stopImmediate() {
        tonePlayer.stop()
        runCatching { tts.stop() }
        val pending = activeContinuation.getAndSet(null)
        if (pending != null && pending.isActive) {
            pending.resume(false)
        }
    }

    override fun release() {
        stopImmediate()
        tonePlayer.release()
        runCatching { tts.shutdown() }
    }
}

/**
 * v1.8.0：App 自己播報的測速語音（最精簡版）。
 * 原句 → 精簡句對照見 CHANGELOG v1.8.0。
 */
object SpeechTexts {
    const val OVERSPEED: String = "超速"
    const val SECTION_ENTERED: String = "區間開始"
    const val SECTION_AVERAGE_OVERSPEED: String = "平均超速"
    const val SECTION_COMPLETED: String = "區間結束"
    const val PASSED: String = "通過"

    fun approach(type: CameraType, limitKmh: Int): String = when (type) {
        CameraType.FIXED_SPEED -> "測速 $limitKmh"
        CameraType.RED_LIGHT -> "闖紅燈 $limitKmh"
        CameraType.SECTION_SPEED -> "區間 $limitKmh"
    }

    /** 倒數只唸距離數字；用中文數字避免部分 TTS 引擎把 200 唸成「二百」 */
    fun countdown(bucketM: Int): String = when {
        bucketM >= 500 -> "五百"
        bucketM >= 400 -> "四百"
        bucketM >= 300 -> "三百"
        bucketM >= 200 -> "兩百"
        else -> "一百"
    }
}
