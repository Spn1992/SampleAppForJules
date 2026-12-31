package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus

@Immutable
internal data class ReconciliationStatusVisual(
    val icon: ImageVector,
    val tint: Color,
)

internal fun reconciliationStatusIcon(status: TransactionReconciliationStatus): ImageVector =
    when (status) {
        TransactionReconciliationStatus.UNCLEARED -> Icons.Outlined.RadioButtonUnchecked
        TransactionReconciliationStatus.CLEARED -> Icons.Filled.CheckCircle
        TransactionReconciliationStatus.RECONCILED -> Icons.Outlined.Lock
    }

internal fun reconciliationStatusTint(
    status: TransactionReconciliationStatus,
    colorScheme: ColorScheme,
): Color =
    when (status) {
        TransactionReconciliationStatus.UNCLEARED -> colorScheme.onSurfaceVariant
        TransactionReconciliationStatus.CLEARED,
        TransactionReconciliationStatus.RECONCILED,
        -> colorScheme.primary
    }

@Composable
internal fun reconciliationStatusVisual(status: TransactionReconciliationStatus): ReconciliationStatusVisual =
    ReconciliationStatusVisual(
        icon = reconciliationStatusIcon(status),
        tint = reconciliationStatusTint(status = status, colorScheme = MaterialTheme.colorScheme),
    )

internal fun Modifier.reconciliationToggleable(
    status: TransactionReconciliationStatus,
    onToggle: (() -> Unit)?,
): Modifier {
    if (status == TransactionReconciliationStatus.RECONCILED || onToggle == null) {
        return this
    }
    return toggleable(
        value = status == TransactionReconciliationStatus.CLEARED,
        role = Role.Checkbox,
        onValueChange = { onToggle() },
    )
}
