package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAu3BlockingA11yAndL10nTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun blockingFilterChips_renderSharedAccessibleSelectedCheckmark() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            selectedFilter = BlockRuleType.KEYWORD,
                            contentState = BlockingContentState.Populated(emptyList()),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onAllNodes(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and
                    hasAnyAncestor(hasTestTag("blocking_rule_kind_filter_row")),
                useUnmergedTree = true,
            ).assertCountEquals(0)
        composeRule
            .onNodeWithTag("blocking_rule_kind_filter_chip")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
    }

    @Test
    fun blockRulesTab_at200PercentFontScaleAndLandscape_scrollsToRulesAndAllowlist() {
        val sampleRules =
            listOf(
                BlockRuleItem(
                    ruleId = "r1",
                    type = BlockRuleType.SENDER,
                    pattern = "+919876543210",
                    createdAtEpochMillis = 1_700_000_000_000L,
                ),
                BlockRuleItem(
                    ruleId = "r2",
                    type = BlockRuleType.KEYWORD,
                    pattern = "instant loan",
                    createdAtEpochMillis = 1_700_000_001_000L,
                ),
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    BlockingScreen(
                        state =
                            BlockingUiState(
                                selectedTab = BlockingTab.BLOCK_RULES,
                                contentState = BlockingContentState.Populated(sampleRules),
                                trustedSenders = listOf("HDFCBK"),
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("blocking_rules_list")
            .performScrollToNode(hasTestTag("block_rule_item_r2"))
        composeRule.onNodeWithTag("block_rule_item_r2").assertIsDisplayed()

        composeRule
            .onNodeWithTag("blocking_rules_list")
            .performScrollToIndex(0)
        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule.onNodeWithTag("blocking_trusted_senders_card").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun blockingStatusBanner_resolvesLocalizedTextResource() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            contentState = BlockingContentState.Empty,
                            statusBannerMessage = "fallback",
                            statusBannerRes =
                                BlockingTextResource.WithRuleType(
                                    resId = R.string.blocking_status_restored_with_rule,
                                    ruleType = BlockRuleType.KEYWORD,
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Message restored to inbox. Your keyword block rule remains active.")
            .assertIsDisplayed()
        assertEquals(R.string.blocking_rule_type_sender, BlockRuleType.SENDER.labelRes)
        assertEquals(R.string.blocking_rule_type_header, BlockRuleType.HEADER.labelRes)
        assertEquals(R.string.blocking_rule_type_prefix, BlockRuleType.PREFIX.labelRes)
        assertEquals(R.string.blocking_rule_type_keyword, BlockRuleType.KEYWORD.labelRes)
    }

    @Test
    fun trustedSendersAllowlistCard_keepsUniformHorizontalBoundsAcrossRuleStates() {
        val sampleRules =
            listOf(
                BlockRuleItem(
                    ruleId = "r1",
                    type = BlockRuleType.SENDER,
                    pattern = "+919876543210",
                    createdAtEpochMillis = 1_700_000_000_000L,
                ),
            )
        var contentState by mutableStateOf<BlockingContentState>(BlockingContentState.Empty)
        var expectedInsetPx = 0f
        composeRule.setContent {
            expectedInsetPx = with(LocalDensity.current) { 16.dp.toPx() }
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            contentState = contentState,
                            trustedSenders = listOf("HDFCBK"),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule.onNodeWithTag("blocking_trusted_senders_card").performScrollTo().assertIsDisplayed()
        val emptyBounds = composeRule.onNodeWithTag("blocking_trusted_senders_card").fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithTag("blocking_protection_sheet_close_btn").performScrollTo().performClick()

        contentState = BlockingContentState.FilteredEmpty(BlockingRuleKind.KEYWORD)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_protection_summary_bar").performScrollTo().performClick()
        composeRule.onNodeWithTag("blocking_trusted_senders_card").performScrollTo().assertIsDisplayed()
        val filteredBounds = composeRule.onNodeWithTag("blocking_trusted_senders_card").fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithTag("blocking_protection_sheet_close_btn").performScrollTo().performClick()

        contentState = BlockingContentState.Populated(sampleRules)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule.onNodeWithTag("blocking_trusted_senders_card").performScrollTo().assertIsDisplayed()
        val populatedBounds = composeRule.onNodeWithTag("blocking_trusted_senders_card").fetchSemanticsNode().boundsInRoot

        assertEquals(expectedInsetPx, emptyBounds.left, 1f)
        assertEquals(populatedBounds.left, emptyBounds.left, 0.5f)
        assertEquals(populatedBounds.right, emptyBounds.right, 0.5f)
        assertEquals(populatedBounds.left, filteredBounds.left, 0.5f)
        assertEquals(populatedBounds.right, filteredBounds.right, 0.5f)
    }

    @Test
    fun quarantineActionRow_staysOutsideFilterGroupAndWrapsCleanlyAt200PercentFontScale() {
        var showActions by mutableStateOf(true)
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    QuarantineSearchAndFilterBar(
                        searchQuery = "",
                        onSearchQueryChange = {},
                        selectedReasonFilter = QuarantineReasonFilter.ALL,
                        onSelectReasonFilter = {},
                        showEmptyQuarantineAction = showActions,
                        isFilteredScope = false,
                        onEmptyQuarantineClick = {},
                        showSelectAction = showActions,
                        onToggleSelectionMode = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val rootRight =
            composeRule
                .onRoot()
                .fetchSemanticsNode()
                .boundsInRoot.right
        composeRule
            .onNodeWithTag("blocking_quarantine_reason_filter_row")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        composeRule
            .onNode(
                hasTestTag("blocking_empty_quarantine_button") and
                    hasAnyAncestor(hasTestTag("blocking_quarantine_reason_filter_row")),
            ).assertDoesNotExist()
        composeRule
            .onNode(
                hasTestTag("blocking_quarantine_select_btn") and
                    hasAnyAncestor(hasTestTag("blocking_quarantine_reason_filter_row")),
            ).assertDoesNotExist()

        composeRule.onNodeWithTag("blocking_quarantine_select_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("blocking_empty_quarantine_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        assertTrue(
            composeRule
                .onNodeWithTag("blocking_empty_quarantine_button")
                .fetchSemanticsNode()
                .boundsInRoot.right <= rootRight,
        )

        showActions = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_quarantine_action_row").assertDoesNotExist()
    }
}
