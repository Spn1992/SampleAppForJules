package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AllMessagesDeleteAndSelectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleNonSpamMessages(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "msg-1",
                senderAddress = "AX-HDFCBK-S",
                body = "Statement ready for March",
                timestampEpochMillis = 1_764_920_050_000L,
                category = "Transactions",
            ),
            PassbookSmsRecord(
                smsId = "msg-2",
                senderAddress = "+919800000001",
                body = "Are we still on for lunch?",
                timestampEpochMillis = 1_764_920_020_000L,
                category = "Personal",
            ),
            PassbookSmsRecord(
                smsId = "msg-3",
                senderAddress = "+919800000002",
                body = "Package delivered at reception",
                timestampEpochMillis = 1_764_920_000_000L,
                category = "Personal",
            ),
        )

    private fun sampleSpamMessages(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "spam-1",
                senderAddress = "VM-SPAM-P",
                body = "Win a prize now",
                timestampEpochMillis = 1_764_920_050_000L,
                category = "Spam",
            ),
            PassbookSmsRecord(
                smsId = "spam-2",
                senderAddress = "VM-JUNK-P",
                body = "Claim your reward",
                timestampEpochMillis = 1_764_920_020_000L,
                category = "Quarantined",
            ),
        )

    @Test
    fun bulkDelete_nonSpamMessages_staysVisibleWhilePending_andRemovesOnlyAfterHostConfirms() {
        val pendingResult = CompletableDeferred<AllMessagesDeleteResult>()
        val requestedBatches = mutableListOf<List<String>>()

        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = sampleNonSpamMessages(),
                    highlightedSmsId = null,
                    onBulkDeleteMessages = { selected ->
                        requestedBatches += selected.map { it.smsId }
                        pendingResult.await()
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Zero spam messages: SpamCleanupBanner is absent, but top-bar Select is available
        composeRule.onNodeWithTag("spam_cleanup_banner").assertDoesNotExist()
        composeRule
            .onNodeWithTag("all_messages_select_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_selection_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_msg-1").performClick()
        composeRule.onNodeWithTag("all_messages_card_msg-2").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("all_messages_bulk_delete_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("all_messages_bulk_delete_confirm_btn").performClick()
        composeRule.waitForIdle()

        // While host persistence is pending, target messages stay visible in disabled/busy state
        assertEquals(listOf(listOf("msg-1", "msg-2")), requestedBatches)
        composeRule
            .onNodeWithTag("all_messages_delete_pending_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("all_messages_card_msg-1").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("all_messages_card_msg-2").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("all_messages_card_msg-3").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("all_messages_select_btn").assertIsNotEnabled()
        composeRule.onNodeWithTag("all_messages_bulk_delete_btn").assertIsNotEnabled()

        // Confirm host success -> messages disappear and selection mode exits
        pendingResult.complete(AllMessagesDeleteResult(movedSmsIds = setOf("msg-1", "msg-2")))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_delete_pending_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_card_msg-1").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_card_msg-2").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_card_msg-3").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_selection_bar").assertDoesNotExist()
    }

    @Test
    fun bulkDelete_zeroRowFailure_keepsMessagesVisible_showsPoliteErrorBanner_andSupportsRetry() {
        var attempts = 0
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = sampleNonSpamMessages(),
                    highlightedSmsId = null,
                    onBulkDeleteMessages = { selected ->
                        attempts += 1
                        if (attempts == 1) {
                            AllMessagesDeleteResult(
                                movedSmsIds = emptySet(),
                                failedSmsIds = selected.mapTo(HashSet()) { it.smsId },
                            )
                        } else {
                            AllMessagesDeleteResult(
                                movedSmsIds = selected.mapTo(HashSet()) { it.smsId },
                            )
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_select_btn").performClick()
        composeRule.onNodeWithTag("all_messages_card_msg-1").performClick()
        composeRule.onNodeWithTag("all_messages_bulk_delete_btn").performClick()
        composeRule.onNodeWithTag("all_messages_bulk_delete_confirm_btn").performClick()
        composeRule.waitForIdle()

        // Message must remain visible and polite error banner with Retry must appear
        composeRule.onNodeWithTag("all_messages_card_msg-1").assertIsDisplayed().assertIsEnabled()
        composeRule
            .onNodeWithTag("all_messages_persistence_notice")
            .assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("all_messages_persistence_notice")) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag("all_messages_delete_retry_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, attempts)
        composeRule.onNodeWithTag("all_messages_card_msg-1").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_persistence_notice").assertDoesNotExist()
    }

    @Test
    fun emptySpam_exceptionFailure_keepsMessagesVisible_showsPoliteErrorBanner_andSupportsRetry() {
        var attempts = 0
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = sampleSpamMessages(),
                    highlightedSmsId = null,
                    onEmptySpam = { spam ->
                        attempts += 1
                        if (attempts == 1) {
                            throw IllegalStateException("Storage write failed")
                        }
                        AllMessagesDeleteResult(movedSmsIds = spam.mapTo(HashSet()) { it.smsId })
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("spam_cleanup_empty_btn").performClick()
        composeRule.onNodeWithTag("empty_spam_confirm_btn").performClick()
        composeRule.waitForIdle()

        // Both spam messages remain visible after exception
        composeRule.onNodeWithTag("all_messages_card_spam-1").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_spam-2").assertIsDisplayed()
        composeRule
            .onNodeWithTag("all_messages_persistence_notice")
            .assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("all_messages_persistence_notice")) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()

        // Retry succeeds
        composeRule.onNodeWithTag("all_messages_delete_retry_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(2, attempts)
        composeRule.onNodeWithTag("all_messages_card_spam-1").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_card_spam-2").assertDoesNotExist()
        composeRule.onNodeWithTag("spam_cleanup_banner").assertDoesNotExist()
    }

    @Test
    fun bulkDelete_partialSuccess_removesOnlyConfirmedIds_andRetriesRemainingFailures() {
        val requestedBatches = mutableListOf<List<String>>()
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = sampleNonSpamMessages(),
                    highlightedSmsId = null,
                    onBulkDeleteMessages = { selected ->
                        val ids = selected.map { it.smsId }
                        requestedBatches += ids
                        if (requestedBatches.size == 1) {
                            AllMessagesDeleteResult(
                                movedSmsIds = setOf("msg-1"),
                                failedSmsIds = setOf("msg-2"),
                            )
                        } else {
                            AllMessagesDeleteResult(movedSmsIds = ids.toSet())
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_select_btn").performClick()
        composeRule.onNodeWithTag("all_messages_card_msg-1").performClick()
        composeRule.onNodeWithTag("all_messages_card_msg-2").performClick()
        composeRule.onNodeWithTag("all_messages_bulk_delete_btn").performClick()
        composeRule.onNodeWithTag("all_messages_bulk_delete_confirm_btn").performClick()
        composeRule.waitForIdle()

        // Only confirmed msg-1 is removed; msg-2 stays visible and partial notice is shown
        composeRule.onNodeWithTag("all_messages_card_msg-1").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_card_msg-2").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_msg-3").assertIsDisplayed()
        composeRule
            .onNodeWithTag("all_messages_persistence_notice")
            .assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("all_messages_persistence_notice")) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
        composeRule
            .onNodeWithText("1 message could not be moved to Recycle Bin.")
            .assertIsDisplayed()

        // Retrying sends only the unmoved msg-2
        composeRule.onNodeWithTag("all_messages_delete_retry_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(listOf("msg-1", "msg-2"), listOf("msg-2")), requestedBatches)
        composeRule.onNodeWithTag("all_messages_card_msg-2").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_card_msg-3").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_persistence_notice").assertDoesNotExist()
    }

    @Test
    fun emptyVisibleMessages_hidesSelectControl_andResetsSelectionModeAutomatically() {
        var currentMessages by mutableStateOf(sampleNonSpamMessages())

        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = currentMessages,
                    highlightedSmsId = null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_select_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_selection_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_msg-1").performClick()
        composeRule.waitForIdle()

        // Becoming empty hides Select button and resets selection mode
        currentMessages = emptyList()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_select_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_selection_bar").assertDoesNotExist()

        // When messages return, selection mode remains off
        currentMessages = sampleNonSpamMessages()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_select_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_selection_bar").assertDoesNotExist()
    }
}
