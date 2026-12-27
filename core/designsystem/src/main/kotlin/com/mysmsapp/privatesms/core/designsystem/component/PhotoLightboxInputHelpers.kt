package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import kotlin.math.abs

private val PHOTO_LIGHTBOX_PAN_KEY_DELTAS: Map<Key, Pair<Float, Float>> =
    mapOf(
        Key.DirectionUp to (0f to 1f),
        Key.DirectionDown to (0f to -1f),
        Key.DirectionLeft to (1f to 0f),
        Key.DirectionRight to (-1f to 0f),
    )

/**
 * Detects pinch-zoom and pan gestures while leaving single-finger horizontal swipes unconsumed
 * when [isZoomed] returns `false` so parent horizontal pagers can swipe between photos cleanly.
 */
suspend fun detectZoomAwareTransformGestures(
    scope: PointerInputScope,
    isZoomed: () -> Boolean,
    onGesture: (pan: Offset, zoom: Float) -> Unit,
) {
    scope.awaitEachGesture {
        var zoom = 1f
        var pan = Offset.Zero
        var pastTouchSlop = false
        val touchSlop = viewConfiguration.touchSlop

        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            val canceled = event.changes.any { it.isConsumed }
            if (!canceled) {
                val zoomChange = event.calculateZoom()
                val panChange = event.calculatePan()
                val shouldHandle = shouldHandleTransformEvent(event, zoomChange, isZoomed())
                if (!pastTouchSlop && shouldHandle) {
                    zoom *= zoomChange
                    pan += panChange
                    val centroidSize = event.calculateCentroidSize(useCurrent = false)
                    val zoomMotion = abs(1f - zoom) * centroidSize
                    val panMotion = pan.getDistance()
                    if (zoomMotion > touchSlop || panMotion > touchSlop) {
                        pastTouchSlop = true
                    }
                }
                if (pastTouchSlop && shouldHandle) {
                    if (zoomChange != 1f || panChange != Offset.Zero) {
                        onGesture(panChange, zoomChange)
                    }
                    consumePointerPositionChanges(event)
                }
            }
        } while (!canceled && event.changes.any { it.pressed })
    }
}

private fun shouldHandleTransformEvent(
    event: PointerEvent,
    zoomChange: Float,
    isZoomed: Boolean,
): Boolean {
    val pressedCount = event.changes.count { it.pressed }
    return isZoomed || pressedCount > 1 || zoomChange != 1f
}

private fun consumePointerPositionChanges(event: PointerEvent) {
    event.changes.forEach { change ->
        if (change.positionChanged()) {
            change.consume()
        }
    }
}

/**
 * Shared keyboard handler for [PrivateSmsPhotoLightbox].
 *
 * - Ignores non-[KeyEventType.KeyDown] events (leaving Escape/Back dismissal to [MySmsModalDialog]).
 * - Supports unmodified [Key.PageUp] / [Key.PageDown] paging when adjacent pages exist.
 * - When [enableDirectionalArrowNavigation] is `true`, supports Left/Right paging when unzoomed
 *   and Up/Down/Left/Right panning when zoomed and loaded. When `false`, directional arrow keys
 *   remain unconsumed so Compose focus traversal never traps keyboard users.
 * - Delegates character zoom shortcuts (`+`, `=`, NumPad `+`, `-`, NumPad `-`, `0`, NumPad `0`) to
 *   [handleLightboxZoomShortcutKeyEvent] so unmodified and Shift-only character keys are rejected
 *   per WCAG 2.2 SC 2.1.4.
 */
@Suppress("LongParameterList")
fun handlePhotoLightboxKeyEvent(
    event: KeyEvent,
    isLoaded: Boolean,
    isZoomed: Boolean,
    canGoPrevious: Boolean = false,
    canGoNext: Boolean = false,
    enableDirectionalArrowNavigation: Boolean = false,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onResetZoom: () -> Unit,
    onPan: (dxSign: Float, dySign: Float) -> Unit = { _, _ -> },
    onPreviousPage: () -> Unit = {},
    onNextPage: () -> Unit = {},
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val key = event.key
    if (key == Key.PageUp && canGoPrevious) {
        onPreviousPage()
        return true
    }
    if (key == Key.PageDown && canGoNext) {
        onNextPage()
        return true
    }
    if (
        enableDirectionalArrowNavigation &&
        !isZoomed &&
        handleUnzoomedPagingKey(key, canGoPrevious, canGoNext, onPreviousPage, onNextPage)
    ) {
        return true
    }
    if (!isLoaded) return false
    if (
        handleLightboxZoomShortcutKeyEvent(
            event = event,
            isLoaded = isLoaded,
            onZoomIn = onZoomIn,
            onZoomOut = onZoomOut,
            onResetZoom = onResetZoom,
        )
    ) {
        return true
    }
    if (enableDirectionalArrowNavigation && isZoomed) {
        val panDelta = PHOTO_LIGHTBOX_PAN_KEY_DELTAS[key]
        if (panDelta != null) {
            onPan(panDelta.first, panDelta.second)
            return true
        }
    }
    return false
}

private fun handleUnzoomedPagingKey(
    key: Key,
    canGoPrevious: Boolean,
    canGoNext: Boolean,
    onPreviousPage: () -> Unit,
    onNextPage: () -> Unit,
): Boolean =
    when {
        key == Key.DirectionLeft && canGoPrevious -> {
            onPreviousPage()
            true
        }
        key == Key.DirectionRight && canGoNext -> {
            onNextPage()
            true
        }
        else -> false
    }
