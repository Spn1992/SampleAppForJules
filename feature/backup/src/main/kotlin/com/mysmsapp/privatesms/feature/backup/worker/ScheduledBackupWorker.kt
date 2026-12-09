package com.mysmsapp.privatesms.feature.backup.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import java.util.concurrent.TimeUnit
import javax.inject.Provider

class ScheduledBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val orchestrator: BackupOrchestrator,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            orchestrator.runBackupNow(clockEpochMs())
            Result.success()
        } catch (_: SecurityException) {
            // SAF permission revoked; user action needed rather than infinite retry loop.
            Result.failure()
        } catch (_: IllegalStateException) {
            Result.failure()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK_NAME = "privatesms_scheduled_saf_backup"
    }
}

class BackupWorkerFactory(
    private val orchestratorProvider: Provider<BackupOrchestrator>,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) : WorkerFactory() {

    constructor(
        orchestrator: BackupOrchestrator,
        clockEpochMs: () -> Long = { System.currentTimeMillis() },
    ) : this(
        orchestratorProvider = Provider { orchestrator },
        clockEpochMs = clockEpochMs,
    )

    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ScheduledBackupWorker? {
        return if (workerClassName == ScheduledBackupWorker::class.java.name) {
            ScheduledBackupWorker(
                appContext = appContext,
                workerParams = workerParameters,
                orchestrator = orchestratorProvider.get(),
                clockEpochMs = clockEpochMs,
            )
        } else {
            null
        }
    }
}

object BackupScheduler {
    /**
     * Builds a [PeriodicWorkRequest] that uses [NetworkType.NOT_REQUIRED] so primary SAF
     * backups execute reliably across 14+ days offline without OAuth or Wi-Fi blockers.
     */
    fun buildPeriodicRequest(config: BackupScheduleConfig): PeriodicWorkRequest? {
        val repeatDays = when (config.frequency) {
            ScheduleFrequency.MANUAL -> return null
            ScheduleFrequency.DAILY -> 1L
            ScheduleFrequency.WEEKLY -> 7L
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
            .setRequiresCharging(config.chargingOnly)
            .build()

        return PeriodicWorkRequestBuilder<ScheduledBackupWorker>(repeatDays, TimeUnit.DAYS)
            .setConstraints(constraints)
            .addTag(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME)
            .build()
    }

    fun applySchedule(
        workManager: WorkManager,
        config: BackupScheduleConfig,
    ) {
        val request = buildPeriodicRequest(config)
        if (request == null) {
            workManager.cancelUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME)
        } else {
            workManager.enqueueUniquePeriodicWork(
                ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }
    }
}
