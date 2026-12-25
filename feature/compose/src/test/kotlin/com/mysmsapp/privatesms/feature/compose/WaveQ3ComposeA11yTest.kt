package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveQ3ComposeA11yTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun composeScreen_errorStatusBannerUsesAssertiveLiveRegion_andRetryButtonIsClickable() {
        var retryClicks = 0
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            isSmsRoleHeld = true,
                            recipients = "+919876543210",
                            body = "Hello",
                            statusMessage = "SMS send failed due to radio off",
                            isStatusError = true,
                            lastFailedAction = ComposeRetryAction.SEND,
                        ),
                    onBackClick = {},
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onPickContactClick = {},
                    onAllowContactsClick = {},
                    onOpenContactsSettingsClick = {},
                    onSelectContactSuggestion = {},
                    onOpenSystemContactsClick = {},
                    onAttachClick = {},
                    onAttachVisualMediaClick = {},
                    onAttachDocumentClick = {},
                    onRemoveAttachment = {},
                    onSelectSim = {},
                    onRequestSimPermissionRationale = {},
                    onRequestDefaultSmsRoleClick = {},
                    onSendClick = {},
                    onScheduleClick = {},
                    onRetryStatusActionClick = { retryClicks++ },
                    onDismissScheduleSheet = {},
                    onSelectSchedulePreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onConfirmScheduleClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.STATUS_BANNER)
            .assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(ComposeTestTags.STATUS_BANNER)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
            ).assertIsDisplayed()

        composeRule.onNodeWithTag(ComposeTestTags.STATUS_RETRY_BUTTON).performClick()
        assertEquals(1, retryClicks)
    }

    @Test
    fun composeScreen_scheduleSheetRendersInsideModalDialogAndDismissesOnEscape() {
        var dismissCount = 0
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            isSmsRoleHeld = true,
                            recipients = "+919876543210",
                            body = "Scheduled message",
                            showScheduleSheet = true,
                        ),
                    onBackClick = {},
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onPickContactClick = {},
                    onAllowContactsClick = {},
                    onOpenContactsSettingsClick = {},
                    onSelectContactSuggestion = {},
                    onOpenSystemContactsClick = {},
                    onAttachClick = {},
                    onAttachVisualMediaClick = {},
                    onAttachDocumentClick = {},
                    onRemoveAttachment = {},
                    onSelectSim = {},
                    onRequestSimPermissionRationale = {},
                    onRequestDefaultSmsRoleClick = {},
                    onSendClick = {},
                    onScheduleClick = {},
                    onRetryStatusActionClick = {},
                    onDismissScheduleSheet = { dismissCount++ },
                    onSelectSchedulePreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onConfirmScheduleClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNode(hasTestTag(ComposeTestTags.SCHEDULE_SHEET) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_SHEET).performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
    }

    @Test
    fun composeScreen_sendingIndicatorExposesAccessibleContentDescription() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            isSmsRoleHeld = true,
                            recipients = "+919876543210",
                            body = "Sending now",
                            isSending = true,
                        ),
                    onBackClick = {},
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onPickContactClick = {},
                    onAllowContactsClick = {},
                    onOpenContactsSettingsClick = {},
                    onSelectContactSuggestion = {},
                    onOpenSystemContactsClick = {},
                    onAttachClick = {},
                    onAttachVisualMediaClick = {},
                    onAttachDocumentClick = {},
                    onRemoveAttachment = {},
                    onSelectSim = {},
                    onRequestSimPermissionRationale = {},
                    onRequestDefaultSmsRoleClick = {},
                    onSendClick = {},
                    onScheduleClick = {},
                    onRetryStatusActionClick = {},
                    onDismissScheduleSheet = {},
                    onSelectSchedulePreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onConfirmScheduleClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_LOADING_INDICATOR, useUnmergedTree = true)
            .assertContentDescriptionEquals("Sending message")
    }
}
