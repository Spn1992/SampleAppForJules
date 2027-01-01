package com.mysmsapp.privatesms.feature.inbox

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi", fontScale = 2.0f)
class WaveJm0EmojiPickerAndForwardSheetA11yTest {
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
    fun emojiPicker_deduplicatesTalkBackLabelsOnSelectedAndUnselectedCells() {
        composeRule.setContent {
            MySmsTheme {
                OfflineReactionEmojiPickerSheetContent(
                    recentEmojis = listOf("🔥"),
                    selectedSelfEmojis = setOf("🔥"),
                    onSelectEmoji = {},
                )
            }
        }
        composeRule.waitForIdle()

        val recentFireNode =
            composeRule
                .onNodeWithTag("emoji_picker_recent_🔥")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHasClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertEquals(
            listOf("Remove 🔥 reaction"),
            recentFireNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertNull(
            "Inner glyph text semantics should be cleared to avoid TalkBack double-reading",
            recentFireNode.config.getOrNull(SemanticsProperties.Text),
        )

        val joyNode =
            composeRule
                .onNodeWithTag("emoji_picker_item_😂")
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertEquals(
            listOf("React with 😂"),
            joyNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertNull(joyNode.config.getOrNull(SemanticsProperties.Text))
    }

    @Test
    fun emojiPicker_exposesCategoryHeadingAndPoliteLiveRegionForEmptySearch() {
        composeRule.setContent {
            MySmsTheme {
                OfflineReactionEmojiPickerSheetContent(
                    recentEmojis = listOf("🔥"),
                    selectedSelfEmojis = emptySet(),
                    onSelectEmoji = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("emoji_picker_category_header")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Smileys")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("emoji_picker_category_gestures")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("emoji_picker_category_header")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Gestures")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("emoji_picker_search_field")
            .performScrollTo()
            .performTextInput("zzzznotanemoji")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("emoji_picker_empty_state")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun emojiPicker_scrollsAndRemainsSelectableInCompactViewportAt200PercentScale() {
        var chosenEmoji: String? = null
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp).height(340.dp)) {
                    OfflineReactionEmojiPickerSheetContent(
                        recentEmojis = listOf("🔥", "🎉"),
                        selectedSelfEmojis = emptySet(),
                        onSelectEmoji = { chosenEmoji = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("emoji_picker_item_😴")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals("😴", chosenEmoji)
    }

    @Test
    fun forwardSheet_wrapsPreviewActionSubtitleAndChatLabelsWithRoleButtonAt200PercentScale() {
        val longPreview =
            "Please review the quarterly delivery schedule and confirm the updated warehouse arrival time before 5 PM today."
        val longGroupLabel = "Aarav Sharma, Priya Deshmukh, Vikram Malhotra, Ananya Iyer"
        var selectedChat: ForwardRecentChatItem? = null

        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = PendingForwardPayload(body = longPreview, attachmentUris = emptyList()),
                    onLoadRecentChats = { sampleForwardChats(longGroupLabel) },
                    onSearchContacts = { _, _ -> emptyList() },
                    onSelectChat = { chat, _ -> selectedChat = chat },
                    onNewMessage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        scrollForwardSheetTo(ConversationForwardSheetTestTags.PREVIEW_CARD)
        assertWrapsWithoutOverflow(longPreview, minLines = 3)

        scrollForwardSheetTo(ConversationForwardSheetTestTags.NEW_MESSAGE_BUTTON)
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.NEW_MESSAGE_BUTTON)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsAtLeast(48.dp)
        assertWrapsWithoutOverflow("Pick any recipient or edit before sending", minLines = 2)

        val groupRowTag = ConversationForwardSheetTestTags.chatRow("thread:1")
        scrollForwardSheetTo(groupRowTag)
        composeRule
            .onNodeWithTag(groupRowTag)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsAtLeast(48.dp)
        assertWrapsWithoutOverflow(longGroupLabel, minLines = 2)

        composeRule.onNodeWithTag(groupRowTag).performClick()
        composeRule.waitForIdle()
        assertEquals("thread:1", selectedChat?.threadKey)
    }

    @Test
    fun forwardSheet_announcesEmptySearchResultsPolitelyAndScrollsIntoView() {
        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = PendingForwardPayload(body = "Forwarded note", attachmentUris = emptyList()),
                    onLoadRecentChats = { sampleForwardChats("Aarav Sharma, Priya Deshmukh") },
                    onSearchContacts = { _, _ -> emptyList() },
                    onSelectChat = { _, _ -> },
                    onNewMessage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        scrollForwardSheetTo(ConversationForwardSheetTestTags.SEARCH_FIELD)
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.SEARCH_FIELD)
            .performTextInput("zzzznomatch")
        composeRule.waitForIdle()

        scrollForwardSheetTo(ConversationForwardSheetTestTags.EMPTY_STATE)
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.EMPTY_STATE)
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun forwardNonPickingSteps_scrollToActionButtonsWithoutCrashAt200PercentScale() {
        var activePhase by mutableStateOf(ForwardSheetPhase.VAULT_BOUNDARY_CONFIRM)
        var vaultConfirmed = 0
        var simCancelled = 0
        var sentNow = 0
        var dismissedInFlight = 0
        var retriedFailed = 0
        val sessionState = sampleNonPickingSessionState()

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp).height(260.dp)) {
                    ForwardNonPickingPhaseContent(
                        phase = activePhase,
                        sessionState = sessionState,
                        selectedCount = 8,
                        onConfirmVaultBoundary = { vaultConfirmed += 1 },
                        onSelectSim = {},
                        onCancelGuardStep = { simCancelled += 1 },
                        onSendNow = { sentNow += 1 },
                        onRetryFailed = { retriedFailed += 1 },
                        onKeepOpenDuringDispatch = {},
                        onForceDismiss = { dismissedInFlight += 1 },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.scrollAndClickTag(ConversationForwardSheetTestTags.VAULT_WARNING_CONFIRM_BUTTON)
        assertEquals(1, vaultConfirmed)

        activePhase = ForwardSheetPhase.SIM_SELECTION
        composeRule.waitForIdle()
        composeRule.scrollAndClickTag(ConversationForwardSheetTestTags.SIM_SELECTION_CANCEL_BUTTON)
        assertEquals(1, simCancelled)

        activePhase = ForwardSheetPhase.COUNTDOWN
        composeRule.waitForIdle()
        composeRule.scrollAndClickTag(ConversationForwardSheetTestTags.COUNTDOWN_SEND_NOW_BUTTON)
        assertEquals(1, sentNow)

        activePhase = ForwardSheetPhase.DISPATCHING
        composeRule.waitForIdle()
        composeRule.scrollAndClickTag(ConversationForwardSheetTestTags.IN_FLIGHT_DISMISS_ANYWAY_BUTTON)
        assertEquals(1, dismissedInFlight)

        activePhase = ForwardSheetPhase.PARTIAL_FAILURE
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.FAILURE_LIST).assertExists()
        composeRule.scrollAndClickTag(ConversationForwardSheetTestTags.RETRY_FAILED_BUTTON)
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.DISMISS_FAILURE_BUTTON).performScrollTo().assertIsDisplayed()
        assertEquals(1, retriedFailed)
    }

    @Test
    fun forwardSimSelectionStep_exposesButtonRoleClickDispatchAndMin56DpHeight() {
        val sims =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 11,
                    simSlotIndex = 0,
                    carrierName = "Airtel Wireless Network",
                    displayName = "SIM 1",
                    phoneNumber = "+91 98000 00011",
                ),
                ActiveSimSlot(
                    subscriptionId = 22,
                    simSlotIndex = 1,
                    carrierName = "Jio True 5G",
                    displayName = "SIM 2",
                    phoneNumber = null,
                ),
            )
        var selectedSubId: Int? = null

        composeRule.setContent {
            MySmsTheme {
                ForwardSimSelectionStep(
                    availableSims = sims,
                    onSelectSim = { selectedSubId = it },
                    onCancel = {},
                )
            }
        }
        composeRule.waitForIdle()

        sims.forEach { sim ->
            val tag = ConversationForwardSheetTestTags.simOption(sim.subscriptionId)
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHasClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assertHeightIsAtLeast(56.dp)
        }

        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.simOption(22))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(22, selectedSubId)
    }

    @Test
    fun replyContextBanners_wrapHeaderAndBodyWithoutOverflowAt200PercentScale() {
        val longOriginalBody =
            "Unable to deliver the updated invoice confirmation and delivery window to the primary warehouse contact."
        val longQuoteBody =
            "Please double-check the updated arrival gate and parking instructions before heading over this afternoon."
        var editDismissed = 0
        var quoteDismissed = 0

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.width(320.dp)) {
                    EditingFailedMessageBanner(
                        target =
                            EditingFailedMessageTarget(
                                messageId = "sms:99",
                                providerUri = "content://sms/99",
                                originalBody = longOriginalBody,
                            ),
                        onDismiss = { editDismissed += 1 },
                    )
                    QuotedReplyPreviewBanner(
                        target =
                            QuotedReplyTarget(
                                messageId = "sms:100",
                                senderLabel = "Priya Deshmukh (Operations Lead)",
                                previewText = longQuoteBody,
                            ),
                        onDismiss = { quoteDismissed += 1 },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertWrapsWithoutOverflow("Editing failed message", minLines = 1)
        assertWrapsWithoutOverflow(longOriginalBody, minLines = 3)
        assertWrapsWithoutOverflow("Replying to Priya Deshmukh (Operations Lead)", minLines = 2)
        assertWrapsWithoutOverflow(longQuoteBody, minLines = 3)

        composeRule
            .onNodeWithTag("conversation_edit_failed_dismiss_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("conversation_quoted_reply_dismiss_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, editDismissed)
        assertEquals(1, quoteDismissed)
    }

    @Test
    fun forwardDispatchInFlightWarning_meetsBorderContrastAndMinTouchTargetAcrossThemes() {
        var activeTheme by mutableStateOf(ThemePreference.LIGHT)
        var capturedScheme: ColorScheme? = null
        var dismissedCount = 0

        composeRule.setContent {
            MySmsTheme(themePreference = activeTheme) {
                capturedScheme = MaterialTheme.colorScheme
                ForwardDispatchProgressStep(
                    progress = ForwardProgressUiState(completedCount = 3, totalCount = 8),
                    showInFlightDismissWarning = true,
                    onKeepOpen = {},
                    onDismissAnyway = { dismissedCount += 1 },
                )
            }
        }

        listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEachIndexed { index, theme ->
            activeTheme = theme
            composeRule.waitForIdle()

            val scheme = requireNotNull(capturedScheme) { "Expected colorScheme for $theme" }
            val borderContrast = SimColorResolver.contrastRatio(scheme.onSecondaryContainer, scheme.secondaryContainer)
            assertTrue(
                "Expected onSecondaryContainer border on secondaryContainer >= 3.0:1 in $theme, was ${"%.2f".format(borderContrast)}:1",
                borderContrast >= 3.0,
            )

            composeRule
                .onNodeWithTag(ConversationForwardSheetTestTags.IN_FLIGHT_DISMISS_ANYWAY_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()
            assertEquals(index + 1, dismissedCount)
        }
    }

    private fun sampleForwardChats(groupLabel: String): List<ForwardRecentChatItem> =
        listOf(
            ForwardRecentChatItem(
                threadKey = "thread:1",
                threadId = 1L,
                recipientAddresses = listOf("+919800000001", "+919800000002", "+919800000003", "+919800000004"),
                displayLabel = groupLabel,
                subtitle = null,
                isGroup = true,
                timestampEpochMs = 3_000L,
            ),
            ForwardRecentChatItem(
                threadKey = "thread:2",
                threadId = 2L,
                recipientAddresses = listOf("+919800000009"),
                displayLabel = "Meera Subramanian",
                subtitle = "+91 98000 00009",
                isGroup = false,
                timestampEpochMs = 2_000L,
            ),
        )

    private fun scrollForwardSheetTo(tag: String) {
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.CHAT_LIST)
            .performScrollToNode(hasTestTag(tag))
    }

    private fun assertWrapsWithoutOverflow(
        text: String,
        minLines: Int,
    ) {
        val node =
            composeRule
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        assertTrue("Expected GetTextLayoutResult semantics action on text '$text'", action != null)
        action?.invoke(results)
        assertTrue("Expected at least one TextLayoutResult for '$text'", results.isNotEmpty())
        val layout = results.first()
        assertTrue("Expected '$text' to wrap across at least $minLines lines (was ${layout.lineCount})", layout.lineCount >= minLines)
        assertFalse("Expected '$text' not to overflow/truncate", layout.hasVisualOverflow)
    }
}

private fun ComposeContentTestRule.scrollAndClickTag(tag: String) {
    onNodeWithTag(tag)
        .performScrollTo()
        .assertIsDisplayed()
        .performClick()
}

private fun sampleNonPickingSessionState(): ConversationForwardSessionState {
    val failedTargets =
        (1..8).map { index ->
            ForwardFailedTargetUiItem(
                target =
                    ForwardRecentChatItem(
                        threadKey = "thread:$index",
                        threadId = index.toLong(),
                        recipientAddresses = listOf("+91980000000$index"),
                        displayLabel = "Recipient $index With A Long Display Name",
                    ),
                reason = ForwardFanOutFailureReason.SMS_SEND_FAILED,
                localizedReason = "Carrier delivery failed due to temporary network outage",
            )
        }
    return ConversationForwardSessionState(
        payload = PendingForwardPayload(body = "Forwarded message", attachmentUris = emptyList()),
        availableSims =
            (1..4).map { slot ->
                ActiveSimSlot(
                    subscriptionId = slot,
                    simSlotIndex = slot - 1,
                    carrierName = "Carrier $slot Network",
                    displayName = "SIM $slot",
                    phoneNumber = "+91 98000 0000$slot",
                )
            },
        countdown = ForwardCountdownUiState(remainingSeconds = 3, totalSeconds = 5, targetCount = 8),
        progress = ForwardProgressUiState(completedCount = 3, totalCount = 8),
        sentCount = 2,
        totalTargetCount = 10,
        failedTargets = failedTargets,
        showInFlightDismissWarning = true,
    )
}
