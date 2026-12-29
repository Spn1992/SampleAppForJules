package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.common.ExifOrientationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.max

/**
 * State holder for [StagedPhotoPreviewEditDialog] encapsulating per-photo rotation/crop
 * transforms, active aspect preset, crop-mode toggle, saving indicator, and status announcements.
 */
@Stable
internal class StagedPhotoEditorState {
    val transformsByUri = mutableStateMapOf<String, StagedPhotoTransform>()
    val aspectPresetsByUri = mutableStateMapOf<String, PhotoCropAspectPreset>()
    var isCropMode by mutableStateOf(false)
    var isSaving by mutableStateOf(false)
    var statusAnnouncement by mutableStateOf<String?>(null)
    var activeImageSize by mutableStateOf(IntSize.Zero)

    fun transformFor(uri: String): StagedPhotoTransform = transformsByUri[uri] ?: StagedPhotoTransform.IDENTITY

    fun presetFor(uri: String): PhotoCropAspectPreset = aspectPresetsByUri[uri] ?: PhotoCropAspectPreset.FREE

    fun rotationFor(uri: String): Int = transformFor(uri).normalizedRotationDegrees

    val activeImageAspectRatio: Float
        get() =
            if (activeImageSize.width > 0 && activeImageSize.height > 0) {
                activeImageSize.width.toFloat() / activeImageSize.height.toFloat()
            } else {
                1f
            }

    fun onPageChanged() {
        isCropMode = false
        statusAnnouncement = null
    }

    fun rotateClockwise90(
        uri: String,
        announcementTemplate: String,
    ) {
        val next = transformFor(uri).rotatedClockwise90()
        transformsByUri[uri] = next
        aspectPresetsByUri[uri] = PhotoCropAspectPreset.FREE
        statusAnnouncement = String.format(announcementTemplate, next.normalizedRotationDegrees)
    }

    fun selectPreset(
        uri: String,
        preset: PhotoCropAspectPreset,
    ) {
        aspectPresetsByUri[uri] = preset
        val fitted = fitCropRectToAspectPreset(preset, activeImageAspectRatio)
        transformsByUri[uri] = transformFor(uri).copy(cropRect = fitted)
    }

    fun updateCropRect(
        uri: String,
        cropRect: NormalizedCropRect,
    ) {
        transformsByUri[uri] = transformFor(uri).copy(cropRect = cropRect)
    }

    fun reset(
        uri: String,
        resetAnnouncement: String,
    ) {
        transformsByUri.remove(uri)
        aspectPresetsByUri.remove(uri)
        isCropMode = false
        statusAnnouncement = resetAnnouncement
    }

    fun removeItem(
        uri: String,
        remainingCount: Int,
        onRemove: (String) -> Unit,
        onDismiss: () -> Unit,
    ) {
        if (isSaving) return
        transformsByUri.remove(uri)
        aspectPresetsByUri.remove(uri)
        isCropMode = false
        onRemove(uri)
        if (remainingCount <= 1) {
            onDismiss()
        }
    }

    fun saveItem(
        scope: CoroutineScope,
        item: StagedAttachmentItem,
        saveHandler: (suspend (StagedAttachmentItem, StagedPhotoTransform) -> Boolean)?,
        saveFailedMessage: String,
        onDismiss: () -> Unit,
    ) {
        val transform = transformFor(item.uri)
        if (saveHandler == null || transform.isIdentity || isSaving) return
        isSaving = true
        statusAnnouncement = null
        scope.launch {
            val saved = runCatching { saveHandler(item, transform) }.getOrDefault(false)
            isSaving = false
            if (saved) {
                transformsByUri.remove(item.uri)
                aspectPresetsByUri.remove(item.uri)
                isCropMode = false
                onDismiss()
            } else {
                statusAnnouncement = saveFailedMessage
            }
        }
    }
}

internal fun decodePreviewBitmapWithRotation(
    context: Context,
    uriString: String,
    rotationDegrees: Int,
    maxDimensionPx: Int,
    openInputStream: ((String) -> InputStream?)?,
): PhotoLightboxLoadedImage? {
    val rawBytes = readPreviewBytes(context, uriString, openInputStream) ?: return null
    val decoded = decodeSampledPreviewBitmap(rawBytes, maxDimensionPx) ?: return null
    val oriented = applyExifAndRecycleSource(decoded, rawBytes)
    val finalBitmap = applyClockwiseRotationAndRecycleSource(oriented, rotationDegrees)

    return PhotoLightboxLoadedImage(
        imageBitmap = finalBitmap.asImageBitmap(),
        onRelease = {
            if (!finalBitmap.isRecycled) {
                finalBitmap.recycle()
            }
        },
    )
}

private fun decodeSampledPreviewBitmap(
    rawBytes: ByteArray,
    maxDimensionPx: Int,
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sampleSize = 1
    val safeMax = max(1, maxDimensionPx)
    while (bounds.outWidth / (sampleSize * 2) >= safeMax &&
        bounds.outHeight / (sampleSize * 2) >= safeMax
    ) {
        sampleSize *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = max(1, sampleSize) }
    return BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
}

private fun applyExifAndRecycleSource(
    decoded: Bitmap,
    rawBytes: ByteArray,
): Bitmap {
    val exifOrientation = ExifOrientationHelper.readExifOrientation(rawBytes)
    val oriented = ExifOrientationHelper.applyExifOrientation(decoded, exifOrientation)
    if (oriented !== decoded && !decoded.isRecycled) {
        decoded.recycle()
    }
    return oriented
}

private fun applyClockwiseRotationAndRecycleSource(
    oriented: Bitmap,
    rotationDegrees: Int,
): Bitmap {
    val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
    if (normalizedRotation == 0) return oriented
    val matrix = Matrix().apply { postRotate(normalizedRotation.toFloat()) }
    val rotated = Bitmap.createBitmap(oriented, 0, 0, oriented.width, oriented.height, matrix, true)
    if (rotated !== oriented && !oriented.isRecycled) {
        oriented.recycle()
    }
    return rotated
}

private fun readPreviewBytes(
    context: Context,
    uriString: String,
    openInputStream: ((String) -> InputStream?)?,
): ByteArray? {
    val stream =
        openInputStream?.let { opener -> runCatching { opener(uriString) }.getOrNull() }
            ?: runCatching {
                val uri = uriString.toUri()
                context.contentResolver.openInputStream(uri)
            }.getOrNull()
            ?: return null
    return runCatching {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(PREVIEW_COPY_BUFFER_BYTES)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_PREVIEW_STREAM_BYTES) return@use null
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
    }.getOrNull()
}

internal const val MAX_EDITOR_PREVIEW_DIMENSION_PX = 1920
private const val PREVIEW_COPY_BUFFER_BYTES = 16 * 1024
private const val MAX_PREVIEW_STREAM_BYTES = 26 * 1024 * 1024
