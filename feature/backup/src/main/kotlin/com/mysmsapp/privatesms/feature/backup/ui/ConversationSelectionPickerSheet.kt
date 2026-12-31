package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.SelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup
import com.mysmsapp.privatesms.core.designsystem.component.rememberSelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.util.Locale

internal data class ConversationSelectionPickerTags(
    val sheetTag: String,
    val searchInputTag: String,
    val itemTagPrefix: String,
    val allButtonTag: String,
    val applyButtonTag: String,
    val errorBoxTag: String? = null,
    val retryButtonTag: String? = null,
)

internal data class ConversationSelectionPickerCopy(
    val title: String,
    val subtitle: String,
    val searchLabel: String,
    val emptyText: String,
    val allButtonLabel: String,
    val applyButtonLabel: String,
    val loadingText: String? = null,
    val retryButtonLabel: String? = null,
)

@Composable
internal fun ConversationFilterSummaryRow(
    title: String,
    subtitle: String,
    buttonLabel: String,
    buttonTestTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    AdaptiveKeyValueRow(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        horizontalSpacing = 12.dp,
        verticalSpacing = 8.dp,
        labelContent = { labelModifier ->
            Column(
                modifier =
                    labelModifier
                        .mergedSemanticGroup(),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        valueContent = {
            OutlinedButton(
                onClick = onClick,
                enabled = enabled,
                border = BorderStroke(1.dp, extendedColors.controlBorder),
                shape = CircleShape,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .accessibleLabelWithContext(
                            visibleLabel = buttonLabel,
                            supplementalContext = title,
                        ).testTag(buttonTestTag),
            ) {
                Text(text = buttonLabel)
            }
        },
    )
}

@Composable
internal fun <K : Any, T> ConversationSelectionPickerSheet(
    items: List<T>,
    selectedKeys: Set<K>,
    itemKey: (T) -> K,
    matchesQuery: (T, String) -> Boolean,
    itemTitle: (T) -> String,
    itemDetail: @Composable (T) -> String,
    searchQuery: String,
    onUpdateSearchQuery: (String) -> Unit,
    onApplySelection: (Set<K>) -> Unit,
    onDismiss: () -> Unit,
    tags: ConversationSelectionPickerTags,
    copy: ConversationSelectionPickerCopy,
    isLoading: Boolean = false,
    errorMessage: String? = null,
    onRetry: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    applyNavigationBarsPadding: Boolean = false,
    truncateItemText: Boolean = false,
    itemVerticalPadding: Dp = 4.dp,
) {
    val draftSelectedState =
        rememberSaveable(selectedKeys, stateSaver = conversationSelectionKeySetSaver()) {
            mutableStateOf(selectedKeys)
        }
    val selectionState = rememberSelectionStateHolder(draftSelectedState)
    val onToggleKey =
        remember(draftSelectedState) {
            { key: K, checked: Boolean ->
                val current = draftSelectedState.value
                draftSelectedState.value =
                    if (checked) {
                        current + key
                    } else {
                        current - key
                    }
            }
        }
    val normalizedQuery = searchQuery.trim().lowercase(Locale.ROOT)
    val filteredItems =
        remember(items, normalizedQuery) {
            if (normalizedQuery.isEmpty()) {
                items
            } else {
                items.filter { item -> matchesQuery(item, normalizedQuery) }
            }
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = tags.sheetTag,
        containerColor = containerColor,
        scrollable = false,
    ) {
        val columnModifier =
            Modifier
                .fillMaxWidth()
                .let { base -> if (applyNavigationBarsPadding) base.navigationBarsPadding() else base }
                .padding(horizontal = 20.dp, vertical = 8.dp)
        Column(
            modifier = columnModifier,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = copy.title,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = copy.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PrivateSmsSearchField(
                value = searchQuery,
                onValueChange = onUpdateSearchQuery,
                label = copy.searchLabel,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(tags.searchInputTag),
            )
            when {
                isLoading && copy.loadingText != null -> {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp)
                                    .semantics(mergeDescendants = true) {
                                        liveRegion = LiveRegionMode.Polite
                                    },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AccessibleProgressIndicator(
                                contentDescription = copy.loadingText,
                                variant = AccessibleProgressIndicatorVariant.Circular,
                                modifier =
                                    Modifier
                                        .size(20.dp)
                                        .clearAndSetSemantics {},
                                strokeWidth = 2.dp,
                            )
                            Text(
                                text = copy.loadingText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                !errorMessage.isNullOrBlank() -> {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                    ) {
                        ConversationSelectionPickerErrorState(
                            errorMessage = errorMessage,
                            retryButtonLabel = copy.retryButtonLabel,
                            onRetry = onRetry,
                            errorBoxTag = tags.errorBoxTag,
                            retryButtonTag = tags.retryButtonTag,
                        )
                    }
                }
                filteredItems.isEmpty() -> {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = copy.emptyText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier
                                    .padding(vertical = 12.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(filteredItems, key = itemKey) { item ->
                            val key = itemKey(item)
                            ConversationSelectionPickerItemSelectionSlot(
                                key = key,
                                title = itemTitle(item),
                                detail = itemDetail(item),
                                selectionState = selectionState,
                                itemTestTag = "${tags.itemTagPrefix}$key",
                                truncateItemText = truncateItemText,
                                verticalPadding = itemVerticalPadding,
                                onToggleKey = onToggleKey,
                            )
                        }
                    }
                }
            }
            AdaptiveActionRow(
                modifier = Modifier.padding(bottom = 12.dp),
                leadingContent = {
                    TextButton(
                        onClick = { onApplySelection(emptySet()) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(tags.allButtonTag),
                    ) {
                        Text(copy.allButtonLabel)
                    }
                },
                trailingContent = {
                    PrivateSmsPrimaryButton(
                        onClick = { onApplySelection(draftSelectedState.value) },
                        enabled = !isLoading && errorMessage == null,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(tags.applyButtonTag),
                    ) {
                        Text(copy.applyButtonLabel)
                    }
                },
            )
        }
    }
}

@Composable
private fun ConversationSelectionPickerErrorState(
    errorMessage: String,
    retryButtonLabel: String?,
    onRetry: (() -> Unit)?,
    errorBoxTag: String?,
    retryButtonTag: String?,
) {
    val bannerModifier =
        if (errorBoxTag != null) {
            Modifier.testTag(errorBoxTag)
        } else {
            Modifier
        }
    AccessibleStatusBanner(
        message = errorMessage,
        severity = AccessibleStatusBannerSeverity.Error,
        liveRegionMode = LiveRegionMode.Polite,
        leadingIcon = Icons.Filled.Warning,
        modifier = bannerModifier,
        actionsContent =
            if (onRetry != null && !retryButtonLabel.isNullOrBlank()) {
                {
                    val retryModifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .let { base ->
                                if (retryButtonTag != null) base.testTag(retryButtonTag) else base
                            }
                    OutlinedButton(
                        onClick = onRetry,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        modifier = retryModifier,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = retryButtonLabel,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            } else {
                null
            },
    )
}

internal var onConversationPickerItemComposedForTest: ((Any) -> Unit)? = null

@Suppress("LongParameterList")
@Composable
private fun <K : Any> ConversationSelectionPickerItemSelectionSlot(
    key: K,
    title: String,
    detail: String,
    selectionState: SelectionStateHolder<K>,
    itemTestTag: String,
    truncateItemText: Boolean,
    verticalPadding: Dp,
    onToggleKey: (K, Boolean) -> Unit,
) {
    val isSelected = selectionState.isSelected(key)
    val onToggle = remember(key, onToggleKey) { { checked: Boolean -> onToggleKey(key, checked) } }
    onConversationPickerItemComposedForTest?.invoke(key)
    ConversationSelectionPickerItemRow(
        title = title,
        detail = detail,
        isSelected = isSelected,
        itemTestTag = itemTestTag,
        truncateItemText = truncateItemText,
        verticalPadding = verticalPadding,
        onToggle = onToggle,
    )
}

@Composable
private fun ConversationSelectionPickerItemRow(
    title: String,
    detail: String,
    isSelected: Boolean,
    itemTestTag: String,
    truncateItemText: Boolean,
    verticalPadding: Dp,
    onToggle: (Boolean) -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val maxLines = if (truncateItemText) adaptiveMaxLines(standardMaxLines = 1) else Int.MAX_VALUE
    val overflow = if (truncateItemText) adaptiveTextOverflow() else TextOverflow.Clip
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .toggleable(
                    value = isSelected,
                    role = Role.Checkbox,
                    onValueChange = onToggle,
                ).padding(horizontal = 4.dp, vertical = verticalPadding)
                .testTag(itemTestTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = isSelected,
            onCheckedChange = null,
            colors =
                CheckboxDefaults.colors(
                    checkedColor = extendedColors.primaryAction.container,
                    checkmarkColor = extendedColors.primaryAction.content,
                    uncheckedColor = extendedColors.controlBorder,
                ),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = maxLines,
                overflow = overflow,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = maxLines,
                overflow = overflow,
            )
        }
    }
}

private const val KEY_SET_TYPE_INDEX = 0
private const val KEY_SET_PAYLOAD_INDEX = 1
private const val KEY_SET_TYPE_EMPTY = "empty"
private const val KEY_SET_TYPE_LONG = "long"
private const val KEY_SET_TYPE_STRING = "string"

@Suppress("UNCHECKED_CAST")
internal fun <K : Any> conversationSelectionKeySetSaver(): Saver<Set<K>, Any> =
    listSaver(
        save = { keys ->
            when {
                keys.isEmpty() -> listOf(KEY_SET_TYPE_EMPTY)
                keys.all { it is Long } ->
                    listOf(KEY_SET_TYPE_LONG, keys.map { it as Long }.toLongArray())
                keys.all { it is String } ->
                    listOf(KEY_SET_TYPE_STRING) + keys.map { it as String }
                else ->
                    error("Unsupported conversation selection key type: ${keys.first()::class.simpleName}")
            }
        },
        restore = { restored ->
            when (restored.getOrNull(KEY_SET_TYPE_INDEX) as? String) {
                KEY_SET_TYPE_LONG ->
                    ((restored.getOrNull(KEY_SET_PAYLOAD_INDEX) as? LongArray)?.toSet().orEmpty()) as Set<K>
                KEY_SET_TYPE_STRING ->
                    (restored.drop(KEY_SET_PAYLOAD_INDEX).filterIsInstance<String>().toSet()) as Set<K>
                else -> emptySet()
            }
        },
    )
