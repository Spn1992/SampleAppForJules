package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Composable
internal fun SettingsCardSurface(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extended.cardBorder),
        content = content,
    )
}

private val WHITESPACE_REGEX = Regex("\\s+")

internal fun matchesSettingsSearch(
    query: String,
    keywords: String,
    vararg localizedFields: String,
): Boolean {
    val tokens =
        query
            .trim()
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return true
    val searchableText =
        buildString {
            append(keywords)
            localizedFields.forEach { field ->
                if (field.isNotBlank()) {
                    append(' ')
                    append(field)
                }
            }
        }
    return tokens.all { token -> searchableText.contains(token, ignoreCase = true) }
}

@Composable
internal fun SettingsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_SEARCH_INPUT),
        singleLine = true,
        label = { Text(stringResource(R.string.settings_search_label)) },
        placeholder = { Text(stringResource(R.string.settings_search_placeholder)) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
            )
        },
        trailingIcon =
            if (query.isNotEmpty()) {
                {
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(SettingsTestTags.SETTINGS_SEARCH_CLEAR_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.settings_search_clear_cd),
                        )
                    }
                }
            } else {
                null
            },
        shape = MaterialTheme.shapes.large,
    )
}

@Composable
internal fun SettingsSearchEmptyState(
    query: String,
    modifier: Modifier = Modifier,
) {
    SettingsCardSurface(
        modifier =
            modifier
                .testTag(SettingsTestTags.SETTINGS_SEARCH_EMPTY_STATE)
                .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            text = stringResource(R.string.settings_search_empty_state, query),
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal data class SettingsSearchVisibility(
    val matchedItemKeys: Set<String>,
) {
    val hasAnyMatch: Boolean
        get() = matchedItemKeys.isNotEmpty()

    val showAutoReply: Boolean
        get() = isMatched(SettingsItemKeys.MSG_DRILLDOWN_AUTO_REPLY)

    fun isMatched(itemKey: String): Boolean = itemKey in matchedItemKeys
}

@Composable
internal fun evaluateSettingsSearchVisibility(
    searchQuery: String,
    uiState: SettingsUiState,
    hasAppLockCallback: Boolean,
    hasVaultAndBinCallback: Boolean,
    hasSpamAndBlockedCallback: Boolean,
    hasBackupCallback: Boolean,
): SettingsSearchVisibility {
    val callbacks =
        SettingsCallbackAvailability(
            hasAppLock = hasAppLockCallback,
            hasVaultAndBin = hasVaultAndBinCallback,
            hasSpamAndBlocked = hasSpamAndBlockedCallback,
            hasBackup = hasBackupCallback,
        )
    val localizedStringsByResId =
        SettingsItemRegistry.entries
            .flatMap { it.localizedSearchResIds }
            .distinct()
            .associateWith { resId -> stringResource(resId) }

    val matchedKeys =
        SettingsItemRegistry
            .matchingEntries(
                query = searchQuery,
                uiState = uiState,
                callbacks = callbacks,
                resolveString = { resId -> localizedStringsByResId[resId].orEmpty() },
            ).mapTo(linkedSetOf()) { it.itemKey }

    return SettingsSearchVisibility(matchedItemKeys = matchedKeys)
}
