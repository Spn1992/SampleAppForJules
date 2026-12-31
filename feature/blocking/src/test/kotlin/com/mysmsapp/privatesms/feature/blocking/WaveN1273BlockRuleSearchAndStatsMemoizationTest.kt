package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.system.measureNanoTime

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1273BlockRuleSearchAndStatsMemoizationTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun filterBlockRules_searchingRegexRulesNeverCallsSafeRegexValidateAndHandlesWhitespaceOrInvalidSyntax() {
        val rules =
            listOf(
                sampleRule("rx-valid", BlockingRuleKind.REGEX, "  loan|prize\\s+winner  "),
                sampleRule("rx-invalid", BlockingRuleKind.REGEX, "  [unclosed(regex  "),
                sampleRule("kw-1", BlockingRuleKind.KEYWORD, "flash sale"),
            )

        mockkObject(ExtendedBlockRuleMatcher)
        mockkObject(BlockRuleMatcher)
        try {
            val index = BlockRuleSearchIndex.build(rules)
            val validMatch = filterBlockRules(index, "winner", null)
            val invalidMatch = filterBlockRules(index, "unclosed", BlockingRuleKind.REGEX)
            val directMatch = filterBlockRules(rules, "prize", BlockingRuleKind.REGEX)

            assertEquals(listOf("rx-valid"), validMatch.map { it.ruleId })
            assertEquals(listOf("rx-invalid"), invalidMatch.map { it.ruleId })
            assertEquals(listOf("rx-valid"), directMatch.map { it.ruleId })
            assertEquals("loan|prize\\s+winner", normalizeBlockRulePatternForSearch(rules[0]))
            assertEquals("[unclosed(regex", normalizeBlockRulePatternForSearch(rules[1]))
            verify(exactly = 0) { ExtendedBlockRuleMatcher.validateAndNormalize(BlockingRuleKind.REGEX, any(), any()) }
            verify(exactly = 0) { BlockRuleMatcher.validateRegexPattern(any()) }
        } finally {
            unmockkObject(BlockRuleMatcher)
            unmockkObject(ExtendedBlockRuleMatcher)
        }
    }

    @Test
    fun filterChipClicksAndClearFilters_offloadToComputeDispatcherAndMemoizeSpamStats() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val computeDispatches = AtomicInteger(0)
            Dispatchers.setMain(mainDispatcher)
            seedRulesAndQuarantine()
            val viewModel = createDeterministicViewModel(mainDispatcher, computeDispatches)
            try {
                advanceUntilIdle()
                val initialComputeCount = computeDispatches.get()
                val initialStatsComputations = viewModel.spamStatsRecomputeCount
                assertTrue("Initial rule filtering should use computeDispatcher", initialComputeCount > 0)
                assertEquals(
                    2,
                    viewModel.uiState.value.spamStats
                        ?.activeRulesCount,
                )

                // Clicking filter chips (debounce = false) must dispatch onto computeDispatcher
                // and must NOT recompute SpamProtectionStats.
                viewModel.selectRuleKindFilter(BlockingRuleKind.REGEX)
                advanceUntilIdle()
                val afterChipComputeCount = computeDispatches.get()
                assertTrue(
                    "Filter chip click should offload to computeDispatcher",
                    afterChipComputeCount > initialComputeCount,
                )
                assertEquals(
                    listOf("r-regex-1"),
                    (viewModel.uiState.value.contentState as BlockingContentState.Populated).rules.map { it.ruleId },
                )
                assertEquals(initialStatsComputations, viewModel.spamStatsRecomputeCount)

                // Updating search query and clearing filters must also skip SpamProtectionStats recomputation.
                viewModel.updateRuleSearchQuery("jackpot")
                advanceUntilIdle()
                assertEquals(initialStatsComputations, viewModel.spamStatsRecomputeCount)

                viewModel.clearRuleFilters()
                advanceUntilIdle()
                assertTrue(computeDispatches.get() > afterChipComputeCount)
                assertEquals(initialStatsComputations, viewModel.spamStatsRecomputeCount)

                // Mutating the underlying rules dataset must recompute SpamProtectionStats.
                insertKeywordRule("r-new-1", "casino", timestampMillis = 4_000L)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                advanceUntilIdle()
                assertEquals(initialStatsComputations + 1, viewModel.spamStatsRecomputeCount)
                assertEquals(
                    3,
                    viewModel.uiState.value.spamStats
                        ?.activeRulesCount,
                )
            } finally {
                viewModel.viewModelScope.cancel()
                Dispatchers.resetMain()
            }
        }

    private fun createDeterministicViewModel(
        mainDispatcher: CoroutineDispatcher,
        computeDispatches: AtomicInteger,
    ): BlockingViewModel {
        val countingComputeDispatcher =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    computeDispatches.incrementAndGet()
                    mainDispatcher.dispatch(context, block)
                }
            }
        val deterministicRepository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                appMetadataDao = database.appMetadataDao(),
                trustedSenderDao = database.trustedSenderDao(),
                database = database,
                scanConfig = QuarantinedScanConfig(computeDispatcher = mainDispatcher),
            )
        return BlockingViewModel(
            repository = deterministicRepository,
            report1909Dispatcher = mockk(relaxed = true),
            ioDispatcher = mainDispatcher,
            computeDispatcher = countingComputeDispatcher,
            ruleSearchDebounceMillis = 0L,
            quarantineSearchDebounceMillis = 0L,
        )
    }

    private suspend fun insertKeywordRule(
        ruleId: String,
        pattern: String,
        timestampMillis: Long,
    ) {
        database.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = ruleId,
                ruleType = BlockingRuleKind.KEYWORD.storageType,
                pattern = pattern,
                normalizedPattern = pattern,
                createdAtEpochMillis = timestampMillis,
                updatedAtEpochMillis = timestampMillis,
                isEnabled = true,
            ),
        )
    }

    @Test
    fun precomputedSearchIndex_improvesRepeatedSearchLatencyOnLargeRuleSet() {
        val rules =
            buildList(500) {
                for (index in 0 until 200) {
                    add(sampleRule("rx-$index", BlockingRuleKind.REGEX, "(?i)promo_$index|offer_${index}\\d+"))
                }
                for (index in 0 until 150) {
                    add(sampleRule("s-$index", BlockingRuleKind.SENDER, "+1 (555) 100-${1000 + index}"))
                }
                for (index in 0 until 150) {
                    add(sampleRule("k-$index", BlockingRuleKind.KEYWORD, "Instant Loan Deal $index"))
                }
            }
        val queries = listOf("promo_199", "5551001149", "loan 140", "advanced pattern offer_42", "nonexistent")

        // Warm up JIT for both paths equally before measuring.
        val warmupIndex = BlockRuleSearchIndex.build(rules)
        repeat(5) {
            queries.forEach { query ->
                filterBlockRules(warmupIndex, query, null)
                filterBlockRules(rules, query, null)
            }
        }

        // Verify precomputed index performs zero per-query re-normalization/digit-extraction.
        mockkObject(BlockRuleMatcher)
        try {
            val index = BlockRuleSearchIndex.build(rules)
            verify(exactly = rules.size) { BlockRuleMatcher.extractDigits(any()) }

            repeat(5) {
                for (query in queries) {
                    filterBlockRules(index, query, null)
                }
            }
            verify(exactly = rules.size) { BlockRuleMatcher.extractDigits(any()) }
            verify(exactly = 0) { BlockRuleMatcher.validateRegexPattern(any()) }
        } finally {
            unmockkObject(BlockRuleMatcher)
        }

        val unindexedNanos =
            measureNanoTime {
                repeat(25) {
                    for (query in queries) {
                        filterBlockRules(rules, query, null)
                    }
                }
            }
        val indexedNanos =
            measureNanoTime {
                val index = BlockRuleSearchIndex.build(rules)
                repeat(25) {
                    for (query in queries) {
                        filterBlockRules(index, query, null)
                    }
                }
            }

        assertEquals(listOf("rx-199"), filterBlockRules(warmupIndex, "promo_199", null).map { it.ruleId })
        assertEquals(listOf("s-149"), filterBlockRules(warmupIndex, "5551001149", null).map { it.ruleId })
        assertTrue(
            "Precomputed BlockRuleSearchIndex ($indexedNanos ns) should be faster than rebuilding per pass ($unindexedNanos ns)",
            indexedNanos < unindexedNanos,
        )
    }

    private suspend fun seedRulesAndQuarantine() {
        database.blockRuleDao().upsertRules(
            listOf(
                BlockRuleEntity(
                    ruleId = "r-sender-1",
                    ruleType = BlockingRuleKind.SENDER.storageType,
                    pattern = "+15551112222",
                    normalizedPattern = "5551112222",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                    isEnabled = true,
                ),
                BlockRuleEntity(
                    ruleId = "r-regex-1",
                    ruleType = BlockingRuleKind.REGEX.storageType,
                    pattern = "jackpot|lottery",
                    normalizedPattern = "jackpot|lottery",
                    createdAtEpochMillis = 2_000L,
                    updatedAtEpochMillis = 2_000L,
                    isEnabled = true,
                ),
            ),
        )
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms:901",
                    senderAddress = "+15551112222",
                    previewBody = "You won the jackpot",
                    timestampEpochMillis = 3_000L,
                    simSlot = 0,
                    category = SmsCategory.SPAM.name,
                    createdAt = 3_000L,
                    updatedAt = 3_000L,
                ),
            ),
        )
    }

    private fun sampleRule(
        ruleId: String,
        kind: BlockingRuleKind,
        pattern: String,
    ): BlockRuleItem =
        BlockRuleItem(
            ruleId = ruleId,
            type = kind.legacyType,
            pattern = pattern,
            createdAtEpochMillis = 1_000L,
            kind = kind,
            isEnabled = true,
        )
}
