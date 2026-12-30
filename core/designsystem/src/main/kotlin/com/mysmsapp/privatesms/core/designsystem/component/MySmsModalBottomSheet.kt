package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.theme.topOnly

/**
 * Shared accessible Material 3 modal bottom sheet wrapper for MySMSApp.
 *
 * Renders content inside a platform modal dialog window so TalkBack and hardware keyboard
 * focus stay trapped inside the open sheet instead of leaking into obscured background
 * controls (WCAG 2.2 SC 2.4.3 / Failure F85 / Technique G59).
 *
 * System Back and hardware Escape always invoke [onDismissRequest] so users are never
 * trapped in a modal sheet (WCAG 2.2 SC 2.1.2 / Technique G21). Setting
 * [allowScrimDismiss] to `false` prevents accidental scrim-tap or drag-to-dismiss gestures
 * on high-stakes consent sheets while keeping explicit Back/Escape cancellation active.
 * Callers with conditional dismissal guards (such as unsaved-changes prompts) can pass
 * [confirmDismiss] to intercept swipe-down or scrim dismissal dynamically.
 *
 * Setting [includeImeInsets] to `true` unions [WindowInsets.ime] with the default bottom
 * sheet window insets so form controls remain visible above the soft keyboard.
 *
 * Defaults [scrollable] to `true` so non-lazy sheet content remains reachable via vertical scroll
 * at 200% font scale and in landscape viewports (WCAG 2.2 SC 1.4.4 & SC 1.4.10). Callers hosting
 * a `LazyColumn` or custom vertical scroll container MUST pass `scrollable = false` so they do
 * not receive infinite vertical constraints.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MySmsModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    allowScrimDismiss: Boolean = true,
    confirmDismiss: () -> Boolean = { allowScrimDismiss },
    includeImeInsets: Boolean = false,
    contentWindowInsets: (@Composable () -> WindowInsets)? = null,
    testTag: String? = null,
    shape: Shape = MaterialTheme.shapes.extraLarge.topOnly(),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    scrimColor: Color = Color.Unspecified,
    dragHandle: (@Composable () -> Unit)? = { DefaultModalBottomSheetDragHandle() },
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val latestConfirmDismiss by rememberUpdatedState(confirmDismiss)
    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { targetValue ->
                targetValue != SheetValue.Hidden || latestConfirmDismiss()
            },
        )
    val resolvedContentWindowInsets: @Composable () -> WindowInsets =
        contentWindowInsets ?: {
            if (includeImeInsets) {
                WindowInsets.ime.union(BottomSheetDefaults.windowInsets)
            } else {
                BottomSheetDefaults.windowInsets
            }
        }
    val resolvedScrimColor =
        if (scrimColor != Color.Unspecified) scrimColor else BottomSheetDefaults.ScrimColor
    val sheetFocusRequester = remember { FocusRequester() }
    val hostWindowInsets = resolvedContentWindowInsets()

    val sheetModifier =
        modifier
            .focusRequester(sheetFocusRequester)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if ((keyEvent.key == Key.Escape || keyEvent.key == Key.Back) &&
                    keyEvent.type == KeyEventType.KeyUp
                ) {
                    onDismissRequest()
                    true
                } else {
                    false
                }
            }.let { base ->
                if (testTag != null) base.testTag(testTag) else base
            }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = sheetModifier,
        sheetState = sheetState,
        shape = shape,
        containerColor = containerColor,
        contentColor = contentColor,
        scrimColor = resolvedScrimColor,
        dragHandle = dragHandle,
        contentWindowInsets = { hostWindowInsets.union(resolvedContentWindowInsets()) },
        properties =
            ModalBottomSheetProperties(
                securePolicy = securePolicy,
                shouldDismissOnBackPress = true,
            ),
    ) {
        LaunchedEffect(Unit) {
            runCatching { sheetFocusRequester.requestFocus() }
        }
        if (scrollable) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
            ) {
                content()
            }
        } else {
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DefaultModalBottomSheetDragHandle() {
    BottomSheetDefaults.DragHandle()
}
