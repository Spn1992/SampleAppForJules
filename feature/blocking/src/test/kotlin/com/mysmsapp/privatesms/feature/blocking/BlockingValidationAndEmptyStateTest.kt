package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BlockingValidationAndEmptyStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class InMemoryBlockRuleDao(
        initialRules: List<BlockRuleEntity> = emptyList(),
    ) : BlockRuleDao {
        private val rules = MutableStateFlow(initialRules)

        override fun observeAllRules(): Flow<List<BlockRuleEntity>> = rules

        override suspend fun getAllRules(): List<BlockRuleEntity> = rules.value

        override suspend fun getRulesByType(ruleType: String): List<BlockRuleEntity> = rules.value.filter { it.ruleType == ruleType }

        override suspend fun getRuleById(ruleId: String): BlockRuleEntity? = rules.value.firstOrNull { it.ruleId == ruleId }

        override suspend fun updateRuleEnabled(
            ruleId: String,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            var updated = 0
            rules.value =
                rules.value.map { rule ->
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
            rules.value =
                rules.value.map { rule ->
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
            rules.value = rules.value.filterNot { it.ruleId == entity.ruleId } + entity
        }

        override suspend fun deleteRuleById(ruleId: String) {
            rules.value = rules.value.filterNot { it.ruleId == ruleId }
        }

        override suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity> {
            val ids = ruleIds.toSet()
            return rules.value.filter { it.ruleId in ids }
        }

        override suspend fun updateRulesEnabledChunk(
            ruleIds: List<String>,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            val ids = ruleIds.toSet()
            var updated = 0
            rules.value =
                rules.value.map { existing ->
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
            val before = rules.value.size
            rules.value = rules.value.filterNot { it.ruleId in ids }
            return before - rules.value.size
        }

        override suspend fun deleteByTypeAndPattern(
            ruleType: String,
            normalizedPattern: String,
        ) {
            rules.value =
                rules.value.filterNot {
                    it.ruleType == ruleType && it.normalizedPattern == normalizedPattern
                }
        }
    }

    private fun createRepository(dao: BlockRuleDao = InMemoryBlockRuleDao()): BlockingRepository =
        BlockingRepository(
            blockRuleDao = dao,
            passbookDao = null,
            singleMessageOverrideDao = null,
            blockRuleMatcher = BlockRuleMatcher(dao),
            scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
        )

    @Test
    fun viewModel_distinguishesFilteredEmptyFromTrulyEmptyAndClearsFilter() =
        runTest(testDispatcher) {
            val senderRule =
                BlockRuleEntity(
                    ruleId = "rule-sender-1",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "+919876543210",
                    normalizedPattern = "+919876543210",
                    createdAtEpochMillis = 1_700_000_000_000L,
                    updatedAtEpochMillis = 1_700_000_000_000L,
                )
            val dao = InMemoryBlockRuleDao(listOf(senderRule))
            val viewModel =
                BlockingViewModel(
                    repository = createRepository(dao),
                    report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = testDispatcher,
                    computeDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            val initialContent = viewModel.uiState.value.contentState as BlockingContentState.Populated
            assertEquals(1, initialContent.rules.size)

            viewModel.selectRuleKindFilter(BlockingRuleKind.KEYWORD)
            advanceUntilIdle()
            assertEquals(
                BlockingContentState.FilteredEmpty(BlockingRuleKind.KEYWORD),
                viewModel.uiState.value.contentState,
            )

            viewModel.selectRuleKindFilter(null)
            advanceUntilIdle()
            val restored = viewModel.uiState.value.contentState as BlockingContentState.Populated
            assertEquals(1, restored.rules.size)
            assertEquals("rule-sender-1", restored.rules.first().ruleId)
        }

    @Test
    fun viewModel_emitsEmptyWhenNoRulesExistEvenWithFilterSelected() =
        runTest(testDispatcher) {
            val dao = InMemoryBlockRuleDao(emptyList())
            val viewModel =
                BlockingViewModel(
                    repository = createRepository(dao),
                    report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = testDispatcher,
                    computeDispatcher = testDispatcher,
                )
            advanceUntilIdle()
            assertEquals(BlockingContentState.Empty, viewModel.uiState.value.contentState)

            viewModel.selectRuleKindFilter(BlockingRuleKind.HEADER)
            advanceUntilIdle()
            assertEquals(BlockingContentState.Empty, viewModel.uiState.value.contentState)
        }

    @Test
    fun viewModel_report1909TracksTouchedAndSubmitAttemptState() =
        runTest(testDispatcher) {
            val queuedPayloads = mutableListOf<String>()
            val viewModel =
                BlockingViewModel(
                    repository = createRepository(),
                    report1909Dispatcher = { payload, _ ->
                        queuedPayloads += payload
                        Report1909DispatchResult.Queued
                    },
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            viewModel.openReport1909Dialog()
            val opened = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909
            assertFalse(opened.senderTouched)
            assertFalse(opened.excerptTouched)
            assertFalse(opened.submitAttempted)
            assertNull(opened.errorMessage)

            viewModel.updateReport1909Sender("VM-SPAM")
            val afterSender = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909
            assertTrue(afterSender.senderTouched)
            assertFalse(afterSender.excerptTouched)
            assertFalse(afterSender.submitAttempted)

            viewModel.confirmSendReport1909()
            val afterInvalidSubmit = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909
            assertTrue(afterInvalidSubmit.submitAttempted)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_error_report_1909_incomplete),
                afterInvalidSubmit.errorMessageRes,
            )
            assertTrue(queuedPayloads.isEmpty())

            viewModel.updateReport1909Excerpt("Unsolicited loan offer")
            val afterExcerpt = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909
            assertTrue(afterExcerpt.excerptTouched)
            assertNull(afterExcerpt.errorMessage)

            viewModel.confirmSendReport1909()
            advanceUntilIdle()
            assertEquals(1, queuedPayloads.size)
            assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)
        }

    @Test
    fun report1909Dialog_opensCleanlyWithoutPrematureErrorsAndShowsFieldErrorAfterClear() {
        val viewModel =
            BlockingViewModel(
                repository = createRepository(),
                report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                ioDispatcher = testDispatcher,
            )
        viewModel.openReport1909Dialog()

        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                BlockingScreen(
                    state = state,
                    onUpdateReport1909Sender = viewModel::updateReport1909Sender,
                    onUpdateReport1909Excerpt = viewModel::updateReport1909Excerpt,
                    onConfirmSendReport1909 = viewModel::confirmSendReport1909,
                    onDismissReport1909 = viewModel::dismissReport1909Dialog,
                )
            }
        }

        val hasNoError = SemanticsMatcher.keyNotDefined(SemanticsProperties.Error)
        val hasError = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)

        composeRule.onNodeWithTag("report_1909_sender_input").assert(hasNoError)
        composeRule.onNodeWithTag("report_1909_excerpt_input").assert(hasNoError)
        composeRule.onNodeWithTag("report_1909_sender_error", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("report_1909_excerpt_error", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("report_1909_validation_hint").assertDoesNotExist()
        composeRule.onNodeWithTag("report_1909_error_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("report_1909_confirm_send_button").assertIsEnabled()

        composeRule.onNodeWithTag("report_1909_sender_input").performTextInput("VM-SPAM")
        composeRule.onNodeWithTag("report_1909_sender_input").performTextClearance()
        composeRule.onNodeWithTag("report_1909_sender_input").assert(hasError)
        composeRule.onNodeWithTag("report_1909_sender_error", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_excerpt_input").assert(hasNoError)
        composeRule.onNodeWithTag("report_1909_excerpt_error", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun report1909Dialog_submitAttemptRevealsErrorsAndValidInputReEnablesSend() {
        val queuedPayloads = mutableListOf<String>()
        val viewModel =
            BlockingViewModel(
                repository = createRepository(),
                report1909Dispatcher = { payload, _ ->
                    queuedPayloads += payload
                    Report1909DispatchResult.Queued
                },
                ioDispatcher = testDispatcher,
            )
        viewModel.openReport1909Dialog()

        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                BlockingScreen(
                    state = state,
                    onUpdateReport1909Sender = viewModel::updateReport1909Sender,
                    onUpdateReport1909Excerpt = viewModel::updateReport1909Excerpt,
                    onConfirmSendReport1909 = viewModel::confirmSendReport1909,
                    onDismissReport1909 = viewModel::dismissReport1909Dialog,
                )
            }
        }

        val hasNoError = SemanticsMatcher.keyNotDefined(SemanticsProperties.Error)
        val hasError = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)

        composeRule
            .onNodeWithTag("report_1909_confirm_send_button")
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag("report_1909_error_banner")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_sender_input").assert(hasError)
        composeRule.onNodeWithTag("report_1909_excerpt_input").assert(hasError)
        composeRule.onNodeWithTag("report_1909_excerpt_error", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("report_1909_confirm_send_button")
            .performScrollTo()
            .assertIsNotEnabled()
        assertTrue(queuedPayloads.isEmpty())

        composeRule.onNodeWithTag("report_1909_sender_input").performScrollTo().performTextInput("VM-SPAMCO-P")
        composeRule.onNodeWithTag("report_1909_excerpt_input").performScrollTo().performTextInput("Unsolicited loan offer")
        composeRule.onNodeWithTag("report_1909_sender_input").assert(hasNoError)
        composeRule.onNodeWithTag("report_1909_excerpt_input").assert(hasNoError)
        composeRule
            .onNodeWithTag("report_1909_confirm_send_button")
            .performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun blockRulesTab_filteredZeroMatchesShowsClearFilterActionAndRestoresRules() {
        val senderRule =
            BlockRuleEntity(
                ruleId = "rule-1",
                ruleType = BlockRuleType.SENDER.name,
                pattern = "+919876543210",
                normalizedPattern = "+919876543210",
                createdAtEpochMillis = 1_700_000_000_000L,
                updatedAtEpochMillis = 1_700_000_000_000L,
            )
        val viewModel =
            BlockingViewModel(
                repository = createRepository(InMemoryBlockRuleDao(listOf(senderRule))),
                report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                ioDispatcher = testDispatcher,
            )
        testDispatcher.scheduler.advanceUntilIdle()

        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                BlockingScreen(
                    state = state,
                    onSelectFilter = viewModel::selectFilter,
                    onSelectRuleKindFilter = viewModel::selectRuleKindFilter,
                )
            }
        }

        // Initially populated with the sender rule.
        composeRule.onNodeWithTag("blocking_rules_list").assertIsDisplayed()
        composeRule.onNodeWithText("+919876543210").assertIsDisplayed()

        // Filtering by Keyword (0 matches) shows filtered-empty state, NOT global "No block rules yet".
        composeRule.onNodeWithTag("blocking_rule_kind_filter_chip").performClick()
        composeRule.onNodeWithTag("blocking_filter_KEYWORD").performScrollTo().performClick()
        composeRule.onNodeWithTag("blocking_filtered_empty_state").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_empty_state").assertDoesNotExist()
        composeRule.onNodeWithText("No keyword rules").assertIsDisplayed()

        // Tapping Clear filter resets the filter and restores the saved rules list.
        composeRule
            .onNodeWithTag("blocking_clear_filter_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithTag("blocking_rules_list").assertIsDisplayed()
        composeRule.onNodeWithText("+919876543210").assertIsDisplayed()
    }

    @Test
    fun blockRulesTab_trulyEmptyBlocklistStillShowsGlobalEmptyStateWithoutClearFilter() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = BlockingUiState(contentState = BlockingContentState.Empty),
                )
            }
        }

        composeRule.onNodeWithTag("blocking_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText("No block rules yet").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_filtered_empty_state").assertDoesNotExist()
        composeRule.onNodeWithTag("blocking_clear_filter_button").assertDoesNotExist()
    }

    @Test
    fun blockRulesTab_emptyAndFilteredEmptyRenderTrustedSendersAllowlistCard() {
        var contentState: BlockingContentState by mutableStateOf(BlockingContentState.Empty)
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = contentState,
                            trustedSenders = listOf("+919876543210"),
                            trustedSenderInputError = "Enter a valid sender",
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("blocking_empty_state").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule.onNodeWithTag("blocking_trusted_senders_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Enter a valid sender").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_protection_sheet_close_btn").performScrollTo().performClick()

        composeRule.runOnIdle {
            contentState = BlockingContentState.FilteredEmpty(BlockingRuleKind.KEYWORD)
        }

        composeRule.onNodeWithTag("blocking_filtered_empty_state").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_protection_summary_bar").performScrollTo().performClick()
        composeRule.onNodeWithTag("blocking_trusted_senders_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Enter a valid sender").performScrollTo().assertIsDisplayed()
    }
}
