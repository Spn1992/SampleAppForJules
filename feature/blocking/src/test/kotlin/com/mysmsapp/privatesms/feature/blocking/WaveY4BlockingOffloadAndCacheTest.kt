package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

@Suppress("TooManyFunctions")
class WaveY4BlockingOffloadAndCacheTest {
    private class InMemoryBlockRuleDao(
        initialRules: List<BlockRuleEntity> = emptyList(),
    ) : BlockRuleDao {
        val rulesFlow = MutableStateFlow(initialRules)

        override fun observeAllRules(): Flow<List<BlockRuleEntity>> = rulesFlow

        override suspend fun getAllRules(): List<BlockRuleEntity> = rulesFlow.value

        override suspend fun getRulesByType(ruleType: String): List<BlockRuleEntity> = rulesFlow.value.filter { it.ruleType == ruleType }

        override suspend fun upsertRule(entity: BlockRuleEntity) {
            rulesFlow.value = rulesFlow.value.filterNot { it.ruleId == entity.ruleId } + entity
        }

        override suspend fun deleteRuleById(ruleId: String) {
            rulesFlow.value = rulesFlow.value.filterNot { it.ruleId == ruleId }
        }

        override suspend fun deleteByTypeAndPattern(
            ruleType: String,
            normalizedPattern: String,
        ) {
            rulesFlow.value =
                rulesFlow.value.filterNot {
                    it.ruleType == ruleType && it.normalizedPattern == normalizedPattern
                }
        }
    }

    private fun fakePassbookDao(
        messagesFlow: Flow<List<SmsMessageMetaEntity>>,
        requestedLimits: MutableList<Int>? = null,
    ): PassbookDao =
        Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "observeRecentQuarantineCandidates" -> {
                    val limit = (args?.firstOrNull() as? Int) ?: Int.MAX_VALUE
                    requestedLimits?.add(limit)
                    messagesFlow.map { list ->
                        list.take(limit).map { entity ->
                            QuarantineCandidateMessageProjection(
                                smsId = entity.smsId,
                                senderAddress = entity.senderAddress,
                                previewBody = entity.previewBody,
                                timestampEpochMillis = entity.timestampEpochMillis,
                                category = entity.category,
                            )
                        }
                    }
                }
                "getSmsById" -> null
                "upsertSmsMessages" -> Unit
                else -> throw UnsupportedOperationException("Unexpected PassbookDao call: ${method.name}")
            }
        } as PassbookDao

    private fun sampleMessage(
        id: String,
        sender: String,
        body: String = "Message body $id",
        timestamp: Long = 1_740_000_000_000L,
        category: String = SmsCategory.PERSONAL.name,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = id,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = timestamp,
            simSlot = 0,
            category = category,
            createdAt = timestamp,
            updatedAt = timestamp,
        )

    private fun sampleRule(
        id: String,
        type: BlockRuleType,
        pattern: String,
    ): BlockRuleEntity =
        BlockRuleEntity(
            ruleId = id,
            ruleType = type.name,
            pattern = pattern,
            normalizedPattern = BlockRuleMatcher.normalizePattern(type, pattern),
            createdAtEpochMillis = 1_740_000_000_000L,
            updatedAtEpochMillis = 1_740_000_000_000L,
        )

    @Test
    fun observeQuarantinedMessages_offloadsMatchingToBackgroundDispatcher() =
        runBlocking {
            val workerExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "blocking-match-worker")
                }
            val workerDispatcher = workerExecutor.asCoroutineDispatcher()
            try {
                val collectorThreadName = Thread.currentThread().name
                val matchingThreadName = AtomicReference<String>()
                val ruleDao =
                    InMemoryBlockRuleDao(
                        listOf(sampleRule("r1", BlockRuleType.SENDER, "+919999000111")),
                    )
                val messagesFlow =
                    MutableStateFlow(
                        listOf(sampleMessage("sms-1", "+919999000111")),
                    )
                val spyMatcher = spyk(BlockRuleMatcher(ruleDao))
                io.mockk.every {
                    spyMatcher.findMatchingRule(any<List<BlockRuleEntity>>(), any(), any())
                } answers {
                    matchingThreadName.set(Thread.currentThread().name)
                    callOriginal()
                }

                val repository =
                    BlockingRepository(
                        blockRuleDao = ruleDao,
                        passbookDao = fakePassbookDao(messagesFlow),
                        singleMessageOverrideDao = null,
                        blockRuleMatcher = spyMatcher,
                        scanConfig = QuarantinedScanConfig(computeDispatcher = workerDispatcher),
                    )

                val items = repository.observeQuarantinedMessages().first()

                assertEquals(listOf("sms-1"), items.map { it.smsId })
                assertTrue(
                    "Expected matching on blocking-match-worker, got ${matchingThreadName.get()}",
                    matchingThreadName.get().orEmpty().startsWith("blocking-match-worker"),
                )
                assertNotEquals(collectorThreadName, matchingThreadName.get())
            } finally {
                workerDispatcher.close()
                workerExecutor.shutdownNow()
            }
        }

    @Test
    fun observeQuarantinedMessages_boundsScanWindowAndResultCount() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val ruleDao =
                InMemoryBlockRuleDao(
                    listOf(sampleRule("r-prefix", BlockRuleType.PREFIX, "140")),
                )
            val messages =
                (1..20).map { index ->
                    sampleMessage(
                        id = "sms-$index",
                        sender = "140${index.toString().padStart(7, '0')}",
                        timestamp = 1_740_000_000_000L - index * 1_000L,
                    )
                }
            val spyMatcher = spyk(BlockRuleMatcher(ruleDao))
            val requestedLimits = mutableListOf<Int>()
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = fakePassbookDao(MutableStateFlow(messages), requestedLimits),
                    singleMessageOverrideDao = null,
                    blockRuleMatcher = spyMatcher,
                    scanConfig =
                        QuarantinedScanConfig(
                            computeDispatcher = dispatcher,
                            maxMessagesToScan = 10,
                            maxQuarantinedResults = 5,
                        ),
                )

            val items = repository.observeQuarantinedMessages().first()

            assertEquals(listOf(10), requestedLimits)
            assertEquals(5, items.size)
            assertEquals(listOf("sms-1", "sms-2", "sms-3", "sms-4", "sms-5"), items.map { it.smsId })
            verify(exactly = 5) {
                spyMatcher.findMatchingRule(any<List<BlockRuleEntity>>(), any(), any())
            }
        }

    @Test
    fun matchCache_reusesResultsAcrossMessageEmissionsAndInvalidatesOnRuleChange() {
        val ruleDao = InMemoryBlockRuleDao()
        val spyMatcher = spyk(BlockRuleMatcher(ruleDao))
        val cache = QuarantinedRuleMatchCache()
        val senderRule = sampleRule("r1", BlockRuleType.SENDER, "+919999000111")
        val initialMessages =
            listOf(
                sampleMessage("sms-1", "+919999000111", timestamp = 3_000L),
                sampleMessage("sms-2", "+919999000111", timestamp = 2_000L),
                sampleMessage("sms-3", "+919876543210", timestamp = 1_000L),
            )

        val firstPass = cache.evaluate(initialMessages, listOf(senderRule), spyMatcher)
        assertEquals(listOf("sms-1", "sms-2"), firstPass.map { it.smsId })
        // Sender-level cache deduplicates sms-1 and sms-2 (same sender, no keyword rules) -> 2 calls total
        verify(exactly = 2) {
            spyMatcher.findMatchingRule(any<List<BlockRuleEntity>>(), any(), any())
        }

        // Adding a new message from an unseen sender only evaluates the new message
        val updatedMessages =
            listOf(sampleMessage("sms-4", "+918888777766", timestamp = 4_000L)) + initialMessages
        val secondPass = cache.evaluate(updatedMessages, listOf(senderRule), spyMatcher)
        assertEquals(listOf("sms-1", "sms-2"), secondPass.map { it.smsId })
        verify(exactly = 3) {
            spyMatcher.findMatchingRule(any<List<BlockRuleEntity>>(), any(), any())
        }

        // Adding a keyword rule invalidates the cache and matches sms-4 by body
        val keywordRule = sampleRule("r2", BlockRuleType.KEYWORD, "body sms-4")
        val thirdPass = cache.evaluate(updatedMessages, listOf(senderRule, keywordRule), spyMatcher)
        assertEquals(listOf("sms-4", "sms-1", "sms-2"), thirdPass.map { it.smsId })
    }

    @Test
    fun matchCache_shortCircuitsMatcherWhenNoRulesExistAndStillIncludesSpam() {
        val ruleDao = InMemoryBlockRuleDao()
        val spyMatcher = spyk(BlockRuleMatcher(ruleDao))
        val cache = QuarantinedRuleMatchCache()
        val messages =
            listOf(
                sampleMessage("sms-spam", "VM-LOAN-P", category = SmsCategory.SPAM.name, timestamp = 2_000L),
                sampleMessage("sms-ok", "+919876543210", category = SmsCategory.PERSONAL.name, timestamp = 1_000L),
            )

        val items = cache.evaluate(messages, emptyList(), spyMatcher)

        assertEquals(listOf("sms-spam"), items.map { it.smsId })
        assertEquals(QuarantineReason.Spam, items.first().reason)
        verify(exactly = 0) {
            spyMatcher.findMatchingRule(any<List<BlockRuleEntity>>(), any(), any())
        }
    }

    @Test
    fun observeQuarantinedMessages_updatesWhenRulesChange() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val ruleDao = InMemoryBlockRuleDao(emptyList())
            val messagesFlow =
                MutableStateFlow(
                    listOf(sampleMessage("sms-1", "+919999000111")),
                )
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = fakePassbookDao(messagesFlow),
                    singleMessageOverrideDao = null,
                    blockRuleMatcher = BlockRuleMatcher(ruleDao),
                    scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
                )

            val emissions = mutableListOf<List<QuarantinedMessageItem>>()
            val job =
                launch(dispatcher) {
                    repository.observeQuarantinedMessages().take(2).toList(emissions)
                }
            testScheduler.advanceUntilIdle()
            assertTrue(emissions.size == 1 && emissions[0].isEmpty())

            ruleDao.upsertRule(sampleRule("r1", BlockRuleType.SENDER, "+919999000111"))
            testScheduler.advanceUntilIdle()
            job.join()

            assertEquals(2, emissions.size)
            assertEquals(listOf("sms-1"), emissions[1].map { it.smsId })
        }

    private class TrackingOverrideDaoState(
        initialOverrides: List<SingleMessageOverrideEntity>,
    ) {
        val overridesById = initialOverrides.associateBy { it.messageId }.toMutableMap()
        var getAllOverridesCalls = 0
        val queriedIdBatches = mutableListOf<List<String>>()
        var returnedRowCount = 0

        fun createProxy(): SingleMessageOverrideDao =
            Proxy.newProxyInstance(
                SingleMessageOverrideDao::class.java.classLoader,
                arrayOf(SingleMessageOverrideDao::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "getAllOverrides" -> {
                        getAllOverridesCalls += 1
                        overridesById.values.toList()
                    }

                    "getByMessageIds", "getByMessageIdsChunked" -> {
                        val ids = (args?.firstOrNull() as? List<*>)?.filterIsInstance<String>().orEmpty()
                        queriedIdBatches += ids
                        val matched = ids.distinct().mapNotNull { overridesById[it] }
                        returnedRowCount += matched.size
                        matched
                    }

                    "upsertOverride" -> {
                        val entity = args?.firstOrNull() as SingleMessageOverrideEntity
                        overridesById[entity.messageId] = entity
                        Unit
                    }

                    else -> throw UnsupportedOperationException("Unexpected SingleMessageOverrideDao call: ${method.name}")
                }
            } as SingleMessageOverrideDao
    }

    @Test
    fun observeQuarantinedMessages_shortCircuitsOverrideLookupWhenNoCandidatesMatch() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val ruleDao =
                InMemoryBlockRuleDao(
                    listOf(sampleRule("r1", BlockRuleType.SENDER, "+919999000111")),
                )
            val unrelatedOverrides =
                (1..2_000).map { index ->
                    SingleMessageOverrideEntity(
                        messageId = "unrelated-$index",
                        targetCategory = SmsCategory.PERSONAL.name,
                        customFolderName = null,
                        updatedAtEpochMs = 1_740_000_000_000L,
                    )
                }
            val overrideTracker = TrackingOverrideDaoState(unrelatedOverrides)
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = fakePassbookDao(MutableStateFlow(listOf(sampleMessage("sms-ok", "+918888777766")))),
                    singleMessageOverrideDao = overrideTracker.createProxy(),
                    blockRuleMatcher = BlockRuleMatcher(ruleDao),
                    scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
                )

            val items = repository.observeQuarantinedMessages().first()

            assertTrue(items.isEmpty())
            assertEquals(0, overrideTracker.getAllOverridesCalls)
            assertTrue(overrideTracker.queriedIdBatches.isEmpty())
            assertEquals(0, overrideTracker.returnedRowCount)
        }

    @Test
    fun observeQuarantinedMessages_queriesOnlyMatchedIdsAndFiltersNonSpamCaseInsensitively() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val ruleDao =
                InMemoryBlockRuleDao(
                    listOf(sampleRule("r-kw", BlockRuleType.KEYWORD, "promo")),
                )
            val unrelatedOverrides =
                (1..2_000).map { index ->
                    SingleMessageOverrideEntity(
                        messageId = "historical-$index",
                        targetCategory = SmsCategory.PERSONAL.name,
                        customFolderName = null,
                        updatedAtEpochMs = 1_740_000_000_000L,
                    )
                }
            val overrideTracker =
                TrackingOverrideDaoState(
                    unrelatedOverrides +
                        listOf(
                            SingleMessageOverrideEntity(
                                messageId = "sms-restored",
                                targetCategory = SmsCategory.PERSONAL.name,
                                customFolderName = null,
                                updatedAtEpochMs = 1_740_000_000_000L,
                            ),
                            SingleMessageOverrideEntity(
                                messageId = "sms-spam-override",
                                targetCategory = "spam",
                                customFolderName = null,
                                updatedAtEpochMs = 1_740_000_000_000L,
                            ),
                        ),
                )
            val messages =
                listOf(
                    sampleMessage("sms-restored", "+919000000001", body = "promo offer 1", timestamp = 4_000L),
                    sampleMessage("sms-spam-override", "+919000000002", body = "promo offer 2", timestamp = 3_000L),
                    sampleMessage("sms-matched-no-override", "+919000000003", body = "promo offer 3", timestamp = 2_000L),
                    sampleMessage("sms-unmatched", "+919000000004", body = "hello friend", timestamp = 1_000L),
                )
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = fakePassbookDao(MutableStateFlow(messages)),
                    singleMessageOverrideDao = overrideTracker.createProxy(),
                    blockRuleMatcher = BlockRuleMatcher(ruleDao),
                    scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
                )

            val items = repository.observeQuarantinedMessages().first()

            assertEquals(listOf("sms-spam-override", "sms-matched-no-override"), items.map { it.smsId })
            assertEquals(0, overrideTracker.getAllOverridesCalls)
            assertEquals(
                listOf(listOf("sms-restored", "sms-spam-override", "sms-matched-no-override")),
                overrideTracker.queriedIdBatches,
            )
            assertEquals(2, overrideTracker.returnedRowCount)
        }

    @Test
    fun restoreQuarantinedMessage_reemitsAndExcludesRestoredMessageViaMatchedIdLookup() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val ruleDao =
                InMemoryBlockRuleDao(
                    listOf(sampleRule("r-kw", BlockRuleType.KEYWORD, "urgent")),
                )
            val overrideTracker = TrackingOverrideDaoState(emptyList())
            val messages =
                listOf(
                    sampleMessage("sms-1", "+919000000001", body = "urgent notice 1", timestamp = 2_000L),
                    sampleMessage("sms-2", "+919000000002", body = "urgent notice 2", timestamp = 1_000L),
                )
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = fakePassbookDao(MutableStateFlow(messages)),
                    singleMessageOverrideDao = overrideTracker.createProxy(),
                    blockRuleMatcher = BlockRuleMatcher(ruleDao),
                    scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
                )

            val emissions = mutableListOf<List<QuarantinedMessageItem>>()
            val job =
                launch(dispatcher) {
                    repository.observeQuarantinedMessages().take(2).toList(emissions)
                }
            testScheduler.advanceUntilIdle()
            assertEquals(1, emissions.size)
            assertEquals(listOf("sms-1", "sms-2"), emissions[0].map { it.smsId })

            repository.restoreQuarantinedMessage(emissions[0].first())
            testScheduler.advanceUntilIdle()
            job.join()

            assertEquals(2, emissions.size)
            assertEquals(listOf("sms-2"), emissions[1].map { it.smsId })
            assertEquals(0, overrideTracker.getAllOverridesCalls)
            assertEquals(2, overrideTracker.queriedIdBatches.size)
        }
}
