package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader

@Suppress("LongParameterList")
@Composable
internal fun InboxConfirmationDialog(
    title: String,
    body: String,
    confirmLabel: String,
    cancelLabel: String,
    dialogTestTag: String,
    cancelTestTag: String,
    confirmTestTag: String,
    isDestructive: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    MySmsModalDialog(
        onDismissRequest = onDismiss,
        testTag = dialogTestTag,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(cancelTestTag),
                ) {
                    Text(text = cancelLabel)
                }
                Button(
                    onClick = onConfirm,
                    colors =
                        if (isDestructive) {
                            ButtonDefaults.buttonColors(
                                containerColor = colors.error,
                                contentColor = colors.onError,
                            )
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(confirmTestTag),
                ) {
                    Text(text = confirmLabel)
                }
            }
        }
    }
}
