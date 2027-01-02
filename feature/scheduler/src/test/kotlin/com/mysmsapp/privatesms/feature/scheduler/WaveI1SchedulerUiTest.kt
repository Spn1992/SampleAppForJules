package com.mysmsapp.privatesms.feature.scheduler

import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveI1SchedulerUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<android.app.Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun schedulerScreen_showsExplicitLoadingIndicatorWhenIsLoadingTrue() {
        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state = SchedulerUiState(isLoading = true),
                )
            }
        }

        composeRule.onNodeWithTag("scheduler_loading_state").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduler_empty_state_card").assertDoesNotExist()
    }

    @Test
    fun schedulerScreen_showsExclusiveErrorPlaceholderWithRetryOnStreamLoadFailure() {
        var retried = false
        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = false,
                            hasLoadError = true,
                            errorMessageRes = R.string.scheduler_error_load,
                            canRetryError = true,
                        ),
                    onRetryErrorClick = { retried = true },
                )
            }
        }

        composeRule.onNodeWithTag("scheduler_error_state").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduler_error_state_retry_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("Expected Retry button in error placeholder to invoke onRetryErrorClick", retried)
        composeRule.onNodeWithTag("scheduler_empty_state_card").assertDoesNotExist()
        composeRule.onNodeWithTag("scheduler_loading_state").assertDoesNotExist()
        composeRule.onNodeWithTag("scheduler_error_banner").assertDoesNotExist()
    }

    @Test
    fun schedulerScreen_hidesLoadingPlaceholderWhenPopulatedItemsExist() {
        val item =
            ScheduledQueueItemUiModel(
                scheduleUuid = "populated-loading-1",
                recipientTitle = "Rohan Sharma",
                timingSubtitle = "Tomorrow, 8:30 AM",
            )
        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = true,
                            scheduledItems = listOf(item),
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("scheduled_queue_card_populated-loading-1").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduler_loading_state").assertDoesNotExist()
        composeRule.onNodeWithTag("scheduler_empty_state_card").assertDoesNotExist()
    }

    @Test
    fun schedulerScreen_keepsLoadedItemsAndShowsErrorBannerWhenStreamFailsAfterLoad() {
        val item =
            ScheduledQueueItemUiModel(
                scheduleUuid = "populated-error-1",
                recipientTitle = "Maa",
                timingSubtitle = "Today, 6:00 PM",
            )
        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = false,
                            hasLoadError = true,
                            errorMessageRes = R.string.scheduler_error_load,
                            canRetryError = true,
                            scheduledItems = listOf(item),
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("scheduler_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduled_queue_card_populated-error-1").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduler_error_state").assertDoesNotExist()
        composeRule.onNodeWithTag("scheduler_empty_state_card").assertDoesNotExist()
        composeRule.onNodeWithTag("scheduler_loading_state").assertDoesNotExist()
    }

    @Test
    fun schedulerScreen_showsErrorBannerAndHidesEmptyStateWhenErrorMessageSetWithoutHasLoadError() {
        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = false,
                            hasLoadError = false,
                            errorMessage = "Unable to refresh scheduled messages.",
                            canRetryError = true,
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("scheduler_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduler_empty_state_card").assertDoesNotExist()
        composeRule.onNodeWithTag("scheduler_error_state").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h320dp-xxhdpi")
    fun scheduledMessageActionSheet_isScrollableAndHandlesBackPress() {
        var dismissed = false
        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target =
                        ScheduledMessageActionSheetTarget(
                            scheduleUuid = "uuid-1",
                            recipientTitle = "Rohan Sharma",
                            scheduleSubtitle = "Tomorrow, 8:30 AM",
                            bodyText = "See you tomorrow",
                        ),
                    onDismiss = { dismissed = true },
                    onConfirmCancel = {},
                )
            }
        }

        composeRule
            .onNode(hasTestTag(ScheduledMessageActionSheetTestTags.SHEET) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.DISMISS_BUTTON)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW)
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SHEET).performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertTrue("Escape/Back press must dismiss ScheduledMessageActionSheet", dismissed)
    }
}
