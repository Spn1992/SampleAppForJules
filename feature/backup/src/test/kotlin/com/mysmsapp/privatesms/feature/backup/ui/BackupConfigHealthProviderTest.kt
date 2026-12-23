package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.BackupHealthIssueKind
import com.mysmsapp.privatesms.core.model.BackupHealthLevel
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunDestination
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunHistoryEntry
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupConfigHealthProviderTest {
    private val nowMs = 1_750_000_000_000L

    @Test
    fun `manual schedule with no folder reports healthy`() {
        val provider =
            BackupConfigHealthProvider(
                configRepository =
                    FakeBackupHealthConfigRepo(
                        schedule = BackupScheduleConfig(frequency = ScheduleFrequency.MANUAL),
                    ),
                nowEpochMsProvider = { nowMs },
            )

        val snapshot = provider.readBackupHealth()

        assertEquals(BackupHealthLevel.HEALTHY, snapshot.level)
        assertEquals(BackupHealthIssueKind.NONE, snapshot.issueKind)
    }

    @Test
    fun `expired SAF folder permission reports critical FOLDER_PERMISSION_EXPIRED`() {
        val provider =
            BackupConfigHealthProvider(
                configRepository =
                    FakeBackupHealthConfigRepo(
                        safFolder =
                            SafFolderConfig(
                                treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
                                displayPath = "PrivateBackups",
                                providerType = SafProviderType.LOCAL_STORAGE,
                                hasPersistedReadWritePermission = false,
                                lastVerifiedEpochMs = nowMs - 1_000L,
                            ),
                        schedule = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                    ),
                nowEpochMsProvider = { nowMs },
            )

        val snapshot = provider.readBackupHealth()

        assertEquals(BackupHealthLevel.CRITICAL, snapshot.level)
        assertEquals(BackupHealthIssueKind.FOLDER_PERMISSION_EXPIRED, snapshot.issueKind)
    }

    @Test
    fun `latest failed scheduled run reports critical SCHEDULED_RUN_FAILED`() {
        val provider =
            BackupConfigHealthProvider(
                configRepository =
                    FakeBackupHealthConfigRepo(
                        safFolder =
                            SafFolderConfig(
                                treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
                                displayPath = "PrivateBackups",
                                providerType = SafProviderType.LOCAL_STORAGE,
                                hasPersistedReadWritePermission = true,
                                lastVerifiedEpochMs = nowMs - 1_000L,
                            ),
                        schedule = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                        runs =
                            listOf(
                                BackupRunHistoryEntry(
                                    timestampEpochMs = nowMs - 500L,
                                    trigger = BackupRunTrigger.SCHEDULED,
                                    destination = BackupRunDestination.SAF,
                                    outcome = BackupRunOutcome.FAILED,
                                    failureCategory = "io_error",
                                ),
                            ),
                    ),
                nowEpochMsProvider = { nowMs },
            )

        val snapshot = provider.readBackupHealth()

        assertEquals(BackupHealthLevel.CRITICAL, snapshot.level)
        assertEquals(BackupHealthIssueKind.SCHEDULED_RUN_FAILED, snapshot.issueKind)
    }

    @Test
    fun `scheduled backup with missing folder reports warning FOLDER_NOT_CONFIGURED`() {
        val provider =
            BackupConfigHealthProvider(
                configRepository =
                    FakeBackupHealthConfigRepo(
                        safFolder = null,
                        schedule = BackupScheduleConfig(frequency = ScheduleFrequency.WEEKLY),
                    ),
                nowEpochMsProvider = { nowMs },
            )

        val snapshot = provider.readBackupHealth()

        assertEquals(BackupHealthLevel.WARNING, snapshot.level)
        assertEquals(BackupHealthIssueKind.FOLDER_NOT_CONFIGURED, snapshot.issueKind)
    }

    @Test
    fun `scheduled backup never verified reports warning NEVER_VERIFIED`() {
        val provider =
            BackupConfigHealthProvider(
                configRepository =
                    FakeBackupHealthConfigRepo(
                        safFolder =
                            SafFolderConfig(
                                treeUri = "content://tree/backup",
                                displayPath = "Backups",
                                providerType = SafProviderType.LOCAL_STORAGE,
                                hasPersistedReadWritePermission = true,
                                lastVerifiedEpochMs = null,
                            ),
                        schedule = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                    ),
                nowEpochMsProvider = { nowMs },
            )

        val snapshot = provider.readBackupHealth()

        assertEquals(BackupHealthLevel.WARNING, snapshot.level)
        assertEquals(BackupHealthIssueKind.NEVER_VERIFIED, snapshot.issueKind)
    }

    @Test
    fun `overdue verified backup reports warning OVERDUE`() {
        val provider =
            BackupConfigHealthProvider(
                configRepository =
                    FakeBackupHealthConfigRepo(
                        safFolder =
                            SafFolderConfig(
                                treeUri = "content://tree/backup",
                                displayPath = "Backups",
                                providerType = SafProviderType.LOCAL_STORAGE,
                                hasPersistedReadWritePermission = true,
                                lastVerifiedEpochMs = nowMs - (3L * DriveOAuthTokenTracker.MILLIS_PER_DAY),
                            ),
                        schedule = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                    ),
                nowEpochMsProvider = { nowMs },
            )

        val snapshot = provider.readBackupHealth()

        assertEquals(BackupHealthLevel.WARNING, snapshot.level)
        assertEquals(BackupHealthIssueKind.OVERDUE, snapshot.issueKind)
    }

    private class FakeBackupHealthConfigRepo(
        private var safFolder: SafFolderConfig? = null,
        private var schedule: BackupScheduleConfig = BackupScheduleConfig(),
        private val runs: List<BackupRunHistoryEntry> = emptyList(),
    ) : BackupConfigRepository {
        override fun getSafFolderConfig(): SafFolderConfig? = safFolder

        override fun updateSafFolderConfig(config: SafFolderConfig?) {
            safFolder = config
        }

        override fun getDriveSyncStatus(): DriveSyncStatus = DriveSyncStatus()

        override fun updateDriveSyncStatus(status: DriveSyncStatus) = Unit

        override fun getScheduleConfig(): BackupScheduleConfig = schedule

        override fun updateScheduleConfig(config: BackupScheduleConfig) {
            schedule = config
        }

        override fun getBackupRunHistory(): List<BackupRunHistoryEntry> = runs

        override fun getPassphraseChars(): CharArray = CharArray(0)

        override fun getPrintableRecoveryKey(): String = ""

        override fun getDriveAccessToken(): String? = null

        override fun updateDriveAccessToken(token: String?) = Unit

        override fun isUnmeteredWifiConnected(): Boolean = true

        override fun isNetworkAvailable(): Boolean = true

        override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload = error("Unused in health provider unit tests")
    }
}
