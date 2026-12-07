package com.motonav.app.accel

import android.content.Context
import com.motonav.app.core.model.GeoFix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 歷史紀錄存在 App 私有 SharedPreferences。 */
class AccelHistoryStore(context: Context) {
    private val preferences = context.getSharedPreferences("accel_history", Context.MODE_PRIVATE)

    fun load(): AccelHistory = AccelHistory.decode(preferences.getString(KEY, null))

    fun save(history: AccelHistory) {
        preferences.edit().putString(KEY, history.encode()).apply()
    }

    private companion object {
        const val KEY = "records"
    }
}

/**
 * 把真實定位餵給 [AccelerationTimer]，結束時語音播報並寫入歷史。
 * 只在待命／計時期間收集定位；定位來源需由巡航或導航行程提供。
 */
class AccelTimerController(
    private val fixes: StateFlow<GeoFix?>,
    private val scope: CoroutineScope,
    private val loadHistory: () -> AccelHistory,
    private val saveHistory: (AccelHistory) -> Unit,
    private val announce: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val tickMs: Long = 500L,
) {
    private val timer = AccelerationTimer()
    private val mutex = Mutex()
    private var job: Job? = null
    @Volatile private var generation = 0

    private val _state = MutableStateFlow<AccelTimerState>(AccelTimerState.Idle)
    val state: StateFlow<AccelTimerState> = _state.asStateFlow()

    private val _history by lazy { MutableStateFlow(loadHistory()) }
    val history: StateFlow<AccelHistory> get() = _history.asStateFlow()

    fun arm() {
        job?.cancel()
        val armedAt = clock()
        val gen = ++generation
        timer.arm()
        _state.value = timer.state
        job = scope.launch {
            launch {
                fixes.filterNotNull().collect { fix ->
                    // 忽略按下前就已過時的定位，避免以舊資料判定靜止
                    if (fix.timeMs >= armedAt - STALE_FIX_MS) update(gen) { timer.onFix(fix) }
                }
            }
            while (isActive) {
                delay(tickMs)
                update(gen) { timer.onTick(clock()) }
            }
        }
    }

    fun cancel() {
        generation++
        job?.cancel()
        job = null
        timer.cancel()
        _state.value = timer.state
    }

    fun delete(id: Long) {
        val next = _history.value.delete(id)
        _history.value = next
        saveHistory(next)
    }

    private suspend fun update(gen: Int, step: () -> AccelTimerState) {
        val finished = mutex.withLock {
            if (gen != generation) return
            val before = _state.value
            val next = step()
            _state.value = next
            next.takeIf { it != before && (it is AccelTimerState.Completed || it is AccelTimerState.Incomplete) }
        } ?: return
        val run = when (finished) {
            is AccelTimerState.Completed -> finished.run
            is AccelTimerState.Incomplete -> finished.partial
            else -> null
        }
        if (run != null) {
            val next = _history.value.add(run)
            _history.value = next
            saveHistory(next)
        }
        AccelFormat.announcement(finished)?.let(announce)
        if (gen == generation) job?.cancel()
    }

    private companion object {
        const val STALE_FIX_MS = 2_000L
    }
}
