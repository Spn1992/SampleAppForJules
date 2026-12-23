package com.mysmsapp.privatesms.feature.offers

import android.os.Build
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN245OffersAccessibleSnackbarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun statusChangeUndoSnackbar_honorsExtendedAccessibilityTimeout() {
        verifyOffersEventSnackbar(
            event =
                OffersUiEvent.ShowStatusUndoSnackbar(
                    offerId = "offer-1",
                    previousStatus = "ACTIVE",
                    action = UndoableOfferAction.MARKED_USED,
                ),
            recommendedTimeoutMillis = 30_000L,
            expectedDuration = SnackbarDuration.Indefinite,
        )
    }

    @Test
    fun statusChangeUndoSnackbar_usesLongWithDismissActionAtDefaultTimeout() {
        verifyOffersEventSnackbar(
            event =
                OffersUiEvent.ShowStatusUndoSnackbar(
                    offerId = "offer-2",
                    previousStatus = "ACTIVE",
                    action = UndoableOfferAction.DISMISSED,
                ),
            recommendedTimeoutMillis = 10_000L,
            expectedDuration = SnackbarDuration.Long,
        )
    }

    @Test
    fun bookmarkRemovedUndoSnackbar_honorsExtendedAccessibilityTimeout() {
        verifyOffersEventSnackbar(
            event = OffersUiEvent.ShowBookmarkRemovedUndoSnackbar(offerId = "offer-3"),
            recommendedTimeoutMillis = 30_000L,
            expectedDuration = SnackbarDuration.Indefinite,
        )
    }

    @Test
    fun bulkClearExpiredOffersUndoSnackbar_honorsExtendedAndDefaultTimeouts() {
        verifyExpiredClearSnackbar(
            recommendedTimeoutMillis = 30_000L,
            expectedDuration = SnackbarDuration.Indefinite,
        )
    }

    @Test
    fun bulkClearExpiredOffersUndoSnackbar_usesLongWithDismissActionAtDefaultTimeout() {
        verifyExpiredClearSnackbar(
            recommendedTimeoutMillis = 10_000L,
            expectedDuration = SnackbarDuration.Long,
        )
    }

    private fun verifyOffersEventSnackbar(
        event: OffersUiEvent,
        recommendedTimeoutMillis: Long,
        expectedDuration: SnackbarDuration,
    ) {
        val events = MutableSharedFlow<OffersUiEvent>(extraBufferCapacity = 1)
        val snackbarHostState = SnackbarHostState()
        var undoneStatusOfferId: String? = null
        var undoneBookmarkOfferId: String? = null

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalAccessibilityManager provides FixedAccessibilityManager(recommendedTimeoutMillis)) {
                MySmsTheme {
                    OffersEventEffect(
                        events = events,
                        snackbarHostState = snackbarHostState,
                        scope = scope,
                        onReplaceSnackbarJob = {},
                        onUndoStatusChange = { offerId, _ -> undoneStatusOfferId = offerId },
                        onUndoBookmarkRemoval = { offerId -> undoneBookmarkOfferId = offerId },
                    )
                    SnackbarHost(hostState = snackbarHostState)
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.waitForIdle()

        assertTrue(events.tryEmit(event))
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val visuals = snackbarHostState.currentSnackbarData?.visuals
        assertNotNull(visuals)
        assertEquals(expectedDuration, visuals?.duration)
        assertTrue(visuals?.withDismissAction == true)
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        when (event) {
            is OffersUiEvent.ShowStatusUndoSnackbar -> assertEquals(event.offerId, undoneStatusOfferId)
            is OffersUiEvent.ShowBookmarkRemovedUndoSnackbar -> assertEquals(event.offerId, undoneBookmarkOfferId)
        }
    }

    private fun verifyExpiredClearSnackbar(
        recommendedTimeoutMillis: Long,
        expectedDuration: SnackbarDuration,
    ) {
        val expiredEvents = MutableSharedFlow<ExpiredOffersClearedEvent>(extraBufferCapacity = 1)
        var undoneIds: List<String> = emptyList()
        lateinit var capturedHostState: SnackbarHostState

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val resources = LocalResources.current
            val scope = rememberCoroutineScope()
            val hostState = remember { SnackbarHostState() }
            capturedHostState = hostState
            CompositionLocalProvider(LocalAccessibilityManager provides FixedAccessibilityManager(recommendedTimeoutMillis)) {
                MySmsTheme {
                    OffersExpiredClearEventEffect(
                        expiredClearEvents = expiredEvents,
                        resources = resources,
                        snackbarHostState = hostState,
                        scope = scope,
                        onReplaceSnackbarJob = {},
                        onUndoClearExpiredOffers = { undoneIds = it },
                    )
                    SnackbarHost(hostState = hostState)
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.waitForIdle()

        assertTrue(expiredEvents.tryEmit(ExpiredOffersClearedEvent(clearedOfferIds = listOf("exp-1", "exp-2"))))
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val visuals = capturedHostState.currentSnackbarData?.visuals
        assertNotNull(visuals)
        assertEquals(expectedDuration, visuals?.duration)
        assertTrue(visuals?.withDismissAction == true)
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        assertEquals(listOf("exp-1", "exp-2"), undoneIds)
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
