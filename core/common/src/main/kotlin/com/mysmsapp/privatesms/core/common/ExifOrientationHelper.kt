package com.mysmsapp.privatesms.core.common

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Shared EXIF bitmap orientation parser and matrix transformer backed by
 * [android.media.ExifInterface], [android.graphics.Matrix], and [android.graphics.Bitmap].
 */
object ExifOrientationHelper {
    val TRANSFORMABLE_ORIENTATIONS: Set<Int> =
        setOf(
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
            ExifInterface.ORIENTATION_ROTATE_180,
            ExifInterface.ORIENTATION_FLIP_VERTICAL,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE,
            ExifInterface.ORIENTATION_ROTATE_270,
        )

    fun readExifOrientation(inputStream: InputStream): Int =
        readExifOrientation(inputStream) { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }

    fun readExifOrientation(bytes: ByteArray): Int = readExifOrientation(ByteArrayInputStream(bytes))

    internal fun readExifOrientation(
        inputStream: InputStream,
        orientationReader: (InputStream) -> Int,
    ): Int =
        try {
            val rawOrientation = orientationReader(inputStream)
            if (rawOrientation in TRANSFORMABLE_ORIENTATIONS) {
                rawOrientation
            } else {
                ExifInterface.ORIENTATION_NORMAL
            }
        } catch (_: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        } catch (_: IllegalArgumentException) {
            ExifInterface.ORIENTATION_NORMAL
        }

    internal fun readExifOrientation(
        bytes: ByteArray,
        orientationReader: (InputStream) -> Int,
    ): Int = readExifOrientation(ByteArrayInputStream(bytes), orientationReader)

    fun applyExifOrientation(
        bitmap: Bitmap,
        orientation: Int,
    ): Bitmap =
        applyExifOrientation(
            bitmap = bitmap,
            orientation = orientation,
            matrixFactory = ::Matrix,
            bitmapFactory = { src, matrix ->
                Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
            },
        )

    internal fun applyExifOrientation(
        bitmap: Bitmap,
        orientation: Int,
        matrixFactory: () -> Matrix,
        bitmapFactory: (Bitmap, Matrix) -> Bitmap,
    ): Bitmap {
        if (orientation !in TRANSFORMABLE_ORIENTATIONS) {
            return bitmap
        }
        val matrix = matrixFactory()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return bitmap
        }
        return bitmapFactory(bitmap, matrix)
    }
}
