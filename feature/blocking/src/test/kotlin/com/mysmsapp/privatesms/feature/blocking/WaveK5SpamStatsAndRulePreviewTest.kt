package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveK5SpamStatsAndRulePreviewTest {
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

    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun sampleCandidateMessages(): List<QuarantineCandidateMessageProjection> =
        listOf(
            QuarantineCandidateMessageProjection(
                smsId = "m1",
                senderAddress = "+919876543210",
                previewBody = "Your OTP for HDFC Bank login is 482910. Do not share.",
                timestampEpochMillis = 1_740_000_005_000L,
                category = SmsCategory.TRANSACTIONS.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "m2",
                senderAddress = "VM-LOANAD-P",
                previewBody = "Instant loan pre-approved! Click here to claim.",
                timestampEpochMillis = 1_740_000_004_000L,
                category = SmsCategory.SPAM.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "m3",
                senderAddress = "+18005550199",
                previewBody = "Instant loan offer expires tonight",
                timestampEpochMillis = 1_740_000_003_000L,
                category = SmsCategory.PROMOTIONS.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "m4",
                senderAddress = "1409876543",
                previewBody = "Telemarketing promo for credit cards",
                timestampEpochMillis = 1_740_000_002_000L,
                category = SmsCategory.PROMOTIONS.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "m5",
                senderAddress = "+447700900123",
                previewBody = "International parcel waiting for customs fee",
                timestampEpochMillis = 1_740_000_001_000L,
                category = SmsCategory.PERSONAL.name,
            ),
        )

    @Test
    fun computeSpamProtectionStats_aggregatesCountsAndRuleHits() {
        val rules =
            listOf(
                BlockRuleItem("r1", BlockRuleType.KEYWORD, "loan", 1L),
                BlockRuleItem("r2", BlockRuleType.SENDER, "+919999000111", 2L),
                BlockRuleItem("r3", BlockRuleType.PREFIX, "140", 3L),
            )
        val quarantined =
            listOf(
                QuarantinedMessageItem(
                    smsId = "s1",
                    senderAddress = "VM-LOANAD-P",
                    body = "Instant loan",
                    timestampEpochMillis = 10L,
                    reason = QuarantineReason.BlockedRule("r1", BlockRuleType.KEYWORD, "loan"),
                ),
                QuarantinedMessageItem(
                    smsId = "s2",
                    senderAddress = "VM-CASHGO-P",
                    body = "Quick loan today",
                    timestampEpochMillis = 20L,
                    reason = QuarantineReason.BlockedRule("r1", BlockRuleType.KEYWORD, "loan"),
                ),
                QuarantinedMessageItem(
                    smsId = "s3",
                    senderAddress = "+919999000111",
                    body = "Call me back",
                    timestampEpochMillis = 30L,
                    reason = QuarantineReason.BlockedRule("r2", BlockRuleType.SENDER, "+919999000111"),
                ),
                QuarantinedMessageItem(
                    smsId = "s4",
                    senderAddress = "AX-SPAMMY-P",
                    body = "Win lottery",
                    timestampEpochMillis = 40L,
                    reason = QuarantineReason.Spam,
                ),
                QuarantinedMessageItem(
                    smsId = "s5",
                    senderAddress = "+919800000001",
                    body = "Hi there",
                    timestampEpochMillis = 50L,
                    reason = QuarantineReason.UnknownSender,
                ),
            )

        val stats = computeSpamProtectionStats(rules, quarantined)

        assertEquals(5, stats.totalQuarantinedCount)
        assertEquals(3, stats.ruleBlockedCount)
        assertEquals(1, stats.spamDetectedCount)
        assertEquals(3, stats.activeRulesCount)
        assertEquals(2, stats.ruleHitCounts["r1"])
        assertEquals(1, stats.ruleHitCounts["r2"])
        assertEquals(null, stats.ruleHitCounts["r3"])
    }

    @Test
    fun draftRulePreviewEvaluator_matchesKeywordNumberPatternWildcardAndExtendedKinds() {
        val matcher = BlockRuleMatcher(database.blockRuleDao())
        val messages = sampleCandidateMessages()

        // Keyword rule: case-insensitive match + invalid short keyword + empty idle
        assertEquals(
            DraftRulePreviewState.Idle,
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.KEYWORD, "   ", messages, matcher),
        )
        assertTrue(
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.KEYWORD, "a", messages, matcher) is
                DraftRulePreviewState.InvalidPattern,
        )
        val keywordMatches =
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.KEYWORD, "INSTANT LOAN", messages, matcher)
                as DraftRulePreviewState.Matches
        assertEquals(2, keywordMatches.totalMatchCount)
        assertEquals(listOf("m2", "m3"), keywordMatches.sampleMessages.map { it.smsId })

        // Sender (number) rule: normalizes spacing/dashes
        val senderMatches =
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.SENDER, "+91 98765-43210", messages, matcher)
                as DraftRulePreviewState.Matches
        assertEquals(1, senderMatches.totalMatchCount)
        assertEquals("m1", senderMatches.sampleMessages.single().smsId)
        assertTrue(senderMatches.hasLegitimateMatches)

        // Header pattern rule
        val headerMatches =
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.HEADER, "VM-LOANAD-P", messages, matcher)
                as DraftRulePreviewState.Matches
        assertEquals(1, headerMatches.totalMatchCount)
        assertEquals("m2", headerMatches.sampleMessages.single().smsId)
        assertFalse(headerMatches.hasLegitimateMatches)

        // Prefix pattern rule
        val prefixMatches =
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.PREFIX, "140", messages, matcher)
                as DraftRulePreviewState.Matches
        assertEquals(1, prefixMatches.totalMatchCount)
        assertEquals("m4", prefixMatches.sampleMessages.single().smsId)

        // Wildcard rule + invalid wildcard without * or ?
        assertTrue(
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.WILDCARD, "+1800", messages, matcher) is
                DraftRulePreviewState.InvalidPattern,
        )
        val wildcardMatches =
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.WILDCARD, "+1800*", messages, matcher)
                as DraftRulePreviewState.Matches
        assertEquals(1, wildcardMatches.totalMatchCount)
        assertEquals("m3", wildcardMatches.sampleMessages.single().smsId)

        // Non-numeric rule matches alphanumeric sender without requiring input
        val nonNumericMatches =
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.NON_NUMERIC, "", messages, matcher)
                as DraftRulePreviewState.Matches
        assertEquals(1, nonNumericMatches.totalMatchCount)
        assertEquals("m2", nonNumericMatches.sampleMessages.single().smsId)

        // International prefix rule + invalid input
        assertTrue(
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.INTERNATIONAL_PREFIX, "abc", messages, matcher) is
                DraftRulePreviewState.InvalidPattern,
        )
        val intlMatches =
            DraftRulePreviewEvaluator.evaluate(BlockingRuleKind.INTERNATIONAL_PREFIX, "+44", messages, matcher)
                as DraftRulePreviewState.Matches
        assertEquals(1, intlMatches.totalMatchCount)
        assertEquals("m5", intlMatches.sampleMessages.single().smsId)
    }

    @Test
    fun draftRulePreviewEvaluator_excludesTrustedSendersAndCapsSamples() {
        val matcher = BlockRuleMatcher(database.blockRuleDao())
        val messages =
            (1..5).map { idx ->
                QuarantineCandidateMessageProjection(
                    smsId = "msg-$idx",
                    senderAddress = if (idx == 1) "+919876543210" else "+91990000000$idx",
                    previewBody = "Flash deal #$idx",
                    timestampEpochMillis = 1_740_000_000_000L + idx * 1_000L,
                    category = SmsCategory.PROMOTIONS.name,
                )
            }

        val preview =
            DraftRulePreviewEvaluator.evaluate(
                kind = BlockingRuleKind.KEYWORD,
                rawPattern = "flash deal",
                messages = messages,
                matcher = matcher,
                trustedSenders = listOf("+919876543210"),
            ) as DraftRulePreviewState.Matches

        assertEquals(4, preview.totalMatchCount)
        assertEquals(3, preview.sampleMessages.size)
        assertEquals(listOf("msg-5", "msg-4", "msg-3"), preview.sampleMessages.map { it.smsId })
        assertTrue(preview.sampleMessages.none { it.smsId == "msg-1" })
    }

    private suspend fun seedViewModelFixture() {
        val now = 1_740_000_000_000L
        database.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = "rule-loan",
                ruleType = BlockRuleType.KEYWORD.name,
                pattern = "instant loan",
                normalizedPattern = "instant loan",
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms-loan-1",
                    senderAddress = "VM-LOANAD-P",
                    previewBody = "Get an instant loan in 2 mins",
                    timestampEpochMillis = now + 3_000L,
                    simSlot = 0,
                    category = SmsCategory.PROMOTIONS.name,
                    createdAt = now,
                    updatedAt = now,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms-spam-1",
                    senderAddress = "AX-LOTTRY-P",
                    previewBody = "You won a prize!",
                    timestampEpochMillis = now + 2_000L,
                    simSlot = 0,
                    category = SmsCategory.SPAM.name,
                    createdAt = now,
                    updatedAt = now,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms-bank-otp",
                    senderAddress = "+18005550100",
                    previewBody = "Your OTP is 123456",
                    timestampEpochMillis = now + 1_000L,
                    simSlot = 0,
                    category = SmsCategory.TRANSACTIONS.name,
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
    }

    private fun createViewModel(dispatcher: kotlinx.coroutines.CoroutineDispatcher): BlockingViewModel {
        val repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
            )
        return BlockingViewModel(
            repository = repository,
            report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = dispatcher,
            previewDebounceMillis = 0L,
        )
    }

    @Test
    fun viewModel_publishesSpamStatsAndRuleHitCounts() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                seedViewModelFixture()
                viewModel = createViewModel(dispatcher)
                val loadedState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { state ->
                            state.contentState is BlockingContentState.Populated &&
                                state.quarantinedState is QuarantinedContentState.Populated
                        }
                    }
                val stats = loadedState.effectiveSpamStats
                assertEquals(1, stats.ruleBlockedCount)
                assertEquals(1, stats.spamDetectedCount)
                assertEquals(1, stats.activeRulesCount)
                assertEquals(1, stats.ruleHitCounts["rule-loan"])
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModel_updatesDraftRulePreviewReactively() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                seedViewModelFixture()
                viewModel = createViewModel(dispatcher)

                viewModel.openAddRuleOverlay(BlockingRuleKind.KEYWORD)
                assertEquals(
                    DraftRulePreviewState.Idle,
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).previewState,
                )

                viewModel.onDraftPatternChanged("o")
                assertTrue(
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).previewState is
                        DraftRulePreviewState.InvalidPattern,
                )

                viewModel.onDraftPatternChanged("OTP")
                val otpMatches =
                    withTimeout(5_000L) {
                        viewModel.uiState
                            .first { state ->
                                (state.activeOverlay as? BlockingOverlayState.AddRule)?.previewState is
                                    DraftRulePreviewState.Matches
                            }.let { (it.activeOverlay as BlockingOverlayState.AddRule).previewState }
                            as DraftRulePreviewState.Matches
                    }
                assertEquals(listOf("sms-bank-otp"), otpMatches.sampleMessages.map { it.smsId })

                viewModel.onDraftRuleKindSelected(BlockingRuleKind.WILDCARD)
                assertTrue(
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).previewState is
                        DraftRulePreviewState.InvalidPattern,
                )

                viewModel.onDraftPatternChanged("+1800*")
                val wildcardMatches =
                    withTimeout(5_000L) {
                        viewModel.uiState
                            .first { state ->
                                val preview = (state.activeOverlay as? BlockingOverlayState.AddRule)?.previewState
                                preview is DraftRulePreviewState.Matches && preview.totalMatchCount == 1
                            }.let { (it.activeOverlay as BlockingOverlayState.AddRule).previewState }
                            as DraftRulePreviewState.Matches
                    }
                assertEquals("sms-bank-otp", wildcardMatches.sampleMessages.single().smsId)

                viewModel.onDraftPatternChanged("")
                assertEquals(
                    DraftRulePreviewState.Idle,
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).previewState,
                )
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun blockingScreen_rendersSpamStatsSummaryAndRuleHitBadges() {
        val rules =
            listOf(
                BlockRuleItem("r1", BlockRuleType.KEYWORD, "instant loan", 1L),
                BlockRuleItem("r2", BlockRuleType.SENDER, "+919876500000", 2L),
            )
        val stats =
            SpamProtectionStats(
                totalQuarantinedCount = 5,
                ruleBlockedCount = 2,
                spamDetectedCount = 3,
                activeRulesCount = 2,
                ruleHitCounts = mapOf("r1" to 2),
            )
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Populated(rules),
                            spamStats = stats,
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("blocking_protection_summary_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("block_rule_hit_badge_r1").assertIsDisplayed()
        composeRule.onNodeWithTag("block_rule_hit_badge_r1").assertTextContains("2 hits", substring = true)
        composeRule.onNodeWithTag("block_rule_hit_badge_r2").assertIsDisplayed()
        composeRule.onNodeWithTag("block_rule_hit_badge_r2").assertTextContains("0 hits", substring = true)

        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule.onNodeWithTag("blocking_spam_stats_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_stat_rule_blocked").assertTextContains("2", substring = true)
        composeRule.onNodeWithTag("blocking_stat_spam_caught").assertTextContains("3", substring = true)
        composeRule.onNodeWithTag("blocking_stat_active_rules").assertTextContains("2", substring = true)
    }

    @Test
    fun addBlockRuleOverlay_rendersLivePreviewMatchesAndLegitimateWarning() {
        val preview =
            DraftRulePreviewState.Matches(
                totalMatchCount = 4,
                sampleMessages =
                    listOf(
                        DraftRulePreviewMessage(
                            smsId = "m1",
                            senderAddress = "HDFCBK",
                            bodyPreview = "Your OTP is 482910 for card ending 1234",
                            timestampEpochMillis = 1_740_000_005_000L,
                            category = SmsCategory.TRANSACTIONS.name,
                        ),
                    ),
            )
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.AddRule(
                                    draftRuleType = BlockRuleType.KEYWORD,
                                    draftPattern = "OTP",
                                    previewState = preview,
                                ),
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("add_block_rule_preview_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("add_block_rule_preview_summary").assertTextContains("Matches 4 recent messages")
        composeRule.onNodeWithTag("add_block_rule_preview_warning").assertIsDisplayed()
        composeRule.onNodeWithTag("add_block_rule_preview_item_m1").assertIsDisplayed()
        composeRule.onNodeWithText("HDFCBK").assertIsDisplayed()
        composeRule.onNode(hasText("+3 more matching messages")).assertIsDisplayed()
    }
}
