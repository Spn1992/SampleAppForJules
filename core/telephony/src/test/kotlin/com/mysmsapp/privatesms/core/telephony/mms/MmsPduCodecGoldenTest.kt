package com.mysmsapp.privatesms.core.telephony.mms

import com.mysmsapp.privatesms.core.telephony.mms.codec.AcknowledgeIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddressType
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsCharset
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeWarning
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageClass
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPriority
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsVersion
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotifyRespIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilDocumentBuilder
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilMediaTag
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilSlide
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilSlideElement
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class MmsPduCodecGoldenTest {
    @Test
    fun `round-trips SendReqPdu with Hindi UTF-8 text, image, vCard, SMIL multipart related, and group recipients`() {
        val hindiText = "नमस्ते! दिवाली की शुभकामनाएँ 🪔 — Receipt attached."
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x10, 0x20, 0xFF.toByte(), 0xD9.toByte())
        val vcardText = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Aarav Sharma\r\nTEL:+919811122233\r\nEND:VCARD"

        val parts =
            SmilDocumentBuilder.assembleMultipartRelatedParts(
                textBody = hindiText,
                textCharsetMibEnum = MmsCharset.MIB_UTF_8,
                attachments =
                    listOf(
                        MmsAttachmentInput(
                            contentType = "image/jpeg",
                            bytes = fakeJpeg,
                            filename = "diwali photo.jpg",
                            contentId = "img_1",
                        ),
                        MmsAttachmentInput(
                            contentType = "text/x-vcard",
                            bytes = vcardText.toByteArray(StandardCharsets.UTF_8),
                            filename = "aarav.vcf",
                            contentId = "vcard_1",
                        ),
                    ),
            )

        val original =
            SendReqPdu(
                transactionId = "tx-offline-hindi-001",
                mmsVersion = MmsVersion.V1_3,
                dateEpochSeconds = 1_796_600_000L,
                from = null, // Insert-address-token (0x81)
                to = listOf(MmsAddress("+91 98765-43210"), MmsAddress("9822011122")),
                cc = listOf(MmsAddress("+919900112233")),
                bcc = listOf(MmsAddress("family@example.in")),
                subject = MmsEncodedText("दिवाली फोटो / Diwali"),
                messageClass = MmsMessageClass.PERSONAL,
                expirySeconds = 86_400L,
                expiryIsRelative = true,
                priority = MmsPriority.HIGH,
                deliveryReport = true,
                readReport = false,
                parts = parts,
            )

        val wireBytes = MmsPduCodec.encode(original)
        val decodedResult = MmsPduCodec.decode(wireBytes)
        assertTrue("Expected SendReq decode success: $decodedResult", decodedResult is MmsDecodeResult.Success)
        val decoded = (decodedResult as MmsDecodeResult.Success).pdu as SendReqPdu

        assertEquals("tx-offline-hindi-001", decoded.transactionId)
        assertEquals(MmsVersion.V1_3, decoded.mmsVersion)
        assertEquals(1_796_600_000L, decoded.dateEpochSeconds)
        assertNull("Insert-address-token must decode to null From", decoded.from)
        assertEquals(listOf("+919876543210", "9822011122"), decoded.to.map { it.address })
        assertEquals(listOf(MmsAddressType.PLMN, MmsAddressType.PLMN), decoded.to.map { it.type })
        assertEquals(listOf("+919900112233"), decoded.cc.map { it.address })
        assertEquals(listOf("family@example.in"), decoded.bcc.map { it.address })
        assertEquals(MmsAddressType.EMAIL, decoded.bcc.single().type)
        assertEquals("दिवाली फोटो / Diwali", decoded.subject?.text)
        assertEquals(MmsCharset.MIB_UTF_8, decoded.subject?.charsetMibEnum)
        assertEquals(MmsPriority.HIGH, decoded.priority)
        assertEquals(true, decoded.deliveryReport)
        assertEquals(false, decoded.readReport)
        assertEquals(WspContentTypeCodec.MIME_MULTIPART_RELATED, decoded.contentType.normalizedMimeType)
        assertEquals(WspContentTypeCodec.MIME_SMIL, decoded.contentType.typeParam)
        assertEquals("<smil>", decoded.contentType.startParam)

        assertEquals(4, decoded.parts.size)
        val smilXml = decoded.parts[0].decodeTextPayload()!!
        assertTrue(smilXml.contains("<img src=\"cid:img_1\" region=\"Image\"/>"))
        assertTrue(smilXml.contains("<ref src=\"cid:vcard_1\"/>"))
        assertTrue(smilXml.contains("<text src=\"cid:text_0\" region=\"Text\"/>"))

        assertArrayEquals(fakeJpeg, decoded.parts[1].payload)
        assertEquals("image/jpeg", decoded.parts[1].contentType)
        assertEquals("<img_1>", decoded.parts[1].contentId)

        assertEquals(vcardText, decoded.parts[2].decodeTextPayload())
        assertEquals("text/x-vcard", decoded.parts[2].contentType)

        assertEquals(hindiText, decoded.parts[3].decodeTextPayload())
        assertEquals(MmsCharset.MIB_UTF_8, decoded.parts[3].charsetMibEnum)
    }

    @Test
    fun `round-trips UTF-16 Indian regional scripts across Tamil, Telugu, Bengali, and Gujarati`() {
        val multilingual = "தமிழ் வணக்கம் | తెలుగు నమస్కారం | বাংলা নমস্কার | ગુજરાતી નમસ્તે"
        val parts =
            SmilDocumentBuilder.assembleMultipartRelatedParts(
                textBody = multilingual,
                textCharsetMibEnum = MmsCharset.MIB_UTF_16,
                attachments = emptyList(),
            )
        val pdu =
            RetrieveConfPdu(
                transactionId = "tx-utf16-indic",
                mmsVersion = MmsVersion.V1_2,
                messageId = "<msg-indic-1015@jio.mmsc>",
                dateEpochSeconds = 1_796_610_555L,
                from = MmsAddress("+919840012345"),
                to = listOf(MmsAddress("+919840099999")),
                subject = MmsEncodedText(multilingual, MmsCharset.MIB_UTF_16),
                contentType =
                    WspContentType(
                        mimeType = WspContentTypeCodec.MIME_MULTIPART_RELATED,
                        typeParam = WspContentTypeCodec.MIME_SMIL,
                        startParam = "<smil>",
                    ),
                parts = parts,
            )

        val encoded = MmsPduCodec.encode(pdu)
        val decoded = (MmsPduCodec.decode(encoded) as MmsDecodeResult.Success).pdu as RetrieveConfPdu
        assertEquals(multilingual, decoded.subject?.text)
        assertEquals(MmsCharset.MIB_UTF_16, decoded.subject?.charsetMibEnum)
        val textPart = decoded.parts.last()
        assertEquals(MmsCharset.MIB_UTF_16, textPart.charsetMibEnum)
        assertEquals(multilingual, textPart.decodeTextPayload())
    }

    @Test
    fun `round-trips SendConf, NotificationInd, NotifyRespInd, AcknowledgeInd, and DeliveryInd PDUs`() {
        val sendConf =
            SendConfPdu(
                transactionId = "tx-sc-42",
                mmsVersion = MmsVersion.V1_2,
                responseStatus = MmsResponseStatus.OK,
                messageId = "mmsc-id-998877",
                responseText = MmsEncodedText("Accepted"),
            )
        val decodedSendConf = (MmsPduCodec.decode(MmsPduCodec.encode(sendConf)) as MmsDecodeResult.Success).pdu as SendConfPdu
        assertEquals(sendConf.transactionId, decodedSendConf.transactionId)
        assertEquals(MmsResponseStatus.OK, decodedSendConf.responseStatus)
        assertEquals("mmsc-id-998877", decodedSendConf.messageId)
        assertEquals("Accepted", decodedSendConf.responseText?.text)

        val notif =
            NotificationIndPdu(
                transactionId = "tx-notif-09",
                mmsVersion = MmsVersion.V1_2,
                from = MmsAddress("+919810012345"),
                subject = MmsEncodedText("नया संदेश"),
                messageClass = MmsMessageClass.PERSONAL,
                messageSizeBytes = 154_320L,
                expirySeconds = 172_800L,
                expiryIsRelative = true,
                contentLocation = "http://10.56.4.12:8080/mms/retrieve?id=abc123",
                deliveryReport = false,
            )
        val decodedNotif = (MmsPduCodec.decode(MmsPduCodec.encode(notif)) as MmsDecodeResult.Success).pdu as NotificationIndPdu
        assertEquals("tx-notif-09", decodedNotif.transactionId)
        assertEquals("+919810012345", decodedNotif.from?.address)
        assertEquals("नया संदेश", decodedNotif.subject?.text)
        assertEquals(154_320L, decodedNotif.messageSizeBytes)
        assertEquals(172_800L, decodedNotif.expirySeconds)
        assertEquals(true, decodedNotif.expiryIsRelative)
        assertEquals("http://10.56.4.12:8080/mms/retrieve?id=abc123", decodedNotif.contentLocation)

        val notifyResp =
            NotifyRespIndPdu(
                transactionId = "tx-notif-09",
                mmsVersion = MmsVersion.V1_2,
                status = MmsDeliveryStatus.DEFERRED,
                reportAllowed = false,
            )
        val decodedResp = (MmsPduCodec.decode(MmsPduCodec.encode(notifyResp)) as MmsDecodeResult.Success).pdu as NotifyRespIndPdu
        assertEquals("tx-notif-09", decodedResp.transactionId)
        assertEquals(MmsDeliveryStatus.DEFERRED, decodedResp.status)
        assertEquals(false, decodedResp.reportAllowed)

        val ack =
            AcknowledgeIndPdu(
                transactionId = "tx-ret-77",
                mmsVersion = MmsVersion.V1_2,
                reportAllowed = true,
            )
        val decodedAck = (MmsPduCodec.decode(MmsPduCodec.encode(ack)) as MmsDecodeResult.Success).pdu as AcknowledgeIndPdu
        assertEquals("tx-ret-77", decodedAck.transactionId)
        assertEquals(true, decodedAck.reportAllowed)

        val delivery =
            DeliveryIndPdu(
                mmsVersion = MmsVersion.V1_2,
                messageId = "mmsc-id-998877",
                to = listOf(MmsAddress("+919820054321")),
                dateEpochSeconds = 1_796_620_000L,
                status = MmsDeliveryStatus.RETRIEVED,
            )
        val decodedDelivery = (MmsPduCodec.decode(MmsPduCodec.encode(delivery)) as MmsDecodeResult.Success).pdu as DeliveryIndPdu
        assertEquals("mmsc-id-998877", decodedDelivery.messageId)
        assertEquals(listOf("+919820054321"), decodedDelivery.to.map { it.address })
        assertEquals(1_796_620_000L, decodedDelivery.dateEpochSeconds)
        assertEquals(MmsDeliveryStatus.RETRIEVED, decodedDelivery.status)
    }

    @Test
    fun `escapes XML special characters in SMIL attributes to prevent malformed XML injection`() {
        val xml =
            SmilDocumentBuilder.buildSmilXml(
                slides =
                    listOf(
                        SmilSlide(
                            durationMillis = 4_000,
                            elements =
                                listOf(
                                    SmilSlideElement(
                                        mediaTag = SmilMediaTag.IMG,
                                        src = "cid:a&b<c>\"d'e",
                                        regionId = "Image\"1",
                                    ),
                                ),
                        ),
                    ),
            )
        assertTrue(xml.contains("src=\"cid:a&amp;b&lt;c&gt;&quot;d&apos;e\""))
        assertTrue(xml.contains("region=\"Image&quot;1\""))
    }

    @Test
    fun `decodes Reliance Jio golden RetrieveConf fixture with UTF-16LE BOM text and vendor binary extension header`() {
        val hindiGreeting = "जियो संदेश"
        val utf16LeWithBom =
            ByteArrayOutputStream()
                .apply {
                    write(0xFF)
                    write(0xFE)
                    write(hindiGreeting.toByteArray(StandardCharsets.UTF_16LE))
                }.toByteArray()

        val rawPdu =
            ByteArrayOutputStream()
                .apply {
                    // X-Mms-Message-Type: m-retrieve-conf (0x8C 0x84)
                    write(0x8C)
                    write(0x84)
                    // X-Mms-Transaction-ID: "jio-tx-1"
                    write(0x98)
                    writeAsciiNull("jio-tx-1")
                    // X-Mms-MMS-Version: 1.3 (0x8D 0x93)
                    write(0x8D)
                    write(0x93)
                    // Date: 4-byte epoch seconds 1_796_500_000 (0x6B148A20)
                    write(0x85)
                    write(0x04)
                    write(0x6B)
                    write(0x14)
                    write(0x8A)
                    write(0x20)
                    // Non-standard proprietary binary header 0xB5 with 3-byte value-length payload
                    write(0xB5)
                    write(0x03)
                    write(0x01)
                    write(0x02)
                    write(0x03)
                    // From: Value-length + 0x80 + "+917000112233/TYPE=PLMN\0"
                    val fromBytes = "+917000112233/TYPE=PLMN\u0000".toByteArray(StandardCharsets.US_ASCII)
                    write(0x89)
                    write(1 + fromBytes.size)
                    write(0x80)
                    write(fromBytes)
                    // Content-Type: application/vnd.wap.multipart.mixed (short-int 0x23 -> 0xA3)
                    write(0x84)
                    write(0xA3)
                    // Body: nEntries = 1
                    write(0x01)
                    // Part 1 header: Content-general-form: text/plain (0x83) + charset (0x81) + UTF-16 (0x02 0x03 0xF7)
                    val partHeader =
                        byteArrayOf(
                            0x05, // general-form payload length (5 octets follow)
                            0x83.toByte(), // text/plain
                            0x81.toByte(), // param: charset
                            0x02,
                            0x03,
                            0xF7.toByte(), // long-int 1015 (UTF-16)
                        )
                    write(partHeader.size)
                    write(utf16LeWithBom.size)
                    write(partHeader)
                    write(utf16LeWithBom)
                }.toByteArray()

        val result = MmsPduCodec.decode(rawPdu)
        assertTrue("Expected Jio fixture decode success: $result", result is MmsDecodeResult.Success)
        val success = result as MmsDecodeResult.Success
        assertTrue(MmsDecodeWarning.NON_STANDARD_HEADER_SKIPPED in success.warnings)
        val pdu = success.pdu as RetrieveConfPdu
        assertEquals("+917000112233", pdu.from?.address)
        assertEquals(1, pdu.parts.size)
        assertEquals("text/plain", pdu.parts[0].contentType)
        assertEquals(MmsCharset.MIB_UTF_16, pdu.parts[0].charsetMibEnum)
        assertEquals(hindiGreeting, pdu.parts[0].decodeTextPayload())
    }

    @Test
    fun `decodes Airtel golden RetrieveConf fixture with textual X-Nokia headers, short-int JPEG, and HTTP-quoted Content-ID`() {
        val jpegSlice = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val rawPdu =
            ByteArrayOutputStream()
                .apply {
                    write(0x8C)
                    write(0x84) // Retrieve.conf
                    write(0x8D)
                    write(0x92) // MMS 1.2
                    write(0x8B)
                    writeAsciiNull("airtel-msg-551")
                    write(0x85)
                    write(0x04)
                    write(0x6B)
                    write(0x10)
                    write(0x00)
                    write(0x01)
                    // Textual Application-header injected by Airtel MMSC
                    writeAsciiNull("X-Nokia-MMSC-Charging")
                    writeAsciiNull("0")
                    // Content-Type: application/vnd.wap.multipart.related (0xB3)
                    write(0x84)
                    write(0xB3)
                    // Body: 1 part
                    write(0x01)
                    // Part header: image/jpeg short-int (0x9E) + Content-ID (0xC0) + HTTP-paired quotes "\"<photo1>\"" + Content-Location (0x8E) + "p1.jpg"
                    val partHeaders =
                        ByteArrayOutputStream()
                            .apply {
                                write(0x9E) // image/jpeg
                                write(0xC0) // Content-ID
                                writeAsciiNull("\"<photo1>\"") // paired leading & trailing double quotes
                                write(0x8E) // Content-Location
                                writeAsciiNull("p1.jpg")
                            }.toByteArray()
                    write(partHeaders.size)
                    write(jpegSlice.size)
                    write(partHeaders)
                    write(jpegSlice)
                }.toByteArray()

        val success = MmsPduCodec.decode(rawPdu) as MmsDecodeResult.Success
        assertTrue(MmsDecodeWarning.NON_STANDARD_HEADER_SKIPPED in success.warnings)
        val pdu = success.pdu as RetrieveConfPdu
        assertEquals("0", pdu.carrierExtensionHeaders["X-Nokia-MMSC-Charging"])
        assertEquals(1, pdu.parts.size)
        assertEquals("image/jpeg", pdu.parts[0].contentType)
        assertEquals("<photo1>", pdu.parts[0].contentId)
        assertEquals("p1.jpg", pdu.parts[0].contentLocation)
        assertArrayEquals(jpegSlice, pdu.parts[0].payload)
    }

    @Test
    fun `decodes Vi Vodafone Idea golden fixture omitting From 0x80 token and carrying unknown WSP parameter`() {
        val rawPdu =
            ByteArrayOutputStream()
                .apply {
                    write(0x8C)
                    write(0x82) // Notification.ind
                    write(0x98)
                    writeAsciiNull("vi-notif-88")
                    write(0x8D)
                    write(0x92)
                    // Vi quirk: From Value-length wraps raw address string WITHOUT leading 0x80 Address-present-token
                    val rawAddr = "+919820112233/TYPE=PLMN\u0000".toByteArray(StandardCharsets.US_ASCII)
                    write(0x89)
                    write(rawAddr.size)
                    write(rawAddr)
                    // Message-Size: 45_000 (0x02 0xAF 0xC8)
                    write(0x8E)
                    write(0x02)
                    write(0xAF)
                    write(0xC8)
                    // Expiry relative 3600s: len 4 -> 0x81, 0x02, 0x0E, 0x10
                    write(0x88)
                    write(0x04)
                    write(0x81)
                    write(0x02)
                    write(0x0E)
                    write(0x10)
                    // Content-Location
                    write(0x83)
                    writeAsciiNull("http://mms.vodafone.in/get/88")
                }.toByteArray()

        val success = MmsPduCodec.decode(rawPdu) as MmsDecodeResult.Success
        assertTrue(MmsDecodeWarning.NON_STANDARD_FROM_TOKEN in success.warnings)
        val notif = success.pdu as NotificationIndPdu
        assertEquals("+919820112233", notif.from?.address)
        assertEquals(45_000L, notif.messageSizeBytes)
        assertEquals(3_600L, notif.expirySeconds)
    }

    @Test
    fun `decodes BSNL golden RetrieveConf fixture with single non-multipart text body and textual Message-Class`() {
        val bodyBytes = "BSNL MMSC Gateway Notice".toByteArray(StandardCharsets.UTF_8)
        val rawPdu =
            ByteArrayOutputStream()
                .apply {
                    write(0x8C)
                    write(0x84) // Retrieve.conf
                    write(0x8D)
                    write(0x91) // MMS 1.1
                    write(0x85)
                    write(0x04)
                    write(0x6B)
                    write(0x00)
                    write(0x01)
                    write(0x00)
                    // Textual Message-Class token ("informational\0")
                    write(0x8A)
                    writeAsciiNull("informational")
                    // Single non-multipart Content-Type: text/plain (0x83)
                    write(0x84)
                    write(0x83)
                    write(bodyBytes)
                }.toByteArray()

        val success = MmsPduCodec.decode(rawPdu) as MmsDecodeResult.Success
        assertTrue(MmsDecodeWarning.NON_MULTIPART_BODY_WRAPPED in success.warnings)
        val pdu = success.pdu as RetrieveConfPdu
        assertEquals(MmsVersion.V1_1, pdu.mmsVersion)
        assertEquals(MmsMessageClass.INFORMATIONAL, pdu.messageClass)
        assertEquals(1, pdu.parts.size)
        assertEquals("text/plain", pdu.parts[0].contentType)
        assertEquals("BSNL MMSC Gateway Notice", pdu.parts[0].decodeTextPayload())
    }

    private fun ByteArrayOutputStream.writeAsciiNull(value: String) {
        write(value.toByteArray(StandardCharsets.ISO_8859_1))
        write(0x00)
    }
}
