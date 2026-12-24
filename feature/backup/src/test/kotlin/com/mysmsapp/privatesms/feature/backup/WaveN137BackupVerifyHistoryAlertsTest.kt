package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsTestFixtures
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.StaleBackupAlert
import com.mysmsapp.privatesms.feature.backup.ui.StaleBackupAlertAction
import com.mysmsapp.privatesms.feature.backup.ui.evaluateStaleBackupAlert
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunDestination
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunHistoryEntry
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN137BackupVerifyHistoryAlertsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Application

    private val fastArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val wmConfig =
            Configuration
                .Builder()
                .setExecutor(SynchronousExecutor())
                .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, wmConfig)
    }

    private fun createSharedPrefsRepo(
        prefsName: String,
        payloadProvider: BackupPayloadProvider =
            BackupPayloadProvider { now ->
                BackupPayload(
                    createdAtEpochMs = now,
                    messages =
                        listOf(
                            SmsMessageRecord(
                                address = "+15550101234",
                                timestampEpochMs = now - 5_000L,
                                body = "Hello from N137 test",
                                category = "Personal",
                            ),
                        ),
                )
            },
        registerErasureHook: Boolean = false,
    ): SharedPrefsBackupConfigRepository {
        val aesKey =
            KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
        val noBackupDir = File(context.noBackupFilesDir, "${prefsName}_creds").apply { mkdirs() }
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = noBackupDir,
                wrappingKeyProvider = { aesKey },
            )
        return SharedPrefsBackupConfigRepository(
            context = context,
            prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE),
            credentialStore = credentialStore,
            payloadProvider = payloadProvider,
            registerErasureHook = registerErasureHook,
        )
    }

    @Test
    fun streamingBackupEngine_verifyArchiveStream_authenticatesValidArchive_andRejectsCorruptedOrTruncated() {
        val engine = StreamingBackupEngine(allowCloudBackup = false)
        val recoveryKey = RecoveryKey.generate()
        val archiveBytes = ByteArrayOutputStream()
        val store =
            SafDocumentBackupStore(
                outputOpener = { archiveBytes },
                inputOpener = { ByteArrayInputStream(archiveBytes.toByteArray()) },
            )
        val plaintext = "{\"type\":\"header\",\"schemaVersion\":15}\n".toByteArray(StandardCharsets.UTF_8)

        val summary =
            engine.createAndVerifyBackup(
                destinationStore = store,
                passphrase = "test-verify-passphrase".toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = fastArgon2Config,
            ) { out ->
                out.write(plaintext)
            }

        val validPassphrase = "test-verify-passphrase".toCharArray()
        val verified =
            engine.verifyArchiveStream(
                encryptedInputStream = ByteArrayInputStream(archiveBytes.toByteArray()),
                credential = BackupUnlockCredential.Passphrase(validPassphrase),
            )
        assertEquals(summary.plaintextSha256Hex, verified.plaintextSha256Hex)
        assertEquals(plaintext.size.toLong(), verified.plaintextByteCount)
        assertTrue("Passphrase array must be zeroized in finally", validPassphrase.all { it == '\u0000' })

        // Corrupted ciphertext byte fails verification and still zeroizes passphrase.
        val corrupted = archiveBytes.toByteArray()
        corrupted[corrupted.lastIndex] = (corrupted[corrupted.lastIndex].toInt() xor 0xFF).toByte()
        val corruptPassphrase = "test-verify-passphrase".toCharArray()
        assertThrows(Exception::class.java) {
            engine.verifyArchiveStream(
                encryptedInputStream = ByteArrayInputStream(corrupted),
                credential = BackupUnlockCredential.Passphrase(corruptPassphrase),
            )
        }
        assertTrue("Passphrase must be zeroized on failure", corruptPassphrase.all { it == '\u0000' })

        // Truncated archive fails verification.
        val truncated = archiveBytes.toByteArray().copyOf(24)
        assertThrows(Exception::class.java) {
            engine.verifyArchiveStream(
                encryptedInputStream = ByteArrayInputStream(truncated),
                credential = BackupUnlockCredential.PrintableRecoveryKey(recoveryKey),
            )
        }
    }

    @Test
    fun onDemandVerify_succeedsOnLatestArchive_andFailsSafelyWhenCorruptedOrMissing() =
        runBlocking {
            val safRoot = tempFolder.newFolder("n137_verify_saf")
            val gateway = DirectoryBackedSafTreeGateway(safRoot)
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            gateway.grantPersistablePermission(treeUri)

            val repo = createSharedPrefsRepo("n137_verify_prefs")
            repo.updateSafFolderConfig(
                SafFolderConfig(
                    treeUri = treeUri,
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            )
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(gateway, logger)
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = logger,
                    argon2Config = fastArgon2Config,
                    dispatcherProvider = immediateDispatchers,
                )

            // Missing archive fails safely and logs VERIFY FAILED.
            assertThrows(IOException::class.java) {
                runBlocking { orchestrator.verifyLatestBackup(1_765_000_000_000L) }
            }
            val missingHistory = repo.getBackupRunHistory()
            assertEquals(1, missingHistory.size)
            assertEquals(BackupRunTrigger.VERIFY, missingHistory.first().trigger)
            assertEquals(BackupRunOutcome.FAILED, missingHistory.first().outcome)

            // Create a valid backup then verify it on demand at a later timestamp.
            val backupEpoch = 1_765_000_100_000L
            val backupReport = orchestrator.runBackupNow(backupEpoch)
            val verifyEpoch = 1_765_000_200_000L
            val verifyResult = orchestrator.verifyLatestBackup(verifyEpoch)

            assertEquals(backupReport.safResult.writtenEntry.name, verifyResult.verifiedEntry.name)
            assertEquals(backupEpoch, verifyResult.archiveCreatedAtEpochMs)
            assertEquals(0, verifyResult.verifiedBlobCount)
            assertEquals(backupEpoch, repo.getSafFolderConfig()?.lastVerifiedEpochMs)

            val historyAfterSuccess = repo.getBackupRunHistory()
            assertEquals(verifyEpoch, historyAfterSuccess.first().timestampEpochMs)
            assertEquals(BackupRunTrigger.VERIFY, historyAfterSuccess.first().trigger)
            assertEquals(BackupRunOutcome.SUCCESS, historyAfterSuccess.first().outcome)
            assertEquals(verifyResult.verifiedEntry.sizeBytes, historyAfterSuccess.first().archiveSizeBytes)

            // Corrupt the archive on disk and confirm verify fails safely without modifying the file.
            val archiveFile = File(gateway.folderForUri(treeUri), verifyResult.verifiedEntry.name)
            val originalBytes = archiveFile.readBytes()
            val corruptedBytes = originalBytes.copyOf()
            corruptedBytes[corruptedBytes.lastIndex] = (corruptedBytes[corruptedBytes.lastIndex].toInt() xor 0xAA).toByte()
            archiveFile.writeBytes(corruptedBytes)

            assertThrows(Exception::class.java) {
                runBlocking { orchestrator.verifyLatestBackup(verifyEpoch + 60_000L) }
            }
            assertTrue("Corrupted archive must not be modified by verification", archiveFile.readBytes().contentEquals(corruptedBytes))
            val historyAfterCorrupt = repo.getBackupRunHistory()
            assertEquals(BackupRunTrigger.VERIFY, historyAfterCorrupt.first().trigger)
            assertEquals(BackupRunOutcome.FAILED, historyAfterCorrupt.first().outcome)
        }

    @Test
    fun sharedPrefsRunHistory_boundsTo20NewestEntries_andClearsOnClearAllAndErasureNotifier() {
        val repo = createSharedPrefsRepo("n137_ring_buffer_prefs", registerErasureHook = true)
        try {
            for (i in 1..25) {
                repo.appendBackupRunHistoryEntry(
                    BackupRunHistoryEntry(
                        timestampEpochMs = 1_765_000_000_000L + i * 1_000L,
                        trigger = if (i % 2 == 0) BackupRunTrigger.SCHEDULED else BackupRunTrigger.MANUAL,
                        destination = BackupRunDestination.SAF,
                        archiveFileName = "sms-backup-$i.psmsbak",
                        archiveSizeBytes = i * 1024L,
                        messageCount = i,
                        outcome = BackupRunOutcome.SUCCESS,
                    ),
                )
            }
            val history = repo.getBackupRunHistory()
            assertEquals(SharedPrefsBackupConfigRepository.MAX_BACKUP_RUN_HISTORY_ENTRIES, history.size)
            assertEquals("sms-backup-25.psmsbak", history.first().archiveFileName)
            assertEquals("sms-backup-6.psmsbak", history.last().archiveFileName)

            // Verify clearAll() erases history.
            repo.clearAll()
            assertTrue(repo.getBackupRunHistory().isEmpty())

            // Re-populate and verify DatabaseDataErasureNotifier wipes history too.
            repo.appendBackupRunHistoryEntry(
                BackupRunHistoryEntry(
                    timestampEpochMs = 1_765_000_999_000L,
                    trigger = BackupRunTrigger.VERIFY,
                    destination = BackupRunDestination.SAF,
                    outcome = BackupRunOutcome.FAILED,
                    failureCategory = "java.io.IOException: raw stacktrace /data/secret",
                ),
            )
            assertEquals(
                "Technical error strings must be sanitized before persistence",
                BackupOrchestrator.FAILURE_CATEGORY_UNEXPECTED,
                repo.getBackupRunHistory().first().failureCategory,
            )

            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertTrue("Data erasure notifier must wipe backup run history", repo.getBackupRunHistory().isEmpty())
        } finally {
            repo.unregisterErasureHook()
        }
    }

    @Test
    fun scheduledBackupWorker_logsFailures_andPostsNotificationOnlyWhenPermissionGranted() =
        runBlocking {
            val safRoot = tempFolder.newFolder("n137_worker_saf")
            val gateway = DirectoryBackedSafTreeGateway(safRoot)
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val repo = createSharedPrefsRepo("n137_worker_prefs")
            repo.updateSafFolderConfig(
                SafFolderConfig(treeUri, "Backups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
            )
            repo.updateScheduleConfig(BackupScheduleConfig(frequency = ScheduleFrequency.DAILY))

            val logger = PrivacySafeLogger()
            val orchestrator =
                BackupOrchestrator(
                    repo,
                    SafBackupStorage(gateway, logger),
                    NoOpDriveSyncClient,
                    logger,
                    argon2Config = fastArgon2Config,
                    dispatcherProvider = immediateDispatchers,
                )
            val shadowNotificationManager =
                Shadows.shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            val shadowApp = Shadows.shadowOf(context)

            shadowApp.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val workerNoPerm =
                TestListenableWorkerBuilder<ScheduledBackupWorker>(context)
                    .setWorkerFactory(BackupWorkerFactory(orchestrator) { 1_765_100_000_000L })
                    .build()
            assertEquals(ListenableWorker.Result.failure(), workerNoPerm.doWork())
            assertEquals(0, shadowNotificationManager.allNotifications.size)
            val firstEntry = repo.getBackupRunHistory().first()
            assertEquals(BackupRunTrigger.SCHEDULED, firstEntry.trigger)
            assertEquals(BackupRunOutcome.FAILED, firstEntry.outcome)
            assertEquals(BackupOrchestrator.FAILURE_CATEGORY_FOLDER_PERMISSION, firstEntry.failureCategory)

            shadowApp.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val workerWithPerm =
                TestListenableWorkerBuilder<ScheduledBackupWorker>(context)
                    .setWorkerFactory(BackupWorkerFactory(orchestrator) { 1_765_100_060_000L })
                    .build()
            assertEquals(ListenableWorker.Result.failure(), workerWithPerm.doWork())
            val posted = shadowNotificationManager.getNotification(ScheduledBackupWorker.NOTIFICATION_ID_SCHEDULED_BACKUP_FAILED)
            assertNotNull("Failure notification must be posted when permission is granted", posted)
            assertEquals(ScheduledBackupWorker.CHANNEL_ID_BACKUP_ALERTS, posted.channelId)
            assertNotNull("Failure notification must include contentIntent", posted.contentIntent)
            val savedContentIntent = Shadows.shadowOf(posted.contentIntent!!).savedIntent
            assertEquals(context.packageName, savedContentIntent.component?.packageName)
            assertEquals(
                com.mysmsapp.privatesms.core.common.AppLaunchIntentContract.MAIN_ACTIVITY_CLASS_NAME,
                savedContentIntent.component?.className,
            )

            val staleAlert =
                evaluateStaleBackupAlert(
                    repo.getSafFolderConfig(),
                    repo.getScheduleConfig(),
                    repo.getBackupRunHistory(),
                    1_765_100_120_000L,
                )
            assertNotNull(staleAlert)
            assertEquals(StaleBackupAlertAction.REAUTHORIZE_FOLDER, staleAlert!!.action)
        }

    @Test
    fun scheduledBackupWorker_returnsRetryAndLogsHistoryOnTransientFailure() =
        runBlocking {
            val safRoot = tempFolder.newFolder("n137_worker_transient_saf")
            val gateway = DirectoryBackedSafTreeGateway(safRoot)
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            gateway.grantPersistablePermission(treeUri)
            val transientRepo =
                createSharedPrefsRepo(
                    prefsName = "n137_worker_transient_prefs",
                    payloadProvider = BackupPayloadProvider { throw IOException("transient storage io error") },
                )
            transientRepo.updateSafFolderConfig(
                SafFolderConfig(treeUri, "Backups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
            )
            transientRepo.updateScheduleConfig(BackupScheduleConfig(frequency = ScheduleFrequency.DAILY))
            val logger = PrivacySafeLogger()
            val transientOrchestrator =
                BackupOrchestrator(
                    transientRepo,
                    SafBackupStorage(gateway, logger),
                    NoOpDriveSyncClient,
                    logger,
                    argon2Config = fastArgon2Config,
                    dispatcherProvider = immediateDispatchers,
                )
            val retryWorker =
                TestListenableWorkerBuilder<ScheduledBackupWorker>(context)
                    .setWorkerFactory(BackupWorkerFactory(transientOrchestrator) { 1_765_100_200_000L })
                    .build()
            assertEquals(ListenableWorker.Result.retry(), retryWorker.doWork())
            val transientEntry = transientRepo.getBackupRunHistory().first()
            assertEquals(BackupRunTrigger.SCHEDULED, transientEntry.trigger)
            assertEquals(BackupRunOutcome.FAILED, transientEntry.outcome)
        }

    @Test
    fun evaluateStaleBackupAlert_detectsOverdueDailyWeeklyMonthlySchedules() {
        val baseTime = 1_765_000_000_000L
        val saf =
            SafFolderConfig(
                treeUri = "content://example/tree",
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
                lastVerifiedEpochMs = baseTime,
            )

        // Fresh daily backup -> no alert.
        assertNull(
            evaluateStaleBackupAlert(
                safFolder = saf,
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                recentRuns = emptyList(),
                nowEpochMs = baseTime + 12 * 3_600_000L,
            ),
        )

        // Overdue daily (> 1 day) -> alert.
        val dailyAlert =
            evaluateStaleBackupAlert(
                safFolder = saf,
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                recentRuns = emptyList(),
                nowEpochMs = baseTime + DriveOAuthTokenTracker.MILLIS_PER_DAY + 60_000L,
            )
        assertNotNull(dailyAlert)
        assertEquals(StaleBackupAlertAction.BACKUP_NOW, dailyAlert!!.action)

        // Overdue weekly (> 7 days) -> alert.
        assertNotNull(
            evaluateStaleBackupAlert(
                safFolder = saf,
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.WEEKLY),
                recentRuns = emptyList(),
                nowEpochMs = baseTime + 8L * DriveOAuthTokenTracker.MILLIS_PER_DAY,
            ),
        )

        // Overdue monthly (> 30 days) -> alert.
        assertNotNull(
            evaluateStaleBackupAlert(
                safFolder = saf,
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.MONTHLY),
                recentRuns = emptyList(),
                nowEpochMs = baseTime + 31L * DriveOAuthTokenTracker.MILLIS_PER_DAY,
            ),
        )

        // Manual schedule never triggers overdue alert.
        assertNull(
            evaluateStaleBackupAlert(
                safFolder = saf,
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.MANUAL),
                recentRuns = emptyList(),
                nowEpochMs = baseTime + 90L * DriveOAuthTokenTracker.MILLIS_PER_DAY,
            ),
        )
    }

    @Test
    fun backupSettingsViewModel_onVerifyLatestBackup_updatesUiStateAndHistory() =
        runBlocking {
            val safRoot = tempFolder.newFolder("n137_vm_saf")
            val gateway = DirectoryBackedSafTreeGateway(safRoot)
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            gateway.grantPersistablePermission(treeUri)

            val repo = createSharedPrefsRepo("n137_vm_prefs")
            repo.updateSafFolderConfig(
                SafFolderConfig(
                    treeUri = treeUri,
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            )
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(gateway, logger)
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = logger,
                    argon2Config = fastArgon2Config,
                    dispatcherProvider = immediateDispatchers,
                )
            orchestrator.runBackupNow(1_765_200_000_000L)

            val viewModel =
                BackupSettingsViewModel(
                    configRepository = repo,
                    orchestrator = orchestrator,
                    restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                    dispatcherProvider = immediateDispatchers,
                    options =
                        BackupSettingsViewModelOptions(
                            clockEpochMs = { 1_765_200_500_000L },
                            isDriveSupportedOverride = false,
                            ioDispatcher = Dispatchers.Unconfined,
                        ),
                    safStorage = safStorage,
                    resources = context.resources,
                )

            viewModel.onVerifyLatestBackup()

            val state = viewModel.uiState.value
            assertFalse(state.isVerifyingBackup)
            assertEquals(BackupStatusKind.SUCCESS, state.statusKind)
            assertTrue(
                "Status message should indicate latest backup verified, was: ${state.statusMessage}",
                state.statusMessage?.contains("Latest backup verified") == true,
            )
            assertEquals(BackupRunTrigger.VERIFY, state.recentBackupRuns.first().trigger)
            assertEquals(BackupRunOutcome.SUCCESS, state.recentBackupRuns.first().outcome)
        }

    @Test
    fun backupSettingsScreen_rendersVerifyButton_staleBanner_andCollapsibleHistoryCard() {
        val verifyClicks = AtomicInteger(0)
        val reauthorizeClicks = AtomicInteger(0)
        val state = sampleStaleAlertAndHistoryUiState()

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = state,
                    onVerifyLatestBackup = { verifyClicks.incrementAndGet() },
                    onChangeSafFolder = { reauthorizeClicks.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("stale_backup_alert_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("stale_backup_alert_action_btn").assertIsDisplayed().performClick()
        assertEquals(1, reauthorizeClicks.get())

        composeRule.onNodeWithTag("verify_latest_backup_btn").assertIsDisplayed().performClick()
        assertEquals(1, verifyClicks.get())

        composeRule.onNodeWithTag("recent_backup_history_card").assertIsDisplayed()
        composeRule
            .onNodeWithTag("recent_backup_history_toggle")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("recent_backup_history_toggle")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))

        composeRule.onNodeWithTag("backup_history_row_0").assertIsDisplayed()
        composeRule.onNodeWithTag("backup_history_row_1").assertIsDisplayed()
        composeRule.onNodeWithText("Scheduled · Local folder").assertIsDisplayed()
        composeRule.onNodeWithText("Verify · Local folder").assertIsDisplayed()

        val screenshotFile = File("/tmp/backup_verify_history_alerts.png")
        saveRootScreenshot(screenshotFile)
        assertTrue("Screenshot must be non-empty", screenshotFile.exists() && screenshotFile.length() > 1024)
    }

    @Test
    fun backupSettingsScreen_optionalDriveSyncCard_separatesHeadingFromSwitchRow() {
        val state =
            BackupSettingsTestFixtures
                .previewMockupState(driveBannerAlert = null)
                .copy(isDriveSupportedInFlavor = true)

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("drive_sync_switch")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Switch))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }

    private fun sampleStaleAlertAndHistoryUiState(): BackupSettingsUiState {
        val runs =
            listOf(
                BackupRunHistoryEntry(
                    timestampEpochMs = 1_765_300_200_000L,
                    trigger = BackupRunTrigger.SCHEDULED,
                    destination = BackupRunDestination.SAF,
                    outcome = BackupRunOutcome.FAILED,
                    failureCategory = BackupOrchestrator.FAILURE_CATEGORY_FOLDER_PERMISSION,
                ),
                BackupRunHistoryEntry(
                    timestampEpochMs = 1_765_300_100_000L,
                    trigger = BackupRunTrigger.VERIFY,
                    destination = BackupRunDestination.SAF,
                    archiveFileName = "sms-backup-20261205-020000.psmsbak",
                    archiveSizeBytes = 15_518_924L,
                    outcome = BackupRunOutcome.SUCCESS,
                ),
            )
        return BackupSettingsTestFixtures
            .previewMockupState(driveBannerAlert = null)
            .copy(
                isDriveSupportedInFlavor = false,
                recentBackupRuns = runs,
                staleBackupAlert =
                    StaleBackupAlert(
                        title = "Scheduled backup failed",
                        message = "Folder access expired. Re-authorize your backup folder to resume automatic backups.",
                        action = StaleBackupAlertAction.REAUTHORIZE_FOLDER,
                        isCritical = true,
                    ),
            )
    }

    private fun saveRootScreenshot(outputFile: File) {
        val windowManagerGlobal = Class.forName("android.view.WindowManagerGlobal")
        val instance = windowManagerGlobal.getMethod("getInstance").invoke(null)
        val viewsField = windowManagerGlobal.getDeclaredField("mViews").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val rootViews = (viewsField.get(instance) as List<View>).filter { it.width > 0 && it.height > 0 }
        val target = rootViews.last()
        val bitmap = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        target.draw(canvas)
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
    }
}
