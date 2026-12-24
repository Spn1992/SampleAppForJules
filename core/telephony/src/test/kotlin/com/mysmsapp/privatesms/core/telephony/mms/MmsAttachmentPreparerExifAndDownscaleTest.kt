package com.mysmsapp.privatesms.core.telephony.mms

import android.app.PendingIntent
import android.content.Context
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsAttachmentPreparerExifAndDownscaleTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val preparer = MmsAttachmentPreparer()

    @Test
    fun `landscape JPEG with ORIENTATION_ROTATE_90 normalizes to upright portrait JPEG even within caps`() {
        val taggedJpeg = createFourQuadrantJpegWithExif(width = 200, height = 100, orientation = ExifInterface.ORIENTATION_ROTATE_90)
        val carrierConfig =
            MmsCarrierConfig(
                subscriptionId = 1,
                maxMessageSizeBytes = 300 * 1024,
                maxImageWidth = 1600,
                maxImageHeight = 1200,
            )

        val prepared =
            preparer
                .prepareAttachments(
                    attachments = listOf(MmsAttachmentInput("image/jpeg", taggedJpeg, "portrait_cam.jpg")),
                    carrierConfig = carrierConfig,
                ).single()

        assertEquals("image/jpeg", prepared.contentType)
        val decoded = BitmapFactory.decodeByteArray(prepared.bytes, 0, prepared.bytes.size)
        try {
            assertEquals(100, decoded.width)
            assertEquals(200, decoded.height)
            assertTrue("Expected portrait height > width", decoded.height > decoded.width)
            // Source TL=RED, TR=GREEN, BL=BLUE, BR=YELLOW; 90 deg CW places BL(BLUE) at TL
            assertQuadrantColors(
                bitmap = decoded,
                expected = QuadrantColors(Color.BLUE, Color.RED, Color.YELLOW, Color.GREEN),
            )
        } finally {
            decoded.recycle()
        }

        val outputOrientation =
            ExifInterface(ByteArrayInputStream(prepared.bytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        assertTrue(
            "Re-encoded JPEG should not carry a rotated EXIF tag, got $outputOrientation",
            outputOrientation == ExifInterface.ORIENTATION_NORMAL ||
                outputOrientation == ExifInterface.ORIENTATION_UNDEFINED,
        )
    }

    @Test
    fun `rotate 90 accounts for swapped dimensions before enforcing maxWidth and maxHeight`() {
        val taggedJpeg = createFourQuadrantJpegWithExif(width = 1600, height = 1200, orientation = ExifInterface.ORIENTATION_ROTATE_90)
        val carrierConfig =
            MmsCarrierConfig(
                subscriptionId = 1,
                maxMessageSizeBytes = 600 * 1024,
                maxImageWidth = 1600,
                maxImageHeight = 1200,
            )

        val prepared =
            preparer
                .prepareAttachments(
                    attachments = listOf(MmsAttachmentInput("image/jpeg", taggedJpeg, "large_portrait.jpg")),
                    carrierConfig = carrierConfig,
                ).single()

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(prepared.bytes, 0, prepared.bytes.size, bounds)
        assertTrue("Oriented width ${bounds.outWidth} must fit maxWidth", bounds.outWidth <= 1600)
        assertTrue("Oriented height ${bounds.outHeight} must fit maxHeight", bounds.outHeight <= 1200)
        assertTrue("Expected upright portrait height > width", bounds.outHeight > bounds.outWidth)
    }

    @Test
    fun `rotate 180, rotate 270, and mirrored EXIF orientations produce correctly oriented pixels`() {
        val carrierConfig =
            MmsCarrierConfig(
                subscriptionId = 1,
                maxMessageSizeBytes = 300 * 1024,
                maxImageWidth = 1600,
                maxImageHeight = 1200,
            )

        for (case in orientationExpectations) {
            val taggedJpeg = createFourQuadrantJpegWithExif(width = 200, height = 100, orientation = case.orientation)
            val prepared =
                preparer
                    .prepareAttachments(
                        attachments = listOf(MmsAttachmentInput("image/jpeg", taggedJpeg, "exif_${case.orientation}.jpg")),
                        carrierConfig = carrierConfig,
                    ).single()
            val decoded = BitmapFactory.decodeByteArray(prepared.bytes, 0, prepared.bytes.size)
            try {
                assertEquals("Width mismatch for orientation=${case.orientation}", case.expectedWidth, decoded.width)
                assertEquals("Height mismatch for orientation=${case.orientation}", case.expectedHeight, decoded.height)
                assertQuadrantColors(bitmap = decoded, expected = case.colors, label = "orientation=${case.orientation}")
            } finally {
                decoded.recycle()
            }
        }
    }

    private val orientationExpectations =
        listOf(
            OrientationExpectation(
                ExifInterface.ORIENTATION_ROTATE_180,
                200,
                100,
                QuadrantColors(Color.YELLOW, Color.BLUE, Color.GREEN, Color.RED),
            ),
            OrientationExpectation(
                ExifInterface.ORIENTATION_ROTATE_270,
                100,
                200,
                QuadrantColors(Color.GREEN, Color.YELLOW, Color.RED, Color.BLUE),
            ),
            OrientationExpectation(
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                200,
                100,
                QuadrantColors(Color.GREEN, Color.RED, Color.YELLOW, Color.BLUE),
            ),
            OrientationExpectation(
                ExifInterface.ORIENTATION_FLIP_VERTICAL,
                200,
                100,
                QuadrantColors(Color.BLUE, Color.YELLOW, Color.RED, Color.GREEN),
            ),
            OrientationExpectation(
                ExifInterface.ORIENTATION_TRANSPOSE,
                100,
                200,
                QuadrantColors(Color.RED, Color.BLUE, Color.GREEN, Color.YELLOW),
            ),
            OrientationExpectation(
                ExifInterface.ORIENTATION_TRANSVERSE,
                100,
                200,
                QuadrantColors(Color.YELLOW, Color.GREEN, Color.BLUE, Color.RED),
            ),
        )

    @Test
    fun `high-entropy raster image exceeding targetByteCap at quality 25 steps down dimensions to fit cap`() {
        val carrierConfig =
            MmsCarrierConfig(
                subscriptionId = 1,
                maxMessageSizeBytes = 300 * 1024,
                maxImageWidth = 1600,
                maxImageHeight = 1200,
            )
        val targetByteCap = carrierConfig.maxMessageSizeBytes - MmsAttachmentPreparer.DEFAULT_RESERVED_ENVELOPE_BYTES
        val noisePng = createHighEntropyPngBytes(width = 1600, height = 1200, seed = 1337L)

        // Confirm that at full 1600x1200 resolution, JPEG quality 25 still exceeds targetByteCap
        val rawDecoded = BitmapFactory.decodeByteArray(noisePng, 0, noisePng.size)
        val q25Size =
            try {
                ByteArrayOutputStream()
                    .also { rawDecoded.compress(Bitmap.CompressFormat.JPEG, 25, it) }
                    .size()
            } finally {
                rawDecoded.recycle()
            }
        assertTrue(
            "Test fixture must exceed targetByteCap ($targetByteCap) at quality 25, got $q25Size",
            q25Size > targetByteCap,
        )

        val prepared =
            preparer
                .prepareAttachments(
                    attachments = listOf(MmsAttachmentInput("image/png", noisePng, "high_detail.png")),
                    carrierConfig = carrierConfig,
                ).single()

        assertEquals("image/jpeg", prepared.contentType)
        assertTrue(
            "Expected prepared image (${prepared.bytes.size}) <= targetByteCap ($targetByteCap)",
            prepared.bytes.size <= targetByteCap,
        )
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(prepared.bytes, 0, prepared.bytes.size, bounds)
        assertTrue("Expected downscaled width < 1600, got ${bounds.outWidth}", bounds.outWidth < 1600)
        assertTrue("Expected downscaled height < 1200, got ${bounds.outHeight}", bounds.outHeight < 1200)
    }

    @Test
    fun `missing EXIF headers, undecodable bytes, and non-raster attachments are preserved safely`() {
        val carrierConfig = MmsCarrierConfig(subscriptionId = 1, maxMessageSizeBytes = 300 * 1024)
        val undecodableJpeg = "not-a-real-jpeg".toByteArray()
        val gifBytes = "GIF89a-fake-gif".toByteArray()
        val vcardBytes = "BEGIN:VCARD\nVERSION:3.0\nFN:Test\nEND:VCARD".toByteArray()

        val prepared =
            preparer.prepareAttachments(
                attachments =
                    listOf(
                        MmsAttachmentInput("image/jpeg", undecodableJpeg, "synthetic.jpg"),
                        MmsAttachmentInput("image/gif", gifBytes, "anim.gif"),
                        MmsAttachmentInput("text/x-vcard", vcardBytes, "contact.vcf"),
                    ),
                carrierConfig = carrierConfig,
            )

        assertEquals(3, prepared.size)
        assertArrayEquals(undecodableJpeg, prepared[0].bytes)
        assertArrayEquals(gifBytes, prepared[1].bytes)
        assertArrayEquals(vcardBytes, prepared[2].bytes)
    }

    @Test
    fun `MmsTransportCoordinator encodes and accepts high-detail photo on 300 KiB carrier config without PAYLOAD_TOO_LARGE`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val providerInfo =
            ProviderInfo().apply {
                authority = MmsPduFileProvider.authorityFor(context)
                exported = false
                grantUriPermissions = true
            }
        Robolectric.buildContentProvider(MmsPduFileProvider::class.java).create(providerInfo)

        val stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { ctx, file -> FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file) },
                clockEpochMs = { 1_796_800_500_000L },
            )
        val gateway = CapturingSmsManagerGateway(context)
        val carrierConfig =
            MmsCarrierConfig(subscriptionId = 1, maxMessageSizeBytes = 300 * 1024, maxImageWidth = 1600, maxImageHeight = 1200)
        val coordinator =
            DefaultMmsTransportCoordinator(
                context = context,
                accessGuard = TelephonyAccessGuard(AlwaysCompleteOnboardingStore, AlwaysHeldSmsRoleController),
                carrierConfigResolver =
                    object : MmsCarrierConfigResolver {
                        override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig = carrierConfig
                    },
                attachmentPreparer = preparer,
                stagingStore = stagingStore,
                pruneScheduler = NoOpPruneScheduler,
                persistenceAdapter = RecordingPersistenceAdapter(),
                smsManagerGateway = gateway,
                logger = NoOpAppLogger,
                clockEpochMs = { 1_796_800_500_000L },
            )

        val highDetailPng = createHighEntropyPngBytes(width = 1600, height = 1200, seed = 2026L)
        val submission =
            coordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf("+15551234567"),
                    textBody = "High detail photo",
                    attachments = listOf(MmsAttachmentInput("image/png", highDetailPng, "camera_high_detail.png")),
                    subscriptionId = 1,
                ),
            )

        assertTrue("Expected InFlight instead of PAYLOAD_TOO_LARGE rejection, got $submission", submission is MmsSubmissionResult.InFlight)
        val capturedPdu = gateway.lastSentPduBytes
        assertTrue("Expected staged PDU bytes to be captured", capturedPdu != null && capturedPdu.isNotEmpty())
        assertTrue(
            "Encoded PDU (${capturedPdu!!.size}) must fit within 300 KiB cap",
            capturedPdu.size <= carrierConfig.maxMessageSizeBytes,
        )
        stagingStore.stagingDirectory().listFiles()?.forEach { it.delete() }
    }

    private fun createFourQuadrantJpegWithExif(
        width: Int,
        height: Int,
        orientation: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val halfW = width / 2
        val halfH = height / 2
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                pixels[y * width + x] =
                    when {
                        y < halfH && x < halfW -> Color.RED
                        y < halfH -> Color.GREEN
                        x < halfW -> Color.BLUE
                        else -> Color.YELLOW
                    }
            }
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        val file = tempFolder.newFile("exif_${orientation}_${System.nanoTime()}.jpg")
        try {
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
        } finally {
            bitmap.recycle()
        }
        val exif = ExifInterface(file.absolutePath)
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        exif.saveAttributes()
        return file.readBytes()
    }

    private fun createHighEntropyPngBytes(
        width: Int,
        height: Int,
        seed: Long,
    ): ByteArray {
        val random = Random(seed)
        val pixels = IntArray(width * height) { (0xFF shl 24) or (random.nextInt() and 0x00FFFFFF) }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return try {
            ByteArrayOutputStream()
                .also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                .toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun assertQuadrantColors(
        bitmap: Bitmap,
        expected: QuadrantColors,
        label: String = "",
    ) {
        val qx1 = bitmap.width / 4
        val qx3 = (bitmap.width * 3) / 4
        val qy1 = bitmap.height / 4
        val qy3 = (bitmap.height * 3) / 4
        assertColorClose("$label top-left", expected.topLeft, bitmap.getPixel(qx1, qy1))
        assertColorClose("$label top-right", expected.topRight, bitmap.getPixel(qx3, qy1))
        assertColorClose("$label bottom-left", expected.bottomLeft, bitmap.getPixel(qx1, qy3))
        assertColorClose("$label bottom-right", expected.bottomRight, bitmap.getPixel(qx3, qy3))
    }

    private fun assertColorClose(
        label: String,
        expected: Int,
        actual: Int,
        tolerance: Int = 50,
    ) {
        val dr = abs(Color.red(expected) - Color.red(actual))
        val dg = abs(Color.green(expected) - Color.green(actual))
        val db = abs(Color.blue(expected) - Color.blue(actual))
        assertTrue(
            "$label color mismatch: expected=(${Color.red(expected)},${Color.green(expected)},${Color.blue(expected)}) " +
                "actual=(${Color.red(actual)},${Color.green(actual)},${Color.blue(actual)})",
            dr <= tolerance && dg <= tolerance && db <= tolerance,
        )
    }

    private data class QuadrantColors(
        val topLeft: Int,
        val topRight: Int,
        val bottomLeft: Int,
        val bottomRight: Int,
    )

    private data class OrientationExpectation(
        val orientation: Int,
        val expectedWidth: Int,
        val expectedHeight: Int,
        val colors: QuadrantColors,
    )

    private object NoOpPruneScheduler : MmsStagedFilePruneScheduler {
        override fun scheduleOrphanPrune(
            initialDelayMinutes: Long,
            maxAgeMillis: Long,
        ) = Unit
    }

    private object AlwaysCompleteOnboardingStore : OnboardingStateStore {
        override val completionState: StateFlow<OnboardingCompletionState> =
            MutableStateFlow(OnboardingCompletionState.Completed)

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }

    private object AlwaysHeldSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): android.content.Intent =
            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private object NoOpAppLogger : AppLogger {
        override fun info(
            tag: String,
            event: LogEvent,
            attributes: Map<String, LogAttributeValue>,
        ) = Unit

        override fun warn(
            tag: String,
            event: LogEvent,
            attributes: Map<String, LogAttributeValue>,
        ) = Unit

        override fun error(
            tag: String,
            event: LogEvent,
            throwable: Throwable?,
            attributes: Map<String, LogAttributeValue>,
        ) = Unit

        override fun info(
            tag: String,
            event: String,
        ) = Unit

        override fun warn(
            tag: String,
            event: String,
        ) = Unit

        override fun error(
            tag: String,
            event: String,
            throwableClass: String?,
        ) = Unit
    }

    private class CapturingSmsManagerGateway(
        private val context: Context,
    ) : MmsSmsManagerGateway {
        var lastSentPduBytes: ByteArray? = null

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = null

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) {
            lastSentPduBytes = context.contentResolver.openInputStream(contentUri)?.use { it.readBytes() }
        }

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class RecordingPersistenceAdapter : MmsProviderPersistenceAdapter {
        private var nextId = 100L

        override fun persistOutboundSendReq(
            pdu: SendReqPdu,
            encodedSizeBytes: Int,
            subscriptionId: Int,
            now: EpochMillis,
        ): Long = nextId++

        override fun markOutboundSent(
            mmsId: Long,
            serverMessageId: String?,
            responseStatus: MmsResponseStatus,
            sentAt: EpochMillis,
        ): Boolean = true

        override fun markOutboundFailed(
            mmsId: Long,
            responseStatus: MmsResponseStatus?,
        ): Boolean = true

        override fun resetOutboundToOutbox(
            mmsId: Long,
            subscriptionId: Int,
            transactionId: String,
            encodedSizeBytes: Int,
            now: EpochMillis,
        ): Boolean = true

        override fun persistNotificationInd(
            pdu: NotificationIndPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
        ): Long = nextId++

        override fun persistRetrievedMms(
            pdu: RetrieveConfPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
            supersededNotificationMmsId: Long?,
        ): Long = nextId++

        override fun applyDeliveryReport(pdu: DeliveryIndPdu): Int = 0

        override fun readPersistedMessage(mmsId: Long): PersistedMmsRecord? = null
    }
}
