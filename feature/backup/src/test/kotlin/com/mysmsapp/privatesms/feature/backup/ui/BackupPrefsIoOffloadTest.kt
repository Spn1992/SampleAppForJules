package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.lifecycle.ViewModelStore
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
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
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.buildLegacyPsmsbak1ArchiveBytes
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthToken
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.registerBackupViewModelInStore
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.tearDownBackupViewModelTest
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupPrefsIoOffloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val mainThreadName = "backup-prefs-main"
    private val ioThreadName = "backup-prefs-io"

    private lateinit var viewModelStore: ViewModelStore
    private lateinit var mainExecutor: ExecutorService
    private lateinit var ioExecutor: ExecutorService
    private lateinit var mainDispatcher: CoroutineDispatcher
    private lateinit var ioDispatcher: CoroutineDispatcher
    private lateinit var app: Application

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        app = ApplicationProvider.getApplicationContext()
        mainExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, mainThreadName) }
        ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, ioThreadName) }
        mainDispatcher = mainExecutor.asCoroutineDispatcher()
        ioDispatcher = ioExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)
        DriveOAuthRedirectBridge.clearPendingRedirect(app)
    }

    @After
    fun tearDown() {
        try {
            tearDownBackupViewModelTest(
                viewModelStore = viewModelStore,
                ioExecutor,
                mainExecutor,
            )
        } finally {
            DriveOAuthRedirectBridge.persistenceDispatcher = Dispatchers.IO
            DriveOAuthRedirectBridge.clearPendingRedirect(app)
        }
    }

    @Test
    fun driveOAuthRedirect_successAndFailure_runPreferenceCallsOffMainThread() {
        val repo = ThreadRecordingBackupConfigRepository()
        repo.updateDriveOAuthTokens(null, null, null)
        val oauthClient =
            OffloadFakeDriveOAuthClient(
                nextExchangeResult =
                    DriveOAuthResult.Authorized(
                        DriveOAuthToken("ya29.offload", "1//refresh", NOW_MS + ONE_HOUR_MS),
                    ),
            )
        val viewModel = createViewModel(repo = repo, driveOAuthClient = oauthClient)
        drainExecutors()
        repo.clearRecordedCalls()

        runOnMainBlocking { viewModel.onToggleDriveSync(true) }
        awaitCondition { viewModel.uiState.value.pendingDriveOAuthUrl != null }
        runOnMainBlocking {
            viewModel.onDriveOAuthBrowserLaunched()
            viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=ok-code&state=state-1")
        }
        awaitCondition { viewModel.uiState.value.driveStatus.enabled && !viewModel.uiState.value.isAuthorizingDrive }

        oauthClient.nextExchangeResult =
            DriveOAuthResult.Failed(DriveOAuthErrorType.INVALID_GRANT, "Token exchange rejected")
        runOnMainBlocking { viewModel.onReconnectDriveOAuth() }
        awaitCondition { viewModel.uiState.value.pendingDriveOAuthUrl != null }
        runOnMainBlocking {
            viewModel.onDriveOAuthBrowserLaunched()
            viewModel.onDriveOAuthRedirectUri("com.mysmsapp.privatesms:/oauth2redirect?code=bad-code&state=state-2")
        }
        awaitCondition { !viewModel.uiState.value.isAuthorizingDrive && viewModel.uiState.value.statusKind == BackupStatusKind.ERROR }

        runOnMainBlocking { viewModel.onReconnectDriveOAuth() }
        awaitCondition { viewModel.uiState.value.pendingDriveOAuthUrl != null }
        runOnMainBlocking {
            viewModel.onDriveOAuthBrowserLaunched()
            viewModel.onDriveOAuthRedirectUri(
                "com.mysmsapp.privatesms:/oauth2redirect?error=invalid_grant&error_description=revoked&state=state-3",
            )
        }
        awaitCondition {
            !viewModel.uiState.value.isAuthorizingDrive &&
                viewModel.uiState.value.statusMessage
                    ?.contains("revoked") == true
        }

        val statusCalls = repo.callsFor("getDriveSyncStatus", "updateDriveSyncStatus")
        assertTrue("Expected Drive sync status calls to be recorded", statusCalls.isNotEmpty())
        assertZeroMainThreadCalls("Drive OAuth", repo.allCalls())
    }

    @Test
    fun driveArchivePicker_successTokenFailureAndListFailure_runPreferenceCallsOffMainThread() {
        val repo = ThreadRecordingBackupConfigRepository()
        repo.updateDriveSyncStatus(
            DriveSyncStatus(enabled = true, scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
        )
        repo.updateDriveOAuthTokens("ya29.valid", "1//refresh", NOW_MS + ONE_HOUR_MS)
        val syncClient =
            OffloadFakeDriveSyncClient(
                nextListOutcome =
                    DriveArchiveListOutcome.Success(
                        listOf(
                            DriveRemoteArchive(
                                fileId = "file-1",
                                name = "backup-1.psmsbak",
                                sizeBytes = 1024L,
                                createdTimeEpochMs = NOW_MS,
                                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                            ),
                        ),
                    ),
            )
        val viewModel =
            createViewModel(
                repo = repo,
                driveOAuthClient = OffloadFakeDriveOAuthClient(DriveOAuthResult.Cancelled()),
                driveSyncClient = syncClient,
            )
        drainExecutors()
        repo.clearRecordedCalls()

        runOnMainBlocking { viewModel.onOpenDriveRestorePicker() }
        awaitCondition { !viewModel.uiState.value.isLoadingDriveArchives && viewModel.uiState.value.driveRemoteArchives.size == 1 }

        syncClient.nextListOutcome =
            DriveArchiveListOutcome.Failure(
                errorType = DriveOAuthErrorType.INVALID_GRANT,
                diagnosticCode = "invalid_grant",
            )
        runOnMainBlocking { viewModel.onOpenDriveRestorePicker() }
        awaitCondition { !viewModel.uiState.value.isLoadingDriveArchives && viewModel.uiState.value.driveArchivePickerError != null }

        repo.updateDriveOAuthTokens(null, null, null)
        runOnMainBlocking { viewModel.onOpenDriveRestorePicker() }
        awaitCondition { !viewModel.uiState.value.isLoadingDriveArchives && viewModel.uiState.value.driveArchivePickerError != null }

        val statusCalls = repo.callsFor("getDriveSyncStatus", "updateDriveSyncStatus")
        assertTrue("Expected Drive sync status calls during picker flows", statusCalls.size >= 5)
        assertZeroMainThreadCalls("Drive archive picker", repo.allCalls())
    }

    @Test
    fun streamingRestore_andArchiveViewerLaunch_resolveSafFolderConfigOffMainThread() {
        val passphrase = "io-offload-passphrase"
        val archiveBytes = buildSmallEncryptedArchiveBytes(passphrase)
        val treeUri = "content://docs/tree/backups"
        val gateway = DirectoryBackedSafTreeGateway(tempFolder.newFolder())
        gateway.grantPersistablePermission(treeUri)
        val writeSession = gateway.openArchiveOutputStream(treeUri, "backup.psmsbak", NOW_MS)
        writeSession.outputStream.use { it.write(archiveBytes) }
        val safEntry = writeSession.complete()

        val repo = ThreadRecordingBackupConfigRepository()
        repo.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = treeUri,
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        val viewModel =
            createViewModel(
                repo = repo,
                archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                safStorage = SafBackupStorage(gateway, PrivacySafeLogger()),
            )
        drainExecutors()
        repo.clearRecordedCalls()

        // 1. Streaming restore (runStreamingRestore -> preview)
        runOnMainBlocking {
            viewModel.onRestoreArchiveUriSelected("content://docs/backup.psmsbak", "backup.psmsbak", archiveBytes.size.toLong())
            viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.toCharArray()))
        }
        awaitCondition { viewModel.uiState.value.pendingRestorePreview != null }

        // 2. Archive viewer from preview (onViewPendingRestorePreview)
        runOnMainBlocking { viewModel.onViewPendingRestorePreview() }
        awaitCondition {
            viewModel.uiState.value.archiveViewer
                ?.isIndexing == false
        }

        // 3. Archive viewer from unlock (executeOpenArchiveViewer)
        runOnMainBlocking {
            viewModel.onViewSafArchive(safEntry)
            viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.toCharArray()))
        }
        awaitCondition {
            viewModel.uiState.value.archiveViewer
                ?.isIndexing == false
        }

        val safCalls = repo.callsFor("getSafFolderConfig")
        assertTrue("Expected >= 3 getSafFolderConfig calls, got ${safCalls.size}", safCalls.size >= 3)
        assertZeroMainThreadCalls("Streaming restore & archive viewer", safCalls)
    }

    @Test
    fun redirectBridge_deliverRedirect_persistsOffMainThread_andPreventsStaleWrites() {
        val backingPrefs = app.getSharedPreferences(REDIRECT_PREFS_NAME, Context.MODE_PRIVATE)
        backingPrefs.edit().clear().commit()
        val recordingContext = ThreadRecordingPrefsContext(app, REDIRECT_PREFS_NAME, backingPrefs)
        val uri1 = "com.mysmsapp.privatesms:/oauth2redirect?code=c1&state=s1"

        val emittedRedirects = CopyOnWriteArrayList<String>()
        val collectJob =
            CoroutineScope(Dispatchers.Unconfined).launch {
                DriveOAuthRedirectBridge.redirectUris.collect { emittedRedirects.add(it) }
            }

        try {
            runOnMainBlocking {
                DriveOAuthRedirectBridge.deliverRedirect(uri1, recordingContext, NOW_MS, ioDispatcher = ioDispatcher)
                assertEquals(listOf(uri1), emittedRedirects)
            }
        } finally {
            collectJob.cancel()
        }
        assertTrue(
            "Zero SharedPreferences calls may execute on main thread: ${recordingContext.recordedThreads}",
            recordingContext.recordedThreads.none { it.startsWith(mainThreadName) },
        )

        DriveOAuthRedirectBridge.clearInMemoryForTest(awaitPendingPersistence = true)
        assertTrue(
            "Expected persistence on ioDispatcher: ${recordingContext.recordedThreads}",
            recordingContext.recordedThreads.any { it.startsWith(ioThreadName) },
        )
        assertEquals(uri1, DriveOAuthRedirectBridge.consumePendingRedirect(recordingContext))

        val queuedTasks = CopyOnWriteArrayList<Runnable>()
        val queuedDispatcher = Executor { runnable -> queuedTasks.add(runnable) }.asCoroutineDispatcher()
        val uri2 = "com.mysmsapp.privatesms:/oauth2redirect?code=c2&state=s2"

        runOnMainBlocking {
            DriveOAuthRedirectBridge.deliverRedirect(uri2, recordingContext, NOW_MS + 1_000L, ioDispatcher = queuedDispatcher)
        }
        assertEquals(uri2, DriveOAuthRedirectBridge.consumePendingRedirect(recordingContext))
        queuedTasks.forEach { it.run() }
        queuedTasks.clear()
        DriveOAuthRedirectBridge.clearInMemoryForTest(awaitPendingPersistence = false)
        assertNull("Stale write must not re-persist consumed redirect", DriveOAuthRedirectBridge.consumePendingRedirect(recordingContext))

        val uri3 = "com.mysmsapp.privatesms:/oauth2redirect?code=c3&state=s3"
        runOnMainBlocking {
            DriveOAuthRedirectBridge.deliverRedirect(uri3, recordingContext, NOW_MS + 2_000L, ioDispatcher = queuedDispatcher)
        }
        DriveOAuthRedirectBridge.clearPendingRedirect(recordingContext)
        queuedTasks.forEach { it.run() }
        DriveOAuthRedirectBridge.clearInMemoryForTest(awaitPendingPersistence = false)
        assertNull("Stale write must not re-persist cleared redirect", DriveOAuthRedirectBridge.consumePendingRedirect(recordingContext))
    }

    private fun createViewModel(
        repo: FakeBackupConfigRepository,
        driveOAuthClient: DriveOAuthClient = OffloadFakeDriveOAuthClient(DriveOAuthResult.Cancelled()),
        driveSyncClient: DriveSyncClient = NoOpDriveSyncClient,
        archiveStreamOpener: BackupArchiveStreamOpener = BackupArchiveStreamOpener { throw UnsupportedOperationException() },
        safStorage: SafBackupStorage? = null,
    ): BackupSettingsViewModel {
        val logger = PrivacySafeLogger()
        val dispatchers =
            object : DispatcherProvider {
                override val io = ioDispatcher
                override val default = ioDispatcher
                override val main = mainDispatcher
            }
        val resolvedSafStorage = safStorage ?: SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder()), logger)
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = resolvedSafStorage,
                        driveSyncClient = driveSyncClient,
                        logger = logger,
                        dispatcherProvider = dispatchers,
                    ),
                restoreManager =
                    BackupRestoreManager(
                        store = InMemorySmsRestoreStore(),
                        logger = logger,
                        dispatcherProvider = dispatchers,
                    ),
                archiveStreamOpener = archiveStreamOpener,
                driveOAuthClient = driveOAuthClient,
                driveSyncClient = driveSyncClient,
                safStorage = resolvedSafStorage,
                dispatcherProvider = dispatchers,
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = true,
                        ioDispatcher = ioDispatcher,
                        appName = "Private SMS",
                        clockEpochMs = { NOW_MS },
                        requireRestorePreview = true,
                    ),
                archiveViewerEnvironment =
                    ArchiveViewerEnvironment(
                        context = app,
                        cacheRoot = tempFolder.newFolder(),
                        factoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() },
                    ),
                resources = app.resources,
            ),
        )
    }

    private fun drainExecutors() {
        runOnMainBlocking {}
        ioExecutor.submit {}.get(5, TimeUnit.SECONDS)
        runOnMainBlocking {}
    }

    private fun assertZeroMainThreadCalls(
        flowName: String,
        calls: List<Pair<String, String>>,
    ) {
        val mainCalls = calls.filter { (_, thread) -> thread.startsWith(mainThreadName) }
        assertTrue("$flowName had main-thread preference calls: $mainCalls", mainCalls.isEmpty())
    }

    private fun runOnMainBlocking(block: () -> Unit) {
        val latch = CountDownLatch(1)
        var failure: Throwable? = null
        mainExecutor.execute {
            try {
                block()
            } catch (t: Throwable) {
                failure = t
            } finally {
                latch.countDown()
            }
        }
        assertTrue("Main-thread block timed out", latch.await(5, TimeUnit.SECONDS))
        failure?.let { throw it }
    }

    private fun awaitCondition(
        timeoutMs: Long = 5_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    companion object {
        private const val NOW_MS = 1_765_000_000_000L
        private const val ONE_HOUR_MS = 3_600_000L
        private const val REDIRECT_PREFS_NAME = "privatesms_drive_oauth_redirect"
    }
}

private fun buildSmallEncryptedArchiveBytes(passphrase: String): ByteArray =
    buildLegacyPsmsbak1ArchiveBytes(
        BackupPayload(
            createdAtEpochMs = 1_765_000_000_000L,
            messages =
                listOf(
                    SmsMessageRecord(
                        address = "+15550101234",
                        body = "Hello offload test",
                        timestampEpochMs = 1_765_000_000_000L,
                        isIncoming = true,
                    ),
                ),
        ),
        passphrase.toCharArray(),
    )

private class ThreadRecordingBackupConfigRepository : FakeBackupConfigRepository() {
    private val recordedCalls = CopyOnWriteArrayList<Pair<String, String>>()

    fun clearRecordedCalls() = recordedCalls.clear()

    fun allCalls(): List<Pair<String, String>> = recordedCalls.toList()

    fun callsFor(vararg names: String): List<Pair<String, String>> = recordedCalls.filter { (name, _) -> name in names }

    override fun getSafFolderConfig(): SafFolderConfig? {
        recordedCalls.add("getSafFolderConfig" to Thread.currentThread().name)
        return super.getSafFolderConfig()
    }

    override fun getDriveSyncStatus(): DriveSyncStatus {
        recordedCalls.add("getDriveSyncStatus" to Thread.currentThread().name)
        return super.getDriveSyncStatus()
    }

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        recordedCalls.add("updateDriveSyncStatus" to Thread.currentThread().name)
        super.updateDriveSyncStatus(status)
    }
}

private class OffloadFakeDriveOAuthClient(
    var nextExchangeResult: DriveOAuthResult,
) : DriveOAuthClient {
    override val isSupportedInFlavor: Boolean = true
    private var counter = 0

    override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest {
        val index = ++counter
        return DriveOAuthRequest(
            authorizationUrl = "https://accounts.google.com/o/oauth2/v2/auth?state=state-$index",
            state = "state-$index",
            codeVerifier = "verifier-$index",
            redirectUri = "com.mysmsapp.privatesms:/oauth2redirect",
            scopeMode = scopeMode,
        )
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
    ): DriveOAuthResult = DriveOAuthResult.Failed(DriveOAuthErrorType.INVALID_GRANT, "Refresh failed")
}

private class OffloadFakeDriveSyncClient(
    var nextListOutcome: DriveArchiveListOutcome,
) : DriveSyncClient by NoOpDriveSyncClient {
    override val isSupportedInFlavor: Boolean = true

    override suspend fun listRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveArchiveListOutcome = nextListOutcome
}

private class ThreadRecordingPrefsContext(
    base: Context,
    private val targetPrefsName: String,
    private val delegate: SharedPreferences,
) : ContextWrapper(base) {
    val recordedThreads = CopyOnWriteArrayList<String>()

    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(
        name: String?,
        mode: Int,
    ): SharedPreferences {
        if (name == targetPrefsName) {
            recordedThreads.add(Thread.currentThread().name)
            return object : SharedPreferences by delegate {
                override fun edit(): SharedPreferences.Editor {
                    recordedThreads.add(Thread.currentThread().name)
                    return delegate.edit()
                }
            }
        }
        return super.getSharedPreferences(name, mode)
    }
}
