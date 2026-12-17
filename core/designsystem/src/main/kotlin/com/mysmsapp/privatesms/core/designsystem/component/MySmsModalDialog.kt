package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

/**
 * Shared accessible modal dialog wrapper for MySMSApp.
 *
 * Captures initial keyboard/accessibility focus via a [FocusRequester] on entry, handles
 * [Key.Escape] and [Key.Back] when [allowDismiss] is `true` (WCAG 2.2 SC 2.1.2 / G21),
 * blocks Back, Escape, and outside-tap dismissal when [allowDismiss] is `false`, and
 * propagates [securePolicy] onto the modal dialog window.
 */
@Composable
fun MySmsModalDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    allowDismiss: Boolean = true,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    fullScreen: Boolean = false,
    testTag: String? = null,
    shape: Shape = if (fullScreen) RectangleShape else RoundedCornerShape(24.dp),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable () -> Unit,
) {
    val dialogFocusRequester = remember { FocusRequester() }

    Dialog(
        onDismissRequest = {
            if (allowDismiss) {
                onDismissRequest()
            }
        },
        properties =
            DialogProperties(
                dismissOnBackPress = allowDismiss,
                dismissOnClickOutside = allowDismiss,
                securePolicy = securePolicy,
                usePlatformDefaultWidth = !fullScreen,
            ),
    ) {
        val baseModifier =
            if (fullScreen) {
                modifier.fillMaxSize()
            } else {
                modifier
            }
        val dialogModifier =
            baseModifier
                .focusRequester(dialogFocusRequester)
                .focusable()
                .onPreviewKeyEvent { keyEvent ->
                    val isDismissKey = keyEvent.key == Key.Escape || keyEvent.key == Key.Back
                    if (!isDismissKey) {
                        false
                    } else if (allowDismiss) {
                        if (keyEvent.type == KeyEventType.KeyUp) {
                            onDismissRequest()
                            true
                        } else {
                            false
                        }
                    } else {
                        true
                    }
                }.let { current ->
                    if (testTag != null) current.testTag(testTag) else current
                }

        LaunchedEffect(Unit) {
            runCatching { dialogFocusRequester.requestFocus() }
        }

        Surface(
            modifier = dialogModifier,
            shape = shape,
            color = containerColor,
            contentColor = contentColor,
            content = content,
        )
    }
}
