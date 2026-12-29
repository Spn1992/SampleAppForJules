package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

/**
 * Shared accessible in-thread search top bar wrapping [AdaptiveHeaderRow] and
 * [PrivateSmsSearchField].
 *
 * - Transfers focus to the search field once on initial mount via [LaunchedEffect]`(Unit)`
 *   (WCAG 2.2 SC 2.4.3).
 * - Wires [KeyboardActions.onSearch] so pressing the keyboard Search action advances to the
 *   next match when matches exist and is a safe no-op when `matchCount == 0` (WCAG 2.2 SC 2.1.1).
 * - Keeps the compact visual match counter (`"0 / 0"`, `"1 / 3"`) while exposing localized
 *   spoken labels (`"No matches"`, `"Match 1 of 3"`) on a non-interactive
 *   [LiveRegionMode.Polite] [Text] node (WCAG 2.2 SC 4.1.3).
 */
@Composable
fun PrivateSmsThreadSearchTopBar(
    query: String,
    matchCount: Int,
    activeMatchIndex: Int,
    onQueryChange: (String) -> Unit,
    onCloseClick: () -> Unit,
    onPreviousMatchClick: () -> Unit,
    onNextMatchClick: () -> Unit,
    searchLabel: String,
    closeContentDescription: String,
    clearContentDescription: String,
    previousMatchContentDescription: String,
    nextMatchContentDescription: String,
    barTestTag: String,
    closeTestTag: String,
    inputTestTag: String,
    clearTestTag: String,
    counterTestTag: String,
    previousTestTag: String,
    nextTestTag: String,
    modifier: Modifier = Modifier,
    searchPlaceholder: String = searchLabel,
    showCounter: Boolean = query.isNotBlank(),
    isSearching: Boolean = false,
    extraTrailingActions: (@Composable FlowRowScope.() -> Unit)? = null,
    bottomContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val hasMatches = matchCount > 0
    val canNavigateMatches = hasMatches && !isSearching
    val shouldShowCounter = showCounter && !isSearching
    val hasValidActiveMatch = matchCount > 0 && activeMatchIndex in 0 until matchCount
    val counterVisualText =
        if (!shouldShowCounter) {
            ""
        } else if (hasValidActiveMatch) {
            "${activeMatchIndex + 1} / $matchCount"
        } else {
            "0 / 0"
        }
    val counterSpokenDescription =
        if (!shouldShowCounter) {
            ""
        } else if (hasValidActiveMatch) {
            stringResource(
                R.string.thread_search_counter_match_cd_format,
                activeMatchIndex + 1,
                matchCount,
            )
        } else {
            stringResource(R.string.thread_search_counter_no_matches_cd)
        }

    val searchFocusRequester = remember { FocusRequester() }
    var hasRequestedInitialFocus by remember { mutableStateOf(false) }

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(barTestTag),
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            AdaptiveHeaderRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalSpacing = 2.dp,
                verticalSpacing = 4.dp,
                minWidthForInline = 520.dp,
                titleContent = { titleModifier ->
                    LaunchedEffect(Unit) {
                        if (!hasRequestedInitialFocus) {
                            hasRequestedInitialFocus = true
                            searchFocusRequester.requestFocus()
                        }
                    }
                    Row(
                        modifier = titleModifier,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            onClick = onCloseClick,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag(closeTestTag),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = closeContentDescription,
                                tint = colors.onSurface,
                            )
                        }

                        PrivateSmsSearchField(
                            value = query,
                            onValueChange = onQueryChange,
                            label = searchLabel,
                            placeholder = searchPlaceholder,
                            isLoading = isSearching,
                            clearButtonContentDescription = clearContentDescription,
                            clearButtonTestTag = clearTestTag,
                            onClear = { onQueryChange("") },
                            keyboardActions =
                                KeyboardActions(
                                    onSearch = {
                                        if (canNavigateMatches) {
                                            onNextMatchClick()
                                        }
                                    },
                                ),
                            shape = MaterialTheme.shapes.extraLarge,
                            colors =
                                OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = colors.onSurface,
                                    unfocusedTextColor = colors.onSurface,
                                    focusedContainerColor = colors.surfaceContainerLowest,
                                    unfocusedContainerColor = colors.surfaceContainerLowest,
                                    focusedBorderColor = colors.primary,
                                    unfocusedBorderColor = colors.outline,
                                ),
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .focusRequester(searchFocusRequester)
                                    .testTag(inputTestTag),
                        )
                    }
                },
                trailingContent = {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (counterVisualText.isNotEmpty()) {
                            Text(
                                text = counterVisualText,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = colors.onSurfaceVariant,
                                modifier =
                                    Modifier
                                        .padding(horizontal = 6.dp)
                                        .semantics {
                                            liveRegion = LiveRegionMode.Polite
                                            contentDescription = counterSpokenDescription
                                        }.testTag(counterTestTag),
                            )
                        }

                        IconButton(
                            onClick = onPreviousMatchClick,
                            enabled = canNavigateMatches,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag(previousTestTag),
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowUp,
                                contentDescription = previousMatchContentDescription,
                                tint = if (canNavigateMatches) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                            )
                        }

                        IconButton(
                            onClick = onNextMatchClick,
                            enabled = canNavigateMatches,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag(nextTestTag),
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = nextMatchContentDescription,
                                tint = if (canNavigateMatches) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
                            )
                        }

                        extraTrailingActions?.invoke(this)
                    }
                },
            )

            bottomContent?.invoke(this)

            HorizontalDivider(
                thickness = 1.dp,
                color = LocalPrivateSmsExtendedColors.current.cardBorder,
            )
        }
    }
}
