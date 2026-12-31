package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.VisibilityOff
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import kotlin.math.abs
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

object PassbookAccountBalanceHistoryTestTags {
    const val SHEET = "passbook_account_balance_history_sheet"
    const val LIST = "passbook_account_balance_history_list"
    const val CLOSE_BUTTON = "passbook_account_balance_history_close"
    const val RANGE_GROUP = "passbook_account_balance_history_range_group"
    const val RANGE_30D = "passbook_account_balance_history_range_30d"
    const val RANGE_90D = "passbook_account_balance_history_range_90d"
    const val RANGE_ALL = "passbook_account_balance_history_range_all"
    const val SUMMARY_STRIP = "passbook_account_balance_history_summary"
    const val CHART = "passbook_account_balance_history_chart"
    const val LOADING_STATE = "passbook_account_balance_history_loading"
    const val EMPTY_STATE = "passbook_account_balance_history_empty"
    const val SHOW_ALL_TIME_BUTTON = "passbook_account_balance_history_show_all_time"

    fun checkpointRow(transactionId: String): String = "passbook_account_history_checkpoint_$transactionId"
}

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
    isLoadingHistory: Boolean = false,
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
            val checkpointsNewestFirst = remember(history.checkpoints) { history.checkpoints.asReversed() }
            val checkpointCardColor = MaterialTheme.colorScheme.surfaceContainerLowest
            val checkpointCardBorderColor = LocalPrivateSmsExtendedColors.current.controlBorder
            val checkpointDividerColor = MaterialTheme.colorScheme.outlineVariant

            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .testTag(PassbookAccountBalanceHistoryTestTags.LIST),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                item(key = "range_selector") {
                    Column(modifier = Modifier.padding(bottom = 12.dp)) {
                        AccountBalanceHistoryRangeSelector(
                            selectedRange = selectedRange,
                            onSelectRange = { selectedRange = it },
                        )
                    }
                }

                if (isLoadingHistory && history.isEmpty) {
                    item(key = "loading_card") {
                        val loadingLabel = stringResource(DesignSystemR.string.state_placeholder_loading_cd)
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag(PassbookAccountBalanceHistoryTestTags.LOADING_STATE)
                                    .semantics(mergeDescendants = true) {
                                        liveRegion = LiveRegionMode.Polite
                                    },
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AccessibleProgressIndicator(
                                    contentDescription = loadingLabel,
                                    variant = AccessibleProgressIndicatorVariant.Circular,
                                    modifier =
                                        Modifier
                                            .size(20.dp)
                                            .clearAndSetSemantics {},
                                    strokeWidth = 2.5.dp,
                                )
                                Text(
                                    text = loadingLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else if (history.isEmpty) {
                    item(key = "empty_card") {
                        AccountBalanceHistoryEmptyCard(
                            hasCheckpointsInAllTime = history.totalAccountCheckpointCount > 0,
                            onShowAllTime = { selectedRange = AccountBalanceHistoryRange.ALL_TIME },
                        )
                    }
                } else {
                    item(key = "summary_strip") {
                        Column(modifier = Modifier.padding(bottom = 12.dp)) {
                            AccountBalanceHistorySummaryStrip(
                                history = history,
                                hideBalances = hideBalances,
                            )
                        }
                    }
                    item(key = "chart_card") {
                        Column(modifier = Modifier.padding(bottom = 12.dp)) {
                            AccountBalanceHistoryChartCard(
                                title = sheetTitle,
                                history = history,
                                hideBalances = hideBalances,
                                onSelectCheckpoint = { checkpoint ->
                                    onSelectTransaction(checkpoint.transactionId)
                                },
                            )
                        }
                    }
                    item(key = "checkpoints_header") {
                        Column(modifier = Modifier.padding(bottom = 12.dp)) {
                            SectionHeader(
                                title =
                                    stringResource(
                                        R.string.passbook_account_history_checkpoints_heading,
                                        history.checkpoints.size,
                                    ),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    itemsIndexed(
                        items = checkpointsNewestFirst,
                        key = { _, checkpoint -> checkpoint.transactionId },
                    ) { index, checkpoint ->
                        val isFirst = index == 0
                        val isLast = index == checkpointsNewestFirst.lastIndex
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .checkpointCardItemFrame(
                                        isFirst = isFirst,
                                        isLast = isLast,
                                        containerColor = checkpointCardColor,
                                        borderColor = checkpointCardBorderColor,
                                        cornerRadius = 12.dp,
                                    ),
                        ) {
                            if (index > 0) {
                                HorizontalDivider(
                                    color = checkpointDividerColor,
                                    thickness = 1.dp,
                                )
                            }
                            AccountBalanceCheckpointRow(
                                checkpoint = checkpoint,
                                currencyCode = history.currencyCode,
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
    val currencyCode = history.currencyCode
    val latestDisplay = passbookMaskedAmountDisplay(latestPaise, hideBalances, currencyCode = currencyCode)
    val minDisplay = passbookMaskedAmountDisplay(history.minBalancePaise ?: latestPaise, hideBalances, currencyCode = currencyCode)
    val maxDisplay = passbookMaskedAmountDisplay(history.maxBalancePaise ?: latestPaise, hideBalances, currencyCode = currencyCode)
    val boundsVisual = stringResource(R.string.passbook_account_history_range_bounds, minDisplay.visualText, maxDisplay.visualText)
    val boundsSpoken = stringResource(R.string.passbook_account_history_range_bounds, minDisplay.spokenText, maxDisplay.spokenText)
    val latestLabel = stringResource(R.string.passbook_account_history_latest_label)
    val deltaVisual =
        history.periodDeltaPaise?.let { formatSignedCashflowDisplay(it, hideBalances, currencyCode = currencyCode) }
    val deltaSpoken =
        history.periodDeltaPaise?.let { formatSignedCashflowContentDescription(it, hideBalances, currencyCode = currencyCode) }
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
                .passbookMaskedContainerSemantics(
                    contentDescription = summaryCd,
                    liveRegion = LiveRegionMode.Polite,
                ),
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
    val currencyCode = history.currencyCode
    val minPaise = history.minBalancePaise ?: latestPaise
    val maxPaise = history.maxBalancePaise ?: latestPaise
    val latestDisplay = passbookMaskedAmountDisplay(latestPaise, hideBalances, currencyCode = currencyCode)
    val minDisplay = passbookMaskedAmountDisplay(minPaise, hideBalances, currencyCode = currencyCode)
    val maxDisplay = passbookMaskedAmountDisplay(maxPaise, hideBalances, currencyCode = currencyCode)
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
                val density = LocalDensity.current
                val chartPaddingPx = remember(density) { with(density) { 12.dp.toPx() } }
                Spacer(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(148.dp)
                            .pointerInput(checkpoints, chartPaddingPx) {
                                detectTapGestures { tapOffset ->
                                    val idx =
                                        resolveChartTapCheckpointIndex(
                                            tapX = tapOffset.x,
                                            canvasWidth = size.width.toFloat(),
                                            checkpointCount = checkpoints.size,
                                            paddingPx = chartPaddingPx,
                                        )
                                    checkpoints.getOrNull(idx)?.let(onSelectCheckpoint)
                                }
                            }.drawWithCache {
                                val padPx = 12.dp.toPx()
                                val gridStrokeWidth = 1.dp.toPx()
                                val dotOutlineRadius = 6.dp.toPx()
                                val dotFillRadius = 4.dp.toPx()
                                val lineStroke =
                                    Stroke(
                                        width = 2.5.dp.toPx(),
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round,
                                    )
                                val fillBrush =
                                    Brush.verticalGradient(colors = listOf(fillStartColor, fillEndColor))
                                val geometry =
                                    buildAccountBalanceChartGeometry(
                                        checkpoints = checkpoints,
                                        minPaise = minPaise,
                                        maxPaise = maxPaise,
                                        canvasSize = size,
                                        paddingPx = padPx,
                                    )

                                onDrawBehind {
                                    drawLine(
                                        color = gridColor,
                                        start = Offset(padPx, padPx),
                                        end = Offset(size.width - padPx, padPx),
                                        strokeWidth = gridStrokeWidth,
                                    )
                                    drawLine(
                                        color = gridColor,
                                        start = Offset(padPx, size.height - padPx),
                                        end = Offset(size.width - padPx, size.height - padPx),
                                        strokeWidth = gridStrokeWidth,
                                    )
                                    if (geometry.linePath != null && geometry.fillPath != null) {
                                        drawPath(path = geometry.fillPath, brush = fillBrush)
                                        drawPath(path = geometry.linePath, color = lineColor, style = lineStroke)
                                    }
                                    geometry.markerPoints.forEach { pt ->
                                        drawCircle(color = dotOutlineColor, radius = dotOutlineRadius, center = pt)
                                        drawCircle(color = lineColor, radius = dotFillRadius, center = pt)
                                    }
                                }
                            },
                )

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

internal const val CHART_MARKER_DENSE_THRESHOLD: Int = 24

internal data class AccountBalanceChartGeometry(
    val points: List<Offset>,
    val markerPoints: List<Offset>,
    val linePath: Path?,
    val fillPath: Path?,
)

internal fun buildAccountBalanceChartGeometry(
    checkpoints: List<AccountBalanceCheckpoint>,
    minPaise: Long,
    maxPaise: Long,
    canvasSize: Size,
    paddingPx: Float,
): AccountBalanceChartGeometry {
    if (checkpoints.isEmpty()) {
        return AccountBalanceChartGeometry(emptyList(), emptyList(), null, null)
    }
    val plotWidth = (canvasSize.width - paddingPx * 2f).coerceAtLeast(1f)
    val plotHeight = (canvasSize.height - paddingPx * 2f).coerceAtLeast(1f)
    val span = (maxPaise - minPaise).coerceAtLeast(1L)
    val points =
        checkpoints.mapIndexed { index, cp ->
            val x =
                if (checkpoints.size == 1) {
                    paddingPx + plotWidth / 2f
                } else {
                    paddingPx + (plotWidth * index.toFloat() / (checkpoints.size - 1).toFloat())
                }
            val yFraction =
                if (maxPaise == minPaise) {
                    0.5f
                } else {
                    ((cp.balancePaise - minPaise).toDouble() / span.toDouble()).toFloat().coerceIn(0f, 1f)
                }
            Offset(x, canvasSize.height - paddingPx - (plotHeight * yFraction))
        }

    val linePath =
        points.takeIf { it.size >= 2 }?.let { pts ->
            Path().apply {
                moveTo(pts.first().x, pts.first().y)
                for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
            }
        }
    val fillPath =
        linePath?.let { line ->
            Path().apply {
                addPath(line)
                lineTo(points.last().x, canvasSize.height - paddingPx)
                lineTo(points.first().x, canvasSize.height - paddingPx)
                close()
            }
        }
    val markerPoints =
        if (points.size <= CHART_MARKER_DENSE_THRESHOLD) points else listOf(points.first(), points.last())
    return AccountBalanceChartGeometry(points, markerPoints, linePath, fillPath)
}

private object CheckpointCardBorderPaths {
    fun topCapPath(
        size: Size,
        halfStroke: Float,
        radiusPx: Float,
    ): Path =
        Path().apply {
            val d = radiusPx * 2f
            moveTo(halfStroke, size.height)
            lineTo(halfStroke, halfStroke + radiusPx)
            arcTo(Rect(halfStroke, halfStroke, halfStroke + d, halfStroke + d), 180f, 90f, false)
            lineTo(size.width - halfStroke - radiusPx, halfStroke)
            arcTo(Rect(size.width - halfStroke - d, halfStroke, size.width - halfStroke, halfStroke + d), 270f, 90f, false)
            lineTo(size.width - halfStroke, size.height)
        }

    fun bottomCapPath(
        size: Size,
        halfStroke: Float,
        radiusPx: Float,
    ): Path =
        Path().apply {
            val d = radiusPx * 2f
            moveTo(halfStroke, 0f)
            lineTo(halfStroke, size.height - halfStroke - radiusPx)
            arcTo(Rect(halfStroke, size.height - halfStroke - d, halfStroke + d, size.height - halfStroke), 180f, -90f, false)
            lineTo(size.width - halfStroke - radiusPx, size.height - halfStroke)
            arcTo(
                Rect(size.width - halfStroke - d, size.height - halfStroke - d, size.width - halfStroke, size.height - halfStroke),
                90f,
                -90f,
                false,
            )
            lineTo(size.width - halfStroke, 0f)
        }
}

private fun Modifier.checkpointCardItemFrame(
    isFirst: Boolean,
    isLast: Boolean,
    containerColor: Color,
    borderColor: Color,
    cornerRadius: Dp,
): Modifier {
    val shape =
        RoundedCornerShape(
            topStart = if (isFirst) cornerRadius else 0.dp,
            topEnd = if (isFirst) cornerRadius else 0.dp,
            bottomStart = if (isLast) cornerRadius else 0.dp,
            bottomEnd = if (isLast) cornerRadius else 0.dp,
        )
    return this
        .clip(shape)
        .background(containerColor)
        .drawWithCache {
            val strokePx = 1.dp.toPx()
            val halfStroke = strokePx / 2f
            val radiusPx = cornerRadius.toPx().coerceAtMost(minOf(size.width, size.height) / 2f)
            val stroke = Stroke(width = strokePx)
            val capPath =
                when {
                    isFirst && !isLast -> CheckpointCardBorderPaths.topCapPath(size, halfStroke, radiusPx)
                    isLast && !isFirst -> CheckpointCardBorderPaths.bottomCapPath(size, halfStroke, radiusPx)
                    else -> null
                }
            onDrawWithContent {
                drawContent()
                when {
                    isFirst && isLast -> {
                        drawRoundRect(
                            color = borderColor,
                            topLeft = Offset(halfStroke, halfStroke),
                            size = Size(size.width - strokePx, size.height - strokePx),
                            cornerRadius = CornerRadius(radiusPx, radiusPx),
                            style = stroke,
                        )
                    }

                    capPath != null -> {
                        drawPath(path = capPath, color = borderColor, style = stroke)
                    }

                    else -> {
                        drawLine(borderColor, Offset(halfStroke, 0f), Offset(halfStroke, size.height), strokePx)
                        drawLine(borderColor, Offset(size.width - halfStroke, 0f), Offset(size.width - halfStroke, size.height), strokePx)
                    }
                }
            }
        }
}

internal fun resolveChartTapCheckpointIndex(
    tapX: Float,
    canvasWidth: Float,
    checkpointCount: Int,
    paddingPx: Float = 0f,
): Int {
    if (checkpointCount <= 1 || canvasWidth <= 0f) return 0
    val plotWidth = (canvasWidth - paddingPx * 2f).coerceAtLeast(1f)
    var bestIndex = 0
    var bestDistance = Float.MAX_VALUE
    for (i in 0 until checkpointCount) {
        val pointX = paddingPx + (plotWidth * i.toFloat() / (checkpointCount - 1).toFloat())
        val distance = abs(tapX - pointX)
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
    currencyCode: String,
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
    val balanceDisplay =
        passbookMaskedAmountDisplay(
            paise = checkpoint.balancePaise,
            hideBalances = hideBalances,
            currencyCode = currencyCode,
        )
    val balanceSpoken =
        if (checkpoint.balanceKind == PostTransactionBalanceKind.AVAILABLE_CREDIT_LIMIT) {
            stringResource(R.string.passbook_running_limit_spoken, balanceDisplay.spokenText)
        } else {
            stringResource(R.string.passbook_running_balance_spoken, balanceDisplay.spokenText)
        }
    val deltaVisual =
        checkpoint.deltaFromPreviousPaise?.let {
            formatSignedCashflowDisplay(it, hideBalances, currencyCode = currencyCode)
        }
    val rowCd =
        stringResource(
            R.string.passbook_account_history_checkpoint_cd,
            checkpoint.merchantDisplayName,
            dateText,
            txnAmountDisplay.spokenText,
            balanceSpoken,
        )
    val fontScale = LocalDensity.current.fontScale
    val deltaPaise = checkpoint.deltaFromPreviousPaise
    val deltaColor =
        when {
            hideBalances || deltaPaise == null -> MaterialTheme.colorScheme.onSurfaceVariant
            deltaPaise > 0L -> MaterialTheme.colorScheme.primary
            deltaPaise < 0L -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }

    BoxWithConstraints(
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
    ) {
        val reflow = shouldReflowAdaptiveLayout(maxWidth = maxWidth, fontScale = fontScale)
        val merchantMaxLines =
            adaptiveMaxLines(
                fontScale = fontScale,
                availableWidth = maxWidth,
                standardMaxLines = 2,
            )
        val subtitleMaxLines =
            adaptiveMaxLines(
                fontScale = fontScale,
                availableWidth = maxWidth,
                standardMaxLines = 1,
            )
        val textOverflow =
            adaptiveTextOverflow(
                fontScale = fontScale,
                availableWidth = maxWidth,
            )
        if (reflow) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = checkpoint.merchantDisplayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = merchantMaxLines,
                        overflow = textOverflow,
                    )
                    Text(
                        text = "$dateText · ${txnAmountDisplay.visualText}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = subtitleMaxLines,
                        overflow = textOverflow,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = balanceDisplay.visualText,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (deltaVisual != null) {
                        Text(
                            text = deltaVisual,
                            style = MaterialTheme.typography.labelSmall,
                            color = deltaColor,
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                        maxLines = merchantMaxLines,
                        overflow = textOverflow,
                    )
                    Text(
                        text = "$dateText · ${txnAmountDisplay.visualText}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = subtitleMaxLines,
                        overflow = textOverflow,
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
    }
}
