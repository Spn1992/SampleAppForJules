package com.mysmsapp.privatesms.feature.backup

import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class RestoreFingerprinterUnitTest {
    private val fingerprinter = RestoreFingerprinter()

    @Test
    fun `SMS fingerprint canonicalizes E164 phone numbers, TRAI headers, short codes, and Unicode NFC`() {
        val ts = EpochMillis(1_796_485_331_456L)

        // Equivalent Indian mobile formats (+91, trunk 0, bare 10-digit, 0091, bidi marks)
        val fpIntl = fingerprinter.fingerprintSms("+91 98765-43210", ts, "Cafe\u0301 code")
        val fpTrunk = fingerprinter.fingerprintSms("09876543210", ts, "Caf\u00E9 code")
        val fpNational = fingerprinter.fingerprintSms("98765 43210", ts, "Caf\u00E9 code")
        val fpIdd = fingerprinter.fingerprintSms("0091-98765-43210", ts, "Caf\u00E9 code")
        val fpBidi = fingerprinter.fingerprintSms("\u202A+91 (98765) 43210\u202C", ts, "Caf\u00E9 code")

        assertEquals(fpIntl, fpTrunk)
        assertEquals(fpIntl, fpNational)
        assertEquals(fpIntl, fpIdd)
        assertEquals(fpIntl, fpBidi)

        // TRAI sender headers normalize case and whitespace
        val fpTraiLower = fingerprinter.fingerprintSms("  vm-hdfcbk-t ", ts, "Rs. 500 debited")
        val fpTraiUpper = fingerprinter.fingerprintSms("VM-HDFCBK-T", ts, "Rs. 500 debited")
        assertEquals(fpTraiUpper, fpTraiLower)

        // Short codes (e.g. 1909 DND) are preserved without prepending country code
        val normalizer = SenderAddressNormalizer()
        assertEquals("1909", normalizer.normalize("1909"))
        assertNotEquals(
            fingerprinter.fingerprintSms("1909", ts, "STOP"),
            fingerprinter.fingerprintSms("+911909", ts, "STOP"),
        )
    }

    @Test
    fun `SMS fingerprint preserves sub-second millisecond distinction and resists boundary injection`() {
        val smsA =
            fingerprinter.fingerprintSms(
                address = "VM-HDFCBK-T",
                timestamp = EpochMillis(1_796_485_331_120L),
                body = "Part 1",
            )
        val smsB =
            fingerprinter.fingerprintSms(
                address = "VM-HDFCBK-T",
                timestamp = EpochMillis(1_796_485_331_890L),
                body = "Part 1",
            )
        assertNotEquals(smsA, smsB)

        // Length-prefixed framing prevents delimiter/field-shifting collisions
        val frameA = fingerprinter.fingerprintSms("12", EpochMillis(1_700_000_000_000L), "3:hello")
        val frameB = fingerprinter.fingerprintSms("123", EpochMillis(1_700_000_000_000L), ":hello")
        assertNotEquals(frameA, frameB)
    }

    @Test
    fun `MMS fingerprint matches across 456ms sub-second truncation on restore`() {
        val jpegDigest = PartPayloadHasher.sha256Hex(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x01))

        val backedUpMms =
            MmsFingerprintInput(
                messageId = "<msg-subsec-99@mms.carrier>",
                transactionId = "tx-ephemeral-1",
                timestamp = EpochMillis(1_796_485_331_456L), // Pre-provider millisecond timestamp
                addresses =
                    listOf(
                        MmsAddressRole(MmsAddressRole.TYPE_TO, "09811122233"),
                        MmsAddressRole(MmsAddressRole.TYPE_FROM, "+91 98765-43210"),
                    ),
                parts =
                    listOf(
                        MmsPartDigest("image/jpeg", jpegDigest),
                    ),
            )

        val restoredProviderMms =
            MmsFingerprintInput(
                messageId = "<msg-subsec-99@mms.carrier>",
                transactionId = null, // Ephemeral transaction_id may differ or be absent when message_id exists
                timestamp = EpochMillis.fromMmsProvider(1_796_485_331L), // Read back from content://mms (1_796_485_331_000L)
                addresses =
                    listOf(
                        MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919876543210"),
                        MmsAddressRole(MmsAddressRole.TYPE_TO, "+919811122233"),
                    ),
                parts =
                    listOf(
                        MmsPartDigest("IMAGE/JPEG", jpegDigest),
                    ),
            )

        assertEquals(
            fingerprinter.fingerprintMms(backedUpMms),
            fingerprinter.fingerprintMms(restoredProviderMms),
        )
    }

    @Test
    fun `MMS fingerprint ignores ephemeral TRANSACTION_ID when MESSAGE_ID is blank or literal null`() {
        val partHash = PartPayloadHasher.hashTextNfc("Caption")
        val baseAddresses =
            listOf(
                MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919876543210"),
                MmsAddressRole(MmsAddressRole.TYPE_TO, "+919811122233"),
            )
        val baseParts =
            listOf(
                MmsPartDigest(
                    contentType = "text/plain",
                    payloadSha256Hex = partHash.sha256Hex,
                    byteSize = partHash.byteSize,
                ),
            )

        val txOne =
            fingerprinter.fingerprintMms(
                MmsFingerprintInput(
                    messageId = "   ",
                    transactionId = "T-1001",
                    timestamp = EpochMillis(1_796_485_331_000L),
                    addresses = baseAddresses,
                    parts = baseParts,
                ),
            )
        val txTwo =
            fingerprinter.fingerprintMms(
                MmsFingerprintInput(
                    messageId = null,
                    transactionId = "T-1002",
                    timestamp = EpochMillis(1_796_485_331_000L),
                    addresses = baseAddresses,
                    parts = baseParts,
                ),
            )
        val literalNullId =
            fingerprinter.fingerprintMms(
                MmsFingerprintInput(
                    messageId = "null",
                    transactionId = "T-1003",
                    timestamp = EpochMillis(1_796_485_331_999L),
                    addresses = baseAddresses.reversed(),
                    parts = baseParts,
                ),
            )
        assertEquals(txOne, txTwo)
        assertEquals(txOne, literalNullId)

        // Distinct non-empty server MESSAGE_ID values still produce distinct fingerprints
        val msgIdA =
            fingerprinter.fingerprintMms(
                MmsFingerprintInput(
                    messageId = "<server-id-a@mms.carrier>",
                    transactionId = "T-shared",
                    timestamp = EpochMillis(1_796_485_331_000L),
                    addresses = baseAddresses,
                    parts = baseParts,
                ),
            )
        val msgIdB =
            fingerprinter.fingerprintMms(
                MmsFingerprintInput(
                    messageId = "<server-id-b@mms.carrier>",
                    transactionId = "T-shared",
                    timestamp = EpochMillis(1_796_485_331_000L),
                    addresses = baseAddresses,
                    parts = baseParts,
                ),
            )
        assertNotEquals(msgIdA, msgIdB)
    }

    @Test
    fun `MMS fingerprint prevents media-only burst collisions and respects part ordering and role types`() {
        val photo1Digest = PartPayloadHasher.sha256Hex(byteArrayOf(1, 2, 3, 4))
        val photo2Digest = PartPayloadHasher.sha256Hex(byteArrayOf(5, 6, 7, 8))
        val addresses =
            listOf(
                MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919876543210"),
                MmsAddressRole(MmsAddressRole.TYPE_TO, "+919811122233"),
            )
        val ts = EpochMillis(1_796_485_331_000L)

        // Two media-only MMS messages in the exact same second with blank IDs and no text body
        val mediaMms1 =
            MmsFingerprintInput(
                messageId = null,
                transactionId = null,
                timestamp = ts,
                addresses = addresses,
                parts = listOf(MmsPartDigest("image/jpeg", photo1Digest, byteSize = 4L)),
            )
        val mediaMms2 =
            MmsFingerprintInput(
                messageId = null,
                transactionId = null,
                timestamp = ts,
                addresses = addresses,
                parts = listOf(MmsPartDigest("image/jpeg", photo2Digest, byteSize = 4L)),
            )
        assertNotEquals(
            fingerprinter.fingerprintMms(mediaMms1),
            fingerprinter.fingerprintMms(mediaMms2),
        )

        // Reversing ordered attachments changes the MMS fingerprint
        val multiPartAB =
            mediaMms1.copy(
                parts =
                    listOf(
                        MmsPartDigest("image/jpeg", photo1Digest, byteSize = 4L),
                        MmsPartDigest("image/jpeg", photo2Digest, byteSize = 4L),
                    ),
            )
        val multiPartBA =
            mediaMms1.copy(
                parts =
                    listOf(
                        MmsPartDigest("image/jpeg", photo2Digest, byteSize = 4L),
                        MmsPartDigest("image/jpeg", photo1Digest, byteSize = 4L),
                    ),
            )
        assertNotEquals(
            fingerprinter.fingerprintMms(multiPartAB),
            fingerprinter.fingerprintMms(multiPartBA),
        )

        // Swapping FROM and TO roles on INBOX MMS changes the MMS fingerprint
        val swappedRoles =
            mediaMms1.copy(
                addresses =
                    listOf(
                        MmsAddressRole(MmsAddressRole.TYPE_TO, "+919876543210"),
                        MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919811122233"),
                    ),
            )
        assertNotEquals(
            fingerprinter.fingerprintMms(mediaMms1),
            fingerprinter.fingerprintMms(swappedRoles),
        )

        // RestoreDeduplicator keeps both distinct media-only MMS rows while skipping true duplicates
        val deduplicator = RestoreDeduplicator(fingerprinter)
        val existing = setOf(fingerprinter.fingerprintMms(mediaMms1))
        val mergePlan =
            deduplicator.planMerge(
                existingFingerprints = existing,
                incomingItems = listOf(mediaMms1, mediaMms2, mediaMms2),
            ) { fp, item -> fp.fingerprintMms(item) }

        assertEquals(listOf(mediaMms2), mergePlan.toInsert)
        assertEquals(2, mergePlan.skippedDuplicates.size)
    }

    @Test
    fun `SMS and MMS v2 fingerprints preserve self-messages across INBOX and SENT directions`() {
        val ts = EpochMillis(1_796_485_400_500L)
        val deduplicator = RestoreDeduplicator(fingerprinter)

        val selfSmsSent =
            SmsFingerprintInput(
                address = "+91 98765-43210",
                timestamp = ts,
                body = "Reminder to self: renew FASTag",
                messageType = Telephony.Sms.MESSAGE_TYPE_SENT,
            )
        val selfSmsInbox =
            SmsFingerprintInput(
                address = "09876543210",
                timestamp = ts,
                body = "Reminder to self: renew FASTag",
                messageType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
        assertNotEquals(
            fingerprinter.fingerprintSms(selfSmsSent),
            fingerprinter.fingerprintSms(selfSmsInbox),
        )
        val smsPlan =
            deduplicator.planMerge(
                existingFingerprints = emptySet(),
                incomingItems = listOf(selfSmsSent, selfSmsInbox),
            ) { fp, item -> fp.fingerprintSms(item) }
        assertEquals(2, smsPlan.toInsert.size)
        assertEquals(0, smsPlan.skippedDuplicates.size)

        val selfRecordOutgoing =
            SmsMessageRecord(
                address = "+91 98765-43210",
                timestampEpochMs = ts.value,
                body = "Reminder to self: renew FASTag",
                isIncoming = false,
            )
        val selfRecordIncoming = selfRecordOutgoing.copy(address = "09876543210", isIncoming = true)
        assertNotEquals(
            MessageDeduplicator.messageFingerprint(selfRecordOutgoing),
            MessageDeduplicator.messageFingerprint(selfRecordIncoming),
        )
        assertNotEquals(
            MessageDeduplicator.slotIdentityKey(selfRecordOutgoing),
            MessageDeduplicator.slotIdentityKey(selfRecordIncoming),
        )

        val partHash = PartPayloadHasher.hashTextNfc("Self MMS attachment note")
        val selfMmsAddresses =
            listOf(
                MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919876543210"),
                MmsAddressRole(MmsAddressRole.TYPE_TO, "+919876543210"),
            )
        val selfMmsParts =
            listOf(
                MmsPartDigest("text/plain", partHash.sha256Hex, fileName = "note.txt", byteSize = partHash.byteSize),
            )
        val selfMmsSent =
            MmsFingerprintInput(
                timestamp = ts,
                messageBox = Telephony.Mms.MESSAGE_BOX_SENT,
                subject = "Self Note",
                addresses = selfMmsAddresses,
                parts = selfMmsParts,
            )
        val selfMmsInbox = selfMmsSent.copy(messageBox = Telephony.Mms.MESSAGE_BOX_INBOX)

        assertNotEquals(
            fingerprinter.fingerprintMms(selfMmsSent),
            fingerprinter.fingerprintMms(selfMmsInbox),
        )
        val mmsPlan =
            deduplicator.planMerge(
                existingFingerprints = emptySet(),
                incomingItems = listOf(selfMmsSent, selfMmsInbox),
            ) { fp, item -> fp.fingerprintMms(item) }
        assertEquals(2, mmsPlan.toInsert.size)
        assertEquals(0, mmsPlan.skippedDuplicates.size)
    }

    @Test
    fun `MMS v2 fingerprint distinguishes subjects, part filenames, and byte sizes while normalizing NFC and literal null`() {
        val ts = EpochMillis(1_796_485_600_000L)
        val addresses = listOf(MmsAddressRole(MmsAddressRole.TYPE_FROM, "VM-HDFCBK-T"))
        val digestHex = PartPayloadHasher.sha256Hex(byteArrayOf(0x25, 0x50, 0x44, 0x46))

        val baseMms =
            MmsFingerprintInput(
                timestamp = ts,
                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                subject = "Statement Cafe\u0301 Jan",
                addresses = addresses,
                parts =
                    listOf(
                        MmsPartDigest(
                            contentType = "application/pdf",
                            payloadSha256Hex = digestHex,
                            fileName = "Statement_Cafe\u0301_Jan.pdf",
                            byteSize = 1024L,
                        ),
                    ),
            )

        // NFC equivalence on subject and part fileName
        val nfcEquivalent =
            baseMms.copy(
                subject = "Statement Caf\u00E9 Jan",
                parts =
                    listOf(
                        MmsPartDigest(
                            contentType = "application/pdf",
                            payloadSha256Hex = digestHex,
                            fileName = "Statement_Caf\u00E9_Jan.pdf",
                            byteSize = 1024L,
                        ),
                    ),
            )
        assertEquals(fingerprinter.fingerprintMms(baseMms), fingerprinter.fingerprintMms(nfcEquivalent))

        // Subject alerts with identical empty/SMIL parts must not collide
        val differentSubject = baseMms.copy(subject = "Statement Caf\u00E9 Feb")
        val missingSubject = baseMms.copy(subject = null)
        assertNotEquals(fingerprinter.fingerprintMms(baseMms), fingerprinter.fingerprintMms(differentSubject))
        assertNotEquals(fingerprinter.fingerprintMms(baseMms), fingerprinter.fingerprintMms(missingSubject))

        // Part fileName and byteSize changes must produce distinct digests
        val differentFileName =
            baseMms.copy(
                parts = listOf(baseMms.parts.single().copy(fileName = "Statement_Caf\u00E9_Feb.pdf")),
            )
        val differentByteSize =
            baseMms.copy(
                parts = listOf(baseMms.parts.single().copy(byteSize = 2048L)),
            )
        assertNotEquals(fingerprinter.fingerprintMms(baseMms), fingerprinter.fingerprintMms(differentFileName))
        assertNotEquals(fingerprinter.fingerprintMms(baseMms), fingerprinter.fingerprintMms(differentByteSize))

        // Literal "null" in part fileName normalizes to ""
        val literalNullPartName =
            baseMms.copy(
                parts = listOf(baseMms.parts.single().copy(fileName = "NULL")),
            )
        val emptyPartName =
            baseMms.copy(
                parts = listOf(baseMms.parts.single().copy(fileName = null)),
            )
        assertEquals(
            fingerprinter.fingerprintMms(emptyPartName),
            fingerprinter.fingerprintMms(literalNullPartName),
        )
    }

    @Test
    fun `MMS v2 fingerprint omits TYPE_FROM on non-inbox rows when recipient roles exist`() {
        val ts = EpochMillis(1_796_485_700_000L)
        val partHash = PartPayloadHasher.hashTextNfc("Outgoing group update")
        val parts = listOf(MmsPartDigest("text/plain", partHash.sha256Hex, byteSize = partHash.byteSize))

        val placeholderBackupSent =
            MmsFingerprintInput(
                messageId = "null",
                transactionId = "T-local-sendreq-1",
                timestamp = ts,
                messageBox = Telephony.Mms.MESSAGE_BOX_SENT,
                addresses =
                    listOf(
                        MmsAddressRole(MmsAddressRole.TYPE_FROM, "insert-address-token"),
                        MmsAddressRole(MmsAddressRole.TYPE_TO, "09811122233"),
                    ),
                parts = parts,
            )
        val resolvedDeviceSent =
            MmsFingerprintInput(
                messageId = null,
                transactionId = "T-restored-9",
                timestamp = ts,
                messageBox = Telephony.Mms.MESSAGE_BOX_SENT,
                addresses =
                    listOf(
                        MmsAddressRole(MmsAddressRole.TYPE_FROM, "+91 98765-43210"),
                        MmsAddressRole(MmsAddressRole.TYPE_TO, "+919811122233"),
                    ),
                parts = parts,
            )
        assertEquals(
            fingerprinter.fingerprintMms(placeholderBackupSent),
            fingerprinter.fingerprintMms(resolvedDeviceSent),
        )

        // When a non-inbox draft/malformed row has NO recipient roles, TYPE_FROM is retained
        val senderOnlyDraftA =
            MmsFingerprintInput(
                timestamp = ts,
                messageBox = Telephony.Mms.MESSAGE_BOX_DRAFTS,
                addresses = listOf(MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919876543210")),
                parts = parts,
            )
        val senderOnlyDraftB =
            senderOnlyDraftA.copy(
                addresses = listOf(MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919811122233")),
            )
        assertNotEquals(
            fingerprinter.fingerprintMms(senderOnlyDraftA),
            fingerprinter.fingerprintMms(senderOnlyDraftB),
        )
    }

    @Test
    fun `SenderAddressNormalizer enforces 18+ Indian DoT shortcode, toll-free, trunk-zero, and ITU-T E164 cases`() {
        val normalizer = SenderAddressNormalizer()

        val cases =
            listOf(
                // 1-2: AOSP M-Send.req address token placeholders filter to ""
                "insert-address-token" to "",
                "  \u202AINSERT-ADDRESS-TOKEN\u202C  " to "",
                // 3-8: 3..6-digit Indian shortcodes and helplines (including 18x / 180000) stay verbatim
                "112" to "112",
                "121" to "121",
                "139" to "139",
                "181" to "181",
                "1909" to "1909",
                "56767" to "56767",
                "575758" to "575758",
                "180000" to "180000",
                // 11-12: 7- and 8-digit Indian DoT 5-series VAS shortcodes stay verbatim
                "5676789" to "5676789",
                "57575888" to "57575888",
                // 13-16: Indian 1800 & 1860 toll-free / shared-cost numbers normalize to +91
                "1800-11-2211" to "+911800112211",
                "1800 425 3800" to "+9118004253800",
                "01800-425-3800" to "+9118004253800",
                "1860-266-2666" to "+9118602662666",
                "091-1800-425-3800" to "+9118004253800",
                // 18-20: Redundant trunk 0 after +91 / 0091 and 091 + 10 subscriber digits normalize to +91
                "+91 098765-43210" to "+919876543210",
                "0091-098765-43210" to "+919876543210",
                "0919876543210" to "+919876543210",
                // 21-25: Reject +0 country codes and never emit +0...
                "+0" to "",
                "+00" to "",
                "+012345" to "012345",
                "0001234567" to "0001234567",
                "+09876543210" to "+919876543210",
                "+00919876543210" to "+919876543210",
                // 27-28: No blind '+' fallback on unrecognized 7..15-digit strings without '+' or '00'
                "23456789" to "23456789",
                "14155552671" to "14155552671",
                // 29-30: Explicit valid non-Indian E.164 and IDD numbers stay canonical
                "+1 (415) 555-2671" to "+14155552671",
                "0044 7911 123456" to "+447911123456",
            )

        for ((raw, expected) in cases) {
            val actual = normalizer.normalize(raw)
            assertEquals(expected, actual, "Unexpected normalization for '$raw'")
            assertFalse(actual.startsWith("+0"), "Normalized address '$actual' for '$raw' must never start with +0")
        }

        // Reject invalid '0'-leading defaultCountryCallingCode at construction
        assertThrows(IllegalArgumentException::class.java) {
            SenderAddressNormalizer(defaultCountryCallingCode = "0")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SenderAddressNormalizer(defaultCountryCallingCode = "091")
        }

        // Callers with SIM country metadata (e.g., UK +44) resolve 11-digit 0-trunk numbers under that calling code
        val ukNormalizer = SenderAddressNormalizer(defaultCountryCallingCode = "44")
        assertEquals("+447911123456", ukNormalizer.normalize("07911 123456"))
        assertEquals("+447911123456", ukNormalizer.normalize("+44 07911 123456"))
        assertEquals("+447911123456", ukNormalizer.normalize("0044 07911 123456"))
    }

    @Test
    fun `PartPayloadHasher normalizes UTF-8 text streams to NFC and falls back to chunked hashing on oversized streams`() {
        val nfdText = "Cafe\u0301 Re\u0301sume\u0301 #108"
        val nfcText = "Caf\u00E9 R\u00E9sum\u00E9 #108"
        val nfdBytes = nfdText.toByteArray(StandardCharsets.UTF_8)
        val nfcBytes = nfcText.toByteArray(StandardCharsets.UTF_8)
        assertNotEquals(nfdBytes.size, nfcBytes.size)

        val inlineDigest = PartPayloadHasher.hashTextNfc(nfcText)
        val streamedDigest =
            ByteArrayInputStream(nfdBytes).use { stream ->
                PartPayloadHasher.hashTextStreamWithCap(stream)
            }
        assertEquals(inlineDigest, streamedDigest)
        assertEquals(nfcBytes.size.toLong(), streamedDigest.byteSize)

        // Oversized text stream (> cap) falls back cleanly to chunked raw SHA-256 without losing prefix bytes
        val oversizedBytes = ByteArray(20 * 1024) { idx -> (idx % 95 + 32).toByte() }
        val expectedRawDigest = PartPayloadHasher.hashBytes(oversizedBytes)
        val fallbackDigest =
            ByteArrayInputStream(oversizedBytes).use { stream ->
                PartPayloadHasher.hashTextStreamWithCap(
                    inputStream = stream,
                    maxNormalizedBytes = 8 * 1024,
                )
            }
        assertEquals(expectedRawDigest, fallbackDigest)
    }
}
