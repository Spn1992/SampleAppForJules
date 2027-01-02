package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
class WaveN1297StarterSpamPacksUiTest {
    @get:Rule
    val composeRule = createComposeRule()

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

    private fun setBlockingScreenContent(viewModel: BlockingViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsState()
                BlockingScreen(
                    state = state,
                    onOpenStarterSpamPacks = viewModel::openStarterSpamPacks,
                    onDismissStarterSpamPacks = { viewModel.dismissStarterSpamPacks(navigateToBlockRules = false) },
                    onViewRulesFromStarterSpamPacks = { viewModel.dismissStarterSpamPacks(navigateToBlockRules = true) },
                    onApplyStarterPack = viewModel::applyStarterSpamPack,
                    onUndoStarterPackApply = viewModel::undoLastStarterPackApply,
                    onDismissStatusBanner = viewModel::dismissStatusBanner,
                )
            }
        }
    }

    @Test
    fun emptyState_displaysStarterPackCardsAlongsideAddRuleButtonAndAppliesWithUndo() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()
            setBlockingScreenContent(viewModel)

            composeRule
                .onNodeWithTag("blocking_empty_add_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag("blocking_starter_packs_section").performScrollTo().assertIsDisplayed()
            composeRule
                .onNodeWithText("Starter spam packs")
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            composeRule
                .onNodeWithTag("blocking_starter_pack_apply_loan_offers")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                advanceUntilIdle()
                viewModel.uiState.value.contentState is BlockingContentState.Populated
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("blocking_rules_list").assertIsDisplayed()
            composeRule.onNodeWithTag("blocking_status_banner").assertIsDisplayed()
            composeRule.onNodeWithTag("blocking_status_banner_undo").assertIsDisplayed().performClick()

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                advanceUntilIdle()
                viewModel.uiState.value.contentState is BlockingContentState.Empty
            }
            composeRule.waitForIdle()

            assertEquals(0, database.blockRuleDao().getAllRules().size)
            composeRule.onNodeWithTag("blocking_empty_state").performScrollTo().assertIsDisplayed()
        }

    @Test
    fun overflowMenu_opensStarterPacksSheetForReturningUserAndMergesPreservingExistingRules() =
        runTest(testDispatcher) {
            repository.addRule(BlockingRuleKind.SENDER, "+15559990000")
            val viewModel = createViewModel()
            advanceUntilIdle()
            setBlockingScreenContent(viewModel)

            composeRule.onNodeWithTag("blocking_more_options_button").assertIsDisplayed().performClick()
            composeRule.onNodeWithTag("blocking_starter_packs_menu_item").assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("blocking_starter_packs_sheet").assertIsDisplayed()
            composeRule
                .onNodeWithTag("blocking_starter_pack_apply_political_spam")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                advanceUntilIdle()
                val state = viewModel.uiState.value
                state.applyingStarterPackId == null &&
                    state.starterPackStatuses[StarterSpamPackId.POLITICAL_SPAM]?.isFullyApplied == true &&
                    !state.starterPacksSheetFeedbackMessage.isNullOrBlank()
            }
            composeRule.waitForIdle()

            val expectedTotal = 1 + StarterSpamPacks.findById(StarterSpamPackId.POLITICAL_SPAM).ruleCount
            assertEquals(expectedTotal, database.blockRuleDao().getAllRules().size)
            // Sheet stays open with inline feedback and disabled Applied button until Done is tapped
            composeRule.onNodeWithTag("blocking_starter_packs_sheet").assertIsDisplayed()
            composeRule
                .onNodeWithTag("blocking_starter_packs_sheet_feedback")
                .performScrollTo()
                .assertIsDisplayed()
            composeRule
                .onNodeWithTag("blocking_starter_pack_apply_political_spam")
                .performScrollTo()
                .assertIsNotEnabled()
            composeRule
                .onNodeWithTag("blocking_starter_packs_sheet_dismiss")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("blocking_status_banner").assertIsDisplayed()
            composeRule.onNodeWithTag("blocking_status_banner_undo").assertIsDisplayed().performClick()

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                advanceUntilIdle()
                val state = viewModel.uiState.value
                !state.isUndoingStarterPack &&
                    state.activeStarterPackUndo == null &&
                    (state.contentState as? BlockingContentState.Populated)?.rules?.size == 1
            }
            composeRule.waitForIdle()

            assertEquals(1, database.blockRuleDao().getAllRules().size)
        }

    @Test
    fun starterPackCard_showsLiveStatusBadgesAndCollapsibleRulePreviewWithTraiNote() {
        val partialStatus =
            StarterSpamPackStatus(
                packId = StarterSpamPackId.PROMOTIONAL_TEXTS,
                activeRuleCount = 2,
                totalRuleCount = StarterSpamPacks.findById(StarterSpamPackId.PROMOTIONAL_TEXTS).ruleCount,
                activeRuleKeys =
                    setOfNotNull(
                        StarterSpamPacks.normalizedRuleKey(
                            StarterSpamPacks.findById(StarterSpamPackId.PROMOTIONAL_TEXTS).rules.first(),
                        ),
                    ),
            )
        val appliedStatus =
            StarterSpamPackStatus(
                packId = StarterSpamPackId.LOAN_OFFERS,
                activeRuleCount = StarterSpamPacks.findById(StarterSpamPackId.LOAN_OFFERS).ruleCount,
                totalRuleCount = StarterSpamPacks.findById(StarterSpamPackId.LOAN_OFFERS).ruleCount,
            )
        composeRule.setContent {
            MySmsTheme {
                StarterSpamPacksSection(
                    applyingPackId = null,
                    onApplyStarterPack = {},
                    starterPackStatuses =
                        mapOf(
                            StarterSpamPackId.PROMOTIONAL_TEXTS to partialStatus,
                            StarterSpamPackId.LOAN_OFFERS to appliedStatus,
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("blocking_starter_pack_status_loan_offers").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_starter_pack_apply_loan_offers").assertIsNotEnabled()
        composeRule.onNodeWithTag("blocking_starter_pack_apply_promotional_texts").assertIsEnabled()

        // Expand inline rule preview for Promotional texts and verify TRAI 140 prefix note is displayed
        composeRule
            .onNodeWithTag("blocking_starter_pack_preview_toggle_promotional_texts")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("blocking_starter_pack_rules_promotional_texts").assertIsDisplayed()
        composeRule.onNodeWithText("India TRAI 140 telemarketer prefix").assertIsDisplayed()
        composeRule.onNodeWithText("140").assertIsDisplayed()
    }

    @Test
    fun starterPackSectionAndSheet_satisfyVoiceLabelAndToggleSemanticsAcrossAllButtonStates() {
        val partialLoanStatus =
            StarterSpamPackStatus(
                packId = StarterSpamPackId.LOAN_OFFERS,
                activeRuleCount = 2,
                totalRuleCount = StarterSpamPacks.findById(StarterSpamPackId.LOAN_OFFERS).ruleCount,
            )
        val appliedGamblingStatus =
            StarterSpamPackStatus(
                packId = StarterSpamPackId.GAMBLING_BETTING,
                activeRuleCount = StarterSpamPacks.findById(StarterSpamPackId.GAMBLING_BETTING).ruleCount,
                totalRuleCount = StarterSpamPacks.findById(StarterSpamPackId.GAMBLING_BETTING).ruleCount,
            )

        composeRule.setContent {
            MySmsTheme {
                StarterSpamPacksSection(
                    applyingPackId = StarterSpamPackId.PROMOTIONAL_TEXTS,
                    onApplyStarterPack = {},
                    starterPackStatuses =
                        mapOf(
                            StarterSpamPackId.LOAN_OFFERS to partialLoanStatus,
                            StarterSpamPackId.GAMBLING_BETTING to appliedGamblingStatus,
                        ),
                )
            }
        }

        // Verify exact WCAG 2.2 SC 2.5.3 label-first ContentDescription values across all 4 button states
        composeRule
            .onNodeWithTag("blocking_starter_pack_apply_political_spam")
            .assertContentDescriptionEquals("Apply pack, Political spam")
        composeRule
            .onNodeWithTag("blocking_starter_pack_apply_promotional_texts")
            .assertContentDescriptionEquals("Applying…, Promotional texts")
        composeRule
            .onNodeWithTag("blocking_starter_pack_apply_loan_offers")
            .assertContentDescriptionEquals("Add remaining rules, Loan offers")
        composeRule
            .onNodeWithTag("blocking_starter_pack_apply_gambling_betting")
            .assertContentDescriptionEquals("Applied, Gambling and betting")

        // Run shared Voice Access & TalkBack semantics invariant across the entire section subtree
        composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun starterPackSheet_satisfiesVoiceLabelAndToggleSemantics() {
        composeRule.setContent {
            MySmsTheme {
                StarterSpamPacksSheet(
                    applyingPackId = null,
                    onApplyStarterPack = {},
                    onDismiss = {},
                    sheetFeedbackMessage = "Applied Loan offers: added 5 block rules.",
                    showViewRulesAction = true,
                )
            }
        }

        composeRule.onNodeWithTag("blocking_starter_packs_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_starter_packs_sheet_feedback").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_starter_packs_sheet_view_rules").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_starter_packs_sheet_dismiss").assertIsDisplayed()
        composeRule
            .onNodeWithTag("blocking_starter_pack_apply_loan_offers")
            .assertContentDescriptionEquals("Apply pack, Loan offers")
        composeRule
            .onNodeWithTag("blocking_starter_packs_sheet")
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun starterPackPreviewToggle_exposesCollapsedAndExpandedStateDescriptionAndVoiceSemantics() {
        composeRule.setContent {
            MySmsTheme {
                StarterSpamPacksSection(
                    applyingPackId = null,
                    onApplyStarterPack = {},
                )
            }
        }

        StarterSpamPacks.allPacks.forEach { pack ->
            composeRule
                .onNodeWithTag("blocking_starter_pack_preview_toggle_${pack.id.tagKey}")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        }

        val toggleTag = "blocking_starter_pack_preview_toggle_promotional_texts"
        composeRule
            .onNodeWithTag(toggleTag)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Show rules, Promotional texts")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()

        composeRule.onNodeWithTag(toggleTag).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(toggleTag)
            .assertContentDescriptionEquals("Hide rules, Promotional texts")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()

        composeRule.onNodeWithTag(toggleTag).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(toggleTag)
            .assertContentDescriptionEquals("Show rules, Promotional texts")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun starterPackSheet_reflowsFooterActionsWithin320dpAt200PercentFontScale() {
        composeRule.setContent {
            MySmsTheme {
                StarterSpamPacksSheet(
                    applyingPackId = null,
                    onApplyStarterPack = {},
                    onDismiss = {},
                    sheetFeedbackMessage = "Applied Loan offers: added 5 block rules.",
                    showViewRulesAction = true,
                )
            }
        }
        composeRule.waitForIdle()

        val viewRulesNode =
            composeRule
                .onNodeWithTag("blocking_starter_packs_sheet_view_rules")
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
        val viewRulesBounds = viewRulesNode.getUnclippedBoundsInRoot()

        val doneNode =
            composeRule
                .onNodeWithTag("blocking_starter_packs_sheet_dismiss")
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
        val doneBounds = doneNode.getUnclippedBoundsInRoot()

        assertTrue(
            "Expected View rules within 320dp horizontal bounds (bounds=$viewRulesBounds)",
            viewRulesBounds.left >= 0.dp && viewRulesBounds.right <= 321.dp,
        )
        assertTrue(
            "Expected Done within 320dp horizontal bounds (bounds=$doneBounds)",
            doneBounds.left >= 0.dp && doneBounds.right <= 321.dp,
        )
        val doesNotOverlap =
            viewRulesBounds.right <= doneBounds.left + 1.dp ||
                viewRulesBounds.bottom <= doneBounds.top + 1.dp
        assertTrue(
            "Expected View rules ($viewRulesBounds) and Done ($doneBounds) to reflow without overlapping",
            doesNotOverlap,
        )

        val previewToggle = composeRule.onNodeWithTag("blocking_starter_pack_preview_toggle_loan_offers")
        previewToggle
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
        composeRule.waitForIdle()
        previewToggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))

        composeRule
            .onNodeWithTag("blocking_starter_packs_sheet")
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun emptyStateStarterPacks_remainAccessibleAtLargeFontScale() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = BlockingUiState(contentState = BlockingContentState.Empty),
                )
            }
        }

        composeRule.onNodeWithTag("blocking_empty_add_button").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("blocking_starter_pack_apply_promotional_texts")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun starterPackSheet_viewRulesAndDoneInvokeDistinctCallbacksAndErrorUsesAssertiveLiveRegion() {
        var dismissCount = 0
        var viewRulesCount = 0
        composeRule.setContent {
            MySmsTheme {
                StarterSpamPacksSheet(
                    applyingPackId = null,
                    onApplyStarterPack = {},
                    onDismiss = { dismissCount++ },
                    onViewRules = { viewRulesCount++ },
                    sheetFeedbackMessage = "Could not apply starter spam pack. Please try again.",
                    sheetFeedbackIsError = true,
                    showViewRulesAction = true,
                )
            }
        }

        composeRule
            .onNodeWithTag("blocking_starter_packs_sheet_feedback")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        composeRule
            .onNodeWithTag("blocking_starter_packs_sheet_view_rules")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, viewRulesCount)
        assertEquals(0, dismissCount)

        composeRule
            .onNodeWithTag("blocking_starter_packs_sheet_dismiss")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, viewRulesCount)
        assertEquals(1, dismissCount)
    }

    @Test
    fun resolveStarterPackAppliedSummary_formatsAllReEnabledCombinationsViaLocalizedResources() {
        var onlyReEnabled = ""
        var addedAndReEnabled = ""
        var reEnabledAndSkipped = ""
        var allThree = ""
        composeRule.setContent {
            MySmsTheme {
                onlyReEnabled =
                    BlockingTextResource
                        .StarterPackAppliedSummary(
                            packId = StarterSpamPackId.LOAN_OFFERS,
                            addedRulesCount = 0,
                            duplicateCount = 0,
                            reEnabledRulesCount = 1,
                        ).resolveStarterPackAppliedSummary()
                addedAndReEnabled =
                    BlockingTextResource
                        .StarterPackAppliedSummary(
                            packId = StarterSpamPackId.LOAN_OFFERS,
                            addedRulesCount = 2,
                            duplicateCount = 0,
                            reEnabledRulesCount = 1,
                        ).resolveStarterPackAppliedSummary()
                reEnabledAndSkipped =
                    BlockingTextResource
                        .StarterPackAppliedSummary(
                            packId = StarterSpamPackId.LOAN_OFFERS,
                            addedRulesCount = 0,
                            duplicateCount = 3,
                            reEnabledRulesCount = 2,
                        ).resolveStarterPackAppliedSummary()
                allThree =
                    BlockingTextResource
                        .StarterPackAppliedSummary(
                            packId = StarterSpamPackId.LOAN_OFFERS,
                            addedRulesCount = 2,
                            duplicateCount = 1,
                            reEnabledRulesCount = 1,
                        ).resolveStarterPackAppliedSummary()
                Text(text = allThree)
            }
        }
        composeRule.waitForIdle()

        assertEquals("Applied Loan offers: 1 rule re-enabled.", onlyReEnabled)
        assertEquals("Applied Loan offers: added 2 block rules, 1 rule re-enabled.", addedAndReEnabled)
        assertEquals("Applied Loan offers: 2 rules re-enabled, skipped 3 duplicates.", reEnabledAndSkipped)
        assertEquals("Applied Loan offers: added 2 block rules, 1 rule re-enabled, skipped 1 duplicate.", allThree)
    }
}
