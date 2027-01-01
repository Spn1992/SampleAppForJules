package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumberEntry
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistReadResult
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistWriteResult
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1209BlockRulesSearchAndBulkActionsTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var systemProvider: RecordingSystemBlockedNumbersProvider
    private lateinit var repository: BlockingRepository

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
        systemProvider = RecordingSystemBlockedNumbersProvider()
        repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                appMetadataDao = database.appMetadataDao(),
                trustedSenderDao = database.trustedSenderDao(),
                database = database,
                systemBlockedNumbersProvider = systemProvider,
            )
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun filterBlockRules_matchesMultiTokenAcrossPatternsNormalizedLabelsAndTypes() {
        val rules =
            listOf(
                sampleRule("r1", BlockingRuleKind.SENDER, "+1 (555) 123-4567"),
                sampleRule("r2", BlockingRuleKind.HEADER, "VM-SPAMCO-P"),
                sampleRule("r3", BlockingRuleKind.KEYWORD, "Instant Loan Offer"),
                sampleRule("r4", BlockingRuleKind.NON_NUMERIC, "*"),
                sampleRule("r5", BlockingRuleKind.INTERNATIONAL_PREFIX, "*"),
                sampleRule("r6", BlockingRuleKind.REGEX, "loan|prize"),
            )

        assertEquals(listOf("r1"), filterBlockRules(rules, "sender 5551234567", null).map { it.ruleId })
        assertEquals(listOf("r2"), filterBlockRules(rules, "header spamco", null).map { it.ruleId })
        assertEquals(listOf("r3"), filterBlockRules(rules, "LOAN keyword", null).map { it.ruleId })
        assertEquals(listOf("r4"), filterBlockRules(rules, "alphanumeric senders", null).map { it.ruleId })
        assertEquals(listOf("r5"), filterBlockRules(rules, "non-local international", null).map { it.ruleId })
        assertEquals(listOf("r6"), filterBlockRules(rules, "advanced pattern prize", null).map { it.ruleId })
        assertEquals(listOf("r3"), filterBlockRules(rules, "loan", BlockingRuleKind.KEYWORD).map { it.ruleId })
        assertTrue(filterBlockRules(rules, "loan", BlockingRuleKind.HEADER).isEmpty())
    }

    @Test
    fun debouncedSearchCombinedWithKindChipAndClearFilters_resetsBothAndPrunesSelection() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            seedSampleRules()
            val viewModel = createViewModel(dispatcher, ruleSearchDebounceMillis = 200L)
            try {
                advanceUntilIdle()
                viewModel.selectAllVisibleRules()
                assertEquals(setOf("r-sender-1", "r-sender-2", "r-kw-1"), viewModel.uiState.value.selectedRuleIds)

                viewModel.updateRuleSearchQuery("555111")
                advanceTimeBy(100L)
                assertEquals(3, (viewModel.uiState.value.contentState as BlockingContentState.Populated).rules.size)

                advanceTimeBy(150L)
                advanceUntilIdle()
                assertEquals(
                    listOf("r-sender-1"),
                    (viewModel.uiState.value.contentState as BlockingContentState.Populated).rules.map { it.ruleId },
                )
                assertEquals(setOf("r-sender-1"), viewModel.uiState.value.selectedRuleIds)

                viewModel.selectRuleKindFilter(BlockingRuleKind.KEYWORD)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.contentState is BlockingContentState.FilteredEmpty)
                assertTrue(
                    viewModel.uiState.value.selectedRuleIds
                        .isEmpty(),
                )

                viewModel.clearRuleFilters()
                advanceUntilIdle()
                assertEquals("", viewModel.uiState.value.ruleSearchQuery)
                assertNull(viewModel.uiState.value.effectiveFilterKind)
                assertEquals(3, (viewModel.uiState.value.contentState as BlockingContentState.Populated).rules.size)
            } finally {
                cleanupViewModel(viewModel)
            }
        }

    @Test
    fun switchingTabs_exitsRuleSelectionModeAndClearsSelectedRuleIds() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            seedSampleRules()
            val viewModel = createViewModel(dispatcher)
            try {
                advanceUntilIdle()
                viewModel.enterRuleSelectionMode()
                viewModel.toggleRuleSelection("r-sender-1")
                assertTrue(viewModel.uiState.value.isRuleSelectionMode)
                assertEquals(setOf("r-sender-1"), viewModel.uiState.value.selectedRuleIds)

                viewModel.selectTab(BlockingTab.QUARANTINED)
                assertFalse(viewModel.uiState.value.isRuleSelectionMode)
                assertTrue(
                    viewModel.uiState.value.selectedRuleIds
                        .isEmpty(),
                )
            } finally {
                cleanupViewModel(viewModel)
            }
        }

    @Test
    fun bulkPauseAndResume_updatesTransactionallyRefreshesStatsReconcilesTrustedAndSyncsSystem() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            repository.setSystemBlocklistSyncEnabled(true)
            seedSampleRules()
            val viewModel = createViewModel(dispatcher)
            try {
                awaitCondition {
                    viewModel.uiState.value.spamStats
                        ?.activeRulesCount == 2
                }
                assertEquals(
                    2,
                    viewModel.uiState.value.spamStats
                        ?.activeRulesCount,
                )

                viewModel.toggleRuleSelection("r-sender-1")
                viewModel.toggleRuleSelection("r-kw-1")
                viewModel.pauseSelectedRules()
                awaitCondition {
                    !viewModel.uiState.value.isRuleSelectionMode &&
                        viewModel.uiState.value.spamStats
                            ?.activeRulesCount == 0
                }

                assertEquals(
                    0,
                    viewModel.uiState.value.spamStats
                        ?.activeRulesCount,
                )
                assertFalse(viewModel.uiState.value.isRuleSelectionMode)
                assertEquals(listOf("+15551110001"), systemProvider.unblockedNumbers)

                repository.addTrustedSender("+15551110001")
                assertTrue(repository.getTrustedSenders().isNotEmpty())

                viewModel.toggleRuleSelection("r-sender-1")
                viewModel.toggleRuleSelection("r-sender-2")
                viewModel.resumeSelectedRules()
                awaitCondition {
                    !viewModel.uiState.value.isRuleSelectionMode &&
                        viewModel.uiState.value.spamStats
                            ?.activeRulesCount == 2
                }

                assertEquals(
                    2,
                    viewModel.uiState.value.spamStats
                        ?.activeRulesCount,
                )
                assertTrue(repository.getTrustedSenders().isEmpty())
                assertEquals(listOf("+15551110001", "+15552220002"), systemProvider.blockedNumbers)
            } finally {
                cleanupViewModel(viewModel)
            }
        }

    @Test
    fun bulkDeleteConfirmationAndUndo_deletesAtomicallyAndRestoresExactEnabledStateAndSync() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            repository.setSystemBlocklistSyncEnabled(true)
            seedSampleRules()
            val viewModel = createViewModel(dispatcher)
            try {
                advanceUntilIdle()
                viewModel.toggleRuleSelection("r-sender-1")
                viewModel.toggleRuleSelection("r-sender-2")
                viewModel.requestDeleteSelectedRules()
                val overlay = viewModel.uiState.value.activeOverlay as? BlockingOverlayState.ConfirmBulkDeleteRules
                assertNotNull(overlay)
                assertEquals(setOf("r-sender-1", "r-sender-2"), overlay?.ruleIds?.toSet())

                viewModel.confirmBulkDeleteRules()
                advanceUntilIdle()

                assertEquals(1, database.blockRuleDao().getAllRules().size)
                assertEquals(listOf("+15551110001"), systemProvider.unblockedNumbers)
                assertNotNull(viewModel.uiState.value.activeBulkDeleteRulesUndo)

                repository.addTrustedSender("+15551110001")
                viewModel.undoLastBulkDeleteRules()
                advanceUntilIdle()

                val restored = database.blockRuleDao().getAllRules().associateBy { it.ruleId }
                assertEquals(3, restored.size)
                assertTrue(restored.getValue("r-sender-1").isEnabled)
                assertFalse(restored.getValue("r-sender-2").isEnabled)
                assertTrue(repository.getTrustedSenders().isEmpty())
                assertEquals(listOf("+15551110001"), systemProvider.blockedNumbers)
                assertNull(viewModel.uiState.value.activeBulkDeleteRulesUndo)
            } finally {
                cleanupViewModel(viewModel)
            }
        }

    private suspend fun seedSampleRules() {
        database.blockRuleDao().upsertRules(
            listOf(
                BlockRuleEntity(
                    ruleId = "r-sender-1",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "+15551110001",
                    normalizedPattern = "+15551110001",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                    isEnabled = true,
                ),
                BlockRuleEntity(
                    ruleId = "r-sender-2",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "+15552220002",
                    normalizedPattern = "+15552220002",
                    createdAtEpochMillis = 1_001L,
                    updatedAtEpochMillis = 1_001L,
                    isEnabled = false,
                ),
                BlockRuleEntity(
                    ruleId = "r-kw-1",
                    ruleType = BlockRuleType.KEYWORD.name,
                    pattern = "instant loan",
                    normalizedPattern = "instant loan",
                    createdAtEpochMillis = 1_002L,
                    updatedAtEpochMillis = 1_002L,
                    isEnabled = true,
                ),
            ),
        )
    }

    private fun createViewModel(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        ruleSearchDebounceMillis: Long = 0L,
    ): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = mockk(relaxed = true),
            ioDispatcher = dispatcher,
            computeDispatcher = dispatcher,
            quarantineSearchDebounceMillis = 0L,
            ruleSearchDebounceMillis = ruleSearchDebounceMillis,
        )

    private fun TestScope.awaitCondition(
        timeoutMillis: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        advanceUntilIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
            advanceUntilIdle()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue("Condition was not satisfied within ${timeoutMillis}ms", condition())
    }

    private fun cleanupViewModel(viewModel: BlockingViewModel) {
        viewModel.viewModelScope.cancel()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        Dispatchers.resetMain()
    }

    private fun sampleRule(
        id: String,
        kind: BlockingRuleKind,
        pattern: String,
    ): BlockRuleItem =
        BlockRuleItem(
            ruleId = id,
            type = kind.legacyType,
            pattern = pattern,
            createdAtEpochMillis = 1_000L,
            kind = kind,
            isEnabled = true,
        )

    private class RecordingSystemBlockedNumbersProvider : SystemBlockedNumbersProvider {
        val blockedNumbers = mutableListOf<String>()
        val unblockedNumbers = mutableListOf<String>()

        override fun isAvailable(): Boolean = true

        override fun unavailableReason(): SystemBlocklistUnavailableReason? = null

        override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult =
            SystemBlocklistReadResult.Success(emptyList<SystemBlockedNumberEntry>())

        override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
            blockedNumbers.add(number)
            return SystemBlocklistWriteResult.Applied
        }

        override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult {
            unblockedNumbers.add(number)
            return SystemBlocklistWriteResult.Applied
        }
    }
}
