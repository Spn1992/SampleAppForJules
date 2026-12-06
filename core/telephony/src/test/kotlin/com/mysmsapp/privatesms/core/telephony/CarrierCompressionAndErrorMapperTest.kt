package com.mysmsapp.privatesms.core.telephony

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import com.android.messaging.mmslib.ContentType
import com.android.messaging.mmslib.pdu.PduParser
import com.android.messaging.mmslib.pdu.SendReq
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsAttachmentDraft
import com.mysmsapp.privatesms.core.model.MmsCarrierLimits
import com.mysmsapp.privatesms.core.model.MmsFailureReason
import com.mysmsapp.privatesms.core.model.MmsSendRequest
import com.mysmsapp.privatesms.core.model.MmsTransferState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarrierCompressionAndErrorMapperTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `MmsCarrierConfigReader parses SmsManager carrier config bundle and falls back safely when empty`() {
        val factory = SubscriptionSmsManagerFactory(context)
        val reader = MmsCarrierConfigReader(factory)

        val defaultLimits = reader.parseCarrierBundle(subscriptionId = 2, bundle = null)
        assertEquals(MmsCarrierLimits.DEFAULT_MAX_MESSAGE_SIZE_BYTES, defaultLimits.maxMessageSizeBytes)
        assertEquals(MmsCarrierLimits.DEFAULT_MAX_IMAGE_WIDTH_PX, defaultLimits.maxImageWidthPx)

        val customBundle = Bundle().apply {
            putBoolean(SmsManager.MMS_CONFIG_MMS_ENABLED, true)
            putBoolean(SmsManager.MMS_CONFIG_GROUP_MMS_ENABLED, false)
            putInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, 614_400)
            putInt(SmsManager.MMS_CONFIG_MAX_IMAGE_WIDTH, 1280)
            putInt(SmsManager.MMS_CONFIG_MAX_IMAGE_HEIGHT, 960)
            putInt(SmsManager.MMS_CONFIG_RECIPIENT_LIMIT, 10)
            putInt(SmsManager.MMS_CONFIG_SUBJECT_MAX_LENGTH, 80)
            putBoolean(SmsManager.MMS_CONFIG_SUPPORT_MMS_CONTENT_DISPOSITION, false)
        }

        val parsed = reader.parseCarrierBundle(subscriptionId = 5, bundle = customBundle)
        assertEquals(5, parsed.subscriptionId)
        assertTrue(parsed.isMmsEnabled)
        assertFalse(parsed.isGroupMmsEnabled)
        assertEquals(614_400, parsed.maxMessageSizeBytes)
        assertEquals(1280, parsed.maxImageWidthPx)
        assertEquals(960, parsed.maxImageHeightPx)
        assertEquals(10, parsed.recipientLimit)
        assertEquals(80, parsed.maxSubjectLength)
        assertFalse(parsed.supportMmsContentDisposition)
    }

    @Test
    fun `MmsPduPayloadBuilder downscales oversized PNG attachment to carrier pixel and byte budget and scrubs local filename`() {
        val logger = PrivacySafeLogger(emitToLogcat = false)
        val builder = MmsPduPayloadBuilder(context, logger)

        // Create a large 1600x1200 PNG bitmap
        val largePngBytes = ByteArrayOutputStream().also { out ->
            val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.DKGRAY)
            val paint = Paint().apply { color = Color.CYAN }
            canvas.drawRect(100f, 100f, 1400f, 900f, paint)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
        }.toByteArray()

        val strictCarrierLimits = MmsCarrierLimits(
            subscriptionId = 3,
            maxMessageSizeBytes = 120_000, // ~117 KiB strict carrier cap
            maxImageWidthPx = 640,
            maxImageHeightPx = 480
        )

        val request = MmsSendRequest(
            transferId = "tx-compress-1",
            subscriptionId = 3,
            recipients = listOf("+919811100000"),
            subject = "Compressed attachment check",
            bodyText = "Photo attached below",
            attachments = listOf(
                MmsAttachmentDraft(
                    rawBytes = largePngBytes,
                    mimeType = ContentType.IMAGE_PNG,
                    displayName = "private_passport_rahul_2026.png"
                )
            )
        )

        val composed = builder.composeSendReq(request, strictCarrierLimits)
        assertTrue(
            "Composed PDU (${composed.pduBytes.size} B) must fit carrier limit (${strictCarrierLimits.maxMessageSizeBytes} B)",
            composed.pduBytes.size <= strictCarrierLimits.maxMessageSizeBytes
        )
        assertEquals(3, composed.partCount) // SMIL + text + compressed JPEG

        val parsed = PduParser(composed.pduBytes, true).parse() as? SendReq
        assertNotNull(parsed)
        val imagePart = parsed!!.body.getPart(2)
        assertEquals(ContentType.IMAGE_JPEG, String(imagePart.contentType, Charsets.US_ASCII))

        // Verify original PII filename was replaced by synthetic part name in WSP Content-Location and name headers
        val wireLocation = String(imagePart.contentLocation, Charsets.US_ASCII)
        val wireName = String(imagePart.name, Charsets.US_ASCII)
        assertEquals("attachment_0.jpg", wireLocation)
        assertEquals("attachment_0.jpg", wireName)
        assertFalse(wireLocation.contains("passport"))

        // Verify compressed image dimensions respect 640x480
        val decoded = BitmapFactory.decodeByteArray(imagePart.data, 0, imagePart.data.size)
        assertNotNull(decoded)
        assertTrue(decoded.width <= 640)
        assertTrue(decoded.height <= 480)
    }

    @Test
    fun `MmsPduPayloadBuilder rejects non-compressible audio exceeding carrier budget`() {
        val builder = MmsPduPayloadBuilder(context)
        val limits = MmsCarrierLimits(subscriptionId = 1, maxMessageSizeBytes = 100_000)
        val oversizedAudio = ByteArray(150_000) { 0x55 }

        val request = MmsSendRequest(
            transferId = "tx-too-big",
            subscriptionId = 1,
            recipients = listOf("+919800000000"),
            attachments = listOf(
                MmsAttachmentDraft(rawBytes = oversizedAudio, mimeType = ContentType.AUDIO_AMR)
            )
        )

        assertThrows(MmsPayloadTooLargeException::class.java) {
            builder.composeSendReq(request, limits)
        }
    }

    @Test
    fun `MmsErrorMapper maps RESULT_OK and all MMS_ERROR codes to clear retry states and user guidance`() {
        val sentOk = MmsErrorMapper.mapResult(Activity.RESULT_OK, isInboundDownload = false)
        assertTrue(sentOk.isSuccess)
        assertEquals(MmsTransferState.SENT, sentOk.transferState)
        assertFalse(sentOk.isRetryable)

        val downloadedOk = MmsErrorMapper.mapResult(Activity.RESULT_OK, isInboundDownload = true)
        assertTrue(downloadedOk.isSuccess)
        assertEquals(MmsTransferState.DOWNLOADED, downloadedOk.transferState)

        val noData = MmsErrorMapper.mapResult(SmsManager.MMS_ERROR_NO_DATA_NETWORK, isInboundDownload = false)
        assertEquals(MmsFailureReason.NO_DATA_NETWORK, noData.failureReason)
        assertEquals(MmsTransferState.FAILED_RETRYABLE, noData.transferState)
        assertTrue(noData.isRetryable)
        assertTrue(noData.userActionMessage.contains("Mobile data", ignoreCase = true))

        val invalidApn = MmsErrorMapper.mapResult(SmsManager.MMS_ERROR_INVALID_APN, isInboundDownload = true)
        assertEquals(MmsFailureReason.INVALID_APN, invalidApn.failureReason)
        assertTrue(invalidApn.isRetryable)
        assertTrue(invalidApn.userActionMessage.contains("APN"))

        val connectErr = MmsErrorMapper.mapResult(SmsManager.MMS_ERROR_UNABLE_CONNECT_MMS, isInboundDownload = false)
        assertEquals(MmsFailureReason.UNABLE_TO_CONNECT_MMSC, connectErr.failureReason)
        assertTrue(connectErr.isRetryable)

        // HTTP 500 -> retryable; HTTP 404 -> permanent expired; HTTP 413 -> permanent too large
        val http500Intent = Intent().putExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 500)
        val http500 = MmsErrorMapper.mapResult(SmsManager.MMS_ERROR_HTTP_FAILURE, true, http500Intent)
        assertTrue(http500.isRetryable)
        assertEquals(500, http500.httpStatusCode)

        val http404Intent = Intent().putExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 404)
        val http404 = MmsErrorMapper.mapResult(SmsManager.MMS_ERROR_HTTP_FAILURE, true, http404Intent)
        assertFalse(http404.isRetryable)
        assertEquals(MmsTransferState.FAILED_PERMANENT, http404.transferState)

        val http413Intent = Intent().putExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 413)
        val http413 = MmsErrorMapper.mapResult(SmsManager.MMS_ERROR_HTTP_FAILURE, false, http413Intent)
        assertFalse(http413.isRetryable)
        assertEquals(MmsFailureReason.TOO_LARGE_FOR_TRANSPORT, http413.failureReason)

        // Remaining platform error codes: IO_ERROR(5), RETRY(6), CONFIG(7), INVALID_SUB(9), INACTIVE_SUB(10), DISABLED(11), TOO_LARGE(13), UNSPECIFIED(1)
        assertTrue(MmsErrorMapper.mapResult(SmsManager.MMS_ERROR_IO_ERROR, false).isRetryable)
        assertTrue(MmsErrorMapper.mapResult(SmsManager.MMS_ERROR_RETRY, false).isRetryable)
        assertTrue(MmsErrorMapper.mapResult(SmsManager.MMS_ERROR_CONFIGURATION_ERROR, false).isRetryable)
        assertFalse(MmsErrorMapper.mapResult(MmsErrorMapper.MMS_ERROR_INVALID_SUBSCRIPTION_ID, false).isRetryable)
        assertTrue(MmsErrorMapper.mapResult(MmsErrorMapper.MMS_ERROR_INACTIVE_SUBSCRIPTION, false).isRetryable)
        assertFalse(MmsErrorMapper.mapResult(MmsErrorMapper.MMS_ERROR_MMS_DISABLED_BY_CARRIER, false).isRetryable)
        assertFalse(MmsErrorMapper.mapResult(MmsErrorMapper.MMS_ERROR_TOO_LARGE_FOR_TRANSPORT, false).isRetryable)
        assertTrue(MmsErrorMapper.mapResult(SmsManager.MMS_ERROR_UNSPECIFIED, false).isRetryable)
    }
}
