package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.DriveTokenHealthState
import com.mysmsapp.privatesms.core.model.OAuthPublishingMode
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.DriveOAuthFlowOutcome
import com.mysmsapp.privatesms.feature.backup.ui.formatBackupExecutionOutcome
import com.mysmsapp.privatesms.feature.backup.ui.formatRestoreCompletedStatus
import com.mysmsapp.privatesms.feature.backup.ui.isBackupStatusError
import com.mysmsapp.privatesms.feature.backup.ui.shouldAutoScrollBackupStatusToTop
import com.mysmsapp.privatesms.feature.backup.worker.BackupExecutionReport
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveI3BackupSanitizationAndTypedStatusTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testArgon2 =
        Argon2idConfig(
            iterations = 1,
            memoryKiB = 1024,
            parallelism = 1,
        )

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun waitUntilIdle(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for condition", condition())
    }

    @Test
    fun exportDialogTitle_usesPlainLanguageWithoutPlaintextJargon() {
        val title = appContext().getString(R.string.backup_export_plaintext_dialog_title)
        assertEquals("Export unencrypted backup?", title)
        assertFalse("Title must not contain technical jargon 'plaintext'", title.contains("plaintext", ignoreCase = true))
    }

    @Test
    fun safBackupStorage_throwsPlainLanguageMessagesWithoutSafOrStreamJargon() {
        val baseDir = tempFolder.newFolder("saf_jargon_check")
        val gateway = DirectoryBackedSafTreeGateway(baseDir)
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val storage = SafBackupStorage(gateway, PrivacySafeLogger())

        val permError =
            runCatching {
                gateway.openArchiveOutputStream(treeUri, "test.psmsbak", 1_765_000_000_000L)
            }.exceptionOrNull()
        assertTrue(permError is SecurityException)
        assertNoTechnicalJargon(permError!!.message.orEmpty())

        val missingArchiveError =
            runCatching {
                storage.openBackupStream(treeUri, "missing.psmsbak")
            }.exceptionOrNull()
        assertTrue(missingArchiveError is IOException)
        assertNoTechnicalJargon(missingArchiveError!!.message.orEmpty())

        val missingBlobError =
            runCatching {
                storage.openBlobStream(treeUri, "a".repeat(64))
            }.exceptionOrNull()
        assertTrue(missingBlobError is IOException)
        assertNoTechnicalJargon(missingBlobError!!.message.orEmpty())

        val storagePermError =
            runCatching {
                kotlinx.coroutines.runBlocking {
                    storage.writeStreamVerifyAndRotateSuspend(
                        treeUri = treeUri,
                        passphrase = "password123".toCharArray(),
                        recoveryKey =
                            com.mysmsapp.privatesms.core.security.RecoveryKey
                                .generate(),
                        argon2Config = testArgon2,
                        keepLastN = 3,
                        nowEpochMs = 1_765_000_000_000L,
                    ) {}
                }
            }.exceptionOrNull()
        assertTrue(storagePermError is SecurityException)
        assertNoTechnicalJargon(storagePermError!!.message.orEmpty())
    }

    @Test
    fun viewModel_sanitizesRawTechnicalErrorsAcrossAllFourHandlers() {
        val logger = PrivacySafeLogger()
        val repo = FakeBackupConfigRepository()
        val failingOAuthClient =
            object : DriveOAuthClient {
                override val isSupportedInFlavor: Boolean = true

                override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest =
                    throw IllegalStateException("DocumentsProvider PKCE stream failed on SAF tree root")

                override suspend fun exchangeAuthorizationCode(
                    code: String,
                    codeVerifier: String,
                    redirectUri: String,
                    nowEpochMs: Long,
                ): DriveOAuthResult = DriveOAuthResult.Cancelled("Cancelled")

                override suspend fun refreshAccessToken(
                    refreshToken: String,
                    nowEpochMs: Long,
                ): DriveOAuthResult = DriveOAuthResult.Cancelled("Cancelled")
            }

        val failingSafGateway =
            object : SafTreeGateway {
                override fun hasWritePermission(treeUri: String): Boolean = false

                override fun openArchiveOutputStream(
                    treeUri: String,
                    fileName: String,
                    epochMs: Long,
                ) = throw IOException("Failed to open SAF output stream")

                override fun openArchiveInputStream(
                    treeUri: String,
                    fileUriOrName: String,
                ): InputStream = throw IOException("DocumentsProvider failed to open SAF input stream")

                override fun listArchives(treeUri: String): List<SafArchiveEntry> =
                    throw IOException("Unable to resolve SAF tree root via DocumentsProvider")

                override fun deleteArchive(
                    treeUri: String,
                    fileUriOrName: String,
                ): Boolean = false

                override fun blobExists(
                    treeUri: String,
                    sha256Hex: String,
                ): Boolean = false

                override fun writeBlobStream(
                    treeUri: String,
                    sha256Hex: String,
                    writer: (OutputStream) -> Unit,
                ): Long = 0L

                override fun openBlobInputStream(
                    treeUri: String,
                    sha256Hex: String,
                ): InputStream = throw IOException("Failed to open SAF blob input stream")

                override fun listBlobs(treeUri: String): Set<String> = emptySet()

                override fun deleteBlob(
                    treeUri: String,
                    sha256Hex: String,
                ): Boolean = false
            }

        val safStorage = SafBackupStorage(failingSafGateway, logger)
        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                argon2Config = testArgon2,
            )
        val restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger)
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                driveOAuthClient = failingOAuthClient,
                archiveStreamOpener =
                    BackupArchiveStreamOpener {
                        throw IOException(
                            "Failed to open SAF input stream from DocumentsProvider",
                        )
                    },
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = true,
                        ioDispatcher = Dispatchers.Unconfined,
                    ),
                safStorage = safStorage,
                resources = appContext().resources,
            )

        // 1. startDriveOAuthFlow handler
        viewModel.onReconnectDriveOAuth()
        waitUntilIdle { viewModel.uiState.value.statusMessage != null }
        assertEquals("Google Drive sign-in could not be started", viewModel.uiState.value.statusMessage)
        assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
        assertEquals(BackupRetryOperation.DriveSync, viewModel.uiState.value.failedOperation)

        // 2. loadSafFolderArchivesForRestore handler
        viewModel.onOpenSafRestorePicker("content://com.android.externalstorage.documents/tree/primary%3ABackups")
        waitUntilIdle { !viewModel.uiState.value.isLoadingSafArchives && viewModel.uiState.value.safArchivePickerError != null }
        assertEquals("Unable to read selected backup folder", viewModel.uiState.value.statusMessage)
        assertEquals("Unable to read selected backup folder", viewModel.uiState.value.safArchivePickerError)
        assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)

        // 3. executeRestoreStreaming failure handler
        viewModel.onRestoreArchiveUriSelected("content://com.android.externalstorage.documents/document/test.psmsbak")
        viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase("test-passphrase-123".toCharArray()))
        waitUntilIdle { !viewModel.uiState.value.isRestoring && viewModel.uiState.value.statusMessage != null }
        assertEquals("Backup verification failed", viewModel.uiState.value.statusMessage)
        assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
        assertEquals(BackupRetryOperation.Restore, viewModel.uiState.value.failedOperation)
    }

    @Test
    fun typedOAuthFlowOutcome_doesNotDependOnEnglishMessageText() {
        val logger = PrivacySafeLogger()
        val repo = FakeBackupConfigRepository()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder("oauth_typed")), logger)
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = BackupOrchestrator(repo, safStorage, NoOpDriveSyncClient, logger, argon2Config = testArgon2),
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = true,
                        ioDispatcher = Dispatchers.Unconfined,
                    ),
                safStorage = safStorage,
                resources = appContext().resources,
            )

        // Localized / non-English Connected outcome must still be recognized as success (no failedOperation)
        viewModel.finishDriveOAuthFlow(DriveOAuthFlowOutcome.Connected("Google Drive verbunden"))
        assertEquals("Google Drive verbunden", viewModel.uiState.value.statusMessage)
        assertEquals(BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)
        assertNull(viewModel.uiState.value.failedOperation)
        assertFalse(isBackupStatusError(viewModel.uiState.value))

        // Failed outcome even with an arbitrary non-English message must be classified as error
        viewModel.finishDriveOAuthFlow(DriveOAuthFlowOutcome.Failed("Verbindung abgebrochen"))
        assertEquals("Verbindung abgebrochen", viewModel.uiState.value.statusMessage)
        assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
        assertEquals(BackupRetryOperation.DriveSync, viewModel.uiState.value.failedOperation)
        assertTrue(isBackupStatusError(viewModel.uiState.value))
    }

    @Test
    fun typedStatusClassification_handlesErrorStylingAndAutoScrollWithoutEnglishMatching() {
        val errorState =
            BackupSettingsUiState(
                statusMessage = "Не удалось выполнить резервное копирование",
                statusKind = BackupStatusKind.ERROR,
            )
        assertTrue(isBackupStatusError(errorState))
        assertTrue(shouldAutoScrollBackupStatusToTop(recoveryAuthError = null, state = errorState))

        val contentUpdatedState =
            BackupSettingsUiState(
                statusMessage = "Contenu de sauvegarde mis à jour : SMS",
                statusKind = BackupStatusKind.CONTENT_UPDATED,
            )
        assertFalse(isBackupStatusError(contentUpdatedState))
        assertFalse(shouldAutoScrollBackupStatusToTop(recoveryAuthError = null, state = contentUpdatedState))

        val successState =
            BackupSettingsUiState(
                statusMessage = "Sauvegarde chiffrée vérifiée",
                statusKind = BackupStatusKind.SUCCESS,
            )
        assertFalse(isBackupStatusError(successState))
        assertTrue(shouldAutoScrollBackupStatusToTop(recoveryAuthError = null, state = successState))
    }

    @Test
    fun androidPlurals_formatBackupExecutionOutcome_usesVerifiedMessageCountPlurals() {
        val resources = appContext().resources
        val dummySafResult =
            SafWriteAndVerifyResult(
                writtenEntry =
                    SafArchiveEntry(
                        name = "backup.psmsbak",
                        uriString = "content://test/backup.psmsbak",
                        sizeBytes = 512L,
                        lastModifiedEpochMs = 1_765_000_000_000L,
                    ),
                verifiedPayloadSha256 = "a".repeat(64),
                rotatedOutCount = 0,
                retainedArchiveCount = 1,
            )
        val oneMsgOutcome =
            formatBackupExecutionOutcome(
                report = BackupExecutionReport(safResult = dummySafResult, driveMirrored = false, messageCount = 1),
                resources = resources,
            )
        val manyMsgOutcome =
            formatBackupExecutionOutcome(
                report = BackupExecutionReport(safResult = dummySafResult, driveMirrored = false, messageCount = 42),
                resources = resources,
            )
        assertEquals("Encrypted backup verified (1 message)", oneMsgOutcome.message)
        assertEquals(BackupStatusKind.SUCCESS, oneMsgOutcome.statusKind)
        assertEquals("Encrypted backup verified (42 messages)", manyMsgOutcome.message)
    }

    @Test
    fun androidPlurals_driveOAuthTokenTracker_usesExpiringSoonPlurals() {
        val resources = appContext().resources
        val issuedAt = 1_765_000_000_000L
        val status =
            DriveSyncStatus(
                enabled = true,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                publishingMode = OAuthPublishingMode.TESTING,
                tokenIssuedAtEpochMs = issuedAt,
            )
        val oneDayAlert =
            DriveOAuthTokenTracker.evaluateAlert(
                status = status,
                nowEpochMs = issuedAt + 6 * DriveOAuthTokenTracker.MILLIS_PER_DAY + 1_000L,
                resources = resources,
            )
        assertNotNull(oneDayAlert)
        assertEquals(DriveTokenHealthState.EXPIRING_SOON, oneDayAlert!!.healthState)
        assertEquals(1, oneDayAlert.remainingDays)
        assertEquals(
            "Google Drive sign-in expires in 1 day. Reconnect soon to keep cloud sync active.",
            oneDayAlert.message,
        )

        val threeDaysAlert =
            DriveOAuthTokenTracker.evaluateAlert(
                status = status,
                nowEpochMs = issuedAt + 4 * DriveOAuthTokenTracker.MILLIS_PER_DAY,
                resources = resources,
            )
        assertNotNull(threeDaysAlert)
        assertEquals(3, threeDaysAlert!!.remainingDays)
        assertEquals(
            "Google Drive sign-in expires in 3 days. Reconnect soon to keep cloud sync active.",
            threeDaysAlert.message,
        )
    }

    @Test
    fun androidPlurals_formatRestoreCompletedStatus_usesMediaAttachmentPlurals() {
        val resources = appContext().resources
        val oneAttachment =
            formatRestoreCompletedStatus(
                summary =
                    RestoreSummary(
                        totalInArchive = 5,
                        messagesInserted = 5,
                        duplicatesSkipped = 0,
                        conflictsPreserved = 0,
                        conflictsOverwritten = 0,
                        rulesMerged = 0,
                        remindersMerged = 0,
                        financeRecordsMerged = 0,
                        verifiedPayloadSha256 = "a".repeat(64),
                        attachmentsRestored = 1,
                    ),
                resources = resources,
            )
        val multiAttachment =
            formatRestoreCompletedStatus(
                summary =
                    RestoreSummary(
                        totalInArchive = 5,
                        messagesInserted = 5,
                        duplicatesSkipped = 0,
                        conflictsPreserved = 0,
                        conflictsOverwritten = 0,
                        rulesMerged = 0,
                        remindersMerged = 0,
                        financeRecordsMerged = 0,
                        verifiedPayloadSha256 = "a".repeat(64),
                        attachmentsRestored = 3,
                    ),
                resources = resources,
            )
        assertTrue("Expected singular attachment copy, got: $oneAttachment", oneAttachment.contains("1 media attachment"))
        assertFalse("Unexpected plural for 1 attachment: $oneAttachment", oneAttachment.contains("1 media attachments"))
        assertTrue("Expected plural attachment copy, got: $multiAttachment", multiAttachment.contains("3 media attachments"))
    }

    private fun assertNoTechnicalJargon(message: String) {
        val lower = message.lowercase()
        assertFalse("Message leaked SAF jargon: $message", Regex("\\bsaf\\b").containsMatchIn(lower))
        assertFalse("Message leaked DocumentsProvider jargon: $message", lower.contains("documentsprovider"))
        assertFalse("Message leaked tree root jargon: $message", lower.contains("tree root"))
        assertFalse("Message leaked stream jargon: $message", lower.contains("stream"))
        assertFalse("Message leaked sidecar blob jargon: $message", lower.contains("sidecar blob"))
    }
}
