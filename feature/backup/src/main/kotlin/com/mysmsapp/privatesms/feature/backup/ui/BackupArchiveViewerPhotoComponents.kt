package com.mysmsapp.privatesms.feature.backup.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.PhotoLightboxLabels
import com.mysmsapp.privatesms.core.designsystem.component.PhotoLightboxLoadedImage
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPhotoLightbox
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
) {
    val loadState by produceState<ArchiveThumbnailLoadState>(
        initialValue = ArchiveThumbnailLoadState.Loading,
        key1 = mediaKey,
        key2 = onLoadPreview,
    ) {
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
            ArchiveAttachmentMetadataChip(
                attachment = attachment,
                locale = locale,
                containerColor = containerColor,
                contentColor = contentColor,
                borderColor = borderColor,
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
                        .semantics { contentDescription = loadingCd }
                        .testTag("archive_viewer_attachment_thumb_loading_$mediaKey"),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        tint = contentColor.copy(alpha = 0.6f),
                        modifier = Modifier.size(28.dp),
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
            Surface(
                color = containerColor,
                border = borderColor?.let { BorderStroke(1.dp, it) },
                shape = RoundedCornerShape(12.dp),
                modifier =
                    Modifier
                        .widthIn(min = 140.dp, max = 220.dp)
                        .heightIn(min = 48.dp, max = 180.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(
                            onClickLabel = openPhotoAction,
                            role = Role.Button,
                            onClick = onClick,
                        ).testTag("archive_viewer_attachment_thumb_$mediaKey"),
            ) {
                Box(modifier = Modifier.fillMaxWidth().height(150.dp)) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = photoDescription,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (attachment.fileName.isNotBlank()) {
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.BottomStart)
                                    .fillMaxWidth()
                                    .background(Color.Black.copy(alpha = 0.52f))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = attachment.fileName,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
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
    )
}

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
internal fun rememberVisiblePreviewMediaKeys(messages: List<ArchiveViewerMessage>): Set<String> =
    remember(messages) {
        buildSet {
            for (message in messages) {
                for (attachment in message.attachments) {
                    attachment.previewMediaKey?.takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
    }

@Composable
internal fun ArchiveViewerLightboxGuardEffect(
    isVaultUnlocked: Boolean,
    visiblePreviewMediaKeys: Set<String>,
    lightboxState: ArchivePhotoLightboxState?,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(isVaultUnlocked) {
        if (!isVaultUnlocked) {
            onDismiss()
        }
    }
    LaunchedEffect(isVaultUnlocked, visiblePreviewMediaKeys, lightboxState) {
        val current = lightboxState ?: return@LaunchedEffect
        if (!current.isValidFor(isVaultUnlocked, visiblePreviewMediaKeys)) {
            onDismiss()
        }
    }
}
