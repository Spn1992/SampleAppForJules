package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN9InboxSorterPerformanceTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: RecordingUnreadProjectionSmsProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE,
        )
        database =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        smsProvider = Robolectric.setupContentProvider(RecordingUnreadProjectionSmsProvider::class.java, "sms")
        smsProvider.clear()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `unread SMS refresh narrows projection to exclude body while still loading draft bodies`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            smsProvider.addRow(1L, 10L, "+919800000010", "Large unread message body 1", baseNow - 60_000L, read = 0)
            smsProvider.addRow(2L, 10L, "+919800000010", "Large unread message body 2", baseNow - 30_000L, read = 0)
            smsProvider.addRow(
                id = 3L,
                threadId = 20L,
                address = "+919800000020",
                body = "Draft text that must load",
                date = baseNow - 10_000L,
                read = 1,
                type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
            )

            val loader = createLoader(clock = AtomicLong(baseNow), quarantineEnabled = false)
            val summaries = loader.loadThreadsReadOnly()

            val unreadQueries =
                smsProvider.recordedQueries.filter { query ->
                    query.selection?.contains("${Telephony.Sms.READ} = 0") == true
                }
            assertTrue("Expected at least one unread SMS query", unreadQueries.isNotEmpty())
            for (query in unreadQueries) {
                val projection = query.projection.orEmpty().toList()
                assertFalse(
                    "Unread SMS query must not over-fetch BODY over Binder IPC: $projection",
                    Telephony.Sms.BODY in projection,
                )
                assertTrue(Telephony.Sms.THREAD_ID in projection)
                assertTrue(Telephony.Sms.ADDRESS in projection)
                assertTrue(Telephony.Sms.READ in projection)
                assertTrue(Telephony.Sms.TYPE in projection)
            }

            val thread10 = summaries.firstOrNull { it.threadId == 10L }
            assertNotNull(thread10)
            assertEquals(2, thread10!!.unreadCount)

            val draftEntry = loader.draftsByThreadKey.value["thread:20"]
            assertNotNull("Draft-only thread draft must still be loaded", draftEntry)
            assertEquals("Draft text that must load", draftEntry!!.draftBody)
        }

    @Test
    fun `incremental snapshots and markThreadReadInPlace stay fast when unknown-sender quarantine hides threads`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            val contactsResolver = seedQuarantineTestCorpus(baseNow)
            val loader =
                createLoader(
                    clock = AtomicLong(baseNow),
                    quarantineEnabled = true,
                    contactsResolver = contactsResolver,
                )

            val initial = loader.loadThreadsReadOnly()
            assertEquals("Only the 20 known-contact threads should be visible", 20, initial.size)
            assertEquals(20L, loader.summaryBuildCountForTesting())
            assertTrue(initial.none { it.threadId in 21L..25L })

            loader.resetSummaryBuildCountForTesting()
            smsProvider.addRow(26L, 5L, "+919800000005", "New message on known thread 5", baseNow - 5_000L, read = 0)
            val afterKnownUpdate = loader.loadThreadsReadOnly()
            assertEquals(20, afterKnownUpdate.size)
            assertEquals("Only 1 dirty visible thread should rebuild", 1L, loader.summaryBuildCountForTesting())
            assertEquals(5L, afterKnownUpdate.first().threadId)
            assertEquals("New message on known thread 5", afterKnownUpdate.first().snippet)

            loader.resetSummaryBuildCountForTesting()
            smsProvider.addRow(27L, 26L, "+919900000026", "Another unknown sender", baseNow - 2_000L, read = 0)
            val afterUnknownArrival = loader.loadThreadsReadOnly()
            assertEquals(20, afterUnknownArrival.size)
            assertEquals("Quarantined arrival should rebuild 0 visible summaries", 0L, loader.summaryBuildCountForTesting())
            assertTrue(afterUnknownArrival.none { it.threadId == 26L })

            loader.resetSummaryBuildCountForTesting()
            val afterMarkRead = loader.markThreadReadInPlace(threadId = 5L, fallbackAddress = "+919800000005")
            assertNotNull(afterMarkRead)
            assertEquals(20, afterMarkRead!!.size)
            assertEquals("In-place read patch must not rebuild summaries", 0L, loader.summaryBuildCountForTesting())
            assertEquals(0, afterMarkRead.first { it.threadId == 5L }.unreadCount)
        }

    @Test
    fun `bulk markThreadsReadInPlace matches by threadKey, latest threadId, case-insensitive fallback, and normalized phone`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            smsProvider.addRow(1L, 101L, "+919800000101", "Direct threadId match", baseNow - 50_000L, read = 0)
            smsProvider.addRow(2L, 102L, "HDFCBK-S", "Case-insensitive fallback match", baseNow - 40_000L, read = 0)
            smsProvider.addRow(3L, 103L, "+91 98000-00103", "Normalized phone match", baseNow - 30_000L, read = 0)
            smsProvider.addRow(4L, 0L, "ALERTS-IN", "Zero threadId matched via positive target fallback", baseNow - 20_000L, read = 0)
            smsProvider.addRow(5L, 104L, "+919800000104", "Untargeted thread", baseNow - 10_000L, read = 0)

            val loader = createLoader(clock = AtomicLong(baseNow), quarantineEnabled = false)
            val initial = loader.loadThreadsReadOnly()
            assertEquals(5, initial.size)
            assertTrue(initial.all { it.unreadCount == 1 })

            val invalidResult =
                loader.markThreadsReadInPlace(
                    listOf(
                        ThreadReadTarget(threadId = 0L, fallbackAddress = "   "),
                        ThreadReadTarget(threadId = -1L, fallbackAddress = null),
                    ),
                )
            assertNull("Targets with threadId <= 0 and blank fallback must return null", invalidResult)

            val updated =
                loader.markThreadsReadInPlace(
                    listOf(
                        ThreadReadTarget(threadId = 101L, fallbackAddress = null),
                        ThreadReadTarget(threadId = -1L, fallbackAddress = "  hdfcbk-s  "),
                        ThreadReadTarget(threadId = 0L, fallbackAddress = "9800000103"),
                        ThreadReadTarget(threadId = 999L, fallbackAddress = "alerts-in"),
                    ),
                )
            assertNotNull(updated)
            val bySender = updated!!.associateBy { it.senderAddress }
            assertEquals(0, bySender.getValue("+919800000101").unreadCount)
            assertEquals(0, bySender.getValue("HDFCBK-S").unreadCount)
            assertEquals(0, bySender.getValue("+91 98000-00103").unreadCount)
            assertEquals(0, bySender.getValue("ALERTS-IN").unreadCount)
            assertEquals(1, bySender.getValue("+919800000104").unreadCount)
        }

    @Test
    fun `bulk markThreadsReadInPlace invalidates cached sender keys when latest sender changes across merge`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            smsProvider.addRow(1L, 201L, "OLD-SENDER", "Initial unread", baseNow - 20_000L, read = 0)
            val loader = createLoader(clock = AtomicLong(baseNow), quarantineEnabled = false)
            loader.loadThreadsReadOnly()

            // Probe fallback matching so ThreadAccumulator lazily populates its sender key cache.
            val miss = loader.markThreadsReadInPlace(listOf(ThreadReadTarget(threadId = 0L, fallbackAddress = "OTHER")))
            assertNull(miss)

            // Merge a newer message on the same thread with a different sender address.
            smsProvider.addRow(2L, 201L, "NEW-SENDER", "Updated sender unread", baseNow - 10_000L, read = 0)
            val refreshed = loader.loadThreadsReadOnly()
            assertEquals("NEW-SENDER", refreshed.single().senderAddress)

            // Old sender must no longer match; new sender must match case-insensitively.
            assertNull(
                loader.markThreadsReadInPlace(listOf(ThreadReadTarget(threadId = 0L, fallbackAddress = "old-sender"))),
            )
            val matched =
                loader.markThreadsReadInPlace(listOf(ThreadReadTarget(threadId = 0L, fallbackAddress = "new-sender")))
            assertNotNull(matched)
            assertEquals(0, matched!!.single().unreadCount)
        }

    @Test
    fun `DefaultBackgroundInboxSorter fallback snapshot path marks unread threads read and skips already-read threads`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            val unreadById = testSummary(threadId = 10L, sender = "+919800000010", unreadCount = 2, timestamp = baseNow)
            val unreadByFallback = testSummary(threadId = 0L, sender = "BANK-ALERT", unreadCount = 1, timestamp = baseNow - 1_000L)
            val alreadyRead = testSummary(threadId = 20L, sender = "ALREADY-READ", unreadCount = 0, timestamp = baseNow - 2_000L)
            val untargeted = testSummary(threadId = 30L, sender = "+919800000030", unreadCount = 3, timestamp = baseNow - 3_000L)
            val sorter = createFallbackSorter(listOf(unreadById, unreadByFallback, alreadyRead, untargeted))

            sorter.startInitialSortIfAuthorized()
            assertEquals(4, sorter.threads.value.size)

            sorter.markThreadsReadInPlace(
                listOf(
                    ThreadReadTarget(threadId = 10L, fallbackAddress = "+919800000010"),
                    ThreadReadTarget(threadId = 0L, fallbackAddress = "  bank-alert  "),
                    ThreadReadTarget(threadId = 20L, fallbackAddress = "already-read"),
                    ThreadReadTarget(threadId = 0L, fallbackAddress = " "),
                ),
            )

            val updatedByKey = sorter.threads.value.associateBy { it.threadKey }
            assertEquals(0, updatedByKey.getValue(unreadById.threadKey).unreadCount)
            assertEquals(0, updatedByKey.getValue(unreadByFallback.threadKey).unreadCount)
            assertSame(alreadyRead, updatedByKey.getValue(alreadyRead.threadKey))
            assertEquals(3, updatedByKey.getValue(untargeted.threadKey).unreadCount)
        }

    @Test
    fun `bulk markThreadsReadInPlace scales linearly with 2000 cached threads and 500 to 2000 targets`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            val threadCount = 2_000
            for (idx in 1..threadCount) {
                smsProvider.addRow(
                    id = idx.toLong(),
                    threadId = idx.toLong(),
                    address = "+919800${idx.toString().padStart(6, '0')}",
                    body = "Bulk read benchmark message $idx",
                    date = baseNow - (threadCount - idx) * 1_000L,
                    read = 0,
                )
            }
            val loader = createLoader(clock = AtomicLong(baseNow), quarantineEnabled = false)
            val initial = loader.loadThreadsReadOnly()
            assertEquals(threadCount, initial.size)

            val targets500 = buildReadTargets(1..500)
            val targets2000 = buildReadTargets(1..threadCount)

            val after500 = loader.markThreadsReadInPlace(targets500)
            assertNotNull(after500)
            assertEquals(500, after500!!.count { it.unreadCount == 0 })
            assertEquals(threadCount - 500, after500.count { it.unreadCount > 0 })

            val iterations = 10
            val elapsed500Ns = measureMarkReadNanos(loader, targets500, iterations)
            val elapsed2000Ns = measureMarkReadNanos(loader, targets2000, iterations)
            val elapsed500Ms = elapsed500Ns / 1_000_000L
            val elapsed2000Ms = elapsed2000Ns / 1_000_000L
            println(
                "BENCHMARK_BULK_MARK_READ: threads=$threadCount iterations=$iterations targets500=${elapsed500Ms}ms targets2000=${elapsed2000Ms}ms",
            )

            val afterAll = loader.markThreadsReadInPlace(targets2000)
            assertNotNull(afterAll)
            assertTrue("All 2,000 threads must be marked read", afterAll!!.all { it.unreadCount == 0 })
            assertTrue(
                "Expected linear bulk mark-read (<1500ms for $iterations x 2000 targets), was ${elapsed2000Ms}ms (500 targets: ${elapsed500Ms}ms)",
                elapsed2000Ms < 1_500L,
            )
            assertTrue(
                "Expected linear scaling from 500 to 2000 targets (500=${elapsed500Ms}ms, 2000=${elapsed2000Ms}ms)",
                elapsed2000Ms <= maxOf(elapsed500Ms * 8L, 250L),
            )
        }

    @Test
    fun `targeted deletion of 25 messages prunes stale classificationCache entries including multiple keys per message`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            for (threadId in 1L..40L) {
                val phone = "+919801${threadId.toString().padStart(6, '0')}"
                smsProvider.addRow(threadId, threadId, phone, "Older msg $threadId", baseNow - 60_000L - threadId * 1_000L, read = 0)
                smsProvider.addRow(100L + threadId, threadId, phone, "Newer msg $threadId", baseNow - threadId * 1_000L, read = 1)
            }
            val loader = createLoader(clock = AtomicLong(baseNow), quarantineEnabled = false, batchIngestor = createTrackingIngestor())
            val initial = loader.loadThreadsReadOnly()
            assertEquals(40, initial.size)
            assertEquals(80, loader.classificationCacheSizeForTesting())
            assertEquals(80, loader.classificationCacheIndexedMessageCountForTesting())

            // Create a second MessageCacheKey for sms:1 by changing its read state and refreshing thread 1 via deletion of sms:101.
            smsProvider.updateRowRead(id = 1L, read = 1)
            smsProvider.removeRow(id = 101L)
            loader.loadThreadsReadOnly()
            assertEquals(
                "sms:1 should hold two cache keys after read-state change",
                2,
                loader.classificationCacheEntryCountForTesting("sms:1"),
            )
            assertEquals(0, loader.classificationCacheEntryCountForTesting("sms:101"))

            // Delete 25 messages (BULK_DELETION_REBUILD_THRESHOLD): sms:1 (2 cache keys) + sms:102..sms:125 (24 messages).
            val deletedIds = listOf(1L) + (102L..125L).toList()
            deletedIds.forEach { smsProvider.removeRow(it) }
            smsProvider.recordedQueries.clear()

            val afterDelete = loader.loadThreadsReadOnly()
            assertFalse("25-message deletion must use targeted refresh, not watermark-0 rebuild", didWatermarkZeroRescan())
            assertEquals(39, afterDelete.size)
            assertTrue(afterDelete.none { it.threadId == 1L })
            assertEquals("Older msg 2", afterDelete.first { it.threadId == 2L }.snippet)
            assertEquals("Older msg 25", afterDelete.first { it.threadId == 25L }.snippet)
            for (deletedId in deletedIds) {
                assertEquals(
                    "All classificationCache keys for sms:$deletedId must be evicted",
                    0,
                    loader.classificationCacheEntryCountForTesting("sms:$deletedId"),
                )
            }
            assertEquals(54, loader.classificationCacheSizeForTesting())
            assertEquals(54, loader.classificationCacheIndexedMessageCountForTesting())
        }

    @Test
    fun `resolveAffectedThreadsForDeletion batches fallback accumulator scan on misses and falls back on unresolved or zero threadId`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            for (idx in 1L..30L) {
                val phone = "+919802${idx.toString().padStart(6, '0')}"
                smsProvider.addRow(idx, idx, phone, "Thread $idx latest", baseNow - idx * 1_000L, read = 1)
            }
            val loader = createLoader(clock = AtomicLong(baseNow), quarantineEnabled = false, batchIngestor = createTrackingIngestor())
            assertEquals(30, loader.loadThreadsReadOnly().size)

            // 1) Misses in messageThreadKeyById that match latestMessageSnapshot() resolve in a single fallback scan.
            val fallbackMissIds = listOf(5L, 15L, 25L)
            fallbackMissIds.forEach { id ->
                loader.removeMessageThreadKeyMappingForTesting("sms:$id")
                smsProvider.removeRow(id)
            }
            smsProvider.recordedQueries.clear()
            val afterFallbackResolve = loader.loadThreadsReadOnly()
            assertFalse("Resolvable misses must use targeted refresh without watermark-0 rebuild", didWatermarkZeroRescan())
            assertEquals(27, afterFallbackResolve.size)
            assertTrue(afterFallbackResolve.none { it.threadId in fallbackMissIds })

            // 2) Unresolved miss (older message not matching latestMessageSnapshot) must fall back to full rebuild.
            smsProvider.addRow(100L, 1L, "+919802000001", "Older message on thread 1", baseNow - 900_000L, read = 1)
            loader.loadThreadsReadOnly()
            loader.removeMessageThreadKeyMappingForTesting("sms:100")
            smsProvider.removeRow(100L)
            smsProvider.recordedQueries.clear()
            loader.loadThreadsReadOnly()
            assertTrue("Unresolved miss must trigger rebuildThreadAccumulatorsFromProvider", didWatermarkZeroRescan())

            // 3) Positive miss/hit whose resolved threadId <= 0L must fall back to full rebuild.
            smsProvider.addRow(200L, 0L, "ZERO-THREAD", "Sender-grouped message", baseNow + 1_000L, read = 1)
            assertEquals(28, loader.loadThreadsReadOnly().size)
            smsProvider.removeRow(200L)
            smsProvider.recordedQueries.clear()
            val afterZeroThreadDelete = loader.loadThreadsReadOnly()
            assertTrue("Non-positive threadId must trigger rebuildThreadAccumulatorsFromProvider", didWatermarkZeroRescan())
            assertEquals(27, afterZeroThreadDelete.size)
            assertTrue(afterZeroThreadDelete.none { it.senderAddress == "ZERO-THREAD" })
        }

    @Test
    fun `25-message deletion reconciliation scales linearly on a large classificationCache without full cache scans`() =
        runTest {
            val smallMs = measureTargetedDeletionMs(messageCount = 500, deleteCount = 25)
            val largeMs = measureTargetedDeletionMs(messageCount = 5_000, deleteCount = 25)
            println(
                "BENCHMARK_DELETION_CACHE_PRUNE: smallCache=500 smallMs=${smallMs}ms largeCache=5000 largeMs=${largeMs}ms",
            )
            assertTrue(
                "Expected fast indexed 25-message deletion pruning on 5000-entry cache (<2000ms), was ${largeMs}ms (small=${smallMs}ms)",
                largeMs < 2_000L,
            )
            assertTrue(
                "Expected linear scaling from 500 to 5000 cached messages (small=${smallMs}ms, large=${largeMs}ms)",
                largeMs <= maxOf(smallMs * 15L, 400L),
            )
        }

    @Test
    fun `25-thread deletion batches SMS and MMS thread queries with exact updates, removal, and draft preservation`() =
        runTest {
            val mmsProvider = Robolectric.setupContentProvider(RecordingDeletionMmsProvider::class.java, "mms")
            mmsProvider.clear()
            val baseNow = 1_765_000_000_000L
            seed25ThreadDeletionCorpus(baseNow, mmsProvider)

            val loader = createLoader(clock = AtomicLong(baseNow), quarantineEnabled = false, batchIngestor = createTrackingIngestor())
            assertEquals(30, loader.loadThreadsReadOnly().size)

            val deletedIds = listOf(1L, 2L) + (103L..125L).toList()
            deletedIds.forEach { smsProvider.removeRow(it) }
            smsProvider.recordedQueries.clear()
            mmsProvider.recordedQueries.clear()

            val afterDelete = loader.loadThreadsReadOnly()
            assertFalse("25-thread deletion must stay on targeted refresh path", didWatermarkZeroRescan())

            val smsThreadIn = smsProvider.recordedQueries.filter { it.selection?.contains("${Telephony.Sms.THREAD_ID} IN (") == true }
            val mmsThreadIn = mmsProvider.recordedQueries.filter { it.selection?.contains("${Telephony.Mms.THREAD_ID} IN (") == true }
            assertEquals("Expected exactly one batched SMS thread query", 1, smsThreadIn.size)
            assertEquals("Expected exactly one batched MMS thread query", 1, mmsThreadIn.size)
            assertTrue(smsProvider.recordedQueries.none { it.selection?.contains("${Telephony.Sms.THREAD_ID} = ?") == true })
            assertTrue(mmsProvider.recordedQueries.none { it.selection?.contains("${Telephony.Mms.THREAD_ID} = ?") == true })
            assertEquals(
                (1L..25L).toSet(),
                smsThreadIn
                    .single()
                    .selectionArgs
                    .map { it.toLong() }
                    .toSet(),
            )
            assertEquals(
                (1L..25L).toSet(),
                mmsThreadIn
                    .single()
                    .selectionArgs
                    .map { it.toLong() }
                    .toSet(),
            )

            assertEquals(29, afterDelete.size)
            assertTrue(afterDelete.none { it.threadId == 1L })
            assertEquals("Keep draft 2", loader.draftsByThreadKey.value["thread:2"]?.draftBody)
            assertEquals("Keep draft 2", afterDelete.first { it.threadId == 2L }.snippet)
            for (idx in 3L..15L) {
                val summary = afterDelete.first { it.threadId == idx }
                assertFalse(summary.isMms)
                assertEquals("Older SMS $idx", summary.snippet)
            }
            for (idx in 16L..25L) {
                val summary = afterDelete.first { it.threadId == idx }
                assertTrue("Thread $idx should revert to MMS", summary.isMms)
                assertTrue("Expected MMS body for thread $idx, was ${summary.snippet}", summary.snippet.contains("Older MMS body $idx"))
            }
        }

    @Test
    fun `25-thread deletion falls back to full rebuild on SecurityException or IllegalArgumentException`() =
        runTest {
            val mmsProvider = Robolectric.setupContentProvider(RecordingDeletionMmsProvider::class.java, "mms")
            assertBatchedDeletionFallback(
                mmsProvider = mmsProvider,
                configureFailure = { smsProvider.failOnThreadInQuery = { SecurityException("role revoked") } },
            )
            assertBatchedDeletionFallback(
                mmsProvider = mmsProvider,
                configureFailure = { smsProvider.failOnThreadInQuery = { IllegalArgumentException("bad IN clause") } },
            )
            assertBatchedDeletionFallback(
                mmsProvider = mmsProvider,
                configureFailure = { mmsProvider.failOnThreadInQuery = { IllegalArgumentException("bad MMS IN clause") } },
            )
        }

    private fun seed25ThreadDeletionCorpus(
        baseNow: Long,
        mmsProvider: RecordingDeletionMmsProvider,
    ) {
        smsProvider.addRow(1L, 1L, "+919804000001", "Only SMS in thread 1", baseNow - 1_000L, read = 1)
        smsProvider.addRow(2L, 2L, "+919804000002", "Regular SMS in thread 2", baseNow - 2_000L, read = 1)
        smsProvider.addRow(202L, 2L, "+919804000002", "Keep draft 2", baseNow - 500L, read = 1, type = Telephony.Sms.MESSAGE_TYPE_DRAFT)
        for (idx in 3L..15L) {
            val phone = "+919804${idx.toString().padStart(6, '0')}"
            smsProvider.addRow(idx, idx, phone, "Older SMS $idx", baseNow - 600_000L + idx * 1_000L, read = 1)
            smsProvider.addRow(100L + idx, idx, phone, "Deleted SMS $idx", baseNow - 60_000L + idx * 1_000L, read = 0)
        }
        for (idx in 16L..25L) {
            val phone = "+919804${idx.toString().padStart(6, '0')}"
            mmsProvider.addMms(idx, idx, (baseNow - 600_000L + idx * 1_000L) / 1_000L, phone, "Older MMS body $idx")
            smsProvider.addRow(100L + idx, idx, phone, "Deleted latest $idx", baseNow - 60_000L + idx * 1_000L, read = 0)
        }
        for (idx in 26L..30L) {
            val phone = "+919804${idx.toString().padStart(6, '0')}"
            smsProvider.addRow(idx, idx, phone, "Untouched SMS $idx", baseNow - 120_000L + idx * 1_000L, read = 1)
        }
    }

    private suspend fun assertBatchedDeletionFallback(
        mmsProvider: RecordingDeletionMmsProvider,
        configureFailure: () -> Unit,
    ) {
        smsProvider.clear()
        mmsProvider.clear()
        val baseNow = 1_765_000_000_000L
        smsProvider.addRow(1L, 1L, "+919805000001", "Only SMS 1", baseNow - 1_000L, read = 1)
        for (idx in 2L..25L) {
            val phone = "+919805${idx.toString().padStart(6, '0')}"
            smsProvider.addRow(idx, idx, phone, "Older fallback SMS $idx", baseNow - 600_000L + idx * 1_000L, read = 1)
            smsProvider.addRow(100L + idx, idx, phone, "Deleted fallback SMS $idx", baseNow - 60_000L + idx * 1_000L, read = 0)
        }
        val loader = createLoader(clock = AtomicLong(baseNow), quarantineEnabled = false, batchIngestor = createTrackingIngestor())
        assertEquals(25, loader.loadThreadsReadOnly().size)

        (listOf(1L) + (102L..125L).toList()).forEach { smsProvider.removeRow(it) }
        smsProvider.recordedQueries.clear()
        mmsProvider.recordedQueries.clear()
        configureFailure()

        val afterDelete = loader.loadThreadsReadOnly()
        assertTrue("Failure in batched thread query must trigger watermark-0 rebuild", didWatermarkZeroRescan())
        assertEquals(24, afterDelete.size)
        assertTrue(afterDelete.none { it.threadId == 1L })
        assertEquals("Older fallback SMS 25", afterDelete.first { it.threadId == 25L }.snippet)
    }

    private suspend fun measureTargetedDeletionMs(
        messageCount: Int,
        deleteCount: Int,
    ): Long {
        smsProvider.clear()
        val baseNow = 1_765_000_000_000L
        for (idx in 1..messageCount) {
            smsProvider.addRow(
                id = idx.toLong(),
                threadId = idx.toLong(),
                address = "+919803${idx.toString().padStart(6, '0')}",
                body = "Deletion benchmark message $idx",
                date = baseNow - (messageCount - idx) * 1_000L,
                read = 1,
            )
        }
        val loader = createLoader(clock = AtomicLong(baseNow), quarantineEnabled = false, batchIngestor = createTrackingIngestor())
        val initial = loader.loadThreadsReadOnly()
        assertEquals(messageCount, initial.size)
        assertEquals(messageCount, loader.classificationCacheSizeForTesting())

        for (idx in 1..deleteCount) {
            smsProvider.removeRow(idx.toLong())
        }
        smsProvider.recordedQueries.clear()
        val startNs = System.nanoTime()
        val afterDelete = loader.loadThreadsReadOnly()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertFalse("Deletion of $deleteCount messages must stay on targeted refresh path", didWatermarkZeroRescan())
        assertEquals(messageCount - deleteCount, afterDelete.size)
        assertEquals(messageCount - deleteCount, loader.classificationCacheSizeForTesting())
        assertEquals(messageCount - deleteCount, loader.classificationCacheIndexedMessageCountForTesting())
        return elapsedMs
    }

    private fun didWatermarkZeroRescan(): Boolean =
        smsProvider.recordedQueries.any { query ->
            query.selection?.contains("${Telephony.Sms._ID} > ?") == true &&
                query.selectionArgs.firstOrNull() == "0"
        }

    private fun createTrackingIngestor(): TelephonySmsBatchIngestor {
        val storedIds = LinkedHashSet<String>()
        return object : TelephonySmsBatchIngestor {
            override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                messages.forEach { storedIds += it.smsId }
                return emptyMap()
            }

            override suspend fun reconcileDeletedTelephonyIdsDetailed(
                pageSize: Int,
                findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
            ): DeletedTelephonyReconciliationResult {
                val snapshot = storedIds.toList()
                val present = HashSet<String>(snapshot.size)
                for (chunk in snapshot.chunked(pageSize.coerceAtLeast(1))) {
                    val found = findPresentIds(chunk) ?: return DeletedTelephonyReconciliationResult()
                    present.addAll(found)
                }
                val missing = snapshot.filterTo(LinkedHashSet()) { it !in present }
                storedIds.removeAll(missing)
                return DeletedTelephonyReconciliationResult(
                    prunedCount = missing.size,
                    prunedIds = missing,
                )
            }
        }
    }

    private fun buildReadTargets(range: IntRange): List<ThreadReadTarget> =
        range.map { idx ->
            ThreadReadTarget(
                threadId = idx.toLong(),
                fallbackAddress = "+919800${idx.toString().padStart(6, '0')}",
            )
        }

    private fun measureMarkReadNanos(
        loader: ContentResolverTelephonyInboxThreadLoader,
        targets: List<ThreadReadTarget>,
        iterations: Int,
    ): Long {
        val startNs = System.nanoTime()
        repeat(iterations) {
            assertNotNull(loader.markThreadsReadInPlace(targets))
        }
        return System.nanoTime() - startNs
    }

    private fun testSummary(
        threadId: Long,
        sender: String,
        unreadCount: Int,
        timestamp: Long,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = if (threadId > 0L) "thread:$threadId" else "sender:$sender",
            threadId = threadId,
            senderAddress = sender,
            displayTitle = sender,
            avatarInitials = sender.take(2),
            snippet = "Test snippet",
            isMms = false,
            timestampEpochMs = timestamp,
            formattedTimestamp = "Now",
            unreadCount = unreadCount,
        )

    private fun createFallbackSorter(initialThreads: List<InboxThreadSummary>): DefaultBackgroundInboxSorter {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState =
                    MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit

                override fun isOnboardingCompletedSync(): Boolean = true
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = app.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
        val fallbackLoader =
            object : TelephonyInboxThreadLoader {
                override suspend fun loadThreadsReadOnly(onBatchProgress: (processed: Int, total: Int) -> Unit): List<InboxThreadSummary> =
                    initialThreads
            }
        return DefaultBackgroundInboxSorter(
            onboardingStateStore = onboardingStore,
            smsRoleController = roleController,
            accessGuard = accessGuard,
            inboxCounter =
                object : TelephonyInboxCounter {
                    override suspend fun countInboxMessagesReadOnly(): Int = initialThreads.size
                },
            ioDispatcher = Dispatchers.Unconfined,
            threadLoader = fallbackLoader,
        )
    }

    private fun seedQuarantineTestCorpus(baseNow: Long): AndroidContactsResolver {
        val knownSenders =
            (1..20).associate { idx ->
                val phone = "+9198000000${idx.toString().padStart(2, '0')}"
                phone to ContactSummary(displayName = "Friend $idx", phoneNumber = phone)
            }
        for (idx in 1..20) {
            val phone = "+9198000000${idx.toString().padStart(2, '0')}"
            smsProvider.addRow(
                id = idx.toLong(),
                threadId = idx.toLong(),
                address = phone,
                body = "Known contact msg $idx",
                date = baseNow - (30 - idx) * 60_000L,
                read = if (idx == 1) 0 else 1,
            )
        }
        for (idx in 21..25) {
            val phone = "+9199000000${idx.toString().padStart(2, '0')}"
            smsProvider.addRow(
                id = idx.toLong(),
                threadId = idx.toLong(),
                address = phone,
                body = "Unknown sender spam $idx",
                date = baseNow - idx * 60_000L,
                read = 0,
            )
        }
        val contactsProvider =
            Robolectric.setupContentProvider(FakeContactsProvider::class.java, ContactsContract.AUTHORITY)
        contactsProvider.setContacts(knownSenders)
        return AndroidContactsResolver(context = app)
    }

    private fun createLoader(
        clock: AtomicLong,
        quarantineEnabled: Boolean,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        batchIngestor: TelephonySmsBatchIngestor = NoOpTelephonySmsBatchIngestor,
        watermarkStore: TelephonySyncWatermarkStore = InMemoryTelephonySyncWatermarkStore(),
    ): ContentResolverTelephonyInboxThreadLoader {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState =
                    MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit

                override fun isOnboardingCompletedSync(): Boolean = true
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = app.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
        return ContentResolverTelephonyInboxThreadLoader(
            context = app,
            accessGuard = accessGuard,
            ioDispatcher = Dispatchers.Unconfined,
            batchIngestor = batchIngestor,
            watermarkStore = watermarkStore,
            threadTriageStateDao = database.threadTriageStateDao(),
            contactsResolver = contactsResolver,
            preferenceReader =
                TelephonyMetadataPreferenceReader.fixed(
                    quarantineUnknownSendersEnabled = quarantineEnabled,
                ),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            trustedSenderDao = database.trustedSenderDao(),
        ).apply {
            clockMillisProvider = { clock.get() }
        }
    }

    data class RecordedQuery(
        val projection: Array<out String>?,
        val selection: String?,
        val selectionArgs: List<String> = emptyList(),
    )

    data class TestSmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val date: Long,
        val read: Int,
        val type: Int,
        val subId: Int,
    )

    class RecordingUnreadProjectionSmsProvider : ContentProvider() {
        val rows = ArrayList<TestSmsRow>()
        private val rowsById = LinkedHashMap<Long, TestSmsRow>()
        val recordedQueries = ArrayList<RecordedQuery>()
        var failOnThreadInQuery: (() -> Throwable)? = null

        fun clear() {
            rows.clear()
            rowsById.clear()
            recordedQueries.clear()
            failOnThreadInQuery = null
        }

        @Suppress("LongParameterList")
        fun addRow(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            date: Long,
            read: Int = 1,
            type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId: Int = 1,
        ) {
            val row = TestSmsRow(id, threadId, address, body, date, read, type, subId)
            rows += row
            rowsById[id] = row
        }

        fun removeRow(id: Long) {
            rows.removeAll { it.id == id }
            rowsById.remove(id)
        }

        fun updateRowRead(
            id: Long,
            read: Int,
        ) {
            val index = rows.indexOfFirst { it.id == id }
            if (index >= 0) {
                val updated = rows[index].copy(read = read)
                rows[index] = updated
                rowsById[id] = updated
            }
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            recordedQueries +=
                RecordedQuery(
                    projection = projection?.copyOf(),
                    selection = selection,
                    selectionArgs = selectionArgs?.toList().orEmpty(),
                )
            if (selection?.contains("${Telephony.Sms.THREAD_ID} IN (") == true) {
                failOnThreadInQuery?.invoke()?.let { throw it }
            }
            val cols = projection ?: DEFAULT_SMS_COLUMNS
            val cursor = MatrixCursor(cols)
            for (row in filterRows(selection, selectionArgs)) {
                cursor.addRow(buildRowValues(cols, row))
            }
            return cursor
        }

        private fun filterRows(
            selection: String?,
            selectionArgs: Array<out String>?,
        ): List<TestSmsRow> {
            filterByDirectSelection(selection, selectionArgs)?.let { return it }
            val afterId =
                if (selection?.contains("${Telephony.Sms._ID} > ?") == true) {
                    selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
                } else {
                    0L
                }
            val hasUnread = selection?.contains("${Telephony.Sms.READ} = 0") == true
            val hasDraft = selection?.contains("${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_DRAFT}") == true
            return rows
                .filter { row ->
                    row.id > afterId &&
                        when {
                            hasUnread && hasDraft -> row.read == 0 || row.type == Telephony.Sms.MESSAGE_TYPE_DRAFT
                            hasUnread -> row.read == 0 && row.type != Telephony.Sms.MESSAGE_TYPE_DRAFT
                            hasDraft -> row.type == Telephony.Sms.MESSAGE_TYPE_DRAFT
                            else -> true
                        }
                }.sortedBy { it.id }
        }

        private fun filterByDirectSelection(
            selection: String?,
            selectionArgs: Array<out String>?,
        ): List<TestSmsRow>? =
            when {
                selection?.contains("${Telephony.Sms._ID} IN (") == true ->
                    selectionArgs
                        .orEmpty()
                        .mapNotNull { arg -> arg.toLongOrNull()?.let { rowsById[it] } }
                        .sortedBy { it.id }
                selection?.contains("${Telephony.Sms.THREAD_ID} IN (") == true -> {
                    val targetThreadIds = selectionArgs.orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
                    rows.filter { it.threadId in targetThreadIds }.sortedBy { it.id }
                }
                selection?.trim() == "${Telephony.Sms.THREAD_ID} = ?" -> {
                    val targetThreadId = selectionArgs?.firstOrNull()?.toLongOrNull()
                    if (targetThreadId == null) emptyList() else rows.filter { it.threadId == targetThreadId }.sortedBy { it.id }
                }
                else -> null
            }

        private fun buildRowValues(
            cols: Array<out String>,
            row: TestSmsRow,
        ): Array<Any> =
            Array(cols.size) { index ->
                when (cols[index]) {
                    Telephony.Sms._ID -> row.id
                    Telephony.Sms.THREAD_ID -> row.threadId
                    Telephony.Sms.ADDRESS -> row.address
                    Telephony.Sms.BODY -> row.body
                    Telephony.Sms.DATE -> row.date
                    Telephony.Sms.DATE_SENT -> row.date
                    Telephony.Sms.READ -> row.read
                    Telephony.Sms.TYPE -> row.type
                    Telephony.Sms.SUBSCRIPTION_ID -> row.subId
                    else -> 0
                }
            }

        private companion object {
            val DEFAULT_SMS_COLUMNS =
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.DATE_SENT,
                    Telephony.Sms.READ,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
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

    class FakeContactsProvider : ContentProvider() {
        private var contactsByPhone: Map<String, ContactSummary> = emptyMap()

        fun setContacts(contacts: Map<String, ContactSummary>) {
            contactsByPhone = contacts
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection
                    ?: arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                        ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                        ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                    )
            val cursor = MatrixCursor(cols)
            val argsSet = selectionArgs?.toSet().orEmpty()
            for ((phone, summary) in contactsByPhone) {
                if (argsSet.isNotEmpty() && phone !in argsSet && phone.filter { it.isDigit() } !in argsSet) {
                    continue
                }
                val values =
                    Array<Any?>(cols.size) { index ->
                        when (cols[index]) {
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME -> summary.displayName
                            ContactsContract.CommonDataKinds.Phone.NUMBER -> summary.phoneNumber
                            ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER -> summary.phoneNumber
                            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI -> summary.photoThumbnailUri
                            ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY -> summary.lookupKey
                            else -> null
                        }
                    }
                cursor.addRow(values)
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

private data class DeletionTestMmsRow(
    val id: Long,
    val threadId: Long,
    val dateSec: Long,
    val sender: String,
    val text: String,
)

private class RecordingDeletionMmsProvider : ContentProvider() {
    val rows = LinkedHashMap<Long, DeletionTestMmsRow>()
    val recordedQueries = ArrayList<WaveN9InboxSorterPerformanceTest.RecordedQuery>()
    var failOnThreadInQuery: (() -> Throwable)? = null

    fun clear() {
        rows.clear()
        recordedQueries.clear()
        failOnThreadInQuery = null
    }

    fun addMms(
        id: Long,
        threadId: Long,
        dateSec: Long,
        sender: String,
        text: String,
    ) {
        rows[id] = DeletionTestMmsRow(id = id, threadId = threadId, dateSec = dateSec, sender = sender, text = text)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val segments = uri.pathSegments
        return when {
            segments.isEmpty() -> queryRootMms(projection, selection, selectionArgs)
            segments.size == 1 && segments[0] == "addr" -> queryAddrBatch(projection, selectionArgs)
            segments.size == 1 && segments[0] == "part" -> queryPartBatch(projection, selectionArgs)
            else -> MatrixCursor(projection ?: emptyArray())
        }
    }

    private fun queryRootMms(
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Cursor {
        recordedQueries +=
            WaveN9InboxSorterPerformanceTest.RecordedQuery(
                projection = projection?.copyOf(),
                selection = selection,
                selectionArgs = selectionArgs?.toList().orEmpty(),
            )
        if (selection?.contains("${Telephony.Mms.THREAD_ID} IN (") == true) {
            failOnThreadInQuery?.invoke()?.let { throw it }
        }
        val cols = projection ?: arrayOf(BaseColumns._ID)
        val filtered = filterRootRows(selection, selectionArgs)
        val cursor = MatrixCursor(cols)
        for (row in filtered) {
            cursor.addRow(buildMmsRowValues(cols, row))
        }
        return cursor
    }

    private fun filterRootRows(
        selection: String?,
        selectionArgs: Array<out String>?,
    ): List<DeletionTestMmsRow> {
        val all = rows.values.sortedBy { it.id }
        val args = selectionArgs.orEmpty()
        return when {
            selection == null -> all
            selection.contains("_id > ?") && args.isNotEmpty() -> {
                val afterId = args[0].toLongOrNull() ?: 0L
                all.filter { it.id > afterId }
            }
            selection.contains("${Telephony.Mms.THREAD_ID} IN (") -> {
                val threadIds = args.mapNotNull { it.toLongOrNull() }.toSet()
                all.filter { it.threadId in threadIds }
            }
            selection.contains("${Telephony.Mms.THREAD_ID} = ?") && args.isNotEmpty() -> {
                val threadId = args[0].toLongOrNull() ?: 0L
                all.filter { it.threadId == threadId }
            }
            selection.contains("IN (") -> {
                val ids = args.mapNotNull { it.toLongOrNull() }.toSet()
                all.filter { it.id in ids }
            }
            else -> all
        }
    }

    private fun buildMmsRowValues(
        cols: Array<out String>,
        row: DeletionTestMmsRow,
    ): Array<Any?> =
        Array(cols.size) { idx ->
            when (cols[idx]) {
                BaseColumns._ID -> row.id
                Telephony.Mms.THREAD_ID -> row.threadId
                Telephony.Mms.DATE -> row.dateSec
                Telephony.Mms.DATE_SENT -> row.dateSec
                Telephony.Mms.READ -> 1
                Telephony.Mms.MESSAGE_BOX -> Telephony.Mms.MESSAGE_BOX_INBOX
                Telephony.Mms.MESSAGE_TYPE -> 132
                Telephony.Mms.SUBJECT -> ""
                Telephony.Mms.MESSAGE_SIZE -> 2048L
                Telephony.Mms.STATUS -> 128
                Telephony.Mms.SUBSCRIPTION_ID -> 1
                else -> null
            }
        }

    private fun queryAddrBatch(
        projection: Array<out String>?,
        selectionArgs: Array<out String>?,
    ): Cursor {
        val idSet = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet().orEmpty()
        val cols = projection ?: arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS)
        val cursor = MatrixCursor(cols)
        for (row in rows.values.filter { idSet.isEmpty() || it.id in idSet }) {
            val values: Array<Any?> =
                Array(cols.size) { idx ->
                    when (cols[idx]) {
                        Telephony.Mms.Addr.MSG_ID -> row.id
                        Telephony.Mms.Addr.TYPE -> 137
                        Telephony.Mms.Addr.ADDRESS -> row.sender
                        else -> null
                    }
                }
            cursor.addRow(values)
        }
        return cursor
    }

    private fun queryPartBatch(
        projection: Array<out String>?,
        selectionArgs: Array<out String>?,
    ): Cursor {
        val idSet = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet().orEmpty()
        val cols =
            projection ?: arrayOf(
                BaseColumns._ID,
                Telephony.Mms.Part.MSG_ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT,
            )
        val cursor = MatrixCursor(cols)
        for ((index, row) in rows.values.filter { idSet.isEmpty() || it.id in idSet }.withIndex()) {
            val values: Array<Any?> =
                Array(cols.size) { idx ->
                    when (cols[idx]) {
                        BaseColumns._ID -> (index + 1).toLong()
                        Telephony.Mms.Part.MSG_ID -> row.id
                        Telephony.Mms.Part.SEQ -> 0
                        Telephony.Mms.Part.CONTENT_TYPE -> "text/plain"
                        Telephony.Mms.Part.TEXT -> row.text
                        else -> null
                    }
                }
            cursor.addRow(values)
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
