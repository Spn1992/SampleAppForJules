package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Aspect-ratio presets supported by [StagedPhotoPreviewEditDialog].
 */
enum class PhotoCropAspectPreset(
    val ratio: Float?,
) {
    FREE(null),
    SQUARE_1_1(1f),
    FOUR_THREE_4_3(4f / 3f),
    SIXTEEN_NINE_16_9(16f / 9f),
}

/**
 * Corner handles for interactive rectangular crop adjustment.
 */
enum class CropHandle {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
}

/**
 * Normalized crop rectangle in `[0f, 1f]` relative to the rotated image dimensions.
 */
data class NormalizedCropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val width: Float
        get() = (right - left).coerceAtLeast(0f)

    val height: Float
        get() = (bottom - top).coerceAtLeast(0f)

    val isFull: Boolean
        get() =
            left <= FULL_EPSILON &&
                top <= FULL_EPSILON &&
                right >= 1f - FULL_EPSILON &&
                bottom >= 1f - FULL_EPSILON

    fun clamped(minSize: Float = MIN_CROP_FRACTION): NormalizedCropRect {
        val safeMin = minSize.coerceIn(0.02f, 0.5f)
        val clampedLeft = left.coerceIn(0f, 1f - safeMin)
        val clampedTop = top.coerceIn(0f, 1f - safeMin)
        val clampedRight = right.coerceIn(clampedLeft + safeMin, 1f)
        val clampedBottom = bottom.coerceIn(clampedTop + safeMin, 1f)
        return NormalizedCropRect(
            left = clampedLeft,
            top = clampedTop,
            right = clampedRight,
            bottom = clampedBottom,
        )
    }

    companion object {
        const val MIN_CROP_FRACTION = 0.1f
        private const val FULL_EPSILON = 0.001f

        val FULL = NormalizedCropRect(0f, 0f, 1f, 1f)
    }
}

/**
 * Pending offline edits for a staged MMS photo before saving.
 */
data class StagedPhotoTransform(
    val rotationDegrees: Int = 0,
    val cropRect: NormalizedCropRect = NormalizedCropRect.FULL,
) {
    val normalizedRotationDegrees: Int
        get() {
            val mod = ((rotationDegrees % 360) + 360) % 360
            return when {
                mod < 45 || mod >= 315 -> 0
                mod < 135 -> 90
                mod < 225 -> 180
                else -> 270
            }
        }

    val isIdentity: Boolean
        get() = normalizedRotationDegrees == 0 && cropRect.isFull

    fun rotatedClockwise90(): StagedPhotoTransform =
        copy(
            rotationDegrees = (normalizedRotationDegrees + 90) % 360,
            cropRect = NormalizedCropRect.FULL,
        )

    companion object {
        val IDENTITY = StagedPhotoTransform()
    }
}

/**
 * Computes the largest centered [NormalizedCropRect] inside `[0, 1] x [0, 1]` matching [preset]
 * for an image whose natural pixel aspect ratio (`width / height`) is [imageAspectRatio].
 */
fun fitCropRectToAspectPreset(
    preset: PhotoCropAspectPreset,
    imageAspectRatio: Float,
): NormalizedCropRect {
    val targetRatio = preset.ratio ?: return NormalizedCropRect.FULL
    val safeImageAspect = if (imageAspectRatio.isFinite() && imageAspectRatio > 0f) imageAspectRatio else 1f
    val normalizedRatio = targetRatio / safeImageAspect
    val (normWidth, normHeight) =
        if (normalizedRatio <= 1f) {
            normalizedRatio to 1f
        } else {
            1f to (1f / normalizedRatio)
        }
    val left = ((1f - normWidth) / 2f).coerceIn(0f, 1f)
    val top = ((1f - normHeight) / 2f).coerceIn(0f, 1f)
    return NormalizedCropRect(
        left = left,
        top = top,
        right = (left + normWidth).coerceIn(0f, 1f),
        bottom = (top + normHeight).coerceIn(0f, 1f),
    ).clamped()
}

/**
 * Translates [rect] by normalized deltas (`deltaX`, `deltaY`) while preserving its width and
 * height and clamping within `[0f, 1f]`.
 */
fun translateNormalizedCropRect(
    rect: NormalizedCropRect,
    deltaX: Float,
    deltaY: Float,
): NormalizedCropRect {
    val safe = rect.clamped()
    val w = safe.width
    val h = safe.height
    val nextLeft = (safe.left + deltaX).coerceIn(0f, (1f - w).coerceAtLeast(0f))
    val nextTop = (safe.top + deltaY).coerceIn(0f, (1f - h).coerceAtLeast(0f))
    return NormalizedCropRect(
        left = nextLeft,
        top = nextTop,
        right = (nextLeft + w).coerceAtMost(1f),
        bottom = (nextTop + h).coerceAtMost(1f),
    )
}

/**
 * Resizes [rect] by dragging [handle] by normalized deltas (`deltaX`, `deltaY`), clamping to
 * `[0f, 1f]` with at least [minSize] in each dimension and preserving [preset] when non-Free.
 */
@Suppress("LongParameterList")
fun resizeNormalizedCropRect(
    rect: NormalizedCropRect,
    handle: CropHandle,
    deltaX: Float,
    deltaY: Float,
    preset: PhotoCropAspectPreset,
    imageAspectRatio: Float,
    minSize: Float = NormalizedCropRect.MIN_CROP_FRACTION,
): NormalizedCropRect {
    val safe = rect.clamped(minSize)
    val safeMin = minSize.coerceIn(0.02f, 0.5f)
    val targetRatio = preset.ratio
    return if (targetRatio == null) {
        resizeFreeFormCropRect(safe, handle, deltaX, deltaY, safeMin)
    } else {
        resizeAspectLockedCropRect(safe, handle, deltaX, deltaY, targetRatio, imageAspectRatio, safeMin)
    }
}

private fun resizeFreeFormCropRect(
    safe: NormalizedCropRect,
    handle: CropHandle,
    deltaX: Float,
    deltaY: Float,
    safeMin: Float,
): NormalizedCropRect =
    when (handle) {
        CropHandle.TOP_LEFT ->
            NormalizedCropRect(
                left = (safe.left + deltaX).coerceIn(0f, safe.right - safeMin),
                top = (safe.top + deltaY).coerceIn(0f, safe.bottom - safeMin),
                right = safe.right,
                bottom = safe.bottom,
            )
        CropHandle.TOP_RIGHT ->
            NormalizedCropRect(
                left = safe.left,
                top = (safe.top + deltaY).coerceIn(0f, safe.bottom - safeMin),
                right = (safe.right + deltaX).coerceIn(safe.left + safeMin, 1f),
                bottom = safe.bottom,
            )
        CropHandle.BOTTOM_LEFT ->
            NormalizedCropRect(
                left = (safe.left + deltaX).coerceIn(0f, safe.right - safeMin),
                top = safe.top,
                right = safe.right,
                bottom = (safe.bottom + deltaY).coerceIn(safe.top + safeMin, 1f),
            )
        CropHandle.BOTTOM_RIGHT ->
            NormalizedCropRect(
                left = safe.left,
                top = safe.top,
                right = (safe.right + deltaX).coerceIn(safe.left + safeMin, 1f),
                bottom = (safe.bottom + deltaY).coerceIn(safe.top + safeMin, 1f),
            )
    }

@Suppress("LongParameterList")
private fun resizeAspectLockedCropRect(
    safe: NormalizedCropRect,
    handle: CropHandle,
    deltaX: Float,
    deltaY: Float,
    targetRatio: Float,
    imageAspectRatio: Float,
    safeMin: Float,
): NormalizedCropRect {
    val safeImageAspect = if (imageAspectRatio.isFinite() && imageAspectRatio > 0f) imageAspectRatio else 1f
    val normalizedRatio = targetRatio / safeImageAspect
    val isLeftHandle = handle == CropHandle.TOP_LEFT || handle == CropHandle.BOTTOM_LEFT
    val isTopHandle = handle == CropHandle.TOP_LEFT || handle == CropHandle.TOP_RIGHT
    val anchorX = if (isLeftHandle) safe.right else safe.left
    val anchorY = if (isTopHandle) safe.bottom else safe.top
    val maxAvailableW = if (isLeftHandle) anchorX else 1f - anchorX
    val maxAvailableH = if (isTopHandle) anchorY else 1f - anchorY
    val proposedW =
        safe.width +
            dominantAspectLockedDeltaW(
                deltaX = deltaX,
                deltaY = deltaY,
                isLeftHandle = isLeftHandle,
                isTopHandle = isTopHandle,
                normalizedRatio = normalizedRatio,
            )

    val maxWByHeight = maxAvailableH * normalizedRatio
    val effectiveMaxW = min(maxAvailableW, maxWByHeight).coerceAtLeast(safeMin)
    val effectiveMinW = max(safeMin, safeMin * normalizedRatio).coerceAtMost(effectiveMaxW)
    val nextW = proposedW.coerceIn(effectiveMinW, effectiveMaxW)
    val nextH = (nextW / normalizedRatio).coerceIn(safeMin, maxAvailableH.coerceAtLeast(safeMin))

    val left = if (isLeftHandle) (anchorX - nextW).coerceIn(0f, 1f) else anchorX
    val right = if (isLeftHandle) anchorX else (anchorX + nextW).coerceIn(0f, 1f)
    val top = if (isTopHandle) (anchorY - nextH).coerceIn(0f, 1f) else anchorY
    val bottom = if (isTopHandle) anchorY else (anchorY + nextH).coerceIn(0f, 1f)
    return NormalizedCropRect(left = left, top = top, right = right, bottom = bottom).clamped(safeMin)
}

private fun dominantAspectLockedDeltaW(
    deltaX: Float,
    deltaY: Float,
    isLeftHandle: Boolean,
    isTopHandle: Boolean,
    normalizedRatio: Float,
): Float {
    val signedDeltaW = if (isLeftHandle) -deltaX else deltaX
    val signedDeltaH = if (isTopHandle) -deltaY else deltaY
    val deltaWFromHeight = signedDeltaH * normalizedRatio
    return if (abs(signedDeltaW) >= abs(deltaWFromHeight)) {
        signedDeltaW
    } else {
        deltaWFromHeight
    }
}

/**
 * Computes the rendered bounds of an image of size [imageSize] placed inside [viewportSize] using
 * `ContentScale.Fit`.
 */
fun computeFittedImageRect(
    viewportSize: IntSize,
    imageSize: IntSize,
): Rect {
    val hasValidViewport = viewportSize.width > 0 && viewportSize.height > 0
    val hasValidImage = imageSize.width > 0 && imageSize.height > 0
    if (!hasValidViewport || !hasValidImage) {
        return Rect.Zero
    }
    val scale =
        min(
            viewportSize.width.toFloat() / imageSize.width.toFloat(),
            viewportSize.height.toFloat() / imageSize.height.toFloat(),
        )
    val renderedW = imageSize.width * scale
    val renderedH = imageSize.height * scale
    val left = (viewportSize.width - renderedW) / 2f
    val top = (viewportSize.height - renderedH) / 2f
    return Rect(left = left, top = top, right = left + renderedW, bottom = top + renderedH)
}
