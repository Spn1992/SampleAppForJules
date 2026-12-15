package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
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
class ConversationReplySemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleHeader =
        TraiHeaderInfo(
            rawSender = "AX-HDFCBK-S",
            normalizedSender = "AX-HDFCBK-S",
            suffix = TraiSuffix.S,
            senderKind = SenderKind.DLT_HEADER,
        )

    @Test
    fun conversationReplyBar_simChipExposesButtonRoleAndOnClickLabelAndReplyFieldHasPersistentLabel() {
        val state =
            ConversationMoveUiState(
                threadHeader = sampleHeader,
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                replyDraft = "On my way",
                availableSims =
                    listOf(
                        ActiveSimSlot(1, 0, "Airtel", "Airtel", isDefaultSms = true),
                        ActiveSimSlot(2, 1, "Jio", "Jio", isDefaultSms = false),
                    ),
                selectedSubscriptionId = 1,
                hasReadPhoneStatePermission = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        val simChip = composeRule.onNodeWithTag("conversation_sim_chip")
        simChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals("Switch SIM", simChip.fetchSemanticsNode().config[SemanticsActions.OnClick].label)

        // Persistent "Reply" label stays visible even when populated
        composeRule.onNodeWithTag("conversation_reply_input").assertIsDisplayed()
        composeRule.onNodeWithText("Reply").assertIsDisplayed()
    }

    @Test
    fun conversationReplyBar_simChipUsesPermissionLabelWhenPhoneStatePermissionMissing() {
        val state =
            ConversationMoveUiState(
                threadHeader = sampleHeader,
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                hasReadPhoneStatePermission = false,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        val simChip = composeRule.onNodeWithTag("conversation_sim_chip")
        simChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals(
            "Request SIM permission",
            simChip.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
    }
}
