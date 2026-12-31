package com.mysmsapp.privatesms.feature.backup.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PhotoLightboxLabels
import com.mysmsapp.privatesms.core.designsystem.component.PhotoLightboxLoadedImage
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPhotoLightbox
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import java.util.Locale

private const val ARCHIVE_VIEWER_PHOTO_LIGHTBOX_MAX_ZOOM_SCALE = 4f

private sealed interface ArchiveThumbnailLoadState {
    data object Loading : ArchiveThumbnailLoadState

    data class Loaded(
        val bitmap: Bitmap,
    ) : ArchiveThumbnailLoadState

    data object Failed : ArchiveThumbnailLoadState
}

internal data class ArchiveAttachmentCardColors(
    val containerColor: Color,
    val contentColor: Color,
    val accentColor: Color,
    val borderColor: Color?,
)

internal fun resolveArchiveAttachmentCardColors(
    isIncoming: Boolean,
    colorScheme: ColorScheme,
    extendedColors: PrivateSmsExtendedColors,
): ArchiveAttachmentCardColors =
    if (isIncoming) {
        ArchiveAttachmentCardColors(
            containerColor = colorScheme.surfaceContainerLowest,
            contentColor = colorScheme.onSurface,
            accentColor = extendedColors.accentForeground,
            borderColor = null,
        )
    } else {
        ArchiveAttachmentCardColors(
            containerColor = extendedColors.outboundAttachment.container,
            contentColor = extendedColors.outboundAttachment.content,
            accentColor = extendedColors.outboundAttachment.content,
            borderColor = extendedColors.outboundAttachmentBorder,
        )
    }

@Suppress("LongParameterList")
@Composable
internal fun ArchiveAttachmentImageThumbnailCard(
    attachment: ArchiveAttachmentMetadata,
    mediaKey: String,
    locale: Locale,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color?,
    onLoadPreview: suspend (String) -> Bitmap?,
    onClick: () -> Unit,
    accentColor: Color = contentColor,
) {
    var retryAttempt by remember(mediaKey) { mutableIntStateOf(0) }
    val loadState by produceState<ArchiveThumbnailLoadState>(
        initialValue = ArchiveThumbnailLoadState.Loading,
        key1 = mediaKey,
        key2 = onLoadPreview,
        key3 = retryAttempt,
    ) {
        value = ArchiveThumbnailLoadState.Loading
        val loaded = onLoadPreview(mediaKey)
        value =
            if (loaded != null && !loaded.isRecycled) {
                ArchiveThumbnailLoadState.Loaded(loaded)
            } else {
                ArchiveThumbnailLoadState.Failed
            }
    }

    when (val current = loadState) {
        ArchiveThumbnailLoadState.Failed -> {
            ArchiveAttachmentThumbnailRetryCard(
                attachment = attachment,
                mediaKey = mediaKey,
                locale = locale,
                containerColor = containerColor,
                contentColor = contentColor,
                accentColor = accentColor,
                borderColor = borderColor,
                onRetry = { retryAttempt += 1 },
            )
        }

        ArchiveThumbnailLoadState.Loading -> {
            val loadingCd = stringResource(R.string.backup_viewer_photo_thumbnail_loading_cd)
            Surface(
                color = containerColor,
                border = borderColor?.let { BorderStroke(1.dp, it) },
                shape = RoundedCornerShape(12.dp),
                modifier =
                    Modifier
                        .widthIn(min = 140.dp, max = 220.dp)
                        .height(140.dp)
                        .semantics(mergeDescendants = true) {}
                        .testTag("archive_viewer_attachment_thumb_loading_$mediaKey"),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    AccessibleProgressIndicator(
                        contentDescription = loadingCd,
                        variant = AccessibleProgressIndicatorVariant.Circular,
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 3.dp,
                        color = accentColor,
                    )
                }
            }
        }

        is ArchiveThumbnailLoadState.Loaded -> {
            val imageBitmap = remember(current.bitmap) { current.bitmap.asImageBitmap() }
            val photoDescription =
                if (attachment.fileName.isNotBlank()) {
                    stringResource(R.string.backup_viewer_photo_thumbnail_cd, attachment.fileName)
                } else {
                    stringResource(R.string.backup_viewer_photo_thumbnail_default_cd)
                }
            val openPhotoAction = stringResource(R.string.backup_viewer_photo_thumbnail_open_action)
            val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
            val filenameMaxLines = adaptiveMaxLines(standardMaxLines = 1)
            val filenameOverflow = adaptiveTextOverflow()
            Surface(
                color = containerColor,
                border = borderColor?.let { BorderStroke(1.dp, it) },
                shape = RoundedCornerShape(12.dp),
                modifier =
                    Modifier
                        .widthIn(min = 140.dp, max = 220.dp)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(
                            onClickLabel = openPhotoAction,
                            role = Role.Button,
                            onClick = onClick,
                        ).testTag("archive_viewer_attachment_thumb_$mediaKey"),
            ) {
                Box(modifier = Modifier.fillMaxWidth().heightIn(min = 150.dp)) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = photoDescription,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )
                    if (attachment.fileName.isNotBlank()) {
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.BottomStart)
                                    .fillMaxWidth()
                                    .background(mediaOverlay.container)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = attachment.fileName,
                                style = MaterialTheme.typography.labelSmall,
                                color = mediaOverlay.content,
                                maxLines = filenameMaxLines,
                                overflow = filenameOverflow,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ArchiveAttachmentThumbnailRetryCard(
    attachment: ArchiveAttachmentMetadata,
    mediaKey: String,
    locale: Locale,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color?,
    onRetry: () -> Unit,
    accentColor: Color = contentColor,
) {
    val primary = attachment.fileName.ifBlank { attachment.contentType }
    val sizeText =
        if (attachment.byteSize > 0L) formatBackupArchiveSize(attachment.byteSize, locale) else attachment.contentType
    val summary =
        if (attachment.fileName.isNotBlank() && attachment.byteSize > 0L) {
            stringResource(R.string.backup_viewer_attachment_metadata, primary, sizeText)
        } else if (attachment.byteSize > 0L) {
            stringResource(R.string.backup_viewer_attachment_metadata, attachment.contentType, sizeText)
        } else {
            primary
        }
    val retryCd =
        if (attachment.fileName.isNotBlank()) {
            stringResource(R.string.backup_viewer_photo_thumbnail_retry_cd, attachment.fileName)
        } else {
            stringResource(R.string.backup_viewer_photo_thumbnail_retry_default_cd)
        }
    val retryActionLabel = stringResource(R.string.backup_viewer_photo_thumbnail_retry_action)
    val retryLabel = stringResource(R.string.backup_viewer_photo_thumbnail_retry_label)
    val relaxLineCaps = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE

    Surface(
        color = containerColor,
        border = borderColor?.let { BorderStroke(1.dp, it) },
        shape = RoundedCornerShape(12.dp),
        modifier =
            Modifier
                .widthIn(min = 140.dp)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(
                    onClickLabel = retryActionLabel,
                    role = Role.Button,
                    onClick = onRetry,
                ).semantics { contentDescription = retryCd }
                .testTag("archive_viewer_attachment_thumb_retry_$mediaKey"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Refresh,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(18.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor,
                    maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = retryLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor,
                    maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Read-only fullscreen `FLAG_SECURE` photo lightbox for archived MMS image previews.
 *
 * Omits save/share/export actions (`topBarActions = null`), supports pinch-to-zoom, double-tap
 * zoom, pan, accessible close/navigation controls, and enforces `FLAG_SECURE` on both the host
 * activity and dialog window.
 */
@Composable
internal fun ArchiveViewerPhotoLightboxDialog(
    photos: List<ArchiveAttachmentMetadata>,
    initialIndex: Int,
    onLoadAttachmentPreview: suspend (String) -> Bitmap?,
    onDismiss: () -> Unit,
    onActivePageChanged: (Int) -> Unit = {},
) {
    if (photos.isEmpty()) return
    FlagSecureScreenEffect(enabled = true)

    PrivateSmsPhotoLightbox(
        items = photos,
        itemKey = { page, photo -> "$page:${photo.previewMediaKey ?: photo.fileName}" },
        itemTitle = { photo ->
            photo.fileName.ifBlank { stringResource(R.string.backup_viewer_photo_lightbox_default_title) }
        },
        itemContentDescription = { photo ->
            if (photo.fileName.isNotBlank()) {
                stringResource(R.string.backup_viewer_photo_thumbnail_cd, photo.fileName)
            } else {
                stringResource(R.string.backup_viewer_photo_lightbox_default_cd)
            }
        },
        loadPageImage = { photo ->
            val key = photo.previewMediaKey?.takeIf { it.isNotBlank() } ?: return@PrivateSmsPhotoLightbox null
            val bitmap = onLoadAttachmentPreview(key)?.takeUnless { it.isRecycled } ?: return@PrivateSmsPhotoLightbox null
            // Do not recycle in onRelease because the bitmap is owned by the session LruCache
            // and may simultaneously be displayed by inline thumbnails.
            PhotoLightboxLoadedImage(imageBitmap = bitmap.asImageBitmap())
        },
        onDismiss = onDismiss,
        initialIndex = initialIndex.coerceIn(0, photos.lastIndex),
        securePolicy = SecureFlagPolicy.SecureOn,
        maxZoomScale = ARCHIVE_VIEWER_PHOTO_LIGHTBOX_MAX_ZOOM_SCALE,
        testTagPrefix = BackupArchiveViewerTestTags.PHOTO_LIGHTBOX_PREFIX,
        enableDirectionalArrowNavigation = false,
        pageCounterFormatter = { currentPage, totalPages ->
            stringResource(
                R.string.backup_viewer_photo_lightbox_page_counter_format,
                currentPage + 1,
                totalPages,
            )
        },
        labels =
            PhotoLightboxLabels(
                closeContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_close_cd),
                loadingContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_loading_cd),
                loadFailedMessage = stringResource(R.string.backup_viewer_photo_lightbox_load_failed),
                previousContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_previous_cd),
                nextContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_next_cd),
                zoomInContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_zoom_in_cd),
                zoomOutContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_zoom_out_cd),
                resetZoomContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_reset_zoom_cd),
                panLeftContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_pan_left_cd),
                panUpContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_pan_up_cd),
                panDownContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_pan_down_cd),
                panRightContentDescription = stringResource(R.string.backup_viewer_photo_lightbox_pan_right_cd),
                retryActionLabel = stringResource(R.string.backup_viewer_error_retry_btn),
            ),
        topBarActions = null,
        onActivePageChanged = { activeIndex, _ -> onActivePageChanged(activeIndex) },
    )
}

/**
 * Compact, Bundle-safe saved state for an open Archive Viewer photo lightbox.
 *
 * Stores strictly non-sensitive `previewMediaKey` identifiers, active page index, and the
 * Vault-unlocked flag — never decoded bitmaps, filenames, or message text.
 */
internal data class SavedArchivePhotoLightboxSelection(
    val photoMediaKeys: List<String>,
    val activeIndex: Int,
    val openedWhileVaultUnlocked: Boolean,
) {
    fun resolveToLightboxState(visiblePreviewPhotosByKey: Map<String, ArchiveAttachmentMetadata>): ArchivePhotoLightboxState? {
        if (photoMediaKeys.isEmpty()) return null
        val resolvedPhotos = photoMediaKeys.mapNotNull { key -> visiblePreviewPhotosByKey[key] }
        if (resolvedPhotos.size != photoMediaKeys.size) return null
        return ArchivePhotoLightboxState(
            photos = resolvedPhotos,
            initialIndex = activeIndex.coerceIn(0, resolvedPhotos.lastIndex),
            openedWhileVaultUnlocked = openedWhileVaultUnlocked,
        )
    }
}

internal val SavedArchivePhotoLightboxSelectionSaver: Saver<SavedArchivePhotoLightboxSelection?, Any> =
    listSaver(
        save = { selection ->
            if (selection == null) {
                emptyList()
            } else {
                listOf(
                    selection.openedWhileVaultUnlocked,
                    selection.activeIndex,
                    ArrayList(selection.photoMediaKeys),
                )
            }
        },
        restore = { saved ->
            if (saved.size < 3) {
                null
            } else {
                val openedWhileVaultUnlocked = saved[0] as? Boolean
                val activeIndex = saved[1] as? Int
                val keys = (saved[2] as? List<*>)?.mapNotNull { (it as? String)?.takeIf(String::isNotBlank) }.orEmpty()
                if (openedWhileVaultUnlocked == null || activeIndex == null || keys.isEmpty()) {
                    null
                } else {
                    SavedArchivePhotoLightboxSelection(
                        photoMediaKeys = keys,
                        activeIndex = activeIndex.coerceIn(0, keys.lastIndex),
                        openedWhileVaultUnlocked = openedWhileVaultUnlocked,
                    )
                }
            }
        },
    )

internal data class ArchivePhotoLightboxState(
    val photos: List<ArchiveAttachmentMetadata>,
    val initialIndex: Int,
    val openedWhileVaultUnlocked: Boolean,
) {
    fun isValidFor(
        isVaultUnlocked: Boolean,
        visiblePreviewMediaKeys: Set<String>,
    ): Boolean {
        if (openedWhileVaultUnlocked && !isVaultUnlocked) return false
        return photos.isNotEmpty() &&
            photos.all { photo ->
                val key = photo.previewMediaKey
                !key.isNullOrBlank() && key in visiblePreviewMediaKeys
            }
    }
}

@Composable
internal fun rememberVisiblePreviewPhotosByKey(messages: List<ArchiveViewerMessage>): Map<String, ArchiveAttachmentMetadata> =
    remember(messages) {
        buildMap {
            for (message in messages) {
                for (attachment in message.attachments) {
                    val key = attachment.previewMediaKey?.takeIf { it.isNotBlank() } ?: continue
                    putIfAbsent(key, attachment)
                }
            }
        }
    }

@Composable
internal fun rememberVisiblePreviewMediaKeys(messages: List<ArchiveViewerMessage>): Set<String> =
    rememberVisiblePreviewPhotosByKey(messages).keys

@Composable
internal fun ArchiveViewerLightboxGuardEffect(
    isVaultUnlocked: Boolean,
    visiblePreviewMediaKeys: Set<String>,
    lightboxState: ArchivePhotoLightboxState?,
    onDismiss: () -> Unit,
    hasSavedSelection: Boolean = lightboxState != null,
    isLoadingMessages: Boolean = false,
) {
    var previousVaultUnlocked by remember { mutableStateOf(isVaultUnlocked) }
    LaunchedEffect(isVaultUnlocked) {
        if (previousVaultUnlocked && !isVaultUnlocked) {
            onDismiss()
        }
        previousVaultUnlocked = isVaultUnlocked
    }
    LaunchedEffect(isVaultUnlocked, visiblePreviewMediaKeys, lightboxState, hasSavedSelection, isLoadingMessages) {
        val current = lightboxState
        if (current != null) {
            if (!current.isValidFor(isVaultUnlocked, visiblePreviewMediaKeys)) {
                onDismiss()
            }
        } else if (hasSavedSelection && !isLoadingMessages) {
            onDismiss()
        }
    }
}
