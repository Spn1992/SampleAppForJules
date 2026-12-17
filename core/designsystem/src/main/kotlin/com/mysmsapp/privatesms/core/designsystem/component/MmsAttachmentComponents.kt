package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.ContactPage
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * UI-layer classification for staged MMS attachments rendered in [StagedAttachmentStrip].
 */
enum class StagedAttachmentKind {
    IMAGE,
    VIDEO,
    AUDIO,
    VCARD,
    FILE,
}

/**
 * UI-layer representation of a staged MMS attachment ready for preview and removal.
 */
data class StagedAttachmentItem(
    val uri: String,
    val displayName: String,
    val kind: StagedAttachmentKind,
)

/**
 * Horizontally scrollable strip of staged MMS attachments rendering `56.dp` image tiles
 * with `22.dp` circular remove badges and consistent non-image attachment chips.
 */
@Composable
fun StagedAttachmentStrip(
    attachments: List<StagedAttachmentItem>,
    onRemoveAttachment: (String) -> Unit,
    modifier: Modifier = Modifier,
    stripTestTag: String? = null,
    removeButtonTestTag: (Int) -> String = { index -> "remove_attachment_$index" },
) {
    val colors = MaterialTheme.colorScheme
    val rowModifier =
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = 2.dp)
            .let { base -> if (stripTestTag != null) base.testTag(stripTestTag) else base }

    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        attachments.forEachIndexed { index, attachment ->
            if (attachment.kind == StagedAttachmentKind.IMAGE) {
                Box(modifier = Modifier.size(56.dp)) {
                    SampledLocalImageThumbnail(
                        uriString = attachment.uri,
                        contentDescription = attachment.displayName,
                        maxDimensionPx = 192,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(12.dp)),
                    )
                    IconButton(
                        onClick = { onRemoveAttachment(attachment.uri) },
                        modifier =
                            Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 12.dp, y = (-12).dp)
                                .size(48.dp)
                                .testTag(removeButtonTestTag(index)),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(colors.inverseSurface.copy(alpha = 0.85f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription =
                                    stringResource(
                                        R.string.mms_attachment_remove_cd_format,
                                        attachment.displayName,
                                    ),
                                tint = colors.inverseOnSurface,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            } else {
                val chipIcon =
                    when (attachment.kind) {
                        StagedAttachmentKind.VCARD -> Icons.Outlined.ContactPage
                        StagedAttachmentKind.AUDIO -> Icons.Outlined.AudioFile
                        StagedAttachmentKind.VIDEO -> Icons.Outlined.Videocam
                        StagedAttachmentKind.FILE,
                        StagedAttachmentKind.IMAGE,
                        -> Icons.Outlined.Description
                    }
                Surface(
                    color = colors.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
                    modifier = Modifier.heightIn(min = 56.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = chipIcon,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = attachment.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 140.dp),
                        )
                        IconButton(
                            onClick = { onRemoveAttachment(attachment.uri) },
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag(removeButtonTestTag(index)),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription =
                                    stringResource(
                                        R.string.mms_attachment_remove_cd_format,
                                        attachment.displayName,
                                    ),
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Shared split attachment picker dropdown menu offering `"Photos & videos"` and
 * `"Audio & contact card"` actions with `48.dp` minimum touch heights and fallback click handling.
 */
@Composable
fun SplitAttachPickerMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onFallbackAttachClick: () -> Unit,
    onAttachVisualMediaClick: (() -> Unit)?,
    onAttachDocumentClick: (() -> Unit)?,
    mediaItemTestTag: String? = null,
    filesItemTestTag: String? = null,
    modifier: Modifier = Modifier,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.mms_attach_photos_videos)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.PhotoLibrary,
                    contentDescription = null,
                )
            },
            onClick = {
                onDismissRequest()
                (onAttachVisualMediaClick ?: onFallbackAttachClick).invoke()
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .let { base -> if (mediaItemTestTag != null) base.testTag(mediaItemTestTag) else base },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.mms_attach_audio_vcard)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Description,
                    contentDescription = null,
                )
            },
            onClick = {
                onDismissRequest()
                (onAttachDocumentClick ?: onFallbackAttachClick).invoke()
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .let { base -> if (filesItemTestTag != null) base.testTag(filesItemTestTag) else base },
        )
    }
}

/**
 * Decodes and renders a local image URI off the main thread using two-pass [BitmapFactory]
 * sampling, falling back to a bordered placeholder icon if decoding fails.
 */
@Composable
fun SampledLocalImageThumbnail(
    uriString: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    maxDimensionPx: Int = 192,
    placeholderIconSize: Dp = 22.dp,
) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = uriString, key2 = maxDimensionPx) {
        value =
            withContext(Dispatchers.IO) {
                decodeSampledLocalImage(context, uriString, maxDimensionPx)
            }
    }

    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = modifier,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Image,
                    contentDescription = contentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(placeholderIconSize),
                )
            }
        }
    }
}

/**
 * Decodes a local URI into an [ImageBitmap] using two-pass [BitmapFactory] power-of-two sampling
 * bounded by [maxDimensionPx]. Safe to invoke off the main thread; returns `null` if decoding fails.
 */
fun decodeSampledLocalImage(
    context: Context,
    uriString: String,
    maxDimensionPx: Int,
): ImageBitmap? {
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
    val safeMaxDimensionPx = max(1, maxDimensionPx)
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val boundsOk =
        runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            bounds.outWidth > 0 && bounds.outHeight > 0
        }.getOrDefault(false)
    if (!boundsOk) return null

    var sampleSize = 1
    while (bounds.outWidth / (sampleSize * 2) >= safeMaxDimensionPx &&
        bounds.outHeight / (sampleSize * 2) >= safeMaxDimensionPx
    ) {
        sampleSize *= 2
    }

    val decodeOpts =
        BitmapFactory.Options().apply {
            inSampleSize = max(1, sampleSize)
        }
    return runCatching {
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)?.asImageBitmap()
        }
    }.getOrNull()
}
