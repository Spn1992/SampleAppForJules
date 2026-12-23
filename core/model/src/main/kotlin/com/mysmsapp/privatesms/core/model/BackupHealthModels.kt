package com.mysmsapp.privatesms.core.model

/**
 * Coarse, privacy-safe health level for local/scheduled backups.
 */
enum class BackupHealthLevel {
    HEALTHY,
    WARNING,
    CRITICAL,
}

/**
 * Sanitized reason code describing a non-healthy backup state with zero PII,
 * folder URIs, file paths, or account identifiers.
 */
enum class BackupHealthIssueKind {
    NONE,
    FOLDER_PERMISSION_EXPIRED,
    SCHEDULED_RUN_FAILED,
    FOLDER_NOT_CONFIGURED,
    NEVER_VERIFIED,
    OVERDUE,
}

/**
 * Read-only, zero-PII snapshot of backup folder and schedule health shared across modules.
 */
data class BackupHealthSnapshot(
    val level: BackupHealthLevel = BackupHealthLevel.HEALTHY,
    val issueKind: BackupHealthIssueKind = BackupHealthIssueKind.NONE,
)

/**
 * Read-only provider exposing sanitized backup health status without introducing
 * direct feature-to-feature module dependencies.
 */
fun interface BackupHealthProvider {
    fun readBackupHealth(): BackupHealthSnapshot
}
