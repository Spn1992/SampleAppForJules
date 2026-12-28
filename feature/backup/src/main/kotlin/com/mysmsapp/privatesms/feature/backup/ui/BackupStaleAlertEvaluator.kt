package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunHistoryEntry
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler

internal fun evaluateStaleBackupAlert(
    safFolder: SafFolderConfig?,
    scheduleConfig: BackupScheduleConfig,
    recentRuns: List<BackupRunHistoryEntry>,
    nowEpochMs: Long,
    resources: Resources? = null,
): StaleBackupAlert? =
    evaluateLostPermissionAlert(safFolder, resources)
        ?: evaluateFailedScheduledRunAlert(safFolder, recentRuns, resources)
        ?: evaluateOverdueScheduleAlert(safFolder, scheduleConfig, nowEpochMs, resources, recentRuns)

private fun evaluateLostPermissionAlert(
    safFolder: SafFolderConfig?,
    resources: Resources?,
): StaleBackupAlert? {
    if (safFolder == null || safFolder.hasPersistedReadWritePermission) return null
    return StaleBackupAlert(
        title =
            resolveString(
                resources,
                R.string.backup_stale_alert_permission_title,
                "Backup folder access expired",
            ),
        message =
            resolveString(
                resources,
                R.string.backup_stale_alert_permission_message,
                "Re-authorize your backup folder so automatic and manual backups can continue.",
            ),
        action = StaleBackupAlertAction.REAUTHORIZE_FOLDER,
        isCritical = true,
    )
}

private fun evaluateFailedScheduledRunAlert(
    safFolder: SafFolderConfig?,
    recentRuns: List<BackupRunHistoryEntry>,
    resources: Resources?,
): StaleBackupAlert? {
    val latestScheduledRun = recentRuns.firstOrNull { it.trigger == BackupRunTrigger.SCHEDULED } ?: return null
    if (latestScheduledRun.outcome != BackupRunOutcome.FAILED) return null
    if (hasNewerSuccessfulBackup(recentRuns, latestScheduledRun.timestampEpochMs)) return null

    val action = resolveFailedScheduledRunAction(safFolder, latestScheduledRun.failureCategory)
    val fallbackReason =
        resolveString(
            resources,
            R.string.backup_stale_alert_scheduled_failed_fallback,
            "Your last scheduled backup did not complete.",
        )
    val reason = sanitizeBackupErrorMessage(latestScheduledRun.failureCategory, fallbackReason)
    val message =
        when (action) {
            StaleBackupAlertAction.CHOOSE_FOLDER ->
                resolveFormattedString(
                    resources,
                    R.string.backup_stale_alert_scheduled_failed_choose_folder,
                    reason,
                    "$reason. Choose a backup folder to start automatic backups.",
                )
            StaleBackupAlertAction.REAUTHORIZE_FOLDER ->
                resolveFormattedString(
                    resources,
                    R.string.backup_stale_alert_scheduled_failed_reauthorize,
                    reason,
                    "$reason. Re-authorize your backup folder to resume automatic backups.",
                )
            StaleBackupAlertAction.BACKUP_NOW ->
                resolveFormattedString(
                    resources,
                    R.string.backup_stale_alert_scheduled_failed_backup_now,
                    reason,
                    "$reason. Run a backup now to keep your messages protected.",
                )
        }
    return StaleBackupAlert(
        title =
            resolveString(
                resources,
                R.string.backup_stale_alert_scheduled_failed_title,
                "Scheduled backup failed",
            ),
        message = message,
        action = action,
        isCritical = true,
    )
}

private fun hasNewerSuccessfulBackup(
    recentRuns: List<BackupRunHistoryEntry>,
    failedTimestampEpochMs: Long,
): Boolean {
    val latestSuccessTs =
        recentRuns
            .firstOrNull {
                (it.trigger == BackupRunTrigger.MANUAL || it.trigger == BackupRunTrigger.SCHEDULED) &&
                    it.outcome == BackupRunOutcome.SUCCESS
            }?.timestampEpochMs
    return latestSuccessTs != null && latestSuccessTs >= failedTimestampEpochMs
}

private fun resolveFailedScheduledRunAction(
    safFolder: SafFolderConfig?,
    failureCategory: String?,
): StaleBackupAlertAction =
    when {
        safFolder == null ||
            failureCategory == BackupOrchestrator.FAILURE_CATEGORY_FOLDER_NOT_CONFIGURED ->
            StaleBackupAlertAction.CHOOSE_FOLDER
        !safFolder.hasPersistedReadWritePermission ||
            failureCategory == BackupOrchestrator.FAILURE_CATEGORY_FOLDER_PERMISSION ->
            StaleBackupAlertAction.REAUTHORIZE_FOLDER
        else -> StaleBackupAlertAction.BACKUP_NOW
    }

internal fun evaluateOverdueScheduleAlert(
    safFolder: SafFolderConfig?,
    scheduleConfig: BackupScheduleConfig,
    nowEpochMs: Long,
    resources: Resources? = null,
    recentRuns: List<BackupRunHistoryEntry> = emptyList(),
): StaleBackupAlert? {
    val expectedIntervalMs =
        when (scheduleConfig.frequency) {
            ScheduleFrequency.MANUAL -> return null
            ScheduleFrequency.DAILY -> DriveOAuthTokenTracker.MILLIS_PER_DAY
            ScheduleFrequency.WEEKLY -> 7L * DriveOAuthTokenTracker.MILLIS_PER_DAY
            ScheduleFrequency.MONTHLY -> BackupScheduler.MONTHLY_REPEAT_INTERVAL_DAYS * DriveOAuthTokenTracker.MILLIS_PER_DAY
        }

    val title = resolveString(resources, R.string.backup_stale_alert_overdue_title, "Backup overdue")
    if (safFolder == null) {
        return StaleBackupAlert(
            title = title,
            message =
                resolveString(
                    resources,
                    R.string.backup_stale_alert_no_folder_message,
                    "Choose a backup folder to start your scheduled backups.",
                ),
            action = StaleBackupAlertAction.CHOOSE_FOLDER,
            isCritical = false,
        )
    }

    val lastVerified = safFolder.lastVerifiedEpochMs
    if (lastVerified != null) {
        val latestSkippedEpochMs =
            recentRuns
                .filter {
                    it.trigger == BackupRunTrigger.SCHEDULED &&
                        it.outcome == BackupRunOutcome.SKIPPED_UNCHANGED
                }.maxOfOrNull { it.timestampEpochMs }
        val effectiveUpToDateEpochMs =
            if (latestSkippedEpochMs != null && latestSkippedEpochMs >= lastVerified) {
                latestSkippedEpochMs
            } else {
                lastVerified
            }
        if ((nowEpochMs - effectiveUpToDateEpochMs) <= expectedIntervalMs) return null
    }

    val message =
        if (lastVerified == null) {
            resolveString(
                resources,
                R.string.backup_stale_alert_never_verified_message,
                "No verified backup has been created yet for your scheduled backup.",
            )
        } else {
            resolveString(
                resources,
                R.string.backup_stale_alert_overdue_message,
                "Your latest verified backup is older than your scheduled interval. Back up now to stay protected.",
            )
        }
    return StaleBackupAlert(
        title = title,
        message = message,
        action = StaleBackupAlertAction.BACKUP_NOW,
        isCritical = false,
    )
}

private fun resolveString(
    resources: Resources?,
    resId: Int,
    fallback: String,
): String = resources?.getString(resId) ?: fallback

private fun resolveFormattedString(
    resources: Resources?,
    resId: Int,
    arg: String,
    fallback: String,
): String = resources?.getString(resId, arg) ?: fallback
