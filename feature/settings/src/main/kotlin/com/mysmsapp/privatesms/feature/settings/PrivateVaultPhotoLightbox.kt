package com.mysmsapp.privatesms.feature.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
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
import com.mysmsapp.privatesms.core.common.ExifOrientationHelper
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.LightboxZoomControl
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.handleLightboxZoomShortcutKeyEvent
import com.mysmsapp.privatesms.core.designsystem.component.rememberLightboxZoomFocusController
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.security.AttachmentCryptoException
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Holds an in-memory decoded [Bitmap] and its Compose [ImageBitmap] wrapper so callers can
 * deterministically release native bitmap memory on dialog dismissal or vault lock.
 */
class DecodedVaultBitmap(
    val bitmap: Bitmap,
    val imageBitmap: ImageBitmap = bitmap.asImageBitmap(),
) {
    fun release() {
        if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
    }
}

private sealed interface VaultPhotoLoadState {
    data object Loading : VaultPhotoLoadState

    data class Loaded(
        val decoded: DecodedVaultBitmap,
    ) : VaultPhotoLoadState

    data object Failed : VaultPhotoLoadState
}

internal const val MAX_VAULT_LIGHTBOX_DIMENSION_PX = 2048
private const val VAULT_MIN_ZOOM_SCALE = 1f
private const val VAULT_MAX_ZOOM_SCALE = 4f
private const val VAULT_DOUBLE_TAP_ZOOM_SCALE = 2.5f
private const val VAULT_ZOOM_STEP = 0.5f
private const val VAULT_MIN_PAN_STEP_PX = 48f
private const val VAULT_PAN_STEP_FRACTION = 0.15f

private enum class VaultLightboxNavButton {
    Previous,
    Next,
}

private class VaultLightboxNavFocusController(
    val prevFocusRequester: FocusRequester,
    val nextFocusRequester: FocusRequester,
    val onPreviousFocusChanged: (Boolean) -> Unit,
    val onNextFocusChanged: (Boolean) -> Unit,
)

/**
 * Decrypts and decodes an encrypted `.tink` vault image strictly in memory using two-pass
 * [BitmapFactory] power-of-two sampling bounded by [maxDimensionPx].
 *
 * Zero plaintext files are written to disk, cache, MediaStore, or TelephonyProvider.
 * Returns `null` without throwing if the `.tink` file is missing, corrupted, or undecodable.
 */
internal fun decodeEncryptedVaultImage(
    attachmentCrypto: TinkStreamingAttachmentCrypto,
    metadata: EncryptedAttachmentMetadata,
    maxDimensionPx: Int = MAX_VAULT_LIGHTBOX_DIMENSION_PX,
): DecodedVaultBitmap? =
    decodeEncryptedVaultImage(
        openDecryptingStream = attachmentCrypto::openDecryptingInputStream,
        metadata = metadata,
        maxDimensionPx = maxDimensionPx,
    )

@Suppress("TooGenericExceptionCaught")
internal fun decodeEncryptedVaultImage(
    openDecryptingStream: (EncryptedAttachmentMetadata) -> InputStream,
    metadata: EncryptedAttachmentMetadata,
    maxDimensionPx: Int = MAX_VAULT_LIGHTBOX_DIMENSION_PX,
): DecodedVaultBitmap? {
    val safeMaxDimensionPx = max(1, maxDimensionPx)
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openDecryptingStream(metadata).use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }

        val sampleSize =
            computeVaultPowerOfTwoSampleSize(
                rawWidth = bounds.outWidth,
                rawHeight = bounds.outHeight,
                maxDimensionPx = safeMaxDimensionPx,
            )

        val decodeOptions =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
            }
        val decodedBitmap =
            openDecryptingStream(metadata).use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            } ?: return null

        val orientedBitmap =
            applyBestEffortExifOrientation(
                decodedBitmap = decodedBitmap,
                openDecryptingStream = openDecryptingStream,
                metadata = metadata,
            )
        DecodedVaultBitmap(bitmap = orientedBitmap)
    } catch (_: AttachmentCryptoException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

internal fun computeVaultPowerOfTwoSampleSize(
    rawWidth: Int,
    rawHeight: Int,
    maxDimensionPx: Int,
): Int {
    val safeMax = max(1, maxDimensionPx)
    var sampleSize = 1
    while ((rawWidth / sampleSize > safeMax || rawHeight / sampleSize > safeMax) &&
        sampleSize <= Int.MAX_VALUE / 2
    ) {
        sampleSize *= 2
    }
    return max(1, sampleSize)
}

@Suppress("TooGenericExceptionCaught")
private fun applyBestEffortExifOrientation(
    decodedBitmap: Bitmap,
    openDecryptingStream: (EncryptedAttachmentMetadata) -> InputStream,
    metadata: EncryptedAttachmentMetadata,
): Bitmap {
    val orientation =
        try {
            openDecryptingStream(metadata).use { stream ->
                ExifOrientationHelper.readExifOrientation(stream)
            }
        } catch (_: Exception) {
            return decodedBitmap
        }
    return try {
        val rotated = ExifOrientationHelper.applyExifOrientation(decodedBitmap, orientation)
        if (rotated !== decodedBitmap && !decodedBitmap.isRecycled) {
            decodedBitmap.recycle()
        }
        rotated
    } catch (_: OutOfMemoryError) {
        decodedBitmap
    } catch (_: RuntimeException) {
        decodedBitmap
    }
}

/**
 * Full-screen `FLAG_SECURE` photo lightbox for Private Vault encrypted MMS images.
 *
 * Decrypts images strictly in memory, omits Save and Share export actions, supports pinch zoom,
 * double-tap zoom, pan, accessible Prev/Next navigation, polite live-region page announcements,
 * resets vault auto-lock inactivity timers on interaction, and releases decoded bitmaps on
 * dismissal or vault lock.
 */
@Composable
internal fun PrivateVaultPhotoLightboxDialog(
    photos: List<VaultAttachmentMetadata>,
    initialIndex: Int,
    onDecodeVaultImage: suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?,
    onUserInteraction: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (photos.isEmpty()) return
    FlagSecureScreenEffect(enabled = true)

    val clampedInitial = initialIndex.coerceIn(0, photos.lastIndex)
    val pagerState = rememberPagerState(initialPage = clampedInitial, pageCount = { photos.size })
    val coroutineScope = rememberCoroutineScope()
    val closeButtonFocusRequester = remember { FocusRequester() }
    val activePhoto = photos[pagerState.currentPage.coerceIn(0, photos.lastIndex)]
    val activeKey = activePhoto.encryptedAttachment?.relativeFilePath ?: "${pagerState.currentPage}:${activePhoto.displayName}"
    val hasMultiplePhotos = photos.size > 1
    val canGoPrevious = hasMultiplePhotos && pagerState.currentPage > 0
    val canGoNext = hasMultiplePhotos && pagerState.currentPage < photos.lastIndex
    val navFocusController =
        VaultLightboxFocusHelpers.rememberNavFocusController(
            canGoPrevious = canGoPrevious,
            canGoNext = canGoNext,
            closeButtonFocusRequester = closeButtonFocusRequester,
        )

    var scale by remember(pagerState.currentPage, activeKey) { mutableFloatStateOf(VAULT_MIN_ZOOM_SCALE) }
    var offset by remember(pagerState.currentPage, activeKey) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var activePageLoaded by remember(pagerState.currentPage, activeKey) { mutableStateOf(false) }

    val latestOnUserInteraction by rememberUpdatedState(onUserInteraction)

    val updateZoom: (Float) -> Unit = { targetScale ->
        latestOnUserInteraction()
        val (clampedScale, clampedOffset) = VaultPhotoLightboxHelpers.applyZoomScale(targetScale, offset, viewportSize)
        scale = clampedScale
        offset = clampedOffset
    }
    val zoomIn: () -> Unit = { updateZoom(VaultPhotoLightboxHelpers.stepZoomScale(scale, VAULT_ZOOM_STEP)) }
    val zoomOut: () -> Unit = { updateZoom(VaultPhotoLightboxHelpers.stepZoomScale(scale, -VAULT_ZOOM_STEP)) }
    val resetZoom: () -> Unit = { updateZoom(VAULT_MIN_ZOOM_SCALE) }
    val panStepX = max(VAULT_MIN_PAN_STEP_PX, viewportSize.width * VAULT_PAN_STEP_FRACTION)
    val panStepY = max(VAULT_MIN_PAN_STEP_PX, viewportSize.height * VAULT_PAN_STEP_FRACTION)
    val panBy: (Float, Float) -> Unit = { dx, dy ->
        latestOnUserInteraction()
        offset = VaultPhotoLightboxHelpers.panZoomOffset(offset, dx, dy, scale, viewportSize)
    }
    val goToPageOffset: (Int) -> Unit = { delta ->
        val target = pagerState.currentPage + delta
        if (target in photos.indices) {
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

    MySmsModalDialog(
        onDismissRequest = {
            latestOnUserInteraction()
            onDismiss()
        },
        fullScreen = true,
        securePolicy = SecureFlagPolicy.SecureOn,
        containerColor = Color.Black,
        contentColor = Color.White,
        testTag = "vault_photo_lightbox_dialog",
        modifier =
            Modifier.onKeyEvent { event ->
                VaultPhotoLightboxHelpers.handleKeyEvent(
                    event = event,
                    isLoaded = activePageLoaded,
                    canGoPrevious = canGoPrevious,
                    canGoNext = canGoNext,
                    onZoomIn = zoomIn,
                    onZoomOut = zoomOut,
                    onResetZoom = resetZoom,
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
                    .semantics { isTraversalGroup = true },
        ) {
            VaultPhotoLightboxPagerContent(
                photos = photos,
                pagerState = pagerState,
                scale = scale,
                offset = offset,
                onDecodeVaultImage = onDecodeVaultImage,
                onUserInteraction = { latestOnUserInteraction() },
                onActivePageLoadedChanged = { activePageLoaded = it },
                onTransform = { pan, zoom ->
                    latestOnUserInteraction()
                    val (nextScale, nextOffset) =
                        VaultPhotoLightboxHelpers.computeTransform(scale, offset, pan, zoom, viewportSize)
                    scale = nextScale
                    offset = nextOffset
                },
                onDoubleTap = { updateZoom(VaultPhotoLightboxHelpers.nextDoubleTapScale(scale)) },
                modifier =
                    Modifier.semantics {
                        isTraversalGroup = true
                        traversalIndex = 1f
                    },
            )

            if (hasMultiplePhotos) {
                VaultPhotoLightboxPageNavButtons(
                    canGoPrevious = canGoPrevious,
                    canGoNext = canGoNext,
                    onPrevious = { goToPageOffset(-1) },
                    onNext = { goToPageOffset(1) },
                    prevFocusRequester = navFocusController.prevFocusRequester,
                    nextFocusRequester = navFocusController.nextFocusRequester,
                    onPreviousFocusChanged = navFocusController.onPreviousFocusChanged,
                    onNextFocusChanged = navFocusController.onNextFocusChanged,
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
                    stringResource(
                        R.string.private_vault_photo_lightbox_page_counter_format,
                        pagerState.currentPage + 1,
                        photos.size,
                    )
                } else {
                    null
                }
            VaultPhotoLightboxTopBar(
                title = activePhoto.displayName ?: stringResource(R.string.private_vault_photo_lightbox_default_title),
                pageCounterLabel = pageCounterLabel,
                onDismiss = {
                    latestOnUserInteraction()
                    onDismiss()
                },
                closeButtonFocusRequester = closeButtonFocusRequester,
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .semantics {
                            isTraversalGroup = true
                            traversalIndex = 0f
                        },
            )

            if (activePageLoaded) {
                VaultPhotoLightboxBottomControls(
                    scale = scale,
                    onZoomOut = zoomOut,
                    onResetZoom = resetZoom,
                    onZoomIn = zoomIn,
                    onPanLeft = { panBy(panStepX, 0f) },
                    onPanUp = { panBy(0f, panStepY) },
                    onPanDown = { panBy(0f, -panStepY) },
                    onPanRight = { panBy(-panStepX, 0f) },
                    closeButtonFocusRequester = closeButtonFocusRequester,
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .semantics {
                                isTraversalGroup = true
                                traversalIndex = 3f
                            },
                )
            }
        }
    }
}

@Composable
private fun VaultPhotoLightboxPagerContent(
    photos: List<VaultAttachmentMetadata>,
    pagerState: PagerState,
    scale: Float,
    offset: Offset,
    onDecodeVaultImage: suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?,
    onUserInteraction: () -> Unit,
    onActivePageLoadedChanged: (Boolean) -> Unit,
    onTransform: (pan: Offset, zoom: Float) -> Unit,
    onDoubleTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (photos.size > 1) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = scale <= VAULT_MIN_ZOOM_SCALE,
            key = { page -> "$page:${photos[page].encryptedAttachment?.relativeFilePath ?: photos[page].displayName}" },
            modifier =
                modifier
                    .fillMaxSize()
                    .testTag("vault_photo_lightbox_pager"),
        ) { page ->
            val isCurrentPage = page == pagerState.currentPage
            VaultPhotoLightboxPage(
                photo = photos[page],
                scale = if (isCurrentPage) scale else VAULT_MIN_ZOOM_SCALE,
                offset = if (isCurrentPage) offset else Offset.Zero,
                isCurrentPage = isCurrentPage,
                onDecodeVaultImage = onDecodeVaultImage,
                onUserInteraction = onUserInteraction,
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
                modifier
                    .fillMaxSize()
                    .testTag("vault_photo_lightbox_pager"),
        ) {
            VaultPhotoLightboxPage(
                photo = photos[0],
                scale = scale,
                offset = offset,
                isCurrentPage = true,
                onDecodeVaultImage = onDecodeVaultImage,
                onUserInteraction = onUserInteraction,
                onLoadedStateChanged = onActivePageLoadedChanged,
                onTransform = onTransform,
                onDoubleTap = onDoubleTap,
            )
        }
    }
}

@Composable
private fun VaultPhotoLightboxPage(
    photo: VaultAttachmentMetadata,
    scale: Float,
    offset: Offset,
    isCurrentPage: Boolean,
    onDecodeVaultImage: suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?,
    onUserInteraction: () -> Unit,
    onLoadedStateChanged: (Boolean) -> Unit,
    onTransform: (pan: Offset, zoom: Float) -> Unit,
    onDoubleTap: () -> Unit,
) {
    val metadata = photo.encryptedAttachment
    val cacheKey = metadata?.relativeFilePath ?: photo.displayName ?: photo.mimeType
    var retryAttempt by remember(cacheKey) { mutableIntStateOf(0) }
    var photoState by remember(cacheKey) { mutableStateOf<VaultPhotoLoadState>(VaultPhotoLoadState.Loading) }
    val latestDecoder by rememberUpdatedState(onDecodeVaultImage)
    val currentOnUserInteraction by rememberUpdatedState(onUserInteraction)

    LaunchedEffect(cacheKey, metadata, retryAttempt) {
        val previousLoaded = photoState as? VaultPhotoLoadState.Loaded
        photoState = VaultPhotoLoadState.Loading
        previousLoaded?.decoded?.release()

        val decoded =
            if (metadata == null) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    latestDecoder(metadata, MAX_VAULT_LIGHTBOX_DIMENSION_PX)
                }
            }
        withContext(Dispatchers.Main.immediate) {
            photoState =
                if (decoded != null) {
                    VaultPhotoLoadState.Loaded(decoded)
                } else {
                    VaultPhotoLoadState.Failed
                }
        }
    }

    DisposableEffect(cacheKey) {
        onDispose {
            val loaded = photoState as? VaultPhotoLoadState.Loaded
            photoState = VaultPhotoLoadState.Loading
            loaded?.decoded?.release()
        }
    }

    val currentScale by rememberUpdatedState(scale)
    val currentOnLoadedStateChanged by rememberUpdatedState(onLoadedStateChanged)
    val currentOnTransform by rememberUpdatedState(onTransform)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)

    LaunchedEffect(photoState, isCurrentPage) {
        if (isCurrentPage) {
            currentOnLoadedStateChanged(photoState is VaultPhotoLoadState.Loaded)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (val current = photoState) {
            VaultPhotoLoadState.Loading -> {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.private_vault_photo_lightbox_loading_cd),
                    color = Color.White,
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .testTag("vault_photo_lightbox_loading"),
                )
            }

            VaultPhotoLoadState.Failed -> {
                val loadFailedText = stringResource(R.string.private_vault_photo_lightbox_load_failed)
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Error,
                    message = loadFailedText,
                    icon = Icons.Outlined.BrokenImage,
                    iconContentDescription = loadFailedText,
                    containerColor = Color.Black,
                    contentColor = Color.White,
                    secondaryContentColor = Color.White.copy(alpha = 0.85f),
                    iconTint = Color.White.copy(alpha = 0.8f),
                    actionLabel = stringResource(R.string.vault_action_retry),
                    onActionClick = {
                        currentOnUserInteraction()
                        retryAttempt++
                    },
                    actionTestTag = "vault_photo_lightbox_retry_btn",
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .padding(24.dp)
                            .testTag("vault_photo_lightbox_error"),
                )
            }

            is VaultPhotoLoadState.Loaded -> {
                Image(
                    bitmap = current.decoded.imageBitmap,
                    contentDescription =
                        photo.displayName
                            ?: stringResource(R.string.private_vault_photo_lightbox_default_cd),
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .pointerInput(cacheKey) {
                                VaultPhotoLightboxHelpers.detectZoomAwareTransformGestures(
                                    scope = this,
                                    isZoomed = { currentScale > VAULT_MIN_ZOOM_SCALE },
                                    onGesture = { pan, zoom -> currentOnTransform(pan, zoom) },
                                )
                            }.pointerInput(cacheKey) {
                                detectTapGestures(onDoubleTap = { currentOnDoubleTap() })
                            }.graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            ).then(
                                if (isCurrentPage) Modifier.testTag("vault_photo_lightbox_image") else Modifier,
                            ),
                )
            }
        }
    }
}

@Composable
private fun VaultPhotoLightboxTopBar(
    title: String,
    pageCounterLabel: String?,
    onDismiss: () -> Unit,
    closeButtonFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay

    LaunchedEffect(Unit) {
        runCatching { closeButtonFocusRequester.requestFocus() }
    }

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(mediaOverlay.container)
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            color = mediaOverlay.container,
            shape = CircleShape,
            modifier = Modifier.size(48.dp),
        ) {
            VaultLightboxFocusHelpers.LightboxIconButton(
                onClick = onDismiss,
                testTag = "vault_photo_lightbox_close",
                focusColor = mediaOverlay.content,
                modifier = Modifier.focusRequester(closeButtonFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.private_vault_photo_lightbox_close_cd),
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
                            .testTag("vault_photo_lightbox_counter"),
                )
            }
        }
    }
}

@Composable
private fun VaultPhotoLightboxPageNavButtons(
    canGoPrevious: Boolean,
    canGoNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    prevFocusRequester: FocusRequester,
    nextFocusRequester: FocusRequester,
    onPreviousFocusChanged: (Boolean) -> Unit,
    onNextFocusChanged: (Boolean) -> Unit,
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
            VaultLightboxFocusHelpers.LightboxIconButton(
                onClick = onPrevious,
                enabled = canGoPrevious,
                testTag = "vault_photo_lightbox_prev",
                focusColor = mediaOverlay.content,
                onFocusedChanged = onPreviousFocusChanged,
                modifier = Modifier.focusRequester(prevFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.private_vault_photo_lightbox_previous_cd),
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
            VaultLightboxFocusHelpers.LightboxIconButton(
                onClick = onNext,
                enabled = canGoNext,
                testTag = "vault_photo_lightbox_next",
                focusColor = mediaOverlay.content,
                onFocusedChanged = onNextFocusChanged,
                modifier = Modifier.focusRequester(nextFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.private_vault_photo_lightbox_next_cd),
                    tint = if (canGoNext) mediaOverlay.content else Color.White.copy(alpha = 0.35f),
                )
            }
        }
    }
}

@Composable
private fun VaultPhotoLightboxBottomControls(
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
    val isZoomed = scale > VAULT_MIN_ZOOM_SCALE
    val canZoomIn = scale < VAULT_MAX_ZOOM_SCALE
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
                .testTag("vault_photo_lightbox_zoom_controls"),
    ) {
        FlowRow(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            VaultLightboxFocusHelpers.LightboxIconButton(
                onClick = onZoomOut,
                enabled = isZoomed,
                testTag = "vault_photo_lightbox_zoom_out",
                focusColor = mediaOverlay.content,
                onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.ZoomOut, it) },
                modifier = Modifier.focusRequester(zoomFocusController.zoomOutFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ZoomOut,
                    contentDescription = stringResource(R.string.private_vault_photo_lightbox_zoom_out_cd),
                    tint = if (isZoomed) Color.White else Color.White.copy(alpha = 0.38f),
                )
            }

            Text(
                text = "${(scale * 100f).roundToInt()}%",
                style = MaterialTheme.typography.labelLarge,
                color = mediaOverlay.content,
                modifier =
                    Modifier
                        .padding(horizontal = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("vault_photo_lightbox_zoom_level"),
            )

            VaultLightboxFocusHelpers.LightboxIconButton(
                onClick = onResetZoom,
                enabled = isZoomed,
                testTag = "vault_photo_lightbox_zoom_reset",
                focusColor = mediaOverlay.content,
                onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.ResetZoom, it) },
                modifier = Modifier.focusRequester(zoomFocusController.resetZoomFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CenterFocusStrong,
                    contentDescription = stringResource(R.string.private_vault_photo_lightbox_reset_zoom_cd),
                    tint = if (isZoomed) Color.White else Color.White.copy(alpha = 0.38f),
                )
            }

            VaultLightboxFocusHelpers.LightboxIconButton(
                onClick = onZoomIn,
                enabled = canZoomIn,
                testTag = "vault_photo_lightbox_zoom_in",
                focusColor = mediaOverlay.content,
                onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.ZoomIn, it) },
                modifier = Modifier.focusRequester(zoomFocusController.zoomInFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ZoomIn,
                    contentDescription = stringResource(R.string.private_vault_photo_lightbox_zoom_in_cd),
                    tint = if (canZoomIn) Color.White else Color.White.copy(alpha = 0.38f),
                )
            }

            if (isZoomed) {
                VaultLightboxFocusHelpers.LightboxIconButton(
                    onClick = onPanLeft,
                    testTag = "vault_photo_lightbox_pan_left",
                    focusColor = mediaOverlay.content,
                    onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.PanLeft, it) },
                    modifier = Modifier.focusRequester(zoomFocusController.panLeftFocusRequester),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = stringResource(R.string.private_vault_photo_lightbox_pan_left_cd),
                        tint = Color.White,
                    )
                }
                VaultLightboxFocusHelpers.LightboxIconButton(
                    onClick = onPanUp,
                    testTag = "vault_photo_lightbox_pan_up",
                    focusColor = mediaOverlay.content,
                    onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.PanUp, it) },
                    modifier = Modifier.focusRequester(zoomFocusController.panUpFocusRequester),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.private_vault_photo_lightbox_pan_up_cd),
                        tint = Color.White,
                    )
                }
                VaultLightboxFocusHelpers.LightboxIconButton(
                    onClick = onPanDown,
                    testTag = "vault_photo_lightbox_pan_down",
                    focusColor = mediaOverlay.content,
                    onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.PanDown, it) },
                    modifier = Modifier.focusRequester(zoomFocusController.panDownFocusRequester),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.private_vault_photo_lightbox_pan_down_cd),
                        tint = Color.White,
                    )
                }
                VaultLightboxFocusHelpers.LightboxIconButton(
                    onClick = onPanRight,
                    testTag = "vault_photo_lightbox_pan_right",
                    focusColor = mediaOverlay.content,
                    onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.PanRight, it) },
                    modifier = Modifier.focusRequester(zoomFocusController.panRightFocusRequester),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = stringResource(R.string.private_vault_photo_lightbox_pan_right_cd),
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

private object VaultLightboxFocusHelpers {
    @Composable
    fun rememberNavFocusController(
        canGoPrevious: Boolean,
        canGoNext: Boolean,
        closeButtonFocusRequester: FocusRequester,
    ): VaultLightboxNavFocusController {
        val prevFocusRequester = remember { FocusRequester() }
        val nextFocusRequester = remember { FocusRequester() }
        var focusedNavButton by remember { mutableStateOf<VaultLightboxNavButton?>(null) }
        val latestCanGoPrevious by rememberUpdatedState(canGoPrevious)
        val latestCanGoNext by rememberUpdatedState(canGoNext)

        LaunchedEffect(canGoPrevious) {
            if (!canGoPrevious && focusedNavButton == VaultLightboxNavButton.Previous) {
                focusedNavButton = null
                val target = if (canGoNext) nextFocusRequester else closeButtonFocusRequester
                runCatching { target.requestFocus() }
            }
        }

        LaunchedEffect(canGoNext) {
            if (!canGoNext && focusedNavButton == VaultLightboxNavButton.Next) {
                focusedNavButton = null
                val target = if (canGoPrevious) prevFocusRequester else closeButtonFocusRequester
                runCatching { target.requestFocus() }
            }
        }

        return remember(prevFocusRequester, nextFocusRequester) {
            VaultLightboxNavFocusController(
                prevFocusRequester = prevFocusRequester,
                nextFocusRequester = nextFocusRequester,
                onPreviousFocusChanged = { focused ->
                    if (focused) {
                        focusedNavButton = VaultLightboxNavButton.Previous
                    } else if (latestCanGoPrevious && focusedNavButton == VaultLightboxNavButton.Previous) {
                        focusedNavButton = null
                    }
                },
                onNextFocusChanged = { focused ->
                    if (focused) {
                        focusedNavButton = VaultLightboxNavButton.Next
                    } else if (latestCanGoNext && focusedNavButton == VaultLightboxNavButton.Next) {
                        focusedNavButton = null
                    }
                },
            )
        }
    }

    @Composable
    fun LightboxIconButton(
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
}

private object VaultPhotoLightboxHelpers {
    fun stepZoomScale(
        currentScale: Float,
        delta: Float,
    ): Float = (currentScale + delta).coerceIn(VAULT_MIN_ZOOM_SCALE, VAULT_MAX_ZOOM_SCALE)

    fun clampZoomOffset(
        offset: Offset,
        scale: Float,
        viewportSize: IntSize,
    ): Offset {
        if (scale <= VAULT_MIN_ZOOM_SCALE) return Offset.Zero
        val maxX = max(0f, (viewportSize.width * (scale - 1f)) / 2f)
        val maxY = max(0f, (viewportSize.height * (scale - 1f)) / 2f)
        return Offset(
            x = offset.x.coerceIn(-maxX, maxX),
            y = offset.y.coerceIn(-maxY, maxY),
        )
    }

    fun applyZoomScale(
        nextScale: Float,
        currentOffset: Offset,
        viewportSize: IntSize,
    ): Pair<Float, Offset> {
        val clampedScale = nextScale.coerceIn(VAULT_MIN_ZOOM_SCALE, VAULT_MAX_ZOOM_SCALE)
        val clampedOffset =
            if (clampedScale <= VAULT_MIN_ZOOM_SCALE) {
                Offset.Zero
            } else {
                clampZoomOffset(currentOffset, clampedScale, viewportSize)
            }
        return clampedScale to clampedOffset
    }

    fun panZoomOffset(
        currentOffset: Offset,
        deltaX: Float,
        deltaY: Float,
        scale: Float,
        viewportSize: IntSize,
    ): Offset {
        if (scale <= VAULT_MIN_ZOOM_SCALE) return Offset.Zero
        return clampZoomOffset(
            offset = Offset(currentOffset.x + deltaX, currentOffset.y + deltaY),
            scale = scale,
            viewportSize = viewportSize,
        )
    }

    fun computeTransform(
        scale: Float,
        offset: Offset,
        pan: Offset,
        zoom: Float,
        viewportSize: IntSize,
    ): Pair<Float, Offset> {
        val nextScale = (scale * zoom).coerceIn(VAULT_MIN_ZOOM_SCALE, VAULT_MAX_ZOOM_SCALE)
        val nextOffset =
            if (nextScale > VAULT_MIN_ZOOM_SCALE) {
                clampZoomOffset(offset + pan, nextScale, viewportSize)
            } else {
                Offset.Zero
            }
        return nextScale to nextOffset
    }

    fun nextDoubleTapScale(currentScale: Float): Float =
        if (currentScale > VAULT_MIN_ZOOM_SCALE) VAULT_MIN_ZOOM_SCALE else VAULT_DOUBLE_TAP_ZOOM_SCALE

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

    @Suppress("LongParameterList")
    fun handleKeyEvent(
        event: KeyEvent,
        isLoaded: Boolean,
        canGoPrevious: Boolean,
        canGoNext: Boolean,
        onZoomIn: () -> Unit,
        onZoomOut: () -> Unit,
        onResetZoom: () -> Unit,
        onPreviousPage: () -> Unit,
        onNextPage: () -> Unit,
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
        return handleLightboxZoomShortcutKeyEvent(
            event = event,
            isLoaded = isLoaded,
            onZoomIn = onZoomIn,
            onZoomOut = onZoomOut,
            onResetZoom = onResetZoom,
        )
    }
}
