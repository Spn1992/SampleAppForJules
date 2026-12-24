package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Shared accessible Material 3 dialog for choosing one phone number from a multi-number contact.
 *
 * Built on [PrivateSmsAlertDialog] and [PrivateSmsInteractiveRowSurface] to preserve the `1.dp`
 * `controlBorder` boundary (WCAG 2.2 SC 1.4.11), `56.dp` minimum row height, `Role.Button`
 * semantics, and scrollable body across feature modules without coupling `:core:designsystem` to
 * `:core:telephony`.
 *
 * Each option row is tagged `"${optionTestTagPrefix}_$index"`.
 */
@Composable
fun <T> MultiNumberContactPickerDialog(
    items: List<T>,
    contactDisplayName: String,
    fallbackTitle: String,
    cancelLabel: String,
    primaryText: (T) -> String,
    secondaryText: (T) -> String?,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    dialogTestTag: String,
    optionTestTagPrefix: String,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(dialogTestTag),
        title = contactDisplayName.ifBlank { fallbackTitle },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items.forEachIndexed { index, item ->
                    PrivateSmsInteractiveRowSurface(
                        onClick = { onSelect(item) },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { role = Role.Button }
                                .testTag("${optionTestTagPrefix}_$index"),
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = primaryText(item),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            secondaryText(item)?.takeIf { it.isNotBlank() }?.let { typeLabel ->
                                Text(
                                    text = typeLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(cancelLabel)
            }
        },
    )
}
