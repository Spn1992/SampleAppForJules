package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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

internal enum class SettingsCardSlicePosition {
    SINGLE,
    TOP,
    MIDDLE,
    BOTTOM,
}

@Composable
internal fun SettingsSegmentedCardSlice(
    position: SettingsCardSlicePosition,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (position == SettingsCardSlicePosition.SINGLE) {
        SettingsCardSurface(modifier = modifier, content = content)
        return
    }
    val extended = LocalPrivateSmsExtendedColors.current
    val largeShape = MaterialTheme.shapes.large
    val sliceShape = segmentedSliceShape(position = position, largeShape = largeShape)
    val borderColor = extended.cardBorder
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .drawWithContent {
                    drawContent()
                    drawSegmentedSliceBorder(
                        position = position,
                        largeShape = largeShape,
                        borderColor = borderColor,
                    )
                },
        shape = sliceShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}

private fun segmentedSliceShape(
    position: SettingsCardSlicePosition,
    largeShape: CornerBasedShape,
): Shape =
    when (position) {
        SettingsCardSlicePosition.TOP ->
            RoundedCornerShape(
                topStart = largeShape.topStart,
                topEnd = largeShape.topEnd,
                bottomStart = ZeroCornerSize,
                bottomEnd = ZeroCornerSize,
            )
        SettingsCardSlicePosition.MIDDLE -> RectangleShape
        SettingsCardSlicePosition.BOTTOM ->
            RoundedCornerShape(
                topStart = ZeroCornerSize,
                topEnd = ZeroCornerSize,
                bottomStart = largeShape.bottomStart,
                bottomEnd = largeShape.bottomEnd,
            )
        SettingsCardSlicePosition.SINGLE -> largeShape
    }

private fun ContentDrawScope.drawSegmentedSliceBorder(
    position: SettingsCardSlicePosition,
    largeShape: CornerBasedShape,
    borderColor: Color,
) {
    val strokePx = 1.dp.toPx()
    val halfStroke = strokePx / 2f
    when (position) {
        SettingsCardSlicePosition.TOP ->
            drawTopSliceBorder(largeShape = largeShape, borderColor = borderColor, strokePx = strokePx, halfStroke = halfStroke)
        SettingsCardSlicePosition.MIDDLE -> {
            drawLine(
                color = borderColor,
                start = Offset(halfStroke, 0f),
                end = Offset(halfStroke, size.height),
                strokeWidth = strokePx,
            )
            drawLine(
                color = borderColor,
                start = Offset(size.width - halfStroke, 0f),
                end = Offset(size.width - halfStroke, size.height),
                strokeWidth = strokePx,
            )
        }
        SettingsCardSlicePosition.BOTTOM ->
            drawBottomSliceBorder(largeShape = largeShape, borderColor = borderColor, strokePx = strokePx, halfStroke = halfStroke)
        SettingsCardSlicePosition.SINGLE -> Unit
    }
}

private fun ContentDrawScope.drawTopSliceBorder(
    largeShape: CornerBasedShape,
    borderColor: Color,
    strokePx: Float,
    halfStroke: Float,
) {
    val width = size.width
    val height = size.height
    val topStartRadius = largeShape.topStart.toPx(size, this).coerceAtLeast(0f)
    val topEndRadius = largeShape.topEnd.toPx(size, this).coerceAtLeast(0f)
    val path =
        Path().apply {
            moveTo(halfStroke, height)
            lineTo(halfStroke, topStartRadius)
            if (topStartRadius > 0f) {
                arcTo(
                    rect =
                        Rect(
                            left = halfStroke,
                            top = halfStroke,
                            right = halfStroke + topStartRadius * 2f,
                            bottom = halfStroke + topStartRadius * 2f,
                        ),
                    startAngleDegrees = 180f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
            } else {
                lineTo(halfStroke, halfStroke)
            }
            lineTo(width - halfStroke - topEndRadius, halfStroke)
            if (topEndRadius > 0f) {
                arcTo(
                    rect =
                        Rect(
                            left = width - halfStroke - topEndRadius * 2f,
                            top = halfStroke,
                            right = width - halfStroke,
                            bottom = halfStroke + topEndRadius * 2f,
                        ),
                    startAngleDegrees = 270f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
            } else {
                lineTo(width - halfStroke, halfStroke)
            }
            lineTo(width - halfStroke, height)
        }
    drawPath(path = path, color = borderColor, style = Stroke(width = strokePx))
}

private fun ContentDrawScope.drawBottomSliceBorder(
    largeShape: CornerBasedShape,
    borderColor: Color,
    strokePx: Float,
    halfStroke: Float,
) {
    val width = size.width
    val height = size.height
    val bottomEndRadius = largeShape.bottomEnd.toPx(size, this).coerceAtLeast(0f)
    val bottomStartRadius = largeShape.bottomStart.toPx(size, this).coerceAtLeast(0f)
    val path =
        Path().apply {
            moveTo(width - halfStroke, 0f)
            lineTo(width - halfStroke, height - halfStroke - bottomEndRadius)
            if (bottomEndRadius > 0f) {
                arcTo(
                    rect =
                        Rect(
                            left = width - halfStroke - bottomEndRadius * 2f,
                            top = height - halfStroke - bottomEndRadius * 2f,
                            right = width - halfStroke,
                            bottom = height - halfStroke,
                        ),
                    startAngleDegrees = 0f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
            } else {
                lineTo(width - halfStroke, height - halfStroke)
            }
            lineTo(halfStroke + bottomStartRadius, height - halfStroke)
            if (bottomStartRadius > 0f) {
                arcTo(
                    rect =
                        Rect(
                            left = halfStroke,
                            top = height - halfStroke - bottomStartRadius * 2f,
                            right = halfStroke + bottomStartRadius * 2f,
                            bottom = height - halfStroke,
                        ),
                    startAngleDegrees = 90f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
            } else {
                lineTo(halfStroke, height - halfStroke)
            }
            lineTo(halfStroke, 0f)
        }
    drawPath(path = path, color = borderColor, style = Stroke(width = strokePx))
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
