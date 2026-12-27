package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteAllOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestoreUnlock
import com.mysmsapp.privatesms.feature.backup.ui.SafRestorePickerBottomSheet
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveAR5BackupHardeningTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @get:Rule(order = 2)
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var viewModelStore: ViewModelStore

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        Robolectric.setupContentProvider(FakeSmsContentProvider::class.java, "sms")
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        try {
            viewModelStore.clear()
        } finally {
            database.close()
        }
    }

    @Test
    fun plaintextExportWithVaultAndTrash_blockedWithoutAuth_andSucceedsAfterAuth() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val repo = FakeBackupConfigRepository()
                val viewModel = createViewModel(repo = repo, dispatcher = testDispatcher)
                advanceUntilIdle()

                val blockedOut = ByteArrayOutputStream()
                viewModel.onExportPlaintextToStream(
                    format = PlaintextExportFormat.JSON,
                    includeVaultAndTrash = true,
                    openOutputStream = { blockedOut },
                )
                advanceUntilIdle()
                assertEquals(0, blockedOut.size())
                assertEquals(BackupRetryOperation.PlaintextExport, viewModel.uiState.value.failedOperation)
                assertNotNull(viewModel.uiState.value.statusMessage)

                viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                val allowedOut = ByteArrayOutputStream()
                viewModel.onExportPlaintextToStream(
                    format = PlaintextExportFormat.JSON,
                    includeVaultAndTrash = true,
                    openOutputStream = { allowedOut },
                )
                advanceUntilIdle()
                assertTrue("Authenticated plaintext export should write output", allowedOut.size() > 0)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun driveSingleArchiveAndDeleteAll_blockedWithoutAuth_andSucceedAfterAuth() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val deletedIds = mutableListOf<String>()
                var deleteAllCalls = 0
                val archive =
                    DriveRemoteArchive(
                        fileId = "drive-file-1",
                        name = "backup_20260401.psmsbak",
                        sizeBytes = 2048L,
                        createdTimeEpochMs = 1_775_000_000_000L,
                        scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                    )
                val fakeDriveClient =
                    object : DriveSyncClient {
                        override val isSupportedInFlavor: Boolean = true

                        override suspend fun uploadEncryptedArchiveStream(
                            accessToken: String,
                            scopeMode: DriveSyncScopeMode,
                            fileName: String,
                            archiveSizeBytes: Long,
                            openArchiveStream: () -> InputStream,
                            keepLastN: Int,
                        ): DriveUploadOutcome = DriveUploadOutcome.Failure(DriveOAuthErrorType.NETWORK_UNAVAILABLE, "unused")

                        override suspend fun deleteRemoteArchive(
                            accessToken: String,
                            scopeMode: DriveSyncScopeMode,
                            fileId: String,
                        ): DriveDeleteOutcome {
                            deletedIds += fileId
                            return DriveDeleteOutcome.Success(fileId)
                        }

                        override suspend fun deleteAllRemoteBackups(
                            accessToken: String,
                            scopeMode: DriveSyncScopeMode,
                        ): DriveDeleteAllOutcome {
                            deleteAllCalls += 1
                            return DriveDeleteAllOutcome.Success(deletedArchiveCount = 1, deletedBlobCount = 0)
                        }
                    }

                val repo = FakeBackupConfigRepository(driveAccessToken = "valid-token")
                val viewModel =
                    createViewModel(
                        repo = repo,
                        dispatcher = testDispatcher,
                        driveSyncClient = fakeDriveClient,
                    )
                advanceUntilIdle()

                // Direct calls without auth must be rejected
                viewModel.onDeleteDriveArchive(archive)
                viewModel.onConfirmDeleteAllDriveBackups()
                advanceUntilIdle()
                assertTrue("Unauthenticated single delete must not call Drive API", deletedIds.isEmpty())
                assertEquals("Unauthenticated delete-all must not call Drive API", 0, deleteAllCalls)

                // Authenticated calls succeed
                viewModel.onDeleteDriveArchiveAuthenticated(archive, financeVerified = true)
                advanceUntilIdle()
                assertEquals(listOf("drive-file-1"), deletedIds)

                viewModel.onConfirmDeleteAllDriveBackupsAuthenticated(financeVerified = true)
                advanceUntilIdle()
                assertEquals(1, deleteAllCalls)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun settingsAllowlist_allowsOtpAutoClearAndSimSignaturePrefix_rejectsInvalidAndSensitiveKeys() {
        assertTrue(BackupSettingsAllowlist.isAllowedKey("otp_clipboard_auto_clear_seconds"))
        assertTrue(BackupSettingsAllowlist.isAllowedKey("sms_signature_sim_1"))
        assertTrue(BackupSettingsAllowlist.isAllowedKey("sms_signature_sim_2"))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("sms_signature_sim_"))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("sms_signature_sim_abc"))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("vault_pin_hash"))
        assertFalse(BackupSettingsAllowlist.isAllowedKey("drive_oauth_token"))

        val filtered =
            BackupSettingsAllowlist.filterAllowed(
                mapOf(
                    "otp_clipboard_auto_clear_seconds" to "60",
                    "sms_signature_sim_1" to "Sent from SIM 1",
                    "sms_signature_sim_2" to "Work SIM",
                    "sms_signature_sim_bad" to "nope",
                    "vault_pin_hash" to "secret",
                ),
            )
        assertEquals(
            mapOf(
                "otp_clipboard_auto_clear_seconds" to "60",
                "sms_signature_sim_1" to "Sent from SIM 1",
                "sms_signature_sim_2" to "Work SIM",
            ),
            filtered,
        )
    }

    @Test
    fun psmsbk01RoundTrip_preservesPassbookOverridesOtpAutoClearAndSimSignatures() =
        runBlocking {
            val safRoot = tempFolder.newFolder("saf_ar5_roundtrip")
            val cryptoRoot = tempFolder.newFolder("crypto_ar5_roundtrip")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AAR5Backups"
            val logger = PrivacySafeLogger()
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) },
                    logger,
                )
            val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val passphrase = "ar5-passbook-roundtrip!".toCharArray()

            seedAr5PassbookAndSettingsState()
            val orchestrator =
                buildAr5RoundTripOrchestrator(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    safStorage = safStorage,
                    providerGateway = providerGateway,
                    attachmentCrypto = attachmentCrypto,
                    dispatcherProvider = dispatcherProvider,
                    logger = logger,
                )
            val report = orchestrator.runBackupNow(nowEpochMs = 1_766_000_500_000L)
            assertNotNull("Backup SAF result must succeed", report.safResult)

            // Wipe DB and seed a stale override on tx-100 to verify newer timestamp wins
            database.clearAllTables()
            database.passbookCategoryOverrideDao().upsertAll(
                listOf(PassbookCategoryOverrideEntity("tx-100", "StaleCategory", 1_000L)),
            )

            val entries = safStorage.listBackups(treeUri)
            assertEquals(1, entries.size)
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = attachmentCrypto,
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, entries.first().uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                )
            verifyRestoredAr5PassbookAndSettingsState(outcome)
        }

    private suspend fun seedAr5PassbookAndSettingsState() {
        database.appMetadataDao().upsertAll(
            listOf(
                AppMetadataEntity("otp_clipboard_auto_clear_seconds", "90", 1_000L, 1_000L),
                AppMetadataEntity("sms_signature_sim_1", "Personal SIM", 1_000L, 1_000L),
                AppMetadataEntity("sms_signature_sim_2", "Work SIM", 1_000L, 1_000L),
                AppMetadataEntity("vault_pin_hash", "DO_NOT_EXPORT", 1_000L, 1_000L),
            ),
        )
        database.passbookDao().upsertUserOverride(
            UserTransactionOverrideEntity(
                transactionId = "tx-100",
                overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                overriddenMerchantName = "Coffee Roasters",
                updatedAtEpochMillis = 2_000L,
            ),
        )
        database.passbookCategoryOverrideDao().upsertAll(
            listOf(
                PassbookCategoryOverrideEntity(
                    transactionId = "tx-100",
                    categoryName = "Dining",
                    updatedAtEpochMillis = 2_500L,
                ),
            ),
        )
    }

    @Suppress("LongParameterList")
    private fun buildAr5RoundTripOrchestrator(
        treeUri: String,
        passphrase: CharArray,
        safStorage: SafBackupStorage,
        providerGateway: FakeTelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        dispatcherProvider: RoundTripTestDispatcherProvider,
        logger: PrivacySafeLogger,
    ): BackupOrchestrator {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_ar5_${UUID.randomUUID()}"),
                wrappingKeyProvider = { wrappingKey },
            )
        val configRepo =
            SharedPrefsBackupConfigRepository(
                context = application,
                credentialStore = credentialStore,
                payloadProvider =
                    DeviceBackupPayloadProvider(
                        context = application,
                        databaseProvider = Provider { database },
                        dispatcherProvider = dispatcherProvider,
                        providerGateway = providerGateway,
                        attachmentCrypto = attachmentCrypto,
                    ),
            )
        configRepo.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = treeUri,
                displayPath = "AR5Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        configRepo.updatePassphraseChars(passphrase.copyOf())
        configRepo.updateContentSelection(BackupContentSelection())
        return BackupOrchestrator(
            configRepository = configRepo,
            safStorage = safStorage,
            driveSyncClient = DriveSyncClientFactory.create(logger),
            logger = logger,
            dispatcherProvider = dispatcherProvider,
            argon2Config = fastArgon2,
        )
    }

    private suspend fun verifyRestoredAr5PassbookAndSettingsState(outcome: RestoreOutcome) {
        assertTrue("Restore must succeed: $outcome", outcome is RestoreOutcome.Completed)
        val completed = outcome as RestoreOutcome.Completed
        assertEquals(1, completed.organizationCounts.passbookTransactionOverridesRestored)
        assertEquals(1, completed.organizationCounts.passbookCategoryOverridesRestored)

        assertEquals("90", database.appMetadataDao().getByKey("otp_clipboard_auto_clear_seconds")?.metadataValue)
        assertEquals("Personal SIM", database.appMetadataDao().getByKey("sms_signature_sim_1")?.metadataValue)
        assertEquals("Work SIM", database.appMetadataDao().getByKey("sms_signature_sim_2")?.metadataValue)
        assertNull(database.appMetadataDao().getByKey("vault_pin_hash"))

        val txOverride = database.passbookDao().getOverridesSnapshot().single()
        assertEquals("tx-100", txOverride.transactionId)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, txOverride.overriddenState)
        assertEquals("Coffee Roasters", txOverride.overriddenMerchantName)

        val catOverride = database.passbookCategoryOverrideDao().getAllSnapshot().single()
        assertEquals("tx-100", catOverride.transactionId)
        assertEquals("Dining", catOverride.categoryName)
    }

    @Test
    fun safRestorePicker_listsMultipleSnapshots_andSelectsOlderSnapshot() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val safDir = tempFolder.newFolder("saf_history_picker")
                val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AHistoryBackups"
                val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
                val storage = SafBackupStorage(gateway, PrivacySafeLogger())

                // Create 3 snapshots with distinct timestamps via the SAF tree gateway
                listOf(
                    "privatesms_backup_20260401.psmsbak" to 1_775_000_000_000L,
                    "privatesms_backup_20260402.psmsbak" to 1_775_100_000_000L,
                    "privatesms_backup_20260403.psmsbak" to 1_775_200_000_000L,
                ).forEach { (name, modifiedMs) ->
                    val session = gateway.openArchiveOutputStream(treeUri, name, modifiedMs)
                    session.outputStream.use { it.write(byteArrayOf(1, 2, 3, 4)) }
                    session.complete()
                }

                val viewModel =
                    createViewModel(
                        repo = FakeBackupConfigRepository(),
                        dispatcher = testDispatcher,
                        safStorage = storage,
                    )
                advanceUntilIdle()

                viewModel.onRestoreFromSafFolderSelected(treeUri)
                advanceUntilIdle()

                val state = viewModel.uiState.value
                assertTrue("Picker sheet must open when multiple snapshots exist", state.showSafRestorePickerSheet)
                assertEquals(3, state.safLocalArchives.size)
                assertEquals("privatesms_backup_20260403.psmsbak", state.safLocalArchives.first().name)
                assertEquals("privatesms_backup_20260401.psmsbak", state.safLocalArchives.last().name)

                val oldest = state.safLocalArchives.last()
                viewModel.onSafArchiveSelected(oldest)
                val updated = viewModel.uiState.value
                assertFalse(updated.showSafRestorePickerSheet)
                assertNotNull(updated.pendingRestoreUnlock)
                assertEquals(oldest.name, updated.pendingRestoreUnlock?.displayName)
                assertEquals(oldest.uriString, updated.pendingRestoreUnlock?.archiveUriString)
                assertEquals(treeUri, updated.pendingRestoreUnlock?.blobTreeUri)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun safRestorePickerSheet_rendersSnapshotsAndAllowsSelectingOlderArchive() {
        val newest =
            SafArchiveEntry(
                uriString = "content://doc/newest",
                name = "privatesms_20260403.psmsbak",
                sizeBytes = 4_096L,
                lastModifiedEpochMs = 1_775_200_000_000L,
            )
        val older =
            SafArchiveEntry(
                uriString = "content://doc/older",
                name = "privatesms_20260401.psmsbak",
                sizeBytes = 2_048L,
                lastModifiedEpochMs = 1_775_000_000_000L,
            )
        var selected: SafArchiveEntry? = null

        composeRule.setContent {
            MySmsTheme {
                SafRestorePickerBottomSheet(
                    archives = listOf(newest, older),
                    isLoading = false,
                    errorMessage = null,
                    onDismiss = {},
                    onContinueWithArchive = { selected = it },
                    onRetry = {},
                    onChooseAnotherFolder = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("saf_archive_row_${newest.name}").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("saf_archive_row_${older.name}").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("saf_archive_row_${older.name}").assertIsSelected()
        composeRule.onNodeWithTag("saf_restore_continue_btn").performClick()

        assertEquals(older, selected)
    }

    @Test
    fun backupSettingsViewModel_hydratesAsynchronouslyWithoutBlockingInitThread() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val safReadCount = AtomicInteger(0)
                val baseRepo =
                    FakeBackupConfigRepository(
                        safFolderConfig =
                            SafFolderConfig(
                                treeUri = "content://tree/async",
                                displayPath = "AsyncBackups",
                                providerType = SafProviderType.LOCAL_STORAGE,
                                hasPersistedReadWritePermission = true,
                            ),
                        scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.WEEKLY),
                    )
                val countingRepo =
                    object : BackupConfigRepository by baseRepo {
                        override fun getSafFolderConfig(): SafFolderConfig? {
                            safReadCount.incrementAndGet()
                            return baseRepo.getSafFolderConfig()
                        }
                    }

                val viewModel = createViewModel(repo = countingRepo, dispatcher = testDispatcher)
                // Before advancing the test dispatcher, init must NOT have performed synchronous repo I/O
                assertEquals(0, safReadCount.get())
                assertNull(viewModel.uiState.value.safFolder)

                advanceUntilIdle()
                assertTrue(safReadCount.get() >= 1)
                assertEquals(
                    "AsyncBackups",
                    viewModel.uiState.value.safFolder
                        ?.displayPath,
                )
                assertEquals(ScheduleFrequency.WEEKLY, viewModel.uiState.value.scheduleConfig.frequency)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun restoreUnlockDialog_rendersInlineSupportingTextError() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            pendingRestoreUnlock =
                                PendingRestoreUnlock(
                                    displayName = "backup_20260403.psmsbak",
                                    errorMessage = "Incorrect passphrase or recovery key",
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("unlock_credential_input").assertIsDisplayed()
        composeRule.onNodeWithTag("unlock_error_text", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun createViewModel(
        repo: BackupConfigRepository,
        dispatcher: CoroutineDispatcher,
        safStorage: SafBackupStorage? = null,
        driveSyncClient: DriveSyncClient? = null,
    ): BackupSettingsViewModel {
        val logger = PrivacySafeLogger()
        val effectiveDriveClient = driveSyncClient ?: DriveSyncClientFactory.create(logger)
        val dispatcherProvider = RoundTripTestDispatcherProvider(dispatcher)
        val storage =
            safStorage
                ?: SafBackupStorage(
                    DirectoryBackedSafTreeGateway(tempFolder.newFolder("vm_saf_${UUID.randomUUID()}")),
                    logger,
                )
        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = storage,
                driveSyncClient = effectiveDriveClient,
                logger = logger,
                argon2Config = fastArgon2,
            )
        val restoreManager =
            BackupRestoreManager(
                store = InMemorySmsRestoreStore(mutableListOf(SmsMessageRecord("+15551234", 1_000L, "hi"))),
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                dispatcherProvider = dispatcherProvider,
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = true,
                        ioDispatcher = dispatcher,
                    ),
                safStorage = storage,
                driveSyncClient = effectiveDriveClient,
            ),
        )
    }
}
