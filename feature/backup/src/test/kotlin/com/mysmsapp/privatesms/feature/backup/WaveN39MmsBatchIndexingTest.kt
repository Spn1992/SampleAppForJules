package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN39MmsBatchIndexingTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: FakeSmsContentProvider
    private lateinit var mmsProvider: CountingMmsContentProvider

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        smsProvider = Robolectric.setupContentProvider(FakeSmsContentProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(CountingMmsContentProvider::class.java, "mms")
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
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun persistentSmsRestoreStore_batches500MmsThreadsIntoAtMost3AddrQueries() =
        runBlocking {
            val threadCount = 500
            for (i in 1..threadCount) {
                val mmsId = i.toLong()
                val threadId = (1000 + i).toLong()
                mmsProvider.addMmsRow(
                    id = mmsId,
                    threadId = threadId,
                    addresses = listOf("insert-address-token", "+1555000${i.toString().padStart(4, '0')}"),
                )
            }

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            restoreStore.openSmsRestoreSession().use { session ->
                assertEquals(1250L, session.resolveThreadIdByNormalizedAddress("+15550000250"))
                assertEquals(1001L, session.resolveThreadIdByNormalizedAddress("+15550000001"))
                assertEquals(1500L, session.resolveThreadIdByNormalizedAddress("+15550000500"))
            }

            // 500 MMS rows with chunk size 200 -> ceil(500 / 200) = 3 batch queries, 0 per-row queries
            assertTrue(
                "Expected <= 3 batch content://mms/addr queries, got ${mmsProvider.batchAddrQueryCount.get()}",
                mmsProvider.batchAddrQueryCount.get() in 1..3,
            )
            assertEquals(0, mmsProvider.singleAddrQueryCount.get())
        }

    @Test
    fun persistentSmsRestoreStore_incrementalRefreshDoesNotRequeryAlreadyIndexedMmsThreads() =
        runBlocking {
            for (i in 1..15) {
                mmsProvider.addMmsRow(
                    id = i.toLong(),
                    threadId = (200 + i).toLong(),
                    addresses = listOf("+1555200${i.toString().padStart(4, '0')}"),
                )
            }

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            restoreStore.openSmsRestoreSession().use { session ->
                assertEquals(201L, session.resolveThreadIdByNormalizedAddress("+15552000001"))
                val initialBatchQueries = mmsProvider.batchAddrQueryCount.get()
                assertEquals(1, initialBatchQueries)

                // Insert an SMS via mergeSmsBatch to trigger hasInsertedSinceThreadScan = true,
                // then resolve a missing address -> refreshes thread map, but 0 new MMS rows -> 0 new addr queries
                session.mergeSmsBatch(
                    listOf(
                        SmsMessageRecord(
                            address = "+15559990001",
                            timestampEpochMs = 1_766_000_000_000L,
                            body = "Trigger refresh",
                            isIncoming = true,
                        ),
                    ),
                    ConflictResolutionPolicy.KEEP_EXISTING,
                )
                session.resolveThreadIdByNormalizedAddress("+15559990001")
                assertEquals(initialBatchQueries, mmsProvider.batchAddrQueryCount.get())
                assertEquals(0, mmsProvider.singleAddrQueryCount.get())

                // Add 2 new MMS rows + trigger another refresh -> only 1 incremental batch query for the 2 new rows
                mmsProvider.addMmsRow(16L, 216L, listOf("+15552000016"))
                mmsProvider.addMmsRow(17L, 217L, listOf("+15552000017"))
                session.mergeSmsBatch(
                    listOf(
                        SmsMessageRecord(
                            address = "+15559990002",
                            timestampEpochMs = 1_766_000_001_000L,
                            body = "Trigger second refresh",
                            isIncoming = true,
                        ),
                    ),
                    ConflictResolutionPolicy.KEEP_EXISTING,
                )
                assertEquals(216L, session.resolveThreadIdByNormalizedAddress("+15552000016"))
                assertEquals(217L, session.resolveThreadIdByNormalizedAddress("+15552000017"))
                assertEquals(initialBatchQueries + 1, mmsProvider.batchAddrQueryCount.get())
            }
        }

    @Test
    fun streamingDeviceBackupDataSource_skipsContentResolverWhenProviderGatewaySucceeds() =
        runBlocking {
            mmsProvider.addMmsRow(1L, 77L, listOf("+15551112222", "+15553334444"))
            database.threadTriageStateDao().upsertAll(
                listOf(
                    ThreadTriageStateEntity(
                        threadKey = "thread:77",
                        isPinned = true,
                        pinnedAtMillis = 1_766_000_000_000L,
                        isStarred = false,
                        isArchived = false,
                        isMuted = false,
                        updatedAtMillis = 1_766_000_000_000L,
                    ),
                ),
            )
            val mmsList =
                listOf(
                    ProviderMmsRecord(
                        pdu =
                            MmsPduHeader(
                                originalPduId = 9001L,
                                originalThreadId = 77L,
                                msgBox = 1,
                                dateSeconds = 1_766_000_100L,
                                dateSentSeconds = 1_766_000_100L,
                                read = true,
                                seen = true,
                            ),
                        addresses =
                            listOf(
                                MmsAddressEntry(0, "+15551112222", MmsAddressEntry.PDU_HEADER_FROM),
                                MmsAddressEntry(1, "+15553334444", MmsAddressEntry.PDU_HEADER_TO),
                            ),
                        parts = emptyList(),
                    ),
                )
            val gateway =
                object : FakeTelephonyProviderGateway() {
                    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> =
                        object : CloseableSequence<ProviderMmsRecord> {
                            override fun asSequence(): Sequence<ProviderMmsRecord> = mmsList.asSequence()

                            override fun close() = Unit
                        }
                }

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = gateway,
                    attachmentCrypto = null,
                    createdAtEpochMs = 1_766_000_200_000L,
                )

            val triageStates = dataSource.threadTriageStates().toList()
            assertEquals(1, triageStates.size)
            val normalizedKey = triageStates.single().normalizedAddressKey
            assertNotNull(normalizedKey)
            assertTrue(normalizedKey!!.contains("+15551112222"))
            assertTrue(normalizedKey.contains("+15553334444"))
            assertEquals(0, mmsProvider.mmsTableQueryCount.get())
            assertEquals(0, mmsProvider.batchAddrQueryCount.get())
            assertEquals(0, mmsProvider.singleAddrQueryCount.get())
        }

    @Test
    fun streamingDeviceBackupDataSource_usesBatchedAddrQueriesWhenProviderGatewayIsNull() =
        runBlocking {
            for (i in 1..250) {
                mmsProvider.addMmsRow(
                    id = i.toLong(),
                    threadId = (500 + i).toLong(),
                    addresses = listOf("+1555600${i.toString().padStart(4, '0')}"),
                )
            }
            database.threadTriageStateDao().upsertAll(
                listOf(
                    ThreadTriageStateEntity(
                        threadKey = "thread:501",
                        isPinned = true,
                        pinnedAtMillis = 1_766_000_000_000L,
                        isStarred = false,
                        isArchived = false,
                        isMuted = false,
                        updatedAtMillis = 1_766_000_000_000L,
                    ),
                    ThreadTriageStateEntity(
                        threadKey = "thread:750",
                        isPinned = false,
                        pinnedAtMillis = 0L,
                        isStarred = true,
                        isArchived = false,
                        isMuted = false,
                        updatedAtMillis = 1_766_000_000_000L,
                    ),
                ),
            )

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = 1_766_000_200_000L,
                )

            val triageStates = dataSource.threadTriageStates().toList().associateBy { it.threadKey }
            assertEquals("+15556000001", triageStates.getValue("thread:501").normalizedAddressKey)
            assertEquals("+15556000250", triageStates.getValue("thread:750").normalizedAddressKey)
            assertEquals(2, mmsProvider.batchAddrQueryCount.get())
            assertEquals(0, mmsProvider.singleAddrQueryCount.get())
        }

    @Test
    fun mmsThreadAddressBatchResolver_fallsBackToPerRowQueriesWhenBatchReturnsNullOrThrowsOrOmitsColumns() {
        for (i in 1..5) {
            mmsProvider.addMmsRow(i.toLong(), (10 + i).toLong(), listOf("+1555900000$i"))
        }

        // Case 1: content://mms/addr returns null
        mmsProvider.batchFailureMode = BatchFailureMode.RETURN_NULL
        val nullFallback =
            MmsThreadAddressBatchResolver.resolveMmsAddressesBatch(
                contentResolver = application.contentResolver,
                mmsIds = listOf(1L, 2L, 3L, 4L, 5L),
            )
        assertEquals(5, nullFallback.size)
        assertEquals(listOf("+15559000003"), nullFallback[3L])
        assertEquals(5, mmsProvider.singleAddrQueryCount.get())

        // Case 2: content://mms/addr omits msg_id column
        mmsProvider.resetCounters()
        mmsProvider.batchFailureMode = BatchFailureMode.OMIT_MSG_ID_COLUMN
        val missingColFallback =
            MmsThreadAddressBatchResolver.resolveMmsAddressesBatch(
                contentResolver = application.contentResolver,
                mmsIds = listOf(1L, 2L, 3L),
            )
        assertEquals(3, missingColFallback.size)
        assertEquals(listOf("+15559000002"), missingColFallback[2L])
        assertEquals(3, mmsProvider.singleAddrQueryCount.get())

        // Case 3: content://mms/addr throws SecurityException
        mmsProvider.resetCounters()
        mmsProvider.batchFailureMode = BatchFailureMode.THROW_SECURITY_EXCEPTION
        val securityFallback =
            MmsThreadAddressBatchResolver.resolveMmsAddressesBatch(
                contentResolver = application.contentResolver,
                mmsIds = listOf(4L, 5L),
            )
        assertEquals(2, securityFallback.size)
        assertEquals(listOf("+15559000005"), securityFallback[5L])
        assertEquals(2, mmsProvider.singleAddrQueryCount.get())
    }

    @Test
    fun benchmark_1000MmsRowsAcross250Threads_batchingReducesIpcCountByOver100x() {
        val totalRows = 1000
        val threadCount = 250
        for (i in 1..totalRows) {
            val threadId = ((i - 1) % threadCount + 1).toLong()
            mmsProvider.addMmsRow(
                id = i.toLong(),
                threadId = threadId,
                addresses = listOf("+1555700${threadId.toString().padStart(4, '0')}"),
            )
        }

        // Batched resolver on 250 representative MMS IDs (1 per thread)
        val repIds = (1L..threadCount.toLong()).toList()
        mmsProvider.resetCounters()
        mmsProvider.batchFailureMode = BatchFailureMode.NONE
        val batchedResult =
            MmsThreadAddressBatchResolver.resolveMmsAddressesBatch(
                contentResolver = application.contentResolver,
                mmsIds = repIds,
            )
        val batchedQueries = mmsProvider.batchAddrQueryCount.get() + mmsProvider.singleAddrQueryCount.get()

        // Legacy per-row baseline (simulated by disabling batch collection)
        mmsProvider.resetCounters()
        mmsProvider.batchFailureMode = BatchFailureMode.RETURN_NULL
        val legacyResult =
            MmsThreadAddressBatchResolver.resolveMmsAddressesBatch(
                contentResolver = application.contentResolver,
                mmsIds = repIds,
            )
        val legacySingleQueries = mmsProvider.singleAddrQueryCount.get()

        assertEquals(batchedResult, legacyResult)
        assertEquals(2, batchedQueries)
        assertEquals(threadCount, legacySingleQueries)
        assertTrue(
            "Expected >= 100x reduction in addr IPC queries ($legacySingleQueries vs $batchedQueries)",
            legacySingleQueries >= batchedQueries * 100,
        )
    }

    enum class BatchFailureMode {
        NONE,
        RETURN_NULL,
        OMIT_MSG_ID_COLUMN,
        THROW_SECURITY_EXCEPTION,
    }

    class CountingMmsContentProvider : ContentProvider() {
        private data class MmsRow(
            val id: Long,
            val threadId: Long,
            val addresses: List<String>,
        )

        private val rows = LinkedHashMap<Long, MmsRow>()
        val mmsTableQueryCount = AtomicInteger(0)
        val batchAddrQueryCount = AtomicInteger(0)
        val singleAddrQueryCount = AtomicInteger(0)
        var batchFailureMode: BatchFailureMode = BatchFailureMode.NONE

        fun addMmsRow(
            id: Long,
            threadId: Long,
            addresses: List<String>,
        ) {
            rows[id] = MmsRow(id, threadId, addresses)
        }

        fun resetCounters() {
            mmsTableQueryCount.set(0)
            batchAddrQueryCount.set(0)
            singleAddrQueryCount.set(0)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            val segments = uri.pathSegments
            return when {
                segments.isEmpty() -> queryMmsTable(selection, selectionArgs)
                segments.size == 1 && segments[0] == "addr" -> queryBatchAddr(selectionArgs)
                segments.size == 2 && segments[1] == "addr" -> querySingleAddr(segments[0].toLong())
                else -> null
            }
        }

        private fun queryMmsTable(
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Cursor {
            mmsTableQueryCount.incrementAndGet()
            val minIdExclusive =
                if (selection != null && selection.contains(">") && !selectionArgs.isNullOrEmpty()) {
                    selectionArgs[0].toLongOrNull() ?: 0L
                } else {
                    0L
                }
            val cursor = MatrixCursor(arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID))
            for (row in rows.values.sortedBy { it.id }) {
                if (row.id > minIdExclusive) {
                    cursor.addRow(arrayOf<Any>(row.id, row.threadId))
                }
            }
            return cursor
        }

        private fun queryBatchAddr(selectionArgs: Array<out String>?): Cursor? {
            batchAddrQueryCount.incrementAndGet()
            return when (batchFailureMode) {
                BatchFailureMode.RETURN_NULL -> null
                BatchFailureMode.THROW_SECURITY_EXCEPTION -> throw SecurityException("Blocked by OEM")
                BatchFailureMode.OMIT_MSG_ID_COLUMN -> MatrixCursor(arrayOf(Telephony.Mms.Addr.ADDRESS))
                BatchFailureMode.NONE -> {
                    val requestedIds = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet() ?: rows.keys
                    val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS))
                    for (id in requestedIds) {
                        val row = rows[id] ?: continue
                        for (addr in row.addresses) {
                            cursor.addRow(arrayOf<Any>(row.id, addr))
                        }
                    }
                    cursor
                }
            }
        }

        private fun querySingleAddr(mmsId: Long): Cursor {
            singleAddrQueryCount.incrementAndGet()
            val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.ADDRESS))
            val row = rows[mmsId]
            if (row != null) {
                for (addr in row.addresses) {
                    cursor.addRow(arrayOf<Any>(addr))
                }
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
}
