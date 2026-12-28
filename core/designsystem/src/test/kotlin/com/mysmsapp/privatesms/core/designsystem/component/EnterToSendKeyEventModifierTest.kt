package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class EnterToSendKeyEventModifierTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun disabled_returnsModifierUnchangedAndDoesNotInterceptEnterOrNumPadEnter() {
        val baseModifier = Modifier.testTag(INPUT_TAG)
        val resultModifier =
            baseModifier.enterToSendKeyEvent(
                enabled = false,
                canSend = true,
                onSendClick = {},
            )
        assertSame(baseModifier, resultModifier)

        var sendCount = 0
        val unconsumedEvents = mutableListOf<Pair<Key, KeyEventType>>()
        setFocusableTarget(
            enabled = false,
            canSend = true,
            onSendClick = { sendCount++ },
            unconsumedEvents = unconsumedEvents,
        )

        val target = composeRule.onNodeWithTag(INPUT_TAG)
        target.performKeyInput {
            pressKey(Key.Enter)
            pressKey(Key.NumPadEnter)
        }
        composeRule.waitForIdle()

        assertEquals(0, sendCount)
        assertEquals(
            listOf(
                Key.Enter to KeyEventType.KeyDown,
                Key.Enter to KeyEventType.KeyUp,
                Key.NumPadEnter to KeyEventType.KeyDown,
                Key.NumPadEnter to KeyEventType.KeyUp,
            ),
            unconsumedEvents,
        )
    }

    @Test
    fun enabledAndCanSend_consumesKeyDownWithoutSendingAndSendsOnceOnKeyUpForEnter() {
        var sendCount = 0
        val unconsumedEvents = mutableListOf<Pair<Key, KeyEventType>>()
        setFocusableTarget(
            enabled = true,
            canSend = true,
            onSendClick = { sendCount++ },
            unconsumedEvents = unconsumedEvents,
        )

        val target = composeRule.onNodeWithTag(INPUT_TAG)
        target.performKeyInput { keyDown(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(0, sendCount)
        assertTrue(unconsumedEvents.isEmpty())

        target.performKeyInput { keyUp(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(1, sendCount)
        assertTrue(unconsumedEvents.isEmpty())
    }

    @Test
    fun enabledAndCanSend_consumesKeyDownWithoutSendingAndSendsOnceOnKeyUpForNumPadEnter() {
        var sendCount = 0
        val unconsumedEvents = mutableListOf<Pair<Key, KeyEventType>>()
        setFocusableTarget(
            enabled = true,
            canSend = true,
            onSendClick = { sendCount++ },
            unconsumedEvents = unconsumedEvents,
        )

        val target = composeRule.onNodeWithTag(INPUT_TAG)
        target.performKeyInput { keyDown(Key.NumPadEnter) }
        composeRule.waitForIdle()
        assertEquals(0, sendCount)
        assertTrue(unconsumedEvents.isEmpty())

        target.performKeyInput { keyUp(Key.NumPadEnter) }
        composeRule.waitForIdle()
        assertEquals(1, sendCount)
        assertTrue(unconsumedEvents.isEmpty())
    }

    @Test
    fun enabledAndCannotSend_consumesUnmodifiedEnterAndNumPadEnterWithoutSending() {
        var sendCount = 0
        val unconsumedEvents = mutableListOf<Pair<Key, KeyEventType>>()
        setFocusableTarget(
            enabled = true,
            canSend = false,
            onSendClick = { sendCount++ },
            unconsumedEvents = unconsumedEvents,
        )

        val target = composeRule.onNodeWithTag(INPUT_TAG)
        target.performKeyInput {
            pressKey(Key.Enter)
            pressKey(Key.NumPadEnter)
        }
        composeRule.waitForIdle()

        assertEquals(0, sendCount)
        assertTrue(unconsumedEvents.isEmpty())
    }

    @Test
    fun enabled_doesNotInterceptModifiedEnterOrNumPadEnter() {
        var sendCount = 0
        val unconsumedEvents = mutableListOf<Pair<Key, KeyEventType>>()
        setFocusableTarget(
            enabled = true,
            canSend = true,
            onSendClick = { sendCount++ },
            unconsumedEvents = unconsumedEvents,
        )

        val target = composeRule.onNodeWithTag(INPUT_TAG)
        val modifierKeys = listOf(Key.ShiftLeft, Key.CtrlLeft, Key.AltLeft, Key.MetaLeft)
        modifierKeys.forEach { modifierKey ->
            unconsumedEvents.clear()
            target.performKeyInput {
                withKeyDown(modifierKey) {
                    pressKey(Key.Enter)
                    pressKey(Key.NumPadEnter)
                }
            }
            composeRule.waitForIdle()

            assertTrue(
                "Expected Key.Enter KeyDown to pass through for $modifierKey",
                unconsumedEvents.contains(Key.Enter to KeyEventType.KeyDown),
            )
            assertTrue(
                "Expected Key.Enter KeyUp to pass through for $modifierKey",
                unconsumedEvents.contains(Key.Enter to KeyEventType.KeyUp),
            )
            assertTrue(
                "Expected Key.NumPadEnter KeyDown to pass through for $modifierKey",
                unconsumedEvents.contains(Key.NumPadEnter to KeyEventType.KeyDown),
            )
            assertTrue(
                "Expected Key.NumPadEnter KeyUp to pass through for $modifierKey",
                unconsumedEvents.contains(Key.NumPadEnter to KeyEventType.KeyUp),
            )
        }
        assertEquals(0, sendCount)
    }

    @Test
    fun enabled_doesNotInterceptNonEnterKeys() {
        var sendCount = 0
        val unconsumedEvents = mutableListOf<Pair<Key, KeyEventType>>()
        setFocusableTarget(
            enabled = true,
            canSend = true,
            onSendClick = { sendCount++ },
            unconsumedEvents = unconsumedEvents,
        )

        val target = composeRule.onNodeWithTag(INPUT_TAG)
        target.performKeyInput {
            pressKey(Key.A)
            pressKey(Key.Spacebar)
        }
        composeRule.waitForIdle()

        assertEquals(0, sendCount)
        assertEquals(
            listOf(
                Key.A to KeyEventType.KeyDown,
                Key.A to KeyEventType.KeyUp,
                Key.Spacebar to KeyEventType.KeyDown,
                Key.Spacebar to KeyEventType.KeyUp,
            ),
            unconsumedEvents,
        )
    }

    private fun setFocusableTarget(
        enabled: Boolean,
        canSend: Boolean,
        onSendClick: () -> Unit,
        unconsumedEvents: MutableList<Pair<Key, KeyEventType>>,
    ) {
        composeRule.setContent {
            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag(INPUT_TAG)
                        .enterToSendKeyEvent(
                            enabled = enabled,
                            canSend = canSend,
                            onSendClick = onSendClick,
                        ).onKeyEvent { event ->
                            unconsumedEvents += event.key to event.type
                            false
                        }.focusable(),
            )
        }
        composeRule.onNodeWithTag(INPUT_TAG).requestFocus()
        composeRule.waitForIdle()
    }

    private companion object {
        const val INPUT_TAG = "enter_to_send_target"
    }
}
