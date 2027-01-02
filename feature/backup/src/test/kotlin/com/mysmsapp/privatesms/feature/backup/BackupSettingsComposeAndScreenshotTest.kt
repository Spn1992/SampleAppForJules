package com.mysmsapp.privatesms.feature.backup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.OAuthPublishingMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsTestFixtures
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestoreUnlock
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupSettingsComposeAndScreenshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun backupSettingsScreen_matchesApprovedDesignMockup_andCapturesPrimaryScreenshot() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsTestFixtures.previewMockupState(),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Backup & restore").assertIsDisplayed()
        composeRule.onNodeWithText("End-to-end encrypted").assertIsDisplayed()
        composeRule.onNodeWithText("Primary backup folder").assertIsDisplayed()
        composeRule.onNodeWithText("Active · No Google sign-in needed").assertIsDisplayed()
        composeRule.onNodeWithText("Documents/SMSBackups (Syncthing)").assertIsDisplayed()
        composeRule.onNodeWithText("Restore messages").assertIsDisplayed()
        composeRule.onNodeWithText("Restore backup").assertIsDisplayed()
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CONTENT_SELECTION).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT).performScrollTo().assertIsDisplayed()

        val primaryScreenshot = tempFolder.newFile("backup_settings_saf_primary.png")
        saveAllRootViewsScreenshot(primaryScreenshot)
        assertTrue("Primary screenshot must be non-empty", primaryScreenshot.length() > 1024)

        // Open Cloud sync & schedule sub-screen and verify Drive controls and warning banner
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Visible Google Drive folder").assertIsDisplayed()
        composeRule.onNodeWithText("Hidden app storage").assertIsDisplayed()
        composeRule.onNodeWithText("Google Drive sign-in expires in 2 days. Reconnect soon to keep cloud sync active.").assertIsDisplayed()
    }

    @Test
    fun selectingHiddenAppDataFolder_showsKeystoreLockInWarningBeforeActivation_andSurfacesOAuthErrors() {
        val issuedAt = 1_764_500_000_000L
        val day5Now = issuedAt + 5 * DriveOAuthTokenTracker.MILLIS_PER_DAY
        val safDir = tempFolder.newFolder("ui_saf")
        val syncthingUri = "content://com.nutomic.syncthingandroid.documents/tree/Documents%2FSMSBackups"
        val safGateway =
            DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission(syncthingUri)
            }
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = syncthingUri,
                        displayPath = "Documents/SMSBackups",
                        providerType = SafProviderType.SYNCTHING,
                        hasPersistedReadWritePermission = true,
                        lastVerifiedEpochMs = day5Now,
                        lastArchiveSizeBytes = 15_518_924L,
                        lastArchiveFileName = "sms-backup-20261205-020000.psmsbak",
                    ),
                driveSyncStatus =
                    DriveSyncStatus(
                        enabled = true,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        publishingMode = OAuthPublishingMode.TESTING,
                        tokenIssuedAtEpochMs = issuedAt,
                    ),
            )

        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(safGateway, logger),
                        driveSyncClient = DriveSyncClientFactory.create(logger),
                        logger = logger,
                        argon2Config =
                            Argon2idConfig(
                                memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                                iterations = Argon2idConfig.MIN_ITERATIONS,
                                parallelism = 1,
                            ),
                    ),
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                options =
                    com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions(
                        clockEpochMs = { day5Now },
                        isDriveSupportedOverride = true,
                        ioDispatcher = Dispatchers.Unconfined,
                    ),
            )

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                BackupSettingsScreen(
                    state = state,
                    onToggleDriveSync = viewModel::onToggleDriveSync,
                    onSelectDriveScope = viewModel::onRequestDriveScopeMode,
                    onConfirmAppDataKeystoreWarning = viewModel::onConfirmAppDataKeystoreLockIn,
                    onDismissAppDataKeystoreWarning = viewModel::onDismissAppDataKeystoreWarning,
                    onReconnectDriveOAuth = viewModel::onReconnectDriveOAuth,
                )
            }
        }
        composeRule.waitForIdle()

        // Navigate into Cloud sync & schedule sub-screen
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Tap Hidden appDataFolder -> must display keystore lock-in warning BEFORE changing scope!
        composeRule.onNodeWithTag("radio_drive_appdata_hidden").performClick()
        composeRule.waitForIdle()

        assertEquals(
            "Scope must stay DRIVE_FILE_VISIBLE until user confirms lock-in warning",
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            viewModel.uiState.value.driveStatus.scopeMode,
        )
        composeRule.onNodeWithText("App-tied cloud backup warning").assertIsDisplayed()

        val dialogScreenshot = tempFolder.newFile("backup_settings_keystore_warning.png")
        saveAllRootViewsScreenshot(dialogScreenshot)
        assertTrue("Dialog screenshot must be non-empty", dialogScreenshot.length() > 1024)

        // Confirm warning -> switches to DRIVE_APPDATA_HIDDEN
        composeRule.onNodeWithTag("confirm_appdata_lockin_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
            viewModel.uiState.value.driveStatus.scopeMode,
        )

        // Simulate revoked OAuth token (invalid_grant) -> banner surfaces while SAF stays Active
        repo.updateDriveSyncStatus(
            repo.getDriveSyncStatus().copy(
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                lastErrorType = DriveOAuthErrorType.INVALID_GRANT,
            ),
        )
        viewModel.refreshState()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(
                "Google Drive sign-in expired or was revoked. Your local folder backups continue normally.",
            ).assertIsDisplayed()

        val errorBannerScreenshot = tempFolder.newFile("backup_settings_oauth_error.png")
        saveAllRootViewsScreenshot(errorBannerScreenshot)
        assertTrue("Error banner screenshot must be non-empty", errorBannerScreenshot.length() > 1024)

        // Return to hub and verify SAF stays Active
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Active · No Google sign-in needed").assertIsDisplayed()
    }

    @Test
    fun restoreFromPsmsbak_opensUnlockDialog_acceptsPassphraseAndRecoveryKeyFromAnotherDevice_withoutCallingLocalPassphrase() {
        val otherDevicePassphrase = "other-device-passphrase-99"
        val otherDeviceRecoveryKey = RecoveryKey.generate()
        val argon2Config =
            Argon2idConfig(
                memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                iterations = Argon2idConfig.MIN_ITERATIONS,
                parallelism = 1,
            )
        val archiveFile = File(tempFolder.root, "other-device-ui.psmsbak")
        val backupId = java.util.UUID.randomUUID()
        val payload =
            BackupPayload(
                createdAtEpochMs = 1_764_928_800_000L,
                messages =
                    listOf(
                        SmsMessageRecord(
                            address = "+919800001122",
                            timestampEpochMs = 1_764_920_000_000L,
                            body = "Restored from old phone",
                            isIncoming = true,
                        ),
                    ),
            )
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream() = archiveFile.outputStream()

                    override fun openInputStream() = archiveFile.inputStream()
                },
            passphrase = otherDevicePassphrase.toCharArray(),
            recoveryKey = otherDeviceRecoveryKey,
            argon2Config = argon2Config,
            backupId = backupId,
            createdAtEpochMillis = payload.createdAtEpochMs,
        ) { plaintextSink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(plaintextSink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = payload.schemaVersion,
                    backupId = backupId.toString(),
                    createdAtEpochMs = payload.createdAtEpochMs,
                    appVersion = payload.appVersion,
                    settings = payload.settings,
                ),
            )
            payload.messages.forEach { writer.writeRecord(NdjsonArchiveRecord.Sms(it)) }
            writer.flush()
        }
        val archiveBytes = archiveFile.readBytes()

        val safDir = tempFolder.newFolder("restore_ui_saf")
        val logger = PrivacySafeLogger()
        val restoreStore = InMemorySmsRestoreStore()
        val getPassphraseCalls = AtomicInteger(0)
        val repo =
            object : FakeBackupConfigRepository(
                passphrase = "completely-different-local-pass".toCharArray(),
            ) {
                override fun getPassphraseChars(): CharArray {
                    getPassphraseCalls.incrementAndGet()
                    return super.getPassphraseChars()
                }
            }

        val unconfinedDispatchers =
            object : com.mysmsapp.privatesms.core.common.DispatcherProvider {
                override val io = Dispatchers.Unconfined
                override val default = Dispatchers.Unconfined
                override val main = Dispatchers.Unconfined
            }
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                        driveSyncClient = DriveSyncClientFactory.create(logger),
                        logger = logger,
                        argon2Config = argon2Config,
                        dispatcherProvider = unconfinedDispatchers,
                    ),
                restoreManager =
                    BackupRestoreManager(
                        store = restoreStore,
                        logger = logger,
                        dispatcherProvider = unconfinedDispatchers,
                    ),
                archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                dispatcherProvider = unconfinedDispatchers,
                options =
                    com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions(
                        ioDispatcher = Dispatchers.Unconfined,
                    ),
            )

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                BackupSettingsScreen(
                    state = state,
                    onClickSetPassphrase = { viewModel.onOpenPassphraseDialog(true) },
                    onDismissPassphraseDialog = { viewModel.onOpenPassphraseDialog(false) },
                    onSavePassphrase = viewModel::onSaveBackupPassphrase,
                    onClickRestoreFile = {
                        viewModel.onRestoreArchiveUriSelected(
                            uriString = "content://com.android.externalstorage.documents/document/sms-backup-20261205-020000.psmsbak",
                            displayName = "sms-backup-20261205-020000.psmsbak",
                            sizeBytes = 15_518_924L,
                        )
                    },
                    onUnlockAndRestore = viewModel::onUnlockAndRestore,
                    onUnlockWithSavedDeviceKey = viewModel::onUnlockWithSavedDeviceKey,
                    onDismissRestoreUnlock = viewModel::onDismissRestoreUnlockDialog,
                    onConfirmRestoreConflict = viewModel::onResolveRestoreConflict,
                    onCancelRestoreConflict = viewModel::onCancelPendingRestore,
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Tap "Restore backup" -> choose "Restore from .psmsbak file" -> opens Unlock bottom sheet (Passphrase selected by default)
        composeRule.onNodeWithTag("restore_backup_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_psmsbak_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Unlock .psmsbak archive").assertIsDisplayed()
        composeRule.onNodeWithText("sms-backup-20261205-020000.psmsbak").assertIsDisplayed()
        composeRule.onNodeWithText("· 14.8 MB").assertIsDisplayed()
        composeRule.onNodeWithTag("unlock_mode_passphrase").assertIsDisplayed()
        composeRule.onNodeWithTag("unlock_mode_recovery_key").assertIsDisplayed()
        composeRule.onNodeWithTag("unlock_use_device_key_checkbox").assertIsDisplayed()

        // 2. Unlock using the passphrase from the other device (default tab)
        composeRule.onNodeWithTag("unlock_credential_input").performTextInput(otherDevicePassphrase)
        composeRule.onNodeWithTag("unlock_confirm_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(0, getPassphraseCalls.get())
        assertEquals(1, runBlocking { restoreStore.currentMessages() }.size)
        assertEquals("Restored from old phone", runBlocking { restoreStore.currentMessages() }.single().body)

        // 3. Re-open, switch to Recovery key tab, and unlock using the printable recovery key
        composeRule.onNodeWithTag("restore_backup_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_psmsbak_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_mode_recovery_key").performClick()
        composeRule.onNodeWithTag("unlock_credential_input").performTextInput(otherDeviceRecoveryKey.printableCode)
        composeRule.onNodeWithTag("unlock_confirm_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(0, getPassphraseCalls.get())
        assertEquals(1, runBlocking { restoreStore.currentMessages() }.size)
    }

    @Test
    fun setBackupPassphraseDialog_validatesAndSavesCustomPassphrase() {
        var savedPassphrase: String? = null
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            showPassphraseDialog = true,
                        ),
                    onSavePassphrase = { chars ->
                        savedPassphrase = String(chars)
                        chars.fill('\u0000')
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("new_passphrase_input").performTextInput("StrongPass!2026")
        composeRule.onNodeWithTag("confirm_passphrase_input").performTextInput("StrongPass!2026")
        composeRule.onNodeWithTag("save_passphrase_btn").performClick()
        composeRule.waitForIdle()

        assertEquals("StrongPass!2026", savedPassphrase)
    }

    @Test
    fun unlockBottomSheet_overOAuthWarningBanner_matchesApprovedStitchDesign_andCapturesScreenshot() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState(
                            driveBannerAlert =
                                com.mysmsapp.privatesms.feature.backup.drive.DriveBannerAlert(
                                    healthState = com.mysmsapp.privatesms.core.model.DriveTokenHealthState.AUTH_ERROR,
                                    message = "Drive OAuth token expired or revoked. Primary SAF backups continue.",
                                ),
                            pendingRestoreUnlock =
                                PendingRestoreUnlock(
                                    archiveUriString =
                                        "content://com.nutomic.syncthingandroid.documents/" +
                                            "document/sms-backup-20261205-020000.psmsbak",
                                    displayName = "sms-backup-20261205-020000.psmsbak",
                                    archiveSizeBytes = 15_518_924L,
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_unlock_modal").assertIsDisplayed()
        composeRule.onNodeWithText("Unlock .psmsbak archive").assertIsDisplayed()
        composeRule.onNodeWithText("sms-backup-20261205-020000.psmsbak").assertIsDisplayed()
        composeRule.onNodeWithText("· 14.8 MB").assertIsDisplayed()
        composeRule.onNodeWithText("Decrypt & restore").assertIsDisplayed()
        composeRule.onNodeWithText("Use this device's saved backup key").assertIsDisplayed()

        val unlockSheetScreenshot = tempFolder.newFile("backup_settings_unlock_sheet.png")
        saveAllRootViewsScreenshot(unlockSheetScreenshot)
        assertTrue("Unlock sheet screenshot must be non-empty", unlockSheetScreenshot.length() > 1024)
    }

    @Test
    fun credentialRecoveryNotice_displaysRecoveryBanner_andCapturesScreenshot() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState(
                            credentialRecoveryNotice = BackupSettingsViewModel.CREDENTIAL_RECOVERY_NOTICE_TEXT,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("credential_recovery_notice_banner").assertIsDisplayed()
        composeRule.onNodeWithText(BackupSettingsViewModel.CREDENTIAL_RECOVERY_NOTICE_TEXT).assertIsDisplayed()

        val recoveryBannerScreenshot = tempFolder.newFile("backup_settings_recovery_notice.png")
        saveAllRootViewsScreenshot(recoveryBannerScreenshot)
        assertTrue("Recovery banner screenshot must be non-empty", recoveryBannerScreenshot.length() > 1024)
    }

    @Test
    fun backupSettingsScreen_exposesHeadingSemanticsOnTopBarAndSectionHeaders() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsTestFixtures.previewMockupState(),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Backup & restore")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("End-to-end encrypted")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Primary backup folder")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Restore messages")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Backup settings")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Cloud sync & schedule")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Optional Google Drive Sync")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Schedule & retention")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun backupSettingsScreen_statusFeedbackBannerExposesPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            statusMessage = "Encrypted backup completed cleanly.",
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("status_feedback_text")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Encrypted backup completed cleanly.")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun saveAllRootViewsScreenshot(outputFile: File) {
        val views: List<View> = getWindowRootViews()
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEachIndexed { index, view ->
            if (index > 0) {
                canvas.drawARGB(90, 0, 0, 0)
                val left = ((width - view.width) / 2f).coerceAtLeast(0f)
                val top = ((height - view.height) / 2f).coerceAtLeast(0f)
                canvas.save()
                canvas.translate(left, top)
                view.draw(canvas)
                canvas.restore()
            } else {
                view.draw(canvas)
            }
        }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowRootViews(): List<View> =
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }
}
