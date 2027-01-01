package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
class WaveS2BlockingFixesTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private class InMemoryBlockRuleDao(
        private val failUpsert: Boolean = false,
    ) : BlockRuleDao {
        private val rulesFlow = MutableStateFlow<List<BlockRuleEntity>>(emptyList())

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
            if (failUpsert) throw IllegalStateException("Simulated rule write error")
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

    private class FakeAppMetadataDao : AppMetadataDao {
        private val store = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = store.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = store.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            store.value = store.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            store.value = store.value - key
        }
    }

    private class ThrowingTrustedSenderDao(
        var throwOnUpsert: Boolean = false,
        var throwOnDelete: Boolean = false,
        initial: List<TrustedSenderEntity> = emptyList(),
    ) : TrustedSenderDao {
        private val items = MutableStateFlow(initial)

        override fun observeAll(): Flow<List<TrustedSenderEntity>> = items

        override suspend fun getAll(): List<TrustedSenderEntity> = items.value

        override suspend fun existsByNormalizedAddress(normalizedAddress: String): Boolean =
            items.value.any { it.normalizedAddress == normalizedAddress }

        override suspend fun upsert(entity: TrustedSenderEntity) {
            if (throwOnUpsert) throw IllegalStateException("Simulated DB write failure")
            items.value = items.value.filterNot { it.trustedId == entity.trustedId } + entity
        }

        override suspend fun upsertAll(entities: List<TrustedSenderEntity>) {
            entities.forEach { upsert(it) }
        }

        override suspend fun deleteById(trustedId: String): Int {
            if (throwOnDelete) throw IllegalStateException("Simulated DB delete failure")
            val before = items.value.size
            items.value = items.value.filterNot { it.trustedId == trustedId }
            return before - items.value.size
        }

        override suspend fun deleteByIdsChunk(trustedIds: List<String>): Int {
            if (throwOnDelete) throw IllegalStateException("Simulated DB delete failure")
            val ids = trustedIds.toSet()
            val before = items.value.size
            items.value = items.value.filterNot { it.trustedId in ids }
            return before - items.value.size
        }

        override suspend fun deleteAll(): Int {
            if (throwOnDelete) throw IllegalStateException("Simulated DB delete failure")
            val before = items.value.size
            items.value = emptyList()
            return before
        }
    }

    private fun fakePassbookDao(
        shouldFail: AtomicBoolean,
        queryCount: AtomicInteger,
        candidates: List<QuarantineCandidateMessageProjection>,
    ): PassbookDao =
        Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observeRecentQuarantineCandidates" -> {
                    val call = queryCount.incrementAndGet()
                    flow<List<QuarantineCandidateMessageProjection>> {
                        if (call == 1) {
                            throw IllegalStateException("Initial stream unavailable")
                        }
                        if (shouldFail.get()) {
                            throw IllegalStateException("Simulated preview DB failure")
                        }
                        emit(candidates)
                    }
                }

                else -> throw UnsupportedOperationException("Unexpected PassbookDao call: ${method.name}")
            }
        } as PassbookDao

    @Test
    fun previewQueryFailure_emitsErrorStateAndRetryRecovers() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val shouldFail = AtomicBoolean(true)
            val queryCount = AtomicInteger(0)
            val candidates =
                listOf(
                    QuarantineCandidateMessageProjection(
                        smsId = "m1",
                        senderAddress = "VM-LOANAD-P",
                        previewBody = "Instant loan offer today",
                        timestampEpochMillis = 1_740_000_005_000L,
                        category = SmsCategory.SPAM.name,
                    ),
                )
            val ruleDao = InMemoryBlockRuleDao()
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = fakePassbookDao(shouldFail, queryCount, candidates),
                    singleMessageOverrideDao = null,
                    blockRuleMatcher = BlockRuleMatcher(ruleDao),
                    scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
                )
            val viewModel =
                BlockingViewModel(
                    repository = repository,
                    report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = dispatcher,
                )
            try {
                advanceUntilIdle()
                viewModel.openAddRuleOverlay(BlockingRuleKind.KEYWORD)
                viewModel.onDraftPatternChanged("loan")
                advanceTimeBy(BlockingViewModel.DEFAULT_PREVIEW_DEBOUNCE_MILLIS)
                advanceUntilIdle()

                val errorPreview = (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).previewState
                assertTrue("Expected Error state, got $errorPreview", errorPreview is DraftRulePreviewState.Error)
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_preview_error),
                    (errorPreview as DraftRulePreviewState.Error).messageRes,
                )

                shouldFail.set(false)
                viewModel.retryDraftRulePreview()
                advanceUntilIdle()

                val recovered = (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).previewState
                assertTrue("Expected Matches state after retry, got $recovered", recovered is DraftRulePreviewState.Matches)
                assertEquals(1, (recovered as DraftRulePreviewState.Matches).totalMatchCount)
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun draftRulePreviewEvaluator_detectsLegitimateMatchBeyondTop3SpamSamples() {
        val matcher = BlockRuleMatcher(InMemoryBlockRuleDao())
        val messages =
            listOf(
                QuarantineCandidateMessageProjection(
                    smsId = "spam-1",
                    senderAddress = "VM-SPAM1-P",
                    previewBody = "Urgent alert offer 1",
                    timestampEpochMillis = 1_740_000_005_000L,
                    category = SmsCategory.SPAM.name,
                ),
                QuarantineCandidateMessageProjection(
                    smsId = "spam-2",
                    senderAddress = "VM-SPAM2-P",
                    previewBody = "Urgent alert offer 2",
                    timestampEpochMillis = 1_740_000_004_000L,
                    category = SmsCategory.SPAM.name,
                ),
                QuarantineCandidateMessageProjection(
                    smsId = "spam-3",
                    senderAddress = "VM-SPAM3-P",
                    previewBody = "Urgent alert offer 3",
                    timestampEpochMillis = 1_740_000_003_000L,
                    category = SmsCategory.SPAM.name,
                ),
                QuarantineCandidateMessageProjection(
                    smsId = "bank-4",
                    senderAddress = "HDFCBK",
                    previewBody = "Urgent alert: INR 5000 debited from your account",
                    timestampEpochMillis = 1_740_000_002_000L,
                    category = SmsCategory.TRANSACTIONS.name,
                ),
            )

        val result =
            DraftRulePreviewEvaluator.evaluate(
                kind = BlockingRuleKind.KEYWORD,
                rawPattern = "urgent alert",
                messages = messages,
                matcher = matcher,
            ) as DraftRulePreviewState.Matches

        assertEquals(4, result.totalMatchCount)
        assertEquals(3, result.sampleMessages.size)
        assertTrue(result.sampleMessages.all { !it.isLikelyLegitimate })
        assertEquals(1, result.legitimateMatchCount)
        assertTrue(result.hasLegitimateMatches)

        composeRule.setContent {
            MySmsTheme {
                DraftRulePreviewSection(previewState = result)
            }
        }
        composeRule.onNodeWithTag("add_block_rule_preview_warning").assertIsDisplayed()
        composeRule.onNode(hasText("+1 more matching message")).assertIsDisplayed()
    }

    private fun createThrowingTrustedSenderViewModel(dispatcher: kotlinx.coroutines.CoroutineDispatcher): BlockingViewModel {
        val existingEntity =
            TrustedSenderEntity(
                trustedId = "t1",
                displayAddress = "HDFCBK",
                normalizedAddress = "HDFCBK",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            )
        val trustedDao =
            ThrowingTrustedSenderDao(
                throwOnUpsert = true,
                throwOnDelete = true,
                initial = listOf(existingEntity),
            )
        val ruleDao = InMemoryBlockRuleDao()
        val repository =
            BlockingRepository(
                blockRuleDao = ruleDao,
                passbookDao = null,
                singleMessageOverrideDao = null,
                blockRuleMatcher = BlockRuleMatcher(ruleDao),
                appMetadataDao = FakeAppMetadataDao(),
                scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
                trustedSenderDao = trustedDao,
            )
        return BlockingViewModel(
            repository = repository,
            report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = dispatcher,
        )
    }

    @Test
    fun trustedSenderStorageErrors_areSurfacedDistinctlyOnAddAndRemove() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val viewModel = createThrowingTrustedSenderViewModel(dispatcher)
            try {
                advanceUntilIdle()

                viewModel.updateTrustedSenderInput("ICICIB")
                viewModel.addTrustedSender()
                advanceUntilIdle()

                assertNotEquals(
                    BlockingTextResource.Plain(R.string.blocking_error_trusted_sender_duplicate),
                    viewModel.uiState.value.trustedSenderInputErrorRes,
                )
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_error_trusted_sender_save),
                    viewModel.uiState.value.trustedSenderInputErrorRes,
                )
                assertTrue(viewModel.uiState.value.statusBannerIsError)
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_error_trusted_sender_save),
                    viewModel.uiState.value.statusBannerRes,
                )

                viewModel.dismissStatusBanner()
                viewModel.removeTrustedSender("HDFCBK")
                advanceUntilIdle()

                assertTrue(viewModel.uiState.value.statusBannerIsError)
                assertEquals(
                    BlockingTextResource.Plain(R.string.blocking_error_trusted_sender_remove),
                    viewModel.uiState.value.statusBannerRes,
                )
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun addBlockRuleOverlay_rendersNonNumericSaveErrorWithPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.AddRule(
                                    draftRuleKind = BlockingRuleKind.NON_NUMERIC,
                                    draftError = "Could not save rule. Please try again.",
                                    draftErrorRes = BlockingTextResource.Plain(R.string.blocking_error_save_rule),
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("add_block_rule_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Could not save rule. Please try again.")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun draftRulePreviewSection_exposesErrorRetryHeadingAndPoliteLoadingSemantics() {
        var retryClicks = 0
        composeRule.setContent {
            MySmsTheme {
                DraftRulePreviewSection(
                    previewState = DraftRulePreviewState.Error(),
                    onRetryPreview = { retryClicks++ },
                )
            }
        }

        composeRule
            .onNodeWithText("Live match preview")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("add_block_rule_preview_error")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("add_block_rule_preview_retry")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, retryClicks)
    }

    @Test
    fun draftRulePreviewSection_loadingHasPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                DraftRulePreviewSection(previewState = DraftRulePreviewState.Loading)
            }
        }

        composeRule
            .onNodeWithTag("add_block_rule_preview_loading")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun spamProtectionStatsAndTopBar_exposeHeadingAndReflowAt200PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    BlockingScreen(
                        state =
                            BlockingUiState(
                                contentState = BlockingContentState.Empty,
                                spamStats =
                                    SpamProtectionStats(
                                        totalQuarantinedCount = 12,
                                        ruleBlockedCount = 7,
                                        spamDetectedCount = 5,
                                        activeRulesCount = 4,
                                    ),
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Spam & Blocked").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule
            .onNodeWithText("Protection summary")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag("blocking_spam_stats_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_stat_rule_blocked").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_stat_spam_caught").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_stat_active_rules").performScrollTo().assertIsDisplayed()
    }
}
