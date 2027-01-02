package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneProviderIdProjection
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsPartDescriptor
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupPlaintextSupport
import com.mysmsapp.privatesms.feature.backup.worker.TelephonySuppressionFilter
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1429BackupWorkerPerfAndDedupTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: MinimalTelephonyProvider
    private lateinit var mmsProvider: MinimalTelephonyProvider

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        smsProvider = MinimalTelephonyProvider(isSms = true)
        mmsProvider = MinimalTelephonyProvider(isSms = false)
        ShadowContentResolver.registerProviderInternal(Telephony.Sms.CONTENT_URI.authority!!, smsProvider)
        ShadowContentResolver.registerProviderInternal(Telephony.Mms.CONTENT_URI.authority!!, mmsProvider)
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun telephonySuppressionFilter_usesProjectedQueryPreservesFailClosedAndCancellation() =
        runBlocking {
            seedSuppressionDataset()
            val counterDao = CountingSuppressionVaultTrashDao(database.vaultTrashDao())
            val spiedDb = spyk(database).also { every { it.vaultTrashDao() } returns counterDao }

            val filter = TelephonySuppressionFilter.loadFromDatabase(spiedDb)

            assertFalse(filter.failClosed)
            assertEquals(setOf(101L), filter.suppressedSmsProviderIds)
            assertEquals(setOf(201L), filter.suppressedMmsProviderIds)
            assertEquals(setOf(90L), filter.vaultedThreadIds)
            assertEquals(1, counterDao.projectedTombstoneCalls.get())
            assertEquals(0, counterDao.allTombstonesCalls.get())
            assertEquals(1, counterDao.allVaultedThreadsCalls.get())

            val failingDao =
                object : VaultTrashDao by database.vaultTrashDao() {
                    override suspend fun getSuppressionTombstoneProviderIds(): List<SuppressionTombstoneProviderIdProjection> =
                        error("simulated db failure")
                }
            val failingDb = spyk(database).also { every { it.vaultTrashDao() } returns failingDao }
            assertEquals(TelephonySuppressionFilter.FAIL_CLOSED, TelephonySuppressionFilter.loadFromDatabase(failingDb))

            val cancellingDao =
                object : VaultTrashDao by database.vaultTrashDao() {
                    override suspend fun getSuppressionTombstoneProviderIds(): List<SuppressionTombstoneProviderIdProjection> =
                        throw CancellationException("cancelled")
                }
            val cancellingDb = spyk(database).also { every { it.vaultTrashDao() } returns cancellingDao }
            var caughtCancellation = false
            try {
                TelephonySuppressionFilter.loadFromDatabase(cancellingDb)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
            assertTrue("CancellationException must propagate", caughtCancellation)
        }

    @Test
    fun encryptedBackupSession_reusesCachedSnapshotsAndStreamsTombstonesInPages() =
        runBlocking {
            seedSuppressionDataset()
            database.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = 10L,
                    messageId = "sms:100",
                    previewText = "Public pinned",
                    messageTimestampEpochMillis = BASE_TS,
                    pinnedAtEpochMillis = BASE_TS + 10L,
                ),
            )
            val counterDao = CountingSuppressionVaultTrashDao(database.vaultTrashDao())
            val spiedDb = spyk(database).also { every { it.vaultTrashDao() } returns counterDao }
            val dataSource = createDataSource(spiedDb)

            val sms = dataSource.smsMessages().toList()
            val mms = dataSource.mmsMessages().toList()
            val pinned = dataSource.pinnedMessages().toList()
            val vaulted = dataSource.vaultedThreads().toList()
            val tombstones = dataSource.suppressionTombstones().toList()

            assertEquals(listOf(100L), sms.map { it.providerMessageId })
            assertEquals(listOf("mms-200"), mms.map { it.messageId })
            assertEquals(1, pinned.size)
            assertEquals(1, vaulted.size)
            assertEquals(2, tombstones.size)
            assertEquals(1, counterDao.projectedTombstoneCalls.get())
            assertEquals(0, counterDao.allTombstonesCalls.get())
            assertEquals(1, counterDao.allVaultedThreadsCalls.get())
            assertTrue("Expected paged tombstone query", counterDao.pagedTombstonesCalls.get() >= 1)

            dataSource.close()
            dataSource.vaultedThreads().toList()
            assertEquals("close() must clear cached vaulted threads", 2, counterDao.allVaultedThreadsCalls.get())
        }

    @Test
    fun plaintextExportSession_sharesFilterAcrossCountSmsAndMmsAndWatermarkBypassesCache() =
        runBlocking {
            seedSuppressionDataset()
            val counterDao = CountingSuppressionVaultTrashDao(database.vaultTrashDao())
            val spiedDb = spyk(database).also { every { it.vaultTrashDao() } returns counterDao }
            val dataSource = createDataSource(spiedDb)

            val count =
                dataSource.countPlaintextExportMessages(
                    includeMms = true,
                    includeVaultAndTrash = false,
                    dateRangeFilter = null,
                    isRealVaultExportAuthorized = { false },
                    threadId = null,
                    includedThreadIds = emptySet(),
                )
            val sms = dataSource.smsMessagesForPlaintextExport(PlaintextExportQueryFilter()).toList()
            val mms = dataSource.mmsMessagesForPlaintextExport(PlaintextExportQueryFilter()).toList()

            assertEquals(2, count)
            assertEquals(listOf(100L), sms.map { it.providerMessageId })
            assertEquals(listOf("mms-200"), mms.map { it.messageId })
            assertEquals(1, counterDao.projectedTombstoneCalls.get())
            assertEquals(0, counterDao.allTombstonesCalls.get())
            assertEquals(1, counterDao.allVaultedThreadsCalls.get())

            dataSource.computeLightweightChangeWatermark(BackupContentSelection())
            dataSource.smsMessagesForPlaintextExport(PlaintextExportQueryFilter()).toList()
            assertEquals("Watermark mode must clear session suppression cache", 2, counterDao.projectedTombstoneCalls.get())
        }

    @Test
    fun loadFilteredHiddenMetas_handlesEmptyIntersectionThreadScopePaginationAndCancellation() =
        runBlocking {
            seedHiddenSmsAndMmsMetas(countPerProtocol = 5)
            val counterDao = CountingSuppressionVaultTrashDao(database.vaultTrashDao())
            val spiedDb = spyk(database).also { every { it.vaultTrashDao() } returns counterDao }

            val contradictoryFilter = PlaintextExportQueryFilter(threadId = 1L, includedThreadIds = setOf(2L))
            assertTrue(StreamingDeviceBackupPlaintextSupport.loadFilteredHiddenSmsMetas(spiedDb, contradictoryFilter, 2).isEmpty())
            assertTrue(StreamingDeviceBackupPlaintextSupport.loadFilteredHiddenMmsMetas(spiedDb, contradictoryFilter, 2).isEmpty())
            assertEquals(0, counterDao.hiddenSmsPageCalls.get())
            assertEquals(0, counterDao.hiddenMmsPageCalls.get())

            val threadFilter = PlaintextExportQueryFilter(threadId = 77L)
            assertEquals(2, StreamingDeviceBackupPlaintextSupport.loadFilteredHiddenSmsMetas(spiedDb, threadFilter, 2).size)
            assertEquals(2, StreamingDeviceBackupPlaintextSupport.loadFilteredHiddenMmsMetas(spiedDb, threadFilter, 2).size)
            assertEquals(1, counterDao.hiddenSmsThreadCalls.get())
            assertEquals(1, counterDao.hiddenMmsThreadCalls.get())

            val allSms = StreamingDeviceBackupPlaintextSupport.loadFilteredHiddenSmsMetas(spiedDb, PlaintextExportQueryFilter(), 2)
            val allMms = StreamingDeviceBackupPlaintextSupport.loadFilteredHiddenMmsMetas(spiedDb, PlaintextExportQueryFilter(), 2)
            assertEquals(5, allSms.size)
            assertEquals(5, allMms.size)
            assertEquals(3, counterDao.hiddenSmsPageCalls.get())
            assertEquals(3, counterDao.hiddenMmsPageCalls.get())

            val cancelledJob = Job().apply { cancel() }
            var cancelled = false
            try {
                withContext(cancelledJob) {
                    StreamingDeviceBackupPlaintextSupport.loadFilteredHiddenSmsMetas(spiedDb, PlaintextExportQueryFilter(), 2)
                }
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue("Cancelled coroutine must throw CancellationException", cancelled)
        }

    private fun createDataSource(db: PrivateSmsDatabase): StreamingDeviceBackupDataSource =
        StreamingDeviceBackupDataSource(
            context = application,
            database = db,
            providerGateway = StubMmsGateway(mmsProvider.mmsRows),
            attachmentCrypto = null,
            createdAtEpochMs = BASE_TS + 5_000L,
        )

    private suspend fun seedSuppressionDataset() {
        smsProvider.smsRows.addAll(
            listOf(
                SmsRow(id = 100L, threadId = 10L, address = "+15550001000", body = "Public SMS", dateMs = BASE_TS),
                SmsRow(id = 101L, threadId = 10L, address = "+15550001000", body = "Suppressed SMS", dateMs = BASE_TS + 1L),
                SmsRow(id = 102L, threadId = 90L, address = "+15550009000", body = "Vaulted SMS", dateMs = BASE_TS + 2L),
            ),
        )
        mmsProvider.mmsRows.addAll(
            listOf(
                MmsRow(id = 200L, threadId = 10L, address = "+15550001000", dateSec = BASE_TS / 1000L),
                MmsRow(id = 201L, threadId = 10L, address = "+15550001000", dateSec = (BASE_TS / 1000L) + 1L),
                MmsRow(id = 202L, threadId = 90L, address = "+15550009000", dateSec = (BASE_TS / 1000L) + 2L),
            ),
        )
        val dao = database.vaultTrashDao()
        dao.upsertVaultedThread(VaultedThreadEntity(threadId = 90L, normalizedAddressKey = "15550009000", lockedAtMillis = BASE_TS))
        val smsMetaId = dao.insertMessageMeta(buildHiddenMeta(MessageProtocol.SMS, 101L, 10L, BASE_TS + 1L))
        val mmsMetaId = dao.insertMessageMeta(buildHiddenMeta(MessageProtocol.MMS, 201L, 10L, BASE_TS + 2L))
        dao.upsertSuppressionTombstones(
            listOf(
                SuppressionTombstoneEntity(
                    messageMetaId = smsMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 101L,
                    suppressedProviderUri = "content://sms/101",
                    envelopeFingerprint = "fp-sms-101",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = BASE_TS + 1L,
                ),
                SuppressionTombstoneEntity(
                    messageMetaId = mmsMetaId,
                    protocol = MessageProtocol.MMS,
                    suppressedProviderId = 201L,
                    suppressedProviderUri = "content://mms/201",
                    envelopeFingerprint = "fp-mms-201",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = BASE_TS + 2L,
                ),
            ),
        )
    }

    private suspend fun seedHiddenSmsAndMmsMetas(countPerProtocol: Int) {
        val dao = database.vaultTrashDao()
        for (i in 1..countPerProtocol) {
            val threadId = if (i <= 2) 77L else 88L
            val smsMetaId = dao.insertMessageMeta(buildHiddenMeta(MessageProtocol.SMS, 300L + i, threadId, BASE_TS + i))
            dao.upsertArchivedSms(
                ArchivedSmsEnvelopeEntity.fromDomain(
                    messageMetaId = smsMetaId,
                    envelope =
                        SmsEnvelope(
                            originalProviderId = 300L + i,
                            originalThreadId = threadId,
                            address = "+155500000$i",
                            body = "Hidden SMS $i",
                            dateMillis = BASE_TS + i,
                            dateSentMillis = BASE_TS + i,
                            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                            read = true,
                            seen = true,
                        ),
                ),
            )
            val mmsMetaId = dao.insertMessageMeta(buildHiddenMeta(MessageProtocol.MMS, 400L + i, threadId, BASE_TS + i))
            dao.upsertArchivedMmsPdu(
                ArchivedMmsPduEntity.fromDomain(
                    messageMetaId = mmsMetaId,
                    header =
                        MmsPduHeader(
                            originalPduId = 400L + i,
                            originalThreadId = threadId,
                            msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                            dateSeconds = (BASE_TS / 1000L) + i,
                            dateSentSeconds = (BASE_TS / 1000L) + i,
                            read = true,
                            seen = true,
                        ),
                ),
            )
        }
    }

    private fun buildHiddenMeta(
        protocol: MessageProtocol,
        providerId: Long,
        threadId: Long,
        timestampMs: Long,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = "+15550001000",
            protocol = protocol,
            providerMessageId = providerId,
            storageState = MessageStorageState.VAULT_OWNED,
            timestampMillis = timestampMs,
            isRead = true,
            displayTitle = "+15550001000",
            previewSummary = "hidden",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            createdAtMillis = timestampMs,
            updatedAtMillis = timestampMs,
            normalizedAddress = "15550001000",
        )

    private companion object {
        const val BASE_TS = 1_799_000_000_000L
    }
}

private data class SmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
)

private data class MmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val dateSec: Long,
)

private class CountingSuppressionVaultTrashDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    val allTombstonesCalls = AtomicInteger(0)
    val projectedTombstoneCalls = AtomicInteger(0)
    val pagedTombstonesCalls = AtomicInteger(0)
    val allVaultedThreadsCalls = AtomicInteger(0)
    val hiddenSmsThreadCalls = AtomicInteger(0)
    val hiddenMmsThreadCalls = AtomicInteger(0)
    val hiddenSmsPageCalls = AtomicInteger(0)
    val hiddenMmsPageCalls = AtomicInteger(0)

    override suspend fun getAllSuppressionTombstones(): List<SuppressionTombstoneEntity> {
        allTombstonesCalls.incrementAndGet()
        return delegate.getAllSuppressionTombstones()
    }

    override suspend fun getSuppressionTombstoneProviderIds(): List<SuppressionTombstoneProviderIdProjection> {
        projectedTombstoneCalls.incrementAndGet()
        return delegate.getSuppressionTombstoneProviderIds()
    }

    override suspend fun getSuppressionTombstonesPage(
        afterTombstoneId: Long,
        limit: Int,
    ): List<SuppressionTombstoneEntity> {
        pagedTombstonesCalls.incrementAndGet()
        return delegate.getSuppressionTombstonesPage(afterTombstoneId, limit)
    }

    override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> {
        allVaultedThreadsCalls.incrementAndGet()
        return delegate.getAllVaultedThreads()
    }

    override suspend fun getHiddenSmsMessageMetasForThreads(
        threadIds: Collection<Long>,
        startEpochMs: Long?,
        endEpochMs: Long?,
    ): List<MessageMetaEntity> {
        hiddenSmsThreadCalls.incrementAndGet()
        return delegate.getHiddenSmsMessageMetasForThreads(threadIds, startEpochMs, endEpochMs)
    }

    override suspend fun getHiddenMmsMessageMetasForThreads(
        threadIds: Collection<Long>,
        startEpochMs: Long?,
        endEpochMs: Long?,
    ): List<MessageMetaEntity> {
        hiddenMmsThreadCalls.incrementAndGet()
        return delegate.getHiddenMmsMessageMetasForThreads(threadIds, startEpochMs, endEpochMs)
    }

    override suspend fun getHiddenSmsMessageMetasFilteredPage(
        afterMessageMetaId: Long,
        limit: Int,
        startEpochMs: Long?,
        endEpochMs: Long?,
    ): List<MessageMetaEntity> {
        hiddenSmsPageCalls.incrementAndGet()
        return delegate.getHiddenSmsMessageMetasFilteredPage(afterMessageMetaId, limit, startEpochMs, endEpochMs)
    }

    override suspend fun getHiddenMmsMessageMetasFilteredPage(
        afterMessageMetaId: Long,
        limit: Int,
        startEpochMs: Long?,
        endEpochMs: Long?,
    ): List<MessageMetaEntity> {
        hiddenMmsPageCalls.incrementAndGet()
        return delegate.getHiddenMmsMessageMetasFilteredPage(afterMessageMetaId, limit, startEpochMs, endEpochMs)
    }
}

private class MinimalTelephonyProvider(
    private val isSms: Boolean,
) : ContentProvider() {
    val smsRows = mutableListOf<SmsRow>()
    val mmsRows = mutableListOf<MmsRow>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        if (isSms) {
            val cols =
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
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
            val cursor = MatrixCursor(cols)
            for (row in smsRows) {
                cursor.addRow(arrayOf<Any>(row.id, row.threadId, row.address, row.body, row.dateMs, row.dateMs, 1, 1, 1, 1))
            }
            return cursor
        }
        if (uri.path?.endsWith("/addr") == true) {
            val mmsId = uri.pathSegments.getOrNull(uri.pathSegments.size - 2)?.toLongOrNull()
            val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE))
            mmsRows.firstOrNull { it.id == mmsId }?.let { cursor.addRow(arrayOf<Any>(it.address, 137)) }
            return cursor
        }
        val cursor = MatrixCursor(arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE))
        for (row in mmsRows) {
            cursor.addRow(arrayOf<Any>(row.id, row.threadId, row.dateSec))
        }
        return cursor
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

private class StubMmsGateway(
    private val rows: List<MmsRow>,
) : TelephonyProviderGateway {
    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = null

    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

    override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

    override fun listAllSmsEnvelopes(): List<SmsEnvelope> = emptyList()

    override fun listAllMmsRecords(): List<ProviderMmsRecord> =
        rows.map { row ->
            ProviderMmsRecord(
                pdu =
                    MmsPduHeader(
                        originalPduId = row.id,
                        originalThreadId = row.threadId,
                        msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                        dateSeconds = row.dateSec,
                        dateSentSeconds = row.dateSec,
                        read = true,
                        seen = true,
                        messageIdHeader = "mms-${row.id}",
                    ),
                addresses = listOf(MmsAddressEntry(seqOrder = 0, address = row.address, addrType = 137, charset = 106)),
                parts = emptyList<ProviderMmsPartDescriptor>(),
            )
        }

    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> = CloseableSequence.from(listAllMmsRecords())

    override fun openMmsRecordStream(
        selection: String?,
        selectionArgs: Array<String>?,
    ): CloseableSequence<ProviderMmsRecord> = CloseableSequence.from(listAllMmsRecords())

    override fun deleteSms(providerSmsId: Long): Boolean = false

    override fun deleteMms(providerPduId: Long): Boolean = false

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage = InsertedProviderMessage(1L, 1L, "content://sms/1")

    override fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage = InsertedProviderMessage(1L, 1L, "content://mms/1")

    override fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String = if (protocol == MessageProtocol.SMS) "content://sms/$providerId" else "content://mms/$providerId"
}
