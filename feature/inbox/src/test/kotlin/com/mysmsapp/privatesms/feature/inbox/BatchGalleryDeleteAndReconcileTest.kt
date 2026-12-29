package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.OperationApplicationException
import android.database.Cursor
import android.net.Uri
import android.os.RemoteException
import android.provider.Telephony
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteStatement
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatchGalleryDeleteAndReconcileTest {
    private lateinit var context: Context
    private lateinit var txFactory: CountingTransactionOpenHelperFactory
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        txFactory = CountingTransactionOpenHelperFactory()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .openHelperFactory(txFactory)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
                    object : SmsTransportGateway {
                        override fun sendTextSms(
                            subId: Int,
                            destinationAddress: String,
                            body: String,
                            sentIntent: PendingIntent?,
                        ) = Unit

                        override fun downloadMultimediaMessage(
                            subId: Int,
                            contentLocation: String,
                            destinationContentUri: Uri,
                            downloadedIntent: PendingIntent?,
                        ) = Unit
                    },
                notificationDispatcher =
                    object : SmsNotificationDispatcher {
                        override fun ensureChannelsRegistered() = Unit

                        override fun notifyIncomingSms(
                            messageUri: Uri?,
                            sender: String,
                            body: String,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyIncomingMms(
                            mmsUri: Uri?,
                            sender: String?,
                            subject: String?,
                            retryableDownloadPending: Boolean,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyFailedMessage(
                            messageUri: Uri?,
                            recipient: String,
                        ) = Unit
                    },
                backgroundInboxSorter =
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun deleteSafeGalleryPartsOnIo_filtersUnsafePartsChunksBatchesAndAccountsPartialFailures() =
        runBlocking {
            val safeParts =
                (1L..120L).map { id ->
                    ThreadMmsPart(id, Uri.parse("content://mms/part/$id"), "image/jpeg", "img_$id.jpg")
                }
            val unsafeParts =
                listOf(
                    ThreadMmsPart(901L, Uri.parse("content://sms/901"), "image/jpeg", "sms.jpg"),
                    ThreadMmsPart(902L, Uri.parse("content://mms/part/902"), "text/plain", "caption.txt"),
                    ThreadMmsPart(903L, Uri.parse("content://mms/part/903"), "application/smil", "smil.xml"),
                    ThreadMmsPart(904L, Uri.parse("content://mms/vault/part/904"), "image/png", "vault.png"),
                )
            val allParts = safeParts + unsafeParts
            val sizeByUri = safeParts.associate { it.partUri.toString() to 1_000L }

            val batchChunkSizes = mutableListOf<Int>()
            val singleCalls = AtomicInteger(0)

            val (deletedUris, failedCount, reclaimedBytes) =
                deleteSafeGalleryPartsOnIo(
                    parts = allParts,
                    sizeByUri = sizeByUri,
                    ioDispatcher = Dispatchers.Unconfined,
                    batchChunkSize = 50,
                    deletePartsBatchByUris = { chunk ->
                        batchChunkSizes += chunk.size
                        IntArray(chunk.size) { index ->
                            val id = chunk[index].lastPathSegment?.toLongOrNull() ?: 0L
                            if (id % 10L == 0L) 0 else 1
                        }
                    },
                    deletePartByUri = {
                        singleCalls.incrementAndGet()
                        1
                    },
                )

            assertEquals(listOf(50, 50, 20), batchChunkSizes)
            assertEquals(0, singleCalls.get())
            assertEquals(108, deletedUris.size)
            assertEquals(12 + unsafeParts.size, failedCount)
            assertEquals(108_000L, reclaimedBytes)
            assertTrue(unsafeParts.none { it.partUri.toString() in deletedUris })
        }

    @Test
    fun deleteSafeGalleryPartsOnIo_fallsBackPerChunkOnOemBatchExceptionsAndMatchesExactCounts() =
        runBlocking {
            val exceptions: List<Throwable> =
                listOf(
                    OperationApplicationException("OEM batch rejected"),
                    UnsupportedOperationException("applyBatch unsupported"),
                    RemoteException("Binder error"),
                    SecurityException("Provider denied batch"),
                )

            for (exception in exceptions) {
                val parts =
                    (1L..60L).map { id ->
                        ThreadMmsPart(id, Uri.parse("content://mms/part/$id"), "image/jpeg", "p_$id.jpg")
                    }
                val sizeByUri = parts.associate { it.partUri.toString() to (it.partId * 100L) }
                val batchCalls = AtomicInteger(0)
                val fallbackUris = mutableListOf<Uri>()

                val (deletedUris, failedCount, reclaimedBytes) =
                    deleteSafeGalleryPartsOnIo(
                        parts = parts,
                        sizeByUri = sizeByUri,
                        ioDispatcher = Dispatchers.Unconfined,
                        batchChunkSize = 50,
                        deletePartsBatchByUris = { chunk ->
                            val callIndex = batchCalls.incrementAndGet()
                            if (callIndex == 1) throw exception
                            IntArray(chunk.size) { 1 }
                        },
                        deletePartByUri = { uri ->
                            fallbackUris += uri
                            val id = uri.lastPathSegment?.toLongOrNull() ?: 0L
                            if (id == 5L || id == 25L) 0 else 1
                        },
                    )

                assertEquals(2, batchCalls.get())
                assertEquals(50, fallbackUris.size)
                assertEquals(58, deletedUris.size)
                assertEquals(2, failedCount)
                val expectedBytes = parts.filter { it.partId != 5L && it.partId != 25L }.sumOf { it.partId * 100L }
                assertEquals(expectedBytes, reclaimedBytes)
                assertFalse("content://mms/part/5" in deletedUris)
                assertFalse("content://mms/part/25" in deletedUris)
            }
        }

    @Test
    fun deleteSafeGalleryPartsOnIo_propagatesCancellationExceptionImmediately() =
        runBlocking {
            val parts =
                listOf(
                    ThreadMmsPart(1L, Uri.parse("content://mms/part/1"), "image/jpeg", "one.jpg"),
                    ThreadMmsPart(2L, Uri.parse("content://mms/part/2"), "image/jpeg", "two.jpg"),
                )
            var fallbackInvoked = false
            try {
                deleteSafeGalleryPartsOnIo(
                    parts = parts,
                    sizeByUri = emptyMap(),
                    ioDispatcher = Dispatchers.Unconfined,
                    deletePartsBatchByUris = { throw CancellationException("cancelled-in-batch") },
                    deletePartByUri = {
                        fallbackInvoked = true
                        1
                    },
                )
                fail("Expected CancellationException from batch deleter")
            } catch (e: CancellationException) {
                assertEquals("cancelled-in-batch", e.message)
                assertFalse(fallbackInvoked)
            }

            try {
                deleteSafeGalleryPartsOnIo(
                    parts = parts,
                    sizeByUri = emptyMap(),
                    ioDispatcher = Dispatchers.Unconfined,
                    deletePartsBatchByUris = null,
                    deletePartByUri = { throw CancellationException("cancelled-in-fallback") },
                )
                fail("Expected CancellationException from single-URI deleter")
            } catch (e: CancellationException) {
                assertEquals("cancelled-in-fallback", e.message)
            }
        }

    @Test
    fun deleteSelectedGalleryMmsParts_50OrphanedPartsUsesTwoBatchCallsAndSingleRoomTransaction() =
        runBlocking {
            val count = 50
            val records = ArrayList<ThreadSmsRecord>(count)
            val parts = ArrayList<ThreadMmsPart>(count)
            for (i in 1L..count.toLong()) {
                val part = ThreadMmsPart(i, Uri.parse("content://mms/part/$i"), "image/jpeg", "photo_$i.jpg")
                parts += part
                records += buildMmsRecord(providerId = i, body = "", parts = listOf(part))
                seedProviderBackedMmsMetaAndFts(providerId = i, previewSummary = "Photo", searchableBody = "Photo$i")
            }

            val batchCalls = mutableListOf<List<Uri>>()
            val singleCalls = AtomicInteger(0)
            val vm =
                createViewModel(
                    records = records,
                    includePinAndStarDaos = false,
                    mmsPartBatchDeleter = { uris ->
                        batchCalls += uris.toList()
                        IntArray(uris.size) { 1 }
                    },
                    mmsPartDeleter = {
                        singleCalls.incrementAndGet()
                        1
                    },
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            vm.openThreadGallery()

            txFactory.transactionCount.set(0)
            val result = vm.deleteSelectedGalleryMmsParts(parts)

            assertEquals(count, result.deletedCount)
            assertEquals(0, result.failedCount)
            assertEquals(count * 1024L, result.reclaimedBytes)
            assertEquals(count, result.deletedParentMmsMessageIds.size)
            assertEquals(
                "Expected 2 applyBatch calls (1 for 50 parts + 1 for 50 orphaned parents)",
                2,
                batchCalls.size,
            )
            assertEquals(50, batchCalls[0].size)
            assertEquals(50, batchCalls[1].size)
            assertEquals(0, singleCalls.get())
            assertEquals(
                "Room reconciliation must commit in 1 transaction",
                1,
                txFactory.transactionCount.get(),
            )

            val remainingMeta =
                db.boundedMessageQueryDao().getProviderBackedByProtocolAndProviderIds(
                    protocol = MessageProtocol.MMS,
                    providerIds = (1L..count.toLong()).toList(),
                )
            assertTrue(remainingMeta.isEmpty())
            assertTrue(
                vm.uiState.value.messages
                    .isEmpty(),
            )
        }

    @Test
    fun deleteSelectedGalleryMmsParts_preservesFailedOrphanParentAndReconcilesMixedBatchInOneTransaction() =
        runBlocking {
            val partOkOrphan = ThreadMmsPart(10L, Uri.parse("content://mms/part/10"), "image/jpeg", "ok.jpg")
            val partFailedOrphan = ThreadMmsPart(11L, Uri.parse("content://mms/part/11"), "image/jpeg", "fail.jpg")
            val partCaptioned = ThreadMmsPart(12L, Uri.parse("content://mms/part/12"), "image/jpeg", "cap.jpg")
            val records =
                listOf(
                    buildMmsRecord(providerId = 100L, body = "", parts = listOf(partOkOrphan)),
                    buildMmsRecord(providerId = 101L, body = "", parts = listOf(partFailedOrphan)),
                    buildMmsRecord(providerId = 102L, body = "Keep caption", parts = listOf(partCaptioned)),
                )
            seedMixedBatchFixture()

            val vm =
                createViewModel(
                    records = records,
                    mmsPartBatchDeleter = { uris ->
                        IntArray(uris.size) { index -> if (uris[index] == Uri.parse("content://mms/101")) 0 else 1 }
                    },
                )
            vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            vm.openThreadGallery()

            txFactory.transactionCount.set(0)
            val result = vm.deleteSelectedGalleryMmsParts(listOf(partOkOrphan, partFailedOrphan, partCaptioned))

            assertEquals(3, result.deletedCount)
            assertEquals(0, result.failedCount)
            assertEquals(setOf("mms:100"), result.deletedParentMmsMessageIds)
            assertEquals(1, txFactory.transactionCount.get())

            val dao = db.boundedMessageQueryDao()
            val remainingMeta = dao.getProviderBackedByProtocolAndProviderIds(MessageProtocol.MMS, listOf(100L, 101L, 102L))
            assertEquals(setOf(101L, 102L), remainingMeta.map { it.providerMessageId }.toSet())
            assertEquals(0, remainingMeta.first { it.providerMessageId == 102L }.attachmentCount)
            assertEquals(1, remainingMeta.first { it.providerMessageId == 101L }.attachmentCount)
            assertNotNull(db.pinnedMessageDao().getPinnedMessage(7L))
            assertTrue(db.starredMessageDao().isStarred("mms:101"))
            assertFalse(db.starredMessageDao().isStarred("mms:100"))
            assertEquals(listOf(101L), dao.searchProviderBackedFtsPage("OrphanFail", limit = 10).map { it.providerMessageId })
            assertTrue(dao.searchProviderBackedFtsPage("OrphanOk", limit = 10).isEmpty())
        }

    private suspend fun seedMixedBatchFixture() {
        seedProviderBackedMmsMetaAndFts(providerId = 100L, previewSummary = "Photo", searchableBody = "OrphanOk")
        seedProviderBackedMmsMetaAndFts(providerId = 101L, previewSummary = "Photo", searchableBody = "OrphanFail")
        seedProviderBackedMmsMetaAndFts(
            providerId = 102L,
            previewSummary = "Keep caption",
            searchableBody = "Keep caption",
        )
        seedPinAndStar(threadId = 7L, messageId = "mms:101", previewText = "Photo", timestampMs = 1_700_000_101_000L)
        db.starredMessageDao().star(
            StarredMessageEntity(messageId = "mms:100", starredAtEpochMillis = 1_700_000_100_000L),
        )
    }

    @Test
    fun deleteSelectedGalleryMmsParts_usesRealContentResolverApplyBatchAndFallsBackOnOemRejection() =
        runBlocking {
            val provider =
                Robolectric
                    .buildContentProvider(FakeMmsBatchContentProvider::class.java)
                    .create(TELEPHONY_MMS_AUTHORITY)
                    .get()

            val parts =
                (1L..10L).map { id ->
                    ThreadMmsPart(id, Uri.parse("content://mms/part/$id"), "image/jpeg", "real_$id.jpg")
                }
            val records =
                parts.map { part ->
                    buildMmsRecord(providerId = part.partId, body = "", parts = listOf(part))
                }
            parts.forEach { part ->
                seedProviderBackedMmsMetaAndFts(providerId = part.partId, previewSummary = "Photo", searchableBody = "P${part.partId}")
            }

            // Case 1: ContentResolver.applyBatch succeeds
            provider.reset(throwOnApplyBatch = null)
            val vmBatch = createViewModel(records = records, appContext = context)
            vmBatch.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            vmBatch.openThreadGallery()
            val batchResult = vmBatch.deleteSelectedGalleryMmsParts(parts)

            assertEquals(10, batchResult.deletedCount)
            assertEquals(0, batchResult.failedCount)
            assertEquals(10, batchResult.deletedParentMmsMessageIds.size)
            assertEquals(2, provider.applyBatchCallCount.get())
            assertEquals(0, provider.singleDeleteCallCount.get())

            // Case 2: OEM provider throws UnsupportedOperationException on applyBatch -> falls back to single deletes
            parts.forEach { part ->
                seedProviderBackedMmsMetaAndFts(providerId = part.partId, previewSummary = "Photo", searchableBody = "P${part.partId}")
            }
            provider.reset(throwOnApplyBatch = UnsupportedOperationException("OEM applyBatch rejected"))
            val vmFallback = createViewModel(records = records, appContext = context)
            vmFallback.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            vmFallback.openThreadGallery()
            val fallbackResult = vmFallback.deleteSelectedGalleryMmsParts(parts)

            assertEquals(batchResult.deletedCount, fallbackResult.deletedCount)
            assertEquals(batchResult.failedCount, fallbackResult.failedCount)
            assertEquals(batchResult.reclaimedBytes, fallbackResult.reclaimedBytes)
            assertEquals(batchResult.deletedPartUris, fallbackResult.deletedPartUris)
            assertEquals(batchResult.deletedParentMmsMessageIds, fallbackResult.deletedParentMmsMessageIds)
            assertEquals(2, provider.applyBatchCallCount.get())
            assertEquals(20, provider.singleDeleteCallCount.get())
        }

    @Test
    fun benchmark_sequentialBaselineVsBatchedGalleryDeleteAndReconcile_50And100Attachments() =
        runBlocking {
            for (count in listOf(50, 100)) {
                val baselineStats = runSequentialBaseline(count)
                val batchedStats = runBatchedImplementation(count)

                val expectedBatchIpcCalls = ((count + DEFAULT_MMS_DELETE_BATCH_CHUNK_SIZE - 1) / DEFAULT_MMS_DELETE_BATCH_CHUNK_SIZE) * 2
                assertEquals(count * 2, baselineStats.telephonyIpcCalls)
                assertEquals(count, baselineStats.roomTransactions)
                assertEquals(expectedBatchIpcCalls, batchedStats.telephonyIpcCalls)
                assertEquals(1, batchedStats.roomTransactions)
                assertTrue(
                    "Batched IPC calls (${batchedStats.telephonyIpcCalls}) must be strictly fewer than baseline (${baselineStats.telephonyIpcCalls})",
                    batchedStats.telephonyIpcCalls < baselineStats.telephonyIpcCalls,
                )
                assertTrue(
                    "Batched Room transactions (${batchedStats.roomTransactions}) must be strictly fewer than baseline (${baselineStats.roomTransactions})",
                    batchedStats.roomTransactions < baselineStats.roomTransactions,
                )
                println(
                    "BENCHMARK_GALLERY_DELETE count=$count " +
                        "baseline_ipc=${baselineStats.telephonyIpcCalls} batched_ipc=${batchedStats.telephonyIpcCalls} " +
                        "baseline_tx=${baselineStats.roomTransactions} batched_tx=${batchedStats.roomTransactions} " +
                        "baseline_ms=${baselineStats.elapsedMs} batched_ms=${batchedStats.elapsedMs}",
                )
            }
        }

    private suspend fun runSequentialBaseline(count: Int): BenchmarkStats {
        val metaIds =
            (1L..count.toLong()).map { i ->
                seedProviderBackedMmsMetaAndFts(providerId = 10_000L + i, previewSummary = "Photo", searchableBody = "Base$i")
            }
        val ipcCalls = AtomicInteger(0)
        txFactory.transactionCount.set(0)
        val startNs = System.nanoTime()
        for (i in 0 until count) {
            ipcCalls.incrementAndGet() // part delete
            ipcCalls.incrementAndGet() // orphaned parent delete
            db.boundedMessageQueryDao().reconcileProviderBackedMmsBatch(
                deletedMessageMetaIds = listOf(metaIds[i]),
                retainedUpdates = emptyList(),
            )
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        return BenchmarkStats(
            telephonyIpcCalls = ipcCalls.get(),
            roomTransactions = txFactory.transactionCount.get(),
            elapsedMs = elapsedMs,
        )
    }

    private suspend fun runBatchedImplementation(count: Int): BenchmarkStats {
        val records = ArrayList<ThreadSmsRecord>(count)
        val parts = ArrayList<ThreadMmsPart>(count)
        for (i in 1L..count.toLong()) {
            val providerId = 20_000L + i
            val part = ThreadMmsPart(providerId, Uri.parse("content://mms/part/$providerId"), "image/jpeg", "b_$i.jpg")
            parts += part
            records += buildMmsRecord(providerId = providerId, body = "", parts = listOf(part))
            seedProviderBackedMmsMetaAndFts(providerId = providerId, previewSummary = "Photo", searchableBody = "Batch$i")
        }
        val ipcCalls = AtomicInteger(0)
        val vm =
            createViewModel(
                records = records,
                includePinAndStarDaos = false,
                mmsPartBatchDeleter = { uris ->
                    ipcCalls.incrementAndGet()
                    IntArray(uris.size) { 1 }
                },
            )
        vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
        vm.openThreadGallery()

        txFactory.transactionCount.set(0)
        val startNs = System.nanoTime()
        val result = vm.deleteSelectedGalleryMmsParts(parts)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertEquals(count, result.deletedCount)
        assertEquals(count, result.deletedParentMmsMessageIds.size)
        return BenchmarkStats(
            telephonyIpcCalls = ipcCalls.get(),
            roomTransactions = txFactory.transactionCount.get(),
            elapsedMs = elapsedMs,
        )
    }

    private data class BenchmarkStats(
        val telephonyIpcCalls: Int,
        val roomTransactions: Int,
        val elapsedMs: Long,
    )

    private fun buildMmsRecord(
        providerId: Long,
        body: String,
        parts: List<ThreadMmsPart>,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = providerId,
            threadId = 7L,
            address = "+919820144120",
            body = body,
            timestampEpochMs = 1_700_000_000_000L + providerId * 1_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
            isMms = true,
            mmsParts = parts,
        )

    private suspend fun seedProviderBackedMmsMetaAndFts(
        providerId: Long,
        previewSummary: String,
        searchableBody: String,
    ): Long {
        val vaultDao = db.vaultTrashDao()
        val timestampMs = 1_700_000_000_000L + providerId * 1_000L
        val rowId =
            vaultDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 7L,
                    address = "+919820144120",
                    protocol = MessageProtocol.MMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMs,
                    isRead = true,
                    attachmentCount = 1,
                    mmsPhotoCount = 1,
                    displayTitle = "+919820144120",
                    previewSummary = previewSummary,
                    createdAtMillis = timestampMs,
                    updatedAtMillis = timestampMs,
                ),
            )
        vaultDao.upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = rowId,
                senderAddress = "+919820144120",
                displayTitle = "+919820144120",
                searchableBody = searchableBody,
            ),
        )
        return rowId
    }

    private suspend fun seedPinAndStar(
        threadId: Long,
        messageId: String,
        previewText: String,
        timestampMs: Long,
    ) {
        db.pinnedMessageDao().pinMessage(
            PinnedMessageEntity(
                threadId = threadId,
                messageId = messageId,
                previewText = previewText,
                messageTimestampEpochMillis = timestampMs,
                pinnedAtEpochMillis = timestampMs + 100L,
            ),
        )
        db.starredMessageDao().star(
            StarredMessageEntity(
                messageId = messageId,
                starredAtEpochMillis = timestampMs + 200L,
            ),
        )
    }

    private fun createViewModel(
        records: List<ThreadSmsRecord>,
        appContext: Context? = null,
        includePinAndStarDaos: Boolean = true,
        mmsPartDeleter: (suspend (Uri) -> Int)? = null,
        mmsPartBatchDeleter: (suspend (List<Uri>) -> IntArray)? = null,
    ): LiveConversationViewModel {
        val repo =
            object : TelephonyThreadRepository {
                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> = records

                override suspend fun loadMessagesPageForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                    beforeTimestampEpochMs: Long?,
                    pageSize: Int,
                    beforeCursor: ThreadMessageCursor?,
                ): ThreadMessagePage = ThreadMessagePage(records = records, hasMoreOlder = false)

                override suspend fun resolveThreadId(address: String): Long = 7L

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 0

                override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
            }
        return LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundHandler,
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = "com.mysmsapp.privatesms"
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            starredMessageDao = if (includePinAndStarDaos) db.starredMessageDao() else null,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            appContext = appContext,
            boundedMessageQueryDao = db.boundedMessageQueryDao(),
            mmsPartSizeResolver = { 1024L },
            mmsPartDeleter = mmsPartDeleter,
            mmsPartBatchDeleter = mmsPartBatchDeleter,
            pinnedMessageDao = if (includePinAndStarDaos) db.pinnedMessageDao() else null,
        )
    }

    class FakeMmsBatchContentProvider : ContentProvider() {
        val applyBatchCallCount = AtomicInteger(0)
        val singleDeleteCallCount = AtomicInteger(0)
        private var throwOnApplyBatch: Throwable? = null

        fun reset(throwOnApplyBatch: Throwable?) {
            applyBatchCallCount.set(0)
            singleDeleteCallCount.set(0)
            this.throwOnApplyBatch = throwOnApplyBatch
        }

        override fun onCreate(): Boolean = true

        override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
            applyBatchCallCount.incrementAndGet()
            throwOnApplyBatch?.let { throw it }
            return Array(operations.size) { ContentProviderResult(1) }
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            singleDeleteCallCount.incrementAndGet()
            return 1
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private class CountingTransactionOpenHelperFactory(
        private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory(),
    ) : SupportSQLiteOpenHelper.Factory {
        val transactionCount = AtomicInteger(0)
        private val touchedAppTableInCurrentTx = AtomicBoolean(false)

        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
            CountingOpenHelper(delegate.create(configuration), transactionCount, touchedAppTableInCurrentTx)

        private class CountingOpenHelper(
            private val delegate: SupportSQLiteOpenHelper,
            private val transactionCount: AtomicInteger,
            private val touchedAppTableInCurrentTx: AtomicBoolean,
        ) : SupportSQLiteOpenHelper by delegate {
            override val writableDatabase: SupportSQLiteDatabase
                get() = CountingDatabase(delegate.writableDatabase, transactionCount, touchedAppTableInCurrentTx)
        }

        private class CountingDatabase(
            private val delegate: SupportSQLiteDatabase,
            private val transactionCount: AtomicInteger,
            private val touchedAppTableInCurrentTx: AtomicBoolean,
        ) : SupportSQLiteDatabase by delegate {
            private fun recordSqlIfRelevant(sql: String) {
                if (
                    delegate.inTransaction() &&
                    (sql.contains("message_meta", ignoreCase = true) || sql.contains("message_search_fts", ignoreCase = true))
                ) {
                    touchedAppTableInCurrentTx.set(true)
                }
            }

            override fun compileStatement(sql: String): SupportSQLiteStatement {
                recordSqlIfRelevant(sql)
                return delegate.compileStatement(sql)
            }

            override fun execSQL(sql: String) {
                recordSqlIfRelevant(sql)
                delegate.execSQL(sql)
            }

            override fun execSQL(
                sql: String,
                bindArgs: Array<out Any?>,
            ) {
                recordSqlIfRelevant(sql)
                delegate.execSQL(sql, bindArgs)
            }

            override fun endTransaction() {
                delegate.endTransaction()
                if (!delegate.inTransaction() && touchedAppTableInCurrentTx.getAndSet(false)) {
                    transactionCount.incrementAndGet()
                }
            }
        }
    }
}
