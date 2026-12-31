package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1297StarterSpamPacksTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: BlockingRepository
    private val createdViewModels = mutableListOf<BlockingViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao()),
                appMetadataDao = database.appMetadataDao(),
                trustedSenderDao = database.trustedSenderDao(),
                database = database,
            )
    }

    @After
    fun tearDown() {
        createdViewModels.forEach { it.viewModelScope.cancel() }
        createdViewModels.clear()
        database.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
            previewDebounceMillis = 0L,
            ruleSearchDebounceMillis = 0L,
        ).also { createdViewModels.add(it) }

    @Test
    fun allStarterPacks_validateCleanlyWithSupportedKindsAndZeroInvalidOrDuplicates() {
        assertEquals(4, StarterSpamPacks.allPacks.size)
        val supportedKinds =
            setOf(
                BlockingRuleKind.KEYWORD,
                BlockingRuleKind.HEADER,
                BlockingRuleKind.PREFIX,
                BlockingRuleKind.REGEX,
            )
        val observedKinds = mutableSetOf<BlockingRuleKind>()
        for (pack in StarterSpamPacks.allPacks) {
            assertTrue("Pack ${pack.id} must have rules", pack.rules.isNotEmpty())
            val parsed = StarterSpamPacks.toParsedBlocklistImport(pack)
            assertEquals("Pack ${pack.id} invalid count", 0, parsed.skippedInvalidCount)
            assertEquals("Pack ${pack.id} in-pack duplicate count", 0, parsed.inFileDuplicateCount)
            assertEquals("Pack ${pack.id} rule count", pack.rules.size, parsed.rules.size)
            assertTrue(parsed.trustedSenders.isEmpty())
            for (rule in pack.rules) {
                assertTrue("Rule kind ${rule.kind} must be supported", rule.kind in supportedKinds)
                observedKinds.add(rule.kind)
                if (rule.kind.isExtended) {
                    val result = ExtendedBlockRuleMatcher.validateAndNormalize(rule.kind, rule.pattern)
                    assertTrue("Extended rule ${rule.pattern} must be valid", result is ExtendedRuleValidationResult.Valid)
                }
            }
        }
        assertEquals(supportedKinds, observedKinds)
    }

    @Test
    fun starterPackRules_matchExpectedSpamAndHonorTrustedSenders() =
        runTest(testDispatcher) {
            for (pack in StarterSpamPacks.allPacks) {
                repository.applyBlocklistImport(
                    parsed = StarterSpamPacks.toParsedBlocklistImport(pack),
                    mode = BlocklistImportMode.MERGE,
                )
            }
            repository.addTrustedSender("HDFCBK")
            val matcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao())
            val snapshot = matcher.loadCompiledSnapshot()

            assertTrue(matcher.isBlocked(snapshot, "VK-SPAM", "Your instant loan of 50000 is ready"))
            assertTrue(matcher.isBlocked(snapshot, "AD-LOAN", "Hello customer"))
            assertTrue(matcher.isBlocked(snapshot, "JM-CASINO", "Claim your casino bonus now"))
            assertTrue(matcher.isBlocked(snapshot, "1409988776", "Special offer for you"))
            assertTrue(matcher.isBlocked(snapshot, "TX-SHOP", "Flat 50% off today only"))
            assertTrue(matcher.isBlocked(snapshot, "VM-VOTE", "Join the election rally tomorrow"))
            assertFalse(matcher.isBlocked(snapshot, "HDFCBK", "Your instant loan statement is ready"))
        }

    @Test
    fun applyStarterPack_mergesTransactionallyAndDeduplicatesOnReapply() =
        runTest(testDispatcher) {
            val pack = StarterSpamPacks.findById(StarterSpamPackId.LOAN_OFFERS)
            val parsed = StarterSpamPacks.toParsedBlocklistImport(pack)

            val first = repository.applyBlocklistImport(parsed, BlocklistImportMode.MERGE)
            assertEquals(pack.ruleCount, first.appliedRulesCount)
            assertEquals(0, first.duplicateCount)
            assertEquals(pack.ruleCount, first.insertedRuleIds.size)
            assertEquals(pack.ruleCount, database.blockRuleDao().getAllRules().size)

            val second = repository.applyBlocklistImport(parsed, BlocklistImportMode.MERGE)
            assertEquals(0, second.appliedRulesCount)
            assertEquals(pack.ruleCount, second.duplicateCount)
            assertTrue(second.insertedRuleIds.isEmpty())
            assertEquals(pack.ruleCount, database.blockRuleDao().getAllRules().size)
        }

    @Test
    fun viewModelApplyAndUndo_removesOnlyNewlyInsertedRulesAndPreservesPriorRules() =
        runTest(testDispatcher) {
            val customRule = repository.addRule(BlockingRuleKind.SENDER, "+15550001111")
            val preExistingOverlap = repository.addRule(BlockingRuleKind.KEYWORD, "instant loan")
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.applyStarterSpamPack(StarterSpamPackId.LOAN_OFFERS)
            advanceUntilIdle()

            val pack = StarterSpamPacks.findById(StarterSpamPackId.LOAN_OFFERS)
            val expectedAdded = pack.ruleCount - 1
            val afterApplyState = viewModel.uiState.value
            val summary = afterApplyState.statusBannerRes as? BlockingTextResource.StarterPackAppliedSummary
            assertNotNull(summary)
            assertEquals(StarterSpamPackId.LOAN_OFFERS, summary?.packId)
            assertEquals(expectedAdded, summary?.addedRulesCount)
            assertEquals(1, summary?.duplicateCount)
            assertEquals(expectedAdded, afterApplyState.activeStarterPackUndo?.count)
            assertEquals(2 + expectedAdded, database.blockRuleDao().getAllRules().size)

            viewModel.undoLastStarterPackApply()
            advanceUntilIdle()

            val remainingIds =
                database
                    .blockRuleDao()
                    .getAllRules()
                    .map { it.ruleId }
                    .toSet()
            assertEquals(setOf(customRule.ruleId, preExistingOverlap.ruleId), remainingIds)
            assertNull(viewModel.uiState.value.activeStarterPackUndo)
            val undoneRes = viewModel.uiState.value.statusBannerRes as? BlockingTextResource.StarterPackUndone
            assertEquals(expectedAdded, undoneRes?.removedRulesCount)
        }

    @Test
    fun viewModelReapplySamePack_reportsSkippedDuplicatesAndShowsNoUndo() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.applyStarterSpamPack(StarterSpamPackId.GAMBLING_BETTING)
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.activeStarterPackUndo)

            viewModel.applyStarterSpamPack(StarterSpamPackId.GAMBLING_BETTING)
            advanceUntilIdle()

            val pack = StarterSpamPacks.findById(StarterSpamPackId.GAMBLING_BETTING)
            val summary = viewModel.uiState.value.statusBannerRes as? BlockingTextResource.StarterPackAppliedSummary
            assertEquals(0, summary?.addedRulesCount)
            assertEquals(pack.ruleCount, summary?.duplicateCount)
            assertNull(viewModel.uiState.value.activeStarterPackUndo)
            assertEquals(pack.ruleCount, database.blockRuleDao().getAllRules().size)
        }
}
