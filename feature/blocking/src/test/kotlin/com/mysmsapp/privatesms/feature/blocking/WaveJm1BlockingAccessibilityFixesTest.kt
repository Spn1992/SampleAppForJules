package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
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

        // Dedicated content region exposes combinedClickable + Role.Checkbox + ToggleableState.On without conflicting Selected
        val contentNode =
            composeRule
                .onNodeWithTag("quarantined_message_content_sms:501")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
                .assertIsOn()
                .fetchSemanticsNode()

        val nestedClickableChildren =
            contentNode.children.filter { SemanticsActions.OnClick in it.config }
        assertTrue(
            "combinedClickable content area must not nest clickable child controls",
            nestedClickableChildren.isEmpty(),
        )

        // Visual checkbox is rendered inside the unified Role.Checkbox node (non-interactive onCheckedChange = null)
        composeRule.onNodeWithTag("quarantined_select_sms:501", useUnmergedTree = true).assertIsDisplayed()
        // Sibling interactive controls remain accessible outside the combinedClickable content node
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
        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        var themePref by mutableStateOf(ThemePreference.LIGHT)
        composeRule.setContent {
            var activeFilter by remember { mutableStateOf<BlockRuleType?>(BlockRuleType.KEYWORD) }
            MySmsTheme(themePreference = themePref) {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            selectedFilter = activeFilter,
                            contentState = BlockingContentState.Populated(emptyList()),
                        ),
                    onSelectFilter = { activeFilter = it },
                )
            }
        }
        composeRule.waitForIdle()

        listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { theme ->
            themePref = theme
            composeRule.waitForIdle()

            assertRuleKindFilterChipButtonSemantics()

            composeRule.onNodeWithTag("blocking_rule_kind_filter_chip").performClick()
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag("blocking_rule_kind_picker_list")
                .assert(groupMatcher)

            composeRule
                .onNode(hasTestTag("blocking_filter_ALL") and hasAnyAncestor(groupMatcher))
                .assert(radioMatcher)
                .assertHeightIsAtLeast(48.dp)
            composeRule
                .onNode(hasTestTag("blocking_filter_KEYWORD") and hasAnyAncestor(groupMatcher))
                .assert(radioMatcher)
                .assertHeightIsAtLeast(48.dp)
                .assertIsSelected()

            composeRule.onNodeWithTag("blocking_rule_kind_picker_close_btn").performClick()
            composeRule.waitForIdle()
        }

        // Switching to All updates selection and closes the picker
        composeRule.onNodeWithTag("blocking_rule_kind_filter_chip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_filter_ALL").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_rule_kind_picker_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag("blocking_rule_kind_filter_chip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_filter_ALL").assertIsSelected()
        composeRule.onNodeWithTag("blocking_filter_KEYWORD").assertIsNotSelected()
    }

    private fun assertRuleKindFilterChipButtonSemantics() {
        composeRule
            .onNodeWithTag("blocking_rule_kind_filter_chip")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))

        composeRule
            .onAllNodes(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and
                    hasAnyAncestor(hasTestTag("blocking_rule_kind_filter_row")),
                useUnmergedTree = true,
            ).assertCountEquals(0)
    }
}
