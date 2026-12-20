package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal val BlockRuleType.labelRes: Int
    get() =
        when (this) {
            BlockRuleType.SENDER -> R.string.blocking_rule_type_sender
            BlockRuleType.HEADER -> R.string.blocking_rule_type_header
            BlockRuleType.PREFIX -> R.string.blocking_rule_type_prefix
            BlockRuleType.KEYWORD -> R.string.blocking_rule_type_keyword
        }

internal val BlockingRuleKind.labelRes: Int
    get() =
        when (this) {
            BlockingRuleKind.SENDER -> R.string.blocking_rule_type_sender
            BlockingRuleKind.HEADER -> R.string.blocking_rule_type_header
            BlockingRuleKind.PREFIX -> R.string.blocking_rule_type_prefix
            BlockingRuleKind.KEYWORD -> R.string.blocking_rule_type_keyword
            BlockingRuleKind.WILDCARD -> R.string.blocking_rule_type_wildcard
            BlockingRuleKind.NON_NUMERIC -> R.string.blocking_rule_type_non_numeric
            BlockingRuleKind.INTERNATIONAL_PREFIX -> R.string.blocking_rule_type_intl_prefix
        }

internal val BlockingRuleKind.placeholderRes: Int?
    get() =
        when (this) {
            BlockingRuleKind.SENDER -> R.string.blocking_placeholder_sender
            BlockingRuleKind.HEADER -> R.string.blocking_placeholder_header
            BlockingRuleKind.PREFIX -> R.string.blocking_placeholder_prefix
            BlockingRuleKind.KEYWORD -> R.string.blocking_placeholder_keyword
            BlockingRuleKind.WILDCARD -> R.string.blocking_placeholder_wildcard
            BlockingRuleKind.INTERNATIONAL_PREFIX -> R.string.blocking_placeholder_intl_prefix
            BlockingRuleKind.NON_NUMERIC -> null
        }

internal val BlockingRuleKind.helperHintRes: Int?
    get() =
        when (this) {
            BlockingRuleKind.WILDCARD -> R.string.blocking_hint_wildcard
            BlockingRuleKind.INTERNATIONAL_PREFIX -> R.string.blocking_hint_intl_prefix
            else -> null
        }

@Composable
internal fun formatRulePatternDisplay(
    kind: BlockingRuleKind,
    pattern: String,
): String =
    when (kind) {
        BlockingRuleKind.NON_NUMERIC -> stringResource(R.string.blocking_non_numeric_rule_summary)
        BlockingRuleKind.INTERNATIONAL_PREFIX ->
            when {
                pattern == ExtendedBlockRuleMatcher.NON_LOCAL_INTERNATIONAL_INPUT ||
                    pattern.equals("NON_LOCAL", ignoreCase = true) ->
                    stringResource(R.string.blocking_intl_non_local_rule_summary)

                pattern.startsWith("!") && pattern.length > 1 ->
                    stringResource(R.string.blocking_intl_non_local_except_format, pattern.substring(1))

                else -> pattern
            }

        else -> pattern
    }

@Composable
internal fun BlockingTextResource.resolve(): String =
    when (this) {
        is BlockingTextResource.Plain -> stringResource(resId)
        is BlockingTextResource.WithArg -> stringResource(resId, arg)
        is BlockingTextResource.WithRuleType -> {
            val locale = LocalLocale.current.platformLocale
            val ruleLabel = stringResource(ruleType.labelRes).lowercase(locale)
            stringResource(resId, ruleLabel)
        }

        is BlockingTextResource.WithRuleKind -> {
            val locale = LocalLocale.current.platformLocale
            val ruleLabel = stringResource(ruleKind.labelRes).lowercase(locale)
            stringResource(resId, ruleLabel)
        }

        is BlockingTextResource.Plural -> pluralStringResource(resId, quantity, quantity)
    }

private const val QUARANTINE_TIMESTAMP_PATTERN = "MMM d · h:mm a"
private val QUARANTINE_TIMESTAMP_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

internal fun quarantineTimestampFormatter(locale: Locale = Locale.getDefault()): DateTimeFormatter =
    QUARANTINE_TIMESTAMP_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
        DateTimeFormatter.ofPattern(QUARANTINE_TIMESTAMP_PATTERN, targetLocale)
    }

internal fun formatQuarantineTimestamp(
    epochMillis: Long,
    locale: Locale = Locale.getDefault(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .format(quarantineTimestampFormatter(locale))

internal data class Report1909ValidationUiState(
    val showSenderError: Boolean,
    val showExcerptError: Boolean,
    val showValidationHint: Boolean,
    val canAttemptSubmit: Boolean,
)

internal fun Report1909Draft.resolveValidationUiState(
    isSubmitting: Boolean,
    hasErrorMessage: Boolean,
    senderTouched: Boolean,
    excerptTouched: Boolean,
    submitAttempted: Boolean,
): Report1909ValidationUiState {
    val anyInteraction = senderTouched || excerptTouched || submitAttempted
    return Report1909ValidationUiState(
        showSenderError = (senderTouched || submitAttempted) && senderAddress.isBlank(),
        showExcerptError = (excerptTouched || submitAttempted) && messageExcerpt.isBlank(),
        showValidationHint = anyInteraction && !isValid && !hasErrorMessage,
        canAttemptSubmit = !isSubmitting && (isValid || (!submitAttempted && !hasErrorMessage)),
    )
}

@Composable
internal fun ConfirmDeleteRuleDialog(
    rule: BlockRuleItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val displayPattern = formatRulePatternDisplay(rule.kind, rule.pattern)
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("blocking_confirm_delete_rule_dialog"),
        title = stringResource(R.string.blocking_confirm_delete_rule_title),
        text = {
            Text(
                text =
                    stringResource(
                        R.string.blocking_confirm_delete_rule_body,
                        displayPattern,
                        stringResource(rule.kind.labelRes),
                    ),
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.error,
                        contentColor = colors.onError,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_confirm_delete_rule_confirm"),
            ) {
                Text(stringResource(R.string.blocking_confirm_delete_rule_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_confirm_delete_rule_cancel"),
            ) {
                Text(stringResource(R.string.blocking_cancel))
            }
        },
    )
}

@Composable
internal fun ConfirmDeleteQuarantinedDialog(
    item: QuarantinedMessageItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val senderDisplay = item.senderAddress.ifBlank { stringResource(R.string.blocking_unknown_sender) }
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("blocking_confirm_delete_message_dialog"),
        title = stringResource(R.string.blocking_confirm_delete_message_title),
        text = {
            Text(
                text = stringResource(R.string.blocking_confirm_delete_message_body, senderDisplay),
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.error,
                        contentColor = colors.onError,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_confirm_delete_message_confirm"),
            ) {
                Text(stringResource(R.string.blocking_confirm_delete_message_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_confirm_delete_message_cancel"),
            ) {
                Text(stringResource(R.string.blocking_cancel))
            }
        },
    )
}

@Composable
internal fun ConfirmBulkDeleteQuarantinedDialog(
    itemCount: Int,
    isEmptyQuarantine: Boolean,
    isFilteredScope: Boolean,
    onMoveToRecycleBin: () -> Unit,
    onRequestPermanentDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val titleRes =
        when {
            isEmptyQuarantine && isFilteredScope -> R.string.blocking_confirm_empty_filtered_title
            isEmptyQuarantine -> R.string.blocking_confirm_empty_quarantine_title
            else -> R.string.blocking_confirm_bulk_delete_title
        }
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("blocking_confirm_bulk_delete_dialog"),
        title = stringResource(titleRes),
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.blocking_confirm_bulk_delete_body,
                            itemCount,
                            itemCount,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onRequestPermanentDelete,
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            contentColor = colors.error,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("blocking_confirm_bulk_delete_permanent_option"),
                ) {
                    Text(stringResource(R.string.blocking_confirm_bulk_delete_permanent_option_cta))
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onMoveToRecycleBin,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_confirm_bulk_delete_move_to_bin"),
            ) {
                Text(
                    pluralStringResource(
                        R.plurals.blocking_confirm_bulk_delete_move_to_bin_cta,
                        itemCount,
                        itemCount,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_confirm_bulk_delete_cancel"),
            ) {
                Text(stringResource(R.string.blocking_cancel))
            }
        },
    )
}

@Composable
internal fun ConfirmPermanentBulkDeleteQuarantinedDialog(
    itemCount: Int,
    onConfirmPermanentDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.blocking_confirm_permanent_bulk_delete_title),
        impactSummary =
            pluralStringResource(
                R.plurals.blocking_confirm_permanent_bulk_delete_body,
                itemCount,
                itemCount,
            ),
        confirmLabel =
            pluralStringResource(
                R.plurals.blocking_confirm_permanent_bulk_delete_cta,
                itemCount,
                itemCount,
            ),
        onConfirm = onConfirmPermanentDelete,
        onDismiss = onDismiss,
        dialogTestTag = "blocking_confirm_permanent_bulk_delete_dialog",
        confirmTestTag = "blocking_confirm_permanent_bulk_delete_confirm",
        dismissTestTag = "blocking_confirm_permanent_bulk_delete_cancel",
    )
}
