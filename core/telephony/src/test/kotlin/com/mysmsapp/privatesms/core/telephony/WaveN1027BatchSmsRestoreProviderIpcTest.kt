package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.OperationApplicationException
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.RemoteException
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.listStoredCiphertextFiles
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1027BatchSmsRestoreProviderIpcTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var vaultFilesDir: File
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private lateinit var reconciler: TelephonySyncReconciler
    private var clockMillis: Long = 1_767_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        dao = database.vaultTrashDao()
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        vaultFilesDir = tempFolder.newFolder("vault_files")
        crypto = TinkStreamingAttachmentCrypto(vaultFilesDir, EphemeralAesGcmKeyWrapper())
        val baseStateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = provider,
                stateMachine = baseStateMachine,
                clockMillis = { clockMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun androidGateway_16SmsSingleThreadChunk_usesAtMost1ThreadLookup1ApplyBatchAnd1BatchRead() =
        runTest {
            val threadProvider = Robolectric.setupContentProvider(RecordingThreadIdContentProvider::class.java, "mms-sms")
            val smsProvider = Robolectric.setupContentProvider(RecordingBatchSmsContentProvider::class.java, "sms")
            val gateway = AndroidTelephonyProviderGateway(context)

            repeat(16) { idx ->
                provider.seedSms(
                    address = "+15551110001",
                    body = "Single-thread SMS #$idx",
                    dateMillis = clockMillis + idx,
                )
            }
            reconciler.reconcileWithProvider()
            val metaIds = dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED).map { it.messageMetaId }
            assertEquals(16, metaIds.size)

            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
            ).lockToVault(metaIds)

            val androidStateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = gateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                )

            val restored = androidStateMachine.unvaultToInbox(metaIds)
            assertEquals(16, restored.size)
            assertEquals(1, threadProvider.threadLookupCount.get())
            assertEquals(1, smsProvider.applyBatchCount.get())
            assertEquals(0, smsProvider.singleInsertCount.get())
            assertEquals(1, smsProvider.queryCount.get())
            assertEquals(16, smsProvider.storedRows.size)
            assertTrue(restored.all { it.storageState == MessageStorageState.PROVIDER_BACKED })

            // Verify thread-ID memoization is per-batch and NOT cached across separate insertSmsBatch calls.
            val secondBatch =
                listOf(
                    sampleSmsEnvelope("+15551110001", "Separate call 1"),
                    sampleSmsEnvelope("+15551110002", "Separate call 2"),
                    sampleSmsEnvelope("+15551110001", "Separate call 3"),
                )
            gateway.insertSmsBatch(secondBatch)
            // 2 unique recipients in secondBatch -> +2 thread lookups (total 3).
            assertEquals(3, threadProvider.threadLookupCount.get())
            assertEquals(2, smsProvider.applyBatchCount.get())
        }

    @Test
    fun androidGateway_insertSmsBatch_fallsBackToInsertSmsOnBatchFailuresWithoutDuplicates() {
        Robolectric.setupContentProvider(RecordingThreadIdContentProvider::class.java, "mms-sms")
        val smsProvider = Robolectric.setupContentProvider(RecordingBatchSmsContentProvider::class.java, "sms")
        val gateway = AndroidTelephonyProviderGateway(context)
        val envelopes =
            listOf(
                sampleSmsEnvelope("+15552220001", "Fallback body 1"),
                sampleSmsEnvelope("+15552220001", "Fallback body 2"),
                sampleSmsEnvelope("+15552220002", "Fallback body 3"),
            )

        // 1. UnsupportedOperationException -> falls back to 3 per-row inserts, 0 duplicates
        smsProvider.reset()
        smsProvider.applyBatchFailureMode = RecordingBatchSmsContentProvider.FailureMode.UNSUPPORTED_OPERATION
        val unsupportedResults = gateway.insertSmsBatch(envelopes)
        assertEquals(3, unsupportedResults.size)
        assertEquals(1, smsProvider.applyBatchCount.get())
        assertEquals(3, smsProvider.singleInsertCount.get())
        assertEquals(3, smsProvider.storedRows.size)
        assertEquals(envelopes.map { it.body }, smsProvider.storedRows.values.map { it.getAsString(Telephony.Sms.BODY) })

        // 2. OperationApplicationException -> falls back to 3 per-row inserts, 0 duplicates
        smsProvider.reset()
        smsProvider.applyBatchFailureMode = RecordingBatchSmsContentProvider.FailureMode.OPERATION_APPLICATION
        val opAppResults = gateway.insertSmsBatch(envelopes)
        assertEquals(3, opAppResults.size)
        assertEquals(1, smsProvider.applyBatchCount.get())
        assertEquals(3, smsProvider.singleInsertCount.get())
        assertEquals(3, smsProvider.storedRows.size)

        // 3. RemoteException -> falls back to 3 per-row inserts, 0 duplicates
        smsProvider.reset()
        smsProvider.applyBatchFailureMode = RecordingBatchSmsContentProvider.FailureMode.REMOTE_EXCEPTION
        val remoteResults = gateway.insertSmsBatch(envelopes)
        assertEquals(3, remoteResults.size)
        assertEquals(1, smsProvider.applyBatchCount.get())
        assertEquals(3, smsProvider.singleInsertCount.get())
        assertEquals(3, smsProvider.storedRows.size)

        // 4. Incomplete/null URIs -> keeps valid URIs from applyBatch and falls back ONLY for missing ones (no duplicates)
        smsProvider.reset()
        smsProvider.applyBatchFailureMode = RecordingBatchSmsContentProvider.FailureMode.PARTIAL_NULL_URIS
        val partialResults = gateway.insertSmsBatch(envelopes)
        assertEquals(3, partialResults.size)
        assertEquals(1, smsProvider.applyBatchCount.get())
        assertEquals(2, smsProvider.singleInsertCount.get())
        assertEquals(3, smsProvider.storedRows.size)
        assertEquals(3, partialResults.map { it.providerId }.distinct().size)
    }

    @Test
    fun batchVerificationFailure_missingSmsCommitsVerifiedOnlyAndPreservesFailedArchive() =
        runTest {
            val sms1 = provider.seedSms("+15553330001", "SMS 1 verified", dateMillis = clockMillis + 1)
            val sms2 = provider.seedSms("+15553330002", "SMS 2 missing on readback", dateMillis = clockMillis + 2)
            val sms3 = provider.seedSms("+15553330003", "SMS 3 verified", dateMillis = clockMillis + 3)
            reconciler.reconcileWithProvider()
            val m1 = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
            val m2 = dao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
            val m3 = dao.findByProviderMessage(MessageProtocol.SMS, sms3)!!.messageMetaId

            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
            ).lockToVault(listOf(m1, m2, m3))

            val partialVerifyGateway =
                object : TelephonyProviderGateway by provider {
                    override fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> =
                        provider.readSmsEnvelopesByIds(providerSmsIds).filter { it.body != "SMS 2 missing on readback" }
                }

            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = partialVerifyGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                )

            try {
                stateMachine.unvaultToInbox(listOf(m1, m2, m3))
                fail("Expected VaultTrashTransitionException when batch SMS verification misses an inserted row")
            } catch (e: VaultTrashTransitionException) {
                assertTrue(e.message.orEmpty().contains("Post-restore verification failed: SMS"))
            }

            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(m1)?.storageState)
            assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(m2)?.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(m3)?.storageState)
            assertNotNull(dao.getArchivedSms(m2))
        }

    @Test
    fun batchVerificationFailure_mismatchedMmsAddressCountDeletesUnverifiedMmsAndPreservesArchives() =
        runTest {
            val mms1 = seedGroupMms("MMS 1 verified", dateSeconds = (clockMillis / 1000L) + 1)
            val mms2 = seedGroupMms("MMS 2 bad address count", dateSeconds = (clockMillis / 1000L) + 2)
            reconciler.reconcileWithProvider()
            val m1 = dao.findByProviderMessage(MessageProtocol.MMS, mms1)!!.messageMetaId
            val m2 = dao.findByProviderMessage(MessageProtocol.MMS, mms2)!!.messageMetaId

            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
            ).lockToVault(listOf(m1, m2))
            assertEquals(2, listStoredCiphertextFiles(vaultFilesDir).size)

            val deletedMmsIds = mutableListOf<Long>()
            val failingMmsVerifyGateway =
                object : TelephonyProviderGateway by provider {
                    override fun readMmsRecordsByIds(providerPduIds: Collection<Long>): List<ProviderMmsRecord> =
                        provider.readMmsRecordsByIds(providerPduIds).map { record ->
                            if (record.pdu.subject == "MMS 2 bad address count") {
                                record.copy(addresses = record.addresses.take(1))
                            } else {
                                record
                            }
                        }

                    override fun deleteMms(providerPduId: Long): Boolean {
                        deletedMmsIds += providerPduId
                        return provider.deleteMms(providerPduId)
                    }
                }

            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = failingMmsVerifyGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                )

            try {
                stateMachine.unvaultToInbox(listOf(m1, m2))
                fail("Expected VaultTrashTransitionException when batch MMS verification detects mismatched address count")
            } catch (e: VaultTrashTransitionException) {
                assertTrue(e.message.orEmpty().contains("Post-restore verification failed for MMS"))
            }

            assertEquals(1, deletedMmsIds.size)
            assertEquals(1, provider.currentMmsPduCount())
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(m1)?.storageState)
            assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(m2)?.storageState)
            assertNotNull(dao.getArchivedMmsPdu(m2))
            assertEquals(1, listStoredCiphertextFiles(vaultFilesDir).size)
        }

    @Test
    fun mixedSmsAndMmsChunk_preservesOrderCallbacksAndUsesBatchedApis() =
        runTest {
            val s1 = provider.seedSms("+15554440001", "Mixed SMS 1", dateMillis = clockMillis + 1)
            val m1Pdu = seedGroupMms("Mixed MMS 1", dateSeconds = (clockMillis / 1000L) + 2)
            val s2 = provider.seedSms("+15554440001", "Mixed SMS 2", dateMillis = clockMillis + 3)
            val m2Pdu = seedGroupMms("Mixed MMS 2", dateSeconds = (clockMillis / 1000L) + 4)
            reconciler.reconcileWithProvider()

            val metaIds =
                listOf(
                    dao.findByProviderMessage(MessageProtocol.SMS, s1)!!.messageMetaId,
                    dao.findByProviderMessage(MessageProtocol.MMS, m1Pdu)!!.messageMetaId,
                    dao.findByProviderMessage(MessageProtocol.SMS, s2)!!.messageMetaId,
                    dao.findByProviderMessage(MessageProtocol.MMS, m2Pdu)!!.messageMetaId,
                )

            VaultTrashStateMachine(
                dao = dao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
            ).lockToVault(metaIds)

            val countingGateway = CountingRestoreGateway(provider)
            val interceptedOrder = mutableListOf<Long>()
            val restoredHookRecords = mutableListOf<MessageMetaRecord>()
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = countingGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                    databaseCommitInterceptor = DatabaseCommitInterceptor { _, metaId -> interceptedOrder += metaId },
                    providerRestoreSyncHook = ProviderRestoreSyncHook { records -> restoredHookRecords += records },
                )

            val restored = stateMachine.unvaultToInbox(metaIds)
            assertEquals(metaIds, restored.map { it.messageMetaId })
            assertEquals(metaIds, interceptedOrder)
            assertEquals(metaIds, restoredHookRecords.map { it.messageMetaId })
            assertEquals(1, countingGateway.insertSmsBatchCalls.get())
            assertEquals(0, countingGateway.insertSmsSingleCalls.get())
            assertEquals(1, countingGateway.readSmsBatchCalls.get())
            assertEquals(0, countingGateway.readSmsSingleCalls.get())
            assertEquals(1, countingGateway.insertMmsBatchCalls.get())
            assertEquals(0, countingGateway.insertMmsCalls.get())
            assertEquals(1, countingGateway.readMmsBatchCalls.get())
            assertEquals(0, countingGateway.readMmsSingleCalls.get())
        }

    @Test
    fun benchmark200MessageBulkRestore_sharplyReducesProviderInteractionsVsPerItemBaseline() =
        runTest {
            val allMetaIds = seed200SmsMessagesAcross20Threads()
            assertEquals(200, allMetaIds.size)

            val baseMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                )
            baseMachine.lockToVault(allMetaIds)

            // 1. Measure batched bulk restore on AospSimulatingTelephonyProvider
            val countingGateway = CountingRestoreGateway(provider)
            val batchedMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = countingGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                )
            val batchedBefore = provider.totalInteractionsCount
            val batchedStartNanos = System.nanoTime()
            val batchedRestored = batchedMachine.unvaultToInbox(allMetaIds)
            val batchedElapsedMs = (System.nanoTime() - batchedStartNanos) / 1_000_000.0
            val batchedInteractions = provider.totalInteractionsCount - batchedBefore
            assertEquals(200, batchedRestored.size)

            // 2. Re-vault and measure sequential per-item baseline (pre-Wave N1027 behavior)
            baseMachine.lockToVault(allMetaIds)
            val sequentialBaselineGateway =
                object : TelephonyProviderGateway by provider {
                    override fun insertSmsBatch(envelopes: List<SmsEnvelope>): List<InsertedProviderMessage> =
                        envelopes.map { provider.insertSms(it) }

                    override fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> =
                        providerSmsIds.mapNotNull { provider.readSmsEnvelope(it) }
                }
            val baselineMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = sequentialBaselineGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                )
            val baselineBefore = provider.totalInteractionsCount
            val baselineStartNanos = System.nanoTime()
            val baselineRestored = baselineMachine.unvaultToInbox(allMetaIds)
            val baselineElapsedMs = (System.nanoTime() - baselineStartNanos) / 1_000_000.0
            val baselineInteractions = provider.totalInteractionsCount - baselineBefore
            assertEquals(200, baselineRestored.size)

            println(
                "BENCHMARK [WaveN1027 200-SMS bulk unvault]: " +
                    "baselineInteractions=$baselineInteractions (${"%.2f".format(baselineElapsedMs)} ms) -> " +
                    "batchedInteractions=$batchedInteractions (${"%.2f".format(batchedElapsedMs)} ms)",
            )

            // 200 SMS / 16 per chunk = 13 chunks -> 13 insertSmsBatch + 13 readSmsEnvelopesByIds = 26 interactions
            // vs 200 insertSms + 200 readSmsEnvelope = 400 interactions on baseline.
            assertEquals(13, countingGateway.insertSmsBatchCalls.get())
            assertEquals(0, countingGateway.insertSmsSingleCalls.get())
            assertEquals(13, countingGateway.readSmsBatchCalls.get())
            assertEquals(0, countingGateway.readSmsSingleCalls.get())
            assertEquals(400, baselineInteractions)
            assertEquals(26, batchedInteractions)
            assertTrue(
                "Expected batched interactions ($batchedInteractions) to be at least 10x lower than baseline ($baselineInteractions)",
                batchedInteractions * 10 < baselineInteractions,
            )
        }

    private suspend fun seed200SmsMessagesAcross20Threads(): List<Long> {
        for (threadIdx in 1..20) {
            val address = "+1555900%04d".format(threadIdx)
            for (msgIdx in 1..10) {
                provider.seedSms(
                    address = address,
                    body = "Bench thread $threadIdx msg $msgIdx",
                    dateMillis = clockMillis + threadIdx * 1000L + msgIdx,
                )
            }
        }
        reconciler.reconcileWithProvider()
        return dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED).map { it.messageMetaId }
    }

    private fun seedGroupMms(
        subject: String,
        dateSeconds: Long,
    ): Long =
        provider.seedGroupMms(
            subject = subject,
            addresses =
                listOf(
                    MmsAddressEntry(0, "+15556660001", MmsAddressEntry.PDU_HEADER_FROM),
                    MmsAddressEntry(1, "+15556660002", MmsAddressEntry.PDU_HEADER_TO),
                ),
            parts =
                listOf(
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 0,
                        contentType = "text/plain",
                        fileName = "body.txt",
                        textContent = "Text for $subject",
                    ),
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 1,
                        contentType = "image/jpeg",
                        fileName = "photo.jpg",
                        binaryBytes = ByteArray(1024) { idx -> (idx % 251).toByte() },
                    ),
                ),
            dateSeconds = dateSeconds,
        )

    private fun sampleSmsEnvelope(
        address: String,
        body: String,
    ): SmsEnvelope =
        SmsEnvelope(
            originalProviderId = 1L,
            originalThreadId = 42L,
            address = address,
            body = body,
            dateMillis = clockMillis,
            dateSentMillis = clockMillis - 1000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            read = true,
            seen = true,
            status = 0,
            subject = null,
            serviceCenter = "+15550000000",
            protocolId = 0,
            replyPathPresent = false,
            locked = false,
            subId = 1,
            errorCode = 0,
            creator = "com.mysmsapp.privatesms",
        )

    private class CountingRestoreGateway(
        private val delegate: AospSimulatingTelephonyProvider,
    ) : TelephonyProviderGateway by delegate {
        val insertSmsSingleCalls = AtomicInteger(0)
        val insertSmsBatchCalls = AtomicInteger(0)
        val readSmsSingleCalls = AtomicInteger(0)
        val readSmsBatchCalls = AtomicInteger(0)
        val insertMmsCalls = AtomicInteger(0)
        val insertMmsBatchCalls = AtomicInteger(0)
        val readMmsSingleCalls = AtomicInteger(0)
        val readMmsBatchCalls = AtomicInteger(0)

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
            insertSmsSingleCalls.incrementAndGet()
            return delegate.insertSms(envelope)
        }

        override fun insertSmsBatch(envelopes: List<SmsEnvelope>): List<InsertedProviderMessage> {
            insertSmsBatchCalls.incrementAndGet()
            return delegate.insertSmsBatch(envelopes)
        }

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? {
            readSmsSingleCalls.incrementAndGet()
            return delegate.readSmsEnvelope(providerSmsId)
        }

        override fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> {
            readSmsBatchCalls.incrementAndGet()
            return delegate.readSmsEnvelopesByIds(providerSmsIds)
        }

        override fun insertMms(
            envelope: com.mysmsapp.privatesms.core.model.MmsEnvelope,
            writeBinaryPart: (com.mysmsapp.privatesms.core.model.MmsPartEntry, java.io.OutputStream) -> Unit,
        ): InsertedProviderMessage {
            insertMmsCalls.incrementAndGet()
            return delegate.insertMms(envelope, writeBinaryPart)
        }

        override fun insertMmsBatch(items: List<MmsBatchInsertItem>): List<InsertedProviderMessage> {
            insertMmsBatchCalls.incrementAndGet()
            return delegate.insertMmsBatch(items)
        }

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? {
            readMmsSingleCalls.incrementAndGet()
            return delegate.readMmsRecord(providerPduId)
        }

        override fun readMmsRecordsByIds(providerPduIds: Collection<Long>): List<ProviderMmsRecord> {
            readMmsBatchCalls.incrementAndGet()
            return delegate.readMmsRecordsByIds(providerPduIds)
        }
    }

    class RecordingThreadIdContentProvider : ContentProvider() {
        val threadLookupCount = AtomicInteger(0)
        private val nextThreadId = AtomicLong(500L)
        private val threadIdsByRecipient = linkedMapOf<String, Long>()

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            threadLookupCount.incrementAndGet()
            val recipients = uri.getQueryParameters("recipient").sorted().joinToString("|")
            val threadId = threadIdsByRecipient.getOrPut(recipients) { nextThreadId.incrementAndGet() }
            return MatrixCursor(arrayOf("_id")).apply {
                addRow(arrayOf(threadId))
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
    }

    class RecordingBatchSmsContentProvider : ContentProvider() {
        enum class FailureMode {
            NONE,
            UNSUPPORTED_OPERATION,
            OPERATION_APPLICATION,
            REMOTE_EXCEPTION,
            PARTIAL_NULL_URIS,
        }

        val applyBatchCount = AtomicInteger(0)
        val singleInsertCount = AtomicInteger(0)
        val queryCount = AtomicInteger(0)
        val storedRows = linkedMapOf<Long, ContentValues>()
        var applyBatchFailureMode: FailureMode = FailureMode.NONE
        private val nextId = AtomicLong(2000L)

        fun reset() {
            applyBatchCount.set(0)
            singleInsertCount.set(0)
            queryCount.set(0)
            storedRows.clear()
            applyBatchFailureMode = FailureMode.NONE
        }

        override fun onCreate(): Boolean = true

        override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
            applyBatchCount.incrementAndGet()
            when (applyBatchFailureMode) {
                FailureMode.NONE -> {
                    return Array(operations.size) { idx ->
                        val values = operations[idx].resolveValueBackReferences(emptyArray(), 0)
                        val id = nextId.incrementAndGet()
                        storedRows[id] = ContentValues(values)
                        ContentProviderResult(ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id))
                    }
                }
                FailureMode.UNSUPPORTED_OPERATION -> throw UnsupportedOperationException("Simulated OEM unsupported applyBatch")
                FailureMode.OPERATION_APPLICATION -> throw OperationApplicationException("Simulated applyBatch failure")
                FailureMode.REMOTE_EXCEPTION -> throw RemoteException("Simulated Binder RemoteException")
                FailureMode.PARTIAL_NULL_URIS -> {
                    val firstValues = operations[0].resolveValueBackReferences(emptyArray(), 0)
                    val firstId = nextId.incrementAndGet()
                    storedRows[firstId] = ContentValues(firstValues)
                    return arrayOf(
                        ContentProviderResult(ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, firstId)),
                        ContentProviderResult(0),
                    )
                }
            }
        }

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            singleInsertCount.incrementAndGet()
            val id = nextId.incrementAndGet()
            storedRows[id] = ContentValues(values ?: ContentValues())
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            queryCount.incrementAndGet()
            val cursor = MatrixCursor(SMS_QUERY_COLUMNS)
            val requestedIds = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet()
            for ((id, values) in storedRows) {
                if (requestedIds != null && id !in requestedIds) continue
                cursor.addRow(buildSmsCursorRow(id, values))
            }
            return cursor
        }

        private fun buildSmsCursorRow(
            id: Long,
            values: ContentValues,
        ): Array<Any?> =
            arrayOf(
                id,
                values.get(Telephony.Sms.THREAD_ID) ?: 0L,
                values.get(Telephony.Sms.ADDRESS) ?: "",
                values.get(Telephony.Sms.BODY) ?: "",
                values.get(Telephony.Sms.DATE) ?: 0L,
                values.get(Telephony.Sms.DATE_SENT) ?: 0L,
                values.get(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
                values.get(Telephony.Sms.READ) ?: 1,
                values.get(Telephony.Sms.SEEN) ?: 1,
                values.get(Telephony.Sms.STATUS) ?: 0,
                values.get(Telephony.Sms.SUBJECT),
                values.get(Telephony.Sms.SERVICE_CENTER),
                values.get(Telephony.Sms.PROTOCOL),
                values.get(Telephony.Sms.REPLY_PATH_PRESENT) ?: 0,
                values.get(Telephony.Sms.LOCKED) ?: 0,
                values.get(Telephony.Sms.SUBSCRIPTION_ID) ?: -1,
                values.get(Telephony.Sms.ERROR_CODE) ?: 0,
                values.get(Telephony.Sms.CREATOR),
            )

        companion object {
            private val SMS_QUERY_COLUMNS =
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.DATE_SENT,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.READ,
                    Telephony.Sms.SEEN,
                    Telephony.Sms.STATUS,
                    Telephony.Sms.SUBJECT,
                    Telephony.Sms.SERVICE_CENTER,
                    Telephony.Sms.PROTOCOL,
                    Telephony.Sms.REPLY_PATH_PRESENT,
                    Telephony.Sms.LOCKED,
                    Telephony.Sms.SUBSCRIPTION_ID,
                    Telephony.Sms.ERROR_CODE,
                    Telephony.Sms.CREATOR,
                )
        }

        override fun getType(uri: Uri): String? = null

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
    }
}
