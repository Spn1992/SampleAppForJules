package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val MIN_ZOOM_SCALE = 1f
internal const val DOUBLE_TAP_ZOOM_SCALE = 2.5f
internal const val MAX_ZOOM_SCALE = 5f
internal const val ZOOM_STEP = 0.5f

internal fun stepZoomScale(
    currentScale: Float,
    delta: Float,
): Float = (currentScale + delta).coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)

internal fun clampZoomOffset(
    offset: Offset,
    scale: Float,
    viewportSize: IntSize,
): Offset {
    if (scale <= MIN_ZOOM_SCALE) return Offset.Zero
    if (viewportSize.width <= 0 || viewportSize.height <= 0) return offset
    val maxX = (viewportSize.width * (scale - 1f)) / 2f
    val maxY = (viewportSize.height * (scale - 1f)) / 2f
    return Offset(
        x = offset.x.coerceIn(-maxX, maxX),
        y = offset.y.coerceIn(-maxY, maxY),
    )
}

internal fun applyZoomScale(
    nextScale: Float,
    currentOffset: Offset,
    viewportSize: IntSize,
): Pair<Float, Offset> {
    val clampedScale = nextScale.coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)
    val nextOffset =
        if (clampedScale <= MIN_ZOOM_SCALE) {
            Offset.Zero
        } else {
            clampZoomOffset(currentOffset, clampedScale, viewportSize)
        }
    return clampedScale to nextOffset
}

internal fun panZoomOffset(
    currentOffset: Offset,
    deltaX: Float,
    deltaY: Float,
    scale: Float,
    viewportSize: IntSize,
): Offset {
    if (scale <= MIN_ZOOM_SCALE) return Offset.Zero
    return clampZoomOffset(
        offset = Offset(currentOffset.x + deltaX, currentOffset.y + deltaY),
        scale = scale,
        viewportSize = viewportSize,
    )
}

internal fun formatZoomPercentage(scale: Float): String = "${(scale * 100f).roundToInt()}%"

internal suspend fun PointerInputScope.detectZoomAwareTransformGestures(
    isZoomedProvider: () -> Boolean,
    onGesture: (pan: Offset, zoom: Float) -> Unit,
) {
    awaitEachGesture {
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
                val isMultiTouch = event.changes.count { it.pressed } > 1
                val shouldHandle = isZoomedProvider() || isMultiTouch || zoomChange != 1f

                if (!pastTouchSlop) {
                    zoom *= zoomChange
                    pan += panChange
                    val centroidSize = event.calculateCentroidSize(useCurrent = false)
                    pastTouchSlop =
                        hasPassedTransformTouchSlop(
                            zoom = zoom,
                            centroidSize = centroidSize,
                            pan = pan,
                            touchSlop = touchSlop,
                            allowPanSlop = shouldHandle,
                        )
                }

                if (pastTouchSlop && shouldHandle) {
                    if (zoomChange != 1f || panChange != Offset.Zero) {
                        onGesture(panChange, zoomChange)
                    }
                    event.changes.forEach { change ->
                        if (change.positionChanged()) {
                            change.consume()
                        }
                    }
                }
            }
        } while (!canceled && event.changes.any { it.pressed })
    }
}

private fun hasPassedTransformTouchSlop(
    zoom: Float,
    centroidSize: Float,
    pan: Offset,
    touchSlop: Float,
    allowPanSlop: Boolean,
): Boolean {
    val zoomMotion = abs(1f - zoom) * centroidSize
    if (zoomMotion > touchSlop) return true
    return allowPanSlop && pan.getDistance() > touchSlop
}
