package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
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
 * transforms, active aspect preset, crop-mode toggle, active image load state, saving indicator,
 * and status announcements.
 */
@Stable
internal class StagedPhotoEditorState {
    val transformsByUri = mutableStateMapOf<String, StagedPhotoTransform>()
    val aspectPresetsByUri = mutableStateMapOf<String, PhotoCropAspectPreset>()
    var isCropMode by mutableStateOf(false)
    var isSaving by mutableStateOf(false)
    var isActiveImageLoaded by mutableStateOf(false)
    var statusAnnouncement by mutableStateOf<String?>(null)
    var activeImageSize by mutableStateOf(IntSize.Zero)

    val hasAnyPendingEdits: Boolean
        get() = transformsByUri.values.any { !it.isIdentity }

    val activeImageAspectRatio: Float
        get() =
            if (activeImageSize.width > 0 && activeImageSize.height > 0) {
                activeImageSize.width.toFloat() / activeImageSize.height.toFloat()
            } else {
                1f
            }

    fun transformFor(uri: String): StagedPhotoTransform = transformsByUri[uri] ?: StagedPhotoTransform.IDENTITY

    fun presetFor(uri: String): PhotoCropAspectPreset = aspectPresetsByUri[uri] ?: PhotoCropAspectPreset.FREE

    fun onPageChanged() {
        isCropMode = false
        statusAnnouncement = null
        isActiveImageLoaded = false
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

    fun savePendingItems(
        scope: CoroutineScope,
        attachments: List<StagedAttachmentItem>,
        saveHandler: (suspend (StagedAttachmentItem, StagedPhotoTransform) -> Boolean)?,
        saveFailedMessage: String,
        onDismiss: () -> Unit,
    ) {
        val pendingItems = pendingEditedItems(attachments)
        if (saveHandler == null || pendingItems.isEmpty() || isSaving) return
        isSaving = true
        statusAnnouncement = null
        scope.launch {
            var allSaved = true
            for (item in pendingItems) {
                val transform = transformFor(item.uri)
                if (transform.isIdentity) continue
                val saved = runCatching { saveHandler(item, transform) }.getOrDefault(false)
                if (saved) {
                    transformsByUri.remove(item.uri)
                    aspectPresetsByUri.remove(item.uri)
                } else {
                    allSaved = false
                }
            }
            isSaving = false
            if (allSaved) {
                isCropMode = false
                onDismiss()
            } else {
                statusAnnouncement = saveFailedMessage
            }
        }
    }
}

internal fun StagedPhotoEditorState.rotationFor(uri: String): Int = transformFor(uri).normalizedRotationDegrees

internal fun StagedPhotoEditorState.pendingEditedItems(attachments: List<StagedAttachmentItem>): List<StagedAttachmentItem> =
    attachments.filter { !transformFor(it.uri).isIdentity }

internal fun StagedPhotoEditorState.reconcileAttachments(attachments: List<StagedAttachmentItem>) {
    val activeUris = attachments.mapTo(HashSet(attachments.size)) { it.uri }
    transformsByUri.keys.retainAll(activeUris)
    aspectPresetsByUri.keys.retainAll(activeUris)
}

internal val StagedPhotoEditorStateSaver: Saver<StagedPhotoEditorState, Any> =
    listSaver(
        save = { state ->
            val transformEntries = state.transformsByUri.entries.toList()
            val transformUris = ArrayList<String>(transformEntries.size)
            val rotations = IntArray(transformEntries.size)
            val cropFloats = FloatArray(transformEntries.size * 4)
            transformEntries.forEachIndexed { index, (uri, transform) ->
                transformUris.add(uri)
                rotations[index] = transform.normalizedRotationDegrees
                val base = index * 4
                cropFloats[base] = transform.cropRect.left
                cropFloats[base + 1] = transform.cropRect.top
                cropFloats[base + 2] = transform.cropRect.right
                cropFloats[base + 3] = transform.cropRect.bottom
            }
            val presetEntries = state.aspectPresetsByUri.entries.toList()
            val presetUris = ArrayList<String>(presetEntries.size)
            val presetNames = ArrayList<String>(presetEntries.size)
            presetEntries.forEach { (uri, preset) ->
                presetUris.add(uri)
                presetNames.add(preset.name)
            }
            listOf(
                state.isCropMode,
                transformUris,
                rotations,
                cropFloats,
                presetUris,
                presetNames,
            )
        },
        restore = { saved ->
            StagedPhotoEditorState().apply {
                isCropMode = (saved.getOrNull(0) as? Boolean) ?: false
                val transformUris = saved.getOrNull(1) as? List<*>
                val rotations = saved.getOrNull(2) as? IntArray
                val cropFloats = saved.getOrNull(3) as? FloatArray
                if (transformUris != null && rotations != null && cropFloats != null) {
                    val count = minOf(transformUris.size, rotations.size, cropFloats.size / 4)
                    for (index in 0 until count) {
                        val uri = transformUris[index] as? String ?: continue
                        val base = index * 4
                        val rect =
                            NormalizedCropRect(
                                left = cropFloats[base],
                                top = cropFloats[base + 1],
                                right = cropFloats[base + 2],
                                bottom = cropFloats[base + 3],
                            ).clamped()
                        transformsByUri[uri] =
                            StagedPhotoTransform(
                                rotationDegrees = rotations[index],
                                cropRect = rect,
                            )
                    }
                }
                val presetUris = saved.getOrNull(4) as? List<*>
                val presetNames = saved.getOrNull(5) as? List<*>
                if (presetUris != null && presetNames != null) {
                    val count = minOf(presetUris.size, presetNames.size)
                    for (index in 0 until count) {
                        val uri = presetUris[index] as? String ?: continue
                        val presetName = presetNames[index] as? String ?: continue
                        val preset = PhotoCropAspectPreset.entries.firstOrNull { it.name == presetName } ?: continue
                        aspectPresetsByUri[uri] = preset
                    }
                }
            }
        },
    )

internal fun decodePreviewBitmapWithRotation(
    context: Context,
    uriString: String,
    rotationDegrees: Int,
    maxDimensionPx: Int,
    openInputStream: ((String) -> InputStream?)?,
): PhotoLightboxLoadedImage? {
    val rawBytes = readPreviewBytes(context, uriString, openInputStream) ?: return null
    val oriented = decodeBasePreviewBitmap(rawBytes, maxDimensionPx) ?: return null
    val finalBitmap = applyClockwiseRotationAndRecycleSource(oriented, rotationDegrees) ?: return null

    return PhotoLightboxLoadedImage(
        imageBitmap = finalBitmap.asImageBitmap(),
        onRelease = {
            if (!finalBitmap.isRecycled) {
                finalBitmap.recycle()
            }
        },
    )
}

internal fun decodeBasePreviewBitmap(
    rawBytes: ByteArray,
    maxDimensionPx: Int,
): Bitmap? {
    val decoded = decodeSampledPreviewBitmap(rawBytes, maxDimensionPx) ?: return null
    return applyExifAndRecycleSource(decoded, rawBytes)
}

internal fun computePreviewSampleSize(
    outWidth: Int,
    outHeight: Int,
    maxDimensionPx: Int,
): Int {
    val safeMax = max(1, maxDimensionPx)
    var sampleSize = 1
    while ((outWidth / sampleSize > safeMax || outHeight / sampleSize > safeMax) &&
        sampleSize <= Int.MAX_VALUE / 2
    ) {
        sampleSize *= 2
    }
    return max(1, sampleSize)
}

private fun decodeSampledPreviewBitmap(
    rawBytes: ByteArray,
    maxDimensionPx: Int,
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    try {
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
    } catch (_: OutOfMemoryError) {
        return null
    } catch (_: RuntimeException) {
        return null
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    val sampleSize = computePreviewSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return try {
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

private fun applyExifAndRecycleSource(
    decoded: Bitmap,
    rawBytes: ByteArray,
): Bitmap? =
    try {
        val exifOrientation = ExifOrientationHelper.readExifOrientation(rawBytes)
        val oriented = ExifOrientationHelper.applyExifOrientation(decoded, exifOrientation)
        if (oriented !== decoded && !decoded.isRecycled) {
            decoded.recycle()
        }
        oriented
    } catch (_: OutOfMemoryError) {
        if (!decoded.isRecycled) {
            decoded.recycle()
        }
        null
    } catch (_: RuntimeException) {
        if (!decoded.isRecycled) {
            decoded.recycle()
        }
        null
    }

internal fun applyClockwiseRotationAndRecycleSource(
    oriented: Bitmap,
    rotationDegrees: Int,
    createRotatedBitmap: (Bitmap, Matrix) -> Bitmap = { src, matrix ->
        Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    },
): Bitmap? {
    val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
    if (normalizedRotation == 0) return oriented
    val matrix = Matrix().apply { postRotate(normalizedRotation.toFloat()) }
    return try {
        val rotated = createRotatedBitmap(oriented, matrix)
        if (rotated !== oriented && !oriented.isRecycled) {
            oriented.recycle()
        }
        rotated
    } catch (_: OutOfMemoryError) {
        if (!oriented.isRecycled) {
            oriented.recycle()
        }
        null
    } catch (_: RuntimeException) {
        if (!oriented.isRecycled) {
            oriented.recycle()
        }
        null
    }
}

internal fun readPreviewBytes(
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
    return try {
        runCatching {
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
    } catch (_: OutOfMemoryError) {
        null
    }
}

internal const val MAX_EDITOR_PREVIEW_DIMENSION_PX = 1920
private const val PREVIEW_COPY_BUFFER_BYTES = 16 * 1024
private const val MAX_PREVIEW_STREAM_BYTES = 26 * 1024 * 1024
