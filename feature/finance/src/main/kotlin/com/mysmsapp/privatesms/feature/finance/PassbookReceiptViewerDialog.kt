package com.mysmsapp.privatesms.feature.finance

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.LightboxZoomControl
import com.mysmsapp.privatesms.core.designsystem.component.PHOTO_LIGHTBOX_ZOOM_STEP
import com.mysmsapp.privatesms.core.designsystem.component.PhotoLightboxIconButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.applyPhotoLightboxZoomScale
import com.mysmsapp.privatesms.core.designsystem.component.formatPhotoLightboxZoomPercentage
import com.mysmsapp.privatesms.core.designsystem.component.handleLightboxZoomShortcutKeyEvent
import com.mysmsapp.privatesms.core.designsystem.component.rememberLightboxZoomFocusController
import com.mysmsapp.privatesms.core.designsystem.component.stepPhotoLightboxZoomScale
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen offline receipt viewer supporting decrypted image bitmaps and `PdfRenderer` PDF pages.
 *
 * Enforces `FLAG_SECURE` via three layers:
 * 1. `DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)`
 * 2. Direct `FlagSecureWindowController.acquireFlagSecureToken(dialogWindow)` on the Dialog's own window
 * 3. `FlagSecureScreenEffect(enabled = true)` on the host Activity window
 *
 * Temporary decrypted PDF files written for `PdfRenderer` live strictly in app-private `cacheDir`
 * and are unconditionally deleted on dispose.
 */
@Suppress("LongMethod")
@Composable
internal fun PassbookReceiptViewerDialog(
    attachment: PassbookReceiptAttachment,
    loadReceiptBytes: suspend (PassbookReceiptAttachment) -> Result<ByteArray>,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                securePolicy = SecureFlagPolicy.SecureOn,
            ),
    ) {
        FlagSecureScreenEffect(enabled = true)
        val dialogView = LocalView.current
        DisposableEffect(dialogView) {
            val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
            val token = dialogWindow?.let(FlagSecureWindowController::acquireFlagSecureToken)
            onDispose {
                if (dialogWindow != null && token != null) {
                    FlagSecureWindowController.releaseFlagSecure(dialogWindow, token)
                }
            }
        }

        val context = LocalContext.current
        val closeButtonFocusRequester = remember { FocusRequester() }
        val headerMaxLines = adaptiveMaxLines()
        val headerOverflow = adaptiveTextOverflow()
        var isLoading by remember(attachment.attachmentId) { mutableStateOf(true) }
        var decryptedBytes by remember(attachment.attachmentId) { mutableStateOf<ByteArray?>(null) }
        var loadError by remember(attachment.attachmentId) { mutableStateOf(false) }
        var reloadAttempt by remember(attachment.attachmentId) { mutableIntStateOf(0) }
        var showDeleteConfirm by remember(attachment.attachmentId) { mutableStateOf(false) }

        LaunchedEffect(attachment.attachmentId, reloadAttempt) {
            isLoading = true
            loadError = false
            decryptedBytes = null
            val result = loadReceiptBytes(attachment)
            if (result.isSuccess) {
                decryptedBytes = result.getOrNull()
            } else {
                loadError = true
            }
            isLoading = false
        }

        Surface(
            modifier =
                Modifier
                    .fillMaxSize()
                    .testTag(PassbookReceiptTestTags.VIEWER_DIALOG),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .focusRequester(closeButtonFocusRequester)
                                .testTag(PassbookReceiptTestTags.VIEWER_CLOSE_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.passbook_receipt_viewer_close_cd),
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = attachment.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = headerMaxLines,
                            overflow = headerOverflow,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text =
                                stringResource(
                                    R.string.passbook_receipt_viewer_meta,
                                    formatReceiptByteSize(attachment.plaintextByteSize),
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = headerMaxLines,
                            overflow = headerOverflow,
                        )
                    }
                    IconButton(
                        onClick = { showDeleteConfirm = true },
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(PassbookReceiptTestTags.VIEWER_DELETE_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.passbook_receipt_delete_cd, attachment.displayName),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clipToBounds(),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        isLoading ->
                            AccessibleProgressIndicator(
                                contentDescription =
                                    stringResource(
                                        R.string.passbook_receipt_viewer_decrypting_cd,
                                        attachment.displayName,
                                    ),
                                variant = AccessibleProgressIndicatorVariant.Circular,
                            )
                        loadError || decryptedBytes == null -> {
                            ReceiptViewerErrorState(
                                message = stringResource(R.string.passbook_receipt_viewer_error),
                                onRetry = { reloadAttempt++ },
                            )
                        }
                        attachment.isPdf -> {
                            OfflinePdfReceiptViewer(
                                cacheDir = context.cacheDir,
                                attachmentId = attachment.attachmentId,
                                pdfBytes = decryptedBytes!!,
                            )
                        }
                        else -> {
                            OfflineImageReceiptViewer(
                                imageBytes = decryptedBytes!!,
                                displayName = attachment.displayName,
                                closeButtonFocusRequester = closeButtonFocusRequester,
                            )
                        }
                    }
                }
            }
        }

        if (showDeleteConfirm) {
            PassbookReceiptDeleteConfirmDialog(
                displayName = attachment.displayName,
                onConfirm = {
                    showDeleteConfirm = false
                    onDelete(attachment.attachmentId)
                    onDismiss()
                },
                onDismiss = { showDeleteConfirm = false },
                secure = true,
            )
        }
    }
}

@Composable
private fun ReceiptViewerErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AccessibleInlineStatusText(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            tone = AccessibleInlineStatusTone.Error,
            liveRegionMode = LiveRegionMode.Assertive,
        )
        PrivateSmsOutlinedButton(
            onClick = onRetry,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(PassbookReceiptTestTags.VIEWER_RETRY_BUTTON),
        ) {
            Text(text = stringResource(R.string.passbook_retry))
        }
    }
}

private const val MIN_RECEIPT_ZOOM_SCALE = 1f
private const val MAX_RECEIPT_ZOOM_SCALE = 4f

internal fun clampReceiptPanOffset(
    offset: Offset,
    scale: Float,
    containerSize: IntSize,
): Offset {
    if (scale <= MIN_RECEIPT_ZOOM_SCALE || containerSize.width <= 0 || containerSize.height <= 0) {
        return Offset.Zero
    }
    val maxOffsetX = ((containerSize.width * (scale - 1f)) / 2f).coerceAtLeast(0f)
    val maxOffsetY = ((containerSize.height * (scale - 1f)) / 2f).coerceAtLeast(0f)
    return Offset(
        x = offset.x.coerceIn(-maxOffsetX, maxOffsetX),
        y = offset.y.coerceIn(-maxOffsetY, maxOffsetY),
    )
}

@Suppress("LongMethod")
@Composable
internal fun OfflineImageReceiptViewer(
    imageBytes: ByteArray,
    displayName: String,
    onTransformChanged: ((scale: Float, offset: Offset) -> Unit)? = null,
    closeButtonFocusRequester: FocusRequester = remember { FocusRequester() },
    decodeBitmap: (ByteArray) -> Bitmap? = { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size) },
) {
    var bitmap by remember(imageBytes) { mutableStateOf<Bitmap?>(null) }
    var decodeFailed by remember(imageBytes) { mutableStateOf(false) }
    var reloadAttempt by remember(imageBytes) { mutableIntStateOf(0) }
    var scale by remember(imageBytes) { mutableFloatStateOf(MIN_RECEIPT_ZOOM_SCALE) }
    var offset by remember(imageBytes) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    val applyZoomScale: (Float) -> Unit = { targetScale ->
        val (clampedScale, clampedOffset) =
            applyPhotoLightboxZoomScale(
                nextScale = targetScale,
                currentOffset = offset,
                viewportSize = containerSize,
                maxZoomScale = MAX_RECEIPT_ZOOM_SCALE,
            )
        scale = clampedScale
        offset = clampedOffset
        onTransformChanged?.invoke(clampedScale, clampedOffset)
    }
    val zoomIn: () -> Unit = {
        applyZoomScale(
            stepPhotoLightboxZoomScale(
                currentScale = scale,
                delta = PHOTO_LIGHTBOX_ZOOM_STEP,
                maxZoomScale = MAX_RECEIPT_ZOOM_SCALE,
            ),
        )
    }
    val zoomOut: () -> Unit = {
        applyZoomScale(
            stepPhotoLightboxZoomScale(
                currentScale = scale,
                delta = -PHOTO_LIGHTBOX_ZOOM_STEP,
                maxZoomScale = MAX_RECEIPT_ZOOM_SCALE,
            ),
        )
    }
    val resetZoom: () -> Unit = { applyZoomScale(MIN_RECEIPT_ZOOM_SCALE) }

    LaunchedEffect(imageBytes, reloadAttempt) {
        decodeFailed = false
        bitmap = null
        val decoded =
            withContext(Dispatchers.Default) {
                runCatching {
                    decodeBitmap(imageBytes)
                }.getOrNull()
            }
        bitmap = decoded
        decodeFailed = decoded == null
    }

    DisposableEffect(bitmap) {
        val current = bitmap
        onDispose {
            current?.recycle()
        }
    }

    when {
        decodeFailed -> {
            ReceiptViewerErrorState(
                message = stringResource(R.string.passbook_receipt_viewer_error),
                onRetry = { reloadAttempt++ },
            )
        }
        bitmap != null -> {
            val imageBitmap = remember(bitmap) { bitmap!!.asImageBitmap() }
            val containerFocusRequester = remember { FocusRequester() }
            LaunchedEffect(bitmap) {
                runCatching { containerFocusRequester.requestFocus() }.let {}
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .onKeyEvent { event ->
                            handleLightboxZoomShortcutKeyEvent(
                                event = event,
                                isLoaded = true,
                                onZoomIn = zoomIn,
                                onZoomOut = zoomOut,
                                onResetZoom = resetZoom,
                            )
                        }.focusRequester(containerFocusRequester)
                        .focusable(),
            ) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = displayName,
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .onSizeChanged { newSize ->
                                containerSize = newSize
                                val clamped = clampReceiptPanOffset(offset, scale, newSize)
                                if (clamped != offset) {
                                    offset = clamped
                                    onTransformChanged?.invoke(scale, clamped)
                                }
                            }.pointerInput(imageBytes) {
                                detectTapGestures(
                                    onDoubleTap = { resetZoom() },
                                )
                            }.pointerInput(imageBytes) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val newScale =
                                        (scale * zoom).coerceIn(MIN_RECEIPT_ZOOM_SCALE, MAX_RECEIPT_ZOOM_SCALE)
                                    val newOffset =
                                        if (newScale <= MIN_RECEIPT_ZOOM_SCALE) {
                                            Offset.Zero
                                        } else {
                                            clampReceiptPanOffset(
                                                offset = offset + pan,
                                                scale = newScale,
                                                containerSize = containerSize,
                                            )
                                        }
                                    scale = newScale
                                    offset = newOffset
                                    onTransformChanged?.invoke(newScale, newOffset)
                                }
                            }.graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            }.testTag(PassbookReceiptTestTags.VIEWER_IMAGE),
                )

                ReceiptImageZoomControls(
                    scale = scale,
                    onZoomOut = zoomOut,
                    onResetZoom = resetZoom,
                    onZoomIn = zoomIn,
                    closeButtonFocusRequester = closeButtonFocusRequester,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        else ->
            AccessibleProgressIndicator(
                contentDescription =
                    stringResource(
                        R.string.passbook_receipt_viewer_image_loading_cd,
                        displayName,
                    ),
                variant = AccessibleProgressIndicatorVariant.Circular,
            )
    }
}

@Composable
private fun ReceiptImageZoomControls(
    scale: Float,
    onZoomOut: () -> Unit,
    onResetZoom: () -> Unit,
    onZoomIn: () -> Unit,
    closeButtonFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
    val isZoomed = scale > MIN_RECEIPT_ZOOM_SCALE
    val canZoomIn = scale < MAX_RECEIPT_ZOOM_SCALE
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
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .testTag(PassbookReceiptTestTags.VIEWER_ZOOM_CONTROLS),
    ) {
        FlowRow(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            PhotoLightboxIconButton(
                onClick = onZoomOut,
                enabled = isZoomed,
                testTag = PassbookReceiptTestTags.VIEWER_ZOOM_OUT,
                focusColor = mediaOverlay.content,
                onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.ZoomOut, it) },
                modifier = Modifier.focusRequester(zoomFocusController.zoomOutFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ZoomOut,
                    contentDescription = stringResource(R.string.passbook_receipt_viewer_zoom_out_cd),
                    tint = if (isZoomed) mediaOverlay.content else mediaOverlay.content.copy(alpha = 0.38f),
                )
            }

            AccessibleInlineStatusText(
                text = formatPhotoLightboxZoomPercentage(scale),
                style = MaterialTheme.typography.labelLarge,
                color = mediaOverlay.content,
                liveRegionMode = LiveRegionMode.Polite,
                modifier =
                    Modifier
                        .padding(horizontal = 4.dp)
                        .testTag(PassbookReceiptTestTags.VIEWER_ZOOM_LEVEL),
            )

            PhotoLightboxIconButton(
                onClick = onResetZoom,
                enabled = isZoomed,
                testTag = PassbookReceiptTestTags.VIEWER_ZOOM_RESET,
                focusColor = mediaOverlay.content,
                onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.ResetZoom, it) },
                modifier = Modifier.focusRequester(zoomFocusController.resetZoomFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CenterFocusStrong,
                    contentDescription = stringResource(R.string.passbook_receipt_viewer_zoom_reset_cd),
                    tint = if (isZoomed) mediaOverlay.content else mediaOverlay.content.copy(alpha = 0.38f),
                )
            }

            PhotoLightboxIconButton(
                onClick = onZoomIn,
                enabled = canZoomIn,
                testTag = PassbookReceiptTestTags.VIEWER_ZOOM_IN,
                focusColor = mediaOverlay.content,
                onFocusedChanged = { zoomFocusController.onFocusChanged(LightboxZoomControl.ZoomIn, it) },
                modifier = Modifier.focusRequester(zoomFocusController.zoomInFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ZoomIn,
                    contentDescription = stringResource(R.string.passbook_receipt_viewer_zoom_in_cd),
                    tint = if (canZoomIn) mediaOverlay.content else mediaOverlay.content.copy(alpha = 0.38f),
                )
            }
        }
    }
}

@Suppress("LongMethod")
@Composable
internal fun OfflinePdfReceiptViewer(
    cacheDir: File,
    attachmentId: String,
    pdfBytes: ByteArray,
    sessionHolder: PdfRendererSessionHolder = remember(attachmentId) { PdfRendererSessionHolder() },
) {
    var pageIndex by remember(attachmentId) { mutableIntStateOf(0) }
    var pageCount by remember(attachmentId) { mutableIntStateOf(0) }
    var renderedBitmap by remember(attachmentId) { mutableStateOf<Bitmap?>(null) }
    var renderError by remember(attachmentId) { mutableStateOf(false) }
    var reloadAttempt by remember(attachmentId) { mutableIntStateOf(0) }

    DisposableEffect(attachmentId) {
        onDispose {
            sessionHolder.closeAsync()
        }
    }

    LaunchedEffect(attachmentId, pageIndex, reloadAttempt) {
        renderError = false
        val outcome =
            withContext(Dispatchers.IO) {
                sessionHolder.renderPage(
                    cacheDir = cacheDir,
                    pdfBytes = pdfBytes,
                    requestedPage = pageIndex,
                )
            }
        if (outcome == null) {
            renderError = true
            renderedBitmap = null
        } else {
            renderError = false
            pageCount = outcome.pageCount
            renderedBitmap?.recycle()
            renderedBitmap = outcome.bitmap
        }
    }

    DisposableEffect(renderedBitmap) {
        val current = renderedBitmap
        onDispose {
            current?.recycle()
        }
    }

    if (renderError) {
        ReceiptViewerErrorState(
            message = stringResource(R.string.passbook_receipt_viewer_pdf_error),
            onRetry = { reloadAttempt++ },
        )
        return
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = renderedBitmap
            if (bmp != null) {
                val imgBmp = remember(bmp) { bmp.asImageBitmap() }
                Image(
                    bitmap = imgBmp,
                    contentDescription =
                        stringResource(
                            R.string.passbook_receipt_viewer_pdf_page_cd,
                            pageIndex + 1,
                            pageCount.coerceAtLeast(1),
                        ),
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag(PassbookReceiptTestTags.VIEWER_PDF_PAGE),
                )
            } else {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.passbook_receipt_viewer_pdf_loading_cd),
                    variant = AccessibleProgressIndicatorVariant.Circular,
                )
            }
        }

        if (pageCount > 1) {
            val buttonMaxLines = adaptiveMaxLines()
            val buttonOverflow = adaptiveTextOverflow()
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PrivateSmsOutlinedButton(
                    onClick = { if (pageIndex > 0) pageIndex-- },
                    enabled = pageIndex > 0,
                    modifier = Modifier.testTag(PassbookReceiptTestTags.VIEWER_PDF_PREV),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_receipt_viewer_prev_page),
                        maxLines = buttonMaxLines,
                        overflow = buttonOverflow,
                    )
                }

                AccessibleInlineStatusText(
                    text =
                        stringResource(
                            R.string.passbook_receipt_viewer_page_indicator,
                            pageIndex + 1,
                            pageCount,
                        ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    liveRegionMode = LiveRegionMode.Polite,
                    modifier = Modifier.testTag(PassbookReceiptTestTags.VIEWER_PDF_PAGE_INDICATOR),
                )

                PrivateSmsOutlinedButton(
                    onClick = { if (pageIndex < pageCount - 1) pageIndex++ },
                    enabled = pageIndex < pageCount - 1,
                    modifier = Modifier.testTag(PassbookReceiptTestTags.VIEWER_PDF_NEXT),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_receipt_viewer_next_page),
                        maxLines = buttonMaxLines,
                        overflow = buttonOverflow,
                    )
                }
            }
        }
    }
}

internal data class PdfRenderedPage(
    val bitmap: Bitmap,
    val pageCount: Int,
)

internal interface PdfDocumentHandle : AutoCloseable {
    val pageCount: Int

    fun renderPage(pageIndex: Int): Bitmap
}

private class AndroidPdfDocumentHandle(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) : PdfDocumentHandle {
    override val pageCount: Int
        get() = renderer.pageCount

    override fun renderPage(pageIndex: Int): Bitmap =
        renderer.openPage(pageIndex).use { page ->
            val targetWidth = (page.width * 2).coerceIn(1, 2048)
            val targetHeight = (page.height * 2).coerceIn(1, 2896)
            val bmp = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { pfd.close() }
    }

    companion object {
        fun open(file: File): PdfDocumentHandle {
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val pdfRenderer =
                runCatching { PdfRenderer(descriptor) }
                    .onFailure { runCatching { descriptor.close() } }
                    .getOrThrow()
            return AndroidPdfDocumentHandle(pfd = descriptor, renderer = pdfRenderer)
        }
    }
}

internal class PdfRendererSessionHolder(
    cleanupDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val openDocument: (File) -> PdfDocumentHandle = AndroidPdfDocumentHandle::open,
) {
    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private val cleanupScope = CoroutineScope(SupervisorJob() + cleanupDispatcher)
    private var tempFile: File? = null
    private var documentHandle: PdfDocumentHandle? = null

    fun renderPage(
        cacheDir: File,
        pdfBytes: ByteArray,
        requestedPage: Int,
    ): PdfRenderedPage? {
        if (closed.get()) return null
        return synchronized(lock) {
            if (closed.get()) return@synchronized null
            val rendered =
                runCatching {
                    val activeHandle = openOrGetDocumentLocked(cacheDir, pdfBytes) ?: return@runCatching null
                    val totalPages = activeHandle.pageCount
                    if (totalPages <= 0) return@runCatching null
                    val safePage = requestedPage.coerceIn(0, totalPages - 1)
                    val bmp = activeHandle.renderPage(safePage)
                    if (closed.get()) {
                        runCatching { bmp.recycle() }
                        releaseResourcesLocked()
                        return@runCatching null
                    }
                    PdfRenderedPage(bitmap = bmp, pageCount = totalPages)
                }.getOrNull()
            if (rendered == null) {
                releaseResourcesLocked()
            }
            rendered
        }
    }

    fun closeAsync() {
        if (!closed.getAndSet(true)) {
            cleanupScope.launch {
                closeAndDeleteTempFile()
            }
        }
    }

    fun closeAndDeleteTempFile() {
        closed.set(true)
        synchronized(lock) {
            releaseResourcesLocked()
        }
    }

    private fun openOrGetDocumentLocked(
        cacheDir: File,
        pdfBytes: ByteArray,
    ): PdfDocumentHandle? {
        documentHandle?.let { return it }
        val dir = File(cacheDir, "receipt_pdf_viewer").apply { mkdirs() }
        val file = File.createTempFile("viewer_", ".pdf", dir)
        tempFile = file
        file.writeBytes(pdfBytes)
        if (closed.get()) {
            releaseResourcesLocked()
            return null
        }
        val handle = openDocument(file)
        documentHandle = handle
        if (closed.get()) {
            releaseResourcesLocked()
            return null
        }
        return handle
    }

    private fun releaseResourcesLocked() {
        runCatching { documentHandle?.close() }
        documentHandle = null
        runCatching { tempFile?.delete() }
        tempFile = null
    }
}
