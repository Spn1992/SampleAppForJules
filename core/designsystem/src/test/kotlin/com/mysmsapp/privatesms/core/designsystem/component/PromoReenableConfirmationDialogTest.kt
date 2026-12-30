package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PromoReenableConfirmationDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun stopSmsSentMode_explainsCarrierStopNotRevoked_andMeetsTouchTargets() {
        var confirmCount = 0
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                PromoReenableConfirmationDialog(
                    senderAddress = "56161",
                    mode = PromoOptOutMode.STOP_SMS_SENT,
                    onConfirm = { confirmCount += 1 },
                    onDismiss = { dismissCount += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PromoReenableDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PromoReenableDialogTestTags.BODY)
            .assertIsDisplayed()
            .assertTextContains("56161", substring = true)
            .assertTextContains("does not revoke the carrier STOP SMS", substring = true)

        composeRule
            .onNodeWithTag(PromoReenableDialogTestTags.CANCEL_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, dismissCount)
        assertEquals(0, confirmCount)

        composeRule
            .onNodeWithTag(PromoReenableDialogTestTags.CONFIRM_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, confirmCount)
    }

    @Test
    fun localPromoMuteMode_showsLocalMuteCopy_andBusyDisablesButtons() {
        var confirmCount = 0
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                PromoReenableConfirmationDialog(
                    senderAddress = "VM-SWIGGY-P",
                    mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                    isBusy = true,
                    onConfirm = { confirmCount += 1 },
                    onDismiss = { dismissCount += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PromoReenableDialogTestTags.BODY)
            .assertIsDisplayed()
            .assertTextContains("VM-SWIGGY-P", substring = true)
            .assertTextContains("muted locally", substring = true)
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.CANCEL_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.CONFIRM_BUTTON).assertIsNotEnabled()
        assertEquals(0, confirmCount)
        assertEquals(0, dismissCount)
    }
}
