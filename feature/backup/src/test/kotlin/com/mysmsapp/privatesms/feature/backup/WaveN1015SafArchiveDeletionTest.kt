package com.mysmsapp.privatesms.feature.backup

import android.app.Activity
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafStorageErrorMessages
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsTestFixtures
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.canRetryFailedBackupOperation
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class WaveN1015SafArchiveDeletionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun storageDelete_prunesUnreferencedBlobs_whenRemainingArchiveVerifiesCleanly() =
        runTest {
            val env = createSafTestEnv("storage_prune_ok")
            val keptSha = "a".repeat(64)
            val orphanSha = "b".repeat(64)
            env.writeBlob(keptSha)
            env.writeBlob(orphanSha)
            val keptArchive = env.writeStreamingArchive("sms-backup-kept.psmsbak", listOf(keptSha), 1_764_920_000_000L)
            val deletedArchive = env.writeStreamingArchive("sms-backup-deleted.psmsbak", listOf(orphanSha), 1_764_928_800_000L)
            val callerPassphrase = env.passphrase.copyOf()

            val result =
                env.storage.deleteArchiveWithSafeBlobPruningSuspend(
                    treeUri = TEST_TREE_URI,
                    archive = deletedArchive,
                    passphrase = callerPassphrase,
                    recoveryKey = env.recoveryKey,
                )

            assertEquals(deletedArchive, result.deletedArchive)
            assertEquals(listOf(keptArchive.name), result.remainingArchives.map { it.name })
            assertEquals(1, result.prunedBlobCount)
            assertNull(result.skippedBlobPruningReason)
            assertEquals(setOf(keptSha), env.storage.listBlobs(TEST_TREE_URI))
            assertTrue("Caller passphrase array must remain intact", callerPassphrase.contentEquals(env.passphrase))
        }

    @Test
    fun storageDelete_lastArchive_prunesAllBlobsEvenWithoutCredentials() =
        runTest {
            val env = createSafTestEnv("storage_delete_last")
            val blobSha = "c".repeat(64)
            env.writeBlob(blobSha)
            val onlyArchive = env.writeStreamingArchive("sms-backup-only.psmsbak", listOf(blobSha), 1_764_928_800_000L)

            val result =
                env.storage.deleteArchiveWithSafeBlobPruningSuspend(
                    treeUri = TEST_TREE_URI,
                    archive = onlyArchive,
                    passphrase = null,
                    recoveryKey = null,
                )

            assertTrue(result.remainingArchives.isEmpty())
            assertEquals(1, result.prunedBlobCount)
            assertNull(result.skippedBlobPruningReason)
            assertTrue(env.storage.listBlobs(TEST_TREE_URI).isEmpty())
        }

    @Test
    fun storageDelete_skipsBlobPruning_whenRemainingArchiveFailsVerification() =
        runTest {
            val env = createSafTestEnv("storage_unverified_remaining")
            val blobSha = "d".repeat(64)
            env.writeBlob(blobSha)
            env.writeCorruptedArchive("sms-backup-corrupted.psmsbak", 1_764_920_000_000L)
            val deletedArchive = env.writeStreamingArchive("sms-backup-good.psmsbak", listOf(blobSha), 1_764_928_800_000L)

            val result =
                env.storage.deleteArchiveWithSafeBlobPruningSuspend(
                    treeUri = TEST_TREE_URI,
                    archive = deletedArchive,
                    passphrase = env.passphrase.copyOf(),
                    recoveryKey = env.recoveryKey,
                )

            assertEquals(listOf("sms-backup-corrupted.psmsbak"), result.remainingArchives.map { it.name })
            assertEquals(0, result.prunedBlobCount)
            assertNotNull(result.skippedBlobPruningReason)
            assertTrue(result.skippedBlobPruningReason.orEmpty().contains("kept safely"))
            assertEquals(setOf(blobSha), env.storage.listBlobs(TEST_TREE_URI))
        }

    @Test
    fun storageDelete_skipsBlobPruning_whenCredentialsMissing() =
        runTest {
            val env = createSafTestEnv("storage_missing_creds")
            val blobSha = "e".repeat(64)
            env.writeBlob(blobSha)
            env.writeStreamingArchive("sms-backup-kept.psmsbak", listOf(blobSha), 1_764_920_000_000L)
            val deletedArchive = env.writeStreamingArchive("sms-backup-deleted.psmsbak", listOf(blobSha), 1_764_928_800_000L)

            val result =
                env.storage.deleteArchiveWithSafeBlobPruningSuspend(
                    treeUri = TEST_TREE_URI,
                    archive = deletedArchive,
                    passphrase = null,
                    recoveryKey = null,
                )

            assertEquals(listOf("sms-backup-kept.psmsbak"), result.remainingArchives.map { it.name })
            assertEquals(0, result.prunedBlobCount)
            assertNotNull(result.skippedBlobPruningReason)
            assertTrue(result.skippedBlobPruningReason.orEmpty().contains("kept safely"))
            assertEquals(setOf(blobSha), env.storage.listBlobs(TEST_TREE_URI))
        }

    @Test(expected = SecurityException::class)
    fun storageDelete_throwsSecurityException_whenWritePermissionExpired() =
        runTest {
            val env = createSafTestEnv("storage_perm_expired")
            val archive = env.writeStreamingArchive("sms-backup-locked.psmsbak", emptyList(), 1_764_928_800_000L)
            env.gateway.revokePersistablePermission(TEST_TREE_URI)

            env.storage.deleteArchiveWithSafeBlobPruningSuspend(
                treeUri = TEST_TREE_URI,
                archive = archive,
                passphrase = env.passphrase.copyOf(),
                recoveryKey = env.recoveryKey,
            )
        }

    @Test
    fun viewModelDelete_enforcesAuthAndFinanceLockGating_andConsumesOneShotToken() {
        val env = createSafTestEnv("vm_auth_gate")
        val archive = env.writeStreamingArchive("sms-backup-gated.psmsbak", emptyList(), 1_764_928_800_000L)
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                pbkdf2Iterations = 1_000,
            ).apply {
                configureFinancePin("1357".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            }
        val viewModel = env.createViewModel(financeAuthSessionManager = financeAuth)
        viewModel.onOpenSafRestorePicker(TEST_TREE_URI)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // 1. Direct unauthenticated call rejected
        viewModel.onDeleteSafArchive(archive)
        assertEquals(BackupSettingsViewModel.AUTH_REQUIRED_SAF_DELETE_ERROR, viewModel.uiState.value.statusMessage)
        assertEquals(1, env.storage.listBackups(TEST_TREE_URI).size)

        // 2. Finance lock active with financeVerified = false rejected
        viewModel.onDeleteSafArchiveAuthenticated(archive, financeVerified = false)
        assertEquals(BackupSettingsViewModel.AUTH_REQUIRED_SAF_DELETE_ERROR, viewModel.uiState.value.statusMessage)
        assertEquals(1, env.storage.listBackups(TEST_TREE_URI).size)

        // 3. Verified call succeeds and clears safLocalArchives for last archive
        viewModel.onDeleteSafArchiveAuthenticated(archive, financeVerified = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(env.storage.listBackups(TEST_TREE_URI).isEmpty())
        assertTrue(
            viewModel.uiState.value.safLocalArchives
                .isEmpty(),
        )
        assertEquals(BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)
        assertTrue(
            viewModel.uiState.value.statusMessage
                .orEmpty()
                .contains("Deleted ${archive.name} from backup folder"),
        )

        // 4. One-shot token is consumed so subsequent unauthenticated call is rejected
        viewModel.onDeleteSafArchive(archive)
        assertEquals(BackupSettingsViewModel.AUTH_REQUIRED_SAF_DELETE_ERROR, viewModel.uiState.value.statusMessage)
        assertEquals(
            BackupRetryOperation.SafDeleteArchive(archive = archive, treeUri = TEST_TREE_URI),
            viewModel.uiState.value.failedOperation,
        )
    }

    @Test
    fun viewModelDelete_reportsSkippedPruning_whenCredentialsUnavailable() {
        val env = createSafTestEnv("vm_missing_creds")
        val blobSha = "f".repeat(64)
        env.writeBlob(blobSha)
        env.writeStreamingArchive("sms-backup-kept.psmsbak", listOf(blobSha), 1_764_920_000_000L)
        val target = env.writeStreamingArchive("sms-backup-target.psmsbak", listOf(blobSha), 1_764_928_800_000L)
        val brokenCredsRepo =
            object : FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = TEST_TREE_URI,
                        displayPath = "Backups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
            ) {
                override fun getPassphraseChars(): CharArray = throw IllegalStateException("Keystore unavailable")

                override fun getPrintableRecoveryKey(): String = throw IllegalStateException("Keystore unavailable")
            }
        val viewModel = env.createViewModel(repoOverride = brokenCredsRepo)
        viewModel.onOpenSafRestorePicker(TEST_TREE_URI)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        viewModel.onDeleteSafArchiveAuthenticated(target, financeVerified = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val state = viewModel.uiState.value
        assertEquals(BackupStatusKind.SUCCESS, state.statusKind)
        assertEquals(listOf("sms-backup-kept.psmsbak"), state.safLocalArchives.map { it.name })
        assertTrue(state.statusMessage.orEmpty().contains("kept safely"))
        assertEquals(setOf(blobSha), env.storage.listBlobs(TEST_TREE_URI))
    }

    @Test
    fun viewModelDelete_expiredPermission_surfacesErrorClearsListAndSupportsRetry() {
        val env = createSafTestEnv("vm_expired_perm")
        val target = env.writeStreamingArchive("sms-backup-expired.psmsbak", emptyList(), 1_764_928_800_000L)
        val viewModel = env.createViewModel()
        viewModel.onOpenSafRestorePicker(TEST_TREE_URI)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, viewModel.uiState.value.safLocalArchives.size)

        env.gateway.revokePersistablePermission(TEST_TREE_URI)
        viewModel.onDeleteSafArchiveAuthenticated(target, financeVerified = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val failedState = viewModel.uiState.value
        assertEquals(BackupStatusKind.ERROR, failedState.statusKind)
        assertEquals(SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED, failedState.statusMessage)
        assertEquals(SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED, failedState.safArchivePickerError)
        assertTrue(failedState.safLocalArchives.isEmpty())
        assertEquals(BackupRetryOperation.SafDeleteArchive(archive = target, treeUri = TEST_TREE_URI), failedState.failedOperation)
        assertTrue(canRetryFailedBackupOperation(failedState))
        assertFalse(failedState.isDeletingSafBackups)

        // Re-grant permission and retry cleanly
        env.gateway.grantPersistablePermission(TEST_TREE_URI)
        viewModel.onDeleteSafArchiveAuthenticated(target, financeVerified = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)
        assertNull(viewModel.uiState.value.failedOperation)
    }

    @Test
    fun safRestoreSheet_deleteButtonMeets48dpAndRequiresConfirmationDialog() {
        val archives =
            listOf(
                SafArchiveEntry("sms-backup-latest.psmsbak", "content://saf/latest", 10_240L, 1_764_928_800_000L),
                SafArchiveEntry("sms-backup-older.psmsbak", "content://saf/older", 8_192L, 1_764_842_400_000L),
            )
        var deletedArchive: SafArchiveEntry? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            showSafRestorePickerSheet = true,
                            safLocalArchives = archives,
                        ),
                    onDeleteSafArchive = { deletedArchive = it },
                )
            }
        }
        composeRule.waitForIdle()

        val overflowBtn = composeRule.onNodeWithTag("saf_archive_overflow_btn_sms-backup-older.psmsbak")
        overflowBtn.assertIsDisplayed()
        overflowBtn.assertWidthIsAtLeast(48.dp)
        overflowBtn.assertHeightIsAtLeast(48.dp)

        overflowBtn.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saf_archive_delete_btn_sms-backup-older.psmsbak").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saf_delete_single_confirm_dialog").assertIsDisplayed()
        assertNull(deletedArchive)

        // Cancel keeps archive untouched
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saf_delete_single_confirm_dialog").assertDoesNotExist()
        assertNull(deletedArchive)

        // Confirm invokes callback
        overflowBtn.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saf_archive_delete_btn_sms-backup-older.psmsbak").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saf_delete_single_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals("sms-backup-older.psmsbak", deletedArchive?.name)
    }

    @Test
    fun backupSettingsRoute_authenticatesAndDeletesSafArchiveEndToEnd() {
        val env = createSafTestEnv("route_e2e_delete")
        val target = env.writeStreamingArchive("sms-backup-route.psmsbak", emptyList(), 1_764_928_800_000L)
        val viewModel = env.createViewModel()
        viewModel.onOpenSafRestorePicker(TEST_TREE_URI)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val biometricAuth =
            object : VaultBiometricAuthenticator {
                var promptCount = 0

                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) {
                    promptCount++
                    onResult(VaultBiometricAuthResult.Succeeded)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = VaultAuthSessionManager(),
                    biometricAuthenticator = biometricAuth,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("saf_archive_overflow_btn_${target.name}").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saf_archive_delete_btn_${target.name}").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saf_delete_single_confirm_btn").performClick()
        composeRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, biometricAuth.promptCount)
        assertTrue(env.storage.listBackups(TEST_TREE_URI).isEmpty())
        assertTrue(
            viewModel.uiState.value.safLocalArchives
                .isEmpty(),
        )
        composeRule.onNodeWithTag("saf_restore_empty_box").assertIsDisplayed()
    }

    private fun createSafTestEnv(folderName: String): SafDeleteTestEnv {
        val dir = tempFolder.newFolder(folderName)
        val gateway = DirectoryBackedSafTreeGateway(dir).apply { grantPersistablePermission(TEST_TREE_URI) }
        val logger = PrivacySafeLogger()
        val storage = SafBackupStorage(gateway = gateway, logger = logger, streamingEngine = StreamingBackupEngine())
        val repo =
            FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = TEST_TREE_URI,
                        displayPath = "Backups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
            )
        return SafDeleteTestEnv(gateway = gateway, storage = storage, repo = repo, logger = logger)
    }

    private companion object {
        const val TEST_TREE_URI = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
    }
}

private class SafDeleteTestEnv(
    val gateway: DirectoryBackedSafTreeGateway,
    val storage: SafBackupStorage,
    val repo: FakeBackupConfigRepository,
    val logger: PrivacySafeLogger,
) {
    val passphrase: CharArray = repo.getPassphraseChars()
    val recoveryKey: RecoveryKey = RecoveryKey.parse(repo.getPrintableRecoveryKey())

    fun writeBlob(sha256Hex: String) {
        storage.writeBlobStream(TREE_URI, sha256Hex) { out ->
            out.write("encrypted-blob-$sha256Hex".toByteArray())
        }
    }

    fun writeCorruptedArchive(
        fileName: String,
        epochMs: Long,
    ): SafArchiveEntry {
        val session = gateway.openArchiveOutputStream(TREE_URI, fileName, epochMs)
        session.outputStream.use { it.write("PSMSBAK2-corrupted-payload".toByteArray()) }
        return session.complete()
    }

    fun writeStreamingArchive(
        fileName: String,
        referencedBlobShas: List<String>,
        epochMs: Long,
    ): SafArchiveEntry {
        var writtenEntry: SafArchiveEntry? = null
        val store =
            SafDocumentBackupStore(
                outputOpener = {
                    val session = gateway.openArchiveOutputStream(TREE_URI, fileName, epochMs)
                    object : java.io.FilterOutputStream(session.outputStream) {
                        override fun close() {
                            super.close()
                            writtenEntry = session.complete()
                        }
                    }
                },
                inputOpener = { gateway.openArchiveInputStream(TREE_URI, writtenEntry?.uriString ?: fileName) },
            )
        val backupId = UUID.randomUUID()
        val engine = StreamingBackupEngine()
        val argon2 = Argon2idConfig(Argon2idConfig.MIN_MEMORY_KIB, Argon2idConfig.MIN_ITERATIONS, 1)
        engine.createAndVerifyBackup(store, passphrase.copyOf(), recoveryKey, argon2, backupId, epochMs) { out ->
            val writer = BackupArchiveNdjsonCodec.openWriter(out)
            writer.writeRecord(NdjsonArchiveRecord.Header(backupId = backupId.toString(), createdAtEpochMs = epochMs))
            writer.writeRecord(NdjsonArchiveRecord.Sms(SmsMessageRecord("+15551234567", epochMs, "Test SMS")))
            referencedBlobShas.forEach { sha ->
                writer.writeRecord(
                    NdjsonArchiveRecord.BlobRef(
                        SidecarBlobReference(
                            sha256Hex = sha,
                            keyBase64 = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                            originBackupId = backupId.toString(),
                            plaintextSizeBytes = 64L,
                            contentType = "image/jpeg",
                        ),
                    ),
                )
            }
            writer.flush()
        }
        return checkNotNull(writtenEntry)
    }

    fun createViewModel(
        repoOverride: FakeBackupConfigRepository = repo,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
    ): BackupSettingsViewModel =
        BackupSettingsViewModel(
            configRepository = repoOverride,
            orchestrator =
                BackupOrchestrator(
                    configRepository = repoOverride,
                    safStorage = storage,
                    driveSyncClient = DriveSyncClientFactory.create(logger),
                    logger = logger,
                    argon2Config = Argon2idConfig(Argon2idConfig.MIN_MEMORY_KIB, Argon2idConfig.MIN_ITERATIONS, 1),
                ),
            restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
            options = BackupSettingsViewModelOptions(isDriveSupportedOverride = true, ioDispatcher = Dispatchers.Unconfined),
            safStorage = storage,
            financeAuthSessionManager = financeAuthSessionManager,
        )

    private companion object {
        const val TREE_URI = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
    }
}
