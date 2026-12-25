package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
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
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
class WaveN634BlockingA11yAndReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun assertRuleKindChipRadioAndCollectTop(
        kind: BlockingRuleKind,
        selectedKind: BlockingRuleKind,
        groupMatcher: SemanticsMatcher,
        radioMatcher: SemanticsMatcher,
    ): Float {
        val tag = "draft_rule_type_${kind.name}"
        val chip =
            composeRule
                .onNode(hasTestTag(tag) and hasAnyAncestor(groupMatcher))
                .performScrollTo()
                .assertIsDisplayed()
                .assert(radioMatcher)
                .assertHeightIsAtLeast(48.dp)
        if (kind == selectedKind) {
            chip.assertIsSelected()
        } else {
            chip.assertIsNotSelected()
        }
        val bounds = chip.getUnclippedBoundsInRoot()
        assertTrue(
            "Chip $tag must fit within 320dp viewport width without horizontal overflow (right=${bounds.right})",
            bounds.right <= 320.dp,
        )
        return bounds.top.value
    }

    private fun assertQuarantinedDeleteButton(
        smsId: String,
        expectedContentDescription: String,
    ) {
        composeRule
            .onNodeWithTag("blocking_quarantined_list")
            .performScrollToNode(hasTestTag("quarantined_message_$smsId"))
        composeRule
            .onNodeWithTag("quarantined_delete_$smsId")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals(expectedContentDescription)
    }

    @Test
    fun addBlockRuleOverlay_rendersRuleKindChipsInSelectableGroupWithRadioRoleAndFlowWrap() {
        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        val noHorizontalScroll = SemanticsMatcher.keyNotDefined(SemanticsProperties.HorizontalScrollAxisRange)

        composeRule.setContent {
            var selectedKind by remember { mutableStateOf(BlockingRuleKind.SENDER) }
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        BlockingScreen(
                            state =
                                BlockingUiState(
                                    selectedTab = BlockingTab.BLOCK_RULES,
                                    contentState = BlockingContentState.Empty,
                                    activeOverlay =
                                        BlockingOverlayState.AddRule(
                                            draftRuleKind = selectedKind,
                                            draftPattern = "",
                                        ),
                                ),
                            onDraftRuleKindSelected = { selectedKind = it },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("add_block_rule_kind_group")
            .assertIsDisplayed()
            .assert(groupMatcher)
            .assert(noHorizontalScroll)

        val chipTops =
            BlockingRuleKind.entries.map { kind ->
                assertRuleKindChipRadioAndCollectTop(
                    kind = kind,
                    selectedKind = BlockingRuleKind.SENDER,
                    groupMatcher = groupMatcher,
                    radioMatcher = radioMatcher,
                )
            }
        assertTrue(
            "Expected BlockingRuleKind chips to wrap across multiple rows at 320dp / 200% font scale, tops=$chipTops",
            chipTops.distinct().size > 1,
        )

        composeRule.onNodeWithTag("draft_rule_type_REGEX").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("draft_rule_type_REGEX").assertIsSelected()
        composeRule.onNodeWithTag("draft_rule_type_SENDER").assertIsNotSelected()
    }

    @Test
    fun quarantinedMessageCard_deleteButtonUsesUnknownSenderFallbackWhenSenderBlank() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val unknownSender = context.getString(R.string.blocking_unknown_sender)
        val expectedUnknownDeleteCd =
            context.getString(R.string.blocking_delete_quarantined_cd_format, unknownSender)
        val expectedKnownDeleteCd =
            context.getString(R.string.blocking_delete_quarantined_cd_format, "VM-SPAM")
        val items =
            listOf(
                QuarantinedMessageItem(
                    smsId = "sms:empty",
                    senderAddress = "",
                    body = "Blank sender message",
                    timestampEpochMillis = 1_700_000_000_000L,
                    reason = QuarantineReason.Spam,
                ),
                QuarantinedMessageItem(
                    smsId = "sms:spaces",
                    senderAddress = "   ",
                    body = "Whitespace sender message",
                    timestampEpochMillis = 1_700_000_001_000L,
                    reason = QuarantineReason.UnknownSender,
                ),
                QuarantinedMessageItem(
                    smsId = "sms:known",
                    senderAddress = "VM-SPAM",
                    body = "Known sender message",
                    timestampEpochMillis = 1_700_000_002_000L,
                    reason = QuarantineReason.Spam,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.QUARANTINED,
                            quarantinedState = QuarantinedContentState.Populated(items),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        assertQuarantinedDeleteButton(smsId = "sms:empty", expectedContentDescription = expectedUnknownDeleteCd)
        assertQuarantinedDeleteButton(smsId = "sms:spaces", expectedContentDescription = expectedUnknownDeleteCd)
        assertQuarantinedDeleteButton(smsId = "sms:known", expectedContentDescription = expectedKnownDeleteCd)
    }
}
