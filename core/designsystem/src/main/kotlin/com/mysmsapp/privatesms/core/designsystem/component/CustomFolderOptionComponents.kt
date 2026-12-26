package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderAccentOption
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderPalette
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderStyle
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import java.util.Locale

const val CUSTOM_FOLDER_OPTION_ICON_TAG = "custom_folder_option_icon"
const val CUSTOM_FOLDER_OPTION_DEFAULT_ICON_TAG = "custom_folder_option_default_icon"
const val CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG = "custom_folder_option_accent_dot"
const val CUSTOM_FOLDER_OPTION_CHECK_TAG = "custom_folder_option_selected_check"

/**
 * Shared immutable presentation model for a custom folder across pickers, rule editors,
 * and search filters.
 */
@Immutable
data class CustomFolderPresentation(
    val displayName: String,
    val iconKey: String? = null,
    val accentColorKey: String? = null,
) {
    val style: CustomFolderStyle
        get() = CustomFolderStyle(iconKey = iconKey, accentColorKey = accentColorKey)
}

/**
 * Trims folder display names, drops blank entries, and deduplicates case-insensitively
 * while preserving the first occurrence's ordering and style metadata.
 */
fun List<CustomFolderPresentation>.normalizedUniqueFolders(): List<CustomFolderPresentation> {
    val seen = LinkedHashSet<String>()
    return mapNotNull { folder ->
        val trimmed = folder.displayName.trim()
        if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase(Locale.ROOT))) {
            folder.copy(displayName = trimmed)
        } else {
            null
        }
    }
}

/**
 * Merges styled folder presentations with any fallback plain folder names so callers migrating
 * from `List<String>` keep every folder visible while preserving available style metadata.
 */
fun resolveCustomFolderPresentations(
    styledFolders: List<CustomFolderPresentation>,
    fallbackNames: List<String> = emptyList(),
): List<CustomFolderPresentation> {
    val combined =
        if (styledFolders.isEmpty()) {
            fallbackNames.map { CustomFolderPresentation(displayName = it) }
        } else {
            styledFolders + fallbackNames.map { CustomFolderPresentation(displayName = it) }
        }
    return combined.normalizedUniqueFolders()
}

@Immutable
data class CustomFolderOptionColors(
    val containerColor: Color,
    val contentColor: Color,
    val iconTint: Color,
    val borderColor: Color,
    val isAccentBorder: Boolean,
) {
    fun borderStroke(): BorderStroke =
        BorderStroke(
            width = if (isAccentBorder) 1.5.dp else 1.dp,
            color = borderColor,
        )
}

/**
 * Resolves WCAG AA contrast-safe colors for custom folder option chips and list rows
 * in light and dark themes using [CustomFolderPalette] tokens, falling back cleanly
 * to theme defaults when [resolvedAccent] is null.
 */
fun resolveCustomFolderOptionColors(
    selected: Boolean,
    resolvedAccent: CustomFolderAccentOption?,
    colorScheme: ColorScheme,
    extendedColors: PrivateSmsExtendedColors,
    isListRow: Boolean = false,
): CustomFolderOptionColors {
    val isDarkTheme = colorScheme.surface.luminance() < 0.5f
    if (selected) {
        val container = resolvedAccent?.selectedContainer(isDarkTheme) ?: colorScheme.secondaryContainer
        val content = resolvedAccent?.selectedContent(isDarkTheme) ?: colorScheme.onSecondaryContainer
        val border = resolvedAccent?.indicator(isDarkTheme) ?: colorScheme.primary
        return CustomFolderOptionColors(
            containerColor = container,
            contentColor = content,
            iconTint = content,
            borderColor = border,
            isAccentBorder = true,
        )
    }
    val accentIndicator = resolvedAccent?.indicator(isDarkTheme)
    val unselectedContainerColor = if (isListRow) colorScheme.surfaceContainerLow else colorScheme.surface
    val defaultUnselectedIconTint = if (isListRow) colorScheme.primary else extendedColors.subtleText
    return CustomFolderOptionColors(
        containerColor = unselectedContainerColor,
        contentColor = colorScheme.onSurface,
        iconTint = accentIndicator ?: defaultUnselectedIconTint,
        borderColor = accentIndicator ?: extendedColors.controlBorder,
        isAccentBorder = accentIndicator != null,
    )
}

/**
 * Shared accessible custom folder option chip used across Move-To sheets, Rule Destination
 * selectors, and Offline Search filter sheets.
 *
 * Enforces >= 48dp touch height, [Role.RadioButton] semantics by default, [CustomFolderPalette]
 * icon/accent styling with WCAG AA light/dark contrast tokens, and a non-color checkmark cue
 * when [selected] is true.
 */
@Composable
fun CustomFolderOptionChip(
    folder: CustomFolderPresentation,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.RadioButton,
    shape: Shape = CircleShape,
) {
    val colorScheme = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val isDarkTheme = colorScheme.surface.luminance() < 0.5f
    val resolvedIcon = CustomFolderPalette.resolveIcon(folder.iconKey)
    val resolvedAccent = CustomFolderPalette.resolveAccentColor(folder.accentColorKey)
    val optionColors =
        resolveCustomFolderOptionColors(
            selected = selected,
            resolvedAccent = resolvedAccent,
            colorScheme = colorScheme,
            extendedColors = extended,
            isListRow = false,
        )
    val accentDotColor = resolvedAccent?.indicator(isDarkTheme)

    Surface(
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .clip(shape)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = role,
                    onClick = onClick,
                ),
        shape = shape,
        color = optionColors.containerColor,
        border = optionColors.borderStroke(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (resolvedIcon != null) {
                Icon(
                    imageVector = resolvedIcon.imageVector,
                    contentDescription = null,
                    tint = optionColors.iconTint,
                    modifier =
                        Modifier
                            .size(16.dp)
                            .testTag(CUSTOM_FOLDER_OPTION_ICON_TAG),
                )
            } else if (accentDotColor != null && !selected) {
                Box(
                    modifier =
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(accentDotColor)
                            .testTag(CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG),
                )
            }
            Text(
                text = folder.displayName,
                style =
                    MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                color = optionColors.contentColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = optionColors.contentColor,
                    modifier =
                        Modifier
                            .size(16.dp)
                            .testTag(CUSTOM_FOLDER_OPTION_CHECK_TAG),
                )
            }
        }
    }
}

/**
 * Shared accessible custom folder list row used in vertical folder pickers such as
 * `CustomFolderPickerOverlay`.
 *
 * Enforces >= 48dp touch height, [Role.RadioButton] semantics by default, [CustomFolderPalette]
 * icon/accent styling with clean [Icons.Outlined.Folder] fallback, and a trailing checkmark cue
 * when [selected] is true.
 */
@Composable
fun CustomFolderOptionRow(
    folder: CustomFolderPresentation,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.RadioButton,
) {
    val colorScheme = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val resolvedIcon = CustomFolderPalette.resolveIcon(folder.iconKey)
    val resolvedAccent = CustomFolderPalette.resolveAccentColor(folder.accentColorKey)
    val optionColors =
        resolveCustomFolderOptionColors(
            selected = selected,
            resolvedAccent = resolvedAccent,
            colorScheme = colorScheme,
            extendedColors = extended,
            isListRow = true,
        )

    Surface(
        color = optionColors.containerColor,
        shape = MaterialTheme.shapes.medium,
        border = optionColors.borderStroke(),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.medium)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = role,
                    onClick = onClick,
                ),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = resolvedIcon?.imageVector ?: Icons.Outlined.Folder,
                contentDescription = null,
                tint = optionColors.iconTint,
                modifier =
                    Modifier
                        .size(20.dp)
                        .testTag(
                            if (resolvedIcon != null) {
                                CUSTOM_FOLDER_OPTION_ICON_TAG
                            } else {
                                CUSTOM_FOLDER_OPTION_DEFAULT_ICON_TAG
                            },
                        ),
            )
            Text(
                text = folder.displayName,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = optionColors.contentColor,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = optionColors.contentColor,
                    modifier =
                        Modifier
                            .size(18.dp)
                            .testTag(CUSTOM_FOLDER_OPTION_CHECK_TAG),
                )
            }
        }
    }
}
