package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import kotlin.math.abs

object PassbookAccountBalanceHistoryTestTags {
    const val SHEET = "passbook_account_balance_history_sheet"
    const val CLOSE_BUTTON = "passbook_account_balance_history_close"
    const val RANGE_GROUP = "passbook_account_balance_history_range_group"
    const val RANGE_30D = "passbook_account_balance_history_range_30d"
    const val RANGE_90D = "passbook_account_balance_history_range_90d"
    const val RANGE_ALL = "passbook_account_balance_history_range_all"
    const val SUMMARY_STRIP = "passbook_account_balance_history_summary"
    const val CHART = "passbook_account_balance_history_chart"
    const val EMPTY_STATE = "passbook_account_balance_history_empty"
    const val SHOW_ALL_TIME_BUTTON = "passbook_account_balance_history_show_all_time"

    fun checkpointRow(transactionId: String): String = "passbook_account_history_checkpoint_$transactionId"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PassbookAccountBalanceHistorySheet(
    account: FinancialAccountRef,
    accountDisplayLabel: String,
    transactions: List<FinancialTransaction>,
    hideBalances: Boolean,
    referenceTimeMillis: Long,
    onSelectTransaction: (String) -> Unit,
    onDismiss: () -> Unit,
    initialRange: AccountBalanceHistoryRange = AccountBalanceHistoryRange.DAYS_30,
) {
    var selectedRange by rememberSaveable(account.accountId, initialRange) {
        mutableStateOf(initialRange)
    }
    val history =
        remember(account, transactions, selectedRange, referenceTimeMillis) {
            PassbookAccountBalanceHistoryCalculator.buildHistory(
                account = account,
                transactions = transactions,
                range = selectedRange,
                referenceTimeMillis = referenceTimeMillis,
            )
        }
    val sheetTitle =
        if (account.accountKind.isCreditCard) {
            stringResource(R.string.passbook_account_history_limit_title)
        } else {
            stringResource(R.string.passbook_account_history_title)
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        testTag = PassbookAccountBalanceHistoryTestTags.SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        FlagSecureScreenEffect(enabled = true)
        val sheetView = LocalView.current
        DisposableEffect(sheetView) {
            val sheetWindow = (sheetView.parent as? DialogWindowProvider)?.window
            val token = sheetWindow?.let(FlagSecureWindowController::acquireFlagSecureToken)
            onDispose {
                if (sheetWindow != null && token != null) {
                    FlagSecureWindowController.releaseFlagSecure(sheetWindow, token)
                }
            }
        }

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
        ) {
            AccountBalanceHistoryHeader(
                title = sheetTitle,
                accountDisplayLabel = accountDisplayLabel,
                onDismiss = onDismiss,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AccountBalanceHistoryRangeSelector(
                    selectedRange = selectedRange,
                    onSelectRange = { selectedRange = it },
                )

                if (history.isEmpty) {
                    AccountBalanceHistoryEmptyCard(
                        hasCheckpointsInAllTime = history.totalAccountCheckpointCount > 0,
                        onShowAllTime = { selectedRange = AccountBalanceHistoryRange.ALL_TIME },
                    )
                } else {
                    AccountBalanceHistorySummaryStrip(
                        history = history,
                        hideBalances = hideBalances,
                    )
                    AccountBalanceHistoryChartCard(
                        title = sheetTitle,
                        history = history,
                        hideBalances = hideBalances,
                        onSelectCheckpoint = { checkpoint ->
                            onSelectTransaction(checkpoint.transactionId)
                        },
                    )
                    SectionHeader(
                        title = stringResource(R.string.passbook_account_history_checkpoints_heading, history.checkpoints.size),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            val checkpointsNewestFirst = remember(history.checkpoints) { history.checkpoints.asReversed() }
                            checkpointsNewestFirst.forEachIndexed { index, checkpoint ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                        thickness = 1.dp,
                                    )
                                }
                                AccountBalanceCheckpointRow(
                                    checkpoint = checkpoint,
                                    hideBalances = hideBalances,
                                    onClick = { onSelectTransaction(checkpoint.transactionId) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountBalanceHistoryHeader(
    title: String,
    accountDisplayLabel: String,
    onDismiss: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            SectionHeader(
                title = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = accountDisplayLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(
            onClick = onDismiss,
            modifier =
                Modifier
                    .size(48.dp)
                    .testTag(PassbookAccountBalanceHistoryTestTags.CLOSE_BUTTON),
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = stringResource(R.string.passbook_account_history_close_cd),
            )
        }
    }
}

@Composable
private fun AccountBalanceHistoryRangeSelector(
    selectedRange: AccountBalanceHistoryRange,
    onSelectRange: (AccountBalanceHistoryRange) -> Unit,
) {
    val label30d = stringResource(R.string.passbook_account_history_range_30d)
    val label90d = stringResource(R.string.passbook_account_history_range_90d)
    val labelAll = stringResource(R.string.passbook_account_history_range_all)
    val cd30d = stringResource(R.string.passbook_account_history_range_30d_cd)
    val cd90d = stringResource(R.string.passbook_account_history_range_90d_cd)
    val cdAll = stringResource(R.string.passbook_account_history_range_all_cd)

    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        groupModifier = Modifier.testTag(PassbookAccountBalanceHistoryTestTags.RANGE_GROUP),
    ) {
        RadioChip(
            selected = selectedRange == AccountBalanceHistoryRange.DAYS_30,
            onClick = { onSelectRange(AccountBalanceHistoryRange.DAYS_30) },
            label = { Text(text = label30d) },
            modifier =
                Modifier
                    .testTag(PassbookAccountBalanceHistoryTestTags.RANGE_30D)
                    .accessibleLabelWithContext(visibleLabel = label30d, supplementalContext = cd30d),
        )
        RadioChip(
            selected = selectedRange == AccountBalanceHistoryRange.DAYS_90,
            onClick = { onSelectRange(AccountBalanceHistoryRange.DAYS_90) },
            label = { Text(text = label90d) },
            modifier =
                Modifier
                    .testTag(PassbookAccountBalanceHistoryTestTags.RANGE_90D)
                    .accessibleLabelWithContext(visibleLabel = label90d, supplementalContext = cd90d),
        )
        RadioChip(
            selected = selectedRange == AccountBalanceHistoryRange.ALL_TIME,
            onClick = { onSelectRange(AccountBalanceHistoryRange.ALL_TIME) },
            label = { Text(text = labelAll) },
            modifier =
                Modifier
                    .testTag(PassbookAccountBalanceHistoryTestTags.RANGE_ALL)
                    .accessibleLabelWithContext(visibleLabel = labelAll, supplementalContext = cdAll),
        )
    }
}

@Composable
private fun AccountBalanceHistorySummaryStrip(
    history: AccountBalanceHistorySummary,
    hideBalances: Boolean,
) {
    val latestPaise = history.latestBalancePaise ?: return
    val latestDisplay = passbookMaskedAmountDisplay(latestPaise, hideBalances)
    val minDisplay = passbookMaskedAmountDisplay(history.minBalancePaise ?: latestPaise, hideBalances)
    val maxDisplay = passbookMaskedAmountDisplay(history.maxBalancePaise ?: latestPaise, hideBalances)
    val boundsVisual = stringResource(R.string.passbook_account_history_range_bounds, minDisplay.visualText, maxDisplay.visualText)
    val boundsSpoken = stringResource(R.string.passbook_account_history_range_bounds, minDisplay.spokenText, maxDisplay.spokenText)
    val latestLabel = stringResource(R.string.passbook_account_history_latest_label)
    val deltaVisual = history.periodDeltaPaise?.let { formatSignedCashflowDisplay(it, hideBalances) }
    val deltaSpoken = history.periodDeltaPaise?.let { formatSignedCashflowContentDescription(it, hideBalances) }
    val summaryCd =
        buildString {
            append(stringResource(R.string.passbook_account_history_summary_cd, latestLabel, latestDisplay.spokenText, boundsSpoken))
            if (deltaSpoken != null) {
                append(", ")
                append(stringResource(R.string.passbook_account_history_change_label))
                append(' ')
                append(deltaSpoken)
            }
        }
    val deltaColor =
        when {
            hideBalances || history.periodDeltaPaise == null -> MaterialTheme.colorScheme.onSurfaceVariant
            history.periodDeltaPaise > 0L -> MaterialTheme.colorScheme.primary
            history.periodDeltaPaise < 0L -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookAccountBalanceHistoryTestTags.SUMMARY_STRIP)
                .passbookMaskedContainerSemantics(contentDescription = summaryCd),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = latestLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = latestDisplay.visualText,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (deltaVisual != null) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_account_history_change_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = deltaVisual,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = deltaColor,
                        )
                    }
                }
            }
            Text(
                text = boundsVisual,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AccountBalanceHistoryChartCard(
    title: String,
    history: AccountBalanceHistorySummary,
    hideBalances: Boolean,
    onSelectCheckpoint: (AccountBalanceCheckpoint) -> Unit,
) {
    val checkpoints = history.checkpoints
    val latestPaise = history.latestBalancePaise ?: return
    val minPaise = history.minBalancePaise ?: latestPaise
    val maxPaise = history.maxBalancePaise ?: latestPaise
    val latestDisplay = passbookMaskedAmountDisplay(latestPaise, hideBalances)
    val minDisplay = passbookMaskedAmountDisplay(minPaise, hideBalances)
    val maxDisplay = passbookMaskedAmountDisplay(maxPaise, hideBalances)
    val chartCd =
        if (hideBalances) {
            stringResource(R.string.passbook_account_history_chart_masked_cd, title, checkpoints.size)
        } else {
            stringResource(
                R.string.passbook_account_history_chart_cd,
                title,
                checkpoints.size,
                latestDisplay.spokenText,
                minDisplay.spokenText,
                maxDisplay.spokenText,
            )
        }
    val lineColor = MaterialTheme.colorScheme.primary
    val fillStartColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
    val fillEndColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.0f)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    val dotOutlineColor = MaterialTheme.colorScheme.surfaceContainerLowest

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookAccountBalanceHistoryTestTags.CHART)
                .passbookMaskedContainerSemantics(contentDescription = chartCd),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (hideBalances) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 96.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.VisibilityOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.passbook_account_history_chart_masked),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Canvas(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(148.dp)
                            .pointerInput(checkpoints) {
                                detectTapGestures { tapOffset ->
                                    val idx =
                                        resolveChartTapCheckpointIndex(
                                            tapX = tapOffset.x,
                                            canvasWidth = size.width.toFloat(),
                                            checkpointCount = checkpoints.size,
                                        )
                                    checkpoints.getOrNull(idx)?.let(onSelectCheckpoint)
                                }
                            },
                ) {
                    val horizontalPad = 12.dp.toPx()
                    val verticalPad = 12.dp.toPx()
                    val plotWidth = (size.width - horizontalPad * 2f).coerceAtLeast(1f)
                    val plotHeight = (size.height - verticalPad * 2f).coerceAtLeast(1f)
                    val span = (maxPaise - minPaise).coerceAtLeast(1L)

                    drawLine(
                        color = gridColor,
                        start = Offset(horizontalPad, verticalPad),
                        end = Offset(size.width - horizontalPad, verticalPad),
                        strokeWidth = 1.dp.toPx(),
                    )
                    drawLine(
                        color = gridColor,
                        start = Offset(horizontalPad, size.height - verticalPad),
                        end = Offset(size.width - horizontalPad, size.height - verticalPad),
                        strokeWidth = 1.dp.toPx(),
                    )

                    val points =
                        checkpoints.mapIndexed { index, cp ->
                            val x =
                                if (checkpoints.size == 1) {
                                    horizontalPad + plotWidth / 2f
                                } else {
                                    horizontalPad + (plotWidth * index.toFloat() / (checkpoints.size - 1).toFloat())
                                }
                            val yFraction =
                                if (maxPaise == minPaise) {
                                    0.5f
                                } else {
                                    ((cp.balancePaise - minPaise).toDouble() / span.toDouble()).toFloat().coerceIn(0f, 1f)
                                }
                            val y = size.height - verticalPad - (plotHeight * yFraction)
                            Offset(x, y)
                        }

                    if (points.size >= 2) {
                        val linePath =
                            Path().apply {
                                moveTo(points.first().x, points.first().y)
                                for (i in 1 until points.size) {
                                    lineTo(points[i].x, points[i].y)
                                }
                            }
                        val fillPath =
                            Path().apply {
                                addPath(linePath)
                                lineTo(points.last().x, size.height - verticalPad)
                                lineTo(points.first().x, size.height - verticalPad)
                                close()
                            }
                        drawPath(
                            path = fillPath,
                            brush = Brush.verticalGradient(colors = listOf(fillStartColor, fillEndColor)),
                        )
                        drawPath(
                            path = linePath,
                            color = lineColor,
                            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }

                    points.forEach { pt ->
                        drawCircle(color = dotOutlineColor, radius = 6.dp.toPx(), center = pt)
                        drawCircle(color = lineColor, radius = 4.dp.toPx(), center = pt)
                    }
                }

                val firstDate = PassbookDateFormatters.formatDayMonth(checkpoints.first().occurredAtEpochMillis)
                val lastDate = PassbookDateFormatters.formatDayMonth(checkpoints.last().occurredAtEpochMillis)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = firstDate,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (checkpoints.size > 1) {
                        Text(
                            text = lastDate,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.passbook_account_history_chart_tap_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

internal fun resolveChartTapCheckpointIndex(
    tapX: Float,
    canvasWidth: Float,
    checkpointCount: Int,
): Int {
    if (checkpointCount <= 1 || canvasWidth <= 0f) return 0
    val step = canvasWidth / (checkpointCount - 1).toFloat()
    var bestIndex = 0
    var bestDistance = Float.MAX_VALUE
    for (i in 0 until checkpointCount) {
        val distance = abs(tapX - i * step)
        if (distance < bestDistance) {
            bestDistance = distance
            bestIndex = i
        }
    }
    return bestIndex
}

@Composable
private fun AccountBalanceHistoryEmptyCard(
    hasCheckpointsInAllTime: Boolean,
    onShowAllTime: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookAccountBalanceHistoryTestTags.EMPTY_STATE),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text =
                    stringResource(
                        if (hasCheckpointsInAllTime) {
                            R.string.passbook_account_history_empty_window_title
                        } else {
                            R.string.passbook_account_history_empty_title
                        },
                    ),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text =
                    stringResource(
                        if (hasCheckpointsInAllTime) {
                            R.string.passbook_account_history_empty_window_body
                        } else {
                            R.string.passbook_account_history_empty_body
                        },
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (hasCheckpointsInAllTime) {
                OutlinedButton(
                    onClick = onShowAllTime,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookAccountBalanceHistoryTestTags.SHOW_ALL_TIME_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_account_history_show_all_time))
                }
            }
        }
    }
}

@Composable
private fun AccountBalanceCheckpointRow(
    checkpoint: AccountBalanceCheckpoint,
    hideBalances: Boolean,
    onClick: () -> Unit,
) {
    val dateText = PassbookDateFormatters.formatCashDate(checkpoint.occurredAtEpochMillis)
    val txnAmountDisplay =
        passbookMaskedAmountDisplay(
            paise = checkpoint.transactionAmountPaise,
            hideBalances = hideBalances,
            showNegativeSign = checkpoint.direction == TransactionDirection.DEBIT,
            currencyCode = checkpoint.transactionCurrencyCode,
        )
    val balanceDisplay = passbookMaskedAmountDisplay(checkpoint.balancePaise, hideBalances)
    val balanceSpoken =
        if (checkpoint.balanceKind == PostTransactionBalanceKind.AVAILABLE_CREDIT_LIMIT) {
            stringResource(R.string.passbook_running_limit_spoken, balanceDisplay.spokenText)
        } else {
            stringResource(R.string.passbook_running_balance_spoken, balanceDisplay.spokenText)
        }
    val deltaVisual = checkpoint.deltaFromPreviousPaise?.let { formatSignedCashflowDisplay(it, hideBalances) }
    val rowCd =
        stringResource(
            R.string.passbook_account_history_checkpoint_cd,
            checkpoint.merchantDisplayName,
            dateText,
            txnAmountDisplay.spokenText,
            balanceSpoken,
        )
    val isLargeFont = LocalDensity.current.fontScale >= 1.3f

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(PassbookAccountBalanceHistoryTestTags.checkpointRow(checkpoint.transactionId))
                .clickable(role = Role.Button, onClick = onClick)
                .passbookMaskedContainerSemantics(
                    contentDescription = rowCd,
                    role = Role.Button,
                ).padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = checkpoint.merchantDisplayName,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (isLargeFont) 3 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$dateText · ${txnAmountDisplay.visualText}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (isLargeFont) 3 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = balanceDisplay.visualText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End,
            )
            if (deltaVisual != null) {
                val deltaPaise = checkpoint.deltaFromPreviousPaise
                val deltaColor =
                    when {
                        hideBalances -> MaterialTheme.colorScheme.onSurfaceVariant
                        deltaPaise > 0L -> MaterialTheme.colorScheme.primary
                        deltaPaise < 0L -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                Text(
                    text = deltaVisual,
                    style = MaterialTheme.typography.labelSmall,
                    color = deltaColor,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}
