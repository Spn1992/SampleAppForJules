package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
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
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthToken
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRestoreUnlockAndOAuthTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2Config = Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = Argon2idConfig.MIN_ITERATIONS,
        parallelism = 1,
    )

    @Test
    fun onResolveRestoreConflict_reusesUserSuppliedCredential_streamsOnIoDispatcher_andZeroizesBuffer() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            val oldDevicePassphrase = "old-device-secret-passphrase"
            val conflictingMessage = SmsMessageRecord(
                providerMessageId = 42L,
                address = "+919876543210",
                timestampEpochMs = 1_764_920_000_000L,
                body = "Updated archive message body",
                isIncoming = true,
            )
            val archiveBytes = createEncryptedArchive(
                messages = listOf(conflictingMessage),
                passphrase = oldDevicePassphrase.toCharArray(),
                recoveryKey = RecoveryKey.generate(),
            )

            val existingLocalMessage = SmsMessageRecord(
                providerMessageId = 42L,
                address = "+919876543210",
                timestampEpochMs = 1_764_920_000_000L,
                body = "Original local message body",
                isIncoming = true,
            )
            val restoreStore = InMemorySmsRestoreStore(initialMessages = listOf(existingLocalMessage))
            val logger = PrivacySafeLogger()

            val getPassphraseCalls = AtomicInteger(0)
            val streamOpenCount = AtomicInteger(0)
            val repo = object : FakeBackupConfigRepository(
                passphrase = "different-local-passphrase".toCharArray(),
            ) {
                override fun getPassphraseChars(): CharArray {
                    getPassphraseCalls.incrementAndGet()
                    return super.getPassphraseChars()
                }
            }

            val safDir = tempFolder.newFolder("conflict_saf")
            val viewModel = BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = BackupOrchestrator(
                    configRepository = repo,
                    safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                    driveSyncClient = FakeRecordingDriveSyncClient(),
                    logger = logger,
                    argon2Config = fastArgon2Config,
                ),
                restoreManager = BackupRestoreManager(restoreStore, logger),
                archiveStreamOpener = BackupArchiveStreamOpener { uri ->
                    assertEquals("content://saf/other-device.psmsbak", uri)
                    streamOpenCount.incrementAndGet()
                    ByteArrayInputStream(archiveBytes)
                },
                ioDispatcher = ioDispatcher,
            )
            advanceUntilIdle()

            viewModel.onRestoreArchiveUriSelected(
                uriString = "content://saf/other-device.psmsbak",
                displayName = "other-device.psmsbak",
                sizeBytes = archiveBytes.size.toLong(),
            )
            assertNotNull(viewModel.uiState.value.pendingRestoreUnlock)
            assertEquals(archiveBytes.size.toLong(), viewModel.uiState.value.pendingRestoreUnlock?.archiveSizeBytes)

            val suppliedChars = oldDevicePassphrase.toCharArray()
            viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(suppliedChars))

            assertTrue(viewModel.uiState.value.isRestoring)
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isRestoring)
            val pendingConflict = viewModel.uiState.value.pendingRestoreConfirmation
            assertNotNull("Expected conflict confirmation", pendingConflict)
            assertEquals(1, pendingConflict!!.conflictingMessageCount)
            assertEquals("content://saf/other-device.psmsbak", pendingConflict.archiveUriString)
            assertNull(pendingConflict.archiveBytes)
            assertEquals(0, getPassphraseCalls.get())

            viewModel.onResolveRestoreConflict(overwriteExisting = true)
            assertTrue(viewModel.uiState.value.isRestoring)
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isRestoring)
            assertNull(viewModel.uiState.value.pendingRestoreConfirmation)
            assertEquals(0, getPassphraseCalls.get())
            assertTrue("Expected streaming opener to be called for both passes", streamOpenCount.get() >= 2)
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
    fun pkceBrowserOAuth_toggleAndReconnect_persistsAccessAndRefreshTokens_andAutoRefreshesOnBackup() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            val safDir = tempFolder.newFolder("drive_oauth_saf")
            val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission(safUri)
            }
            val logger = PrivacySafeLogger()
            val repo = FakeBackupConfigRepository(
                safFolderConfig = SafFolderConfig(
                    treeUri = safUri,
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
                driveSyncStatus = DriveSyncStatus(
                    enabled = false,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    tokenIssuedAtEpochMs = null,
                    lastErrorType = DriveOAuthErrorType.NONE,
                ),
                driveAccessToken = null,
                driveRefreshToken = null,
                driveAccessTokenExpiresAtEpochMs = null,
                networkAvailable = true,
                wifiConnected = true,
            )

            val now = 1_765_000_000_000L
            val fakeDriveClient = FakeRecordingDriveSyncClient()
            val requestedScopes = mutableListOf<DriveSyncScopeMode>()
            var nextExchangeResult: DriveOAuthResult = DriveOAuthResult.Failed(
                errorType = DriveOAuthErrorType.INVALID_GRANT,
                message = "Consent denied",
            )
            var nextRefreshResult: DriveOAuthResult = DriveOAuthResult.Authorized(
                DriveOAuthToken(
                    accessToken = "ya29.refreshed_access_token",
                    refreshToken = "1//refresh_token_1",
                    expiresAtEpochMs = now + 3_600_000L,
                ),
            )

            val fakeOAuthClient = object : DriveOAuthClient {
                override val isSupportedInFlavor: Boolean = true
                override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest {
                    requestedScopes += scopeMode
                    return DriveOAuthRequest(
                        authorizationUrl = "https://accounts.google.com/o/oauth2/v2/auth?state=state-${requestedScopes.size}",
                        state = "state-${requestedScopes.size}",
                        codeVerifier = "verifier-${requestedScopes.size}",
                        redirectUri = "com.mysmsapp.privatesms:/oauth2redirect",
                        scopeMode = scopeMode,
                    )
                }

                override fun parseRedirectUri(
                    redirectUriString: String,
                    expectedState: String,
                ): DriveOAuthRedirectResult {
                    return if (redirectUriString.contains("code=auth-code")) {
                        DriveOAuthRedirectResult.AuthorizationCode("auth-code")
                    } else {
                        DriveOAuthRedirectResult.Cancelled("Google Drive sign-in cancelled")
                    }
                }

                override suspend fun exchangeAuthorizationCode(
                    code: String,
                    codeVerifier: String,
                    redirectUri: String,
                    nowEpochMs: Long,
                ): DriveOAuthResult = nextExchangeResult

                override suspend fun refreshAccessToken(
                    refreshToken: String,
                    nowEpochMs: Long,
                ): DriveOAuthResult = nextRefreshResult
            }

            val orchestrator = BackupOrchestrator(
                configRepository = repo,
                safStorage = SafBackupStorage(gateway, logger),
                driveSyncClient = fakeDriveClient,
                logger = logger,
                argon2Config = fastArgon2Config,
                driveOAuthClient = fakeOAuthClient,
            )

            val viewModel = BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                driveOAuthClient = fakeOAuthClient,
                clockEpochMs = { now },
                isDriveSupportedOverride = true,
                ioDispatcher = ioDispatcher,
            )
            advanceUntilIdle()

            // 1. Toggle Drive on without token -> emits browser PKCE URL; failed exchange leaves Drive disabled.
            viewModel.onToggleDriveSync(true)
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.pendingDriveOAuthUrl)
            viewModel.onDriveOAuthBrowserLaunched()
            assertNull(viewModel.uiState.value.pendingDriveOAuthUrl)

            viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=auth-code&state=state-1")
            advanceUntilIdle()
            assertFalse(repo.getDriveSyncStatus().enabled)
            assertNull(repo.getDriveAccessToken())

            // 2. Retry toggle -> successful PKCE exchange persists access + refresh tokens + expiry.
            nextExchangeResult = DriveOAuthResult.Authorized(
                DriveOAuthToken(
                    accessToken = "ya29.initial_access_token",
                    refreshToken = "1//refresh_token_1",
                    expiresAtEpochMs = now - 10_000L, // Already expired to test automatic refresh!
                ),
            )
            viewModel.onToggleDriveSync(true)
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.pendingDriveOAuthUrl)
            viewModel.onDriveOAuthBrowserLaunched()
            viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=auth-code&state=state-2")
            advanceUntilIdle()

            assertEquals("ya29.initial_access_token", repo.getDriveAccessToken())
            assertEquals("1//refresh_token_1", repo.getDriveRefreshToken())
            assertTrue(repo.getDriveSyncStatus().enabled)
            assertEquals(DriveOAuthErrorType.NONE, repo.getDriveSyncStatus().lastErrorType)

            // 3. Manual "Back up now" automatically refreshes the expired token and reports Drive mirror success!
            viewModel.onTriggerBackupNow()
            advanceUntilIdle()

            assertEquals("ya29.refreshed_access_token", fakeDriveClient.lastAccessToken)
            assertEquals("ya29.refreshed_access_token", repo.getDriveAccessToken())
            assertTrue(
                "Manual backup status must report Drive mirror success: ${viewModel.uiState.value.statusMessage}",
                viewModel.uiState.value.statusMessage.orEmpty().contains("Mirrored to Google Drive"),
            )

            // 4. Expire token again and fail refresh with INVALID_GRANT -> SAF succeeds, Drive failure surfaced.
            repo.updateDriveOAuthTokens(
                accessToken = "ya29.stale_token",
                refreshToken = "1//revoked_refresh",
                expiresAtEpochMs = now - 5_000L,
            )
            nextRefreshResult = DriveOAuthResult.Failed(
                errorType = DriveOAuthErrorType.INVALID_GRANT,
                message = "Refresh token revoked",
            )
            viewModel.onTriggerBackupNow()
            advanceUntilIdle()

            assertEquals(DriveOAuthErrorType.INVALID_GRANT, repo.getDriveSyncStatus().lastErrorType)
            assertNotNull(viewModel.uiState.value.driveBannerAlert)
            assertTrue(
                "Manual backup status must report Drive reconnection needed: ${viewModel.uiState.value.statusMessage}",
                viewModel.uiState.value.statusMessage.orEmpty().contains("Google Drive needs reconnection"),
            )

            // 5. Reconnect clears the error banner and saves fresh token.
            nextExchangeResult = DriveOAuthResult.Authorized(
                DriveOAuthToken(
                    accessToken = "ya29.reconnected_token",
                    refreshToken = "1//refresh_token_2",
                    expiresAtEpochMs = now + 3_600_000L,
                ),
            )
            viewModel.onReconnectDriveOAuth()
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.pendingDriveOAuthUrl)
            viewModel.onDriveOAuthBrowserLaunched()
            viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=auth-code&state=state-3")
            advanceUntilIdle()

            assertEquals("ya29.reconnected_token", repo.getDriveAccessToken())
            assertEquals("1//refresh_token_2", repo.getDriveRefreshToken())
            assertEquals(DriveOAuthErrorType.NONE, repo.getDriveSyncStatus().lastErrorType)
            assertNull(viewModel.uiState.value.driveBannerAlert)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun setCustomBackupPassphrase_validatesLength_zeroizesInput_andEncryptsSubsequentBackups() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            val safDir = tempFolder.newFolder("custom_passphrase_saf")
            val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission(safUri)
            }
            val logger = PrivacySafeLogger()
            val repo = FakeBackupConfigRepository(
                safFolderConfig = SafFolderConfig(
                    treeUri = safUri,
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
                passphrase = "initial-auto-passphrase".toCharArray(),
            )
            val safStorage = SafBackupStorage(gateway, logger)
            val orchestrator = BackupOrchestrator(
                configRepository = repo,
                safStorage = safStorage,
                driveSyncClient = FakeRecordingDriveSyncClient(),
                logger = logger,
                argon2Config = fastArgon2Config,
            )
            val restoreStore = InMemorySmsRestoreStore()
            val viewModel = BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = BackupRestoreManager(restoreStore, logger),
                ioDispatcher = ioDispatcher,
            )
            advanceUntilIdle()

            // Short passphrase rejected and zeroized
            val shortChars = "short".toCharArray()
            viewModel.onOpenPassphraseDialog(true)
            viewModel.onSaveBackupPassphrase(shortChars)
            assertNotNull(viewModel.uiState.value.passphraseError)
            assertTrue(shortChars.all { it == '\u0000' })

            // Valid passphrase saved and zeroized
            val customChars = "MyCustomBackupPass!2026".toCharArray()
            viewModel.onSaveBackupPassphrase(customChars)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.showPassphraseDialog)
            assertNull(viewModel.uiState.value.passphraseError)
            assertTrue(customChars.all { it == '\u0000' })
            assertEquals("MyCustomBackupPass!2026", String(repo.getPassphraseChars()))

            // Trigger backup -> decrypts with the new custom passphrase
            val report = orchestrator.runBackupNow(1_765_000_000_000L)
            val archiveBytes = safStorage.readBackup(safUri, report.safResult.writtenEntry.uriString)
            val outcome = BackupRestoreManager(restoreStore, logger).restoreFromArchiveBytes(
                archiveBytes = archiveBytes,
                credential = BackupUnlockCredential.Passphrase("MyCustomBackupPass!2026".toCharArray()),
            )
            assertTrue(outcome is RestoreOutcome.Completed)
            assertEquals(1, restoreStore.currentMessages().size)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun corruptedCredentialFiles_recoverInKeystoreStoreAndViewModelWithoutCrashing() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val noBackupDir = tempFolder.newFolder("corrupted_no_backup")
            val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

            val initialStore = KeystoreBackupCredentialStore(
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

            val recoveredStore = KeystoreBackupCredentialStore(
                noBackupDir = noBackupDir,
                wrappingKeyProvider = { wrappingKey },
            )
            val prefs = application.getSharedPreferences("corrupted_recovery_prefs", Context.MODE_PRIVATE)
            val repo = SharedPrefsBackupConfigRepository(
                context = application,
                prefs = prefs,
                credentialStore = recoveredStore,
            )
            val logger = PrivacySafeLogger()
            val safDir = tempFolder.newFolder("recovery_saf")

            val viewModel = BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = BackupOrchestrator(
                    configRepository = repo,
                    safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                    driveSyncClient = FakeRecordingDriveSyncClient(),
                    logger = logger,
                    argon2Config = fastArgon2Config,
                ),
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                ioDispatcher = ioDispatcher,
            )
            assertEquals("", viewModel.uiState.value.printableRecoveryKey)

            advanceUntilIdle()

            // Recovery key stays hidden in UI state until biometric/PIN authentication
            assertEquals("", viewModel.uiState.value.printableRecoveryKey)
            assertEquals(
                BackupSettingsViewModel.CREDENTIAL_RECOVERY_NOTICE_TEXT,
                viewModel.uiState.value.credentialRecoveryNotice,
            )

            // After authentication, the freshly generated recovery key is revealed
            viewModel.onRecoveryKeyAuthenticated()
            assertTrue(
                "Fresh printable recovery key should be generated after recovery",
                viewModel.uiState.value.printableRecoveryKey.isNotBlank(),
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
        val payload = BackupPayload(
            createdAtEpochMs = 1_764_928_800_000L,
            messages = messages,
        )
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = object : BackupArtifactStore {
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
