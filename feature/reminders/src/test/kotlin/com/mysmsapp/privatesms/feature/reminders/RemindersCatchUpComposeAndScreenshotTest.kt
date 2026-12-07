package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DeterministicPartRequestCode
import com.mysmsapp.privatesms.core.model.NeedsAttentionReason
import com.mysmsapp.privatesms.core.model.PostUnlockCatchUpReport
import com.mysmsapp.privatesms.core.model.ReminderCategory
import com.mysmsapp.privatesms.core.model.ReminderRecordState
import com.mysmsapp.privatesms.core.model.ScheduleDeliveryTier
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.ScheduledReminderItem
import com.mysmsapp.privatesms.core.model.ScheduledSmsPartItem
import com.mysmsapp.privatesms.core.model.ScheduledSmsWithParts
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class RemindersCatchUpComposeAndScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `renders Stitch Reminders exact-alarm warning, per-item alarm clock pin toggle, and post-unlock catch-up sheet with 48dp touch targets`() {
        val initialReminders = listOf(
            ScheduledReminderItem(
                reminderId = "rem-irctc-12951",
                scheduleId = "sched-irctc-12951",
                sourceSmsId = "sms-irctc-12951",
                title = "IRCTC Train 12951 · Mumbai Rajdhani",
                subtitle = "Departs 06:15 AM · Alert 90 min before",
                formattedTimeLabel = "04:45 AM",
                category = ReminderCategory.TRAVEL,
                triggerEpochMillis = 1_765_095_300_000L,
                amountPaise = null,
                pinAsAlarmClock = true,
                deliveryTier = ScheduleDeliveryTier.ALARM_CLOCK,
                exactAlarmGranted = false,
                state = ReminderRecordState.ACTIVE,
                firedAtEpochMillis = null,
                caughtUpAtEpochMillis = null,
            ),
            ScheduledReminderItem(
                reminderId = "rem-bescom-bill",
                scheduleId = "sched-bescom-bill",
                sourceSmsId = "sms-bescom-1",
                title = "BESCOM Electricity Bill · ₹1,840",
                subtitle = "Due Today · Morning reminder",
                formattedTimeLabel = "09:30 AM",
                category = ReminderCategory.BILL,
                triggerEpochMillis = 1_765_112_400_000L,
                amountPaise = 184_000L,
                pinAsAlarmClock = false,
                deliveryTier = ScheduleDeliveryTier.INEXACT_WINDOW_AND_WORK,
                exactAlarmGranted = false,
                state = ReminderRecordState.ACTIVE,
                firedAtEpochMillis = null,
                caughtUpAtEpochMillis = null,
            ),
        )

        val pausedSmsUuid = "sms-maa-catchup"
        val pausedSms = ScheduledSmsWithParts(
            scheduleUuid = pausedSmsUuid,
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
                    scheduleUuid = pausedSmsUuid,
                    partIndex = 0,
                    totalParts = 3,
                    segmentText = "Maa, reached Mumbai Central safely.",
                    pendingIntentRequestCode = DeterministicPartRequestCode.forSegment(pausedSmsUuid, 0),
                    state = ScheduledMessagePartState.SENT,
                    lastRadioResultCode = -1,
                    attemptCount = 1,
                    dispatchedAtEpochMillis = 1_765_090_000_100L,
                    completedAtEpochMillis = 1_765_090_000_500L,
                ),
                ScheduledSmsPartItem(
                    scheduleUuid = pausedSmsUuid,
                    partIndex = 1,
                    totalParts = 3,
                    segmentText = "Train 12951 departed on time.",
                    pendingIntentRequestCode = DeterministicPartRequestCode.forSegment(pausedSmsUuid, 1),
                    state = ScheduledMessagePartState.SENT,
                    lastRadioResultCode = -1,
                    attemptCount = 1,
                    dispatchedAtEpochMillis = 1_765_090_000_100L,
                    completedAtEpochMillis = 1_765_090_000_700L,
                ),
                ScheduledSmsPartItem(
                    scheduleUuid = pausedSmsUuid,
                    partIndex = 2,
                    totalParts = 3,
                    segmentText = "Call me once you wake up.",
                    pendingIntentRequestCode = DeterministicPartRequestCode.forSegment(pausedSmsUuid, 2),
                    state = ScheduledMessagePartState.FAILED,
                    lastRadioResultCode = 4,
                    attemptCount = 1,
                    dispatchedAtEpochMillis = 1_765_090_000_100L,
                    completedAtEpochMillis = 1_765_090_001_200L,
                ),
            ),
        )

        var remindersState by mutableStateOf(initialReminders)
        var catchUpState by mutableStateOf<PostUnlockCatchUpReport?>(
            PostUnlockCatchUpReport(
                scannedAtEpochMillis = 1_765_098_000_000L,
                overdueReminders = emptyList(),
                pausedScheduledMessages = listOf(pausedSms),
                notificationPosted = true,
            ),
        )
        var confirmedSendUuid: String? = null
        var toggledReminderPair: Pair<String, Boolean>? = null

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Column(
                    modifier = Modifier
                        .width(390.dp)
                        .height(844.dp)
                        .background(Color(0xFFFBF9F4)),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        RemindersTimingAndCatchUpScreen(
                            scheduledReminders = remindersState,
                            canScheduleExactAlarms = false,
                            catchUpReport = catchUpState,
                            onTogglePinAsAlarmClock = { id, enabled ->
                                toggledReminderPair = id to enabled
                                remindersState = remindersState.map {
                                    if (it.reminderId == id) it.copy(pinAsAlarmClock = enabled) else it
                                }
                            },
                            onConfirmSendRemainingParts = { uuid ->
                                confirmedSendUuid = uuid
                                catchUpState = null
                            },
                            onKeepPausedInQueue = {
                                catchUpState = null
                            },
                            onOpenSettingsClick = {},
                        )
                    }
                    PreviewBottomNav()
                }
            }
        }
        composeRule.waitForIdle()

        // Verify Stitch header (with TalkBack heading semantics), exact-alarm warning banner, IRCTC card, and catch-up modal sheet
        composeRule.onNode(hasText("Reminders") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("Offline & Private").assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersDestination.EXACT_ALARM_BANNER_TAG)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("IRCTC Train 12951 · Mumbai Rajdhani").assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersDestination.CATCH_UP_SHEET_TAG).assertIsDisplayed()
        composeRule.onNode(hasText("Catch up after phone unlock") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("Maa (+91 98201 44120) · Airtel SIM 1").assertIsDisplayed()
        composeRule.onNodeWithText("2 of 3 parts already sent").assertIsDisplayed()

        // Verify >= 48dp touch targets on modal sheet actions
        composeRule.onNodeWithTag(RemindersDestination.CATCH_UP_SEND_REMAINING_TAG)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(RemindersDestination.CATCH_UP_KEEP_PAUSED_TAG)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Capture Stitch-matching post-unlock catch-up sheet screenshot
        val catchUpScreenshot = File("/tmp/reminders_catchup_sheet.png")
        composeRule.onNode(isRoot()).captureRoboImage(catchUpScreenshot)
        assertTrue(catchUpScreenshot.exists() && catchUpScreenshot.length() > 0L)

        // Confirm sending remaining part -> dismisses modal sheet and exposes underlying alarm-pin timing cards
        composeRule.onNodeWithTag(RemindersDestination.CATCH_UP_SEND_REMAINING_TAG).performClick()
        composeRule.waitForIdle()
        assertEquals(pausedSmsUuid, confirmedSendUuid)

        val irctcSwitchTag = "${RemindersDestination.ALARM_CLOCK_TOGGLE_PREFIX}rem-irctc-12951"
        composeRule.onNodeWithTag(irctcSwitchTag)
            .assertIsDisplayed()
            .assertIsOn()
            .assertHeightIsAtLeast(48.dp)

        // Capture unobstructed Reminders timing-controls screenshot (pinned IRCTC + standard bill)
        val timingCardScreenshot = File("/tmp/reminders_alarm_pin_card.png")
        composeRule.onNode(isRoot()).captureRoboImage(timingCardScreenshot)
        assertTrue(timingCardScreenshot.exists() && timingCardScreenshot.length() > 0L)

        // Verify toggling Pin as system alarm clock updates state cleanly
        composeRule.onNodeWithTag(irctcSwitchTag).performClick()
        composeRule.waitForIdle()
        assertEquals("rem-irctc-12951" to false, toggledReminderPair)
        assertFalse(remindersState.first().pinAsAlarmClock)
    }
}

@Composable
private fun PreviewBottomNav() {
    Surface(
        color = Color(0xFFF5F3EE),
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavItem("Messages", Icons.Outlined.Sms, selected = false)
            NavItem("Reminders", Icons.Filled.NotificationsActive, selected = true)
            NavItem("Finance", Icons.Outlined.AccountBalanceWallet, selected = false)
            NavItem("Search", Icons.Outlined.Search, selected = false)
        }
    }
}

@Composable
private fun NavItem(label: String, icon: ImageVector, selected: Boolean) {
    val pillBg = if (selected) Color(0xFFD2E7E3) else Color.Transparent
    val fg = if (selected) Color(0xFF005048) else Color(0xFF3F4947)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            modifier = Modifier
                .background(pillBg, RoundedCornerShape(50))
                .padding(horizontal = 18.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = label, tint = fg, modifier = Modifier.size(22.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            ),
            color = if (selected) Color(0xFF1B1C19) else fg,
        )
    }
}
