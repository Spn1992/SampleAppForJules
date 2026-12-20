package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveD4BlockingErrorSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun addBlockRuleOverlay_exposesErrorSemanticsAndPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            activeOverlay =
                                BlockingOverlayState.AddRule(
                                    draftRuleType = BlockRuleType.SENDER,
                                    draftPattern = "",
                                    draftError = "Enter a sender to block.",
                                ),
                        ),
                    onBackClick = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("add_block_rule_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter a sender to block."))
        composeRule
            .onNodeWithTag("add_block_rule_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun report1909Overlay_exposesErrorSemanticsAndPoliteLiveRegionOnMissingFields() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            activeOverlay =
                                BlockingOverlayState.Report1909(
                                    draft =
                                        Report1909Draft(
                                            senderAddress = "",
                                            messageExcerpt = "",
                                        ),
                                ),
                        ),
                    onBackClick = {},
                )
            }
        }

        val hasNoError = SemanticsMatcher.keyNotDefined(SemanticsProperties.Error)
        val hasError = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)
        composeRule.onNodeWithTag("report_1909_sender_input").assert(hasNoError)
        composeRule.onNodeWithTag("report_1909_excerpt_input").assert(hasNoError)
        composeRule.onNodeWithTag("report_1909_validation_hint").assertDoesNotExist()

        composeRule
            .onNodeWithTag("report_1909_confirm_send_button")
            .performScrollTo()
            .performClick()

        composeRule.onNodeWithTag("report_1909_sender_input").assert(hasError)
        composeRule
            .onNodeWithTag("report_1909_sender_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag("report_1909_excerpt_input").assert(hasError)
        composeRule
            .onNodeWithTag("report_1909_excerpt_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("report_1909_validation_hint")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun trustedSendersAllowlistCard_exposesErrorSemanticsAndPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                TrustedSendersAllowlistCard(
                    trustedSenders = emptyList(),
                    inputValue = "",
                    inputError = "Enter a phone number or sender header.",
                    onInputChanged = {},
                    onAddClick = {},
                    onRemoveClick = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("blocking_trusted_sender_input")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.Error,
                    "Enter a phone number or sender header.",
                ),
            )
        composeRule
            .onNodeWithTag("blocking_trusted_sender_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
