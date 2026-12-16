package com.mysmsapp.privatesms.feature.inbox

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.designsystem.component.decodeSampledLocalImage
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.WorkManagerMmsStagedFilePruneScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

enum class MmsMediaAction {
    VIEW,
    SHARE,
}

private sealed interface PhotoLoadState {
    data object Loading : PhotoLoadState

    data class Loaded(
        val bitmap: ImageBitmap,
    ) : PhotoLoadState

    data object Failed : PhotoLoadState
}

/**
 * Full-screen in-app photo lightbox for inline MMS images with pinch-to-zoom, pan,
 * double-tap zoom toggle, and 48dp Close and Share controls.
 */
@Composable
internal fun MmsPhotoViewerDialog(
    part: ThreadMmsPart,
    onDismiss: () -> Unit,
    onShareClick: () -> Unit,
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

    var scale by remember(part.partUri) { mutableFloatStateOf(1f) }
    var offset by remember(part.partUri) { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
            ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .testTag("mms_photo_viewer_dialog"),
        ) {
            when (val current = photoState) {
                PhotoLoadState.Loading -> {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                PhotoLoadState.Failed -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.BrokenImage,
                            contentDescription = "Unable to load photo",
                            tint = Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            text = "Unable to load photo",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                        )
                    }
                }

                is PhotoLoadState.Loaded -> {
                    Image(
                        bitmap = current.bitmap,
                        contentDescription = part.filename ?: "MMS photo",
                        contentScale = ContentScale.Fit,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .pointerInput(part.partUri) {
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        val nextScale = (scale * zoom).coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)
                                        scale = nextScale
                                        offset =
                                            if (nextScale > MIN_ZOOM_SCALE) {
                                                offset + pan
                                            } else {
                                                Offset.Zero
                                            }
                                    }
                                }.pointerInput(part.partUri) {
                                    detectTapGestures(
                                        onDoubleTap = {
                                            if (scale > MIN_ZOOM_SCALE) {
                                                scale = MIN_ZOOM_SCALE
                                                offset = Offset.Zero
                                            } else {
                                                scale = DOUBLE_TAP_ZOOM_SCALE
                                            }
                                        },
                                    )
                                }.graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offset.x,
                                    translationY = offset.y,
                                ).testTag("mms_photo_viewer_image"),
                    )
                }
            }

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.45f),
                    shape = CircleShape,
                    modifier = Modifier.size(48.dp),
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("mms_photo_viewer_close"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close photo viewer",
                            tint = Color.White,
                        )
                    }
                }

                Text(
                    text = part.filename ?: "Photo",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp)
                            .semantics { heading() },
                )

                Surface(
                    color = Color.Black.copy(alpha = 0.45f),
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
                            contentDescription = "Share photo",
                            tint = Color.White,
                        )
                    }
                }
            }
        }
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
        return UNSUPPORTED_EXTERNAL_MEDIA_ERROR
    }

    val exported =
        try {
            withContext(Dispatchers.IO) {
                val slot = stagingStore.exportMediaPart(sourceUri = part.partUri, mimeType = normalizedMime)
                runCatching { WorkManagerMmsStagedFilePruneScheduler(context).scheduleOrphanPrune() }
                slot
            }
        } catch (_: IOException) {
            return "Unable to open this attachment. The file may no longer be available."
        } catch (_: SecurityException) {
            return "Unable to access this attachment right now."
        } catch (_: IllegalArgumentException) {
            return "Unable to open this attachment."
        }

    val intent = buildMmsMediaLaunchIntent(context, part, exported.contentUri, normalizedMime, action)
    return withContext(Dispatchers.Main.immediate) {
        try {
            context.startActivity(intent)
            null
        } catch (_: ActivityNotFoundException) {
            if (action == MmsMediaAction.SHARE) {
                "No installed app can share this photo."
            } else {
                "No installed app can open this ${friendlyMediaTypeLabel(normalizedMime)} attachment."
            }
        } catch (_: SecurityException) {
            "Unable to open this attachment in an external app."
        }
    }
}

private fun buildMmsMediaLaunchIntent(
    context: Context,
    part: ThreadMmsPart,
    contentUri: Uri,
    normalizedMime: String,
    action: MmsMediaAction,
): Intent =
    when (action) {
        MmsMediaAction.VIEW ->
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
            Intent.createChooser(sendIntent, "Share photo").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }
    }

internal fun friendlyMediaTypeLabel(normalizedMimeType: String): String =
    when {
        normalizedMimeType.startsWith("video/") -> "video"
        normalizedMimeType == "text/x-vcard" || normalizedMimeType == "text/vcard" -> "contact card"
        normalizedMimeType == "application/pdf" -> "PDF"
        normalizedMimeType.startsWith("audio/") -> "audio"
        normalizedMimeType.startsWith("image/") -> "photo"
        else -> "file"
    }

private const val UNSUPPORTED_EXTERNAL_MEDIA_ERROR =
    "For your security, this attachment type cannot be opened in an external app."
private const val MAX_LIGHTBOX_DIMENSION_PX = 2048
private const val MIN_ZOOM_SCALE = 1f
private const val DOUBLE_TAP_ZOOM_SCALE = 2.5f
private const val MAX_ZOOM_SCALE = 5f
