package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsTimestampStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsRestoreFingerprintRobolectricTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var provider: FakeTelephonyMmsProvider
    private val fingerprinter = RestoreFingerprinter()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        provider = Robolectric.setupContentProvider(FakeTelephonyMmsProvider::class.java, "mms")
        provider.attachmentDir = tempFolder.newFolder("mms_parts")
    }

    @Test
    fun `streams multi-chunk binary Mms Part payloads via ContentResolver openInputStream and matches sub-second backup`() {
        // 32 KiB binary payload (> 4x the 8 KiB streaming chunk size)
        val binaryAttachmentBytes = Random(42).nextBytes(32 * 1024)
        val captionNfd = "Receipt Cafe\u0301 #42"
        val captionNfc = "Receipt Caf\u00E9 #42"
        val expectedCaptionHash = PartPayloadHasher.hashTextNfc(captionNfc)
        val expectedBinaryHash = PartPayloadHasher.hashBytes(binaryAttachmentBytes)

        val backupTimestamp = EpochMillis(1_796_485_331_456L)

        // Write MMS row to content://mms using MmsTimestampStore (truncates to 1_796_485_331L seconds)
        val mmsValues =
            MmsTimestampStore.buildMmsContentValues(
                date = backupTimestamp,
                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                messageId = "<mms-stream-test-01@carrier.in>",
            )
        val mmsUri = context.contentResolver.insert(Telephony.Mms.CONTENT_URI, mmsValues)!!
        val mmsId = ContentUris.parseId(mmsUri)

        // Insert Addr child rows in unsorted order with non-canonical number formatting
        provider.insertAddr(mmsId, MmsAddressRole.TYPE_TO, "09811122233")
        provider.insertAddr(mmsId, MmsAddressRole.TYPE_FROM, "+91 (98765) 43210")

        // Insert Part child rows: sequence 1 inserted before sequence 0 to verify SEQ ordering
        provider.insertBinaryPart(
            mmsId = mmsId,
            seq = 1,
            contentType = "image/jpeg",
            bytes = binaryAttachmentBytes,
            fileName = "receipt_photo.jpg",
        )
        provider.insertTextPart(
            mmsId = mmsId,
            seq = 0,
            contentType = "text/plain",
            text = captionNfd, // _data is NULL -> openInputStream throws FileNotFoundException -> NFC text fallback
        )

        val providerFingerprint =
            context.contentResolver
                .query(
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId),
                    null,
                    null,
                    null,
                    null,
                )!!
                .use { cursor ->
                    cursor.moveToFirst()
                    fingerprintMmsFromTestProvider(context.contentResolver, cursor)
                }

        // Expected backup fingerprint computed with millisecond EpochMillis (456ms sub-second offset)
        val expectedBackupFingerprint =
            fingerprinter.fingerprintMms(
                MmsFingerprintInput(
                    messageId = "<mms-stream-test-01@carrier.in>",
                    timestamp = backupTimestamp,
                    messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    addresses =
                        listOf(
                            MmsAddressRole(MmsAddressRole.TYPE_FROM, "+919876543210"),
                            MmsAddressRole(MmsAddressRole.TYPE_TO, "+919811122233"),
                        ),
                    parts =
                        listOf(
                            MmsPartDigest(
                                contentType = "text/plain",
                                payloadSha256Hex = expectedCaptionHash.sha256Hex,
                                byteSize = expectedCaptionHash.byteSize,
                            ),
                            MmsPartDigest(
                                contentType = "image/jpeg",
                                payloadSha256Hex = expectedBinaryHash.sha256Hex,
                                fileName = "receipt_photo.jpg",
                                byteSize = expectedBinaryHash.byteSize,
                            ),
                        ),
                ),
            )

        assertEquals(expectedBackupFingerprint, providerFingerprint)
    }

    @Test
    fun `deduplicates identical media-only MMS and preserves distinct media-only MMS in same second when IDs are blank`() {
        val imageOne = Random(101).nextBytes(12_000)
        val imageTwo = Random(202).nextBytes(12_000)
        val imageOneHash = PartPayloadHasher.hashBytes(imageOne)
        val imageTwoHash = PartPayloadHasher.hashBytes(imageTwo)

        // Existing device has media-only MMS #1 (blank MESSAGE_ID and TRANSACTION_ID)
        val mms1Uri =
            context.contentResolver.insert(
                Telephony.Mms.CONTENT_URI,
                MmsTimestampStore.buildMmsContentValues(date = EpochMillis(1_796_485_500_000L)),
            )!!
        val mms1Id = ContentUris.parseId(mms1Uri)
        provider.insertAddr(mms1Id, MmsAddressRole.TYPE_FROM, "+919876543210")
        provider.insertAddr(mms1Id, MmsAddressRole.TYPE_TO, "+919811122233")
        provider.insertBinaryPart(mms1Id, seq = 0, contentType = "image/png", bytes = imageOne)

        val existingDeviceFingerprints =
            context.contentResolver
                .query(
                    Telephony.Mms.CONTENT_URI,
                    null,
                    null,
                    null,
                    null,
                )!!
                .use { cursor ->
                    val set = LinkedHashSet<RestoreFingerprint>()
                    while (cursor.moveToNext()) {
                        set.add(fingerprintMmsFromTestProvider(context.contentResolver, cursor))
                    }
                    set
                }
        assertEquals(1, existingDeviceFingerprints.size)

        // Backup archive contains both MMS #1 (at .789s) and distinct photo MMS #2 in the same second (.912s)
        val backupMms1 =
            MmsFingerprintInput(
                messageId = "",
                transactionId = null,
                timestamp = EpochMillis(1_796_485_500_789L),
                addresses =
                    listOf(
                        MmsAddressRole(MmsAddressRole.TYPE_FROM, "09876543210"),
                        MmsAddressRole(MmsAddressRole.TYPE_TO, "09811122233"),
                    ),
                parts =
                    listOf(
                        MmsPartDigest(
                            contentType = "image/png",
                            payloadSha256Hex = imageOneHash.sha256Hex,
                            byteSize = imageOneHash.byteSize,
                        ),
                    ),
            )
        val backupMms2 =
            MmsFingerprintInput(
                messageId = null,
                transactionId = "  ",
                timestamp = EpochMillis(1_796_485_500_912L),
                addresses =
                    listOf(
                        MmsAddressRole(MmsAddressRole.TYPE_FROM, "09876543210"),
                        MmsAddressRole(MmsAddressRole.TYPE_TO, "09811122233"),
                    ),
                parts =
                    listOf(
                        MmsPartDigest(
                            contentType = "image/png",
                            payloadSha256Hex = imageTwoHash.sha256Hex,
                            byteSize = imageTwoHash.byteSize,
                        ),
                    ),
            )

        val backupFingerprint1 = fingerprinter.fingerprintMms(backupMms1)
        val backupFingerprint2 = fingerprinter.fingerprintMms(backupMms2)

        assertNotEquals(backupFingerprint1, backupFingerprint2)
        assertEquals(existingDeviceFingerprints.single(), backupFingerprint1)
        assertNotEquals(existingDeviceFingerprints.single(), backupFingerprint2)
    }

    @Test
    @Config(sdk = [26])
    fun `fingerprints MMS on Android 8_0 minSdk 26 using pre-API 30 MmsUris fallback paths`() {
        val payloadBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val payloadHash = PartPayloadHasher.hashBytes(payloadBytes)
        val mmsUri =
            context.contentResolver.insert(
                Telephony.Mms.CONTENT_URI,
                MmsTimestampStore.buildMmsContentValues(
                    date = EpochMillis(1_796_485_900_321L),
                    transactionId = "tx-api26-fallback",
                ),
            )!!
        val mmsId = ContentUris.parseId(mmsUri)
        provider.insertAddr(mmsId, MmsAddressRole.TYPE_FROM, "+919876543210")
        provider.insertBinaryPart(mmsId, seq = 0, contentType = "image/png", bytes = payloadBytes)

        val providerFingerprint =
            context.contentResolver
                .query(
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId),
                    null,
                    null,
                    null,
                    null,
                )!!
                .use { cursor ->
                    cursor.moveToFirst()
                    fingerprintMmsFromTestProvider(context.contentResolver, cursor)
                }

        val expected =
            fingerprinter.fingerprintMms(
                MmsFingerprintInput(
                    transactionId = "tx-api26-already-synced",
                    timestamp = EpochMillis(1_796_485_900_999L),
                    addresses = listOf(MmsAddressRole(MmsAddressRole.TYPE_FROM, "09876543210")),
                    parts =
                        listOf(
                            MmsPartDigest(
                                contentType = "image/png",
                                payloadSha256Hex = payloadHash.sha256Hex,
                                byteSize = payloadHash.byteSize,
                            ),
                        ),
                ),
            )
        assertEquals(expected, providerFingerprint)
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `matches file-backed NFD text and SMIL _data parts against inline NFC Part_TEXT with PduPersister UTF-8 subject and coalesced filenames`() {
        val ts = EpochMillis(1_796_486_100_000L)
        val subjectNfd = "Statement Cafe\u0301 \u20B9500"
        val subjectNfc = "Statement Caf\u00E9 \u20B9500"
        // Simulate AOSP PduPersister.toIsoString(utf8Bytes) + SUBJECT_CHARSET = 106 (UTF-8)
        val pduIsoWrappedSubject =
            String(
                subjectNfd.toByteArray(StandardCharsets.UTF_8),
                StandardCharsets.ISO_8859_1,
            )

        val smilNfd = "<smil><body><par><text src=\"Note_Cafe\u0301.txt\"/></par></body></smil>"
        val smilNfc = "<smil><body><par><text src=\"Note_Caf\u00E9.txt\"/></par></body></smil>"
        val bodyNfd = "Hello Cafe\u0301\nAmount: \u20B91,250"
        val bodyNfc = "Hello Caf\u00E9\nAmount: \u20B91,250"

        // Device 1: _data file-backed NFD UTF-8 streams, literal "null" FILENAME falling through to CONTENT_LOCATION
        val mms1Values =
            MmsTimestampStore
                .buildMmsContentValues(
                    date = ts,
                    messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    messageId = "<mms-nfc-file-vs-inline@carrier.in>",
                ).apply {
                    put(Telephony.Mms.SUBJECT, pduIsoWrappedSubject)
                    put(Telephony.Mms.SUBJECT_CHARSET, 106)
                }
        val mms1Id = ContentUris.parseId(context.contentResolver.insert(Telephony.Mms.CONTENT_URI, mms1Values)!!)
        provider.insertAddr(mms1Id, MmsAddressRole.TYPE_FROM, "0919876543210")
        provider.insertAddr(mms1Id, MmsAddressRole.TYPE_TO, "+91 098111-22233")
        provider.insertBinaryPart(
            mmsId = mms1Id,
            seq = 0,
            contentType = "application/smil; charset=utf-8",
            bytes = smilNfd.toByteArray(StandardCharsets.UTF_8),
            fileName = "null",
            name = "smil.xml",
        )
        provider.insertBinaryPart(
            mmsId = mms1Id,
            seq = 1,
            contentType = "text/plain; charset=utf-8",
            bytes = bodyNfd.toByteArray(StandardCharsets.UTF_8),
            fileName = "null",
            name = "   ",
            contentLocation = "Note_Cafe\u0301.txt",
        )

        // Device 2: inline Part.TEXT (_data == null) in NFC with direct Unicode subject and FILENAME set
        val mms2Values =
            MmsTimestampStore
                .buildMmsContentValues(
                    date = ts,
                    messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    messageId = "<mms-nfc-file-vs-inline@carrier.in>",
                ).apply {
                    put(Telephony.Mms.SUBJECT, subjectNfc)
                    put(Telephony.Mms.SUBJECT_CHARSET, 106)
                }
        val mms2Id = ContentUris.parseId(context.contentResolver.insert(Telephony.Mms.CONTENT_URI, mms2Values)!!)
        provider.insertAddr(mms2Id, MmsAddressRole.TYPE_FROM, "+919876543210")
        provider.insertAddr(mms2Id, MmsAddressRole.TYPE_TO, "+919811122233")
        provider.insertTextPart(
            mmsId = mms2Id,
            seq = 0,
            contentType = "application/smil; charset=utf-8",
            text = smilNfc,
            fileName = "smil.xml",
        )
        provider.insertTextPart(
            mmsId = mms2Id,
            seq = 1,
            contentType = "text/plain; charset=utf-8",
            text = bodyNfc,
            fileName = "Note_Caf\u00E9.txt",
        )

        val fpFileBacked = querySingleMmsFingerprint(mms1Id)
        val fpInlineBacked = querySingleMmsFingerprint(mms2Id)
        assertEquals(fpFileBacked, fpInlineBacked)
    }

    @Test
    fun `matches outgoing SendReq MMS with insert-address-token and ephemeral TRANSACTION_ID against resolved MSISDN`() {
        val ts = EpochMillis(1_796_486_200_543L)
        val textNfc = "Sent MMS photo caption"

        // Backup source: outgoing SendReq with literal "null" MESSAGE_ID, local TRANSACTION_ID, and insert-address-token
        val sendReqValues =
            MmsTimestampStore.buildMmsContentValues(
                date = ts,
                messageBox = Telephony.Mms.MESSAGE_BOX_SENT,
                messageId = "null",
                transactionId = "T-sendreq-local-001",
            )
        val sendReqId = ContentUris.parseId(context.contentResolver.insert(Telephony.Mms.CONTENT_URI, sendReqValues)!!)
        provider.insertAddr(sendReqId, MmsAddressRole.TYPE_FROM, "insert-address-token")
        provider.insertAddr(sendReqId, MmsAddressRole.TYPE_TO, "09811122233")
        provider.insertTextPart(sendReqId, seq = 0, contentType = "text/plain", text = textNfc, name = "body.txt")

        // Target device: restored / carrier-resolved SENT MMS with SIM MSISDN in TYPE_FROM and different TRANSACTION_ID
        val resolvedValues =
            MmsTimestampStore.buildMmsContentValues(
                date = EpochMillis(1_796_486_200_000L),
                messageBox = Telephony.Mms.MESSAGE_BOX_SENT,
                messageId = null,
                transactionId = "T-sendreq-restored-999",
            )
        val resolvedId = ContentUris.parseId(context.contentResolver.insert(Telephony.Mms.CONTENT_URI, resolvedValues)!!)
        provider.insertAddr(resolvedId, MmsAddressRole.TYPE_FROM, "+91 (98765) 43210")
        provider.insertAddr(resolvedId, MmsAddressRole.TYPE_TO, "+919811122233")
        provider.insertTextPart(resolvedId, seq = 0, contentType = "text/plain", text = textNfc, fileName = "body.txt")

        val fpSendReq = querySingleMmsFingerprint(sendReqId)
        val fpResolved = querySingleMmsFingerprint(resolvedId)
        assertEquals(fpSendReq, fpResolved)

        // Self-MMS in INBOX with identical payload and timestamp must NOT collide with SENT box
        val selfInboxValues =
            MmsTimestampStore.buildMmsContentValues(
                date = ts,
                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
            )
        val selfInboxId = ContentUris.parseId(context.contentResolver.insert(Telephony.Mms.CONTENT_URI, selfInboxValues)!!)
        provider.insertAddr(selfInboxId, MmsAddressRole.TYPE_FROM, "+919811122233")
        provider.insertAddr(selfInboxId, MmsAddressRole.TYPE_TO, "+919811122233")
        provider.insertTextPart(selfInboxId, seq = 0, contentType = "text/plain", text = textNfc, fileName = "body.txt")

        val fpSelfInbox = querySingleMmsFingerprint(selfInboxId)
        assertNotEquals(fpResolved, fpSelfInbox)
    }

    @Test
    fun `fingerprintSms preserves self-message INBOX and SENT rows`() {
        val sentFp =
            fingerprinter.fingerprintSms(
                address = "+919876543210",
                timestamp = EpochMillis(1_796_486_300_123L),
                body = "Note to self",
                messageType = Telephony.Sms.MESSAGE_TYPE_SENT,
            )
        val inboxFp =
            fingerprinter.fingerprintSms(
                address = "09876543210",
                timestamp = EpochMillis(1_796_486_300_123L),
                body = "Note to self",
                messageType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
        assertNotEquals(sentFp, inboxFp)
    }

    private fun querySingleMmsFingerprint(mmsId: Long): RestoreFingerprint =
        context.contentResolver
            .query(
                ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId),
                null,
                null,
                null,
                null,
            )!!
            .use { cursor ->
                cursor.moveToFirst()
                fingerprintMmsFromTestProvider(context.contentResolver, cursor)
            }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun fingerprintMmsFromTestProvider(
        contentResolver: android.content.ContentResolver,
        mmsCursor: Cursor,
    ): RestoreFingerprint {
        val mmsId = mmsCursor.getLong(mmsCursor.getColumnIndexOrThrow(BaseColumns._ID))
        val dateIdx = mmsCursor.getColumnIndex(Telephony.Mms.DATE)
        val rawDate = if (dateIdx >= 0 && !mmsCursor.isNull(dateIdx)) mmsCursor.getLong(dateIdx) else 0L
        val timestamp = EpochMillis(if (rawDate in 1L..9_999_999_999L) rawDate * 1000L else rawDate)
        val boxIdx = mmsCursor.getColumnIndex(Telephony.Mms.MESSAGE_BOX)
        val rawBox = if (boxIdx >= 0 && !mmsCursor.isNull(boxIdx)) mmsCursor.getInt(boxIdx) else 0
        val messageBox = if (rawBox > 0) rawBox else Telephony.Mms.MESSAGE_BOX_INBOX
        val msgIdIdx = mmsCursor.getColumnIndex(Telephony.Mms.MESSAGE_ID)
        val messageId = if (msgIdIdx >= 0 && !mmsCursor.isNull(msgIdIdx)) mmsCursor.getString(msgIdIdx) else null
        val txIdIdx = mmsCursor.getColumnIndex(Telephony.Mms.TRANSACTION_ID)
        val transactionId = if (txIdIdx >= 0 && !mmsCursor.isNull(txIdIdx)) mmsCursor.getString(txIdIdx) else null
        val subIdx = mmsCursor.getColumnIndex(Telephony.Mms.SUBJECT)
        val rawSubject = if (subIdx >= 0 && !mmsCursor.isNull(subIdx)) mmsCursor.getString(subIdx) else null
        val csIdx = mmsCursor.getColumnIndex(Telephony.Mms.SUBJECT_CHARSET)
        val subjectCharset = if (csIdx >= 0 && !mmsCursor.isNull(csIdx)) mmsCursor.getInt(csIdx) else null
        val subject = decodeMmsSubject(rawSubject, subjectCharset)

        val addresses =
            contentResolver
                .query(
                    com.mysmsapp.privatesms.core.telephony.MmsUris
                        .addrUriForMessage(mmsId),
                    null,
                    null,
                    null,
                    null,
                )?.use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val type = c.getInt(c.getColumnIndexOrThrow(Telephony.Mms.Addr.TYPE))
                            val addr = c.getString(c.getColumnIndexOrThrow(Telephony.Mms.Addr.ADDRESS)).orEmpty()
                            if (addr.isNotBlank()) add(MmsAddressRole(type = type, address = addr))
                        }
                    }
                } ?: emptyList()

        val parts =
            contentResolver
                .query(
                    com.mysmsapp.privatesms.core.telephony.MmsUris
                        .partUriForMessage(mmsId),
                    null,
                    null,
                    null,
                    null,
                )?.use { c ->
                    data class Row(
                        val id: Long,
                        val seq: Int,
                        val ct: String,
                        val text: String?,
                        val fn: String,
                    )
                    val rows = mutableListOf<Row>()
                    while (c.moveToNext()) {
                        val id = c.getLong(c.getColumnIndexOrThrow(BaseColumns._ID))
                        val seqIdx = c.getColumnIndex(Telephony.Mms.Part.SEQ)
                        val seq = if (seqIdx >= 0 && !c.isNull(seqIdx)) c.getInt(seqIdx) else 0
                        val ctIdx = c.getColumnIndex(Telephony.Mms.Part.CONTENT_TYPE)
                        val ct =
                            if (ctIdx >= 0 && !c.isNull(ctIdx)) c.getString(ctIdx) else "application/octet-stream"
                        val txtIdx = c.getColumnIndex(Telephony.Mms.Part.TEXT)
                        val txt = if (txtIdx >= 0 && !c.isNull(txtIdx)) c.getString(txtIdx) else null
                        val fnIdx = c.getColumnIndex(Telephony.Mms.Part.FILENAME)
                        val nameIdx = c.getColumnIndex(Telephony.Mms.Part.NAME)
                        val clIdx = c.getColumnIndex(Telephony.Mms.Part.CONTENT_LOCATION)
                        val fn =
                            RestoreFingerprinter.coalescePartFileName(
                                fileName = if (fnIdx >= 0 && !c.isNull(fnIdx)) c.getString(fnIdx) else null,
                                name = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx) else null,
                                contentLocation = if (clIdx >= 0 && !c.isNull(clIdx)) c.getString(clIdx) else null,
                            )
                        rows.add(Row(id, seq, ct, txt, fn))
                    }
                    rows.sortedWith(compareBy({ it.seq }, { it.id })).map { row ->
                        val hashed =
                            hashMmsPartPayload(
                                contentResolver = contentResolver,
                                partUri =
                                    com.mysmsapp.privatesms.core.telephony.MmsUris
                                        .singlePartUri(row.id),
                                inlineText = row.text,
                                contentType = row.ct,
                            )
                        MmsPartDigest(
                            contentType = row.ct,
                            payloadSha256Hex = hashed.sha256Hex,
                            fileName = row.fn,
                            byteSize = hashed.byteSize,
                        )
                    }
                } ?: emptyList()

        return fingerprinter.fingerprintMms(
            MmsFingerprintInput(
                messageId = messageId,
                transactionId = transactionId,
                timestamp = timestamp,
                messageBox = messageBox,
                subject = subject,
                addresses = addresses,
                parts = parts,
            ),
        )
    }

    private fun hashMmsPartPayload(
        contentResolver: ContentResolver,
        partUri: Uri,
        inlineText: String? = null,
        contentType: String? = null,
    ): PartPayloadDigest {
        val stream =
            try {
                contentResolver.openInputStream(partUri)
            } catch (_: FileNotFoundException) {
                null
            }
        return if (stream != null) {
            stream.use { input ->
                if (isTextualMmsContentType(contentType)) {
                    PartPayloadHasher.hashTextStreamWithCap(
                        inputStream = input,
                        inlineText = inlineText,
                        maxNormalizedBytes = PartPayloadHasher.MAX_NORMALIZED_TEXT_BYTES,
                    )
                } else {
                    PartPayloadHasher.hashStream(input)
                }
            }
        } else {
            PartPayloadHasher.hashTextNfc(inlineText.orEmpty())
        }
    }

    private fun isTextualMmsContentType(contentType: String?): Boolean {
        val baseMime =
            contentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() }
                ?: return false
        return baseMime.startsWith("text/") ||
            baseMime == "application/smil" ||
            baseMime == "application/smil+xml"
    }

    private fun decodeMmsSubject(
        rawSubject: String?,
        subjectCharset: Int?,
    ): String {
        if (rawSubject.isNullOrEmpty()) {
            return ""
        }
        val decoded =
            if (
                subjectCharset != null &&
                subjectCharset != 0 &&
                rawSubject.all { it.code <= 0xFF }
            ) {
                val charset = mibEnumToCharset(subjectCharset)
                if (charset != null && charset != StandardCharsets.ISO_8859_1) {
                    val rawBytes = rawSubject.toByteArray(StandardCharsets.ISO_8859_1)
                    runCatching {
                        charset
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(rawBytes))
                            .toString()
                    }.getOrDefault(rawSubject)
                } else {
                    rawSubject
                }
            } else {
                rawSubject
            }
        return RestoreFingerprinter.normalizeMmsSubject(decoded)
    }

    private fun mibEnumToCharset(mibEnum: Int): Charset? {
        STANDARD_MIB_CHARSETS[mibEnum]?.let { return it }
        if (mibEnum in 5..12) {
            return runCatching { Charset.forName("ISO-8859-${mibEnum - 3}") }.getOrNull()
        }
        val charsetName = NAMED_MIB_CHARSETS[mibEnum] ?: return null
        return runCatching { Charset.forName(charsetName) }.getOrNull()
    }

    private companion object {
        val STANDARD_MIB_CHARSETS: Map<Int, Charset> =
            mapOf(
                3 to StandardCharsets.US_ASCII,
                4 to StandardCharsets.ISO_8859_1,
                106 to StandardCharsets.UTF_8,
                1000 to StandardCharsets.UTF_16BE,
                1013 to StandardCharsets.UTF_16BE,
                1014 to StandardCharsets.UTF_16LE,
                1015 to StandardCharsets.UTF_16,
            )

        val NAMED_MIB_CHARSETS: Map<Int, String> =
            mapOf(
                17 to "Shift_JIS",
                18 to "EUC-JP",
                38 to "EUC-KR",
                113 to "GBK",
                114 to "GB18030",
                2025 to "GB2312",
                2026 to "Big5",
            )
    }

    /**
     * Realistic in-memory `content://mms` provider modeling AOSP `MmsProvider` tables:
     * - `content://mms` & `content://mms/<id>`
     * - `content://mms/<id>/addr`
     * - `content://mms/<id>/part`
     * - `content://mms/part/<partId>` via `openFile` (throwing `FileNotFoundException` when `_data == null`).
     */
    class FakeTelephonyMmsProvider : ContentProvider() {
        lateinit var attachmentDir: File

        private var nextMmsId = 1L
        private var nextAddrId = 1L
        private var nextPartId = 100L

        private val mmsRows = LinkedHashMap<Long, ContentValues>()
        private val addrRowsByMms = LinkedHashMap<Long, MutableList<ContentValues>>()
        private val partRowsByMms = LinkedHashMap<Long, MutableList<ContentValues>>()
        private val partFilesById = LinkedHashMap<Long, File?>()

        override fun onCreate(): Boolean = true

        fun insertAddr(
            mmsId: Long,
            type: Int,
            address: String,
        ) {
            val row =
                ContentValues().apply {
                    put(BaseColumns._ID, nextAddrId++)
                    put(Telephony.Mms.Addr.MSG_ID, mmsId)
                    put(Telephony.Mms.Addr.TYPE, type)
                    put(Telephony.Mms.Addr.ADDRESS, address)
                }
            addrRowsByMms.getOrPut(mmsId) { ArrayList() }.add(row)
        }

        fun insertBinaryPart(
            mmsId: Long,
            seq: Int,
            contentType: String,
            bytes: ByteArray,
            fileName: String? = null,
            name: String? = null,
            contentLocation: String? = null,
        ): Long {
            val partId = nextPartId++
            val file = File(attachmentDir, "part_$partId.bin").apply { writeBytes(bytes) }
            val row =
                ContentValues().apply {
                    put(BaseColumns._ID, partId)
                    put(Telephony.Mms.Part.MSG_ID, mmsId)
                    put(Telephony.Mms.Part.SEQ, seq)
                    put(Telephony.Mms.Part.CONTENT_TYPE, contentType)
                    put(Telephony.Mms.Part._DATA, file.absolutePath)
                    if (fileName != null) put(Telephony.Mms.Part.FILENAME, fileName)
                    if (name != null) put(Telephony.Mms.Part.NAME, name)
                    if (contentLocation != null) put(Telephony.Mms.Part.CONTENT_LOCATION, contentLocation)
                }
            partRowsByMms.getOrPut(mmsId) { ArrayList() }.add(row)
            partFilesById[partId] = file
            return partId
        }

        fun insertTextPart(
            mmsId: Long,
            seq: Int,
            contentType: String,
            text: String,
            fileName: String? = null,
            name: String? = null,
            contentLocation: String? = null,
        ): Long {
            val partId = nextPartId++
            val row =
                ContentValues().apply {
                    put(BaseColumns._ID, partId)
                    put(Telephony.Mms.Part.MSG_ID, mmsId)
                    put(Telephony.Mms.Part.SEQ, seq)
                    put(Telephony.Mms.Part.CONTENT_TYPE, contentType)
                    put(Telephony.Mms.Part.TEXT, text)
                    if (fileName != null) put(Telephony.Mms.Part.FILENAME, fileName)
                    if (name != null) put(Telephony.Mms.Part.NAME, name)
                    if (contentLocation != null) put(Telephony.Mms.Part.CONTENT_LOCATION, contentLocation)
                }
            partRowsByMms.getOrPut(mmsId) { ArrayList() }.add(row)
            partFilesById[partId] = null
            return partId
        }

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextMmsId++
            val row =
                ContentValues(values ?: ContentValues()).apply {
                    put(BaseColumns._ID, id)
                }
            mmsRows[id] = row
            return ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segments = uri.pathSegments
            return when {
                segments.isEmpty() ->
                    buildCursor(
                        projection ?: DEFAULT_MMS_COLS,
                        mmsRows.values.toList(),
                    )
                segments.size == 1 && segments[0].all { it.isDigit() } -> {
                    val mmsId = segments[0].toLong()
                    buildCursor(
                        projection ?: DEFAULT_MMS_COLS,
                        listOfNotNull(mmsRows[mmsId]),
                    )
                }
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    buildCursor(
                        projection ?: arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS),
                        addrRowsByMms[mmsId].orEmpty(),
                    )
                }
                segments.size == 2 && segments[1] == "part" -> {
                    val mmsId = segments[0].toLong()
                    buildCursor(
                        projection ?: arrayOf(
                            BaseColumns._ID,
                            Telephony.Mms.Part.SEQ,
                            Telephony.Mms.Part.CONTENT_TYPE,
                            Telephony.Mms.Part.TEXT,
                            Telephony.Mms.Part.FILENAME,
                            Telephony.Mms.Part.NAME,
                            Telephony.Mms.Part.CONTENT_LOCATION,
                        ),
                        partRowsByMms[mmsId].orEmpty(),
                    )
                }
                else -> MatrixCursor(projection ?: emptyArray())
            }
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            val segments = uri.pathSegments
            if (segments.size == 2 && segments[0] == "part") {
                val partId = segments[1].toLong()
                val file =
                    partFilesById[partId]
                        ?: throw FileNotFoundException("No _data file for inline text part $partId")
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            throw FileNotFoundException("Unsupported URI: $uri")
        }

        private fun buildCursor(
            columns: Array<out String>,
            rows: List<ContentValues>,
        ): Cursor {
            val cursor = MatrixCursor(columns)
            for (row in rows) {
                cursor.addRow(columns.map { col -> row.get(col) }.toTypedArray())
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        companion object {
            private val DEFAULT_MMS_COLS =
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.DATE,
                    Telephony.Mms.DATE_SENT,
                    Telephony.Mms.MESSAGE_BOX,
                    Telephony.Mms.MESSAGE_ID,
                    Telephony.Mms.TRANSACTION_ID,
                    Telephony.Mms.SUBJECT,
                    Telephony.Mms.SUBJECT_CHARSET,
                )
        }
    }
}
