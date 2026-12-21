package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AccessibleSnackbarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun resolveAccessibleActionSnackbarDuration_handlesDefaultAndExtendedTimeouts() {
        assertEquals(SnackbarDuration.Long, resolveAccessibleActionSnackbarDuration(null))
        assertEquals(SnackbarDuration.Long, resolveAccessibleActionSnackbarDuration(4_000L))
        assertEquals(SnackbarDuration.Long, resolveAccessibleActionSnackbarDuration(10_000L))
        assertEquals(SnackbarDuration.Indefinite, resolveAccessibleActionSnackbarDuration(30_000L))
        assertEquals(SnackbarDuration.Indefinite, resolveAccessibleActionSnackbarDuration(Long.MAX_VALUE))
    }

    @Test
    fun showAccessibleActionSnackbar_usesLongDurationAndDismissActionByDefault() {
        lateinit var hostState: SnackbarHostState
        val recordingManager = RecordingAccessibilityManager(recommendedTimeoutMillis = 10_000L)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            hostState = remember { SnackbarHostState() }
            MySmsTheme {
                SnackbarHost(hostState = hostState)
            }
            LaunchedEffect(hostState) {
                showAccessibleActionSnackbar(
                    snackbarHostState = hostState,
                    accessibilityManager = recordingManager,
                    message = "Moved to Recycle Bin",
                    actionLabel = "Undo",
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        assertEquals(1, recordingManager.calls.size)
        val call = recordingManager.calls.single()
        assertEquals(10_000L, call.originalTimeoutMillis)
        assertEquals(false, call.containsIcons)
        assertEquals(true, call.containsText)
        assertEquals(true, call.containsControls)

        val visuals = hostState.currentSnackbarData?.visuals
        assertNotNull(visuals)
        assertEquals(SnackbarDuration.Long, visuals?.duration)
        assertTrue(visuals?.withDismissAction == true)
        composeRule.onNodeWithText("Moved to Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
    }

    @Test
    fun showAccessibleActionSnackbar_withNullActionLabel_setsContainsControlsFalseAndKeepsDismissAction() {
        lateinit var hostState: SnackbarHostState
        val recordingManager = RecordingAccessibilityManager(recommendedTimeoutMillis = 30_000L)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            hostState = remember { SnackbarHostState() }
            MySmsTheme {
                SnackbarHost(hostState = hostState)
            }
            LaunchedEffect(hostState) {
                showAccessibleActionSnackbar(
                    snackbarHostState = hostState,
                    accessibilityManager = recordingManager,
                    message = "Could not save changes.",
                    actionLabel = null,
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        val call = recordingManager.calls.single()
        assertEquals(10_000L, call.originalTimeoutMillis)
        assertEquals(false, call.containsIcons)
        assertEquals(true, call.containsText)
        assertEquals(false, call.containsControls)

        val visuals = hostState.currentSnackbarData?.visuals
        assertNotNull(visuals)
        assertEquals(SnackbarDuration.Indefinite, visuals?.duration)
        assertTrue(visuals?.withDismissAction == true)
        assertNull(visuals?.actionLabel)
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
    }

    @Test
    fun showAccessibleActionSnackbar_withExtendedTimeout_staysVisibleIndefinitelyUntilDismissed() {
        lateinit var hostState: SnackbarHostState
        var snackbarResult: SnackbarResult? = null
        val recordingManager = RecordingAccessibilityManager(recommendedTimeoutMillis = 30_000L)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            hostState = remember { SnackbarHostState() }
            MySmsTheme {
                SnackbarHost(hostState = hostState)
            }
            LaunchedEffect(hostState) {
                snackbarResult =
                    showAccessibleActionSnackbar(
                        snackbarHostState = hostState,
                        accessibilityManager = recordingManager,
                        message = "Could not restore from Recycle Bin.",
                        actionLabel = "Retry",
                    )
            }
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        val visuals = hostState.currentSnackbarData?.visuals
        assertEquals(SnackbarDuration.Indefinite, visuals?.duration)
        assertTrue(visuals?.withDismissAction == true)

        // Remains visible well past the 10-second SnackbarDuration.Long window.
        composeRule.mainClock.advanceTimeBy(15_000L)
        composeRule.waitForIdle()
        assertNotNull(hostState.currentSnackbarData)
        composeRule.onNodeWithText("Retry").assertIsDisplayed()

        // Explicit manual dismiss closes the indefinite snackbar.
        composeRule.onNodeWithContentDescription("Dismiss").performClick()
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        assertNull(hostState.currentSnackbarData)
        assertEquals(SnackbarResult.Dismissed, snackbarResult)
    }

    private data class TimeoutQuery(
        val originalTimeoutMillis: Long,
        val containsIcons: Boolean,
        val containsText: Boolean,
        val containsControls: Boolean,
    )

    private class RecordingAccessibilityManager(
        private val recommendedTimeoutMillis: Long,
    ) : AccessibilityManager {
        val calls = mutableListOf<TimeoutQuery>()

        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long,
            containsIcons: Boolean,
            containsText: Boolean,
            containsControls: Boolean,
        ): Long {
            calls +=
                TimeoutQuery(
                    originalTimeoutMillis = originalTimeoutMillis,
                    containsIcons = containsIcons,
                    containsText = containsText,
                    containsControls = containsControls,
                )
            return recommendedTimeoutMillis
        }
    }
}
