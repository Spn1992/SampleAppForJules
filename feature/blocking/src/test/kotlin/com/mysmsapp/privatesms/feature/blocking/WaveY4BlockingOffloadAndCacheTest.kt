package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.CompiledBlockRuleSet
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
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
import java.util.concurrent.atomic.AtomicInteger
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

        override suspend fun getRuleById(ruleId: String): BlockRuleEntity? = rulesFlow.value.firstOrNull { it.ruleId == ruleId }

        override suspend fun updateRuleEnabled(
            ruleId: String,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            var updated = 0
            rulesFlow.value =
                rulesFlow.value.map { rule ->
                    if (rule.ruleId == ruleId) {
                        updated += 1
                        rule.copy(isEnabled = isEnabled, updatedAtEpochMillis = updatedAtEpochMillis)
                    } else {
                        rule
                    }
                }
            return updated
        }

        override suspend fun updateRulePattern(
            ruleId: String,
            ruleType: String,
            pattern: String,
            normalizedPattern: String,
            updatedAtEpochMillis: Long,
        ): Int {
            var updated = 0
            rulesFlow.value =
                rulesFlow.value.map { rule ->
                    if (rule.ruleId == ruleId) {
                        updated += 1
                        rule.copy(
                            ruleType = ruleType,
                            pattern = pattern,
                            normalizedPattern = normalizedPattern,
                            updatedAtEpochMillis = updatedAtEpochMillis,
                        )
                    } else {
                        rule
                    }
                }
            return updated
        }

        override suspend fun upsertRule(entity: BlockRuleEntity) {
            rulesFlow.value = rulesFlow.value.filterNot { it.ruleId == entity.ruleId } + entity
        }

        override suspend fun deleteRuleById(ruleId: String) {
            rulesFlow.value = rulesFlow.value.filterNot { it.ruleId == ruleId }
        }

        override suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity> {
            val ids = ruleIds.toSet()
            return rulesFlow.value.filter { it.ruleId in ids }
        }

        override suspend fun updateRulesEnabledChunk(
            ruleIds: List<String>,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            val ids = ruleIds.toSet()
            var updated = 0
            rulesFlow.value =
                rulesFlow.value.map { existing ->
                    if (existing.ruleId in ids) {
                        updated += 1
                        existing.copy(isEnabled = isEnabled, updatedAtEpochMillis = updatedAtEpochMillis)
                    } else {
                        existing
                    }
                }
            return updated
        }

        override suspend fun deleteRulesByIdsChunk(ruleIds: List<String>): Int {
            val ids = ruleIds.toSet()
            val before = rulesFlow.value.size
            rulesFlow.value = rulesFlow.value.filterNot { it.ruleId in ids }
            return before - rulesFlow.value.size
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
                    spyMatcher.findMatchingRule(any<CompiledBlockRuleSet>(), any(), any(), any())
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
                spyMatcher.findMatchingRule(any<CompiledBlockRuleSet>(), any(), any(), any())
            }
            verify(exactly = 0) {
                spyMatcher.findMatchingRule(any<List<BlockRuleEntity>>(), any(), any(), any())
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
            spyMatcher.findMatchingRule(any<CompiledBlockRuleSet>(), any(), any(), any())
        }

        // Adding a new message from an unseen sender only evaluates the new message
        val updatedMessages =
            listOf(sampleMessage("sms-4", "+918888777766", timestamp = 4_000L)) + initialMessages
        val secondPass = cache.evaluate(updatedMessages, listOf(senderRule), spyMatcher)
        assertEquals(listOf("sms-1", "sms-2"), secondPass.map { it.smsId })
        verify(exactly = 3) {
            spyMatcher.findMatchingRule(any<CompiledBlockRuleSet>(), any(), any(), any())
        }

        // Adding a keyword rule invalidates the cache and matches sms-4 by body
        val keywordRule = sampleRule("r2", BlockRuleType.KEYWORD, "body sms-4")
        val thirdPass = cache.evaluate(updatedMessages, listOf(senderRule, keywordRule), spyMatcher)
        assertEquals(listOf("sms-4", "sms-1", "sms-2"), thirdPass.map { it.smsId })
        verify(exactly = 0) {
            spyMatcher.findMatchingRule(any<List<BlockRuleEntity>>(), any(), any(), any())
        }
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
            spyMatcher.findMatchingRule(any<CompiledBlockRuleSet>(), any(), any(), any())
        }
        verify(exactly = 0) {
            spyMatcher.findMatchingRule(any<List<BlockRuleEntity>>(), any(), any(), any())
        }
        verify(exactly = 0) {
            spyMatcher.compile(any())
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

    private fun sampleCandidate(
        id: String,
        sender: String,
        body: String = "Message body $id",
        timestamp: Long = 1_740_000_000_000L,
        category: String = SmsCategory.PERSONAL.name,
    ): QuarantineCandidateMessageProjection =
        QuarantineCandidateMessageProjection(
            smsId = id,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = timestamp,
            category = category,
        )

    private fun expectedQuarantinedItems(
        candidates: List<QuarantineCandidateMessageProjection>,
        rules: List<BlockRuleEntity>,
        matcher: BlockRuleMatcher,
        isUnknownSender: (String) -> Boolean = { false },
    ): List<QuarantinedMessageItem> =
        candidates
            .mapNotNull { candidate ->
                val matchedRule =
                    if (rules.isEmpty()) {
                        null
                    } else {
                        matcher.findMatchingRule(rules, candidate.senderAddress, candidate.previewBody, isSavedContact = false)
                    }
                val reason =
                    when {
                        matchedRule != null -> {
                            val parsedKind =
                                BlockingRuleKind.fromStorageType(matchedRule.ruleType)
                                    ?: BlockingRuleKind.SENDER
                            QuarantineReason.BlockedRule(
                                ruleId = matchedRule.ruleId,
                                ruleType = parsedKind.legacyType,
                                pattern = matchedRule.pattern,
                                ruleKind = parsedKind,
                            )
                        }

                        candidate.category.equals(SmsCategory.SPAM.name, ignoreCase = true) -> {
                            QuarantineReason.Spam
                        }

                        isUnknownSender(candidate.senderAddress) -> {
                            QuarantineReason.UnknownSender
                        }

                        else -> null
                    } ?: return@mapNotNull null

                QuarantinedMessageItem(
                    smsId = candidate.smsId,
                    senderAddress = candidate.senderAddress,
                    body = candidate.previewBody,
                    timestampEpochMillis = candidate.timestampEpochMillis,
                    reason = reason,
                )
            }.sortedByDescending { it.timestampEpochMillis }

    @Test
    fun evaluateCandidates_compilesRulesAtMostOncePerRuleVersionChange() {
        val ruleDao = InMemoryBlockRuleDao()
        val spyMatcher = spyk(BlockRuleMatcher(ruleDao))
        val cache = QuarantinedRuleMatchCache()

        val senderRule = sampleRule("r-sender", BlockRuleType.SENDER, "+919999000111")
        val headerRule = sampleRule("r-header", BlockRuleType.HEADER, "AX-SPAMCO")
        val rulesV1 = listOf(senderRule, headerRule)

        val batch1 =
            listOf(
                sampleCandidate("sms-1", "+919999000111", timestamp = 4_000L),
                sampleCandidate("sms-2", "AX-SPAMCO", timestamp = 3_000L),
                sampleCandidate("sms-3", "+919876543210", timestamp = 2_000L),
            )
        val batch2 =
            listOf(
                sampleCandidate("sms-4", "+919999000111", timestamp = 5_000L),
                sampleCandidate("sms-5", "+918888777766", timestamp = 1_000L),
            ) + batch1

        // Version 1, first evaluation -> compiles once
        cache.evaluateCandidates(batch1, rulesV1, spyMatcher)
        verify(exactly = 1) { spyMatcher.compile(any()) }

        // Version 1, repeated evaluations with same list instance and fresh list copy -> still 1 compile
        cache.evaluateCandidates(batch2, rulesV1, spyMatcher)
        cache.evaluateCandidates(batch2, rulesV1.map { it.copy() }, spyMatcher)
        verify(exactly = 1) { spyMatcher.compile(any()) }

        // Transition to empty rules -> short-circuits without compiling
        cache.evaluateCandidates(batch2, emptyList(), spyMatcher)
        verify(exactly = 1) { spyMatcher.compile(any()) }

        // Version 2 (adding keyword rule) -> compiles once more (total 2)
        val rulesV2 = rulesV1 + sampleRule("r-kw", BlockRuleType.KEYWORD, "lottery")
        cache.evaluateCandidates(batch2, rulesV2, spyMatcher)
        cache.evaluateCandidates(batch1, rulesV2.toList(), spyMatcher)
        verify(exactly = 2) { spyMatcher.compile(any()) }

        // Version 3 (updating pattern) -> compiles once more (total 3)
        val rulesV3 =
            listOf(
                sampleRule("r-sender", BlockRuleType.SENDER, "+918888777766"),
                headerRule,
            )
        cache.evaluateCandidates(batch2, rulesV3, spyMatcher)
        verify(exactly = 3) { spyMatcher.compile(any()) }

        // Raw List<BlockRuleEntity> overload is never called by QuarantinedRuleMatchCache
        verify(exactly = 0) {
            spyMatcher.findMatchingRule(any<List<BlockRuleEntity>>(), any(), any(), any())
        }
    }

    @Test
    fun evaluateCandidates_preservesExactRuleMatchingParityAcrossCacheHitsMissesAndRuleUpdates() {
        val ruleDao = InMemoryBlockRuleDao()
        val matcher = BlockRuleMatcher(ruleDao)
        val cache = QuarantinedRuleMatchCache()
        val unknownSenders = setOf("+917000000099", "UNKNOWN-ID")
        val isUnknownSender: (String) -> Boolean = { it in unknownSenders }

        val senderRule = sampleRule("r-sender", BlockRuleType.SENDER, "+919999000111")
        val headerRule = sampleRule("r-header", BlockRuleType.HEADER, "VM-LOANAD")
        val prefixRule = sampleRule("r-prefix", BlockRuleType.PREFIX, "140")
        val keywordRule = sampleRule("r-kw", BlockRuleType.KEYWORD, "win prize")

        val initialCandidates =
            listOf(
                sampleCandidate("sms-1", "+919999000111", body = "First blocked msg", timestamp = 6_000L),
                sampleCandidate("sms-2", "+919999000111", body = "Second from same sender", timestamp = 5_000L),
                sampleCandidate("sms-3", "VM-LOANAD", body = "Instant loan", timestamp = 4_000L),
                sampleCandidate("sms-4", "1409876543", body = "Telemarketing", timestamp = 3_000L),
                sampleCandidate("sms-5", "+917000000099", body = "Win prize today", timestamp = 2_000L),
                sampleCandidate("sms-6", "+919876543210", body = "Regular spam", timestamp = 1_000L, category = SmsCategory.SPAM.name),
                sampleCandidate("sms-7", "+919111222333", body = "Hello friend", timestamp = 500L),
            )

        // Pass 1 (cache misses + sender-level cache hit for sms-2)
        val rulesV1 = listOf(senderRule, headerRule, prefixRule)
        val pass1Actual = cache.evaluateCandidates(initialCandidates, rulesV1, matcher, isUnknownSender)
        val pass1Expected = expectedQuarantinedItems(initialCandidates, rulesV1, matcher, isUnknownSender)
        assertEquals(pass1Expected, pass1Actual)

        // Pass 2 (message cache hits + new misses with same rules)
        val expandedCandidates =
            listOf(
                sampleCandidate("sms-8", "UNKNOWN-ID", body = "Who is this", timestamp = 7_000L),
                sampleCandidate("sms-9", "+919111222333", body = "Win prize now", timestamp = 6_500L),
            ) + initialCandidates
        val pass2Actual = cache.evaluateCandidates(expandedCandidates, rulesV1, matcher, isUnknownSender)
        val pass2Expected = expectedQuarantinedItems(expandedCandidates, rulesV1, matcher, isUnknownSender)
        assertEquals(pass2Expected, pass2Actual)

        // Pass 3 (rule update adding a KEYWORD rule -> invalidates cache and matches sms-5 & sms-9 by body)
        val rulesV2 = rulesV1 + keywordRule
        val pass3Actual = cache.evaluateCandidates(expandedCandidates, rulesV2, matcher, isUnknownSender)
        val pass3Expected = expectedQuarantinedItems(expandedCandidates, rulesV2, matcher, isUnknownSender)
        assertEquals(pass3Expected, pass3Actual)

        // Pass 4 (cache hit under KEYWORD rules)
        val pass4Actual = cache.evaluateCandidates(expandedCandidates, rulesV2, matcher, isUnknownSender)
        assertEquals(pass3Expected, pass4Actual)

        // Pass 5 (rule update removing senderRule and changing precedence)
        val rulesV3 = listOf(keywordRule, headerRule)
        val pass5Actual = cache.evaluateCandidates(expandedCandidates, rulesV3, matcher, isUnknownSender)
        val pass5Expected = expectedQuarantinedItems(expandedCandidates, rulesV3, matcher, isUnknownSender)
        assertEquals(pass5Expected, pass5Actual)

        // Pass 6 (clearing all rules -> preserves Spam and UnknownSender parity)
        val pass6Actual = cache.evaluateCandidates(expandedCandidates, emptyList(), matcher, isUnknownSender)
        val pass6Expected = expectedQuarantinedItems(expandedCandidates, emptyList(), matcher, isUnknownSender)
        assertEquals(pass6Expected, pass6Actual)
    }

    @Test
    fun matchCache_exemptsSavedContactsFromBodyRulesAndInvalidatesWhenSavedContactStatusChanges() {
        val ruleDao = InMemoryBlockRuleDao()
        val matcher = BlockRuleMatcher(ruleDao)
        val cache = QuarantinedRuleMatchCache()
        val keywordRule = sampleRule("r-kw", BlockRuleType.KEYWORD, "instant loan")
        val candidates =
            listOf(
                sampleCandidate("sms-1", "+919876543210", body = "Did you get an instant loan?", timestamp = 2_000L),
                sampleCandidate("sms-2", "+919800000001", body = "Apply for an instant loan now", timestamp = 1_000L),
            )

        // Pass 1: +919876543210 is a saved contact -> only sms-2 is quarantined
        val pass1 =
            cache.evaluateCandidates(
                messages = candidates,
                rules = listOf(keywordRule),
                matcher = matcher,
                savedContactStatusBySender = mapOf("+919876543210" to true, "+919800000001" to false),
            )
        assertEquals(listOf("sms-2"), pass1.map { it.smsId })

        // Pass 2: +919876543210 is no longer saved -> MessageMatchKey changes and sms-1 is now quarantined
        val pass2 =
            cache.evaluateCandidates(
                messages = candidates,
                rules = listOf(keywordRule),
                matcher = matcher,
                savedContactStatusBySender = mapOf("+919876543210" to false, "+919800000001" to false),
            )
        assertEquals(listOf("sms-1", "sms-2"), pass2.map { it.smsId })
    }

    @Test
    fun observeQuarantinedMessages_batchResolvesSavedContactsOnlyWhenBodyRulesExist() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val batchCalls = AtomicInteger(0)
            val savedSenders = setOf("+919876543210")
            val fakeContacts =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? =
                        if (address in savedSenders) ContactSummary(displayName = "Saved", phoneNumber = address) else null

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: android.net.Uri): List<ContactSummary> = emptyList()

                    override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
                        batchCalls.incrementAndGet()
                        return addresses.distinct().associateWith { it in savedSenders }
                    }
                }
            val messages =
                listOf(
                    sampleMessage("sms-saved", "+919876543210", body = "Instant loan question", timestamp = 2_000L),
                    sampleMessage("sms-unsaved", "+919800000001", body = "Instant loan spam", timestamp = 1_000L),
                )

            // Sender-only rule -> skips contact batch resolution completely
            val senderRuleDao = InMemoryBlockRuleDao(listOf(sampleRule("r-sender", BlockRuleType.SENDER, "+919876543210")))
            val senderRepo =
                BlockingRepository(
                    blockRuleDao = senderRuleDao,
                    passbookDao = fakePassbookDao(MutableStateFlow(messages)),
                    singleMessageOverrideDao = null,
                    blockRuleMatcher = BlockRuleMatcher(senderRuleDao),
                    contactsResolver = fakeContacts,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
                )
            val senderItems = senderRepo.observeQuarantinedMessages().first()
            assertEquals(listOf("sms-saved"), senderItems.map { it.smsId })
            assertEquals(0, batchCalls.get())

            // Keyword rule -> batch resolves saved contacts and exempts saved contact
            val keywordRuleDao = InMemoryBlockRuleDao(listOf(sampleRule("r-kw", BlockRuleType.KEYWORD, "instant loan")))
            val keywordRepo =
                BlockingRepository(
                    blockRuleDao = keywordRuleDao,
                    passbookDao = fakePassbookDao(MutableStateFlow(messages)),
                    singleMessageOverrideDao = null,
                    blockRuleMatcher = BlockRuleMatcher(keywordRuleDao),
                    contactsResolver = fakeContacts,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
                )
            val keywordItems = keywordRepo.observeQuarantinedMessages().first()
            assertEquals(listOf("sms-unsaved"), keywordItems.map { it.smsId })
            assertEquals(1, batchCalls.get())
        }
}
