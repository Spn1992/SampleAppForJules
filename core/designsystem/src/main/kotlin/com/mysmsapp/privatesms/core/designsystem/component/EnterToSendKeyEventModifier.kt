package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/**
 * Intercepts unmodified hardware Enter (`Key.Enter` and `Key.NumPadEnter`) key events when
 * [enabled] is `true`, invoking [onSendClick] on [KeyEventType.KeyUp] when [canSend] is `true`.
 *
 * Returns `this` unchanged when [enabled] is `false`. Modified Enter combinations (Shift, Ctrl,
 * Alt, or Meta) pass through unconsumed so multiline input shortcuts continue to work.
 */
fun Modifier.enterToSendKeyEvent(
    enabled: Boolean,
    canSend: Boolean,
    onSendClick: () -> Unit,
): Modifier =
    if (!enabled) {
        this
    } else {
        onPreviewKeyEvent { event ->
            val isEnterKey = event.key == Key.Enter || event.key == Key.NumPadEnter
            val hasModifier =
                event.isShiftPressed || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed
            if (!isEnterKey || hasModifier) {
                false
            } else {
                if (event.type == KeyEventType.KeyUp && canSend) {
                    onSendClick()
                }
                true
            }
        }
    }
