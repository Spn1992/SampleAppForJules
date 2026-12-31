package com.mysmsapp.privatesms.feature.backup.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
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
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationLaunchIntentSupport
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import com.mysmsapp.privatesms.feature.backup.ui.sanitizeBackupErrorMessage
import dagger.Lazy
import java.time.DayOfWeek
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
        val nowEpochMs = clockEpochMs()
        val hasSafFolder = orchestrator.hasConfiguredSafFolder()
        val isManual = orchestrator.isManualSchedule()
        if (!hasSafFolder || isManual) {
            if (!hasSafFolder) {
                SafBackupFolderManager.releasePersistedTreeUriPermissions(applicationContext.contentResolver)
                if (!isManual) {
                    orchestrator.recordScheduledBackupFailure(
                        nowEpochMs = nowEpochMs,
                        failureCategory = BackupOrchestrator.FAILURE_CATEGORY_FOLDER_NOT_CONFIGURED,
                    )
                    postScheduledBackupFailureNotification(
                        context = applicationContext,
                        message =
                            applicationContext.getString(
                                R.string.backup_notification_failure_folder_missing,
                            ),
                    )
                }
            }
            BackupDataErasureCleanup.cancelScheduledBackupWork(applicationContext)
            return Result.failure()
        }
        return try {
            // Skipped-unchanged runs return skippedUnchanged = true and complete cleanly without alerting.
            orchestrator.runBackupNow(nowEpochMs, trigger = BackupRunTrigger.SCHEDULED)
            Result.success()
        } catch (_: SecurityException) {
            // SAF permission revoked; user action needed rather than infinite retry loop.
            postScheduledBackupFailureNotification(
                context = applicationContext,
                message = applicationContext.getString(R.string.backup_notification_failure_permission_revoked),
            )
            Result.failure()
        } catch (_: IllegalStateException) {
            postScheduledBackupFailureNotification(
                context = applicationContext,
                message = applicationContext.getString(R.string.backup_notification_failure_folder_missing),
            )
            Result.failure()
        } catch (_: Exception) {
            postScheduledBackupFailureNotification(
                context = applicationContext,
                message = applicationContext.getString(R.string.backup_notification_failure_transient),
            )
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK_NAME = "privatesms_scheduled_saf_backup"
        const val CHANNEL_ID_BACKUP_ALERTS = "backup_alerts"
        const val NOTIFICATION_ID_SCHEDULED_BACKUP_FAILED = 9104

        internal fun canPostBackupAlertNotification(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted =
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return false
            }
            return NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

        internal fun postScheduledBackupFailureNotification(
            context: Context,
            message: String,
        ): Boolean {
            if (!canPostBackupAlertNotification(context)) return false
            val notificationManager =
                context.getSystemService(NotificationManager::class.java)
                    ?: return false

            val channel =
                NotificationChannel(
                    CHANNEL_ID_BACKUP_ALERTS,
                    context.getString(R.string.backup_notification_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = context.getString(R.string.backup_notification_channel_description)
                }
            notificationManager.createNotificationChannel(channel)

            val fallbackMessage = context.getString(R.string.backup_notification_failure_transient)
            val safeMessage = sanitizeBackupErrorMessage(message, fallbackMessage)
            val title = context.getString(R.string.backup_notification_failure_title)

            val contentIntent =
                NotificationLaunchIntentSupport.buildDestinationLaunchPendingIntent(
                    context = context,
                    requestCode = NOTIFICATION_ID_SCHEDULED_BACKUP_FAILED,
                    destination = NotificationActionContract.DESTINATION_BACKUP_SETTINGS,
                )

            val notification =
                NotificationCompat
                    .Builder(context, CHANNEL_ID_BACKUP_ALERTS)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(title)
                    .setContentText(safeMessage)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(safeMessage))
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setAutoCancel(true)
                    .apply {
                        if (contentIntent != null) {
                            setContentIntent(contentIntent)
                        }
                    }.build()

            notificationManager.notify(NOTIFICATION_ID_SCHEDULED_BACKUP_FAILED, notification)
            return true
        }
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

    private const val DAYS_IN_WEEK: Int = 7

    /**
     * Computes the non-negative delay in milliseconds from [now] until the next local occurrence
     * of [hourOfDay]:[minute] in [now]'s time zone, optionally aligned to [targetDayOfWeek],
     * handling midnight wraparound and DST transitions via `java.time`.
     */
    fun computeInitialDelayMs(
        hourOfDay: Int,
        minute: Int,
        now: ZonedDateTime = ZonedDateTime.now(),
        targetDayOfWeek: DayOfWeek? = null,
    ): Long {
        require(hourOfDay in 0..23) { "hourOfDay must be in 0..23, was $hourOfDay" }
        require(minute in 0..59) { "minute must be in 0..59, was $minute" }
        val nextTarget =
            if (targetDayOfWeek == null) {
                val todayTarget = now.toLocalDate().atTime(hourOfDay, minute).atZone(now.zone)
                if (todayTarget.isAfter(now)) {
                    todayTarget
                } else {
                    now
                        .toLocalDate()
                        .plusDays(1)
                        .atTime(hourOfDay, minute)
                        .atZone(now.zone)
                }
            } else {
                val daysUntil = (targetDayOfWeek.value - now.dayOfWeek.value + DAYS_IN_WEEK) % DAYS_IN_WEEK
                val candidateDate = now.toLocalDate().plusDays(daysUntil.toLong())
                val candidate = candidateDate.atTime(hourOfDay, minute).atZone(now.zone)
                if (candidate.isAfter(now)) {
                    candidate
                } else {
                    candidateDate
                        .plusDays(DAYS_IN_WEEK.toLong())
                        .atTime(hourOfDay, minute)
                        .atZone(now.zone)
                }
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
                .setRequiresBatteryNotLow(config.requiresBatteryNotLow)
                .setRequiresDeviceIdle(config.requiresDeviceIdle)
                .build()

        val targetDayOfWeek =
            if (config.frequency == ScheduleFrequency.WEEKLY) {
                DayOfWeek.of(
                    config.dayOfWeek.coerceIn(
                        BackupScheduleConfig.MIN_DAY_OF_WEEK,
                        BackupScheduleConfig.MAX_DAY_OF_WEEK,
                    ),
                )
            } else {
                null
            }
        val initialDelayMs = computeInitialDelayMs(config.hourOfDay, config.minute, now, targetDayOfWeek)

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
