package com.mysmsapp.privatesms.feature.blocking

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleListEmptyState
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@StringRes
internal fun report1909FailureMessageRes(rawReason: String?): Int {
    val normalized = rawReason?.trim().orEmpty()
    return when {
        normalized.equals("Default SMS role required", ignoreCase = true) ->
            R.string.blocking_report_1909_failure_default_sms_required

        normalized.equals("Missing recipient or message text", ignoreCase = true) ->
            R.string.blocking_report_1909_failure_missing_details

        normalized.equals("Selected SIM is no longer active", ignoreCase = true) ->
            R.string.blocking_report_1909_failure_inactive_sim

        normalized.equals("One or more messages failed to send", ignoreCase = true) ||
            normalized.equals("Retry dispatch failed", ignoreCase = true) ->
            R.string.blocking_report_1909_failure_send_failed

        else -> R.string.blocking_report_1909_failure_generic
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun Report1909HistoryOverlay(
    overlay: BlockingOverlayState.Report1909History,
    historyState: Report1909HistoryContentState,
    filteredReports: List<Trai1909ReportItem>,
    filterQuery: String,
    onDismissStatusBanner: () -> Unit,
    onRetryLoad: () -> Unit,
    onFilterQueryChanged: (String) -> Unit,
    onClearFilter: () -> Unit,
    onReReportOrRetry: (Trai1909ReportItem) -> Unit,
    onRequestDeleteEntry: (Trai1909ReportItem) -> Unit,
    onConfirmDeleteEntry: (String) -> Unit,
    onDismissDeleteConfirmation: () -> Unit,
    onNewReport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val statusBannerMessage = overlay.statusBannerRes?.resolve() ?: overlay.statusBannerMessage
    val statusBannerIsError = overlay.statusBannerIsError
    val pendingDeleteEntry = overlay.pendingDeleteEntry
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceContainerLowest,
        securePolicy = SecureFlagPolicy.SecureOn,
        testTag = "report_1909_history_overlay",
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .testTag("report_1909_history_sheet_content"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    Column(modifier = titleModifier) {
                        Text(
                            text = stringResource(R.string.blocking_report_1909_history_title),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = stringResource(R.string.blocking_report_1909_history_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                },
                trailingContent = {
                    TextButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("report_1909_history_close_button"),
                    ) {
                        Text(stringResource(R.string.blocking_close))
                    }
                },
            )

            statusBannerMessage?.let { bannerText ->
                AccessibleStatusBanner(
                    message = bannerText,
                    severity =
                        if (statusBannerIsError) {
                            AccessibleStatusBannerSeverity.Error
                        } else {
                            AccessibleStatusBannerSeverity.Info
                        },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("report_1909_history_status_banner"),
                    actionsContent = {
                        TextButton(
                            onClick = onDismissStatusBanner,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("report_1909_history_status_banner_dismiss"),
                        ) {
                            Text(stringResource(R.string.blocking_dismiss))
                        }
                    },
                )
            }

            if (historyState is Report1909HistoryContentState.Populated) {
                Report1909HistoryFilterBar(
                    filterQuery = filterQuery,
                    onFilterQueryChanged = onFilterQueryChanged,
                    onClearFilter = onClearFilter,
                )
            }

            when (historyState) {
                Report1909HistoryContentState.Loading -> {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                    ) {
                        AccessibleStatePlaceholder(
                            kind = AccessibleStatePlaceholderKind.Loading,
                            message = stringResource(R.string.blocking_report_1909_history_loading),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("report_1909_history_loading_state"),
                        )
                    }
                }

                is Report1909HistoryContentState.Error -> {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                    ) {
                        AccessibleStatePlaceholder(
                            kind = AccessibleStatePlaceholderKind.Error,
                            message = historyState.messageRes?.resolve() ?: historyState.message,
                            icon = Icons.Outlined.ErrorOutline,
                            actionLabel = stringResource(R.string.blocking_retry),
                            onActionClick = onRetryLoad,
                            actionTestTag = "report_1909_history_retry_button",
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("report_1909_history_error_state"),
                        )
                    }
                }

                Report1909HistoryContentState.Empty -> {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                    ) {
                        AccessibleListEmptyState(
                            icon = Icons.Outlined.History,
                            title = stringResource(R.string.blocking_report_1909_history_empty_title),
                            message = stringResource(R.string.blocking_report_1909_history_empty_body),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("report_1909_history_empty_state"),
                            actionContent = {
                                Button(
                                    onClick = onNewReport,
                                    shape = CircleShape,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("report_1909_history_new_report_button"),
                                ) {
                                    Text(stringResource(R.string.blocking_report_1909))
                                }
                            },
                        )
                    }
                }

                is Report1909HistoryContentState.Populated -> {
                    if (filteredReports.isEmpty()) {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState()),
                        ) {
                            AccessibleListEmptyState(
                                icon = Icons.Outlined.History,
                                title = stringResource(R.string.blocking_report_1909_history_filtered_empty_title),
                                message = stringResource(R.string.blocking_report_1909_history_filtered_empty_body),
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .testTag("report_1909_history_filtered_empty_state"),
                                actionContent = {
                                    PrivateSmsOutlinedButton(
                                        onClick = onClearFilter,
                                        modifier =
                                            Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("report_1909_history_clear_filter_cta"),
                                    ) {
                                        Text(stringResource(R.string.blocking_clear_filter_cta))
                                    }
                                },
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false)
                                    .heightIn(max = 420.dp)
                                    .testTag("report_1909_history_list"),
                            contentPadding = PaddingValues(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(
                                items = filteredReports,
                                key = { it.reportId },
                            ) { item ->
                                Report1909HistoryCard(
                                    item = item,
                                    onReReportOrRetry = { onReReportOrRetry(item) },
                                    onDelete = { onRequestDeleteEntry(item) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDeleteEntry?.let { entryToDelete ->
        ConfirmDeleteReport1909HistoryDialog(
            item = entryToDelete,
            onConfirm = { onConfirmDeleteEntry(entryToDelete.reportId) },
            onDismiss = onDismissDeleteConfirmation,
        )
    }
}

@Composable
private fun Report1909HistoryFilterBar(
    filterQuery: String,
    onFilterQueryChanged: (String) -> Unit,
    onClearFilter: () -> Unit,
) {
    AdaptiveKeyValueRow(
        horizontalSpacing = 8.dp,
        verticalSpacing = 8.dp,
        labelContent = { labelModifier ->
            PrivateSmsLabeledTextField(
                value = filterQuery,
                onValueChange = onFilterQueryChanged,
                label = stringResource(R.string.blocking_report_1909_history_filter_label),
                placeholder = stringResource(R.string.blocking_report_1909_history_filter_placeholder),
                singleLine = true,
                modifier =
                    labelModifier
                        .fillMaxWidth()
                        .testTag("report_1909_history_filter_input"),
            )
        },
        valueContent = {
            if (filterQuery.isNotBlank()) {
                TextButton(
                    onClick = onClearFilter,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("report_1909_history_clear_filter_button"),
                ) {
                    Text(stringResource(R.string.blocking_clear_filter_cta))
                }
            }
        },
    )
}

@Suppress("LongMethod")
@Composable
private fun Report1909HistoryCard(
    item: Trai1909ReportItem,
    onReReportOrRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val locale = LocalLocale.current.platformLocale
    val formattedTime = formatQuarantineTimestamp(item.createdAtEpochMillis, locale = locale)
    val senderDisplay = item.senderAddress.ifBlank { stringResource(R.string.blocking_unknown_sender) }
    val relaxLineCaps = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE

    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("report_1909_history_row_${item.reportId}"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    Column(modifier = titleModifier) {
                        Text(
                            text = senderDisplay,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                            maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = formattedTime,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                },
                trailingContent = {
                    Report1909StatusBadge(item = item)
                },
            )

            Text(
                text = item.complaintExcerpt,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            if (item.status == Trai1909ReportStatus.ACKNOWLEDGED && !item.carrierReferenceId.isNullOrBlank()) {
                Text(
                    text =
                        stringResource(
                            R.string.blocking_report_1909_history_ref_format,
                            item.carrierReferenceId,
                        ),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.primary,
                    modifier = Modifier.testTag("report_1909_history_ref_${item.reportId}"),
                )
            }

            if (item.status == Trai1909ReportStatus.FAILED) {
                Text(
                    text = stringResource(report1909FailureMessageRes(item.failureReason)),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                    modifier = Modifier.testTag("report_1909_history_failure_${item.reportId}"),
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val actionLabelRes =
                    if (item.status == Trai1909ReportStatus.FAILED) {
                        R.string.blocking_report_1909_history_retry_cta
                    } else {
                        R.string.blocking_report_1909_history_rereport_cta
                    }
                PrivateSmsOutlinedButton(
                    onClick = onReReportOrRetry,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("report_1909_history_rereport_${item.reportId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(actionLabelRes))
                }

                IconButton(
                    onClick = onDelete,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("report_1909_history_delete_${item.reportId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription =
                            stringResource(
                                R.string.blocking_report_1909_history_delete_cd_format,
                                senderDisplay,
                            ),
                        tint = colors.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun Report1909StatusBadge(item: Trai1909ReportItem) {
    val colors = MaterialTheme.colorScheme
    val style =
        when (item.status) {
            Trai1909ReportStatus.QUEUED ->
                Report1909StatusBadgeStyle(
                    containerColor = colors.secondaryContainer,
                    contentColor = colors.onSecondaryContainer,
                    labelText = stringResource(R.string.blocking_report_1909_status_queued),
                    statusDescription = stringResource(R.string.blocking_report_1909_status_queued_cd),
                )

            Trai1909ReportStatus.FAILED -> {
                val plainReason = stringResource(report1909FailureMessageRes(item.failureReason))
                Report1909StatusBadgeStyle(
                    containerColor = colors.errorContainer,
                    contentColor = colors.onErrorContainer,
                    labelText = stringResource(R.string.blocking_report_1909_status_failed),
                    statusDescription =
                        stringResource(R.string.blocking_report_1909_status_failed_reason_cd, plainReason),
                )
            }

            Trai1909ReportStatus.ACKNOWLEDGED -> {
                val refId = item.carrierReferenceId.orEmpty()
                Report1909StatusBadgeStyle(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                    labelText = stringResource(R.string.blocking_report_1909_status_acknowledged),
                    statusDescription =
                        if (refId.isNotBlank()) {
                            stringResource(R.string.blocking_report_1909_status_acknowledged_ref_cd, refId)
                        } else {
                            stringResource(R.string.blocking_report_1909_status_acknowledged_cd)
                        },
                )
            }
        }

    Surface(
        color = style.containerColor,
        contentColor = style.contentColor,
        shape = CircleShape,
        modifier =
            Modifier
                .semantics(mergeDescendants = true) {
                    contentDescription = style.statusDescription
                }.testTag("report_1909_history_status_${item.reportId}"),
    ) {
        Text(
            text = style.labelText,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

private data class Report1909StatusBadgeStyle(
    val containerColor: androidx.compose.ui.graphics.Color,
    val contentColor: androidx.compose.ui.graphics.Color,
    val labelText: String,
    val statusDescription: String,
)

@Composable
internal fun ConfirmDeleteReport1909HistoryDialog(
    item: Trai1909ReportItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val senderDisplay = item.senderAddress.ifBlank { stringResource(R.string.blocking_unknown_sender) }
    val carrierRef = item.carrierReferenceId?.trim().orEmpty()
    val impactSummary =
        if (carrierRef.isNotEmpty()) {
            stringResource(
                R.string.blocking_confirm_delete_report_1909_body_with_ref,
                senderDisplay,
                carrierRef,
            )
        } else {
            stringResource(
                R.string.blocking_confirm_delete_report_1909_body,
                senderDisplay,
            )
        }
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.blocking_confirm_delete_report_1909_title),
        impactSummary = impactSummary,
        confirmLabel = stringResource(R.string.blocking_confirm_delete_report_1909_cta),
        cancelLabel = stringResource(R.string.blocking_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        dialogTestTag = "report_1909_history_confirm_delete_dialog",
        confirmTestTag = "report_1909_history_confirm_delete_confirm",
        dismissTestTag = "report_1909_history_confirm_delete_cancel",
    )
}
