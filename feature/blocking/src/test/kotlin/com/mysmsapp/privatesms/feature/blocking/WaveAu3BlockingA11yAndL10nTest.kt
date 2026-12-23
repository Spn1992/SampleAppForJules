package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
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
                            contentState = BlockingContentState.Empty,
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
            ).assertCountEquals(1)
        composeRule.onNodeWithTag("blocking_filter_KEYWORD").assertIsDisplayed()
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
            .performScrollToNode(hasTestTag("blocking_trusted_senders_card"))
        composeRule.onNodeWithTag("blocking_trusted_senders_card").assertIsDisplayed()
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
}
