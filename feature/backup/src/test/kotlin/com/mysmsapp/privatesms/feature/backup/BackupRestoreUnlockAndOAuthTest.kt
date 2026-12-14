package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthAuthenticator
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveReader
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRestoreUnlockAndOAuthTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Test
    fun onResolveRestoreConflict_reusesUserSuppliedCredential_runsOnIoDispatcher_andZeroizesBuffer() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                // Create archive on "old device" with a completely different passphrase than local repo.
                val oldDevicePassphrase = "old-device-secret-passphrase"
                val conflictingMessage =
                    SmsMessageRecord(
                        providerMessageId = 42L,
                        address = "+919876543210",
                        timestampEpochMs = 1_764_920_000_000L,
                        body = "Updated archive message body",
                        isIncoming = true,
                    )
                val archiveBytes =
                    createEncryptedArchive(
                        messages = listOf(conflictingMessage),
                        passphrase = oldDevicePassphrase.toCharArray(),
                        recoveryKey = RecoveryKey.generate(),
                    )

                // Local device already has a conflicting message in the same slot.
                val existingLocalMessage =
                    SmsMessageRecord(
                        providerMessageId = 42L,
                        address = "+919876543210",
                        timestampEpochMs = 1_764_920_000_000L,
                        body = "Original local message body",
                        isIncoming = true,
                    )
                val restoreStore = InMemorySmsRestoreStore(initialMessages = listOf(existingLocalMessage))
                val logger = PrivacySafeLogger()

                val getPassphraseCalls = AtomicInteger(0)
                val repo =
                    object : FakeBackupConfigRepository(
                        passphrase = "different-local-passphrase".toCharArray(),
                    ) {
                        override fun getPassphraseChars(): CharArray {
                            getPassphraseCalls.incrementAndGet()
                            return super.getPassphraseChars()
                        }
                    }

                val safDir = tempFolder.newFolder("conflict_saf")
                val viewModel =
                    BackupSettingsViewModel(
                        configRepository = repo,
                        orchestrator =
                            BackupOrchestrator(
                                configRepository = repo,
                                safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                                driveSyncClient = FakeRecordingDriveSyncClient(),
                                logger = logger,
                                argon2Config = fastArgon2Config,
                            ),
                        restoreManager = BackupRestoreManager(restoreStore, logger),
                        archiveReader =
                            BackupArchiveReader { uri ->
                                assertEquals("content://saf/other-device.psmsbak", uri)
                                archiveBytes
                            },
                        ioDispatcher = ioDispatcher,
                    )
                advanceUntilIdle()

                viewModel.onRestoreArchiveUriSelected(
                    uriString = "content://saf/other-device.psmsbak",
                    displayName = "other-device.psmsbak",
                )
                assertNotNull(viewModel.uiState.value.pendingRestoreUnlock)

                val suppliedChars = oldDevicePassphrase.toCharArray()
                viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(suppliedChars))

                // Must transition to isRestoring immediately before IO finishes (non-blocking).
                assertTrue(viewModel.uiState.value.isRestoring)
                advanceUntilIdle()

                // Conflict confirmation is required and holds the user-supplied credential.
                assertFalse(viewModel.uiState.value.isRestoring)
                val pendingConflict = viewModel.uiState.value.pendingRestoreConfirmation
                assertNotNull("Expected conflict confirmation", pendingConflict)
                assertEquals(1, pendingConflict!!.conflictingMessageCount)
                assertEquals(0, getPassphraseCalls.get())

                // Resolve conflict by overwriting existing message using the stored user credential.
                viewModel.onResolveRestoreConflict(overwriteExisting = true)
                assertTrue(viewModel.uiState.value.isRestoring)
                advanceUntilIdle()

                assertFalse(viewModel.uiState.value.isRestoring)
                assertNull(viewModel.uiState.value.pendingRestoreConfirmation)
                assertEquals(0, getPassphraseCalls.get())
                assertEquals("Updated archive message body", restoreStore.currentMessages().single().body)
                assertTrue(
                    "User passphrase CharArray must be zeroized after conflict resolution",
                    suppliedChars.all { it == '\u0000' },
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun enablingAndReconnectingDrive_acquiresOAuthToken_persistsIt_andUploadsWithoutInvalidGrant() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                val safDir = tempFolder.newFolder("drive_oauth_saf")
                val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
                val gateway =
                    DirectoryBackedSafTreeGateway(safDir).apply {
                        grantPersistablePermission(safUri)
                    }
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
                                enabled = false,
                                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                tokenIssuedAtEpochMs = null,
                                lastErrorType = DriveOAuthErrorType.NONE,
                            ),
                        driveAccessToken = null,
                        networkAvailable = true,
                        wifiConnected = true,
                    )

                val fakeDriveClient = FakeRecordingDriveSyncClient()
                val orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(gateway, logger),
                        driveSyncClient = fakeDriveClient,
                        logger = logger,
                        argon2Config = fastArgon2Config,
                    )

                var nextAuthResult: DriveOAuthResult =
                    DriveOAuthResult.Failed(
                        errorType = DriveOAuthErrorType.INVALID_GRANT,
                        message = "Consent denied",
                    )
                val requestedScopes = mutableListOf<DriveSyncScopeMode>()
                val authenticator =
                    object : DriveOAuthAuthenticator {
                        override val isSupportedInFlavor: Boolean = true

                        override suspend fun authorize(scopeMode: DriveSyncScopeMode): DriveOAuthResult {
                            requestedScopes += scopeMode
                            return nextAuthResult
                        }

                        override suspend fun handleResolutionResult(
                            resultCode: Int,
                            data: Intent?,
                        ): DriveOAuthResult = nextAuthResult
                    }

                val now = 1_765_000_000_000L
                val viewModel =
                    BackupSettingsViewModel(
                        configRepository = repo,
                        orchestrator = orchestrator,
                        restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                        driveOAuthAuthenticator = authenticator,
                        clockEpochMs = { now },
                        isDriveSupportedOverride = true,
                        ioDispatcher = ioDispatcher,
                    )
                advanceUntilIdle()

                // Failed OAuth must NOT enable Drive or set tokenIssuedAtEpochMs.
                viewModel.onToggleDriveSync(true)
                advanceUntilIdle()
                assertFalse(repo.getDriveSyncStatus().enabled)
                assertNull(repo.getDriveSyncStatus().tokenIssuedAtEpochMs)
                assertNull(repo.getDriveAccessToken())

                // Successful OAuth persists the token and marks Drive enabled + healthy.
                nextAuthResult = DriveOAuthResult.Authorized("ya29.acquired_oauth_access_token")
                viewModel.onToggleDriveSync(true)
                advanceUntilIdle()

                assertEquals(listOf(DriveSyncScopeMode.DRIVE_FILE_VISIBLE, DriveSyncScopeMode.DRIVE_FILE_VISIBLE), requestedScopes)
                assertEquals("ya29.acquired_oauth_access_token", repo.getDriveAccessToken())
                assertTrue(repo.getDriveSyncStatus().enabled)
                assertEquals(now, repo.getDriveSyncStatus().tokenIssuedAtEpochMs)
                assertEquals(DriveOAuthErrorType.NONE, repo.getDriveSyncStatus().lastErrorType)
                assertNull(viewModel.uiState.value.driveBannerAlert)

                // BackupOrchestrator.runBackupNow now uploads with the persisted token instead of INVALID_GRANT.
                val report = orchestrator.runBackupNow(now)
                assertTrue("Expected Drive mirror to succeed", report.driveMirrored)
                assertEquals(DriveOAuthErrorType.NONE, report.driveError)
                assertEquals("ya29.acquired_oauth_access_token", fakeDriveClient.lastAccessToken)

                // Simulate revoked token banner -> onReconnectDriveOAuth refreshes token and clears banner.
                repo.updateDriveSyncStatus(
                    repo.getDriveSyncStatus().copy(lastErrorType = DriveOAuthErrorType.INVALID_GRANT),
                )
                viewModel.refreshState()
                assertNotNull(viewModel.uiState.value.driveBannerAlert)

                nextAuthResult = DriveOAuthResult.Authorized("ya29.reconnected_oauth_token")
                viewModel.onReconnectDriveOAuth()
                advanceUntilIdle()

                assertEquals("ya29.reconnected_oauth_token", repo.getDriveAccessToken())
                assertEquals(DriveOAuthErrorType.NONE, repo.getDriveSyncStatus().lastErrorType)
                assertNull(viewModel.uiState.value.driveBannerAlert)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun corruptedCredentialFiles_recoverInKeystoreStoreAndViewModelWithoutCrashing() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                val application = ApplicationProvider.getApplicationContext<Application>()
                val noBackupDir = tempFolder.newFolder("corrupted_no_backup")
                val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

                // Seed valid credentials then corrupt both encrypted files.
                val initialStore =
                    KeystoreBackupCredentialStore(
                        noBackupDir = noBackupDir,
                        wrappingKeyProvider = { wrappingKey },
                    )
                initialStore.setPassphraseChars("old-passphrase".toCharArray())
                initialStore.setPrintableRecoveryKey("OLD1-OLD2-OLD3-OLD4")
                initialStore.setDriveAccessToken("ya29.old_token")

                File(noBackupDir, KeystoreBackupCredentialStore.WRAPPED_KEYSET_FILE_NAME)
                    .writeBytes("corrupted-keyset".toByteArray(StandardCharsets.UTF_8))
                File(noBackupDir, KeystoreBackupCredentialStore.ENCRYPTED_SECRETS_FILE_NAME)
                    .writeBytes("corrupted-secrets".toByteArray(StandardCharsets.UTF_8))

                val recoveredStore =
                    KeystoreBackupCredentialStore(
                        noBackupDir = noBackupDir,
                        wrappingKeyProvider = { wrappingKey },
                    )
                val prefs = application.getSharedPreferences("corrupted_recovery_prefs", Context.MODE_PRIVATE)
                val repo =
                    SharedPrefsBackupConfigRepository(
                        context = application,
                        prefs = prefs,
                        credentialStore = recoveredStore,
                    )
                val logger = PrivacySafeLogger()
                val safDir = tempFolder.newFolder("recovery_saf")

                // Constructing BackupSettingsViewModel must NOT throw synchronously or asynchronously.
                val viewModel =
                    BackupSettingsViewModel(
                        configRepository = repo,
                        orchestrator =
                            BackupOrchestrator(
                                configRepository = repo,
                                safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                                driveSyncClient = FakeRecordingDriveSyncClient(),
                                logger = logger,
                                argon2Config = fastArgon2Config,
                            ),
                        restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                        ioDispatcher = ioDispatcher,
                    )
                // Before IO finishes, printableRecoveryKey is not loaded synchronously on main.
                assertEquals("", viewModel.uiState.value.printableRecoveryKey)

                advanceUntilIdle()

                assertEquals(
                    BackupSettingsViewModel.CREDENTIAL_RECOVERY_NOTICE_TEXT,
                    viewModel.uiState.value.credentialRecoveryNotice,
                )
                // Recovery key must remain gated until user authenticates.
                assertEquals(
                    "Printable recovery key must remain hidden until explicitly authenticated",
                    "",
                    viewModel.uiState.value.printableRecoveryKey,
                )
                viewModel.onRecoveryKeyAuthenticated()
                assertTrue(
                    "Fresh printable recovery key should be generated after recovery",
                    viewModel.uiState.value.printableRecoveryKey
                        .isNotBlank(),
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    private fun createEncryptedArchive(
        messages: List<SmsMessageRecord>,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): ByteArray {
        val backupId = java.util.UUID.randomUUID()
        val archiveFile = File(tempFolder.root, "unlock-oauth-$backupId.psmsbak")
        val payload =
            BackupPayload(
                createdAtEpochMs = 1_764_928_800_000L,
                messages = messages,
            )
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream() = archiveFile.outputStream()

                    override fun openInputStream() = archiveFile.inputStream()
                },
            passphrase = passphrase.copyOf(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2Config,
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
        return archiveFile.readBytes()
    }

    private class FakeRecordingDriveSyncClient : DriveSyncClient {
        override val isSupportedInFlavor: Boolean = true
        var lastAccessToken: String? = null

        override suspend fun uploadEncryptedArchiveStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileName: String,
            archiveSizeBytes: Long,
            openArchiveStream: () -> InputStream,
            keepLastN: Int,
        ): DriveUploadOutcome {
            lastAccessToken = accessToken
            openArchiveStream().use { it.readBytes() }
            return DriveUploadOutcome.Success(
                fileId = "drive-file-1",
                folderId = "drive-folder-1",
                rotatedOutCount = 0,
            )
        }
    }
}
