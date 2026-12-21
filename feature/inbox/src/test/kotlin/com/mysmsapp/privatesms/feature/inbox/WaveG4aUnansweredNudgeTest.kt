package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveG4aUnansweredNudgeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val nowMs = 1_765_000_000_000L
    private val twoDaysAgoMs = nowMs - (2L * 24L * 60L * 60L * 1000L)

    @Test
    fun `evaluator distinguishes Reply vs Follow-up nudges within 24h to 7d overdue window`() {
        val replyNudge =
            UnansweredNudgeEvaluator.evaluate(
                input = baseInput(isOutbound = false, timestampMs = twoDaysAgoMs),
                nowMillis = nowMs,
            )
        assertNotNull(replyNudge)
        assertEquals(UnansweredNudgeType.REPLY, replyNudge!!.type)
        assertEquals(2, replyNudge.overdueDays)
        assertTrue(replyNudge.label.contains("Reply"))

        val followUpNudge =
            UnansweredNudgeEvaluator.evaluate(
                input = baseInput(isOutbound = true, timestampMs = twoDaysAgoMs),
                nowMillis = nowMs,
            )
        assertNotNull(followUpNudge)
        assertEquals(UnansweredNudgeType.FOLLOW_UP, followUpNudge!!.type)
        assertTrue(followUpNudge.label.contains("Follow up"))

        // Too recent (< 24h) -> null
        assertNull(
            UnansweredNudgeEvaluator.evaluate(
                input = baseInput(timestampMs = nowMs - (12L * 60L * 60L * 1000L)),
                nowMillis = nowMs,
            ),
        )

        // Too old (> 7d) -> null
        assertNull(
            UnansweredNudgeEvaluator.evaluate(
                input = baseInput(timestampMs = nowMs - (8L * 24L * 60L * 60L * 1000L)),
                nowMillis = nowMs,
            ),
        )
    }

    @Test
    fun `evaluator excludes archived muted OTP AutoPay Transactions Promotions drafts and disabled pref`() {
        assertNull(UnansweredNudgeEvaluator.evaluate(baseInput(isArchived = true), nowMs))
        assertNull(UnansweredNudgeEvaluator.evaluate(baseInput(isMuted = true), nowMs))
        assertNull(UnansweredNudgeEvaluator.evaluate(baseInput(isOtp = true), nowMs))
        assertNull(UnansweredNudgeEvaluator.evaluate(baseInput(hasAutoPayNotice = true), nowMs))
        assertNull(UnansweredNudgeEvaluator.evaluate(baseInput(hasDraft = true), nowMs))
        assertNull(UnansweredNudgeEvaluator.evaluate(baseInput(category = SmsCategory.TRANSACTIONS), nowMs))
        assertNull(UnansweredNudgeEvaluator.evaluate(baseInput(category = SmsCategory.PROMOTIONS), nowMs))
        assertNull(UnansweredNudgeEvaluator.evaluate(baseInput(), nowMs, nudgesEnabled = false))

        // GENERAL category is eligible
        assertNotNull(UnansweredNudgeEvaluator.evaluate(baseInput(category = SmsCategory.GENERAL), nowMs))
    }

    @Test
    fun `dismiss and snooze persist in AppMetadataDao and auto-clear when latestMessageId changes`() =
        runBlocking {
            val dao = FakeAppMetadataDao()
            val threadKey = "thread:42"

            persistUnansweredNudgeDismissal(dao, threadKey, latestMessageId = "msg_10", nowMillis = nowMs)
            val dismissedState =
                UnansweredNudgeSuppression.parse(
                    dao.getByKey(buildUnansweredNudgeMetadataKey(threadKey))?.metadataValue,
                )
            assertNotNull(dismissedState)

            // Suppressed for msg_10
            assertNull(
                UnansweredNudgeEvaluator.evaluate(
                    input = baseInput(threadKey = threadKey, latestMessageId = "msg_10"),
                    nowMillis = nowMs,
                    suppression = dismissedState,
                ),
            )
            // Automatically cleared when a new message msg_11 arrives!
            assertNotNull(
                UnansweredNudgeEvaluator.evaluate(
                    input = baseInput(threadKey = threadKey, latestMessageId = "msg_11"),
                    nowMillis = nowMs,
                    suppression = dismissedState,
                ),
            )

            // Snooze suppresses during window and expires afterward
            persistUnansweredNudgeSnooze(
                dao,
                threadKey,
                latestMessageId = "msg_11",
                nowMillis = nowMs,
                snoozeDurationMillis = 3_600_000L,
            )
            val snoozedState =
                UnansweredNudgeSuppression.parse(
                    dao.getByKey(buildUnansweredNudgeMetadataKey(threadKey))?.metadataValue,
                )
            assertNull(
                UnansweredNudgeEvaluator.evaluate(
                    input = baseInput(threadKey = threadKey, latestMessageId = "msg_11"),
                    nowMillis = nowMs + 1_000L,
                    suppression = snoozedState,
                ),
            )
            assertNotNull(
                UnansweredNudgeEvaluator.evaluate(
                    input = baseInput(threadKey = threadKey, latestMessageId = "msg_11"),
                    nowMillis = nowMs + 3_600_001L,
                    suppression = snoozedState,
                ),
            )
        }

    @Test
    fun `evaluateForThreadSummary exposes clean public helper for app inbox list`() {
        val summary =
            InboxThreadSummary(
                threadKey = "thread:7",
                threadId = 7L,
                senderAddress = "+919820144120",
                displayTitle = "Aarav",
                avatarInitials = "A",
                snippet = "Are we still meeting?",
                isMms = false,
                timestampEpochMs = twoDaysAgoMs,
                formattedTimestamp = "2d",
                unreadCount = 0,
                category = SmsCategory.PERSONAL,
            )
        val result =
            UnansweredNudgeEvaluator.evaluateForThreadSummary(
                summary = summary,
                latestMessageId = "sms_700",
                isLatestMessageOutbound = false,
                nowMillis = nowMs,
            )
        assertNotNull(result)
        assertEquals(UnansweredNudgeType.REPLY, result?.type)
    }

    @Test
    fun `evaluateForThreadSummary reads summary metadata and skips legacy null direction`() {
        val inboundSummary =
            InboxThreadSummary(
                threadKey = "thread:8",
                threadId = 8L,
                senderAddress = "+919820144121",
                displayTitle = "Meera",
                avatarInitials = "M",
                snippet = "Ping me when free",
                isMms = false,
                timestampEpochMs = twoDaysAgoMs,
                formattedTimestamp = "2d",
                unreadCount = 1,
                category = SmsCategory.PERSONAL,
                latestMessageId = "sms:801",
                isLatestMessageOutbound = false,
            )
        val reply = UnansweredNudgeEvaluator.evaluateForThreadSummary(summary = inboundSummary, nowMillis = nowMs)
        assertNotNull(reply)
        assertEquals(UnansweredNudgeType.REPLY, reply?.type)
        assertEquals("sms:801", reply?.latestMessageId)

        val outboundSummary =
            inboundSummary.copy(
                threadKey = "thread:9",
                isMms = true,
                latestMessageId = "mms:902",
                isLatestMessageOutbound = true,
            )
        val followUp = UnansweredNudgeEvaluator.evaluateForThreadSummary(summary = outboundSummary, nowMillis = nowMs)
        assertNotNull(followUp)
        assertEquals(UnansweredNudgeType.FOLLOW_UP, followUp?.type)
        assertEquals("mms:902", followUp?.latestMessageId)

        // Legacy migrated row with unknown (null) outbound direction must skip nudge display.
        val legacyUnknownDirection = inboundSummary.copy(isLatestMessageOutbound = null)
        assertNull(UnansweredNudgeEvaluator.evaluateForThreadSummary(summary = legacyUnknownDirection, nowMillis = nowMs))

        // Missing or blank latestMessageId must skip nudge display.
        val missingMessageId = inboundSummary.copy(latestMessageId = null)
        assertNull(UnansweredNudgeEvaluator.evaluateForThreadSummary(summary = missingMessageId, nowMillis = nowMs))
    }

    @Test
    fun `in-conversation UnansweredNudgeBanner renders with Dismiss and Snooze actions`() {
        val nudge =
            UnansweredNudgeEvaluator.evaluate(
                input = baseInput(isOutbound = false),
                nowMillis = nowMs,
            )!!
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                activeUnansweredNudge = nudge,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_unanswered_nudge_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Time to reply?").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_nudge_snooze_button").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_nudge_dismiss_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_unanswered_nudge_banner").assertDoesNotExist()
    }

    @Suppress("LongParameterList")
    private fun baseInput(
        threadKey: String = "thread:1",
        category: SmsCategory = SmsCategory.PERSONAL,
        isArchived: Boolean = false,
        isMuted: Boolean = false,
        isOtp: Boolean = false,
        hasAutoPayNotice: Boolean = false,
        hasDraft: Boolean = false,
        latestMessageId: String = "sms_1",
        timestampMs: Long = twoDaysAgoMs,
        isOutbound: Boolean = false,
    ): UnansweredNudgeInput =
        UnansweredNudgeInput(
            threadKey = threadKey,
            category = category,
            isArchived = isArchived,
            isMuted = isMuted,
            isOtp = isOtp,
            hasAutoPayNotice = hasAutoPayNotice,
            hasDraft = hasDraft,
            latestMessageId = latestMessageId,
            latestMessageTimestampMs = timestampMs,
            isLatestMessageOutbound = isOutbound,
        )
}
