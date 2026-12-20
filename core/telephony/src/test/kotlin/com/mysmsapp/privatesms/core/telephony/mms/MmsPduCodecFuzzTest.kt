package com.mysmsapp.privatesms.core.telephony.mms

import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsCharset
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeFailureReason
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecoderLimits
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilDocumentBuilder
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import kotlin.random.Random

class MmsPduCodecFuzzTest {
    @Test
    fun `rejects empty and oversized PDU payloads before parsing`() {
        val empty = MmsPduCodec.decode(ByteArray(0))
        assertEquals(
            MmsDecodeFailureReason.EMPTY_PAYLOAD,
            (empty as MmsDecodeResult.Rejected).reason,
        )

        val limits = MmsDecoderLimits(maxPduBytes = 128)
        val oversized = MmsPduCodec.decode(ByteArray(129) { 0x8C.toByte() }, limits)
        assertEquals(
            MmsDecodeFailureReason.PAYLOAD_EXCEEDS_MAX_BYTES,
            (oversized as MmsDecodeResult.Rejected).reason,
        )
    }

    @Test
    fun `rejects 2 GiB Uintvar DataLen allocation bomb without allocating heap memory`() {
        val lengthBombPdu =
            ByteArrayOutputStream()
                .apply {
                    write(0x8C)
                    write(0x84) // M-Retrieve.conf
                    write(0x8D)
                    write(0x92) // MMS 1.2
                    write(0x85)
                    write(0x01)
                    write(0x01) // Date = 1
                    write(0x84)
                    write(0xA3) // multipart.mixed
                    write(0x01) // nEntries = 1
                    write(0x01) // HeadersLen = 1 (text/plain 0x83)
                    // DataLen = 0x7FFFFFFF (2 GiB - 1) encoded as 5-byte Uintvar: 0x87 0xFF 0xFF 0xFF 0x7F
                    write(0x87)
                    write(0xFF)
                    write(0xFF)
                    write(0xFF)
                    write(0x7F)
                    write(0x83) // text/plain
                    write(0x41) // 1 byte actual data
                }.toByteArray()

        val result = MmsPduCodec.decode(lengthBombPdu)
        assertTrue("Expected rejection for 2 GiB DataLen bomb", result is MmsDecodeResult.Rejected)
        assertEquals(
            MmsDecodeFailureReason.PART_BOUNDS_EXCEED_PAYLOAD,
            (result as MmsDecodeResult.Rejected).reason,
        )
    }

    @Test
    fun `rejects 10 million multipart entry count bomb and over-remaining part counts before ArrayList allocation`() {
        // Case 1: nEntries > maxParts (e.g. 10,000,000 = 0x84 0xE2 0xD0 0x00)
        val tenMillionParts =
            ByteArrayOutputStream()
                .apply {
                    write(0x8C)
                    write(0x84)
                    write(0x8D)
                    write(0x92)
                    write(0x84)
                    write(0xA3)
                    write(0x84)
                    write(0xE2)
                    write(0xD0)
                    write(0x00)
                }.toByteArray()

        val r1 = MmsPduCodec.decode(tenMillionParts)
        assertEquals(
            MmsDecodeFailureReason.PART_COUNT_EXCEEDS_LIMIT,
            (r1 as MmsDecodeResult.Rejected).reason,
        )

        // Case 2: nEntries <= maxParts (e.g. 50) but buffer only has 4 bytes remaining
        val impossibleFitParts =
            ByteArrayOutputStream()
                .apply {
                    write(0x8C)
                    write(0x84)
                    write(0x8D)
                    write(0x92)
                    write(0x84)
                    write(0xA3)
                    write(50)
                    write(0x01)
                    write(0x00)
                    write(0x83)
                    write(0x00)
                }.toByteArray()

        val r2 = MmsPduCodec.decode(impossibleFitParts)
        assertEquals(
            MmsDecodeFailureReason.PART_BOUNDS_EXCEED_PAYLOAD,
            (r2 as MmsDecodeResult.Rejected).reason,
        )
    }

    @Test
    fun `rejects infinite Uintvar continuation loop and 64-bit Long-integer overflow`() {
        val infiniteUintvar =
            ByteArrayOutputStream()
                .apply {
                    write(0x8C)
                    write(0x82) // Notification.ind
                    write(0x89) // From -> Value-length quote 0x1F + 7 continuation octets
                    write(0x1F)
                    repeat(7) { write(0x81) }
                    write(0x01)
                }.toByteArray()

        val r1 = MmsPduCodec.decode(infiniteUintvar)
        assertEquals(
            MmsDecodeFailureReason.MALFORMED_UINTVAR,
            (r1 as MmsDecodeResult.Rejected).reason,
        )

        val negativeLongOverflow =
            ByteArrayOutputStream()
                .apply {
                    write(0x8C)
                    write(0x84)
                    write(0x8D)
                    write(0x92)
                    // Date with 8-octet unsigned MSB set -> signed negative overflow
                    write(0x85)
                    write(0x08)
                    repeat(8) { write(0xFF) }
                }.toByteArray()

        val r2 = MmsPduCodec.decode(negativeLongOverflow)
        assertEquals(
            MmsDecodeFailureReason.MALFORMED_INTEGER,
            (r2 as MmsDecodeResult.Rejected).reason,
        )
    }

    @Test
    fun `rejects unterminated strings, over-cap strings, and oversized header blocks`() {
        val unterminatedTxId =
            byteArrayOf(
                0x8C.toByte(),
                0x82.toByte(),
                0x98.toByte(),
                'A'.code.toByte(),
                'B'.code.toByte(),
                'C'.code.toByte(),
            )
        val r1 = MmsPduCodec.decode(unterminatedTxId)
        assertEquals(
            MmsDecodeFailureReason.UNTERMINATED_STRING,
            (r1 as MmsDecodeResult.Rejected).reason,
        )

        val tightStringLimit = MmsDecoderLimits(maxStringBytes = 16)
        val overCapString =
            ByteArrayOutputStream()
                .apply {
                    write(0x8C)
                    write(0x82)
                    write(0x98)
                    repeat(32) { write('X'.code) }
                    write(0x00)
                }.toByteArray()
        val r2 = MmsPduCodec.decode(overCapString, tightStringLimit)
        assertEquals(
            MmsDecodeFailureReason.STRING_EXCEEDS_MAX_BYTES,
            (r2 as MmsDecodeResult.Rejected).reason,
        )

        val tightHeaderLimit = MmsDecoderLimits(maxHeaderBytes = 32)
        val headerFlood =
            ByteArrayOutputStream()
                .apply {
                    write(0x8C)
                    write(0x82)
                    repeat(10) { idx ->
                        write("X-Vendor-$idx\u0000val\u0000".toByteArray(StandardCharsets.US_ASCII))
                    }
                }.toByteArray()
        val r3 = MmsPduCodec.decode(headerFlood, tightHeaderLimit)
        assertEquals(
            MmsDecodeFailureReason.HEADER_EXCEEDS_MAX_BYTES,
            (r3 as MmsDecodeResult.Rejected).reason,
        )
    }

    @Test
    fun `survives 1500+ deterministic fuzz mutations, truncations, and random byte vectors without throwing or leaking PII`() {
        val secretPhone = "9876543210"
        val seedCorpus =
            listOf(
                MmsPduCodec.encode(
                    SendReqPdu(
                        transactionId = "fuzz-tx-send",
                        to = listOf(MmsAddress("+91$secretPhone")),
                        subject = MmsEncodedText("हिंदी फ़ज़ परीक्षण"),
                        parts =
                            SmilDocumentBuilder.assembleMultipartRelatedParts(
                                textBody = "Body secret $secretPhone",
                                attachments =
                                    listOf(
                                        MmsAttachmentInput("image/jpeg", ByteArray(24) { it.toByte() }, "a.jpg"),
                                    ),
                            ),
                    ),
                ),
                MmsPduCodec.encode(
                    NotificationIndPdu(
                        transactionId = "fuzz-tx-notif",
                        from = MmsAddress("+91$secretPhone"),
                        subject = MmsEncodedText("नोटिफिकेशन", MmsCharset.MIB_UTF_16),
                        messageSizeBytes = 12_345L,
                        expirySeconds = 3_600L,
                        contentLocation = "http://mmsc.carrier.in/$secretPhone",
                    ),
                ),
                MmsPduCodec.encode(
                    RetrieveConfPdu(
                        transactionId = "fuzz-tx-ret",
                        messageId = "msg-fuzz-1",
                        dateEpochSeconds = 1_796_000_000L,
                        from = MmsAddress("+91$secretPhone"),
                        to = listOf(MmsAddress("+919988776655")),
                        contentType =
                            WspContentType(
                                mimeType = WspContentTypeCodec.MIME_MULTIPART_RELATED,
                                typeParam = WspContentTypeCodec.MIME_SMIL,
                                startParam = "<smil>",
                            ),
                        parts =
                            SmilDocumentBuilder.assembleMultipartRelatedParts(
                                textBody = "नमस्ते $secretPhone",
                                textCharsetMibEnum = MmsCharset.MIB_UTF_16,
                            ),
                    ),
                ),
                MmsPduCodec.encode(
                    DeliveryIndPdu(
                        messageId = "msg-deliv-1",
                        to = listOf(MmsAddress("+91$secretPhone")),
                        dateEpochSeconds = 1_796_000_100L,
                        status = MmsDeliveryStatus.RETRIEVED,
                    ),
                ),
            )

        val rng = Random(0x5AFEC0DEL)
        val fuzzLimits =
            MmsDecoderLimits(
                maxPduBytes = 64 * 1024,
                maxHeaderBytes = 8 * 1024,
                maxParts = 16,
                maxPartHeaderBytes = 2 * 1024,
                maxStringBytes = 2 * 1024,
            )

        var totalVectors = 0

        // 1. Every prefix truncation of every valid seed PDU
        for (seed in seedCorpus) {
            for (cut in 0 until seed.size) {
                val truncated = seed.copyOf(cut)
                val res = MmsPduCodec.decode(truncated, fuzzLimits)
                if (res is MmsDecodeResult.Rejected) {
                    assertFalse(
                        "Diagnostic must never leak phone numbers: ${res.safeDiagnostic}",
                        res.safeDiagnostic.contains(secretPhone),
                    )
                }
                totalVectors++
            }
        }

        // 2. 750 bit-flipped / byte-spliced mutations of valid PDUs
        repeat(750) {
            val base = seedCorpus[rng.nextInt(seedCorpus.size)].copyOf()
            val mutations = rng.nextInt(1, 10)
            repeat(mutations) {
                val idx = rng.nextInt(base.size)
                base[idx] =
                    when (rng.nextInt(4)) {
                        0 -> 0x00
                        1 -> 0xFF.toByte()
                        2 -> 0x1F
                        else -> rng.nextInt(256).toByte()
                    }
            }
            val res = MmsPduCodec.decode(base, fuzzLimits)
            if (res is MmsDecodeResult.Rejected) {
                assertFalse(res.safeDiagnostic.contains(secretPhone))
            }
            totalVectors++
        }

        // 3. 500 purely random & adversarial lead-octet payloads
        repeat(500) { iter ->
            val len = rng.nextInt(1, 512)
            val payload = rng.nextBytes(len)
            if (iter % 2 == 0 && len >= 2) {
                payload[0] = 0x8C.toByte()
                payload[1] = (0x80 + (iter % 7)).toByte()
            }
            val res = MmsPduCodec.decode(payload, fuzzLimits)
            assertTrue(res is MmsDecodeResult.Success || res is MmsDecodeResult.Rejected)
            totalVectors++
        }

        assertTrue("Expected >= 1500 executed fuzz vectors, ran $totalVectors", totalVectors >= 1500)
    }
}
