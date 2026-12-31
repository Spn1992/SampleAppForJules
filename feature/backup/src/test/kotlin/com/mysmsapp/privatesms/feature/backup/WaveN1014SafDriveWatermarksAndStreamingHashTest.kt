package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupRetentionPolicy
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingBackupSourceProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.net.URI
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
class WaveN1014SafDriveWatermarksAndStreamingHashTest {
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
        setNetworkCapabilities(hasInternet = true, isUnmetered = true)
    }

    @Test
    fun offlineScheduledRun_catchesUpDriveOnlyWithoutDuplicatingOrEvictingLocalSafArchives() =
        runBlocking {
            val treeUri = "content://tree/n1014-catchup"
            val safDir = tempFolder.newFolder("n1014_catchup")
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val state = MutableWatermarkDatasetState()
            state.mmsMessages.add(sampleMmsWithBlob(1_000L, "photo-v1"))
            val repo = createStreamingRepo("n1014_catchup_prefs", state)
            configureSafAndDrive(repo, treeUri, BackupRetentionMode.COUNT, keepLastN = 2, maxAgeDays = 30)
            val driveClient = RecordingDriveClient()
            val orchestrator = createOrchestrator(repo, storage, driveClient)

            // Seed an older retained archive so retention eviction would trigger if a duplicate local archive were written.
            val dayMs = BackupRetentionPolicy.MILLIS_PER_DAY
            val nowMs = 100L * dayMs
            state.smsMessages.add(SmsMessageRecord("+15550001", nowMs - 20L * dayMs, "Seed"))
            orchestrator.runBackupNow(nowMs - 20L * dayMs, trigger = BackupRunTrigger.MANUAL)
            assertEquals(1, gateway.listArchives(treeUri).size)

            // Offline scheduled backup writes local SAF archive, persists SAF watermark, leaves Drive watermark stale.
            setNetworkCapabilities(hasInternet = false, isUnmetered = false)
            state.smsMessages.add(SmsMessageRecord("+15550002", nowMs - dayMs, "Offline msg"))
            state.mmsMessages.add(sampleMmsWithBlob(nowMs - dayMs, "photo-offline-v2"))
            val offlineRun = orchestrator.runBackupNow(nowMs - dayMs, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(offlineRun.skippedUnchanged)
            assertFalse(offlineRun.driveMirrored)
            assertEquals(DriveOAuthErrorType.NETWORK_UNAVAILABLE, offlineRun.driveError)
            assertEquals(2, gateway.listArchives(treeUri).size)
            assertNotNull(repo.getLastSafBackupWatermark())
            assertNotEquals(repo.getLastSafBackupWatermark(), repo.getLastDriveBackupWatermark())
            val latestLocalName = offlineRun.safResult.writtenEntry.name

            // Switch to DAYS retention (7 days) so the 20d-old archive would be evicted if a full export ran.
            repo.updateScheduleConfig(
                BackupScheduleConfig(
                    frequency = ScheduleFrequency.DAILY,
                    skipScheduledIfUnchanged = true,
                    wifiOnlyForDriveMirror = true,
                    retentionMode = BackupRetentionMode.DAYS,
                    maxAgeDays = 7,
                ),
            )

            // Metered cellular with wifiOnlyForDriveMirror=true still defers Drive without writing a duplicate local archive.
            setNetworkCapabilities(hasInternet = true, isUnmetered = false)
            val meteredRun = orchestrator.runBackupNow(nowMs, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(meteredRun.skippedUnchanged)
            assertFalse(meteredRun.driveMirrored)
            assertEquals(DriveOAuthErrorType.NETWORK_UNAVAILABLE, meteredRun.driveError)
            assertEquals(2, gateway.listArchives(treeUri).size)

            // Back on unmetered Wi-Fi: Drive-only catch-up uploads existing local archive + missing blob without duplicating/evicting.
            setNetworkCapabilities(hasInternet = true, isUnmetered = true)
            driveClient.uploadedArchives.clear()
            driveClient.uploadedBlobs.clear()
            val catchUpRun = orchestrator.runBackupNow(nowMs + 1_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(catchUpRun.skippedUnchanged)
            assertTrue(catchUpRun.driveMirrored)
            assertEquals(0, catchUpRun.safResult.rotatedOutCount)
            assertEquals(2, gateway.listArchives(treeUri).size)
            assertEquals(listOf(latestLocalName), driveClient.uploadedArchives)
            assertEquals(1, driveClient.uploadedBlobs.size)
            assertEquals(repo.getLastSafBackupWatermark(), repo.getLastDriveBackupWatermark())
            assertEquals(DriveOAuthErrorType.NONE, repo.getDriveSyncStatus().lastErrorType)

            // Next scheduled run with unchanged data skips cleanly.
            val skippedRun = orchestrator.runBackupNow(nowMs + 2_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertTrue(skippedRun.skippedUnchanged)
            assertEquals(BackupRunOutcome.SKIPPED_UNCHANGED, repo.getBackupRunHistory().first().outcome)
        }

    @Test
    fun driveCatchUpDeferredOffline_doesNotOpenSafBlobIndex() =
        runBlocking {
            val treeUri = "content://tree/n1014-lazy-blob-index"
            val safDir = tempFolder.newFolder("n1014_lazy_blob_index")
            val delegate = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            var openBlobIndexCalls = 0
            val trackingGateway =
                object : SafTreeGateway by delegate {
                    override fun openBlobIndex(treeUri: String): SafBlobIndex {
                        openBlobIndexCalls++
                        return delegate.openBlobIndex(treeUri)
                    }
                }
            val storage = SafBackupStorage(gateway = trackingGateway, logger = PrivacySafeLogger())
            val state = MutableWatermarkDatasetState()
            state.smsMessages.add(SmsMessageRecord("+15550009", 1_000L, "Offline catchup test"))
            val repo = createStreamingRepo("n1014_lazy_blob_index_prefs", state)
            configureSafAndDrive(repo, treeUri, BackupRetentionMode.COUNT, keepLastN = 5, maxAgeDays = 30)
            val driveClient = RecordingDriveClient()
            val orchestrator = createOrchestrator(repo, storage, driveClient)

            // Offline scheduled run writes local SAF archive and leaves Drive watermark unset.
            setNetworkCapabilities(hasInternet = false, isUnmetered = false)
            val offlineRun = orchestrator.runBackupNow(10_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(offlineRun.driveMirrored)
            assertEquals(DriveOAuthErrorType.NETWORK_UNAVAILABLE, offlineRun.driveError)

            // Deferred catch-up run while still offline must not eagerly open SafBlobIndex.
            openBlobIndexCalls = 0
            val deferredCatchUp = orchestrator.runBackupNow(20_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(deferredCatchUp.skippedUnchanged)
            assertFalse(deferredCatchUp.driveMirrored)
            assertEquals(DriveOAuthErrorType.NETWORK_UNAVAILABLE, deferredCatchUp.driveError)
            assertEquals(0, openBlobIndexCalls)

            // Unmetered catch-up opens SafBlobIndex once and mirrors to Drive.
            setNetworkCapabilities(hasInternet = true, isUnmetered = true)
            val onlineCatchUp = orchestrator.runBackupNow(30_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertTrue(onlineCatchUp.driveMirrored)
            assertEquals(1, openBlobIndexCalls)
        }

    @Test
    fun driveCatchUp_fallsBackToFullExportWhenLatestLocalArchiveIsCorruptedOrMissing() =
        runBlocking {
            val treeUri = "content://tree/n1014-fallback"
            val safDir = tempFolder.newFolder("n1014_fallback")
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val state = MutableWatermarkDatasetState()
            state.smsMessages.add(SmsMessageRecord("+15550003", 1_000L, "Hello"))
            val repo = createStreamingRepo("n1014_fallback_prefs", state)
            configureSafAndDrive(repo, treeUri, BackupRetentionMode.COUNT, keepLastN = 5, maxAgeDays = 30)
            val driveClient = RecordingDriveClient(failArchiveUpload = true)
            val orchestrator = createOrchestrator(repo, storage, driveClient)

            // Run 1: SAF succeeds, Drive fails OAuth -> SAF watermark persisted, Drive watermark null.
            val failedDrive = orchestrator.runBackupNow(10_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(failedDrive.driveMirrored)
            assertEquals(DriveOAuthErrorType.INVALID_GRANT, failedDrive.driveError)
            assertNull(repo.getLastDriveBackupWatermark())
            val originalArchive = failedDrive.safResult.writtenEntry

            // Corrupt the latest local SAF archive before Drive catch-up retries.
            File(URI(originalArchive.uriString)).writeBytes("corrupted-archive-bytes".toByteArray(Charsets.UTF_8))
            driveClient.failArchiveUpload = false
            driveClient.uploadedArchives.clear()

            val recovered = orchestrator.runBackupNow(20_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse(recovered.skippedUnchanged)
            assertTrue(recovered.driveMirrored)
            assertNotEquals(originalArchive.name, recovered.safResult.writtenEntry.name)
            assertEquals(2, gateway.listArchives(treeUri).size)
            assertEquals(listOf(recovered.safResult.writtenEntry.name), driveClient.uploadedArchives)
            assertEquals(repo.getLastSafBackupWatermark(), repo.getLastDriveBackupWatermark())
        }

    @Test
    fun manualBackup_bypassesSkipUnchangedAndRefreshesBothSafAndDriveWatermarks() =
        runBlocking {
            val treeUri = "content://tree/n1014-manual"
            val safDir = tempFolder.newFolder("n1014_manual")
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val state = MutableWatermarkDatasetState()
            state.smsMessages.add(SmsMessageRecord("+15550004", 1_000L, "Manual"))
            val repo = createStreamingRepo("n1014_manual_prefs", state)
            configureSafAndDrive(repo, treeUri, BackupRetentionMode.COUNT, keepLastN = 5, maxAgeDays = 30)
            val driveClient = RecordingDriveClient()
            val orchestrator = createOrchestrator(repo, storage, driveClient)

            val first = orchestrator.runBackupNow(10_000L, trigger = BackupRunTrigger.MANUAL)
            assertFalse(first.skippedUnchanged)
            assertTrue(first.driveMirrored)
            val wm1 = repo.getLastSafBackupWatermark()
            assertNotNull(wm1)
            assertEquals(wm1, repo.getLastDriveBackupWatermark())

            val second = orchestrator.runBackupNow(20_000L, trigger = BackupRunTrigger.MANUAL)
            assertFalse(second.skippedUnchanged)
            assertTrue(second.driveMirrored)
            assertEquals(2, gateway.listArchives(treeUri).size)
            assertEquals(wm1, repo.getLastSafBackupWatermark())
            assertEquals(wm1, repo.getLastDriveBackupWatermark())
        }

    @Test
    fun streamingWatermark_detectsInPlaceEditsWithoutChangingRowCountsOrMaxTimestamps() =
        runBlocking {
            val state = MutableWatermarkDatasetState()
            state.smsMessages.add(SmsMessageRecord("+15550001", 1_000L, "Original body", providerMessageId = 1L))
            state.senderRules.add(SenderRuleRecord("BANK", "Finance", updatedAtEpochMs = 5_000L))
            state.financeTransactions.add(
                FinanceTransactionRecord(
                    id = "tx-1",
                    institution = "HDFC",
                    isCredit = false,
                    amountMinorUnits = 10_000L,
                    maskedAccountLast4 = "1234",
                    timestampEpochMs = 6_000L,
                    sourceMessageFingerprint = "fp-1",
                    merchantOrPayee = "Coffee",
                ),
            )
            val repo = createStreamingRepo("n1014_inplace_prefs", state)
            val selection = BackupContentSelection()
            val baseline = requireNotNull(repo.computePreExportChangeWatermark(10_000L, selection))

            // In-place SMS body edit with identical count and timestamp.
            state.smsMessages[0] = state.smsMessages[0].copy(body = "Edited body")
            val afterSmsEdit = requireNotNull(repo.computePreExportChangeWatermark(10_000L, selection))
            assertNotEquals("SMS in-place edit must change watermark", baseline, afterSmsEdit)

            // In-place sender rule targetCategory edit with identical count and updatedAtEpochMs.
            state.senderRules[0] = state.senderRules[0].copy(targetCategory = "Personal")
            val afterRuleEdit = requireNotNull(repo.computePreExportChangeWatermark(10_000L, selection))
            assertNotEquals("SenderRule in-place edit must change watermark", afterSmsEdit, afterRuleEdit)

            // In-place finance transaction amount edit with identical count and timestampEpochMs.
            state.financeTransactions[0] = state.financeTransactions[0].copy(amountMinorUnits = 25_000L)
            val afterFinanceEdit = requireNotNull(repo.computePreExportChangeWatermark(10_000L, selection))
            assertNotEquals("FinanceTransaction in-place edit must change watermark", afterRuleEdit, afterFinanceEdit)
        }

    @Test
    fun streamingWatermark_detectsEveryVaultTrashRulesMetadataAndScheduledSmsDataset() =
        runBlocking {
            val state = MutableWatermarkDatasetState()
            val repo = createStreamingRepo("n1014_datasets_core_prefs", state)
            val selection = BackupContentSelection()

            val mutations =
                WatermarkDatasetMutations.rulesAndMetadataMutations(state) +
                    WatermarkDatasetMutations.scheduledAndReminderMutations(state) +
                    WatermarkDatasetMutations.vaultMutations(state)

            var previous = requireNotNull(repo.computePreExportChangeWatermark(10_000L, selection))
            for ((label, mutate) in mutations) {
                mutate()
                val next = requireNotNull(repo.computePreExportChangeWatermark(10_000L, selection))
                assertNotEquals("Dataset mutation '$label' must change watermark", previous, next)
                previous = next
            }
        }

    @Test
    fun streamingWatermark_detectsEveryPassbookSubTableAndRespectsContentSelection() =
        runBlocking {
            val state = MutableWatermarkDatasetState()
            val repo = createStreamingRepo("n1014_datasets_passbook_prefs", state)
            val fullSelection = BackupContentSelection()
            val noFinanceSelection = BackupContentSelection(includeFinance = false, includeRules = false, includeReminders = false)
            val noFinanceBefore = requireNotNull(repo.computePreExportChangeWatermark(10_000L, noFinanceSelection))

            val passbookMutations =
                WatermarkDatasetMutations.passbookCoreMutations(state) +
                    WatermarkDatasetMutations.passbookRecurringMutations(state) +
                    WatermarkDatasetMutations.passbookGoalsMutations(state) +
                    WatermarkDatasetMutations.passbookIouAndNetWorthMutations(state) +
                    WatermarkDatasetMutations.passbookCsvMutations(state) +
                    WatermarkDatasetMutations.passbookReceiptAndReminderMutations(state)

            var previous = requireNotNull(repo.computePreExportChangeWatermark(10_000L, fullSelection))
            for ((label, mutate) in passbookMutations) {
                mutate()
                val next = requireNotNull(repo.computePreExportChangeWatermark(10_000L, fullSelection))
                assertNotEquals("Passbook mutation '$label' must change watermark", previous, next)
                previous = next
            }

            // When includeFinance = false, Passbook mutations must not change the watermark.
            val noFinanceAfter = requireNotNull(repo.computePreExportChangeWatermark(10_000L, noFinanceSelection))
            assertEquals(noFinanceBefore, noFinanceAfter)
        }

    private fun createStreamingRepo(
        prefsName: String,
        state: MutableWatermarkDatasetState,
    ): SharedPrefsBackupConfigRepository {
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credDir = File(context.noBackupFilesDir, "${prefsName}_creds").apply { mkdirs() }
        val credStore = KeystoreBackupCredentialStore(noBackupDir = credDir, wrappingKeyProvider = { aesKey })
        return SharedPrefsBackupConfigRepository(
            context = context,
            prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE),
            credentialStore = credStore,
            payloadProvider = BackupPayloadProvider { now -> BackupPayload(createdAtEpochMs = now, messages = state.smsMessages.toList()) },
            streamingSourceProvider = StreamingBackupSourceProvider { now -> state.asStreamingSource(now) },
            registerErasureHook = false,
        )
    }

    private fun configureSafAndDrive(
        repo: SharedPrefsBackupConfigRepository,
        treeUri: String,
        retentionMode: BackupRetentionMode,
        keepLastN: Int,
        maxAgeDays: Int,
    ) {
        repo.updateSafFolderConfig(
            SafFolderConfig(treeUri, "Backups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
        )
        repo.updateScheduleConfig(
            BackupScheduleConfig(
                frequency = ScheduleFrequency.DAILY,
                skipScheduledIfUnchanged = true,
                wifiOnlyForDriveMirror = true,
                retentionMode = retentionMode,
                keepLastN = keepLastN,
                maxAgeDays = maxAgeDays,
            ),
        )
        repo.updateDriveSyncStatus(DriveSyncStatus(enabled = true))
        repo.updateDriveAccessToken("token-n1014")
    }

    private fun createOrchestrator(
        repo: SharedPrefsBackupConfigRepository,
        storage: SafBackupStorage,
        driveClient: DriveSyncClient,
    ): BackupOrchestrator =
        BackupOrchestrator(
            configRepository = repo,
            safStorage = storage,
            driveSyncClient = driveClient,
            logger = PrivacySafeLogger(),
            argon2Config = fastArgon2,
            dispatcherProvider = immediateDispatchers,
        )

    private fun setNetworkCapabilities(
        hasInternet: Boolean,
        isUnmetered: Boolean,
    ) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        val shadowCaps = shadowOf(caps)
        if (hasInternet) shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (isUnmetered) shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }
}

private fun sampleMmsWithBlob(
    timestampMs: Long,
    payload: String,
): MmsMessageBackupSource =
    MmsMessageBackupSource(
        timestampEpochMs = timestampMs,
        messageBox = 1,
        messageId = "mms-$timestampMs",
        subject = "Photo",
        addresses = listOf(MmsAddressRecord(type = 137, address = "+15550009")),
        parts =
            listOf(
                MmsPartBackupSource(
                    seq = 0,
                    contentType = "image/jpeg",
                    fileName = "pic.jpg",
                    openBinaryStream = { ByteArrayInputStream(payload.toByteArray(Charsets.UTF_8)) },
                ),
            ),
    )

private class RecordingDriveClient(
    var failArchiveUpload: Boolean = false,
) : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = true
    val uploadedArchives = mutableListOf<String>()
    val uploadedBlobs = mutableListOf<String>()
    private val remoteBlobs = linkedSetOf<String>()

    override suspend fun listRemoteBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): Set<String> = remoteBlobs.toSet()

    override suspend fun uploadEncryptedBlobStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
        encryptedSizeBytes: Long,
        openBlobStream: () -> InputStream,
    ): DriveUploadOutcome {
        openBlobStream().use { check(it.readBytes().isNotEmpty()) }
        uploadedBlobs.add(sha256Hex)
        remoteBlobs.add(sha256Hex.lowercase())
        return DriveUploadOutcome.Success(fileId = "blob_$sha256Hex", folderId = "folder_1", rotatedOutCount = 0)
    }

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome {
        if (failArchiveUpload) {
            return DriveUploadOutcome.Failure(errorType = DriveOAuthErrorType.INVALID_GRANT, diagnosticCode = "auth_failed")
        }
        openArchiveStream().use { check(it.readBytes().isNotEmpty()) }
        uploadedArchives.add(fileName)
        return DriveUploadOutcome.Success(fileId = "archive_${uploadedArchives.size}", folderId = "folder_1", rotatedOutCount = 0)
    }
}

private object WatermarkDatasetMutations {
    fun rulesAndMetadataMutations(state: MutableWatermarkDatasetState): List<Pair<String, () -> Unit>> =
        listOf(
            "blockRules" to { state.blockRules.add(BlockRuleBackupRecord("b1", "EXACT", "+1", "+1", 1L, 1L)) },
            "keywordSortingRules" to
                {
                    state.keywordSortingRules.add(
                        KeywordSortingRuleBackupRecord("k1", "otp", "OTP", null, "CONTAINS", true, 1, 1L, 1L),
                    )
                },
            "customFolders" to { state.customFolders.add(CustomFolderBackupRecord("f1", "Work", "work", 1L, 1L)) },
            "trustedSenders" to { state.trustedSenders.add(TrustedSenderBackupRecord("t1", "Bank", "bank", null, 1L, 1L)) },
            "trai1909Reports" to
                {
                    state.trai1909Reports.add(
                        Trai1909ReportBackupRecord(
                            "r1",
                            "+91",
                            "+91",
                            "spam",
                            "payload",
                            "SENT",
                            createdAtEpochMillis = 1L,
                            updatedAtEpochMillis = 1L,
                        ),
                    )
                },
            "starredMessages" to { state.starredMessages.add(StarredMessageBackupRecord("sms:1", 1L)) },
            "pinnedMessages" to { state.pinnedMessages.add(PinnedMessageBackupRecord(1L, "sms:1", "hi", 1L, 1L)) },
            "singleMessageOverrides" to
                { state.singleMessageOverrides.add(SingleMessageOverrideBackupRecord("sms:1", "Personal", null, 1L)) },
            "conversationNotificationPreferences" to
                {
                    state.notificationPrefs.add(
                        ConversationNotificationPreferenceBackupRecord(
                            "thread:1",
                            isMuted = true,
                            updatedAtEpochMillis = 1L,
                        ),
                    )
                },
            "threadAutoDeleteTimers" to { state.autoDeleteTimers.add(ThreadAutoDeleteTimerBackupRecord("thread:1", 30, 1L)) },
        )

    fun scheduledAndReminderMutations(state: MutableWatermarkDatasetState): List<Pair<String, () -> Unit>> =
        listOf(
            "pendingScheduledSms" to
                {
                    state.pendingScheduledSms.add(
                        PendingScheduledSmsBackupRecord(
                            "u1",
                            1L,
                            "+1",
                            "Bob",
                            "Later",
                            scheduledForEpochMillis = 99_000L,
                            createdAtEpochMillis = 1L,
                            updatedAtEpochMillis = 1L,
                        ),
                    )
                },
            "savedOfferBookmarks" to
                {
                    state.savedOfferBookmarks.add(
                        SavedOfferBookmarkBackupRecord(
                            "o1",
                            "sms:1",
                            "Shop",
                            "shop",
                            "Shop",
                            null,
                            "10% off",
                            null,
                            0.9f,
                            "ACTIVE",
                            "body",
                            1L,
                            1L,
                            1L,
                        ),
                    )
                },
            "reminders" to { state.reminders.add(ReminderRecord("rem1", "Pay bill", 5_000L)) },
        )

    fun vaultMutations(state: MutableWatermarkDatasetState): List<Pair<String, () -> Unit>> =
        listOf(
            "vaultTrashSms" to
                {
                    state.vaultTrashSms.add(
                        VaultTrashSmsRecord(
                            originalMessageMetaId = 1L,
                            threadId = 1L,
                            address = "+1",
                            storageState = "VAULT_OWNED",
                            timestampMillis = 1L,
                            createdAtMillis = 1L,
                            updatedAtMillis = 1L,
                            body = "Secret",
                        ),
                    )
                },
            "vaultTrashMms" to
                {
                    state.vaultTrashMms.add(
                        VaultTrashMmsBackupSource(
                            originalMessageMetaId = 2L,
                            threadId = 1L,
                            address = "+1",
                            storageState = "TRASH_OWNED",
                            timestampMillis = 2L,
                            createdAtMillis = 2L,
                            updatedAtMillis = 2L,
                            pdu = ArchivedMmsPduRecord(),
                        ),
                    )
                },
            "vaultedThreads" to
                {
                    state.vaultedThreads.add(
                        VaultedThreadRecord(threadId = 1L, normalizedAddressKey = "+1", lockedAtMillis = 1L),
                    )
                },
            "suppressionTombstones" to
                {
                    state.suppressionTombstones.add(
                        SuppressionTombstoneRecord(
                            originalMessageMetaId = 1L,
                            protocol = "SMS",
                            suppressedProviderId = 10L,
                            suppressedProviderUri = "content://sms/10",
                            envelopeFingerprint = "fp",
                            ownershipState = "VAULT_OWNED",
                            createdAtMillis = 1L,
                        ),
                    )
                },
        )

    fun passbookCoreMutations(state: MutableWatermarkDatasetState): List<Pair<String, () -> Unit>> =
        listOf(
            "transactionOverrides" to
                {
                    state.passbookTransactionOverrides.add(
                        PassbookTransactionOverrideBackupRecord("tx1", "POSTED_EXPENSE", "Cafe", 1L),
                    )
                },
            "categoryOverrides" to
                { state.passbookCategoryOverrides.add(PassbookCategoryOverrideBackupRecord("tx1", "Food", 1L)) },
            "monthlyBudgets" to
                {
                    state.passbookMonthlyBudgets.add(
                        PassbookMonthlyBudgetBackupRecord("GLOBAL", "2026-12", 500_000L, updatedAtEpochMillis = 1L),
                    )
                },
            "manualCashExpenses" to
                {
                    state.passbookManualCashExpenses.add(
                        PassbookManualCashExpenseBackupRecord("m1", "Tea", 2_000L, occurredAtEpochMillis = 1L),
                    )
                },
            "transactionAnnotations" to
                {
                    state.passbookTransactionAnnotations.add(
                        PassbookTransactionAnnotationBackupRecord("tx1", note = "Lunch", updatedAtEpochMillis = 1L),
                    )
                },
            "hiddenAccounts" to { state.passbookHiddenAccounts.add(PassbookHiddenAccountBackupRecord("acc-1")) },
            "accountNicknames" to { state.passbookAccountNicknames.add(PassbookAccountNicknameBackupRecord("acc-1", "Salary")) },
            "refundLinks" to { state.passbookRefundLinks.add(PassbookRefundLinkBackupRecord("r1", "d1", 1_000L, 1L)) },
            "mergedDuplicateLinks" to
                {
                    state.passbookMergedDuplicateLinks.add(
                        PassbookMergedDuplicateLinkBackupRecord("kept-1", "drop-1", mergedAtEpochMillis = 1L),
                    )
                },
            "dismissedDuplicatePairs" to
                {
                    state.passbookDismissedDuplicatePairs.add(
                        PassbookDismissedDuplicatePairBackupRecord("tx-a", "tx-b"),
                    )
                },
        )

    fun passbookRecurringMutations(state: MutableWatermarkDatasetState): List<Pair<String, () -> Unit>> =
        listOf(
            "recurringCommitments" to
                {
                    state.passbookRecurringCommitments.add(
                        PassbookRecurringCommitmentBackupRecord("netflix", "ACTIVE", updatedAtEpochMillis = 1L),
                    )
                },
            "manualRecurringTemplates" to
                {
                    state.passbookManualRecurringTemplates.add(
                        PassbookManualRecurringTemplateBackupRecord(
                            "rt1",
                            merchantName = "Rent",
                            amountPaise = 100_000L,
                            startDateIso = "2026-01-01",
                            createdAtEpochMillis = 1L,
                            updatedAtEpochMillis = 1L,
                        ),
                    )
                },
            "manualRecurringOccurrences" to
                {
                    state.passbookManualRecurringOccurrences.add(
                        PassbookManualRecurringOccurrenceBackupRecord(
                            "occ1",
                            "rt1",
                            "2026-12-01",
                            processedAtEpochMillis = 1L,
                        ),
                    )
                },
        )

    fun passbookGoalsMutations(state: MutableWatermarkDatasetState): List<Pair<String, () -> Unit>> =
        listOf(
            "savingsGoals" to
                {
                    state.passbookSavingsGoals.add(
                        PassbookSavingsGoalBackupRecord(
                            "g1",
                            "Emergency",
                            1_000_000L,
                            createdAtEpochMillis = 1L,
                            updatedAtEpochMillis = 1L,
                        ),
                    )
                },
            "savingsGoalContributions" to
                {
                    state.passbookSavingsGoalContributions.add(
                        PassbookSavingsGoalContributionBackupRecord(
                            "c1",
                            "g1",
                            50_000L,
                            occurredAtEpochMillis = 1L,
                            createdAtEpochMillis = 1L,
                            updatedAtEpochMillis = 1L,
                        ),
                    )
                },
        )

    fun passbookIouAndNetWorthMutations(state: MutableWatermarkDatasetState): List<Pair<String, () -> Unit>> =
        listOf(
            "iouEntries" to
                {
                    state.passbookIouEntries.add(
                        PassbookIouEntryBackupRecord(
                            "i1",
                            "Alex",
                            "alex",
                            "OWED_TO_ME",
                            5_000L,
                            createdAtEpochMillis = 1L,
                            updatedAtEpochMillis = 1L,
                        ),
                    )
                },
            "iouSettlementLinks" to
                {
                    state.passbookIouSettlementLinks.add(
                        PassbookIouSettlementLinkBackupRecord(
                            "s1",
                            "i1",
                            amountPaise = 5_000L,
                            settledAtEpochMillis = 1L,
                            createdAtEpochMillis = 1L,
                            updatedAtEpochMillis = 1L,
                        ),
                    )
                },
            "manualAccounts" to
                {
                    state.passbookManualAccounts.add(
                        PassbookManualAccountBackupRecord(
                            "ma1",
                            "Gold",
                            "ASSET",
                            "INVESTMENT",
                            500_000L,
                            createdAtEpochMillis = 1L,
                            updatedAtEpochMillis = 1L,
                        ),
                    )
                },
            "netWorthSnapshots" to
                {
                    state.passbookNetWorthSnapshots.add(
                        PassbookNetWorthSnapshotBackupRecord("nw1", "2026-12", 10L, 20L, 0L, 0L, 30L, 1L),
                    )
                },
        )

    fun passbookCsvMutations(state: MutableWatermarkDatasetState): List<Pair<String, () -> Unit>> =
        listOf(
            "csvImportBatches" to
                {
                    state.passbookCsvImportBatches.add(
                        PassbookCsvImportBatchBackupRecord("b1", "stmt.csv", "GENERIC", 1, 1, 0, 0, 1L),
                    )
                },
            "csvImportedTransactions" to
                {
                    state.passbookCsvImportedTransactions.add(
                        PassbookCsvImportedTransactionBackupRecord(
                            "ct1",
                            "b1",
                            1,
                            "acc1",
                            "Bank",
                            "BANK",
                            "1234",
                            "POSTED",
                            merchantRaw = "M",
                            merchantNormalized = "m",
                            merchantDisplayName = "M",
                            amountPaise = 100L,
                            occurredAtEpochMillis = 1L,
                            paymentRail = "UPI",
                            direction = "DEBIT",
                            createdAtEpochMillis = 1L,
                            updatedAtEpochMillis = 1L,
                        ),
                    )
                },
        )

    fun passbookReceiptAndReminderMutations(state: MutableWatermarkDatasetState): List<Pair<String, () -> Unit>> =
        listOf(
            "receiptAttachments" to
                {
                    state.passbookReceiptAttachments.add(
                        PassbookReceiptAttachmentBackupRecord(
                            "att1",
                            "tx1",
                            displayName = "r.jpg",
                            mimeType = "image/jpeg",
                            plaintextByteSize = 3L,
                            sha256Hex = "a".repeat(64),
                            createdAtEpochMillis = 1L,
                            updatedAtEpochMillis = 1L,
                            payloadBase64 = "AQID",
                        ),
                    )
                },
            "smartReminders" to
                {
                    state.passbookSmartReminders.add(
                        PassbookSmartReminderBackupRecord(
                            "sr1",
                            "sms:1",
                            "tx1",
                            "AutoPay",
                            "Bank",
                            100L,
                            2L,
                            accountLast4 = "1234",
                            state = "OPEN",
                            createdAt = 1L,
                            updatedAt = 1L,
                        ),
                    )
                },
        )
}

private class MutableWatermarkDatasetState {
    val smsMessages = mutableListOf<SmsMessageRecord>()
    val mmsMessages = mutableListOf<MmsMessageBackupSource>()
    val senderRules = mutableListOf<SenderRuleRecord>()
    val blockRules = mutableListOf<BlockRuleBackupRecord>()
    val keywordSortingRules = mutableListOf<KeywordSortingRuleBackupRecord>()
    val customFolders = mutableListOf<CustomFolderBackupRecord>()
    val trustedSenders = mutableListOf<TrustedSenderBackupRecord>()
    val trai1909Reports = mutableListOf<Trai1909ReportBackupRecord>()
    val starredMessages = mutableListOf<StarredMessageBackupRecord>()
    val pinnedMessages = mutableListOf<PinnedMessageBackupRecord>()
    val singleMessageOverrides = mutableListOf<SingleMessageOverrideBackupRecord>()
    val notificationPrefs = mutableListOf<ConversationNotificationPreferenceBackupRecord>()
    val autoDeleteTimers = mutableListOf<ThreadAutoDeleteTimerBackupRecord>()
    val pendingScheduledSms = mutableListOf<PendingScheduledSmsBackupRecord>()
    val savedOfferBookmarks = mutableListOf<SavedOfferBookmarkBackupRecord>()
    val reminders = mutableListOf<ReminderRecord>()
    val financeTransactions = mutableListOf<FinanceTransactionRecord>()
    val passbookTransactionOverrides = mutableListOf<PassbookTransactionOverrideBackupRecord>()
    val passbookCategoryOverrides = mutableListOf<PassbookCategoryOverrideBackupRecord>()
    val passbookMonthlyBudgets = mutableListOf<PassbookMonthlyBudgetBackupRecord>()
    val passbookManualCashExpenses = mutableListOf<PassbookManualCashExpenseBackupRecord>()
    val passbookTransactionAnnotations = mutableListOf<PassbookTransactionAnnotationBackupRecord>()
    val passbookHiddenAccounts = mutableListOf<PassbookHiddenAccountBackupRecord>()
    val passbookAccountNicknames = mutableListOf<PassbookAccountNicknameBackupRecord>()
    val passbookRefundLinks = mutableListOf<PassbookRefundLinkBackupRecord>()
    val passbookMergedDuplicateLinks = mutableListOf<PassbookMergedDuplicateLinkBackupRecord>()
    val passbookDismissedDuplicatePairs = mutableListOf<PassbookDismissedDuplicatePairBackupRecord>()
    val passbookRecurringCommitments = mutableListOf<PassbookRecurringCommitmentBackupRecord>()
    val passbookManualRecurringTemplates = mutableListOf<PassbookManualRecurringTemplateBackupRecord>()
    val passbookManualRecurringOccurrences = mutableListOf<PassbookManualRecurringOccurrenceBackupRecord>()
    val passbookSavingsGoals = mutableListOf<PassbookSavingsGoalBackupRecord>()
    val passbookSavingsGoalContributions = mutableListOf<PassbookSavingsGoalContributionBackupRecord>()
    val passbookIouEntries = mutableListOf<PassbookIouEntryBackupRecord>()
    val passbookIouSettlementLinks = mutableListOf<PassbookIouSettlementLinkBackupRecord>()
    val passbookManualAccounts = mutableListOf<PassbookManualAccountBackupRecord>()
    val passbookNetWorthSnapshots = mutableListOf<PassbookNetWorthSnapshotBackupRecord>()
    val passbookCsvImportBatches = mutableListOf<PassbookCsvImportBatchBackupRecord>()
    val passbookCsvImportedTransactions = mutableListOf<PassbookCsvImportedTransactionBackupRecord>()
    val passbookReceiptAttachments = mutableListOf<PassbookReceiptAttachmentBackupRecord>()
    val passbookSmartReminders = mutableListOf<PassbookSmartReminderBackupRecord>()
    val vaultTrashSms = mutableListOf<VaultTrashSmsRecord>()
    val vaultTrashMms = mutableListOf<VaultTrashMmsBackupSource>()
    val vaultedThreads = mutableListOf<VaultedThreadRecord>()
    val suppressionTombstones = mutableListOf<SuppressionTombstoneRecord>()

    fun asStreamingSource(nowEpochMs: Long): StreamingBackupDataSource =
        object : StreamingBackupDataSource, PassbookRefundLinkBackupDataSource {
            override val createdAtEpochMs: Long = nowEpochMs

            override fun smsMessages(): Flow<SmsMessageRecord> = smsMessages.toList().asFlow()

            override fun mmsMessages(): Flow<MmsMessageBackupSource> = mmsMessages.toList().asFlow()

            override fun senderRules(): Flow<SenderRuleRecord> = senderRules.toList().asFlow()

            override fun blockRules(): Flow<BlockRuleBackupRecord> = blockRules.toList().asFlow()

            override fun keywordSortingRules(): Flow<KeywordSortingRuleBackupRecord> = keywordSortingRules.toList().asFlow()

            override fun customFolders(): Flow<CustomFolderBackupRecord> = customFolders.toList().asFlow()

            override fun trustedSenders(): Flow<TrustedSenderBackupRecord> = trustedSenders.toList().asFlow()

            override fun trai1909Reports(): Flow<Trai1909ReportBackupRecord> = trai1909Reports.toList().asFlow()

            override fun starredMessages(): Flow<StarredMessageBackupRecord> = starredMessages.toList().asFlow()

            override fun pinnedMessages(): Flow<PinnedMessageBackupRecord> = pinnedMessages.toList().asFlow()

            override fun singleMessageOverrides(): Flow<SingleMessageOverrideBackupRecord> = singleMessageOverrides.toList().asFlow()

            override fun conversationNotificationPreferences(): Flow<ConversationNotificationPreferenceBackupRecord> =
                notificationPrefs.toList().asFlow()

            override fun threadAutoDeleteTimers(): Flow<ThreadAutoDeleteTimerBackupRecord> = autoDeleteTimers.toList().asFlow()

            override fun pendingScheduledSms(): Flow<PendingScheduledSmsBackupRecord> = pendingScheduledSms.toList().asFlow()

            override fun savedOfferBookmarks(): Flow<SavedOfferBookmarkBackupRecord> = savedOfferBookmarks.toList().asFlow()

            override fun reminders(): Flow<ReminderRecord> = reminders.toList().asFlow()

            override fun financeTransactions(): Flow<FinanceTransactionRecord> = financeTransactions.toList().asFlow()

            override fun passbookTransactionOverrides(): Flow<PassbookTransactionOverrideBackupRecord> =
                passbookTransactionOverrides.toList().asFlow()

            override fun passbookCategoryOverrides(): Flow<PassbookCategoryOverrideBackupRecord> =
                passbookCategoryOverrides.toList().asFlow()

            override fun passbookMonthlyBudgets(): Flow<PassbookMonthlyBudgetBackupRecord> = passbookMonthlyBudgets.toList().asFlow()

            override fun passbookManualCashExpenses(): Flow<PassbookManualCashExpenseBackupRecord> =
                passbookManualCashExpenses.toList().asFlow()

            override fun passbookTransactionAnnotations(): Flow<PassbookTransactionAnnotationBackupRecord> =
                passbookTransactionAnnotations.toList().asFlow()

            override fun passbookHiddenAccounts(): Flow<PassbookHiddenAccountBackupRecord> = passbookHiddenAccounts.toList().asFlow()

            override fun passbookAccountNicknames(): Flow<PassbookAccountNicknameBackupRecord> = passbookAccountNicknames.toList().asFlow()

            override fun passbookRefundLinks(): Flow<PassbookRefundLinkBackupRecord> = passbookRefundLinks.toList().asFlow()

            override fun passbookMergedDuplicateLinks(): Flow<PassbookMergedDuplicateLinkBackupRecord> =
                passbookMergedDuplicateLinks.toList().asFlow()

            override fun passbookDismissedDuplicatePairs(): Flow<PassbookDismissedDuplicatePairBackupRecord> =
                passbookDismissedDuplicatePairs.toList().asFlow()

            override fun passbookRecurringCommitments(): Flow<PassbookRecurringCommitmentBackupRecord> =
                passbookRecurringCommitments.toList().asFlow()

            override fun passbookManualRecurringTemplates(): Flow<PassbookManualRecurringTemplateBackupRecord> =
                passbookManualRecurringTemplates.toList().asFlow()

            override fun passbookManualRecurringOccurrences(): Flow<PassbookManualRecurringOccurrenceBackupRecord> =
                passbookManualRecurringOccurrences.toList().asFlow()

            override fun passbookSavingsGoals(): Flow<PassbookSavingsGoalBackupRecord> = passbookSavingsGoals.toList().asFlow()

            override fun passbookSavingsGoalContributions(): Flow<PassbookSavingsGoalContributionBackupRecord> =
                passbookSavingsGoalContributions.toList().asFlow()

            override fun passbookIouEntries(): Flow<PassbookIouEntryBackupRecord> = passbookIouEntries.toList().asFlow()

            override fun passbookIouSettlementLinks(): Flow<PassbookIouSettlementLinkBackupRecord> =
                passbookIouSettlementLinks.toList().asFlow()

            override fun passbookManualAccounts(): Flow<PassbookManualAccountBackupRecord> = passbookManualAccounts.toList().asFlow()

            override fun passbookNetWorthSnapshots(): Flow<PassbookNetWorthSnapshotBackupRecord> =
                passbookNetWorthSnapshots.toList().asFlow()

            override fun passbookCsvImportBatches(): Flow<PassbookCsvImportBatchBackupRecord> = passbookCsvImportBatches.toList().asFlow()

            override fun passbookCsvImportedTransactions(): Flow<PassbookCsvImportedTransactionBackupRecord> =
                passbookCsvImportedTransactions.toList().asFlow()

            override fun passbookReceiptAttachments(): Flow<PassbookReceiptAttachmentBackupRecord> =
                passbookReceiptAttachments.toList().asFlow()

            override fun passbookSmartReminders(): Flow<PassbookSmartReminderBackupRecord> = passbookSmartReminders.toList().asFlow()

            override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> = vaultTrashSms.toList().asFlow()

            override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> = vaultTrashMms.toList().asFlow()

            override fun vaultedThreads(): Flow<VaultedThreadRecord> = vaultedThreads.toList().asFlow()

            override fun suppressionTombstones(): Flow<SuppressionTombstoneRecord> = suppressionTombstones.toList().asFlow()
        }
}
