package com.example.controlfree.backup

import android.content.Context
import androidx.work.BackoffPolicy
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
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class WebDavBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val report = WebDavBackupEngine(applicationContext).run(
            ignoreEnabled = inputData.getBoolean(KEY_MANUAL, false)
        )
        return if (report.retryable) Result.retry() else Result.success()
    }

    companion object {
        const val KEY_MANUAL = "manual_backup"
    }
}

/**
 * 周期任务用 WorkManager 持久化：重启后仍会恢复。配置变化时重建任务，
 * 用 initialDelay 对齐到用户选择的时刻；WorkManager 允许 Doze 造成几分钟偏差。
 */
internal object WebDavBackupScheduler {
    private const val PERIODIC_WORK_NAME = "webdav_backup_periodic"
    private const val IMMEDIATE_WORK_NAME = "webdav_backup_immediate"

    fun apply(context: Context, config: WebDavBackupConfig, resetSchedule: Boolean) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        if (!config.enabled) {
            workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val now = ZonedDateTime.now()
        val delayMillis = Duration.between(now, WebDavBackupRules.nextRunAt(now, config))
            .toMillis()
            .coerceAtLeast(0L)
        val periodDays = if (config.frequency == BackupFrequency.DAILY) 1L else 7L
        val request = PeriodicWorkRequestBuilder<WebDavBackupWorker>(periodDays, TimeUnit.DAYS)
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .setConstraints(networkConstraints(config.wifiOnly))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .build()
        workManager.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            if (resetSchedule) ExistingPeriodicWorkPolicy.REPLACE
            else ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    fun backupNow(context: Context, wifiOnly: Boolean) {
        val request = OneTimeWorkRequestBuilder<WebDavBackupWorker>()
            .setInputData(workDataOf(WebDavBackupWorker.KEY_MANUAL to true))
            .setConstraints(networkConstraints(wifiOnly))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(IMMEDIATE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context.applicationContext)
            .cancelUniqueWork(PERIODIC_WORK_NAME)
    }

    private fun networkConstraints(wifiOnly: Boolean): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(
                if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .build()
}
