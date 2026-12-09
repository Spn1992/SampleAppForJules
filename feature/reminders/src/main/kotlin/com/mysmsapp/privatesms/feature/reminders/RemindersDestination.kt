package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsRailway
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.IntelligenceCapabilityFlags
import com.mysmsapp.privatesms.core.model.PostUnlockCatchUpReport
import com.mysmsapp.privatesms.core.model.ReminderCategory
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledReminderItem
import com.mysmsapp.privatesms.core.model.ScheduledSmsWithParts
import com.rupeevault.privatesms.core.common.InrCurrencyFormatter
import com.rupeevault.privatesms.core.common.SmsDateFormatter
import com.rupeevault.privatesms.core.model.SmartReminderItem
import com.rupeevault.privatesms.feature.reminders.RemindersTestTags

/**
 * Typed navigation destination descriptor and timing-control UI tags for `:feature:reminders`.
 */
object RemindersDestination {
    const val ROUTE = "reminders"
    const val EXACT_ALARM_BANNER_TAG = "reminders_exact_alarm_off_banner"
    const val ALARM_CLOCK_TOGGLE_PREFIX = "reminders_pin_alarm_clock_switch_"
    const val CATCH_UP_SHEET_TAG = "reminders_post_unlock_catchup_sheet"
    const val CATCH_UP_SEND_REMAINING_TAG = "reminders_catchup_send_remaining_button"
    const val CATCH_UP_KEEP_PAUSED_TAG = "reminders_catchup_keep_paused_button"
    const val OPEN_SCHEDULER_QUEUE_TAG = "reminders_open_scheduler_queue_chip"
}

/**
 * Stitch-aligned Reminders screen with per-item `AlarmManager.setAlarmClock` opt-in timing
 * controls, degraded exact-alarm warning banner, and post-unlock catch-up modal sheet.
 */
@Composable
fun RemindersTimingAndCatchUpScreen(
    scheduledReminders: List<ScheduledReminderItem>,
    canScheduleExactAlarms: Boolean,
    catchUpReport: PostUnlockCatchUpReport?,
    onTogglePinAsAlarmClock: (reminderId: String, enabled: Boolean) -> Unit,
    onConfirmSendRemainingParts: (scheduleUuid: String) -> Unit,
    onKeepPausedInQueue: () -> Unit,
    onOpenSettingsClick: () -> Unit,
    onOpenSchedulerQueueClick: (() -> Unit)? = null,
    onRequestExactAlarmSettings: (() -> Unit)? = null,
    syncedAutoPayReminders: List<SmartReminderItem> = emptyList(),
    capabilities: IntelligenceCapabilityFlags = IntelligenceCapabilityFlags.ReleaseDefault,
    onOpenSourceSms: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color(0xFFFBF9F4),
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Reminders",
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Bold,
                            ),
                            color = Color(0xFF1B1C19),
                            modifier = Modifier.semantics { heading() },
                        )
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFFD2E7E3),
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                contentDescription = "Offline and Private"
                            },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = Color(0xFF005048),
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "Offline & Private",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF005048),
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (onOpenSchedulerQueueClick != null) {
                            IconButton(
                                onClick = onOpenSchedulerQueueClick,
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(RemindersDestination.OPEN_SCHEDULER_QUEUE_TAG),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Sms,
                                    contentDescription = "Open Scheduled SMS Queue",
                                    tint = Color(0xFF3F4947),
                                )
                            }
                        }
                        IconButton(
                            onClick = onOpenSettingsClick,
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("reminders_settings_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = "Settings",
                                tint = Color(0xFF3F4947),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!canScheduleExactAlarms) {
                    item(key = "exact_alarms_off_banner") {
                        ExactAlarmsOffBanner(
                            onRequestExactAlarmSettings = onRequestExactAlarmSettings,
                        )
                    }
                }

                items(scheduledReminders, key = { it.reminderId }) { reminder ->
                    ReminderTimingControlCard(
                        item = reminder,
                        canScheduleExactAlarms = canScheduleExactAlarms,
                        onTogglePinAsAlarmClock = { enabled ->
                            onTogglePinAsAlarmClock(reminder.reminderId, enabled)
                        },
                    )
                }

                if (scheduledReminders.isEmpty() && syncedAutoPayReminders.isEmpty()) {
                    item(key = "reminders_empty_state") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White,
                            border = BorderStroke(1.dp, Color(0xFFBEC9C6).copy(alpha = 0.5f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(RemindersTestTags.EMPTY_STATE),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "No RBI AutoPay notices yet",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color(0xFF1B1C19),
                                )
                                Text(
                                    text = "Only 24-hour RBI AutoPay pre-debit notices are active in this release. When a bank SMS warns of an upcoming AutoPay debit, it appears here automatically.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF3F4947),
                                )
                                if (!capabilities.nonAutoPayTravelAndBillRemindersEnabled) {
                                    Text(
                                        text = "Utility bill, train/flight travel, delivery, and appointment reminders are coming in a future update.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF3F4947),
                                    )
                                }
                            }
                        }
                    }
                }

                if (syncedAutoPayReminders.isNotEmpty()) {
                    item(key = "smart_reminders_header") {
                        Text(
                            text = "Smart Reminders",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFF1B1C19),
                        )
                    }
                    items(syncedAutoPayReminders, key = { "autopay_${it.reminderId}" }) { autoPay ->
                        SyncedAutoPayCompactCard(
                            item = autoPay,
                            onOpenSourceSms = onOpenSourceSms,
                        )
                    }
                    if (!capabilities.nonAutoPayTravelAndBillRemindersEnabled) {
                        item(key = "autopay_scope_notice") {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = Color.White,
                                border = BorderStroke(1.dp, Color(0xFFBEC9C6).copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag(RemindersTestTags.CAPABILITY_NOTICE),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Info,
                                        contentDescription = null,
                                        tint = Color(0xFF3F4947),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = "Only RBI AutoPay pre-debit notices are active in this release. Travel, utility bill, delivery, and appointment reminders are coming in a future update.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFF3F4947),
                                    )
                                }
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }

        if (catchUpReport != null && catchUpReport.hasItemsRequiringReview) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF1B1C19).copy(alpha = 0.35f))
                    .testTag("reminders_catchup_scrim"),
            )
            PostUnlockCatchUpSheet(
                report = catchUpReport,
                onConfirmSendRemainingParts = onConfirmSendRemainingParts,
                onKeepPausedInQueue = onKeepPausedInQueue,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun ExactAlarmsOffBanner(
    onRequestExactAlarmSettings: (() -> Unit)?,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFFFFDAD5),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(RemindersDestination.EXACT_ALARM_BANNER_TAG)
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
                contentDescription =
                    "Exact alarms off: standard reminders may shift by 10 minutes"
            }
            .then(
                if (onRequestExactAlarmSettings != null) {
                    Modifier.clickable(
                        role = Role.Button,
                        onClickLabel = "Open exact alarm permission settings",
                        onClick = onRequestExactAlarmSettings,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Schedule,
                contentDescription = null,
                tint = Color(0xFF910809),
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(20.dp),
            )
            Text(
                text = "Exact alarms off: standard reminders may shift by 10 min",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF410001),
            )
        }
    }
}

@Composable
fun ReminderTimingControlCard(
    item: ScheduledReminderItem,
    canScheduleExactAlarms: Boolean,
    onTogglePinAsAlarmClock: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val icon: ImageVector = when (item.category) {
        ReminderCategory.TRAVEL -> if (item.title.contains("Flight", ignoreCase = true)) {
            Icons.Filled.FlightTakeoff
        } else {
            Icons.Filled.DirectionsRailway
        }
        ReminderCategory.BILL,
        ReminderCategory.AUTOPAY,
        -> Icons.AutoMirrored.Outlined.ReceiptLong
        ReminderCategory.APPOINTMENT -> Icons.Outlined.EventAvailable
        ReminderCategory.CUSTOM -> Icons.Outlined.NotificationsActive
    }

    val switchSupportingText = when {
        item.pinAsAlarmClock ->
            "Fires at exact ${item.formattedTimeLabel} even with exact alarms off"
        !canScheduleExactAlarms ->
            "Standard window: may shift by up to 10 min around ${item.formattedTimeLabel}"
        else ->
            "Uses standard exact alarm without status-bar alarm icon"
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color.White,
        border = BorderStroke(1.dp, Color(0xFFBEC9C6).copy(alpha = 0.35f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("reminder_card_${item.reminderId}"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFFD2E7E3),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = Color(0xFF00433C),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color(0xFF1B1C19),
                    )
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF3F4947),
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            // Accessible Material 3 Switch Row (48dp minimum touch target + TalkBack state semantics)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFFF5F3EE),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .testTag("${RemindersDestination.ALARM_CLOCK_TOGGLE_PREFIX}${item.reminderId}")
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        stateDescription = if (item.pinAsAlarmClock) {
                            "Pinned as system alarm clock for exact ${item.formattedTimeLabel}"
                        } else {
                            "Not pinned as system alarm clock"
                        }
                    }
                    .toggleable(
                        value = item.pinAsAlarmClock,
                        role = Role.Switch,
                        onValueChange = onTogglePinAsAlarmClock,
                    ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                    ) {
                        Text(
                            text = "Pin as system alarm clock",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = Color(0xFF1B1C19),
                        )
                        Text(
                            text = switchSupportingText,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF3F4947),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Switch(
                        checked = item.pinAsAlarmClock,
                        onCheckedChange = null, // Handled by parent 48dp+ toggleable row
                        thumbContent = if (item.pinAsAlarmClock) {
                            {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize),
                                )
                            }
                        } else {
                            null
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = Color(0xFF0F5C53),
                            checkedIconColor = Color(0xFF0F5C53),
                            uncheckedThumbColor = Color(0xFF6F7977),
                            uncheckedTrackColor = Color(0xFFE4E2DD),
                            uncheckedBorderColor = Color(0xFF6F7977),
                        ),
                    )
                }
            }
        }
    }
}

@Composable
fun PostUnlockCatchUpSheet(
    report: PostUnlockCatchUpReport,
    onConfirmSendRemainingParts: (scheduleUuid: String) -> Unit,
    onKeepPausedInQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primaryPausedSms = report.pausedScheduledMessages.firstOrNull()

    Surface(
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = Color.White,
        shadowElevation = 18.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag(RemindersDestination.CATCH_UP_SHEET_TAG)
            .semantics {
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(32.dp)
                    .height(4.dp)
                    .background(Color(0xFFBEC9C6), RoundedCornerShape(50))
                    .align(Alignment.CenterHorizontally),
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Catch up after phone unlock",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = Color(0xFF1B1C19),
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = buildCatchUpSheetSubtitle(report, primaryPausedSms),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF3F4947),
                )
            }

            if (primaryPausedSms != null) {
                PausedSmsCatchUpSummaryBox(message = primaryPausedSms)
            }

            if (report.overdueReminders.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFFF5F3EE),
                    border = BorderStroke(1.dp, Color(0xFFBEC9C6).copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "${report.overdueReminders.size} overdue reminder(s) caught up",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFF1B1C19),
                        )
                        report.overdueReminders.take(2).forEach { overdue ->
                            Text(
                                text = "• ${overdue.title} (${overdue.formattedTimeLabel})",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF3F4947),
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (primaryPausedSms != null) {
                    val primaryButtonLabel = when {
                        primaryPausedSms.sentPartsCount > 0 && primaryPausedSms.unsentPartsCount == 1 ->
                            "Send Remaining Part"
                        primaryPausedSms.sentPartsCount > 0 ->
                            "Send Remaining ${primaryPausedSms.unsentPartsCount} Parts"
                        else ->
                            "Confirm & Send Scheduled SMS"
                    }
                    Button(
                        onClick = { onConfirmSendRemainingParts(primaryPausedSms.scheduleUuid) },
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF0F5C53),
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(RemindersDestination.CATCH_UP_SEND_REMAINING_TAG),
                    ) {
                        Text(
                            text = primaryButtonLabel,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                TextButton(
                    onClick = onKeepPausedInQueue,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = Color(0xFF00433C),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(RemindersDestination.CATCH_UP_KEEP_PAUSED_TAG),
                ) {
                    Text(
                        text = if (primaryPausedSms != null) "Keep Paused in Queue" else "Dismiss Catch-Up Summary",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun PausedSmsCatchUpSummaryBox(message: ScheduledSmsWithParts) {
    val sentCount = message.sentPartsCount
    val totalCount = message.totalParts
    val sentPartNumbers = message.parts
        .filter { it.state == ScheduledMessagePartState.SENT }
        .map { it.partIndex + 1 }
    val unsentPartNumbers = message.parts
        .filter { it.state != ScheduledMessagePartState.SENT }
        .map { it.partIndex + 1 }

    val detailCopy = when {
        sentPartNumbers.size >= 2 && unsentPartNumbers.size == 1 -> {
            val sentPrefix = sentPartNumbers.dropLast(1).joinToString(", ")
            val sentLast = sentPartNumbers.last()
            "Parts $sentPrefix and $sentLast were delivered before signal dropped. Confirm to send only Part ${unsentPartNumbers.single()}."
        }
        sentPartNumbers.size == 1 && unsentPartNumbers.isNotEmpty() -> {
            "Part ${sentPartNumbers.single()} was delivered before interruption. Confirm to send only Part ${unsentPartNumbers.joinToString(", ")}."
        }
        else -> {
            "Scheduled for ${message.formattedScheduledTime} while the phone was locked. Confirm to send now or keep paused in queue."
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFFF5F3EE),
        border = BorderStroke(1.dp, Color(0xFFBEC9C6).copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "${message.recipientDisplayName} (${message.recipientAddress}) · ${message.simLabel}",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Color(0xFF1B1C19),
            )

            Surface(
                shape = RoundedCornerShape(50),
                color = Color(0xFFD2E7E3),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = Color(0xFF005048),
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "$sentCount of $totalCount parts already sent",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF005048),
                    )
                }
            }

            Text(
                text = detailCopy,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF3F4947),
            )
        }
    }
}

@Composable
private fun SyncedAutoPayCompactCard(
    item: SmartReminderItem,
    onOpenSourceSms: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, Color(0xFFBEC9C6).copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(
                role = Role.Button,
                onClickLabel = "Open source SMS for ${item.title}",
                onClick = { onOpenSourceSms(item.sourceSmsId) },
            ),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFF1B1C19),
                )
                Text(
                    text = "${item.provider} · Scheduled ${SmsDateFormatter.formatDayMonth(item.dueAtEpochMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF3F4947),
                )
            }
            Text(
                text = InrCurrencyFormatter.formatRupeesFromPaise(item.amountPaise),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = Color(0xFF1B1C19),
            )
        }
    }
}

private fun buildCatchUpSheetSubtitle(
    report: PostUnlockCatchUpReport,
    primaryPausedSms: ScheduledSmsWithParts?,
): String {
    val pausedCount = report.pausedScheduledMessages.size
    val pausedPart = primaryPausedSms?.firstUnsentOneBasedPartNumber
    return when {
        pausedCount > 0 && primaryPausedSms != null && primaryPausedSms.sentPartsCount > 0 && pausedPart != null ->
            "Your phone restarted overnight. Review $pausedCount scheduled SMS that missed its window and paused on part $pausedPart."
        pausedCount > 0 && report.overdueReminders.isNotEmpty() ->
            "Your phone restarted overnight. Review ${report.overdueReminders.size} overdue reminder(s) and $pausedCount scheduled SMS held for confirmation."
        pausedCount > 0 ->
            "Your phone restarted overnight. Review $pausedCount scheduled SMS held in Needs attention before sending."
        else ->
            "Your phone unlocked after being offline. Review ${report.overdueReminders.size} reminder(s) that became due while locked."
    }
}
