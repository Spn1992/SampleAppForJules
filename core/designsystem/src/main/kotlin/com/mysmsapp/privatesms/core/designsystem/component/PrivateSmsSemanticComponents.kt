package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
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
    contentDescription: String? = null,
) {
    val actionColors = LocalPrivateSmsExtendedColors.current.primaryAction
    val scheme = MaterialTheme.colorScheme
    val switchModifier =
        if (contentDescription != null) {
            modifier.semantics { this.contentDescription = contentDescription }
        } else {
            modifier
        }
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = switchModifier,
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
 * Shared accessible Material 3 [OutlinedButton] enforcing >= 48.dp touch target height and
 * >= 3:1 border contrast via `controlBorder` (standard variant) or opaque `error` (destructive
 * variant, safe on both neutral surfaces and `errorContainer`).
 */
@Composable
fun PrivateSmsOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    shape: Shape = CircleShape,
    border: BorderStroke? = null,
    colors: ButtonColors? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val resolvedBorder =
        border ?: BorderStroke(
            width = 1.dp,
            color = if (isError) scheme.error else LocalPrivateSmsExtendedColors.current.controlBorder,
        )
    val resolvedColors =
        colors ?: ButtonDefaults.outlinedButtonColors(
            contentColor = if (isError) scheme.error else scheme.primary,
        )
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = shape,
        border = resolvedBorder,
        colors = resolvedColors,
        contentPadding = contentPadding,
        content = content,
    )
}

/**
 * Shared accessible Material 3 [FilterChip] satisfying WCAG 2.2 SC 1.4.1 (Use of Color) and
 * SC 1.4.11 (Non-text Contrast) across Light, Dark, and AMOLED themes:
 * - Renders a decorative [Icons.Filled.Check] leading icon by default when [selected] is `true`
 *   (customizable via [selectedLeadingIcon] and swapping cleanly with unselected [leadingIcon]).
 * - Maintains a visible `1.5.dp` `primary` selected border alongside the `1.dp` opaque
 *   `LocalPrivateSmsExtendedColors.current.controlBorder` unselected border.
 * - Preserves `minimumInteractiveComponentSize()` and optional [Role] semantics (e.g. [Role.RadioButton]).
 */
const val PRIVATE_SMS_FILTER_CHIP_CHECK_TAG = "private_sms_filter_chip_selected_icon"

@Composable
@Suppress("LongParameterList")
fun PrivateSmsFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    role: Role? = null,
    shape: Shape = FilterChipDefaults.shape,
    colors: SelectableChipColors = FilterChipDefaults.filterChipColors(),
    border: BorderStroke? =
        FilterChipDefaults.filterChipBorder(
            enabled = enabled,
            selected = selected,
            borderColor = LocalPrivateSmsExtendedColors.current.controlBorder,
            selectedBorderColor = MaterialTheme.colorScheme.primary,
            borderWidth = 1.dp,
            selectedBorderWidth = 1.5.dp,
        ),
    selectedLeadingIcon: (@Composable () -> Unit)? = {
        Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = null,
            modifier =
                Modifier
                    .size(FilterChipDefaults.IconSize)
                    .testTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG),
        )
    },
) {
    val chipModifier =
        modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 48.dp)
            .let { base ->
                if (role != null) base.semantics { this.role = role } else base
            }
    val resolvedLeadingIcon: (@Composable () -> Unit)? =
        if (selected) {
            selectedLeadingIcon ?: leadingIcon
        } else {
            leadingIcon
        }
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = chipModifier,
        enabled = enabled,
        leadingIcon = resolvedLeadingIcon,
        trailingIcon = trailingIcon,
        shape = shape,
        colors = colors,
        border = border,
    )
}

/**
 * Non-lazy container layout mode for [PrivateSmsSingleSelectChipRow].
 */
enum class PrivateSmsChipRowLayout {
    Flow,
    HorizontalScroll,
}

/**
 * Receiver scope for [PrivateSmsSingleSelectChipRow] that renders [PrivateSmsFilterChip] items
 * with [Role.RadioButton] inside a `Modifier.selectableGroup()` container.
 */
interface PrivateSmsSingleSelectChipRowScope {
    @Suppress("LongParameterList")
    @Composable
    fun Chip(
        selected: Boolean,
        onClick: () -> Unit,
        label: @Composable () -> Unit,
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        leadingIcon: (@Composable () -> Unit)? = null,
        trailingIcon: (@Composable () -> Unit)? = null,
        shape: Shape = FilterChipDefaults.shape,
        colors: SelectableChipColors = FilterChipDefaults.filterChipColors(),
        border: BorderStroke? = null,
    )
}

private object DefaultPrivateSmsSingleSelectChipRowScope : PrivateSmsSingleSelectChipRowScope {
    @Suppress("LongParameterList")
    @Composable
    override fun Chip(
        selected: Boolean,
        onClick: () -> Unit,
        label: @Composable () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        leadingIcon: (@Composable () -> Unit)?,
        trailingIcon: (@Composable () -> Unit)?,
        shape: Shape,
        colors: SelectableChipColors,
        border: BorderStroke?,
    ) {
        if (border != null) {
            PrivateSmsFilterChip(
                selected = selected,
                onClick = onClick,
                label = label,
                modifier = modifier,
                enabled = enabled,
                leadingIcon = leadingIcon,
                trailingIcon = trailingIcon,
                role = Role.RadioButton,
                shape = shape,
                colors = colors,
                border = border,
            )
        } else {
            PrivateSmsFilterChip(
                selected = selected,
                onClick = onClick,
                label = label,
                modifier = modifier,
                enabled = enabled,
                leadingIcon = leadingIcon,
                trailingIcon = trailingIcon,
                role = Role.RadioButton,
                shape = shape,
                colors = colors,
            )
        }
    }
}

/**
 * Shared accessible single-select filter chip row satisfying WCAG 2.2 SC 1.3.1 (Info and
 * Relationships) and SC 1.4.1 (Use of Color).
 *
 * Applies [Modifier.selectableGroup] to the container ([FlowRow] or horizontally scrollable [Row])
 * and exposes [PrivateSmsSingleSelectChipRowScope.Chip] backed by [PrivateSmsFilterChip] with
 * [Role.RadioButton], a decorative checkmark leading icon, and a `1.5.dp` selected border.
 */
@Suppress("LongParameterList")
@Composable
fun PrivateSmsSingleSelectChipRow(
    modifier: Modifier = Modifier,
    layout: PrivateSmsChipRowLayout = PrivateSmsChipRowLayout.Flow,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(6.dp),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable PrivateSmsSingleSelectChipRowScope.() -> Unit,
) {
    when (layout) {
        PrivateSmsChipRowLayout.Flow -> {
            FlowRow(
                modifier =
                    modifier
                        .fillMaxWidth()
                        .padding(contentPadding)
                        .selectableGroup(),
                horizontalArrangement = horizontalArrangement,
                verticalArrangement = verticalArrangement,
            ) {
                DefaultPrivateSmsSingleSelectChipRowScope.content()
            }
        }

        PrivateSmsChipRowLayout.HorizontalScroll -> {
            Row(
                modifier =
                    modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(contentPadding)
                        .selectableGroup(),
                horizontalArrangement = horizontalArrangement,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DefaultPrivateSmsSingleSelectChipRowScope.content()
            }
        }
    }
}

/**
 * Lazy-row overload of [PrivateSmsSingleSelectChipRow] for horizontally scrolling option lists
 * backed by [LazyRow] with [Modifier.selectableGroup] and [Role.RadioButton] chips.
 */
@Suppress("LongParameterList")
@Composable
fun <T> PrivateSmsSingleSelectChipRow(
    items: List<T>,
    modifier: Modifier = Modifier,
    key: ((item: T) -> Any)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp),
    itemContent: @Composable PrivateSmsSingleSelectChipRowScope.(item: T) -> Unit,
) {
    LazyRow(
        modifier = modifier.selectableGroup(),
        contentPadding = contentPadding,
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(items = items, key = key) { item ->
            DefaultPrivateSmsSingleSelectChipRowScope.itemContent(item)
        }
    }
}

/**
 * Shared text-field color defaults enforcing >= 3:1 unfocused border contrast via `controlBorder`
 * and clear focused border indication via `primary` (WCAG 2.2 SC 1.4.11 / Technique G195).
 */
object PrivateSmsTextFieldDefaults {
    @Composable
    fun outlinedColors(
        focusedBorderColor: Color = MaterialTheme.colorScheme.primary,
        unfocusedBorderColor: Color = LocalPrivateSmsExtendedColors.current.controlBorder,
        errorBorderColor: Color = MaterialTheme.colorScheme.error,
        focusedContainerColor: Color = Color.Transparent,
        unfocusedContainerColor: Color = Color.Transparent,
    ): TextFieldColors =
        OutlinedTextFieldDefaults.colors(
            focusedBorderColor = focusedBorderColor,
            unfocusedBorderColor = unfocusedBorderColor,
            errorBorderColor = errorBorderColor,
            focusedContainerColor = focusedContainerColor,
            unfocusedContainerColor = unfocusedContainerColor,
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
    val fontScale = LocalDensity.current.fontScale
    Surface(
        color = barColors.container,
        contentColor = barColors.content,
        modifier = modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackActions = fontScale >= 1.5f || maxWidth < 360.dp
            Column(modifier = Modifier.fillMaxWidth()) {
                if (stackActions) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            IconButton(
                                onClick = onCloseSelection,
                                modifier = closeButtonModifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.selection_top_bar_close_cd),
                                    tint = barColors.content,
                                )
                            }
                            Text(
                                text = stringResource(R.string.selection_top_bar_count_format, selectedCount),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = barColors.content,
                                modifier = countTextModifier.weight(1f),
                            )
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                            content = { actions() },
                        )
                    }
                } else {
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
                            modifier = Modifier.weight(1f, fill = false),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            IconButton(
                                onClick = onCloseSelection,
                                modifier = closeButtonModifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.selection_top_bar_close_cd),
                                    tint = barColors.content,
                                )
                            }
                            Text(
                                text = stringResource(R.string.selection_top_bar_count_format, selectedCount),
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
                }
                bottomContent?.invoke()
            }
        }
    }
}
