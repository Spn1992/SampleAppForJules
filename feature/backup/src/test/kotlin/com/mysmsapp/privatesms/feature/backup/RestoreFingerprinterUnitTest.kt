package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.telephony.EpochMillis
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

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
        val smsA = fingerprinter.fingerprintSms(
            address = "VM-HDFCBK-T",
            timestamp = EpochMillis(1_796_485_331_120L),
            body = "Part 1",
        )
        val smsB = fingerprinter.fingerprintSms(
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

        val backedUpMms = MmsFingerprintInput(
            messageId = "<msg-subsec-99@mms.carrier>",
            transactionId = "tx-ephemeral-1",
            timestamp = EpochMillis(1_796_485_331_456L), // Pre-provider millisecond timestamp
            addresses = listOf(
                MmsAddressRole(MmsAddressRole.TYPE_TO, "09811122233"),
                MmsAddressRole(MmsAddressRole.TYPE_FROM, "+91 98765-43210"),
            ),
            parts = listOf(
                MmsPartDigest("image/jpeg", jpegDigest),
            ),
        )

        val restoredProviderMms = MmsFingerprintInput(
            messageId = "<msg-subsec-99@mms.carrier>",
            transactionId = null, // Ephemeral transaction_id may differ or be absent when message_id exists
            timestamp = EpochMillis.fromMmsProvider(1_796_485_331L), // Read back from content://mms (1_796_485_331_000L)
            addresses = listOf(
                MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919876543210"),
                MmsAddressRole(MmsAddressRole.TYPE_TO, "+919811122233"),
            ),
            parts = listOf(
                MmsPartDigest("IMAGE/JPEG", jpegDigest),
            ),
        )

        assertEquals(
            fingerprinter.fingerprintMms(backedUpMms),
            fingerprinter.fingerprintMms(restoredProviderMms),
        )
    }

    @Test
    fun `MMS fingerprint uses TRANSACTION_ID when MESSAGE_ID is blank and falls back when both are blank`() {
        val partDigest = PartPayloadHasher.sha256TextNfcHex("Caption")
        val baseAddresses = listOf(
            MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919876543210"),
            MmsAddressRole(MmsAddressRole.TYPE_TO, "+919811122233"),
        )
        val baseParts = listOf(MmsPartDigest("text/plain", partDigest))

        val txOne = fingerprinter.fingerprintMms(
            MmsFingerprintInput(
                messageId = "   ",
                transactionId = "T-1001",
                timestamp = EpochMillis(1_796_485_331_000L),
                addresses = baseAddresses,
                parts = baseParts,
            ),
        )
        val txTwo = fingerprinter.fingerprintMms(
            MmsFingerprintInput(
                messageId = null,
                transactionId = "T-1002",
                timestamp = EpochMillis(1_796_485_331_000L),
                addresses = baseAddresses,
                parts = baseParts,
            ),
        )
        assertNotEquals(txOne, txTwo)

        // Fallback when both MESSAGE_ID and TRANSACTION_ID are blank/null
        val blankIdA = fingerprinter.fingerprintMms(
            MmsFingerprintInput(
                messageId = null,
                transactionId = "",
                timestamp = EpochMillis(1_796_485_331_999L),
                addresses = baseAddresses,
                parts = baseParts,
            ),
        )
        val blankIdB = fingerprinter.fingerprintMms(
            MmsFingerprintInput(
                messageId = "  ",
                transactionId = null,
                timestamp = EpochMillis(1_796_485_331_000L),
                addresses = baseAddresses.reversed(),
                parts = baseParts,
            ),
        )
        assertEquals(blankIdA, blankIdB)
    }

    @Test
    fun `MMS fingerprint prevents media-only burst collisions and respects part ordering and role types`() {
        val photo1Digest = PartPayloadHasher.sha256Hex(byteArrayOf(1, 2, 3, 4))
        val photo2Digest = PartPayloadHasher.sha256Hex(byteArrayOf(5, 6, 7, 8))
        val addresses = listOf(
            MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919876543210"),
            MmsAddressRole(MmsAddressRole.TYPE_TO, "+919811122233"),
        )
        val ts = EpochMillis(1_796_485_331_000L)

        // Two media-only MMS messages in the exact same second with blank IDs and no text body
        val mediaMms1 = MmsFingerprintInput(
            messageId = null,
            transactionId = null,
            timestamp = ts,
            addresses = addresses,
            parts = listOf(MmsPartDigest("image/jpeg", photo1Digest)),
        )
        val mediaMms2 = MmsFingerprintInput(
            messageId = null,
            transactionId = null,
            timestamp = ts,
            addresses = addresses,
            parts = listOf(MmsPartDigest("image/jpeg", photo2Digest)),
        )
        assertNotEquals(
            fingerprinter.fingerprintMms(mediaMms1),
            fingerprinter.fingerprintMms(mediaMms2),
        )

        // Reversing ordered attachments changes the MMS fingerprint
        val multiPartAB = mediaMms1.copy(
            parts = listOf(
                MmsPartDigest("image/jpeg", photo1Digest),
                MmsPartDigest("image/jpeg", photo2Digest),
            ),
        )
        val multiPartBA = mediaMms1.copy(
            parts = listOf(
                MmsPartDigest("image/jpeg", photo2Digest),
                MmsPartDigest("image/jpeg", photo1Digest),
            ),
        )
        assertNotEquals(
            fingerprinter.fingerprintMms(multiPartAB),
            fingerprinter.fingerprintMms(multiPartBA),
        )

        // Swapping FROM and TO roles changes the MMS fingerprint
        val swappedRoles = mediaMms1.copy(
            addresses = listOf(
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
        val mergePlan = deduplicator.planMerge(
            existingFingerprints = existing,
            incomingItems = listOf(mediaMms1, mediaMms2, mediaMms2),
        ) { fp, item -> fp.fingerprintMms(item) }

        assertEquals(listOf(mediaMms2), mergePlan.toInsert)
        assertEquals(2, mergePlan.skippedDuplicates.size)
    }
}
