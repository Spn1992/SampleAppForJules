package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

val LIGHTBOX_ZOOM_IN_KEYS: Set<Key> = setOf(Key.Plus, Key.Equals, Key.NumPadAdd)
val LIGHTBOX_ZOOM_OUT_KEYS: Set<Key> = setOf(Key.Minus, Key.NumPadSubtract)
val LIGHTBOX_RESET_ZOOM_KEYS: Set<Key> = setOf(Key.Zero, Key.NumPad0)

/**
 * Returns `true` when [event] includes at least one non-printable modifier (`Ctrl`, `Alt`, or
 * `Meta`). Shift alone is intentionally excluded because it produces printable characters and
 * does not satisfy WCAG 2.2 SC 2.1.4 (Character Key Shortcuts).
 */
fun hasNonPrintableZoomModifier(event: KeyEvent): Boolean = event.isCtrlPressed || event.isAltPressed || event.isMetaPressed

/**
 * Handles modifier-gated character zoom shortcuts (`+`, `=`, NumPad `+`, `-`, NumPad `-`, `0`,
 * NumPad `0`) for media lightboxes in compliance with WCAG 2.2 SC 2.1.4.
 *
 * Unmodified character keys and Shift-only combinations return `false` without invoking any zoom
 * callback.
 */
fun handleLightboxZoomShortcutKeyEvent(
    event: KeyEvent,
    isLoaded: Boolean,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onResetZoom: () -> Unit,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    if (!isLoaded) return false
    if (!hasNonPrintableZoomModifier(event)) return false
    return when (event.key) {
        in LIGHTBOX_ZOOM_IN_KEYS -> {
            onZoomIn()
            true
        }
        in LIGHTBOX_ZOOM_OUT_KEYS -> {
            onZoomOut()
            true
        }
        in LIGHTBOX_RESET_ZOOM_KEYS -> {
            onResetZoom()
            true
        }
        else -> false
    }
}

/**
 * Interactive zoom and pan controls managed by [LightboxZoomFocusController].
 */
enum class LightboxZoomControl {
    ZoomOut,
    ResetZoom,
    ZoomIn,
    PanLeft,
    PanUp,
    PanDown,
    PanRight,
}

/**
 * Holds [FocusRequester]s and focus-tracking callbacks for media lightbox zoom and pan toolbar
 * buttons so keyboard focus never strands when a focused control disables or unmounts at a zoom
 * boundary (WCAG 2.2 SC 2.4.3).
 */
class LightboxZoomFocusController(
    private val focusRequesters: Map<LightboxZoomControl, FocusRequester>,
    private val onControlFocusChanged: (LightboxZoomControl, Boolean) -> Unit,
) {
    val zoomOutFocusRequester: FocusRequester
        get() = focusRequesterFor(LightboxZoomControl.ZoomOut)

    val resetZoomFocusRequester: FocusRequester
        get() = focusRequesterFor(LightboxZoomControl.ResetZoom)

    val zoomInFocusRequester: FocusRequester
        get() = focusRequesterFor(LightboxZoomControl.ZoomIn)

    val panLeftFocusRequester: FocusRequester
        get() = focusRequesterFor(LightboxZoomControl.PanLeft)

    val panUpFocusRequester: FocusRequester
        get() = focusRequesterFor(LightboxZoomControl.PanUp)

    val panDownFocusRequester: FocusRequester
        get() = focusRequesterFor(LightboxZoomControl.PanDown)

    val panRightFocusRequester: FocusRequester
        get() = focusRequesterFor(LightboxZoomControl.PanRight)

    fun focusRequesterFor(control: LightboxZoomControl): FocusRequester = focusRequesters.getValue(control)

    fun onFocusChanged(
        control: LightboxZoomControl,
        isFocused: Boolean,
    ) {
        onControlFocusChanged(control, isFocused)
    }
}

/**
 * Remembers a [LightboxZoomFocusController] that deterministically transfers keyboard focus when
 * a focused zoom or pan toolbar button disables or unmounts:
 * - From [LightboxZoomControl.ZoomIn] -> [LightboxZoomControl.ZoomOut] when [canZoomIn] becomes
 *   `false` (or [closeButtonFocusRequester] if [isZoomed] is `false`).
 * - From [LightboxZoomControl.ZoomOut], [LightboxZoomControl.ResetZoom], or any pan control ->
 *   [LightboxZoomControl.ZoomIn] when [isZoomed] becomes `false` (or [closeButtonFocusRequester]
 *   if [canZoomIn] is `false`).
 */
@Composable
fun rememberLightboxZoomFocusController(
    isZoomed: Boolean,
    canZoomIn: Boolean,
    closeButtonFocusRequester: FocusRequester,
): LightboxZoomFocusController {
    val focusRequesters =
        remember {
            LightboxZoomControl.entries.associateWith { FocusRequester() }
        }
    var focusedControl by remember { mutableStateOf<LightboxZoomControl?>(null) }
    val latestIsZoomed by rememberUpdatedState(isZoomed)
    val latestCanZoomIn by rememberUpdatedState(canZoomIn)
    val latestCloseButtonFocusRequester by rememberUpdatedState(closeButtonFocusRequester)

    LaunchedEffect(canZoomIn) {
        if (!canZoomIn && focusedControl == LightboxZoomControl.ZoomIn) {
            focusedControl = null
            val target =
                if (latestIsZoomed) {
                    focusRequesters.getValue(LightboxZoomControl.ZoomOut)
                } else {
                    latestCloseButtonFocusRequester
                }
            runCatching { target.requestFocus() }
        }
    }

    LaunchedEffect(isZoomed) {
        val current = focusedControl
        if (!isZoomed && current != null && current != LightboxZoomControl.ZoomIn) {
            focusedControl = null
            val target =
                if (latestCanZoomIn) {
                    focusRequesters.getValue(LightboxZoomControl.ZoomIn)
                } else {
                    latestCloseButtonFocusRequester
                }
            runCatching { target.requestFocus() }
        }
    }

    return remember(focusRequesters) {
        LightboxZoomFocusController(
            focusRequesters = focusRequesters,
            onControlFocusChanged = { control, isFocused ->
                val isControlAvailable =
                    if (control == LightboxZoomControl.ZoomIn) {
                        latestCanZoomIn
                    } else {
                        latestIsZoomed
                    }
                if (isFocused) {
                    focusedControl = control
                } else if (isControlAvailable && focusedControl == control) {
                    focusedControl = null
                }
            },
        )
    }
}

private enum class LightboxNavButton {
    Previous,
    Next,
}

/**
 * Holds [FocusRequester]s and focus-tracking callbacks for photo lightbox Previous/Next paging
 * buttons so keyboard focus transitions cleanly when reaching the first or last photo
 * (WCAG 2.2 SC 2.4.3).
 */
class LightboxNavFocusController(
    val prevFocusRequester: FocusRequester,
    val nextFocusRequester: FocusRequester,
    val onPreviousFocusChanged: (Boolean) -> Unit,
    val onNextFocusChanged: (Boolean) -> Unit,
)

/**
 * Remembers a [LightboxNavFocusController] that transfers keyboard focus from a newly disabled
 * Previous or Next button to the opposite enabled nav button, or to [closeButtonFocusRequester]
 * if neither nav button is enabled.
 */
@Composable
fun rememberLightboxNavFocusController(
    canGoPrevious: Boolean,
    canGoNext: Boolean,
    closeButtonFocusRequester: FocusRequester,
): LightboxNavFocusController {
    val prevFocusRequester = remember { FocusRequester() }
    val nextFocusRequester = remember { FocusRequester() }
    var focusedNavButton by remember { mutableStateOf<LightboxNavButton?>(null) }
    val latestCanGoPrevious by rememberUpdatedState(canGoPrevious)
    val latestCanGoNext by rememberUpdatedState(canGoNext)
    val latestCloseButtonFocusRequester by rememberUpdatedState(closeButtonFocusRequester)

    LaunchedEffect(canGoPrevious) {
        if (!canGoPrevious && focusedNavButton == LightboxNavButton.Previous) {
            focusedNavButton = null
            val target = if (latestCanGoNext) nextFocusRequester else latestCloseButtonFocusRequester
            runCatching { target.requestFocus() }
        }
    }

    LaunchedEffect(canGoNext) {
        if (!canGoNext && focusedNavButton == LightboxNavButton.Next) {
            focusedNavButton = null
            val target = if (latestCanGoPrevious) prevFocusRequester else latestCloseButtonFocusRequester
            runCatching { target.requestFocus() }
        }
    }

    return remember(prevFocusRequester, nextFocusRequester) {
        LightboxNavFocusController(
            prevFocusRequester = prevFocusRequester,
            nextFocusRequester = nextFocusRequester,
            onPreviousFocusChanged = { focused ->
                if (focused) {
                    focusedNavButton = LightboxNavButton.Previous
                } else if (latestCanGoPrevious && focusedNavButton == LightboxNavButton.Previous) {
                    focusedNavButton = null
                }
            },
            onNextFocusChanged = { focused ->
                if (focused) {
                    focusedNavButton = LightboxNavButton.Next
                } else if (latestCanGoNext && focusedNavButton == LightboxNavButton.Next) {
                    focusedNavButton = null
                }
            },
        )
    }
}
