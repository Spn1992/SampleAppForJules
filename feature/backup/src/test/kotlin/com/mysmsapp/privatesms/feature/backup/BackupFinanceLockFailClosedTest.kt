package com.mysmsapp.privatesms.feature.backup

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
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
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.ui.isFinanceLockBlockingBackupAction
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackupFinanceLockFailClosedTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @get:Rule(order = 2)
    val tempFolder = TemporaryFolder()

    @Test
    fun preHydration_rejectsPlaintextExportAndAllBackupDeletes() {
        val readStarted = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = BlockingFinancePinStore(readStarted, releaseRead),
                pbkdf2Iterations = 1_000,
                ioDispatcher = Dispatchers.IO,
            )
        try {
            assertTrue("Expected FinancePinStore.read() to start", readStarted.await(5, TimeUnit.SECONDS))
            assertFalse("Finance auth state must still be unhydrated", financeAuth.isAuthStateHydrated.value)
            assertTrue(isFinanceLockBlockingBackupAction(financeAuth))
            assertAllSensitiveActionsFailClosed(financeAuth)
        } finally {
            releaseRead.countDown()
        }
    }

    @Test
    fun pinStorageReadError_rejectsPlaintextExportAndAllBackupDeletes() {
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = FailingFinancePinStore(),
                pbkdf2Iterations = 1_000,
            )
        assertTrue(financeAuth.isAuthStateHydrated.value)
        assertTrue(financeAuth.hasPinStorageReadError.value)
        assertTrue(isFinanceLockBlockingBackupAction(financeAuth))
        assertAllSensitiveActionsFailClosed(financeAuth)
    }

    @Test
    fun expiredInactivityTimeout_rejectsPlaintextExportAndAllBackupDeletes() {
        val nowMs = AtomicLong(1_000_000L)
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                clockMillis = { nowMs.get() },
                inactivityTimeoutMillis = 60_000L,
                pbkdf2Iterations = 1_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        assertTrue(financeAuth.isFinanceUnlocked.value)
        assertFalse(isFinanceLockBlockingBackupAction(financeAuth))

        // Advance clock past inactivityTimeoutMillis without calling checkAutoLockOnTimeout()
        nowMs.addAndGet(300_000L)
        assertAllSensitiveActionsFailClosed(financeAuth)
        assertFalse("Expired session must be locked on check", financeAuth.isFinanceUnlocked.value)
        assertTrue(isFinanceLockBlockingBackupAction(financeAuth))
    }

    @Test
    fun expiredExternalPickerGraceTimeout_rejectsPlaintextExportAndAllBackupDeletes() {
        val nowMs = AtomicLong(2_000_000L)
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                clockMillis = { nowMs.get() },
                inactivityTimeoutMillis = 300_000L,
                pbkdf2Iterations = 1_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        assertTrue(financeAuth.armExternalPickerGraceWindow(graceMillis = 15_000L))
        assertFalse("Background lock should be deferred during grace window", financeAuth.lockSessionOnBackground())
        assertTrue(financeAuth.isFinanceUnlocked.value)

        // Advance past grace deadline while still inside inactivityTimeoutMillis
        nowMs.addAndGet(20_000L)
        assertAllSensitiveActionsFailClosed(financeAuth)
        assertFalse("Expired external-picker grace must lock session", financeAuth.isFinanceUnlocked.value)
        assertTrue(isFinanceLockBlockingBackupAction(financeAuth))
    }

    @Test
    fun screenHelper_evaluatesFailClosedAndOpenStatesAccurately() {
        assertFalse(isFinanceLockBlockingBackupAction(financeAuthSessionManager = null))
        assertTrue(
            isFinanceLockBlockingBackupAction(
                isAuthStateHydrated = false,
                hasPinStorageReadError = false,
                isFinanceLockEnabled = false,
                isFinanceUnlocked = true,
            ),
        )
        assertTrue(
            isFinanceLockBlockingBackupAction(
                isAuthStateHydrated = true,
                hasPinStorageReadError = true,
                isFinanceLockEnabled = false,
                isFinanceUnlocked = true,
            ),
        )
        assertTrue(
            isFinanceLockBlockingBackupAction(
                isAuthStateHydrated = true,
                hasPinStorageReadError = false,
                isFinanceLockEnabled = true,
                isFinanceUnlocked = false,
            ),
        )
        assertFalse(
            isFinanceLockBlockingBackupAction(
                isAuthStateHydrated = true,
                hasPinStorageReadError = false,
                isFinanceLockEnabled = true,
                isFinanceUnlocked = true,
            ),
        )
        assertFalse(
            isFinanceLockBlockingBackupAction(
                isAuthStateHydrated = true,
                hasPinStorageReadError = false,
                isFinanceLockEnabled = false,
                isFinanceUnlocked = false,
            ),
        )
    }

    @Test
    fun route_expiredTimeoutAfterVaultPin_promptsFinancePinAndNeverImplicitlyVerifies() {
        val nowMs = AtomicLong(3_000_000L)
        val vaultAuth =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 1_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1357".toCharArray())
                lockSession()
            }
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                clockMillis = { nowMs.get() },
                inactivityTimeoutMillis = 60_000L,
                pbkdf2Iterations = 1_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val viewModel = createTestViewModel(financeAuthSessionManager = financeAuth).first
        val biometric = FailClosedTestBiometricAuthenticator(VaultBiometricAuthResult.Unavailable)

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = vaultAuth,
                    biometricAuthenticator = biometric,
                    financeAuthSessionManager = financeAuth,
                )
            }
        }
        composeRule.waitForIdle()

        // Expire Finance inactivity timeout without recomposing Compose first
        nowMs.addAndGet(120_000L)

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_BTN).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recovery_key_pin_gate_overlay").assertIsDisplayed()

        // Submit Vault PIN -> must NOT bypass Finance Lock or open plaintext export dialog
        "1357".forEach { digit -> composeRule.onNodeWithTag("vault_pin_key_$digit").performClick() }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule
                .onAllNodesWithText("Enter your Finance Passbook PIN to continue.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertFalse(viewModel.uiState.value.showPlaintextExportDialog)
        composeRule.onNodeWithText("Enter your Finance Passbook PIN to continue.").assertIsDisplayed()
    }

    @Test
    fun route_readErrorBlocksVaultPinBypassAndPreservesBiometricFallback() {
        val vaultAuth =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 1_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1357".toCharArray())
                lockSession()
            }
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = FailingFinancePinStore(),
                pbkdf2Iterations = 1_000,
            )
        val viewModel = createTestViewModel(financeAuthSessionManager = financeAuth).first
        val biometric = FailClosedTestBiometricAuthenticator(VaultBiometricAuthResult.Unavailable)

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = vaultAuth,
                    biometricAuthenticator = biometric,
                    financeAuthSessionManager = financeAuth,
                )
            }
        }
        composeRule.waitForIdle()

        // 1. With biometrics unavailable and Finance read error, Vault PIN must NOT complete plaintext export
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_BTN).performScrollTo().performClick()
        composeRule.waitForIdle()
        "1357".forEach { digit -> composeRule.onNodeWithTag("vault_pin_key_$digit").performClick() }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithText("Finance Passbook", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(viewModel.uiState.value.showPlaintextExportDialog)

        // 2. Biometric / device-credential fallback succeeds even when hasPinStorageReadError == true
        biometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_BTN).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            viewModel.uiState.value.showPlaintextExportDialog
        }
        assertTrue(viewModel.uiState.value.showPlaintextExportDialog)
    }

    private fun assertAllSensitiveActionsFailClosed(financeAuth: FinanceAuthSessionManager) {
        val deletedDriveIds = CopyOnWriteArrayList<String>()
        val deleteAllDriveCalled = AtomicBoolean(false)
        val (viewModel, _) =
            createTestViewModel(
                driveSyncClient = FailClosedTestDriveSyncClient(deletedDriveIds, deleteAllDriveCalled),
                financeAuthSessionManager = financeAuth,
            )
        val dummySafEntry =
            SafArchiveEntry(
                name = "backup-1.psmsbak",
                uriString = "content://com.android.externalstorage.documents/document/primary%3ABackups%2Fbackup-1.psmsbak",
                sizeBytes = 1024L,
                lastModifiedEpochMs = 1_764_900_000_000L,
            )
        val dummyDriveArchive =
            DriveRemoteArchive(
                fileId = "drive-file-1",
                name = "backup-1.psmsbak",
                sizeBytes = 1024L,
                createdTimeEpochMs = 1_764_900_000_000L,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )

        viewModel.onPlaintextExportAuthenticated(financeVerified = false)
        assertFalse(viewModel.uiState.value.showPlaintextExportDialog)
        assertEquals(BackupSettingsViewModel.AUTH_REQUIRED_PLAINTEXT_EXPORT_ERROR, viewModel.uiState.value.statusMessage)
        assertEquals(BackupRetryOperation.PlaintextExport, viewModel.uiState.value.failedOperation)

        viewModel.onDeleteSafArchiveAuthenticated(dummySafEntry, financeVerified = false)
        assertEquals(BackupSettingsViewModel.AUTH_REQUIRED_SAF_DELETE_ERROR, viewModel.uiState.value.statusMessage)

        viewModel.onDeleteDriveArchiveAuthenticated(dummyDriveArchive, financeVerified = false)
        assertTrue(deletedDriveIds.isEmpty())
        assertEquals(BackupSettingsViewModel.AUTH_REQUIRED_DRIVE_DELETE_ERROR, viewModel.uiState.value.statusMessage)
        assertEquals(BackupRetryOperation.DriveDeleteArchive(dummyDriveArchive), viewModel.uiState.value.failedOperation)

        viewModel.onConfirmDeleteAllDriveBackupsAuthenticated(financeVerified = false)
        assertFalse(deleteAllDriveCalled.get())
        assertEquals(BackupSettingsViewModel.AUTH_REQUIRED_DRIVE_DELETE_ERROR, viewModel.uiState.value.statusMessage)
        assertEquals(BackupRetryOperation.DriveDeleteAll, viewModel.uiState.value.failedOperation)
    }

    private fun createTestViewModel(
        driveSyncClient: DriveSyncClient = FailClosedTestDriveSyncClient(),
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
    ): Pair<BackupSettingsViewModel, FakeBackupConfigRepository> {
        val safDir = tempFolder.newFolder("finance_fail_closed_${System.nanoTime()}")
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(safUri) }
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = safUri,
                        displayPath = "Backups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
                driveSyncStatus =
                    DriveSyncStatus(
                        enabled = true,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    ),
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, chargingOnly = false),
                driveAccessToken = "valid-drive-token",
            )
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(gateway, logger),
                        driveSyncClient = driveSyncClient,
                        logger = logger,
                        argon2Config =
                            Argon2idConfig(
                                memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                                iterations = Argon2idConfig.MIN_ITERATIONS,
                                parallelism = 1,
                            ),
                    ),
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                driveSyncClient = driveSyncClient,
                financeAuthSessionManager = financeAuthSessionManager,
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = true,
                        ioDispatcher = Dispatchers.Unconfined,
                    ),
            )
        return viewModel to repo
    }
}

private class BlockingFinancePinStore(
    private val readStartedLatch: CountDownLatch,
    private val releaseLatch: CountDownLatch,
) : FinancePinStore {
    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

    override fun read(): FinancePinRecord {
        readStartedLatch.countDown()
        releaseLatch.await(5, TimeUnit.SECONDS)
        return FinancePinRecord(financeLockEnabled = true)
    }

    override fun write(record: FinancePinRecord) = Unit

    override fun clear() = Unit
}

private class FailingFinancePinStore : FinancePinStore {
    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

    override fun read(): FinancePinRecord = error("Simulated keystore read error")

    override fun write(record: FinancePinRecord) = Unit

    override fun clear() = Unit
}

private class FailClosedTestBiometricAuthenticator(
    var nextResult: VaultBiometricAuthResult,
) : VaultBiometricAuthenticator {
    override fun checkAvailability(
        context: Context,
        allowDeviceCredentialFallback: Boolean,
    ): VaultBiometricAvailability =
        if (nextResult == VaultBiometricAuthResult.Unavailable) {
            VaultBiometricAvailability.NONE_ENROLLED
        } else {
            VaultBiometricAvailability.AVAILABLE
        }

    override fun authenticate(
        activity: Activity,
        request: VaultBiometricPromptRequest,
        onResult: (VaultBiometricAuthResult) -> Unit,
    ) {
        onResult(nextResult)
    }
}

private class FailClosedTestDriveSyncClient(
    private val deletedFileIds: CopyOnWriteArrayList<String> = CopyOnWriteArrayList(),
    private val deleteAllCalled: AtomicBoolean = AtomicBoolean(false),
) : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = true

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome = DriveUploadOutcome.Failure(DriveOAuthErrorType.NETWORK_UNAVAILABLE, "unused")

    override suspend fun deleteRemoteArchive(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): DriveDeleteOutcome {
        deletedFileIds.add(fileId)
        return DriveDeleteOutcome.Success(deletedFileId = fileId)
    }

    override suspend fun deleteAllRemoteBackups(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveDeleteAllOutcome {
        deleteAllCalled.set(true)
        return DriveDeleteAllOutcome.Success(deletedArchiveCount = 1, deletedBlobCount = 0)
    }
}
