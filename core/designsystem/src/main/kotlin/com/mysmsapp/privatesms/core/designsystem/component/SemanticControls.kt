@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

/**
 * Composes a WCAG 2.2 SC 2.5.3 (Technique G208) `contentDescription` that starts with
 * [visibleLabel] followed by [supplementalContext] using a translatable separator format string.
 *
 * When [supplementalContext] is null or blank, omits the `contentDescription` override so Compose
 * uses the visible label text directly (Technique G211).
 */
@Composable
fun Modifier.accessibleLabelWithContext(
    visibleLabel: String,
    supplementalContext: String?,
    mergeDescendants: Boolean = false,
): Modifier {
    val trimmedLabel = visibleLabel.trim()
    val trimmedContext = supplementalContext?.trim().orEmpty()
    if (trimmedLabel.isEmpty() || trimmedContext.isEmpty()) {
        return if (mergeDescendants) {
            semantics(mergeDescendants = true) {}
        } else {
            this
        }
    }
    val resolvedDescription =
        stringResource(
            R.string.accessible_label_with_context_format,
            trimmedLabel,
            trimmedContext,
        )
    return semantics(mergeDescendants = mergeDescendants) {
        contentDescription = resolvedDescription
    }
}

/**
 * Applies a minimum touch target (`48.dp` by default) and WCAG 2.2 SC 2.5.3 (Techniques G208 and
 * G211) label-first `contentDescription` semantics via [Modifier.accessibleLabelWithContext].
 *
 * Intended for repeated card action buttons (such as Archive, Contribute, Mark Used, Restore, or
 * View SMS) whose concise visible label needs item or merchant [context] for TalkBack users while
 * preserving Voice Access prefix matching.
 */
@Composable
fun Modifier.contextualActionSemantics(
    visibleLabel: String,
    context: String?,
    minTouchTarget: Dp = 48.dp,
): Modifier =
    this
        .sizeIn(minWidth = minTouchTarget, minHeight = minTouchTarget)
        .accessibleLabelWithContext(
            visibleLabel = visibleLabel,
            supplementalContext = context,
        )

/**
 * Exposes localized disclosure state (`Expanded` / `Collapsed`) via `stateDescription`
 * to satisfy WCAG 2.2 SC 4.1.2 (Technique G135) on expandable/collapsible controls.
 */
@Composable
fun Modifier.disclosureState(expanded: Boolean): Modifier {
    val description =
        stringResource(
            if (expanded) {
                R.string.unlock_state_expanded
            } else {
                R.string.unlock_state_collapsed
            },
        )
    return semantics {
        stateDescription = description
    }
}

/**
 * Hides purely decorative UI (such as contact avatars, fallback initials, or ornament containers)
 * from assistive technologies (WCAG 2.2 SC 1.1.1) by clearing descendant semantics and marking the
 * node hidden from accessibility.
 */
fun Modifier.decorativeSemantics(): Modifier = clearAndSetSemantics { hideFromAccessibility() }

/**
 * Shared purely decorative circular initials avatar satisfying WCAG 2.2 SC 1.1.1 (Situation F).
 *
 * Applies [Modifier.decorativeSemantics] to both the outer [Surface] and the inner [Text] so
 * assistive technologies ignore raw initials text and initials do not appear in the unmerged
 * semantics tree. Interactive containers wrapping this composable must own `clickable` or
 * `toggleable`, [Role], and a localized `contentDescription`.
 */
@Suppress("LongParameterList")
@Composable
fun DecorativeInitialsCircle(
    initials: String,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    textStyle: TextStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    border: BorderStroke? = null,
) {
    Surface(
        color = containerColor,
        shape = CircleShape,
        border = border,
        modifier =
            modifier
                .size(size)
                .decorativeSemantics(),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = initials,
                style = textStyle,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.decorativeSemantics(),
            )
        }
    }
}

/**
 * Merges descendant semantics into a single focusable TalkBack stop so logically paired elements
 * (such as metric labels with currency values, or filter titles with summaries) are announced
 * together (WCAG 2.2 SC 1.3.1).
 */
fun Modifier.mergedSemanticGroup(): Modifier = semantics(mergeDescendants = true) {}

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
 * Shared accessible selectable card container satisfying WCAG 2.2 SC 4.1.2 (G10, G135).
 *
 * Separates a non-interactive outer [Surface], a primary clickable/toggleable [content] region,
 * and optional sibling [trailingActions] / [actions] slots so interactive controls never nest.
 *
 * When [isSelectionMode] is `true` and [selectionRole] is [Role.Checkbox] (default), the primary
 * region exposes [Role.Checkbox], [ToggleableState], optional [stateDescription], and a localized
 * [selectionClickLabel], while rendering an optional visual [Checkbox] with
 * `onCheckedChange = null` for single-stop TalkBack navigation.
 *
 * When [isSelectionMode] is `true` and [selectionRole] is [Role.RadioButton] (intended to be placed
 * inside a `Modifier.selectableGroup()` container), the primary region uses [Modifier.selectable]
 * with [Role.RadioButton] and renders a decorative leading radio indicator
 * (`contentDescription = null`) when [showCheckbox] is `true`.
 */
@Suppress("LongParameterList")
@Composable
fun SelectableActionCard(
    isSelected: Boolean,
    isSelectionMode: Boolean,
    onToggleSelect: () -> Unit,
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    onPrimaryClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    primaryClickLabel: String? = null,
    selectionClickLabel: String? = null,
    longClickLabel: String? = null,
    stateDescription: String? = null,
    selectionRole: Role = Role.Checkbox,
    showCheckbox: Boolean = isSelectionMode,
    checkboxModifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
    containerColor: Color =
        if (isSelected) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
    border: BorderStroke =
        BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color =
                if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    LocalPrivateSmsExtendedColors.current.controlBorder
                },
        ),
    contentPadding: PaddingValues = PaddingValues(16.dp),
    sectionSpacing: Dp = 8.dp,
    contentVerticalSpacing: Dp = 8.dp,
    contentRowAlignment: Alignment.Vertical = Alignment.CenterVertically,
    trailingActions: (@Composable () -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val primaryModifier =
        Modifier
            .selectableActionItem(
                isSelected = isSelected,
                isSelectionMode = isSelectionMode,
                onToggleSelect = onToggleSelect,
                onPrimaryClick = onPrimaryClick,
                onLongClick = onLongClick,
                primaryClickLabel = primaryClickLabel,
                selectionClickLabel = selectionClickLabel,
                longClickLabel = longClickLabel,
                stateDescription = stateDescription,
                selectionRole = selectionRole,
            ).then(contentModifier)

    Surface(
        shape = shape,
        color = containerColor,
        border = border,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(sectionSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = contentRowAlignment,
            ) {
                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .then(primaryModifier),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = contentRowAlignment,
                ) {
                    if (showCheckbox) {
                        if (selectionRole == Role.RadioButton) {
                            Icon(
                                imageVector =
                                    if (isSelected) {
                                        Icons.Filled.RadioButtonChecked
                                    } else {
                                        Icons.Filled.RadioButtonUnchecked
                                    },
                                contentDescription = null,
                                tint =
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                modifier = checkboxModifier.size(22.dp),
                            )
                        } else {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = null,
                                modifier = checkboxModifier,
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(contentVerticalSpacing),
                        content = content,
                    )
                }
                trailingActions?.invoke()
            }
            actions?.invoke()
        }
    }
}

/**
 * Shared accessible selection-mode `combinedClickable` / `selectable` modifier satisfying WCAG 2.2
 * SC 4.1.2 (Techniques G10 and G135).
 *
 * When [isSelectionMode] is `true` and [selectionRole] is [Role.Checkbox] (default), exposes
 * [Role.Checkbox], [ToggleableState], optional [stateDescription], and a localized
 * [selectionClickLabel] (defaulting to select/deselect item strings) without setting conflicting
 * `SemanticsProperties.Selected`.
 *
 * When [isSelectionMode] is `true` and [selectionRole] is [Role.RadioButton], uses
 * [Modifier.selectable] with [Role.RadioButton] and optional [stateDescription].
 *
 * When [isSelectionMode] is `false`, exposes [Role.Button], [primaryClickLabel], and—when
 * [onLongClick] is non-null—a localized [longClickLabel], a matching [CustomAccessibilityAction],
 * and hardware context-menu key support (`Menu` / `Shift+F10`).
 */
@Suppress("LongParameterList")
@Composable
fun Modifier.selectableActionItem(
    isSelected: Boolean,
    isSelectionMode: Boolean,
    onToggleSelect: () -> Unit,
    onPrimaryClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    primaryClickLabel: String? = null,
    selectionClickLabel: String? = null,
    longClickLabel: String? = null,
    stateDescription: String? = null,
    selectionRole: Role = Role.Checkbox,
): Modifier {
    val resolvedSelectionClickLabel =
        selectionClickLabel
            ?: stringResource(
                if (isSelected) {
                    R.string.selectable_card_deselect_action
                } else {
                    R.string.selectable_card_select_action
                },
            )
    val resolvedLongClickLabel =
        longClickLabel ?: stringResource(R.string.selectable_card_enter_selection_action)
    return this.then(
        buildSelectableActionPrimaryModifier(
            isSelected = isSelected,
            isSelectionMode = isSelectionMode,
            onToggleSelect = onToggleSelect,
            onPrimaryClick = onPrimaryClick,
            onLongClick = onLongClick,
            primaryClickLabel = primaryClickLabel,
            selectionClickLabel = resolvedSelectionClickLabel,
            longClickLabel = resolvedLongClickLabel,
            stateDescription = stateDescription,
            selectionRole = selectionRole,
            contentModifier = Modifier,
        ),
    )
}

/**
 * Shared accessible long-click-only modifier satisfying WCAG 2.2 SC 2.1.1 (Keyboard, Level A,
 * Techniques G202 and G90), SC 2.4.7 (Focus Visible, Level AA, Technique G195), and SC 4.1.2
 * (Name, Role, Value, Level A, Techniques G135 and G10).
 *
 * Supports touch long-press, keyboard/switch focus with a high-contrast visible focus border and
 * platform focus indication, keyboard activation (`Spacebar`, `Enter`, `DirectionCenter`, `Menu`,
 * `Shift+F10`), [Role.Button] semantics, localized `onLongClick`, and matching
 * [CustomAccessibilityAction] without attaching a misleading no-op `onClick` handler (avoiding
 * WCAG Failure F54).
 */
@Composable
fun Modifier.longClickOnlyAction(
    onLongClick: () -> Unit,
    longClickLabel: String,
    shape: Shape = MaterialTheme.shapes.small,
    focusBorderColor: Color = MaterialTheme.colorScheme.primary,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
): Modifier =
    this.then(
        SelectableCardModifiers.longClickOnly(
            onLongClick = onLongClick,
            longClickLabel = longClickLabel,
            shape = shape,
            focusBorderColor = focusBorderColor,
            interactionSource = interactionSource,
            contentModifier = Modifier,
        ),
    )

@Suppress("LongParameterList")
@Composable
private fun buildSelectableActionPrimaryModifier(
    isSelected: Boolean,
    isSelectionMode: Boolean,
    onToggleSelect: () -> Unit,
    onPrimaryClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    primaryClickLabel: String?,
    selectionClickLabel: String,
    longClickLabel: String,
    stateDescription: String?,
    selectionRole: Role,
    contentModifier: Modifier,
): Modifier =
    when {
        isSelectionMode && selectionRole == Role.RadioButton -> {
            Modifier
                .selectable(
                    selected = isSelected,
                    role = Role.RadioButton,
                    onClick = onToggleSelect,
                ).let { base ->
                    if (!stateDescription.isNullOrBlank()) {
                        base.semantics { this.stateDescription = stateDescription }
                    } else {
                        base
                    }
                }.then(contentModifier)
        }

        isSelectionMode -> {
            Modifier
                .combinedClickable(
                    role = Role.Checkbox,
                    onClickLabel = selectionClickLabel,
                    onLongClickLabel = onLongClick?.let { longClickLabel },
                    onClick = onToggleSelect,
                    onLongClick = onLongClick,
                ).semantics {
                    toggleableState = ToggleableState(isSelected)
                    if (!stateDescription.isNullOrBlank()) {
                        this.stateDescription = stateDescription
                    }
                }.then(contentModifier)
        }

        onPrimaryClick != null ->
            SelectableCardModifiers.primaryWithOptionalLongClick(
                onPrimaryClick = onPrimaryClick,
                onLongClick = onLongClick,
                primaryClickLabel = primaryClickLabel,
                longClickLabel = longClickLabel,
                contentModifier = contentModifier,
            )

        onLongClick != null ->
            SelectableCardModifiers.longClickOnly(
                onLongClick = onLongClick,
                longClickLabel = longClickLabel,
                contentModifier = contentModifier,
            )

        else -> contentModifier
    }

private object SelectableCardModifiers {
    fun primaryWithOptionalLongClick(
        onPrimaryClick: () -> Unit,
        onLongClick: (() -> Unit)?,
        primaryClickLabel: String?,
        longClickLabel: String,
        contentModifier: Modifier,
    ): Modifier {
        val baseModifier =
            if (onLongClick != null) {
                Modifier.onKeyEvent { event ->
                    if (isContextMenuKey(event)) {
                        onLongClick()
                        true
                    } else {
                        false
                    }
                }
            } else {
                Modifier
            }
        return baseModifier
            .combinedClickable(
                role = Role.Button,
                onClickLabel = primaryClickLabel,
                onLongClickLabel = onLongClick?.let { longClickLabel },
                onClick = onPrimaryClick,
                onLongClick = onLongClick,
            ).let { clickableModifier ->
                if (onLongClick != null) {
                    clickableModifier.semantics {
                        customActions =
                            listOf(
                                CustomAccessibilityAction(label = longClickLabel) {
                                    onLongClick()
                                    true
                                },
                            )
                    }
                } else {
                    clickableModifier
                }
            }.then(contentModifier)
    }

    @Composable
    fun longClickOnly(
        onLongClick: () -> Unit,
        longClickLabel: String,
        shape: Shape = MaterialTheme.shapes.small,
        focusBorderColor: Color = MaterialTheme.colorScheme.primary,
        interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
        contentModifier: Modifier = Modifier,
    ): Modifier {
        val isFocused by interactionSource.collectIsFocusedAsState()
        val indication: Indication? = LocalIndication.current
        return Modifier
            .onKeyEvent { event ->
                if (isLongClickOnlyActivationKey(event)) {
                    onLongClick()
                    true
                } else {
                    false
                }
            }.let { base ->
                if (isFocused) {
                    base.border(
                        width = 2.dp,
                        color = focusBorderColor,
                        shape = shape,
                    )
                } else {
                    base
                }
            }.indication(
                interactionSource = interactionSource,
                indication = indication,
            ).focusable(interactionSource = interactionSource)
            .pointerInput(onLongClick) {
                detectTapGestures(onLongPress = { onLongClick() })
            }.semantics(mergeDescendants = true) {
                role = Role.Button
                onLongClick(label = longClickLabel) {
                    onLongClick()
                    true
                }
                customActions =
                    listOf(
                        CustomAccessibilityAction(label = longClickLabel) {
                            onLongClick()
                            true
                        },
                    )
            }.then(contentModifier)
    }

    fun isContextMenuKey(event: KeyEvent): Boolean =
        event.type == KeyEventType.KeyUp &&
            (event.key == Key.Menu || (event.isShiftPressed && event.key == Key.F10))

    fun isLongClickOnlyActivationKey(event: KeyEvent): Boolean =
        event.type == KeyEventType.KeyUp &&
            (
                event.key == Key.Spacebar ||
                    event.key == Key.Enter ||
                    event.key == Key.DirectionCenter ||
                    isContextMenuKey(event)
            )
}

/**
 * Layout mode for [PrivateSmsSingleSelectChipGroup].
 */
enum class SingleSelectChipLayout {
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
    contentPadding: PaddingValues = PaddingValues(0.dp),
    leadingAccessory: (@Composable () -> Unit)? = null,
    trailingAccessory: (@Composable () -> Unit)? = null,
    content: @Composable SingleSelectChipGroupScope.() -> Unit,
) {
    when (layout) {
        SingleSelectChipLayout.FlowWrap -> {
            Column(
                modifier =
                    modifier
                        .fillMaxWidth()
                        .padding(contentPadding),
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
 * Lazy-row overload of [PrivateSmsSingleSelectChipGroup] for horizontally scrolling option lists
 * backed by [LazyRow] with [Modifier.selectableGroup] and [SingleSelectChipGroupScope.RadioChip]
 * items.
 */
@Suppress("LongParameterList")
@Composable
fun <T> PrivateSmsSingleSelectChipGroup(
    items: List<T>,
    modifier: Modifier = Modifier,
    key: ((item: T) -> Any)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalSpacing: Dp = 8.dp,
    itemContent: @Composable SingleSelectChipGroupScope.(item: T) -> Unit,
) {
    LazyRow(
        modifier = modifier.selectableGroup(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(items = items, key = key) { item ->
            DefaultSingleSelectChipGroupScope.itemContent(item)
        }
    }
}

/**
 * Shared accessible single-select dropdown chip primitive satisfying WCAG 2.2 SC 1.3.1
 * (Techniques G115, ARIA17) and SC 4.1.2 (Techniques G135, G10).
 *
 * Renders a [PrivateSmsFilterChip] trigger with [Role.Button], `heightIn(min = 48.dp)`,
 * label-first [Modifier.accessibleLabelWithContext], and [Modifier.disclosureState]. Inside the
 * anchored [DropdownMenu], wraps strictly the mutually exclusive [Role.RadioButton]
 * [DropdownMenuItem] entries in `Column(modifier = Modifier.selectableGroup())` while rendering
 * any optional [trailingMenuContent] outside the `selectableGroup()` subtree so companion actions
 * are never announced as radio options.
 */
@Suppress("LongParameterList")
@Composable
fun <T> PrivateSmsSingleSelectDropdownChip(
    selected: Boolean,
    label: String,
    options: List<T>,
    selectedOption: T,
    optionLabel: @Composable (T) -> String,
    onSelectOption: (T) -> Unit,
    modifier: Modifier = Modifier,
    chipModifier: Modifier = Modifier,
    menuModifier: Modifier = Modifier,
    supplementalContext: String? = null,
    optionModifier: (T) -> Modifier = { Modifier },
    trailingMenuContent: (@Composable ColumnScope.(dismissMenu: () -> Unit) -> Unit)? = null,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val dismissMenu: () -> Unit = { menuExpanded = false }

    Box(modifier = modifier) {
        PrivateSmsFilterChip(
            selected = selected,
            onClick = { menuExpanded = true },
            role = Role.Button,
            label = { Text(label) },
            trailingIcon = {
                Icon(
                    imageVector = Icons.Outlined.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                )
            },
            modifier =
                chipModifier
                    .heightIn(min = 48.dp)
                    .accessibleLabelWithContext(
                        visibleLabel = label,
                        supplementalContext = supplementalContext,
                    ).disclosureState(menuExpanded),
        )
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = dismissMenu,
            modifier = menuModifier,
        ) {
            Column(modifier = Modifier.selectableGroup()) {
                options.forEach { option ->
                    val isSelected = option == selectedOption
                    DropdownMenuItem(
                        text = { Text(optionLabel(option)) },
                        leadingIcon =
                            if (isSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                                    )
                                }
                            } else {
                                null
                            },
                        onClick = {
                            dismissMenu()
                            onSelectOption(option)
                        },
                        modifier =
                            optionModifier(option)
                                .heightIn(min = 48.dp)
                                .semantics {
                                    role = Role.RadioButton
                                    this.selected = isSelected
                                },
                    )
                }
            }
            trailingMenuContent?.invoke(this, dismissMenu)
        }
    }
}

/**
 * Receiver scope for [PrivateSmsSingleSelectFlowGroup] providing [Modifier.selectableRadioOption]
 * and [selectableRadioOptionBorder] so custom single-select cards or tiles inside a
 * `Modifier.selectableGroup()` container consistently expose [Role.RadioButton], selection state
 * (WCAG 2.2 SC 1.3.1 & SC 4.1.2), and >= 3.0:1 boundary contrast (WCAG 2.2 SC 1.4.11).
 */
interface SingleSelectFlowGroupScope {
    fun Modifier.selectableRadioOption(
        selected: Boolean,
        onClick: () -> Unit,
        enabled: Boolean = true,
        contentDescription: String? = null,
    ): Modifier

    @Composable
    fun selectableRadioOptionBorder(
        selected: Boolean,
        selectedWidth: Dp = 1.5.dp,
        unselectedWidth: Dp = 1.dp,
    ): BorderStroke =
        if (selected) {
            PrivateSmsInteractiveSurfaceDefaults.prominentBorder(width = selectedWidth)
        } else {
            PrivateSmsInteractiveSurfaceDefaults.border(width = unselectedWidth)
        }
}

private object DefaultSingleSelectFlowGroupScope : SingleSelectFlowGroupScope {
    override fun Modifier.selectableRadioOption(
        selected: Boolean,
        onClick: () -> Unit,
        enabled: Boolean,
        contentDescription: String?,
    ): Modifier =
        this
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            ).let { base ->
                if (contentDescription != null) {
                    base.semantics(mergeDescendants = true) {
                        this.contentDescription = contentDescription
                    }
                } else {
                    base
                }
            }
}

/**
 * Shared accessible single-select [FlowRow] container satisfying WCAG 2.2 SC 1.3.1 and SC 4.1.2.
 *
 * Applies [Modifier.selectableGroup] to the [FlowRow] and provides [SingleSelectFlowGroupScope]
 * so every child option uses [Modifier.selectable] with [Role.RadioButton].
 */
@Composable
fun PrivateSmsSingleSelectFlowGroup(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    itemVerticalAlignment: Alignment.Vertical = Alignment.Top,
    content: @Composable SingleSelectFlowGroupScope.() -> Unit,
) {
    FlowRow(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        itemVerticalAlignment = itemVerticalAlignment,
    ) {
        DefaultSingleSelectFlowGroupScope.content()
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

/**
 * Shared clickable navigation card for hub categories and sub-screen drill-down tiles
 * satisfying WCAG 2.2 SC 4.1.2 and SC 1.3.1.
 *
 * Renders a single [Role.Button] clickable [Surface] with [onClickLabel], an optional decorative
 * [leadingIcon], plain non-heading [title] and [summary] [Text] nodes, and a decorative trailing
 * chevron so clickable cards never merge conflicting `heading()` semantics.
 */
@Suppress("LongParameterList")
@Composable
fun PrivateSmsNavigationCard(
    title: String,
    summary: String,
    onClickLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    titleModifier: Modifier = Modifier,
    titleStyle: TextStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    shape: Shape = MaterialTheme.shapes.large,
    minHeight: Dp = 60.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
    contentDescription: String? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .then(
                    if (contentDescription != null) {
                        Modifier.semantics { this.contentDescription = contentDescription }
                    } else {
                        Modifier
                    },
                ).clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClickLabel = onClickLabel,
                    onClick = onClick,
                ),
        shape = shape,
        color = PrivateSmsInteractiveSurfaceDefaults.containerColor(),
        border = PrivateSmsInteractiveSurfaceDefaults.border(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = minHeight)
                    .padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    modifier = titleModifier,
                    style = titleStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (trailingContent != null) {
                trailingContent()
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
