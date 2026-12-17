package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.scheduleSectionHeaderItem
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.SmartReminderItem

internal data class AutoPayLockedConfig(
    val headerTitle: String = "",
    val onUnlockFinanceClick: () -> Unit = {},
    val recoveryGuidance: String? = null,
)

internal fun LazyListScope.remindersAutoPaySection(
    showLockedNotice: Boolean,
    visibleAutoPay: List<SmartReminderItem>,
    onOpenSourceSms: (String) -> Unit,
    lockedConfig: AutoPayLockedConfig = AutoPayLockedConfig(),
    noticeCardContent: @Composable (SmartReminderItem, () -> Unit) -> Unit,
) {
    if (showLockedNotice) {
        scheduleSectionHeaderItem(
            key = "autopay_notices_header",
            title = lockedConfig.headerTitle,
        )
        item(key = "autopay_locked_notice") {
            AutoPayLockedNoticeCard(
                onUnlockClick = lockedConfig.onUnlockFinanceClick,
                recoveryGuidance = lockedConfig.recoveryGuidance,
            )
        }
    } else if (visibleAutoPay.isNotEmpty()) {
        scheduleSectionHeaderItem(
            key = "autopay_notices_header",
            title = lockedConfig.headerTitle,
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
internal fun AutoPayLockedNoticeCard(
    onUnlockClick: () -> Unit = {},
    recoveryGuidance: String? = null,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, extended.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.AUTOPAY_LOCKED_NOTICE),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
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
                        text = stringResource(R.string.reminders_autopay_locked_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.reminders_autopay_locked_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedButton(
                onClick = onUnlockClick,
                shape = CircleShape,
                border = BorderStroke(1.dp, extended.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(RemindersTestTags.AUTOPAY_UNLOCK_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.reminders_autopay_unlock_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (!recoveryGuidance.isNullOrBlank()) {
                Text(
                    text = recoveryGuidance,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag(RemindersTestTags.AUTOPAY_RECOVERY_GUIDANCE),
                )
            }
        }
    }
}

@Composable
internal fun RemindersErrorBanner(
    message: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AccessibleStatusBanner(
        message = message,
        severity = AccessibleStatusBannerSeverity.Error,
        modifier = modifier.testTag(RemindersTestTags.ERROR_BANNER),
        actionsContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canRetry) {
                    TextButton(
                        onClick = onRetry,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(RemindersTestTags.ERROR_RETRY_BUTTON),
                    ) {
                        Text(
                            text = stringResource(R.string.reminders_error_retry_action),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(RemindersTestTags.ERROR_DISMISS_BUTTON),
                ) {
                    Text(
                        text = stringResource(R.string.reminders_error_dismiss_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        },
    )
}
