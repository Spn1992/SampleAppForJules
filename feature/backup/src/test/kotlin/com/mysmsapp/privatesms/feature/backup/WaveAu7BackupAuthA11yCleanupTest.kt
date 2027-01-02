package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteAllOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.ui.DriveRestorePickerBottomSheet
import com.mysmsapp.privatesms.feature.backup.ui.SafRestorePickerBottomSheet
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.InputStream
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveAu7BackupAuthA11yCleanupTest {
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

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        application = ApplicationProvider.getApplicationContext()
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
    fun driveDeleteAuthGate_isOneShotAndBlocksUnauthenticatedOrLockedFinanceCalls() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val fakeDriveClient = Au7RecordingDriveSyncClient()
                val archive =
                    DriveRemoteArchive(
                        fileId = "au7-file-1",
                        name = "backup_20261218.psmsbak",
                        sizeBytes = 4096L,
                        createdTimeEpochMs = 1_797_552_000_000L,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    )

                val financeAuth =
                    FinanceAuthSessionManager(
                        pinStore = InMemoryFinancePinStore(),
                        pbkdf2Iterations = 1_000,
                    ).apply {
                        configureFinancePin("1357".toCharArray())
                        setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                    }

                val viewModel =
                    createViewModel(
                        dispatcher = testDispatcher,
                        driveSyncClient = fakeDriveClient,
                        financeAuthSessionManager = financeAuth,
                    )
                advanceUntilIdle()

                // 1. Direct unauthenticated calls are rejected
                viewModel.onDeleteDriveArchive(archive)
                viewModel.onConfirmDeleteAllDriveBackups()
                advanceUntilIdle()
                assertTrue(fakeDriveClient.deletedIds.isEmpty())
                assertEquals(0, fakeDriveClient.deleteAllCalls)
                assertEquals(BackupSettingsViewModel.AUTH_REQUIRED_DRIVE_DELETE_ERROR, viewModel.uiState.value.statusMessage)

                // 2. Finance lock active with financeVerified=false rejects both delete flows
                viewModel.onDeleteDriveArchiveAuthenticated(archive, financeVerified = false)
                viewModel.onConfirmDeleteAllDriveBackupsAuthenticated(financeVerified = false)
                advanceUntilIdle()
                assertTrue(fakeDriveClient.deletedIds.isEmpty())
                assertEquals(0, fakeDriveClient.deleteAllCalls)

                // 3. Verified call succeeds once, then auth token is consumed (one-shot)
                viewModel.onDeleteDriveArchiveAuthenticated(archive, financeVerified = true)
                advanceUntilIdle()
                assertEquals(listOf("au7-file-1"), fakeDriveClient.deletedIds)

                viewModel.onDeleteDriveArchive(archive)
                advanceUntilIdle()
                assertEquals("One-shot auth must not allow a second unauthenticated delete", 1, fakeDriveClient.deletedIds.size)
                assertEquals(BackupRetryOperation.DriveDeleteArchive(archive), viewModel.uiState.value.failedOperation)

                viewModel.onConfirmDeleteAllDriveBackupsAuthenticated(financeVerified = true)
                advanceUntilIdle()
                assertEquals(1, fakeDriveClient.deleteAllCalls)

                viewModel.onConfirmDeleteAllDriveBackups()
                advanceUntilIdle()
                assertEquals("One-shot auth must not allow a second unauthenticated delete-all", 1, fakeDriveClient.deleteAllCalls)
                assertEquals(BackupRetryOperation.DriveDeleteAll, viewModel.uiState.value.failedOperation)
            } finally {
                tearDownBackupViewModelTest(viewModelStore) { advanceUntilIdle() }
            }
        }

    @Test
    fun driveRestorePickerRow_meets48dpTouchTargetAndRendersAt200PercentFontScale() {
        val archive =
            DriveRemoteArchive(
                fileId = "au7-drive-1",
                name = "sms-backup-20261218-020000-very-long-archive-name.psmsbak",
                sizeBytes = 15_518_924L,
                createdTimeEpochMs = 1_797_552_000_000L,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                MySmsTheme {
                    DriveRestorePickerBottomSheet(
                        archives = listOf(archive),
                        isLoading = false,
                        errorMessage = null,
                        onDismiss = {},
                        onContinueWithArchive = {},
                        onRetry = {},
                        onRestoreLocalInstead = {},
                        onDeleteArchive = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("drive_archive_row_au7-drive-1")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithTag("drive_archive_overflow_btn_au7-drive-1")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithTag("drive_restore_continue_btn")
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun safRestorePickerRow_meets48dpTouchTargetAndRendersAt200PercentFontScale() {
        val entry =
            SafArchiveEntry(
                uriString = "content://example/tree/doc1",
                name = "sms-backup-20261218-020000-very-long-local-name.psmsbak",
                sizeBytes = 12_345_678L,
                lastModifiedEpochMs = 1_797_552_000_000L,
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                MySmsTheme {
                    SafRestorePickerBottomSheet(
                        archives = listOf(entry),
                        isLoading = false,
                        errorMessage = null,
                        onDismiss = {},
                        onContinueWithArchive = {},
                        onRetry = {},
                        onChooseAnotherFolder = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("saf_archive_row_${entry.name}")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithTag("saf_restore_continue_btn")
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun safStatusBadgesAndDeleteAllDialog_exposeLiveRegionAndHeadingSemanticsAt200PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                MySmsTheme {
                    BackupSettingsScreen(
                        state =
                            BackupSettingsUiState(
                                safFolder =
                                    SafFolderConfig(
                                        treeUri = "content://example/tree/Backups",
                                        displayPath = "Documents/SMSBackups",
                                        providerType = SafProviderType.LOCAL_STORAGE,
                                        hasPersistedReadWritePermission = true,
                                    ),
                                isDriveSupportedInFlavor = true,
                                showDeleteAllDriveDialog = true,
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("saf_active_badge")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_CONFIRM_DIALOG)
            .assertIsDisplayed()

        val headings =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                .fetchSemanticsNodes()
        assertTrue("Dialog and section headers must expose heading semantics", headings.isNotEmpty())
    }

    @Test
    fun restoreAppSettings_usesUpsertValueAndPreservesCreatedAtTimestamp() =
        runBlocking {
            val dao = database.appMetadataDao()
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = "otp_clipboard_auto_clear_seconds",
                    metadataValue = "30",
                    createdAtEpochMillis = 1_000_000L,
                    updatedAtEpochMillis = 1_000_000L,
                ),
            )

            val store =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                )
            val restoredCount =
                store.restoreAppSettings(
                    mapOf(
                        "otp_clipboard_auto_clear_seconds" to "90",
                        "sms_signature_sim_1" to "Sent from MySMSApp",
                        "vault_pin_hash" to "blocked-secret",
                    ),
                )

            assertEquals(2, restoredCount)

            val updatedExisting = dao.getByKey("otp_clipboard_auto_clear_seconds")
            assertNotNull(updatedExisting)
            assertEquals("90", updatedExisting!!.metadataValue)
            assertEquals(1_000_000L, updatedExisting.createdAtEpochMillis)
            assertTrue(updatedExisting.updatedAtEpochMillis >= 1_000_000L)

            val insertedNew = dao.getByKey("sms_signature_sim_1")
            assertNotNull(insertedNew)
            assertEquals("Sent from MySMSApp", insertedNew!!.metadataValue)
            assertFalse(dao.getByKey("vault_pin_hash") != null)
        }

    private fun createViewModel(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        driveSyncClient: DriveSyncClient,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
    ): BackupSettingsViewModel {
        val repo = FakeBackupConfigRepository(driveAccessToken = "valid-au7-token")
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder()), logger)
        val fastArgon2 =
            Argon2idConfig(
                memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                iterations = Argon2idConfig.MIN_ITERATIONS,
                parallelism = 1,
            )
        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = safStorage,
                logger = logger,
                driveSyncClient = driveSyncClient,
                argon2Config = fastArgon2,
            )
        val restoreManager =
            BackupRestoreManager(
                store = InMemorySmsRestoreStore(),
                logger = logger,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = true,
                        ioDispatcher = dispatcher,
                    ),
                driveSyncClient = driveSyncClient,
                financeAuthSessionManager = financeAuthSessionManager,
            ),
        )
    }

    private class Au7RecordingDriveSyncClient : DriveSyncClient {
        val deletedIds = mutableListOf<String>()
        var deleteAllCalls = 0

        override val isSupportedInFlavor: Boolean = true

        override suspend fun uploadEncryptedArchiveStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileName: String,
            archiveSizeBytes: Long,
            openArchiveStream: () -> InputStream,
            keepLastN: Int,
        ): DriveUploadOutcome = DriveUploadOutcome.Failure(DriveOAuthErrorType.NETWORK_UNAVAILABLE, "unused")

        override suspend fun listRemoteArchives(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
        ): DriveArchiveListOutcome = DriveArchiveListOutcome.Success(emptyList())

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
}
