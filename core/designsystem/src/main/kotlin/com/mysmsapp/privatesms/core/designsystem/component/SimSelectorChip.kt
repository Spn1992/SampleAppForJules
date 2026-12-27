package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R

/**
 * Shared dual-SIM selector chip backed by Material 3 [AssistChip] with guaranteed
 * `48.dp` minimum interactive touch bounds, [androidx.compose.ui.semantics.Role.Button],
 * an explicit [onClickLabel], and a decorative SIM icon (`contentDescription = null`).
 */
@Composable
fun SimSelectorChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onClickLabel: String = stringResource(R.string.sim_selector_switch_sim),
    enabled: Boolean = true,
    borderColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    labelStyle: TextStyle = MaterialTheme.typography.labelMedium,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    iconTintColor: Color = contentColor,
) {
    val shouldWrap = shouldWrapChipLabel()
    AssistChip(
        onClick = onClick,
        enabled = enabled,
        label = {
            AdaptiveChipLabel(
                text = label,
                style = labelStyle,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Outlined.SimCard,
                contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        shape = if (shouldWrap) RoundedCornerShape(16.dp) else CircleShape,
        colors =
            AssistChipDefaults.assistChipColors(
                containerColor = containerColor,
                labelColor = contentColor,
                leadingIconContentColor = iconTintColor,
            ),
        border =
            AssistChipDefaults.assistChipBorder(
                enabled = enabled,
                borderColor = borderColor,
                borderWidth = 1.dp,
            ),
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .minimumInteractiveComponentSize()
                .semantics { onClick(label = onClickLabel, action = null) },
    )
}
