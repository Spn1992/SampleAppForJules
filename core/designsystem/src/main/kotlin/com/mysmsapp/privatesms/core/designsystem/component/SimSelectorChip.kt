package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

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
    borderColor: Color = LocalPrivateSmsExtendedColors.current.controlBorder,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    labelStyle: TextStyle = MaterialTheme.typography.labelMedium,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    iconTintColor: Color = contentColor,
) {
    AssistChip(
        onClick = onClick,
        enabled = enabled,
        label = {
            Text(
                text = label,
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Outlined.SimCard,
                contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        shape = CircleShape,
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
                .minimumInteractiveComponentSize()
                .semantics { onClick(label = onClickLabel, action = null) },
    )
}
