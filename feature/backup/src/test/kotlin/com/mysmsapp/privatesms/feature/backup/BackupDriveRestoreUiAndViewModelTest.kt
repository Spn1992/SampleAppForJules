package com.mysmsapp.privatesms.feature.backup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsTestFixtures
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.formatBackupScheduleSummary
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class BackupDriveRestoreUiAndViewModelTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun driveRestorePickerSheet_displaysRemoteBackups_andCapturesScreenshot() {
        val sampleArchives =
            listOf(
                DriveRemoteArchive(
                    fileId = "drive_arc_latest",
                    name = "sms-backup-20261205-020000.psmsbak",
                    createdTimeEpochMs = 1_764_928_800_000L,
                    sizeBytes = 15_518_924L,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                ),
                DriveRemoteArchive(
                    fileId = "drive_arc_prev",
                    name = "sms-backup-20261204-020000.psmsbak",
                    createdTimeEpochMs = 1_764_842_400_000L,
                    sizeBytes = 14_994_636L,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                ),
            )
        var selectedArchive: DriveRemoteArchive? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            showDriveRestorePickerSheet = true,
                            driveRemoteArchives = sampleArchives,
                        ),
                    onSelectDriveArchive = { selectedArchive = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("drive_restore_picker_modal").assertIsDisplayed()
        composeRule.onNodeWithText("Restore from Google Drive").assertIsDisplayed()
        composeRule.onNodeWithText("sms-backup-20261205-020000.psmsbak").assertIsDisplayed()
        composeRule.onNodeWithText("Latest").assertIsDisplayed()
        composeRule.onNodeWithTag("drive_archive_row_drive_arc_latest").assertIsSelected()
        composeRule.onNodeWithTag("drive_archive_row_drive_arc_prev").assertIsNotSelected()
        composeRule.onNodeWithTag("drive_restore_continue_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("drive_restore_local_instead_btn").assertIsDisplayed()

        val pickerScreenshot = tempFolder.newFile("backup_drive_restore_picker.png")
        saveAllRootViewsScreenshot(pickerScreenshot)
        assertTrue("Drive restore picker screenshot must be non-empty", pickerScreenshot.length() > 1024)

        composeRule.onNodeWithTag("drive_archive_row_drive_arc_prev").performClick()
        composeRule.onNodeWithTag("drive_restore_continue_btn").performClick()
        assertEquals("drive_arc_prev", selectedArchive?.fileId)
    }

    @Test
    fun offlineFlavor_omitsDriveCardWifiSwitchAndDriveWifiSummarySuffix() {
        val safDir = tempFolder.newFolder("offline_wifi_saf")
        val logger = PrivacySafeLogger()
        val repo = FakeBackupConfigRepository()
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                        driveSyncClient = DriveSyncClientFactory.create(logger),
                        logger = logger,
                        argon2Config = testArgon2Config(),
                    ),
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                options = BackupSettingsViewModelOptions(isDriveSupportedOverride = false, ioDispatcher = Dispatchers.Unconfined),
            )

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                BackupSettingsScreen(
                    state = state,
                    onClickSchedule = { viewModel.onOpenScheduleDialog(true) },
                    onDismissScheduleDialog = { viewModel.onOpenScheduleDialog(false) },
                    onUpdateSchedule = viewModel::onUpdateSchedule,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_backup_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_source_chooser_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("restore_drive_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("restore_psmsbak_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Wi-Fi only", substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("optional_drive_card").assertDoesNotExist()
        composeRule.onNodeWithText("Wi-Fi only", substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag("schedule_row").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("schedule_wifi_only_switch").assertDoesNotExist()
        assertEquals(
            "Daily at 02:00 AM",
            formatBackupScheduleSummary(
                config = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, wifiOnlyForDriveMirror = true),
                isDriveSupportedInFlavor = false,
            ),
        )
    }

    @Test
    fun standardFlavor_retainsDriveCardWifiSummarySuffixAndScheduleDialogSwitch() {
        val safDir = tempFolder.newFolder("standard_wifi_saf")
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                driveSyncStatus = DriveSyncStatus(enabled = true, scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
            )
        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                driveSyncClient = DriveSyncClientFactory.create(logger),
                logger = logger,
                argon2Config = testArgon2Config(),
            )
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                options = BackupSettingsViewModelOptions(isDriveSupportedOverride = true, ioDispatcher = Dispatchers.Unconfined),
            )

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                BackupSettingsScreen(
                    state = state,
                    onClickSchedule = { viewModel.onOpenScheduleDialog(true) },
                    onDismissScheduleDialog = { viewModel.onOpenScheduleDialog(false) },
                    onUpdateSchedule = viewModel::onUpdateSchedule,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_backup_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_source_chooser_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("restore_drive_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("optional_drive_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Wi-Fi only", substring = true).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("schedule_row").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("schedule_wifi_only_switch").assertIsOn().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("schedule_wifi_only_switch").assertIsOff()
        composeRule.onNodeWithTag("schedule_save_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(false, repo.getScheduleConfig().wifiOnlyForDriveMirror)
        val summary =
            formatBackupScheduleSummary(viewModel.uiState.value.scheduleConfig, isDriveSupportedInFlavor = true, isDriveSyncEnabled = true)
        assertTrue(!summary.contains("Wi-Fi only"))
    }

    @Test
    fun standardFlavor_driveDisabled_hidesWifiOnlySummaryAndScheduleSwitchWhilePreservingPreference() {
        val safDir = tempFolder.newFolder("standard_drive_disabled_saf")
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                driveSyncStatus = DriveSyncStatus(enabled = false),
                scheduleConfig =
                    BackupScheduleConfig(
                        frequency = ScheduleFrequency.DAILY,
                        wifiOnlyForDriveMirror = true,
                        chargingOnly = true,
                    ),
            )
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                        driveSyncClient = DriveSyncClientFactory.create(logger),
                        logger = logger,
                        argon2Config = testArgon2Config(),
                    ),
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                options = BackupSettingsViewModelOptions(isDriveSupportedOverride = true, ioDispatcher = Dispatchers.Unconfined),
            )

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                BackupSettingsScreen(
                    state = state,
                    onClickSchedule = { viewModel.onOpenScheduleDialog(true) },
                    onDismissScheduleDialog = { viewModel.onOpenScheduleDialog(false) },
                    onUpdateSchedule = viewModel::onUpdateSchedule,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Wi-Fi only", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Charging only", substring = true).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Wi-Fi only", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Charging only", substring = true).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("schedule_row").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("schedule_wifi_only_switch").assertDoesNotExist()
        composeRule.onNodeWithTag("schedule_save_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(true, repo.getScheduleConfig().wifiOnlyForDriveMirror)
    }

    @Test
    fun restoreSummaryCard_displaysSmsMmsAttachmentsAndWarnings() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            lastRestoreSummary =
                                RestoreSummary(
                                    totalInArchive = 24,
                                    messagesInserted = 18,
                                    duplicatesSkipped = 2,
                                    conflictsPreserved = 0,
                                    conflictsOverwritten = 0,
                                    rulesMerged = 0,
                                    remindersMerged = 0,
                                    financeRecordsMerged = 0,
                                    verifiedPayloadSha256 = "def456",
                                    mmsMessagesInserted = 4,
                                    attachmentsRestored = 6,
                                    missingAttachments = 1,
                                    warnings = listOf("Partial MMS media restored"),
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_summary_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Restored 18 SMS, 4 MMS, 6 media attachments").assertIsDisplayed()
        composeRule.onNodeWithTag("restore_summary_warnings_box").assertIsDisplayed()
        composeRule.onNodeWithText("1 attachment missing from the backup folder").assertIsDisplayed()
        composeRule.onNodeWithText("Partial MMS media restored").assertIsDisplayed()
    }

    @Test
    fun driveRestoreViewModel_listsRemoteArchives_andRestoresSelectedArchive() {
        val safDir = tempFolder.newFolder("drive_vm_saf")
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                driveSyncStatus = DriveSyncStatus(true, DriveSyncScopeMode.DRIVE_FILE_VISIBLE, DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                driveAccessToken = "ya29.valid-drive-token",
            )
        val passphrase = repo.getPassphraseChars()
        val encryptedArchiveBytes = createSingleSmsArchive(passphrase, repo.getPrintableRecoveryKey())
        val remoteArchive =
            DriveRemoteArchive("remote_id_1", "sms-backup-cloud.psmsbak", encryptedArchiveBytes.size.toLong(), 1_764_928_800_000L)
        val fakeDriveClient = FakeSingleArchiveDriveSyncClient(remoteArchive, encryptedArchiveBytes)
        val restoreStore = InMemorySmsRestoreStore()
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        repo,
                        SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                        fakeDriveClient,
                        logger,
                    ),
                restoreManager =
                    BackupRestoreManager(
                        store = restoreStore,
                        logger = logger,
                        streamingEngine = StreamingBackupEngine(allowCloudBackup = true),
                    ),
                options = BackupSettingsViewModelOptions(isDriveSupportedOverride = true, ioDispatcher = Dispatchers.Unconfined),
                driveSyncClient = fakeDriveClient,
            )

        viewModel.onOpenDriveRestorePicker()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !viewModel.uiState.value.isLoadingDriveArchives &&
                viewModel.uiState.value.driveRemoteArchives
                    .isNotEmpty()
        }
        viewModel.onDriveArchiveSelected(remoteArchive)
        assertEquals(
            "remote_id_1",
            viewModel.uiState.value.pendingRestoreUnlock
                ?.driveFileId,
        )

        viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase))
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !viewModel.uiState.value.isRestoring
        }
        assertEquals(
            1,
            viewModel.uiState.value.lastRestoreSummary
                ?.messagesInserted,
        )
        assertEquals(1, fakeDriveClient.openArchiveStreamCalls)
        assertEquals("Cloud backup message", runBlocking { restoreStore.currentMessages() }.single().body)
    }

    private fun testArgon2Config(): Argon2idConfig =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private fun createSingleSmsArchive(
        passphrase: CharArray,
        printableRecoveryKey: String,
    ): ByteArray {
        val archiveOut = ByteArrayOutputStream()
        val store =
            SafDocumentBackupStore(
                outputOpener = {
                    archiveOut.reset()
                    archiveOut
                },
                inputOpener = { ByteArrayInputStream(archiveOut.toByteArray()) },
            )
        val backupId = UUID.randomUUID()
        StreamingBackupEngine(allowCloudBackup = true).createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.parse(printableRecoveryKey),
            argon2Config = testArgon2Config(),
            backupId = backupId,
            createdAtEpochMillis = 1_764_928_800_000L,
        ) { plaintextOut ->
            val writer = BackupArchiveNdjsonCodec.openWriter(plaintextOut)
            writer.writeRecord(NdjsonArchiveRecord.Header(backupId = backupId.toString(), createdAtEpochMs = 1_764_928_800_000L))
            writer.writeRecord(
                NdjsonArchiveRecord.Sms(SmsMessageRecord("+15551234567", 1_764_920_000_000L, "Cloud backup message")),
            )
            writer.flush()
        }
        return archiveOut.toByteArray()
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

private class FakeSingleArchiveDriveSyncClient(
    private val archive: DriveRemoteArchive,
    private val encryptedBytes: ByteArray,
) : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = true
    var openArchiveStreamCalls: Int = 0
        private set

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome = DriveUploadOutcome.Success(archive.fileId, "folder_1", 0)

    override suspend fun listRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveArchiveListOutcome = DriveArchiveListOutcome.Success(listOf(archive))

    override suspend fun openRemoteArchiveInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): InputStream {
        openArchiveStreamCalls++
        return ByteArrayInputStream(encryptedBytes)
    }
}
