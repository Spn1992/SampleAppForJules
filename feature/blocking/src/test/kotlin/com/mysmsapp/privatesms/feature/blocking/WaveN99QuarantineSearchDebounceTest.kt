package com.mysmsapp.privatesms.feature.blocking

import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.model.SmsCategory
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class WaveN99QuarantineSearchDebounceTest {
    private class InMemoryBlockRuleDao(
        initialRules: List<BlockRuleEntity> = emptyList(),
    ) : BlockRuleDao {
        private val rulesFlow = MutableStateFlow(initialRules)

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

    private fun fakePassbookDao(candidatesFlow: Flow<List<QuarantineCandidateMessageProjection>>): PassbookDao =
        Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observeRecentQuarantineCandidates" -> candidatesFlow
                else -> throw UnsupportedOperationException("Unexpected PassbookDao call: ${method.name}")
            }
        } as PassbookDao

    private fun createViewModel(
        candidatesFlow: MutableStateFlow<List<QuarantineCandidateMessageProjection>>,
        computeDispatcher: CoroutineDispatcher,
        quarantineSearchDebounceMillis: Long = BlockingViewModel.DEFAULT_QUARANTINE_SEARCH_DEBOUNCE_MILLIS,
        initialRules: List<BlockRuleEntity> = defaultRules(),
        maxResults: Int = QuarantinedRuleMatchCache.DEFAULT_MAX_QUARANTINED_RESULTS,
    ): BlockingViewModel {
        val blockRuleDao = InMemoryBlockRuleDao(initialRules)
        val repository =
            BlockingRepository(
                blockRuleDao = blockRuleDao,
                passbookDao = fakePassbookDao(candidatesFlow),
                singleMessageOverrideDao = null,
                blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                scanConfig =
                    QuarantinedScanConfig(
                        computeDispatcher = computeDispatcher,
                        maxMessagesToScan = maxOf(maxResults, QuarantinedRuleMatchCache.DEFAULT_MAX_MESSAGES_TO_SCAN),
                        maxQuarantinedResults = maxResults,
                    ),
            )
        return BlockingViewModel(
            repository = repository,
            report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = computeDispatcher,
            computeDispatcher = computeDispatcher,
            quarantineSearchDebounceMillis = quarantineSearchDebounceMillis,
        )
    }

    private fun defaultRules(): List<BlockRuleEntity> =
        listOf(
            BlockRuleEntity(
                ruleId = "rule-jackpot",
                ruleType = BlockRuleType.KEYWORD.name,
                pattern = "jackpot",
                normalizedPattern = "jackpot",
                createdAtEpochMillis = 1_740_000_000_000L,
                updatedAtEpochMillis = 1_740_000_000_000L,
            ),
            BlockRuleEntity(
                ruleId = "rule-sender",
                ruleType = BlockRuleType.SENDER.name,
                pattern = "+18005550199",
                normalizedPattern = "+18005550199",
                createdAtEpochMillis = 1_740_000_000_000L,
                updatedAtEpochMillis = 1_740_000_000_000L,
            ),
        )

    private fun sampleCandidateMessages(): List<QuarantineCandidateMessageProjection> =
        listOf(
            QuarantineCandidateMessageProjection(
                smsId = "sms:1",
                senderAddress = "VM-LOANAD-P",
                previewBody = "Instant loan offer approved for Rs 50,000 today",
                timestampEpochMillis = 1_740_000_005_000L,
                category = SmsCategory.SPAM.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "sms:2",
                senderAddress = "+18005550199",
                previewBody = "Bank OTP alert for account verification",
                timestampEpochMillis = 1_740_000_004_000L,
                category = SmsCategory.PROMOTIONS.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "sms:3",
                senderAddress = "AX-PRIZE-P",
                previewBody = "Claim your jackpot reward immediately",
                timestampEpochMillis = 1_740_000_003_000L,
                category = SmsCategory.PROMOTIONS.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "sms:4",
                senderAddress = "DM-CREDIT-S",
                previewBody = "Pre-approved loan offer with zero processing fee",
                timestampEpochMillis = 1_740_000_002_000L,
                category = SmsCategory.SPAM.name,
            ),
        )

    private fun legacyFilterQuarantinedMessages(
        messages: List<QuarantinedMessageItem>,
        query: String,
        reasonFilter: QuarantineReasonFilter,
    ): List<QuarantinedMessageItem> {
        val byReason =
            when (reasonFilter) {
                QuarantineReasonFilter.ALL -> messages
                QuarantineReasonFilter.SPAM -> messages.filter { it.reason is QuarantineReason.Spam }
                QuarantineReasonFilter.UNKNOWN_SENDER ->
                    messages.filter { it.reason is QuarantineReason.UnknownSender }
                QuarantineReasonFilter.BLOCKED_RULE ->
                    messages.filter { it.reason is QuarantineReason.BlockedRule }
            }
        val tokens =
            query
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return byReason
        return byReason.filter { item ->
            val rulePattern = (item.reason as? QuarantineReason.BlockedRule)?.pattern.orEmpty()
            val haystack = "${item.senderAddress} ${item.body} $rulePattern"
            tokens.all { token -> haystack.contains(token, ignoreCase = true) }
        }
    }

    private fun buildBenchmarkCorpus(size: Int): List<QuarantinedMessageItem> =
        List(size) { index ->
            val reason =
                when (index % 3) {
                    0 -> QuarantineReason.Spam
                    1 ->
                        QuarantineReason.BlockedRule(
                            ruleId = "rule-${index % 20}",
                            ruleType = BlockRuleType.KEYWORD,
                            pattern = if (index % 10 == 1) "instant-loan" else "promo-${index % 20}",
                        )
                    else -> QuarantineReason.UnknownSender
                }
            val body =
                when {
                    index % 25 == 0 -> "Exclusive personal loan offer approved for customer #$index"
                    index % 7 == 0 -> "Limited time offer on credit card cashback #$index"
                    index % 5 == 0 -> "Your loan statement is ready for review #$index"
                    else -> "Routine promotional notification message body number $index"
                }
            QuarantinedMessageItem(
                smsId = "sms:$index",
                senderAddress = if (index % 20 == 0) "VM-LOANAD-$index" else "+9198000${index.toString().padStart(5, '0')}",
                body = body,
                timestampEpochMillis = 1_740_000_000_000L - index * 1_000L,
                reason = reason,
            )
        }

    @Test
    fun filterQuarantinedMessages_directFieldMatchingMatchesLegacyHaystackAcrossAllCases() {
        val items =
            listOf(
                QuarantinedMessageItem(
                    smsId = "m1",
                    senderAddress = "VM-LOANAD-P",
                    body = "Instant loan offer expires tonight",
                    timestampEpochMillis = 1_740_000_005_000L,
                    reason = QuarantineReason.Spam,
                ),
                QuarantinedMessageItem(
                    smsId = "m2",
                    senderAddress = "+18005550199",
                    body = "Claim your prize now",
                    timestampEpochMillis = 1_740_000_004_000L,
                    reason =
                        QuarantineReason.BlockedRule(
                            ruleId = "r1",
                            ruleType = BlockRuleType.KEYWORD,
                            pattern = "JACKPOT_BONUS",
                        ),
                ),
                QuarantinedMessageItem(
                    smsId = "m3",
                    senderAddress = "+919811122233",
                    body = "Delivery attempt failed for parcel",
                    timestampEpochMillis = 1_740_000_003_000L,
                    reason = QuarantineReason.UnknownSender,
                ),
            )

        val queries =
            listOf(
                "",
                "   ",
                "loan",
                "LOAN OFFER",
                "  vm-loanad   expires  ",
                "jackpot_bonus prize",
                "18005550199 jackpot_bonus",
                "parcel +9198111",
                "loan jackpot",
                "no-such-token-xyz",
            )

        for (filter in QuarantineReasonFilter.entries) {
            for (query in queries) {
                val expected = legacyFilterQuarantinedMessages(items, query, filter)
                val actual = filterQuarantinedMessages(items, query, filter)
                assertEquals(
                    "Mismatch for filter=$filter query='$query'",
                    expected,
                    actual,
                )
            }
        }
    }

    @Suppress("LongMethod")
    @Test
    fun viewModel_rapidKeystrokesCoalesceIntoSinglePassAndTriggerZeroStatsCalls() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val filterCalls = AtomicInteger(0)
            val statsCalls = AtomicInteger(0)
            mockkStatic("com.mysmsapp.privatesms.feature.blocking.QuarantineFilteringKt")
            mockkStatic("com.mysmsapp.privatesms.feature.blocking.SpamProtectionStatsKt")
            every { filterQuarantinedMessages(any(), any(), any()) } answers {
                filterCalls.incrementAndGet()
                callOriginal()
            }
            every { computeSpamProtectionStats(any(), any()) } answers {
                statsCalls.incrementAndGet()
                callOriginal()
            }

            val candidatesFlow = MutableStateFlow(sampleCandidateMessages())
            val viewModel =
                createViewModel(
                    candidatesFlow = candidatesFlow,
                    computeDispatcher = dispatcher,
                )
            try {
                advanceUntilIdle()
                assertEquals(4, (viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated).messages.size)
                assertTrue(statsCalls.get() >= 1)

                filterCalls.set(0)
                statsCalls.set(0)

                val typedQuery = "loan offer"
                for (i in 1..typedQuery.length) {
                    val prefix = typedQuery.substring(0, i)
                    viewModel.updateQuarantineSearchQuery(prefix)
                    assertEquals(prefix, viewModel.uiState.value.quarantineSearchQuery)
                    if (i < typedQuery.length) {
                        advanceTimeBy(30L)
                        runCurrent()
                    }
                }

                // Just before debounce expires, no filter pass has run yet.
                advanceTimeBy(BlockingViewModel.DEFAULT_QUARANTINE_SEARCH_DEBOUNCE_MILLIS - 1L)
                runCurrent()
                assertEquals(0, filterCalls.get())
                assertEquals(0, statsCalls.get())

                // Once debounce expires, exactly one filter pass runs and zero stats calls occur.
                advanceTimeBy(1L)
                advanceUntilIdle()
                assertEquals(1, filterCalls.get())
                assertEquals(0, statsCalls.get())
                val populated = viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated
                assertEquals(listOf("sms:1", "sms:4"), populated.messages.map { it.smsId })

                // Reason filter and clear filters execute immediately with zero stats calls.
                viewModel.selectQuarantineReasonFilter(QuarantineReasonFilter.BLOCKED_RULE)
                advanceUntilIdle()
                assertEquals(2, filterCalls.get())
                assertEquals(0, statsCalls.get())
                assertTrue(viewModel.uiState.value.quarantinedState is QuarantinedContentState.FilteredEmpty)

                viewModel.clearQuarantineFilters()
                advanceUntilIdle()
                assertEquals(3, filterCalls.get())
                assertEquals(0, statsCalls.get())
                assertEquals(4, (viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated).messages.size)
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
                Dispatchers.resetMain()
                unmockkStatic("com.mysmsapp.privatesms.feature.blocking.QuarantineFilteringKt")
                unmockkStatic("com.mysmsapp.privatesms.feature.blocking.SpamProtectionStatsKt")
            }
        }

    @Suppress("LongMethod")
    @Test
    fun viewModel_executesFilteringOnComputeDispatcherAndCancelsPendingDebounceOnReasonFilter() =
        runBlocking {
            val mainExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "wave-n99-main")
                }
            val workerExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "wave-n99-compute-worker")
                }
            val mainDispatcher = mainExecutor.asCoroutineDispatcher()
            val computeDispatcher = workerExecutor.asCoroutineDispatcher()
            Dispatchers.setMain(mainDispatcher)

            val filterThread = AtomicReference<String>()
            val filterCalls = AtomicInteger(0)
            mockkStatic("com.mysmsapp.privatesms.feature.blocking.QuarantineFilteringKt")
            every { filterQuarantinedMessages(any(), any(), any()) } answers {
                filterThread.set(Thread.currentThread().name)
                filterCalls.incrementAndGet()
                callOriginal()
            }

            val candidatesFlow = MutableStateFlow(sampleCandidateMessages())
            val viewModel =
                createViewModel(
                    candidatesFlow = candidatesFlow,
                    computeDispatcher = computeDispatcher,
                    quarantineSearchDebounceMillis = 5_000L,
                )
            try {
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        (it.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 4
                    }
                }
                assertTrue(filterThread.get().orEmpty().startsWith("wave-n99-compute-worker"))
                assertNotEquals("wave-n99-main", filterThread.get())

                filterCalls.set(0)
                // Start a long-debounced search, then immediately tap a reason filter chip.
                viewModel.updateQuarantineSearchQuery("jackpot")
                viewModel.selectQuarantineReasonFilter(QuarantineReasonFilter.BLOCKED_RULE)

                withTimeout(2_000L) {
                    viewModel.uiState.first { state ->
                        val populated = state.quarantinedState as? QuarantinedContentState.Populated
                        populated?.messages?.map { it.smsId } == listOf("sms:3")
                    }
                }
                assertTrue(filterThread.get().orEmpty().startsWith("wave-n99-compute-worker"))
                assertEquals(1, filterCalls.get())
            } finally {
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                Dispatchers.resetMain()
                unmockkStatic("com.mysmsapp.privatesms.feature.blocking.QuarantineFilteringKt")
                workerExecutor.shutdownNow()
                mainExecutor.shutdownNow()
            }
        }

    @Suppress("LongMethod")
    @Test
    fun viewModel_discardsStaleBackgroundFilterResultWhenSupersededByNewerQuery() =
        runBlocking {
            val mainExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "wave-n99-stale-main")
                }
            val workerExecutor =
                Executors.newFixedThreadPool(2) { runnable ->
                    Thread(runnable, "wave-n99-stale-worker")
                }
            val mainDispatcher = mainExecutor.asCoroutineDispatcher()
            val computeDispatcher = workerExecutor.asCoroutineDispatcher()
            Dispatchers.setMain(mainDispatcher)

            val firstQueryEntered = CountDownLatch(1)
            val releaseFirstQuery = CountDownLatch(1)
            mockkStatic("com.mysmsapp.privatesms.feature.blocking.QuarantineFilteringKt")
            every { filterQuarantinedMessages(any(), any(), any()) } answers {
                val query = secondArg<String>()
                if (query == "otp") {
                    firstQueryEntered.countDown()
                    releaseFirstQuery.await(3, TimeUnit.SECONDS)
                }
                callOriginal()
            }

            val candidatesFlow = MutableStateFlow(sampleCandidateMessages())
            val viewModel =
                createViewModel(
                    candidatesFlow = candidatesFlow,
                    computeDispatcher = computeDispatcher,
                    quarantineSearchDebounceMillis = 0L,
                )
            try {
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        (it.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 4
                    }
                }

                // Trigger first query which blocks on worker thread.
                viewModel.updateQuarantineSearchQuery("otp")
                assertTrue(firstQueryEntered.await(3, TimeUnit.SECONDS))

                // Supersede with second query that completes immediately.
                viewModel.updateQuarantineSearchQuery("jackpot")
                withTimeout(3_000L) {
                    viewModel.uiState.first { state ->
                        val populated = state.quarantinedState as? QuarantinedContentState.Populated
                        populated?.messages?.map { it.smsId } == listOf("sms:3")
                    }
                }

                // Release stale first query and verify it does NOT overwrite the newer result.
                releaseFirstQuery.countDown()
                Thread.sleep(100L)
                val finalPopulated = viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated
                assertEquals("jackpot", viewModel.uiState.value.quarantineSearchQuery)
                assertEquals(listOf("sms:3"), finalPopulated.messages.map { it.smsId })
            } finally {
                releaseFirstQuery.countDown()
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                Dispatchers.resetMain()
                unmockkStatic("com.mysmsapp.privatesms.feature.blocking.QuarantineFilteringKt")
                workerExecutor.shutdownNow()
                mainExecutor.shutdownNow()
            }
        }

    @Suppress("LongMethod")
    @Test
    fun benchmark_typingLoanOfferOver1000QuarantinedMessagesBeforeVsAfter() =
        runBlocking {
            val corpus = buildBenchmarkCorpus(1_000)
            val rules =
                List(20) { idx ->
                    BlockRuleItem(
                        ruleId = "rule-$idx",
                        type = BlockRuleType.KEYWORD,
                        pattern = if (idx == 1) "instant-loan" else "promo-$idx",
                        createdAtEpochMillis = 1_740_000_000_000L,
                    )
                }
            val typedQuery = "loan offer"

            // Warmup JIT and measure pure single-pass filter microbenchmark without MockK overhead.
            repeat(100) {
                legacyFilterQuarantinedMessages(corpus, typedQuery, QuarantineReasonFilter.ALL)
                filterQuarantinedMessages(corpus, typedQuery, QuarantineReasonFilter.ALL)
            }
            val iterations = 200
            val legacyFilterStart = System.nanoTime()
            repeat(iterations) {
                legacyFilterQuarantinedMessages(corpus, typedQuery, QuarantineReasonFilter.ALL)
            }
            val legacyFilterPerPassUs = (System.nanoTime() - legacyFilterStart) / iterations / 1_000.0

            val optimizedFilterStart = System.nanoTime()
            repeat(iterations) {
                filterQuarantinedMessages(corpus, typedQuery, QuarantineReasonFilter.ALL)
            }
            val optimizedFilterPerPassUs = (System.nanoTime() - optimizedFilterStart) / iterations / 1_000.0

            // 1. Measure BEFORE (legacy synchronous per-keystroke path on main thread).
            var beforeFilterCalls = 0
            var beforeStatsCalls = 0
            var beforeFinalMatches: List<QuarantinedMessageItem> = emptyList()
            val beforeStartNs = System.nanoTime()
            for (i in 1..typedQuery.length) {
                val prefix = typedQuery.substring(0, i)
                computeSpamProtectionStats(rules, corpus)
                beforeStatsCalls++
                corpus.mapTo(HashSet()) { it.smsId }
                val filtered = legacyFilterQuarantinedMessages(corpus, prefix, QuarantineReasonFilter.ALL)
                beforeFilterCalls++
                filtered.mapTo(HashSet()) { it.smsId }
                beforeFinalMatches = filtered
            }
            val beforeMainThreadNs = System.nanoTime() - beforeStartNs

            // 2. Measure AFTER (Wave N99 debounced + offloaded BlockingViewModel path).
            val mainExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "wave-n99-bench-main")
                }
            val workerExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "wave-n99-bench-worker")
                }
            val mainDispatcher = mainExecutor.asCoroutineDispatcher()
            val workerDispatcher = workerExecutor.asCoroutineDispatcher()
            Dispatchers.setMain(mainDispatcher)

            val callerThreadName = Thread.currentThread().name
            val afterFilterCalls = AtomicInteger(0)
            val afterMainThreadFilterCalls = AtomicInteger(0)
            val afterStatsCalls = AtomicInteger(0)

            mockkStatic("com.mysmsapp.privatesms.feature.blocking.QuarantineFilteringKt")
            mockkStatic("com.mysmsapp.privatesms.feature.blocking.SpamProtectionStatsKt")
            every { filterQuarantinedMessages(any(), any(), any()) } answers {
                afterFilterCalls.incrementAndGet()
                val currentThread = Thread.currentThread().name
                if (currentThread == callerThreadName || currentThread == "wave-n99-bench-main") {
                    afterMainThreadFilterCalls.incrementAndGet()
                }
                callOriginal()
            }
            every { computeSpamProtectionStats(any(), any()) } answers {
                afterStatsCalls.incrementAndGet()
                callOriginal()
            }

            val benchmarkRuleEntities =
                List(20) { idx ->
                    val pattern = if (idx == 1) "instant-loan" else "promo-$idx"
                    BlockRuleEntity(
                        ruleId = "rule-$idx",
                        ruleType = BlockRuleType.KEYWORD.name,
                        pattern = pattern,
                        normalizedPattern = pattern,
                        createdAtEpochMillis = 1_740_000_000_000L,
                        updatedAtEpochMillis = 1_740_000_000_000L,
                    )
                }
            val projections =
                corpus.map { item ->
                    QuarantineCandidateMessageProjection(
                        smsId = item.smsId,
                        senderAddress = item.senderAddress,
                        previewBody = item.body,
                        timestampEpochMillis = item.timestampEpochMillis,
                        category = SmsCategory.SPAM.name,
                    )
                }
            val candidatesFlow = MutableStateFlow(projections)
            val viewModel =
                createViewModel(
                    candidatesFlow = candidatesFlow,
                    computeDispatcher = workerDispatcher,
                    initialRules = benchmarkRuleEntities,
                    maxResults = 1_000,
                )
            try {
                val loadedMessages =
                    withTimeout(5_000L) {
                        val state =
                            viewModel.uiState.first {
                                (it.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 1_000
                            }
                        (state.quarantinedState as QuarantinedContentState.Populated).messages
                    }
                val expectedIds =
                    legacyFilterQuarantinedMessages(
                        messages = loadedMessages,
                        query = typedQuery,
                        reasonFilter = QuarantineReasonFilter.ALL,
                    ).map { it.smsId }

                afterFilterCalls.set(0)
                afterMainThreadFilterCalls.set(0)
                afterStatsCalls.set(0)

                val afterStartNs = System.nanoTime()
                for (i in 1..typedQuery.length) {
                    viewModel.updateQuarantineSearchQuery(typedQuery.substring(0, i))
                }
                val afterMainThreadNs = System.nanoTime() - afterStartNs

                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        val populated = state.quarantinedState as? QuarantinedContentState.Populated
                        populated?.messages?.map { it.smsId } == expectedIds
                    }
                }

                assertEquals(10, beforeFilterCalls)
                assertEquals(10, beforeStatsCalls)
                assertEquals(1, afterFilterCalls.get())
                assertEquals(0, afterMainThreadFilterCalls.get())
                assertEquals(0, afterStatsCalls.get())
                assertTrue(beforeFinalMatches.isNotEmpty())

                println(
                    "WAVE_N99_BENCHMARK | corpus=1000 | query='$typedQuery' | " +
                        "before_main_ms=${"%.3f".format(beforeMainThreadNs / 1_000_000.0)} | " +
                        "after_main_ms=${"%.3f".format(afterMainThreadNs / 1_000_000.0)} | " +
                        "before_filter_calls=$beforeFilterCalls | after_filter_calls=${afterFilterCalls.get()} | " +
                        "after_main_filter_calls=${afterMainThreadFilterCalls.get()} | " +
                        "before_stats_calls=$beforeStatsCalls | after_stats_calls=${afterStatsCalls.get()} | " +
                        "legacy_filter_us=${"%.1f".format(legacyFilterPerPassUs)} | " +
                        "optimized_filter_us=${"%.1f".format(optimizedFilterPerPassUs)}",
                )
            } finally {
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                Dispatchers.resetMain()
                unmockkStatic("com.mysmsapp.privatesms.feature.blocking.QuarantineFilteringKt")
                unmockkStatic("com.mysmsapp.privatesms.feature.blocking.SpamProtectionStatsKt")
                workerExecutor.shutdownNow()
                mainExecutor.shutdownNow()
            }
        }
}
