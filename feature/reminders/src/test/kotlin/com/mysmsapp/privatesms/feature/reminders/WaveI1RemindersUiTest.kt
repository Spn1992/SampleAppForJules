package com.mysmsapp.privatesms.feature.reminders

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
class WaveI1RemindersUiTest {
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
    fun remindersScreen_showsExplicitLoadingIndicatorWhenIsLoadingTrue() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(isLoading = true),
                )
            }
        }

        composeRule.onNodeWithTag(RemindersTestTags.LOADING_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.EMPTY_STATE).assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h360dp-xxhdpi")
    fun reminderEditorBottomSheet_isScrollableAndDismissesOnBackPress() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(isLoading = false),
                )
            }
        }

        composeRule.onNodeWithTag("reminders_new_reminder_fab").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNode(hasTestTag("new_reminder_sheet") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag("new_reminder_repeat_alerts_toggle")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag("new_reminder_save_button")
            .assertIsDisplayed()

        composeRule.onNodeWithTag("new_reminder_sheet").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_sheet").assertDoesNotExist()
    }
}
