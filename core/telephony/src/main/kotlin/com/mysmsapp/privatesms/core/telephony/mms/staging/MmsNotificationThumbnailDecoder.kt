package com.mysmsapp.privatesms.core.telephony.mms.staging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import androidx.core.graphics.scale
import com.mysmsapp.privatesms.core.common.ExifOrientationHelper
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

private val SWAPPED_THUMBNAIL_ORIENTATIONS: IntArray =
    intArrayOf(
        ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_ROTATE_270,
        ExifInterface.ORIENTATION_TRANSPOSE,
        ExifInterface.ORIENTATION_TRANSVERSE,
    )

private data class ThumbnailSourceMetadata(
    val orientedLongestEdgePx: Int,
    val orientation: Int,
)

private fun openSourceInputStream(
    context: Context,
    sourceUri: Uri,
) = if (sourceUri.scheme == "file") {
    sourceUri.path
        ?.let(::File)
        ?.takeIf { it.isFile && it.canRead() }
        ?.inputStream()
} else {
    context.contentResolver.openInputStream(sourceUri)
}

private fun readThumbnailSourceMetadata(
    context: Context,
    sourceUri: Uri,
): ThumbnailSourceMetadata? {
    val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val boundsStream = openSourceInputStream(context, sourceUri) ?: return null
    boundsStream.use { stream ->
        BitmapFactory.decodeStream(stream, null, boundsOptions)
    }
    val srcWidth = boundsOptions.outWidth
    val srcHeight = boundsOptions.outHeight
    if (srcWidth <= 0 || srcHeight <= 0) return null

    val orientation =
        runCatching {
            openSourceInputStream(context, sourceUri)?.use { stream ->
                ExifOrientationHelper.readExifOrientation(stream)
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

    val orientedLongestEdge =
        if (orientation in SWAPPED_THUMBNAIL_ORIENTATIONS) {
            max(srcHeight, srcWidth)
        } else {
            max(srcWidth, srcHeight)
        }
    return ThumbnailSourceMetadata(
        orientedLongestEdgePx = orientedLongestEdge,
        orientation = orientation,
    )
}

@Suppress("TooGenericExceptionCaught")
internal fun decodeDownscaledOrientedBitmap(
    context: Context,
    sourceUri: Uri,
    maxLongestEdgePx: Int,
): Bitmap? {
    val metadata = readThumbnailSourceMetadata(context, sourceUri) ?: return null
    val decodeOptions =
        BitmapFactory.Options().apply {
            inSampleSize = computeThumbnailSampleSize(metadata.orientedLongestEdgePx, maxLongestEdgePx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
    val decoded =
        openSourceInputStream(context, sourceUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: return null

    var oriented: Bitmap? = null
    return try {
        oriented = ExifOrientationHelper.applyExifOrientation(decoded, metadata.orientation)
        if (oriented !== decoded && !decoded.isRecycled) {
            decoded.recycle()
        }
        val scaled = scaleDownBitmapToLongestEdge(oriented, maxLongestEdgePx)
        if (scaled !== oriented && !oriented.isRecycled) {
            oriented.recycle()
        }
        scaled
    } catch (t: Throwable) {
        oriented?.takeUnless(Bitmap::isRecycled)?.recycle()
        decoded.takeUnless(Bitmap::isRecycled)?.recycle()
        throw t
    }
}

private fun computeThumbnailSampleSize(
    longestEdgePx: Int,
    maxLongestEdgePx: Int,
): Int {
    var sampleSize = 1
    while (longestEdgePx / (sampleSize * 2) >= maxLongestEdgePx) {
        sampleSize *= 2
    }
    return max(1, sampleSize)
}

private fun scaleDownBitmapToLongestEdge(
    bitmap: Bitmap,
    maxLongestEdgePx: Int,
): Bitmap {
    val longestEdge = max(bitmap.width, bitmap.height)
    if (longestEdge <= maxLongestEdgePx) return bitmap
    val scale = maxLongestEdgePx.toFloat() / longestEdge.toFloat()
    val targetWidth = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
    val targetHeight = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
    return bitmap.scale(targetWidth, targetHeight)
}
