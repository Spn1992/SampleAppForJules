package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.android.messaging.mmslib.ContentType
import com.android.messaging.mmslib.pdu.AcknowledgeInd
import com.android.messaging.mmslib.pdu.CharacterSets
import com.android.messaging.mmslib.pdu.DeliveryInd
import com.android.messaging.mmslib.pdu.EncodedStringValue
import com.android.messaging.mmslib.pdu.NotificationInd
import com.android.messaging.mmslib.pdu.NotifyRespInd
import com.android.messaging.mmslib.pdu.PduBody
import com.android.messaging.mmslib.pdu.PduComposer
import com.android.messaging.mmslib.pdu.PduHeaders
import com.android.messaging.mmslib.pdu.PduParser
import com.android.messaging.mmslib.pdu.PduPart
import com.android.messaging.mmslib.pdu.RetrieveConf
import com.android.messaging.mmslib.pdu.SendConf
import com.android.messaging.mmslib.pdu.SendReq
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AospPduCodecTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `SendReq round-trips group MMS with SMIL, Unicode Hindi text, JPEG image, AMR audio, and vCard`() {
        val sendReq = SendReq().apply {
            mmsVersion = PduHeaders.CURRENT_MMS_VERSION
            transactionId = "TX-GROUP-001".toByteArray(Charsets.US_ASCII)
            date = 1_700_123_456L
            from = EncodedStringValue("") // Insert-address-token
            to = arrayOf(
                EncodedStringValue(CharacterSets.UTF_8, "+919810011111"),
                EncodedStringValue(CharacterSets.UTF_8, "+919820022222")
            )
            subject = EncodedStringValue(CharacterSets.UTF_8, "दिवाली शुभकामनाएँ 🪔")
            contentType = ContentType.MMS_MULTIPART_RELATED.toByteArray(Charsets.US_ASCII)
            deliveryReport = PduHeaders.VALUE_YES
            readReport = PduHeaders.VALUE_NO
        }

        val jpegBytes = ByteArrayOutputStream().also { out ->
            val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.BLUE)
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            bmp.recycle()
        }.toByteArray()

        val vcardText = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:आरव शर्मा\r\nTEL:+919999900000\r\nEND:VCARD\r\n"
        val amrBytes = "#!AMR\n".toByteArray(Charsets.US_ASCII) + ByteArray(32) { 0x3C }
        val unicodeBody = "नमस्ते! Please see attached photo, voice clip, and contact card."

        val body = PduBody().apply {
            addPart(
                PduPart().apply {
                    contentId = "<smil>".toByteArray(Charsets.US_ASCII)
                    contentLocation = "smil.xml".toByteArray(Charsets.US_ASCII)
                    contentType = ContentType.APP_SMIL.toByteArray(Charsets.US_ASCII)
                    data = "<smil><head/><body/></smil>".toByteArray(Charsets.UTF_8)
                }
            )
            addPart(
                PduPart().apply {
                    charset = CharacterSets.UTF_8
                    contentId = "<txt0>".toByteArray(Charsets.US_ASCII)
                    contentLocation = "text_0.txt".toByteArray(Charsets.US_ASCII)
                    contentType = ContentType.TEXT_PLAIN.toByteArray(Charsets.US_ASCII)
                    data = unicodeBody.toByteArray(Charsets.UTF_8)
                }
            )
            addPart(
                PduPart().apply {
                    contentId = "<img0>".toByteArray(Charsets.US_ASCII)
                    contentLocation = "attachment_0.jpg".toByteArray(Charsets.US_ASCII)
                    contentType = ContentType.IMAGE_JPEG.toByteArray(Charsets.US_ASCII)
                    data = jpegBytes
                }
            )
            addPart(
                PduPart().apply {
                    contentId = "<aud0>".toByteArray(Charsets.US_ASCII)
                    contentLocation = "attachment_1.amr".toByteArray(Charsets.US_ASCII)
                    contentType = ContentType.AUDIO_AMR.toByteArray(Charsets.US_ASCII)
                    data = amrBytes
                }
            )
            addPart(
                PduPart().apply {
                    charset = CharacterSets.UTF_8
                    contentId = "<vcf0>".toByteArray(Charsets.US_ASCII)
                    contentLocation = "attachment_2.vcf".toByteArray(Charsets.US_ASCII)
                    contentType = ContentType.TEXT_VCARD.toByteArray(Charsets.US_ASCII)
                    data = vcardText.toByteArray(Charsets.UTF_8)
                }
            )
        }
        sendReq.body = body

        val encodedBytes = PduComposer(context, sendReq).make()
        assertNotNull("PduComposer should serialize SendReq", encodedBytes)
        assertTrue(encodedBytes!!.isNotEmpty())

        val parsed = PduParser(encodedBytes, true).parse() as? SendReq
        assertNotNull("PduParser should decode SendReq", parsed)
        assertEquals("TX-GROUP-001", String(parsed!!.transactionId, Charsets.US_ASCII))
        assertEquals(2, parsed.to.size)
        assertEquals("+919810011111", parsed.to[0].string)
        assertEquals("+919820022222", parsed.to[1].string)
        assertEquals("दिवाली शुभकामनाएँ 🪔", parsed.subject.string)
        assertEquals(5, parsed.body.partsNum)

        val textPart = parsed.body.getPart(1)
        assertEquals(unicodeBody, String(textPart.data, Charsets.UTF_8))

        val imagePart = parsed.body.getPart(2)
        assertArrayEquals(jpegBytes, imagePart.data)

        val audioPart = parsed.body.getPart(3)
        assertArrayEquals(amrBytes, audioPart.data)

        val vcardPart = parsed.body.getPart(4)
        assertEquals(vcardText, String(vcardPart.data, Charsets.UTF_8))
    }

    @Test
    fun `parses binary NotificationInd, SendConf, RetrieveConf, DeliveryInd, NotifyRespInd, and AcknowledgeInd`() {
        // 1. Compose & parse NotifyRespInd and AcknowledgeInd via PduComposer
        val notifyResp = NotifyRespInd(
            PduHeaders.CURRENT_MMS_VERSION,
            "TX-NRESP-99".toByteArray(Charsets.US_ASCII),
            PduHeaders.STATUS_DEFERRED
        )
        val notifyRespBytes = PduComposer(context, notifyResp).make()
        assertNotNull(notifyRespBytes)
        val parsedNotifyResp = PduParser(notifyRespBytes!!, true).parse() as? NotifyRespInd
        assertNotNull(parsedNotifyResp)
        assertEquals(PduHeaders.STATUS_DEFERRED, parsedNotifyResp!!.status)

        val ackInd = AcknowledgeInd(
            PduHeaders.CURRENT_MMS_VERSION,
            "TX-ACK-77".toByteArray(Charsets.US_ASCII)
        )
        val ackBytes = PduComposer(context, ackInd).make()
        assertNotNull(ackBytes)
        val parsedAck = PduParser(ackBytes!!, true).parse() as? AcknowledgeInd
        assertNotNull(parsedAck)
        assertEquals("TX-ACK-77", String(parsedAck!!.transactionId, Charsets.US_ASCII))

        // 2. Binary NotificationInd (OMA MMS 1.2 WAP Push payload)
        val notificationBytes = buildBinaryNotificationInd(
            transactionId = "TX-PUSH-404",
            contentLocation = "http://100.1.201.171:8002/mms/jio-msg-404",
            fromNumber = "+919870001234",
            messageSize = 84_512L
        )
        val parsedNotif = PduParser(notificationBytes, true).parse() as? NotificationInd
        assertNotNull(parsedNotif)
        assertEquals("TX-PUSH-404", String(parsedNotif!!.transactionId, Charsets.US_ASCII))
        assertEquals(
            "http://100.1.201.171:8002/mms/jio-msg-404",
            String(parsedNotif.contentLocation, Charsets.ISO_8859_1)
        )
        assertEquals("+919870001234", parsedNotif.from.string)
        assertEquals(84_512L, parsedNotif.messageSize)

        // 3. Binary SendConf (MMSC response to M-Send.req)
        val sendConfBytes = buildBinarySendConf(
            transactionId = "TX-SEND-1",
            messageId = "mmsc-id-998877",
            responseStatus = PduHeaders.RESPONSE_STATUS_OK
        )
        val parsedSendConf = PduParser(sendConfBytes, true).parse() as? SendConf
        assertNotNull(parsedSendConf)
        assertEquals(PduHeaders.RESPONSE_STATUS_OK, parsedSendConf!!.responseStatus)
        assertEquals("mmsc-id-998877", String(parsedSendConf.messageId, Charsets.ISO_8859_1))

        // 4. Binary RetrieveConf (downloaded inbound MMS)
        val retrieveConfBytes = buildBinaryRetrieveConf(
            transactionId = "TX-RET-88",
            messageId = "mmsc-ret-88",
            fromNumber = "+919811122233",
            toNumbers = listOf("+919899988877"),
            textBody = "Inbound RetrieveConf body over Jio MMSC"
        )
        val parsedRetrieve = PduParser(retrieveConfBytes, true).parse() as? RetrieveConf
        assertNotNull(parsedRetrieve)
        assertEquals("+919811122233", parsedRetrieve!!.from.string)
        assertEquals(1, parsedRetrieve.body.partsNum)
        assertEquals(
            "Inbound RetrieveConf body over Jio MMSC",
            String(parsedRetrieve.body.getPart(0).data, Charsets.UTF_8)
        )

        // 5. Binary DeliveryInd (carrier delivery report)
        val deliveryBytes = buildBinaryDeliveryInd(
            messageId = "mmsc-id-998877",
            recipient = "+919810011111",
            status = PduHeaders.STATUS_RETRIEVED
        )
        val parsedDelivery = PduParser(deliveryBytes, true).parse() as? DeliveryInd
        assertNotNull(parsedDelivery)
        assertEquals("mmsc-id-998877", String(parsedDelivery!!.messageId, Charsets.ISO_8859_1))
        assertEquals(PduHeaders.STATUS_RETRIEVED, parsedDelivery.status)
    }

    companion object {
        fun buildBinaryNotificationInd(
            transactionId: String,
            contentLocation: String,
            fromNumber: String = "+919876543210",
            messageSize: Long = 49_152L,
            expirySeconds: Long = 86_400L
        ): ByteArray {
            val out = ByteArrayOutputStream()
            // X-Mms-Message-Type: m-notification-ind (0x82)
            out.write(0x8C)
            out.write(PduHeaders.MESSAGE_TYPE_NOTIFICATION_IND)
            // X-Mms-Transaction-Id
            out.write(0x98)
            out.write(transactionId.toByteArray(Charsets.US_ASCII))
            out.write(0x00)
            // X-Mms-MMS-Version: 1.2 (0x92)
            out.write(0x8D)
            out.write(PduHeaders.CURRENT_MMS_VERSION)
            // From: Value-length + Address-present-token (0x80) + Text-string
            val fromBytes = fromNumber.toByteArray(Charsets.US_ASCII)
            out.write(0x89)
            out.write(fromBytes.size + 2)
            out.write(0x80)
            out.write(fromBytes)
            out.write(0x00)
            // X-Mms-Message-Class: Personal (0x80)
            out.write(0x8A)
            out.write(0x80)
            // X-Mms-Message-Size (Long-integer)
            out.write(0x8E)
            writeLongInteger(out, messageSize)
            // X-Mms-Expiry: Value-length + Relative-token (0x81) + Long-integer
            val expiryBuf = ByteArrayOutputStream().also { writeLongInteger(it, expirySeconds) }.toByteArray()
            out.write(0x88)
            out.write(1 + expiryBuf.size)
            out.write(0x81)
            out.write(expiryBuf)
            // X-Mms-Content-Location
            out.write(0x83)
            out.write(contentLocation.toByteArray(Charsets.ISO_8859_1))
            out.write(0x00)
            return out.toByteArray()
        }

        fun buildBinarySendConf(
            transactionId: String,
            messageId: String,
            responseStatus: Int = PduHeaders.RESPONSE_STATUS_OK
        ): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(0x8C)
            out.write(PduHeaders.MESSAGE_TYPE_SEND_CONF)
            out.write(0x98)
            out.write(transactionId.toByteArray(Charsets.US_ASCII))
            out.write(0x00)
            out.write(0x8D)
            out.write(PduHeaders.CURRENT_MMS_VERSION)
            out.write(0x92) // X-Mms-Response-Status
            out.write(responseStatus)
            out.write(0x8B) // Message-ID
            out.write(messageId.toByteArray(Charsets.ISO_8859_1))
            out.write(0x00)
            return out.toByteArray()
        }

        fun buildBinaryDeliveryInd(
            messageId: String,
            recipient: String,
            status: Int = PduHeaders.STATUS_RETRIEVED,
            dateSeconds: Long = 1_700_200_000L
        ): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(0x8C)
            out.write(PduHeaders.MESSAGE_TYPE_DELIVERY_IND)
            out.write(0x8D)
            out.write(PduHeaders.CURRENT_MMS_VERSION)
            out.write(0x8B) // Message-ID
            out.write(messageId.toByteArray(Charsets.ISO_8859_1))
            out.write(0x00)
            out.write(0x85) // Date
            writeLongInteger(out, dateSeconds)
            out.write(0x97) // To
            out.write(recipient.toByteArray(Charsets.US_ASCII))
            out.write(0x00)
            out.write(0x95) // X-Mms-Status
            out.write(status)
            return out.toByteArray()
        }

        fun buildBinaryRetrieveConf(
            transactionId: String,
            messageId: String,
            fromNumber: String,
            toNumbers: List<String>,
            textBody: String,
            extraImageBytes: ByteArray? = null
        ): ByteArray {
            // Compose a SendReq with PduComposer to generate valid WSP multipart body bytes, then prepend RetrieveConf headers
            val out = ByteArrayOutputStream()
            out.write(0x8C)
            out.write(PduHeaders.MESSAGE_TYPE_RETRIEVE_CONF)
            out.write(0x98)
            out.write(transactionId.toByteArray(Charsets.US_ASCII))
            out.write(0x00)
            out.write(0x8D)
            out.write(PduHeaders.CURRENT_MMS_VERSION)
            out.write(0x8B) // Message-ID
            out.write(messageId.toByteArray(Charsets.ISO_8859_1))
            out.write(0x00)
            out.write(0x85) // Date
            writeLongInteger(out, 1_700_222_333L)
            // From
            val fromBytes = fromNumber.toByteArray(Charsets.US_ASCII)
            out.write(0x89)
            out.write(fromBytes.size + 2)
            out.write(0x80)
            out.write(fromBytes)
            out.write(0x00)
            // To
            toNumbers.forEach { recipient ->
                out.write(0x97)
                out.write(recipient.toByteArray(Charsets.US_ASCII))
                out.write(0x00)
            }
            out.write(PduHeaders.RETRIEVE_STATUS) // X-Mms-Retrieve-Status (0x99): Ok (0x80)
            out.write(PduHeaders.RETRIEVE_STATUS_OK)
            // Content-Type: application/vnd.wap.multipart.mixed (well-known 0x23 -> 0xA3)
            out.write(PduHeaders.CONTENT_TYPE)
            out.write(0xA3)

            // Multipart entries count (uintvar)
            val partCount = if (extraImageBytes != null) 2 else 1
            out.write(partCount)

            // Part 1: text/plain; charset=utf-8
            val textData = textBody.toByteArray(Charsets.UTF_8)
            val textCt = byteArrayOf(0x03, 0x83.toByte(), 0x81.toByte(), 0xEA.toByte()) // len=3, text/plain(0x83), charset(0x81), utf-8(0xEA)
            writeUintvar(out, textCt.size)
            writeUintvar(out, textData.size)
            out.write(textCt)
            out.write(textData)

            // Optional Part 2: image/jpeg (well-known 0x1E -> 0x9E)
            if (extraImageBytes != null) {
                val imgCt = byteArrayOf(0x9E.toByte())
                writeUintvar(out, imgCt.size)
                writeUintvar(out, extraImageBytes.size)
                out.write(imgCt)
                out.write(extraImageBytes)
            }

            return out.toByteArray()
        }

        private fun writeLongInteger(out: ByteArrayOutputStream, value: Long) {
            val bytes = mutableListOf<Byte>()
            var v = value
            do {
                bytes.add(0, (v and 0xFF).toByte())
                v = v ushr 8
            } while (v > 0L)
            out.write(bytes.size)
            bytes.forEach { out.write(it.toInt() and 0xFF) }
        }

        private fun writeUintvar(out: ByteArrayOutputStream, value: Int) {
            if (value < 0x80) {
                out.write(value)
                return
            }
            val octets = mutableListOf<Int>()
            var v = value
            octets.add(v and 0x7F)
            v = v ushr 7
            while (v > 0) {
                octets.add(0, (v and 0x7F) or 0x80)
                v = v ushr 7
            }
            octets.forEach { out.write(it) }
        }
    }
}
