package com.mysmsapp.privatesms.core.designsystem.component

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.ContactPage
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.Collections
import java.util.WeakHashMap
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
 * Wrapping strip of staged MMS attachments backed by [PrivateSmsChipFlowRow], rendering `56.dp`
 * image tiles (when [showImageThumbnails] is `true` and the attachment has a non-blank URI) and
 * consistent attachment chips, with optional remove actions when [onRemoveAttachment] is non-null.
 */
@Composable
fun StagedAttachmentStrip(
    attachments: List<StagedAttachmentItem>,
    modifier: Modifier = Modifier,
    onRemoveAttachment: ((String) -> Unit)? = null,
    stripTestTag: String? = null,
    removeButtonTestTag: (Int) -> String = { index -> "remove_attachment_$index" },
    itemTestTag: ((Int) -> String)? = null,
    showImageThumbnails: Boolean = true,
    openInputStream: ((String) -> InputStream?)? = null,
    onPreviewAttachment: ((Int) -> Unit)? = null,
) {
    val rowModifier =
        modifier
            .padding(top = 4.dp, bottom = 2.dp)
            .let { base -> if (stripTestTag != null) base.testTag(stripTestTag) else base }

    PrivateSmsChipFlowRow(
        modifier = rowModifier,
        horizontalSpacing = 10.dp,
        verticalSpacing = 8.dp,
    ) {
        attachments.forEachIndexed { index, attachment ->
            val itemTagModifier =
                if (itemTestTag != null) Modifier.testTag(itemTestTag(index)) else Modifier
            val onRemove =
                onRemoveAttachment?.let { callback ->
                    { callback(attachment.uri) }
                }
            val onPreview =
                onPreviewAttachment?.let { callback ->
                    { callback(index) }
                }
            if (showImageThumbnails && attachment.kind == StagedAttachmentKind.IMAGE && attachment.uri.isNotBlank()) {
                StagedImageAttachmentTile(
                    attachment = attachment,
                    removeButtonTag = removeButtonTestTag(index),
                    onRemove = onRemove,
                    onPreview = onPreview,
                    previewTileTag = "preview_attachment_$index",
                    modifier = itemTagModifier,
                    openInputStream = openInputStream,
                )
            } else {
                StagedAttachmentChip(
                    attachment = attachment,
                    removeButtonTag = removeButtonTestTag(index),
                    onRemove = onRemove,
                    modifier = itemTagModifier,
                )
            }
        }
    }
}

@Composable
private fun StagedImageAttachmentTile(
    attachment: StagedAttachmentItem,
    removeButtonTag: String,
    onRemove: (() -> Unit)?,
    onPreview: (() -> Unit)? = null,
    previewTileTag: String? = null,
    modifier: Modifier = Modifier,
    openInputStream: ((String) -> InputStream?)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val previewCd =
        stringResource(
            R.string.mms_attachment_preview_edit_cd_format,
            attachment.displayName,
        )
    val previewActionLabel = stringResource(R.string.mms_attachment_preview_edit_action)
    val thumbnailModifier =
        buildStagedImageThumbnailModifier(
            previewCd = previewCd,
            previewActionLabel = previewActionLabel,
            onPreview = onPreview,
            previewTileTag = previewTileTag,
        )
    val containerSizeModifier =
        if (onRemove != null) {
            Modifier.size(width = 76.dp, height = 64.dp)
        } else {
            Modifier.size(56.dp)
        }
    Box(modifier = containerSizeModifier.then(modifier)) {
        val tilePlacementModifier =
            if (onRemove != null) {
                Modifier.align(Alignment.BottomStart).size(56.dp)
            } else {
                Modifier.fillMaxSize()
            }
        if (onPreview != null) {
            Box(modifier = tilePlacementModifier.then(thumbnailModifier)) {
                SampledLocalImageThumbnail(
                    uriString = attachment.uri,
                    contentDescription = attachment.displayName,
                    maxDimensionPx = 192,
                    openInputStream = openInputStream,
                    modifier = Modifier.fillMaxSize().clearAndSetSemantics {},
                )
            }
        } else {
            SampledLocalImageThumbnail(
                uriString = attachment.uri,
                contentDescription = attachment.displayName,
                maxDimensionPx = 192,
                openInputStream = openInputStream,
                modifier = tilePlacementModifier.then(thumbnailModifier),
            )
        }
        if (onRemove != null) {
            IconButton(
                onClick = onRemove,
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 6.dp, y = (-8).dp)
                        .size(48.dp)
                        .testTag(removeButtonTag),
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
    }
}

@Composable
private fun buildStagedImageThumbnailModifier(
    previewCd: String,
    previewActionLabel: String,
    onPreview: (() -> Unit)?,
    previewTileTag: String?,
): Modifier {
    val base = Modifier.fillMaxSize().clip(MaterialTheme.shapes.medium)
    if (onPreview == null) return base
    val clickable =
        base
            .clickable(
                role = Role.Button,
                onClickLabel = previewActionLabel,
                onClick = onPreview,
            ).semantics(mergeDescendants = true) {
                contentDescription = previewCd
                customActions =
                    listOf(
                        CustomAccessibilityAction(label = previewActionLabel) {
                            onPreview()
                            true
                        },
                    )
            }
    return if (previewTileTag != null) clickable.testTag(previewTileTag) else clickable
}

@Composable
private fun StagedAttachmentChip(
    attachment: StagedAttachmentItem,
    removeButtonTag: String,
    onRemove: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isRemovable = onRemove != null
    val surfaceModifier =
        Modifier
            .heightIn(min = 56.dp)
            .let { base -> if (!isRemovable) base.semantics(mergeDescendants = true) {} else base }
            .then(modifier)
    val rowPaddingModifier =
        if (isRemovable) {
            Modifier.padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp)
        } else {
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        }
    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier = surfaceModifier,
    ) {
        Row(
            modifier = rowPaddingModifier,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = attachment.kind.chipIcon(),
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(20.dp),
            )
            val fontScale = LocalDensity.current.fontScale
            val chipTextMaxWidth = (140f * fontScale.coerceAtLeast(1f)).dp.coerceAtMost(240.dp)
            Text(
                text = attachment.displayName,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurface,
                maxLines = if (fontScale >= 1.5f) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = chipTextMaxWidth),
            )
            if (onRemove != null) {
                IconButton(
                    onClick = onRemove,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag(removeButtonTag),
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

private fun StagedAttachmentKind.chipIcon(): ImageVector =
    when (this) {
        StagedAttachmentKind.IMAGE -> Icons.Outlined.Image
        StagedAttachmentKind.VCARD -> Icons.Outlined.ContactPage
        StagedAttachmentKind.AUDIO -> Icons.Outlined.AudioFile
        StagedAttachmentKind.VIDEO -> Icons.Outlined.Videocam
        StagedAttachmentKind.FILE -> Icons.Outlined.Description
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
    openInputStream: ((String) -> InputStream?)? = null,
) {
    val context = LocalContext.current
    val cachedBitmap =
        remember(uriString, maxDimensionPx) {
            getCachedSampledLocalImage(uriString, maxDimensionPx)
        }
    val bitmap by produceState<ImageBitmap?>(
        initialValue = cachedBitmap,
        key1 = uriString,
        key2 = maxDimensionPx,
        key3 = openInputStream,
    ) {
        if (cachedBitmap != null) {
            value = cachedBitmap
            return@produceState
        }
        value = null
        value =
            withContext(Dispatchers.IO) {
                decodeSampledLocalImage(
                    context = context,
                    uriString = uriString,
                    maxDimensionPx = maxDimensionPx,
                    openInputStream = openInputStream,
                )
            }
    }

    val loaded = cachedBitmap ?: bitmap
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
            shape = MaterialTheme.shapes.small,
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

private const val BYTES_PER_KIB = 1024
private const val FALLBACK_BYTES_PER_PIXEL = 4
private const val MIN_IMAGE_CACHE_KIB = 4 * 1024
private const val MAX_IMAGE_CACHE_KIB = 16 * 1024
private const val HEAP_MEMORY_FRACTION_DIVISOR = 16L
private const val MAX_SINGLE_ENTRY_BUDGET_DIVISOR = 4
internal const val MAX_CACHED_LOCAL_IMAGE_DIMENSION_PX = 1024

internal class SampledLocalImageMemoryCache(
    val maxSizeKiB: Int,
) {
    private val safeMaxSizeKiB = max(1, maxSizeKiB)
    private val cache =
        object : LruCache<String, ImageBitmap>(safeMaxSizeKiB) {
            override fun sizeOf(
                key: String,
                value: ImageBitmap,
            ): Int = estimateImageBitmapKiB(value)
        }

    fun get(
        uriString: String,
        maxDimensionPx: Int,
    ): ImageBitmap? {
        val safeMaxDim = max(1, maxDimensionPx)
        if (safeMaxDim > MAX_CACHED_LOCAL_IMAGE_DIMENSION_PX) return null
        return cache.get(buildCacheKey(uriString, safeMaxDim))
    }

    fun put(
        uriString: String,
        maxDimensionPx: Int,
        bitmap: ImageBitmap,
    ): Boolean {
        val safeMaxDim = max(1, maxDimensionPx)
        if (safeMaxDim > MAX_CACHED_LOCAL_IMAGE_DIMENSION_PX) return false
        val entryKiB = estimateImageBitmapKiB(bitmap)
        val maxEntryKiB = max(1, safeMaxSizeKiB / MAX_SINGLE_ENTRY_BUDGET_DIVISOR)
        if (entryKiB > maxEntryKiB) return false
        cache.put(buildCacheKey(uriString, safeMaxDim), bitmap)
        return true
    }

    fun evictAll() {
        cache.evictAll()
    }

    fun trimToHalf() {
        cache.trimToSize(safeMaxSizeKiB / 2)
    }

    fun sizeKiB(): Int = cache.size()

    companion object {
        internal fun buildCacheKey(
            uriString: String,
            maxDimensionPx: Int,
        ): String = "$uriString@$maxDimensionPx"

        internal fun estimateImageBitmapKiB(bitmap: ImageBitmap): Int {
            val bytes =
                runCatching { bitmap.asAndroidBitmap().allocationByteCount }
                    .getOrElse { bitmap.width * bitmap.height * FALLBACK_BYTES_PER_PIXEL }
            return max(1, bytes / BYTES_PER_KIB)
        }

        internal fun defaultBudgetKiB(): Int {
            val heapFractionKiB =
                (Runtime.getRuntime().maxMemory() / BYTES_PER_KIB.toLong() / HEAP_MEMORY_FRACTION_DIVISOR)
                    .toInt()
            return heapFractionKiB.coerceIn(MIN_IMAGE_CACHE_KIB, MAX_IMAGE_CACHE_KIB)
        }
    }
}

private val sampledLocalImageCache =
    SampledLocalImageMemoryCache(SampledLocalImageMemoryCache.defaultBudgetKiB())

private val registeredTrimCallbackContexts =
    Collections.newSetFromMap(WeakHashMap<Context, Boolean>())

private val sampledLocalImageMemoryCallbacks =
    object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            when {
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> sampledLocalImageCache.evictAll()
                level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> sampledLocalImageCache.trimToHalf()
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
            sampledLocalImageCache.evictAll()
        }
    }

private fun registerMemoryTrimCallbackIfNeeded(context: Context) {
    val appContext = context.applicationContext ?: return
    val shouldRegister =
        synchronized(registeredTrimCallbackContexts) {
            registeredTrimCallbackContexts.add(appContext)
        }
    if (shouldRegister) {
        runCatching {
            appContext.registerComponentCallbacks(sampledLocalImageMemoryCallbacks)
        }
    }
}

/**
 * Synchronously looks up a previously decoded local image thumbnail from the bounded in-memory
 * cache. Returns `null` on a cache miss or when [maxDimensionPx] exceeds the thumbnail cache cap.
 */
fun getCachedSampledLocalImage(
    uriString: String,
    maxDimensionPx: Int,
): ImageBitmap? = sampledLocalImageCache.get(uriString, maxDimensionPx)

/**
 * Evicts all cached local image thumbnails from memory (for example on full data erasure or
 * memory pressure).
 */
fun clearSampledLocalImageCache() {
    sampledLocalImageCache.evictAll()
}

/**
 * Decodes a local URI into an [ImageBitmap] using two-pass [BitmapFactory] power-of-two sampling
 * bounded by [maxDimensionPx]. Safe to invoke off the main thread; returns `null` if decoding fails.
 *
 * When [openInputStream] is supplied and returns a non-null stream for [uriString], it is tried
 * before falling back to [Context.getContentResolver]. If the custom stream supports
 * [InputStream.markSupported], it is marked before bounds inspection and reset before pixel
 * decoding so encrypted streams decrypt only once per cache miss.
 */
fun decodeSampledLocalImage(
    context: Context,
    uriString: String,
    maxDimensionPx: Int,
    openInputStream: ((String) -> InputStream?)? = null,
): ImageBitmap? {
    registerMemoryTrimCallbackIfNeeded(context)
    val safeMaxDimensionPx = max(1, maxDimensionPx)
    sampledLocalImageCache.get(uriString, safeMaxDimensionPx)?.let { return it }

    val customStream = openInputStream?.let { opener -> runCatching { opener(uriString) }.getOrNull() }
    val decoded =
        if (customStream != null) {
            SampledImageStreamDecoder.decodeFromCustomStream(
                initialStream = customStream,
                reopenStream = { runCatching { openInputStream.invoke(uriString) }.getOrNull() },
                safeMaxDimensionPx = safeMaxDimensionPx,
            )
        } else {
            SampledImageStreamDecoder.decodeFromContentResolver(
                context = context,
                uriString = uriString,
                safeMaxDimensionPx = safeMaxDimensionPx,
            )
        }
    if (decoded != null) {
        sampledLocalImageCache.put(uriString, safeMaxDimensionPx, decoded)
    }
    return decoded
}

private object SampledImageStreamDecoder {
    fun calculateSampleSize(
        outWidth: Int,
        outHeight: Int,
        safeMaxDimensionPx: Int,
    ): Int {
        var sampleSize = 1
        while (outWidth / (sampleSize * 2) >= safeMaxDimensionPx &&
            outHeight / (sampleSize * 2) >= safeMaxDimensionPx
        ) {
            sampleSize *= 2
        }
        return max(1, sampleSize)
    }

    fun decodeFromCustomStream(
        initialStream: InputStream,
        reopenStream: () -> InputStream?,
        safeMaxDimensionPx: Int,
    ): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (initialStream.markSupported()) {
            return runCatching {
                initialStream.use { stream ->
                    stream.mark(Int.MAX_VALUE)
                    BitmapFactory.decodeStream(stream, null, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@use null
                    stream.reset()
                    val decodeOpts =
                        BitmapFactory.Options().apply {
                            inSampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, safeMaxDimensionPx)
                        }
                    BitmapFactory.decodeStream(stream, null, decodeOpts)?.asImageBitmap()
                }
            }.getOrNull()
        }

        val boundsOk =
            runCatching {
                initialStream.use { stream ->
                    BitmapFactory.decodeStream(stream, null, bounds)
                }
                bounds.outWidth > 0 && bounds.outHeight > 0
            }.getOrDefault(false)
        if (!boundsOk) return null

        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, safeMaxDimensionPx)
            }
        return runCatching {
            reopenStream()?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)?.asImageBitmap()
            }
        }.getOrNull()
    }

    fun decodeFromContentResolver(
        context: Context,
        uriString: String,
        safeMaxDimensionPx: Int,
    ): ImageBitmap? {
        val uri = runCatching { uriString.toUri() }.getOrNull() ?: return null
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

        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, safeMaxDimensionPx)
            }
        return runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)?.asImageBitmap()
            }
        }.getOrNull()
    }
}
