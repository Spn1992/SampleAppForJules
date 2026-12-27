package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.DriveTokenHealthState
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthToken
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.DriveTokenResolution
import com.mysmsapp.privatesms.feature.backup.ui.resolveValidDriveAccessToken
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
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
import java.io.File
import javax.crypto.KeyGenerator

@Suppress("TooManyFunctions")
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriveOAuthHardeningTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val viewModelStore = ViewModelStore()

    @Test
    fun pkceBrowserOAuth_blankClientIdFailsFastWithoutLaunchingBrowser() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val fixture = createFixture(ioDispatcher, "drive_oauth_blank_client_id")
                fixture.oauthClient.failCreateRequestMessage =
                    "Google Drive OAuth client ID is not configured for this build (set DRIVE_OAUTH_CLIENT_ID)."
                advanceUntilIdle()

                fixture.viewModel.onToggleDriveSync(true)
                advanceUntilIdle()

                assertFalse(fixture.viewModel.uiState.value.isAuthorizingDrive)
                assertNull(fixture.viewModel.uiState.value.pendingDriveOAuthUrl)
                assertNull(fixture.repo.getPendingDriveOAuthRequest())
                assertEquals(
                    "Google Drive sign-in could not be started",
                    fixture.viewModel.uiState.value.statusMessage,
                )
                assertFalse(
                    fixture.viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("DRIVE_OAUTH_CLIENT_ID"),
                )
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun pkceBrowserOAuth_browserCancellationResetsStateOnResume_andAllowsImmediateRetry() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val fixture =
                    createFixture(
                        ioDispatcher = ioDispatcher,
                        folderName = "drive_oauth_browser_cancel",
                        nextExchangeResult =
                            DriveOAuthResult.Authorized(
                                DriveOAuthToken("ya29.retry_token", "1//retry_refresh", DEFAULT_NOW_MS + ONE_HOUR_MS),
                            ),
                    )
                advanceUntilIdle()

                fixture.viewModel.onToggleDriveSync(true)
                advanceUntilIdle()
                assertTrue(fixture.viewModel.uiState.value.isAuthorizingDrive)
                assertNotNull(fixture.repo.getPendingDriveOAuthRequest())

                fixture.viewModel.onDriveOAuthBrowserLaunched()
                fixture.viewModel.onBackupSettingsResumed()
                advanceUntilIdle()

                assertFalse(fixture.viewModel.uiState.value.isAuthorizingDrive)
                assertNull(fixture.repo.getPendingDriveOAuthRequest())
                assertTrue(
                    fixture.viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("cancelled", ignoreCase = true),
                )

                fixture.viewModel.onToggleDriveSync(true)
                advanceUntilIdle()
                fixture.viewModel.onDriveOAuthBrowserLaunched()
                fixture.viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=auth-code&state=state-2")
                advanceUntilIdle()

                assertFalse(fixture.viewModel.uiState.value.isAuthorizingDrive)
                assertTrue(fixture.repo.getDriveSyncStatus().enabled)
                assertEquals("ya29.retry_token", fixture.repo.getDriveAccessToken())
                assertNull(fixture.repo.getPendingDriveOAuthRequest())
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun pkceBrowserOAuth_processDeathRecoveryRestoresPersistedStateAndConsumesRedirect() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val application = ApplicationProvider.getApplicationContext<Application>()
                DriveOAuthRedirectBridge.clearPendingRedirect(application)
                val noBackupDir = tempFolder.newFolder("process_death_no_backup")
                val safDir = tempFolder.newFolder("process_death_saf")
                val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val prefs = application.getSharedPreferences("process_death_oauth_prefs", Context.MODE_PRIVATE)
                prefs.edit().clear().commit()
                val oauthClient =
                    HardeningFakeDriveOAuthClient(
                        nextExchangeResult =
                            DriveOAuthResult.Authorized(
                                DriveOAuthToken("ya29.recovered_after_kill", "1//recovered_refresh", DEFAULT_NOW_MS + ONE_HOUR_MS),
                            ),
                    )

                fun createRepo() =
                    SharedPrefsBackupConfigRepository(
                        context = application,
                        prefs = prefs,
                        credentialStore = KeystoreBackupCredentialStore(noBackupDir = noBackupDir, wrappingKeyProvider = { wrappingKey }),
                    )

                val repo1 = createRepo()
                val vm1 = buildViewModel(repo1, safDir, oauthClient, ioDispatcher) { DEFAULT_NOW_MS }
                advanceUntilIdle()
                vm1.onToggleDriveSync(true)
                advanceUntilIdle()
                vm1.onDriveOAuthBrowserLaunched()
                assertNotNull(repo1.getPendingDriveOAuthRequest())

                DriveOAuthRedirectBridge.clearInMemoryForTest()
                DriveOAuthRedirectBridge.deliverRedirect(
                    uriString = "com.mysmsapp.privatesms.debug:/oauth2redirect?code=auth-code&state=state-1",
                    context = application,
                    nowEpochMs = DEFAULT_NOW_MS + 5_000L,
                )
                DriveOAuthRedirectBridge.clearInMemoryForTest()

                val repo2 = createRepo()
                val vm2 = buildViewModel(repo2, safDir, oauthClient, ioDispatcher) { DEFAULT_NOW_MS }
                advanceUntilIdle()

                assertFalse(vm2.uiState.value.isAuthorizingDrive)
                assertTrue(repo2.getDriveSyncStatus().enabled)
                assertEquals(DriveSyncScopeMode.DRIVE_FILE_VISIBLE, repo2.getDriveSyncStatus().grantedScopeMode)
                assertEquals("ya29.recovered_after_kill", repo2.getDriveAccessToken())
                assertEquals("1//recovered_refresh", repo2.getDriveRefreshToken())
                assertEquals(listOf("auth-code:verifier-1"), oauthClient.exchangedCodes)
                assertNull(repo2.getPendingDriveOAuthRequest())
                assertNull(repo2.consumePendingDriveOAuthRedirectUri())
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun pkceBrowserOAuth_expiredPendingRequestIsClearedAndRejected() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                var currentNow = DEFAULT_NOW_MS
                val fixture =
                    createFixture(
                        ioDispatcher = ioDispatcher,
                        folderName = "drive_oauth_expired",
                        nextExchangeResult =
                            DriveOAuthResult.Authorized(
                                DriveOAuthToken("ya29.should_not_be_used", "1//none", DEFAULT_NOW_MS + ONE_HOUR_MS),
                            ),
                        clockEpochMs = { currentNow },
                    )
                advanceUntilIdle()

                fixture.viewModel.onToggleDriveSync(true)
                advanceUntilIdle()
                fixture.viewModel.onDriveOAuthBrowserLaunched()

                currentNow += PendingDriveOAuthRequest.DEFAULT_TTL_MS + 1_000L
                fixture.viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=auth-code&state=state-1")
                advanceUntilIdle()

                assertFalse(fixture.repo.getDriveSyncStatus().enabled)
                assertNull(fixture.repo.getPendingDriveOAuthRequest())
                assertTrue(fixture.oauthClient.exchangedCodes.isEmpty())
                assertTrue(
                    fixture.viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("expired", ignoreCase = true),
                )
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun scopeSwitch_clearsTokensAndRemoteFolderId_andTriggersReconsent() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val fixture =
                    createFixture(
                        ioDispatcher = ioDispatcher,
                        folderName = "drive_oauth_scope_switch",
                        nextExchangeResult =
                            DriveOAuthResult.Authorized(
                                DriveOAuthToken("ya29.visible_token", "1//visible_refresh", DEFAULT_NOW_MS + ONE_HOUR_MS),
                            ),
                    )
                advanceUntilIdle()

                fixture.viewModel.onToggleDriveSync(true)
                advanceUntilIdle()
                fixture.viewModel.onDriveOAuthBrowserLaunched()
                fixture.viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=auth-code&state=state-1")
                advanceUntilIdle()
                fixture.repo.updateDriveSyncStatus(fixture.repo.getDriveSyncStatus().copy(remoteFolderId = "visible_folder_99"))
                assertEquals(DriveSyncScopeMode.DRIVE_FILE_VISIBLE, fixture.repo.getDriveSyncStatus().grantedScopeMode)

                fixture.oauthClient.nextExchangeResult =
                    DriveOAuthResult.Authorized(
                        DriveOAuthToken("ya29.appdata_token", "1//appdata_refresh", DEFAULT_NOW_MS + ONE_HOUR_MS),
                    )
                fixture.viewModel.onRequestDriveScopeMode(DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN)
                assertTrue(fixture.viewModel.uiState.value.showAppDataKeystoreWarningDialog)
                fixture.viewModel.onConfirmAppDataKeystoreLockIn()
                advanceUntilIdle()

                assertNull(fixture.repo.getDriveAccessToken())
                assertNull(fixture.repo.getDriveRefreshToken())
                assertNull(fixture.repo.getDriveSyncStatus().remoteFolderId)
                assertNull(fixture.repo.getDriveSyncStatus().grantedScopeMode)
                assertEquals(DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN, fixture.repo.getDriveSyncStatus().scopeMode)
                assertEquals(DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN, fixture.oauthClient.requestedScopes.last())
                assertNotNull(fixture.viewModel.uiState.value.pendingDriveOAuthUrl)

                fixture.viewModel.onDriveOAuthBrowserLaunched()
                fixture.viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=auth-code&state=state-2")
                advanceUntilIdle()
                assertEquals(DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN, fixture.repo.getDriveSyncStatus().grantedScopeMode)
                assertEquals("ya29.appdata_token", fixture.repo.getDriveAccessToken())
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun orchestrator_rejectsScopeMismatchWithInsufficientScopeAlert() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val fixture = createFixture(ioDispatcher, "drive_oauth_scope_mismatch")
                advanceUntilIdle()

                fixture.repo.updateDriveOAuthTokens(
                    accessToken = "ya29.appdata_token",
                    refreshToken = "1//appdata_refresh",
                    expiresAtEpochMs = DEFAULT_NOW_MS + ONE_HOUR_MS,
                )
                fixture.repo.updateDriveSyncStatus(
                    DriveSyncStatus(
                        enabled = true,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        grantedScopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                        lastErrorType = DriveOAuthErrorType.NONE,
                    ),
                )

                fixture.viewModel.onTriggerBackupNow()
                advanceUntilIdle()

                assertEquals(DriveOAuthErrorType.INSUFFICIENT_SCOPE, fixture.repo.getDriveSyncStatus().lastErrorType)
                assertEquals(
                    "Reconnect",
                    fixture.viewModel.uiState.value.driveBannerAlert
                        ?.actionLabel,
                )
                assertTrue(
                    fixture.viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("missing folder permissions", ignoreCase = true),
                )
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    private fun createFixture(
        ioDispatcher: CoroutineDispatcher,
        folderName: String,
        nextExchangeResult: DriveOAuthResult = DriveOAuthResult.Cancelled(),
        clockEpochMs: () -> Long = { DEFAULT_NOW_MS },
    ): HardeningOAuthFixture {
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val safDir = tempFolder.newFolder(folderName)
        val repo =
            FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = safUri,
                        displayPath = "Backups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
                driveSyncStatus = DriveSyncStatus(enabled = false, scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                driveAccessToken = null,
            ).apply {
                networkAvailable = true
                wifiConnected = true
            }
        val oauthClient = HardeningFakeDriveOAuthClient(nextExchangeResult = nextExchangeResult)
        val viewModel = buildViewModel(repo, safDir, oauthClient, ioDispatcher, safUri, clockEpochMs)
        return HardeningOAuthFixture(repo, oauthClient, viewModel)
    }

    @Suppress("LongParameterList")
    private fun buildViewModel(
        repo: BackupConfigRepository,
        safDir: File,
        oauthClient: HardeningFakeDriveOAuthClient,
        ioDispatcher: CoroutineDispatcher,
        safUri: String? = null,
        clockEpochMs: () -> Long = { DEFAULT_NOW_MS },
    ): BackupSettingsViewModel {
        val gateway =
            DirectoryBackedSafTreeGateway(safDir).apply {
                if (safUri != null) grantPersistablePermission(safUri)
            }
        val logger = PrivacySafeLogger()
        val dispatchers =
            object : DispatcherProvider {
                override val io = ioDispatcher
                override val default = ioDispatcher
                override val main = ioDispatcher
            }
        val fastArgon2 =
            Argon2idConfig(
                memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                iterations = Argon2idConfig.MIN_ITERATIONS,
                parallelism = 1,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(gateway, logger),
                        driveSyncClient = HardeningNoOpDriveSyncClient(),
                        logger = logger,
                        argon2Config = fastArgon2,
                        dispatcherProvider = dispatchers,
                        driveOAuthClient = oauthClient,
                    ),
                restoreManager =
                    BackupRestoreManager(
                        store = InMemorySmsRestoreStore(),
                        logger = logger,
                        dispatcherProvider = dispatchers,
                    ),
                driveOAuthClient = oauthClient,
                dispatcherProvider = dispatchers,
                options =
                    BackupSettingsViewModelOptions(
                        clockEpochMs = clockEpochMs,
                        isDriveSupportedOverride = true,
                        ioDispatcher = ioDispatcher,
                    ),
            ),
        )
    }

    @Test
    fun resolveValidDriveAccessToken_nullRefreshTokenPreservesTokenIssuedAtEpochMs() =
        runTest {
            val issuedAt = DEFAULT_NOW_MS
            val dayFiveNow = issuedAt + 5L * 24L * ONE_HOUR_MS
            val repo = FakeBackupConfigRepository()
            repo.updateDriveOAuthTokens(
                accessToken = "ya29.expired",
                refreshToken = "1//original-refresh",
                expiresAtEpochMs = issuedAt + ONE_HOUR_MS,
            )
            val initialStatus =
                DriveSyncStatus(
                    enabled = true,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    tokenIssuedAtEpochMs = issuedAt,
                )
            repo.updateDriveSyncStatus(initialStatus)

            val oauthClient =
                HardeningFakeDriveOAuthClient(
                    nextExchangeResult = DriveOAuthResult.Cancelled(),
                    nextRefreshResult =
                        DriveOAuthResult.Authorized(
                            DriveOAuthToken(
                                accessToken = "ya29.refreshed",
                                refreshToken = null,
                                expiresAtEpochMs = dayFiveNow + ONE_HOUR_MS,
                            ),
                        ),
                )

            val resolution =
                resolveValidDriveAccessToken(
                    configRepository = repo,
                    driveOAuthClient = oauthClient,
                    driveStatus = initialStatus,
                    nowEpochMs = dayFiveNow,
                )

            assertTrue(resolution is DriveTokenResolution.Valid)
            val valid = resolution as DriveTokenResolution.Valid
            assertEquals("ya29.refreshed", valid.accessToken)
            assertEquals(issuedAt, valid.updatedStatus.tokenIssuedAtEpochMs)
            assertEquals(issuedAt, repo.getDriveSyncStatus().tokenIssuedAtEpochMs)
            assertEquals("1//original-refresh", repo.getDriveRefreshToken())
        }

    @Test
    fun resolveValidDriveAccessToken_echoedSameRefreshTokenPreservesIssuedAt_andTriggersExpiringSoonOnDay4Plus() =
        runTest {
            val issuedAt = DEFAULT_NOW_MS
            val dayFiveNow = issuedAt + 5L * 24L * ONE_HOUR_MS
            val repo = FakeBackupConfigRepository()
            repo.updateDriveOAuthTokens(
                accessToken = "ya29.expired",
                refreshToken = "1//echoed-refresh",
                expiresAtEpochMs = issuedAt + ONE_HOUR_MS,
            )
            val initialStatus =
                DriveSyncStatus(
                    enabled = true,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    tokenIssuedAtEpochMs = issuedAt,
                )
            repo.updateDriveSyncStatus(initialStatus)

            val oauthClient =
                HardeningFakeDriveOAuthClient(
                    nextExchangeResult = DriveOAuthResult.Cancelled(),
                    nextRefreshResult =
                        DriveOAuthResult.Authorized(
                            DriveOAuthToken(
                                accessToken = "ya29.refreshed-echo",
                                refreshToken = "1//echoed-refresh",
                                expiresAtEpochMs = dayFiveNow + ONE_HOUR_MS,
                            ),
                        ),
                )

            val resolution =
                resolveValidDriveAccessToken(
                    configRepository = repo,
                    driveOAuthClient = oauthClient,
                    driveStatus = initialStatus,
                    nowEpochMs = dayFiveNow,
                )

            assertTrue(resolution is DriveTokenResolution.Valid)
            val valid = resolution as DriveTokenResolution.Valid
            assertEquals(issuedAt, valid.updatedStatus.tokenIssuedAtEpochMs)
            val alert = DriveOAuthTokenTracker.evaluateAlert(valid.updatedStatus, dayFiveNow)
            assertEquals(DriveTokenHealthState.EXPIRING_SOON, alert?.healthState)
        }

    @Test
    fun resolveValidDriveAccessToken_rotatedRefreshTokenAdvancesTokenIssuedAtEpochMs() =
        runTest {
            val issuedAt = DEFAULT_NOW_MS
            val dayFiveNow = issuedAt + 5L * 24L * ONE_HOUR_MS
            val repo = FakeBackupConfigRepository()
            repo.updateDriveOAuthTokens(
                accessToken = "ya29.expired",
                refreshToken = "1//old-refresh",
                expiresAtEpochMs = issuedAt + ONE_HOUR_MS,
            )
            val initialStatus =
                DriveSyncStatus(
                    enabled = true,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    tokenIssuedAtEpochMs = issuedAt,
                )
            repo.updateDriveSyncStatus(initialStatus)

            val oauthClient =
                HardeningFakeDriveOAuthClient(
                    nextExchangeResult = DriveOAuthResult.Cancelled(),
                    nextRefreshResult =
                        DriveOAuthResult.Authorized(
                            DriveOAuthToken(
                                accessToken = "ya29.refreshed-rotated",
                                refreshToken = "1//new-rotated-refresh",
                                expiresAtEpochMs = dayFiveNow + ONE_HOUR_MS,
                            ),
                        ),
                )

            val resolution =
                resolveValidDriveAccessToken(
                    configRepository = repo,
                    driveOAuthClient = oauthClient,
                    driveStatus = initialStatus,
                    nowEpochMs = dayFiveNow,
                )

            assertTrue(resolution is DriveTokenResolution.Valid)
            val valid = resolution as DriveTokenResolution.Valid
            assertEquals(dayFiveNow, valid.updatedStatus.tokenIssuedAtEpochMs)
            assertEquals(dayFiveNow, repo.getDriveSyncStatus().tokenIssuedAtEpochMs)
            assertEquals("1//new-rotated-refresh", repo.getDriveRefreshToken())
            val alert = DriveOAuthTokenTracker.evaluateAlert(valid.updatedStatus, dayFiveNow)
            assertNull(alert)
        }

    @Test
    fun redirectBridge_emptyResumeSkipsSharedPreferencesEdits_andProcessDeathRecoveryUsesApply() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val application = ApplicationProvider.getApplicationContext<Application>()
                DriveOAuthRedirectBridge.clearPendingRedirect(application)
                val redirectPrefs =
                    CountingSharedPreferences(
                        application.getSharedPreferences(REDIRECT_PREFS_NAME, Context.MODE_PRIVATE),
                    )
                val countingContext = CountingPrefsContext(application, REDIRECT_PREFS_NAME, redirectPrefs)

                val repo =
                    SharedPrefsBackupConfigRepository(
                        context = countingContext,
                        prefs = application.getSharedPreferences("empty_resume_backup_prefs", Context.MODE_PRIVATE),
                        credentialStore =
                            KeystoreBackupCredentialStore(
                                noBackupDir = tempFolder.newFolder("empty_resume_no_backup"),
                                wrappingKeyProvider = { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() },
                            ),
                        registerErasureHook = false,
                    )
                val vm =
                    buildViewModel(
                        repo = repo,
                        safDir = tempFolder.newFolder("empty_resume_saf"),
                        oauthClient = HardeningFakeDriveOAuthClient(DriveOAuthResult.Cancelled()),
                        ioDispatcher = ioDispatcher,
                    )
                advanceUntilIdle()

                vm.onBackupSettingsResumed()
                advanceUntilIdle()
                assertNull(DriveOAuthRedirectBridge.consumePendingRedirect(countingContext))
                assertEquals(0, redirectPrefs.editCallCount)
                assertEquals(0, redirectPrefs.commitCallCount)

                val expectedUri = "com.mysmsapp.privatesms.debug:/oauth2redirect?code=auth-code&state=state-9"
                DriveOAuthRedirectBridge.deliverRedirect(expectedUri, countingContext, DEFAULT_NOW_MS)
                DriveOAuthRedirectBridge.clearInMemoryForTest()
                assertEquals(expectedUri, redirectPrefs.getString("pending_redirect_uri", null))
                assertEquals(expectedUri, DriveOAuthRedirectBridge.consumePendingRedirect(countingContext))
                assertEquals(0, redirectPrefs.commitCallCount)
                assertEquals(2, redirectPrefs.editCallCount)
                assertEquals(2, redirectPrefs.applyCallCount)

                assertNull(DriveOAuthRedirectBridge.consumePendingRedirect(countingContext))
                assertEquals(2, redirectPrefs.editCallCount)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    companion object {
        private const val DEFAULT_NOW_MS = 1_765_000_000_000L
        private const val ONE_HOUR_MS = 3_600_000L
        private const val REDIRECT_PREFS_NAME = "privatesms_drive_oauth_redirect"
    }
}

private class CountingPrefsContext(
    base: Context,
    private val targetPrefsName: String,
    private val countingPrefs: CountingSharedPreferences,
) : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(
        name: String?,
        mode: Int,
    ): SharedPreferences =
        if (name == targetPrefsName) {
            countingPrefs
        } else {
            super.getSharedPreferences(name, mode)
        }
}

private class CountingSharedPreferences(
    private val delegate: SharedPreferences,
) : SharedPreferences by delegate {
    var editCallCount: Int = 0
    var commitCallCount: Int = 0
    var applyCallCount: Int = 0

    override fun edit(): SharedPreferences.Editor {
        editCallCount++
        val editorDelegate = delegate.edit()
        return object : SharedPreferences.Editor by editorDelegate {
            override fun commit(): Boolean {
                commitCallCount++
                return editorDelegate.commit()
            }

            override fun apply() {
                applyCallCount++
                editorDelegate.apply()
            }
        }
    }
}

private data class HardeningOAuthFixture(
    val repo: FakeBackupConfigRepository,
    val oauthClient: HardeningFakeDriveOAuthClient,
    val viewModel: BackupSettingsViewModel,
)

private class HardeningFakeDriveOAuthClient(
    var nextExchangeResult: DriveOAuthResult,
    var failCreateRequestMessage: String? = null,
    var nextRefreshResult: DriveOAuthResult = DriveOAuthResult.Cancelled(),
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

private class HardeningNoOpDriveSyncClient : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = true

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> java.io.InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome =
        DriveUploadOutcome.Success(
            fileId = "file-$fileName",
            folderId = "folder-1",
            rotatedOutCount = 0,
        )
}
