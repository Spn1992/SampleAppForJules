package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
class WaveJm1BlockingAccessibilityFixesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun quarantinedMessageCard_separatesClickableContentFromSiblingControlsAndExposesSelected() {
        val sampleItem =
            QuarantinedMessageItem(
                smsId = "sms:501",
                senderAddress = "AD-PROMO",
                body = "Win instant cash prizes today!",
                timestampEpochMillis = 1_700_000_000_000L,
                reason = QuarantineReason.Spam,
            )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.QUARANTINED,
                            quarantinedState = QuarantinedContentState.Populated(listOf(sampleItem)),
                            selectedQuarantinedIds = setOf("sms:501"),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        // Outer card container must NOT be clickable (avoids nesting Checkbox/Buttons inside combinedClickable)
        composeRule
            .onNodeWithTag("quarantined_message_sms:501")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))

        // Dedicated content region exposes combinedClickable + Role.Checkbox in selection mode + Selected=true
        val contentNode =
            composeRule
                .onNodeWithTag("quarantined_message_content_sms:501")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
                .fetchSemanticsNode()

        val nestedClickableChildren =
            contentNode.children.filter { SemanticsActions.OnClick in it.config }
        assertTrue(
            "combinedClickable content area must not nest clickable child controls",
            nestedClickableChildren.isEmpty(),
        )

        // Sibling interactive controls remain accessible outside the combinedClickable content node
        composeRule.onNodeWithTag("quarantined_select_sms:501").assertIsDisplayed()
        composeRule.onNodeWithTag("quarantined_review_sms:501").assertIsDisplayed()
        composeRule.onNodeWithTag("quarantined_restore_sms:501").assertIsDisplayed()
        composeRule.onNodeWithTag("quarantined_delete_sms:501").assertIsDisplayed()
    }

    @Test
    fun draftRulePreview_legitimateMatchesWarningHasPoliteLiveRegion() {
        val previewState =
            DraftRulePreviewState.Matches(
                totalMatchCount = 2,
                sampleMessages =
                    listOf(
                        DraftRulePreviewMessage(
                            smsId = "sms:1",
                            senderAddress = "HDFCBK",
                            bodyPreview = "Your account statement is ready",
                            timestampEpochMillis = 1_700_000_000_000L,
                            category = "PERSONAL",
                        ),
                    ),
                scannedMessageCount = 10,
                legitimateMatchCount = 1,
            )

        composeRule.setContent {
            MySmsTheme {
                DraftRulePreviewSection(
                    previewState = previewState,
                    onRetryPreview = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("add_block_rule_preview_warning")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun blockRulesHeaderSection_ruleKindFilterRowHasSelectableGroupRadioRoleAndCheckmark() {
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
            .onNodeWithTag("blocking_rule_kind_filter_row")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        composeRule
            .onNodeWithTag("blocking_filter_ALL")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule
            .onNodeWithTag("blocking_filter_KEYWORD")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

        composeRule
            .onAllNodesWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
            .assertCountEquals(1)
    }
}
