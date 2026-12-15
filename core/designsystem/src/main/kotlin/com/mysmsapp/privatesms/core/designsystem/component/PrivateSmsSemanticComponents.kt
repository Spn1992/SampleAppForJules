package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.ColorPair
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

/**
 * Primary action button that always binds container and content colors together via [ColorPair]
 * to satisfy WCAG 2.2 SC 1.4.3 and prevent Failure F24 across light, dark, AMOLED, and dynamic themes.
 */
@Composable
fun PrivateSmsPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = CircleShape,
    colorPair: ColorPair = LocalPrivateSmsExtendedColors.current.primaryAction,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = shape,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = colorPair.container,
                contentColor = colorPair.content,
            ),
        contentPadding = contentPadding,
        content = content,
    )
}

/**
 * Accent text button that binds its foreground color to `accentForeground` (`MaterialTheme.colorScheme.primary`)
 * so text links maintain >= 4.5:1 contrast across light, dark, AMOLED, and dynamic surfaces.
 */
@Composable
fun PrivateSmsAccentTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = CircleShape,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val accent = LocalPrivateSmsExtendedColors.current.accentForeground
    TextButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = shape,
        colors =
            ButtonDefaults.textButtonColors(
                contentColor = accent,
            ),
        contentPadding = contentPadding,
        content = content,
    )
}

/**
 * Material 3 switch that pairs `primary` checked track with `onPrimary` checked thumb
 * (7.70:1 dark, 9.28:1 light) to satisfy WCAG 2.2 SC 1.4.11 non-text contrast.
 */
@Composable
fun PrivateSmsSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    thumbContent: (@Composable () -> Unit)? = null,
) {
    val actionColors = LocalPrivateSmsExtendedColors.current.primaryAction
    val scheme = MaterialTheme.colorScheme
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        thumbContent = thumbContent,
        colors =
            SwitchDefaults.colors(
                checkedThumbColor = actionColors.content,
                checkedTrackColor = actionColors.container,
                checkedIconColor = actionColors.container,
                uncheckedThumbColor = scheme.outline,
                uncheckedTrackColor = scheme.surfaceContainerHighest,
                uncheckedBorderColor = scheme.outline,
            ),
    )
}

/**
 * Accent-tinted icon that defaults to `accentForeground` for high-contrast rendering on all surfaces.
 */
@Composable
fun PrivateSmsAccentIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalPrivateSmsExtendedColors.current.accentForeground,
) {
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        modifier = modifier,
        tint = tint,
    )
}

/**
 * Contextual selection top bar binding both container and content colors from `prominentContainer`
 * (`primaryContainer` / `onPrimaryContainer`) with guaranteed 48.dp touch targets.
 */
@Composable
fun PrivateSmsSelectionTopBar(
    selectedCount: Int,
    onCloseSelection: () -> Unit,
    modifier: Modifier = Modifier,
    closeButtonModifier: Modifier = Modifier,
    countTextModifier: Modifier = Modifier,
    bottomContent: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit,
) {
    val barColors = LocalPrivateSmsExtendedColors.current.prominentContainer
    Surface(
        color = barColors.container,
        contentColor = barColors.content,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = if (bottomContent != null) 52.dp else 64.dp)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        onClick = onCloseSelection,
                        modifier = closeButtonModifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close selection",
                            tint = barColors.content,
                        )
                    }
                    Text(
                        text = "$selectedCount selected",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = barColors.content,
                        modifier = countTextModifier,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    content = actions,
                )
            }
            bottomContent?.invoke()
        }
    }
}
