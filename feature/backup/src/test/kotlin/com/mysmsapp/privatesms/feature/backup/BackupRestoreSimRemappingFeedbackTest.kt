package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeMetadataKeys
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.RestoreStagingDirectoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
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
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRestoreSimRemappingFeedbackTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Test
    fun androidSimMetadataProvider_reportsMissingAndGrantedPhoneStatePermission() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(application)
        val provider = AndroidBackupSimMetadataProvider(application)

        shadowApp.denyPermissions(Manifest.permission.READ_PHONE_STATE)
        val deniedSnapshot = provider.loadActiveSimSubscriptionsSnapshot()
        assertFalse(deniedSnapshot.hasPhoneStatePermission)
        assertTrue(deniedSnapshot.activeSims.isEmpty())

        shadowApp.grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val grantedSnapshot = provider.loadActiveSimSubscriptionsSnapshot()
        assertTrue(grantedSnapshot.hasPhoneStatePermission)
    }

    @Test
    fun evaluateSimRemapping_coversAllReportStates() {
        val sourceSims =
            listOf(
                SimSubscriptionBackupRecord(11, 0, "Jio", "Jio", "899100001"),
                SimSubscriptionBackupRecord(22, 1, "Airtel", "Airtel", "899100002"),
            )

        assertEquals(
            RestoreSimRemappingState.NOT_APPLICABLE,
            evaluateSimRemapping(emptyList(), BackupSimSubscriptionsSnapshot(emptyList(), hasPhoneStatePermission = false)).state,
        )
        assertEquals(
            RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION,
            evaluateSimRemapping(sourceSims, BackupSimSubscriptionsSnapshot(emptyList(), hasPhoneStatePermission = false)).state,
        )
        assertEquals(
            RestoreSimRemappingState.FALLBACK_NO_ACTIVE_SIMS,
            evaluateSimRemapping(sourceSims, BackupSimSubscriptionsSnapshot(emptyList(), hasPhoneStatePermission = true)).state,
        )

        val sameTargetReport =
            evaluateSimRemapping(sourceSims, BackupSimSubscriptionsSnapshot(sourceSims, hasPhoneStatePermission = true))
        assertEquals(RestoreSimRemappingState.MATCHED_NO_REMAP_NEEDED, sameTargetReport.state)
        assertEquals(0, sameTargetReport.remappedSimCount)
        assertEquals(2, sameTargetReport.matchedSimCount)

        val remappedTarget =
            listOf(
                SimSubscriptionBackupRecord(41, 1, "Jio 5G", "Jio Target", "899100001"),
                SimSubscriptionBackupRecord(52, 0, "Airtel 5G", "Airtel Target", "899100002"),
            )
        val remappedReport =
            evaluateSimRemapping(sourceSims, BackupSimSubscriptionsSnapshot(remappedTarget, hasPhoneStatePermission = true))
        assertEquals(RestoreSimRemappingState.REMAPPED, remappedReport.state)
        assertEquals(2, remappedReport.remappedSimCount)
        assertEquals(0, remappedReport.unmatchedSimCount)
        assertEquals(2, remappedReport.mappings.size)

        val unmatchedTarget =
            listOf(
                SimSubscriptionBackupRecord(99, 2, "Other", "Other", "899999999"),
            )
        val unmatchedReport =
            evaluateSimRemapping(sourceSims, BackupSimSubscriptionsSnapshot(unmatchedTarget, hasPhoneStatePermission = true))
        assertEquals(RestoreSimRemappingState.FALLBACK_UNMATCHED, unmatchedReport.state)
        assertEquals(2, unmatchedReport.unmatchedSimCount)
    }

    @Test
    fun restoreManager_surfacesMissingPermissionAndLiveRefreshInPreviewAndCompleted() =
        runBlocking {
            val sourceSims =
                listOf(
                    SimSubscriptionBackupRecord(11, 0, "Jio", "Jio", "899100001"),
                    SimSubscriptionBackupRecord(22, 1, "Airtel", "Airtel", "899100002"),
                )
            val targetSims =
                listOf(
                    SimSubscriptionBackupRecord(41, 1, "Jio 5G", "Jio 5G", "899100001"),
                    SimSubscriptionBackupRecord(52, 0, "Airtel 5G", "Airtel 5G", "899100002"),
                )
            val passphrase = "sim-feedback-passphrase-2026!".toCharArray()
            val archiveBytes = createDualSimArchiveBytes("saf_sim_feedback", passphrase, sourceSims)

            var hasPermission = false
            val restoreManager =
                BackupRestoreManager(
                    store = InMemorySmsRestoreStore(),
                    logger = PrivacySafeLogger(),
                    simMetadataProvider =
                        object : BackupSimMetadataProvider {
                            override fun loadActiveSimSubscriptions() = if (hasPermission) targetSims else emptyList()

                            override fun loadActiveSimSubscriptionsSnapshot() =
                                BackupSimSubscriptionsSnapshot(loadActiveSimSubscriptions(), hasPermission)
                        },
                )

            val previewOutcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    requirePreview = true,
                )
            val preview = (previewOutcome as RestoreOutcome.PreviewReady).preview
            assertEquals(2, preview.simSubscriptions.size)
            assertEquals(RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION, preview.simRemappingReport.state)

            val completedWithoutPerm =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed
            assertEquals(RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION, completedWithoutPerm.simRemappingReport.state)

            hasPermission = true
            val refreshed = restoreManager.evaluateSimRemappingPreview(preview.simSubscriptions)
            assertEquals(RestoreSimRemappingState.REMAPPED, refreshed.state)
            assertEquals(2, refreshed.remappedSimCount)

            val completedWithPerm =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed
            assertEquals(RestoreSimRemappingState.REMAPPED, completedWithPerm.simRemappingReport.state)
            assertEquals(2, completedWithPerm.simRemappingReport.remappedSimCount)
        }

    @Test
    fun viewModel_dismissRestoreSummaryClearsSummaryAndSimReport() =
        runBlocking {
            val sourceSims =
                listOf(
                    SimSubscriptionBackupRecord(11, 0, "Jio", "Jio", "899100001"),
                )
            val targetSims =
                listOf(
                    SimSubscriptionBackupRecord(41, 1, "Jio 5G", "Jio 5G", "899100001"),
                )
            val passphrase = "vm-dismiss-passphrase-2026!".toCharArray()
            val archiveBytes = createDualSimArchiveBytes("saf_vm_dismiss", passphrase, sourceSims)

            val restoreManager =
                BackupRestoreManager(
                    store = InMemorySmsRestoreStore(),
                    logger = PrivacySafeLogger(),
                    simMetadataProvider = BackupSimMetadataProvider { targetSims },
                )
            val viewModel = createTestViewModel(restoreManager, archiveBytes)

            viewModel.onRestoreArchiveUriSelected(uriString = "content://test/archive", displayName = "backup.psmsbak")
            viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.copyOf()))
            waitUntilCondition { viewModel.uiState.value.pendingRestorePreview != null }

            assertEquals(
                RestoreSimRemappingState.REMAPPED,
                viewModel.uiState.value.pendingRestorePreview
                    ?.preview
                    ?.simRemappingReport
                    ?.state,
            )

            viewModel.onConfirmRestorePreview()
            waitUntilCondition { viewModel.uiState.value.lastRestoreSummary != null }

            assertNotNull(viewModel.uiState.value.lastRestoreSummary)
            assertEquals(
                RestoreSimRemappingState.REMAPPED,
                viewModel.uiState.value.lastRestoreSimRemappingReport
                    ?.state,
            )

            viewModel.onDismissRestoreSummary()
            assertNull(viewModel.uiState.value.lastRestoreSummary)
            assertNull(viewModel.uiState.value.lastRestoreOrganizationCounts)
            assertNull(viewModel.uiState.value.lastRestoreSimRemappingReport)
        }

    @Test
    fun viewModel_refreshRestorePreviewSimRemappingUpdatesAfterPermissionGranted() =
        runBlocking {
            val sourceSims =
                listOf(
                    SimSubscriptionBackupRecord(11, 0, "Jio", "Jio", "899100001"),
                )
            val targetSims =
                listOf(
                    SimSubscriptionBackupRecord(41, 1, "Jio 5G", "Jio 5G", "899100001"),
                )
            val passphrase = "vm-refresh-passphrase-2026!".toCharArray()
            val archiveBytes = createDualSimArchiveBytes("saf_vm_refresh", passphrase, sourceSims)

            var granted = false
            val restoreManager =
                BackupRestoreManager(
                    store = InMemorySmsRestoreStore(),
                    logger = PrivacySafeLogger(),
                    simMetadataProvider =
                        object : BackupSimMetadataProvider {
                            override fun loadActiveSimSubscriptions(): List<SimSubscriptionBackupRecord> =
                                if (granted) targetSims else emptyList()

                            override fun loadActiveSimSubscriptionsSnapshot(): BackupSimSubscriptionsSnapshot =
                                BackupSimSubscriptionsSnapshot(
                                    activeSims = if (granted) targetSims else emptyList(),
                                    hasPhoneStatePermission = granted,
                                )
                        },
                )
            val viewModel = createTestViewModel(restoreManager, archiveBytes)

            viewModel.onRestoreArchiveUriSelected(uriString = "content://test/archive", displayName = "backup.psmsbak")
            viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.copyOf()))
            waitUntilCondition { viewModel.uiState.value.pendingRestorePreview != null }

            assertEquals(
                RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION,
                viewModel.uiState.value.pendingRestorePreview
                    ?.preview
                    ?.simRemappingReport
                    ?.state,
            )

            granted = true
            viewModel.onRefreshRestorePreviewSimRemapping()
            waitUntilCondition {
                viewModel.uiState.value.pendingRestorePreview
                    ?.preview
                    ?.simRemappingReport
                    ?.state == RestoreSimRemappingState.REMAPPED
            }
            assertEquals(
                1,
                viewModel.uiState.value.pendingRestorePreview
                    ?.preview
                    ?.simRemappingReport
                    ?.remappedSimCount,
            )
        }

    @Test
    fun simRemapper_remapsAwayModeDisabledSubsAndThreadPinnedSimWithCleanFallback() {
        val sourceSims =
            listOf(
                SimSubscriptionBackupRecord(11, 0, "Jio", "Jio", "899100001"),
                SimSubscriptionBackupRecord(22, 1, "Airtel", "Airtel", "899100002"),
            )
        val dualTargetSims =
            listOf(
                SimSubscriptionBackupRecord(41, 1, "Jio 5G", "Jio 5G", "899100001"),
                SimSubscriptionBackupRecord(52, 0, "Airtel 5G", "Airtel 5G", "899100002"),
            )
        val dualRemapper = SimSubscriptionRemapper(sourceSims = sourceSims, targetSims = dualTargetSims)
        val remappedSettings =
            dualRemapper.remapSettings(
                mapOf(
                    AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS to "22, 11",
                    AwayModeMetadataKeys.KEY_ENABLED to "true",
                ),
            )
        assertEquals("41,52", remappedSettings[AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS])
        assertEquals("true", remappedSettings[AwayModeMetadataKeys.KEY_ENABLED])

        val pinnedRecord = ThreadCustomizationBackupRecord(threadKey = "addr:+919800001111", pinnedSubscriptionId = 11)
        assertEquals(41, dualRemapper.remapThreadCustomizationRecord(pinnedRecord).pinnedSubscriptionId)
        val legacyRecord = ThreadCustomizationBackupRecord(threadKey = "addr:+919800002222", customGroupName = "Family")
        assertNull(dualRemapper.remapThreadCustomizationRecord(legacyRecord).pinnedSubscriptionId)

        val singleSimTarget = listOf(SimSubscriptionBackupRecord(41, 0, "Jio 5G", "Jio 5G", "899100001"))
        val singleSimRemapper = SimSubscriptionRemapper(sourceSims = sourceSims, targetSims = singleSimTarget)
        val partialSettings =
            singleSimRemapper.remapSettings(mapOf(AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS to "11,22"))
        assertEquals("22,41", partialSettings[AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS])
        val unmatchedThread = ThreadCustomizationBackupRecord(threadKey = "addr:+919800003333", pinnedSubscriptionId = 22)
        assertEquals(22, singleSimRemapper.remapThreadCustomizationRecord(unmatchedThread).pinnedSubscriptionId)

        val emptyTargetRemapper = SimSubscriptionRemapper(sourceSims = sourceSims, targetSims = emptyList())
        assertEquals(
            "11,22",
            emptyTargetRemapper.remapSettings(
                mapOf(AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS to "11,22"),
            )[AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS],
        )
        assertEquals(11, emptyTargetRemapper.remapThreadCustomizationRecord(pinnedRecord).pinnedSubscriptionId)
    }

    @Test
    fun restoreManager_remapsAwayModeDisabledSubsAndThreadSimAcrossDevices() =
        runBlocking {
            val sourceSims =
                listOf(
                    SimSubscriptionBackupRecord(11, 0, "Jio", "Jio", "899100001"),
                    SimSubscriptionBackupRecord(22, 1, "Airtel", "Airtel", "899100002"),
                )
            val targetSims =
                listOf(
                    SimSubscriptionBackupRecord(41, 1, "Jio 5G", "Jio 5G", "899100001"),
                    SimSubscriptionBackupRecord(52, 0, "Airtel 5G", "Airtel 5G", "899100002"),
                )
            val passphrase = "away-thread-sim-remap-2026!".toCharArray()
            val archiveBytes =
                createDualSimArchiveBytes(
                    folderName = "saf_away_thread_sim_remap",
                    passphrase = passphrase,
                    sourceSims = sourceSims,
                    settings = mapOf(AwayModeMetadataKeys.KEY_ENABLED to "true", AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS to "11,22"),
                    threadCustomizations =
                        listOf(
                            ThreadCustomizationBackupRecord(threadKey = "addr:+919800000011", pinnedSubscriptionId = 11),
                            ThreadCustomizationBackupRecord(threadKey = "addr:+919800000022", customGroupName = "Legacy Thread"),
                        ),
                )

            val baseStore = InMemorySmsRestoreStore()
            val captured = mutableListOf<ThreadCustomizationBackupRecord>()
            val capturingStore =
                object : SmsRestoreStore by baseStore {
                    override suspend fun restoreThreadCustomizationsBatch(
                        customizations: List<ThreadCustomizationBackupRecord>,
                        resolveThreadIdByNormalizedAddress: (String) -> Long?,
                    ): Int {
                        captured.addAll(customizations)
                        return customizations.size
                    }
                }
            val restoreManager =
                BackupRestoreManager(capturingStore, PrivacySafeLogger(), simMetadataProvider = BackupSimMetadataProvider { targetSims })
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertEquals(RestoreSimRemappingState.REMAPPED, outcome.simRemappingReport.state)
            assertEquals("41,52", baseStore.restoredSettings()[AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS])
            val byKey = captured.associateBy { it.threadKey }
            assertEquals(41, byKey["addr:+919800000011"]?.pinnedSubscriptionId)
            assertNull(byKey["addr:+919800000022"]?.pinnedSubscriptionId)
        }

    private suspend fun createDualSimArchiveBytes(
        folderName: String,
        passphrase: CharArray,
        sourceSims: List<SimSubscriptionBackupRecord>,
        settings: Map<String, String> = emptyMap(),
        threadCustomizations: List<ThreadCustomizationBackupRecord> = emptyList(),
    ): ByteArray {
        val safRoot = tempFolder.newFolder(folderName)
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val logger = PrivacySafeLogger()
        val gateway = DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }
        val safStorage = SafBackupStorage(gateway, logger)
        val payload =
            BackupPayload(
                createdAtEpochMs = 1_765_000_000_000L,
                messages =
                    listOf(
                        SmsMessageRecord(
                            address = "+919800000011",
                            timestampEpochMs = 1_765_000_001_000L,
                            body = "Dual SIM message",
                            isIncoming = true,
                            simSlot = 11,
                        ),
                    ),
            )
        val baseSource = StreamingBackupDataSource.fromPayload(payload)
        val streamingSource =
            object : StreamingBackupDataSource by baseSource {
                override suspend fun loadSimSubscriptions(): List<SimSubscriptionBackupRecord> = sourceSims

                override suspend fun loadSettings(): Map<String, String> = settings

                override fun threadCustomizations(): Flow<ThreadCustomizationBackupRecord> = flowOf(*threadCustomizations.toTypedArray())
            }
        val configRepo =
            InMemoryBackupConfigRepo(
                safConfig =
                    SafFolderConfig(
                        treeUri = treeUri,
                        displayPath = "Documents/PrivateSMS",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
                passphrase = passphrase,
                streamingSource = streamingSource,
            )
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                argon2Config = fastArgon2,
            )
        val runResult = orchestrator.runBackupNow(nowEpochMs = 1_765_000_000_000L)
        return gateway.openArchiveInputStream(treeUri, runResult.safResult.writtenEntry.name).use { it.readBytes() }
    }

    private fun createTestViewModel(
        restoreManager: BackupRestoreManager,
        archiveBytes: ByteArray,
    ): BackupSettingsViewModel {
        val safDir = tempFolder.newFolder()
        val logger = PrivacySafeLogger()
        val configRepo =
            InMemoryBackupConfigRepo(
                safConfig =
                    SafFolderConfig(
                        treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
                        displayPath = "Documents/PrivateSMS",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
                passphrase = "unused-passphrase".toCharArray(),
                streamingSource =
                    StreamingBackupDataSource.fromPayload(
                        BackupPayload(createdAtEpochMs = 1_765_000_000_000L, messages = emptyList()),
                    ),
            )
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                argon2Config = fastArgon2,
            )
        return BackupSettingsViewModel(
            configRepository = configRepo,
            orchestrator = orchestrator,
            restoreManager = restoreManager,
            archiveStreamOpener = { ByteArrayInputStream(archiveBytes) },
            restoreStagingDirectoryProvider = RestoreStagingDirectoryProvider { tempFolder.newFolder() },
            options = BackupSettingsViewModelOptions(requireRestorePreview = true),
        )
    }

    private fun waitUntilCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for expected ViewModel state", condition())
    }

    private class InMemoryBackupConfigRepo(
        private var safConfig: SafFolderConfig?,
        private val passphrase: CharArray,
        private val streamingSource: StreamingBackupDataSource,
    ) : BackupConfigRepository {
        private val recoveryKey = RecoveryKey.generate().printableCode
        private var driveStatus = DriveSyncStatus()
        private var schedule = BackupScheduleConfig()
        private var contentSelection = BackupContentSelection()

        override fun getSafFolderConfig(): SafFolderConfig? = safConfig

        override fun updateSafFolderConfig(config: SafFolderConfig?) {
            safConfig = config
        }

        override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

        override fun updateDriveSyncStatus(status: DriveSyncStatus) {
            driveStatus = status
        }

        override fun getScheduleConfig(): BackupScheduleConfig = schedule

        override fun updateScheduleConfig(config: BackupScheduleConfig) {
            schedule = config
        }

        override fun getContentSelection(): BackupContentSelection = contentSelection

        override fun updateContentSelection(selection: BackupContentSelection) {
            contentSelection = selection
        }

        override fun getPassphraseChars(): CharArray = passphrase.copyOf()

        override fun updatePassphraseChars(passphrase: CharArray) = Unit

        override fun getPrintableRecoveryKey(): String = recoveryKey

        override fun getDriveAccessToken(): String? = null

        override fun updateDriveAccessToken(token: String?) = Unit

        override fun getPendingDriveOAuthRequest(): PendingDriveOAuthRequest? = null

        override fun setPendingDriveOAuthRequest(request: PendingDriveOAuthRequest?) = Unit

        override fun consumePendingDriveOAuthRedirectUri(): String? = null

        override fun hasPendingDriveOAuthRedirectUri(): Boolean = false

        override fun isUnmeteredWifiConnected(): Boolean = false

        override fun isNetworkAvailable(): Boolean = false

        override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
            BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

        override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = streamingSource
    }
}
