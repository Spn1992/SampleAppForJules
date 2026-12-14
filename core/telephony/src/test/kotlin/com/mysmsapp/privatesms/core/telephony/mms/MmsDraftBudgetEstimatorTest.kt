package com.mysmsapp.privatesms.core.telephony.mms

import android.graphics.Bitmap
import android.net.Uri
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class MmsDraftBudgetEstimatorTest {
    @Test
    fun `estimateBudget compresses raster image against carrier config and formats live KB label`() {
        val rawPngBytes = createHighResPngBytes(width = 1200, height = 900)
        val uri = Uri.parse("content://media/external/images/media/101")
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment =
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/png",
                        displayName = "photo.png",
                        sizeBytes = rawPngBytes.size.toLong(),
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                    MmsAttachmentInput(
                        contentType = "image/png",
                        bytes = rawPngBytes,
                        filename = "photo.png",
                    )
            }
        val resolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(
                        subscriptionId = subscriptionId,
                        maxMessageSizeBytes = 307_200, // 300 KiB
                        maxImageWidth = 640,
                        maxImageHeight = 480,
                    )
            }

        val estimator =
            MmsDraftBudgetEstimator(
                attachmentPreparer = MmsAttachmentPreparer(),
                carrierConfigResolver = resolver,
                attachmentUriLoader = loader,
            )

        val budget =
            estimator.estimateBudget(
                attachments = listOf(loader.inspectUri(uri)),
                textBody = "Lunch photo",
                subscriptionId = 1,
            )

        assertEquals(307_200, budget.maxMessageSizeBytes)
        assertTrue(budget.estimatedAttachmentsBytes > 0)
        assertFalse(budget.isOverBudget)
        assertTrue(budget.formatBudgetLabel().endsWith(" / 300 KB · MMS"))
    }

    @Test
    fun `estimateBudget flags over-budget non-raster attachment accurately`() {
        val largeAudioBytes = ByteArray(400_000) { 0x42 }
        val uri = Uri.parse("content://media/external/audio/media/55")
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment =
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "audio/mp4",
                        displayName = "voice_note.m4a",
                        sizeBytes = largeAudioBytes.size.toLong(),
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                    MmsAttachmentInput(
                        contentType = "audio/mp4",
                        bytes = largeAudioBytes,
                        filename = "voice_note.m4a",
                    )
            }
        val resolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(
                        subscriptionId = subscriptionId,
                        maxMessageSizeBytes = 307_200, // 300 KiB
                    )
            }

        val estimator =
            MmsDraftBudgetEstimator(
                attachmentPreparer = MmsAttachmentPreparer(),
                carrierConfigResolver = resolver,
                attachmentUriLoader = loader,
            )

        val budget =
            estimator.estimateBudget(
                attachments = listOf(loader.inspectUri(uri)),
                textBody = "",
                subscriptionId = 2,
            )

        assertTrue(budget.isOverBudget)
        assertEquals(400_000, budget.estimatedAttachmentsBytes)
        assertEquals("391 KB / 300 KB · MMS", budget.formatBudgetLabel())
    }

    @Test
    fun `withTextBody updates estimated total without losing attachment estimate`() {
        val base =
            MmsDraftBudgetState(
                estimatedAttachmentsBytes = 145_408, // 142 KiB
                estimatedTotalBytes = 145_408,
                maxMessageSizeBytes = 307_200, // 300 KiB
            )
        assertEquals("142 KB / 300 KB · MMS", base.formatBudgetLabel())
        val updated = base.withTextBody("See you soon!")
        assertEquals(145_408 + "See you soon!".toByteArray(Charsets.UTF_8).size, updated.estimatedTotalBytes)
        assertFalse(updated.isOverBudget)
    }

    private fun createHighResPngBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xFF4F7A52.toInt())
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
