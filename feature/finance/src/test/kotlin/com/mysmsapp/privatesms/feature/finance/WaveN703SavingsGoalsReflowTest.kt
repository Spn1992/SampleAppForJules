package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN703SavingsGoalsReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun passbookSavingsGoalsCard_wrapsHeaderAmountsAndActionsAt320dpAnd200PercentScale() {
        val progress = sampleSavingsGoalProgress()

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalsCard(
                    goalProgresses = listOf(progress),
                    hideBalances = false,
                    onAddGoalClick = {},
                    onContributeClick = {},
                    onEditGoalClick = {},
                    onToggleArchiveGoal = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertWithin320dp(PassbookSavingsGoalsTestTags.SECTION_HEADING, requireMinTouchTarget = false)
        assertWithin320dp(PassbookSavingsGoalsTestTags.ADD_GOAL_BUTTON)
        assertWithin320dp(PassbookSavingsGoalsTestTags.archiveButton("goal-n703"))
        assertWithin320dp(PassbookSavingsGoalsTestTags.editButton("goal-n703"))
        assertWithin320dp(PassbookSavingsGoalsTestTags.contributeButton("goal-n703"))

        val pctBounds =
            composeRule
                .onNodeWithText("25%")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Expected percentage within 320dp ($pctBounds)", pctBounds.right <= 321.dp)
    }

    private fun assertWithin320dp(
        tag: String,
        requireMinTouchTarget: Boolean = true,
    ) {
        val node = composeRule.onNodeWithTag(tag).assertIsDisplayed()
        if (requireMinTouchTarget) {
            node.assertHeightIsAtLeast(48.dp)
        }
        val bounds = node.getUnclippedBoundsInRoot()
        assertTrue("Expected $tag within 320dp ($bounds)", bounds.right <= 321.dp)
    }

    private fun sampleSavingsGoalProgress(): PassbookSavingsGoalProgress {
        val now = 1_770_000_000_000L
        val goal =
            PassbookSavingsGoal(
                goalId = "goal-n703",
                name = "Emergency Reserve Fund",
                targetAmountPaise = 50_000_000L,
                targetDateEpochMillis = now + 90L * 86_400_000L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val contribution =
            PassbookSavingsGoalContribution(
                contributionId = "contrib-1",
                goalId = "goal-n703",
                amountPaise = 12_500_000L,
                occurredAtEpochMillis = now,
            )
        return PassbookSavingsGoalCalculator.evaluateAll(listOf(goal), listOf(contribution), now, ZoneOffset.UTC).single()
    }
}
