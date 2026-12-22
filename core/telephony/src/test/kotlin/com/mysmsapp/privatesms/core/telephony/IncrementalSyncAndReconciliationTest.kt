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
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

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
                assertTrue(
                    "Targeted deletion refresh must query only affected thread_ids",
                    smsProvider.querySelections.any { it.contains("${Telephony.Sms.THREAD_ID} = ?") && it.contains("[1001]") } &&
                        smsProvider.querySelections.any { it.contains("${Telephony.Sms.THREAD_ID} = ?") && it.contains("[1002]") },
                )
                assertEquals("Must not call replaceAll on targeted deletion", 0, replaceAllCalls)
                assertTrue("Must delete emptied thread via deleteByThreadKeys", deleteByThreadKeysCalls >= 1)
                assertTrue("Must upsert updated multi-message thread", upsertInChunksCalls >= 1)
            } finally {
                db.close()
            }
        }

    private fun authorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore = TestOnboardingStore(OnboardingCompletionState.Completed),
            smsRoleController = TestRoleController(held = true),
        )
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

    override suspend fun resetOnboarding() {
        state.value = OnboardingCompletionState.Incomplete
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
                        Telephony.Sms.DATE_SENT -> row.dateMs
                        Telephony.Sms.READ -> row.read
                        Telephony.Sms.TYPE -> Telephony.Sms.MESSAGE_TYPE_INBOX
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
                                Telephony.Mms.DATE_SENT -> row.dateSec
                                Telephony.Mms.READ -> 1
                                Telephony.Mms.MESSAGE_BOX -> Telephony.Mms.MESSAGE_BOX_INBOX
                                Telephony.Mms.MESSAGE_TYPE -> 132
                                Telephony.Mms.SUBJECT -> row.subject
                                Telephony.Mms.MESSAGE_SIZE -> row.size
                                Telephony.Mms.STATUS -> 128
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
