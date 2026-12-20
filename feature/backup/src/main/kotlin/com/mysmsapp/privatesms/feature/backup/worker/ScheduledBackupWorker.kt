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
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import dagger.Lazy
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class ScheduledBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val orchestrator: BackupOrchestrator,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val hasSafFolder = orchestrator.hasConfiguredSafFolder()
        if (!hasSafFolder || orchestrator.isManualSchedule()) {
            if (!hasSafFolder) {
                SafBackupFolderManager.releasePersistedTreeUriPermissions(applicationContext.contentResolver)
            }
            BackupDataErasureCleanup.cancelScheduledBackupWork(applicationContext)
            return Result.failure()
        }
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
    private val orchestrator: Lazy<BackupOrchestrator>,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) : WorkerFactory() {
    constructor(
        orchestrator: BackupOrchestrator,
        clockEpochMs: () -> Long = { System.currentTimeMillis() },
    ) : this(
        orchestrator = Lazy { orchestrator },
        clockEpochMs = clockEpochMs,
    )

    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ScheduledBackupWorker? =
        if (workerClassName == ScheduledBackupWorker::class.java.name) {
            ScheduledBackupWorker(
                appContext = appContext,
                workerParams = workerParameters,
                orchestrator = orchestrator.get(),
                clockEpochMs = clockEpochMs,
            )
        } else {
            null
        }
}

object BackupScheduler {
    const val MONTHLY_REPEAT_INTERVAL_DAYS: Long = 30L
    private const val MIN_INITIAL_DELAY_MS: Long = 1_000L

    /**
     * Computes the non-negative delay in milliseconds from [now] until the next local occurrence
     * of [hourOfDay]:[minute] in [now]'s time zone, handling midnight wraparound and DST
     * transitions via `java.time`.
     */
    fun computeInitialDelayMs(
        hourOfDay: Int,
        minute: Int,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): Long {
        require(hourOfDay in 0..23) { "hourOfDay must be in 0..23, was $hourOfDay" }
        require(minute in 0..59) { "minute must be in 0..59, was $minute" }
        val todayTarget = now.toLocalDate().atTime(hourOfDay, minute).atZone(now.zone)
        val nextTarget =
            if (todayTarget.isAfter(now)) {
                todayTarget
            } else {
                now
                    .toLocalDate()
                    .plusDays(1)
                    .atTime(hourOfDay, minute)
                    .atZone(now.zone)
            }
        return Duration.between(now, nextTarget).toMillis().coerceAtLeast(MIN_INITIAL_DELAY_MS)
    }

    /**
     * Builds a [PeriodicWorkRequest] that uses [NetworkType.NOT_REQUIRED] so primary SAF
     * backups execute reliably across 14+ days offline without OAuth or Wi-Fi blockers.
     */
    fun buildPeriodicRequest(
        config: BackupScheduleConfig,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): PeriodicWorkRequest? {
        val repeatDays =
            when (config.frequency) {
                ScheduleFrequency.MANUAL -> return null
                ScheduleFrequency.DAILY -> 1L
                ScheduleFrequency.WEEKLY -> 7L
                ScheduleFrequency.MONTHLY -> MONTHLY_REPEAT_INTERVAL_DAYS
            }

        val constraints =
            Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                .setRequiresCharging(config.chargingOnly)
                .build()

        val initialDelayMs = computeInitialDelayMs(config.hourOfDay, config.minute, now)

        return PeriodicWorkRequestBuilder<ScheduledBackupWorker>(repeatDays, TimeUnit.DAYS)
            .setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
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
