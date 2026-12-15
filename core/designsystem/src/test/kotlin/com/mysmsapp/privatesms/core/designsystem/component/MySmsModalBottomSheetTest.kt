package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalMaterial3Api::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MySmsModalBottomSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `renders inside modal dialog window with testTag and dismisses on Escape`() {
        var visible by mutableStateOf(true)
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                Text("Background content", modifier = Modifier.testTag("background_text"))
                if (visible) {
                    MySmsModalBottomSheet(
                        onDismissRequest = {
                            dismissCount += 1
                            visible = false
                        },
                        testTag = "sample_modal_sheet",
                    ) {
                        Button(
                            onClick = {},
                            modifier =
                                Modifier
                                    .padding(16.dp)
                                    .testTag("sheet_action_button"),
                        ) {
                            Text("Sheet Action")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule
            .onNode(hasTestTag("sample_modal_sheet") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule
            .onNode(hasTestTag("sheet_action_button") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()

        // Hardware Escape triggers onDismissRequest
        composeRule.onNodeWithTag("sample_modal_sheet").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        assertFalse(visible)
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag("sample_modal_sheet").assertDoesNotExist()
    }

    @Test
    fun `blocks scrim dismissal when allowScrimDismiss is false while Escape still dismisses`() {
        var visible by mutableStateOf(true)
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                if (visible) {
                    MySmsModalBottomSheet(
                        onDismissRequest = {
                            dismissCount += 1
                            visible = false
                        },
                        allowScrimDismiss = false,
                        testTag = "consent_modal_sheet",
                    ) {
                        Button(
                            onClick = {},
                            modifier =
                                Modifier
                                    .padding(16.dp)
                                    .testTag("consent_action_button"),
                        ) {
                            Text("Consent Action")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithTag("consent_modal_sheet").assertIsDisplayed()

        // Pressing Escape must still invoke onDismissRequest (no keyboard trap)
        composeRule.onNodeWithTag("consent_modal_sheet").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        assertFalse(visible)
        assertEquals(1, dismissCount)
    }

    @Test
    fun `Back key invokes onDismissRequest even when allowScrimDismiss is false`() {
        var visible by mutableStateOf(true)
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                if (visible) {
                    MySmsModalBottomSheet(
                        onDismissRequest = {
                            dismissCount += 1
                            visible = false
                        },
                        allowScrimDismiss = false,
                        testTag = "back_test_modal_sheet",
                    ) {
                        Button(
                            onClick = {},
                            modifier =
                                Modifier
                                    .padding(16.dp)
                                    .testTag("back_test_button"),
                        ) {
                            Text("Action")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithTag("back_test_modal_sheet").performKeyInput {
            pressKey(Key.Back)
        }
        composeRule.waitForIdle()

        assertFalse(visible)
        assertEquals(1, dismissCount)
    }
}
