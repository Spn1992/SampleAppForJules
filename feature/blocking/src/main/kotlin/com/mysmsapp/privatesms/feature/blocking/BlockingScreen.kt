package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog

@Composable
fun BlockingRoute(
    initialSender: String? = null,
    initialReportBody: String? = null,
    openReportOnLaunch: Boolean = false,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: BlockingViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(initialSender, initialReportBody, openReportOnLaunch) {
        viewModel.applyInitialContext(
            sender = initialSender,
            reportBody = initialReportBody,
            openReport = openReportOnLaunch,
        )
    }

    BlockingScreen(
        state = state,
        onBackClick = onBackClick,
        onSelectFilter = viewModel::selectFilter,
        onOpenAddRule = { viewModel.openAddRuleOverlay(state.selectedFilter ?: BlockRuleType.SENDER) },
        onDismissAddRule = viewModel::dismissAddRuleOverlay,
        onDraftRuleTypeSelected = viewModel::onDraftRuleTypeSelected,
        onDraftPatternChanged = viewModel::onDraftPatternChanged,
        onSaveDraftRule = viewModel::saveDraftRule,
        onRequestRemoveRule = viewModel::requestDeleteRule,
        onDismissRemoveRule = viewModel::dismissDeleteRuleConfirmation,
        onRemoveRule = viewModel::removeRule,
        onRetryLoad = viewModel::retryLoad,
        onOpenReport1909 = { viewModel.openReport1909Dialog() },
        onUpdateReport1909Sender = viewModel::updateReport1909Sender,
        onUpdateReport1909Excerpt = viewModel::updateReport1909Excerpt,
        onDismissReport1909 = viewModel::dismissReport1909Dialog,
        onConfirmSendReport1909 = viewModel::confirmSendReport1909,
        onDismissStatusBanner = viewModel::dismissStatusBanner,
        onSelectTab = viewModel::selectTab,
        onReviewQuarantinedMessage = viewModel::openQuarantinedReview,
        onDismissQuarantinedReview = viewModel::dismissQuarantinedReview,
        onRestoreQuarantinedMessage = viewModel::restoreQuarantinedMessage,
        onRequestDeleteQuarantinedMessage = viewModel::requestDeleteQuarantinedMessage,
        onDismissDeleteQuarantinedMessage = viewModel::dismissDeleteQuarantinedConfirmation,
        onDeleteQuarantinedMessage = viewModel::deleteQuarantinedMessage,
        onReportQuarantinedMessage = viewModel::reportQuarantinedMessageTo1909,
        onRetryQuarantinedLoad = viewModel::retryQuarantinedLoad,
        onToggleQuarantineUnknownSenders = viewModel::setQuarantineUnknownSenders,
        onTrustedSenderInputChanged = viewModel::updateTrustedSenderInput,
        onAddTrustedSender = viewModel::addTrustedSender,
        onRemoveTrustedSender = viewModel::removeTrustedSender,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList")
@Composable
fun BlockingScreen(
    state: BlockingUiState,
    onBackClick: () -> Unit = {},
    onSelectFilter: (BlockRuleType?) -> Unit = {},
    onOpenAddRule: () -> Unit = {},
    onDismissAddRule: () -> Unit = {},
    onDraftRuleTypeSelected: (BlockRuleType) -> Unit = {},
    onDraftPatternChanged: (String) -> Unit = {},
    onSaveDraftRule: () -> Unit = {},
    onRequestRemoveRule: (BlockRuleItem) -> Unit = {},
    onDismissRemoveRule: () -> Unit = {},
    onRemoveRule: (String) -> Unit = {},
    onRetryLoad: () -> Unit = {},
    onOpenReport1909: () -> Unit = {},
    onUpdateReport1909Sender: (String) -> Unit = {},
    onUpdateReport1909Excerpt: (String) -> Unit = {},
    onDismissReport1909: () -> Unit = {},
    onConfirmSendReport1909: () -> Unit = {},
    onDismissStatusBanner: () -> Unit = {},
    onSelectTab: (BlockingTab) -> Unit = {},
    onReviewQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onDismissQuarantinedReview: () -> Unit = {},
    onRestoreQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onRequestDeleteQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onDismissDeleteQuarantinedMessage: () -> Unit = {},
    onDeleteQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onReportQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onRetryQuarantinedLoad: () -> Unit = {},
    onToggleQuarantineUnknownSenders: (Boolean) -> Unit = {},
    onTrustedSenderInputChanged: (String) -> Unit = {},
    onAddTrustedSender: () -> Unit = {},
    onRemoveTrustedSender: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val quarantinedCount = (state.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size ?: 0

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            containerColor = colors.surface,
            topBar = {
                Surface(
                    color = colors.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.statusBarsPadding()) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp)
                                    .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = onBackClick,
                                modifier =
                                    Modifier
                                        .size(48.dp)
                                        .testTag("blocking_back_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.blocking_back_cd),
                                    tint = colors.onSurface,
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.blocking_title),
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.semantics { heading() },
                                )
                                Text(
                                    text = stringResource(R.string.blocking_subtitle),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = onOpenReport1909,
                                modifier =
                                    Modifier
                                        .size(48.dp)
                                        .testTag("blocking_open_report_1909_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Report,
                                    contentDescription = stringResource(R.string.blocking_report_1909_cd),
                                    tint = colors.primary,
                                )
                            }
                        }
                        PrimaryTabRow(
                            selectedTabIndex =
                                when (state.selectedTab) {
                                    BlockingTab.QUARANTINED -> 0
                                    BlockingTab.BLOCK_RULES -> 1
                                },
                            containerColor = colors.surfaceContainerLow,
                            modifier = Modifier.testTag("blocking_tab_row"),
                        ) {
                            Tab(
                                selected = state.selectedTab == BlockingTab.QUARANTINED,
                                onClick = { onSelectTab(BlockingTab.QUARANTINED) },
                                modifier = Modifier.testTag("blocking_tab_quarantined"),
                                text = {
                                    Text(
                                        text =
                                            if (quarantinedCount > 0) {
                                                stringResource(
                                                    R.string.blocking_tab_quarantined_count_format,
                                                    quarantinedCount,
                                                )
                                            } else {
                                                stringResource(R.string.blocking_tab_quarantined)
                                            },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                            Tab(
                                selected = state.selectedTab == BlockingTab.BLOCK_RULES,
                                onClick = { onSelectTab(BlockingTab.BLOCK_RULES) },
                                modifier = Modifier.testTag("blocking_tab_rules"),
                                text = {
                                    Text(
                                        text = stringResource(R.string.blocking_tab_rules),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.7f))
                    }
                }
            },
            floatingActionButton = {
                if (state.selectedTab == BlockingTab.BLOCK_RULES) {
                    FloatingActionButton(
                        onClick = onOpenAddRule,
                        containerColor = colors.primaryContainer,
                        contentColor = colors.onPrimaryContainer,
                        modifier =
                            Modifier
                                .navigationBarsPadding()
                                .testTag("blocking_add_rule_fab"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(R.string.blocking_add_rule_cd),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
            ) {
                state.statusBannerMessage?.let { bannerText ->
                    AccessibleStatusBanner(
                        message = bannerText,
                        severity =
                            if (state.statusBannerIsError) {
                                AccessibleStatusBannerSeverity.Error
                            } else {
                                AccessibleStatusBannerSeverity.Info
                            },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("blocking_status_banner"),
                        actionsContent = {
                            TextButton(
                                onClick = onDismissStatusBanner,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.blocking_dismiss))
                            }
                        },
                    )
                }

                when (state.selectedTab) {
                    BlockingTab.QUARANTINED -> {
                        QuarantinedMessagesTabContent(
                            quarantinedState = state.quarantinedState,
                            onReviewMessage = onReviewQuarantinedMessage,
                            onRestoreMessage = onRestoreQuarantinedMessage,
                            onDeleteMessage = onRequestDeleteQuarantinedMessage,
                            onRetryLoad = onRetryQuarantinedLoad,
                        )
                    }

                    BlockingTab.BLOCK_RULES -> {
                        BlockRulesTabContent(
                            state = state,
                            onSelectFilter = onSelectFilter,
                            onOpenAddRule = onOpenAddRule,
                            onRemoveRule = onRequestRemoveRule,
                            onRetryLoad = onRetryLoad,
                            onToggleQuarantineUnknownSenders = onToggleQuarantineUnknownSenders,
                            onTrustedSenderInputChanged = onTrustedSenderInputChanged,
                            onAddTrustedSender = onAddTrustedSender,
                            onRemoveTrustedSender = onRemoveTrustedSender,
                        )
                    }
                }
            }
        }

        BlockingOverlays(
            activeOverlay = state.activeOverlay,
            onDraftRuleTypeSelected = onDraftRuleTypeSelected,
            onDraftPatternChanged = onDraftPatternChanged,
            onSaveDraftRule = onSaveDraftRule,
            onDismissAddRule = onDismissAddRule,
            onUpdateReport1909Sender = onUpdateReport1909Sender,
            onUpdateReport1909Excerpt = onUpdateReport1909Excerpt,
            onConfirmSendReport1909 = onConfirmSendReport1909,
            onDismissReport1909 = onDismissReport1909,
            onRestoreQuarantinedMessage = onRestoreQuarantinedMessage,
            onRequestDeleteQuarantined = onRequestDeleteQuarantinedMessage,
            onReportQuarantinedMessage = onReportQuarantinedMessage,
            onDismissQuarantinedReview = onDismissQuarantinedReview,
            onConfirmDeleteRule = { rule -> onRemoveRule(rule.ruleId) },
            onDismissDeleteRule = onDismissRemoveRule,
            onConfirmDeleteQuarantined = onDeleteQuarantinedMessage,
            onDismissDeleteQuarantined = onDismissDeleteQuarantinedMessage,
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun BlockingOverlays(
    activeOverlay: BlockingOverlayState,
    onDraftRuleTypeSelected: (BlockRuleType) -> Unit,
    onDraftPatternChanged: (String) -> Unit,
    onSaveDraftRule: () -> Unit,
    onDismissAddRule: () -> Unit,
    onUpdateReport1909Sender: (String) -> Unit,
    onUpdateReport1909Excerpt: (String) -> Unit,
    onConfirmSendReport1909: () -> Unit,
    onDismissReport1909: () -> Unit,
    onRestoreQuarantinedMessage: (QuarantinedMessageItem) -> Unit,
    onRequestDeleteQuarantined: (QuarantinedMessageItem) -> Unit,
    onReportQuarantinedMessage: (QuarantinedMessageItem) -> Unit,
    onDismissQuarantinedReview: () -> Unit,
    onConfirmDeleteRule: (BlockRuleItem) -> Unit,
    onDismissDeleteRule: () -> Unit,
    onConfirmDeleteQuarantined: (QuarantinedMessageItem) -> Unit,
    onDismissDeleteQuarantined: () -> Unit,
) {
    when (activeOverlay) {
        BlockingOverlayState.None -> Unit

        is BlockingOverlayState.AddRule -> {
            AddBlockRuleOverlay(
                selectedType = activeOverlay.draftRuleType,
                pattern = activeOverlay.draftPattern,
                errorText = activeOverlay.draftError,
                onSelectType = onDraftRuleTypeSelected,
                onPatternChanged = onDraftPatternChanged,
                onSave = onSaveDraftRule,
                onDismiss = onDismissAddRule,
            )
        }

        is BlockingOverlayState.Report1909 -> {
            Report1909ConfirmationOverlay(
                draft = activeOverlay.draft,
                isSubmitting = activeOverlay.isSubmitting,
                errorMessage = activeOverlay.errorMessage,
                onSenderChanged = onUpdateReport1909Sender,
                onExcerptChanged = onUpdateReport1909Excerpt,
                onConfirmSend = onConfirmSendReport1909,
                onDismiss = onDismissReport1909,
            )
        }

        is BlockingOverlayState.ReviewingQuarantined -> {
            val item = activeOverlay.item
            QuarantinedMessageReviewModal(
                item = item,
                onRestoreClick = { onRestoreQuarantinedMessage(item) },
                onDeleteClick = { onRequestDeleteQuarantined(item) },
                onReport1909Click = { onReportQuarantinedMessage(item) },
                onDismiss = onDismissQuarantinedReview,
            )
        }

        is BlockingOverlayState.ConfirmDeleteRule -> {
            val rule = activeOverlay.rule
            ConfirmDeleteRuleDialog(
                rule = rule,
                onConfirm = { onConfirmDeleteRule(rule) },
                onDismiss = onDismissDeleteRule,
            )
        }

        is BlockingOverlayState.ConfirmDeleteQuarantined -> {
            val item = activeOverlay.item
            ConfirmDeleteQuarantinedDialog(
                item = item,
                onConfirm = { onConfirmDeleteQuarantined(item) },
                onDismiss = onDismissDeleteQuarantined,
            )
        }
    }
}

@Composable
private fun QuarantinedMessagesTabContent(
    quarantinedState: QuarantinedContentState,
    onReviewMessage: (QuarantinedMessageItem) -> Unit,
    onRestoreMessage: (QuarantinedMessageItem) -> Unit,
    onDeleteMessage: (QuarantinedMessageItem) -> Unit,
    onRetryLoad: () -> Unit,
) {
    when (quarantinedState) {
        QuarantinedContentState.Loading -> {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Loading,
                message = stringResource(R.string.blocking_loading_quarantined),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag("blocking_quarantined_loading_state"),
            )
        }

        is QuarantinedContentState.Error -> {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Error,
                message = quarantinedState.message,
                icon = Icons.Outlined.ErrorOutline,
                actionLabel = stringResource(R.string.blocking_retry),
                onActionClick = onRetryLoad,
                actionTestTag = "blocking_quarantined_retry_button",
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag("blocking_quarantined_error_state"),
            )
        }

        QuarantinedContentState.Empty -> {
            val colors = MaterialTheme.colorScheme
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp)
                        .testTag("blocking_quarantined_empty_state"),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier =
                        Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(42.dp),
                    )
                    Text(
                        text = stringResource(R.string.blocking_empty_quarantined_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.blocking_empty_quarantined_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        is QuarantinedContentState.Populated -> {
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag("blocking_quarantined_list"),
                contentPadding =
                    PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = 24.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(quarantinedState.messages, key = { it.smsId }) { item ->
                    QuarantinedMessageCard(
                        item = item,
                        onReviewClick = { onReviewMessage(item) },
                        onRestoreClick = { onRestoreMessage(item) },
                        onDeleteClick = { onDeleteMessage(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QuarantinedMessageCard(
    item: QuarantinedMessageItem,
    onReviewClick: () -> Unit,
    onRestoreClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalLocale.current.platformLocale
    val formattedTime =
        remember(item.timestampEpochMillis, locale) {
            formatQuarantineTimestamp(item.timestampEpochMillis, locale = locale)
        }
    val reasonLabel =
        when (val reason = item.reason) {
            QuarantineReason.Spam -> stringResource(R.string.blocking_reason_spam)
            QuarantineReason.UnknownSender -> stringResource(R.string.blocking_reason_unknown_sender)
            is QuarantineReason.BlockedRule ->
                stringResource(
                    R.string.blocking_reason_blocked_rule_format,
                    reason.ruleType.displayLabel,
                    reason.pattern,
                )
        }
    val reasonContainerColor =
        if (item.reason == QuarantineReason.UnknownSender) {
            colors.secondaryContainer
        } else {
            colors.errorContainer.copy(alpha = 0.7f)
        }
    val reasonContentColor =
        if (item.reason == QuarantineReason.UnknownSender) {
            colors.onSecondaryContainer
        } else {
            colors.onErrorContainer
        }

    Surface(
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.outline),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("quarantined_message_${item.smsId}"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.senderAddress.ifBlank { stringResource(R.string.blocking_unknown_sender) },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = formattedTime,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }

            Surface(
                color = reasonContainerColor,
                shape = CircleShape,
            ) {
                Text(
                    text = reasonLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = reasonContentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }

            Text(
                text = item.body,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onReviewClick,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("quarantined_review_${item.smsId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Visibility,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.blocking_review))
                }

                OutlinedButton(
                    onClick = onRestoreClick,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("quarantined_restore_${item.smsId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestoreFromTrash,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.blocking_restore))
                }

                IconButton(
                    onClick = onDeleteClick,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("quarantined_delete_${item.smsId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription =
                            stringResource(R.string.blocking_delete_quarantined_cd_format, item.senderAddress),
                        tint = colors.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuarantinedMessageReviewModal(
    item: QuarantinedMessageItem,
    onRestoreClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onReport1909Click: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp - 112).coerceAtLeast(160).dp
    val locale = LocalLocale.current.platformLocale
    val formattedTime =
        remember(item.timestampEpochMillis, locale) {
            formatQuarantineTimestamp(item.timestampEpochMillis, locale = locale)
        }
    val reasonDescription =
        when (val reason = item.reason) {
            QuarantineReason.Spam -> stringResource(R.string.blocking_reason_marked_spam)
            QuarantineReason.UnknownSender -> stringResource(R.string.blocking_reason_unknown_sender_detail)
            is QuarantineReason.BlockedRule ->
                stringResource(
                    R.string.blocking_reason_matched_rule_format,
                    reason.ruleType.displayLabel.lowercase(locale),
                    reason.pattern,
                )
        }

    MySmsModalDialog(
        onDismissRequest = onDismiss,
        allowDismiss = true,
        containerColor = colors.surfaceContainerLowest,
        testTag = "quarantined_review_dialog",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxDialogHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = item.senderAddress.ifBlank { stringResource(R.string.blocking_unknown_sender) },
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "$formattedTime · $reasonDescription",
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
            Surface(
                color = colors.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = item.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    modifier = Modifier.padding(12.dp),
                )
            }
            Button(
                onClick = onRestoreClick,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("quarantined_review_restore_button"),
            ) {
                Text(stringResource(R.string.blocking_restore_to_inbox))
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onReport1909Click,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("quarantined_review_report_button"),
                ) {
                    Text(stringResource(R.string.blocking_report_1909))
                }
                OutlinedButton(
                    onClick = onDeleteClick,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colors.error),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.error),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("quarantined_review_delete_button"),
                ) {
                    Text(stringResource(R.string.blocking_delete))
                }
            }
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .align(Alignment.End)
                        .heightIn(min = 48.dp)
                        .testTag("quarantined_review_close_button"),
            ) {
                Text(stringResource(R.string.blocking_close))
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun BlockRulesTabContent(
    state: BlockingUiState,
    onSelectFilter: (BlockRuleType?) -> Unit,
    onOpenAddRule: () -> Unit,
    onRemoveRule: (BlockRuleItem) -> Unit,
    onRetryLoad: () -> Unit,
    onToggleQuarantineUnknownSenders: (Boolean) -> Unit = {},
    onTrustedSenderInputChanged: (String) -> Unit = {},
    onAddTrustedSender: () -> Unit = {},
    onRemoveTrustedSender: (String) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxSize()) {
        // Carrier-level delivery honesty notice
        Surface(
            color = colors.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("blocking_carrier_honesty_card"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.blocking_carrier_honesty_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        if (state.contentState !is BlockingContentState.Error) {
            UnknownSenderQuarantineCard(
                enabled = state.quarantineUnknownSenders,
                onToggle = onToggleQuarantineUnknownSenders,
                isContactsPermissionGranted = state.isContactsPermissionGranted,
            )
        }

        // Rule type filter row
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = state.selectedFilter == null,
                onClick = { onSelectFilter(null) },
                label = { Text(stringResource(R.string.blocking_filter_all)) },
                leadingIcon =
                    if (state.selectedFilter == null) {
                        {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                border =
                    FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = state.selectedFilter == null,
                        borderColor = colors.outline,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_filter_ALL"),
            )
            for (ruleType in BlockRuleType.entries) {
                val isSelected = state.selectedFilter == ruleType
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectFilter(ruleType) },
                    label = { Text(ruleType.displayLabel) },
                    leadingIcon =
                        if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                    border =
                        FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = colors.outline,
                        ),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("blocking_filter_${ruleType.name}"),
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        when (val content = state.contentState) {
            BlockingContentState.Loading -> {
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Loading,
                    message = stringResource(R.string.blocking_loading_rules),
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("blocking_loading_state"),
                )
            }

            is BlockingContentState.Error -> {
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Error,
                    message = content.message,
                    icon = Icons.Outlined.ErrorOutline,
                    actionLabel = stringResource(R.string.blocking_retry),
                    onActionClick = onRetryLoad,
                    actionTestTag = "blocking_retry_button",
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("blocking_error_state"),
                )
            }

            BlockingContentState.Empty -> {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp)
                            .testTag("blocking_empty_state"),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier =
                                Modifier.semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Polite
                                },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Block,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(42.dp),
                            )
                            Text(
                                text = stringResource(R.string.blocking_empty_rules_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = stringResource(R.string.blocking_empty_rules_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedButton(
                            onClick = onOpenAddRule,
                            border = BorderStroke(1.dp, colors.outline),
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("blocking_empty_add_button"),
                        ) {
                            Text(stringResource(R.string.blocking_add_rule_cta))
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        TrustedSendersAllowlistCard(
                            trustedSenders = state.trustedSenders,
                            inputValue = state.trustedSenderInput,
                            inputError = state.trustedSenderInputError,
                            onInputChanged = onTrustedSenderInputChanged,
                            onAddClick = onAddTrustedSender,
                            onRemoveClick = onRemoveTrustedSender,
                        )
                    }
                }
            }

            is BlockingContentState.Populated -> {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("blocking_rules_list"),
                    contentPadding =
                        PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 4.dp,
                            bottom = 96.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(content.rules, key = { it.ruleId }) { rule ->
                        BlockRuleCard(
                            rule = rule,
                            onRemoveClick = { onRemoveRule(rule) },
                        )
                    }
                    item(key = "trusted_senders_allowlist") {
                        TrustedSendersAllowlistCard(
                            trustedSenders = state.trustedSenders,
                            inputValue = state.trustedSenderInput,
                            inputError = state.trustedSenderInputError,
                            onInputChanged = onTrustedSenderInputChanged,
                            onAddClick = onAddTrustedSender,
                            onRemoveClick = onRemoveTrustedSender,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BlockRuleCard(
    rule: BlockRuleItem,
    onRemoveClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.outline),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("block_rule_item_${rule.ruleId}"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Surface(
                    color = colors.secondaryContainer,
                    shape = CircleShape,
                ) {
                    Text(
                        text = rule.type.displayLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = rule.pattern,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onRemoveClick,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag("remove_block_rule_${rule.ruleId}"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = stringResource(R.string.blocking_remove_rule_cd_format, rule.pattern),
                    tint = colors.error,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddBlockRuleOverlay(
    selectedType: BlockRuleType,
    pattern: String,
    errorText: String?,
    onSelectType: (BlockRuleType) -> Unit,
    onPatternChanged: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        containerColor = colors.surfaceContainerLowest,
        testTag = "add_block_rule_overlay",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .navigationBarsPadding()
                    .testTag("add_block_rule_card"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.blocking_add_rule_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (type in BlockRuleType.entries) {
                    val isSelected = type == selectedType
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectType(type) },
                        label = { Text(type.displayLabel) },
                        leadingIcon =
                            if (isSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                        border =
                            FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = isSelected,
                                borderColor = colors.outline,
                            ),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("draft_rule_type_${type.name}"),
                    )
                }
            }
            OutlinedTextField(
                value = pattern,
                onValueChange = onPatternChanged,
                label = { Text(stringResource(R.string.blocking_rule_value_label_format, selectedType.displayLabel)) },
                placeholder = {
                    Text(
                        when (selectedType) {
                            BlockRuleType.SENDER -> stringResource(R.string.blocking_placeholder_sender)
                            BlockRuleType.HEADER -> stringResource(R.string.blocking_placeholder_header)
                            BlockRuleType.PREFIX -> stringResource(R.string.blocking_placeholder_prefix)
                            BlockRuleType.KEYWORD -> stringResource(R.string.blocking_placeholder_keyword)
                        },
                    )
                },
                isError = errorText != null,
                supportingText = errorText?.let { err -> { Text(err) } },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("add_block_rule_input"),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("add_block_rule_cancel"),
                ) {
                    Text(stringResource(R.string.blocking_cancel))
                }
                Button(
                    onClick = onSave,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("add_block_rule_save"),
                ) {
                    Text(stringResource(R.string.blocking_save_rule))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList")
@Composable
private fun Report1909ConfirmationOverlay(
    draft: Report1909Draft,
    isSubmitting: Boolean,
    errorMessage: String?,
    onSenderChanged: (String) -> Unit,
    onExcerptChanged: (String) -> Unit,
    onConfirmSend: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    MySmsModalBottomSheet(
        onDismissRequest = {
            if (!isSubmitting) {
                onDismiss()
            }
        },
        allowScrimDismiss = !isSubmitting,
        containerColor = colors.surfaceContainerLowest,
        testTag = "report_1909_overlay",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .navigationBarsPadding()
                    .testTag("report_1909_confirmation_card"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.blocking_report_1909_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.blocking_report_1909_body),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            if (errorMessage != null) {
                AccessibleStatusBanner(
                    message = errorMessage,
                    severity = AccessibleStatusBannerSeverity.Error,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("report_1909_error_banner"),
                )
            }
            val senderMissing = draft.senderAddress.isBlank()
            val excerptMissing = draft.messageExcerpt.isBlank()
            OutlinedTextField(
                value = draft.senderAddress,
                onValueChange = onSenderChanged,
                label = { Text(stringResource(R.string.blocking_report_1909_sender_label)) },
                isError = senderMissing,
                supportingText =
                    if (senderMissing) {
                        { Text(stringResource(R.string.blocking_report_1909_sender_required)) }
                    } else {
                        null
                    },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("report_1909_sender_input"),
            )
            OutlinedTextField(
                value = draft.messageExcerpt,
                onValueChange = onExcerptChanged,
                label = { Text(stringResource(R.string.blocking_report_1909_excerpt_label)) },
                isError = excerptMissing,
                supportingText =
                    if (excerptMissing) {
                        { Text(stringResource(R.string.blocking_report_1909_excerpt_required)) }
                    } else {
                        null
                    },
                maxLines = 3,
                shape = RoundedCornerShape(12.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("report_1909_excerpt_input"),
            )
            if (!draft.isValid && errorMessage == null) {
                Text(
                    text = stringResource(R.string.blocking_report_1909_validation_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.testTag("report_1909_validation_hint"),
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !isSubmitting,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("report_1909_cancel_button"),
                ) {
                    Text(stringResource(R.string.blocking_cancel))
                }
                Button(
                    onClick = onConfirmSend,
                    enabled = !isSubmitting && draft.isValid,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = colors.error,
                            contentColor = colors.onError,
                        ),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("report_1909_confirm_send_button"),
                ) {
                    Text(
                        if (isSubmitting) {
                            stringResource(R.string.blocking_report_1909_queuing)
                        } else {
                            stringResource(R.string.blocking_report_1909_send_cta)
                        },
                    )
                }
            }
        }
    }
}
