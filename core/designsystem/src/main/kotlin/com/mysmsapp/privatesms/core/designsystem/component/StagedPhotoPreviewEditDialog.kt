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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.CloseFullscreen
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.io.InputStream
import kotlin.math.hypot
import kotlin.math.roundToInt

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
    val editorState = rememberSaveable(saver = StagedPhotoEditorStateSaver) { StagedPhotoEditorState() }
    val baseBitmapCache = remember { StagedPhotoPreviewBaseBitmapCache() }
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(baseBitmapCache) {
        onDispose {
            baseBitmapCache.clear()
        }
    }

    LaunchedEffect(attachments) {
        editorState.reconcileAttachments(attachments)
        baseBitmapCache.retainAll(attachments.mapTo(HashSet(attachments.size)) { it.uri })
    }

    val saveFailedMessage = stringResource(R.string.staged_photo_editor_save_failed)
    val resetAnnouncement = stringResource(R.string.staged_photo_editor_reset_announcement)
    val rotateAnnouncementTemplate = stringResource(R.string.staged_photo_editor_rotation_announcement_format)
    val cropAdjustedAnnouncementTemplate = stringResource(R.string.staged_photo_editor_crop_adjusted_announcement_format)
    val retryActionLabel = stringResource(R.string.staged_photo_editor_retry_label)
    val clampedInitial = initialIndex.coerceIn(0, attachments.lastIndex)
    var activeUri by rememberSaveable { mutableStateOf(attachments[clampedInitial].uri) }
    LaunchedEffect(attachments) {
        if (attachments.none { it.uri == activeUri }) {
            activeUri = attachments[clampedInitial].uri
        }
    }

    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnRemove by rememberUpdatedState(onRemoveAttachment)
    val currentOnSave by rememberUpdatedState(onSaveEdit)

    val applyCropChange: (String, NormalizedCropRect) -> Unit = { uri, nextRect ->
        editorState.updateCropRect(uri, nextRect)
        val widthPercent = (nextRect.width * 100f).roundToInt().coerceIn(1, 100)
        val heightPercent = (nextRect.height * 100f).roundToInt().coerceIn(1, 100)
        editorState.statusAnnouncement =
            String.format(cropAdjustedAnnouncementTemplate, widthPercent, heightPercent)
    }

    PrivateSmsPhotoLightbox(
        items = attachments,
        itemKey = { _, item -> "${item.uri}@rot${editorState.rotationFor(item.uri)}" },
        itemTitle = { item -> item.displayName },
        itemContentDescription = { item -> item.displayName },
        loadPageImage = { item ->
            val rot = editorState.rotationFor(item.uri)
            baseBitmapCache.loadPreviewImage(
                context = context,
                uriString = item.uri,
                rotationDegrees = rot,
                maxDimensionPx = MAX_EDITOR_PREVIEW_DIMENSION_PX,
                openInputStream = openInputStream,
            )
        },
        onDismiss = {
            if (!editorState.isSaving) {
                if (editorState.hasAnyPendingEdits) {
                    showDiscardDialog = true
                } else {
                    currentOnDismiss()
                }
            }
        },
        modifier =
            Modifier.onPreviewKeyEvent { event ->
                handleCropModePreviewKeyEvent(
                    event = event,
                    editorState = editorState,
                    attachments = attachments,
                    activeUri = activeUri,
                    applyCropChange = applyCropChange,
                )
            },
        initialIndex = clampedInitial,
        securePolicy = SecureFlagPolicy.SecureOn,
        testTagPrefix = testTagPrefix,
        labels = defaultPhotoLightboxLabels(retryActionLabel = retryActionLabel),
        enableDirectionalArrowNavigation = !editorState.isCropMode,
        userScrollEnabled = !editorState.isCropMode && !editorState.isSaving,
        gesturesEnabled = !editorState.isCropMode && !editorState.isSaving,
        showZoomControls = !editorState.isCropMode && !editorState.isSaving,
        onActivePageChanged = { _, item ->
            val previousUri = activeUri
            activeUri = item.uri
            if (previousUri != item.uri) {
                editorState.onPageChanged()
            }
        },
        onActivePageLoadedChanged = { loaded ->
            editorState.isActiveImageLoaded = loaded
        },
        topBarActions = { activeItem ->
            StagedPhotoEditorTopBarActions(
                pendingEditCount = editorState.pendingEditedItems(attachments).size,
                isActiveImageLoaded = editorState.isActiveImageLoaded,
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
                    editorState.savePendingItems(
                        scope = coroutineScope,
                        attachments = attachments,
                        saveHandler = currentOnSave,
                        saveFailedMessage = saveFailedMessage,
                        onDismiss = currentOnDismiss,
                    )
                },
            )
        },
        pageOverlay = { activeItem, imageSize, viewportSize ->
            StagedPhotoEditorPageOverlay(
                editorState = editorState,
                activeUri = activeItem.uri,
                imageSize = imageSize,
                viewportSize = viewportSize,
                testTagPrefix = testTagPrefix,
            )
        },
        bottomOverlay = { activeItem ->
            StagedPhotoEditorBottomBar(
                isCropMode = editorState.isCropMode,
                isActiveImageLoaded = editorState.isActiveImageLoaded,
                isSaving = editorState.isSaving,
                hasPendingEdits = !editorState.transformFor(activeItem.uri).isIdentity,
                activePreset = editorState.presetFor(activeItem.uri),
                statusAnnouncement = editorState.statusAnnouncement,
                testTagPrefix = testTagPrefix,
                onRotate90 = { editorState.rotateClockwise90(activeItem.uri, rotateAnnouncementTemplate) },
                onToggleCrop = { editorState.isCropMode = !editorState.isCropMode },
                onSelectPreset = { preset -> editorState.selectPreset(activeItem.uri, preset) },
                onMoveCrop = { dx, dy ->
                    val nextRect =
                        translateNormalizedCropRect(
                            rect = editorState.transformFor(activeItem.uri).cropRect,
                            deltaX = dx,
                            deltaY = dy,
                        )
                    applyCropChange(activeItem.uri, nextRect)
                },
                onResizeCrop = { expand ->
                    val nextRect =
                        stepResizeNormalizedCropRect(
                            rect = editorState.transformFor(activeItem.uri).cropRect,
                            expand = expand,
                            preset = editorState.presetFor(activeItem.uri),
                            imageAspectRatio = editorState.activeImageAspectRatio,
                        )
                    applyCropChange(activeItem.uri, nextRect)
                },
                onReset = { editorState.reset(activeItem.uri, resetAnnouncement) },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        },
    )

    if (showDiscardDialog) {
        UnsavedChangesDiscardDialog(
            title = stringResource(R.string.staged_photo_editor_discard_dialog_title),
            body = stringResource(R.string.staged_photo_editor_discard_dialog_body),
            confirmLabel = stringResource(R.string.staged_photo_editor_discard_dialog_confirm_cta),
            keepEditingLabel = stringResource(R.string.staged_photo_editor_discard_dialog_keep_cta),
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onConfirmDiscard = {
                showDiscardDialog = false
                currentOnDismiss()
            },
            onKeepEditing = {
                showDiscardDialog = false
            },
        )
    }
}

@Composable
private fun StagedPhotoEditorTopBarActions(
    pendingEditCount: Int,
    isActiveImageLoaded: Boolean,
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
        val canSave = isActiveImageLoaded && pendingEditCount > 0 && !isSaving
        val saveLabel =
            if (pendingEditCount > 1) {
                stringResource(R.string.staged_photo_editor_save_count_label_format, pendingEditCount)
            } else {
                stringResource(R.string.staged_photo_editor_save_label)
            }
        val saveCd =
            when {
                isSaving -> stringResource(R.string.staged_photo_editor_saving_cd)
                pendingEditCount > 1 -> stringResource(R.string.staged_photo_editor_save_count_cd_format, pendingEditCount)
                else -> stringResource(R.string.staged_photo_editor_save_cd)
            }
        Button(
            onClick = onSave,
            enabled = canSave,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = mediaOverlay.accent.container,
                    contentColor = mediaOverlay.accent.content,
                    disabledContainerColor = mediaOverlay.content.copy(alpha = 0.12f),
                    disabledContentColor = mediaOverlay.content.copy(alpha = 0.38f),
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
                    color = mediaOverlay.accent.content,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = saveLabel,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun StagedPhotoEditorBottomBar(
    isCropMode: Boolean,
    isActiveImageLoaded: Boolean,
    isSaving: Boolean,
    hasPendingEdits: Boolean,
    activePreset: PhotoCropAspectPreset,
    statusAnnouncement: String?,
    testTagPrefix: String,
    onRotate90: () -> Unit,
    onToggleCrop: () -> Unit,
    onSelectPreset: (PhotoCropAspectPreset) -> Unit,
    onMoveCrop: (deltaX: Float, deltaY: Float) -> Unit,
    onResizeCrop: (expand: Boolean) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    val canEditImage = isActiveImageLoaded && !isSaving
    val disabledIconTint = Color.White.copy(alpha = 0.38f)
    val containerHeight =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.height
                .toDp()
        }
    val maxBottomBarHeight =
        (containerHeight * BOTTOM_BAR_MAX_HEIGHT_FRACTION)
            .coerceAtLeast(MIN_BOTTOM_BAR_MAX_HEIGHT_DP.dp)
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
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxBottomBarHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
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
                PrivateSmsSingleSelectChipGroup(
                    layout = SingleSelectChipLayout.FlowWrap,
                    groupModifier = Modifier.testTag("${testTagPrefix}_aspect_presets"),
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 4.dp,
                ) {
                    PhotoCropAspectPreset.entries.forEach { preset ->
                        val (labelRes, cdRes, tagSuffix) = PRESET_CHIP_META.getValue(preset)
                        val presetCd = stringResource(cdRes)
                        RadioChip(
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
                                    selectedContainerColor = mediaOverlay.accent.container,
                                    selectedLabelColor = mediaOverlay.accent.content,
                                    selectedLeadingIconColor = mediaOverlay.accent.content,
                                ),
                            border =
                                FilterChipDefaults.filterChipBorder(
                                    enabled = !isSaving,
                                    selected = activePreset == preset,
                                    borderColor = mediaOverlay.border,
                                    selectedBorderColor = mediaOverlay.accent.container,
                                    borderWidth = 1.dp,
                                    selectedBorderWidth = 1.5.dp,
                                ),
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics { contentDescription = presetCd }
                                    .testTag("${testTagPrefix}_aspect_$tagSuffix"),
                        )
                    }
                }

                StagedPhotoCropAdjustmentControls(
                    enabled = !isSaving,
                    testTagPrefix = testTagPrefix,
                    onMoveCrop = onMoveCrop,
                    onResizeCrop = onResizeCrop,
                )
            }

            StagedPhotoEditorBottomActionRow(
                isCropMode = isCropMode,
                canEditImage = canEditImage,
                canReset = hasPendingEdits && !isSaving,
                testTagPrefix = testTagPrefix,
                onRotate90 = onRotate90,
                onToggleCrop = onToggleCrop,
                onReset = onReset,
            )
        }
    }
}

@Composable
private fun StagedPhotoEditorBottomActionRow(
    isCropMode: Boolean,
    canEditImage: Boolean,
    canReset: Boolean,
    testTagPrefix: String,
    onRotate90: () -> Unit,
    onToggleCrop: () -> Unit,
    onReset: () -> Unit,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    val disabledIconTint = Color.White.copy(alpha = 0.38f)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        PhotoLightboxIconButton(
            onClick = onRotate90,
            enabled = canEditImage,
            testTag = "${testTagPrefix}_rotate",
            focusColor = mediaOverlay.content,
        ) {
            Icon(
                imageVector = Icons.Outlined.RotateRight,
                contentDescription = stringResource(R.string.staged_photo_editor_rotate_cd),
                tint = if (canEditImage) mediaOverlay.content else disabledIconTint,
            )
        }

        Surface(
            color = if (isCropMode && canEditImage) mediaOverlay.accent.container else Color.Transparent,
            shape = CircleShape,
            modifier = Modifier.size(48.dp),
        ) {
            PhotoLightboxIconButton(
                onClick = onToggleCrop,
                enabled = canEditImage,
                testTag = "${testTagPrefix}_crop",
                focusColor =
                    if (isCropMode) {
                        mediaOverlay.accent.content
                    } else {
                        mediaOverlay.content
                    },
                modifier =
                    Modifier.semantics {
                        toggleableState = ToggleableState(isCropMode)
                    },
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
                        when {
                            !canEditImage -> disabledIconTint
                            isCropMode -> mediaOverlay.accent.content
                            else -> mediaOverlay.content
                        },
                )
            }
        }

        PhotoLightboxIconButton(
            onClick = onReset,
            enabled = canReset,
            testTag = "${testTagPrefix}_reset",
            focusColor = mediaOverlay.content,
        ) {
            Icon(
                imageVector = Icons.Outlined.RestartAlt,
                contentDescription = stringResource(R.string.staged_photo_editor_reset_cd),
                tint = if (canReset) mediaOverlay.content else disabledIconTint,
            )
        }
    }
}

@Composable
private fun StagedPhotoCropAdjustmentControls(
    enabled: Boolean,
    testTagPrefix: String,
    onMoveCrop: (deltaX: Float, deltaY: Float) -> Unit,
    onResizeCrop: (expand: Boolean) -> Unit,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    val iconTint = if (enabled) mediaOverlay.content else Color.White.copy(alpha = 0.38f)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.testTag("${testTagPrefix}_crop_step_controls"),
    ) {
        PhotoLightboxIconButton(
            onClick = { onMoveCrop(-CROP_STEP_FRACTION, 0f) },
            enabled = enabled,
            testTag = "${testTagPrefix}_crop_move_left",
            focusColor = mediaOverlay.content,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.staged_photo_editor_crop_move_left_cd),
                tint = iconTint,
            )
        }
        PhotoLightboxIconButton(
            onClick = { onMoveCrop(0f, -CROP_STEP_FRACTION) },
            enabled = enabled,
            testTag = "${testTagPrefix}_crop_move_up",
            focusColor = mediaOverlay.content,
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowUp,
                contentDescription = stringResource(R.string.staged_photo_editor_crop_move_up_cd),
                tint = iconTint,
            )
        }
        PhotoLightboxIconButton(
            onClick = { onMoveCrop(0f, CROP_STEP_FRACTION) },
            enabled = enabled,
            testTag = "${testTagPrefix}_crop_move_down",
            focusColor = mediaOverlay.content,
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(R.string.staged_photo_editor_crop_move_down_cd),
                tint = iconTint,
            )
        }
        PhotoLightboxIconButton(
            onClick = { onMoveCrop(CROP_STEP_FRACTION, 0f) },
            enabled = enabled,
            testTag = "${testTagPrefix}_crop_move_right",
            focusColor = mediaOverlay.content,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.staged_photo_editor_crop_move_right_cd),
                tint = iconTint,
            )
        }
        PhotoLightboxIconButton(
            onClick = { onResizeCrop(false) },
            enabled = enabled,
            testTag = "${testTagPrefix}_crop_shrink",
            focusColor = mediaOverlay.content,
        ) {
            Icon(
                imageVector = Icons.Outlined.CloseFullscreen,
                contentDescription = stringResource(R.string.staged_photo_editor_crop_shrink_cd),
                tint = iconTint,
            )
        }
        PhotoLightboxIconButton(
            onClick = { onResizeCrop(true) },
            enabled = enabled,
            testTag = "${testTagPrefix}_crop_expand",
            focusColor = mediaOverlay.content,
        ) {
            Icon(
                imageVector = Icons.Outlined.OpenInFull,
                contentDescription = stringResource(R.string.staged_photo_editor_crop_expand_cd),
                tint = iconTint,
            )
        }
    }
}

@Composable
internal fun InteractivePhotoCropOverlay(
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
    val borderHaloStrokePx = with(LocalDensity.current) { 4.dp.toPx() }
    val handleStrokePx = with(LocalDensity.current) { 4.dp.toPx() }
    val handleHaloStrokePx = with(LocalDensity.current) { 6.dp.toPx() }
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
            drawCropScrimAndBorder(
                fittedRect = fittedRect,
                cropPx = cropPx,
                borderStrokePx = borderStrokePx,
                borderHaloStrokePx = borderHaloStrokePx,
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

            // Dual-stroke corner handles
            val haloColor = Color.Black.copy(alpha = CROP_HALO_ALPHA)
            val arm = handleVisualLengthPx.coerceAtMost(minOf(cropPx.width, cropPx.height) / 3f)
            drawCornerHandle(cropPx.topLeft, arm, arm, handleStrokePx, handleHaloStrokePx, haloColor)
            drawCornerHandle(Offset(cropPx.right, cropPx.top), -arm, arm, handleStrokePx, handleHaloStrokePx, haloColor)
            drawCornerHandle(Offset(cropPx.left, cropPx.bottom), arm, -arm, handleStrokePx, handleHaloStrokePx, haloColor)
            drawCornerHandle(Offset(cropPx.right, cropPx.bottom), -arm, -arm, handleStrokePx, handleHaloStrokePx, haloColor)
        }
    }
}

@Suppress("LongParameterList")
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCornerHandle(
    corner: Offset,
    dx: Float,
    dy: Float,
    strokeWidth: Float,
    haloStrokeWidth: Float,
    haloColor: Color,
) {
    drawLine(
        color = haloColor,
        start = corner,
        end = Offset(corner.x + dx, corner.y),
        strokeWidth = haloStrokeWidth,
        cap = StrokeCap.Square,
    )
    drawLine(
        color = haloColor,
        start = corner,
        end = Offset(corner.x, corner.y + dy),
        strokeWidth = haloStrokeWidth,
        cap = StrokeCap.Square,
    )
    drawLine(
        color = Color.White,
        start = corner,
        end = Offset(corner.x + dx, corner.y),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Butt,
    )
    drawLine(
        color = Color.White,
        start = corner,
        end = Offset(corner.x, corner.y + dy),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Butt,
    )
}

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

internal fun stepResizeNormalizedCropRect(
    rect: NormalizedCropRect,
    expand: Boolean,
    preset: PhotoCropAspectPreset,
    imageAspectRatio: Float,
    step: Float = CROP_STEP_FRACTION,
): NormalizedCropRect {
    val halfStep = step / 2f
    val topLeftDelta = if (expand) -halfStep else halfStep
    val bottomRightDelta = if (expand) halfStep else -halfStep
    val afterTopLeft =
        resizeNormalizedCropRect(
            rect = rect,
            handle = CropHandle.TOP_LEFT,
            deltaX = topLeftDelta,
            deltaY = topLeftDelta,
            preset = preset,
            imageAspectRatio = imageAspectRatio,
        )
    return resizeNormalizedCropRect(
        rect = afterTopLeft,
        handle = CropHandle.BOTTOM_RIGHT,
        deltaX = bottomRightDelta,
        deltaY = bottomRightDelta,
        preset = preset,
        imageAspectRatio = imageAspectRatio,
    )
}

internal fun resolveCropModeKeyEvent(
    event: KeyEvent,
    cropRect: NormalizedCropRect,
    preset: PhotoCropAspectPreset,
    imageAspectRatio: Float,
    step: Float = CROP_STEP_FRACTION,
): NormalizedCropRect? {
    val vector = DIRECTION_KEY_VECTORS[event.key] ?: return null
    if (event.type != KeyEventType.KeyDown) return null
    if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return null
    if (!event.isShiftPressed) {
        return translateNormalizedCropRect(
            cropRect,
            deltaX = vector.first * step,
            deltaY = vector.second * step,
        )
    }
    val deltaX =
        when {
            vector.first != 0f -> vector.first * step
            preset.ratio != null -> vector.second * step
            else -> 0f
        }
    val deltaY = vector.second * step
    val primary =
        resizeNormalizedCropRect(
            rect = cropRect,
            handle = CropHandle.BOTTOM_RIGHT,
            deltaX = deltaX,
            deltaY = deltaY,
            preset = preset,
            imageAspectRatio = imageAspectRatio,
        )
    return if (primary != cropRect) {
        primary
    } else {
        resizeNormalizedCropRect(
            rect = cropRect,
            handle = CropHandle.TOP_LEFT,
            deltaX = -deltaX,
            deltaY = -deltaY,
            preset = preset,
            imageAspectRatio = imageAspectRatio,
        )
    }
}

private val PRESET_CHIP_META: Map<PhotoCropAspectPreset, Triple<Int, Int, String>> =
    mapOf(
        PhotoCropAspectPreset.FREE to
            Triple(
                R.string.staged_photo_editor_aspect_free,
                R.string.staged_photo_editor_aspect_free_cd,
                "free",
            ),
        PhotoCropAspectPreset.SQUARE_1_1 to
            Triple(
                R.string.staged_photo_editor_aspect_1_1,
                R.string.staged_photo_editor_aspect_1_1_cd,
                "1_1",
            ),
        PhotoCropAspectPreset.FOUR_THREE_4_3 to
            Triple(
                R.string.staged_photo_editor_aspect_4_3,
                R.string.staged_photo_editor_aspect_4_3_cd,
                "4_3",
            ),
        PhotoCropAspectPreset.SIXTEEN_NINE_16_9 to
            Triple(
                R.string.staged_photo_editor_aspect_16_9,
                R.string.staged_photo_editor_aspect_16_9_cd,
                "16_9",
            ),
    )

private val DIRECTION_KEY_VECTORS: Map<Key, Pair<Float, Float>> =
    mapOf(
        Key.DirectionLeft to (-1f to 0f),
        Key.DirectionRight to (1f to 0f),
        Key.DirectionUp to (0f to -1f),
        Key.DirectionDown to (0f to 1f),
    )

private const val CROP_STEP_FRACTION = 0.06f
private const val CROP_HALO_ALPHA = 0.85f
private const val BOTTOM_BAR_MAX_HEIGHT_FRACTION = 0.42f
private const val MIN_BOTTOM_BAR_MAX_HEIGHT_DP = 180
