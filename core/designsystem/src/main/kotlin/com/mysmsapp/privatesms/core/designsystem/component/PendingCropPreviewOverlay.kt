package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

@Composable
internal fun StagedPhotoEditorPageOverlay(
    editorState: StagedPhotoEditorState,
    activeUri: String,
    imageSize: IntSize,
    viewportSize: IntSize,
    testTagPrefix: String,
) {
    LaunchedEffect(imageSize) { editorState.activeImageSize = imageSize }
    if (imageSize.width <= 0 || imageSize.height <= 0) return
    val activeCropRect = editorState.transformFor(activeUri).cropRect
    if (editorState.isCropMode) {
        InteractivePhotoCropOverlay(
            cropRect = activeCropRect,
            aspectPreset = editorState.presetFor(activeUri),
            imageSize = imageSize,
            viewportSize = viewportSize,
            onCropRectChange = { nextRect -> editorState.updateCropRect(activeUri, nextRect) },
            testTagPrefix = testTagPrefix,
        )
    } else if (!activeCropRect.isFull) {
        PendingCropPreviewOverlay(
            cropRect = activeCropRect,
            imageSize = imageSize,
            viewportSize = viewportSize,
            testTagPrefix = testTagPrefix,
        )
    }
}

/**
 * Non-interactive preview overlay shown outside crop mode when a staged photo has a pending
 * non-full [cropRect], so users can inspect what Save will output without blocking pinch-zoom,
 * pan, or horizontal pager swipes.
 */
@Composable
internal fun PendingCropPreviewOverlay(
    cropRect: NormalizedCropRect,
    imageSize: IntSize,
    viewportSize: IntSize,
    testTagPrefix: String,
    modifier: Modifier = Modifier,
) {
    val fittedRect = remember(viewportSize, imageSize) { computeFittedImageRect(viewportSize, imageSize) }
    if (fittedRect.width <= 0f || fittedRect.height <= 0f) return

    val borderStrokePx = with(LocalDensity.current) { 2.dp.toPx() }
    val borderHaloStrokePx = with(LocalDensity.current) { 4.dp.toPx() }

    Canvas(
        modifier =
            modifier
                .fillMaxSize()
                .testTag("${testTagPrefix}_pending_crop_overlay"),
    ) {
        val cropPx = cropRect.toPixelRect(fittedRect)
        drawCropScrimAndBorder(
            fittedRect = fittedRect,
            cropPx = cropPx,
            borderStrokePx = borderStrokePx,
            borderHaloStrokePx = borderHaloStrokePx,
        )
    }
}

internal fun DrawScope.drawCropScrimAndBorder(
    fittedRect: Rect,
    cropPx: Rect,
    borderStrokePx: Float,
    borderHaloStrokePx: Float,
) {
    val scrimColor = Color.Black.copy(alpha = CROP_SCRIM_ALPHA)
    drawRect(
        color = scrimColor,
        topLeft = Offset(fittedRect.left, fittedRect.top),
        size = Size(fittedRect.width, (cropPx.top - fittedRect.top).coerceAtLeast(0f)),
    )
    drawRect(
        color = scrimColor,
        topLeft = Offset(fittedRect.left, cropPx.bottom),
        size = Size(fittedRect.width, (fittedRect.bottom - cropPx.bottom).coerceAtLeast(0f)),
    )
    drawRect(
        color = scrimColor,
        topLeft = Offset(fittedRect.left, cropPx.top),
        size = Size((cropPx.left - fittedRect.left).coerceAtLeast(0f), cropPx.height),
    )
    drawRect(
        color = scrimColor,
        topLeft = Offset(cropPx.right, cropPx.top),
        size = Size((fittedRect.right - cropPx.right).coerceAtLeast(0f), cropPx.height),
    )

    val haloColor = Color.Black.copy(alpha = CROP_HALO_ALPHA)
    drawRect(
        color = haloColor,
        topLeft = cropPx.topLeft,
        size = cropPx.size,
        style = Stroke(width = borderHaloStrokePx),
    )
    drawRect(
        color = Color.White,
        topLeft = cropPx.topLeft,
        size = cropPx.size,
        style = Stroke(width = borderStrokePx),
    )
}

internal fun NormalizedCropRect.toPixelRect(fittedRect: Rect): Rect =
    Rect(
        left = fittedRect.left + left * fittedRect.width,
        top = fittedRect.top + top * fittedRect.height,
        right = fittedRect.left + right * fittedRect.width,
        bottom = fittedRect.top + bottom * fittedRect.height,
    )

internal fun handleCropModePreviewKeyEvent(
    event: KeyEvent,
    editorState: StagedPhotoEditorState,
    attachments: List<StagedAttachmentItem>,
    activeUri: String,
    applyCropChange: (String, NormalizedCropRect) -> Unit,
): Boolean {
    if (!editorState.isCropMode || editorState.isSaving) return false
    val targetUri = attachments.firstOrNull { it.uri == activeUri }?.uri ?: attachments.first().uri
    val nextRect =
        resolveCropModeKeyEvent(
            event = event,
            cropRect = editorState.transformFor(targetUri).cropRect,
            preset = editorState.presetFor(targetUri),
            imageAspectRatio = editorState.activeImageAspectRatio,
        )
    if (nextRect != null) {
        applyCropChange(targetUri, nextRect)
        return true
    }
    return false
}

private const val CROP_SCRIM_ALPHA = 0.58f
private const val CROP_HALO_ALPHA = 0.85f
