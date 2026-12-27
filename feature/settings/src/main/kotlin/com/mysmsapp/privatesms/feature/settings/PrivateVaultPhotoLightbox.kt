package com.mysmsapp.privatesms.feature.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.common.ExifOrientationHelper
import com.mysmsapp.privatesms.core.designsystem.component.PhotoLightboxLabels
import com.mysmsapp.privatesms.core.designsystem.component.PhotoLightboxLoadedImage
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPhotoLightbox
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.security.AttachmentCryptoException
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import java.io.IOException
import java.io.InputStream
import kotlin.math.max

/**
 * Holds an in-memory decoded [Bitmap] and its Compose [ImageBitmap] wrapper so callers can
 * deterministically release native bitmap memory on dialog dismissal or vault lock.
 */
class DecodedVaultBitmap(
    val bitmap: Bitmap,
    val imageBitmap: ImageBitmap = bitmap.asImageBitmap(),
) {
    fun release() {
        if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
    }
}

internal const val MAX_VAULT_LIGHTBOX_DIMENSION_PX = 2048
private const val VAULT_PHOTO_LIGHTBOX_MAX_ZOOM_SCALE = 4f

/**
 * Decrypts and decodes an encrypted `.tink` vault image strictly in memory using two-pass
 * [BitmapFactory] power-of-two sampling bounded by [maxDimensionPx].
 *
 * Zero plaintext files are written to disk, cache, MediaStore, or TelephonyProvider.
 * Returns `null` without throwing if the `.tink` file is missing, corrupted, or undecodable.
 */
internal fun decodeEncryptedVaultImage(
    attachmentCrypto: TinkStreamingAttachmentCrypto,
    metadata: EncryptedAttachmentMetadata,
    maxDimensionPx: Int = MAX_VAULT_LIGHTBOX_DIMENSION_PX,
): DecodedVaultBitmap? =
    decodeEncryptedVaultImage(
        openDecryptingStream = attachmentCrypto::openDecryptingInputStream,
        metadata = metadata,
        maxDimensionPx = maxDimensionPx,
    )

@Suppress("TooGenericExceptionCaught")
internal fun decodeEncryptedVaultImage(
    openDecryptingStream: (EncryptedAttachmentMetadata) -> InputStream,
    metadata: EncryptedAttachmentMetadata,
    maxDimensionPx: Int = MAX_VAULT_LIGHTBOX_DIMENSION_PX,
): DecodedVaultBitmap? {
    val safeMaxDimensionPx = max(1, maxDimensionPx)
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openDecryptingStream(metadata).use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }

        val sampleSize =
            computeVaultPowerOfTwoSampleSize(
                rawWidth = bounds.outWidth,
                rawHeight = bounds.outHeight,
                maxDimensionPx = safeMaxDimensionPx,
            )

        val decodeOptions =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
            }
        val decodedBitmap =
            openDecryptingStream(metadata).use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            } ?: return null

        val orientedBitmap =
            applyBestEffortExifOrientation(
                decodedBitmap = decodedBitmap,
                openDecryptingStream = openDecryptingStream,
                metadata = metadata,
            )
        DecodedVaultBitmap(bitmap = orientedBitmap)
    } catch (_: AttachmentCryptoException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

internal fun computeVaultPowerOfTwoSampleSize(
    rawWidth: Int,
    rawHeight: Int,
    maxDimensionPx: Int,
): Int {
    val safeMax = max(1, maxDimensionPx)
    var sampleSize = 1
    while ((rawWidth / sampleSize > safeMax || rawHeight / sampleSize > safeMax) &&
        sampleSize <= Int.MAX_VALUE / 2
    ) {
        sampleSize *= 2
    }
    return max(1, sampleSize)
}

@Suppress("TooGenericExceptionCaught")
private fun applyBestEffortExifOrientation(
    decodedBitmap: Bitmap,
    openDecryptingStream: (EncryptedAttachmentMetadata) -> InputStream,
    metadata: EncryptedAttachmentMetadata,
): Bitmap {
    val orientation =
        try {
            openDecryptingStream(metadata).use { stream ->
                ExifOrientationHelper.readExifOrientation(stream)
            }
        } catch (_: Exception) {
            return decodedBitmap
        }
    return try {
        val rotated = ExifOrientationHelper.applyExifOrientation(decodedBitmap, orientation)
        if (rotated !== decodedBitmap && !decodedBitmap.isRecycled) {
            decodedBitmap.recycle()
        }
        rotated
    } catch (_: OutOfMemoryError) {
        decodedBitmap
    } catch (_: RuntimeException) {
        decodedBitmap
    }
}

/**
 * Full-screen `FLAG_SECURE` photo lightbox for Private Vault encrypted MMS images.
 *
 * Decrypts images strictly in memory, omits Save and Share export actions, supports pinch zoom,
 * double-tap zoom, pan, accessible Prev/Next navigation, polite live-region page announcements,
 * resets vault auto-lock inactivity timers on interaction, and releases decoded bitmaps on
 * dismissal or vault lock.
 */
@Composable
internal fun PrivateVaultPhotoLightboxDialog(
    photos: List<VaultAttachmentMetadata>,
    initialIndex: Int,
    onDecodeVaultImage: suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?,
    onUserInteraction: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (photos.isEmpty()) return
    FlagSecureScreenEffect(enabled = true)

    PrivateSmsPhotoLightbox(
        items = photos,
        itemKey = { page, photo ->
            "$page:${photo.encryptedAttachment?.relativeFilePath ?: photo.displayName ?: photo.mimeType}"
        },
        itemTitle = { photo ->
            photo.displayName ?: stringResource(R.string.private_vault_photo_lightbox_default_title)
        },
        itemContentDescription = { photo ->
            photo.displayName ?: stringResource(R.string.private_vault_photo_lightbox_default_cd)
        },
        loadPageImage = { photo ->
            val metadata = photo.encryptedAttachment
            if (metadata == null) {
                null
            } else {
                onDecodeVaultImage(metadata, MAX_VAULT_LIGHTBOX_DIMENSION_PX)?.let { decoded ->
                    PhotoLightboxLoadedImage(
                        imageBitmap = decoded.imageBitmap,
                        onRelease = decoded::release,
                    )
                }
            }
        },
        onDismiss = onDismiss,
        initialIndex = initialIndex,
        securePolicy = SecureFlagPolicy.SecureOn,
        maxZoomScale = VAULT_PHOTO_LIGHTBOX_MAX_ZOOM_SCALE,
        testTagPrefix = "vault_photo_lightbox",
        enableDirectionalArrowNavigation = false,
        onUserInteraction = onUserInteraction,
        pageCounterFormatter = { currentPage, totalPages ->
            stringResource(
                R.string.private_vault_photo_lightbox_page_counter_format,
                currentPage + 1,
                totalPages,
            )
        },
        labels =
            PhotoLightboxLabels(
                closeContentDescription = stringResource(R.string.private_vault_photo_lightbox_close_cd),
                loadingContentDescription = stringResource(R.string.private_vault_photo_lightbox_loading_cd),
                loadFailedMessage = stringResource(R.string.private_vault_photo_lightbox_load_failed),
                previousContentDescription = stringResource(R.string.private_vault_photo_lightbox_previous_cd),
                nextContentDescription = stringResource(R.string.private_vault_photo_lightbox_next_cd),
                zoomInContentDescription = stringResource(R.string.private_vault_photo_lightbox_zoom_in_cd),
                zoomOutContentDescription = stringResource(R.string.private_vault_photo_lightbox_zoom_out_cd),
                resetZoomContentDescription = stringResource(R.string.private_vault_photo_lightbox_reset_zoom_cd),
                panLeftContentDescription = stringResource(R.string.private_vault_photo_lightbox_pan_left_cd),
                panUpContentDescription = stringResource(R.string.private_vault_photo_lightbox_pan_up_cd),
                panDownContentDescription = stringResource(R.string.private_vault_photo_lightbox_pan_down_cd),
                panRightContentDescription = stringResource(R.string.private_vault_photo_lightbox_pan_right_cd),
                retryActionLabel = stringResource(R.string.vault_action_retry),
            ),
        topBarActions = null,
    )
}
