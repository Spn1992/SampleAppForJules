package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors

/**
 * Shared boundary and minimum-height defaults for interactive surfaces (e.g. sheet list rows,
 * tonal chips/banners, and prominent action pills) enforcing WCAG 2.2 SC 1.4.11 (>= 3.0:1
 * non-text contrast) across Light, Dark, AMOLED, and Dynamic Color themes.
 */
object PrivateSmsInteractiveSurfaceDefaults {
    val MinRowHeight: Dp = 56.dp

    fun resolveBorderColor(extendedColors: PrivateSmsExtendedColors): Color = extendedColors.controlBorder

    fun resolveTonalBorderColor(colorScheme: ColorScheme): Color = colorScheme.onSecondaryContainer

    fun resolveProminentBorderColor(colorScheme: ColorScheme): Color = colorScheme.primary

    @Composable
    fun border(
        width: Dp = 1.dp,
        color: Color = resolveBorderColor(LocalPrivateSmsExtendedColors.current),
    ): BorderStroke = BorderStroke(width = width, color = color)

    @Composable
    fun tonalBorder(
        width: Dp = 1.dp,
        color: Color = resolveTonalBorderColor(MaterialTheme.colorScheme),
    ): BorderStroke = BorderStroke(width = width, color = color)

    @Composable
    fun prominentBorder(
        width: Dp = 1.dp,
        color: Color = resolveProminentBorderColor(MaterialTheme.colorScheme),
    ): BorderStroke = BorderStroke(width = width, color = color)

    @Composable
    fun containerColor(): Color = MaterialTheme.colorScheme.surfaceContainerLow

    @Composable
    fun tonalContainerColor(): Color = MaterialTheme.colorScheme.secondaryContainer

    @Composable
    fun tonalContentColor(): Color = MaterialTheme.colorScheme.onSecondaryContainer
}

/**
 * Shared interactive row [Surface] binding a `1.dp` `controlBorder` boundary and `56.dp` minimum
 * height so clickable rows maintain >= 3.0:1 boundary contrast and >= 48.dp touch targets across
 * Light, Dark, AMOLED, and Dynamic Color themes.
 */
@Composable
@Suppress("LongParameterList")
fun PrivateSmsInteractiveRowSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.medium,
    color: Color = PrivateSmsInteractiveSurfaceDefaults.containerColor(),
    border: BorderStroke = PrivateSmsInteractiveSurfaceDefaults.border(),
    role: Role? = Role.Button,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        color = color,
        border = border,
        modifier =
            modifier
                .semantics { if (role != null) this.role = role }
                .heightIn(min = PrivateSmsInteractiveSurfaceDefaults.MinRowHeight),
        content = content,
    )
}

/**
 * Shared interactive tonal [Surface] binding `secondaryContainer` / `onSecondaryContainer` colors,
 * an opaque `1.dp` `onSecondaryContainer` border (>= 7.25:1 Dark/AMOLED, >= 10.10:1 Light against
 * `secondaryContainer`, and >= 3.0:1 against outer neutral surfaces), and a `48.dp` minimum height.
 */
@Composable
@Suppress("LongParameterList")
fun PrivateSmsInteractiveTonalSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = CircleShape,
    color: Color = PrivateSmsInteractiveSurfaceDefaults.tonalContainerColor(),
    contentColor: Color = PrivateSmsInteractiveSurfaceDefaults.tonalContentColor(),
    border: BorderStroke = PrivateSmsInteractiveSurfaceDefaults.tonalBorder(),
    role: Role? = Role.Button,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        color = color,
        contentColor = contentColor,
        border = border,
        modifier =
            modifier
                .semantics { if (role != null) this.role = role }
                .heightIn(min = 48.dp),
        content = content,
    )
}

/**
 * Modifier-driven overload of [PrivateSmsInteractiveTonalSurface] for clickable tonal chips and
 * banners that configure custom `clickable` / `semantics` modifiers directly.
 */
@Composable
fun PrivateSmsInteractiveTonalSurface(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    color: Color = PrivateSmsInteractiveSurfaceDefaults.tonalContainerColor(),
    contentColor: Color = PrivateSmsInteractiveSurfaceDefaults.tonalContentColor(),
    border: BorderStroke = PrivateSmsInteractiveSurfaceDefaults.tonalBorder(),
    content: @Composable () -> Unit,
) {
    Surface(
        shape = shape,
        color = color,
        contentColor = contentColor,
        border = border,
        modifier = modifier.heightIn(min = 48.dp),
        content = content,
    )
}

/**
 * Immutable color tokens for inline action chips rendered inside SMS/MMS message bubbles.
 */
@Immutable
data class PrivateSmsBubbleActionChipColors(
    val containerColor: Color,
    val contentColor: Color,
    val borderColor: Color,
) {
    fun borderStroke(width: Dp = 1.dp): BorderStroke = BorderStroke(width = width, color = borderColor)
}

/**
 * Shared bubble action chip color resolver satisfying WCAG 2.2 SC 1.4.11 (>= 3.0:1 boundary
 * contrast) and SC 1.4.3 (>= 4.5:1 text contrast) across Light, Dark, AMOLED, and Dynamic Color:
 * - Outbound chips use `outboundAttachment` container/content with opaque `outboundAttachmentBorder`.
 * - Inbound chips use `secondaryContainer`/`onSecondaryContainer` with an opaque
 *   `onSecondaryContainer` border so both standard (`surfaceContainerHigh`) and highlighted
 *   (`secondaryContainer`) inbound bubbles stay well above 3.0:1.
 */
object PrivateSmsBubbleActionChipDefaults {
    fun resolveColors(
        isOutbound: Boolean,
        colorScheme: ColorScheme,
        extendedColors: PrivateSmsExtendedColors,
    ): PrivateSmsBubbleActionChipColors =
        if (isOutbound) {
            PrivateSmsBubbleActionChipColors(
                containerColor = extendedColors.outboundAttachment.container,
                contentColor = extendedColors.outboundAttachment.content,
                borderColor = extendedColors.outboundAttachmentBorder,
            )
        } else {
            PrivateSmsBubbleActionChipColors(
                containerColor = colorScheme.secondaryContainer,
                contentColor = colorScheme.onSecondaryContainer,
                borderColor = colorScheme.onSecondaryContainer,
            )
        }

    @Composable
    fun colors(isOutbound: Boolean): PrivateSmsBubbleActionChipColors =
        resolveColors(
            isOutbound = isOutbound,
            colorScheme = MaterialTheme.colorScheme,
            extendedColors = LocalPrivateSmsExtendedColors.current,
        )
}
