package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN417BlockingSelectionIsolationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        onQuarantinedMessageCardComposedForTest = null
    }

    @Test
    fun quarantinedMessagesTab_togglingOneRowRecomposesOnlyToggledRow() {
        val items = sampleQuarantinedItems()
        val rowCompositions = ConcurrentHashMap<String, AtomicInteger>()
        onQuarantinedMessageCardComposedForTest = { smsId ->
            rowCompositions.computeIfAbsent(smsId) { AtomicInteger(0) }.incrementAndGet()
        }

        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.QUARANTINED,
                quarantinedState = QuarantinedContentState.Populated(items),
                selectedQuarantinedIds = setOf("sms:1"),
                isQuarantineSelectionMode = true,
            ),
        )
        val onToggleSelection: (String) -> Unit = { smsId ->
            val current = uiState.selectedQuarantinedIds
            uiState =
                uiState.copy(
                    selectedQuarantinedIds = if (smsId in current) current - smsId else current + smsId,
                )
        }

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onToggleQuarantinedSelection = onToggleSelection,
                )
            }
        }
        composeRule.waitForIdle()

        val before1 = rowCompositions["sms:1"]?.get() ?: 0
        val before2 = rowCompositions["sms:2"]?.get() ?: 0
        val before3 = rowCompositions["sms:3"]?.get() ?: 0

        composeRule.onNodeWithTag("quarantined_message_content_sms:2").performClick()
        composeRule.waitForIdle()

        assertEquals("Already-selected row sms:1 must skip", before1, rowCompositions["sms:1"]?.get() ?: 0)
        assertEquals("Toggled row sms:2 must recompose once", before2 + 1, rowCompositions["sms:2"]?.get() ?: 0)
        assertEquals("Unselected row sms:3 must skip", before3, rowCompositions["sms:3"]?.get() ?: 0)

        composeRule.onNodeWithTag("quarantined_message_content_sms:2").performClick()
        composeRule.waitForIdle()

        assertEquals("Row sms:1 must skip on deselect", before1, rowCompositions["sms:1"]?.get() ?: 0)
        assertEquals("Deselected row sms:2 must recompose once", before2 + 2, rowCompositions["sms:2"]?.get() ?: 0)
        assertEquals("Unselected row sms:3 must skip on deselect", before3, rowCompositions["sms:3"]?.get() ?: 0)
    }

    private fun sampleQuarantinedItems(): List<QuarantinedMessageItem> =
        listOf(
            QuarantinedMessageItem(
                smsId = "sms:1",
                senderAddress = "AD-PROMO-1",
                body = "Offer one",
                timestampEpochMillis = 1_700_000_001_000L,
                reason = QuarantineReason.Spam,
            ),
            QuarantinedMessageItem(
                smsId = "sms:2",
                senderAddress = "AD-PROMO-2",
                body = "Offer two",
                timestampEpochMillis = 1_700_000_002_000L,
                reason = QuarantineReason.Spam,
            ),
            QuarantinedMessageItem(
                smsId = "sms:3",
                senderAddress = "AD-PROMO-3",
                body = "Offer three",
                timestampEpochMillis = 1_700_000_003_000L,
                reason = QuarantineReason.Spam,
            ),
        )
}
