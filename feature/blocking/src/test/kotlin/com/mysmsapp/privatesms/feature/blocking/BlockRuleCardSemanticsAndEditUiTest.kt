package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BlockRuleCardSemanticsAndEditUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun blockRuleCard_exposesAccessiblePauseSwitchPausedBadgeAndEditAction() {
        val toggledCalls = mutableListOf<Pair<String, Boolean>>()
        val editedRuleIds = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            contentState = BlockingContentState.Populated(sampleActiveAndPausedRules()),
                        ),
                    onToggleRuleEnabled = { ruleId, enabled -> toggledCalls += ruleId to enabled },
                    onEditRule = { rule -> editedRuleIds += rule.ruleId },
                )
            }
        }
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode())
        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())

        val activeSwitch = composeRule.onNodeWithTag("toggle_block_rule_rule-active")
        activeSwitch
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOn()
        composeRule.onNodeWithTag("block_rule_paused_badge_rule-active").assertDoesNotExist()

        composeRule
            .onNodeWithTag("toggle_block_rule_rule-paused")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOff()
        composeRule.onNodeWithTag("block_rule_paused_badge_rule-paused").assertIsDisplayed()

        composeRule.onNodeWithTag("edit_block_rule_rule-active").assertDoesNotExist()
        composeRule
            .onNodeWithTag("remove_block_rule_rule-active")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)

        activeSwitch.performClick()
        composeRule.onNodeWithTag("block_rule_content_rule-active").performClick()
        assertEquals(listOf("rule-active" to false), toggledCalls)
        assertEquals(listOf("rule-active"), editedRuleIds)
    }

    private fun sampleActiveAndPausedRules(): List<BlockRuleItem> =
        listOf(
            BlockRuleItem(
                ruleId = "rule-active",
                type = BlockRuleType.SENDER,
                pattern = "+18005550199",
                createdAtEpochMillis = 1_760_000_000_000L,
                isEnabled = true,
            ),
            BlockRuleItem(
                ruleId = "rule-paused",
                type = BlockRuleType.KEYWORD,
                pattern = "free prize",
                createdAtEpochMillis = 1_760_000_000_100L,
                isEnabled = false,
            ),
        )

    @Test
    fun addBlockRuleOverlay_rendersEditRuleTitleAndSaveChangesButtonInEditMode() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            activeOverlay =
                                BlockingOverlayState.AddRule(
                                    draftRuleType = BlockRuleType.KEYWORD,
                                    draftPattern = "lottery",
                                    draftRuleKind = BlockingRuleKind.KEYWORD,
                                    initialKind = BlockingRuleKind.KEYWORD,
                                    initialPattern = "lottery",
                                    editingRuleId = "rule-edit-1",
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Edit rule").assertIsDisplayed()
        composeRule.onNodeWithText("Save changes").assertIsDisplayed()
        composeRule.onNodeWithTag("add_block_rule_save").assertHeightIsAtLeast(48.dp)
    }

    private fun assertNoNestedInteractiveNodes(root: SemanticsNode) {
        fun SemanticsNode.isInteractive(): Boolean = SemanticsActions.OnClick in config || SemanticsProperties.ToggleableState in config

        fun walk(
            node: SemanticsNode,
            interactiveAncestor: SemanticsNode?,
        ) {
            val currentIsInteractive = node.isInteractive()
            if (currentIsInteractive && interactiveAncestor != null) {
                fail(
                    "Nested interactive semantics node ${node.config} found inside ancestor ${interactiveAncestor.config}",
                )
            }
            val nextAncestor = if (currentIsInteractive) node else interactiveAncestor
            node.children.forEach { child -> walk(child, nextAncestor) }
        }

        walk(root, interactiveAncestor = null)
    }
}
