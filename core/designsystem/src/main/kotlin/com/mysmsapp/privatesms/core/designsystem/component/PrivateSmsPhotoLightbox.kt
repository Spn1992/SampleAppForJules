package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Loaded image handle returned by a [PrivateSmsPhotoLightbox] page loader.
 *
 * Callers backed by native resources (such as decrypted Private Vault bitmaps) can provide
 * [onRelease] to deterministically recycle native memory on page reload, page change, dialog
 * dismissal, or vault lock.
 */
class PhotoLightboxLoadedImage(
    val imageBitmap: ImageBitmap,
    private val onRelease: () -> Unit = {},
) {
    fun release() {
        onRelease()
    }
}

/**
 * Localized labels and accessibility content descriptions for [PrivateSmsPhotoLightbox].
 */
data class PhotoLightboxLabels(
    val closeContentDescription: String,
    val loadingContentDescription: String,
    val loadFailedMessage: String,
    val previousContentDescription: String,
    val nextContentDescription: String,
    val zoomInContentDescription: String,
    val zoomOutContentDescription: String,
    val resetZoomContentDescription: String,
    val panLeftContentDescription: String,
    val panUpContentDescription: String,
    val panDownContentDescription: String,
    val panRightContentDescription: String,
    val retryActionLabel: String? = null,
)

@Composable
fun defaultPhotoLightboxLabels(retryActionLabel: String? = null): PhotoLightboxLabels =
    PhotoLightboxLabels(
        closeContentDescription = stringResource(R.string.photo_lightbox_close_cd),
        loadingContentDescription = stringResource(R.string.photo_lightbox_loading_cd),
        loadFailedMessage = stringResource(R.string.photo_lightbox_load_failed),
        previousContentDescription = stringResource(R.string.photo_lightbox_previous_cd),
        nextContentDescription = stringResource(R.string.photo_lightbox_next_cd),
        zoomInContentDescription = stringResource(R.string.photo_lightbox_zoom_in_cd),
        zoomOutContentDescription = stringResource(R.string.photo_lightbox_zoom_out_cd),
        resetZoomContentDescription = stringResource(R.string.photo_lightbox_reset_zoom_cd),
        panLeftContentDescription = stringResource(R.string.photo_lightbox_pan_left_cd),
        panUpContentDescription = stringResource(R.string.photo_lightbox_pan_up_cd),
        panDownContentDescription = stringResource(R.string.photo_lightbox_pan_down_cd),
        panRightContentDescription = stringResource(R.string.photo_lightbox_pan_right_cd),
        retryActionLabel = retryActionLabel,
    )

private sealed interface PhotoLightboxLoadState {
    val isLoaded: Boolean get() = false
    val loadedSize: IntSize get() = IntSize.Zero

    fun releaseIfLoaded() = Unit

    data object Loading : PhotoLightboxLoadState

    data class Loaded(
        val image: PhotoLightboxLoadedImage,
    ) : PhotoLightboxLoadState {
        override val isLoaded: Boolean get() = true
        override val loadedSize: IntSize
            get() = IntSize(image.imageBitmap.width, image.imageBitmap.height)

        override fun releaseIfLoaded() {
            image.release()
        }
    }

    data object Failed : PhotoLightboxLoadState

    companion object {
        suspend fun <T> loadSafely(
            item: T,
            loader: suspend (item: T) -> PhotoLightboxLoadedImage?,
        ): PhotoLightboxLoadedImage? =
            try {
                withContext(Dispatchers.IO) {
                    loader(item)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: OutOfMemoryError) {
                null
            } catch (_: RuntimeException) {
                null
            }
    }
}

/**
 * Shared full-screen accessible photo lightbox built on [MySmsModalDialog].
 *
 * Supports multi-photo horizontal swipe paging with zoom-aware swipe locking, pinch/double-tap
 * zoom, pan controls, 48dp minimum touch targets, visible focus rings, deterministic focus rescue
 * across page and zoom boundaries, WCAG 2.2 SC 2.1.4 modifier-gated keyboard zoom shortcuts,
 * configurable [securePolicy] and [maxZoomScale], customizable [topBarActions], and deterministic
 * image resource cleanup via [PhotoLightboxLoadedImage.release].
 */
@Composable
fun <T> PrivateSmsPhotoLightbox(
    items: List<T>,
    itemKey: (index: Int, item: T) -> String,
    itemTitle: @Composable (item: T) -> String,
    itemContentDescription: @Composable (item: T) -> String,
    loadPageImage: suspend (item: T) -> PhotoLightboxLoadedImage?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    initialIndex: Int = 0,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    maxZoomScale: Float = PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE,
    testTagPrefix: String = "photo_lightbox",
    labels: PhotoLightboxLabels = defaultPhotoLightboxLabels(),
    enableDirectionalArrowNavigation: Boolean = false,
    onUserInteraction: () -> Unit = {},
    pageCounterFormatter: (@Composable (currentPage: Int, totalPages: Int) -> String)? = null,
    topBarActions: (@Composable RowScope.(activeItem: T) -> Unit)? = null,
    userScrollEnabled: Boolean = true,
    gesturesEnabled: Boolean = true,
    showZoomControls: Boolean = true,
    onActivePageChanged: ((index: Int, item: T) -> Unit)? = null,
    pageOverlay: (@Composable BoxScope.(activeItem: T, imageSize: IntSize, viewportSize: IntSize) -> Unit)? = null,
    bottomOverlay: (@Composable BoxScope.(activeItem: T) -> Unit)? = null,
    onActivePageLoadedChanged: ((Boolean) -> Unit)? = null,
) {
    if (items.isEmpty()) return

    val clampedInitial = initialIndex.coerceIn(0, items.lastIndex)
    val pagerState = rememberPagerState(initialPage = clampedInitial, pageCount = { items.size })
    val coroutineScope = rememberCoroutineScope()
    val closeButtonFocusRequester = remember { FocusRequester() }
    val activeIndex = pagerState.currentPage.coerceIn(0, items.lastIndex)
    val activeItem = items[activeIndex]
    val activeKey = itemKey(activeIndex, activeItem)
    val hasMultiplePhotos = items.size > 1
    val canGoPrevious = hasMultiplePhotos && pagerState.currentPage > 0
    val canGoNext = hasMultiplePhotos && pagerState.currentPage < items.lastIndex
    val navFocusController =
        rememberLightboxNavFocusController(
            canGoPrevious = canGoPrevious,
            canGoNext = canGoNext,
            closeButtonFocusRequester = closeButtonFocusRequester,
        )

    var scale by remember(pagerState.currentPage, activeKey) { mutableFloatStateOf(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE) }
    var offset by remember(pagerState.currentPage, activeKey) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var activePageLoaded by remember(pagerState.currentPage, activeKey) { mutableStateOf(false) }
    var activeImageSize by remember(pagerState.currentPage, activeKey) { mutableStateOf(IntSize.Zero) }

    val latestOnUserInteraction by rememberUpdatedState(onUserInteraction)
    val latestOnActivePageChanged by rememberUpdatedState(onActivePageChanged)
    val latestOnActivePageLoadedChanged by rememberUpdatedState(onActivePageLoadedChanged)

    LaunchedEffect(activeIndex, activeItem) {
        latestOnActivePageChanged?.invoke(activeIndex, activeItem)
    }

    LaunchedEffect(activePageLoaded) {
        latestOnActivePageLoadedChanged?.invoke(activePageLoaded)
    }

    LaunchedEffect(gesturesEnabled) {
        if (!gesturesEnabled) {
            scale = PHOTO_LIGHTBOX_MIN_ZOOM_SCALE
            offset = Offset.Zero
        }
    }

    val updateZoom: (Float) -> Unit = { targetScale ->
        latestOnUserInteraction()
        val (clampedScale, clampedOffset) =
            applyPhotoLightboxZoomScale(
                nextScale = targetScale,
                currentOffset = offset,
                viewportSize = viewportSize,
                maxZoomScale = maxZoomScale,
            )
        scale = clampedScale
        offset = clampedOffset
    }
    val zoomIn: () -> Unit = {
        updateZoom(stepPhotoLightboxZoomScale(scale, PHOTO_LIGHTBOX_ZOOM_STEP, maxZoomScale))
    }
    val zoomOut: () -> Unit = {
        updateZoom(stepPhotoLightboxZoomScale(scale, -PHOTO_LIGHTBOX_ZOOM_STEP, maxZoomScale))
    }
    val resetZoom: () -> Unit = { updateZoom(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE) }
    val panStepX = max(PHOTO_LIGHTBOX_MIN_PAN_STEP_PX, viewportSize.width * PHOTO_LIGHTBOX_PAN_STEP_FRACTION)
    val panStepY = max(PHOTO_LIGHTBOX_MIN_PAN_STEP_PX, viewportSize.height * PHOTO_LIGHTBOX_PAN_STEP_FRACTION)
    val panBy: (Float, Float) -> Unit = { dx, dy ->
        latestOnUserInteraction()
        offset = panPhotoLightboxZoomOffset(offset, dx, dy, scale, viewportSize)
    }
    val goToPageOffset: (Int) -> Unit = { delta ->
        val target = pagerState.currentPage + delta
        if (target in items.indices) {
            latestOnUserInteraction()
            coroutineScope.launch { pagerState.animateScrollToPage(target) }
        }
    }

    LaunchedEffect(Unit) {
        latestOnUserInteraction()
    }

    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != clampedInitial) {
            latestOnUserInteraction()
        }
    }

    val keyHandler: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { event ->
        handlePhotoLightboxKeyEvent(
            event = event,
            isLoaded = activePageLoaded,
            isZoomed = scale > PHOTO_LIGHTBOX_MIN_ZOOM_SCALE,
            canGoPrevious = canGoPrevious,
            canGoNext = canGoNext,
            enableDirectionalArrowNavigation = enableDirectionalArrowNavigation,
            onZoomIn = zoomIn,
            onZoomOut = zoomOut,
            onResetZoom = resetZoom,
            onPan = { dxSign, dySign -> panBy(dxSign * panStepX, dySign * panStepY) },
            onPreviousPage = { goToPageOffset(-1) },
            onNextPage = { goToPageOffset(1) },
        )
    }
    val dialogModifier =
        if (enableDirectionalArrowNavigation) {
            modifier.onPreviewKeyEvent(keyHandler)
        } else {
            modifier.onKeyEvent(keyHandler)
        }

    MySmsModalDialog(
        onDismissRequest = {
            latestOnUserInteraction()
            onDismiss()
        },
        fullScreen = true,
        securePolicy = securePolicy,
        containerColor = Color.Black,
        contentColor = Color.White,
        testTag = "${testTagPrefix}_dialog",
        modifier = dialogModifier,
    ) {
        val containerFocusRequester = remember { FocusRequester() }
        val inputModeManager = LocalInputModeManager.current
        LaunchedEffect(inputModeManager.inputMode) {
            if (inputModeManager.inputMode == InputMode.Touch) {
                runCatching { containerFocusRequester.requestFocus() }.let {}
            }
        }
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .onSizeChanged { viewportSize = it }
                    .focusRequester(containerFocusRequester)
                    .focusable()
                    .semantics { isTraversalGroup = true },
        ) {
            PhotoLightboxPagerContent(
                items = items,
                itemKey = itemKey,
                itemContentDescription = itemContentDescription,
                pagerState = pagerState,
                scale = scale,
                offset = offset,
                userScrollEnabled = userScrollEnabled,
                gesturesEnabled = gesturesEnabled,
                testTagPrefix = testTagPrefix,
                labels = labels,
                loadPageImage = loadPageImage,
                onUserInteraction = { latestOnUserInteraction() },
                onActivePageLoadedChanged = { loaded, imageSize ->
                    activePageLoaded = loaded
                    activeImageSize = imageSize
                },
                onTransform = { pan, zoom ->
                    latestOnUserInteraction()
                    val (nextScale, nextOffset) =
                        computePhotoLightboxTransform(
                            scale = scale,
                            offset = offset,
                            pan = pan,
                            zoom = zoom,
                            viewportSize = viewportSize,
                            maxZoomScale = maxZoomScale,
                        )
                    scale = nextScale
                    offset = nextOffset
                },
                onDoubleTap = {
                    updateZoom(nextPhotoLightboxDoubleTapScale(scale, maxZoomScale))
                },
                modifier =
                    Modifier.semantics {
                        isTraversalGroup = true
                        traversalIndex = 1f
                    },
            )

            PhotoLightboxOverlayChrome(
                activeItem = activeItem,
                activePageLoaded = activePageLoaded,
                activeImageSize = activeImageSize,
                viewportSize = viewportSize,
                hasMultiplePhotos = hasMultiplePhotos,
                userScrollEnabled = userScrollEnabled,
                canGoPrevious = canGoPrevious,
                canGoNext = canGoNext,
                currentPage = pagerState.currentPage,
                totalPages = items.size,
                scale = scale,
                maxZoomScale = maxZoomScale,
                showZoomControls = showZoomControls,
                testTagPrefix = testTagPrefix,
                labels = labels,
                navFocusController = navFocusController,
                closeButtonFocusRequester = closeButtonFocusRequester,
                itemTitle = itemTitle,
                pageCounterFormatter = pageCounterFormatter,
                topBarActions = topBarActions,
                pageOverlay = pageOverlay,
                bottomOverlay = bottomOverlay,
                onDismiss = {
                    latestOnUserInteraction()
                    onDismiss()
                },
                onPrevious = { goToPageOffset(-1) },
                onNext = { goToPageOffset(1) },
                onZoomOut = zoomOut,
                onResetZoom = resetZoom,
                onZoomIn = zoomIn,
                onPan = { dxSign, dySign -> panBy(dxSign * panStepX, dySign * panStepY) },
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun <T> BoxScope.PhotoLightboxOverlayChrome(
    activeItem: T,
    activePageLoaded: Boolean,
    activeImageSize: IntSize,
    viewportSize: IntSize,
    hasMultiplePhotos: Boolean,
    userScrollEnabled: Boolean,
    canGoPrevious: Boolean,
    canGoNext: Boolean,
    currentPage: Int,
    totalPages: Int,
    scale: Float,
    maxZoomScale: Float,
    showZoomControls: Boolean,
    testTagPrefix: String,
    labels: PhotoLightboxLabels,
    navFocusController: LightboxNavFocusController,
    closeButtonFocusRequester: FocusRequester,
    itemTitle: @Composable (item: T) -> String,
    pageCounterFormatter: (@Composable (currentPage: Int, totalPages: Int) -> String)?,
    topBarActions: (@Composable RowScope.(activeItem: T) -> Unit)?,
    pageOverlay: (@Composable BoxScope.(activeItem: T, imageSize: IntSize, viewportSize: IntSize) -> Unit)?,
    bottomOverlay: (@Composable BoxScope.(activeItem: T) -> Unit)?,
    onDismiss: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onZoomOut: () -> Unit,
    onResetZoom: () -> Unit,
    onZoomIn: () -> Unit,
    onPan: (dxSign: Float, dySign: Float) -> Unit,
) {
    if (activePageLoaded && pageOverlay != null) {
        pageOverlay(activeItem, activeImageSize, viewportSize)
    }

    if (hasMultiplePhotos && userScrollEnabled) {
        PhotoLightboxPageNavButtons(
            canGoPrevious = canGoPrevious,
            canGoNext = canGoNext,
            onPrevious = onPrevious,
            onNext = onNext,
            testTagPrefix = testTagPrefix,
            labels = labels,
            navFocusController = navFocusController,
            modifier =
                Modifier
                    .fillMaxSize()
                    .semantics {
                        isTraversalGroup = true
                        traversalIndex = 2f
                    },
        )
    }

    val pageCounterLabel =
        if (hasMultiplePhotos) {
            pageCounterFormatter?.invoke(currentPage, totalPages)
                ?: formatPhotoLightboxPageCounter(currentPage, totalPages)
        } else {
            null
        }
    PhotoLightboxTopBar(
        title = itemTitle(activeItem),
        pageCounterLabel = pageCounterLabel,
        onDismiss = onDismiss,
        testTagPrefix = testTagPrefix,
        closeContentDescription = labels.closeContentDescription,
        closeButtonFocusRequester = closeButtonFocusRequester,
        actions = topBarActions?.let { actionsSlot -> { actionsSlot(activeItem) } },
        modifier =
            Modifier
                .align(Alignment.TopCenter)
                .semantics {
                    isTraversalGroup = true
                    traversalIndex = 0f
                },
    )

    val showBottomZoomControls = activePageLoaded && showZoomControls
    if (bottomOverlay != null || showBottomZoomControls) {
        Box(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .semantics {
                        isTraversalGroup = true
                        traversalIndex = 3f
                    },
        ) {
            if (bottomOverlay != null && showBottomZoomControls) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    PhotoLightboxBottomControls(
                        scale = scale,
                        maxZoomScale = maxZoomScale,
                        onZoomOut = onZoomOut,
                        onResetZoom = onResetZoom,
                        onZoomIn = onZoomIn,
                        onPanLeft = { onPan(1f, 0f) },
                        onPanUp = { onPan(0f, 1f) },
                        onPanDown = { onPan(0f, -1f) },
                        onPanRight = { onPan(-1f, 0f) },
                        testTagPrefix = testTagPrefix,
                        labels = labels,
                        closeButtonFocusRequester = closeButtonFocusRequester,
                        applyNavigationBarsPadding = false,
                    )
                    Box(modifier = Modifier.fillMaxWidth()) {
                        bottomOverlay(activeItem)
                    }
                }
            } else if (bottomOverlay != null) {
                bottomOverlay(activeItem)
            } else {
                PhotoLightboxBottomControls(
                    scale = scale,
                    maxZoomScale = maxZoomScale,
                    onZoomOut = onZoomOut,
                    onResetZoom = onResetZoom,
                    onZoomIn = onZoomIn,
                    onPanLeft = { onPan(1f, 0f) },
                    onPanUp = { onPan(0f, 1f) },
                    onPanDown = { onPan(0f, -1f) },
                    onPanRight = { onPan(-1f, 0f) },
                    testTagPrefix = testTagPrefix,
                    labels = labels,
                    closeButtonFocusRequester = closeButtonFocusRequester,
                )
            }
        }
    }
}

@Composable
private fun <T> PhotoLightboxPagerContent(
    items: List<T>,
    itemKey: (index: Int, item: T) -> String,
    itemContentDescription: @Composable (item: T) -> String,
    pagerState: PagerState,
    scale: Float,
    offset: Offset,
    userScrollEnabled: Boolean,
    gesturesEnabled: Boolean,
    testTagPrefix: String,
    labels: PhotoLightboxLabels,
    loadPageImage: suspend (item: T) -> PhotoLightboxLoadedImage?,
    onUserInteraction: () -> Unit,
    onActivePageLoadedChanged: (Boolean, IntSize) -> Unit,
    onTransform: (pan: Offset, zoom: Float) -> Unit,
    onDoubleTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.size > 1) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = userScrollEnabled && scale <= PHOTO_LIGHTBOX_MIN_ZOOM_SCALE,
            key = { page -> itemKey(page, items[page]) },
            modifier =
                modifier
                    .fillMaxSize()
                    .testTag("${testTagPrefix}_pager"),
        ) { page ->
            val isCurrentPage = page == pagerState.currentPage
            val pageItem = items[page]
            PhotoLightboxPage(
                item = pageItem,
                pageKey = itemKey(page, pageItem),
                contentDescription = itemContentDescription(pageItem),
                scale = if (isCurrentPage) scale else PHOTO_LIGHTBOX_MIN_ZOOM_SCALE,
                offset = if (isCurrentPage) offset else Offset.Zero,
                isCurrentPage = isCurrentPage,
                gesturesEnabled = gesturesEnabled,
                testTagPrefix = testTagPrefix,
                labels = labels,
                loadPageImage = loadPageImage,
                onUserInteraction = onUserInteraction,
                onLoadedStateChanged = { loaded, imageSize ->
                    if (page == pagerState.currentPage) onActivePageLoadedChanged(loaded, imageSize)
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
                modifier
                    .fillMaxSize()
                    .testTag("${testTagPrefix}_pager"),
        ) {
            val singleItem = items[0]
            PhotoLightboxPage(
                item = singleItem,
                pageKey = itemKey(0, singleItem),
                contentDescription = itemContentDescription(singleItem),
                scale = scale,
                offset = offset,
                isCurrentPage = true,
                gesturesEnabled = gesturesEnabled,
                testTagPrefix = testTagPrefix,
                labels = labels,
                loadPageImage = loadPageImage,
                onUserInteraction = onUserInteraction,
                onLoadedStateChanged = onActivePageLoadedChanged,
                onTransform = onTransform,
                onDoubleTap = onDoubleTap,
            )
        }
    }
}

@Composable
private fun <T> PhotoLightboxPage(
    item: T,
    pageKey: String,
    contentDescription: String,
    scale: Float,
    offset: Offset,
    isCurrentPage: Boolean,
    gesturesEnabled: Boolean,
    testTagPrefix: String,
    labels: PhotoLightboxLabels,
    loadPageImage: suspend (item: T) -> PhotoLightboxLoadedImage?,
    onUserInteraction: () -> Unit,
    onLoadedStateChanged: (Boolean, IntSize) -> Unit,
    onTransform: (pan: Offset, zoom: Float) -> Unit,
    onDoubleTap: () -> Unit,
) {
    var retryAttempt by remember(pageKey) { mutableIntStateOf(0) }
    var photoState by remember(pageKey) { mutableStateOf<PhotoLightboxLoadState>(PhotoLightboxLoadState.Loading) }
    val latestLoader by rememberUpdatedState(loadPageImage)
    val currentOnUserInteraction by rememberUpdatedState(onUserInteraction)

    LaunchedEffect(pageKey, item, retryAttempt) {
        val previous = photoState
        photoState = PhotoLightboxLoadState.Loading
        previous.releaseIfLoaded()

        val loaded = PhotoLightboxLoadState.loadSafely(item, latestLoader)
        if (!isActive) {
            loaded?.release()
            return@LaunchedEffect
        }
        try {
            withContext(Dispatchers.Main.immediate) {
                photoState =
                    if (loaded != null) {
                        PhotoLightboxLoadState.Loaded(loaded)
                    } else {
                        PhotoLightboxLoadState.Failed
                    }
            }
        } catch (cancel: CancellationException) {
            loaded?.release()
            throw cancel
        }
    }

    DisposableEffect(pageKey) {
        onDispose {
            val previous = photoState
            photoState = PhotoLightboxLoadState.Loading
            previous.releaseIfLoaded()
        }
    }

    val currentScale by rememberUpdatedState(scale)
    val currentOnLoadedStateChanged by rememberUpdatedState(onLoadedStateChanged)
    val currentOnTransform by rememberUpdatedState(onTransform)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)

    LaunchedEffect(photoState, isCurrentPage) {
        if (isCurrentPage) {
            currentOnLoadedStateChanged(photoState.isLoaded, photoState.loadedSize)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (val current = photoState) {
            PhotoLightboxLoadState.Loading -> {
                AccessibleProgressIndicator(
                    contentDescription = labels.loadingContentDescription,
                    color = Color.White,
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .testTag("${testTagPrefix}_loading"),
                )
            }

            PhotoLightboxLoadState.Failed -> {
                val retryLabel = labels.retryActionLabel
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Error,
                    message = labels.loadFailedMessage,
                    icon = Icons.Outlined.BrokenImage,
                    iconContentDescription = labels.loadFailedMessage,
                    containerColor = Color.Black,
                    contentColor = Color.White,
                    secondaryContentColor = Color.White.copy(alpha = 0.85f),
                    iconTint = Color.White.copy(alpha = 0.8f),
                    actionLabel = retryLabel,
                    onActionClick =
                        if (retryLabel != null) {
                            {
                                currentOnUserInteraction()
                                retryAttempt++
                            }
                        } else {
                            null
                        },
                    actionTestTag = if (retryLabel != null) "${testTagPrefix}_retry_btn" else null,
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .padding(24.dp)
                            .testTag("${testTagPrefix}_error"),
                )
            }

            is PhotoLightboxLoadState.Loaded -> {
                Image(
                    bitmap = current.image.imageBitmap,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .let { base ->
                                if (gesturesEnabled) {
                                    base
                                        .pointerInput(pageKey, gesturesEnabled) {
                                            detectZoomAwareTransformGestures(
                                                scope = this,
                                                isZoomed = { currentScale > PHOTO_LIGHTBOX_MIN_ZOOM_SCALE },
                                                onGesture = { pan, zoom -> currentOnTransform(pan, zoom) },
                                            )
                                        }.pointerInput(pageKey, gesturesEnabled) {
                                            detectTapGestures(onDoubleTap = { currentOnDoubleTap() })
                                        }
                                } else {
                                    base
                                }
                            }.graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            ).then(
                                if (isCurrentPage) Modifier.testTag("${testTagPrefix}_image") else Modifier,
                            ),
                )
            }
        }
    }
}

@Composable
private fun PhotoLightboxTopBar(
    title: String,
    pageCounterLabel: String?,
    onDismiss: () -> Unit,
    testTagPrefix: String,
    closeContentDescription: String,
    closeButtonFocusRequester: FocusRequester,
    actions: (@Composable RowScope.() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    val fontScale = LocalDensity.current.fontScale

    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxWidth()
                .background(mediaOverlay.container)
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        LaunchedEffect(Unit) {
            runCatching { closeButtonFocusRequester.requestFocus() }.let {}
        }
        val reflow =
            actions != null &&
                shouldReflowAdaptiveLayout(
                    maxWidth = maxWidth,
                    fontScale = fontScale,
                )
        if (reflow) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PhotoLightboxTopBarHeaderRow(
                    title = title,
                    pageCounterLabel = pageCounterLabel,
                    onDismiss = onDismiss,
                    testTagPrefix = testTagPrefix,
                    closeContentDescription = closeContentDescription,
                    closeButtonFocusRequester = closeButtonFocusRequester,
                    titleEndPadding = 0.dp,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    actions()
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (actions != null) Arrangement.SpaceBetween else Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhotoLightboxTopBarHeaderRow(
                    title = title,
                    pageCounterLabel = pageCounterLabel,
                    onDismiss = onDismiss,
                    testTagPrefix = testTagPrefix,
                    closeContentDescription = closeContentDescription,
                    closeButtonFocusRequester = closeButtonFocusRequester,
                    titleEndPadding = 12.dp,
                    modifier = Modifier.weight(1f),
                )
                if (actions != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions,
                    )
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun PhotoLightboxTopBarHeaderRow(
    title: String,
    pageCounterLabel: String?,
    onDismiss: () -> Unit,
    testTagPrefix: String,
    closeContentDescription: String,
    closeButtonFocusRequester: FocusRequester,
    titleEndPadding: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            color = mediaOverlay.container,
            shape = CircleShape,
            modifier = Modifier.size(48.dp),
        ) {
            PhotoLightboxIconButton(
                onClick = onDismiss,
                testTag = "${testTagPrefix}_close",
                focusColor = mediaOverlay.content,
                modifier = Modifier.focusRequester(closeButtonFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = closeContentDescription,
                    tint = mediaOverlay.content,
                )
            }
        }
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = titleEndPadding),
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
                            .testTag("${testTagPrefix}_counter"),
                )
            }
        }
    }
}

@Composable
private fun PhotoLightboxPageNavButtons(
    canGoPrevious: Boolean,
    canGoNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    testTagPrefix: String,
    labels: PhotoLightboxLabels,
    navFocusController: LightboxNavFocusController,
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
            PhotoLightboxIconButton(
                onClick = onPrevious,
                enabled = canGoPrevious,
                testTag = "${testTagPrefix}_prev",
                focusColor = mediaOverlay.content,
                onFocusedChanged = navFocusController.onPreviousFocusChanged,
                modifier = Modifier.focusRequester(navFocusController.prevFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = labels.previousContentDescription,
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
            PhotoLightboxIconButton(
                onClick = onNext,
                enabled = canGoNext,
                testTag = "${testTagPrefix}_next",
                focusColor = mediaOverlay.content,
                onFocusedChanged = navFocusController.onNextFocusChanged,
                modifier = Modifier.focusRequester(navFocusController.nextFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = labels.nextContentDescription,
                    tint = if (canGoNext) mediaOverlay.content else Color.White.copy(alpha = 0.35f),
                )
            }
        }
    }
}

@Composable
private fun PhotoLightboxBottomControls(
    scale: Float,
    maxZoomScale: Float,
    onZoomOut: () -> Unit,
    onResetZoom: () -> Unit,
    onZoomIn: () -> Unit,
    onPanLeft: () -> Unit,
    onPanUp: () -> Unit,
    onPanDown: () -> Unit,
    onPanRight: () -> Unit,
    testTagPrefix: String,
    labels: PhotoLightboxLabels,
    closeButtonFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    applyNavigationBarsPadding: Boolean = true,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    val isZoomed = scale > PHOTO_LIGHTBOX_MIN_ZOOM_SCALE
    val canZoomIn = scale < maxZoomScale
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
                .let { base ->
                    if (applyNavigationBarsPadding) {
                        base
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                    } else {
                        base.padding(horizontal = 12.dp)
                    }
                }.testTag("${testTagPrefix}_zoom_controls"),
    ) {
        FlowRow(
            modifier =
                Modifier
                    .let { base ->
                        if (applyNavigationBarsPadding) base else base.heightIn(max = 120.dp)
                    }.verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            PhotoLightboxIconButton(
                onClick = onZoomOut,
                enabled = isZoomed,
                testTag = "${testTagPrefix}_zoom_out",
                focusColor = mediaOverlay.content,
                onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.ZoomOut, it) },
                modifier = Modifier.focusRequester(zoomFocusController.zoomOutFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ZoomOut,
                    contentDescription = labels.zoomOutContentDescription,
                    tint = if (isZoomed) Color.White else Color.White.copy(alpha = 0.38f),
                )
            }

            Text(
                text = formatPhotoLightboxZoomPercentage(scale),
                style = MaterialTheme.typography.labelLarge,
                color = mediaOverlay.content,
                modifier =
                    Modifier
                        .padding(horizontal = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("${testTagPrefix}_zoom_level"),
            )

            PhotoLightboxIconButton(
                onClick = onResetZoom,
                enabled = isZoomed,
                testTag = "${testTagPrefix}_zoom_reset",
                focusColor = mediaOverlay.content,
                onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.ResetZoom, it) },
                modifier = Modifier.focusRequester(zoomFocusController.resetZoomFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CenterFocusStrong,
                    contentDescription = labels.resetZoomContentDescription,
                    tint = if (isZoomed) Color.White else Color.White.copy(alpha = 0.38f),
                )
            }

            PhotoLightboxIconButton(
                onClick = onZoomIn,
                enabled = canZoomIn,
                testTag = "${testTagPrefix}_zoom_in",
                focusColor = mediaOverlay.content,
                onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.ZoomIn, it) },
                modifier = Modifier.focusRequester(zoomFocusController.zoomInFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ZoomIn,
                    contentDescription = labels.zoomInContentDescription,
                    tint = if (canZoomIn) Color.White else Color.White.copy(alpha = 0.38f),
                )
            }

            if (isZoomed) {
                PhotoLightboxIconButton(
                    onClick = onPanLeft,
                    testTag = "${testTagPrefix}_pan_left",
                    focusColor = mediaOverlay.content,
                    onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.PanLeft, it) },
                    modifier = Modifier.focusRequester(zoomFocusController.panLeftFocusRequester),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = labels.panLeftContentDescription,
                        tint = Color.White,
                    )
                }
                PhotoLightboxIconButton(
                    onClick = onPanUp,
                    testTag = "${testTagPrefix}_pan_up",
                    focusColor = mediaOverlay.content,
                    onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.PanUp, it) },
                    modifier = Modifier.focusRequester(zoomFocusController.panUpFocusRequester),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowUp,
                        contentDescription = labels.panUpContentDescription,
                        tint = Color.White,
                    )
                }
                PhotoLightboxIconButton(
                    onClick = onPanDown,
                    testTag = "${testTagPrefix}_pan_down",
                    focusColor = mediaOverlay.content,
                    onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.PanDown, it) },
                    modifier = Modifier.focusRequester(zoomFocusController.panDownFocusRequester),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = labels.panDownContentDescription,
                        tint = Color.White,
                    )
                }
                PhotoLightboxIconButton(
                    onClick = onPanRight,
                    testTag = "${testTagPrefix}_pan_right",
                    focusColor = mediaOverlay.content,
                    onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.PanRight, it) },
                    modifier = Modifier.focusRequester(zoomFocusController.panRightFocusRequester),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = labels.panRightContentDescription,
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

/**
 * 48dp accessible circular icon button with a visible 2dp keyboard focus ring used across
 * [PrivateSmsPhotoLightbox] controls and caller-supplied [topBarActions].
 */
@Composable
fun PhotoLightboxIconButton(
    onClick: () -> Unit,
    testTag: String,
    focusColor: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onFocusedChanged: ((Boolean) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier =
            modifier
                .size(48.dp)
                .onFocusChanged { focusState ->
                    isFocused = focusState.isFocused
                    onFocusedChanged?.invoke(focusState.isFocused)
                }.then(
                    if (isFocused) {
                        Modifier.border(width = 2.dp, color = focusColor, shape = CircleShape)
                    } else {
                        Modifier
                    },
                ).testTag(testTag),
        content = content,
    )
}
