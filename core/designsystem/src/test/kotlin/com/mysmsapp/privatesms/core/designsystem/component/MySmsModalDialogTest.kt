package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowDialog

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MySmsModalDialogTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `captures initial focus and dismisses on Escape when allowDismiss is true`() {
        var visible by mutableStateOf(true)
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                if (visible) {
                    MySmsModalDialog(
                        onDismissRequest = {
                            dismissCount += 1
                            visible = false
                        },
                        allowDismiss = true,
                        testTag = "modal_dialog_escape",
                    ) {
                        Text("Dialog body", modifier = Modifier.padding(16.dp))
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule
            .onNode(hasTestTag("modal_dialog_escape") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
            .assertIsFocused()

        composeRule.onNodeWithTag("modal_dialog_escape").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        assertFalse(visible)
        assertEquals(1, dismissCount)
    }

    @Test
    fun `dismisses on Back key when allowDismiss is true`() {
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                MySmsModalDialog(
                    onDismissRequest = { dismissCount += 1 },
                    allowDismiss = true,
                    testTag = "modal_dialog_back",
                ) {
                    Text("Dialog body", modifier = Modifier.padding(16.dp))
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("modal_dialog_back").performKeyInput {
            pressKey(Key.Back)
        }
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
    }

    @Test
    fun `blocks Escape and Back dismissal when allowDismiss is false`() {
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                MySmsModalDialog(
                    onDismissRequest = { dismissCount += 1 },
                    allowDismiss = false,
                    testTag = "modal_dialog_locked",
                ) {
                    Text("Mandatory action", modifier = Modifier.padding(16.dp))
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("modal_dialog_locked").performKeyInput {
            pressKey(Key.Escape)
            pressKey(Key.Back)
        }
        composeRule.waitForIdle()

        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("modal_dialog_locked").assertIsDisplayed()
    }

    @Test
    fun `supports fullScreen layout and propagates SecureFlagPolicy SecureOn`() {
        composeRule.setContent {
            MySmsTheme {
                MySmsModalDialog(
                    onDismissRequest = {},
                    fullScreen = true,
                    securePolicy = SecureFlagPolicy.SecureOn,
                    containerColor = Color.Black,
                    contentColor = Color.White,
                    testTag = "modal_dialog_fullscreen",
                ) {
                    Text("Full screen viewer", modifier = Modifier.padding(16.dp))
                }
            }
        }
        composeRule.waitForIdle()

        val bounds = composeRule.onNodeWithTag("modal_dialog_fullscreen").getUnclippedBoundsInRoot()
        assertTrue("Full screen dialog width should span viewport, was ${bounds.width}", bounds.width >= 350.dp)
        assertTrue("Full screen dialog height should span viewport, was ${bounds.height}", bounds.height >= 700.dp)

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("Expected active platform dialog", dialog)
        val flags = dialog.window?.attributes?.flags ?: 0
        assertTrue(
            "Expected FLAG_SECURE to be set on dialog window",
            (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )
    }
}
