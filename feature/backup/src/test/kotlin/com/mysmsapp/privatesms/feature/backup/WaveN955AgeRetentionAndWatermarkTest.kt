package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupRetentionPolicy
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.evaluateOverdueScheduleAlert
import com.mysmsapp.privatesms.feature.backup.ui.evaluateStaleBackupAlert
import com.mysmsapp.privatesms.feature.backup.worker.BackupChangeWatermarkProvider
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
class WaveN955AgeRetentionAndWatermarkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Application

    private val fastArgon2 =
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
    }

    private fun createRepo(
        prefsName: String,
        messagesProvider: () -> List<SmsMessageRecord>,
        watermarkProvider: BackupChangeWatermarkProvider? = null,
    ): SharedPrefsBackupConfigRepository {
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credDir = File(context.noBackupFilesDir, "${prefsName}_creds").apply { mkdirs() }
        val credStore = KeystoreBackupCredentialStore(noBackupDir = credDir, wrappingKeyProvider = { aesKey })
        return SharedPrefsBackupConfigRepository(
            context = context,
            prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE),
            credentialStore = credStore,
            payloadProvider =
                BackupPayloadProvider { now ->
                    BackupPayload(createdAtEpochMs = now, messages = messagesProvider())
                },
            registerErasureHook = false,
            watermarkProvider = watermarkProvider,
        )
    }

    private fun createCountingDriveClient(uploads: MutableList<String>): DriveSyncClient =
        object : DriveSyncClient {
            override val isSupportedInFlavor: Boolean = true

            override suspend fun uploadEncryptedArchiveStream(
                accessToken: String,
                scopeMode: DriveSyncScopeMode,
                fileName: String,
                archiveSizeBytes: Long,
                openArchiveStream: () -> InputStream,
                keepLastN: Int,
            ): DriveUploadOutcome {
                uploads.add(fileName)
                return DriveUploadOutcome.Success(fileId = "drive_${uploads.size}", folderId = "folder_1", rotatedOutCount = 0)
            }
        }

    private fun createGateway(
        dirName: String,
        treeUri: String,
    ): DirectoryBackedSafTreeGateway =
        DirectoryBackedSafTreeGateway(tempFolder.newFolder(dirName)).apply {
            grantPersistablePermission(treeUri)
        }

    @Test
    fun safRotateStaleArchives_prunesOlderThanMaxAgeDays_andAlwaysRetainsNewestArchive() {
        val treeUri = "content://tree/n955-saf-age"
        val gateway = createGateway("n955_saf_age", treeUri)
        val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
        val dayMs = BackupRetentionPolicy.MILLIS_PER_DAY
        val nowEpochMs = 100L * dayMs

        listOf(
            "sms-backup-old-40d.psmsbak" to (nowEpochMs - 40L * dayMs),
            "sms-backup-old-15d.psmsbak" to (nowEpochMs - 15L * dayMs),
            "sms-backup-fresh-2d.psmsbak" to (nowEpochMs - 2L * dayMs),
        ).forEach { (name, ts) ->
            gateway.openArchiveOutputStream(treeUri, name, ts).apply {
                outputStream.write(byteArrayOf(1, 2, 3))
                outputStream.close()
                complete()
            }
        }

        val policy7Days = BackupRetentionPolicy(mode = BackupRetentionMode.DAYS, maxAgeDays = 7)
        val rotated = storage.rotateStaleArchives(treeUri, policy7Days, nowEpochMs)
        assertEquals(2, rotated)
        assertEquals(listOf("sms-backup-fresh-2d.psmsbak"), gateway.listArchives(treeUri).map { it.name })

        // Even when the single remaining archive exceeds maxAgeDays, never delete it.
        val futureNow = nowEpochMs + 30L * dayMs
        val rotatedAllExpired = storage.rotateStaleArchives(treeUri, policy7Days, futureNow)
        assertEquals(0, rotatedAllExpired)
        assertEquals(1, gateway.listArchives(treeUri).size)
    }

    @Test
    fun safAgeRetention_preservesFailClosedSidecarBlobGc() =
        runBlocking {
            val treeUri = "content://tree/n955-saf-gc"
            val gateway = createGateway("n955_saf_gc", treeUri)
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val passphrase = "test-passphrase".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val dayMs = BackupRetentionPolicy.MILLIS_PER_DAY
            val nowEpochMs = 200L * dayMs

            val oldBlobSha = "a".repeat(64)
            val policy = BackupRetentionPolicy(mode = BackupRetentionMode.DAYS, maxAgeDays = 7)

            storage.writeStreamVerifyAndRotateSuspend(
                treeUri = treeUri,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = fastArgon2,
                keepLastN = 10,
                nowEpochMs = nowEpochMs - 20L * dayMs,
                retentionPolicy = policy,
            ) { out -> out.write("""{"type":"header","schemaVersion":2,"backupId":"b1","createdAtEpochMs":1}""".toByteArray()) }

            gateway.writeBlobStream(treeUri, oldBlobSha) { it.write("old-blob".toByteArray()) }

            val result =
                storage.writeStreamVerifyAndRotateSuspend(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = fastArgon2,
                    keepLastN = 10,
                    nowEpochMs = nowEpochMs,
                    retentionPolicy = policy,
                    newArchiveReferencedBlobShasProvider = { emptySet() },
                ) { out -> out.write("""{"type":"header","schemaVersion":2,"backupId":"b2","createdAtEpochMs":2}""".toByteArray()) }

            assertEquals(1, result.rotatedOutCount)
            assertEquals(1, result.retainedArchiveCount)
            assertEquals(1, result.prunedBlobCount)
            assertTrue(gateway.listBlobs(treeUri).isEmpty())
        }

    @Test
    fun orchestrator_skipsScheduledWhenUnchanged_butRunsOnManualAndDataChange() =
        runBlocking {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = ShadowNetworkCapabilities.newInstance()
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)

            val treeUri = "content://tree/n955-skip"
            val gateway = createGateway("n955_skip", treeUri)
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val messages =
                mutableListOf(
                    SmsMessageRecord(address = "+15550001", timestampEpochMs = 1_000L, body = "Msg 1", providerMessageId = 1L),
                )
            val repo = createRepo("n955_skip_prefs", { messages.toList() })
            repo.updateSafFolderConfig(
                SafFolderConfig(treeUri, "Backups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
            )
            repo.updateScheduleConfig(BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, skipScheduledIfUnchanged = true))
            repo.updateDriveSyncStatus(DriveSyncStatus(enabled = true))
            repo.updateDriveAccessToken("token-abc")
            val driveUploads = mutableListOf<String>()
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = storage,
                    driveSyncClient = createCountingDriveClient(driveUploads),
                    logger = PrivacySafeLogger(),
                    argon2Config = fastArgon2,
                    dispatcherProvider = immediateDispatchers,
                )

            // 1. Initial scheduled backup runs and persists watermark.
            val first = orchestrator.runBackupNow(10_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(first.skippedUnchanged)
            assertEquals(1, gateway.listArchives(treeUri).size)
            assertNotNull(repo.getLastBackupWatermark())

            // 2. Second scheduled backup with unchanged data skips archive write & Drive upload.
            val skipped = orchestrator.runBackupNow(20_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertTrue(skipped.skippedUnchanged)
            assertEquals(1, gateway.listArchives(treeUri).size)
            assertEquals(BackupRunOutcome.SKIPPED_UNCHANGED, repo.getBackupRunHistory().first().outcome)

            // 3. Manual backup always bypasses skip-unchanged and writes a fresh archive.
            val manual = orchestrator.runBackupNow(30_000L, trigger = BackupRunTrigger.MANUAL)
            assertFalse(manual.skippedUnchanged)
            assertEquals(2, gateway.listArchives(treeUri).size)

            // 4. Adding a new message changes watermark so scheduled backup runs again.
            messages.add(SmsMessageRecord(address = "+15550002", timestampEpochMs = 35_000L, body = "Msg 2", providerMessageId = 2L))
            val changed = orchestrator.runBackupNow(40_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(changed.skippedUnchanged)
            assertEquals(3, gateway.listArchives(treeUri).size)
        }

    @Test
    fun orchestrator_failsOpenWhenWatermarkFailsOrLatestArchiveMissing() =
        runBlocking {
            val treeUri = "content://tree/n955-failopen"
            val gateway = createGateway("n955_failopen", treeUri)
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            var shouldThrow = false
            val repo =
                createRepo(
                    prefsName = "n955_failopen_prefs",
                    messagesProvider = { listOf(SmsMessageRecord(address = "+1", timestampEpochMs = 1_000L, body = "Hi")) },
                    watermarkProvider =
                        BackupChangeWatermarkProvider { _, _ ->
                            if (shouldThrow) error("watermark query failed")
                            "stable-watermark"
                        },
                )
            repo.updateSafFolderConfig(
                SafFolderConfig(treeUri, "Backups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
            )
            repo.updateScheduleConfig(BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, skipScheduledIfUnchanged = true))
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = storage,
                    driveSyncClient = createCountingDriveClient(mutableListOf()),
                    logger = PrivacySafeLogger(),
                    argon2Config = fastArgon2,
                    dispatcherProvider = immediateDispatchers,
                )

            orchestrator.runBackupNow(10_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertEquals(1, gateway.listArchives(treeUri).size)

            // Fail-open when watermark provider throws.
            shouldThrow = true
            val afterError = orchestrator.runBackupNow(20_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(afterError.skippedUnchanged)
            assertEquals(2, gateway.listArchives(treeUri).size)

            // Fail-open when latest SAF archive is missing on disk.
            shouldThrow = false
            gateway.listArchives(treeUri).forEach { gateway.deleteArchive(treeUri, it.uriString) }
            assertTrue(gateway.listArchives(treeUri).isEmpty())
            val afterMissing = orchestrator.runBackupNow(30_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(afterMissing.skippedUnchanged)
            assertEquals(1, gateway.listArchives(treeUri).size)
        }

    @Test
    fun scheduledBackupWorker_returnsSuccessWhenSkippedUnchanged() =
        runBlocking {
            val treeUri = "content://tree/n955-worker"
            val gateway = createGateway("n955_worker", treeUri)
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val repo =
                createRepo(
                    prefsName = "n955_worker_prefs",
                    messagesProvider = { listOf(SmsMessageRecord(address = "+1", timestampEpochMs = 1_000L, body = "Hi")) },
                    watermarkProvider = BackupChangeWatermarkProvider { _, _ -> "same-wm" },
                )
            repo.updateSafFolderConfig(
                SafFolderConfig(treeUri, "Backups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
            )
            repo.updateScheduleConfig(BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, skipScheduledIfUnchanged = true))
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = storage,
                    driveSyncClient = createCountingDriveClient(mutableListOf()),
                    logger = PrivacySafeLogger(),
                    argon2Config = fastArgon2,
                    dispatcherProvider = immediateDispatchers,
                )
            orchestrator.runBackupNow(10_000L, trigger = BackupRunTrigger.MANUAL)

            val worker =
                TestListenableWorkerBuilder<ScheduledBackupWorker>(context)
                    .setWorkerFactory(BackupWorkerFactory(orchestrator, clockEpochMs = { 20_000L }))
                    .build()

            val result = worker.doWork()
            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(BackupRunOutcome.SKIPPED_UNCHANGED, repo.getBackupRunHistory().first().outcome)
        }

    @Test
    fun evaluateOverdueScheduleAlert_treatsRecentSkippedUnchangedRunAsUpToDate() {
        val dayMs = BackupRetentionPolicy.MILLIS_PER_DAY
        val safFolder =
            SafFolderConfig(
                treeUri = "content://tree/n955-alert",
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
                lastVerifiedEpochMs = 10L * dayMs,
            )
        val schedule = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, skipScheduledIfUnchanged = true)
        val nowEpochMs = 13L * dayMs

        val recentSkipped =
            listOf(
                BackupRunHistoryEntry(
                    timestampEpochMs = nowEpochMs - (dayMs / 2L),
                    trigger = BackupRunTrigger.SCHEDULED,
                    destination = BackupRunDestination.SAF,
                    outcome = BackupRunOutcome.SKIPPED_UNCHANGED,
                ),
            )
        assertNull(evaluateOverdueScheduleAlert(safFolder, schedule, nowEpochMs, recentRuns = recentSkipped))
        assertNull(evaluateStaleBackupAlert(safFolder, schedule, recentSkipped, nowEpochMs))

        // Still alerts when skipped run itself is older than the scheduled interval.
        val staleSkipped =
            listOf(
                BackupRunHistoryEntry(
                    timestampEpochMs = nowEpochMs - (2L * dayMs),
                    trigger = BackupRunTrigger.SCHEDULED,
                    destination = BackupRunDestination.SAF,
                    outcome = BackupRunOutcome.SKIPPED_UNCHANGED,
                ),
            )
        assertNotNull(evaluateOverdueScheduleAlert(safFolder, schedule, nowEpochMs, recentRuns = staleSkipped))
    }

    @Test
    fun sharedPrefsScheduleHelpers_persistRetentionPolicyAndSkipFlag() {
        SharedPrefsBackupConfigRepository.persistRetentionPolicy(context, BackupRetentionMode.DAYS, 30)
        SharedPrefsBackupConfigRepository.persistSkipScheduledIfUnchanged(context, true)
        val repo =
            SharedPrefsBackupConfigRepository(
                context = context,
                registerErasureHook = false,
            )
        val schedule = repo.getScheduleConfig()
        assertEquals(BackupRetentionMode.DAYS, schedule.retentionMode)
        assertEquals(30, schedule.maxAgeDays)
        assertTrue(schedule.skipScheduledIfUnchanged)
    }

    @Test
    fun daysRetention_allExistingArchivesExpired_skipsPreScanDecryptsAndPrunesOrphanedBlobs() =
        runBlocking {
            val dayMs = BackupRetentionPolicy.MILLIS_PER_DAY
            val nowEpochMs = 200L * dayMs
            var includeAttachment = true
            val h =
                createCountingBackupHarness(
                    safRoot = tempFolder.newFolder("n955_all_expired"),
                    passphraseText = "all-expired-passphrase!",
                    keepLastN = 10,
                    argon2Config = fastArgon2,
                ) { now ->
                    if (includeAttachment) mmsGenerationSource(now, 1) else smsOnlySource(now)
                }

            h.repo.updateScheduleConfig(
                BackupScheduleConfig(retentionMode = BackupRetentionMode.DAYS, maxAgeDays = 365, wifiOnlyForDriveMirror = true),
            )
            val expiredUris =
                listOf(30L, 20L).map { daysAgo ->
                    h.orchestrator
                        .runBackupNow(nowEpochMs - daysAgo * dayMs)
                        .safResult.writtenEntry.uriString
                }
            assertEquals(1, h.safStorage.listBlobs(h.treeUri).size)

            includeAttachment = false
            h.repo.updateScheduleConfig(
                BackupScheduleConfig(retentionMode = BackupRetentionMode.DAYS, maxAgeDays = 7, wifiOnlyForDriveMirror = true),
            )
            h.countingGateway.resetCounts()

            val report = h.orchestrator.runBackupNow(nowEpochMs)

            expiredUris.forEach { uri ->
                assertEquals("Expired archive $uri must not be opened", 0, h.countingGateway.archiveOpensFor(uri))
            }
            assertEquals(1, h.countingGateway.archiveOpensFor(report.safResult.writtenEntry.uriString))
            assertEquals(2, report.safResult.rotatedOutCount)
            assertEquals(1, report.safResult.retainedArchiveCount)
            assertEquals(1, report.safResult.prunedBlobCount)
            assertTrue(h.safStorage.listBlobs(h.treeUri).isEmpty())
        }

    @Test
    fun daysRetention_10RetainedAnd5ExpiredArchives_skipsExpiredAndExitsPreScanEarly() =
        runBlocking {
            val dayMs = BackupRetentionPolicy.MILLIS_PER_DAY
            val nowEpochMs = 100L * dayMs
            val shared = listOf("shared.jpg" to "shared-attachment-payload")
            val h =
                createCountingBackupHarness(
                    safRoot = tempFolder.newFolder("n955_days_prescan_early_exit"),
                    passphraseText = "days-prescan-passphrase!",
                    keepLastN = 10,
                    argon2Config = fastArgon2,
                ) { now -> daysRetentionMmsSource(now, shared) }

            h.repo.updateScheduleConfig(BackupScheduleConfig(retentionMode = BackupRetentionMode.DAYS, maxAgeDays = 365))
            val expiredUris =
                (20 downTo 16).map { d ->
                    h.orchestrator
                        .runBackupNow(nowEpochMs - d * dayMs)
                        .safResult.writtenEntry.uriString
                }
            val retainedUris =
                (10 downTo 1).map { d ->
                    h.orchestrator
                        .runBackupNow(nowEpochMs - d * dayMs)
                        .safResult.writtenEntry.uriString
                }

            h.repo.updateScheduleConfig(BackupScheduleConfig(retentionMode = BackupRetentionMode.DAYS, maxAgeDays = 15))
            h.argon2Calls.set(0)
            h.countingGateway.resetCounts()

            val report = h.orchestrator.runBackupNow(nowEpochMs)
            expiredUris.forEach { uri ->
                assertEquals("Expired archive $uri must not be opened", 0, h.countingGateway.archiveOpensFor(uri))
            }
            retainedUris.forEach { uri -> assertTrue("Retained archive $uri opened >1 time", h.countingGateway.archiveOpensFor(uri) <= 1) }
            assertEquals(1, retainedUris.sumOf { h.countingGateway.archiveOpensFor(it) })
            assertEquals(1, h.countingGateway.archiveOpensFor(report.safResult.writtenEntry.uriString))
            assertEquals(1, h.argon2Calls.get())
            assertEquals(5, report.safResult.rotatedOutCount)
            assertEquals(11, report.safResult.retainedArchiveCount)
            assertEquals(1, report.existingBlobsSkipped)
            assertEquals(0, report.newBlobsEncrypted)
        }

    @Test
    fun daysRetention_afterDeletingMmsAttachment_lazilyAuthenticatesAndPrunesOrphanedBlob() =
        runBlocking {
            val dayMs = BackupRetentionPolicy.MILLIS_PER_DAY
            val nowEpochMs = 100L * dayMs
            var attachments = listOf("orphan.jpg" to "orphan-payload", "kept.jpg" to "kept-payload")
            val h =
                createCountingBackupHarness(
                    safRoot = tempFolder.newFolder("n955_days_lazy_gc"),
                    passphraseText = "days-lazy-gc-passphrase!",
                    keepLastN = 10,
                    argon2Config = fastArgon2,
                ) { now -> daysRetentionMmsSource(now, attachments) }

            h.repo.updateScheduleConfig(BackupScheduleConfig(retentionMode = BackupRetentionMode.DAYS, maxAgeDays = 365))
            val expiredUris =
                listOf(25L, 20L).map { d ->
                    h.orchestrator
                        .runBackupNow(nowEpochMs - d * dayMs)
                        .safResult.writtenEntry.uriString
                }
            attachments = listOf("older_kept.jpg" to "older-kept-payload", "kept.jpg" to "kept-payload")
            val olderRetainedUris =
                listOf(10L, 5L).map { d ->
                    h.orchestrator
                        .runBackupNow(nowEpochMs - d * dayMs)
                        .safResult.writtenEntry.uriString
                }
            attachments = listOf("kept.jpg" to "kept-payload")
            val retainedUris =
                olderRetainedUris +
                    h.orchestrator
                        .runBackupNow(nowEpochMs - dayMs)
                        .safResult.writtenEntry.uriString

            h.repo.updateScheduleConfig(BackupScheduleConfig(retentionMode = BackupRetentionMode.DAYS, maxAgeDays = 15))
            h.argon2Calls.set(0)
            h.countingGateway.resetCounts()

            val report = h.orchestrator.runBackupNow(nowEpochMs)
            expiredUris.forEach { uri ->
                assertEquals("Expired archive $uri must not be opened", 0, h.countingGateway.archiveOpensFor(uri))
            }
            retainedUris.forEach { uri -> assertEquals("Retained archive $uri must open once", 1, h.countingGateway.archiveOpensFor(uri)) }
            assertEquals(1, h.countingGateway.archiveOpensFor(report.safResult.writtenEntry.uriString))
            assertEquals(2, report.safResult.rotatedOutCount)
            assertEquals(1, report.safResult.prunedBlobCount)
            assertEquals(2, h.safStorage.listBlobs(h.treeUri).size)
        }

    @Test
    fun daysRetention_corruptedNonExpiredArchive_abortsGcFailClosedAfterEarlyPreScanExit() =
        runBlocking {
            val dayMs = BackupRetentionPolicy.MILLIS_PER_DAY
            val nowEpochMs = 100L * dayMs
            val safRoot = tempFolder.newFolder("n955_days_corrupt_fail_closed")
            var attachments = listOf("keep.jpg" to "keep-payload", "deleted.jpg" to "deleted-payload")
            val h =
                createCountingBackupHarness(
                    safRoot = safRoot,
                    passphraseText = "days-corrupt-passphrase!",
                    keepLastN = 10,
                    argon2Config = fastArgon2,
                ) { now -> daysRetentionMmsSource(now, attachments) }

            h.repo.updateScheduleConfig(BackupScheduleConfig(retentionMode = BackupRetentionMode.DAYS, maxAgeDays = 15))
            val olderEntry =
                h.orchestrator
                    .runBackupNow(nowEpochMs - 5L * dayMs)
                    .safResult.writtenEntry
            val newestEntry =
                h.orchestrator
                    .runBackupNow(nowEpochMs - dayMs)
                    .safResult.writtenEntry

            // Corrupt older archive; pre-scan resolves both blobs from newestEntry and exits early before reaching olderEntry.
            File(safRoot, olderEntry.name).writeBytes("corrupted-non-expired-archive".encodeToByteArray())
            attachments = listOf("keep.jpg" to "keep-payload")
            h.countingGateway.resetCounts()

            val report = h.orchestrator.runBackupNow(nowEpochMs)
            assertEquals(0, report.safResult.prunedBlobCount)
            assertEquals(2, h.safStorage.listBlobs(h.treeUri).size)
            assertEquals(1, h.countingGateway.archiveOpensFor(newestEntry.uriString))
            assertTrue(h.countingGateway.archiveOpensFor(olderEntry.uriString) >= 1)
        }
}

private fun daysRetentionMmsSource(
    nowMs: Long,
    attachments: List<Pair<String, String>>,
): StreamingBackupDataSource =
    object : StreamingBackupDataSource {
        override val createdAtEpochMs: Long = nowMs

        override fun smsMessages(): Flow<SmsMessageRecord> =
            flowOf(SmsMessageRecord(address = "+15550007777", timestampEpochMs = nowMs, body = "MMS backup at $nowMs", isIncoming = true))

        override fun mmsMessages(): Flow<MmsMessageBackupSource> =
            if (attachments.isEmpty()) {
                flowOf()
            } else {
                flowOf(
                    MmsMessageBackupSource(
                        timestampEpochMs = nowMs,
                        messageBox = 1,
                        messageId = "mms-$nowMs",
                        subject = "Attachments",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+15550007777")),
                        parts =
                            attachments.mapIndexed { idx, (fileName, payload) ->
                                MmsPartBackupSource(
                                    seq = idx,
                                    contentType = "image/jpeg",
                                    fileName = fileName,
                                    openBinaryStream = { ByteArrayInputStream(payload.encodeToByteArray()) },
                                )
                            },
                    ),
                )
            }
    }
