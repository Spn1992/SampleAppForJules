package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun formatQuarantineTimestamp(
    epochMillis: Long,
    locale: Locale = Locale.getDefault(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .format(DateTimeFormatter.ofPattern("MMM d · h:mm a", locale))

@Composable
internal fun ConfirmDeleteRuleDialog(
    rule: BlockRuleItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("blocking_confirm_delete_rule_dialog"),
        title = {
            Text(
                text = stringResource(R.string.blocking_confirm_delete_rule_title),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text =
                        stringResource(
                            R.string.blocking_confirm_delete_rule_body,
                            rule.pattern,
                            rule.type.displayLabel,
                        ),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.error,
                        contentColor = colors.onError,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_confirm_delete_rule_confirm"),
            ) {
                Text(stringResource(R.string.blocking_confirm_delete_rule_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_confirm_delete_rule_cancel"),
            ) {
                Text(stringResource(R.string.blocking_cancel))
            }
        },
    )
}

@Composable
internal fun ConfirmDeleteQuarantinedDialog(
    item: QuarantinedMessageItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val senderDisplay = item.senderAddress.ifBlank { stringResource(R.string.blocking_unknown_sender) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("blocking_confirm_delete_message_dialog"),
        title = {
            Text(
                text = stringResource(R.string.blocking_confirm_delete_message_title),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.blocking_confirm_delete_message_body, senderDisplay),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.error,
                        contentColor = colors.onError,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_confirm_delete_message_confirm"),
            ) {
                Text(stringResource(R.string.blocking_confirm_delete_message_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_confirm_delete_message_cancel"),
            ) {
                Text(stringResource(R.string.blocking_cancel))
            }
        },
    )
}
