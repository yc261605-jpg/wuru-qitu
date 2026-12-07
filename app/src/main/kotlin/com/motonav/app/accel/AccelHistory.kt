package com.motonav.app.accel

import java.util.Locale
import kotlin.math.roundToLong

data class AccelRecord(val id: Long, val run: AccelRun)

/** 歷史紀錄的不可變操作與最佳成績判定。 */
data class AccelHistory(val records: List<AccelRecord> = emptyList()) {
    val bestSixtyId: Long?
        get() = records.filter { it.run.zeroToSixtyMs != null }.minByOrNull { it.run.zeroToSixtyMs!! }?.id

    val bestHundredId: Long?
        get() = records.filter { it.run.zeroToHundredMs != null }.minByOrNull { it.run.zeroToHundredMs!! }?.id

    /** 至少抵達 60 km/h 才收錄；最新的放最前面。 */
    fun add(run: AccelRun): AccelHistory {
        if (run.zeroToSixtyMs == null && run.zeroToHundredMs == null) return this
        val nextId = (records.maxOfOrNull { it.id } ?: 0L) + 1
        return copy(records = listOf(AccelRecord(nextId, run)) + records)
    }

    fun delete(id: Long): AccelHistory = copy(records = records.filterNot { it.id == id })

    /** 每筆一行：id,開始時間,0–60 ms,0–100 ms（未達留空）。 */
    fun encode(): String = records.joinToString(separator = "\n") { r ->
        listOf(r.id, r.run.startedAtEpochMs, r.run.zeroToSixtyMs ?: "", r.run.zeroToHundredMs ?: "").joinToString(",")
    }

    companion object {
        fun decode(text: String?): AccelHistory = AccelHistory(
            text.orEmpty().lineSequence().mapNotNull { line ->
                val parts = line.split(',')
                if (parts.size != 4) return@mapNotNull null
                val id = parts[0].toLongOrNull() ?: return@mapNotNull null
                val start = parts[1].toLongOrNull() ?: return@mapNotNull null
                AccelRecord(id, AccelRun(start, parts[2].toLongOrNull(), parts[3].toLongOrNull()))
            }.toList(),
        )
    }
}

object AccelFormat {
    /** 四捨五入到 0.1 秒，例如 4_850 ms → "4.9"。 */
    fun seconds(ms: Long?): String {
        ms ?: return "—"
        val tenths = (ms / 100.0).roundToLong()
        return String.format(Locale.US, "%d.%d", tenths / 10, tenths % 10)
    }

    fun announcement(state: AccelTimerState): String? = when (state) {
        is AccelTimerState.Completed ->
            "六十 ${seconds(state.run.zeroToSixtyMs)} 秒，一百 ${seconds(state.run.zeroToHundredMs)} 秒"
        // v1.8.0 精簡：原因只顯示在畫面，語音只唸結果
        is AccelTimerState.Incomplete -> {
            val sixty = state.partial?.zeroToSixtyMs
            if (sixty != null) "六十 ${seconds(sixty)} 秒，一百未完成" else "未完成"
        }
        else -> null
    }
}
