package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import android.view.KeyEvent as AndroidKeyEvent

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MediaLightboxAccessibilityHelpersTest {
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
    fun `rejects unmodified character zoom keys and Shift-only combinations`() {
        val allZoomKeyCodes =
            listOf(
                AndroidKeyEvent.KEYCODE_PLUS,
                AndroidKeyEvent.KEYCODE_EQUALS,
                AndroidKeyEvent.KEYCODE_NUMPAD_ADD,
                AndroidKeyEvent.KEYCODE_MINUS,
                AndroidKeyEvent.KEYCODE_NUMPAD_SUBTRACT,
                AndroidKeyEvent.KEYCODE_0,
                AndroidKeyEvent.KEYCODE_NUMPAD_0,
            )
        var invocations = 0

        for (keyCode in allZoomKeyCodes) {
            val bareEvent = keyEvent(keyCode = keyCode, metaState = 0)
            assertFalse(
                "Bare keyCode $keyCode must be rejected",
                handleLightboxZoomShortcutKeyEvent(
                    event = bareEvent,
                    isLoaded = true,
                    onZoomIn = { invocations++ },
                    onZoomOut = { invocations++ },
                    onResetZoom = { invocations++ },
                ),
            )

            val shiftOnlyEvent = keyEvent(keyCode = keyCode, metaState = AndroidKeyEvent.META_SHIFT_ON)
            assertFalse(
                "Shift-only keyCode $keyCode must be rejected",
                handleLightboxZoomShortcutKeyEvent(
                    event = shiftOnlyEvent,
                    isLoaded = true,
                    onZoomIn = { invocations++ },
                    onZoomOut = { invocations++ },
                    onResetZoom = { invocations++ },
                ),
            )
        }
        assertEquals(0, invocations)
    }

    @Test
    fun `accepts Ctrl Alt and Meta modifiers for all zoom and reset keys`() {
        val modifiers =
            listOf(
                AndroidKeyEvent.META_CTRL_ON,
                AndroidKeyEvent.META_ALT_ON,
                AndroidKeyEvent.META_META_ON,
                AndroidKeyEvent.META_CTRL_ON or AndroidKeyEvent.META_SHIFT_ON,
            )
        val zoomInCodes =
            listOf(
                AndroidKeyEvent.KEYCODE_PLUS,
                AndroidKeyEvent.KEYCODE_EQUALS,
                AndroidKeyEvent.KEYCODE_NUMPAD_ADD,
            )
        val zoomOutCodes =
            listOf(
                AndroidKeyEvent.KEYCODE_MINUS,
                AndroidKeyEvent.KEYCODE_NUMPAD_SUBTRACT,
            )
        val resetCodes =
            listOf(
                AndroidKeyEvent.KEYCODE_0,
                AndroidKeyEvent.KEYCODE_NUMPAD_0,
            )

        var zoomInCount = 0
        var zoomOutCount = 0
        var resetCount = 0
        val dispatch: (Int, Int) -> Boolean = { code, modifier ->
            handleLightboxZoomShortcutKeyEvent(
                event = keyEvent(code, modifier),
                isLoaded = true,
                onZoomIn = { zoomInCount++ },
                onZoomOut = { zoomOutCount++ },
                onResetZoom = { resetCount++ },
            )
        }

        for (modifier in modifiers) {
            zoomInCodes.forEach { code -> assertTrue(dispatch(code, modifier)) }
            zoomOutCodes.forEach { code -> assertTrue(dispatch(code, modifier)) }
            resetCodes.forEach { code -> assertTrue(dispatch(code, modifier)) }
        }

        assertEquals(modifiers.size * zoomInCodes.size, zoomInCount)
        assertEquals(modifiers.size * zoomOutCodes.size, zoomOutCount)
        assertEquals(modifiers.size * resetCodes.size, resetCount)
    }

    @Test
    fun `ignores KeyUp events unloaded state and non-zoom keys even with modifiers`() {
        var invocations = 0

        assertFalse(
            handleLightboxZoomShortcutKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_PLUS, AndroidKeyEvent.META_CTRL_ON, AndroidKeyEvent.ACTION_UP),
                isLoaded = true,
                onZoomIn = { invocations++ },
                onZoomOut = { invocations++ },
                onResetZoom = { invocations++ },
            ),
        )
        assertFalse(
            handleLightboxZoomShortcutKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_PLUS, AndroidKeyEvent.META_CTRL_ON),
                isLoaded = false,
                onZoomIn = { invocations++ },
                onZoomOut = { invocations++ },
                onResetZoom = { invocations++ },
            ),
        )
        assertFalse(
            handleLightboxZoomShortcutKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_A, AndroidKeyEvent.META_CTRL_ON),
                isLoaded = true,
                onZoomIn = { invocations++ },
                onZoomOut = { invocations++ },
                onResetZoom = { invocations++ },
            ),
        )
        assertEquals(0, invocations)
    }

    @Test
    fun `focus controller transfers from ZoomIn to ZoomOut or close fallback when canZoomIn becomes false`() {
        var isZoomed by mutableStateOf(true)
        var canZoomIn by mutableStateOf(true)

        withNonTouchMode {
            setFocusHarnessContent(isZoomed = { isZoomed }, canZoomIn = { canZoomIn })

            // Case 1: ZoomIn disables while zoomed -> moves to ZoomOut
            composeRule.onNodeWithTag("zoom_in").requestFocus()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("zoom_in").assertIsFocused()

            canZoomIn = false
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("zoom_out").assertIsFocused()

            // Case 2: ZoomIn disables while NOT zoomed -> falls back to Close
            isZoomed = false
            canZoomIn = true
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("zoom_in").requestFocus()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("zoom_in").assertIsFocused()

            canZoomIn = false
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("close").assertIsFocused()
        }
    }

    @Test
    fun `focus controller transfers from ZoomOut ResetZoom and pan controls to ZoomIn or close fallback`() {
        var isZoomed by mutableStateOf(true)
        var canZoomIn by mutableStateOf(true)

        withNonTouchMode {
            setFocusHarnessContent(isZoomed = { isZoomed }, canZoomIn = { canZoomIn })

            val zoomedControlTags =
                listOf("zoom_out", "zoom_reset", "pan_left", "pan_up", "pan_down", "pan_right")
            for (tag in zoomedControlTags) {
                isZoomed = true
                canZoomIn = true
                composeRule.waitForIdle()

                composeRule.onNodeWithTag(tag).requestFocus()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag(tag).assertIsFocused()

                isZoomed = false
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("zoom_in").assertIsFocused()
            }

            // Fallback to close button when isZoomed becomes false and canZoomIn is also false
            isZoomed = true
            canZoomIn = false
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("zoom_out").requestFocus()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("zoom_out").assertIsFocused()

            isZoomed = false
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("close").assertIsFocused()
        }
    }

    private fun setFocusHarnessContent(
        isZoomed: () -> Boolean,
        canZoomIn: () -> Boolean,
    ) {
        composeRule.setContent {
            MySmsTheme {
                FocusHarnessDialog(isZoomed = isZoomed(), canZoomIn = canZoomIn())
            }
        }
        composeRule.waitForIdle()
    }

    @Composable
    private fun FocusHarnessDialog(
        isZoomed: Boolean,
        canZoomIn: Boolean,
    ) {
        MySmsModalDialog(
            onDismissRequest = {},
            fullScreen = true,
        ) {
            val closeRequester = remember { FocusRequester() }
            val controller =
                rememberLightboxZoomFocusController(
                    isZoomed = isZoomed,
                    canZoomIn = canZoomIn,
                    closeButtonFocusRequester = closeRequester,
                )
            Row {
                IconButton(
                    onClick = {},
                    modifier =
                        Modifier
                            .focusRequester(closeRequester)
                            .size(48.dp)
                            .testTag("close"),
                ) { Text("X") }

                IconButton(
                    onClick = {},
                    enabled = isZoomed,
                    modifier =
                        Modifier
                            .focusRequester(controller.zoomOutFocusRequester)
                            .onFocusChanged { controller.onFocusChanged(LightboxZoomControl.ZoomOut, it.isFocused) }
                            .size(48.dp)
                            .testTag("zoom_out"),
                ) { Text("-") }

                IconButton(
                    onClick = {},
                    enabled = isZoomed,
                    modifier =
                        Modifier
                            .focusRequester(controller.resetZoomFocusRequester)
                            .onFocusChanged { controller.onFocusChanged(LightboxZoomControl.ResetZoom, it.isFocused) }
                            .size(48.dp)
                            .testTag("zoom_reset"),
                ) { Text("0") }

                IconButton(
                    onClick = {},
                    enabled = canZoomIn,
                    modifier =
                        Modifier
                            .focusRequester(controller.zoomInFocusRequester)
                            .onFocusChanged { controller.onFocusChanged(LightboxZoomControl.ZoomIn, it.isFocused) }
                            .size(48.dp)
                            .testTag("zoom_in"),
                ) { Text("+") }

                if (isZoomed) {
                    IconButton(
                        onClick = {},
                        modifier =
                            Modifier
                                .focusRequester(controller.panLeftFocusRequester)
                                .onFocusChanged { controller.onFocusChanged(LightboxZoomControl.PanLeft, it.isFocused) }
                                .size(48.dp)
                                .testTag("pan_left"),
                    ) { Text("L") }
                    IconButton(
                        onClick = {},
                        modifier =
                            Modifier
                                .focusRequester(controller.panUpFocusRequester)
                                .onFocusChanged { controller.onFocusChanged(LightboxZoomControl.PanUp, it.isFocused) }
                                .size(48.dp)
                                .testTag("pan_up"),
                    ) { Text("U") }
                    IconButton(
                        onClick = {},
                        modifier =
                            Modifier
                                .focusRequester(controller.panDownFocusRequester)
                                .onFocusChanged { controller.onFocusChanged(LightboxZoomControl.PanDown, it.isFocused) }
                                .size(48.dp)
                                .testTag("pan_down"),
                    ) { Text("D") }
                    IconButton(
                        onClick = {},
                        modifier =
                            Modifier
                                .focusRequester(controller.panRightFocusRequester)
                                .onFocusChanged { controller.onFocusChanged(LightboxZoomControl.PanRight, it.isFocused) }
                                .size(48.dp)
                                .testTag("pan_right"),
                    ) { Text("R") }
                }
            }
        }
    }

    private fun keyEvent(
        keyCode: Int,
        metaState: Int,
        action: Int = AndroidKeyEvent.ACTION_DOWN,
    ): KeyEvent = KeyEvent(AndroidKeyEvent(0L, 0L, action, keyCode, 0, metaState))

    private inline fun withNonTouchMode(block: () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.setInTouchMode(false)
        try {
            block()
        } finally {
            instrumentation.setInTouchMode(true)
        }
    }
}
