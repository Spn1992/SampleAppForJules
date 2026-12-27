package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.lifecycle.ViewModelStore
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.registerBackupViewModelInStore
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.shutdownAndAwaitExecutors
import com.mysmsapp.privatesms.feature.backup.tearDownBackupViewModelTest
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupArchiveViewerQueryErrorRetryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var context: Context
    private lateinit var cacheRoot: File

    private val testDispatcherProvider =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = testDispatcher
            override val io: CoroutineDispatcher = testDispatcher
            override val default: CoroutineDispatcher = testDispatcher
        }

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        cacheRoot = tempFolder.newFolder("vm_viewer_error_cache")
    }

    @After
    fun tearDown() {
        tearDownBackupViewModelTest(
            viewModelStore = viewModelStore,
            beforeResetMain = { testDispatcher.scheduler.advanceUntilIdle() },
        )
    }

    @Test
    fun searchQueryFailure_resetsLoadingSanitizesErrorAndRetriesExactQuery() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val primaryKey = "+15550000000"
            val archiveBytes = buildPaginatedErrorTestArchiveBytes(recoveryKey, primaryKey)
            val nextFailure = AtomicReference<(() -> Throwable)?>(null)
            val viewModel = createErrorTestViewModel(context, cacheRoot, tempFolder, testDispatcherProvider, archiveBytes, nextFailure)
            advanceUntilIdle()

            openErrorTestArchive(viewModel, archiveBytes, recoveryKey, "search-error.psmsbak")
            advanceUntilIdle()

            nextFailure.set { SQLiteException("no such table: viewer_messages (code 1 SQLITE_ERROR)") }
            viewModel.onArchiveViewerSearchQueryChange("Invoice")
            advanceUntilIdle()

            val failed = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertViewerErrorStateSanitized(failed, forbiddenFragments = listOf("SQLITE", "viewer_messages", "no such table"))

            viewModel.onRetryArchiveViewer()
            assertNull(
                "Retry must clear errorMessage immediately",
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )
            advanceUntilIdle()

            val recovered = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertNull(recovered.errorMessage)
            assertFalse(recovered.isSearching)
            assertEquals("Invoice", recovered.searchQuery)
            assertEquals(65, recovered.searchTotalCount)
            assertEquals(ARCHIVE_VIEWER_SEARCH_PAGE_SIZE, recovered.searchHits.size)
        }

    @Test
    fun conversationPaginationFailure_resetsLoadingAndRetriesExactOffset() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val primaryKey = "+15550000000"
            val archiveBytes = buildPaginatedErrorTestArchiveBytes(recoveryKey, primaryKey)
            val nextFailure = AtomicReference<(() -> Throwable)?>(null)
            val viewModel = createErrorTestViewModel(context, cacheRoot, tempFolder, testDispatcherProvider, archiveBytes, nextFailure)
            advanceUntilIdle()

            openErrorTestArchive(viewModel, archiveBytes, recoveryKey, "conv-page-error.psmsbak")
            advanceUntilIdle()
            assertEquals(
                ARCHIVE_VIEWER_CONVERSATION_PAGE_SIZE,
                viewModel.uiState.value.archiveViewer
                    ?.conversations
                    ?.size,
            )

            nextFailure.set { IOException("/data/user/0/com.mysmsapp.privatesms/cache/archive_viewer/temp.db: I/O error") }
            viewModel.onArchiveViewerLoadMoreConversations()
            advanceUntilIdle()

            val failed = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertViewerErrorStateSanitized(failed, forbiddenFragments = listOf("/data/user", ".db", "archive_viewer"))
            assertEquals(ARCHIVE_VIEWER_CONVERSATION_PAGE_SIZE, failed.conversations.size)

            viewModel.onRetryArchiveViewer()
            assertNull(
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )
            advanceUntilIdle()

            val recovered = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertNull(recovered.errorMessage)
            assertFalse(recovered.isLoadingMoreConversations)
            assertEquals(33, recovered.conversations.size)
            assertFalse(recovered.hasMoreConversations)
        }

    @Test
    fun searchPaginationFailure_resetsLoadingAndRetriesExactQueryAndOffset() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val primaryKey = "+15550000000"
            val archiveBytes = buildPaginatedErrorTestArchiveBytes(recoveryKey, primaryKey)
            val nextFailure = AtomicReference<(() -> Throwable)?>(null)
            val viewModel = createErrorTestViewModel(context, cacheRoot, tempFolder, testDispatcherProvider, archiveBytes, nextFailure)
            advanceUntilIdle()

            openErrorTestArchive(viewModel, archiveBytes, recoveryKey, "search-page-error.psmsbak")
            advanceUntilIdle()
            viewModel.onArchiveViewerSearchQueryChange("Invoice")
            advanceUntilIdle()
            assertEquals(
                ARCHIVE_VIEWER_SEARCH_PAGE_SIZE,
                viewModel.uiState.value.archiveViewer
                    ?.searchHits
                    ?.size,
            )

            nextFailure.set { SQLiteException("fts5: syntax error near offset") }
            viewModel.onArchiveViewerLoadMoreSearchHits()
            advanceUntilIdle()

            val failed = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertViewerErrorStateSanitized(failed, forbiddenFragments = listOf("fts5", "syntax error"))
            assertEquals(ARCHIVE_VIEWER_SEARCH_PAGE_SIZE, failed.searchHits.size)

            viewModel.onRetryArchiveViewer()
            assertNull(
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )
            advanceUntilIdle()

            val recovered = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertNull(recovered.errorMessage)
            assertFalse(recovered.isSearching)
            assertEquals(ARCHIVE_VIEWER_SEARCH_PAGE_SIZE * 2, recovered.searchHits.size)
            assertTrue(recovered.hasMoreSearchHits)
        }

    @Test
    fun threadOpenFailure_resetsLoadingAndRetriesExactConversationWithHighlight() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val primaryKey = "+15550000000"
            val archiveBytes = buildPaginatedErrorTestArchiveBytes(recoveryKey, primaryKey)
            val nextFailure = AtomicReference<(() -> Throwable)?>(null)
            val viewModel = createErrorTestViewModel(context, cacheRoot, tempFolder, testDispatcherProvider, archiveBytes, nextFailure)
            advanceUntilIdle()

            openErrorTestArchive(viewModel, archiveBytes, recoveryKey, "thread-open-error.psmsbak")
            advanceUntilIdle()

            nextFailure.set { SQLiteException("database disk image is malformed") }
            viewModel.onArchiveViewerOpenConversation(primaryKey, "Invoice")
            advanceUntilIdle()

            val failed = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertViewerErrorStateSanitized(failed, forbiddenFragments = listOf("SQLite", "malformed"))
            assertEquals(primaryKey, failed.selectedConversationKey)
            assertEquals("Invoice", failed.threadHighlightQuery)

            viewModel.onRetryArchiveViewer()
            assertNull(
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )
            advanceUntilIdle()

            val recovered = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertNull(recovered.errorMessage)
            assertFalse(recovered.isLoadingMoreMessages)
            assertEquals(primaryKey, recovered.selectedConversationKey)
            assertEquals("Invoice", recovered.threadHighlightQuery)
            assertEquals(ARCHIVE_VIEWER_MESSAGE_PAGE_SIZE, recovered.threadMessages.size)
            assertTrue(recovered.hasMoreThreadMessages)
        }

    @Test
    fun messagePaginationFailure_resetsLoadingAndRetriesExactOffset() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val primaryKey = "+15550000000"
            val archiveBytes = buildPaginatedErrorTestArchiveBytes(recoveryKey, primaryKey)
            val nextFailure = AtomicReference<(() -> Throwable)?>(null)
            val viewModel = createErrorTestViewModel(context, cacheRoot, tempFolder, testDispatcherProvider, archiveBytes, nextFailure)
            advanceUntilIdle()

            openErrorTestArchive(viewModel, archiveBytes, recoveryKey, "msg-page-error.psmsbak")
            advanceUntilIdle()
            viewModel.onArchiveViewerOpenConversation(primaryKey)
            advanceUntilIdle()
            assertEquals(
                ARCHIVE_VIEWER_MESSAGE_PAGE_SIZE,
                viewModel.uiState.value.archiveViewer
                    ?.threadMessages
                    ?.size,
            )

            nextFailure.set { IOException("java.io.IOException: read failed at /tmp/viewer.db") }
            viewModel.onArchiveViewerLoadMoreMessages()
            advanceUntilIdle()

            val failed = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertViewerErrorStateSanitized(failed, forbiddenFragments = listOf("java.io", "/tmp/viewer.db"))
            assertEquals(ARCHIVE_VIEWER_MESSAGE_PAGE_SIZE, failed.threadMessages.size)

            viewModel.onRetryArchiveViewer()
            assertNull(
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )
            advanceUntilIdle()

            val recovered = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertNull(recovered.errorMessage)
            assertFalse(recovered.isLoadingMoreMessages)
            assertEquals(65, recovered.threadMessages.size)
            assertFalse(recovered.hasMoreThreadMessages)
        }

    @Test
    fun vaultRefreshFailure_resetsLoadingAndRetriesEvenWhenVaultFlagAlreadyUpdated() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val vaultKey = "+15559990011"
            val archiveBytes = buildVaultErrorTestArchiveBytes(recoveryKey, "+15551110001", vaultKey)
            val nextFailure = AtomicReference<(() -> Throwable)?>(null)
            val vaultAuth = createLockedTestVaultAuth("123456")
            val viewModel =
                createErrorTestViewModel(
                    context = context,
                    cacheRoot = cacheRoot,
                    tempFolder = tempFolder,
                    dispatcherProvider = testDispatcherProvider,
                    archiveBytes = archiveBytes,
                    nextFailure = nextFailure,
                    vaultAuthSessionManager = vaultAuth,
                )
            advanceUntilIdle()

            openErrorTestArchive(viewModel, archiveBytes, recoveryKey, "vault-refresh-error.psmsbak")
            advanceUntilIdle()
            assertEquals(
                1,
                viewModel.uiState.value.archiveViewer
                    ?.totalConversations,
            )

            vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
            nextFailure.set { SQLiteException("SQLITE_BUSY: database is locked") }
            viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
            advanceUntilIdle()

            val failed = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertViewerErrorStateSanitized(failed, forbiddenFragments = listOf("SQLITE_BUSY"))
            assertEquals(1, failed.totalConversations)

            viewModel.onRetryArchiveViewer()
            assertNull(
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )
            advanceUntilIdle()

            val recovered = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertNull(recovered.errorMessage)
            assertTrue(recovered.isVaultUnlocked)
            assertEquals(2, recovered.totalConversations)
        }

    @Test
    fun errorMessageClearsOnNewQueryBackToConversationsAndCloseViewer() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val primaryKey = "+15550000000"
            val archiveBytes = buildPaginatedErrorTestArchiveBytes(recoveryKey, primaryKey)
            val nextFailure = AtomicReference<(() -> Throwable)?>(null)
            val viewModel = createErrorTestViewModel(context, cacheRoot, tempFolder, testDispatcherProvider, archiveBytes, nextFailure)
            advanceUntilIdle()

            openErrorTestArchive(viewModel, archiveBytes, recoveryKey, "clear-error.psmsbak")
            advanceUntilIdle()

            nextFailure.set { SQLiteException("SQLITE_CORRUPT") }
            viewModel.onArchiveViewerOpenConversation(primaryKey)
            advanceUntilIdle()
            assertNotNull(
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )

            viewModel.onArchiveViewerBackToConversations()
            val afterBack = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertNull(afterBack.errorMessage)
            assertNull(afterBack.selectedConversationKey)

            nextFailure.set { SQLiteException("SQLITE_CORRUPT") }
            viewModel.onArchiveViewerSearchQueryChange("Invoice")
            advanceUntilIdle()
            assertNotNull(
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )

            viewModel.onArchiveViewerSearchQueryChange("Conversation")
            assertNull(
                "Starting a new query must clear errorMessage",
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )
            advanceUntilIdle()
            assertNull(
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )

            nextFailure.set { SQLiteException("SQLITE_CORRUPT") }
            viewModel.onArchiveViewerSearchQueryChange("Invoice")
            advanceUntilIdle()
            assertNotNull(
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )

            viewModel.onCloseArchiveViewer()
            assertNull(viewModel.uiState.value.archiveViewer)
            openErrorTestArchive(viewModel, archiveBytes, recoveryKey, "clear-error-reopen.psmsbak")
            advanceUntilIdle()
            assertNull(
                viewModel.uiState.value.archiveViewer
                    ?.errorMessage,
            )
        }

    @Test
    fun closedSessionLateFailureAndCancellation_doNotOverwriteUiState() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val primaryKey = "+15550000000"
            val archiveBytes = buildPaginatedErrorTestArchiveBytes(recoveryKey, primaryKey)
            val nextFailure = AtomicReference<(() -> Throwable)?>(null)
            val gateArmed = AtomicBoolean(false)
            val readEntered = CountDownLatch(1)
            val allowReadFinish = CountDownLatch(1)
            val bgExecutorService = Executors.newSingleThreadExecutor()
            val bgExecutor = bgExecutorService.asCoroutineDispatcher()
            try {
                val viewModel =
                    createErrorTestViewModel(
                        context = context,
                        cacheRoot = cacheRoot,
                        tempFolder = tempFolder,
                        dispatcherProvider = testDispatcherProvider,
                        archiveBytes = archiveBytes,
                        nextFailure = nextFailure,
                        ioDispatcher = bgExecutor,
                        gateArmed = gateArmed,
                        readEntered = readEntered,
                        allowReadFinish = allowReadFinish,
                    )
                advanceUntilIdle()
                openErrorTestArchive(viewModel, archiveBytes, recoveryKey, "stale-failure.psmsbak")
                assertTrue(awaitErrorTestViewerReady(viewModel) { advanceUntilIdle() })

                nextFailure.set { CancellationException("query cancelled") }
                viewModel.onArchiveViewerSearchQueryChange("Invoice")
                advanceUntilIdle()
                assertNull(
                    "CancellationException must not set errorMessage",
                    viewModel.uiState.value.archiveViewer
                        ?.errorMessage,
                )

                gateArmed.set(true)
                nextFailure.set { IllegalStateException("database already closed") }
                viewModel.onArchiveViewerOpenConversation(primaryKey)
                assertTrue(awaitLatchForErrorTest(readEntered) { advanceUntilIdle() })

                viewModel.onCloseArchiveViewer()
                allowReadFinish.countDown()
                advanceUntilIdle()
                assertNull(viewModel.uiState.value.archiveViewer)
            } finally {
                allowReadFinish.countDown()
                try {
                    viewModelStore.clear()
                } finally {
                    shutdownAndAwaitExecutors(bgExecutorService)
                    bgExecutor.close()
                }
            }
        }

    @Suppress("LongParameterList")
    private fun createErrorTestViewModel(
        context: Context,
        cacheRoot: File,
        tempFolder: TemporaryFolder,
        dispatcherProvider: DispatcherProvider,
        archiveBytes: ByteArray,
        nextFailure: AtomicReference<(() -> Throwable)?>,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        ioDispatcher: CoroutineDispatcher = dispatcherProvider.io,
        gateArmed: AtomicBoolean? = null,
        readEntered: CountDownLatch? = null,
        allowReadFinish: CountDownLatch? = null,
    ): BackupSettingsViewModel {
        val configRepo = FakeBackupConfigRepository()
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder()), logger)
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        val restoreManager =
            BackupRestoreManager(
                store = InMemorySmsRestoreStore(),
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                dispatcherProvider = dispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = ioDispatcher),
                vaultAuthSessionManager = vaultAuthSessionManager,
                archiveViewerEnvironment =
                    ArchiveViewerEnvironment(
                        context = context,
                        cacheRoot = cacheRoot,
                        factoryProvider = createFaultInjectingFactoryProvider(nextFailure, gateArmed, readEntered, allowReadFinish),
                    ),
            ),
        )
    }
}

private fun assertViewerErrorStateSanitized(
    viewer: BackupArchiveViewerUiState,
    forbiddenFragments: List<String>,
) {
    assertFalse(viewer.isSearching)
    assertFalse(viewer.isLoadingMoreConversations)
    assertFalse(viewer.isLoadingMoreMessages)
    val error = viewer.errorMessage
    assertNotNull("Expected non-null errorMessage after query failure", error)
    assertTrue("Expected non-blank errorMessage after query failure", !error.isNullOrBlank())
    for (fragment in forbiddenFragments) {
        assertFalse("Error message leaked raw fragment '$fragment': $error", error!!.contains(fragment, ignoreCase = true))
    }
}

private fun createFaultInjectingFactoryProvider(
    nextFailure: AtomicReference<(() -> Throwable)?>,
    gateArmed: AtomicBoolean?,
    readEntered: CountDownLatch?,
    allowReadFinish: CountDownLatch?,
): ArchiveViewerOpenHelperFactoryProvider =
    ArchiveViewerOpenHelperFactoryProvider {
        val delegateFactory = FrameworkSQLiteOpenHelperFactory()
        SupportSQLiteOpenHelper.Factory { config ->
            val delegateHelper = delegateFactory.create(config)
            object : SupportSQLiteOpenHelper by delegateHelper {
                override val readableDatabase: SupportSQLiteDatabase
                    get() {
                        if (gateArmed?.compareAndSet(true, false) == true) {
                            readEntered?.countDown()
                            allowReadFinish?.await(5, TimeUnit.SECONDS)
                        }
                        val failure = nextFailure.getAndSet(null)
                        if (failure != null) {
                            throw failure()
                        }
                        return delegateHelper.readableDatabase
                    }
            }
        }
    }

private fun openErrorTestArchive(
    viewModel: BackupSettingsViewModel,
    archiveBytes: ByteArray,
    recoveryKey: RecoveryKey,
    displayName: String,
) {
    viewModel.onViewSafArchive(
        SafArchiveEntry(
            uriString = "content://docs/$displayName",
            name = displayName,
            lastModifiedEpochMs = 1_765_000_000_000L,
            sizeBytes = archiveBytes.size.toLong(),
        ),
    )
    viewModel.onUnlockAndRestore(BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode))
}

private fun createLockedTestVaultAuth(realPin: String): VaultAuthSessionManager =
    VaultAuthSessionManager(
        pinStore = InMemoryVaultPinStore(),
        pbkdf2Iterations = 1_000,
    ).apply {
        configureVaultPin(realPin.toCharArray(), hasExistingProtectedVaultItems = false)
        lockVaultSession()
    }

private fun buildPaginatedErrorTestArchiveBytes(
    recoveryKey: RecoveryKey,
    primaryKey: String,
): ByteArray =
    buildErrorTestPsmsbkBytes(recoveryKey) { writeRecord ->
        for (idx in 0 until 65) {
            writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord(
                        address = primaryKey,
                        body = "Invoice message #$idx",
                        timestampEpochMs = 1_765_000_000_000L + idx * 1_000L,
                        isIncoming = true,
                    ),
                ),
            )
        }
        for (convIdx in 1..32) {
            val address = "+1555000%04d".format(convIdx)
            writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord(
                        address = address,
                        body = "Conversation #$convIdx",
                        timestampEpochMs = 1_765_000_100_000L + convIdx * 1_000L,
                        isIncoming = true,
                    ),
                ),
            )
        }
    }

private fun buildVaultErrorTestArchiveBytes(
    recoveryKey: RecoveryKey,
    publicKey: String,
    vaultKey: String,
): ByteArray =
    buildErrorTestPsmsbkBytes(recoveryKey) { writeRecord ->
        writeRecord(
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = publicKey,
                    body = "Public inbox message",
                    timestampEpochMs = 1_765_000_001_000L,
                    isIncoming = true,
                ),
            ),
        )
        writeRecord(
            NdjsonArchiveRecord.VaultTrashSms(
                VaultTrashSmsRecord(
                    originalMessageMetaId = 701L,
                    threadId = 701L,
                    address = vaultKey,
                    storageState = "VAULT_OWNED",
                    timestampMillis = 1_765_000_002_000L,
                    displayTitle = "VaultErrorContact",
                    previewSummary = "Secret vaulted message",
                    createdAtMillis = 1_765_000_002_000L,
                    updatedAtMillis = 1_765_000_002_000L,
                    body = "Secret vaulted message",
                ),
            ),
        )
    }

private fun buildErrorTestPsmsbkBytes(
    recoveryKey: RecoveryKey,
    writeRecords: ((NdjsonArchiveRecord) -> Unit) -> Unit,
): ByteArray {
    val output = ByteArrayOutputStream()
    var writtenBytes = ByteArray(0)
    val backupId = UUID.randomUUID()
    val store =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream =
                object : OutputStream() {
                    override fun write(b: Int) {
                        output.write(b)
                    }

                    override fun write(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ) {
                        output.write(b, off, len)
                    }

                    override fun close() {
                        writtenBytes = output.toByteArray()
                    }
                }

            override fun openInputStream(): InputStream = ByteArrayInputStream(writtenBytes)
        }
    StreamingBackupEngine().createAndVerifyBackup(
        destinationStore = store,
        passphrase = "viewer-error-retry-passphrase".toCharArray(),
        recoveryKey = recoveryKey,
        argon2Config =
            Argon2idConfig(
                memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                iterations = Argon2idConfig.MIN_ITERATIONS,
                parallelism = 1,
            ),
        backupId = backupId,
        createdAtEpochMillis = 1_765_000_000_000L,
    ) { sink ->
        val writer = BackupArchiveNdjsonCodec.openWriter(sink)
        writer.writeRecord(
            NdjsonArchiveRecord.Header(
                schemaVersion = com.mysmsapp.privatesms.core.model.BackupPayload.CURRENT_SCHEMA_VERSION,
                createdAtEpochMs = 1_765_000_000_000L,
                backupId = backupId.toString(),
                appVersion = "1.0.0",
            ),
        )
        writeRecords(writer::writeRecord)
        writer.flush()
    }
    return writtenBytes
}

private fun awaitErrorTestViewerReady(
    viewModel: BackupSettingsViewModel,
    pump: () -> Unit,
): Boolean {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L)
    while (System.nanoTime() < deadline) {
        pump()
        val viewer = viewModel.uiState.value.archiveViewer
        if (viewer != null && !viewer.isIndexing) return true
        Thread.sleep(10L)
    }
    return false
}

private fun awaitLatchForErrorTest(
    latch: CountDownLatch,
    pump: () -> Unit,
): Boolean {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L)
    while (System.nanoTime() < deadline) {
        pump()
        if (latch.await(10L, TimeUnit.MILLISECONDS)) return true
    }
    return false
}
