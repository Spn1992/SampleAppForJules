package com.mysmsapp.privatesms.feature.scheduler

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
class WaveN758SchedulerStatusBannerLiveRegionSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun schedulerStatusBanner_isolatesLiveRegionFromDismissButton() {
        var dismissClicks = 0
        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            statusMessageDisplay = SchedulerStatusMessage.Cancelled,
                        ),
                    onDismissStatusMessage = { dismissClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("scheduler_status_banner")
            .assertDoesNotExist()

        composeRule
            .onNodeWithTag(SchedulerTestTags.SNACKBAR_HOST)
            .assertIsDisplayed()

        val liveNode =
            composeRule
                .onNodeWithText("Scheduled message cancelled.")
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(liveNode.hasNoClickableDescendants())
    }

    private fun SemanticsNode.hasNoClickableDescendants(): Boolean =
        children.all { child ->
            SemanticsActions.OnClick !in child.config && child.hasNoClickableDescendants()
        }
}
