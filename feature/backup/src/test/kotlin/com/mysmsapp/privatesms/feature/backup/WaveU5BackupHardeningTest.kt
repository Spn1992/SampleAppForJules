package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupScheduleDialog
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.RestorePreviewBottomSheet
import com.mysmsapp.privatesms.feature.backup.ui.formatBackupScheduleSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WaveU5BackupHardeningTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        tearDownBackupViewModelTest(
            viewModelStore = viewModelStore,
            beforeResetMain = { testDispatcher.scheduler.advanceUntilIdle() },
        )
    }

    @Test
    @Suppress("LongMethod")
    fun onRevokeBackupAuthState_revokesPendingPreviewAndConfirmationAndBlocksSubsequentRestore() =
        runTest(testDispatcher) {
            val logger = PrivacySafeLogger()
            val safDir = tempFolder.newFolder("saf_revoke_test")
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission("content://saf/revoke") }
            val safStorage = SafBackupStorage(gateway, logger)
            val passphrase = "revoke-auth-passphrase!".toCharArray()
            val repo =
                FakeBackupConfigRepository(
                    safFolderConfig =
                        SafFolderConfig(
                            treeUri = "content://saf/revoke",
                            displayPath = "RevokeTest",
                            providerType = SafProviderType.LOCAL_STORAGE,
                            hasPersistedReadWritePermission = true,
                            lastVerifiedEpochMs = 1_765_000_000_000L,
                        ),
                    passphrase = passphrase.copyOf(),
                ).apply {
                    messages =
                        listOf(
                            SmsMessageRecord(
                                address = "+15551230000",
                                timestampEpochMs = 1_765_000_000_000L,
                                body = "Archived body for revoke test",
                            ),
                        )
                }
            val dispatchers = RoundTripTestDispatcherProvider(testDispatcher)
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = DriveSyncClientFactory.create(logger),
                    logger = logger,
                    argon2Config = Argon2idConfig(Argon2idConfig.MIN_MEMORY_KIB, Argon2idConfig.MIN_ITERATIONS, 1),
                    dispatcherProvider = dispatchers,
                )
            val report = orchestrator.runBackupNow(1_765_000_000_000L)
            val archiveUri = report.safResult.writtenEntry.uriString

            // 1. PendingRestorePreview revocation: zeroizes credential, clears state, blocks onConfirmRestorePreview()
            val previewStore = InMemorySmsRestoreStore()
            val previewVm =
                registerBackupViewModelInStore(
                    viewModelStore,
                    BackupSettingsViewModel(
                        configRepository = repo,
                        orchestrator = orchestrator,
                        restoreManager = BackupRestoreManager(store = previewStore, logger = logger, dispatcherProvider = dispatchers),
                        archiveStreamOpener = { uri -> safStorage.openBackupStream("content://saf/revoke", uri) },
                        dispatcherProvider = dispatchers,
                        options =
                            BackupSettingsViewModelOptions(
                                ioDispatcher = testDispatcher,
                                requireRestorePreview = true,
                            ),
                    ),
                )

            val previewPassphraseChars = passphrase.copyOf()
            previewVm.onRestoreArchiveUriSelected(archiveUri)
            previewVm.onUnlockAndRestore(BackupUnlockCredential.Passphrase(previewPassphraseChars))
            advanceUntilIdle()

            val pendingPreview = previewVm.uiState.value.pendingRestorePreview
            assertNotNull("Expected pendingRestorePreview before revocation", pendingPreview)
            val heldPreviewCredential = pendingPreview!!.credential as BackupUnlockCredential.Passphrase

            previewVm.onRevokeBackupAuthState()
            assertNull(previewVm.uiState.value.pendingRestorePreview)
            assertTrue(
                "Passphrase credential in PendingRestorePreview must be zeroized on auth revocation",
                heldPreviewCredential.value.all { it == '\u0000' },
            )

            previewVm.onConfirmRestorePreview()
            advanceUntilIdle()
            assertEquals(0, previewStore.currentMessages().size)

            // 2. PendingRestoreConfirmation revocation: zeroizes credential, clears state, blocks onResolveRestoreConflict()
            val conflictStore =
                InMemorySmsRestoreStore(
                    initialMessages =
                        listOf(
                            SmsMessageRecord(
                                address = "+15551230000",
                                timestampEpochMs = 1_765_000_000_000L,
                                body = "Conflicting local body",
                            ),
                        ),
                )
            val conflictVm =
                registerBackupViewModelInStore(
                    viewModelStore,
                    BackupSettingsViewModel(
                        configRepository = repo,
                        orchestrator = orchestrator,
                        restoreManager = BackupRestoreManager(store = conflictStore, logger = logger, dispatcherProvider = dispatchers),
                        archiveStreamOpener = { uri -> safStorage.openBackupStream("content://saf/revoke", uri) },
                        dispatcherProvider = dispatchers,
                        options =
                            BackupSettingsViewModelOptions(
                                ioDispatcher = testDispatcher,
                                requireRestorePreview = false,
                            ),
                    ),
                )

            val conflictPassphraseChars = passphrase.copyOf()
            conflictVm.onRestoreArchiveUriSelected(archiveUri)
            conflictVm.onUnlockAndRestore(BackupUnlockCredential.Passphrase(conflictPassphraseChars))
            advanceUntilIdle()

            val pendingConfirmation = conflictVm.uiState.value.pendingRestoreConfirmation
            assertNotNull("Expected pendingRestoreConfirmation before revocation", pendingConfirmation)
            val heldConfirmationCredential = pendingConfirmation!!.credential as BackupUnlockCredential.Passphrase

            conflictVm.onRevokeBackupAuthState()
            assertNull(conflictVm.uiState.value.pendingRestoreConfirmation)
            assertTrue(
                "Passphrase credential in PendingRestoreConfirmation must be zeroized on auth revocation",
                heldConfirmationCredential.value.all { it == '\u0000' },
            )

            conflictVm.onResolveRestoreConflict(overwriteExisting = true)
            advanceUntilIdle()
            assertEquals("Conflicting local body", conflictStore.currentMessages().single().body)
        }

    @Test
    fun retryOperation_preservesSafRestoreSourceWhenSafRestoreFails() =
        runTest(testDispatcher) {
            val logger = PrivacySafeLogger()
            val safDir = tempFolder.newFolder("saf_retry_source")
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission("content://saf/retry") }
            val safStorage = SafBackupStorage(gateway, logger)
            val repo =
                FakeBackupConfigRepository(
                    safFolderConfig =
                        SafFolderConfig(
                            treeUri = "content://saf/retry",
                            displayPath = "RetryFolder",
                            providerType = SafProviderType.LOCAL_STORAGE,
                            hasPersistedReadWritePermission = true,
                            lastVerifiedEpochMs = 1_765_000_000_000L,
                        ),
                    passphrase = "retry-source-passphrase!".toCharArray(),
                )
            // Write a corrupted archive file into the SAF tree folder so SAF restore fails and populates failedOperation
            val retryFolder = gateway.folderForUri("content://saf/retry").apply { mkdirs() }
            File(retryFolder, "sms_backup_corrupt.psmsbak")
                .writeBytes("corrupted-not-an-archive".toByteArray())

            val dispatchers = RoundTripTestDispatcherProvider(testDispatcher)
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = DriveSyncClientFactory.create(logger),
                    logger = logger,
                    argon2Config = Argon2idConfig(Argon2idConfig.MIN_MEMORY_KIB, Argon2idConfig.MIN_ITERATIONS, 1),
                    dispatcherProvider = dispatchers,
                )
            val viewModel =
                registerBackupViewModelInStore(
                    viewModelStore,
                    BackupSettingsViewModel(
                        configRepository = repo,
                        orchestrator = orchestrator,
                        restoreManager =
                            BackupRestoreManager(
                                store = InMemorySmsRestoreStore(),
                                logger = logger,
                                dispatcherProvider = dispatchers,
                            ),
                        dispatcherProvider = dispatchers,
                        options = BackupSettingsViewModelOptions(ioDispatcher = testDispatcher),
                        safStorage = safStorage,
                    ),
                )

            val entries = safStorage.listBackups("content://saf/retry")
            viewModel.onRestoreFromSafFolderSelected("content://saf/retry")
            advanceUntilIdle()
            viewModel.onSafArchiveSelected(entries.single())
            viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase("retry-source-passphrase!".toCharArray()))
            advanceUntilIdle()

            assertEquals(BackupRetryOperation.SafRestore("content://saf/retry"), viewModel.uiState.value.failedOperation)
            assertNotNull(viewModel.uiState.value.statusMessage)
        }

    @Test
    fun formatBackupScheduleSummary_localizesFrequencyWithAndroidResources() {
        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        val summary =
            formatBackupScheduleSummary(
                config = BackupScheduleConfig(frequency = ScheduleFrequency.WEEKLY, hourOfDay = 2, minute = 30),
                isDriveSupportedInFlavor = false,
                is24Hour = false,
                locale = Locale.US,
                resources = resources,
            )
        assertTrue(
            "Expected localized Weekly weekday summary, got: $summary",
            summary.startsWith("Weekly on Sunday at "),
        )
        assertTrue("Expected formatted time in summary, got: $summary", summary.contains("2:30"))
    }

    @Test
    fun backupScheduleDialog_opensTimePickerModalInsteadOfInlineTimePicker() {
        composeRule.setContent {
            MaterialTheme {
                BackupScheduleDialog(
                    scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, hourOfDay = 3, minute = 15),
                    isDriveSupportedInFlavor = true,
                    is24Hour = true,
                    onSaveSchedule = { _, _, _, _, _ -> },
                    onDismiss = {},
                )
            }
        }

        // Before clicking the time row, the modal time picker dialog is not shown
        composeRule.onNodeWithTag("schedule_time_row").assertIsDisplayed()
        composeRule.onNodeWithTag("schedule_time_picker_dialog").assertDoesNotExist()

        // Clicking the time row opens MySmsTimePickerModal
        composeRule.onNodeWithTag("schedule_time_row").performClick()
        composeRule.onNodeWithTag("schedule_time_picker_dialog").assertIsDisplayed()
    }

    @Test
    fun restorePreviewBottomSheet_exposesAccessibilitySemanticsAndNoSelectionHelperText() {
        val preview =
            RestoreArchivePreview(
                smsCount = 12,
                mmsCount = 2,
                attachmentCount = 3,
                rulesCount = 4,
                financeCount = 5,
                remindersCount = 1,
                conflictingMessageCount = 2,
                vaultAndTrashCount = 0,
            )
        val selectionState = androidx.compose.runtime.mutableStateOf(preview.defaultSelection())

        composeRule.setContent {
            MaterialTheme {
                RestorePreviewBottomSheet(
                    pending =
                        PendingRestorePreview(
                            archiveSource = RestoreArchiveSource.DocumentUri("content://test/sms_backup_test.psmsbak"),
                            displayName = "sms_backup_test.psmsbak",
                            verifiedPayloadSha256 = "0".repeat(64),
                            preview = preview,
                            selection = selectionState.value,
                            overwriteExistingConflicts = false,
                            credential = BackupUnlockCredential.RecoveryKey("AAAA-BBBB"),
                        ),
                    isRestoring = false,
                    onSelectionChange = { selectionState.value = it },
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                )
            }
        }

        // Heading semantics on sheet title and conflicts header + polite live region on conflicts banner
        val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        composeRule.onNodeWithText("Review backup contents").assert(isHeading)
        composeRule
            .onNodeWithTag("restore_preview_conflicts_banner")
            .assert(isHeading)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Merged Role.Switch semantics on dataset toggle row
        composeRule
            .onNodeWithTag("restore_preview_toggle_sms")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        // Clearing all dataset selections shows helper text and disables confirm button
        composeRule.runOnIdle {
            selectionState.value =
                RestoreContentSelection(
                    includeSms = false,
                    includeMmsAttachments = false,
                    includeRules = false,
                    includeFinance = false,
                    includeReminders = false,
                    includeSettings = false,
                )
        }
        composeRule.onNodeWithTag("restore_preview_no_selection_hint").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("restore_preview_confirm_btn").performScrollTo().assertIsNotEnabled()
    }
}
