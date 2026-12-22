package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.telephony.SmsManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeSnapshot
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxLabelInNameAccessibilityTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private fun assertAccessibleNameStartsWithVisibleLabel(
        tag: String,
        expectedVisibleLabel: String,
    ) {
        val node =
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val visibleText =
            node.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(separator = " ") { it.text }
                .orEmpty()
        val contentDescription =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertEquals(expectedVisibleLabel, visibleText)
        assertTrue(
            "Accessible name for '$tag' must start with visible label '$visibleText', was: '$contentDescription'",
            contentDescription.startsWith(visibleText),
        )
    }

    @Test
    fun conversationDelayedSendBanner_undoAndSendNowContentDescriptionsStartWithVisibleLabels() {
        val pending =
            PendingDelayedSmsSend(
                recipient = "+15551234567",
                draft = "Hello",
                bodyToSend = "Hello",
                subscriptionId = 1,
                totalSeconds = 5,
                remainingSeconds = 4,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationDelayedSendBanner(
                    pendingSend = pending,
                    onCancelClick = {},
                    onSendNowClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertAccessibleNameStartsWithVisibleLabel(
            tag = "conversation_delayed_send_cancel_button",
            expectedVisibleLabel = "Undo",
        )
        assertAccessibleNameStartsWithVisibleLabel(
            tag = "conversation_delayed_send_now_button",
            expectedVisibleLabel = "Send now",
        )
    }

    @Test
    fun outboundFailedFooter_alternateSimRetryContentDescriptionStartsWithDynamicVisibleLabel() {
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Airtel", displayName = "Airtel"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Jio", displayName = "Jio"),
            )
        val meta =
            OutboundMessageMeta(
                providerUri = "content://sms/42",
                status = OutboundMessageStatus.FAILED,
                subscriptionId = 1,
                simLabel = "SIM 1",
                smsFailureDetails =
                    SmsSendFailureDetails(
                        reason = SmsSendFailureReason.NO_SERVICE,
                        resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                OutboundFailedFooter(
                    messageId = "sms:42",
                    meta = meta,
                    mmsMeta = null,
                    onRetryClick = {},
                    availableSims = sims,
                    onRetryWithSimClick = {},
                    onDeleteClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertAccessibleNameStartsWithVisibleLabel(
            tag = "retry_sms_alt_sim_sms:42",
            expectedVisibleLabel = "Try ${sims[1].chipLabel}",
        )
    }

    @Test
    fun conversationLongSmsAutoMmsRow_sendAsSmsContentDescriptionStartsWithVisibleLabel() {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            contactDisplayName = "Aditi",
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            replyDraft = "A".repeat(165),
                            outgoingSendMode =
                                OutgoingSendModeSnapshot(
                                    carrierConfig =
                                        MmsCarrierConfig(
                                            subscriptionId = 1,
                                            smsToMmsTextThreshold = 2,
                                            smsToMmsTextLengthThreshold = -1,
                                        ),
                                ),
                            actionBridge =
                                ConversationActionBridge(
                                    onToggleMuteChat = {},
                                    onSelectNotificationMode = {},
                                    onSnoozeChat = {},
                                    onClearChatSnooze = {},
                                    onScheduleRemindMe = { _, _ -> },
                                    onReportNotSpam = {},
                                    onEmptySpam = {},
                                    onSetCustomScheduleEpochMillis = {},
                                    onEditScheduledMessage = { _, _, _ -> },
                                    onSendScheduledMessageNow = {},
                                    onCancelScheduledMessage = {},
                                    onSelectChatThemeColor = {},
                                    onForceSmsForLongDraft = {},
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        assertAccessibleNameStartsWithVisibleLabel(
            tag = "conversation_force_sms_chip",
            expectedVisibleLabel = "Send as SMS",
        )
    }
}
