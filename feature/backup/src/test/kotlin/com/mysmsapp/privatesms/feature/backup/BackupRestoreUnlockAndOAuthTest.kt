package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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
import java.io.ByteArrayInputStream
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

    private val viewModelStore = ViewModelStore()

    private val fastArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private class FakeTestDriveOAuthClient(
        var nextExchangeResult: DriveOAuthResult,
        var nextRefreshResult: DriveOAuthResult,
        var failCreateRequestMessage: String? = null,
    ) : DriveOAuthClient {
        val requestedScopes = mutableListOf<DriveSyncScopeMode>()
        val exchangedCodes = mutableListOf<String>()
        override val isSupportedInFlavor: Boolean = true

        override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest {
            failCreateRequestMessage?.let { throw IllegalArgumentException(it) }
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
        ): DriveOAuthRedirectResult =
            if (redirectUriString.contains("code=auth-code")) {
                DriveOAuthRedirectResult.AuthorizationCode("auth-code")
            } else {
                DriveOAuthRedirectResult.Cancelled("Google Drive sign-in cancelled")
            }

        override suspend fun exchangeAuthorizationCode(
            code: String,
            codeVerifier: String,
            redirectUri: String,
            nowEpochMs: Long,
        ): DriveOAuthResult {
            exchangedCodes += "$code:$codeVerifier"
            return nextExchangeResult
        }

        override suspend fun refreshAccessToken(
            refreshToken: String,
            nowEpochMs: Long,
        ): DriveOAuthResult = nextRefreshResult
    }

    private fun createSafFolderConfig(safUri: String): SafFolderConfig =
        SafFolderConfig(
            treeUri = safUri,
            displayPath = "Backups",
            providerType = SafProviderType.LOCAL_STORAGE,
            hasPersistedReadWritePermission = true,
        )

    private fun conflictSms(body: String) =
        SmsMessageRecord(
            providerMessageId = 42L,
            address = "+919876543210",
            timestampEpochMs = 1_764_920_000_000L,
            body = body,
            isIncoming = true,
        )

    private data class DriveOAuthFixture(
        val repo: FakeBackupConfigRepository,
        val driveClient: FakeRecordingDriveSyncClient,
        val oauthClient: FakeTestDriveOAuthClient,
        val viewModel: BackupSettingsViewModel,
    )

    private fun createDriveOAuthFixture(
        now: Long,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        folderName: String,
        nextExchangeResult: DriveOAuthResult,
        nextRefreshResult: DriveOAuthResult,
    ): DriveOAuthFixture {
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val gateway =
            DirectoryBackedSafTreeGateway(tempFolder.newFolder(folderName)).apply {
                grantPersistablePermission(safUri)
            }
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                safFolderConfig = createSafFolderConfig(safUri),
                driveSyncStatus = DriveSyncStatus(enabled = false, scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                driveAccessToken = null,
            ).apply {
                networkAvailable = true
                wifiConnected = true
            }
        val fakeDriveClient = FakeRecordingDriveSyncClient()
        val fakeOAuthClient = FakeTestDriveOAuthClient(nextExchangeResult, nextRefreshResult)
        val testDispatcherProvider =
            object : DispatcherProvider {
                override val io = ioDispatcher
                override val default = ioDispatcher
                override val main = ioDispatcher
            }
        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = SafBackupStorage(gateway, logger),
                driveSyncClient = fakeDriveClient,
                logger = logger,
                argon2Config = fastArgon2Config,
                dispatcherProvider = testDispatcherProvider,
                driveOAuthClient = fakeOAuthClient,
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
                            dispatcherProvider = testDispatcherProvider,
                        ),
                    driveOAuthClient = fakeOAuthClient,
                    dispatcherProvider = testDispatcherProvider,
                    options =
                        com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions(
                            clockEpochMs = { now },
                            isDriveSupportedOverride = true,
                            ioDispatcher = ioDispatcher,
                        ),
                ),
            )
        return DriveOAuthFixture(repo, fakeDriveClient, fakeOAuthClient, viewModel)
    }

    private fun createConflictRestoreViewModel(
        repo: FakeBackupConfigRepository,
        restoreStore: InMemorySmsRestoreStore,
        archiveBytes: ByteArray,
        streamOpenCount: AtomicInteger,
        dispatchers: DispatcherProvider,
    ): BackupSettingsViewModel {
        val logger = PrivacySafeLogger()
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage =
                            SafBackupStorage(
                                DirectoryBackedSafTreeGateway(tempFolder.newFolder("conflict_saf")),
                                logger,
                            ),
                        driveSyncClient = FakeRecordingDriveSyncClient(),
                        logger = logger,
                        argon2Config = fastArgon2Config,
                        dispatcherProvider = dispatchers,
                    ),
                restoreManager =
                    BackupRestoreManager(
                        store = restoreStore,
                        logger = logger,
                        dispatcherProvider = dispatchers,
                    ),
                archiveStreamOpener =
                    BackupArchiveStreamOpener { uri ->
                        assertEquals("content://saf/other-device.psmsbak", uri)
                        streamOpenCount.incrementAndGet()
                        ByteArrayInputStream(archiveBytes)
                    },
                dispatcherProvider = dispatchers,
                options =
                    com.mysmsapp.privatesms.feature.backup.ui
                        .BackupSettingsViewModelOptions(ioDispatcher = dispatchers.io),
            ),
        )
    }

    @Test
    fun onResolveRestoreConflict_reusesUserSuppliedCredential_streamsOnIoDispatcher_andZeroizesBuffer() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                val oldDevicePassphrase = "old-device-secret-passphrase"
                val archiveBytes =
                    createEncryptedArchive(
                        messages = listOf(conflictSms("Updated archive message body")),
                        passphrase = oldDevicePassphrase.toCharArray(),
                        recoveryKey = RecoveryKey.generate(),
                    )
                val restoreStore = InMemorySmsRestoreStore(initialMessages = listOf(conflictSms("Original local message body")))
                val getPassphraseCalls = AtomicInteger(0)
                val streamOpenCount = AtomicInteger(0)
                val repo =
                    object : FakeBackupConfigRepository(passphrase = "different-local-passphrase".toCharArray()) {
                        override fun getPassphraseChars(): CharArray =
                            super.getPassphraseChars().also { getPassphraseCalls.incrementAndGet() }
                    }
                val testDispatchers =
                    object : DispatcherProvider {
                        override val io = ioDispatcher
                        override val default = ioDispatcher
                        override val main = mainDispatcher
                    }
                val viewModel =
                    createConflictRestoreViewModel(
                        repo = repo,
                        restoreStore = restoreStore,
                        archiveBytes = archiveBytes,
                        streamOpenCount = streamOpenCount,
                        dispatchers = testDispatchers,
                    )
                advanceUntilIdle()

                viewModel.onRestoreArchiveUriSelected(
                    "content://saf/other-device.psmsbak",
                    "other-device.psmsbak",
                    archiveBytes.size.toLong(),
                )
                assertEquals(
                    archiveBytes.size.toLong(),
                    viewModel.uiState.value.pendingRestoreUnlock
                        ?.archiveSizeBytes,
                )

                val suppliedChars = oldDevicePassphrase.toCharArray()
                viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(suppliedChars))
                assertTrue(viewModel.uiState.value.isRestoring)
                advanceUntilIdle()

                val pendingConflict = requireNotNull(viewModel.uiState.value.pendingRestoreConfirmation)
                assertEquals(1, pendingConflict.conflictingMessageCount)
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
                assertTrue("User passphrase CharArray must be zeroized after conflict resolution", suppliedChars.all { it == '\u0000' })
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun pkceBrowserOAuth_failedExchangeLeavesDisabled_andValidExchangeAutoRefreshesOnBackup() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val now = 1_765_000_000_000L
                val fixture =
                    createDriveOAuthFixture(
                        now = now,
                        ioDispatcher = ioDispatcher,
                        folderName = "drive_oauth_saf_1",
                        nextExchangeResult = DriveOAuthResult.Failed(DriveOAuthErrorType.INVALID_GRANT, "Consent denied"),
                        nextRefreshResult =
                            DriveOAuthResult.Authorized(
                                DriveOAuthToken("ya29.refreshed_access_token", "1//refresh_token_1", now + 3_600_000L),
                            ),
                    )
                advanceUntilIdle()

                // 1. Failed exchange leaves Drive disabled
                fixture.viewModel.onToggleDriveSync(true)
                advanceUntilIdle()
                assertNotNull(fixture.viewModel.uiState.value.pendingDriveOAuthUrl)
                fixture.viewModel.onDriveOAuthBrowserLaunched()
                fixture.viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=auth-code&state=state-1")
                advanceUntilIdle()
                assertFalse(fixture.repo.getDriveSyncStatus().enabled)
                assertNull(fixture.repo.getDriveAccessToken())

                // 2. Successful PKCE exchange persists access + refresh tokens
                fixture.oauthClient.nextExchangeResult =
                    DriveOAuthResult.Authorized(
                        DriveOAuthToken("ya29.initial_access_token", "1//refresh_token_1", now - 10_000L),
                    )
                fixture.viewModel.onToggleDriveSync(true)
                advanceUntilIdle()
                fixture.viewModel.onDriveOAuthBrowserLaunched()
                fixture.viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=auth-code&state=state-2")
                advanceUntilIdle()
                assertEquals("ya29.initial_access_token", fixture.repo.getDriveAccessToken())
                assertEquals("1//refresh_token_1", fixture.repo.getDriveRefreshToken())
                assertTrue(fixture.repo.getDriveSyncStatus().enabled)

                // 3. Manual backup auto-refreshes expired token and reports Drive mirror success
                fixture.viewModel.onTriggerBackupNow()
                advanceUntilIdle()
                assertEquals("ya29.refreshed_access_token", fixture.driveClient.lastAccessToken)
                assertEquals("ya29.refreshed_access_token", fixture.repo.getDriveAccessToken())
                assertTrue(
                    fixture.viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("Synced to Google Drive"),
                )
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun pkceBrowserOAuth_revokedRefreshSurfacesBanner_andReconnectSavesFreshTokens() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val now = 1_765_000_000_000L
                val fixture =
                    createDriveOAuthFixture(
                        now = now,
                        ioDispatcher = ioDispatcher,
                        folderName = "drive_oauth_saf_2",
                        nextExchangeResult =
                            DriveOAuthResult.Authorized(
                                DriveOAuthToken("ya29.reconnected_token", "1//refresh_token_2", now + 3_600_000L),
                            ),
                        nextRefreshResult = DriveOAuthResult.Failed(DriveOAuthErrorType.INVALID_GRANT, "Refresh token revoked"),
                    )
                fixture.repo.updateDriveSyncStatus(
                    fixture.repo.getDriveSyncStatus().copy(enabled = true),
                )
                fixture.repo.updateDriveOAuthTokens("ya29.stale_token", "1//revoked_refresh", now - 5_000L)
                advanceUntilIdle()

                // Revoked refresh token surfaces INVALID_GRANT while SAF succeeds
                fixture.viewModel.onTriggerBackupNow()
                advanceUntilIdle()
                assertEquals(DriveOAuthErrorType.INVALID_GRANT, fixture.repo.getDriveSyncStatus().lastErrorType)
                assertNotNull(fixture.viewModel.uiState.value.driveBannerAlert)
                assertTrue(
                    fixture.viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("Google Drive needs reconnection"),
                )

                // Reconnect clears banner and saves fresh tokens
                fixture.viewModel.onReconnectDriveOAuth()
                advanceUntilIdle()
                fixture.viewModel.onDriveOAuthBrowserLaunched()
                fixture.viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=auth-code&state=state-1")
                advanceUntilIdle()
                assertEquals("ya29.reconnected_token", fixture.repo.getDriveAccessToken())
                assertEquals("1//refresh_token_2", fixture.repo.getDriveRefreshToken())
                assertEquals(DriveOAuthErrorType.NONE, fixture.repo.getDriveSyncStatus().lastErrorType)
                assertNull(fixture.viewModel.uiState.value.driveBannerAlert)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun setCustomBackupPassphrase_validatesLength_zeroizesInput_andEncryptsSubsequentBackups() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
                val gateway =
                    DirectoryBackedSafTreeGateway(tempFolder.newFolder("custom_passphrase_saf")).apply {
                        grantPersistablePermission(safUri)
                    }
                val logger = PrivacySafeLogger()
                val repo =
                    FakeBackupConfigRepository(
                        safFolderConfig = createSafFolderConfig(safUri),
                        passphrase = "initial-auto-passphrase".toCharArray(),
                    )
                val safStorage = SafBackupStorage(gateway, logger)
                val orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = safStorage,
                        driveSyncClient = FakeRecordingDriveSyncClient(),
                        logger = logger,
                        argon2Config = fastArgon2Config,
                    )
                val restoreStore = InMemorySmsRestoreStore()
                val viewModel =
                    registerBackupViewModelInStore(
                        viewModelStore,
                        BackupSettingsViewModel(
                            configRepository = repo,
                            orchestrator = orchestrator,
                            restoreManager = BackupRestoreManager(restoreStore, logger),
                            options =
                                com.mysmsapp.privatesms.feature.backup.ui
                                    .BackupSettingsViewModelOptions(ioDispatcher = ioDispatcher),
                        ),
                    )
                advanceUntilIdle()

                val shortChars = "short".toCharArray()
                viewModel.onPassphraseChangeAuthenticated()
                viewModel.onSaveBackupPassphrase(shortChars)
                assertNotNull(viewModel.uiState.value.passphraseError)
                assertTrue(shortChars.all { it == '\u0000' })

                val customChars = "MyCustomBackupPass!2026".toCharArray()
                viewModel.onSaveBackupPassphrase(customChars)
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.showPassphraseDialog)
                assertNull(viewModel.uiState.value.passphraseError)
                assertTrue(customChars.all { it == '\u0000' })
                assertEquals("MyCustomBackupPass!2026", String(repo.getPassphraseChars()))

                val report = orchestrator.runBackupNow(1_765_000_000_000L)
                val outcome =
                    BackupRestoreManager(restoreStore, logger).restoreFromArchiveStream(
                        openArchiveStream = { safStorage.openBackupStream(safUri, report.safResult.writtenEntry.uriString) },
                        credential = BackupUnlockCredential.Passphrase("MyCustomBackupPass!2026".toCharArray()),
                    )
                assertTrue(outcome is RestoreOutcome.Completed)
                assertEquals(1, restoreStore.currentMessages().size)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    @Suppress("LongMethod")
    fun corruptedCredentialFiles_recoverInKeystoreStoreAndViewModelWithoutCrashing() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                val application = ApplicationProvider.getApplicationContext<Application>()
                val repo = createCorruptedCredentialRepository(application)
                val logger = PrivacySafeLogger()
                val safDir = tempFolder.newFolder("recovery_saf")

                val viewModel =
                    registerBackupViewModelInStore(
                        viewModelStore,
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
                            options =
                                com.mysmsapp.privatesms.feature.backup.ui
                                    .BackupSettingsViewModelOptions(ioDispatcher = ioDispatcher),
                        ),
                    )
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
                assertEquals(
                    "Recovery key lookup must not block the calling thread synchronously",
                    "",
                    viewModel.uiState.value.printableRecoveryKey,
                )
                advanceUntilIdle()
                assertTrue(
                    "Fresh printable recovery key should be generated after recovery",
                    viewModel.uiState.value.printableRecoveryKey
                        .isNotBlank(),
                )
                assertTrue(viewModel.uiState.value.showRecoveryKeyDialog)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    private fun createCorruptedCredentialRepository(application: Application): SharedPrefsBackupConfigRepository {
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
        return SharedPrefsBackupConfigRepository(
            context = application,
            prefs = prefs,
            credentialStore = recoveredStore,
        )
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
