package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.IntelligenceCapabilityFlags
import com.mysmsapp.privatesms.core.model.ReminderCategory
import com.mysmsapp.privatesms.core.model.ReminderConfirmationStatus
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SmartReminderItem

object RemindersTestTags {
    const val EMPTY_STATE = "reminders_empty_state"
    const val CAPABILITY_NOTICE = "reminders_capability_notice"
}

@Composable
fun RemindersScreen(
    reminders: List<SmartReminderItem>,
    onOpenSourceSms: (String) -> Unit,
    onConfirmReminder: (String) -> Unit = {},
    onDismissReminder: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    capabilities: IntelligenceCapabilityFlags = IntelligenceCapabilityFlags.ReleaseDefault,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.NotificationsActive,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column {
                Text(
                    text = "Smart Reminders",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "AutoPay notices, utility bills, train PNRs, flights, deliveries & appointments",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (reminders.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(RemindersTestTags.EMPTY_STATE),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "No upcoming reminders",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "AutoPay pre-debit notices, utility bills, train PNRs, flights, deliveries, and appointments from your SMS appear here automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!capabilities.nonAutoPayTravelAndBillRemindersEnabled) {
                        Text(
                            text = "Utility bill, train/flight travel, delivery, and appointment reminders are coming in a future update.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(reminders, key = { it.reminderId }) { item ->
                    val (badgeBg, badgeFg, badgeLabel) = when {
                        item.confirmationStatus == ReminderConfirmationStatus.NEEDS_CONFIRMATION -> Triple(
                            MaterialTheme.colorScheme.tertiaryContainer,
                            MaterialTheme.colorScheme.onTertiaryContainer,
                            "Confirm · ${item.category.displayLabel}",
                        )
                        item.category != ReminderCategory.AUTOPAY -> Triple(
                            MaterialTheme.colorScheme.secondaryContainer,
                            MaterialTheme.colorScheme.onSecondaryContainer,
                            item.category.displayLabel,
                        )
                        item.state == ReminderLifecycleState.ACTIVE -> Triple(
                            MaterialTheme.colorScheme.tertiaryContainer,
                            MaterialTheme.colorScheme.onTertiaryContainer,
                            "Upcoming 24h Notice",
                        )
                        item.state == ReminderLifecycleState.COMPLETED -> Triple(
                            MaterialTheme.colorScheme.secondaryContainer,
                            MaterialTheme.colorScheme.onSecondaryContainer,
                            "Settled via RRN",
                        )
                        item.state == ReminderLifecycleState.EXPIRED -> Triple(
                            MaterialTheme.colorScheme.surfaceContainer,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                            "Expired (48h Opt-Out)",
                        )
                        else -> Triple(
                            MaterialTheme.colorScheme.surfaceContainer,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                            "Dismissed",
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenSourceSms(item.sourceSmsId) }
                            .testTag("reminder_card_${item.reminderId}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Top,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "${item.provider} · ${SmsDateFormatter.formatDayMonth(item.dueAtEpochMillis)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    val detailLine = item.umnOrMandateRef?.let { umn ->
                                        "Mandate $umn · Tap for source SMS (${item.sourceSmsId})"
                                    } ?: item.subtitle?.let { sub ->
                                        "$sub · Tap for source SMS"
                                    } ?: item.referenceCode?.let { ref ->
                                        "$ref · Tap for source SMS"
                                    }
                                    if (detailLine != null) {
                                        Text(
                                            text = detailLine,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = badgeBg,
                                    ) {
                                        Text(
                                            text = badgeLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = badgeFg,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                if (item.amountPaise > 0L) {
                                    Text(
                                        text = InrCurrencyFormatter.formatRupeesFromPaise(item.amountPaise),
                                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }

                            if (item.confirmationStatus == ReminderConfirmationStatus.NEEDS_CONFIRMATION) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Button(
                                        onClick = { onConfirmReminder(item.reminderId) },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("confirm_reminder_${item.reminderId}"),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary,
                                        ),
                                    ) {
                                        Text("Confirm")
                                    }
                                    OutlinedButton(
                                        onClick = { onDismissReminder(item.reminderId) },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("dismiss_reminder_${item.reminderId}"),
                                    ) {
                                        Text("Dismiss")
                                    }
                                }
                            }
                        }
                    }
                }

                if (!capabilities.nonAutoPayTravelAndBillRemindersEnabled) {
                    item(key = "autopay_scope_notice") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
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
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "Only RBI AutoPay pre-debit notices are active in this release. Travel, utility bill, delivery, and appointment reminders are coming in a future update.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
