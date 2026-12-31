package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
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
    PrivateSmsSearchField(
        value = query,
        onValueChange = onQueryChange,
        label = stringResource(R.string.settings_search_label),
        placeholder = stringResource(R.string.settings_search_placeholder),
        clearButtonContentDescription = stringResource(R.string.settings_search_clear_cd),
        clearButtonTestTag = SettingsTestTags.SETTINGS_SEARCH_CLEAR_BUTTON,
        shape = MaterialTheme.shapes.large,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_SEARCH_INPUT),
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

private val SettingsLocalizedSearchResIds: List<Int> =
    SettingsItemRegistry.entries
        .flatMap { it.localizedSearchResIds }
        .distinct()

internal data class SettingsSearchVisibility(
    val matchedItemKeys: Set<String>,
) {
    val hasAnyMatch: Boolean
        get() = matchedItemKeys.isNotEmpty()

    fun isMatched(itemKey: String): Boolean = itemKey in matchedItemKeys

    companion object {
        val EMPTY = SettingsSearchVisibility(emptySet())
    }
}

@Composable
internal fun evaluateSettingsSearchVisibility(
    searchQuery: String,
    uiState: SettingsUiState,
    hasAppLockCallback: Boolean,
    hasVaultAndBinCallback: Boolean,
    hasSpamAndBlockedCallback: Boolean,
    hasBackupCallback: Boolean,
    hasAppIconDisguiseCallback: Boolean = false,
    hasSettingsAndRulesTransferCallback: Boolean = false,
): SettingsSearchVisibility {
    val callbacks =
        SettingsCallbackAvailability(
            hasAppLock = hasAppLockCallback,
            hasAppIconDisguise = hasAppIconDisguiseCallback,
            hasVaultAndBin = hasVaultAndBinCallback,
            hasSpamAndBlocked = hasSpamAndBlockedCallback,
            hasBackup = hasBackupCallback,
            hasSettingsAndRulesTransfer = hasSettingsAndRulesTransferCallback,
        )
    val configuration = LocalConfiguration.current
    val resources = LocalResources.current
    val localizedStringsByResId =
        remember(configuration, resources) {
            SettingsLocalizedSearchResIds.associateWith { resId -> resources.getString(resId) }
        }

    return remember(searchQuery, uiState, callbacks, localizedStringsByResId) {
        val matchedKeys =
            SettingsItemRegistry
                .matchingEntries(
                    query = searchQuery,
                    uiState = uiState,
                    callbacks = callbacks,
                    resolveString = { resId -> localizedStringsByResId[resId].orEmpty() },
                ).mapTo(linkedSetOf()) { it.itemKey }
        SettingsSearchVisibility(matchedItemKeys = matchedKeys)
    }
}
