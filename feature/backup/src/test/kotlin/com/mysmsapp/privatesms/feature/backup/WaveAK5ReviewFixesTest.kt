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
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteAllOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsTestFixtures
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.ui.isBackupStatusError
import com.mysmsapp.privatesms.feature.backup.ui.shouldAutoScrollBackupStatusToTop
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaveAK5ReviewFixesTest {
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
    fun financePinOnlyFallback_isBlockedWhenProtectedVaultItemsExist() {
        val vaultAuth =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 1_000,
            )
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                pbkdf2Iterations = 1_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            }
        val (viewModel, _) = createTestViewModel(financeAuthSessionManager = financeAuth)
        val biometric = FakeBiometricAuthenticator(VaultBiometricAuthResult.Unavailable)

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = vaultAuth,
                    biometricAuthenticator = biometric,
                    hasExistingProtectedVaultItems = true,
                    financeAuthSessionManager = financeAuth,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_BTN).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(
            "Finance-PIN-only fallback must NOT open PIN sheet when Vault items exist",
            composeRule.onAllNodesWithText("Enter Finance Passbook PIN").fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithTag("recovery_auth_error_banner").assertIsDisplayed()
        assertFalse(viewModel.uiState.value.showPlaintextExportDialog)
    }

    @Test
    fun financePinSheet_showsFinanceTitleAndPollsFinanceThrottleCountdown() {
        val fakeClock = AtomicLong(1_000_000L)
        val vaultAuth =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 1_000,
            )
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                clockMillis = { fakeClock.get() },
                pbkdf2Iterations = 1_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            }
        val (viewModel, _) = createTestViewModel(financeAuthSessionManager = financeAuth)
        val biometric = FakeBiometricAuthenticator(VaultBiometricAuthResult.Unavailable)

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = vaultAuth,
                    biometricAuthenticator = biometric,
                    hasExistingProtectedVaultItems = false,
                    financeAuthSessionManager = financeAuth,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_BTN).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Title must reflect Finance Passbook PIN rather than Vault PIN
        composeRule.onNodeWithText("Enter Finance Passbook PIN").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText("Enter Vault PIN").fetchSemanticsNodes().isEmpty(),
        )

        // Trigger Finance Passbook lockout via 5 wrong PIN attempts (Vault remains unthrottled)
        repeat(5) {
            assertFalse(financeAuth.unlockWithPin("0000".toCharArray()))
        }
        assertTrue("Finance manager must be throttled after 5 failures", financeAuth.remainingThrottleMillis() > 0L)
        assertEquals("Vault manager must not be throttled", 0L, vaultAuth.remainingThrottleMillis())

        waitUntilMainIdle {
            composeRule
                .onAllNodesWithText("Too many failed attempts", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("Too many failed attempts", substring = true).assertIsDisplayed()
    }

    @Test
    fun driveDeleteAuthenticated_enforcesFinanceLockAndDoesNotLeaveAuthArmedOnEarlyReturn() {
        val deletedFileIds = CopyOnWriteArrayList<String>()
        val deleteAllCalled = AtomicBoolean(false)
        val driveClient = RecordingDriveSyncClient(deletedFileIds, deleteAllCalled)
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                pbkdf2Iterations = 1_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            }
        val archive =
            DriveRemoteArchive(
                fileId = "drive-file-99",
                name = "backup-99.psmsbak",
                sizeBytes = 1024L,
                createdTimeEpochMs = 1_764_900_000_000L,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )

        // 1. Finance Lock active & financeVerified=false must fail closed for both single & all delete
        val (viewModel, _) = createTestViewModel(driveSyncClient = driveClient, financeAuthSessionManager = financeAuth)
        viewModel.onDeleteDriveArchiveAuthenticated(archive, financeVerified = false)
        assertTrue(deletedFileIds.isEmpty())
        assertEquals(BackupSettingsViewModel.AUTH_REQUIRED_DRIVE_DELETE_ERROR, viewModel.uiState.value.statusMessage)
        assertEquals(BackupRetryOperation.DriveDeleteArchive(archive), viewModel.uiState.value.failedOperation)

        viewModel.onConfirmDeleteAllDriveBackupsAuthenticated(financeVerified = false)
        assertFalse(deleteAllCalled.get())
        assertEquals(BackupSettingsViewModel.AUTH_REQUIRED_DRIVE_DELETE_ERROR, viewModel.uiState.value.statusMessage)
        assertEquals(BackupRetryOperation.DriveDeleteAll, viewModel.uiState.value.failedOperation)

        // 2. When financeVerified=true, single and delete-all succeed
        viewModel.onDeleteDriveArchiveAuthenticated(archive, financeVerified = true)
        waitUntilMainIdle { deletedFileIds.contains("drive-file-99") }
        assertTrue(deletedFileIds.contains("drive-file-99"))

        viewModel.onConfirmDeleteAllDriveBackupsAuthenticated(financeVerified = true)
        waitUntilMainIdle { deleteAllCalled.get() }
        assertTrue(deleteAllCalled.get())

        // 3. Unsupported flavor early return must NOT leave driveDeleteAuthorized armed
        val (offlineVm, _) =
            createTestViewModel(
                driveSyncClient = driveClient,
                isDriveSupported = false,
            )
        offlineVm.onDeleteDriveArchiveAuthenticated(archive, financeVerified = true)
        offlineVm.onConfirmDeleteAllDriveBackupsAuthenticated(financeVerified = true)
        assertEquals(1, deletedFileIds.size)
    }

    @Test
    fun onRevokeBackupAuthState_dismissesPlaintextAndDeleteAllDialogsUnlessPreserved() {
        val (viewModel, _) = createTestViewModel()

        viewModel.onPlaintextExportAuthenticated(financeVerified = true)
        viewModel.onRequestDeleteAllDriveBackups()
        assertTrue(viewModel.uiState.value.showPlaintextExportDialog)
        assertTrue(viewModel.uiState.value.showDeleteAllDriveDialog)

        // Preserving pending plaintext export keeps plaintext dialog open but dismisses delete-all dialog
        viewModel.onRevokeBackupAuthState(preservePendingPlaintextExport = true)
        assertTrue(viewModel.uiState.value.showPlaintextExportDialog)
        assertFalse(viewModel.uiState.value.showDeleteAllDriveDialog)

        // Normal ON_STOP revocation dismisses both dialogs
        viewModel.onRequestDeleteAllDriveBackups()
        viewModel.onRevokeBackupAuthState(preservePendingPlaintextExport = false)
        assertFalse(viewModel.uiState.value.showPlaintextExportDialog)
        assertFalse(viewModel.uiState.value.showDeleteAllDriveDialog)
    }

    @Test
    fun driveSyncRetry_callsReconnectDriveOAuthEvenWhenDriveBannerAlertIsNull() {
        val oauthRequests = AtomicInteger(0)
        val oauthClient =
            object : DriveOAuthClient {
                override val isSupportedInFlavor: Boolean = true

                override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest {
                    oauthRequests.incrementAndGet()
                    throw IllegalStateException("OAuth sign-in unavailable in test")
                }

                override suspend fun exchangeAuthorizationCode(
                    code: String,
                    codeVerifier: String,
                    redirectUri: String,
                    nowEpochMs: Long,
                ): DriveOAuthResult = DriveOAuthResult.Failed(DriveOAuthErrorType.INVALID_GRANT, "unused")

                override suspend fun refreshAccessToken(
                    refreshToken: String,
                    nowEpochMs: Long,
                ): DriveOAuthResult = DriveOAuthResult.Failed(DriveOAuthErrorType.INVALID_GRANT, "unused")
            }
        val (viewModel, _) =
            createTestViewModel(
                driveOAuthClient = oauthClient,
                driveSyncEnabled = false,
            )

        // Trigger initial OAuth failure -> sets failedOperation = DriveSync while driveBannerAlert == null
        viewModel.onReconnectDriveOAuth()
        assertEquals(1, oauthRequests.get())
        assertEquals(BackupRetryOperation.DriveSync, viewModel.uiState.value.failedOperation)
        assertNull(viewModel.uiState.value.driveBannerAlert)

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("status_error_retry_button").performClick()
        composeRule.waitForIdle()

        assertEquals(
            "Retrying DriveSync must invoke onReconnectDriveOAuth directly even when driveBannerAlert is null",
            2,
            oauthRequests.get(),
        )
    }

    @Test
    fun statusErrorClassification_usesTypedStatusKindAndFailedOperation_andClearsOnNonErrorUpdates() {
        val failedOpState =
            BackupSettingsUiState(
                statusMessage = "Something unexpected happened",
                failedOperation = BackupRetryOperation.LocalBackup,
            )
        assertTrue(isBackupStatusError(failedOpState))

        assertTrue(
            isBackupStatusError(
                BackupSettingsUiState(
                    statusMessage = "localized error copy without english tokens",
                    statusKind = BackupStatusKind.ERROR,
                ),
            ),
        )
        assertFalse(
            isBackupStatusError(
                BackupSettingsUiState(
                    statusMessage = "Backup content updated: SMS, MMS",
                    statusKind = BackupStatusKind.CONTENT_UPDATED,
                ),
            ),
        )
        assertFalse(
            isBackupStatusError(
                BackupSettingsUiState(
                    statusMessage = "Encrypted backup verified (12 messages)",
                    statusKind = BackupStatusKind.SUCCESS,
                ),
            ),
        )

        // Non-error ViewModel updates must clear stale failedOperation and set typed non-error kind
        val (viewModel, _) = createTestViewModel()
        viewModel.onConfirmDeleteAllDriveBackups()
        assertEquals(BackupRetryOperation.DriveDeleteAll, viewModel.uiState.value.failedOperation)
        assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)

        viewModel.onUpdateContentSelection(BackupContentSelection(includeMmsAttachments = false))
        assertNull(viewModel.uiState.value.failedOperation)
        assertEquals(BackupStatusKind.CONTENT_UPDATED, viewModel.uiState.value.statusKind)
        assertFalse(isBackupStatusError(viewModel.uiState.value))

        // Passphrase save clears stale failedOperation and marks SUCCESS
        viewModel.onConfirmDeleteAllDriveBackups()
        assertEquals(BackupRetryOperation.DriveDeleteAll, viewModel.uiState.value.failedOperation)
        viewModel.onPassphraseChangeAuthenticated()
        viewModel.onSaveBackupPassphrase("strongpass123".toCharArray())
        waitUntilMainIdle { viewModel.uiState.value.failedOperation == null }
        assertNull(viewModel.uiState.value.failedOperation)
        assertEquals(BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)
    }

    @Test
    fun autoScrollToTop_skipsContentSelectionToggleMessages_butScrollsForErrorsAndActionResults() {
        assertFalse(
            "Content selection switch toggles must not auto-scroll user to top",
            shouldAutoScrollBackupStatusToTop(
                recoveryAuthError = null,
                state =
                    BackupSettingsUiState(
                        statusMessage = "Inhalt aktualisiert: SMS, MMS",
                        statusKind = BackupStatusKind.CONTENT_UPDATED,
                    ),
            ),
        )
        assertTrue(
            "Recovery auth errors must auto-scroll to top",
            shouldAutoScrollBackupStatusToTop(
                recoveryAuthError = "Biometric verification cancelled.",
                state = BackupSettingsUiState(),
            ),
        )
        assertTrue(
            "Error status messages must auto-scroll to top",
            shouldAutoScrollBackupStatusToTop(
                recoveryAuthError = null,
                state =
                    BackupSettingsUiState(
                        statusMessage = "Speicherordner nicht eingerichtet",
                        statusKind = BackupStatusKind.ERROR,
                    ),
            ),
        )
        assertTrue(
            "Action result summaries must auto-scroll to top",
            shouldAutoScrollBackupStatusToTop(
                recoveryAuthError = null,
                state =
                    BackupSettingsUiState(
                        statusMessage = "Encrypted backup verified (12 messages)",
                        statusKind = BackupStatusKind.SUCCESS,
                    ),
            ),
        )
    }

    @Test
    fun scheduleDialogSave_updatesWifiOnlyViaOnUpdateSchedule() {
        var updateScheduleCalls = 0
        var savedWifiOnly: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            showScheduleDialog = true,
                            isDriveSupportedInFlavor = true,
                            driveStatus = DriveSyncStatus(enabled = true),
                            scheduleConfig =
                                BackupScheduleConfig(
                                    frequency = ScheduleFrequency.DAILY,
                                    wifiOnlyForDriveMirror = true,
                                    chargingOnly = false,
                                ),
                        ),
                    onUpdateSchedule = { _, wifiOnly ->
                        updateScheduleCalls++
                        savedWifiOnly = wifiOnly
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("schedule_wifi_only_switch").performClick()
        composeRule.onNodeWithTag("schedule_save_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(1, updateScheduleCalls)
        assertEquals(false, savedWifiOnly)
    }

    @Test
    fun scheduleDialog_hidesInactiveTogglesWhenDriveDisabledOrManual() {
        var savedFrequency: ScheduleFrequency? = null
        var savedWifiOnly: Boolean? = null
        var savedChargingOnly: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            showScheduleDialog = true,
                            isDriveSupportedInFlavor = true,
                            driveStatus = DriveSyncStatus(enabled = false),
                            scheduleConfig =
                                BackupScheduleConfig(
                                    frequency = ScheduleFrequency.DAILY,
                                    wifiOnlyForDriveMirror = true,
                                    chargingOnly = true,
                                ),
                        ),
                    onSaveScheduleConfig = { frequency, wifiOnly, chargingOnly, _, _ ->
                        savedFrequency = frequency
                        savedWifiOnly = wifiOnly
                        savedChargingOnly = chargingOnly
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("schedule_wifi_only_switch").assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH).assertIsDisplayed()

        composeRule.onNodeWithTag("schedule_freq_manual").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH).assertDoesNotExist()

        composeRule.onNodeWithTag("schedule_save_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(ScheduleFrequency.MANUAL, savedFrequency)
        assertEquals(true, savedWifiOnly)
        assertEquals(true, savedChargingOnly)
    }

    private fun waitUntilMainIdle(condition: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
        composeRule.waitForIdle()
    }

    private fun createTestViewModel(
        driveSyncClient: DriveSyncClient = RecordingDriveSyncClient(),
        driveOAuthClient: DriveOAuthClient = com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
        isDriveSupported: Boolean = true,
        driveSyncEnabled: Boolean = true,
    ): Pair<BackupSettingsViewModel, FakeBackupConfigRepository> {
        val safDir = tempFolder.newFolder("wave_ak5_review_${System.nanoTime()}")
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
                        enabled = driveSyncEnabled,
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
                driveOAuthClient = driveOAuthClient,
                driveSyncClient = driveSyncClient,
                financeAuthSessionManager = financeAuthSessionManager,
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = isDriveSupported,
                        ioDispatcher = Dispatchers.Unconfined,
                    ),
            )
        return viewModel to repo
    }

    private class FakeBiometricAuthenticator(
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

    private class RecordingDriveSyncClient(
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
}
