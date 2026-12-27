package com.mysmsapp.privatesms.feature.inbox

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PhotoLightboxIconButton
import com.mysmsapp.privatesms.core.designsystem.component.PhotoLightboxLabels
import com.mysmsapp.privatesms.core.designsystem.component.PhotoLightboxLoadedImage
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPhotoLightbox
import com.mysmsapp.privatesms.core.designsystem.component.decodeSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.WorkManagerMmsStagedFilePruneScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

enum class MmsMediaAction {
    VIEW,
    SHARE,
    SAVE,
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
    val context = LocalContext.current
    val mediaOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay

    PrivateSmsPhotoLightbox(
        items = parts,
        itemKey = { page, part -> "$page:${part.partUri}" },
        itemTitle = { part -> part.filename ?: stringResource(R.string.inbox_photo_viewer_default_title) },
        itemContentDescription = { part -> part.filename ?: stringResource(R.string.inbox_photo_viewer_default_cd) },
        loadPageImage = { part ->
            decodeSampledLocalImage(
                context = context,
                uriString = part.partUri.toString(),
                maxDimensionPx = MAX_LIGHTBOX_DIMENSION_PX,
            )?.let { bitmap ->
                PhotoLightboxLoadedImage(imageBitmap = bitmap)
            }
        },
        onDismiss = onDismiss,
        initialIndex = initialIndex,
        maxZoomScale = INBOX_PHOTO_VIEWER_MAX_ZOOM_SCALE,
        testTagPrefix = "mms_photo_viewer",
        enableDirectionalArrowNavigation = true,
        labels =
            PhotoLightboxLabels(
                closeContentDescription = stringResource(R.string.inbox_photo_viewer_close_cd),
                loadingContentDescription = stringResource(R.string.inbox_photo_viewer_loading_cd),
                loadFailedMessage = stringResource(R.string.inbox_photo_viewer_load_failed),
                previousContentDescription = stringResource(R.string.inbox_photo_viewer_previous_cd),
                nextContentDescription = stringResource(R.string.inbox_photo_viewer_next_cd),
                zoomInContentDescription = stringResource(R.string.inbox_photo_viewer_zoom_in_cd),
                zoomOutContentDescription = stringResource(R.string.inbox_photo_viewer_zoom_out_cd),
                resetZoomContentDescription = stringResource(R.string.inbox_photo_viewer_reset_zoom_cd),
                panLeftContentDescription = stringResource(R.string.inbox_photo_viewer_pan_left_cd),
                panUpContentDescription = stringResource(R.string.inbox_photo_viewer_pan_up_cd),
                panDownContentDescription = stringResource(R.string.inbox_photo_viewer_pan_down_cd),
                panRightContentDescription = stringResource(R.string.inbox_photo_viewer_pan_right_cd),
            ),
        topBarActions = { activePart ->
            if (onSaveClick != null) {
                Surface(
                    color = mediaOverlay.container,
                    shape = CircleShape,
                    modifier = Modifier.size(48.dp),
                ) {
                    PhotoLightboxIconButton(
                        onClick = { onSaveClick(activePart) },
                        testTag = "mms_photo_viewer_save",
                        focusColor = mediaOverlay.content,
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
                PhotoLightboxIconButton(
                    onClick = { onShareClick(activePart) },
                    testTag = "mms_photo_viewer_share",
                    focusColor = mediaOverlay.content,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = stringResource(R.string.inbox_photo_viewer_share_cd),
                        tint = mediaOverlay.content,
                    )
                }
            }
        },
    )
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

private const val MAX_LIGHTBOX_DIMENSION_PX = 2048
private const val INBOX_PHOTO_VIEWER_MAX_ZOOM_SCALE = 5f
