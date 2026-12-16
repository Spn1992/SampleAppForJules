package com.mysmsapp.privatesms.feature.compose

import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveI1ComposeRecoveryAndDialogsTest {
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
    fun roleWarningBanner_showsDefaultSmsRecoveryActionAndInvokesCallback() {
        var requestedRole = false
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "+919876543210",
                            body = "Hello",
                            isSmsRoleHeld = false,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onRequestDefaultSmsRoleClick = { requestedRole = true },
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.ROLE_WARNING_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.REQUEST_ROLE_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("Role recovery button must invoke callback", requestedRole)
    }

    @Test
    fun statusBanner_surfacesErrorWithRetryActionAndInvokesRetryCallback() {
        var retryCount = 0
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "+919876543210",
                            body = "Hello",
                            isSmsRoleHeld = true,
                            statusMessage = "Message failed to send. Saved in failed messages for retry.",
                            isStatusError = true,
                            lastFailedAction = ComposeRetryAction.SEND,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onRetryStatusActionClick = { retryCount += 1 },
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.STATUS_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.STATUS_RETRY_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, retryCount)
    }

    @Test
    fun sendButton_showsLoadingIndicatorWhileSending() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "+919876543210",
                            body = "Hello",
                            isSmsRoleHeld = true,
                            isSending = true,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(ComposeTestTags.SEND_LOADING_INDICATOR, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun multiNumberContactDialog_scrollsLongOptionList() {
        val choices =
            (0 until 12).map { idx ->
                ContactSummary(
                    lookupKey = "contact_$idx",
                    displayName = "Aarav Sharma",
                    phoneNumber = "+9198765432${idx.toString().padStart(2, '0')}",
                    phoneTypeLabel = "Mobile $idx",
                )
            }
        var selectedNumber: String? = null
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            multiNumberContactChoices = choices,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onSelectMultiNumberContact = { selectedNumber = it.phoneNumber },
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.MULTI_NUMBER_PICKER_DIALOG).assertIsDisplayed()
        assertTrue(
            "Multi-number picker dialog must be scrollable",
            composeRule.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty(),
        )
        composeRule
            .onNodeWithTag("compose_multi_number_option_11")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals("+919876543211", selectedNumber)
    }
}
