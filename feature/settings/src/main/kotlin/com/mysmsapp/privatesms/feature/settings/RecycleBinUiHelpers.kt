package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState

enum class RecycleBinFilter {
    ALL,
    SMS,
    MMS,
    VAULT_ORIGIN,
}

private val RECYCLE_BIN_TOKEN_SPLIT = Regex("\\s+")

/**
 * Ephemerally filters visible Recycle Bin rows in memory.
 * Locked Vault-originated rows are excluded before filtering whenever [isVaultUnlocked] is `false`.
 */
internal fun filterRecycleBinMessages(
    messages: List<MessageMetaRecord>,
    query: String,
    filter: RecycleBinFilter,
    isVaultUnlocked: Boolean,
): List<MessageMetaRecord> {
    val visible =
        if (isVaultUnlocked) {
            messages
        } else {
            messages.filter { it.originBeforeTrash != MessageStorageState.VAULT_OWNED }
        }
    val effectiveFilter =
        if (filter == RecycleBinFilter.VAULT_ORIGIN && !isVaultUnlocked) {
            RecycleBinFilter.ALL
        } else {
            filter
        }
    val byFilter =
        when (effectiveFilter) {
            RecycleBinFilter.ALL -> visible
            RecycleBinFilter.SMS -> visible.filter { it.protocol == MessageProtocol.SMS }
            RecycleBinFilter.MMS -> visible.filter { it.protocol == MessageProtocol.MMS }
            RecycleBinFilter.VAULT_ORIGIN ->
                visible.filter { it.originBeforeTrash == MessageStorageState.VAULT_OWNED }
        }
    val tokens =
        query
            .trim()
            .split(RECYCLE_BIN_TOKEN_SPLIT)
            .filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return byFilter
    return byFilter.filter { item ->
        val haystack = "${item.displayTitle} ${item.address} ${item.previewSummary}"
        tokens.all { token -> haystack.contains(token, ignoreCase = true) }
    }
}

@Composable
internal fun RecycleBinSearchAndFilterBar(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedFilter: RecycleBinFilter,
    onSelectFilter: (RecycleBinFilter) -> Unit,
    isVaultUnlocked: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("recycle_bin_search_input"),
            singleLine = true,
            label = { Text(stringResource(R.string.recycle_bin_search_label)) },
            placeholder = { Text(stringResource(R.string.recycle_bin_search_placeholder)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                )
            },
            trailingIcon =
                if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(
                            onClick = { onSearchQueryChange("") },
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("recycle_bin_search_clear_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.recycle_bin_search_clear_cd),
                            )
                        }
                    }
                } else {
                    null
                },
            shape = MaterialTheme.shapes.large,
        )

        val filters =
            if (isVaultUnlocked) {
                RecycleBinFilter.entries
            } else {
                listOf(RecycleBinFilter.ALL, RecycleBinFilter.SMS, RecycleBinFilter.MMS)
            }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            filters.forEach { filter ->
                val label =
                    when (filter) {
                        RecycleBinFilter.ALL -> stringResource(R.string.recycle_bin_filter_all)
                        RecycleBinFilter.SMS -> stringResource(R.string.recycle_bin_filter_sms)
                        RecycleBinFilter.MMS -> stringResource(R.string.recycle_bin_filter_mms)
                        RecycleBinFilter.VAULT_ORIGIN -> stringResource(R.string.recycle_bin_filter_vault_origin)
                    }
                SettingsSelectablePill(
                    label = label,
                    selected = filter == selectedFilter,
                    onClick = { onSelectFilter(filter) },
                    testTag = "recycle_bin_filter_${filter.name.lowercase()}",
                )
            }
        }
    }
}

@Composable
internal fun RecycleBinSelectionBar(
    selectedCount: Int,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onRestoreSelectedToInbox: () -> Unit,
    onRestoreSelectedToVault: () -> Unit,
    onDeleteSelectedForever: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("recycle_bin_selection_bar"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.recycle_bin_selected_count,
                            selectedCount,
                            selectedCount,
                        ),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("recycle_bin_selected_count"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = onSelectAllVisible,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("recycle_bin_select_all_btn"),
                    ) {
                        Text(text = stringResource(R.string.recycle_bin_select_all_cta))
                    }
                    TextButton(
                        onClick = onClearSelection,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("recycle_bin_clear_selection_btn"),
                    ) {
                        Text(text = stringResource(R.string.recycle_bin_clear_selection_cta))
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onRestoreSelectedToInbox,
                    enabled = selectedCount > 0,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("recycle_bin_bulk_restore_inbox_btn"),
                ) {
                    Text(text = stringResource(R.string.bin_detail_restore_inbox_cta))
                }
                OutlinedButton(
                    onClick = onRestoreSelectedToVault,
                    enabled = selectedCount > 0,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("recycle_bin_bulk_restore_vault_btn"),
                ) {
                    Text(text = stringResource(R.string.bin_detail_restore_vault_cta))
                }
                OutlinedButton(
                    onClick = onDeleteSelectedForever,
                    enabled = selectedCount > 0,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("recycle_bin_bulk_delete_forever_btn"),
                ) {
                    Text(text = stringResource(R.string.recycle_bin_delete_forever_cta))
                }
            }
        }
    }
}

@Composable
internal fun RecycleBinNoResultsCard(
    onResetFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("recycle_bin_no_results_state"),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.recycle_bin_no_results_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.recycle_bin_no_results_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onResetFilters,
                shape = CircleShape,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("recycle_bin_reset_filters_btn"),
            ) {
                Text(text = stringResource(R.string.recycle_bin_reset_filters_cta))
            }
        }
    }
}

@Composable
internal fun RecycleBinDeleteForeverConfirmDialog(
    itemCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.recycle_bin_delete_forever_dialog_title),
        impactSummary =
            pluralStringResource(
                R.plurals.recycle_bin_delete_forever_dialog_body,
                itemCount,
                itemCount,
            ),
        confirmLabel = stringResource(R.string.recycle_bin_delete_forever_confirm_cta),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        dialogTestTag = "recycle_bin_delete_forever_dialog",
        confirmTestTag = "recycle_bin_delete_forever_confirm_btn",
        dismissTestTag = "recycle_bin_delete_forever_dismiss_btn",
    )
}

@Composable
internal fun RecycleBinRestoreAllConfirmDialog(
    itemCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.recycle_bin_restore_all_dialog_title),
        modifier = Modifier.testTag("recycle_bin_restore_all_dialog"),
        text = {
            Text(
                text =
                    pluralStringResource(
                        R.plurals.recycle_bin_restore_all_dialog_body,
                        itemCount,
                        itemCount,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("recycle_bin_restore_all_confirm_btn"),
            ) {
                Text(text = stringResource(R.string.recycle_bin_restore_all_confirm_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("recycle_bin_restore_all_dismiss_btn"),
            ) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}

@Composable
internal fun RecycleBinCleartextRestoreConfirmDialog(
    vaultOriginCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.recycle_bin_cleartext_restore_title),
        impactSummary =
            pluralStringResource(
                R.plurals.recycle_bin_cleartext_restore_body,
                vaultOriginCount,
                vaultOriginCount,
            ),
        confirmLabel = stringResource(R.string.recycle_bin_cleartext_restore_confirm_cta),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        dialogTestTag = "recycle_bin_cleartext_restore_dialog",
        confirmTestTag = "recycle_bin_cleartext_restore_confirm_btn",
        dismissTestTag = "recycle_bin_cleartext_restore_dismiss_btn",
    )
}
