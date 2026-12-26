package com.mysmsapp.privatesms.core.common

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.ExifInterface
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class ExifOrientationHelperTest {
    @Test
    fun `TRANSFORMABLE_ORIENTATIONS contains all seven non-normal orientations only`() {
        val expected =
            setOf(
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                ExifInterface.ORIENTATION_ROTATE_180,
                ExifInterface.ORIENTATION_FLIP_VERTICAL,
                ExifInterface.ORIENTATION_TRANSPOSE,
                ExifInterface.ORIENTATION_ROTATE_90,
                ExifInterface.ORIENTATION_TRANSVERSE,
                ExifInterface.ORIENTATION_ROTATE_270,
            )

        assertEquals(7, ExifOrientationHelper.TRANSFORMABLE_ORIENTATIONS.size)
        assertEquals(expected, ExifOrientationHelper.TRANSFORMABLE_ORIENTATIONS)
        assertFalse(ExifInterface.ORIENTATION_NORMAL in ExifOrientationHelper.TRANSFORMABLE_ORIENTATIONS)
        assertFalse(ExifInterface.ORIENTATION_UNDEFINED in ExifOrientationHelper.TRANSFORMABLE_ORIENTATIONS)
    }

    @Test
    fun `readExifOrientation returns each of the seven transformable orientations`() {
        for (orientation in ExifOrientationHelper.TRANSFORMABLE_ORIENTATIONS) {
            val streamResult =
                ExifOrientationHelper.readExifOrientation(ByteArrayInputStream(byteArrayOf(1, 2, 3))) {
                    orientation
                }
            val bytesResult =
                ExifOrientationHelper.readExifOrientation(byteArrayOf(1, 2, 3)) { stream ->
                    assertEquals(3, stream.readBytes().size)
                    orientation
                }

            assertEquals(orientation, streamResult)
            assertEquals(orientation, bytesResult)
        }
    }

    @Test
    fun `readExifOrientation falls back to ORIENTATION_NORMAL for normal undefined and unknown values`() {
        val nonTransformableValues =
            listOf(
                ExifInterface.ORIENTATION_NORMAL,
                ExifInterface.ORIENTATION_UNDEFINED,
                -1,
                9,
                99,
            )

        for (rawValue in nonTransformableValues) {
            val result =
                ExifOrientationHelper.readExifOrientation(ByteArrayInputStream(ByteArray(0))) {
                    rawValue
                }
            assertEquals(ExifInterface.ORIENTATION_NORMAL, result)
        }
    }

    @Test
    fun `readExifOrientation falls back to ORIENTATION_NORMAL on IOException and IllegalArgumentException`() {
        val ioFallback =
            ExifOrientationHelper.readExifOrientation(ByteArrayInputStream("corrupt".toByteArray())) {
                throw IOException("malformed exif header")
            }
        val illegalArgFallback =
            ExifOrientationHelper.readExifOrientation("invalid".toByteArray()) {
                throw IllegalArgumentException("unsupported stream")
            }

        assertEquals(ExifInterface.ORIENTATION_NORMAL, ioFallback)
        assertEquals(ExifInterface.ORIENTATION_NORMAL, illegalArgFallback)
    }

    @Test
    fun `applyExifOrientation returns original bitmap unchanged for normal undefined and unknown orientations`() {
        val original = mockk<Bitmap>(relaxed = true)
        var matrixCreated = false
        var bitmapCreated = false

        for (orientation in listOf(ExifInterface.ORIENTATION_NORMAL, ExifInterface.ORIENTATION_UNDEFINED, 99)) {
            val result =
                ExifOrientationHelper.applyExifOrientation(
                    bitmap = original,
                    orientation = orientation,
                    matrixFactory = {
                        matrixCreated = true
                        mockk(relaxed = true)
                    },
                    bitmapFactory = { _, _ ->
                        bitmapCreated = true
                        mockk(relaxed = true)
                    },
                )
            assertSame(original, result)
        }

        assertFalse(matrixCreated)
        assertFalse(bitmapCreated)
    }

    @Test
    fun `applyExifOrientation applies exact matrix transforms for simple rotate and flip orientations`() {
        val cases =
            listOf(
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL to { m: Matrix -> verify(exactly = 1) { m.setScale(-1f, 1f) } },
                ExifInterface.ORIENTATION_ROTATE_180 to { m: Matrix -> verify(exactly = 1) { m.setRotate(180f) } },
                ExifInterface.ORIENTATION_FLIP_VERTICAL to { m: Matrix -> verify(exactly = 1) { m.setScale(1f, -1f) } },
                ExifInterface.ORIENTATION_ROTATE_90 to { m: Matrix -> verify(exactly = 1) { m.setRotate(90f) } },
                ExifInterface.ORIENTATION_ROTATE_270 to { m: Matrix -> verify(exactly = 1) { m.setRotate(270f) } },
            )

        for ((orientation, verifyMatrix) in cases) {
            val source = mockk<Bitmap>(relaxed = true)
            val transformed = mockk<Bitmap>(relaxed = true)
            val matrix = mockk<Matrix>(relaxed = true)
            var receivedMatrix: Matrix? = null

            val result =
                ExifOrientationHelper.applyExifOrientation(
                    bitmap = source,
                    orientation = orientation,
                    matrixFactory = { matrix },
                    bitmapFactory = { src, m ->
                        assertSame(source, src)
                        receivedMatrix = m
                        transformed
                    },
                )

            assertSame(transformed, result)
            assertSame(matrix, receivedMatrix)
            verifyMatrix(matrix)
            verify(exactly = 0) { matrix.postScale(any(), any()) }
        }
    }

    @Test
    fun `applyExifOrientation applies rotate then postScale for transpose and transverse orientations`() {
        val cases =
            listOf(
                ExifInterface.ORIENTATION_TRANSPOSE to 90f,
                ExifInterface.ORIENTATION_TRANSVERSE to 270f,
            )

        for ((orientation, expectedDegrees) in cases) {
            val source = mockk<Bitmap>(relaxed = true)
            val transformed = mockk<Bitmap>(relaxed = true)
            val matrix = mockk<Matrix>(relaxed = true)
            var invoked = false

            val result =
                ExifOrientationHelper.applyExifOrientation(
                    bitmap = source,
                    orientation = orientation,
                    matrixFactory = { matrix },
                    bitmapFactory = { src, m ->
                        invoked = true
                        assertSame(source, src)
                        assertSame(matrix, m)
                        transformed
                    },
                )

            assertTrue(invoked)
            assertSame(transformed, result)
            verifyOrder {
                matrix.setRotate(expectedDegrees)
                matrix.postScale(-1f, 1f)
            }
        }
    }
}
