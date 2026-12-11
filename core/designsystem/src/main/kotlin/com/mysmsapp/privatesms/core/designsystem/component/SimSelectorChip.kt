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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Shared dual-SIM selector chip backed by Material 3 [AssistChip] with guaranteed
 * `48.dp` minimum interactive touch bounds across conversation reply and compose flows.
 */
@Composable
fun SimSelectorChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = "Active SIM",
) {
    val colors = MaterialTheme.colorScheme
    AssistChip(
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Outlined.SimCard,
                contentDescription = contentDescription,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        shape = CircleShape,
        colors = AssistChipDefaults.assistChipColors(
            containerColor = colors.secondaryContainer,
            labelColor = colors.onSecondaryContainer,
            leadingIconContentColor = colors.onSecondaryContainer,
        ),
        border = AssistChipDefaults.assistChipBorder(
            enabled = true,
            borderColor = colors.primary.copy(alpha = 0.5f),
            borderWidth = 1.dp,
        ),
        modifier = modifier.minimumInteractiveComponentSize(),
    )
}
