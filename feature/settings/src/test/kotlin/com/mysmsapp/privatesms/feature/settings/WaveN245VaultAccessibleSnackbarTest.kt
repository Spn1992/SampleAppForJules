package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN245VaultAccessibleSnackbarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun showErrorFeedback_withRetryAndExtendedTimeout_staysIndefiniteAndInvokesRetry() {
        lateinit var coordinator: VaultRouteFeedbackCoordinator
        var retryCount = 0

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            coordinator =
                remember(scope) {
                    VaultRouteFeedbackCoordinator(
                        scope = scope,
                        accessibilityManager = FixedAccessibilityManager(30_000L),
                    )
                }
            MySmsTheme {
                SnackbarHost(hostState = coordinator.snackbarHostState)
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            coordinator.showErrorFeedback(
                message = "Could not restore from Recycle Bin.",
                retryLabel = "Retry",
                onRetry = { retryCount++ },
            )
        }
        composeRule.waitForIdle()

        val visuals = coordinator.snackbarHostState.currentSnackbarData?.visuals
        assertNotNull(visuals)
        assertEquals(SnackbarDuration.Indefinite, visuals?.duration)
        assertTrue(visuals?.withDismissAction == true)
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, retryCount)
    }

    @Test
    fun showErrorFeedback_withRetryAndDefaultTimeout_usesLongWithDismissAction() {
        lateinit var coordinator: VaultRouteFeedbackCoordinator

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val scope = rememberCoroutineScope()
            coordinator =
                remember(scope) {
                    VaultRouteFeedbackCoordinator(
                        scope = scope,
                        accessibilityManager = FixedAccessibilityManager(10_000L),
                    )
                }
            MySmsTheme {
                SnackbarHost(hostState = coordinator.snackbarHostState)
            }
        }
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.waitForIdle()

        coordinator.showErrorFeedback(
            message = "Could not move to Recycle Bin.",
            retryLabel = "Retry",
            onRetry = {},
        )
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val visuals = coordinator.snackbarHostState.currentSnackbarData?.visuals
        assertNotNull(visuals)
        assertEquals(SnackbarDuration.Long, visuals?.duration)
        assertTrue(visuals?.withDismissAction == true)
    }

    @Test
    fun showErrorFeedback_withoutRetry_preservesShortDurationAndNullActionLabel() {
        lateinit var coordinator: VaultRouteFeedbackCoordinator

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val scope = rememberCoroutineScope()
            coordinator =
                remember(scope) {
                    VaultRouteFeedbackCoordinator(
                        scope = scope,
                        accessibilityManager = FixedAccessibilityManager(30_000L),
                    )
                }
            MySmsTheme {
                SnackbarHost(hostState = coordinator.snackbarHostState)
            }
        }
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.waitForIdle()

        coordinator.showErrorFeedback(
            message = "Unlock your real vault first.",
            retryLabel = "Retry",
            onRetry = null,
        )
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val visuals = coordinator.snackbarHostState.currentSnackbarData?.visuals
        assertNotNull(visuals)
        assertEquals(SnackbarDuration.Short, visuals?.duration)
        assertNull(visuals?.actionLabel)
    }

    private class FixedAccessibilityManager(
        private val recommendedTimeoutMillis: Long,
    ) : AccessibilityManager {
        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long,
            containsIcons: Boolean,
            containsText: Boolean,
            containsControls: Boolean,
        ): Long = recommendedTimeoutMillis
    }
}
