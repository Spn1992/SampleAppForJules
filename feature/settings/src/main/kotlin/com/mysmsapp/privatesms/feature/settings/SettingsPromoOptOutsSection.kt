package com.mysmsapp.privatesms.feature.settings

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal object SettingsPromoOptOutsTestTags {
    const val SECTION = "settings_promo_opt_outs_section"
    const val EXPLANATION = "settings_promo_opt_outs_explanation"
    const val ERROR_BANNER = "settings_promo_opt_outs_error_banner"
    const val EMPTY_STATE = "settings_promo_opt_outs_empty_state"

    fun senderRow(normalizedSenderKey: String): String = "settings_promo_opt_out_row_$normalizedSenderKey"

    fun modeBadge(normalizedSenderKey: String): String = "settings_promo_opt_out_mode_$normalizedSenderKey"

    fun reenableButton(normalizedSenderKey: String): String = "settings_promo_opt_out_reenable_$normalizedSenderKey"
}

@Composable
internal fun SettingsPromoOptOutsSection(
    records: List<PromoOptOutRecord>,
    errorMessage: String?,
    onReenableSender: (String) -> Unit,
    modifier: Modifier = Modifier,
    zoneId: ZoneId = ZoneId.systemDefault(),
) {
    Column(
        modifier = modifier.fillMaxWidth().testTag(SettingsPromoOptOutsTestTags.SECTION),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_promo_opt_outs_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(SettingsPromoOptOutsTestTags.EXPLANATION),
        )
        if (!errorMessage.isNullOrBlank()) {
            AccessibleStatusBanner(
                message = errorMessage,
                severity = AccessibleStatusBannerSeverity.Error,
                modifier = Modifier.testTag(SettingsPromoOptOutsTestTags.ERROR_BANNER),
            )
        }
        if (records.isEmpty()) {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Empty,
                title = stringResource(R.string.settings_promo_opt_outs_empty_title),
                message = stringResource(R.string.settings_promo_opt_outs_empty_body),
                icon = Icons.Outlined.NotificationsOff,
                modifier = Modifier.testTag(SettingsPromoOptOutsTestTags.EMPTY_STATE),
            )
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                records.forEachIndexed { index, record ->
                    PromoOptOutSenderRow(
                        record = record,
                        zoneId = zoneId,
                        onReenableClick = { onReenableSender(record.rawSender) },
                    )
                    if (index < records.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

internal fun promoOptOutItemKey(
    record: PromoOptOutRecord,
    index: Int,
): String =
    if (record.normalizedSenderKey.isNotBlank()) {
        "promo_opt_out_${record.normalizedSenderKey}"
    } else {
        "promo_opt_out_blank_$index"
    }

@Composable
internal fun PromoOptOutSenderRow(
    record: PromoOptOutRecord,
    zoneId: ZoneId,
    onReenableClick: () -> Unit,
) {
    val displaySender = record.rawSender.ifBlank { record.normalizedSenderKey }
    val modeLabel =
        stringResource(
            if (record.mode == PromoOptOutMode.STOP_SMS_SENT) {
                R.string.settings_promo_opt_outs_mode_stop_sent
            } else {
                R.string.settings_promo_opt_outs_mode_local_mute
            },
        )
    val locale = LocalLocale.current.platformLocale
    val formattedDate =
        remember(record.optedOutAtEpochMillis, zoneId, locale) {
            formatPromoOptOutDate(record.optedOutAtEpochMillis, zoneId, locale)
        }
    val reenableCd =
        displaySender.takeIf { it.isNotBlank() }?.let {
            stringResource(R.string.settings_promo_opt_outs_reenable_cd, it)
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .testTag(SettingsPromoOptOutsTestTags.senderRow(record.normalizedSenderKey)),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = displaySender,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            PromoOptOutModeBadge(
                label = modeLabel,
                isStopSent = record.mode == PromoOptOutMode.STOP_SMS_SENT,
                modifier = Modifier.testTag(SettingsPromoOptOutsTestTags.modeBadge(record.normalizedSenderKey)),
            )
        }
        Text(
            text = stringResource(R.string.settings_promo_opt_outs_date_format, formattedDate),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = onReenableClick,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(SettingsPromoOptOutsTestTags.reenableButton(record.normalizedSenderKey))
                    .then(
                        if (reenableCd != null) {
                            Modifier.semantics { contentDescription = reenableCd }
                        } else {
                            Modifier
                        },
                    ),
        ) {
            Text(text = stringResource(R.string.settings_promo_opt_outs_reenable_cta))
        }
    }
}

@Composable
private fun PromoOptOutModeBadge(
    label: String,
    isStopSent: Boolean,
    modifier: Modifier = Modifier,
) {
    val containerColor =
        if (isStopSent) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        }
    val contentColor =
        if (isStopSent) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        }
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) {},
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

private val PROMO_OPT_OUT_DATE_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

internal fun cachedPromoOptOutDateFormatter(locale: Locale): DateTimeFormatter =
    PROMO_OPT_OUT_DATE_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
        DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(targetLocale)
    }

private fun formatPromoOptOutDate(
    epochMillis: Long,
    zoneId: ZoneId,
    locale: Locale,
): String {
    val formatter = cachedPromoOptOutDateFormatter(locale)
    return Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .toLocalDate()
        .format(formatter)
}

@Composable
internal fun promoOptOutsSummaryText(uiState: SettingsUiState): String =
    promoOptOutsSummaryText(
        uiState = uiState,
        resources = LocalResources.current,
    )

internal fun promoOptOutsSummaryText(
    uiState: SettingsUiState,
    resources: Resources,
): String =
    if (uiState.promoOptOutRecords.isEmpty()) {
        resources.getString(R.string.settings_promo_opt_outs_summary_empty)
    } else {
        resources.getQuantityString(
            R.plurals.settings_promo_opt_outs_summary_count,
            uiState.promoOptOutRecords.size,
            uiState.promoOptOutRecords.size,
        )
    }
