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

    @Test
    fun `inspectDraftAttachmentWithFallback uses loader when present and defaults when absent or blank path`() {
        val namedUri = Uri.parse("content://media/external/images/media/sunset.png")
        val blankPathUri = Uri.parse("content://media/")
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment =
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/png",
                        displayName = "from_loader.png",
                        sizeBytes = 2_048L,
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? = null
            }

        val fromLoader = inspectDraftAttachmentWithFallback(namedUri, loader)
        assertEquals("image/png", fromLoader.contentType)
        assertEquals("from_loader.png", fromLoader.displayName)
        assertEquals(2_048L, fromLoader.sizeBytes)

        val fallbackNamed = inspectDraftAttachmentWithFallback(namedUri, null)
        assertEquals("image/jpeg", fallbackNamed.contentType)
        assertEquals("sunset.png", fallbackNamed.displayName)

        val fallbackBlank = inspectDraftAttachmentWithFallback(blankPathUri, null)
        assertEquals("image/jpeg", fallbackBlank.contentType)
        assertEquals("attachment", fallbackBlank.displayName)
    }

    @Test
    fun `appendDraftAttachmentIfAbsent filters duplicate URIs and removeDraftAttachmentByUri signals budget updates`() {
        val first = DraftMmsAttachment("content://test/1", "image/jpeg", "one.jpg", 10_000L)
        val second = DraftMmsAttachment("content://test/2", "image/png", "two.png", 20_000L)

        val addedFirst = appendDraftAttachmentIfAbsent(emptyList(), first)
        assertTrue(addedFirst.changed)
        assertTrue(addedFirst.shouldRecalculateBudget)
        assertEquals(listOf(first), addedFirst.attachments)

        val duplicateFirst = appendDraftAttachmentIfAbsent(addedFirst.attachments, first.copy(displayName = "dup.jpg"))
        assertFalse(duplicateFirst.changed)
        assertFalse(duplicateFirst.shouldRecalculateBudget)
        assertEquals(listOf(first), duplicateFirst.attachments)

        val addedSecond = appendDraftAttachmentIfAbsent(addedFirst.attachments, second)
        assertTrue(addedSecond.changed)
        assertEquals(listOf(first, second), addedSecond.attachments)

        val removedFirst = removeDraftAttachmentByUri(addedSecond.attachments, first.uri)
        assertTrue(removedFirst.changed)
        assertTrue(removedFirst.shouldRecalculateBudget)
        assertEquals(listOf(second), removedFirst.attachments)

        val removedSecond = removeDraftAttachmentByUri(removedFirst.attachments, second.uri)
        assertTrue(removedSecond.changed)
        assertFalse(removedSecond.shouldRecalculateBudget)
        assertTrue(removedSecond.attachments.isEmpty())
    }

    @Test
    fun `estimateDraftMmsBudget uses carrier estimator when loader and resolver exist and falls back cleanly otherwise`() {
        val rawPngBytes = createHighResPngBytes(width = 800, height = 600)
        val attachment =
            DraftMmsAttachment(
                uri = "content://media/external/images/media/201",
                contentType = "image/png",
                displayName = "pic.png",
                sizeBytes = rawPngBytes.size.toLong(),
            )
        var resolvedSubId: Int? = null
        val resolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig {
                    resolvedSubId = subscriptionId
                    return MmsCarrierConfig(
                        subscriptionId = subscriptionId,
                        maxMessageSizeBytes = 512_000,
                        maxImageWidth = 640,
                        maxImageHeight = 480,
                    )
                }
            }
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment = attachment

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput = MmsAttachmentInput("image/png", rawPngBytes, "pic.png")
            }

        val estimated =
            estimateDraftMmsBudget(
                attachments = listOf(attachment),
                textBody = "Hi",
                subscriptionId = 3,
                carrierConfigResolver = resolver,
                attachmentUriLoader = loader,
                attachmentPreparer = MmsAttachmentPreparer(),
            )
        assertEquals(512_000, estimated.maxMessageSizeBytes)
        assertEquals(3, resolvedSubId)
        assertTrue(estimated.estimatedAttachmentsBytes > 0)

        val fallbackWithResolver =
            estimateDraftMmsBudget(
                attachments = listOf(attachment.copy(sizeBytes = 100_000L)),
                textBody = "Hi",
                subscriptionId = -1,
                carrierConfigResolver = resolver,
                attachmentUriLoader = null,
                attachmentPreparer = MmsAttachmentPreparer(),
            )
        assertEquals(android.telephony.SubscriptionManager.DEFAULT_SUBSCRIPTION_ID, resolvedSubId)
        assertEquals(512_000, fallbackWithResolver.maxMessageSizeBytes)
        assertEquals(100_002, fallbackWithResolver.estimatedTotalBytes)

        val fallbackDefault =
            estimateDraftMmsBudget(
                attachments = listOf(attachment.copy(sizeBytes = 50_000L)),
                textBody = "",
                subscriptionId = -1,
                carrierConfigResolver = null,
                attachmentUriLoader = null,
                attachmentPreparer = MmsAttachmentPreparer(),
            )
        assertEquals(MmsCarrierConfig.DEFAULT_MAX_MESSAGE_SIZE_BYTES, fallbackDefault.maxMessageSizeBytes)
        assertEquals(50_000, fallbackDefault.estimatedTotalBytes)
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
