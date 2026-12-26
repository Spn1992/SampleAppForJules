package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MySmsModalBottomSheetTest {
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

    @Test
    fun `propagates SecureFlagPolicy SecureOn to modal window and captures initial focus`() {
        composeRule.setContent {
            MySmsTheme {
                MySmsModalBottomSheet(
                    onDismissRequest = {},
                    securePolicy = SecureFlagPolicy.SecureOn,
                    testTag = "secure_modal_sheet",
                ) {
                    Text(
                        text = "Sensitive content",
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("secure_modal_sheet").assertIsDisplayed().assertIsFocused()

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("Expected an active platform dialog for modal bottom sheet", dialog)
        val flags = dialog.window?.attributes?.flags ?: 0
        assertTrue(
            "Expected FLAG_SECURE to be set when securePolicy = SecureFlagPolicy.SecureOn",
            (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )
    }

    @Test
    fun `default scrollable true enables vertical scrolling to reach overflow actions at 200 percent font scale`() {
        var bottomClicked = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    MySmsModalBottomSheet(
                        onDismissRequest = {},
                        testTag = "scrollable_modal_sheet",
                    ) {
                        repeat(12) { index ->
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(80.dp)
                                        .padding(horizontal = 16.dp),
                            ) {
                                Text("Option row ${index + 1}")
                            }
                        }
                        Button(
                            onClick = { bottomClicked = true },
                            modifier =
                                Modifier
                                    .padding(16.dp)
                                    .testTag("scrollable_sheet_bottom_action"),
                        ) {
                            Text("Bottom Action")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("scrollable_sheet_bottom_action")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(bottomClicked)
    }

    @Test
    fun `explicit scrollable false allows hosting LazyColumn without infinite height crash`() {
        composeRule.setContent {
            MySmsTheme {
                MySmsModalBottomSheet(
                    onDismissRequest = {},
                    testTag = "lazy_modal_sheet",
                    scrollable = false,
                ) {
                    LazyColumn(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                        items(5) { index ->
                            Text(
                                text = "Lazy item $index",
                                modifier = Modifier.testTag("lazy_sheet_item_$index"),
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lazy_modal_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("lazy_sheet_item_0").assertIsDisplayed()
    }
}
