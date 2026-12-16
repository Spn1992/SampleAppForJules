package com.mysmsapp.privatesms.feature.blocking

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.mysmsapp.privatesms.core.database.BlockRuleType

@Composable
fun BlockingRoute(
    initialSender: String? = null,
    initialReportBody: String? = null,
    openReportOnLaunch: Boolean = false,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: BlockingViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsState()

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
        onRemoveRule = viewModel::removeRule,
        onRetryLoad = viewModel::retryLoad,
        onOpenReport1909 = { viewModel.openReport1909Dialog() },
        onUpdateReport1909Sender = viewModel::updateReport1909Sender,
        onUpdateReport1909Excerpt = viewModel::updateReport1909Excerpt,
        onDismissReport1909 = viewModel::dismissReport1909Dialog,
        onConfirmSendReport1909 = viewModel::confirmSendReport1909,
        onDismissStatusBanner = viewModel::dismissStatusBanner,
        modifier = modifier,
    )
}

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
    onRemoveRule: (String) -> Unit = {},
    onRetryLoad: () -> Unit = {},
    onOpenReport1909: () -> Unit = {},
    onUpdateReport1909Sender: (String) -> Unit = {},
    onUpdateReport1909Excerpt: (String) -> Unit = {},
    onDismissReport1909: () -> Unit = {},
    onConfirmSendReport1909: () -> Unit = {},
    onDismissStatusBanner: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme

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
                                    contentDescription = "Back",
                                    tint = colors.onSurface,
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Blocking & 1909 Reporting",
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.semantics { heading() },
                                )
                                Text(
                                    text = "On-device spam rules & TRAI DND reporting",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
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
                                    contentDescription = "Report spam to 1909",
                                    tint = colors.primary,
                                )
                            }
                        }
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.7f))
                    }
                }
            },
            floatingActionButton = {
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
                        contentDescription = "Add block rule",
                    )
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
                    Surface(
                        color = colors.secondaryContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("blocking_status_banner")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = bannerText,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSecondaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = onDismissStatusBanner,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Dismiss")
                            }
                        }
                    }
                }

                // Carrier-level delivery honesty notice
                Surface(
                    color = colors.surfaceContainerLow,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .testTag("blocking_carrier_honesty_card"),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text =
                                "Blocking suppresses notifications and hides matching messages on this device. " +
                                    "No SMS app can stop your mobile carrier from delivering messages at the network level.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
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
                        label = { Text("All") },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("blocking_filter_ALL"),
                    )
                    for (ruleType in BlockRuleType.entries) {
                        FilterChip(
                            selected = state.selectedFilter == ruleType,
                            onClick = { onSelectFilter(ruleType) },
                            label = { Text(ruleType.displayLabel) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("blocking_filter_${ruleType.name}"),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                when (val content = state.contentState) {
                    BlockingContentState.Loading -> {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .testTag("blocking_loading_state"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = "Loading block rules…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    is BlockingContentState.Error -> {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .padding(24.dp)
                                    .testTag("blocking_error_state"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = colors.error,
                                    modifier = Modifier.size(40.dp),
                                )
                                Text(
                                    text = content.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurface,
                                )
                                Button(
                                    onClick = onRetryLoad,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("blocking_retry_button"),
                                ) {
                                    Text("Retry")
                                }
                            }
                        }
                    }

                    BlockingContentState.Empty -> {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .padding(24.dp)
                                    .testTag("blocking_empty_state"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Block,
                                    contentDescription = null,
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(42.dp),
                                )
                                Text(
                                    text = "No block rules yet",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = "Add a sender number, TRAI header, prefix, or spam keyword to silence unwanted alerts.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                OutlinedButton(
                                    onClick = onOpenAddRule,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("blocking_empty_add_button"),
                                ) {
                                    Text("Add block rule")
                                }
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
                                    onRemoveClick = { onRemoveRule(rule.ruleId) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (state.showAddRuleOverlay) {
            AddBlockRuleOverlay(
                selectedType = state.draftRuleType,
                pattern = state.draftPattern,
                errorText = state.draftError,
                onSelectType = onDraftRuleTypeSelected,
                onPatternChanged = onDraftPatternChanged,
                onSave = onSaveDraftRule,
                onDismiss = onDismissAddRule,
            )
        }

        state.report1909Draft?.let { draft ->
            Report1909ConfirmationOverlay(
                draft = draft,
                isSubmitting = state.isSubmittingReport,
                onSenderChanged = onUpdateReport1909Sender,
                onExcerptChanged = onUpdateReport1909Excerpt,
                onConfirmSend = onConfirmSendReport1909,
                onDismiss = onDismissReport1909,
            )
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
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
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
                    contentDescription = "Remove block rule for ${rule.pattern}",
                    tint = colors.error,
                )
            }
        }
    }
}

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
    BackHandler(onBack = onDismiss)
    val colors = MaterialTheme.colorScheme
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.onSurface.copy(alpha = 0.45f))
                .clickable(onClick = onDismiss)
                .imePadding()
                .navigationBarsPadding()
                .testTag("add_block_rule_overlay"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = colors.surfaceContainerLowest,
            shape = RoundedCornerShape(24.dp),
            shadowElevation = 12.dp,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp)
                    .clickable(enabled = false, onClick = {})
                    .testTag("add_block_rule_card"),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Add block rule",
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
                        FilterChip(
                            selected = type == selectedType,
                            onClick = { onSelectType(type) },
                            label = { Text(type.displayLabel) },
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
                    label = { Text("${selectedType.displayLabel} value") },
                    placeholder = {
                        Text(
                            when (selectedType) {
                                BlockRuleType.SENDER -> "e.g., +919876543210"
                                BlockRuleType.HEADER -> "e.g., VM-SPAMCO-P"
                                BlockRuleType.PREFIX -> "e.g., 140"
                                BlockRuleType.KEYWORD -> "e.g., instant loan"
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("add_block_rule_cancel"),
                    ) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onSave,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("add_block_rule_save"),
                    ) {
                        Text("Save rule")
                    }
                }
            }
        }
    }
}

@Composable
private fun Report1909ConfirmationOverlay(
    draft: Report1909Draft,
    isSubmitting: Boolean,
    onSenderChanged: (String) -> Unit,
    onExcerptChanged: (String) -> Unit,
    onConfirmSend: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(enabled = !isSubmitting, onBack = onDismiss)
    val colors = MaterialTheme.colorScheme
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.onSurface.copy(alpha = 0.45f))
                .clickable(enabled = !isSubmitting, onClick = onDismiss)
                .imePadding()
                .navigationBarsPadding()
                .testTag("report_1909_overlay"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = colors.surfaceContainerLowest,
            shape = RoundedCornerShape(24.dp),
            shadowElevation = 12.dp,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp)
                    .clickable(enabled = false, onClick = {})
                    .testTag("report_1909_confirmation_card"),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Confirm spam report to 1909",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text =
                        "This will queue an outbound SMS from your SIM to India TRAI DND short code 1909. " +
                            "Standard carrier policies apply; no data is sent over the internet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = draft.senderAddress,
                    onValueChange = onSenderChanged,
                    label = { Text("Spam sender / header") },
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
                    label = { Text("Complaint description") },
                    maxLines = 3,
                    shape = RoundedCornerShape(12.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("report_1909_excerpt_input"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !isSubmitting,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("report_1909_cancel_button"),
                    ) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onConfirmSend,
                        enabled = !isSubmitting,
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
                        Text(if (isSubmitting) "Queuing…" else "Send SMS to 1909")
                    }
                }
            }
        }
    }
}
