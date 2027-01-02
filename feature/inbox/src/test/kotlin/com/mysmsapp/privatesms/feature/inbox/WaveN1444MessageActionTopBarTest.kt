package com.mysmsapp.privatesms.feature.inbox

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1444MessageActionTopBarTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `message_action_close dismisses MESSAGE_ACTION_BAR`() {
        val message = sampleMessage(id = "sms:101", body = "Hello from contextual top bar")
        var activeSheetMode by mutableStateOf(ActiveSheetMode.MESSAGE_ACTION_BAR)
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919820144120"),
                            messages = listOf(message),
                            selectedMessageId = message.sms.messageId,
                            activeSheetMode = activeSheetMode,
                        ),
                    onDismissSheet = {
                        dismissCount++
                        activeSheetMode = ActiveSheetMode.NONE
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("message_action_bar").assertIsDisplayed()
        composeRule
            .onNodeWithTag("message_action_close")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        assertEquals(ActiveSheetMode.NONE, activeSheetMode)
        composeRule.onNodeWithTag("message_action_bar").assertDoesNotExist()
    }

    @Test
    fun `all primary top bar buttons and overflow menu items meet 48dp minimum height`() {
        val message = sampleMessage(id = "sms:102", body = "Verify touch target heights")

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919820144120"),
                            messages = listOf(message),
                            selectedMessageId = message.sms.messageId,
                            activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val primaryTags =
            listOf(
                "message_action_close",
                "message_action_reply",
                "message_action_copy",
                "message_action_forward",
                "message_action_delete",
                "message_action_overflow",
            )
        primaryTags.forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }

        composeRule.onNodeWithTag("message_action_overflow").performClick()
        composeRule.waitForIdle()

        val overflowTags =
            listOf(
                "message_action_select_text",
                "message_action_star",
                "message_action_pin",
                "message_action_move_to",
                "message_action_info",
            )
        overflowTags.forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun `message_action_select_text stays hidden in overflow menu for blank MMS messages`() {
        val blankMms = sampleMessage(id = "mms:77", body = "   ")

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919820144120"),
                            messages = listOf(blankMms),
                            selectedMessageId = blankMms.sms.messageId,
                            activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("message_action_overflow").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("message_action_star").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_pin").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_move_to").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_info").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_select_text").assertDoesNotExist()
    }

    @Test
    fun `six 48dp buttons fit without clipping on 320dp width at 200 percent font scale`() {
        val message = sampleMessage(id = "sms:103", body = "Compact screen font scale check")

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(
                        modifier =
                            Modifier
                                .width(320.dp)
                                .height(640.dp),
                    ) {
                        ConversationMoveRuleScreen(
                            state =
                                ConversationMoveUiState(
                                    threadHeader = TraiHeaderParser.parse("+919820144120"),
                                    messages = listOf(message),
                                    selectedMessageId = message.sms.messageId,
                                    activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
                                ),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val barBounds = composeRule.onNodeWithTag("message_action_bar").getUnclippedBoundsInRoot()
        val buttonTags =
            listOf(
                "message_action_close",
                "message_action_reply",
                "message_action_copy",
                "message_action_forward",
                "message_action_delete",
                "message_action_overflow",
            )
        buttonTags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            node.assertIsDisplayed()
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue(
                "Button $tag left (${bounds.left}) must be >= bar left (${barBounds.left})",
                bounds.left >= barBounds.left,
            )
            assertTrue(
                "Button $tag right (${bounds.right}) must fit within 320dp bar right (${barBounds.right})",
                bounds.right <= barBounds.right + 0.5.dp,
            )
            assertTrue(
                "Button $tag must remain in single-row top bar height",
                bounds.bottom <= barBounds.bottom + 0.5.dp,
            )
        }
    }

    private fun sampleMessage(
        id: String,
        body: String,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919820144120")
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "+919820144120",
                    body = body,
                    timestampEpochMs = 1_710_000_000_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.99,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "personal_default",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = TraiSuffix.NONE,
                            traiSignalSummary = "Personal",
                            traiPriorWeight = 0.0,
                            winningRuleId = "personal_default",
                            winningSignalSummary = "Personal",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
