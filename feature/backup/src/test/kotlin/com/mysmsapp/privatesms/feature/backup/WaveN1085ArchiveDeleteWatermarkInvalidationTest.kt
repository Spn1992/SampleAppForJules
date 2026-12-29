package com.mysmsapp.privatesms.feature.backup

import android.os.Looper
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteAllOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1085ArchiveDeleteWatermarkInvalidationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Test
    fun deleteAllDriveBackups_clearsDriveWatermarkAndLastSyncedEpoch_andTriggersNextScheduledUpload() =
        runBlocking {
            val baseMs = 1_740_000_000_000L
            val safDir = tempFolder.newFolder("saf-drive-delete-all")
            val treeUri = "content://tree/drive-delete-all"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val driveClient = RecordingDriveSyncClient()
            val repo = createFakeRepo(treeUri, baseMs)
            val orchestrator = createOrchestrator(repo, storage, driveClient)

            // Initial manual run seeds both SAF and Drive watermarks + archives
            val initial = orchestrator.runBackupNow(nowEpochMs = baseMs, trigger = BackupRunTrigger.MANUAL)
            assertFalse(initial.skippedUnchanged)
            assertNotNull(repo.getLastDriveBackupWatermark())
            assertEquals(baseMs, repo.getDriveSyncStatus().lastSyncedEpochMs)
            assertEquals(1, driveClient.uploadCount.get())

            // Unchanged scheduled run skips
            val skipped = orchestrator.runBackupNow(nowEpochMs = baseMs + 10_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertTrue(skipped.skippedUnchanged)

            // Delete all Drive backups via ViewModel
            val viewModel = createViewModel(repo, storage, orchestrator, driveClient, nowEpochMs = baseMs + 20_000L)
            viewModel.onConfirmDeleteAllDriveBackupsAuthenticated(financeVerified = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)
            assertNull("Drive watermark must be cleared after delete-all", repo.getLastDriveBackupWatermark())
            assertNull("Drive lastSyncedEpochMs must be reset after delete-all", repo.getDriveSyncStatus().lastSyncedEpochMs)
            assertNull("UI driveStatus.lastSyncedEpochMs must be refreshed", viewModel.uiState.value.driveStatus.lastSyncedEpochMs)
            assertTrue(
                viewModel.uiState.value.driveRemoteArchives
                    .isEmpty(),
            )

            // Next scheduled run must upload to Drive instead of skipping
            val afterDelete = orchestrator.runBackupNow(nowEpochMs = baseMs + 30_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse("Scheduled run after delete-all must not skip", afterDelete.skippedUnchanged)
            assertEquals(2, driveClient.uploadCount.get())
        }

    @Test
    fun singleDriveDelete_clearsWatermarkOnLastNewestAndListFailure_preservesOnOlderAndDeleteFailure() {
        val baseMs = 1_741_000_000_000L
        val older = DriveRemoteArchive("id-old", "backup-old.psmsbak", 1024L, baseMs - 60_000L, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
        val newest = DriveRemoteArchive("id-new", "backup-new.psmsbak", 2048L, baseMs, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)

        // 1. Deleting older archive preserves watermark and lastSyncedEpochMs
        run {
            val driveClient = RecordingDriveSyncClient(initialArchives = listOf(newest, older))
            val repo = createFakeRepo("content://tree/d1", baseMs, driveWatermark = "wm-1")
            val viewModel = createViewModel(repo, null, null, driveClient, nowEpochMs = baseMs)
            viewModel.onDeleteDriveArchiveAuthenticated(older, financeVerified = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals("wm-1", repo.getLastDriveBackupWatermark())
            assertEquals(baseMs, repo.getDriveSyncStatus().lastSyncedEpochMs)
            assertEquals(baseMs, viewModel.uiState.value.driveStatus.lastSyncedEpochMs)
        }

        // 2. Deleting newest archive (with older remaining) clears watermark and reconciles lastSyncedEpochMs
        run {
            val driveClient = RecordingDriveSyncClient(initialArchives = listOf(newest, older))
            val repo = createFakeRepo("content://tree/d2", baseMs, driveWatermark = "wm-2")
            val viewModel = createViewModel(repo, null, null, driveClient, nowEpochMs = baseMs)
            viewModel.onDeleteDriveArchiveAuthenticated(newest, financeVerified = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertNull(repo.getLastDriveBackupWatermark())
            assertEquals(older.createdTimeEpochMs, repo.getDriveSyncStatus().lastSyncedEpochMs)
            assertEquals(older.createdTimeEpochMs, viewModel.uiState.value.driveStatus.lastSyncedEpochMs)
        }

        // 3. Deleting last remaining archive clears watermark and sets lastSyncedEpochMs = null
        run {
            val driveClient = RecordingDriveSyncClient(initialArchives = listOf(newest))
            val repo = createFakeRepo("content://tree/d3", baseMs, driveWatermark = "wm-3")
            val viewModel = createViewModel(repo, null, null, driveClient, nowEpochMs = baseMs)
            viewModel.onDeleteDriveArchiveAuthenticated(newest, financeVerified = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertNull(repo.getLastDriveBackupWatermark())
            assertNull(repo.getDriveSyncStatus().lastSyncedEpochMs)
            assertNull(viewModel.uiState.value.driveStatus.lastSyncedEpochMs)
        }

        // 4. Listing remaining archives fails after delete -> clears watermark fail-open
        run {
            val driveClient = RecordingDriveSyncClient(initialArchives = listOf(newest), failListRemaining = true)
            val repo = createFakeRepo("content://tree/d4", baseMs, driveWatermark = "wm-4")
            val viewModel = createViewModel(repo, null, null, driveClient, nowEpochMs = baseMs)
            viewModel.onDeleteDriveArchiveAuthenticated(newest, financeVerified = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertNull(repo.getLastDriveBackupWatermark())
        }

        // 5. Failed delete leaves watermark and lastSyncedEpochMs intact
        run {
            val driveClient = RecordingDriveSyncClient(initialArchives = listOf(newest), failDelete = true)
            val repo = createFakeRepo("content://tree/d5", baseMs, driveWatermark = "wm-5")
            val viewModel = createViewModel(repo, null, null, driveClient, nowEpochMs = baseMs)
            viewModel.onDeleteDriveArchiveAuthenticated(newest, financeVerified = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals("wm-5", repo.getLastDriveBackupWatermark())
            assertEquals(baseMs, repo.getDriveSyncStatus().lastSyncedEpochMs)
        }
    }

    @Test
    fun primarySafDelete_clearsWatermarkReconcilesMetadataAndTriggersNextScheduledBackup() =
        runBlocking {
            val baseMs = 1_742_000_000_000L
            val safDir = tempFolder.newFolder("saf-primary-delete")
            val treeUri = "content://tree/primary-saf"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val repo = createFakeRepo(treeUri, baseMs, driveEnabled = false)
            val orchestrator = createOrchestrator(repo, storage, RecordingDriveSyncClient())

            // Create two archives so we can test deleting newest vs last
            val firstRun = orchestrator.runBackupNow(nowEpochMs = baseMs, trigger = BackupRunTrigger.MANUAL)
            val secondRun = orchestrator.runBackupNow(nowEpochMs = baseMs + 60_000L, trigger = BackupRunTrigger.MANUAL)
            assertFalse(firstRun.skippedUnchanged)
            assertFalse(secondRun.skippedUnchanged)
            assertNotNull(repo.getLastSafBackupWatermark())
            assertEquals(secondRun.safResult.writtenEntry.name, repo.getSafFolderConfig()?.lastArchiveFileName)

            val viewModel = createViewModel(repo, storage, orchestrator, RecordingDriveSyncClient(), nowEpochMs = baseMs + 70_000L)
            viewModel.onOpenSafRestorePicker(treeUri)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Delete newest archive -> watermark cleared, SafFolderConfig reconciled to remaining older archive
            viewModel.onDeleteSafArchiveAuthenticated(secondRun.safResult.writtenEntry, financeVerified = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertNull("Deleting newest primary SAF archive must clear watermark", repo.getLastSafBackupWatermark())
            assertEquals(firstRun.safResult.writtenEntry.name, repo.getSafFolderConfig()?.lastArchiveFileName)
            assertEquals(
                firstRun.safResult.writtenEntry.name,
                viewModel.uiState.value.safFolder
                    ?.lastArchiveFileName,
            )

            // Delete last remaining archive -> SafFolderConfig metadata cleared to null
            viewModel.onDeleteSafArchiveAuthenticated(firstRun.safResult.writtenEntry, financeVerified = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertNull(repo.getLastSafBackupWatermark())
            assertNull(repo.getSafFolderConfig()?.lastArchiveFileName)
            assertNull(repo.getSafFolderConfig()?.lastArchiveSizeBytes)
            assertNull(repo.getSafFolderConfig()?.lastVerifiedEpochMs)
            assertNull(
                viewModel.uiState.value.safFolder
                    ?.lastArchiveFileName,
            )

            // Next scheduled run must export a fresh SAF archive instead of skipping
            val nextScheduled = orchestrator.runBackupNow(nowEpochMs = baseMs + 120_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse("Scheduled run after primary SAF delete must not skip", nextScheduled.skippedUnchanged)
            assertEquals(1, storage.listBackups(treeUri).size)
        }

    @Test
    fun nonPrimarySafDelete_andFailedPrimarySafDelete_preservePrimaryWatermarkAndMetadata() {
        val baseMs = 1_743_000_000_000L
        val primaryTreeUri = "content://tree/primary-folder"
        val secondaryTreeUri = "content://tree/secondary-restore-folder"
        val secondaryDir = tempFolder.newFolder("saf-secondary-folder")
        val gateway =
            DirectoryBackedSafTreeGateway(secondaryDir).apply {
                grantPersistablePermission(secondaryTreeUri)
            }
        val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
        val secondarySession = gateway.openArchiveOutputStream(secondaryTreeUri, "secondary-backup.psmsbak", baseMs)
        secondarySession.outputStream.use { it.write("dummy".toByteArray()) }
        val secondaryArchive = secondarySession.complete()

        val initialSafConfig =
            SafFolderConfig(
                treeUri = primaryTreeUri,
                displayPath = "Primary",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
                lastVerifiedEpochMs = baseMs,
                lastArchiveSizeBytes = 4096L,
                lastArchiveFileName = "primary-latest.psmsbak",
            )
        val repo =
            WatermarkTrackingFakeBackupConfigRepository(
                safFolderConfig = initialSafConfig,
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, skipScheduledIfUnchanged = true),
            ).apply {
                updateLastSafBackupWatermark("primary-wm-intact")
            }

        val viewModel = createViewModel(repo, storage, null, RecordingDriveSyncClient(), nowEpochMs = baseMs)
        // Open secondary restore-picker folder and delete from it
        viewModel.onOpenSafRestorePicker(secondaryTreeUri)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        viewModel.onDeleteSafArchiveAuthenticated(secondaryArchive, financeVerified = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)
        assertEquals("primary-wm-intact", repo.getLastSafBackupWatermark())
        assertEquals(initialSafConfig, repo.getSafFolderConfig())
        assertEquals(initialSafConfig, viewModel.uiState.value.safFolder)

        // Failed delete on primary folder (permission missing) must also preserve watermark and metadata
        viewModel.onOpenSafRestorePicker(primaryTreeUri)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val primaryArchive = SafArchiveEntry("primary-latest.psmsbak", "content://saf/primary-latest", 4096L, baseMs)
        viewModel.onDeleteSafArchiveAuthenticated(primaryArchive, financeVerified = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
        assertEquals("primary-wm-intact", repo.getLastSafBackupWatermark())
        assertEquals(initialSafConfig, repo.getSafFolderConfig())
    }

    private fun createFakeRepo(
        treeUri: String,
        baseMs: Long,
        driveEnabled: Boolean = true,
        driveWatermark: String? = null,
    ): FakeBackupConfigRepository =
        WatermarkTrackingFakeBackupConfigRepository(
            safFolderConfig =
                SafFolderConfig(
                    treeUri = treeUri,
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            driveSyncStatus =
                DriveSyncStatus(
                    enabled = driveEnabled,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    lastSyncedEpochMs = if (driveWatermark != null) baseMs else null,
                    lastErrorType = DriveOAuthErrorType.NONE,
                ),
            scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, skipScheduledIfUnchanged = true),
            driveAccessToken = "valid-drive-token",
        ).apply {
            networkAvailable = true
            wifiConnected = true
            if (driveWatermark != null) {
                updateLastDriveBackupWatermark(driveWatermark)
            }
        }

    private fun createOrchestrator(
        repo: FakeBackupConfigRepository,
        storage: SafBackupStorage,
        driveClient: DriveSyncClient,
    ): BackupOrchestrator =
        BackupOrchestrator(
            configRepository = repo,
            safStorage = storage,
            driveSyncClient = driveClient,
            logger = PrivacySafeLogger(),
            argon2Config = fastArgon2,
            dispatcherProvider = immediateDispatchers,
        )

    private fun createViewModel(
        repo: FakeBackupConfigRepository,
        storage: SafBackupStorage?,
        orchestrator: BackupOrchestrator?,
        driveClient: DriveSyncClient,
        nowEpochMs: Long,
    ): BackupSettingsViewModel {
        val resolvedStorage =
            storage ?: SafBackupStorage(
                gateway = DirectoryBackedSafTreeGateway(tempFolder.newFolder()),
                logger = PrivacySafeLogger(),
            )
        val resolvedOrchestrator = orchestrator ?: createOrchestrator(repo, resolvedStorage, driveClient)
        return BackupSettingsViewModel(
            configRepository = repo,
            orchestrator = resolvedOrchestrator,
            restoreManager =
                BackupRestoreManager(
                    store = InMemorySmsRestoreStore(),
                    logger = PrivacySafeLogger(),
                ),
            driveSyncClient = driveClient,
            safStorage = storage,
            options =
                BackupSettingsViewModelOptions(
                    isDriveSupportedOverride = true,
                    clockEpochMs = { nowEpochMs },
                    ioDispatcher = Dispatchers.Unconfined,
                ),
        )
    }
}

private class WatermarkTrackingFakeBackupConfigRepository(
    safFolderConfig: SafFolderConfig? = null,
    driveSyncStatus: DriveSyncStatus = DriveSyncStatus(),
    scheduleConfig: BackupScheduleConfig = BackupScheduleConfig(),
    driveAccessToken: String? = "valid-oauth-token",
) : FakeBackupConfigRepository(
        safFolderConfig = safFolderConfig,
        driveSyncStatus = driveSyncStatus,
        scheduleConfig = scheduleConfig,
        driveAccessToken = driveAccessToken,
    ) {
    private var lastSafWatermark: String? = null
    private var lastDriveWatermark: String? = null

    override fun getLastSafBackupWatermark(): String? = lastSafWatermark

    override fun updateLastSafBackupWatermark(watermark: String?) {
        lastSafWatermark = watermark
    }

    override fun getLastDriveBackupWatermark(): String? = lastDriveWatermark

    override fun updateLastDriveBackupWatermark(watermark: String?) {
        lastDriveWatermark = watermark
    }

    override suspend fun computePreExportChangeWatermark(
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
    ): String = "fake-watermark-${messages.size}"
}

private class RecordingDriveSyncClient(
    initialArchives: List<DriveRemoteArchive> = emptyList(),
    private val failDelete: Boolean = false,
    private val failListRemaining: Boolean = false,
) : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = true
    val archives = initialArchives.toMutableList()
    val uploadCount = AtomicInteger(0)

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome {
        val bytesRead = openArchiveStream().use { it.readBytes().size }
        check(bytesRead >= 0)
        val count = uploadCount.incrementAndGet()
        archives.add(
            DriveRemoteArchive(
                fileId = "uploaded-$count",
                name = fileName,
                sizeBytes = archiveSizeBytes,
                createdTimeEpochMs = System.currentTimeMillis(),
                scopeMode = scopeMode,
            ),
        )
        return DriveUploadOutcome.Success(
            fileId = "uploaded-$count",
            folderId = "folder-1",
            rotatedOutCount = 0,
            sizeBytes = archiveSizeBytes,
        )
    }

    override suspend fun listRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveArchiveListOutcome =
        if (failListRemaining) {
            DriveArchiveListOutcome.Failure(DriveOAuthErrorType.NETWORK_UNAVAILABLE, "list_failed")
        } else {
            DriveArchiveListOutcome.Success(archives.toList())
        }

    override suspend fun deleteRemoteArchive(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): DriveDeleteOutcome {
        if (failDelete) return DriveDeleteOutcome.Failure(DriveOAuthErrorType.NETWORK_UNAVAILABLE, "delete_failed")
        archives.removeAll { it.fileId == fileId }
        return DriveDeleteOutcome.Success(fileId)
    }

    override suspend fun deleteAllRemoteBackups(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveDeleteAllOutcome {
        val count = archives.size
        archives.clear()
        return DriveDeleteAllOutcome.Success(deletedArchiveCount = count, deletedBlobCount = 0)
    }
}
