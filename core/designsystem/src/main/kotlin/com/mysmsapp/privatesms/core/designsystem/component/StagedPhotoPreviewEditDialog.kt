package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import kotlin.math.hypot

/**
 * Shared offline pre-send photo lightbox with full-screen zoom, swipe paging across staged
 * images, 90-degree clockwise rotation, interactive rectangular cropping with aspect presets
 * (`Free`, `1:1`, `4:3`, `16:9`), `Reset`, `Save`, and `Remove`.
 *
 * Layered on top of [PrivateSmsPhotoLightbox] with [SecureFlagPolicy.SecureOn] (`FLAG_SECURE`)
 * so sensitive staged photos cannot be captured in screenshots or recents.
 */
@Composable
fun StagedPhotoPreviewEditDialog(
    attachments: List<StagedAttachmentItem>,
    initialIndex: Int,
    onDismiss: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSaveEdit: (suspend (StagedAttachmentItem, StagedPhotoTransform) -> Boolean)? = null,
    openInputStream: ((String) -> InputStream?)? = null,
    testTagPrefix: String = "staged_photo_editor",
) {
    if (attachments.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val editorState = remember { StagedPhotoEditorState() }

    val saveFailedMessage = stringResource(R.string.staged_photo_editor_save_failed)
    val resetAnnouncement = stringResource(R.string.staged_photo_editor_reset_announcement)
    val rotateAnnouncementTemplate = stringResource(R.string.staged_photo_editor_rotation_announcement_format)

    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnRemove by rememberUpdatedState(onRemoveAttachment)
    val currentOnSave by rememberUpdatedState(onSaveEdit)

    PrivateSmsPhotoLightbox(
        items = attachments,
        itemKey = { _, item -> "${item.uri}@rot${editorState.rotationFor(item.uri)}" },
        itemTitle = { item -> item.displayName },
        itemContentDescription = { item -> item.displayName },
        loadPageImage = { item ->
            val rot = editorState.rotationFor(item.uri)
            withContext(Dispatchers.Default) {
                decodePreviewBitmapWithRotation(
                    context = context,
                    uriString = item.uri,
                    rotationDegrees = rot,
                    maxDimensionPx = MAX_EDITOR_PREVIEW_DIMENSION_PX,
                    openInputStream = openInputStream,
                )
            }
        },
        onDismiss = { if (!editorState.isSaving) currentOnDismiss() },
        initialIndex = initialIndex.coerceIn(0, attachments.lastIndex),
        securePolicy = SecureFlagPolicy.SecureOn,
        testTagPrefix = testTagPrefix,
        enableDirectionalArrowNavigation = !editorState.isCropMode,
        userScrollEnabled = !editorState.isCropMode && !editorState.isSaving,
        gesturesEnabled = !editorState.isCropMode && !editorState.isSaving,
        showZoomControls = false,
        onActivePageChanged = { _, _ -> editorState.onPageChanged() },
        topBarActions = { activeItem ->
            StagedPhotoEditorTopBarActions(
                transform = editorState.transformFor(activeItem.uri),
                isSaving = editorState.isSaving,
                showSaveAction = currentOnSave != null,
                testTagPrefix = testTagPrefix,
                onRemove = {
                    editorState.removeItem(
                        uri = activeItem.uri,
                        remainingCount = attachments.size,
                        onRemove = currentOnRemove,
                        onDismiss = currentOnDismiss,
                    )
                },
                onSave = {
                    editorState.saveItem(
                        scope = coroutineScope,
                        item = activeItem,
                        saveHandler = currentOnSave,
                        saveFailedMessage = saveFailedMessage,
                        onDismiss = currentOnDismiss,
                    )
                },
            )
        },
        pageOverlay = { activeItem, imageSize, viewportSize ->
            LaunchedEffect(imageSize) { editorState.activeImageSize = imageSize }
            if (editorState.isCropMode && imageSize.width > 0 && imageSize.height > 0) {
                InteractivePhotoCropOverlay(
                    cropRect = editorState.transformFor(activeItem.uri).cropRect,
                    aspectPreset = editorState.presetFor(activeItem.uri),
                    imageSize = imageSize,
                    viewportSize = viewportSize,
                    onCropRectChange = { nextRect -> editorState.updateCropRect(activeItem.uri, nextRect) },
                    testTagPrefix = testTagPrefix,
                )
            }
        },
        bottomOverlay = { activeItem ->
            StagedPhotoEditorBottomBar(
                isCropMode = editorState.isCropMode,
                isSaving = editorState.isSaving,
                hasPendingEdits = !editorState.transformFor(activeItem.uri).isIdentity,
                activePreset = editorState.presetFor(activeItem.uri),
                statusAnnouncement = editorState.statusAnnouncement,
                testTagPrefix = testTagPrefix,
                onRotate90 = { editorState.rotateClockwise90(activeItem.uri, rotateAnnouncementTemplate) },
                onToggleCrop = { editorState.isCropMode = !editorState.isCropMode },
                onSelectPreset = { preset -> editorState.selectPreset(activeItem.uri, preset) },
                onReset = { editorState.reset(activeItem.uri, resetAnnouncement) },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        },
    )
}

@Composable
private fun StagedPhotoEditorTopBarActions(
    transform: StagedPhotoTransform,
    isSaving: Boolean,
    showSaveAction: Boolean,
    testTagPrefix: String,
    onRemove: () -> Unit,
    onSave: () -> Unit,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    Surface(
        color = mediaOverlay.container,
        shape = CircleShape,
        modifier = Modifier.size(48.dp),
    ) {
        PhotoLightboxIconButton(
            onClick = onRemove,
            enabled = !isSaving,
            testTag = "${testTagPrefix}_remove",
            focusColor = mediaOverlay.content,
        ) {
            Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = stringResource(R.string.staged_photo_editor_remove_cd),
                tint = mediaOverlay.content,
            )
        }
    }

    if (showSaveAction) {
        val canSave = !transform.isIdentity && !isSaving
        val saveCd = stringResource(R.string.staged_photo_editor_save_cd)
        Button(
            onClick = onSave,
            enabled = canSave,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = saveCd }
                    .testTag("${testTagPrefix}_save"),
        ) {
            if (isSaving) {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.staged_photo_editor_saving_cd),
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.staged_photo_editor_save_label),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun StagedPhotoEditorBottomBar(
    isCropMode: Boolean,
    isSaving: Boolean,
    hasPendingEdits: Boolean,
    activePreset: PhotoCropAspectPreset,
    statusAnnouncement: String?,
    testTagPrefix: String,
    onRotate90: () -> Unit,
    onToggleCrop: () -> Unit,
    onSelectPreset: (PhotoCropAspectPreset) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    Surface(
        color = mediaOverlay.container,
        shape = MaterialTheme.shapes.extraLarge,
        modifier =
            modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .testTag("${testTagPrefix}_bottom_controls"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!statusAnnouncement.isNullOrBlank()) {
                Text(
                    text = statusAnnouncement,
                    style = MaterialTheme.typography.labelMedium,
                    color = mediaOverlay.content,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("${testTagPrefix}_status"),
                )
            }

            if (isCropMode) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.testTag("${testTagPrefix}_aspect_presets"),
                ) {
                    PhotoCropAspectPreset.entries.forEach { preset ->
                        val (labelRes, cdRes, tagSuffix) = preset.uiResources()
                        val presetCd = stringResource(cdRes)
                        FilterChip(
                            selected = activePreset == preset,
                            onClick = { if (!isSaving) onSelectPreset(preset) },
                            enabled = !isSaving,
                            label = {
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    containerColor = Color.White.copy(alpha = 0.14f),
                                    labelColor = mediaOverlay.content,
                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics { contentDescription = presetCd }
                                    .testTag("${testTagPrefix}_aspect_$tagSuffix"),
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PhotoLightboxIconButton(
                    onClick = onRotate90,
                    enabled = !isSaving,
                    testTag = "${testTagPrefix}_rotate",
                    focusColor = mediaOverlay.content,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RotateRight,
                        contentDescription = stringResource(R.string.staged_photo_editor_rotate_cd),
                        tint = mediaOverlay.content,
                    )
                }

                PhotoLightboxIconButton(
                    onClick = onToggleCrop,
                    enabled = !isSaving,
                    testTag = "${testTagPrefix}_crop",
                    focusColor = mediaOverlay.content,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Crop,
                        contentDescription =
                            stringResource(
                                if (isCropMode) {
                                    R.string.staged_photo_editor_crop_done_cd
                                } else {
                                    R.string.staged_photo_editor_crop_cd
                                },
                            ),
                        tint =
                            if (isCropMode) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                mediaOverlay.content
                            },
                    )
                }

                PhotoLightboxIconButton(
                    onClick = onReset,
                    enabled = hasPendingEdits && !isSaving,
                    testTag = "${testTagPrefix}_reset",
                    focusColor = mediaOverlay.content,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestartAlt,
                        contentDescription = stringResource(R.string.staged_photo_editor_reset_cd),
                        tint =
                            if (hasPendingEdits && !isSaving) {
                                mediaOverlay.content
                            } else {
                                Color.White.copy(alpha = 0.38f)
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun InteractivePhotoCropOverlay(
    cropRect: NormalizedCropRect,
    aspectPreset: PhotoCropAspectPreset,
    imageSize: IntSize,
    viewportSize: IntSize,
    onCropRectChange: (NormalizedCropRect) -> Unit,
    testTagPrefix: String,
) {
    val fittedRect = remember(viewportSize, imageSize) { computeFittedImageRect(viewportSize, imageSize) }
    if (fittedRect.width <= 0f || fittedRect.height <= 0f) return

    val handleHitRadiusPx = with(LocalDensity.current) { 32.dp.toPx() }
    val handleVisualLengthPx = with(LocalDensity.current) { 18.dp.toPx() }
    val borderStrokePx = with(LocalDensity.current) { 2.dp.toPx() }
    val handleStrokePx = with(LocalDensity.current) { 4.dp.toPx() }
    val gridStrokePx = with(LocalDensity.current) { 1.dp.toPx() }
    val overlayCd = stringResource(R.string.staged_photo_editor_crop_overlay_cd)

    val currentCropRect by rememberUpdatedState(cropRect)
    val currentPreset by rememberUpdatedState(aspectPreset)
    val currentOnChange by rememberUpdatedState(onCropRectChange)
    val imageAspectRatio = imageSize.width.toFloat() / imageSize.height.toFloat()

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = overlayCd }
                .testTag("${testTagPrefix}_crop_overlay")
                .pointerInput(fittedRect, imageAspectRatio) {
                    var activeHandle: CropHandle? = null
                    var draggingInside = false
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val rectPx = currentCropRect.toPixelRect(fittedRect)
                            activeHandle = findNearestCropHandle(startOffset, rectPx, handleHitRadiusPx)
                            draggingInside = activeHandle == null && rectPx.contains(startOffset)
                        },
                        onDragEnd = {
                            activeHandle = null
                            draggingInside = false
                        },
                        onDragCancel = {
                            activeHandle = null
                            draggingInside = false
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val deltaNormX = dragAmount.x / fittedRect.width
                            val deltaNormY = dragAmount.y / fittedRect.height
                            val handle = activeHandle
                            if (handle != null) {
                                currentOnChange(
                                    resizeNormalizedCropRect(
                                        rect = currentCropRect,
                                        handle = handle,
                                        deltaX = deltaNormX,
                                        deltaY = deltaNormY,
                                        preset = currentPreset,
                                        imageAspectRatio = imageAspectRatio,
                                    ),
                                )
                            } else if (draggingInside) {
                                currentOnChange(
                                    translateNormalizedCropRect(
                                        rect = currentCropRect,
                                        deltaX = deltaNormX,
                                        deltaY = deltaNormY,
                                    ),
                                )
                            }
                        },
                    )
                },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cropPx = cropRect.toPixelRect(fittedRect)
            val scrimColor = Color.Black.copy(alpha = 0.58f)

            // Dimmed regions outside the active crop rectangle within the fitted image bounds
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

            // Rule-of-thirds grid
            val gridColor = Color.White.copy(alpha = 0.45f)
            val thirdW = cropPx.width / 3f
            val thirdH = cropPx.height / 3f
            for (i in 1..2) {
                drawLine(
                    color = gridColor,
                    start = Offset(cropPx.left + thirdW * i, cropPx.top),
                    end = Offset(cropPx.left + thirdW * i, cropPx.bottom),
                    strokeWidth = gridStrokePx,
                )
                drawLine(
                    color = gridColor,
                    start = Offset(cropPx.left, cropPx.top + thirdH * i),
                    end = Offset(cropPx.right, cropPx.top + thirdH * i),
                    strokeWidth = gridStrokePx,
                )
            }

            // Crisp outer border
            drawRect(
                color = Color.White,
                topLeft = cropPx.topLeft,
                size = cropPx.size,
                style = Stroke(width = borderStrokePx),
            )

            // Corner handles
            val arm = handleVisualLengthPx.coerceAtMost(minOf(cropPx.width, cropPx.height) / 3f)
            drawCornerHandle(cropPx.topLeft, arm, arm, handleStrokePx)
            drawCornerHandle(Offset(cropPx.right, cropPx.top), -arm, arm, handleStrokePx)
            drawCornerHandle(Offset(cropPx.left, cropPx.bottom), arm, -arm, handleStrokePx)
            drawCornerHandle(Offset(cropPx.right, cropPx.bottom), -arm, -arm, handleStrokePx)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCornerHandle(
    corner: Offset,
    dx: Float,
    dy: Float,
    strokeWidth: Float,
) {
    drawLine(
        color = Color.White,
        start = corner,
        end = Offset(corner.x + dx, corner.y),
        strokeWidth = strokeWidth,
    )
    drawLine(
        color = Color.White,
        start = corner,
        end = Offset(corner.x, corner.y + dy),
        strokeWidth = strokeWidth,
    )
}

private fun NormalizedCropRect.toPixelRect(fittedRect: Rect): Rect =
    Rect(
        left = fittedRect.left + left * fittedRect.width,
        top = fittedRect.top + top * fittedRect.height,
        right = fittedRect.left + right * fittedRect.width,
        bottom = fittedRect.top + bottom * fittedRect.height,
    )

private fun findNearestCropHandle(
    point: Offset,
    rect: Rect,
    hitRadiusPx: Float,
): CropHandle? {
    val corners =
        listOf(
            CropHandle.TOP_LEFT to Offset(rect.left, rect.top),
            CropHandle.TOP_RIGHT to Offset(rect.right, rect.top),
            CropHandle.BOTTOM_LEFT to Offset(rect.left, rect.bottom),
            CropHandle.BOTTOM_RIGHT to Offset(rect.right, rect.bottom),
        )
    return corners
        .map { (handle, pos) -> handle to hypot(point.x - pos.x, point.y - pos.y) }
        .filter { (_, distance) -> distance <= hitRadiusPx }
        .minByOrNull { (_, distance) -> distance }
        ?.first
}

private fun PhotoCropAspectPreset.uiResources(): Triple<Int, Int, String> =
    when (this) {
        PhotoCropAspectPreset.FREE ->
            Triple(R.string.staged_photo_editor_aspect_free, R.string.staged_photo_editor_aspect_free_cd, "free")
        PhotoCropAspectPreset.SQUARE_1_1 ->
            Triple(R.string.staged_photo_editor_aspect_1_1, R.string.staged_photo_editor_aspect_1_1_cd, "1_1")
        PhotoCropAspectPreset.FOUR_THREE_4_3 ->
            Triple(R.string.staged_photo_editor_aspect_4_3, R.string.staged_photo_editor_aspect_4_3_cd, "4_3")
        PhotoCropAspectPreset.SIXTEEN_NINE_16_9 ->
            Triple(R.string.staged_photo_editor_aspect_16_9, R.string.staged_photo_editor_aspect_16_9_cd, "16_9")
    }
