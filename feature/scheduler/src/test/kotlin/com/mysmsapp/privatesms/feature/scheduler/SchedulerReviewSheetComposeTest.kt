package com.mysmsapp.privatesms.feature.scheduler

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DeterministicPartRequestCode
import com.mysmsapp.privatesms.core.model.NeedsAttentionReason
import com.mysmsapp.privatesms.core.model.ScheduleDeliveryTier
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.ScheduledSmsPartItem
import com.mysmsapp.privatesms.core.model.ScheduledSmsWithParts
import java.io.File
import org.junit.Assert.assertEquals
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
class SchedulerReviewSheetComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `renders Scheduler queue and per-segment review sheet with 48dp touch targets and retry confirmation`() {
        val uuid = "sms-maa-scheduler-review"
        val pausedMessage = ScheduledSmsWithParts(
            scheduleUuid = uuid,
            conversationId = 12L,
            recipientAddress = "+91 98201 44120",
            recipientDisplayName = "Maa",
            simLabel = "Airtel SIM 1",
            subId = 1,
            bodyText = "Maa, reached Mumbai Central safely. Train 12951 departed on time. Call me once you wake up.",
            scheduledForEpochMillis = 1_765_090_000_000L,
            formattedScheduledTime = "07:00 AM",
            pinAsAlarmClock = false,
            deliveryTier = ScheduleDeliveryTier.INEXACT_WINDOW_AND_WORK,
            state = ScheduledMessageState.NEEDS_ATTENTION,
            needsAttentionReason = NeedsAttentionReason.PARTIAL_MULTIPART_FAILURE,
            attemptCount = 1,
            parts = listOf(
                ScheduledSmsPartItem(
                    scheduleUuid = uuid,
                    partIndex = 0,
                    totalParts = 3,
                    segmentText = "Maa, reached Mumbai Central safely.",
                    pendingIntentRequestCode = DeterministicPartRequestCode.forSegment(uuid, 0),
                    state = ScheduledMessagePartState.SENT,
                    lastRadioResultCode = -1,
                    attemptCount = 1,
                    dispatchedAtEpochMillis = 1_765_090_000_100L,
                    completedAtEpochMillis = 1_765_090_000_500L,
                ),
                ScheduledSmsPartItem(
                    scheduleUuid = uuid,
                    partIndex = 1,
                    totalParts = 3,
                    segmentText = "Train 12951 departed on time.",
                    pendingIntentRequestCode = DeterministicPartRequestCode.forSegment(uuid, 1),
                    state = ScheduledMessagePartState.SENT,
                    lastRadioResultCode = -1,
                    attemptCount = 1,
                    dispatchedAtEpochMillis = 1_765_090_000_100L,
                    completedAtEpochMillis = 1_765_090_000_700L,
                ),
                ScheduledSmsPartItem(
                    scheduleUuid = uuid,
                    partIndex = 2,
                    totalParts = 3,
                    segmentText = "Call me once you wake up.",
                    pendingIntentRequestCode = DeterministicPartRequestCode.forSegment(uuid, 2),
                    state = ScheduledMessagePartState.FAILED,
                    lastRadioResultCode = 4,
                    attemptCount = 1,
                    dispatchedAtEpochMillis = 1_765_090_000_100L,
                    completedAtEpochMillis = 1_765_090_001_200L,
                ),
            ),
        )

        var reviewing by mutableStateOf<ScheduledSmsWithParts?>(pausedMessage)
        var retriedUuid: String? = null

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(
                    modifier = Modifier
                        .width(390.dp)
                        .height(844.dp)
                        .background(Color(0xFFFBF9F4)),
                ) {
                    SchedulerScreen(
                        scheduledMessages = listOf(pausedMessage),
                        canScheduleExactAlarms = false,
                        reviewingMessage = reviewing,
                        onSelectMessageForReview = { reviewing = it },
                        onConfirmRetryFailedParts = { targetUuid ->
                            retriedUuid = targetUuid
                            reviewing = null
                        },
                        onKeepPausedInQueue = { reviewing = null },
                        onNavigateBack = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Scheduled SMS").assertIsDisplayed()
        composeRule.onNodeWithTag(SchedulerDestination.REVIEW_SHEET_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("Review scheduled SMS segments").assertIsDisplayed()
        composeRule.onNodeWithText("Part 1: Sent (preserved — will not resend)").assertIsDisplayed()
        composeRule.onNodeWithText("Part 2: Sent (preserved — will not resend)").assertIsDisplayed()
        composeRule.onNodeWithText("Part 3: Failed — queued for retry").assertIsDisplayed()

        composeRule.onNodeWithTag(SchedulerDestination.CONFIRM_RETRY_BUTTON_TAG)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(SchedulerDestination.KEEP_PAUSED_BUTTON_TAG)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val screenshotFile = File("/tmp/scheduler_review_sheet.png")
        composeRule.onNode(isRoot()).captureRoboImage(screenshotFile)
        assertTrue(screenshotFile.exists() && screenshotFile.length() > 0L)

        composeRule.onNodeWithTag(SchedulerDestination.CONFIRM_RETRY_BUTTON_TAG).performClick()
        composeRule.waitForIdle()
        assertEquals(uuid, retriedUuid)
        assertNull(reviewing)
    }
}
