package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class UnsavedChangesDiscardDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun unsavedChangesDiscardDialog_rendersAccessibleDefaultsAndInvokesCallbacks() {
        var confirmClicks = 0
        var keepClicks = 0

        composeRule.setContent {
            MySmsTheme {
                UnsavedChangesDiscardDialog(
                    onConfirmDiscard = { confirmClicks++ },
                    onKeepEditing = { keepClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Discard unsaved changes?")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Your unsaved edits will be lost if you leave now.")
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(UnsavedChangesDiscardDialogTestTags.CONFIRM_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, confirmClicks)

        composeRule
            .onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DISMISS_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, keepClicks)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun rememberDiscardGuardedSheetState_blocksSwipeDismissWhenDirtyAndAllowsWhenClean() {
        var dirty by mutableStateOf(true)
        var discardRequests = 0
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                val sheetState =
                    rememberDiscardGuardedSheetState(
                        hasUnsavedChanges = dirty,
                        onRequestDiscardConfirm = { discardRequests++ },
                    )
                MySmsModalBottomSheet(
                    onDismissRequest = { dismissCount++ },
                    sheetState = sheetState,
                    testTag = "guarded_sheet",
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(240.dp),
                    ) {
                        Text("Guarded Sheet Content")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Swipe down while dirty -> blocked, triggers discard confirmation instead of dismissing
        composeRule.onNodeWithTag("guarded_sheet").performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        assertEquals(1, discardRequests)
        assertEquals(0, dismissCount)
        composeRule.onNodeWithText("Guarded Sheet Content").assertIsDisplayed()

        // Mark clean and swipe down -> dismisses immediately without requesting discard confirm
        dirty = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("guarded_sheet").performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        assertEquals(1, discardRequests)
        assertEquals(1, dismissCount)
    }
}
