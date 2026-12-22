package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.UserManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.ClassificationAuditLogEntry
import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.KeywordMatchMode
import com.mysmsapp.privatesms.intelligence.rules.KeywordRuleMatchSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BackgroundInboxSorterBatchFallbackTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var provider: BatchFakeSmsProvider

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
        provider = Robolectric.setupContentProvider(BatchFakeSmsProvider::class.java, "sms")
        provider.rows.clear()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `resolveUncachedDecisions batch-classifies mixed persisted and fallback messages with saved contacts`() =
        runTest {
            val nowMs = 1_765_000_000_000L
            seedKeywordRules(nowMs)
            val savedSender = "+919876543210"
            val rows = buildMixedRegressionRows(nowMs, savedSender)
            provider.rows += rows

            val baselineScorer = JointSmsScorer()
            val activeSpecs = database.keywordSortingRuleDao().getEnabledSnapshot().map { it.toMatchSpec() }
            val persistedDecision =
                classifyRow(baselineScorer, rows.first(), isSavedContact = false, keywordRules = emptyList())
                    .copy(category = SmsCategory.PROMOTIONS)
            val ingestor =
                object : TelephonySmsBatchIngestor {
                    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> =
                        mapOf("sms:1" to persistedDecision)
                }

            val logger = RecordingBatchDiagnosticLogger()
            val loader =
                createLoader(
                    scorer = JointSmsScorer(diagnosticLogger = logger),
                    batchIngestor = ingestor,
                    contactsResolver = singleSavedContactResolver(savedSender),
                    batchSize = 20,
                )

            val threads = loader.loadThreadsReadOnly()

            assertEquals("Expected zero single-message classify() calls", 0, logger.singleCallCount.get())
            assertEquals("Expected exactly one classifyBatch() call for the page", 1, logger.batchCallCount.get())
            assertEquals("Expected only the 4 non-persisted messages in the batch", listOf(4), logger.batchSizes)

            assertEquals(listOf(105L, 104L, 103L, 102L, 101L), threads.map { it.threadId })
            assertEquals(SmsCategory.PROMOTIONS, threads.first { it.threadId == 101L }.category)

            val expectedCategories =
                rows.drop(1).associate { row ->
                    row.threadId to
                        classifyRow(
                            scorer = baselineScorer,
                            row = row,
                            isSavedContact = row.address == savedSender,
                            keywordRules = activeSpecs,
                        ).category
                }
            for ((threadId, expectedCategory) in expectedCategories) {
                assertEquals(expectedCategory, threads.first { it.threadId == threadId }.category)
            }
            assertEquals(SmsCategory.TRANSACTIONS, threads.first { it.threadId == 102L }.category)
            assertEquals(SmsCategory.PERSONAL, threads.first { it.threadId == 105L }.category)
        }

    @Test
    fun `resolveUncachedDecisions skips classifyBatch when all messages are persisted or page is empty`() =
        runTest {
            val nowMs = 1_765_000_000_000L
            seedKeywordRules(nowMs)
            val baselineScorer = JointSmsScorer()

            val emptyLogger = RecordingBatchDiagnosticLogger()
            val emptyLoader = createLoader(scorer = JointSmsScorer(diagnosticLogger = emptyLogger))
            assertTrue(emptyLoader.loadThreadsReadOnly().isEmpty())
            assertEquals(0, emptyLogger.singleCallCount.get())
            assertEquals(0, emptyLogger.batchCallCount.get())

            provider.rows +=
                listOf(
                    BatchFakeSmsRow(10L, 201L, "AX-HDFCBK-S", "INR 100.00 debited", nowMs - 2_000L),
                    BatchFakeSmsRow(11L, 202L, "JD-OFFERS-P", "Flat 50% off", nowMs - 1_000L),
                )
            val persistedLogger = RecordingBatchDiagnosticLogger()
            val persistedLoader =
                createLoader(
                    scorer = JointSmsScorer(diagnosticLogger = persistedLogger),
                    batchIngestor = persistAllIngestor(baselineScorer),
                )

            val threads = persistedLoader.loadThreadsReadOnly()
            assertEquals(2, threads.size)
            assertEquals(0, persistedLogger.singleCallCount.get())
            assertEquals(0, persistedLogger.batchCallCount.get())
        }

    @Test
    fun `resolveUncachedDecisions aligns duplicate smsIds via positional cursor and preserves Direct Boot locked behavior`() =
        runTest {
            val nowMs = 1_765_000_000_000L
            seedKeywordRules(nowMs)

            // Duplicate _ID rows in the same page exercise positional cursor alignment
            provider.rows +=
                listOf(
                    BatchFakeSmsRow(
                        id = 50L,
                        threadId = 301L,
                        address = "+919876543210",
                        body = "Monthly invoice ready",
                        dateMs = nowMs - 20_000L,
                    ),
                    BatchFakeSmsRow(
                        id = 50L,
                        threadId = 302L,
                        address = "JD-OFFERS-P",
                        body = "Mega festival sale! Flat 50% off",
                        dateMs = nowMs - 10_000L,
                    ),
                )

            val userManager = context.getSystemService(UserManager::class.java)
            shadowOf(userManager).setUserUnlocked(false)
            try {
                val logger = RecordingBatchDiagnosticLogger()
                val loader = createLoader(scorer = JointSmsScorer(diagnosticLogger = logger), batchSize = 20)
                val threads = loader.loadThreadsReadOnly()

                assertEquals(0, logger.singleCallCount.get())
                assertEquals(1, logger.batchCallCount.get())
                assertEquals(listOf(2), logger.batchSizes)
                assertEquals(2, threads.size)
                assertEquals(SmsCategory.PROMOTIONS, threads.first { it.threadId == 302L }.category)
                assertTrue(
                    "Keyword rule must not fire while Direct Boot locked",
                    threads.first { it.threadId == 301L }.category != SmsCategory.TRANSACTIONS,
                )
            } finally {
                shadowOf(userManager).setUserUnlocked(true)
            }
        }

    @Test
    fun `benchmark batch fallback classification compiles keyword rules once per page and outperforms per-message classify`() =
        runTest {
            val nowMs = 1_765_000_000_000L
            val ruleCount = 400
            val messageCount = 120
            val activeSpecs = seedBenchmarkKeywordRules(nowMs, ruleCount)
            val incomingMessages = seedBenchmarkMessages(nowMs, messageCount, ruleCount)

            val benchmarkScorer = JointSmsScorer()
            warmUpScorer(benchmarkScorer, incomingMessages.take(10), activeSpecs)

            val perMessageStartNanos = System.nanoTime()
            val perMessageDecisions =
                incomingMessages.map { sms ->
                    benchmarkScorer.classify(
                        sms = sms,
                        includeTemplateHash = false,
                        keywordRules = activeSpecs,
                    )
                }
            val perMessageElapsedNanos = System.nanoTime() - perMessageStartNanos

            val batchStartNanos = System.nanoTime()
            val batchDecisions =
                benchmarkScorer.classifyBatch(
                    messages = incomingMessages,
                    includeTemplateHash = false,
                    keywordRules = activeSpecs,
                )
            val batchElapsedNanos = System.nanoTime() - batchStartNanos

            assertEquals(perMessageDecisions.map { it.category }, batchDecisions.map { it.category })
            assertTrue(
                "Expected classifyBatch (${batchElapsedNanos / 1_000_000.0} ms) to be faster than " +
                    "per-message classify (${perMessageElapsedNanos / 1_000_000.0} ms)",
                batchElapsedNanos < perMessageElapsedNanos,
            )

            val logger = RecordingBatchDiagnosticLogger()
            val loader =
                createLoader(
                    scorer = JointSmsScorer(diagnosticLogger = logger),
                    batchSize = messageCount,
                )
            val threads = loader.loadThreadsReadOnly()

            assertEquals(messageCount, threads.size)
            assertEquals("Fallback sorter must never call per-message classify()", 0, logger.singleCallCount.get())
            assertEquals("Fallback sorter must compile rules once per page via classifyBatch()", 1, logger.batchCallCount.get())
            assertEquals(listOf(messageCount), logger.batchSizes)
        }

    private fun buildMixedRegressionRows(
        nowMs: Long,
        savedSender: String,
    ): List<BatchFakeSmsRow> =
        listOf(
            BatchFakeSmsRow(
                id = 1L,
                threadId = 101L,
                address = "AX-HDFCBK-S",
                body = "INR 1200.00 debited from HDFC Bank A/c XX4321. RRN 634011223301",
                dateMs = nowMs - 40_000L,
            ),
            BatchFakeSmsRow(
                id = 2L,
                threadId = 102L,
                address = savedSender,
                body = "Hey, check out this invoice summary when you get home.",
                dateMs = nowMs - 30_000L,
            ),
            BatchFakeSmsRow(
                id = 3L,
                threadId = 103L,
                address = "+919111222333",
                body = "Free lottery prize claim now at http://bit.ly/fake",
                dateMs = nowMs - 20_000L,
            ),
            BatchFakeSmsRow(
                id = 4L,
                threadId = 104L,
                address = "JD-OFFERS-P",
                body = "Mega festival sale! Flat 60% off today only.",
                dateMs = nowMs - 10_000L,
            ),
            BatchFakeSmsRow(
                id = 5L,
                threadId = 105L,
                address = savedSender,
                body = "Running 5 minutes late for dinner.",
                dateMs = nowMs - 5_000L,
            ),
        )

    private fun classifyRow(
        scorer: JointSmsScorer,
        row: BatchFakeSmsRow,
        isSavedContact: Boolean,
        keywordRules: List<KeywordRuleMatchSpec>,
    ): ClassificationDecision =
        scorer.classify(
            sms =
                IncomingSms(
                    messageId = "sms:${row.id}",
                    sender = row.address,
                    body = row.body,
                    timestampEpochMs = row.dateMs,
                    isSavedContact = isSavedContact,
                ),
            includeTemplateHash = false,
            keywordRules = keywordRules,
        )

    private fun singleSavedContactResolver(savedSender: String): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = true

            override fun lookupByPhoneNumber(address: String): ContactSummary? =
                if (address == savedSender) {
                    ContactSummary(displayName = "Alice", phoneNumber = savedSender)
                } else {
                    null
                }

            override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> =
                addresses.associateWith { lookupByPhoneNumber(it) }

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    private fun persistAllIngestor(baselineScorer: JointSmsScorer): TelephonySmsBatchIngestor =
        object : TelephonySmsBatchIngestor {
            override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> =
                messages.associate { item ->
                    item.smsId to
                        baselineScorer.classify(
                            sms =
                                IncomingSms(
                                    messageId = item.smsId,
                                    sender = item.senderAddress,
                                    body = item.body,
                                    timestampEpochMs = item.timestampEpochMs,
                                ),
                            includeTemplateHash = false,
                        )
                }
        }

    private suspend fun seedBenchmarkKeywordRules(
        nowMs: Long,
        ruleCount: Int,
    ): List<KeywordRuleMatchSpec> {
        for (idx in 1..ruleCount) {
            database.keywordSortingRuleDao().upsert(
                KeywordSortingRuleEntity(
                    ruleId = "bench-kw-$idx",
                    keyword = "customkeywordtoken$idx",
                    targetCategory = SmsCategory.TRANSACTIONS.name,
                    customFolderName = null,
                    matchMode = KeywordMatchMode.CONTAINS.name,
                    isEnabled = true,
                    priority = ruleCount - idx,
                    createdAtEpochMs = nowMs,
                    updatedAtEpochMs = nowMs,
                ),
            )
        }
        return database.keywordSortingRuleDao().getEnabledSnapshot().map { it.toMatchSpec() }
    }

    private fun seedBenchmarkMessages(
        nowMs: Long,
        messageCount: Int,
        ruleCount: Int,
    ): List<IncomingSms> =
        (1..messageCount).map { i ->
            val body =
                if (i % 10 == 0) {
                    "Reminder for customkeywordtoken${(i % ruleCount) + 1} settlement"
                } else {
                    "Regular update message number $i from service"
                }
            val address = "+91980000${i.toString().padStart(4, '0')}"
            val dateMs = nowMs - (messageCount - i) * 1_000L
            provider.rows +=
                BatchFakeSmsRow(
                    id = i.toLong(),
                    threadId = i.toLong(),
                    address = address,
                    body = body,
                    dateMs = dateMs,
                )
            IncomingSms(
                messageId = "sms:$i",
                sender = address,
                body = body,
                timestampEpochMs = dateMs,
                isSavedContact = false,
            )
        }

    private fun warmUpScorer(
        scorer: JointSmsScorer,
        sampleMessages: List<IncomingSms>,
        activeSpecs: List<KeywordRuleMatchSpec>,
    ) {
        scorer.classifyBatch(
            messages = sampleMessages,
            includeTemplateHash = false,
            keywordRules = activeSpecs,
        )
        for (sms in sampleMessages) {
            scorer.classify(
                sms = sms,
                includeTemplateHash = false,
                keywordRules = activeSpecs,
            )
        }
    }

    private suspend fun seedKeywordRules(nowMs: Long) {
        database.keywordSortingRuleDao().upsert(
            KeywordSortingRuleEntity(
                ruleId = "kw-invoice",
                keyword = "invoice",
                targetCategory = SmsCategory.TRANSACTIONS.name,
                customFolderName = null,
                matchMode = KeywordMatchMode.CONTAINS.name,
                isEnabled = true,
                priority = 10,
                createdAtEpochMs = nowMs,
                updatedAtEpochMs = nowMs,
            ),
        )
        database.keywordSortingRuleDao().upsert(
            KeywordSortingRuleEntity(
                ruleId = "kw-disabled",
                keyword = "dinner",
                targetCategory = SmsCategory.SPAM.name,
                customFolderName = null,
                matchMode = KeywordMatchMode.CONTAINS.name,
                isEnabled = false,
                priority = 100,
                createdAtEpochMs = nowMs,
                updatedAtEpochMs = nowMs,
            ),
        )
    }

    private fun createLoader(
        scorer: JointSmsScorer = JointSmsScorer(),
        batchIngestor: TelephonySmsBatchIngestor = NoOpTelephonySmsBatchIngestor,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        batchSize: Int = 50,
    ): ContentResolverTelephonyInboxThreadLoader {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleHeld(): Boolean = true

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return ContentResolverTelephonyInboxThreadLoader(
            context = context,
            accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
            ioDispatcher = Dispatchers.Unconfined,
            scorer = scorer,
            batchIngestor = batchIngestor,
            batchSize = batchSize,
            contactsResolver = contactsResolver,
            keywordSortingRuleDao = database.keywordSortingRuleDao(),
        )
    }

    private class RecordingBatchDiagnosticLogger : DiagnosticLogger {
        override val maxClassificationEntries: Int = 500
        val singleCallCount = AtomicInteger(0)
        val batchCallCount = AtomicInteger(0)
        val batchSizes = mutableListOf<Int>()

        override fun recordClassification(
            decision: ClassificationDecision,
            latencyMicros: Long,
        ) {
            singleCallCount.incrementAndGet()
        }

        override fun recordClassificationBatch(
            decisions: List<ClassificationDecision>,
            latencyMicrosPerItem: Long,
        ) {
            batchCallCount.incrementAndGet()
            batchSizes += decisions.size
        }

        override fun entries(): List<ClassificationAuditLogEntry> = emptyList()

        override fun formattedLines(): List<String> = emptyList()

        override fun clear() {
            singleCallCount.set(0)
            batchCallCount.set(0)
            batchSizes.clear()
        }
    }
}
