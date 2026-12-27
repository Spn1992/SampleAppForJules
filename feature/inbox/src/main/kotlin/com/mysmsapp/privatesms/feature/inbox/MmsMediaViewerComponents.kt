package com.mysmsapp.privatesms.feature.inbox

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.LightboxZoomControl
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.decodeSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.component.handleLightboxZoomShortcutKeyEvent
import com.mysmsapp.privatesms.core.designsystem.component.rememberLightboxZoomFocusController
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.WorkManagerMmsStagedFilePruneScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.abs
import kotlin.math.max

enum class MmsMediaAction {
    VIEW,
    SHARE,
    SAVE,
}

private sealed interface PhotoLoadState {
    data object Loading : PhotoLoadState

    data class Loaded(
        val bitmap: ImageBitmap,
    ) : PhotoLoadState

    data object Failed : PhotoLoadState
}

/**
 * Full-screen in-app photo lightbox for a single inline MMS image.
 */
@Composable
internal fun MmsPhotoViewerDialog(
    part: ThreadMmsPart,
    onDismiss: () -> Unit,
    onShareClick: () -> Unit,
    onSaveClick: (() -> Unit)? = null,
) {
    MmsPhotoViewerDialog(
        parts = listOf(part),
        initialIndex = 0,
        onDismiss = onDismiss,
        onShareClick = { onShareClick() },
        onSaveClick = onSaveClick?.let { save -> { save() } },
    )
}

/**
 * Full-screen in-app photo lightbox supporting horizontal swipe paging across multiple thread
 * photos, zoom-aware swipe locking, accessible Prev/Next buttons, polite live-region counter,
 * keyboard shortcuts, and 48dp Close, Save, and Share controls for the active photo.
 */
@Composable
internal fun MmsPhotoViewerDialog(
    parts: List<ThreadMmsPart>,
    initialIndex: Int = 0,
    onDismiss: () -> Unit,
    onShareClick: (ThreadMmsPart) -> Unit,
    onSaveClick: ((ThreadMmsPart) -> Unit)? = null,
) {
    if (parts.isEmpty()) return
    val clampedInitial = initialIndex.coerceIn(0, parts.lastIndex)
    val pagerState = rememberPagerState(initialPage = clampedInitial, pageCount = { parts.size })
    val coroutineScope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val closeButtonFocusRequester = remember { FocusRequester() }
    val activePart = parts[pagerState.currentPage.coerceIn(0, parts.lastIndex)]
    val hasMultiplePhotos = parts.size > 1
    val canGoPrevious = hasMultiplePhotos && pagerState.currentPage > 0
    val canGoNext = hasMultiplePhotos && pagerState.currentPage < parts.lastIndex

    var scale by remember(pagerState.currentPage, activePart.partUri) { mutableFloatStateOf(MIN_ZOOM_SCALE) }
    var offset by remember(pagerState.currentPage, activePart.partUri) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var activePageLoaded by remember(pagerState.currentPage, activePart.partUri) { mutableStateOf(false) }

    val updateZoom: (Float) -> Unit = { targetScale ->
        val (clampedScale, clampedOffset) = applyZoomScale(targetScale, offset, viewportSize)
        scale = clampedScale
        offset = clampedOffset
    }
    val zoomIn: () -> Unit = { updateZoom(stepZoomScale(scale, ZOOM_STEP)) }
    val zoomOut: () -> Unit = { updateZoom(stepZoomScale(scale, -ZOOM_STEP)) }
    val resetZoom: () -> Unit = { updateZoom(MIN_ZOOM_SCALE) }
    val panStepX = max(MIN_PAN_STEP_PX, viewportSize.width * PAN_STEP_FRACTION)
    val panStepY = max(MIN_PAN_STEP_PX, viewportSize.height * PAN_STEP_FRACTION)
    val panBy: (Float, Float) -> Unit = { dx, dy -> offset = panZoomOffset(offset, dx, dy, scale, viewportSize) }
    val goToPageOffset: (Int) -> Unit = { delta ->
        val target = pagerState.currentPage + delta
        if (target in parts.indices) {
            coroutineScope.launch { pagerState.animateScrollToPage(target) }
        }
    }

    LaunchedEffect(activePart.partUri) {
        runCatching { focusRequester.requestFocus() }
    }

    MySmsModalDialog(
        onDismissRequest = onDismiss,
        fullScreen = true,
        containerColor = Color.Black,
        contentColor = Color.White,
        testTag = "mms_photo_viewer_dialog",
        modifier =
            Modifier.onPreviewKeyEvent { event ->
                MmsPhotoViewerHelpers.handlePhotoViewerKeyEvent(
                    event = event,
                    isLoaded = activePageLoaded,
                    isZoomed = scale > MIN_ZOOM_SCALE,
                    canGoPrevious = canGoPrevious,
                    canGoNext = canGoNext,
                    onZoomIn = zoomIn,
                    onZoomOut = zoomOut,
                    onResetZoom = resetZoom,
                    onPan = { dxSign, dySign -> panBy(dxSign * panStepX, dySign * panStepY) },
                    onPreviousPage = { goToPageOffset(-1) },
                    onNextPage = { goToPageOffset(1) },
                )
            },
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .onSizeChanged { viewportSize = it }
                    .focusRequester(focusRequester)
                    .focusable(),
        ) {
            MmsPhotoViewerContent(
                parts = parts,
                pagerState = pagerState,
                scale = scale,
                offset = offset,
                onActivePageLoadedChanged = { activePageLoaded = it },
                onTransform = { pan, zoom ->
                    val (nextScale, nextOffset) =
                        MmsPhotoViewerHelpers.computeTransform(scale, offset, pan, zoom, viewportSize)
                    scale = nextScale
                    offset = nextOffset
                },
                onDoubleTap = { updateZoom(MmsPhotoViewerHelpers.nextDoubleTapScale(scale)) },
            )

            if (hasMultiplePhotos) {
                MmsPhotoViewerPageNavButtons(
                    canGoPrevious = canGoPrevious,
                    canGoNext = canGoNext,
                    onPrevious = { goToPageOffset(-1) },
                    onNext = { goToPageOffset(1) },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            MmsPhotoViewerTopBar(
                title = activePart.filename ?: stringResource(R.string.inbox_photo_viewer_default_title),
                pageCounterLabel = MmsPhotoViewerHelpers.formatPageCounter(pagerState.currentPage, parts.size),
                onDismiss = onDismiss,
                onShareClick = { onShareClick(activePart) },
                onSaveClick = onSaveClick?.let { save -> { save(activePart) } },
                closeButtonFocusRequester = closeButtonFocusRequester,
                modifier = Modifier.align(Alignment.TopCenter),
            )

            if (activePageLoaded) {
                MmsPhotoViewerBottomControls(
                    scale = scale,
                    onZoomOut = zoomOut,
                    onResetZoom = resetZoom,
                    onZoomIn = zoomIn,
                    onPanLeft = { panBy(panStepX, 0f) },
                    onPanUp = { panBy(0f, panStepY) },
                    onPanDown = { panBy(0f, -panStepY) },
                    onPanRight = { panBy(-panStepX, 0f) },
                    closeButtonFocusRequester = closeButtonFocusRequester,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}

@Composable
private fun MmsPhotoViewerContent(
    parts: List<ThreadMmsPart>,
    pagerState: PagerState,
    scale: Float,
    offset: Offset,
    onActivePageLoadedChanged: (Boolean) -> Unit,
    onTransform: (pan: Offset, zoom: Float) -> Unit,
    onDoubleTap: () -> Unit,
) {
    if (parts.size > 1) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = scale <= MIN_ZOOM_SCALE,
            key = { page -> "$page:${parts[page].partUri}" },
            modifier =
                Modifier
                    .fillMaxSize()
                    .testTag("mms_photo_viewer_pager"),
        ) { page ->
            val isCurrentPage = page == pagerState.currentPage
            MmsPhotoViewerPage(
                part = parts[page],
                scale = if (isCurrentPage) scale else MIN_ZOOM_SCALE,
                offset = if (isCurrentPage) offset else Offset.Zero,
                isCurrentPage = isCurrentPage,
                onLoadedStateChanged = { loaded ->
                    if (page == pagerState.currentPage) onActivePageLoadedChanged(loaded)
                },
                onTransform = { pan, zoom ->
                    if (page == pagerState.currentPage) onTransform(pan, zoom)
                },
                onDoubleTap = {
                    if (page == pagerState.currentPage) onDoubleTap()
                },
            )
        }
    } else {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .testTag("mms_photo_viewer_pager"),
        ) {
            MmsPhotoViewerPage(
                part = parts[0],
                scale = scale,
                offset = offset,
                isCurrentPage = true,
                onLoadedStateChanged = onActivePageLoadedChanged,
                onTransform = onTransform,
                onDoubleTap = onDoubleTap,
            )
        }
    }
}

@Composable
private fun MmsPhotoViewerPage(
    part: ThreadMmsPart,
    scale: Float,
    offset: Offset,
    isCurrentPage: Boolean,
    onLoadedStateChanged: (Boolean) -> Unit,
    onTransform: (pan: Offset, zoom: Float) -> Unit,
    onDoubleTap: () -> Unit,
) {
    val context = LocalContext.current
    val photoState by produceState<PhotoLoadState>(
        initialValue = PhotoLoadState.Loading,
        key1 = part.partUri.toString(),
    ) {
        val decoded =
            withContext(Dispatchers.IO) {
                decodeSampledLocalImage(
                    context = context,
                    uriString = part.partUri.toString(),
                    maxDimensionPx = MAX_LIGHTBOX_DIMENSION_PX,
                )
            }
        withContext(Dispatchers.Main.immediate) {
            value = if (decoded != null) PhotoLoadState.Loaded(decoded) else PhotoLoadState.Failed
        }
    }

    val currentScale by rememberUpdatedState(scale)
    val currentOnLoadedStateChanged by rememberUpdatedState(onLoadedStateChanged)
    val currentOnTransform by rememberUpdatedState(onTransform)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)

    LaunchedEffect(photoState, isCurrentPage) {
        if (isCurrentPage) {
            currentOnLoadedStateChanged(photoState is PhotoLoadState.Loaded)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (val current = photoState) {
            PhotoLoadState.Loading -> {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.inbox_photo_viewer_loading_cd),
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            PhotoLoadState.Failed -> {
                val loadFailedText = stringResource(R.string.inbox_photo_viewer_load_failed)
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Error,
                    message = loadFailedText,
                    icon = Icons.Outlined.BrokenImage,
                    iconContentDescription = loadFailedText,
                    containerColor = Color.Black,
                    contentColor = Color.White,
                    secondaryContentColor = Color.White.copy(alpha = 0.85f),
                    iconTint = Color.White.copy(alpha = 0.8f),
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                )
            }

            is PhotoLoadState.Loaded -> {
                Image(
                    bitmap = current.bitmap,
                    contentDescription = part.filename ?: stringResource(R.string.inbox_photo_viewer_default_cd),
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .pointerInput(part.partUri) {
                                MmsPhotoViewerHelpers.detectZoomAwareTransformGestures(
                                    scope = this,
                                    isZoomed = { currentScale > MIN_ZOOM_SCALE },
                                    onGesture = { pan, zoom -> currentOnTransform(pan, zoom) },
                                )
                            }.pointerInput(part.partUri) {
                                detectTapGestures(onDoubleTap = { currentOnDoubleTap() })
                            }.graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            ).then(
                                if (isCurrentPage) Modifier.testTag("mms_photo_viewer_image") else Modifier,
                            ),
                )
            }
        }
    }
}

@Composable
private fun MmsPhotoViewerPageNavButtons(
    canGoPrevious: Boolean,
    canGoNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    Box(modifier = modifier.padding(horizontal = 8.dp)) {
        Surface(
            color = if (canGoPrevious) mediaOverlay.container else Color.Black.copy(alpha = 0.25f),
            shape = CircleShape,
            modifier =
                Modifier
                    .align(Alignment.CenterStart)
                    .size(48.dp),
        ) {
            IconButton(
                onClick = onPrevious,
                enabled = canGoPrevious,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag("mms_photo_viewer_prev"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.inbox_photo_viewer_previous_cd),
                    tint = if (canGoPrevious) mediaOverlay.content else Color.White.copy(alpha = 0.35f),
                )
            }
        }

        Surface(
            color = if (canGoNext) mediaOverlay.container else Color.Black.copy(alpha = 0.25f),
            shape = CircleShape,
            modifier =
                Modifier
                    .align(Alignment.CenterEnd)
                    .size(48.dp),
        ) {
            IconButton(
                onClick = onNext,
                enabled = canGoNext,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag("mms_photo_viewer_next"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.inbox_photo_viewer_next_cd),
                    tint = if (canGoNext) mediaOverlay.content else Color.White.copy(alpha = 0.35f),
                )
            }
        }
    }
}

@Composable
private fun MmsPhotoViewerTopBar(
    title: String,
    pageCounterLabel: String?,
    onDismiss: () -> Unit,
    onShareClick: () -> Unit,
    onSaveClick: (() -> Unit)?,
    closeButtonFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(mediaOverlay.container)
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            color = mediaOverlay.container,
            shape = CircleShape,
            modifier = Modifier.size(48.dp),
        ) {
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .focusRequester(closeButtonFocusRequester)
                        .size(48.dp)
                        .testTag("mms_photo_viewer_close"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.inbox_photo_viewer_close_cd),
                    tint = mediaOverlay.content,
                )
            }
        }

        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = mediaOverlay.content,
                modifier = Modifier.semantics { heading() },
            )
            if (pageCounterLabel != null) {
                Text(
                    text = pageCounterLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = mediaOverlay.content,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("mms_photo_viewer_counter"),
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onSaveClick != null) {
                Surface(
                    color = mediaOverlay.container,
                    shape = CircleShape,
                    modifier = Modifier.size(48.dp),
                ) {
                    IconButton(
                        onClick = onSaveClick,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("mms_photo_viewer_save"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = stringResource(R.string.inbox_photo_viewer_save_cd),
                            tint = mediaOverlay.content,
                        )
                    }
                }
            }
            Surface(
                color = mediaOverlay.container,
                shape = CircleShape,
                modifier = Modifier.size(48.dp),
            ) {
                IconButton(
                    onClick = onShareClick,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("mms_photo_viewer_share"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = stringResource(R.string.inbox_photo_viewer_share_cd),
                        tint = mediaOverlay.content,
                    )
                }
            }
        }
    }
}

@Composable
private fun MmsPhotoViewerBottomControls(
    scale: Float,
    onZoomOut: () -> Unit,
    onResetZoom: () -> Unit,
    onZoomIn: () -> Unit,
    onPanLeft: () -> Unit,
    onPanUp: () -> Unit,
    onPanDown: () -> Unit,
    onPanRight: () -> Unit,
    closeButtonFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    val isZoomed = scale > MIN_ZOOM_SCALE
    val canZoomIn = scale < MAX_ZOOM_SCALE
    val zoomFocusController =
        rememberLightboxZoomFocusController(
            isZoomed = isZoomed,
            canZoomIn = canZoomIn,
            closeButtonFocusRequester = closeButtonFocusRequester,
        )
    Surface(
        color = mediaOverlay.container,
        shape = MaterialTheme.shapes.extraLarge,
        modifier =
            modifier
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .testTag("mms_photo_viewer_zoom_controls"),
    ) {
        Row(
            modifier =
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onZoomOut,
                enabled = isZoomed,
                modifier =
                    Modifier
                        .focusRequester(zoomFocusController.zoomOutFocusRequester)
                        .onFocusChanged { zoomFocusController.onFocusChanged(LightboxZoomControl.ZoomOut, it.isFocused) }
                        .size(48.dp)
                        .testTag("mms_photo_viewer_zoom_out"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ZoomOut,
                    contentDescription = stringResource(R.string.inbox_photo_viewer_zoom_out_cd),
                    tint = if (isZoomed) Color.White else Color.White.copy(alpha = 0.38f),
                )
            }

            Text(
                text = formatZoomPercentage(scale),
                style = MaterialTheme.typography.labelLarge,
                color = mediaOverlay.content,
                modifier =
                    Modifier
                        .padding(horizontal = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("mms_photo_viewer_zoom_level"),
            )

            IconButton(
                onClick = onResetZoom,
                enabled = isZoomed,
                modifier =
                    Modifier
                        .focusRequester(zoomFocusController.resetZoomFocusRequester)
                        .onFocusChanged { zoomFocusController.onFocusChanged(LightboxZoomControl.ResetZoom, it.isFocused) }
                        .size(48.dp)
                        .testTag("mms_photo_viewer_zoom_reset"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CenterFocusStrong,
                    contentDescription = stringResource(R.string.inbox_photo_viewer_reset_zoom_cd),
                    tint = if (isZoomed) Color.White else Color.White.copy(alpha = 0.38f),
                )
            }

            IconButton(
                onClick = onZoomIn,
                enabled = canZoomIn,
                modifier =
                    Modifier
                        .focusRequester(zoomFocusController.zoomInFocusRequester)
                        .onFocusChanged { zoomFocusController.onFocusChanged(LightboxZoomControl.ZoomIn, it.isFocused) }
                        .size(48.dp)
                        .testTag("mms_photo_viewer_zoom_in"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ZoomIn,
                    contentDescription = stringResource(R.string.inbox_photo_viewer_zoom_in_cd),
                    tint = if (canZoomIn) Color.White else Color.White.copy(alpha = 0.38f),
                )
            }

            if (isZoomed) {
                IconButton(
                    onClick = onPanLeft,
                    modifier =
                        Modifier
                            .focusRequester(zoomFocusController.panLeftFocusRequester)
                            .onFocusChanged { zoomFocusController.onFocusChanged(LightboxZoomControl.PanLeft, it.isFocused) }
                            .size(48.dp)
                            .testTag("mms_photo_viewer_pan_left"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = stringResource(R.string.inbox_photo_viewer_pan_left_cd),
                        tint = Color.White,
                    )
                }
                IconButton(
                    onClick = onPanUp,
                    modifier =
                        Modifier
                            .focusRequester(zoomFocusController.panUpFocusRequester)
                            .onFocusChanged { zoomFocusController.onFocusChanged(LightboxZoomControl.PanUp, it.isFocused) }
                            .size(48.dp)
                            .testTag("mms_photo_viewer_pan_up"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.inbox_photo_viewer_pan_up_cd),
                        tint = Color.White,
                    )
                }
                IconButton(
                    onClick = onPanDown,
                    modifier =
                        Modifier
                            .focusRequester(zoomFocusController.panDownFocusRequester)
                            .onFocusChanged { zoomFocusController.onFocusChanged(LightboxZoomControl.PanDown, it.isFocused) }
                            .size(48.dp)
                            .testTag("mms_photo_viewer_pan_down"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.inbox_photo_viewer_pan_down_cd),
                        tint = Color.White,
                    )
                }
                IconButton(
                    onClick = onPanRight,
                    modifier =
                        Modifier
                            .focusRequester(zoomFocusController.panRightFocusRequester)
                            .onFocusChanged { zoomFocusController.onFocusChanged(LightboxZoomControl.PanRight, it.isFocused) }
                            .size(48.dp)
                            .testTag("mms_photo_viewer_pan_right"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = stringResource(R.string.inbox_photo_viewer_pan_right_cd),
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

private object MmsPhotoViewerHelpers {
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

    fun computeTransform(
        scale: Float,
        offset: Offset,
        pan: Offset,
        zoom: Float,
        viewportSize: IntSize,
    ): Pair<Float, Offset> {
        val nextScale = (scale * zoom).coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)
        val nextOffset =
            if (nextScale > MIN_ZOOM_SCALE) {
                clampZoomOffset(offset + pan, nextScale, viewportSize)
            } else {
                Offset.Zero
            }
        return nextScale to nextOffset
    }

    fun nextDoubleTapScale(currentScale: Float): Float = if (currentScale > MIN_ZOOM_SCALE) MIN_ZOOM_SCALE else DOUBLE_TAP_ZOOM_SCALE

    fun formatPageCounter(
        currentPage: Int,
        totalPages: Int,
    ): String? = if (totalPages > 1) "${currentPage + 1} / $totalPages" else null

    @Suppress("LongParameterList")
    fun handlePhotoViewerKeyEvent(
        event: KeyEvent,
        isLoaded: Boolean,
        isZoomed: Boolean,
        canGoPrevious: Boolean = false,
        canGoNext: Boolean = false,
        onZoomIn: () -> Unit,
        onZoomOut: () -> Unit,
        onResetZoom: () -> Unit,
        onPan: (dxSign: Float, dySign: Float) -> Unit,
        onPreviousPage: () -> Unit = {},
        onNextPage: () -> Unit = {},
    ): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val key = event.key
        if (!isZoomed && handleUnzoomedPagingKey(key, canGoPrevious, canGoNext, onPreviousPage, onNextPage)) {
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
        val panDelta = PAN_KEY_DELTAS[key]
        return if (panDelta != null && isZoomed) {
            onPan(panDelta.first, panDelta.second)
            true
        } else {
            false
        }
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
}

/**
 * Exports an MMS part to an opaque `FileProvider` cache slot on [Dispatchers.IO] and launches
 * `Intent.ACTION_VIEW` or `Intent.ACTION_SEND` on [Dispatchers.Main.immediate].
 *
 * Returns `null` on success, or a plain-language user error message when the part cannot be read
 * or no installed viewer/share app handles the MIME type.
 */
internal suspend fun launchMmsMediaWithFileProvider(
    context: Context,
    part: ThreadMmsPart,
    action: MmsMediaAction,
    stagingStore: MmsPduStagingStore = MmsPduStagingStore(context),
): String? {
    val normalizedMime = MmsPduStagingStore.normalizeBaseMimeType(part.contentType)
    if (normalizedMime !in MmsPduStagingStore.ALLOWED_EXTERNAL_MEDIA_MIME_TYPES) {
        return context.getString(R.string.inbox_media_error_unsupported_type)
    }
    if (action == MmsMediaAction.SAVE) {
        return when (val result = saveMmsMediaToDevice(context, part)) {
            is MmsMediaSaveResult.Success -> null
            is MmsMediaSaveResult.Error -> result.message
        }
    }

    val exported =
        try {
            withContext(Dispatchers.IO) {
                val slot = stagingStore.exportMediaPart(sourceUri = part.partUri, mimeType = normalizedMime)
                runCatching { WorkManagerMmsStagedFilePruneScheduler(context).scheduleOrphanPrune() }
                slot
            }
        } catch (_: IOException) {
            return context.getString(R.string.inbox_media_error_file_unavailable)
        } catch (_: SecurityException) {
            return context.getString(R.string.inbox_media_error_access_denied)
        } catch (_: IllegalArgumentException) {
            return context.getString(R.string.inbox_media_error_open_generic)
        }

    val intent = buildMmsMediaLaunchIntent(context, part, exported.contentUri, normalizedMime, action)
    return withContext(Dispatchers.Main.immediate) {
        try {
            context.startActivity(intent)
            null
        } catch (_: ActivityNotFoundException) {
            if (action == MmsMediaAction.SHARE) {
                context.getString(R.string.inbox_media_error_no_share_app)
            } else {
                context.getString(
                    R.string.inbox_media_error_no_viewer_app_format,
                    friendlyMediaTypeLabel(normalizedMime, context),
                )
            }
        } catch (_: SecurityException) {
            context.getString(R.string.inbox_media_error_external_app_denied)
        }
    }
}

internal fun buildMmsMediaLaunchIntent(
    context: Context,
    part: ThreadMmsPart,
    contentUri: Uri,
    normalizedMime: String,
    action: MmsMediaAction,
): Intent =
    when (action) {
        MmsMediaAction.VIEW,
        MmsMediaAction.SAVE,
        ->
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, normalizedMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }

        MmsMediaAction.SHARE -> {
            val sendIntent =
                Intent(Intent.ACTION_SEND).apply {
                    type = normalizedMime
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    clipData = ClipData.newRawUri(part.filename ?: "photo", contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            val chooserTitle = context.getString(R.string.inbox_photo_viewer_share_chooser_title)
            Intent.createChooser(sendIntent, chooserTitle).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }
    }

internal fun friendlyMediaTypeLabel(
    normalizedMimeType: String,
    context: Context? = null,
): String =
    when {
        normalizedMimeType.startsWith("video/") ->
            context?.getString(R.string.inbox_media_type_video) ?: "video"
        normalizedMimeType == "text/x-vcard" || normalizedMimeType == "text/vcard" ->
            context?.getString(R.string.inbox_media_type_contact_card) ?: "contact card"
        normalizedMimeType == "application/pdf" ->
            context?.getString(R.string.inbox_media_type_pdf) ?: "PDF"
        normalizedMimeType.startsWith("audio/") ->
            context?.getString(R.string.inbox_media_type_audio) ?: "audio"
        normalizedMimeType.startsWith("image/") ->
            context?.getString(R.string.inbox_media_type_photo) ?: "photo"
        else ->
            context?.getString(R.string.inbox_media_type_file) ?: "file"
    }

private val PAN_KEY_DELTAS =
    mapOf(
        Key.DirectionUp to (0f to 1f),
        Key.DirectionDown to (0f to -1f),
        Key.DirectionLeft to (1f to 0f),
        Key.DirectionRight to (-1f to 0f),
    )
private const val MAX_LIGHTBOX_DIMENSION_PX = 2048
private const val MIN_PAN_STEP_PX = 48f
private const val PAN_STEP_FRACTION = 0.15f
