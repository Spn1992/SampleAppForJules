package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveAS1MonthlyAndSnapshotTest {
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

    private val viewModelStore = ViewModelStore()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun backupScheduler_monthlySchedule_builds30DayOfflinePeriodicRequestAndEnqueuesWork() {
        val monthlyConfig =
            BackupScheduleConfig(
                frequency = ScheduleFrequency.MONTHLY,
                wifiOnlyForDriveMirror = true,
                chargingOnly = true,
                keepLastN = 12,
            )

        val request = BackupScheduler.buildPeriodicRequest(monthlyConfig)
        assertNotNull("Monthly schedule must produce a PeriodicWorkRequest", request)
        val workSpec = request!!.workSpec
        assertEquals(
            TimeUnit.DAYS.toMillis(BackupScheduler.MONTHLY_REPEAT_INTERVAL_DAYS),
            workSpec.intervalDuration,
        )
        assertEquals(NetworkType.NOT_REQUIRED, workSpec.constraints.requiredNetworkType)
        assertTrue(workSpec.constraints.requiresCharging())
        assertNull(BackupScheduler.buildPeriodicRequest(BackupScheduleConfig(frequency = ScheduleFrequency.MANUAL)))

        val logger = PrivacySafeLogger()
        val safStorage =
            SafBackupStorage(
                DirectoryBackedSafTreeGateway(tempFolder.newFolder("wm_monthly")),
                logger,
            )
        val orchestrator =
            BackupOrchestrator(
                configRepository = FakeBackupConfigRepository(scheduleConfig = monthlyConfig),
                safStorage = safStorage,
                driveSyncClient = DriveSyncClientFactory.create(logger),
                logger = logger,
                argon2Config = fastArgon2,
            )
        val wmConfig =
            Configuration
                .Builder()
                .setMinimumLoggingLevel(Log.ERROR)
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(BackupWorkerFactory(orchestrator))
                .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(application, wmConfig)

        val workManager = WorkManager.getInstance(application)
        BackupScheduler.applySchedule(workManager, monthlyConfig)

        val infos =
            workManager
                .getWorkInfosForUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME)
                .get()
        assertEquals(1, infos.size)
        assertTrue(infos.first().state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING))
        assertEquals(
            TimeUnit.DAYS.toMillis(BackupScheduler.MONTHLY_REPEAT_INTERVAL_DAYS),
            infos.first().periodicityInfo?.repeatIntervalMillis,
        )
    }

    @Test
    fun sharedPrefsBackupConfigRepository_persistsAndRestoresMonthlySchedule() {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_monthly_${UUID.randomUUID()}"),
                wrappingKeyProvider = { wrappingKey },
            )
        val prefs = application.getSharedPreferences("monthly_schedule_test_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val repo =
            SharedPrefsBackupConfigRepository(
                context = application,
                prefs = prefs,
                credentialStore = credentialStore,
            )

        val monthly =
            BackupScheduleConfig(
                frequency = ScheduleFrequency.MONTHLY,
                hourOfDay = 3,
                minute = 15,
                wifiOnlyForDriveMirror = false,
                chargingOnly = true,
                keepLastN = 6,
            )
        repo.updateScheduleConfig(monthly)

        val restored = repo.getScheduleConfig()
        assertEquals(monthly, restored)
        assertEquals("Monthly at 03:15 AM", restored.formatSummary())
    }

    @Test
    fun backupSettingsViewModel_updatesScheduleToMonthly_andAppliesSchedulerCallback() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val repo = FakeBackupConfigRepository()
                val appliedSchedules = mutableListOf<BackupScheduleConfig>()
                val viewModel =
                    createViewModel(
                        repo = repo,
                        dispatcher = testDispatcher,
                        onScheduleUpdated = { appliedSchedules += it },
                    )
                advanceUntilIdle()

                viewModel.onUpdateSchedule(
                    frequency = ScheduleFrequency.MONTHLY,
                    wifiOnlyForDriveMirror = false,
                    chargingOnly = true,
                )
                advanceUntilIdle()

                assertEquals(ScheduleFrequency.MONTHLY, viewModel.uiState.value.scheduleConfig.frequency)
                assertFalse(viewModel.uiState.value.scheduleConfig.wifiOnlyForDriveMirror)
                assertTrue(viewModel.uiState.value.scheduleConfig.chargingOnly)
                assertEquals(ScheduleFrequency.MONTHLY, repo.getScheduleConfig().frequency)
                assertEquals(ScheduleFrequency.MONTHLY, appliedSchedules.last().frequency)
                assertTrue(appliedSchedules.last().chargingOnly)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun backupScheduleDialog_displaysAndSavesMonthlyCadence() {
        var savedFrequency: ScheduleFrequency? = null
        var savedWifiOnly: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            showScheduleDialog = true,
                            scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                        ),
                    onUpdateSchedule = { freq, wifiOnly ->
                        savedFrequency = freq
                        savedWifiOnly = wifiOnly
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("schedule_freq_monthly").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("schedule_freq_monthly").assertIsSelected()
        composeRule.onNodeWithText("Monthly").assertIsDisplayed()
        composeRule.onNodeWithTag("schedule_save_btn").performClick()

        assertEquals(ScheduleFrequency.MONTHLY, savedFrequency)
        assertEquals(true, savedWifiOnly)
    }

    @Test
    fun safRestorePicker_selectsEarlierRetainedSnapshotAndRestoresItsDistinctPayload() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ARetainedHistory"
                val safStorage = createSeededSafStorage(treeUri, "wave-as1-passphrase!".toCharArray())
                val restoredStore = InMemorySmsRestoreStore(mutableListOf())
                val repo =
                    FakeBackupConfigRepository(
                        safFolderConfig =
                            SafFolderConfig(
                                treeUri = treeUri,
                                displayPath = "RetainedHistory",
                                providerType = SafProviderType.LOCAL_STORAGE,
                                hasPersistedReadWritePermission = true,
                            ),
                    )
                val viewModel =
                    createViewModel(
                        repo = repo,
                        dispatcher = testDispatcher,
                        safStorage = safStorage,
                        restoreStore = restoredStore,
                    )
                advanceUntilIdle()

                viewModel.onOpenSafRestorePicker(treeUri)
                advanceUntilIdle()

                val pickerState = viewModel.uiState.value
                assertTrue(pickerState.showSafRestorePickerSheet)
                assertEquals(2, pickerState.safLocalArchives.size)
                assertTrue(
                    "Snapshots must be sorted newest-first",
                    pickerState.safLocalArchives[0].lastModifiedEpochMs > pickerState.safLocalArchives[1].lastModifiedEpochMs,
                )

                val earlierSnapshot = pickerState.safLocalArchives[1]
                viewModel.onSafArchiveSelected(earlierSnapshot)
                assertFalse(viewModel.uiState.value.showSafRestorePickerSheet)
                assertEquals(
                    earlierSnapshot.uriString,
                    viewModel.uiState.value.pendingRestoreUnlock
                        ?.archiveUriString,
                )

                viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase("wave-as1-passphrase!".toCharArray()))
                advanceUntilIdle()

                val restoredMessages = restoredStore.currentMessages()
                assertEquals(1, restoredMessages.size)
                assertEquals("Snapshot 1 older message", restoredMessages.single().body)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    private fun createSeededSafStorage(
        treeUri: String,
        passphrase: CharArray,
    ): SafBackupStorage {
        val safDir = tempFolder.newFolder("saf_multi_restore")
        val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
        val safStorage = SafBackupStorage(gateway, PrivacySafeLogger())
        val recoveryKey = RecoveryKey.generate()
        val snapshots =
            listOf(
                1_775_000_000_000L to "Snapshot 1 older message",
                1_775_500_000_000L to "Snapshot 2 newer message",
            )
        snapshots.forEach { (createdAtEpochMs, messageBody) ->
            val payload =
                BackupPayload(
                    createdAtEpochMs = createdAtEpochMs,
                    messages =
                        listOf(
                            SmsMessageRecord(
                                address = "+919876543210",
                                timestampEpochMs = createdAtEpochMs - 1_000L,
                                body = messageBody,
                            ),
                        ),
                )
            kotlinx.coroutines.runBlocking {
                safStorage.writeStreamVerifyAndRotateSuspend(
                    treeUri = treeUri,
                    passphrase = passphrase.copyOf(),
                    recoveryKey = recoveryKey,
                    argon2Config = fastArgon2,
                    keepLastN = 5,
                    nowEpochMs = payload.createdAtEpochMs,
                ) { out ->
                    val writer = BackupArchiveNdjsonCodec.openWriter(out)
                    writer.writeRecord(
                        NdjsonArchiveRecord.Header(
                            backupId = UUID.randomUUID().toString(),
                            schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                            createdAtEpochMs = payload.createdAtEpochMs,
                            appVersion = payload.appVersion,
                        ),
                    )
                    payload.messages.forEach { writer.writeRecord(NdjsonArchiveRecord.Sms(it)) }
                    writer.flush()
                }
            }
        }
        return safStorage
    }

    private fun createViewModel(
        repo: BackupConfigRepository,
        dispatcher: CoroutineDispatcher,
        safStorage: SafBackupStorage? = null,
        restoreStore: InMemorySmsRestoreStore = InMemorySmsRestoreStore(mutableListOf()),
        onScheduleUpdated: (BackupScheduleConfig) -> Unit = {},
    ): BackupSettingsViewModel {
        val logger = PrivacySafeLogger()
        val effectiveDriveClient = DriveSyncClientFactory.create(logger)
        val dispatcherProvider = RoundTripTestDispatcherProvider(dispatcher)
        val storage =
            safStorage
                ?: SafBackupStorage(
                    DirectoryBackedSafTreeGateway(tempFolder.newFolder("vm_as1_${UUID.randomUUID()}")),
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
                store = restoreStore,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        val archiveStreamOpener =
            BackupArchiveStreamOpener { uriString ->
                val treeUri = repo.getSafFolderConfig()?.treeUri
                if (treeUri != null) {
                    storage.openBackupStream(treeUri, uriString)
                } else {
                    throw UnsupportedOperationException("unused")
                }
            }
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                archiveStreamOpener = archiveStreamOpener,
                dispatcherProvider = dispatcherProvider,
                options =
                    BackupSettingsViewModelOptions(
                        onScheduleUpdated = onScheduleUpdated,
                        isDriveSupportedOverride = true,
                        ioDispatcher = dispatcher,
                    ),
                safStorage = storage,
                driveSyncClient = effectiveDriveClient,
            ),
        )
    }
}
