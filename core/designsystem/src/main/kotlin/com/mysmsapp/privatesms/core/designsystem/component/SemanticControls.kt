package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

/**
 * Shared accessible radio row intended to be placed inside a `Modifier.selectableGroup()` container.
 * Exposes [Role.RadioButton] and selection state via [Modifier.selectable] with a decorative icon.
 */
@Composable
fun SelectableRadioRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(
                    if (selected) {
                        MaterialTheme.colorScheme.surfaceContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                ).selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).padding(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector =
                    if (selected) {
                        Icons.Filled.RadioButtonChecked
                    } else {
                        Icons.Filled.RadioButtonUnchecked
                    },
                contentDescription = null,
                tint =
                    if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                modifier =
                    Modifier
                        .padding(top = 2.dp)
                        .size(22.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Shared accessible checklist row exposing a single [Role.Checkbox] toggleable semantics node
 * with a non-interactive [Checkbox] (`onCheckedChange = null`) so TalkBack visits each row once.
 */
@Suppress("LongParameterList")
@Composable
fun ToggleableChecklistRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    borderColor: Color =
        if (checked) {
            MaterialTheme.colorScheme.primary
        } else {
            LocalPrivateSmsExtendedColors.current.controlBorder
        },
    stateDescription: String? = null,
) {
    val rowModifier =
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            ).let { base ->
                if (!stateDescription.isNullOrBlank()) {
                    base.semantics { this.stateDescription = stateDescription }
                } else {
                    base
                }
            }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        border = BorderStroke(width = 1.dp, color = borderColor),
        modifier = rowModifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Layout mode for [PrivateSmsSingleSelectChipGroup].
 */
enum class SingleSelectChipLayout {
    HorizontalScroll,
    FlowWrap,
}

/**
 * Receiver scope for [PrivateSmsSingleSelectChipGroup] that locks single-select chip items to
 * [Role.RadioButton] inside the `Modifier.selectableGroup()` container.
 */
interface SingleSelectChipGroupScope {
    @Suppress("LongParameterList")
    @Composable
    fun RadioChip(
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

private object DefaultSingleSelectChipGroupScope : SingleSelectChipGroupScope {
    @Suppress("LongParameterList")
    @Composable
    override fun RadioChip(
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
 * Shared accessible single-select chip group primitive satisfying WCAG 2.2 SC 1.3.1 and SC 4.1.2.
 *
 * Applies [Modifier.selectableGroup] strictly to the inner container holding mutually exclusive
 * [SingleSelectChipGroupScope.RadioChip] items. Optional [leadingAccessory] and [trailingAccessory]
 * slots render outside the `selectableGroup()` subtree so companion buttons or modal triggers are
 * never counted as radio options by assistive technologies.
 */
@Suppress("LongParameterList")
@Composable
fun PrivateSmsSingleSelectChipGroup(
    layout: SingleSelectChipLayout,
    modifier: Modifier = Modifier,
    groupModifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    leadingAccessory: (@Composable () -> Unit)? = null,
    trailingAccessory: (@Composable () -> Unit)? = null,
    content: @Composable SingleSelectChipGroupScope.() -> Unit,
) {
    when (layout) {
        SingleSelectChipLayout.HorizontalScroll -> {
            Row(
                modifier =
                    modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leadingAccessory?.invoke()
                Row(
                    modifier = groupModifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DefaultSingleSelectChipGroupScope.content()
                }
                trailingAccessory?.invoke()
            }
        }

        SingleSelectChipLayout.FlowWrap -> {
            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(verticalSpacing),
            ) {
                leadingAccessory?.invoke()
                FlowRow(
                    modifier =
                        groupModifier
                            .fillMaxWidth()
                            .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                    verticalArrangement = Arrangement.spacedBy(verticalSpacing),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    DefaultSingleSelectChipGroupScope.content()
                }
                trailingAccessory?.invoke()
            }
        }
    }
}

/**
 * Shared non-clickable sibling layout helper satisfying WCAG 2.2 SC 4.1.2.
 *
 * Places [leading], [primaryContent], [trailing], and optional [footer] controls as semantic
 * siblings so secondary interactive actions never nest inside a clickable parent container.
 */
@Suppress("LongParameterList")
@Composable
fun AccessibleActionRowLayout(
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    horizontalSpacing: Dp = 14.dp,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    primaryContent: @Composable (Modifier) -> Unit,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
            verticalAlignment = verticalAlignment,
        ) {
            leading?.invoke()
            primaryContent(Modifier.weight(1f))
            trailing?.invoke()
        }
        footer?.invoke()
    }
}
