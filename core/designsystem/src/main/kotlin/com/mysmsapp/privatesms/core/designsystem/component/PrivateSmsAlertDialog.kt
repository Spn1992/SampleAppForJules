package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * Shared accessible Material 3 [AlertDialog] wrapper that:
 * - Unconditionally marks its [title] with `Modifier.semantics { heading() }` (WCAG 2.2 SC 1.3.1).
 * - Wraps body content in `Modifier.verticalScroll(rememberScrollState())` when [scrollableBody]
 *   is `true` so multi-sentence dialogs remain reachable at 200% font scale and in landscape
 *   viewports (WCAG 2.2 SC 1.4.4 & SC 1.4.10).
 * - Enforces `heightIn(min = 48.dp)` on action slots and wraps multiple actions cleanly with
 *   [FlowRow] when [neutralButton] is provided.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrivateSmsAlertDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    neutralButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    scrollableBody: Boolean = true,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    properties: DialogProperties = DialogProperties(),
    text: (@Composable () -> Unit)? = null,
) {
    val hasMultipleActions = neutralButton != null
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        icon = icon,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = titleContentColor,
                modifier = Modifier.semantics { heading() },
            )
        },
        text =
            text?.let { body ->
                {
                    val bodyModifier =
                        if (scrollableBody) {
                            Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                        } else {
                            Modifier.fillMaxWidth()
                        }
                    Column(modifier = bodyModifier) {
                        body()
                    }
                }
            },
        confirmButton = {
            if (hasMultipleActions) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (dismissButton != null) {
                        Box(
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentAlignment = Alignment.Center,
                            propagateMinConstraints = true,
                        ) {
                            dismissButton()
                        }
                    }
                    Box(
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentAlignment = Alignment.Center,
                        propagateMinConstraints = true,
                    ) {
                        neutralButton()
                    }
                    Box(
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentAlignment = Alignment.Center,
                        propagateMinConstraints = true,
                    ) {
                        confirmButton()
                    }
                }
            } else {
                Box(
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentAlignment = Alignment.Center,
                    propagateMinConstraints = true,
                ) {
                    confirmButton()
                }
            }
        },
        dismissButton =
            if (!hasMultipleActions && dismissButton != null) {
                {
                    Box(
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentAlignment = Alignment.Center,
                        propagateMinConstraints = true,
                    ) {
                        dismissButton()
                    }
                }
            } else {
                null
            },
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        properties = properties,
    )
}
