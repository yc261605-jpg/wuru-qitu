package com.motonav.app.core.data.speedcam

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.motonav.app.core.data.db.MotoNavDatabase
import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.DatasetMeta
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 由 Application 實作，讓 Worker 直接共用 AppGraph 內的單例 Repository 與更新流程，
 * 避免開第二份 RoomDatabase 實例造成快取不失效與匯入鎖競態（M6）。
 */
interface CameraUpdateDependencyProvider {
    val sharedCameraRepository: CameraRepository

    /**
     * v1.6.0 單一入口：經 SpeedCamUpdateController 執行（與手動更新單飛共用，並刷新比對引擎與 UI）。
     * @return false 表示所有來源皆失敗（Worker 稍後重試）
     */
    suspend fun runSpeedCamUpdate(force: Boolean): Boolean
}

/**
 * 測速資料定期背景更新 Worker：週期排程檢查，任一來源距上次檢查超過 30 天（或從未匯入）時自動觸發。
 */
class CameraDataUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val provider = applicationContext as? CameraUpdateDependencyProvider
        if (provider != null) {
            val force = inputData.getBoolean(KEY_FORCE, false)
            if (!force && !isDue(provider.sharedCameraRepository.getCompleteSourceMetas(), System.currentTimeMillis())) {
                return Result.success()
            }
            return if (provider.runSpeedCamUpdate(force)) Result.success() else retryOrFail()
        }

        // 降級路徑（例如獨立測試環境）：使用完畢務必關閉 DB 防止洩漏
        val db = MotoNavDatabase.create(applicationContext)
        return try {
            val repo = CameraRepository(
                context = applicationContext,
                speedCameraDao = db.speedCameraDao(),
                datasetMetaDao = db.datasetMetaDao(),
            )
            val httpClient = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .callTimeout(35, TimeUnit.SECONDS)
                .build()
            val updater = CameraDataUpdater(repository = repo, httpClient = httpClient)
            executeWith(repo, updater)
        } finally {
            runCatching { db.close() }
        }
    }

    private suspend fun executeWith(
        repo: CameraRepository,
        updater: CameraDataUpdater,
    ): Result {
        val force = inputData.getBoolean(KEY_FORCE, false)
        if (!force && !isDue(repo.getCompleteSourceMetas(), System.currentTimeMillis())) {
            return Result.success()
        }

        val result = updater.checkAndUpdate(forceDownload = force)
        return if (result.allFailed) retryOrFail() else Result.success()
    }

    private fun retryOrFail(): Result =
        if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()

    companion object {
        const val WORK_NAME = "motonav_speedcam_update"
        const val PERIODIC_WORK_NAME = "motonav_speedcam_periodic_update"
        const val KEY_FORCE = "force"
        private const val MAX_RETRY_ATTEMPTS = 3
        private val CHECK_INTERVAL_MS = TimeUnit.DAYS.toMillis(30)

        /** 任一來源尚未匯入過，或最久未檢查的來源超過 30 天，即需檢查 */
        fun isDue(metas: Map<CameraSource, DatasetMeta>, nowMs: Long): Boolean {
            if (CameraSource.entries.any { it !in metas }) return true
            val oldest = metas.values.minOf { it.lastCheckedAt }
            return nowMs - oldest >= CHECK_INTERVAL_MS
        }

        fun enqueueIfDue(context: Context, force: Boolean = false) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            if (force) {
                val request = OneTimeWorkRequestBuilder<CameraDataUpdateWorker>()
                    .setConstraints(constraints)
                    .setInputData(workDataOf(KEY_FORCE to true))
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
            } else {
                val periodic = PeriodicWorkRequestBuilder<CameraDataUpdateWorker>(7, TimeUnit.DAYS)
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    periodic,
                )
            }
        }
    }
}
