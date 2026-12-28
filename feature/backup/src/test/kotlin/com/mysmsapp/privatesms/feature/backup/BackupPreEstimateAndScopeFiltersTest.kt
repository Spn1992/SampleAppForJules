package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimator
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPreEstimator
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupPreEstimateAndScopeFiltersTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `legacy BackupContentSelection JSON deserializes cleanly to full-history defaults and persists new scope fields`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_legacy_backup_selection", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val legacyJson =
            """{"includeMmsAttachments":false,"includeRules":true,"includeReminders":false,"includeFinance":true,"includeSettings":false}"""
        prefs.edit().putString("backup_content_selection", legacyJson).commit()

        val repo =
            SharedPrefsBackupConfigRepository(
                context = context,
                prefs = prefs,
                registerErasureHook = false,
            )
        val restored = repo.getContentSelection()
        assertFalse(restored.includeMmsAttachments)
        assertTrue(restored.includeRules)
        assertFalse(restored.includeReminders)
        assertTrue(restored.includeFinance)
        assertFalse(restored.includeSettings)
        assertEquals(BackupDateRangePreset.ALL_TIME, restored.dateRangePreset)
        assertNull(restored.customDateRangeStartEpochMs)
        assertNull(restored.customDateRangeEndEpochMs)
        assertTrue(restored.includedThreadIds.isEmpty())

        val scoped =
            restored.copy(
                includeMmsAttachments = true,
                dateRangePreset = BackupDateRangePreset.CUSTOM,
                customDateRangeStartEpochMs = 1_700_000_000_000L,
                customDateRangeEndEpochMs = 1_710_000_000_000L,
                includedThreadIds = setOf(10L, 42L),
            )
        repo.updateContentSelection(scoped)

        val reloaded = repo.getContentSelection()
        assertEquals(scoped, reloaded)
    }

    @Test
    @Suppress("LongMethod")
    fun `DeviceBackupPreEstimator computes metadata-only counts, attachment bytes, vault sizes, and low-storage warnings`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val nowMs = 1_760_000_000_000L
            val recentMs = nowMs - 5L * 24L * 60L * 60L * 1000L
            val oldMs = nowMs - 120L * 24L * 60L * 60L * 1000L
            val fakeAttachmentFile = tempFolder.newFile("mms_photo.jpg").apply { writeBytes(ByteArray(4096) { 1 }) }

            FakeTelephonyEstimateProvider.smsRows =
                listOf(
                    arrayOf<Any?>(10L, "+14155550101", recentMs, recentMs),
                    arrayOf<Any?>(10L, "+14155550101", oldMs, oldMs),
                    arrayOf<Any?>(20L, "+14155550202", recentMs, recentMs),
                )
            FakeTelephonyEstimateProvider.mmsRows =
                listOf(
                    arrayOf<Any?>(101L, 10L, recentMs / 1000L, 4096L),
                    arrayOf<Any?>(102L, 20L, oldMs / 1000L, 8192L),
                )
            FakeTelephonyEstimateProvider.partRowsByMmsId =
                mapOf(
                    101L to listOf(arrayOf<Any?>(1L, "image/jpeg", fakeAttachmentFile.absolutePath, null)),
                    102L to listOf(arrayOf<Any?>(2L, "image/png", null, null)),
                )
            Robolectric.buildContentProvider(FakeTelephonyEstimateProvider::class.java).create("sms")
            Robolectric.buildContentProvider(FakeTelephonyEstimateProvider::class.java).create("mms")

            val database = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = database.vaultTrashDao()
                val vaultSmsId =
                    dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 10L,
                            protocol = MessageProtocol.SMS,
                            providerMessageId = null,
                            storageState = MessageStorageState.VAULT_OWNED,
                            address = "+14155550101",
                            timestampMillis = recentMs,
                            isRead = true,
                            displayTitle = "Alice",
                            previewSummary = "Vault secret",
                            createdAtMillis = recentMs,
                            updatedAtMillis = recentMs,
                        ),
                    )
                dao.upsertArchivedSms(
                    ArchivedSmsEnvelopeEntity.fromDomain(
                        messageMetaId = vaultSmsId,
                        envelope =
                            SmsEnvelope(
                                originalProviderId = 9001L,
                                originalThreadId = 10L,
                                address = "+14155550101",
                                body = "Vault secret",
                                dateMillis = recentMs,
                                dateSentMillis = recentMs,
                                smsType = 1,
                                read = true,
                                seen = true,
                                status = -1,
                            ),
                    ),
                )
                val vaultMmsId =
                    dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 20L,
                            protocol = MessageProtocol.MMS,
                            providerMessageId = null,
                            storageState = MessageStorageState.VAULT_OWNED,
                            address = "+14155550202",
                            timestampMillis = recentMs,
                            isRead = true,
                            displayTitle = "Bob",
                            previewSummary = "Vault MMS",
                            createdAtMillis = recentMs,
                            updatedAtMillis = recentMs,
                        ),
                    )
                dao.upsertArchivedMmsPdu(
                    ArchivedMmsPduEntity.fromDomain(
                        messageMetaId = vaultMmsId,
                        header =
                            MmsPduHeader(
                                originalPduId = 9002L,
                                originalThreadId = 20L,
                                msgBox = 1,
                                dateSeconds = recentMs / 1000L,
                                dateSentSeconds = recentMs / 1000L,
                                read = true,
                                seen = true,
                                messageIdHeader = "vault-mms-9002",
                                contentType = "application/vnd.wap.multipart.related",
                            ),
                    ),
                )
                dao.insertArchivedMmsParts(
                    listOf(
                        ArchivedMmsPartEntity(
                            messageMetaId = vaultMmsId,
                            seqOrder = 0,
                            seq = 0,
                            contentType = "image/jpeg",
                            name = null,
                            charset = null,
                            contentDisposition = null,
                            fileName = null,
                            contentId = null,
                            contentLocation = null,
                            contentTransferEncoding = null,
                            textContent = null,
                            originalPartId = null,
                            encryptedFileRelativePath = "vault_attachments/part_1.tink",
                            plaintextSha256 = "a".repeat(64),
                            ciphertextSha256 = "b".repeat(64),
                            plaintextByteSize = 2048L,
                            associatedData = "aad",
                        ),
                    ),
                )

                val dispatcher = StandardTestDispatcher(testScheduler)
                val testDispatchers =
                    object : DispatcherProvider {
                        override val main: CoroutineDispatcher = dispatcher
                        override val io: CoroutineDispatcher = dispatcher
                        override val default: CoroutineDispatcher = dispatcher
                    }

                // Low storage provider (1 MB available -> below 10 MB safety margin)
                val lowSpaceEstimator =
                    DeviceBackupPreEstimator(
                        context = context,
                        databaseProvider = Provider { database },
                        dispatcherProvider = testDispatchers,
                        storageSpaceProvider = { 1024L * 1024L },
                        requireReadSmsPermissionCheck = false,
                    )
                val fullEstimate = lowSpaceEstimator.estimateBackup(BackupContentSelection(), nowMs)
                assertEquals(4, fullEstimate.smsCount)
                assertEquals(3, fullEstimate.mmsCount)
                assertEquals(3, fullEstimate.mmsAttachmentCount)
                assertEquals(4096L + 8192L + 2048L, fullEstimate.estimatedAttachmentBytes)
                assertTrue(fullEstimate.estimatedTotalArchiveBytes > fullEstimate.estimatedAttachmentBytes)
                assertTrue(fullEstimate.isLowStorageWarning)

                // Filtered by last 30 days + thread 10 only + generous storage (500 MB)
                val ampleSpaceEstimator =
                    DeviceBackupPreEstimator(
                        context = context,
                        databaseProvider = Provider { database },
                        dispatcherProvider = testDispatchers,
                        storageSpaceProvider = { 500L * 1024L * 1024L },
                        requireReadSmsPermissionCheck = false,
                    )
                val scopedEstimate =
                    ampleSpaceEstimator.estimateBackup(
                        BackupContentSelection(
                            includeMmsAttachments = true,
                            dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                            includedThreadIds = setOf(10L),
                        ),
                        nowMs,
                    )
                assertEquals(2, scopedEstimate.smsCount)
                assertEquals(1, scopedEstimate.mmsCount)
                assertEquals(1, scopedEstimate.mmsAttachmentCount)
                assertEquals(4096L, scopedEstimate.estimatedAttachmentBytes)
                assertFalse(scopedEstimate.isLowStorageWarning)

                // Disabling MMS attachments zeroes attachment counts & bytes
                val noMediaEstimate =
                    ampleSpaceEstimator.estimateBackup(
                        BackupContentSelection(
                            includeMmsAttachments = false,
                            dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                            includedThreadIds = setOf(10L),
                        ),
                        nowMs,
                    )
                assertEquals(0, noMediaEstimate.mmsAttachmentCount)
                assertEquals(0L, noMediaEstimate.estimatedAttachmentBytes)

                // Conversation listing aggregates both Telephony and Vault threads
                val conversations = ampleSpaceEstimator.listConversations()
                assertEquals(2, conversations.size)
                assertTrue(conversations.any { it.threadId == 10L && it.messageCount == 4 })
                assertTrue(conversations.any { it.threadId == 20L && it.messageCount == 3 })
            } finally {
                database.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `BackupOrchestrator filters SMS, MMS, and blobs by date and thread while keeping older archive blobs`() =
        runTest {
            val safDir = tempFolder.newFolder("saf_scoped_export")
            val gateway =
                DirectoryBackedSafTreeGateway(safDir).apply {
                    grantPersistablePermission("content://test/scoped")
                }
            val safStorage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val nowMs = 1_760_000_000_000L
            val recentMs = nowMs - 2L * 24L * 60L * 60L * 1000L
            val oldMs = nowMs - 100L * 24L * 60L * 60L * 1000L

            val excludedBlobStreamOpens = AtomicInteger(0)
            val includedBlobBytes = "INCLUDED_PHOTO_BYTES_1234567890".toByteArray(StandardCharsets.UTF_8)
            val excludedBlobBytes = "EXCLUDED_PHOTO_BYTES_0987654321".toByteArray(StandardCharsets.UTF_8)

            val smsList =
                listOf(
                    SmsMessageRecord(
                        address = "+14155550101",
                        timestampEpochMs = recentMs,
                        body = "Recent thread 10 SMS",
                        isIncoming = true,
                        providerMessageId = 1L,
                    ),
                    SmsMessageRecord(
                        address = "+14155550101",
                        timestampEpochMs = oldMs,
                        body = "Old thread 10 SMS",
                        isIncoming = true,
                        providerMessageId = 2L,
                    ),
                    SmsMessageRecord(
                        address = "+14155550202",
                        timestampEpochMs = recentMs,
                        body = "Recent thread 20 SMS",
                        isIncoming = true,
                        providerMessageId = 3L,
                    ),
                )
            val threadBySmsId = mapOf(1L to 10L, 2L to 10L, 3L to 20L)
            val mmsList =
                listOf(
                    MmsMessageBackupSource(
                        timestampEpochMs = recentMs,
                        messageBox = 1,
                        messageId = "mms-inc",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+14155550101")),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    fileName = "included.jpg",
                                    openBinaryStream = { ByteArrayInputStream(includedBlobBytes) },
                                ),
                            ),
                        providerMessageId = 101L,
                        threadId = 10L,
                    ),
                    MmsMessageBackupSource(
                        timestampEpochMs = oldMs,
                        messageBox = 1,
                        messageId = "mms-exc",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+14155550202")),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    fileName = "excluded.jpg",
                                    openBinaryStream = {
                                        excludedBlobStreamOpens.incrementAndGet()
                                        ByteArrayInputStream(excludedBlobBytes)
                                    },
                                ),
                            ),
                        providerMessageId = 102L,
                        threadId = 20L,
                    ),
                )

            val configRepo =
                ScopedBackupFakeConfigRepository(
                    smsList = smsList,
                    threadBySmsId = threadBySmsId,
                    mmsList = mmsList,
                    safConfig =
                        SafFolderConfig(
                            treeUri = "content://test/scoped",
                            displayPath = "Documents/ScopedBackups",
                            providerType = SafProviderType.LOCAL_STORAGE,
                            hasPersistedReadWritePermission = true,
                        ),
                )
            val orchestrator =
                BackupOrchestrator(
                    configRepository = configRepo,
                    safStorage = safStorage,
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = PrivacySafeLogger(),
                    argon2Config = Argon2idConfig(memoryKiB = 16384, iterations = 2, parallelism = 1),
                )

            // 1. Full backup first (creates blobs for both MMS messages, retained with keepLastN = 5)
            configRepo.updateContentSelection(BackupContentSelection())
            val fullReport = orchestrator.runBackupNow(nowMs - 60_000L)
            assertEquals(5, fullReport.messageCount)
            assertEquals(2, fullReport.newBlobsEncrypted)

            // 2. Scoped backup: last 30 days + thread 10 only
            excludedBlobStreamOpens.set(0)
            configRepo.updateContentSelection(
                BackupContentSelection(
                    includeMmsAttachments = true,
                    dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                    includedThreadIds = setOf(10L),
                ),
            )
            val scopedReport = orchestrator.runBackupNow(nowMs)
            assertEquals(2, scopedReport.messageCount)
            assertEquals(0, excludedBlobStreamOpens.get())
            assertEquals(0, scopedReport.newBlobsEncrypted)
            assertEquals(1, scopedReport.existingBlobsSkipped)

            // Both blobs must still exist in blobs/ because the retained older full archive references the excluded blob!
            assertEquals(2, gateway.listBlobs("content://test/scoped").size)

            // Inspect NDJSON header of the scoped archive for scopeSummary
            val scopedArchiveName = scopedReport.safResult.writtenEntry.name
            var capturedHeader: NdjsonArchiveRecord.Header? = null
            val restoredRecords = mutableListOf<NdjsonArchiveRecord>()
            val passphrase = configRepo.getPassphraseChars()
            gateway.openArchiveInputStream("content://test/scoped", scopedArchiveName).use { encryptedIn ->
                StreamingBackupEngine().readAuthenticatedStream(
                    encryptedInputStream = encryptedIn,
                    credential = StreamingUnlockCredential.Passphrase(passphrase),
                ) { decryptingStream, _ ->
                    BackupArchiveNdjsonCodec.forEachRecord(decryptingStream) { record ->
                        if (record is NdjsonArchiveRecord.Header) {
                            capturedHeader = record
                        }
                        restoredRecords.add(record)
                    }
                }
            }
            val header = checkNotNull(capturedHeader)
            assertNotNull(header.scopeSummary)
            assertEquals("LAST_30_DAYS", header.scopeSummary?.dateRangePreset)
            assertEquals(1, header.scopeSummary?.selectedConversationCount)
            assertEquals(1, restoredRecords.count { it is NdjsonArchiveRecord.Sms })
            assertEquals(1, restoredRecords.count { it is NdjsonArchiveRecord.Mms })

            // Restore the scoped PSMSBK01 archive cleanly via BackupRestoreManager
            val restoreStore = InMemorySmsRestoreStore()
            val restoreManager = BackupRestoreManager(store = restoreStore, logger = PrivacySafeLogger())
            val restoreOutcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { gateway.openArchiveInputStream("content://test/scoped", scopedArchiveName) },
                    credential = BackupUnlockCredential.Passphrase(configRepo.getPassphraseChars()),
                    blobSource = SafSidecarBlobSource(safStorage, "content://test/scoped"),
                ) as RestoreOutcome.Completed
            assertEquals(1, restoreOutcome.summary.messagesInserted)
            assertEquals(1, restoreStore.currentMessages().size)
            assertEquals("Recent thread 10 SMS", restoreStore.currentMessages().first().body)
            assertEquals(1, restoreStore.currentMmsMessages().size)
        }

    @Test
    fun `legacy NDJSON header without scopeSummary deserializes cleanly`() {
        val legacyHeaderLine =
            """{"type":"header","schemaVersion":2,"backupId":"bk-1","createdAtEpochMs":1700000000000,"appVersion":"1.0.0"}""" + "\n"
        var parsed: NdjsonArchiveRecord.Header? = null
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(legacyHeaderLine.toByteArray(StandardCharsets.UTF_8))) { record ->
            parsed = record as NdjsonArchiveRecord.Header
        }
        val header = checkNotNull(parsed)
        assertEquals("bk-1", header.backupId)
        assertNull(header.scopeSummary)
    }

    @Test
    @Suppress("LongMethod")
    fun `BackupSettingsViewModel debounces estimate refreshes, handles errors gracefully, and persists scope changes`() =
        runTest {
            val viewModelStore = ViewModelStore()
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val testDispatchers =
                    object : DispatcherProvider {
                        override val main: CoroutineDispatcher = dispatcher
                        override val io: CoroutineDispatcher = dispatcher
                        override val default: CoroutineDispatcher = dispatcher
                    }
                val estimateCalls = AtomicInteger(0)
                var shouldFailEstimate = false
                val fakeEstimator =
                    object : BackupPreEstimator {
                        override suspend fun estimateBackup(
                            selection: BackupContentSelection,
                            nowEpochMs: Long,
                        ): BackupPreEstimate {
                            estimateCalls.incrementAndGet()
                            if (shouldFailEstimate) throw IOException("simulated read failure")
                            val sms = if (selection.includedThreadIds.isNotEmpty()) 5 else 50
                            val attachBytes = if (selection.includeMmsAttachments) 12_000_000L else 0L
                            return BackupPreEstimate(
                                smsCount = sms,
                                mmsCount = 2,
                                mmsAttachmentCount = if (selection.includeMmsAttachments) 2 else 0,
                                estimatedAttachmentBytes = attachBytes,
                                estimatedTotalArchiveBytes = attachBytes + 64_000L,
                                availableStorageBytes = 5_000_000L,
                                lowStorageThresholdBytes = attachBytes + 10_000_000L,
                                isLowStorageWarning = selection.includeMmsAttachments,
                            )
                        }

                        override suspend fun listConversations(): List<BackupConversationSummary> =
                            listOf(
                                BackupConversationSummary(10L, "Alice", "+14155550101", 12, 1_760_000_000_000L),
                                BackupConversationSummary(20L, "Bob", "+14155550202", 4, 1_750_000_000_000L),
                            )
                    }

                val configRepo = ScopedBackupFakeConfigRepository(emptyList(), emptyMap(), emptyList(), null)
                val safStorage =
                    SafBackupStorage(
                        gateway = DirectoryBackedSafTreeGateway(tempFolder.newFolder("vm_saf")),
                        logger = PrivacySafeLogger(),
                    )
                val viewModel =
                    registerBackupViewModelInStore(
                        viewModelStore,
                        BackupSettingsViewModel(
                            configRepository = configRepo,
                            orchestrator =
                                BackupOrchestrator(
                                    configRepository = configRepo,
                                    safStorage = safStorage,
                                    driveSyncClient = NoOpDriveSyncClient,
                                    logger = PrivacySafeLogger(),
                                    dispatcherProvider = testDispatchers,
                                ),
                            restoreManager =
                                BackupRestoreManager(
                                    store = InMemorySmsRestoreStore(),
                                    logger = PrivacySafeLogger(),
                                    dispatcherProvider = testDispatchers,
                                ),
                            dispatcherProvider = testDispatchers,
                            options =
                                BackupSettingsViewModelOptions(
                                    ioDispatcher = dispatcher,
                                    estimateDebounceMs = 250L,
                                ),
                            preEstimator = fakeEstimator,
                        ),
                    )

                // Initial hydration triggers immediate estimate
                advanceUntilIdle()
                assertEquals(1, estimateCalls.get())
                assertEquals(
                    50,
                    viewModel.uiState.value.preBackupEstimate
                        ?.smsCount,
                )
                assertTrue(
                    viewModel.uiState.value.preBackupEstimate
                        ?.isLowStorageWarning == true,
                )

                // Rapid toggles debounce into a single estimate call
                viewModel.onSelectDateRangePreset(BackupDateRangePreset.LAST_30_DAYS)
                advanceTimeBy(100L)
                viewModel.onUpdateContentSelection(
                    viewModel.uiState.value.contentSelection
                        .copy(includeMmsAttachments = false),
                )
                advanceUntilIdle()
                assertEquals(2, estimateCalls.get())
                assertFalse(
                    viewModel.uiState.value.preBackupEstimate
                        ?.isLowStorageWarning == true,
                )
                assertEquals(BackupDateRangePreset.LAST_30_DAYS, configRepo.getContentSelection().dateRangePreset)

                // Conversation picker loads and applies selection
                viewModel.onOpenConversationPicker()
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.showConversationPickerSheet)
                assertEquals(2, viewModel.uiState.value.availableConversations.size)
                viewModel.onApplySelectedConversations(setOf(10L))
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.showConversationPickerSheet)
                assertEquals(setOf(10L), configRepo.getContentSelection().includedThreadIds)
                assertEquals(
                    5,
                    viewModel.uiState.value.preBackupEstimate
                        ?.smsCount,
                )

                // Estimator failure degrades gracefully without throwing
                shouldFailEstimate = true
                viewModel.onSelectDateRangePreset(BackupDateRangePreset.LAST_90_DAYS)
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.isCalculatingEstimate)
                assertTrue(viewModel.uiState.value.preBackupEstimateError)

                // Custom date range: bounded, open-ended, inverted rejection, and blank -> ALL_TIME
                shouldFailEstimate = false
                val startMs = 1_772_323_200_000L // 2026-03-01T00:00:00.000Z
                val endMs = 1_775_001_599_999L // 2026-03-31T23:59:59.999Z
                viewModel.onApplyCustomDateRange(startMs, endMs)
                advanceUntilIdle()
                assertEquals(BackupDateRangePreset.CUSTOM, configRepo.getContentSelection().dateRangePreset)
                assertEquals(startMs, configRepo.getContentSelection().customDateRangeStartEpochMs)
                assertEquals(endMs, configRepo.getContentSelection().customDateRangeEndEpochMs)

                // Inverted range is rejected without mutating existing selection
                viewModel.onApplyCustomDateRange(endMs, startMs)
                advanceUntilIdle()
                assertEquals(startMs, configRepo.getContentSelection().customDateRangeStartEpochMs)
                assertEquals(endMs, configRepo.getContentSelection().customDateRangeEndEpochMs)

                // Open-ended start-only range persists cleanly
                viewModel.onApplyCustomDateRange(startMs, null)
                advanceUntilIdle()
                assertEquals(BackupDateRangePreset.CUSTOM, configRepo.getContentSelection().dateRangePreset)
                assertEquals(startMs, configRepo.getContentSelection().customDateRangeStartEpochMs)
                assertNull(configRepo.getContentSelection().customDateRangeEndEpochMs)

                // Both-null bounds reset preset to ALL_TIME so "Custom range: Any - Any" never occurs
                viewModel.onApplyCustomDateRange(null, null)
                advanceUntilIdle()
                assertEquals(BackupDateRangePreset.ALL_TIME, configRepo.getContentSelection().dateRangePreset)
                assertNull(configRepo.getContentSelection().customDateRangeStartEpochMs)
                assertNull(configRepo.getContentSelection().customDateRangeEndEpochMs)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupMessageRecordEnrichmentTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    @Suppress("LongMethod")
    fun `BackupOrchestrator enriches starred, pinned, and override records with short-circuit, MMS fallback, and scope filters`() =
        runTest {
            val safDir = tempFolder.newFolder("saf_enriched_records")
            val treeUri = "content://test/enriched_records"
            val gateway =
                DirectoryBackedSafTreeGateway(safDir).apply {
                    grantPersistablePermission(treeUri)
                }
            val safStorage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val nowMs = 1_760_000_000_000L
            val recentMs = nowMs - 2L * 24L * 60L * 60L * 1000L
            val oldMs = nowMs - 100L * 24L * 60L * 60L * 1000L

            val smsList =
                listOf(
                    SmsMessageRecord(
                        address = "+14155550101",
                        timestampEpochMs = recentMs,
                        body = "Recent thread 10 SMS",
                        isIncoming = true,
                        providerMessageId = 1L,
                    ),
                    SmsMessageRecord(
                        address = "+14155550202",
                        timestampEpochMs = oldMs,
                        body = "Old thread 20 SMS",
                        isIncoming = true,
                        providerMessageId = 2L,
                    ),
                )
            val threadBySmsId = mapOf(1L to 10L, 2L to 20L)
            val mmsList =
                listOf(
                    MmsMessageBackupSource(
                        timestampEpochMs = recentMs,
                        messageBox = 1,
                        messageId = "mms-101",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+14155550101")),
                        parts = listOf(MmsPartBackupSource(seq = 0, contentType = "text/plain", inlineText = "MMS 101")),
                        providerMessageId = 101L,
                        threadId = 10L,
                    ),
                    MmsMessageBackupSource(
                        timestampEpochMs = oldMs,
                        messageBox = 1,
                        messageId = "mms-102",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+14155550202")),
                        parts = listOf(MmsPartBackupSource(seq = 0, contentType = "text/plain", inlineText = "MMS 102")),
                        providerMessageId = 102L,
                        threadId = 20L,
                    ),
                )

            val fixtures =
                ScopedOrganizationFixtures(
                    starredMessages =
                        listOf(
                            StarredMessageBackupRecord(
                                messageId = "sms:1",
                                starredAtEpochMillis = recentMs,
                                messageFingerprint = "canonical-fp-starred-1",
                                protocol = "CUSTOM_PROTO",
                            ),
                            StarredMessageBackupRecord(
                                messageId = "mms:101",
                                starredAtEpochMillis = recentMs + 1L,
                            ),
                            StarredMessageBackupRecord(
                                messageId = "sms:101",
                                starredAtEpochMillis = recentMs + 2L,
                            ),
                            StarredMessageBackupRecord(
                                messageId = "sms:2",
                                starredAtEpochMillis = oldMs,
                            ),
                            StarredMessageBackupRecord(
                                messageId = "sms:999",
                                starredAtEpochMillis = recentMs + 3L,
                            ),
                        ),
                    pinnedMessages =
                        listOf(
                            PinnedMessageBackupRecord(
                                threadId = 10L,
                                messageId = "sms:1",
                                previewText = "Canonical pin",
                                messageTimestampEpochMillis = recentMs,
                                pinnedAtEpochMillis = recentMs,
                                messageFingerprint = "canonical-fp-pinned-1",
                                protocol = "CUSTOM_PROTO",
                                normalizedAddressKey = "addr:already-set",
                            ),
                            PinnedMessageBackupRecord(
                                threadId = 10L,
                                messageId = "mms:101",
                                previewText = "MMS pin",
                                messageTimestampEpochMillis = recentMs,
                                pinnedAtEpochMillis = recentMs + 1L,
                            ),
                            PinnedMessageBackupRecord(
                                threadId = 10L,
                                messageId = "sms:101",
                                previewText = "SMS-to-MMS fallback pin",
                                messageTimestampEpochMillis = recentMs,
                                pinnedAtEpochMillis = recentMs + 2L,
                            ),
                            PinnedMessageBackupRecord(
                                threadId = 20L,
                                messageId = "sms:2",
                                previewText = "Old thread pin",
                                messageTimestampEpochMillis = oldMs,
                                pinnedAtEpochMillis = oldMs,
                            ),
                            PinnedMessageBackupRecord(
                                threadId = 10L,
                                messageId = "sms:999",
                                previewText = "Missing message pin",
                                messageTimestampEpochMillis = recentMs,
                                pinnedAtEpochMillis = recentMs + 3L,
                            ),
                        ),
                    singleMessageOverrides =
                        listOf(
                            SingleMessageOverrideBackupRecord(
                                messageId = "sms:1",
                                targetCategory = "TRANSACTIONS",
                                updatedAtEpochMs = recentMs,
                                messageFingerprint = "canonical-fp-override-1",
                                protocol = "CUSTOM_PROTO",
                            ),
                            SingleMessageOverrideBackupRecord(
                                messageId = "mms:101",
                                targetCategory = "PERSONAL",
                                updatedAtEpochMs = recentMs + 1L,
                            ),
                            SingleMessageOverrideBackupRecord(
                                messageId = "sms:101",
                                targetCategory = "PROMOTIONS",
                                updatedAtEpochMs = recentMs + 2L,
                            ),
                            SingleMessageOverrideBackupRecord(
                                messageId = "sms:2",
                                targetCategory = "PERSONAL",
                                updatedAtEpochMs = oldMs,
                            ),
                            SingleMessageOverrideBackupRecord(
                                messageId = "sms:999",
                                targetCategory = "PERSONAL",
                                updatedAtEpochMs = recentMs + 3L,
                            ),
                        ),
                    threadAddressKeys = mapOf(10L to "addr:+14155550101", 20L to "addr:+14155550202"),
                )

            val configRepo =
                ScopedBackupFakeConfigRepository(
                    smsList = smsList,
                    threadBySmsId = threadBySmsId,
                    mmsList = mmsList,
                    safConfig =
                        SafFolderConfig(
                            treeUri = treeUri,
                            displayPath = "Documents/EnrichedBackups",
                            providerType = SafProviderType.LOCAL_STORAGE,
                            hasPersistedReadWritePermission = true,
                        ),
                    organizationFixtures = fixtures,
                )
            val orchestrator =
                BackupOrchestrator(
                    configRepository = configRepo,
                    safStorage = safStorage,
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = PrivacySafeLogger(),
                    argon2Config = Argon2idConfig(memoryKiB = 16384, iterations = 2, parallelism = 1),
                )

            fun readRecords(archiveName: String): List<NdjsonArchiveRecord> {
                val records = mutableListOf<NdjsonArchiveRecord>()
                gateway.openArchiveInputStream(treeUri, archiveName).use { encryptedIn ->
                    StreamingBackupEngine().readAuthenticatedStream(
                        encryptedInputStream = encryptedIn,
                        credential = StreamingUnlockCredential.Passphrase(configRepo.getPassphraseChars()),
                    ) { decryptingStream, _ ->
                        BackupArchiveNdjsonCodec.forEachRecord(decryptingStream) { record ->
                            records.add(record)
                        }
                    }
                }
                return records
            }

            // 1. Unfiltered backup: verifies short-circuit, unconditional PROTOCOL_SMS -> MMS fallback, unresolved fallback, and order
            configRepo.updateContentSelection(BackupContentSelection())
            val fullReport = orchestrator.runBackupNow(nowMs - 60_000L)
            val fullRecords = readRecords(fullReport.safResult.writtenEntry.name)

            val fullStarred = fullRecords.filterIsInstance<NdjsonArchiveRecord.StarredMessage>().map { it.record }
            val fullPinned = fullRecords.filterIsInstance<NdjsonArchiveRecord.PinnedMessage>().map { it.record }
            val fullOverrides = fullRecords.filterIsInstance<NdjsonArchiveRecord.SingleMessageOverride>().map { it.record }

            assertEquals(5, fullStarred.size)
            assertEquals(5, fullPinned.size)
            assertEquals(5, fullOverrides.size)

            // Verify emission order: all StarredMessage -> all PinnedMessage -> all SingleMessageOverride
            val lastStarredIdx = fullRecords.indexOfLast { it is NdjsonArchiveRecord.StarredMessage }
            val firstPinnedIdx = fullRecords.indexOfFirst { it is NdjsonArchiveRecord.PinnedMessage }
            val lastPinnedIdx = fullRecords.indexOfLast { it is NdjsonArchiveRecord.PinnedMessage }
            val firstOverrideIdx = fullRecords.indexOfFirst { it is NdjsonArchiveRecord.SingleMessageOverride }
            assertTrue(lastStarredIdx < firstPinnedIdx)
            assertTrue(lastPinnedIdx < firstOverrideIdx)

            // Canonical fingerprint short-circuit preserves pre-existing fingerprint and protocol across all 3 types
            val starredCanonical = fullStarred.single { it.messageId == "sms:1" }
            assertEquals("canonical-fp-starred-1", starredCanonical.messageFingerprint)
            assertEquals("CUSTOM_PROTO", starredCanonical.protocol)

            val pinnedCanonical = fullPinned.single { it.messageId == "sms:1" }
            assertEquals("canonical-fp-pinned-1", pinnedCanonical.messageFingerprint)
            assertEquals("CUSTOM_PROTO", pinnedCanonical.protocol)
            assertEquals("addr:already-set", pinnedCanonical.normalizedAddressKey)

            val overrideCanonical = fullOverrides.single { it.messageId == "sms:1" }
            assertEquals("canonical-fp-override-1", overrideCanonical.messageFingerprint)
            assertEquals("CUSTOM_PROTO", overrideCanonical.protocol)

            // Unconditional PROTOCOL_SMS -> MMS fallback (explicit "sms:101" resolves to MMS 101's fingerprint and PROTOCOL_MMS)
            val mms101Fp = fullStarred.single { it.messageId == "mms:101" }.messageFingerprint
            assertNotNull(mms101Fp)

            val starredFallback = fullStarred.single { it.messageId == "sms:101" }
            assertEquals(mms101Fp, starredFallback.messageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_MMS, starredFallback.protocol)

            val pinnedFallback = fullPinned.single { it.messageId == "sms:101" }
            assertEquals(mms101Fp, pinnedFallback.messageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_MMS, pinnedFallback.protocol)
            assertEquals("addr:+14155550101", pinnedFallback.normalizedAddressKey)

            val overrideFallback = fullOverrides.single { it.messageId == "sms:101" }
            assertEquals(mms101Fp, overrideFallback.messageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_MMS, overrideFallback.protocol)

            // Unresolved ID keeps null fingerprint and falls back to parsed protocol
            val starredUnresolved = fullStarred.single { it.messageId == "sms:999" }
            assertNull(starredUnresolved.messageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, starredUnresolved.protocol)

            val pinnedUnresolved = fullPinned.single { it.messageId == "sms:999" }
            assertNull(pinnedUnresolved.messageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, pinnedUnresolved.protocol)

            val overrideUnresolved = fullOverrides.single { it.messageId == "sms:999" }
            assertNull(overrideUnresolved.messageFingerprint)
            assertEquals(CanonicalMessageIdCodec.PROTOCOL_SMS, overrideUnresolved.protocol)

            // 2. Scoped backup (last 30 days + thread 10 only): excludes sms:2 (out of scope), sms:999 (unresolved), and sms:101 (non-ambiguous prefix not in exportedSmsProviderIds)
            configRepo.updateContentSelection(
                BackupContentSelection(
                    includeMmsAttachments = true,
                    dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                    includedThreadIds = setOf(10L),
                ),
            )
            val scopedReport = orchestrator.runBackupNow(nowMs)
            val scopedRecords = readRecords(scopedReport.safResult.writtenEntry.name)

            val scopedStarred = scopedRecords.filterIsInstance<NdjsonArchiveRecord.StarredMessage>().map { it.record }
            val scopedPinned = scopedRecords.filterIsInstance<NdjsonArchiveRecord.PinnedMessage>().map { it.record }
            val scopedOverrides = scopedRecords.filterIsInstance<NdjsonArchiveRecord.SingleMessageOverride>().map { it.record }

            assertEquals(setOf("sms:1", "mms:101"), scopedStarred.map { it.messageId }.toSet())
            assertEquals(setOf("sms:1", "mms:101"), scopedPinned.map { it.messageId }.toSet())
            assertEquals(setOf("sms:1", "mms:101"), scopedOverrides.map { it.messageId }.toSet())
            assertEquals("addr:+14155550101", scopedPinned.single { it.messageId == "mms:101" }.normalizedAddressKey)
        }
}

internal class FakeTelephonyEstimateProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val uriText = uri.toString()
        return when {
            uriText.startsWith("content://sms") -> {
                val cursor =
                    MatrixCursor(
                        arrayOf(
                            Telephony.Sms.THREAD_ID,
                            Telephony.Sms.ADDRESS,
                            Telephony.Sms.DATE,
                            Telephony.Sms.DATE_SENT,
                        ),
                    )
                smsRows.forEach { cursor.addRow(it) }
                cursor
            }
            uriText.endsWith("/part") -> {
                val mmsId = uri.pathSegments.getOrNull(0)?.toLongOrNull() ?: -1L
                val cursor =
                    MatrixCursor(
                        arrayOf(
                            Telephony.Mms.Part._ID,
                            Telephony.Mms.Part.CONTENT_TYPE,
                            Telephony.Mms.Part._DATA,
                            Telephony.Mms.Part.TEXT,
                        ),
                    )
                partRowsByMmsId[mmsId].orEmpty().forEach { cursor.addRow(it) }
                cursor
            }
            uriText.startsWith("content://mms") -> {
                val cursor =
                    MatrixCursor(
                        arrayOf(
                            Telephony.Mms._ID,
                            Telephony.Mms.THREAD_ID,
                            Telephony.Mms.DATE,
                            Telephony.Mms.MESSAGE_SIZE,
                        ),
                    )
                mmsRows.forEach { cursor.addRow(it) }
                cursor
            }
            else -> MatrixCursor(emptyArray())
        }
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        var smsRows: List<Array<Any?>> = emptyList()
        var mmsRows: List<Array<Any?>> = emptyList()
        var partRowsByMmsId: Map<Long, List<Array<Any?>>> = emptyMap()
    }
}

private data class ScopedOrganizationFixtures(
    val starredMessages: List<StarredMessageBackupRecord> = emptyList(),
    val pinnedMessages: List<PinnedMessageBackupRecord> = emptyList(),
    val singleMessageOverrides: List<SingleMessageOverrideBackupRecord> = emptyList(),
    val threadAddressKeys: Map<Long, String> = emptyMap(),
)

private class ScopedBackupFakeConfigRepository(
    private val smsList: List<SmsMessageRecord>,
    private val threadBySmsId: Map<Long, Long>,
    private val mmsList: List<MmsMessageBackupSource>,
    private var safConfig: SafFolderConfig?,
    private val organizationFixtures: ScopedOrganizationFixtures = ScopedOrganizationFixtures(),
) : BackupConfigRepository {
    private var driveStatus = DriveSyncStatus()
    private var scheduleConfig = BackupScheduleConfig(keepLastN = 5)
    private var contentSelection = BackupContentSelection()
    private var passphrase = "test-passphrase-123".toCharArray()
    private val recoveryKey = RecoveryKey.generate().printableCode

    override fun getSafFolderConfig(): SafFolderConfig? = safConfig

    override fun updateSafFolderConfig(config: SafFolderConfig?) {
        safConfig = config
    }

    override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        driveStatus = status
    }

    override fun getScheduleConfig(): BackupScheduleConfig = scheduleConfig

    override fun updateScheduleConfig(config: BackupScheduleConfig) {
        scheduleConfig = config
    }

    override fun getContentSelection(): BackupContentSelection = contentSelection

    override fun updateContentSelection(selection: BackupContentSelection) {
        contentSelection = selection
    }

    override fun getPassphraseChars(): CharArray = passphrase.copyOf()

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveAccessToken(): String? = null

    override fun updateDriveAccessToken(token: String?) = Unit

    override fun isUnmeteredWifiConnected(): Boolean = false

    override fun isNetworkAvailable(): Boolean = false

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
        BackupPayload(createdAtEpochMs = nowEpochMs, messages = smsList)

    override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource =
        object : StreamingBackupDataSource {
            override val createdAtEpochMs: Long = nowEpochMs

            override fun smsMessages(): Flow<SmsMessageRecord> = smsList.asFlow()

            override fun smsThreadId(providerMessageId: Long): Long? = threadBySmsId[providerMessageId]

            override fun mmsMessages(): Flow<MmsMessageBackupSource> = mmsList.asFlow()

            override fun starredMessages(): Flow<StarredMessageBackupRecord> = organizationFixtures.starredMessages.asFlow()

            override fun pinnedMessages(): Flow<PinnedMessageBackupRecord> = organizationFixtures.pinnedMessages.asFlow()

            override fun singleMessageOverrides(): Flow<SingleMessageOverrideBackupRecord> =
                organizationFixtures.singleMessageOverrides.asFlow()

            override fun resolveThreadNormalizedAddressKey(threadId: Long): String? = organizationFixtures.threadAddressKeys[threadId]
        }
}
