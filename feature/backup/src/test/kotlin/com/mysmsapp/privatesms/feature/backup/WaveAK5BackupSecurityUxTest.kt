package com.mysmsapp.privatesms.feature.backup

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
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
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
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
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsTestFixtures
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.ui.formatDriveArchiveMetadata
import com.mysmsapp.privatesms.feature.backup.ui.formatSafMetadata
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaveAK5BackupSecurityUxTest {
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
    fun csvFormulaInjection_isNeutralizedAcrossAllTriggerChars_whilePreservingRfc4180Quoting() {
        val exporter = PlaintextMessageExporter()
        val messages =
            listOf(
                SmsMessageRecord(address = "=CMD|' /C calc'!A0", timestampEpochMs = 1_764_900_000_000L, body = "+SUM(A1:A2)"),
                SmsMessageRecord(address = "-2+3", timestampEpochMs = 1_764_900_001_000L, body = "@SUM(1+1), \"quoted\"\nline2"),
                SmsMessageRecord(address = "  =HYPERLINK(\"http://evil\")", timestampEpochMs = 1_764_900_002_000L, body = "\t=1+1"),
                SmsMessageRecord(address = "\r+1+2", timestampEpochMs = 1_764_900_003_000L, body = "Normal message, with comma"),
                SmsMessageRecord(address = "\uFEFF=1+1", timestampEpochMs = 1_764_900_004_000L, body = "\uFEFF  +cmd|' /C calc'!A0"),
            )
        val out = ByteArrayOutputStream()
        runBlocking {
            exporter.exportStream(
                dataSource = TestStreamingBackupDataSource(smsMessages = messages),
                format = PlaintextExportFormat.CSV,
                outputStream = out,
                includeVaultAndTrash = false,
            )
        }
        val csv = out.toString(Charsets.UTF_8.name())

        assertTrue("Formula starting with = must be prefixed with apostrophe", csv.contains("'=CMD|' /C calc'!A0"))
        assertTrue("Formula starting with + must be prefixed with apostrophe", csv.contains("'+SUM(A1:A2)"))
        assertTrue("Formula starting with - must be prefixed with apostrophe", csv.contains("'-2+3"))
        assertTrue(
            "Formula starting with @ with quotes/comma/newline must be prefixed and RFC4180 quoted",
            csv.contains("\"'@SUM(1+1), \"\"quoted\"\"\nline2\""),
        )
        assertTrue(
            "Leading spaces before = must be neutralized",
            csv.contains("\"'  =HYPERLINK(\"\"http://evil\"\")\""),
        )
        assertTrue("Leading tab must be neutralized", csv.contains("'\t=1+1"))
        assertTrue("Leading carriage return must be neutralized", csv.contains("\"'\r+1+2\""))
        assertTrue("Leading BOM before = must be neutralized", csv.contains("'\uFEFF=1+1"))
        assertTrue("Leading BOM + whitespace before + must be neutralized", csv.contains("'\uFEFF  +cmd|' /C calc'!A0"))
        assertTrue(
            "Safe message with comma must remain RFC4180 quoted without apostrophe",
            csv.contains("\"Normal message, with comma\""),
        )
        assertFalse(
            "Safe message must not be prefixed with apostrophe",
            csv.contains("'Normal message"),
        )
    }

    @Test
    fun plaintextExport_viewModelFailsClosedWithoutAuth_andEnforcesFinanceLock() {
        val financeManager =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                pbkdf2Iterations = 1_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            }
        val (viewModel, _) = createTestViewModel(financeAuthSessionManager = financeManager)

        // Direct unauthenticated calls must fail closed
        viewModel.onOpenPlaintextExportDialog(true)
        assertFalse(viewModel.uiState.value.showPlaintextExportDialog)
        assertTrue(
            viewModel.uiState.value.statusMessage
                .orEmpty()
                .contains("Verify your identity", ignoreCase = true),
        )

        var streamOpened = false
        viewModel.onExportPlaintextToStream(
            format = PlaintextExportFormat.CSV,
            includeVaultAndTrash = false,
            openOutputStream = {
                streamOpened = true
                ByteArrayOutputStream()
            },
        )
        assertFalse("Unauthenticated export must not open output stream", streamOpened)

        // Vault-only auth without finance verification must still fail closed while Finance Lock is active
        viewModel.onPlaintextExportAuthenticated(financeVerified = false)
        viewModel.onOpenPlaintextExportDialog(true)
        assertFalse(
            "Dialog must remain closed when Finance Lock is active and financeVerified=false",
            viewModel.uiState.value.showPlaintextExportDialog,
        )

        // Full auth with financeVerified=true unlocks dialog
        viewModel.onPlaintextExportAuthenticated(financeVerified = true)
        viewModel.onOpenPlaintextExportDialog(true)
        assertTrue(viewModel.uiState.value.showPlaintextExportDialog)
    }

    @Test
    fun plaintextExport_routeGatesBehindBiometricAndFinancePin() {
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
                    financeAuthSessionManager = financeAuth,
                )
            }
        }
        composeRule.waitForIdle()

        // Open Import & unencrypted export sub-screen, then tap Export Plaintext -> opens Vault PIN gate, NOT export dialog
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_BTN).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.showPlaintextExportDialog)
        composeRule.onNodeWithTag("recovery_key_pin_gate_overlay").assertIsDisplayed()

        // Enter Vault PIN -> because Finance Lock is enabled, must prompt for Finance Passbook PIN next
        enterPinAndSubmit("1357")
        waitUntilMainIdle {
            composeRule
                .onAllNodesWithText("Enter your Finance Passbook PIN to continue.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertFalse(viewModel.uiState.value.showPlaintextExportDialog)
        composeRule.onNodeWithText("Enter your Finance Passbook PIN to continue.").assertIsDisplayed()

        // Enter Finance PIN -> opens Plaintext Export dialog and keeps Finance session locked
        enterPinAndSubmit("2468")
        waitUntilMainIdle { viewModel.uiState.value.showPlaintextExportDialog }

        assertTrue(viewModel.uiState.value.showPlaintextExportDialog)
        assertFalse(
            "Finance Passbook session must remain locked after one-time export verification",
            financeAuth.isFinanceUnlocked.value,
        )
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX)
            .assertIsToggleable()
    }

    private fun enterPinAndSubmit(pin: String) {
        pin.forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performClick()
    }

    private fun waitUntilMainIdle(condition: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun driveDeleteSingleAndAll_failClosedWithoutAuth_andRouteRequiresAuthBeforeDeleting() {
        val deletedFileIds = CopyOnWriteArrayList<String>()
        val deleteAllCalled = AtomicBoolean(false)
        val recordingDriveClient =
            object : DriveSyncClient {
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
                    return DriveDeleteAllOutcome.Success(deletedArchiveCount = 2, deletedBlobCount = 1)
                }
            }

        val (viewModel, _) = createTestViewModel(driveSyncClient = recordingDriveClient)
        val archive =
            DriveRemoteArchive(
                fileId = "drive-file-1",
                name = "backup-1.psmsbak",
                sizeBytes = 2048L,
                createdTimeEpochMs = 1_764_900_000_000L,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )

        // Direct unauthenticated calls must fail closed
        viewModel.onDeleteDriveArchive(archive)
        viewModel.onConfirmDeleteAllDriveBackups()
        assertTrue("Unauthenticated single delete must not call DriveSyncClient", deletedFileIds.isEmpty())
        assertFalse("Unauthenticated delete-all must not call DriveSyncClient", deleteAllCalled.get())

        // Route with cancelled biometric must NOT delete all
        val biometric = FakeBiometricAuthenticator(VaultBiometricAuthResult.Cancelled)
        val vaultAuth = VaultAuthSessionManager(pinStore = InMemoryVaultPinStore(), pbkdf2Iterations = 1_000)
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = vaultAuth,
                    biometricAuthenticator = biometric,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_BACKUPS_BTN).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_CONFIRM_BTN)
            .assertContentDescriptionEquals("Delete all: Delete all cloud backups?")
            .performClick()
        composeRule.waitForIdle()
        assertFalse("Cancelled auth must not delete all cloud backups", deleteAllCalled.get())

        // Now allow biometric success and confirm again -> deletion runs
        biometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_BACKUPS_BTN).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_CONFIRM_BTN).performClick()
        waitUntilMainIdle { deleteAllCalled.get() }
        assertTrue("Authenticated delete-all must invoke DriveSyncClient", deleteAllCalled.get())
    }

    @Test
    fun retryBanner_routesToFailedOperation_insteadOfAlwaysTriggeringLocalBackup() {
        var localBackupCalls = 0
        var retryCalls = 0

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            statusMessage = "Plaintext export failed: disk full",
                            failedOperation = BackupRetryOperation.PlaintextExport,
                        ),
                    onBackUpNow = { localBackupCalls++ },
                    onRetryFailedOperation = { retryCalls++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("status_error_retry_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, retryCalls)
        assertEquals(0, localBackupCalls)
    }

    @Test
    fun scheduleDialog_updatesInPlaceWithoutAutoClosing_andSavesOnlyOnSave() {
        val (viewModel, repo) = createTestViewModel()
        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                BackupSettingsScreen(
                    state = state,
                    onClickSchedule = { viewModel.onOpenScheduleDialog(true) },
                    onDismissScheduleDialog = { viewModel.onOpenScheduleDialog(false) },
                    onUpdateSchedule = viewModel::onUpdateSchedule,
                    onToggleChargingOnly = viewModel::onToggleChargingOnly,
                    onToggleWifiOnlyForDriveMirror = viewModel::onToggleWifiOnlyForDriveMirror,
                )
            }
        }
        composeRule.waitForIdle()

        val initialFreq = repo.getScheduleConfig().frequency
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("schedule_row").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Title has heading semantics
        composeRule
            .onNodeWithText("Backup schedule")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        // Tapping WEEKLY updates selection in place and keeps dialog open without persisting
        composeRule.onNodeWithTag("schedule_freq_weekly").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("schedule_freq_weekly").assertIsSelected()
        composeRule.onNodeWithTag("schedule_save_btn").assertIsDisplayed()
        assertEquals("Frequency must not persist before Save", initialFreq, repo.getScheduleConfig().frequency)

        // Toggle charging-only switch (merged toggleable semantics)
        composeRule.onNodeWithTag(BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH).assertIsToggleable().assertIsOff()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH).assertIsOn()

        // Cancel discards changes
        composeRule.onNodeWithTag("schedule_cancel_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(initialFreq, repo.getScheduleConfig().frequency)
        assertFalse(repo.getScheduleConfig().chargingOnly)

        // Reopen, select WEEKLY + charging-only, and tap Save -> persists & closes
        composeRule.onNodeWithTag("schedule_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("schedule_freq_weekly").performClick()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH).performClick()
        composeRule.onNodeWithTag("schedule_save_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(ScheduleFrequency.WEEKLY, repo.getScheduleConfig().frequency)
        assertTrue(repo.getScheduleConfig().chargingOnly)
        assertFalse(viewModel.uiState.value.showScheduleDialog)
    }

    @Test
    fun formatters_respectDeviceLocale_andAvoidEngineeringJargon() {
        val archive =
            DriveRemoteArchive(
                fileId = "file-de",
                name = "backup.psmsbak",
                sizeBytes = 1_572_864L,
                createdTimeEpochMs = Instant.parse("2026-03-05T14:30:00Z").toEpochMilli(),
                scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
            )
        val germanMetadata = formatDriveArchiveMetadata(archive, zoneId = ZoneId.of("UTC"), locale = Locale.GERMANY)
        assertTrue("German locale must format decimal with comma: $germanMetadata", germanMetadata.contains("1,5 MB"))
        assertFalse(germanMetadata.contains("appDataFolder"))

        val safConfig =
            SafFolderConfig(
                treeUri = "content://example/tree",
                displayPath = "Documents/SMSBackups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
                lastVerifiedEpochMs = Instant.parse("2026-03-05T14:30:00Z").toEpochMilli(),
                lastArchiveSizeBytes = 1_572_864L,
            )
        val germanSafLabel = formatSafMetadata(safConfig, locale = Locale.GERMANY)
        assertTrue("German SAF metadata must use locale decimal: $germanSafLabel", germanSafLabel.contains("1,5 MB"))
        assertFalse(germanSafLabel.contains("SAF"))
    }

    @Test
    fun backupSettingsScreen_rendersAt200PercentFontScale_withMergedSwitchSemantics_andCapturesScreenshot() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    BackupSettingsScreen(
                        state = BackupSettingsTestFixtures.previewMockupState(),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drive_sync_switch").performScrollTo().assertIsToggleable()

        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CONTENT_SELECTION).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.CONTENT_MMS_ATTACHMENTS_SWITCH)
            .performScrollTo()
            .assertIsToggleable()

        val screenshot = tempFolder.newFile("backup_settings_wave_ak5_font200.png")
        saveRootScreenshot(screenshot)
        assertTrue("200% font-scale screenshot must be non-empty", screenshot.length() > 1024)
    }

    private fun createTestViewModel(
        driveSyncClient: DriveSyncClient = FakeDriveSyncClient(),
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
    ): Pair<BackupSettingsViewModel, FakeBackupConfigRepository> {
        val safDir = tempFolder.newFolder("wave_ak5_saf_${System.nanoTime()}")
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

    private fun saveRootScreenshot(outputFile: File) {
        val windowManagerGlobal = Class.forName("android.view.WindowManagerGlobal")
        val instance = windowManagerGlobal.getMethod("getInstance").invoke(null)
        val viewsField = windowManagerGlobal.getDeclaredField("mViews").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val views = (viewsField.get(instance) as? List<View>).orEmpty()
        assertNotNull(views.firstOrNull())
        val baseView = views.first().findViewById<View>(android.R.id.content) ?: views.first()
        val bitmap =
            Bitmap.createBitmap(
                baseView.width.coerceAtLeast(1),
                baseView.height.coerceAtLeast(1),
                Bitmap.Config.ARGB_8888,
            )
        val canvas = Canvas(bitmap)
        baseView.draw(canvas)
        FileOutputStream(outputFile).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    private class FakeBiometricAuthenticator(
        var nextResult: VaultBiometricAuthResult,
    ) : VaultBiometricAuthenticator {
        override fun checkAvailability(
            context: android.content.Context,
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

    private class TestStreamingBackupDataSource(
        private val smsMessages: List<SmsMessageRecord>,
        override val createdAtEpochMs: Long = 1_764_900_000_000L,
    ) : StreamingBackupDataSource {
        override fun smsMessages(): Flow<SmsMessageRecord> = smsMessages.asFlow()

        override fun close() = Unit
    }

    private class FakeDriveSyncClient : DriveSyncClient {
        override val isSupportedInFlavor: Boolean = true

        override suspend fun uploadEncryptedArchiveStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileName: String,
            archiveSizeBytes: Long,
            openArchiveStream: () -> InputStream,
            keepLastN: Int,
        ): DriveUploadOutcome = DriveUploadOutcome.Failure(DriveOAuthErrorType.NETWORK_UNAVAILABLE, "unused")
    }
}
