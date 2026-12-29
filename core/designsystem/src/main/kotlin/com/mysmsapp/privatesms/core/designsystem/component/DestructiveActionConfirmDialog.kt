package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.designsystem.R

object DestructiveActionDialogTestTags {
    const val DIALOG = "destructive_action_confirm_dialog"
    const val CONFIRM_BUTTON = "destructive_action_confirm_button"
    const val DISMISS_BUTTON = "destructive_action_dismiss_button"
}

/**
 * Shared Material 3 confirmation dialog for irreversible or destructive actions
 * (e.g., permanently purging the Recycle Bin or cancelling a scheduled SMS).
 *
 * Enforces >= 48dp touch targets, scrollable body, heading title, and explicit TalkBack
 * descriptions per `docs/UI_SPEC.md`.
 */
@Composable
fun DestructiveActionConfirmDialog(
    title: String,
    impactSummary: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    cancelLabel: String = stringResource(R.string.destructive_dialog_cancel_default),
    dialogTestTag: String = DestructiveActionDialogTestTags.DIALOG,
    confirmTestTag: String = DestructiveActionDialogTestTags.CONFIRM_BUTTON,
    dismissTestTag: String = DestructiveActionDialogTestTags.DISMISS_BUTTON,
    extraContent: (@Composable () -> Unit)? = null,
    impactSummaryContentDescription: String? = null,
    confirmEnabled: Boolean = true,
    properties: DialogProperties = DialogProperties(),
) {
    val summaryModifier =
        if (impactSummaryContentDescription != null) {
            Modifier.semantics { contentDescription = impactSummaryContentDescription }
        } else {
            Modifier
        }
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = title,
        modifier = modifier.testTag(dialogTestTag),
        properties = properties,
        icon = {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(28.dp),
            )
        },
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        text = {
            if (extraContent == null) {
                Text(
                    text = impactSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = summaryModifier,
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = impactSummary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = summaryModifier,
                    )
                    extraContent()
                }
            }
        },
        confirmButton = {
            val confirmCd = stringResource(R.string.destructive_dialog_confirm_cd_format, confirmLabel, title)
            Button(
                onClick = onConfirm,
                enabled = confirmEnabled,
                shape = MaterialTheme.shapes.medium,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(confirmTestTag)
                        .semantics {
                            contentDescription = confirmCd
                        },
            ) {
                Text(
                    text = confirmLabel,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shape = MaterialTheme.shapes.medium,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(dismissTestTag)
                        .semantics {
                            contentDescription = cancelLabel
                        },
            ) {
                Text(
                    text = cancelLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}
