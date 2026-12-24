@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterListOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleListEmptyState
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.ScreenTopBar
import com.mysmsapp.privatesms.core.designsystem.component.SelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.component.SimChipColors
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.rememberSelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot

private fun isOrderedDescendingByTimestamp(messages: List<PassbookSmsRecord>): Boolean {
    for (index in 1 until messages.size) {
        if (messages[index - 1].timestampEpochMillis < messages[index].timestampEpochMillis) {
            return false
        }
    }
    return true
}

private fun promoteHighlightedMessages(
    messages: List<PassbookSmsRecord>,
    highlightedSmsId: String,
): List<PassbookSmsRecord> {
    var highlightedCount = 0
    var firstHighlightedIndex = -1
    for (index in messages.indices) {
        if (messages[index].smsId == highlightedSmsId) {
            if (firstHighlightedIndex == -1) {
                firstHighlightedIndex = index
            }
            highlightedCount += 1
        }
    }
    if (highlightedCount == 0 || (highlightedCount == 1 && firstHighlightedIndex == 0)) {
        return messages
    }
    val promoted = ArrayList<PassbookSmsRecord>(messages.size)
    messages.filterTo(promoted) { it.smsId == highlightedSmsId }
    messages.filterTo(promoted) { it.smsId != highlightedSmsId }
    return promoted
}

internal fun orderAllMessagesForDisplay(
    messages: List<PassbookSmsRecord>,
    highlightedSmsId: String?,
): List<PassbookSmsRecord> {
    if (messages.size <= 1) return messages
    if (!isOrderedDescendingByTimestamp(messages)) {
        return messages.sortedWith(
            compareByDescending<PassbookSmsRecord> { it.smsId == highlightedSmsId }
                .thenByDescending { it.timestampEpochMillis },
        )
    }
    return if (highlightedSmsId == null) {
        messages
    } else {
        promoteHighlightedMessages(messages, highlightedSmsId)
    }
}

internal fun filterMessagesForCustomFolder(
    messages: List<PassbookSmsRecord>,
    customFolderName: String?,
): List<PassbookSmsRecord> {
    val target = customFolderName?.trim().orEmpty()
    if (target.isEmpty()) return messages
    return messages.filter { record ->
        record.category.trim().equals(target, ignoreCase = true)
    }
}

/**
 * Enforces SPEC.md Section 4.1 Golden Rule:
 * Every message stays reachable in All Messages, and Passbook deep-links directly to its source SMS.
 */
@Composable
@Suppress("LongParameterList", "CyclomaticComplexMethod")
fun AllMessagesScreen(
    messages: List<PassbookSmsRecord>,
    highlightedSmsId: String?,
    modifier: Modifier = Modifier,
    resolvedDisplayNamesByAddress: Map<String, String> = emptyMap(),
    onMessageClick: (PassbookSmsRecord) -> Unit = {},
    selectedCustomFolderFilter: String? = null,
    onEmptySpam: ((List<PassbookSmsRecord>) -> Unit)? = null,
    onBulkDeleteMessages: ((List<PassbookSmsRecord>) -> Unit)? = null,
    availableSims: List<ActiveSimSlot> = emptyList(),
    messageSubIdBySmsId: Map<String, Int> = emptyMap(),
    selectedSimSubscriptionId: Int? = null,
    onSelectSimFilter: ((Int?) -> Unit)? = null,
    previewDensity: InboxPreviewDensity = InboxPreviewDensity.DEFAULT,
    onClearCustomFolderFilter: (() -> Unit)? = null,
) {
    val surfaceColor = MaterialTheme.colorScheme.surface
    val isDarkTheme = surfaceColor.luminance() < 0.5f
    val simColorsBySubscriptionId =
        remember(availableSims, surfaceColor, isDarkTheme) {
            if (availableSims.size > 1) {
                InboxSimColorResolver.resolveColorsForSims(
                    availableSims = availableSims,
                    surfaceColor = surfaceColor,
                    isDarkTheme = isDarkTheme,
                )
            } else {
                emptyMap()
            }
        }
    val subscriptionTints =
        remember(availableSims) {
            availableSims.mapNotNull { slot -> slot.iconTintArgb?.let { slot.subscriptionId to it } }.toMap()
        }
    val simBySubscriptionId = remember(availableSims) { availableSims.associateBy { it.subscriptionId } }
    val hasMappedSimMessages = messageSubIdBySmsId.isNotEmpty()
    var localSelectedSimId by remember(availableSims, hasMappedSimMessages) { mutableStateOf<Int?>(null) }
    val activeSimFilterId = if (onSelectSimFilter != null) selectedSimSubscriptionId else localSelectedSimId
    var clearedSmsIds by remember(messages) { mutableStateOf<Set<String>>(emptySet()) }
    var persistenceNotice by remember(messages) { mutableStateOf<String?>(null) }
    var isSelectionMode by remember { mutableStateOf(false) }
    val selectedSmsIdsState = remember { mutableStateOf<Set<String>>(emptySet()) }
    val selectionState = rememberSelectionStateHolder(selectedSmsIdsState)
    val onToggleSmsSelection =
        remember(selectedSmsIdsState) {
            { smsId: String, selected: Boolean ->
                val current = selectedSmsIdsState.value
                selectedSmsIdsState.value = if (selected) current + smsId else current - smsId
            }
        }
    var showEmptySpamDialog by remember { mutableStateOf(false) }
    var showBulkDeleteDialog by remember { mutableStateOf(false) }
    val deleteUnavailableText = stringResource(R.string.inbox_all_messages_delete_unavailable)

    BackHandler(enabled = isSelectionMode) {
        isSelectionMode = false
        selectedSmsIdsState.value = emptySet()
    }

    val visibleMessages =
        remember(messages, clearedSmsIds, selectedCustomFolderFilter, activeSimFilterId, messageSubIdBySmsId) {
            val remaining = if (clearedSmsIds.isEmpty()) messages else messages.filterNot { it.smsId in clearedSmsIds }
            val folderFiltered = filterMessagesForCustomFolder(remaining, selectedCustomFolderFilter)
            if (activeSimFilterId == null) {
                folderFiltered
            } else {
                folderFiltered.filter { record -> messageSubIdBySmsId[record.smsId] == activeSimFilterId }
            }
        }
    val spamMessages =
        remember(visibleMessages) {
            visibleMessages.filter { isSpamOrQuarantinedCategory(it.category) }
        }
    val ordered =
        remember(visibleMessages, highlightedSmsId) {
            orderAllMessagesForDisplay(visibleMessages, highlightedSmsId)
        }

    if (showEmptySpamDialog && spamMessages.isNotEmpty()) {
        EmptySpamConfirmationDialog(
            spamCount = spamMessages.size,
            onConfirm = {
                showEmptySpamDialog = false
                val targetSpam = spamMessages
                if (onEmptySpam != null) {
                    clearedSmsIds = clearedSmsIds + targetSpam.map { it.smsId }
                    selectedSmsIdsState.value = selectedSmsIdsState.value - targetSpam.mapTo(HashSet()) { it.smsId }
                    persistenceNotice = null
                    onEmptySpam(targetSpam)
                } else {
                    persistenceNotice = deleteUnavailableText
                }
            },
            onDismiss = { showEmptySpamDialog = false },
        )
    }

    if (showBulkDeleteDialog && selectedSmsIdsState.value.isNotEmpty()) {
        val currentSelectedIds = selectedSmsIdsState.value
        val selectedRecords = visibleMessages.filter { it.smsId in currentSelectedIds }
        AllMessagesBulkDeleteDialog(
            selectedCount = selectedRecords.size,
            onConfirm = {
                showBulkDeleteDialog = false
                if (onBulkDeleteMessages != null) {
                    clearedSmsIds = clearedSmsIds + selectedRecords.map { it.smsId }
                    selectedSmsIdsState.value = emptySet()
                    isSelectionMode = false
                    persistenceNotice = null
                    onBulkDeleteMessages(selectedRecords)
                } else {
                    persistenceNotice = deleteUnavailableText
                }
            },
            onDismiss = { showBulkDeleteDialog = false },
        )
    }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ScreenTopBar(
            title = stringResource(R.string.all_messages_title, visibleMessages.size),
            subtitle = stringResource(R.string.all_messages_subtitle),
            titleSubtitleSpacing = 2.dp,
        )

        if (availableSims.size > 1 && hasMappedSimMessages) {
            AllMessagesDualSimFilterRow(
                availableSims = availableSims,
                selectedSimSubscriptionId = activeSimFilterId,
                simColorsBySubscriptionId = simColorsBySubscriptionId,
                subscriptionTints = subscriptionTints,
                surfaceColor = surfaceColor,
                isDarkTheme = isDarkTheme,
                onSelectSim = { nextSubId ->
                    if (onSelectSimFilter != null) {
                        onSelectSimFilter(nextSubId)
                    } else {
                        localSelectedSimId = nextSubId
                    }
                },
            )
        }

        if (!persistenceNotice.isNullOrBlank()) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("all_messages_persistence_notice"),
            ) {
                Text(
                    text = persistenceNotice.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        if (spamMessages.isNotEmpty()) {
            AllMessagesSpamCleanupBannerSlot(
                spamCount = spamMessages.size,
                isSelectionMode = isSelectionMode,
                selectedSmsIdsState = selectedSmsIdsState,
                onToggleSelectionMode = {
                    if (isSelectionMode) {
                        isSelectionMode = false
                        selectedSmsIdsState.value = emptySet()
                    } else {
                        isSelectionMode = true
                    }
                },
                onBulkDeleteSelected = { showBulkDeleteDialog = true },
                onRequestEmptySpam = { showEmptySpamDialog = true },
            )
        }

        if (ordered.isEmpty()) {
            val activeFolderName = selectedCustomFolderFilter?.trim()?.takeIf { it.isNotEmpty() }
            val activeSimLabel =
                if (activeSimFilterId != null) {
                    simBySubscriptionId[activeSimFilterId]
                        ?.chipLabel
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: stringResource(R.string.all_messages_filtered_empty_sim_fallback)
                } else {
                    null
                }
            val activeFilterLabel =
                when {
                    activeFolderName != null && activeSimLabel != null ->
                        stringResource(
                            R.string.all_messages_filtered_empty_combined_label,
                            activeFolderName,
                            activeSimLabel,
                        )

                    activeFolderName != null -> activeFolderName
                    activeSimLabel != null -> activeSimLabel
                    else -> null
                }
            val canClearFilter =
                activeSimFilterId != null || (activeFolderName != null && onClearCustomFolderFilter != null)
            val clearFilterAction: (() -> Unit)? =
                if (canClearFilter) {
                    {
                        if (activeSimFilterId != null) {
                            if (onSelectSimFilter != null) {
                                onSelectSimFilter(null)
                            } else {
                                localSelectedSimId = null
                            }
                        }
                        if (activeFolderName != null) {
                            onClearCustomFolderFilter?.invoke()
                        }
                    }
                } else {
                    null
                }
            if (activeFilterLabel != null) {
                AllMessagesFilteredEmptyContent(
                    activeFilterLabel = activeFilterLabel,
                    onClearFilter = clearFilterAction,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                )
            } else {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.all_messages_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = stringResource(R.string.all_messages_empty_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ordered, key = { it.smsId }) { sms ->
                    AllMessagesRowSelectionSlot(
                        sms = sms,
                        availableSims = availableSims,
                        messageSubIdBySmsId = messageSubIdBySmsId,
                        simBySubscriptionId = simBySubscriptionId,
                        simColorsBySubscriptionId = simColorsBySubscriptionId,
                        subscriptionTints = subscriptionTints,
                        isDarkTheme = isDarkTheme,
                        surfaceColor = surfaceColor,
                        resolvedDisplayNamesByAddress = resolvedDisplayNamesByAddress,
                        isHighlighted = sms.smsId == highlightedSmsId,
                        isSelectionMode = isSelectionMode,
                        selectionState = selectionState,
                        previewMaxLines = previewDensity.maxLines,
                        onToggleSmsSelection = onToggleSmsSelection,
                        onMessageClick = onMessageClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun AllMessagesFilteredEmptyContent(
    activeFilterLabel: String,
    onClearFilter: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val bodyRes =
        if (onClearFilter != null) {
            R.string.all_messages_filtered_empty_body
        } else {
            R.string.all_messages_filtered_empty_body_read_only
        }
    AccessibleListEmptyState(
        icon = Icons.Outlined.FilterListOff,
        title = stringResource(R.string.all_messages_filtered_empty_title, activeFilterLabel),
        message = stringResource(bodyRes, activeFilterLabel),
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .testTag("all_messages_filtered_empty_state"),
        actionContent =
            onClearFilter?.let { clearFilter ->
                {
                    Button(
                        onClick = clearFilter,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("all_messages_clear_filter_btn"),
                    ) {
                        Text(stringResource(R.string.all_messages_clear_filter_cta))
                    }
                }
            },
    )
}

@Suppress("LongParameterList")
@Composable
private fun AllMessagesDualSimFilterRow(
    availableSims: List<ActiveSimSlot>,
    selectedSimSubscriptionId: Int?,
    simColorsBySubscriptionId: Map<Int, SimChipColors>,
    subscriptionTints: Map<Int, Int>,
    surfaceColor: Color,
    isDarkTheme: Boolean,
    onSelectSim: (Int?) -> Unit,
) {
    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        horizontalSpacing = 8.dp,
        verticalSpacing = 6.dp,
        groupModifier = Modifier.testTag("all_messages_sim_filter_row"),
    ) {
        RadioChip(
            selected = selectedSimSubscriptionId == null,
            onClick = { onSelectSim(null) },
            label = { Text(stringResource(R.string.inbox_all_messages_sim_filter_all)) },
            modifier = Modifier.testTag("all_messages_sim_filter_all"),
        )
        availableSims.forEach { sim ->
            val simColors =
                simColorsBySubscriptionId[sim.subscriptionId]
                    ?: InboxSimColorResolver.resolveColorsForSim(
                        sim = sim,
                        subscriptionTints = subscriptionTints,
                        isDarkTheme = isDarkTheme,
                        surfaceColor = surfaceColor,
                    )
            val isSelected = selectedSimSubscriptionId == sim.subscriptionId
            RadioChip(
                selected = isSelected,
                onClick = { onSelectSim(if (isSelected) null else sim.subscriptionId) },
                label = { Text(sim.chipLabel) },
                colors =
                    FilterChipDefaults.filterChipColors(
                        selectedContainerColor = simColors.containerColor,
                        selectedLabelColor = simColors.contentColor,
                        selectedLeadingIconColor = simColors.contentColor,
                    ),
                border =
                    FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = isSelected,
                        borderColor = simColors.borderColor,
                        selectedBorderColor = simColors.contentColor,
                        borderWidth = 1.dp,
                        selectedBorderWidth = 1.5.dp,
                    ),
                modifier = Modifier.testTag("all_messages_sim_filter_${sim.subscriptionId}"),
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun AllMessagesListCard(
    sms: PassbookSmsRecord,
    resolvedName: String?,
    isHighlighted: Boolean,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onToggleSelection: (Boolean) -> Unit,
    onClick: () -> Unit,
    simLabel: String? = null,
    simBadgeColors: SimChipColors? = null,
    previewMaxLines: Int = InboxPreviewDensity.DEFAULT.maxLines,
) {
    val displayTitle = resolvedName ?: sms.senderAddress
    val showAddressCaption =
        resolvedName != null &&
            !resolvedName.equals(sms.senderAddress.trim(), ignoreCase = true)
    val formattedDate =
        remember(sms.timestampEpochMillis) {
            SmsDateFormatter.formatDayMonth(sms.timestampEpochMillis)
        }
    val redactedBody =
        remember(sms.body) {
            AccountMaskValidator.redactAccountRuns(sms.body)
        }
    val isActive = isHighlighted || isSelected
    val interactionModifier =
        if (isSelectionMode) {
            Modifier.toggleable(
                value = isSelected,
                role = Role.Checkbox,
                onValueChange = onToggleSelection,
            )
        } else {
            Modifier.clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.all_messages_open_conversation_action, displayTitle),
                onClick = onClick,
            )
        }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color =
            if (isActive) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLowest
            },
        border =
            BorderStroke(
                width = if (isActive) 1.5.dp else 1.dp,
                color =
                    if (isActive) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        LocalPrivateSmsExtendedColors.current.controlBorder
                    },
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(interactionModifier)
                .testTag("all_messages_card_${sms.smsId}"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isSelectionMode) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = null,
                            modifier = Modifier.testTag("all_messages_checkbox_${sms.smsId}"),
                        )
                    }
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (isHighlighted) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                        ) {
                            Text(
                                text = stringResource(R.string.all_messages_linked_message_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (!simLabel.isNullOrBlank() && simBadgeColors != null) {
                        Surface(
                            shape = CircleShape,
                            color = simBadgeColors.containerColor,
                            border = BorderStroke(1.dp, simBadgeColors.borderColor),
                            modifier = Modifier.testTag("all_messages_sim_badge_${sms.smsId}"),
                        ) {
                            Text(
                                text = simLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = simBadgeColors.contentColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = formattedDate,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (showAddressCaption) {
                Text(
                    text = sms.senderAddress,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("all_messages_address_${sms.smsId}"),
                )
            }
            Text(
                text = redactedBody,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = previewMaxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("all_messages_body_${sms.smsId}"),
            )
        }
    }
}

@Composable
private fun AllMessagesBulkDeleteDialog(
    selectedCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    InboxConfirmationDialog(
        title =
            pluralStringResource(
                R.plurals.inbox_all_messages_bulk_delete_title,
                selectedCount,
                selectedCount,
            ),
        body = stringResource(R.string.inbox_all_messages_bulk_delete_body),
        confirmLabel = stringResource(R.string.inbox_batch_delete_confirm),
        cancelLabel = stringResource(R.string.inbox_vault_lock_cancel_cta),
        dialogTestTag = "all_messages_bulk_delete_dialog",
        cancelTestTag = "all_messages_bulk_delete_cancel_btn",
        confirmTestTag = "all_messages_bulk_delete_confirm_btn",
        isDestructive = true,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

internal var onAllMessagesCardComposedForTest: ((String) -> Unit)? = null

@Composable
private fun AllMessagesSpamCleanupBannerSlot(
    spamCount: Int,
    isSelectionMode: Boolean,
    selectedSmsIdsState: State<Set<String>>,
    onToggleSelectionMode: () -> Unit,
    onBulkDeleteSelected: () -> Unit,
    onRequestEmptySpam: () -> Unit,
) {
    SpamCleanupBanner(
        spamCount = spamCount,
        isSelectionMode = isSelectionMode,
        selectedCount = selectedSmsIdsState.value.size,
        onToggleSelectionMode = onToggleSelectionMode,
        onBulkDeleteSelected = onBulkDeleteSelected,
        onRequestEmptySpam = onRequestEmptySpam,
    )
}

@Suppress("LongParameterList")
@Composable
private fun AllMessagesRowSelectionSlot(
    sms: PassbookSmsRecord,
    availableSims: List<ActiveSimSlot>,
    messageSubIdBySmsId: Map<String, Int>,
    simBySubscriptionId: Map<Int, ActiveSimSlot>,
    simColorsBySubscriptionId: Map<Int, SimChipColors>,
    subscriptionTints: Map<Int, Int>,
    isDarkTheme: Boolean,
    surfaceColor: Color,
    resolvedDisplayNamesByAddress: Map<String, String>,
    isHighlighted: Boolean,
    isSelectionMode: Boolean,
    selectionState: SelectionStateHolder<String>,
    previewMaxLines: Int,
    onToggleSmsSelection: (String, Boolean) -> Unit,
    onMessageClick: (PassbookSmsRecord) -> Unit,
) {
    val isSelected = selectionState.isSelected(sms.smsId)
    val simSlot =
        remember(sms.smsId, availableSims.size, messageSubIdBySmsId, simBySubscriptionId) {
            if (availableSims.size > 1) {
                messageSubIdBySmsId[sms.smsId]?.let { simBySubscriptionId[it] }
            } else {
                null
            }
        }
    val simColors =
        remember(simSlot, simColorsBySubscriptionId, subscriptionTints, isDarkTheme, surfaceColor) {
            simSlot?.let {
                simColorsBySubscriptionId[it.subscriptionId]
                    ?: InboxSimColorResolver.resolveColorsForSim(
                        sim = it,
                        subscriptionTints = subscriptionTints,
                        isDarkTheme = isDarkTheme,
                        surfaceColor = surfaceColor,
                    )
            }
        }
    val resolvedName =
        remember(sms.senderAddress, resolvedDisplayNamesByAddress) {
            resolvedDisplayNamesByAddress[sms.senderAddress]
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
    val onToggleSelection =
        remember(sms.smsId, onToggleSmsSelection) {
            { selected: Boolean -> onToggleSmsSelection(sms.smsId, selected) }
        }
    val onClick = remember(sms, onMessageClick) { { onMessageClick(sms) } }
    onAllMessagesCardComposedForTest?.invoke(sms.smsId)
    AllMessagesListCard(
        sms = sms,
        resolvedName = resolvedName,
        isHighlighted = isHighlighted,
        isSelectionMode = isSelectionMode,
        isSelected = isSelected,
        simLabel = simSlot?.chipLabel,
        simBadgeColors = simColors,
        previewMaxLines = previewMaxLines,
        onToggleSelection = onToggleSelection,
        onClick = onClick,
    )
}
