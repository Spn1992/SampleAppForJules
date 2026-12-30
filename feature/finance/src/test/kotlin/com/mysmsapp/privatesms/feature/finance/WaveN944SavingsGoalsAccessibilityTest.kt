package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN944SavingsGoalsAccessibilityTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun savingsGoalButtons_exposeLabelFirstGoalContextAndOmitOverrideWhenNameBlank() {
        val activeProgress = sampleProgress(goalId = "g-active", name = "Emergency Fund", isArchived = false)
        val blankNameProgress = sampleProgress(goalId = "g-blank", name = "   ", isArchived = false)
        val archivedProgress = sampleProgress(goalId = "g-archived", name = "Vacation", isArchived = true)

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalsCard(
                    goalProgresses = listOf(activeProgress, blankNameProgress, archivedProgress),
                    hideBalances = false,
                    onAddGoalClick = {},
                    onContributeClick = {},
                    onEditGoalClick = {},
                    onToggleArchiveGoal = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.archiveButton("g-active"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Archive")
            .assertContentDescriptionEquals("Archive, Emergency Fund")
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.contributeButton("g-active"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Contribute")
            .assertContentDescriptionEquals("Contribute, Emergency Fund")

        val blankArchive = composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.archiveButton("g-blank")).fetchSemanticsNode()
        val blankContribute = composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.contributeButton("g-blank")).fetchSemanticsNode()
        assertNull(blankArchive.config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(blankContribute.config.getOrNull(SemanticsProperties.ContentDescription))

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.ARCHIVED_TOGGLE).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.archiveButton("g-archived"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Unarchive")
            .assertContentDescriptionEquals("Unarchive, Vacation")

        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun emptyState_exposesPoliteLiveRegionAndKeepsAddButtonOutsideMergedStatus() {
        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalsCard(
                    goalProgresses = emptyList(),
                    hideBalances = false,
                    onAddGoalClick = {},
                    onContributeClick = {},
                    onEditGoalClick = {},
                    onToggleArchiveGoal = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EMPTY_STATE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val statusNode =
            composeRule
                .onNode(
                    hasAnyAncestor(hasTestTag(PassbookSavingsGoalsTestTags.EMPTY_STATE)) and
                        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
                ).assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(statusNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.ADD_GOAL_BUTTON)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun archivedOnlyEmptyState_exposesPoliteLiveRegion() {
        val archivedProgress = sampleProgress(goalId = "g-only-arch", name = "Old Car Fund", isArchived = true)

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalsCard(
                    goalProgresses = listOf(archivedProgress),
                    hideBalances = false,
                    onAddGoalClick = {},
                    onContributeClick = {},
                    onEditGoalClick = {},
                    onToggleArchiveGoal = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.ARCHIVED_ONLY_EMPTY_STATE)
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    private fun SemanticsNode.hasNoClickableDescendants(): Boolean =
        children.all { child ->
            SemanticsActions.OnClick !in child.config && child.hasNoClickableDescendants()
        }

    private fun sampleProgress(
        goalId: String,
        name: String,
        isArchived: Boolean,
    ): PassbookSavingsGoalProgress {
        val now = 1_770_000_000_000L
        val goal =
            PassbookSavingsGoal(
                goalId = goalId,
                name = name,
                targetAmountPaise = 5_000_000L,
                isArchived = isArchived,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        return PassbookSavingsGoalCalculator.evaluateAll(listOf(goal), emptyList(), now, ZoneOffset.UTC).single()
    }
}
