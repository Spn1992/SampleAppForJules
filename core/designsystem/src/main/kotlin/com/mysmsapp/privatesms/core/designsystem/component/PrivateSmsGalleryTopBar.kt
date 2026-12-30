package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R

/**
 * Shared accessible thread gallery top bar wrapping [AdaptiveHeaderRow] and
 * [PrivateSmsSearchField].
 *
 * - Enforces `48.dp` minimum touch targets via [Modifier.sizeIn] on the back and search
 *   toggle [IconButton] controls so icons never clip at 200% font scale (WCAG 2.2 SC 2.5.8).
 * - Exposes [heading] semantics on [title] and supports adaptive [subtitleMaxLines] /
 *   [subtitleOverflow] for long thread titles.
 * - Supports an optional [extraTrailingActions] slot (e.g. inbox multi-select trigger).
 */
@Composable
fun PrivateSmsGalleryTopBar(
    title: String,
    subtitle: String,
    isSearchExpanded: Boolean,
    searchQuery: String,
    searchFocusRequester: FocusRequester,
    onBackClick: () -> Unit,
    onToggleSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearchQuery: () -> Unit,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    subtitleMaxLines: Int = Int.MAX_VALUE,
    subtitleOverflow: TextOverflow = TextOverflow.Clip,
    backContentDescription: String = "Back",
    closeSearchContentDescription: String = "Close search",
    openSearchContentDescription: String = "Search gallery",
    searchLabel: String = "Search gallery",
    searchPlaceholder: String? = "Filter items in this tab",
    clearSearchContentDescription: String = stringResource(R.string.search_field_clear_cd),
    backButtonTestTag: String? = null,
    searchToggleTestTag: String? = null,
    searchFieldTestTag: String? = null,
    searchClearTestTag: String? = null,
    extraTrailingActions: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding(),
        ) {
            AdaptiveHeaderRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                titleContent = { titleModifier ->
                    Row(
                        modifier = titleModifier,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onBackClick,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .then(
                                        if (backButtonTestTag != null) {
                                            Modifier.testTag(backButtonTestTag)
                                        } else {
                                            Modifier
                                        },
                                    ),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription =
                                    if (isSearchExpanded) {
                                        closeSearchContentDescription
                                    } else {
                                        backContentDescription
                                    },
                                tint = colors.onSurface,
                            )
                        }
                        Column(
                            modifier =
                                Modifier
                                    .weight(1f, fill = false)
                                    .padding(horizontal = 8.dp),
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                modifier = Modifier.semantics { heading() },
                            )
                            if (subtitle.isNotBlank()) {
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                    maxLines = subtitleMaxLines,
                                    overflow = subtitleOverflow,
                                )
                            }
                        }
                    }
                },
                trailingContent = {
                    if (!isLoading) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = onToggleSearch,
                                modifier =
                                    Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .then(
                                            if (searchToggleTestTag != null) {
                                                Modifier.testTag(searchToggleTestTag)
                                            } else {
                                                Modifier
                                            },
                                        ),
                            ) {
                                Icon(
                                    imageVector = if (isSearchExpanded) Icons.Filled.Close else Icons.Outlined.Search,
                                    contentDescription =
                                        if (isSearchExpanded) {
                                            closeSearchContentDescription
                                        } else {
                                            openSearchContentDescription
                                        },
                                    tint = colors.onSurface,
                                )
                            }
                            extraTrailingActions?.invoke(this)
                        }
                    }
                },
            )
            if (!isLoading && isSearchExpanded) {
                PrivateSmsSearchField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = searchLabel,
                    placeholder = searchPlaceholder,
                    clearButtonContentDescription = clearSearchContentDescription,
                    clearButtonTestTag = searchClearTestTag,
                    onClear = onClearSearchQuery,
                    singleLineLabelAndPlaceholder = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .focusRequester(searchFocusRequester)
                            .then(
                                if (searchFieldTestTag != null) {
                                    Modifier.testTag(searchFieldTestTag)
                                } else {
                                    Modifier
                                },
                            ),
                )
            }
        }
    }
}
