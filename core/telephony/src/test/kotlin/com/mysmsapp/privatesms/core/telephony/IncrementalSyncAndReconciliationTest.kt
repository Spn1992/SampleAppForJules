package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class IncrementalSyncAndReconciliationTest {
    @Test
    fun `loadThreadsReadOnly streams in bounded 250-row keyset pages and only reads new rows after watermark`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms")
            Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            smsProvider.rows.clear()
            smsProvider.querySelections.clear()

            val nowMs = System.currentTimeMillis()
            for (i in 1..600) {
                smsProvider.rows[i.toLong()] =
                    PagedSmsRow(
                        id = i.toLong(),
                        threadId = (i % 5 + 1).toLong(),
                        address = "+91980000000${i % 5}",
                        body = "Message number $i",
                        dateMs = nowMs - (1000 - i) * 1000L,
                    )
            }

            val guard = authorizedGuard()
            val watermarkStore = InMemoryTelephonySyncWatermarkStore()
            val ingestedBatchSizes = mutableListOf<Int>()
            val storedIds = linkedSetOf<String>()
            val ingestor =
                object : TelephonySmsBatchIngestor {
                    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                        ingestedBatchSizes += messages.size
                        messages.forEach { storedIds += it.smsId }
                        return emptyMap()
                    }
                }

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = guard,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    batchIngestor = ingestor,
                    batchSize = 250,
                    watermarkStore = watermarkStore,
                )

            val initialThreads = loader.loadThreadsReadOnly()
            assertEquals(5, initialThreads.size)
            assertEquals(listOf(250, 250, 100), ingestedBatchSizes)
            assertTrue(ingestedBatchSizes.all { it <= 250 })
            assertEquals(600L, watermarkStore.getLastSmsId())
            assertEquals(600, storedIds.size)

            // Append 3 new SMS messages and verify second sync ONLY ingests _id > 600
            ingestedBatchSizes.clear()
            smsProvider.querySelections.clear()
            for (i in 601..603) {
                smsProvider.rows[i.toLong()] =
                    PagedSmsRow(
                        id = i.toLong(),
                        threadId = 99L,
                        address = "+919911223344",
                        body = "Fresh arrival $i",
                        dateMs = nowMs + i * 1000L,
                    )
            }

            val updatedThreads = loader.loadThreadsReadOnly()
            assertEquals(listOf(3), ingestedBatchSizes)
            assertEquals(603L, watermarkStore.getLastSmsId())
            assertEquals(6, updatedThreads.size)
            assertEquals("+919911223344", updatedThreads.first().senderAddress)
            assertTrue(
                "Incremental query must start from watermark 600",
                smsProvider.querySelections.any { it.contains("_id > ?") && it.contains("[600]") },
            )
        }

    @Test
    fun `loadThreadsReadOnly batches MMS addr and part queries once per page instead of 2 queries per row`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            mmsProvider.clear()

            val nowSec = System.currentTimeMillis() / 1000L
            for (i in 1..10) {
                val mmsId = i.toLong()
                mmsProvider.mmsRows[mmsId] =
                    BatchedMmsRow(
                        id = mmsId,
                        threadId = (100 + i).toLong(),
                        dateSec = nowSec - (20 - i),
                        subject = "Photo $i",
                        size = 2048L,
                    )
                mmsProvider.addrRows +=
                    BatchedAddrRow(
                        msgId = mmsId,
                        type = 137,
                        address = "+9198765432${10 + i}",
                    )
                mmsProvider.partRows +=
                    BatchedPartRow(
                        msgId = mmsId,
                        seq = 0,
                        contentType = "image/jpeg",
                        text = "",
                    )
                mmsProvider.partRows +=
                    BatchedPartRow(
                        msgId = mmsId,
                        seq = 1,
                        contentType = "text/plain",
                        text = "Caption $i",
                    )
            }

            val guard = authorizedGuard()
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = guard,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    batchSize = 250,
                    watermarkStore = InMemoryTelephonySyncWatermarkStore(),
                )

            val threads = loader.loadThreadsReadOnly()
            assertEquals(10, threads.size)
            assertEquals(1, mmsProvider.batchAddrQueryCount.get())
            assertEquals(1, mmsProvider.batchPartQueryCount.get())
            assertEquals(0, mmsProvider.perRowAddrQueryCount.get())
            assertEquals(0, mmsProvider.perRowPartQueryCount.get())
            assertTrue(threads.any { it.senderAddress == "+919876543220" && it.snippet.contains("Caption 10") })
        }

    @Test
    fun `DefaultBackgroundInboxSorter coalesces concurrent refreshes during active sync into one follow-up pass`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val onboardingStore = TestOnboardingStore(OnboardingCompletionState.Completed)
            val roleController = TestRoleController(held = true)
            val guard = TelephonyAccessGuard(onboardingStore, roleController)

            val firstPassStarted = CompletableDeferred<Unit>()
            val releaseFirstPass = CompletableDeferred<Unit>()
            val loadCount = AtomicInteger(0)

            val loader =
                object : TelephonyInboxThreadLoader {
                    override suspend fun loadThreadsReadOnly(
                        onBatchProgress: (processed: Int, total: Int) -> Unit,
                    ): List<InboxThreadSummary> {
                        val runNumber = loadCount.incrementAndGet()
                        if (runNumber == 1) {
                            firstPassStarted.complete(Unit)
                            releaseFirstPass.await()
                        }
                        return emptyList()
                    }
                }
            val counter =
                object : TelephonyInboxCounter {
                    override suspend fun countInboxMessagesReadOnly(): Int = loadCount.get()
                }

            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = onboardingStore,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = counter,
                    ioDispatcher = testDispatcher,
                    threadLoader = loader,
                    refreshDebounceMs = 200L,
                )

            // Start active sync #1
            sorter.refreshInboxIfAuthorized()
            advanceUntilIdle()
            assertTrue(firstPassStarted.isCompleted)
            assertEquals(1, loadCount.get())

            // Fire 5 concurrent SMS/MMS triggers while sync #1 is active
            sorter.refreshInboxIfAuthorized()
            sorter.requestDebouncedRefreshIfAuthorized()
            sorter.refreshInboxIfAuthorized()
            sorter.requestDebouncedRefreshIfAuthorized()
            sorter.refreshInboxIfAuthorized()

            // Release sync #1 -> must run exactly ONE coalesced follow-up pass (total = 2)
            releaseFirstPass.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, loadCount.get())

            // Rapid debounced bursts when idle coalesce into a single refresh after debounce window
            sorter.requestDebouncedRefreshIfAuthorized()
            advanceTimeBy(50L)
            sorter.requestDebouncedRefreshIfAuthorized()
            advanceTimeBy(50L)
            sorter.requestDebouncedRefreshIfAuthorized()
            assertEquals(2, loadCount.get())

            advanceTimeBy(250L)
            advanceUntilIdle()
            assertEquals(3, loadCount.get())
        }

    @Test
    fun `loadThreadsReadOnly halts pagination immediately when ROLE_SMS is revoked mid-sync`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms")
            Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            smsProvider.rows.clear()

            val nowMs = System.currentTimeMillis()
            for (i in 1..15) {
                smsProvider.rows[i.toLong()] =
                    PagedSmsRow(
                        id = i.toLong(),
                        threadId = i.toLong(),
                        address = "+919800000$i",
                        body = "Hello $i",
                        dateMs = nowMs - i * 1000L,
                    )
            }

            val onboardingStore = TestOnboardingStore(OnboardingCompletionState.Completed)
            val roleController = TestRoleController(held = true)
            val guard = TelephonyAccessGuard(onboardingStore, roleController)
            val ingestedPages = AtomicInteger(0)

            val ingestor =
                object : TelephonySmsBatchIngestor {
                    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                        if (ingestedPages.incrementAndGet() == 1) {
                            // Revoke ROLE_SMS after page 1
                            roleController.held = false
                        }
                        return emptyMap()
                    }
                }

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = guard,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    batchIngestor = ingestor,
                    batchSize = 5,
                    watermarkStore = InMemoryTelephonySyncWatermarkStore(),
                )

            val threads = loader.loadThreadsReadOnly()
            assertTrue("Must return empty when role revoked mid-sync", threads.isEmpty())
            assertEquals("Must stop immediately after page 1 when role is revoked", 1, ingestedPages.get())
        }

    @Test
    fun `loadThreadsReadOnly reconciles externally deleted SMS and removes stale thread`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms")
            Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            smsProvider.rows.clear()

            val nowMs = System.currentTimeMillis()
            smsProvider.rows[1L] = PagedSmsRow(1L, 10L, "AX-HDFCBK-S", "INR 500 debited", nowMs - 2000L)
            smsProvider.rows[2L] = PagedSmsRow(2L, 20L, "+919811112222", "Keep me", nowMs - 1000L)

            val storedIds = linkedSetOf<String>()
            val ingestor =
                object : TelephonySmsBatchIngestor {
                    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                        messages.forEach { storedIds += it.smsId }
                        return emptyMap()
                    }

                    override suspend fun reconcileDeletedTelephonyIds(
                        pageSize: Int,
                        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
                    ): Int {
                        val snapshot = storedIds.toList()
                        val present = findPresentIds(snapshot) ?: return 0
                        val missing = snapshot.filter { it !in present }
                        storedIds.removeAll(missing.toSet())
                        return missing.size
                    }
                }

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    batchIngestor = ingestor,
                    batchSize = 250,
                    watermarkStore = InMemoryTelephonySyncWatermarkStore(),
                )

            assertEquals(2, loader.loadThreadsReadOnly().size)
            assertEquals(setOf("sms:1", "sms:2"), storedIds)

            // Externally delete sms:1 from TelephonyProvider
            smsProvider.rows.remove(1L)

            val afterDeleteThreads = loader.loadThreadsReadOnly()
            assertEquals(setOf("sms:2"), storedIds)
            assertEquals(1, afterDeleteThreads.size)
            assertEquals("+919811112222", afterDeleteThreads.single().senderAddress)
        }

    @Test
    @Suppress("LongMethod")
    fun `cold restart with SharedPreferences watermarks hydrates persisted summaries and merges new SMS`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms")
            Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            smsProvider.rows.clear()
            smsProvider.querySelections.clear()

            val nowMs = System.currentTimeMillis()
            smsProvider.rows[1L] = PagedSmsRow(1L, 10L, "AX-HDFCBK-S", "INR 500 debited", nowMs - 3000L, read = 0)
            smsProvider.rows[2L] = PagedSmsRow(2L, 20L, "+919811112222", "Dinner at 8?", nowMs - 2000L, read = 1)

            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val watermarks = SharedPreferencesTelephonySyncWatermarkStore(context).also { it.reset() }
            try {
                val summaryDao = db.inboxThreadSummaryDao()
                val firstLoader =
                    ContentResolverTelephonyInboxThreadLoader(
                        context = context,
                        accessGuard = authorizedGuard(),
                        ioDispatcher = StandardTestDispatcher(testScheduler),
                        watermarkStore = watermarks,
                        inboxThreadSummaryDao = summaryDao,
                    )

                val initialThreads = firstLoader.loadThreadsReadOnly()
                assertEquals(2, initialThreads.size)
                assertEquals(2L, watermarks.getLastSmsId())
                assertEquals(2, summaryDao.countAll())

                // Simulate cold process restart: brand new loader instance, same SharedPreferences + SQLCipher DB
                smsProvider.querySelections.clear()
                val coldLoader =
                    ContentResolverTelephonyInboxThreadLoader(
                        context = context,
                        accessGuard = authorizedGuard(),
                        ioDispatcher = StandardTestDispatcher(testScheduler),
                        watermarkStore = SharedPreferencesTelephonySyncWatermarkStore(context),
                        inboxThreadSummaryDao = summaryDao,
                    )

                val coldThreads = coldLoader.loadThreadsReadOnly()
                assertEquals(2, coldThreads.size)
                assertTrue(
                    "Cold start must only query rows above persisted watermark 2",
                    smsProvider.querySelections.any { it.contains("_id > ?") && it.contains("[2]") },
                )
                assertTrue(
                    "Cold start must not rescan from watermark 0",
                    smsProvider.querySelections.none { it.contains("_id > ?") && it.contains("[0]") },
                )

                // Arrive 1 new SMS after cold restart -> both new thread and previously synced threads returned
                smsProvider.rows[3L] = PagedSmsRow(3L, 30L, "+919900112233", "New arrival", nowMs + 1000L, read = 0)
                val afterArrival = coldLoader.loadThreadsReadOnly()
                assertEquals(3, afterArrival.size)
                assertEquals("+919900112233", afterArrival.first().senderAddress)
                assertEquals(3, summaryDao.countAll())
            } finally {
                watermarks.reset()
                db.close()
            }
        }

    @Test
    fun `upgraded install with non-zero watermarks and empty persisted summaries resets once and backfills`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms")
            Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            smsProvider.rows.clear()
            smsProvider.querySelections.clear()

            val nowMs = System.currentTimeMillis()
            smsProvider.rows[1L] = PagedSmsRow(1L, 10L, "+919800000001", "Older thread 1", nowMs - 2000L)
            smsProvider.rows[2L] = PagedSmsRow(2L, 20L, "+919800000002", "Older thread 2", nowMs - 1000L)

            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val watermarks = SharedPreferencesTelephonySyncWatermarkStore(context).also { it.reset() }
            try {
                // Simulate upgraded install: watermarks already at 2, inbox_thread_summaries empty
                watermarks.setLastSmsId(2L)
                assertEquals(0, db.inboxThreadSummaryDao().countAll())

                val loader =
                    ContentResolverTelephonyInboxThreadLoader(
                        context = context,
                        accessGuard = authorizedGuard(),
                        ioDispatcher = StandardTestDispatcher(testScheduler),
                        watermarkStore = watermarks,
                        inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                    )

                val backfilled = loader.loadThreadsReadOnly()
                assertEquals(2, backfilled.size)
                assertEquals(2, db.inboxThreadSummaryDao().countAll())
                assertEquals(2L, watermarks.getLastSmsId())
                assertTrue(
                    "Upgraded install must reset watermark once and backfill from 0",
                    smsProvider.querySelections.any { it.contains("_id > ?") && it.contains("[0]") },
                )
            } finally {
                watermarks.reset()
                db.close()
            }
        }

    @Test
    fun `markThreadAsRead reconciles unreadCount to zero on next refresh and persists across cold restart`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms")
            Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            smsProvider.rows.clear()

            val nowMs = System.currentTimeMillis()
            smsProvider.rows[1L] = PagedSmsRow(1L, 10L, "+919811112222", "Unread 1", nowMs - 2000L, read = 0)
            smsProvider.rows[2L] = PagedSmsRow(2L, 10L, "+919811112222", "Unread 2", nowMs - 1000L, read = 0)

            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val watermarks = SharedPreferencesTelephonySyncWatermarkStore(context).also { it.reset() }
            val dispatcher = StandardTestDispatcher(testScheduler)
            try {
                val guard = authorizedGuard()
                val loader =
                    ContentResolverTelephonyInboxThreadLoader(
                        context = context,
                        accessGuard = guard,
                        ioDispatcher = dispatcher,
                        watermarkStore = watermarks,
                        inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                    )
                val sorter =
                    DefaultBackgroundInboxSorter(
                        onboardingStateStore = TestOnboardingStore(OnboardingCompletionState.Completed),
                        smsRoleController = TestRoleController(held = true),
                        accessGuard = guard,
                        inboxCounter =
                            object : TelephonyInboxCounter {
                                override suspend fun countInboxMessagesReadOnly(): Int = smsProvider.rows.size
                            },
                        ioDispatcher = dispatcher,
                        threadLoader = loader,
                    )
                val repo =
                    AndroidTelephonyThreadRepository(
                        context = context,
                        accessGuard = guard,
                        backgroundInboxSorter = sorter,
                        ioDispatcher = dispatcher,
                    )

                assertEquals(2, loader.loadThreadsReadOnly().single().unreadCount)

                assertTrue(repo.markThreadAsRead(threadId = 10L, fallbackAddress = "+919811112222") > 0)
                advanceUntilIdle()
                assertEquals(0, loader.loadThreadsReadOnly().single().unreadCount)

                // Verify persisted summary reflects unreadCount == 0 on cold restart
                val coldLoader =
                    ContentResolverTelephonyInboxThreadLoader(
                        context = context,
                        accessGuard = guard,
                        ioDispatcher = dispatcher,
                        watermarkStore = SharedPreferencesTelephonySyncWatermarkStore(context),
                        inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                    )
                assertEquals(0, coldLoader.loadThreadsReadOnly().single().unreadCount)
            } finally {
                watermarks.reset()
                db.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `scoped move rule, single message override, rule deletion, and external deletion apply persisted rules without full rescan`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms")
            Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            smsProvider.rows.clear()
            smsProvider.querySelections.clear()

            val nowMs = 1_765_500_000_000L
            val promoBody = "Exclusive 40% cashback on festive shopping today!"
            smsProvider.rows[1L] = PagedSmsRow(1L, 10L, "AX-SHOPPR-S", promoBody, nowMs - 2000L)
            smsProvider.rows[2L] = PagedSmsRow(2L, 20L, "+919811112222", "Let's meet tomorrow", nowMs - 1000L)

            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scorer = JointSmsScorer()
            val watermarks = SharedPreferencesTelephonySyncWatermarkStore(context).also { it.reset() }
            val trackedStoredIds = linkedSetOf<String>()

            suspend fun scoreWithPersistedRules(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                val rules = db.scopedMoveRuleDao().getAllRules().map { it.toModel() }
                val overrides =
                    db
                        .singleMessageOverrideDao()
                        .getAllOverrides()
                        .associate { it.messageId to it.toModel() }
                return messages.associate { msg ->
                    msg.smsId to
                        scorer.classify(
                            sms = msg.toIncomingSms(),
                            scopedRules = rules,
                            singleMessageOverrides = overrides,
                        )
                }
            }

            val ingestor =
                object : TelephonySmsBatchIngestor {
                    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                        messages.forEach { trackedStoredIds += it.smsId }
                        return scoreWithPersistedRules(messages)
                    }

                    override suspend fun evaluateBatchWithPersistedRules(
                        messages: List<IngestedTelephonyMessage>,
                    ): Map<String, ClassificationDecision> = scoreWithPersistedRules(messages)

                    override suspend fun getRulesRevisionToken(): String {
                        val ruleCount = db.scopedMoveRuleDao().countAll()
                        val maxRuleUpdated = db.scopedMoveRuleDao().getMaxUpdatedAt()
                        val overrideCount = db.singleMessageOverrideDao().countAll()
                        val maxOverrideUpdated = db.singleMessageOverrideDao().getMaxUpdatedAt()
                        return "$ruleCount:$maxRuleUpdated:$overrideCount:$maxOverrideUpdated"
                    }

                    override suspend fun reconcileDeletedTelephonyIds(
                        pageSize: Int,
                        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
                    ): Int {
                        val snapshot = trackedStoredIds.toList()
                        val present = findPresentIds(snapshot) ?: return 0
                        val missing = snapshot.filter { it !in present }
                        trackedStoredIds.removeAll(missing.toSet())
                        return missing.size
                    }
                }

            try {
                val guard = authorizedGuard()
                val loader =
                    ContentResolverTelephonyInboxThreadLoader(
                        context = context,
                        accessGuard = guard,
                        ioDispatcher = dispatcher,
                        batchIngestor = ingestor,
                        watermarkStore = watermarks,
                        inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                    )
                val sorter =
                    DefaultBackgroundInboxSorter(
                        onboardingStateStore = TestOnboardingStore(OnboardingCompletionState.Completed),
                        smsRoleController = TestRoleController(held = true),
                        accessGuard = guard,
                        inboxCounter =
                            object : TelephonyInboxCounter {
                                override suspend fun countInboxMessagesReadOnly(): Int = smsProvider.rows.size
                            },
                        ioDispatcher = dispatcher,
                        threadLoader = loader,
                    )

                sorter.startInitialSortIfAuthorized()
                advanceUntilIdle()
                val initialShop = sorter.threads.value.first { it.threadId == 10L }
                assertEquals(SmsCategory.PROMOTIONS, initialShop.category)

                // 1. Apply ScopedMoveRule -> updates category without full provider rescan
                smsProvider.querySelections.clear()
                val header = TraiHeaderParser.parse("AX-SHOPPR-S")
                val rule =
                    ScopedMoveRule(
                        ruleId = "rule-shoppr-1",
                        normalizedSender = header.normalizedSender,
                        displaySender = "AX-SHOPPR-S",
                        scope = RuleScope.ALL_NON_OTP,
                        targetCategory = SmsCategory.PERSONAL,
                        customFolderName = null,
                        normalizedTemplateHash = SmsTemplateNormalizer.computeTemplateHash(promoBody),
                        intentLabels = emptySet(),
                        createdAtEpochMs = nowMs + 1000L,
                        updatedAtEpochMs = nowMs + 1000L,
                    )
                db.scopedMoveRuleDao().upsertRule(ScopedMoveRuleEntity.fromModel(rule))
                sorter.refreshInboxIfAuthorized()
                advanceUntilIdle()
                val movedShop = sorter.threads.value.first { it.threadId == 10L }
                assertEquals(SmsCategory.PERSONAL, movedShop.category)
                assertTrue(movedShop.matchesFilter(InboxFilterTab.ALL_MESSAGES))
                assertTrue(
                    "Move rule refresh must not rescan from watermark 0",
                    smsProvider.querySelections.none { it.contains("_id > ?") && it.contains("[0]") },
                )

                // 2. Delete ScopedMoveRule -> reverts category to PROMOTIONS
                db.scopedMoveRuleDao().deleteRuleById(rule.ruleId)
                sorter.refreshInboxIfAuthorized()
                advanceUntilIdle()
                assertEquals(
                    SmsCategory.PROMOTIONS,
                    sorter.threads.value
                        .first { it.threadId == 10L }
                        .category,
                )

                // 3. Apply SingleMessageOverride -> updates category to TRANSACTIONS
                db.singleMessageOverrideDao().upsertOverride(
                    SingleMessageOverrideEntity.fromModel(
                        SingleMessageOverride(
                            messageId = "sms:1",
                            targetCategory = SmsCategory.TRANSACTIONS,
                            customFolderName = null,
                            updatedAtEpochMs = nowMs + 2000L,
                        ),
                    ),
                )
                sorter.refreshInboxIfAuthorized()
                advanceUntilIdle()
                assertEquals(
                    SmsCategory.TRANSACTIONS,
                    sorter.threads.value
                        .first { it.threadId == 10L }
                        .category,
                )

                // 4. External deletion of sms:2 triggers rebuild -> remaining thread 10 retains persisted override
                smsProvider.rows.remove(2L)
                sorter.refreshInboxIfAuthorized()
                advanceUntilIdle()
                assertEquals(1, sorter.threads.value.size)
                assertEquals(
                    10L,
                    sorter.threads.value
                        .single()
                        .threadId,
                )
                assertEquals(
                    SmsCategory.TRANSACTIONS,
                    sorter.threads.value
                        .single()
                        .category,
                )
                assertEquals(1, db.inboxThreadSummaryDao().countAll())
            } finally {
                watermarks.reset()
                db.close()
            }
        }

    private fun IngestedTelephonyMessage.toIncomingSms(): IncomingSms =
        IncomingSms(
            messageId = smsId,
            sender = senderAddress,
            body = body,
            timestampEpochMs = timestampEpochMs,
            formattedTime = formattedTime,
            simSlot = simSlot,
        )

    @Test
    @Suppress("LongMethod")
    fun `single-SMS external deletion refreshes only affected threads without full rescan or replaceAll`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms")
            Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            smsProvider.rows.clear()
            smsProvider.querySelections.clear()

            val nowMs = System.currentTimeMillis()
            // Seed 500 single-message threads (IDs 1..500, threadIds 1001..1500)
            for (i in 1..500) {
                val id = i.toLong()
                smsProvider.rows[id] =
                    PagedSmsRow(
                        id = id,
                        threadId = 1000L + id,
                        address = "+9198000${i.toString().padStart(5, '0')}",
                        body = "Thread message $i",
                        dateMs = nowMs - (600 - i) * 1000L,
                        read = 1,
                    )
            }
            // Add a second (newer) message to thread 1002 so deleting it falls back to message #2
            smsProvider.rows[501L] =
                PagedSmsRow(
                    id = 501L,
                    threadId = 1002L,
                    address = "+919800000002",
                    body = "Newer message in thread 1002",
                    dateMs = nowMs - 10L,
                    read = 0,
                )

            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            var replaceAllCalls = 0
            var deleteByThreadKeysCalls = 0
            var upsertInChunksCalls = 0
            val realDao = db.inboxThreadSummaryDao()
            val spyDao =
                object : com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao by realDao {
                    override suspend fun replaceAll(summaries: List<com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity>) {
                        replaceAllCalls += 1
                        realDao.replaceAll(summaries)
                    }

                    override suspend fun deleteByThreadKeys(threadKeys: List<String>) {
                        deleteByThreadKeysCalls += 1
                        realDao.deleteByThreadKeys(threadKeys)
                    }

                    override suspend fun deleteByThreadKeysInChunks(threadKeys: List<String>) {
                        if (threadKeys.isNotEmpty()) {
                            deleteByThreadKeysCalls += 1
                        }
                        realDao.deleteByThreadKeysInChunks(threadKeys)
                    }

                    override suspend fun upsertInChunks(summaries: List<com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity>) {
                        if (summaries.isNotEmpty()) {
                            upsertInChunksCalls += 1
                        }
                        realDao.upsertInChunks(summaries)
                    }
                }

            val storedIds = linkedSetOf<String>()
            val ingestor =
                object : TelephonySmsBatchIngestor {
                    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                        messages.forEach { storedIds += it.smsId }
                        return emptyMap()
                    }

                    override suspend fun reconcileDeletedTelephonyIdsDetailed(
                        pageSize: Int,
                        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
                    ): DeletedTelephonyReconciliationResult {
                        val snapshot = storedIds.toList()
                        val present = findPresentIds(snapshot) ?: return DeletedTelephonyReconciliationResult()
                        val missing = snapshot.filter { it !in present }.toSet()
                        storedIds.removeAll(missing)
                        return DeletedTelephonyReconciliationResult(
                            prunedCount = missing.size,
                            prunedIds = missing,
                        )
                    }
                }

            try {
                val loader =
                    ContentResolverTelephonyInboxThreadLoader(
                        context = context,
                        accessGuard = authorizedGuard(),
                        ioDispatcher = StandardTestDispatcher(testScheduler),
                        batchIngestor = ingestor,
                        batchSize = 250,
                        watermarkStore = InMemoryTelephonySyncWatermarkStore(),
                        inboxThreadSummaryDao = spyDao,
                    )

                val initialThreads = loader.loadThreadsReadOnly()
                assertEquals(500, initialThreads.size)
                assertEquals(1, replaceAllCalls)

                // Reset counters and query log, then externally delete:
                // 1) sms:1 (the only message in thread 1001 -> thread should be deleted)
                // 2) sms:501 (the latest message in thread 1002 -> thread should revert to sms:2)
                smsProvider.querySelections.clear()
                replaceAllCalls = 0
                deleteByThreadKeysCalls = 0
                upsertInChunksCalls = 0
                smsProvider.rows.remove(1L)
                smsProvider.rows.remove(501L)

                val afterDelete = loader.loadThreadsReadOnly()

                assertEquals(499, afterDelete.size)
                assertEquals(499, realDao.countAll())
                assertTrue(afterDelete.none { it.threadId == 1001L })
                val refreshedThread1002 = afterDelete.first { it.threadId == 1002L }
                assertEquals("Thread message 2", refreshedThread1002.snippet)
                assertEquals(0, refreshedThread1002.unreadCount)

                // Must NOT trigger a full provider rescan from watermark 0 or replaceAll rewrite
                assertTrue(
                    "Targeted deletion refresh must not rescan from watermark 0; queries=${smsProvider.querySelections}",
                    smsProvider.querySelections.none { it.contains("_id > ?") && it.contains("[0]") },
                )
                val threadInQueries =
                    smsProvider.querySelections.filter { it.contains("${Telephony.Sms.THREAD_ID} IN (") }
                assertEquals(
                    "Targeted deletion refresh must issue one batched thread_id IN query; queries=${smsProvider.querySelections}",
                    1,
                    threadInQueries.size,
                )
                assertTrue(
                    "Targeted deletion refresh must query only affected thread_ids; query=${threadInQueries.single()}",
                    threadInQueries.single().contains("1001") && threadInQueries.single().contains("1002"),
                )
                assertEquals("Must not call replaceAll on targeted deletion", 0, replaceAllCalls)
                assertTrue("Must delete emptied thread via deleteByThreadKeys", deleteByThreadKeysCalls >= 1)
                assertTrue("Must upsert updated multi-message thread", upsertInChunksCalls >= 1)
            } finally {
                db.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `single vault restore for SMS and MMS tracks restored provider IDs for external read updates and deletions`() =
        runTest {
            val harness = createRestoreSyncHarness(wireRestoreHook = true)
            try {
                val origSmsId = harness.provider.seedSms(address = "+919811110001", body = "Vault SMS", read = true)
                val origMmsId = harness.seedMms(address = "+919811110002", subject = "Vault MMS", text = "MMS body", read = true)

                assertEquals(2, harness.reconciler.reconcileWithProvider().importedProviderMessages)
                val smsMetaId = harness.dao.findByProviderMessage(MessageProtocol.SMS, origSmsId)!!.messageMetaId
                val mmsMetaId = harness.dao.findByProviderMessage(MessageProtocol.MMS, origMmsId)!!.messageMetaId

                harness.stateMachine.lockToVault(listOf(smsMetaId, mmsMetaId))

                // Single-message restores via rematerializeBatchToProvider
                val restoredSms = harness.stateMachine.unvaultToInbox(listOf(smsMetaId)).single()
                val restoredMms = harness.stateMachine.unvaultToInbox(listOf(mmsMetaId)).single()
                val newSmsId = restoredSms.providerMessageId!!
                val newMmsId = restoredMms.providerMessageId!!
                assertTrue(newSmsId != origSmsId)
                assertTrue(newMmsId != origMmsId)

                // External read-state update -> reflected within the same app session
                harness.provider.setSmsRead(newSmsId, false)
                harness.provider.setMmsRead(newMmsId, false)
                harness.reconciler.reconcileWithProvider()
                assertFalse(harness.dao.getMessageMetaById(smsMetaId)!!.isRead)
                assertFalse(harness.dao.getMessageMetaById(mmsMetaId)!!.isRead)

                harness.provider.setSmsRead(newSmsId, true)
                harness.provider.setMmsRead(newMmsId, true)
                harness.reconciler.reconcileWithProvider()
                assertTrue(harness.dao.getMessageMetaById(smsMetaId)!!.isRead)
                assertTrue(harness.dao.getMessageMetaById(mmsMetaId)!!.isRead)

                // External deletion -> pruned via rotating slice verification (totalProviderRowCount = null)
                assertTrue(harness.provider.deleteSms(newSmsId))
                assertTrue(harness.provider.deleteMms(newMmsId))
                harness.advanceClockMillis(120_000L)
                val deleteReport = harness.reconciler.reconcileWithProvider()
                assertEquals(2, deleteReport.prunedExternallyDeletedProviderMessages)
                assertNull(harness.dao.getMessageMetaById(smsMetaId))
                assertNull(harness.dao.getMessageMetaById(mmsMetaId))
            } finally {
                harness.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `batch trash restore for SMS and MMS tracks restored provider IDs for external read updates and deletions`() =
        runTest {
            val harness = createRestoreSyncHarness(wireRestoreHook = true)
            try {
                val origSmsId = harness.provider.seedSms(address = "+919822220001", body = "Trash SMS", read = true)
                val origMmsId = harness.seedMms(address = "+919822220002", subject = "Trash MMS", text = "Trash body", read = true)

                assertEquals(2, harness.reconciler.reconcileWithProvider().importedProviderMessages)
                val smsMetaId = harness.dao.findByProviderMessage(MessageProtocol.SMS, origSmsId)!!.messageMetaId
                val mmsMetaId = harness.dao.findByProviderMessage(MessageProtocol.MMS, origMmsId)!!.messageMetaId

                harness.stateMachine.moveToTrash(listOf(smsMetaId, mmsMetaId))

                // Batch restore via commitPreparedRematerializations
                val restored = harness.stateMachine.restoreFromTrash(listOf(smsMetaId, mmsMetaId))
                assertEquals(2, restored.size)
                val newSmsId = restored.first { it.protocol == MessageProtocol.SMS }.providerMessageId!!
                val newMmsId = restored.first { it.protocol == MessageProtocol.MMS }.providerMessageId!!

                harness.provider.setSmsRead(newSmsId, false)
                harness.provider.setMmsRead(newMmsId, false)
                harness.reconciler.reconcileWithProvider()
                assertFalse(harness.dao.getMessageMetaById(smsMetaId)!!.isRead)
                assertFalse(harness.dao.getMessageMetaById(mmsMetaId)!!.isRead)

                assertTrue(harness.provider.deleteSms(newSmsId))
                assertTrue(harness.provider.deleteMms(newMmsId))
                harness.advanceClockMillis(120_000L)
                val deleteReport = harness.reconciler.reconcileWithProvider()
                assertEquals(2, deleteReport.prunedExternallyDeletedProviderMessages)
                assertNull(harness.dao.getMessageMetaById(smsMetaId))
                assertNull(harness.dao.getMessageMetaById(mmsMetaId))
            } finally {
                harness.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `targeted single-row URI sync registers existing restored PROVIDER_BACKED SMS and MMS for future sync`() =
        runTest {
            // Do NOT wire ProviderRestoreSyncHook to isolate reconcileSingleSms / reconcileSingleMms registration
            val harness = createRestoreSyncHarness(wireRestoreHook = false)
            try {
                val origSmsId = harness.provider.seedSms(address = "+919833330001", body = "URI sync SMS", read = true)
                val origMmsId = harness.seedMms(address = "+919833330002", subject = "URI sync MMS", text = "URI body", read = true)

                assertEquals(2, harness.reconciler.reconcileWithProvider().importedProviderMessages)
                val smsMetaId = harness.dao.findByProviderMessage(MessageProtocol.SMS, origSmsId)!!.messageMetaId
                val mmsMetaId = harness.dao.findByProviderMessage(MessageProtocol.MMS, origMmsId)!!.messageMetaId

                harness.stateMachine.lockToVault(listOf(smsMetaId, mmsMetaId))
                val restoredSmsId =
                    harness.stateMachine
                        .unvaultToInbox(listOf(smsMetaId))
                        .single()
                        .providerMessageId!!
                val restoredMmsId =
                    harness.stateMachine
                        .unvaultToInbox(listOf(mmsMetaId))
                        .single()
                        .providerMessageId!!

                // Targeted URI sync encounters existing PROVIDER_BACKED rows and registers them
                val smsUriReport = harness.reconciler.reconcileWithProvider(triggeredUri = "content://sms/$restoredSmsId")
                val mmsUriReport = harness.reconciler.reconcileWithProvider(triggeredUri = "content://mms/$restoredMmsId")
                assertEquals(0, smsUriReport.importedProviderMessages)
                assertEquals(0, mmsUriReport.importedProviderMessages)

                // Subsequent external read-state updates and deletions are reconciled
                harness.provider.setSmsRead(restoredSmsId, false)
                harness.provider.setMmsRead(restoredMmsId, false)
                harness.reconciler.reconcileWithProvider()
                assertFalse(harness.dao.getMessageMetaById(smsMetaId)!!.isRead)
                assertFalse(harness.dao.getMessageMetaById(mmsMetaId)!!.isRead)

                assertTrue(harness.provider.deleteSms(restoredSmsId))
                assertTrue(harness.provider.deleteMms(restoredMmsId))
                harness.advanceClockMillis(120_000L)
                val deleteReport = harness.reconciler.reconcileWithProvider()
                assertEquals(2, deleteReport.prunedExternallyDeletedProviderMessages)
                assertNull(harness.dao.getMessageMetaById(smsMetaId))
                assertNull(harness.dao.getMessageMetaById(mmsMetaId))
            } finally {
                harness.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `collection sync registers existing restored PROVIDER_BACKED rows while ignoring hidden rows`() =
        runTest {
            // Do NOT wire ProviderRestoreSyncHook to isolate importSmsWriteChunk / importMmsWriteChunk registration
            val harness = createRestoreSyncHarness(wireRestoreHook = false)
            try {
                val origSmsId = harness.provider.seedSms(address = "+919844440001", body = "Chunk SMS", read = true)
                val origMmsId = harness.seedMms(address = "+919844440002", subject = "Chunk MMS", text = "Chunk body", read = true)
                val stayVaultedSmsId = harness.provider.seedSms(address = "+919844440003", body = "Stay vaulted", read = true)

                assertEquals(3, harness.reconciler.reconcileWithProvider().importedProviderMessages)
                val smsMetaId = harness.dao.findByProviderMessage(MessageProtocol.SMS, origSmsId)!!.messageMetaId
                val mmsMetaId = harness.dao.findByProviderMessage(MessageProtocol.MMS, origMmsId)!!.messageMetaId
                val vaultedMetaId = harness.dao.findByProviderMessage(MessageProtocol.SMS, stayVaultedSmsId)!!.messageMetaId

                harness.stateMachine.lockToVault(listOf(smsMetaId, mmsMetaId, vaultedMetaId))
                val restored = harness.stateMachine.unvaultToInbox(listOf(smsMetaId, mmsMetaId))
                val restoredSmsId = restored.first { it.protocol == MessageProtocol.SMS }.providerMessageId!!
                val restoredMmsId = restored.first { it.protocol == MessageProtocol.MMS }.providerMessageId!!

                // Collection sync sees new provider IDs above watermark, finds existing DB rows, registers them without duplicating
                val syncReport = harness.reconciler.reconcileWithProvider()
                assertEquals(0, syncReport.importedProviderMessages)
                assertEquals(1, syncReport.preservedVaultMessages)

                // Subsequent external read-state updates and deletions are reconciled
                harness.provider.setSmsRead(restoredSmsId, false)
                harness.provider.setMmsRead(restoredMmsId, false)
                harness.reconciler.reconcileWithProvider()
                assertFalse(harness.dao.getMessageMetaById(smsMetaId)!!.isRead)
                assertFalse(harness.dao.getMessageMetaById(mmsMetaId)!!.isRead)

                assertTrue(harness.provider.deleteSms(restoredSmsId))
                assertTrue(harness.provider.deleteMms(restoredMmsId))
                harness.advanceClockMillis(120_000L)
                val deleteReport = harness.reconciler.reconcileWithProvider()
                assertEquals(2, deleteReport.prunedExternallyDeletedProviderMessages)
                assertNull(harness.dao.getMessageMetaById(smsMetaId))
                assertNull(harness.dao.getMessageMetaById(mmsMetaId))
                assertNotNull(harness.dao.getMessageMetaById(vaultedMetaId))
                assertEquals(MessageStorageState.VAULT_OWNED, harness.dao.getMessageMetaById(vaultedMetaId)!!.storageState)
            } finally {
                harness.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `partial-batch restore commit recovery registers committed provider IDs for external sync`() =
        runTest {
            val failOnSecondSmsInsert = AtomicInteger(0)
            val harness =
                createRestoreSyncHarness(
                    wireRestoreHook = true,
                    failSmsInsertOnCallNumber = 2,
                    smsInsertCounter = failOnSecondSmsInsert,
                )
            try {
                val origSms1 = harness.provider.seedSms(address = "+919855550001", body = "Partial batch 1", read = true)
                val origSms2 = harness.provider.seedSms(address = "+919855550002", body = "Partial batch 2", read = true)

                assertEquals(2, harness.reconciler.reconcileWithProvider().importedProviderMessages)
                val meta1Id = harness.dao.findByProviderMessage(MessageProtocol.SMS, origSms1)!!.messageMetaId
                val meta2Id = harness.dao.findByProviderMessage(MessageProtocol.SMS, origSms2)!!.messageMetaId

                harness.stateMachine.moveToTrash(listOf(meta1Id, meta2Id))
                failOnSecondSmsInsert.set(0)

                try {
                    harness.stateMachine.restoreFromTrash(listOf(meta1Id, meta2Id))
                    fail("Expected second SMS restore insert to fail")
                } catch (_: VaultTrashTransitionException) {
                    // Expected partial-batch failure
                }

                // First SMS was committed during partial-failure recovery; second remains TRASH_OWNED
                val committedMeta1 = harness.dao.getMessageMetaById(meta1Id)!!
                val remainingMeta2 = harness.dao.getMessageMetaById(meta2Id)!!
                assertEquals(MessageStorageState.PROVIDER_BACKED, committedMeta1.storageState)
                assertEquals(MessageStorageState.TRASH_OWNED, remainingMeta2.storageState)
                val restoredSms1Id = committedMeta1.providerMessageId!!

                // Committed row from partial recovery is already tracked for read-state updates & deletions
                harness.provider.setSmsRead(restoredSms1Id, false)
                harness.reconciler.reconcileWithProvider()
                assertFalse(harness.dao.getMessageMetaById(meta1Id)!!.isRead)

                assertTrue(harness.provider.deleteSms(restoredSms1Id))
                harness.advanceClockMillis(120_000L)
                val deleteReport = harness.reconciler.reconcileWithProvider()
                assertEquals(1, deleteReport.prunedExternallyDeletedProviderMessages)
                assertNull(harness.dao.getMessageMetaById(meta1Id))
                assertNotNull(harness.dao.getMessageMetaById(meta2Id))
                assertEquals(MessageStorageState.TRASH_OWNED, harness.dao.getMessageMetaById(meta2Id)!!.storageState)
            } finally {
                harness.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `registerRestoredProviderMessages before baseline hydration merges cleanly and ignores hidden or null-id records`() =
        runTest {
            val harness = createRestoreSyncHarness(wireRestoreHook = true)
            try {
                val restoredSmsId = harness.provider.seedSms(address = "+919866660001", body = "Pre-hydration restored", read = true)
                val now = harness.clock.get()
                val restoredMetaId =
                    harness.dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 101L,
                            address = "+919866660001",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = restoredSmsId,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = now,
                            isRead = true,
                            displayTitle = "+919866660001",
                            previewSummary = "Pre-hydration restored",
                            attachmentCount = 0,
                            mmsPhotoCount = 0,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )
                val vaultedMetaId =
                    harness.dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 102L,
                            address = "+919866660002",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = 99_001L,
                            storageState = MessageStorageState.VAULT_OWNED,
                            timestampMillis = now,
                            isRead = true,
                            displayTitle = "+919866660002",
                            previewSummary = "Vaulted",
                            attachmentCount = 0,
                            mmsPhotoCount = 0,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )
                val trashMetaId =
                    harness.dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 103L,
                            address = "+919866660003",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = 99_002L,
                            storageState = MessageStorageState.TRASH_OWNED,
                            timestampMillis = now,
                            isRead = true,
                            displayTitle = "+919866660003",
                            previewSummary = "Trashed",
                            attachmentCount = 0,
                            mmsPhotoCount = 0,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )

                // Register before ensureBaselineHydrated() has ever run
                harness.reconciler.registerRestoredProviderMessages(
                    listOf(
                        harness.dao.getMessageMetaById(restoredMetaId)!!.toDomainModel(),
                        harness.dao.getMessageMetaById(vaultedMetaId)!!.toDomainModel(),
                        harness.dao.getMessageMetaById(trashMetaId)!!.toDomainModel(),
                        MessageMetaRecord(
                            messageMetaId = 777_777L,
                            threadId = 104L,
                            address = "+919866660004",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = null,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            originBeforeTrash = null,
                            timestampMillis = now,
                            isRead = true,
                            displayTitle = "+919866660004",
                            previewSummary = "Null provider ID",
                            attachmentCount = 0,
                            mmsPhotoCount = 0,
                            trashedAtMillis = null,
                            purgeEligibleAtMillis = null,
                        ),
                    ),
                )

                // External read update & deletion after baseline hydration
                harness.provider.setSmsRead(restoredSmsId, false)
                harness.reconciler.reconcileWithProvider()
                assertFalse(harness.dao.getMessageMetaById(restoredMetaId)!!.isRead)

                assertTrue(harness.provider.deleteSms(restoredSmsId))
                harness.advanceClockMillis(120_000L)
                val deleteReport = harness.reconciler.reconcileWithProvider()
                assertEquals(1, deleteReport.prunedExternallyDeletedProviderMessages)
                assertNull(harness.dao.getMessageMetaById(restoredMetaId))
                assertNotNull(harness.dao.getMessageMetaById(vaultedMetaId))
                assertNotNull(harness.dao.getMessageMetaById(trashMetaId))
            } finally {
                harness.close()
            }
        }

    private fun createRestoreSyncHarness(
        wireRestoreHook: Boolean,
        failSmsInsertOnCallNumber: Int? = null,
        smsInsertCounter: AtomicInteger? = null,
    ): RestoreSyncTestHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val tempDir = Files.createTempDirectory("restore-sync-test-").toFile()
        val provider = AospSimulatingTelephonyProvider(File(tempDir, "provider_mms"))
        val gateway =
            NullTotalCountTelephonyProviderGateway(
                delegate = provider,
                failSmsInsertOnCallNumber = failSmsInsertOnCallNumber,
                smsInsertCounter = smsInsertCounter,
            )
        val crypto = TinkStreamingAttachmentCrypto(File(tempDir, "vault_files"), EphemeralAesGcmKeyWrapper())
        val clock = AtomicLong(1_730_000_000_000L)
        lateinit var reconciler: TelephonySyncReconciler
        val stateMachine =
            VaultTrashStateMachine(
                dao = db.vaultTrashDao(),
                providerGateway = gateway,
                attachmentCrypto = crypto,
                clockMillis = { clock.get() },
                providerRestoreSyncHook =
                    if (wireRestoreHook) {
                        ProviderRestoreSyncHook { records ->
                            reconciler.registerRestoredProviderMessages(records)
                        }
                    } else {
                        ProviderRestoreSyncHook.NO_OP
                    },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = db.vaultTrashDao(),
                providerGateway = gateway,
                stateMachine = stateMachine,
                clockMillis = { clock.get() },
                collectionWatermarkStore = InMemoryTelephonySyncWatermarkStore(),
            )
        return RestoreSyncTestHarness(
            db = db,
            tempDir = tempDir,
            provider = provider,
            stateMachine = stateMachine,
            reconciler = reconciler,
            clock = clock,
        )
    }

    @Test
    fun `cursor parsing preserves SMS timestamp fallback, draft read flag, and MMS box flags across paginated and thread syncs`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            smsProvider.rows.clear()
            mmsProvider.clear()
            val smsDateSentMs = 1_700_000_001_000L
            val mmsDateSentSec = 1_700_000_010L
            smsProvider.rows[1L] = PagedSmsRow(1L, 10L, "+919800000010", "Fallback SMS", dateMs = 0L, dateSentMs = smsDateSentMs)
            smsProvider.rows[2L] =
                PagedSmsRow(
                    id = 2L,
                    threadId = 10L,
                    address = "+919800000010",
                    body = "Unread draft",
                    dateMs = 0L,
                    read = 0,
                    dateSentMs = 1_700_000_002_000L,
                    type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
                )
            smsProvider.rows[3L] = PagedSmsRow(3L, 10L, "+919800000010", "Delete me SMS", dateMs = 1_700_000_003_000L)
            mmsProvider.mmsRows[101L] =
                BatchedMmsRow(101L, 20L, 0L, "Failed MMS", 512L, mmsDateSentSec, Telephony.Mms.MESSAGE_BOX_FAILED)
            mmsProvider.addrRows += BatchedAddrRow(101L, 137, "+919800000020")
            mmsProvider.partRows += BatchedPartRow(101L, 0, "text/plain", "MMS body")
            smsProvider.rows[4L] = PagedSmsRow(4L, 20L, "+919800000020", "Delete me thread 20", dateMs = 1_700_000_020_000L)
            mmsProvider.mmsRows[102L] =
                BatchedMmsRow(102L, 30L, 0L, "Paged failed MMS", 256L, mmsDateSentSec, Telephony.Mms.MESSAGE_BOX_FAILED)
            mmsProvider.addrRows += BatchedAddrRow(102L, 137, "+919800000030")
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    batchIngestor = reconcilingIngestor(),
                    watermarkStore = InMemoryTelephonySyncWatermarkStore(),
                )
            val initial = loader.loadThreadsReadOnly()
            assertEquals(0, initial.first { it.threadId == 10L }.unreadCount)
            val pagedMmsThread = initial.first { it.threadId == 30L }
            assertEquals(mmsDateSentSec * 1_000L, pagedMmsThread.timestampEpochMs)
            assertEquals(true, pagedMmsThread.isLatestMessageOutbound)
            assertTrue(pagedMmsThread.hasFailedMessage)

            smsProvider.rows.remove(3L)
            smsProvider.rows.remove(4L)
            val refreshed = loader.loadThreadsReadOnly()
            val refreshedSmsThread = refreshed.first { it.threadId == 10L }
            assertEquals(1_700_000_002_000L, refreshedSmsThread.timestampEpochMs)
            assertEquals("Unread draft", refreshedSmsThread.snippet)
            assertEquals(0, refreshedSmsThread.unreadCount)
            val refreshedMmsThread = refreshed.first { it.threadId == 20L }
            assertEquals(mmsDateSentSec * 1_000L, refreshedMmsThread.timestampEpochMs)
            assertEquals(true, refreshedMmsThread.isLatestMessageOutbound)
            assertTrue(refreshedMmsThread.hasFailedMessage)
        }

    private fun reconcilingIngestor(): TelephonySmsBatchIngestor {
        val storedIds = linkedSetOf<String>()
        return object : TelephonySmsBatchIngestor {
            override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                messages.forEach { storedIds += it.smsId }
                return emptyMap()
            }

            override suspend fun reconcileDeletedTelephonyIdsDetailed(
                pageSize: Int,
                findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
            ): DeletedTelephonyReconciliationResult {
                val present = findPresentIds(storedIds.toList()) ?: return DeletedTelephonyReconciliationResult()
                val missing = storedIds.filter { it !in present }.toSet()
                storedIds.removeAll(missing)
                return DeletedTelephonyReconciliationResult(missing.size, missing)
            }
        }
    }

    @Test
    fun `MMS refresh by ID preserves timestamp fallback and message box flags`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            Robolectric.setupContentProvider(PagedSmsContentProvider::class.java, "sms").rows.clear()
            val mmsProvider = Robolectric.setupContentProvider(BatchedMmsContentProvider::class.java, "mms")
            mmsProvider.clear()
            mmsProvider.mmsRows[201L] =
                BatchedMmsRow(
                    id = 201L,
                    threadId = 40L,
                    dateSec = 0L,
                    subject = "Pending MMS",
                    size = 1024L,
                    dateSentSec = 1_700_000_030L,
                    msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    messageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
                )
            mmsProvider.addrRows += BatchedAddrRow(201L, 137, "+919800000040")

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    watermarkStore = InMemoryTelephonySyncWatermarkStore(),
                )
            val initial = loader.loadThreadsReadOnly().single { it.threadId == 40L }
            assertEquals(1_700_000_030_000L, initial.timestampEpochMs)
            assertEquals(false, initial.isLatestMessageOutbound)

            mmsProvider.mmsRows[201L] =
                BatchedMmsRow(
                    id = 201L,
                    threadId = 40L,
                    dateSec = 0L,
                    subject = "Refreshed MMS",
                    size = 1024L,
                    dateSentSec = 1_700_000_040L,
                    msgBox = Telephony.Mms.MESSAGE_BOX_FAILED,
                    messageType = 132,
                    status = 128,
                )
            val refreshed = loader.loadThreadsReadOnly().single { it.threadId == 40L }
            assertEquals(1_700_000_040_000L, refreshed.timestampEpochMs)
            assertEquals(true, refreshed.isLatestMessageOutbound)
            assertTrue(refreshed.hasFailedMessage)
        }

    private fun authorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore = TestOnboardingStore(OnboardingCompletionState.Completed),
            smsRoleController = TestRoleController(held = true),
        )
}

private class RestoreSyncTestHarness(
    private val db: PrivateSmsDatabase,
    private val tempDir: File,
    val provider: AospSimulatingTelephonyProvider,
    val stateMachine: VaultTrashStateMachine,
    val reconciler: TelephonySyncReconciler,
    val clock: AtomicLong,
) {
    val dao = db.vaultTrashDao()

    fun advanceClockMillis(deltaMillis: Long) {
        clock.addAndGet(deltaMillis)
    }

    fun seedMms(
        address: String,
        subject: String,
        text: String,
        read: Boolean = true,
    ): Long =
        provider.seedGroupMms(
            subject = subject,
            addresses =
                listOf(
                    MmsAddressEntry(0, address, MmsAddressEntry.PDU_HEADER_FROM),
                    MmsAddressEntry(1, "+919899990000", MmsAddressEntry.PDU_HEADER_TO),
                ),
            parts =
                listOf(
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 0,
                        contentType = "text/plain",
                        textContent = text,
                    ),
                ),
            read = read,
        )

    fun close() {
        db.close()
        tempDir.deleteRecursively()
    }
}

private class NullTotalCountTelephonyProviderGateway(
    private val delegate: AospSimulatingTelephonyProvider,
    private val failSmsInsertOnCallNumber: Int? = null,
    private val smsInsertCounter: AtomicInteger? = null,
) : TelephonyProviderGateway by delegate {
    override fun querySmsSyncDelta(
        afterProviderId: Long,
        limit: Int,
    ): ProviderSyncDelta = delegate.querySmsSyncDelta(afterProviderId, limit).copy(totalProviderRowCount = null)

    override fun queryMmsSyncDelta(
        afterProviderId: Long,
        limit: Int,
    ): ProviderSyncDelta = delegate.queryMmsSyncDelta(afterProviderId, limit).copy(totalProviderRowCount = null)

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
        val callNumber = smsInsertCounter?.incrementAndGet()
        if (failSmsInsertOnCallNumber != null && callNumber == failSmsInsertOnCallNumber) {
            throw IOException("Simulated provider SMS insert failure on call #$callNumber")
        }
        return delegate.insertSms(envelope)
    }

    override fun insertSmsBatch(envelopes: List<SmsEnvelope>): List<InsertedProviderMessage> = super.insertSmsBatch(envelopes)
}

private class TestOnboardingStore(
    initial: OnboardingCompletionState,
) : OnboardingStateStore {
    val state = MutableStateFlow(initial)
    override val completionState: StateFlow<OnboardingCompletionState> = state

    override fun completionStateSync(): OnboardingCompletionState = state.value

    override suspend fun markOnboardingCompleted() {
        state.value = OnboardingCompletionState.Completed
    }
}

private class TestRoleController(
    var held: Boolean,
) : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun isSmsRoleHeld(): Boolean = held

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

data class PagedSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
    var read: Int = 1,
    val dateSentMs: Long = dateMs,
    val type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
)

class PagedSmsContentProvider : ContentProvider() {
    val rows = LinkedHashMap<Long, PagedSmsRow>()
    val querySelections = mutableListOf<String>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        querySelections += "${selection.orEmpty()} ${selectionArgs?.contentToString().orEmpty()} ${sortOrder.orEmpty()}"
        val cols =
            projection ?: arrayOf(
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

        var filtered = rows.values.toList()
        if (selection != null && selection.contains("_id > ?") && !selectionArgs.isNullOrEmpty()) {
            val afterId = selectionArgs[0].toLongOrNull() ?: 0L
            filtered = filtered.filter { it.id > afterId }
        } else if (selection != null && selection.contains("${Telephony.Sms.THREAD_ID} IN (") && !selectionArgs.isNullOrEmpty()) {
            val threadIdSet = selectionArgs.mapNotNull { it.toLongOrNull() }.toSet()
            filtered = filtered.filter { it.threadId in threadIdSet }
        } else if (selection != null && selection.contains("${Telephony.Sms.THREAD_ID} = ?") && !selectionArgs.isNullOrEmpty()) {
            val targetThreadId = selectionArgs[0].toLongOrNull() ?: 0L
            filtered = filtered.filter { it.threadId == targetThreadId }
        } else if (selection != null && selection.contains("IN (") && !selectionArgs.isNullOrEmpty()) {
            val idSet = selectionArgs.mapNotNull { it.toLongOrNull() }.toSet()
            filtered = filtered.filter { it.id in idSet }
        } else if (selection != null && selection.contains("${Telephony.Sms.READ} = 0")) {
            filtered = filtered.filter { it.read == 0 }
        }

        filtered = filtered.sortedBy { it.id }
        val limitMatch = sortOrder?.let { Regex("LIMIT\\s+(\\d+)", RegexOption.IGNORE_CASE).find(it) }
        val limit = limitMatch?.groupValues?.get(1)?.toIntOrNull()
        if (limit != null) {
            filtered = filtered.take(limit)
        }

        val cursor = MatrixCursor(cols)
        for (row in filtered) {
            val values: Array<Any?> =
                Array(cols.size) { idx ->
                    when (cols[idx]) {
                        Telephony.Sms._ID -> row.id
                        Telephony.Sms.THREAD_ID -> row.threadId
                        Telephony.Sms.ADDRESS -> row.address
                        Telephony.Sms.BODY -> row.body
                        Telephony.Sms.DATE -> row.dateMs
                        Telephony.Sms.DATE_SENT -> row.dateSentMs
                        Telephony.Sms.READ -> row.read
                        Telephony.Sms.TYPE -> row.type
                        Telephony.Sms.SUBSCRIPTION_ID -> 1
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
    ): Int {
        val newRead = values?.getAsInteger(Telephony.Sms.READ) ?: return 0
        val targetThreadId =
            if (selection?.contains(Telephony.Sms.THREAD_ID) == true) {
                selectionArgs?.firstOrNull()?.toLongOrNull()
            } else {
                null
            }
        var updated = 0
        for (row in rows.values) {
            if (targetThreadId == null || row.threadId == targetThreadId) {
                if (row.read != newRead) {
                    row.read = newRead
                    updated += 1
                }
            }
        }
        return updated
    }
}

data class BatchedMmsRow(
    val id: Long,
    val threadId: Long,
    val dateSec: Long,
    val subject: String,
    val size: Long,
    val dateSentSec: Long = dateSec,
    val msgBox: Int = Telephony.Mms.MESSAGE_BOX_INBOX,
    val messageType: Int = 132,
    val status: Int = 128,
)

data class BatchedAddrRow(
    val msgId: Long,
    val type: Int,
    val address: String,
)

data class BatchedPartRow(
    val msgId: Long,
    val seq: Int,
    val contentType: String,
    val text: String,
)

class BatchedMmsContentProvider : ContentProvider() {
    val mmsRows = LinkedHashMap<Long, BatchedMmsRow>()
    val addrRows = mutableListOf<BatchedAddrRow>()
    val partRows = mutableListOf<BatchedPartRow>()
    val batchAddrQueryCount = AtomicInteger(0)
    val batchPartQueryCount = AtomicInteger(0)
    val perRowAddrQueryCount = AtomicInteger(0)
    val perRowPartQueryCount = AtomicInteger(0)

    fun clear() {
        mmsRows.clear()
        addrRows.clear()
        partRows.clear()
        batchAddrQueryCount.set(0)
        batchPartQueryCount.set(0)
        perRowAddrQueryCount.set(0)
        perRowPartQueryCount.set(0)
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
            segments.isEmpty() -> {
                val cols = projection ?: arrayOf(BaseColumns._ID)
                var filtered = mmsRows.values.toList()
                if (selection != null && selection.contains("_id > ?") && !selectionArgs.isNullOrEmpty()) {
                    val afterId = selectionArgs[0].toLongOrNull() ?: 0L
                    filtered = filtered.filter { it.id > afterId }
                } else if (selection != null && selection.contains("${Telephony.Mms.THREAD_ID} IN (") && !selectionArgs.isNullOrEmpty()) {
                    val threadIdSet = selectionArgs.mapNotNull { it.toLongOrNull() }.toSet()
                    filtered = filtered.filter { it.threadId in threadIdSet }
                } else if (selection != null && selection.contains("${Telephony.Mms.THREAD_ID} = ?") && !selectionArgs.isNullOrEmpty()) {
                    val targetThreadId = selectionArgs[0].toLongOrNull() ?: 0L
                    filtered = filtered.filter { it.threadId == targetThreadId }
                } else if (selection != null && selection.contains("IN (") && !selectionArgs.isNullOrEmpty()) {
                    val idSet = selectionArgs.mapNotNull { it.toLongOrNull() }.toSet()
                    filtered = filtered.filter { it.id in idSet }
                }
                filtered = filtered.sortedBy { it.id }
                val limit =
                    sortOrder
                        ?.let { Regex("LIMIT\\s+(\\d+)", RegexOption.IGNORE_CASE).find(it) }
                        ?.groupValues
                        ?.get(1)
                        ?.toIntOrNull()
                if (limit != null) filtered = filtered.take(limit)

                val cursor = MatrixCursor(cols)
                for (row in filtered) {
                    val values: Array<Any?> =
                        Array(cols.size) { idx ->
                            when (cols[idx]) {
                                BaseColumns._ID -> row.id
                                Telephony.Mms.THREAD_ID -> row.threadId
                                Telephony.Mms.DATE -> row.dateSec
                                Telephony.Mms.DATE_SENT -> row.dateSentSec
                                Telephony.Mms.READ -> 1
                                Telephony.Mms.MESSAGE_BOX -> row.msgBox
                                Telephony.Mms.MESSAGE_TYPE -> row.messageType
                                Telephony.Mms.SUBJECT -> row.subject
                                Telephony.Mms.MESSAGE_SIZE -> row.size
                                Telephony.Mms.STATUS -> row.status
                                Telephony.Mms.SUBSCRIPTION_ID -> 1
                                else -> null
                            }
                        }
                    cursor.addRow(values)
                }
                cursor
            }
            segments.size == 1 && segments[0] == "addr" -> {
                batchAddrQueryCount.incrementAndGet()
                val idSet = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet().orEmpty()
                val cols =
                    projection ?: arrayOf(
                        Telephony.Mms.Addr.MSG_ID,
                        Telephony.Mms.Addr.TYPE,
                        Telephony.Mms.Addr.ADDRESS,
                    )
                val cursor = MatrixCursor(cols)
                for (row in addrRows.filter { idSet.isEmpty() || it.msgId in idSet }) {
                    val values: Array<Any?> =
                        Array(cols.size) { idx ->
                            when (cols[idx]) {
                                Telephony.Mms.Addr.MSG_ID -> row.msgId
                                Telephony.Mms.Addr.TYPE -> row.type
                                Telephony.Mms.Addr.ADDRESS -> row.address
                                else -> null
                            }
                        }
                    cursor.addRow(values)
                }
                cursor
            }
            segments.size == 1 && segments[0] == "part" -> {
                batchPartQueryCount.incrementAndGet()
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
                for ((rowIndex, row) in partRows.filter { idSet.isEmpty() || it.msgId in idSet }.withIndex()) {
                    val values: Array<Any?> =
                        Array(cols.size) { idx ->
                            when (cols[idx]) {
                                BaseColumns._ID -> (rowIndex + 1).toLong()
                                Telephony.Mms.Part.MSG_ID -> row.msgId
                                Telephony.Mms.Part.SEQ -> row.seq
                                Telephony.Mms.Part.CONTENT_TYPE -> row.contentType
                                Telephony.Mms.Part.TEXT -> row.text
                                else -> null
                            }
                        }
                    cursor.addRow(values)
                }
                cursor
            }
            segments.size == 2 && segments[1] == "addr" -> {
                perRowAddrQueryCount.incrementAndGet()
                MatrixCursor(projection ?: emptyArray())
            }
            segments.size == 2 && segments[1] == "part" -> {
                perRowPartQueryCount.incrementAndGet()
                MatrixCursor(projection ?: emptyArray())
            }
            else -> MatrixCursor(projection ?: emptyArray())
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
