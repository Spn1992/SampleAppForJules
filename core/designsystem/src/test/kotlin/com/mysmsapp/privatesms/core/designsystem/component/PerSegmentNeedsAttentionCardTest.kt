package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PerSegmentNeedsAttentionCardTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun retryingState_disablesButton_showsTaggedProgressIndicator_andUpdatesLabelAndContentDescription() {
        val item = SchedulePreviewFixtures.threePartHindiNeedsAttentionMessage()

        composeRule.setContent {
            MySmsTheme {
                PerSegmentNeedsAttentionCard(
                    item = item,
                    onRetryFailedPartsClick = {},
                    onEditOrCancelClick = {},
                    isRetrying = true,
                )
            }
        }
        composeRule.waitForIdle()

        val retryButton =
            composeRule.onNodeWithTag("${ScheduleStatusTestTags.RETRY_FAILED_PARTS_BUTTON_PREFIX}${item.scheduleUuid}")
        retryButton.assertIsDisplayed().assertIsNotEnabled()
        assertEquals(
            listOf("Retrying failed parts… for ${item.recipientTitle}"),
            retryButton.fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
        )
        composeRule
            .onNodeWithTag("${ScheduleStatusTestTags.RETRY_FAILED_PARTS_PROGRESS_TAG_PREFIX}${item.scheduleUuid}")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Retrying failed parts…").assertIsDisplayed()
    }

    @Test
    fun simBadgeLabel_trimsWhitespace() {
        val trimmedItem =
            SchedulePreviewFixtures
                .threePartHindiNeedsAttentionMessage()
                .copy(simBadgeLabel = "  Airtel SIM 1  ")

        composeRule.setContent {
            MySmsTheme {
                PerSegmentNeedsAttentionCard(
                    item = trimmedItem,
                    onRetryFailedPartsClick = {},
                    onEditOrCancelClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Airtel SIM 1").assertIsDisplayed()
        composeRule
            .onNodeWithTag("${ScheduleStatusTestTags.RETRY_FAILED_PARTS_BUTTON_PREFIX}${trimmedItem.scheduleUuid}")
            .assertIsEnabled()
    }

    @Test
    fun simBadgeLabel_omitsBlankValues() {
        val blankItem =
            SchedulePreviewFixtures
                .threePartHindiNeedsAttentionMessage()
                .copy(scheduleUuid = "blank-sim-uuid", simBadgeLabel = "   ")

        composeRule.setContent {
            MySmsTheme {
                PerSegmentNeedsAttentionCard(
                    item = blankItem,
                    onRetryFailedPartsClick = {},
                    onEditOrCancelClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(0, composeRule.onAllNodesWithText("   ").fetchSemanticsNodes().size)
    }

    @Test
    fun simBadgePill_acceptsCustomModifier() {
        composeRule.setContent {
            MySmsTheme {
                SimBadgePill(
                    label = "Jio SIM 2",
                    modifier = Modifier.testTag("custom_sim_badge"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_sim_badge").assertIsDisplayed()
        composeRule.onNodeWithText("Jio SIM 2").assertIsDisplayed()
    }
}
