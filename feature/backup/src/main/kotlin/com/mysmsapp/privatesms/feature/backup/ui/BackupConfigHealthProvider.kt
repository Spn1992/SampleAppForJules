package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.BackupHealthIssueKind
import com.mysmsapp.privatesms.core.model.BackupHealthLevel
import com.mysmsapp.privatesms.core.model.BackupHealthProvider
import com.mysmsapp.privatesms.core.model.BackupHealthSnapshot
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository

/**
 * Evaluates live backup folder permission and schedule health from [BackupConfigRepository]
 * via [evaluateStaleBackupAlert], returning a sanitized [BackupHealthSnapshot] with zero PII
 * or folder paths.
 */
class BackupConfigHealthProvider(
    private val configRepository: BackupConfigRepository,
    private val nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
) : BackupHealthProvider {
    override fun readBackupHealth(): BackupHealthSnapshot {
        val safFolder = configRepository.getSafFolderConfig()
        val scheduleConfig = configRepository.getScheduleConfig()
        val recentRuns = configRepository.getBackupRunHistory()
        val alert =
            evaluateStaleBackupAlert(
                safFolder = safFolder,
                scheduleConfig = scheduleConfig,
                recentRuns = recentRuns,
                nowEpochMs = nowEpochMsProvider(),
                resources = null,
            ) ?: return BackupHealthSnapshot(
                level = BackupHealthLevel.HEALTHY,
                issueKind = BackupHealthIssueKind.NONE,
            )

        val level =
            if (alert.isCritical) {
                BackupHealthLevel.CRITICAL
            } else {
                BackupHealthLevel.WARNING
            }
        val issueKind =
            when {
                safFolder != null && !safFolder.hasPersistedReadWritePermission ->
                    BackupHealthIssueKind.FOLDER_PERMISSION_EXPIRED
                alert.isCritical ->
                    BackupHealthIssueKind.SCHEDULED_RUN_FAILED
                safFolder == null ->
                    BackupHealthIssueKind.FOLDER_NOT_CONFIGURED
                safFolder.lastVerifiedEpochMs == null ->
                    BackupHealthIssueKind.NEVER_VERIFIED
                else ->
                    BackupHealthIssueKind.OVERDUE
            }
        return BackupHealthSnapshot(
            level = level,
            issueKind = issueKind,
        )
    }
}
