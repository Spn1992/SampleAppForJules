package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.scheduleSectionHeaderItem
import com.mysmsapp.privatesms.core.model.SmartReminderItem

internal fun LazyListScope.remindersAutoPaySection(
    showLockedNotice: Boolean,
    visibleAutoPay: List<SmartReminderItem>,
    onOpenSourceSms: (String) -> Unit,
    noticeCardContent: @Composable (SmartReminderItem, () -> Unit) -> Unit,
) {
    if (showLockedNotice) {
        scheduleSectionHeaderItem(
            key = "autopay_notices_header",
            title = "RBI AutoPay Notices",
        )
        item(key = "autopay_locked_notice") {
            AutoPayLockedNoticeCard()
        }
    } else if (visibleAutoPay.isNotEmpty()) {
        scheduleSectionHeaderItem(
            key = "autopay_notices_header",
            title = "RBI AutoPay Notices (${visibleAutoPay.size})",
        )
        items(
            items = visibleAutoPay,
            key = { "autopay_${it.reminderId}" },
        ) { notice ->
            noticeCardContent(notice) { onOpenSourceSms(notice.sourceSmsId) }
        }
    }
}

@Composable
internal fun AutoPayLockedNoticeCard(modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.AUTOPAY_LOCKED_NOTICE),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "AutoPay notices hidden",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Unlock Finance Passbook to view RBI AutoPay notices and source SMS.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
