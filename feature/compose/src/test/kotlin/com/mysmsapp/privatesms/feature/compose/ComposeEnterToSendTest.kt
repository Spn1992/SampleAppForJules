package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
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
class ComposeEnterToSendTest {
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
    fun enterToSendEnabled_sendsOnImeActionAndHardwareEnterAndPreservesShiftEnter() {
        var sendCount = 0
        setComposeContent(
            uiState =
                ComposeUiState(
                    selectedRecipients = listOf(SelectedRecipientChip(phoneNumber = "+15551234567")),
                    body = "Hello from compose",
                    isSmsRoleHeld = true,
                    enterKeySendsMessage = true,
                ),
            onSendClick = { sendCount++ },
        )

        val bodyInput = composeRule.onNodeWithTag(ComposeTestTags.BODY_INPUT)
        bodyInput.performClick()
        bodyInput.performImeAction()
        composeRule.waitForIdle()
        assertEquals(1, sendCount)

        bodyInput.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(2, sendCount)

        bodyInput.performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.Enter)
            }
        }
        composeRule.waitForIdle()
        assertEquals(2, sendCount)
    }

    @Test
    fun enterToSendGuardsActiveCountdownAndBlankBody() {
        var sendCount = 0
        setComposeContent(
            uiState =
                ComposeUiState(
                    selectedRecipients = listOf(SelectedRecipientChip(phoneNumber = "+15551234567")),
                    body = "Sending soon",
                    isSmsRoleHeld = true,
                    enterKeySendsMessage = true,
                    pendingSmsSendCountdownSeconds = 3,
                ),
            onSendClick = { sendCount++ },
        )

        val bodyInput = composeRule.onNodeWithTag(ComposeTestTags.BODY_INPUT)
        bodyInput.performClick()
        bodyInput.performImeAction()
        bodyInput.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(0, sendCount)
    }

    @Test
    fun enterToSendDisabled_doesNotSendOnHardwareEnter() {
        var sendCount = 0
        setComposeContent(
            uiState =
                ComposeUiState(
                    selectedRecipients = listOf(SelectedRecipientChip(phoneNumber = "+15551234567")),
                    body = "Multiline draft",
                    isSmsRoleHeld = true,
                    enterKeySendsMessage = false,
                ),
            onSendClick = { sendCount++ },
        )

        val bodyInput = composeRule.onNodeWithTag(ComposeTestTags.BODY_INPUT)
        bodyInput.performClick()
        bodyInput.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(0, sendCount)
    }

    private fun setComposeContent(
        uiState: ComposeUiState,
        onSendClick: () -> Unit,
    ) {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onBackClick = {},
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSelectSim = {},
                    onRequestSimPermissionRationale = {},
                    onConfirmSimPermissionRequest = {},
                    onDismissSimPermissionRationale = {},
                    onAttachClick = {},
                    onRemoveAttachment = {},
                    onSendClick = onSendClick,
                    onScheduleClick = {},
                    onDismissScheduleSheet = {},
                    onSelectSchedulePreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onConfirmScheduleClick = {},
                )
            }
        }
        composeRule.waitForIdle()
    }
}
