package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BlockRulePauseAndEditTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: BlockingRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val blockRuleDao = database.blockRuleDao()
        repository =
            BlockingRepository(
                blockRuleDao = blockRuleDao,
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                appMetadataDao = database.appMetadataDao(),
                database = database,
            )
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `setRuleEnabled pauses and resumes rule and invalidates QuarantinedRuleMatchCache`() =
        runTest(testDispatcher) {
            val created = repository.addRule(BlockingRuleKind.SENDER, "+18005550199", nowEpochMillis = 1_000L)
            assertTrue(created.isEnabled)

            val cache = QuarantinedRuleMatchCache()
            val matcher = BlockRuleMatcher(database.blockRuleDao())
            val candidate =
                QuarantineCandidateMessageProjection(
                    smsId = "sms:1",
                    senderAddress = "+18005550199",
                    previewBody = "Promo alert",
                    timestampEpochMillis = 2_000L,
                    category = SmsCategory.PROMOTIONS.name,
                )

            val initialRules = database.blockRuleDao().getAllRules()
            assertEquals(1, cache.evaluateCandidates(listOf(candidate), initialRules, matcher).size)

            // Pause rule
            assertTrue(repository.setRuleEnabled(created.ruleId, enabled = false, nowEpochMillis = 3_000L))
            val pausedRules = database.blockRuleDao().getAllRules()
            assertFalse(pausedRules.single().isEnabled)
            assertEquals(0, cache.evaluateCandidates(listOf(candidate), pausedRules, matcher).size)

            // Resume rule
            assertTrue(repository.setRuleEnabled(created.ruleId, enabled = true, nowEpochMillis = 4_000L))
            val resumedRules = database.blockRuleDao().getAllRules()
            assertTrue(resumedRules.single().isEnabled)
            assertEquals(1, cache.evaluateCandidates(listOf(candidate), resumedRules, matcher).size)
        }

    @Test
    fun `updateRule edits kind and pattern in place while preserving ruleId createdAt and isEnabled`() =
        runTest(testDispatcher) {
            val created = repository.addRule(BlockingRuleKind.SENDER, "+18005550199", nowEpochMillis = 1_000L)
            repository.setRuleEnabled(created.ruleId, enabled = false, nowEpochMillis = 1_500L)

            val updated =
                repository.updateRule(
                    ruleId = created.ruleId,
                    kind = BlockingRuleKind.KEYWORD,
                    rawPattern = "flash sale",
                    nowEpochMillis = 2_500L,
                )

            assertEquals(created.ruleId, updated.ruleId)
            assertEquals(BlockingRuleKind.KEYWORD, updated.kind)
            assertEquals("flash sale", updated.pattern)
            assertEquals(1_000L, updated.createdAtEpochMillis)
            assertFalse(updated.isEnabled)

            val stored = database.blockRuleDao().getRuleById(created.ruleId)
            assertEquals("KEYWORD", stored?.ruleType)
            assertEquals("flash sale", stored?.pattern)
            assertFalse(stored?.isEnabled ?: true)
        }

    @Test
    fun `updateRule rejects duplicate rule_type and normalized_pattern without SQLiteConstraintException`() =
        runTest(testDispatcher) {
            val first = repository.addRule(BlockingRuleKind.SENDER, "+18005550111", nowEpochMillis = 1_000L)
            val second = repository.addRule(BlockingRuleKind.SENDER, "+18005550222", nowEpochMillis = 2_000L)

            try {
                repository.updateRule(
                    ruleId = second.ruleId,
                    kind = BlockingRuleKind.SENDER,
                    rawPattern = "+1 800-555-0111",
                    nowEpochMillis = 3_000L,
                )
                fail("Expected DuplicateBlockRuleException")
            } catch (_: DuplicateBlockRuleException) {
                // Expected clean validation exception
            }

            // Both original rules must remain untouched
            val all = repository.getAllRulesSnapshot()
            assertEquals(2, all.size)
            assertEquals("+18005550111", all.first { it.ruleId == first.ruleId }.pattern)
            assertEquals("+18005550222", all.first { it.ruleId == second.ruleId }.pattern)
        }

    @Test
    fun `BlockingViewModel supports toggleRuleEnabled, edit dialog, and duplicate edit error`() =
        runTest(testDispatcher) {
            val first = repository.addRule(BlockingRuleKind.SENDER, "+18005550111", nowEpochMillis = 1_000L)
            val second = repository.addRule(BlockingRuleKind.KEYWORD, "casino", nowEpochMillis = 2_000L)

            val viewModel =
                BlockingViewModel(
                    repository = repository,
                    report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            // Toggle pause
            viewModel.toggleRuleEnabled(first.ruleId, enabled = false)
            advanceUntilIdle()
            assertEquals("Block rule paused.", viewModel.uiState.value.statusBannerMessage)
            assertFalse(viewModel.uiState.value.statusBannerIsError)
            assertFalse(database.blockRuleDao().getRuleById(first.ruleId)?.isEnabled ?: true)
            val stats =
                computeSpamProtectionStats(
                    rules = repository.getAllRulesSnapshot(),
                    quarantinedMessages = emptyList(),
                )
            assertEquals(1, stats.activeRulesCount)

            // Open edit dialog for second rule
            viewModel.openEditRuleDialog(second)
            advanceUntilIdle()
            val editOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
            assertTrue(editOverlay.isEditing)
            assertEquals(second.ruleId, editOverlay.editingRuleId)
            assertEquals(BlockingRuleKind.KEYWORD, editOverlay.draftRuleKind)
            assertEquals("casino", editOverlay.draftPattern)

            // Attempt duplicate edit matching first rule
            viewModel.onDraftRuleKindSelected(BlockingRuleKind.SENDER)
            viewModel.onDraftPatternChanged("+18005550111")
            viewModel.saveDraftRule()
            advanceUntilIdle()
            val errorOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
            assertEquals(
                "A block rule with this type and pattern already exists.",
                errorOverlay.draftError,
            )

            // Valid in-place edit succeeds and closes overlay
            viewModel.onDraftRuleKindSelected(BlockingRuleKind.KEYWORD)
            viewModel.onDraftPatternChanged("jackpot")
            viewModel.saveDraftRule()
            advanceUntilIdle()
            assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)
            assertEquals("Rule updated on this device.", viewModel.uiState.value.statusBannerMessage)
            assertEquals("jackpot", database.blockRuleDao().getRuleById(second.ruleId)?.pattern)
        }

    @Test
    fun `addRule reactivates paused duplicate while preserving ruleId and createdAtEpochMillis`() =
        runTest(testDispatcher) {
            val created = repository.addRule(BlockingRuleKind.SENDER, "+18005550199", nowEpochMillis = 1_000L)
            assertTrue(repository.setRuleEnabled(created.ruleId, enabled = false, nowEpochMillis = 2_000L))
            assertFalse(database.blockRuleDao().getRuleById(created.ruleId)?.isEnabled ?: true)

            val reAdded = repository.addRule(BlockingRuleKind.SENDER, "+1 800-555-0199", nowEpochMillis = 3_500L)

            assertEquals(created.ruleId, reAdded.ruleId)
            assertEquals(1_000L, reAdded.createdAtEpochMillis)
            assertTrue(reAdded.isEnabled)

            val stored = database.blockRuleDao().getRuleById(created.ruleId)
            assertEquals(created.ruleId, stored?.ruleId)
            assertEquals(1_000L, stored?.createdAtEpochMillis)
            assertEquals(3_500L, stored?.updatedAtEpochMillis)
            assertTrue(stored?.isEnabled ?: false)
        }
}
